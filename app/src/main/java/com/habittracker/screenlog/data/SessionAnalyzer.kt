package com.habittracker.screenlog.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.time.Instant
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

    fun getInsightsSummary(): InsightsSummary {
        val today = LocalDate.now()
        val last7Dates = (6 downTo 0).map { today.minusDays(it.toLong()) }
        val reports = last7Dates.map { getDailyReport(it) }
        val todayReport = reports.last()

        val sleepHistory = reports.map { SleepDayPoint(it.date, it.sleepEstimate) }
        val hourlyToday = computeHourlyScreenMs(todayReport.sessions, today)

        val hourly7dTotal = LongArray(24)
        var activeDays = 0
        var totalQuick7d = 0
        for (r in reports) {
            totalQuick7d += r.quickGlanceCount
            if (r.sessions.isNotEmpty()) {
                activeDays++
                val dayBuckets = computeHourlyScreenMs(r.sessions, r.date)
                for (h in 0 until 24) {
                    hourly7dTotal[h] += dayBuckets[h]
                }
            }
        }
        val denom = activeDays.coerceAtLeast(1)
        val hourly7dAvg = LongArray(24) { h -> hourly7dTotal[h] / denom }

        val culprits = computeBedtimeCulprits(reports)

        return InsightsSummary(
            todayReport = todayReport,
            sleepHistory7d = sleepHistory,
            hourlyTodayMs = hourlyToday,
            hourly7dAvgMs = hourly7dAvg,
            totalQuickGlances7d = totalQuick7d,
            bedtimeCulprits = culprits
        )
    }

    private fun computeHourlyScreenMs(sessions: List<ScreenSession>, date: LocalDate): LongArray {
        val buckets = LongArray(24)
        val zone = ZoneId.systemDefault()
        val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        for (s in sessions) {
            var cur = s.startTime.coerceAtLeast(dayStart)
            val end = s.endTime.coerceAtMost(dayEnd)
            while (cur < end) {
                val zdt = Instant.ofEpochMilli(cur).atZone(zone)
                val hour = zdt.hour
                val nextHourMs = zdt.withMinute(0).withSecond(0).withNano(0)
                    .plusHours(1).toInstant().toEpochMilli()
                val sliceEnd = end.coerceAtMost(nextHourMs)
                buckets[hour] += (sliceEnd - cur).coerceAtLeast(0L)
                cur = sliceEnd
            }
        }
        return buckets
    }

    private fun computeBedtimeCulprits(reports: List<DailyReport>): List<BedtimeCulprit> {
        val totalDurations = mutableMapOf<String, Long>()
        val appNames = mutableMapOf<String, String>()
        val nightPresence = mutableMapOf<String, MutableSet<LocalDate>>()
        var trackedNights = 0

        for (report in reports) {
            val sleep = report.sleepEstimate ?: continue
            trackedNights++
            val windowEnd = sleep.sleepStartTime
            val windowStart = windowEnd - BEDTIME_WINDOW_MS

            val events = dbHelper.getEventsBetween(windowStart - 15 * 60 * 1000L, windowEnd + 5_000L)
            val appUsageInWindow = extractAppDurationsInWindow(events, windowStart, windowEnd)

            for ((pkg, pair) in appUsageInWindow) {
                val (name, dur) = pair
                if (dur >= 5_000L) {
                    totalDurations[pkg] = (totalDurations[pkg] ?: 0L) + dur
                    appNames[pkg] = name
                    nightPresence.getOrPut(pkg) { mutableSetOf() }.add(report.date)
                }
            }
        }

        if (trackedNights == 0) return emptyList()

        return totalDurations.entries
            .map { (pkg, dur) ->
                BedtimeCulprit(
                    packageName = pkg,
                    appName = appNames[pkg] ?: pkg,
                    totalDurationMs = dur,
                    nightsCount = nightPresence[pkg]?.size ?: 1,
                    totalTrackedNights = trackedNights
                )
            }
            .sortedByDescending { it.totalDurationMs }
            .take(5)
    }

    private fun extractAppDurationsInWindow(
        events: List<RawUsageEvent>,
        windowStart: Long,
        windowEnd: Long
    ): Map<String, Pair<String, Long>> {
        val result = mutableMapOf<String, Pair<String, Long>>()
        var screenOn = true
        var activePkg: String? = null
        var activeName: String? = null
        var activeStart: Long = 0L

        fun flush(atTime: Long) {
            val pkg = activePkg ?: return
            if (pkg !in ignoredPackages && atTime > activeStart) {
                val overlapStart = activeStart.coerceAtLeast(windowStart)
                val overlapEnd = atTime.coerceAtMost(windowEnd)
                if (overlapEnd > overlapStart) {
                    val prev = result[pkg]?.second ?: 0L
                    result[pkg] = (activeName ?: pkg) to (prev + (overlapEnd - overlapStart))
                }
            }
            activePkg = null
            activeName = null
            activeStart = 0L
        }

        for (e in events) {
            if (e.timestamp > windowEnd) {
                flush(windowEnd)
                break
            }
            when (e.eventType) {
                EventTypes.SCREEN_ON -> screenOn = true
                EventTypes.SCREEN_OFF -> {
                    flush(e.timestamp)
                    screenOn = false
                }
                EventTypes.APP_RESUMED -> {
                    if (screenOn) {
                        if (activePkg != null && activePkg != e.packageName) {
                            flush(e.timestamp)
                        }
                        if (activePkg != e.packageName) {
                            activePkg = e.packageName
                            activeName = e.appName
                            activeStart = e.timestamp
                        }
                    }
                }
                EventTypes.APP_PAUSED, EventTypes.APP_STOPPED -> {
                    if (activePkg == e.packageName) {
                        flush(e.timestamp)
                    }
                }
            }
        }
        flush(windowEnd)
        return result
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
        private const val BEDTIME_WINDOW_MS = 30L * 60 * 1000
    }
}
