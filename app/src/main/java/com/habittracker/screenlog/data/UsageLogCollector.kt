package com.habittracker.screenlog.data

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import com.habittracker.screenlog.R

class UsageLogCollector(private val context: Context) {

    private val dbHelper = EventDatabaseHelper.getInstance(context)
    private val appNameCache = mutableMapOf<String, String>()

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun syncFromSystem(): Int {
        if (!hasUsageStatsPermission()) return 0

        val usageStatsManager =
            context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val now = System.currentTimeMillis()
        val latestStored = dbHelper.getLatestTimestamp()

        val startTime = if (latestStored == 0L) {
            now - INITIAL_BACKFILL_MS
        } else {
            (latestStored - OVERLAP_WINDOW_MS).coerceAtLeast(now - INITIAL_BACKFILL_MS)
        }

        val usageEvents = usageStatsManager.queryEvents(startTime, now)
        val event = UsageEvents.Event()
        val collected = mutableListOf<RawUsageEvent>()
        val screenLabel = context.getString(R.string.sys_screen)

        while (usageEvents.hasNextEvent()) {
            usageEvents.getNextEvent(event)
            val type = event.eventType
            if (type == EventTypes.SCREEN_ON ||
                type == EventTypes.SCREEN_OFF ||
                type == EventTypes.KEYGUARD_HIDDEN ||
                type == EventTypes.APP_RESUMED ||
                type == EventTypes.APP_PAUSED ||
                type == EventTypes.APP_STOPPED
            ) {
                val pkg = event.packageName ?: "android"
                val name = if (type == EventTypes.SCREEN_ON ||
                    type == EventTypes.SCREEN_OFF ||
                    type == EventTypes.KEYGUARD_HIDDEN
                ) {
                    screenLabel
                } else {
                    resolveAppName(pkg)
                }
                collected.add(
                    RawUsageEvent(
                        timestamp = event.timeStamp,
                        eventType = type,
                        packageName = pkg,
                        appName = name
                    )
                )
            }
        }

        return dbHelper.insertEvents(collected)
    }

    private fun resolveAppName(packageName: String): String {
        appNameCache[packageName]?.let { return it }
        val label = try {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(appInfo).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        } catch (e: Exception) {
            packageName
        }
        appNameCache[packageName] = label
        return label
    }

    companion object {
        private const val INITIAL_BACKFILL_MS = 10L * 24 * 60 * 60 * 1000
        private const val OVERLAP_WINDOW_MS = 2L * 60 * 60 * 1000
    }
}
