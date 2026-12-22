package dev.tactus.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Takes the place of the keys, like the clipboard does: the categories along the top, the emoji
 * in a grid, and “ABC” and delete at the ends so the keys can be reached without closing it.
 * Only offered when the user turns emoji on.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class EmojiPanel(context: Context) : LinearLayout(context) {

    var onPick: ((String) -> Unit)? = null
    var onBackspace: (() -> Unit)? = null
    var onClose: (() -> Unit)? = null

    private val textColor = context.getColor(R.color.key_text)
    private val dimColor = context.getColor(R.color.text_dim)
    private val regular = context.resources.getFont(R.font.fluvent_sans_regular)
    private val medium = context.resources.getFont(R.font.fluvent_sans_medium)
    private val headerHeight = context.dp(40f).toInt()
    private val cellHeight = context.dp(42f).toInt()

    /** What the phone's font can draw, per category; filled the first time it is needed. */
    private val drawable = HashMap<Int, List<String>>()
    private val probe = Paint()

    // Before the grid: its adapter reads the list as soon as it is set.
    /** The recent ones are the first tab; the categories follow. */
    private var selected = 0
    private var items: List<String> = emptyList()

    private val tabs = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val tabViews = mutableListOf<TextView>()
    private val adapter = Cells()
    private val grid = GridView(context).apply {
        numColumns = COLUMNS
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        isVerticalScrollBarEnabled = false
        selector = android.graphics.drawable.ColorDrawable(0)
        adapter = this@EmojiPanel.adapter
        setOnItemClickListener { _, _, position, _ -> pick(this@EmojiPanel.adapter.getItem(position)) }
    }
    private val empty = TextView(context).apply {
        text = context.getString(R.string.emoji_recent_empty)
        typeface = regular
        setTextColor(dimColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
    }

    /** Only on the recent tab, and only when there is something to clear. */
    private val clear = TextView(context).apply {
        text = context.getString(R.string.emoji_clear_recent)
        typeface = medium
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        gravity = Gravity.CENTER
        val pad = context.dp(14f).toInt()
        setPadding(pad, 0, pad, 0)
        background = roundRect(context, R.color.accent_tint, 18f)
        setOnClickListener { clearRecents() }
    }

    private val repeatBackspace = object : Runnable {
        override fun run() {
            onBackspace?.invoke()
            postDelayed(this, REPEAT_MS)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.keyboard_bg))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = context.getString(R.string.emoji_back)
                typeface = medium
                setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setBackgroundResource(selectable(context))
                setOnClickListener { onClose?.invoke() }
            },
            LayoutParams(context.dp(56f).toInt(), headerHeight),
        )
        header.addView(
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(tabs)
            },
            LayoutParams(0, headerHeight, 1f),
        )
        header.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_key_backspace)
                setColorFilter(textColor)
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = context.getString(R.string.emoji_delete)
                setBackgroundResource(selectable(context))
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            view.isPressed = true
                            onBackspace?.invoke()
                            postDelayed(repeatBackspace, REPEAT_DELAY_MS)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            view.isPressed = false
                            removeCallbacks(repeatBackspace)
                        }
                    }
                    true
                }
            },
            LayoutParams(context.dp(56f).toInt(), headerHeight),
        )
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, headerHeight))

        val recent = Tab(RECENT_ICON, context.getString(R.string.emoji_recent), 0)
        tabViews += recent
        tabs.addView(recent)
        EmojiData.categories.forEachIndexed { index, category ->
            val tab = Tab(category.icon, context.getString(category.nameRes), index + 1)
            tabViews += tab
            tabs.addView(tab)
        }

        val body = FrameLayout(context)
        body.addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        body.addView(empty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        body.addView(
            clear,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, context.dp(36f).toInt(), Gravity.BOTTOM or Gravity.END)
                .apply { setMargins(0, 0, context.dp(12f).toInt(), context.dp(10f).toInt()) },
        )
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** Called each time it opens: the recent ones may have changed, and they come first if there are any. */
    fun open() {
        select(if (recents().isEmpty()) 1 else 0)
    }

    private fun select(index: Int) {
        selected = index
        tabViews.forEachIndexed { i, tab ->
            tab.background = if (i == index) roundRect(context, R.color.accent_tint, 8f) else null
        }
        items = if (index == 0) recents() else category(index - 1)
        adapter.notifyDataSetChanged()
        grid.setSelection(0)
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        clear.visibility = if (index == 0 && items.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun clearRecents() {
        context.prefs().edit().remove(Settings.RECENT_EMOJIS).apply()
        select(0)
    }

    private fun category(index: Int) = drawable.getOrPut(index) {
        EmojiData.categories[index].all.filter(probe::hasGlyph)
    }

    private fun recents(): List<String> =
        context.prefs().getString(Settings.RECENT_EMOJIS, null)
            ?.split(' ')?.filter { it.isNotEmpty() && probe.hasGlyph(it) }.orEmpty()

    private fun pick(emoji: String) {
        val list = (listOf(emoji) + recents().filter { it != emoji }).take(MAX_RECENT)
        context.prefs().edit().putString(Settings.RECENT_EMOJIS, list.joinToString(" ")).apply()
        onPick?.invoke(emoji)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE) removeCallbacks(repeatBackspace)
    }

    private inner class Tab(icon: String, description: String, index: Int) : TextView(context) {
        init {
            text = icon
            contentDescription = description
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setOnClickListener { select(index) }
            layoutParams = LayoutParams(context.dp(44f).toInt(), headerHeight)
        }
    }

    private inner class Cells : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            ((convertView as? TextView) ?: TextView(context).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                layoutParams = AbsListViewParams(cellHeight)
                setBackgroundResource(selectable(context))
            }).also { it.text = items[position] }
    }

    @Suppress("FunctionName")
    private fun AbsListViewParams(height: Int) =
        android.widget.AbsListView.LayoutParams(android.widget.AbsListView.LayoutParams.MATCH_PARENT, height)

    private companion object {
        const val COLUMNS = 8
        const val MAX_RECENT = 32
        const val RECENT_ICON = "🕘"
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_MS = 50L

        fun selectable(context: Context): Int {
            val value = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
            return value.resourceId
        }
    }
}
