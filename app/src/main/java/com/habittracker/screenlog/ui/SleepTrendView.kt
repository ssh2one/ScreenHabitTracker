package com.habittracker.screenlog.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.habittracker.screenlog.R
import com.habittracker.screenlog.data.SleepDayPoint
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class SleepTrendView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var points: List<SleepDayPoint> = emptyList()
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val zone = ZoneId.systemDefault()
    private val dateFmt = DateTimeFormatter.ofPattern("MM/dd")
    private val hmFmt = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)

    // Cross-midnight window: 21:00 (-3h) to 12:00 (+12h) = 15 hours total
    private val windowStartHours = -3f
    private val windowEndHours = 12f
    private val windowSpanHours = windowEndHours - windowStartHours

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = 11f * sp
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = 10f * sp
        textAlign = Paint.Align.RIGHT
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_tertiary)
        textSize = 10f * sp
        textAlign = Paint.Align.CENTER
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.sleep_bar_track)
        style = Paint.Style.FILL
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.sleep_bar)
        style = Paint.Style.FILL
    }
    private val lateBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.late_night)
        style = Paint.Style.FILL
    }
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.card_border)
        strokeWidth = 1f * dp
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(4f * dp, 4f * dp), 0f)
    }

    private val rect = RectF()

    fun setData(data: List<SleepDayPoint>) {
        points = data
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val hasAnySleep = points.any { it.estimate != null }
        if (points.isEmpty() || !hasAnySleep) {
            axisPaint.textSize = 12f * sp
            canvas.drawText(
                context.getString(R.string.chart_no_sleep_data),
                w / 2f,
                h / 2f,
                axisPaint
            )
            axisPaint.textSize = 10f * sp
            return
        }

        val leftLabelW = 42f * dp
        val rightLabelW = 72f * dp
        val topAxisH = 20f * dp
        val chartLeft = leftLabelW
        val chartRight = w - rightLabelW
        val chartWidth = (chartRight - chartLeft).coerceAtLeast(1f)

        // Draw top hour ticks: 22:00 (-2), 00:00 (0), 04:00 (4), 08:00 (8), 11:00 (11)
        val ticks = listOf(-2f to "22:00", 0f to "00:00", 4f to "04:00", 8f to "08:00", 11f to "11:00")
        for ((hr, text) in ticks) {
            val x = chartLeft + ((hr - windowStartHours) / windowSpanHours) * chartWidth
            canvas.drawText(text, x, 12f * dp, axisPaint)
            if (hr == 0f || hr == 8f) {
                canvas.drawLine(x, topAxisH, x, h - 4f * dp, dashPaint)
            }
        }

        val rows = points.size
        val availH = (h - topAxisH - 4f * dp).coerceAtLeast(1f)
        val rowH = availH / rows
        val barH = (rowH * 0.46f).coerceIn(8f * dp, 13f * dp)
        val radius = barH / 2f

        for (i in 0 until rows) {
            val pt = points[i]
            val cy = topAxisH + rowH * i + rowH / 2f

            // Date label on left
            canvas.drawText(dateFmt.format(pt.date), 0f, cy + 4f * dp, labelPaint)

            // Full row track
            rect.set(chartLeft, cy - barH / 2f, chartRight, cy + barH / 2f)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)

            val est = pt.estimate
            if (est != null) {
                val startHr = toRelativeHour(est.sleepStartTime, pt.date)
                val endHr = toRelativeHour(est.wakeUpTime, pt.date)
                val clampedStart = startHr.coerceIn(windowStartHours, windowEndHours)
                val clampedEnd = endHr.coerceIn(clampedStart + 0.25f, windowEndHours)

                val bx1 = chartLeft + ((clampedStart - windowStartHours) / windowSpanHours) * chartWidth
                val bx2 = chartLeft + ((clampedEnd - windowStartHours) / windowSpanHours) * chartWidth

                // Highlight late bedtime (after 01:00) in amber
                val paintToUse = if (startHr >= 1.0f) lateBarPaint else barPaint
                rect.set(bx1, cy - barH / 2f, bx2, cy + barH / 2f)
                canvas.drawRoundRect(rect, radius, radius, paintToUse)

                val rangeLabel = "${hmFmt.format(Instant.ofEpochMilli(est.sleepStartTime))}–${hmFmt.format(Instant.ofEpochMilli(est.wakeUpTime))}"
                canvas.drawText(rangeLabel, w, cy + 3.5f * dp, valuePaint)
            } else {
                canvas.drawText("—", w, cy + 3.5f * dp, valuePaint)
            }
        }
    }

    private fun toRelativeHour(epochMs: Long, targetDate: LocalDate): Float {
        val midnightMs = targetDate.atStartOfDay(zone).toInstant().toEpochMilli()
        return (epochMs - midnightMs) / 3600000f
    }
}
