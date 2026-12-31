package com.fluxalas.mobilecamtoobs.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/**
 * Tactile vertical glass ruler slider inspired by Halide Mark II / Blackmagic Camera.
 * Supports discrete EV (-12..+12) or Zoom (1.0x..5.0x) with CLOCK_TICK haptics.
 */
class RulerSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val bgRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB8101A2C.toInt()
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x26FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x709FB0C7
        strokeWidth = 1.2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC2AE78.toInt()
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFEDF2F8.toInt()
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics
        )
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }

    var minValue: Int = -12
    var maxValue: Int = 12
    var value: Int = 0
        private set
    private var cachedValueText: String = "0"
    var title: String = "EV"
    var valueFormatter: ((Int) -> String)? = null
    var onValueChanged: ((Int) -> Unit)? = null
    var onGestureFinished: (() -> Unit)? = null

    fun configure(
        title: String,
        min: Int,
        max: Int,
        current: Int,
        formatter: (Int) -> String
    ) {
        this.title = title
        this.minValue = min
        this.maxValue = max
        this.value = current.coerceIn(min, max)
        this.valueFormatter = formatter
        this.cachedValueText = formatter.invoke(this.value)
        invalidate()
    }

    fun setCurrentValue(newValue: Int) {
        val clamped = newValue.coerceIn(minValue, maxValue)
        if (clamped != value) {
            value = clamped
            cachedValueText = valueFormatter?.invoke(clamped) ?: clamped.toString()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 1f * density
        bgRect.set(pad, pad, w - pad, h - pad)
        val rad = 18f * density
        canvas.drawRoundRect(bgRect, rad, rad, bgPaint)
        canvas.drawRoundRect(bgRect, rad, rad, borderPaint)

        // Header label & cached value readout (zero allocation in onDraw)
        canvas.drawText(title, w / 2f, 20f * density, labelPaint)
        canvas.drawText(cachedValueText, w / 2f, h - 10f * density, labelPaint)

        val trackTop = 34f * density
        val trackBottom = h - 30f * density
        val span = (maxValue - minValue).coerceAtLeast(1)
        val stepCount = minOf(span, 24)

        for (i in 0..stepCount) {
            val frac = i.toFloat() / stepCount.toFloat()
            val y = trackBottom - frac * (trackBottom - trackTop)
            val isMajor = (i % 4 == 0) || i == stepCount / 2
            val halfLen = if (isMajor) 12f * density else 7f * density
            tickPaint.color = if (isMajor) 0xB8EDF2F8.toInt() else 0x559FB0C7
            canvas.drawLine(w / 2f - halfLen, y, w / 2f + halfLen, y, tickPaint)
        }

        // Active marker
        val curFrac = (value - minValue).toFloat() / span.toFloat()
        val markerY = trackBottom - curFrac * (trackBottom - trackTop)
        canvas.drawLine(8f * density, markerY, w - 8f * density, markerY, activePaint)
        canvas.drawCircle(w / 2f, markerY, 4f * density, activePaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val trackTop = 34f * density
        val trackBottom = height.toFloat() - 30f * density
        if (trackBottom <= trackTop) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val frac = ((trackBottom - event.y) / (trackBottom - trackTop)).coerceIn(0f, 1f)
                val next = (minValue + frac * (maxValue - minValue)).roundToInt().coerceIn(minValue, maxValue)
                if (next != value) {
                    value = next
                    cachedValueText = valueFormatter?.invoke(value) ?: value.toString()
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    invalidate()
                    onValueChanged?.invoke(value)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                onGestureFinished?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
