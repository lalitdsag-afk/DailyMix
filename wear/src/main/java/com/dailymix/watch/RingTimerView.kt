package com.dailymix.watch

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Edge-hugging anti-aliased circular progress ring designed for round AMOLED Wear OS displays.
 */
class RingTimerView(context: Context) : View(context) {

    private var progress: Float = 1f
    private var ringColor: Int = Color.parseColor("#14B8A6")
    private var overallProgress: Float = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(6.5f)
        color = Color.parseColor("#1E293B")
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(6.5f)
        color = ringColor
    }

    private val outerTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
        color = Color.parseColor("#1F2937")
    }

    private val outerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(2.2f)
        color = Color.parseColor("#64748B")
    }

    private val innerRect = RectF()
    private val outerRect = RectF()

    fun setState(segmentFractionRemaining: Float, totalFractionDone: Float, colorHex: String) {
        progress = segmentFractionRemaining.coerceIn(0f, 1f)
        overallProgress = totalFractionDone.coerceIn(0f, 1f)
        ringColor = Color.parseColor(colorHex)
        arcPaint.color = ringColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val size = minOf(w, h)
        val cx = w / 2f
        val cy = h / 2f

        val outerInset = dp(3.5f)
        outerRect.set(
            cx - size / 2f + outerInset,
            cy - size / 2f + outerInset,
            cx + size / 2f - outerInset,
            cy + size / 2f - outerInset
        )
        canvas.drawArc(outerRect, 0f, 360f, false, outerTrackPaint)
        canvas.drawArc(outerRect, -90f, 360f * overallProgress, false, outerArcPaint)

        val innerInset = dp(11.5f)
        innerRect.set(
            cx - size / 2f + innerInset,
            cy - size / 2f + innerInset,
            cx + size / 2f - innerInset,
            cy + size / 2f - innerInset
        )
        canvas.drawArc(innerRect, 0f, 360f, false, trackPaint)
        canvas.drawArc(innerRect, -90f, 360f * progress, false, arcPaint)
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
