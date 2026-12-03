package com.habittracker.screenlog.data

import android.content.Context
import com.habittracker.screenlog.R
import java.time.LocalDate

object EventTypes {
    const val APP_RESUMED = 1
    const val APP_PAUSED = 2
    const val APP_STOPPED = 23
    const val SCREEN_ON = 15
    const val SCREEN_OFF = 16
    const val KEYGUARD_HIDDEN = 18
}

enum class RhythmMode {
    MODERN,
    TCM_SEASONAL
}

enum class SleepTier {
    IDEAL_GREEN,
    BUFFER_BLUE,
    WARN_ORANGE
}

enum class TcmSeason {
    SPRING,
    SUMMER,
    AUTUMN,
    WINTER
}

data class SeasonInfo(
    val season: TcmSeason,
    val startTermDate: LocalDate
)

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

    val isQuickGlance: Boolean
        get() = !isOngoing && durationMs in 1L..QUICK_GLANCE_THRESHOLD_MS

    companion object {
        const val QUICK_GLANCE_THRESHOLD_MS = 30_000L
    }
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

    val quickGlanceCount: Int
        get() = sessions.count { it.isQuickGlance }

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

data class SleepDayPoint(
    val date: LocalDate,
    val estimate: SleepEstimate?
)

data class EvaluatedSleepPoint(
    val date: LocalDate,
    val estimate: SleepEstimate?,
    val tier: SleepTier?
)

data class SleepAverages(
    val validNights: Int,
    val avgBedRelHour: Float,
    val avgWakeRelHour: Float,
    val avgDurationMs: Long
)

data class BedtimeCulprit(
    val packageName: String,
    val appName: String,
    val totalDurationMs: Long,
    val nightsCount: Int,
    val totalTrackedNights: Int
)

data class InsightsSummary(
    val startDate: LocalDate,
    val endDate: LocalDate,
    val todayReport: DailyReport,
    val sleepHistory: List<SleepDayPoint>,
    val sleepAverages: SleepAverages?,
    val hourlyTodayMs: LongArray,
    val hourlyPeriodAvgMs: LongArray,
    val totalQuickGlancesInRange: Int,
    val bedtimeCulprits: List<BedtimeCulprit>
)

data class WidgetSnapshot(
    val todayReport: DailyReport,
    val lastNightCulprit: AppUsageItem?
)

fun formatDuration(context: Context, ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return when {
        hours > 0 -> context.getString(R.string.dur_hm, hours, minutes)
        minutes > 0 -> context.getString(R.string.dur_ms, minutes, seconds)
        else -> context.getString(R.string.dur_s, seconds)
    }
}
