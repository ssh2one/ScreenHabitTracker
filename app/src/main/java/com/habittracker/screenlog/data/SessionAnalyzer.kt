package com.habittracker.screenlog.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.time.LocalDate
import java.time.ZoneId

class SessionAnalyzer(private val context: Context) {

    private val dbHelper = EventDatabaseHelper.getInstance(context)
    private val ignoredPackages: Set<String> by lazy { detectSystemNoisePackages() }

    fun getDailyReport(date: LocalDate): DailyReport {
        val zone = ZoneId.systemDefault()
        val dayStartMs = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEndMs = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        val bufferBeforeMs = 6L * 60 * 60 * 1000
        val bufferAfterMs = 2L * 60 * 60 * 1000
        val events = dbHelper.getEventsBetween(dayStartMs - bufferBeforeMs, dayEndMs + bufferAfterMs)
        val allSessions = buildSessions(events, date == LocalDate.now())

        val daySessions = allSessions.filter { session ->
            session.startTime in dayStartMs until dayEndMs
        }

        val sleepEstimate = estimateNightSleep(date)
        return DailyReport(
            date = date,
            sessions = daySessions,
            sleepEstimate = sleepEstimate
        )
    }

    fun getAllDailyReports(): List<DailyReport> {
        return dbHelper.getAllRecordedDates().map { getDailyReport(it) }
    }

    private fun buildSessions(
        events: List<RawUsageEvent>,
        allowOngoing: Boolean
    ): List<ScreenSession> {
        val sessions = mutableListOf<ScreenSession>()

        var screenOnTime: Long? = null
        var currentPkg: String? = null
        var currentAppName: String? = null
        var currentAppStart: Long = 0L

        val appDurations = mutableMapOf<String, Long>()
        val appNames = mutableMapOf<String, String>()
        var lastRealAppPkg: String? = null

        fun closeCurrentApp(atTime: Long) {
            val pkg = currentPkg ?: return
            if (screenOnTime != null && atTime > currentAppStart) {
                if (pkg !in ignoredPackages) {
                    val delta = atTime - currentAppStart
                    appDurations[pkg] = (appDurations[pkg] ?: 0L) + delta
                    appNames[pkg] = currentAppName ?: pkg
                    lastRealAppPkg = pkg
                }
            }
            currentPkg = null
            currentAppName = null
            currentAppStart = 0L
        }

        fun finalizeSession(endTime: Long, ongoing: Boolean) {
            val start = screenOnTime ?: return
            closeCurrentApp(endTime)
            val safeEnd = endTime.coerceAtLeast(start)

            val usages = appDurations.entries
                .filter { it.value >= 1000L }
                .map { AppUsageItem(it.key, appNames[it.key] ?: it.key, it.value) }
                .sortedByDescending { it.durationMs }

            val lastApp = lastRealAppPkg?.let { pkg ->
                val dur = appDurations[pkg] ?: 0L
                if (dur > 0L) AppUsageItem(pkg, appNames[pkg] ?: pkg, dur) else null
            } ?: usages.firstOrNull()

            sessions.add(
                ScreenSession(
                    startTime = start,
                    endTime = safeEnd,
                    isOngoing = ongoing,
                    appUsages = usages,
                    lastAppBeforeOff = lastApp
                )
            )

            screenOnTime = null
            appDurations.clear()
            appNames.clear()
            lastRealAppPkg = null
        }

        for (event in events) {
            when (event.eventType) {
                EventTypes.SCREEN_ON -> {
                    if (screenOnTime != null) {
                        val fallbackEnd = if (currentAppStart > (screenOnTime ?: 0L)) {
                            currentAppStart
                        } else {
                            screenOnTime!!
                        }
                        finalizeSession(fallbackEnd, ongoing = false)
                    }
                    screenOnTime = event.timestamp
                }

                EventTypes.SCREEN_OFF -> {
                    if (screenOnTime != null) {
                        finalizeSession(event.timestamp, ongoing = false)
                    } else {
                        currentPkg = null
                    }
                }

                EventTypes.APP_RESUMED -> {
                    if (screenOnTime != null) {
                        if (currentPkg != null && currentPkg != event.packageName) {
                            closeCurrentApp(event.timestamp)
                        }
                        if (currentPkg != event.packageName) {
                            currentPkg = event.packageName
                            currentAppName = event.appName
                            currentAppStart = event.timestamp
                        }
                    }
                }

                EventTypes.APP_PAUSED, EventTypes.APP_STOPPED -> {
                    if (screenOnTime != null && currentPkg == event.packageName) {
                        closeCurrentApp(event.timestamp)
                    }
                }
            }
        }

        if (screenOnTime != null && allowOngoing) {
            val now = System.currentTimeMillis()
            if (now >= screenOnTime!!) {
                finalizeSession(now, ongoing = true)
            }
        }

        return sessions
    }

    private fun estimateNightSleep(date: LocalDate): SleepEstimate? {
        val zone = ZoneId.systemDefault()
        val windowStart = date.minusDays(1).atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
        val windowEnd = date.atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val effectiveEnd = windowEnd.coerceAtMost(System.currentTimeMillis())

        val events = dbHelper.getEventsBetween(windowStart, effectiveEnd)
            .filter { it.eventType == EventTypes.SCREEN_ON || it.eventType == EventTypes.SCREEN_OFF }

        if (events.isEmpty()) return null

        val rawGaps = mutableListOf<Pair<Long, Long>>()
        var lastOff: Long? = null
        for (e in events) {
            if (e.eventType == EventTypes.SCREEN_OFF) {
                if (lastOff == null) lastOff = e.timestamp
            } else if (e.eventType == EventTypes.SCREEN_ON) {
                if (lastOff != null && e.timestamp > lastOff) {
                    rawGaps.add(lastOff to e.timestamp)
                    lastOff = null
                }
            }
        }

        if (rawGaps.isEmpty()) return null

        val merged = mutableListOf<SleepEstimate>()
        var curStart = rawGaps[0].first
        var curEnd = rawGaps[0].second
        var briefCount = 0

        for (i in 1 until rawGaps.size) {
            val nextOff = rawGaps[i].first
            val nextOn = rawGaps[i].second
            val awakeGapMs = nextOff - curEnd
            if (awakeGapMs in 0L..BRIEF_GLANCE_THRESHOLD_MS) {
                curEnd = nextOn
                briefCount++
            } else {
                merged.add(SleepEstimate(curStart, curEnd, briefCount))
                curStart = nextOff
                curEnd = nextOn
                briefCount = 0
            }
        }
        merged.add(SleepEstimate(curStart, curEnd, briefCount))

        return merged
            .filter { it.durationMs >= MIN_SLEEP_DURATION_MS }
            .maxByOrNull { it.durationMs }
    }

    private fun detectSystemNoisePackages(): Set<String> {
        val ignored = mutableSetOf(
            "android",
            "com.android.systemui",
            "com.android.settings.intelligence"
        )
        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = context.packageManager.queryIntentActivities(
                intent,
                PackageManager.MATCH_DEFAULT_ONLY
            )
            for (info in resolved) {
                info.activityInfo?.packageName?.let { ignored.add(it) }
            }
        } catch (e: Exception) {
            // Safe fallback
        }
        return ignored
    }

    companion object {
        private const val BRIEF_GLANCE_THRESHOLD_MS = 45_000L
        private const val MIN_SLEEP_DURATION_MS = 2L * 60 * 60 * 1000
    }
}
