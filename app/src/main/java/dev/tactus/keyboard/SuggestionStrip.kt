package dev.tactus.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

enum class Tool { SETTINGS, CLIPBOARD, UNDO, REDO, SELECT_ALL, CANCEL_SELECTION, CURSOR_LEFT, CURSOR_RIGHT, COPY, CUT, CLEAR_ALL }

/**
 * The strip above the keys. While a word is being typed it shows suggestions; the rest
 * of the time, the tools (as on Google's keyboard). The arrow on the left swaps the tools
 * for the text counter and back.
 */
@SuppressLint("ViewConstructor")
class SuggestionStrip(context: Context) : FrameLayout(context) {

    var onPick: ((String) -> Unit)? = null
    var onTool: ((Tool) -> Unit)? = null
    /** The counter has just come on screen, or left it. */
    var onCounterShown: ((Boolean) -> Unit)? = null

    /** Without the counter (turned off, or a password field) there is no arrow either. */
    var counterAvailable = false
        set(value) {
            field = value
            if (!value) counterOpen = false
            arrow.visibility = if (value) View.VISIBLE else View.GONE
            updateMode()
        }

    var counterOpen = false
        set(value) {
            if (field == value || (value && !counterAvailable)) return
            field = value
            turnArrow(value)
            updateMode()
            slide()
        }

    /** Open and not covered by the suggestions: only then is it worth counting. */
    var counterShown = false
        private set

    /** With the clipboard open, its button turns into an × that closes it, and there are no suggestions. */
    var clipboardOpen = false
        set(value) {
            if (field == value) return
            field = value
            swap(Tool.CLIPBOARD, value, R.string.clipboard_close)
            updateMode()
        }

    /**
     * With text selected, Select all turns into an × that clears the selection, and Copy
     * and Cut take the place of the cursor arrows.
     */
    var hasSelection = false
        set(value) {
            if (field == value) return
            field = value
            swap(Tool.SELECT_ALL, value, R.string.tool_cancel_selection)
            updateMode()
        }

    /** In passwords and the like there are no suggestions, but there are tools. */
    var predictionsEnabled = true
        set(value) {
            field = value
            updateMode()
        }

    private val textColor = context.getColor(R.color.strip_text)
    private val mainTextColor = context.getColor(R.color.key_text)
    private val correctionColor = context.getColor(R.color.accent_text)
    private val iconColor = context.getColor(R.color.text_dim)
    private val regular = context.resources.getFont(R.font.fluvent_sans_regular)
    private val medium = context.resources.getFont(R.font.fluvent_sans_medium)
    private val slotWords = Array(SLOT_COUNT) { "" }
    private var hasSuggestions = false

    private val suggestionRow = LinearLayout(context)
    private val toolRow = LinearLayout(context)
    val counter = CounterRow(context)

    /** The arrow and, next to it, the tools or the counter. */
    private val barRow = LinearLayout(context)

    /** The row that is still on its way out. */
    private var leaving: View? = null

    private val arrow = ImageView(context).apply {
        setImageResource(R.drawable.ic_tool_expand)
        setColorFilter(iconColor)
        scaleType = ImageView.ScaleType.CENTER
        // Without a rectangle: it would be seen turning with the arrow.
        setBackgroundResource(selectableBackground(context, android.R.attr.selectableItemBackgroundBorderless))
        contentDescription = context.getString(R.string.counter_open)
        visibility = View.GONE
        setOnClickListener { counterOpen = !counterOpen }
    }

    // It points to what it will show: forwards to the counter, back to the tools.
    private fun turnArrow(open: Boolean) {
        arrow.setColorFilter(if (open) correctionColor else iconColor)
        arrow.contentDescription = context.getString(if (open) R.string.counter_close else R.string.counter_open)
        val degrees = if (open) 180f else 0f
        if (isAttachedToWindow && isShown) {
            arrow.animate().rotation(degrees).setDuration(TURN_MS).start()
        } else {
            arrow.animate().cancel()
            arrow.rotation = degrees
        }
    }

    private val slots = List(SLOT_COUNT) { index ->
        TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = regular
            setTextColor(textColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setBackgroundResource(selectableBackground(context))
            setOnClickListener { slotWords[index].takeIf { it.isNotEmpty() }?.let { onPick?.invoke(it) } }
        }
    }

