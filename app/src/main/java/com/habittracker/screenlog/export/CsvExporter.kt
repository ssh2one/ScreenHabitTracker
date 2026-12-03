package com.habittracker.screenlog.export

import android.content.Context
import com.habittracker.screenlog.R
import com.habittracker.screenlog.data.DailyReport
import com.habittracker.screenlog.data.formatDuration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object CsvExporter {

    private const val UTF8_BOM = "\uFEFF"
    private val dateTimeFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(ZoneId.systemDefault())
    private val shortDateTimeFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())

    fun exportTimelineCsv(context: Context, reports: List<DailyReport>): String {
        val sb = StringBuilder()
        sb.append(UTF8_BOM)
        val isZh = context.resources.configuration.locales[0].language == "zh"
        if (isZh) {
            sb.appendLine("日期,亮屏时间,息屏时间,亮屏时长(秒),亮屏时长,30秒内短摸机,息屏前最后App,息屏前App时长(秒),期间各App使用明细")
        } else {
            sb.appendLine("Date,ScreenOn,ScreenOff,Duration(s),Duration,QuickGlance(<30s),LastAppBeforeOff,LastApp(s),AppBreakdown")
        }

        val lockHome = context.getString(R.string.csv_lock_home)
        val activeStr = context.getString(R.string.csv_active)

        for (report in reports) {
            for (session in report.sessions) {
                val startStr = dateTimeFmt.format(Instant.ofEpochMilli(session.startTime))
                val endStr = if (session.isOngoing) {
                    activeStr
                } else {
                    dateTimeFmt.format(Instant.ofEpochMilli(session.endTime))
                }
                val durSec = session.durationMs / 1000L
                val lastAppName = session.lastAppBeforeOff?.appName ?: lockHome
                val lastAppSec = (session.lastAppBeforeOff?.durationMs ?: 0L) / 1000L
                val breakdown = if (session.appUsages.isEmpty()) {
                    lockHome
                } else {
                    session.appUsages.joinToString(" | ") {
                        "${it.appName}(${formatDuration(context, it.durationMs)})"
                    }
                }

                sb.appendLine(
                    listOf(
                        report.date.toString(),
                        startStr,
                        endStr,
                        durSec.toString(),
                        formatDuration(context, session.durationMs),
                        if (session.isQuickGlance) "1" else "0",
                        lastAppName,
                        lastAppSec.toString(),
                        breakdown
                    ).joinToString(",") { escapeCsv(it) }
                )
            }
        }
        return sb.toString()
    }

    fun exportDailySummaryCsv(context: Context, reports: List<DailyReport>): String {
        val sb = StringBuilder()
        sb.append(UTF8_BOM)
        val isZh = context.resources.configuration.locales[0].language == "zh"
        if (isZh) {
            sb.appendLine("日期,估算入睡,估算起床,估算睡眠(小时),估算睡眠,夜间短亮屏,当日亮屏次数,30秒内短摸机,亮屏总时长(分钟),亮屏总时长,Top3常用App")
        } else {
            sb.appendLine("Date,Bedtime,WakeTime,Sleep(h),SleepDuration,NightGlances,Pickups,QuickGlances(<30s),ScreenTime(min),ScreenTime,Top3Apps")
        }

        val noDataStr = context.getString(R.string.csv_no_data)

        for (report in reports) {
            val sleep = report.sleepEstimate
            val sleepStart = sleep?.let { shortDateTimeFmt.format(Instant.ofEpochMilli(it.sleepStartTime)) } ?: ""
            val wakeTime = sleep?.let { shortDateTimeFmt.format(Instant.ofEpochMilli(it.wakeUpTime)) } ?: ""
            val sleepHours = sleep?.let { String.format(Locale.US, "%.2f", it.durationMs / 3600000.0) } ?: ""
            val sleepFmt = sleep?.let { formatDuration(context, it.durationMs) } ?: noDataStr
            val briefChecks = sleep?.briefWakeCount?.toString() ?: ""
            val totalMin = String.format(Locale.US, "%.1f", report.totalScreenTimeMs / 60000.0)
            val top3 = report.topApps(3).joinToString(" | ") {
                "${it.appName}(${formatDuration(context, it.durationMs)})"
            }

            sb.appendLine(
                listOf(
                    report.date.toString(),
                    sleepStart,
                    wakeTime,
                    sleepHours,
                    sleepFmt,
                    briefChecks,
                    report.totalPickups.toString(),
                    report.quickGlanceCount.toString(),
                    totalMin,
                    formatDuration(context, report.totalScreenTimeMs),
                    top3
                ).joinToString(",") { escapeCsv(it) }
            )
        }
        return sb.toString()
    }

    private fun escapeCsv(value: String): String {
        return if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }
    }
}
