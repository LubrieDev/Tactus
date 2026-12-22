package dev.tactus.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Takes the place of the keys: what was copied recently, in a two-column grid,
 * to paste it with one tap. It closes with the × its toolbar button turns into.
 */
@SuppressLint("ViewConstructor")
class ClipboardPanel(context: Context) : LinearLayout(context) {

    var onPaste: ((Clip) -> Unit)? = null
    var onRemove: ((Clip) -> Unit)? = null
    var onClear: (() -> Unit)? = null

    private val textColor = context.getColor(R.color.key_text)
    private val dimColor = context.getColor(R.color.text_dim)
    private val accentText = context.getColor(R.color.accent_text)
    private val regular = context.resources.getFont(R.font.fluvent_sans_regular)
    private val medium = context.resources.getFont(R.font.fluvent_sans_medium)
    private val corner = context.dp(12f)
    private val hairline = context.dp(1f).toInt()
    private val gap = context.dp(6f).toInt()
    private val tileHeight = context.dp(76f).toInt()

    private val grid = LinearLayout(context).apply { orientation = VERTICAL }
    private val empty = TextView(context).apply {
        text = context.getString(R.string.clipboard_empty)
        typeface = regular
        setTextColor(dimColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
    }
    private val hint = TextView(context).apply {
        text = context.getString(R.string.clipboard_remove_hint)
        typeface = regular
        setTextColor(dimColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val clearButton = TextView(context).apply {
        text = context.getString(R.string.clipboard_clear)
        typeface = medium
        setTextColor(accentText)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        val pad = context.dp(12f).toInt()
        setPadding(pad, 0, pad, 0)
        setBackgroundResource(selectable(context))
        setOnClickListener { onClear?.invoke() }
    }

    /** The card that, after a long press, waits for a tap to be removed. */
    private var armed: Tile? = null
    private val disarm = Runnable { armed?.setArmed(false); armed = null }

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.keyboard_bg))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val side = context.dp(10f).toInt()
            setPadding(side, 0, side / 2, 0)
        }
        header.addView(
            TextView(context).apply {
                text = context.getString(R.string.tool_clipboard)
                typeface = medium
                setTextColor(dimColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            },
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        header.addView(
            hint,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = context.dp(8f).toInt() },
        )
        header.addView(clearButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(36f).toInt()))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val body = FrameLayout(context)
        body.addView(
            ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                addView(grid)
            },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        body.addView(empty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        body.setPadding(gap / 2, 0, gap / 2, 0)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun show(items: List<Clip>) {
        removeCallbacks(disarm)
        armed = null
        grid.removeAllViews()
        items.chunked(COLUMNS).forEach { pair ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            repeat(COLUMNS) { column ->
                val cell = pair.getOrNull(column)?.let { Tile(it) } ?: View(context)
                row.addView(
                    cell,
                    LayoutParams(0, tileHeight, 1f).apply { setMargins(gap / 2, gap / 2, gap / 2, gap / 2) },
                )
            }
            grid.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        clearButton.visibility = if (items.isEmpty()) View.INVISIBLE else View.VISIBLE
        hint.visibility = if (items.isEmpty()) View.INVISIBLE else View.VISIBLE
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) {
            removeCallbacks(disarm)
            disarm.run()
        }
    }

    /**
     * An Ordo card: key background, 1 px line and radius 12, no shadow. A tap pastes;
     * a long press marks it with the accent and shows “Remove”, and one more tap removes it.
     * A copied image shows as a thumbnail that fills the card.
     */
    private inner class Tile(private val clip: Clip) : FrameLayout(context) {
        private val label = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            val pad = context.dp(10f).toInt()
            setPadding(pad, pad, pad, pad)
        }
        private val picture = (clip as? Clip.Image)?.let { image ->
            ImageView(context).apply {
                setImageBitmap(image.thumb)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = context.getString(R.string.clipboard_image)
            }
        }
        private val preview = (clip as? Clip.Text)?.text?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
        private var isArmed = false

        init {
            picture?.let { addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            // The picture follows the card's rounded corners.
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, corner)
            }
            setArmed(false)
            setOnClickListener {
                if (isArmed) {
                    this@ClipboardPanel.removeCallbacks(disarm)
                    armed = null
                    onRemove?.invoke(clip)
                } else {
                    this@ClipboardPanel.removeCallbacks(disarm)
                    disarm.run()
                    onPaste?.invoke(clip)
                }
            }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (armed !== this) disarm.run()
                setArmed(true)
                armed = this
                this@ClipboardPanel.removeCallbacks(disarm)
                this@ClipboardPanel.postDelayed(disarm, ARMED_MS)
                true
            }
        }

        fun setArmed(value: Boolean) {
            isArmed = value
            background = tileBackground(value)
            picture?.visibility = if (value) View.INVISIBLE else View.VISIBLE
            label.text = if (value) context.getString(R.string.clipboard_remove) else preview
            label.typeface = if (value) medium else regular
            label.setTextColor(if (value) accentText else textColor)
            label.gravity = if (value) Gravity.CENTER else Gravity.TOP or Gravity.START
        }
    }

    private fun tileBackground(armed: Boolean): LayerDrawable {
        val shape = GradientDrawable().apply {
            cornerRadius = corner
            setColor(context.getColor(if (armed) R.color.accent_tint else R.color.key_bg))
            setStroke(hairline, context.getColor(if (armed) R.color.key_accent else R.color.key_border))
        }
        val mask = GradientDrawable().apply {
            cornerRadius = corner
            setColor(0xFFFFFFFF.toInt())
        }
        val ripple = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.key_pressed_overlay)), null, mask)
        return LayerDrawable(arrayOf(shape, ripple))
    }

    private companion object {
        const val COLUMNS = 2
        /** If not confirmed, the marked card goes back to normal. */
        const val ARMED_MS = 4000L

        fun selectable(context: Context): Int {
            val value = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
            return value.resourceId
        }
    }
}