    private val tools: Map<Tool, ImageView> = TOOL_ICONS.mapValues { (tool, icon) ->
        ImageView(context).apply {
            if (tool in SWAPPING) {
                setImageDrawable(SwapIconDrawable(context.getDrawable(icon)!!, context.getDrawable(R.drawable.ic_tool_close)!!))
            } else {
                setImageResource(icon)
            }
            setColorFilter(iconColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = context.dp(11f).toInt()
            setPadding(0, pad, 0, pad)
            setBackgroundResource(selectableBackground(context))
            contentDescription = context.getString(TOOL_NAMES.getValue(tool))
            if (tool in REPEATING) repeatWhileHeld(this) { onTool?.invoke(tool) }
            else setOnClickListener { onTool?.invoke(if (tool == Tool.SELECT_ALL && hasSelection) Tool.CANCEL_SELECTION else tool) }
        }
    }

    // The counter comes in from the right pushing the tools out, and leaves the same way.
    private fun slide() {
        val incoming: View = if (counterOpen) counter else toolRow
        val outgoing: View = if (counterOpen) toolRow else counter
        for (row in listOf(incoming, outgoing)) {
            row.animate().cancel()
            row.alpha = 1f
            row.translationX = 0f
        }
        leaving = null
        if (!isAttachedToWindow || !isShown || !ValueAnimator.areAnimatorsEnabled()) return updateMode()

        val distance = context.dp(SLIDE_DP) * if (counterOpen) 1 else -1
        leaving = outgoing
        updateMode()
        incoming.alpha = 0f
        incoming.translationX = distance
        incoming.animate().alpha(1f).translationX(0f)
            .setStartDelay(SLIDE_OUT_MS / 2).setDuration(SLIDE_IN_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        outgoing.animate().alpha(0f).translationX(-distance)
            .setStartDelay(0).setDuration(SLIDE_OUT_MS)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                leaving = null
                outgoing.alpha = 1f
                outgoing.translationX = 0f
                updateMode()
            }
            .start()
    }

    // The × carries the accent: it is what is active, what to press to go back.
    private fun swap(tool: Tool, active: Boolean, activeName: Int) {
        val view = tools.getValue(tool)
        (view.drawable as SwapIconDrawable).setSwapped(active, animate = isAttachedToWindow && isShown)
        view.setColorFilter(if (active) correctionColor else iconColor)
        view.contentDescription = context.getString(if (active) activeName else TOOL_NAMES.getValue(tool))
    }

    init {
        setBackgroundColor(context.getColor(R.color.keyboard_bg))
        val height = context.dp(44f).toInt()
        slots.forEach { suggestionRow.addView(it, LinearLayout.LayoutParams(0, height, 1f)) }
        tools.values.forEach { toolRow.addView(it, LinearLayout.LayoutParams(0, height, 1f)) }
        val side = context.dp(4f).toInt()
        val rows = FrameLayout(context)
        rows.addView(toolRow, LayoutParams(LayoutParams.MATCH_PARENT, height))
        rows.addView(counter, LayoutParams(LayoutParams.MATCH_PARENT, height))
        barRow.setPadding(side, 0, side, 0)
        barRow.addView(arrow, LinearLayout.LayoutParams(context.dp(32f).toInt(), height))
        barRow.addView(rows, LinearLayout.LayoutParams(0, height, 1f))
        addView(suggestionRow, LayoutParams(LayoutParams.MATCH_PARENT, height))
        addView(barRow, LayoutParams(LayoutParams.MATCH_PARENT, height))
        updateMode()
    }

    /**
     * With [autocorrect], the first word (in the centre, highlighted) will replace what was typed
     * on space, and the second is what was typed as is, in quotes, to keep it.
     */
    fun show(words: List<String>, autocorrect: Boolean) {
        hasSuggestions = words.any { it.isNotEmpty() }
        DISPLAY_ORDER.forEachIndexed { rank, slot ->
            val word = words.getOrNull(rank).orEmpty()
            slotWords[slot] = word
            slots[slot].text = if (autocorrect && rank == 1) context.getString(R.string.suggestion_verbatim, word) else word
            // The correction that will be applied carries the accent: it is what is active. The rest, dimmed.
            slots[slot].setTextColor(
                when {
                    slot != CENTER -> textColor
                    autocorrect -> correctionColor
                    else -> mainTextColor
                },
            )
            slots[slot].typeface = if (slot == CENTER) medium else regular
        }
        updateMode()
    }

    private fun updateMode() {
        val suggesting = hasSuggestions && predictionsEnabled && !clipboardOpen
        suggestionRow.visibility = if (suggesting) View.VISIBLE else View.GONE
        barRow.visibility = if (suggesting) View.GONE else View.VISIBLE
        toolRow.visibility = if (!counterOpen || leaving === toolRow) View.VISIBLE else View.GONE
        counter.visibility = if (counterOpen || leaving === counter) View.VISIBLE else View.GONE
        val shownNow = counterOpen && !suggesting
        if (shownNow != counterShown) {
            counterShown = shownNow
            onCounterShown?.invoke(shownNow)
        }
        for ((tool, view) in tools) {
            val shown = when (tool) {
                Tool.CURSOR_LEFT, Tool.CURSOR_RIGHT -> !hasSelection
                Tool.COPY, Tool.CUT -> hasSelection
                else -> true
            }
            view.visibility = if (shown) View.VISIBLE else View.GONE
        }
    }

    private companion object {
        const val SLOT_COUNT = 3
        const val CENTER = 1
        /** On-screen position of the 1st, 2nd and 3rd suggestion. */
        val DISPLAY_ORDER = listOf(CENTER, 0, 2)
        const val TURN_MS = 220L
        const val SLIDE_DP = 32f
        const val SLIDE_OUT_MS = 120L
        const val SLIDE_IN_MS = 200L
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 60L

        val TOOL_ICONS = linkedMapOf(
            Tool.SETTINGS to R.drawable.ic_tool_settings,
            Tool.CLIPBOARD to R.drawable.ic_tool_clipboard,
            Tool.UNDO to R.drawable.ic_tool_undo,
            Tool.REDO to R.drawable.ic_tool_redo,
            Tool.SELECT_ALL to R.drawable.ic_tool_select_all,
            Tool.CURSOR_LEFT to R.drawable.ic_tool_cursor_left,
            Tool.CURSOR_RIGHT to R.drawable.ic_tool_cursor_right,
            Tool.COPY to R.drawable.ic_tool_copy,
            Tool.CUT to R.drawable.ic_tool_cut,
            Tool.CLEAR_ALL to R.drawable.ic_tool_clear_all,
        )
        val TOOL_NAMES = mapOf(
            Tool.SETTINGS to R.string.tool_settings,
            Tool.CLIPBOARD to R.string.tool_clipboard,
            Tool.UNDO to R.string.tool_undo,
            Tool.REDO to R.string.tool_redo,
            Tool.SELECT_ALL to R.string.tool_select_all,
            Tool.CURSOR_LEFT to R.string.tool_cursor_left,
            Tool.CURSOR_RIGHT to R.string.tool_cursor_right,
            Tool.COPY to R.string.tool_copy,
            Tool.CUT to R.string.tool_cut,
            Tool.CLEAR_ALL to R.string.tool_clear_all,
        )
        val SWAPPING = setOf(Tool.CLIPBOARD, Tool.SELECT_ALL)
        val REPEATING = setOf(Tool.CURSOR_LEFT, Tool.CURSOR_RIGHT, Tool.UNDO, Tool.REDO)

        fun selectableBackground(context: Context, attribute: Int = android.R.attr.selectableItemBackground): Int {
            val value = TypedValue()
            context.theme.resolveAttribute(attribute, value, true)
            return value.resourceId
        }

        /** Acts when the finger goes down and repeats while it stays down, like Backspace. */
        @SuppressLint("ClickableViewAccessibility")
        fun repeatWhileHeld(view: View, action: () -> Unit) {
            val repeat = object : Runnable {
                override fun run() {
                    action()
                    view.postDelayed(this, REPEAT_INTERVAL_MS)
                }
            }
            view.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        action()
                        v.postDelayed(repeat, REPEAT_DELAY_MS)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        v.removeCallbacks(repeat)
                    }
                }
                true
            }
        }
    }
}
