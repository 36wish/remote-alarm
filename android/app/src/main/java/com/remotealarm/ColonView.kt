package com.remotealarm

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View

/**
 * The ":" between the hour and minute boxes, drawn as two dots so it can be centred exactly on the
 * digits' middle. A text ":" sits low in its line, and lower still with a larger font size.
 */
class ColonView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val tv = TypedValue()
        color = if (context.theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurface, tv, true)) tv.data
        else 0xFF1D1B20.toInt()
    }

    /** Middle of the digits, in this view's coordinates. Negative means the middle of the view. */
    var centerY: Float = -1f
        set(value) { if (field != value) { field = value; invalidate() } }

    /** Height of a digit in px; the dots' size and spacing follow it. */
    var digitHeight: Float = 0f
        set(value) { if (field != value) { field = value; invalidate() } }

    /** For tests: where the middle of the two dots is drawn. */
    val dotsCenterY: Float get() = if (centerY >= 0f) centerY else height / 2f

    val dotRadius: Float get() = digitHeight * 0.085f
    val dotSpacing: Float get() = digitHeight * 0.56f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        if (digitHeight <= 0f) return
        val cx = width / 2f
        val cy = dotsCenterY
        canvas.drawCircle(cx, cy - dotSpacing / 2, dotRadius, paint)
        canvas.drawCircle(cx, cy + dotSpacing / 2, dotRadius, paint)
    }
}
