package com.habittracker.screenlog.data

import java.time.LocalDate

object EventTypes {
    const val APP_RESUMED = 1
    const val APP_PAUSED = 2
    const val APP_STOPPED = 23
    const val SCREEN_ON = 15
    const val SCREEN_OFF = 16
}

data class RawUsageEvent(
    val timestamp: Long,
    val eventType: Int,
    val packageName: String,
    val appName: String
)

data class AppUsageItem(
    val packageName: String,
    val appName: String,
    val durationMs: Long
)

data class ScreenSession(
    val startTime: Long,
    val endTime: Long,
    val isOngoing: Boolean,
    val appUsages: List<AppUsageItem>,
    val lastAppBeforeOff: AppUsageItem?
) {
    val durationMs: Long
        get() = (endTime - startTime).coerceAtLeast(0L)
}

data class SleepEstimate(
    val sleepStartTime: Long,
    val wakeUpTime: Long,
    val briefWakeCount: Int
) {
    val durationMs: Long
        get() = (wakeUpTime - sleepStartTime).coerceAtLeast(0L)
}

data class DailyReport(
    val date: LocalDate,
    val sessions: List<ScreenSession>,
    val sleepEstimate: SleepEstimate?
) {
    val totalPickups: Int
        get() = sessions.size

    val totalScreenTimeMs: Long
        get() = sessions.sumOf { it.durationMs }

    fun topApps(limit: Int = 3): List<AppUsageItem> {
        val totals = mutableMapOf<String, Pair<String, Long>>()
        for (session in sessions) {
            for (app in session.appUsages) {
                val prev = totals[app.packageName]
                totals[app.packageName] = app.appName to ((prev?.second ?: 0L) + app.durationMs)
            }
        }
        return totals.entries
            .map { AppUsageItem(it.key, it.value.first, it.value.second) }
            .sortedByDescending { it.durationMs }
            .take(limit)
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return when {
        hours > 0 -> "${hours}小时${minutes}分"
        minutes > 0 -> "${minutes}分${seconds}秒"
        else -> "${seconds}秒"
    }
}
