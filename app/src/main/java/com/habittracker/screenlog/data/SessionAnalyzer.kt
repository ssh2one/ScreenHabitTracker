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

    fun getWidgetSnapshot(): WidgetSnapshot {
        val today = LocalDate.now()
        val todayReport = getDailyReport(today)
        val topCulprit = todayReport.sleepEstimate?.let { sleep ->
            val windowEnd = sleep.sleepStartTime
            val windowStart = windowEnd - BEDTIME_WINDOW_MS
            val events = dbHelper.getEventsBetween(windowStart - 15 * 60 * 1000L, windowEnd + 5_000L)
            val usage = extractAppDurationsInWindow(events, windowStart, windowEnd)
            usage.entries
                .filter { it.value.second >= 10_000L }
                .maxByOrNull { it.value.second }
                ?.let { AppUsageItem(it.key, it.value.first, it.value.second) }
        }
        return WidgetSnapshot(todayReport = todayReport, lastNightCulprit = topCulprit)
    }

    fun getInsightsSummary(
        startDate: LocalDate = LocalDate.now().minusDays(6),
        endDate: LocalDate = LocalDate.now()
    ): InsightsSummary {
        val today = LocalDate.now()
        val safeEnd = if (endDate.isAfter(today)) today else endDate
        val safeStart = if (startDate.isAfter(safeEnd)) safeEnd else startDate

        val dates = mutableListOf<LocalDate>()
        var cursor = safeStart
        while (!cursor.isAfter(safeEnd)) {
            dates.add(cursor)
            cursor = cursor.plusDays(1)
        }

        val reports = dates.map { getDailyReport(it) }
        val todayReport = if (safeEnd == today && reports.isNotEmpty()) {
            reports.last()
        } else {
            getDailyReport(today)
        }

        val sleepHistory = reports.map { SleepDayPoint(it.date, it.sleepEstimate) }
        val sleepAverages = computeSleepAverages(sleepHistory)
        val hourlyToday = computeHourlyScreenMs(todayReport.sessions, today)

        val hourlyRangeTotal = LongArray(24)
        var activeDays = 0
        var totalQuickInRange = 0
        for (r in reports) {
            totalQuickInRange += r.quickGlanceCount
            if (r.sessions.isNotEmpty()) {
                activeDays++
                val dayBuckets = computeHourlyScreenMs(r.sessions, r.date)
                for (h in 0 until 24) {
                    hourlyRangeTotal[h] += dayBuckets[h]
                }
            }
        }
        val denom = activeDays.coerceAtLeast(1)
        val hourlyPeriodAvg = LongArray(24) { h -> hourlyRangeTotal[h] / denom }

        val culprits = computeBedtimeCulprits(reports)

        return InsightsSummary(
            startDate = safeStart,
            endDate = safeEnd,
            todayReport = todayReport,
            sleepHistory = sleepHistory,
            sleepAverages = sleepAverages,
            hourlyTodayMs = hourlyToday,
            hourlyPeriodAvgMs = hourlyPeriodAvg,
            totalQuickGlancesInRange = totalQuickInRange,
            bedtimeCulprits = culprits
        )
    }

    private fun computeSleepAverages(history: List<SleepDayPoint>): SleepAverages? {
        val zone = ZoneId.systemDefault()
        var count = 0
        var sumBed = 0f
        var sumWake = 0f
        var sumDur = 0L

        for (pt in history) {
            val est = pt.estimate ?: continue
            count++
            sumBed += SleepRhythmEvaluator.toRelativeHour(est.sleepStartTime, pt.date, zone)
            sumWake += SleepRhythmEvaluator.toRelativeHour(est.wakeUpTime, pt.date, zone)
            sumDur += est.durationMs
        }
        if (count == 0) return null
        return SleepAverages(
            validNights = count,
            avgBedRelHour = sumBed / count,
            avgWakeRelHour = sumWake / count,
            avgDurationMs = sumDur / count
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

    /**
     * Night sleep estimator enhanced with native KEYGUARD_HIDDEN unlock detection:
     * - Un-unlocked passive screen wakes <= 90s (e.g. notifications/AOD) are merged silently.
     * - Brief unlocked glances <= 45s are merged and counted as briefWakeCount.
     */
    private fun estimateNightSleep(date: LocalDate): SleepEstimate? {
        val zone = ZoneId.systemDefault()
        val windowStart = date.minusDays(1).atTime(20, 0).atZone(zone).toInstant().toEpochMilli()
        val windowEnd = date.atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val effectiveEnd = windowEnd.coerceAtMost(System.currentTimeMillis())

        val allEvents = dbHelper.getEventsBetween(windowStart, effectiveEnd)
        val screenEvents = allEvents.filter {
            it.eventType == EventTypes.SCREEN_ON || it.eventType == EventTypes.SCREEN_OFF
        }
        if (screenEvents.isEmpty()) return null

        val humanActivityTimestamps = allEvents.filter {
            it.eventType == EventTypes.KEYGUARD_HIDDEN ||
                (it.eventType == EventTypes.APP_RESUMED && it.packageName !in ignoredPackages)
        }.map { it.timestamp }

        val rawGaps = mutableListOf<Pair<Long, Long>>()
        var lastOff: Long? = null
        for (e in screenEvents) {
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
            val hadHumanUnlockOrApp = humanActivityTimestamps.any { ts ->
                ts in (curEnd - 2_000L)..(nextOff + 1_000L)
            }

            if (!hadHumanUnlockOrApp && awakeGapMs in 0L..PASSIVE_WAKE_MERGE_MS) {
                // Notification / passive screen wake without unlock -> merge silently
                curEnd = nextOn
            } else if (awakeGapMs in 0L..BRIEF_GLANCE_THRESHOLD_MS) {
                // Brief check of time / phone -> merge and count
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
        private const val PASSIVE_WAKE_MERGE_MS = 90_000L
        private const val MIN_SLEEP_DURATION_MS = 2L * 60 * 60 * 1000
        private const val BEDTIME_WINDOW_MS = 30L * 60 * 1000
    }
}
