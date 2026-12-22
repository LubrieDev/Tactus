package dev.tactus.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Ordo switch: 40 × 22 track, solid accent when on, 16 white knob that slides
 * in 150 ms. It is 48 tall so it is easy to tap.
 */
@SuppressLint("ViewConstructor")
class OrdoSwitch(context: Context) : View(context) {

    var onChange: ((Boolean) -> Unit)? = null

    var checked = false
        private set

    private var position = 0f
    private var animator: ValueAnimator? = null
    private val track = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackOff = context.getColor(R.color.field_hover)
    private val lineColor = context.getColor(R.color.key_border)
    private val accent = context.getColor(R.color.key_accent)
    private val knobShadow = 0x40000000
    private val w = context.dp(40f)
    private val h = context.dp(22f)
    private val knob = context.dp(16f)
    private val line = context.dp(1f)

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener { setChecked(!checked, animate = true, notify = true) }
    }

    fun setChecked(value: Boolean, animate: Boolean = false, notify: Boolean = false) {
        if (value == checked && animator == null) {
            position = if (value) 1f else 0f
            invalidate()
            return
        }
        checked = value
        animator?.cancel()
        val target = if (value) 1f else 0f
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            animator = ValueAnimator.ofFloat(position, target).apply {
                duration = 150L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    position = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            animator = null
            position = target
            invalidate()
        }
        if (notify) onChange?.invoke(value)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((w + context.dp(8f)).toInt(), context.dp(48f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val left = width - w
        val top = (height - h) / 2
        track.set(left, top, left + w, top + h)
        val radius = h / 2
        paint.style = Paint.Style.FILL
        paint.color = blend(trackOff, accent, position)
        canvas.drawRoundRect(track, radius, radius, paint)
        if (position < 1f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = line
            paint.color = lineColor
            paint.alpha = ((1f - position) * android.graphics.Color.alpha(lineColor)).toInt()
            track.inset(line / 2, line / 2)
            canvas.drawRoundRect(track, radius, radius, paint)
        }
        val inset = (h - knob) / 2
        val cx = left + inset + knob / 2 + (w - knob - 2 * inset) * position
        val cy = top + h / 2
        paint.style = Paint.Style.FILL
        paint.color = knobShadow
        canvas.drawCircle(cx, cy + line, knob / 2, paint)
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(cx, cy, knob / 2, paint)
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.45f
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.Switch::class.java.name
        info.isCheckable = true
        info.isChecked = checked
    }

    private fun blend(from: Int, to: Int, t: Float): Int {
        fun ch(shift: Int) = (((from shr shift) and 0xFF) + (((to shr shift) and 0xFF) - ((from shr shift) and 0xFF)) * t).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/**
 * Ordo segmented control: field track with radius 11 and padding 3; the chosen option
 * has the selected surface and a 1 px line, the rest stays at 50 %.
 */
@SuppressLint("ViewConstructor")
class OrdoSegmented(context: Context, labels: List<String>) : LinearLayout(context) {

    var onSelect: ((Int) -> Unit)? = null

    var selected = 0
        private set

    private val options: List<TextView>
    private val medium = context.resources.getFont(R.font.fluvent_sans_medium)

    init {
        orientation = HORIZONTAL
        val pad = context.dp(3f).toInt()
        setPadding(pad, pad, pad, pad)
        background = roundRect(context, R.color.field_bg, 11f, R.color.key_border)
        options = labels.mapIndexed { index, label ->
            TextView(context).apply {
                text = label
                typeface = medium
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(context.getColor(R.color.key_text))
                gravity = Gravity.CENTER
                setOnClickListener {
                    if (index != selected) {
                        select(index)
                        onSelect?.invoke(index)
                    }
                }
            }
        }
        options.forEachIndexed { index, view ->
            addView(
                view,
                LayoutParams(0, context.dp(34f).toInt(), 1f).apply { if (index > 0) marginStart = pad },
            )
        }
        select(0)
    }

    fun select(index: Int) {
        selected = index
        options.forEachIndexed { i, view ->
            val on = i == index
            view.background = if (on) roundRect(context, R.color.popup_bg, 8f, R.color.key_border) else null
            view.alpha = if (on) 1f else 0.5f
            view.isSelected = on
        }
    }
}
