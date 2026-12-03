package com.habittracker.screenlog.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.habittracker.screenlog.R

class HourlyHeatmapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var hourlyMs: LongArray = LongArray(24)
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.sleep_bar_track)
        style = Paint.Style.FILL
    }
    private val lowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.heat_low)
        style = Paint.Style.FILL
    }
    private val midPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.heat_mid)
        style = Paint.Style.FILL
    }
    private val highPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.heat_high)
        style = Paint.Style.FILL
    }
    private val latePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.late_night)
        style = Paint.Style.FILL
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_tertiary)
        textSize = 10f * sp
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    fun setData(data: LongArray) {
        hourlyMs = if (data.size == 24) data.copyOf() else LongArray(24)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val bottomAxisH = 20f * dp
        val topPad = 8f * dp
        val chartH = (h - bottomAxisH - topPad).coerceAtLeast(1f)
        val slotW = w / 24f
        val barW = (slotW * 0.64f).coerceAtLeast(4f * dp)
        val radius = barW / 2f

        val maxVal = (hourlyMs.maxOrNull() ?: 0L).coerceAtLeast(15L * 60 * 1000)

        for (hour in 0 until 24) {
            val cx = slotW * hour + slotW / 2f
            val left = cx - barW / 2f
            val right = cx + barW / 2f

            // Background slot
            rect.set(left, topPad, right, topPad + chartH)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)

            val ms = hourlyMs[hour]
            if (ms > 0L) {
                val ratio = (ms.toFloat() / maxVal.toFloat()).coerceIn(0.08f, 1f)
                val barTop = topPad + chartH * (1f - ratio)
                val paint = when {
                    hour in 0..4 -> latePaint
                    ratio >= 0.65f -> highPaint
                    ratio >= 0.30f -> midPaint
                    else -> lowPaint
                }
                rect.set(left, barTop, right, topPad + chartH)
                canvas.drawRoundRect(rect, radius, radius, paint)
            }

            if (hour % 4 == 0 || hour == 23) {
                canvas.drawText(String.format("%02d", hour), cx, h - 3f * dp, axisPaint)
            }
        }
    }
}
