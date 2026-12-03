package com.habittracker.screenlog.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.habittracker.screenlog.R
import com.habittracker.screenlog.data.PrefsManager
import com.habittracker.screenlog.data.SessionAnalyzer
import com.habittracker.screenlog.data.SleepRhythmEvaluator
import com.habittracker.screenlog.data.SleepTier
import com.habittracker.screenlog.data.UsageLogCollector
import com.habittracker.screenlog.data.formatDuration
import com.habittracker.screenlog.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class SleepWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                renderWidgets(context.applicationContext, appWidgetManager, appWidgetIds)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val appCtx = context.applicationContext
                    val collector = UsageLogCollector(appCtx)
                    if (collector.hasUsageStatsPermission()) {
                        collector.syncFromSystem()
                    }
                    updateAllWidgetsSync(appCtx)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_REFRESH = "com.habittracker.screenlog.ACTION_WIDGET_REFRESH"

        fun updateAllWidgets(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, SleepWidgetProvider::class.java))
            if (ids.isEmpty()) return
            CoroutineScope(Dispatchers.IO).launch {
                renderWidgets(appCtx, manager, ids)
            }
        }

        private fun updateAllWidgetsSync(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SleepWidgetProvider::class.java))
            if (ids.isEmpty()) return
            renderWidgets(context, manager, ids)
        }

        private fun renderWidgets(
            context: Context,
            manager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            val analyzer = SessionAnalyzer(context)
            val prefs = PrefsManager(context)
            val snapshot = analyzer.getWidgetSnapshot()
            val today = snapshot.todayReport
            val sleep = today.sleepEstimate
            val hmFmt = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPi = PendingIntent.getActivity(
                context,
                101,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val refreshIntent = Intent(context, SleepWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_REFRESH
            }
            val refreshPi = PendingIntent.getBroadcast(
                context,
                102,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val views = RemoteViews(context.packageName, R.layout.widget_sleep_4x2)
            views.setOnClickPendingIntent(R.id.widgetRoot, openAppPi)
            views.setOnClickPendingIntent(R.id.btnWidgetRefresh, refreshPi)

            if (sleep != null) {
                views.setTextViewText(R.id.tvWidgetSleepDur, formatDuration(context, sleep.durationMs))
                val bedStr = hmFmt.format(Instant.ofEpochMilli(sleep.sleepStartTime))
                val wakeStr = hmFmt.format(Instant.ofEpochMilli(sleep.wakeUpTime))
                views.setTextViewText(
                    R.id.tvWidgetSleepRange,
                    context.getString(R.string.sleep_range_fmt, bedStr, wakeStr)
                )

                val tier = SleepRhythmEvaluator.evaluate(
                    date = today.date,
                    estimate = sleep,
                    mode = prefs.rhythmMode,
                    modernTargetBedtimeMinutes = prefs.modernTargetBedtimeMinutes
                )
                val (labelRes, bgRes, colorRes) = when (tier) {
                    SleepTier.IDEAL_GREEN -> Triple(
                        R.string.tier_ideal,
                        R.drawable.bg_pill_ideal,
                        R.color.sleep_ideal
                    )
                    SleepTier.BUFFER_BLUE -> Triple(
                        R.string.tier_buffer,
                        R.drawable.bg_pill_buffer,
                        R.color.sleep_buffer
                    )
                    SleepTier.WARN_ORANGE -> Triple(
                        R.string.tier_warn,
                        R.drawable.bg_pill_amber,
                        R.color.sleep_warn
                    )
                }
                views.setViewVisibility(R.id.tvWidgetTier, View.VISIBLE)
                views.setTextViewText(R.id.tvWidgetTier, context.getString(labelRes))
                views.setInt(R.id.tvWidgetTier, "setBackgroundResource", bgRes)
                views.setTextColor(R.id.tvWidgetTier, ContextCompat.getColor(context, colorRes))
            } else {
                views.setTextViewText(R.id.tvWidgetSleepDur, "--")
                views.setTextViewText(R.id.tvWidgetSleepRange, context.getString(R.string.widget_no_sleep))
                views.setViewVisibility(R.id.tvWidgetTier, View.GONE)
            }

            val culprit = snapshot.lastNightCulprit
            if (culprit != null) {
                views.setTextViewText(
                    R.id.tvWidgetCulprit,
                    context.getString(
                        R.string.widget_culprit_fmt,
                        culprit.appName,
                        formatDuration(context, culprit.durationMs)
                    )
                )
            } else {
                views.setTextViewText(
                    R.id.tvWidgetCulprit,
                    context.getString(R.string.widget_culprit_none)
                )
            }

            views.setTextViewText(
                R.id.tvWidgetToday,
                context.getString(
                    R.string.widget_today_fmt,
                    today.totalPickups,
                    today.quickGlanceCount
                )
            )

            for (id in appWidgetIds) {
                manager.updateAppWidget(id, views)
            }
        }
    }
}
