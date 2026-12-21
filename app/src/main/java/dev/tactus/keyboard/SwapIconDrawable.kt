package dev.tactus.keyboard

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.animation.DecelerateInterpolator

/**
 * An icon that turns and transforms into another (Ordo's `swap` gesture, 220 ms): the original
 * turns a quarter while it shrinks and fades, and the new one arrives turning from the other
 * side. It lets a tool turn into its ×, the cancel one.
 */
class SwapIconDrawable(private val from: Drawable, private val to: Drawable) : Drawable() {

    private var progress = 0f
    private var animator: ValueAnimator? = null

    var swapped = false
        private set

    fun setSwapped(value: Boolean, animate: Boolean) {
        if (value == swapped) return
        swapped = value
        val target = if (value) 1f else 0f
        animator?.cancel()
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            progress = target
            invalidateSelf()
            return
        }
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidateSelf()
            }
            start()
        }
    }

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        layer(canvas, from, 1f - progress, ROTATION * progress, cx, cy)
        layer(canvas, to, progress, -ROTATION * (1f - progress), cx, cy)
    }

    private fun layer(canvas: Canvas, icon: Drawable, visible: Float, degrees: Float, cx: Float, cy: Float) {
        if (visible <= 0f) return
        val scale = MIN_SCALE + (1f - MIN_SCALE) * visible
        val saved = canvas.save()
        canvas.rotate(degrees, cx, cy)
        canvas.scale(scale, scale, cx, cy)
        icon.alpha = (255 * visible).toInt()
        icon.draw(canvas)
        canvas.restoreToCount(saved)
    }

    override fun onBoundsChange(bounds: Rect) {
        from.bounds = bounds
        to.bounds = bounds
    }

    override fun getIntrinsicWidth() = maxOf(from.intrinsicWidth, to.intrinsicWidth)
    override fun getIntrinsicHeight() = maxOf(from.intrinsicHeight, to.intrinsicHeight)

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) {
        from.colorFilter = colorFilter
        to.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val DURATION_MS = 220L
        const val ROTATION = 90f
        const val MIN_SCALE = 0.6f
    }
}
