package dev.tactus.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import dev.tactus.core.TextCounts
import java.text.NumberFormat

/**
 * The text counter that takes the place of the tools: tokens, words and characters, all of
 * it in Fluvent Serif.
 */
@SuppressLint("ViewConstructor")
class CounterRow(context: Context) : LinearLayout(context) {

    private val textColor = context.getColor(R.color.key_text)
    private val dimColor = context.getColor(R.color.text_dim)
    private val selectionColor = context.getColor(R.color.accent_text)

    private val cells = List(3) { Cell(context) }

    init {
        cells.forEach { addView(it.view, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)) }
        show(null, selection = false, partial = false)
    }

    /**
     * With no [counts] yet, dashes. A [selection] is counted apart and carries the accent;
     * with [partial] the app did not hand over the whole text, so the numbers are a minimum.
     */
    fun show(counts: TextCounts?, selection: Boolean, partial: Boolean) {
        val format = NumberFormat.getIntegerInstance(resources.configuration.locales[0])
        val values = listOf(counts?.tokens, counts?.words, counts?.characters)
        val names = listOf(R.plurals.count_tokens, R.plurals.count_words, R.plurals.count_characters)
        cells.forEachIndexed { index, cell ->
            val count = values[index]?.toInt()
            val number = count?.let { (if (partial) "≥" else "") + format.format(it) } ?: "—"
            var name = resources.getQuantityString(names[index], count ?: 0)
            if (selection) name = context.getString(R.string.count_selected, name)
            cell.value.text = number
            cell.value.setTextColor(if (selection) selectionColor else textColor)
            cell.name.text = name
            cell.view.contentDescription = "$number $name"
        }
    }

    private inner class Cell(context: Context) {
        val value = line(context, 17f, textColor)
        val name = line(context, 12f, dimColor)
        val view = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            isFocusable = true
            addView(value)
            addView(name)
        }

        private fun line(context: Context, size: Float, color: Int) = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            typeface = context.resources.getFont(R.font.fluvent_serif)
            setTextColor(color)
            includeFontPadding = false
            maxLines = 1
        }
    }
}
