package com.habittracker.screenlog.export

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

    fun exportTimelineCsv(reports: List<DailyReport>): String {
        val sb = StringBuilder()
        sb.append(UTF8_BOM)
        sb.appendLine("日期,亮屏时间,息屏时间,亮屏时长(秒),亮屏时长,息屏前最后App,息屏前App时长(秒),期间各App使用明细")

        for (report in reports) {
            for (session in report.sessions) {
                val startStr = dateTimeFmt.format(Instant.ofEpochMilli(session.startTime))
                val endStr = if (session.isOngoing) {
                    "亮屏中"
                } else {
                    dateTimeFmt.format(Instant.ofEpochMilli(session.endTime))
                }
                val durSec = session.durationMs / 1000L
                val lastAppName = session.lastAppBeforeOff?.appName ?: "仅亮屏/桌面"
                val lastAppSec = (session.lastAppBeforeOff?.durationMs ?: 0L) / 1000L
                val breakdown = if (session.appUsages.isEmpty()) {
                    "仅亮屏/桌面"
                } else {
                    session.appUsages.joinToString(" | ") {
                        "${it.appName}(${formatDuration(it.durationMs)})"
                    }
                }

                sb.appendLine(
                    listOf(
                        report.date.toString(),
                        startStr,
                        endStr,
                        durSec.toString(),
                        formatDuration(session.durationMs),
                        lastAppName,
                        lastAppSec.toString(),
                        breakdown
                    ).joinToString(",") { escapeCsv(it) }
                )
            }
        }
        return sb.toString()
    }

    fun exportDailySummaryCsv(reports: List<DailyReport>): String {
        val sb = StringBuilder()
        sb.append(UTF8_BOM)
        sb.appendLine("日期,估算最晚息屏(入睡),估算最早亮屏(起床),估算睡眠时长(小时),估算睡眠时长,夜间短亮屏次数,当日亮屏次数,当日亮屏总时长(分钟),当日亮屏总时长,Top3常用App")

        for (report in reports) {
            val sleep = report.sleepEstimate
            val sleepStart = sleep?.let { shortDateTimeFmt.format(Instant.ofEpochMilli(it.sleepStartTime)) } ?: ""
            val wakeTime = sleep?.let { shortDateTimeFmt.format(Instant.ofEpochMilli(it.wakeUpTime)) } ?: ""
            val sleepHours = sleep?.let { String.format(Locale.US, "%.2f", it.durationMs / 3600000.0) } ?: ""
            val sleepFmt = sleep?.let { formatDuration(it.durationMs) } ?: "无数据"
            val briefChecks = sleep?.briefWakeCount?.toString() ?: ""
            val totalMin = String.format(Locale.US, "%.1f", report.totalScreenTimeMs / 60000.0)
            val top3 = report.topApps(3).joinToString(" | ") {
                "${it.appName}(${formatDuration(it.durationMs)})"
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
                    totalMin,
                    formatDuration(report.totalScreenTimeMs),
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
