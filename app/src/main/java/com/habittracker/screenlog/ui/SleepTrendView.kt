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
import com.habittracker.screenlog.data.EvaluatedSleepPoint
import com.habittracker.screenlog.data.SleepRhythmEvaluator
import com.habittracker.screenlog.data.SleepTier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

class SleepTrendView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var points: List<EvaluatedSleepPoint> = emptyList()
    private var referenceBedHour: Float = 0f

    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val zone = ZoneId.systemDefault()
    private val dateFmt = DateTimeFormatter.ofPattern("MM/dd")
    private val hmFmt = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)

    // Equal-interval cross-midnight axis: 20:00 (-4h) to 12:00 (+12h) = 16 hours total
    private val windowStartHours = -4f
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
    private val idealPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.sleep_ideal)
        style = Paint.Style.FILL
    }
    private val bufferPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.sleep_buffer)
        style = Paint.Style.FILL
    }
    private val warnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.sleep_warn)
        style = Paint.Style.FILL
    }
    private val gridDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.card_border)
        strokeWidth = 1f * dp
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(4f * dp, 4f * dp), 0f)
    }
    private val targetDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.target_line)
        strokeWidth = 1.4f * dp
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(5f * dp, 3f * dp), 0f)
    }

    private val rect = RectF()

    fun setData(data: List<EvaluatedSleepPoint>, targetBedHour: Float) {
        points = data
        referenceBedHour = targetBedHour
        requestLayout()
        invalidate()
    }

    private fun computeRowHeightPx(): Float {
        return if (points.size > 14) 24f * dp else 27f * dp
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val hasAny = points.any { it.estimate != null }
        val desiredHeight = if (!hasAny || points.isEmpty()) {
            (132f * dp).roundToInt()
        } else {
            val topAxisH = 22f * dp
            val bottomPad = 6f * dp
            (topAxisH + points.size * computeRowHeightPx() + bottomPad).roundToInt()
        }
        setMeasuredDimension(
            desiredWidth,
            resolveSize(desiredHeight, heightMeasureSpec)
        )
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
        val rightLabelW = 74f * dp
        val topAxisH = 22f * dp
        val chartLeft = leftLabelW
        val chartRight = w - rightLabelW
        val chartWidth = (chartRight - chartLeft).coerceAtLeast(1f)

        // Equal 4-hour intervals: 20:00, 00:00, 04:00, 08:00, 12:00 (zero overlap!)
        val ticks = listOf(
            -4f to "20:00",
            0f to "00:00",
            4f to "04:00",
            8f to "08:00",
            12f to "12:00"
        )
        for ((hr, text) in ticks) {
            val x = chartLeft + ((hr - windowStartHours) / windowSpanHours) * chartWidth
            canvas.drawText(text, x, 13f * dp, axisPaint)
            if (hr == 0f || hr == 8f) {
                canvas.drawLine(x, topAxisH, x, h - 4f * dp, gridDashPaint)
            }
        }

        // Draw active target bedtime dashed guide line
        val clampedRef = referenceBedHour.coerceIn(windowStartHours, windowEndHours)
        val refX = chartLeft + ((clampedRef - windowStartHours) / windowSpanHours) * chartWidth
        canvas.drawLine(refX, topAxisH, refX, h - 4f * dp, targetDashPaint)

        val rowH = computeRowHeightPx()
        val barH = (rowH * 0.48f).coerceIn(8f * dp, 12.5f * dp)
        val radius = barH / 2f

        for (i in points.indices) {
            val pt = points[i]
            val cy = topAxisH + rowH * i + rowH / 2f

            canvas.drawText(dateFmt.format(pt.date), 0f, cy + 3.8f * dp, labelPaint)

            rect.set(chartLeft, cy - barH / 2f, chartRight, cy + barH / 2f)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)

            val est = pt.estimate
            if (est != null) {
                val startHr = SleepRhythmEvaluator.toRelativeHour(est.sleepStartTime, pt.date, zone)
                val endHr = SleepRhythmEvaluator.toRelativeHour(est.wakeUpTime, pt.date, zone)
                val clampedStart = startHr.coerceIn(windowStartHours, windowEndHours)
                val clampedEnd = endHr.coerceIn(clampedStart + 0.25f, windowEndHours)

                val bx1 = chartLeft + ((clampedStart - windowStartHours) / windowSpanHours) * chartWidth
                val bx2 = chartLeft + ((clampedEnd - windowStartHours) / windowSpanHours) * chartWidth

                val paintToUse = when (pt.tier) {
                    SleepTier.IDEAL_GREEN -> idealPaint
                    SleepTier.BUFFER_BLUE -> bufferPaint
                    SleepTier.WARN_ORANGE -> warnPaint
                    null -> bufferPaint
                }
                rect.set(bx1, cy - barH / 2f, bx2, cy + barH / 2f)
                canvas.drawRoundRect(rect, radius, radius, paintToUse)

                val rangeLabel = "${hmFmt.format(Instant.ofEpochMilli(est.sleepStartTime))}–${hmFmt.format(Instant.ofEpochMilli(est.wakeUpTime))}"
                canvas.drawText(rangeLabel, w, cy + 3.5f * dp, valuePaint)
            } else {
                canvas.drawText("—", w, cy + 3.5f * dp, valuePaint)
            }
        }
    }
}
