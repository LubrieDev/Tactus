package dev.tactus.keyboard

import android.content.Context
import android.util.TypedValue

fun Context.dp(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

fun Context.sp(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

/** A rounded rectangle with a fill and, if given, a 1 px line: the shape of almost everything in Ordo. */
fun roundRect(context: Context, fill: Int, radiusDp: Float, line: Int? = null): android.graphics.drawable.GradientDrawable =
    android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = context.dp(radiusDp)
        setColor(context.getColor(fill))
        if (line != null) setStroke(context.dp(1f).toInt(), context.getColor(line))
    }
