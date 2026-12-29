package com.remotealarm

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The round clock face under the time boxes. Shows hours (12 marks, plus an inner ring of 13-23 and 00 on
 * 24-hour phones) or minutes (marks every 5, any minute can be picked by dragging). Tapping or dragging
 * reports the new value through [listener].
 */
class ClockFaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Mode { HOUR, MINUTE }

    /** value: 0-23 for hours, 0-59 for minutes. finished is true when the finger lifts. */
    fun interface Listener {
        fun onPicked(mode: Mode, value: Int, finished: Boolean)
    }

    var listener: Listener? = null

    var mode: Mode = Mode.HOUR
        set(value) { field = value; updateDescription(); invalidate() }

    var is24Hour: Boolean = false
        set(value) { field = value; invalidate() }

    /** 0-23 */
    var hour: Int = 7
        set(value) { field = value.mod(24); updateDescription(); invalidate() }

    /** 0-59 */
    var minute: Int = 0
        set(value) { field = value.mod(60); updateDescription(); invalidate() }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val faceColor = ContextCompat.getColor(context, R.color.clock_face)
    private val textColor = ContextCompat.getColor(context, R.color.clock_text)
    private val selectedTextColor = ContextCompat.getColor(context, R.color.clock_text_selected)
    private val brand = ContextCompat.getColor(context, R.color.brand)

    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = faceColor }
    private val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = brand; strokeWidth = dp(2f) }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = brand }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    private val preferredSize = dp(224f)

    init {
        isClickable = true
        isFocusable = true
        updateDescription()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = resolveSize(preferredSize.roundToInt(), widthMeasureSpec)
        val h = resolveSize(preferredSize.roundToInt(), heightMeasureSpec)
        val s = min(w, h)
        setMeasuredDimension(s, s)
    }

    // Sizes scale with the view so it still works if a small screen squeezes it.
    private val scale get() = width / preferredSize
    private val outerRadius get() = dp(90f) * scale
    private val innerRadius get() = dp(58f) * scale
    private val selectorRadius get() = dp(20f) * scale

    private data class Mark(val value: Int, val text: String, val index: Int, val inner: Boolean)

    private fun marks(): List<Mark> = when (mode) {
        Mode.MINUTE -> (0 until 12).map { Mark(it * 5, "%02d".format(it * 5), it, false) }
        Mode.HOUR -> {
            val outer = (0 until 12).map { i -> Mark(if (i == 0) 12 else i, (if (i == 0) 12 else i).toString(), i, false) }
            if (!is24Hour) outer
            else outer + (0 until 12).map { i -> val v = if (i == 0) 0 else i + 12; Mark(v, if (v == 0) "00" else v.toString(), i, true) }
        }
    }

    /** Where the hand points: index on a 60-step dial (hours use steps of 5), and whether it's the inner ring. */
    private fun handPosition(): Pair<Float, Boolean> = when (mode) {
        Mode.MINUTE -> minute.toFloat() to false
        Mode.HOUR -> {
            val h12 = hour % 12
            val inner = is24Hour && (hour == 0 || hour > 12)
            (h12 * 5f) to inner
        }
    }

    private fun selectedMark(m: Mark): Boolean = when (mode) {
        Mode.MINUTE -> m.value == minute
        Mode.HOUR -> if (is24Hour) m.value == hour else m.value % 12 == hour % 12
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, min(cx, cy), facePaint)

        val (step, inner) = handPosition()
        val angle = Math.toRadians(step * 6.0)
        val r = if (inner) innerRadius else outerRadius
        val hx = cx + (r * sin(angle)).toFloat()
        val hy = cy - (r * cos(angle)).toFloat()
        canvas.drawLine(cx, cy, hx, hy, handPaint)
        canvas.drawCircle(cx, cy, dp(3f) * scale, dotPaint)
        canvas.drawCircle(hx, hy, selectorRadius, dotPaint)

        for (m in marks()) {
            val a = Math.toRadians(m.index * 30.0)
            val mr = if (m.inner) innerRadius else outerRadius
            val x = cx + (mr * sin(a)).toFloat()
            val y = cy - (mr * cos(a)).toFloat()
            textPaint.textSize = sp(if (m.inner) 14f else 16f) * scale
            textPaint.color = if (selectedMark(m)) selectedTextColor else textColor
            val baseline = y - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(m.text, x, baseline, textPaint)
        }
        // A minute between the marks gets a small dot in the selector, as on Android's own clock.
        if (mode == Mode.MINUTE && minute % 5 != 0) {
            canvas.drawCircle(hx, hy, dp(2f) * scale, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = selectedTextColor })
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
                val finished = event.actionMasked == MotionEvent.ACTION_UP
                pick(event.x, event.y, finished)
                if (finished) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    /** Sets the value under (x, y) as if the user touched it. Public so tests can drive it. */
    fun pick(x: Float, y: Float, finished: Boolean) {
        val dx = x - width / 2f
        val dy = y - height / 2f
        var deg = Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble()))
        if (deg < 0) deg += 360.0
        val distance = hypot(dx, dy)
        when (mode) {
            Mode.MINUTE -> {
                minute = (deg / 6.0).roundToInt() % 60
                listener?.onPicked(mode, minute, finished)
            }
            Mode.HOUR -> {
                val h12 = (deg / 30.0).roundToInt() % 12
                val inner = is24Hour && distance < (innerRadius + outerRadius) / 2
                hour = when {
                    is24Hour && inner -> if (h12 == 0) 0 else h12 + 12
                    is24Hour -> if (h12 == 0) 12 else h12
                    else -> h12 + if (hour >= 12) 12 else 0 // keep AM/PM as it is
                }
                listener?.onPicked(mode, hour, finished)
            }
        }
    }

    private fun updateDescription() {
        contentDescription = when (mode) {
            Mode.HOUR -> context.getString(R.string.clock_hour_description, hour)
            Mode.MINUTE -> context.getString(R.string.clock_minute_description, minute)
        }
    }
}
