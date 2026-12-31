package com.fluxalas.mobilecamtoobs.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

/**
 * Zero-allocation overlay drawing:
 * - Tally Border (Idle=off, Waiting=gold #C2AE78, Live=green #2F9E66, Alert=red #D9534F)
 * - 3x3 Rule-of-Thirds grid + top-third Eye-Level ticks
 * - Horizon Level bar (accelerometer roll angle)
 * - Left-edge thin Audio VU meter (shown only when mic streaming is active)
 */
class FramingOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class TallyState {
        IDLE,
        WAITING,
        LIVE,
        ALERT
    }

    private val density = resources.displayMetrics.density

    private val tallyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x42EDF2F8
    }

    private val eyeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        color = 0x78C2AE78
    }

    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val vuTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x55000000
    }

    private val vuFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val tallyRect = RectF()
    private val vuRect = RectF()

    var tallyState: TallyState = TallyState.IDLE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var showGrid: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var showHorizon: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var horizonAngleDeg: Float = 0f
        set(value) {
            val clamped = value.coerceIn(-45f, 45f)
            if (abs(field - clamped) >= 0.6f) {
                field = clamped
                if (showHorizon && isShown) invalidate()
            }
        }

    var showVuMeter: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (isShown) invalidate()
            }
        }

    var safeLeftInsetPx: Int = 0
        set(value) {
            if (field != value) {
                field = value
                if (showVuMeter && isShown) invalidate()
            }
        }

    var audioLevel: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (abs(field - clamped) >= 0.02f || (clamped == 0f && field > 0f)) {
                field = clamped
                if (showVuMeter && isShown) invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. 3x3 Rule-of-Thirds Grid + Eye-Level line
        if (showGrid) {
            val x1 = w / 3f
            val x2 = w * 2f / 3f
            val y1 = h / 3f
            val y2 = h * 2f / 3f
            canvas.drawLine(x1, 0f, x1, h, gridPaint)
            canvas.drawLine(x2, 0f, x2, h, gridPaint)
            canvas.drawLine(0f, y2, w, y2, gridPaint)
            // Top-third line highlighted gently as Instructor Eye-Level Guide
            canvas.drawLine(0f, y1, w, y1, eyeLinePaint)
            val tick = 10f * density
            canvas.drawLine(w / 2f, y1 - tick, w / 2f, y1 + tick, eyeLinePaint)
        }

        // 2. Horizon Level bar
        if (showHorizon) {
            val cx = w / 2f
            val cy = h / 2f
            val halfSpan = minOf(w, h) * 0.16f
            val level = abs(horizonAngleDeg) <= 1.2f
            horizonPaint.color = if (level) 0xCC2F9E66.toInt() else 0xB8EDF2F8.toInt()
            canvas.save()
            canvas.rotate(horizonAngleDeg.coerceIn(-45f, 45f), cx, cy)
            canvas.drawLine(cx - halfSpan, cy, cx - halfSpan * 0.25f, cy, horizonPaint)
            canvas.drawLine(cx + halfSpan * 0.25f, cy, cx + halfSpan, cy, horizonPaint)
            canvas.drawCircle(cx, cy, 3f * density, horizonPaint)
            canvas.restore()
        }

        // 3. Thin left-edge Audio VU Meter
        if (showVuMeter) {
            val barW = 5f * density
            val left = safeLeftInsetPx + 12f * density
            val top = h * 0.24f
            val bottom = h * 0.76f
            val radius = barW / 2f
            vuRect.set(left, top, left + barW, bottom)
            canvas.drawRoundRect(vuRect, radius, radius, vuTrackPaint)

            val fillTop = bottom - (bottom - top) * audioLevel
            vuFillPaint.color = when {
                audioLevel >= 0.92f -> 0xFFD9534F.toInt()
                audioLevel >= 0.72f -> 0xFFC2AE78.toInt()
                else -> 0xFF2F9E66.toInt()
            }
            vuRect.set(left, fillTop, left + barW, bottom)
            canvas.drawRoundRect(vuRect, radius, radius, vuFillPaint)
        }

        // 4. Tally Border around frame edge
        val tallyColor = when (tallyState) {
            TallyState.IDLE -> 0
            TallyState.WAITING -> 0xD0C2AE78.toInt()
            TallyState.LIVE -> 0xE62F9E66.toInt()
            TallyState.ALERT -> 0xE6D9534F.toInt()
        }
        if (tallyColor != 0) {
            val inset = tallyPaint.strokeWidth / 2f
            tallyRect.set(inset, inset, w - inset, h - inset)
            tallyPaint.color = tallyColor
            canvas.drawRect(tallyRect, tallyPaint)
        }
    }
}
