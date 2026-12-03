package com.habittracker.screenlog.ui

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.habittracker.screenlog.R
import com.habittracker.screenlog.data.DailyReport
import com.habittracker.screenlog.data.EventDatabaseHelper
import com.habittracker.screenlog.data.InsightsSummary
import com.habittracker.screenlog.data.SessionAnalyzer
import com.habittracker.screenlog.data.UsageLogCollector
import com.habittracker.screenlog.data.formatDuration
import com.habittracker.screenlog.databinding.ActivityMainBinding
import com.habittracker.screenlog.databinding.ItemCulpritRowBinding
import com.habittracker.screenlog.export.BackupManager
import com.habittracker.screenlog.export.CsvExporter
import com.habittracker.screenlog.worker.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var collector: UsageLogCollector
    private lateinit var analyzer: SessionAnalyzer
    private lateinit var dbHelper: EventDatabaseHelper
    private val adapter = SessionAdapter()
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var selectedDate: LocalDate = LocalDate.now()
    private var pendingExportMode: ExportMode = ExportMode.TIMELINE
    private var heatmap7dMode: Boolean = false
    private var cachedInsights: InsightsSummary? = null

    private val hmFmt = DateTimeFormatter.ofPattern("HH:mm")
        .withZone(ZoneId.systemDefault())

    private enum class ExportMode {
        TIMELINE, SUMMARY
    }

    private val createCsvLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri: Uri? ->
        if (uri != null) {
            writeCsvToUri(uri, pendingExportMode)
        }
    }

    private val createBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            writeBackupToUri(uri)
        }
    }

    private val openBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            restoreBackupFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        collector = UsageLogCollector(this)
        analyzer = SessionAnalyzer(this)
        dbHelper = EventDatabaseHelper.getInstance(this)

        SyncWorker.schedule(this)

        binding.rvTimeline.layoutManager = LinearLayoutManager(this)
        binding.rvTimeline.adapter = adapter

        setupNavigation()
        setupClicks()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionState()
        if (collector.hasUsageStatsPermission()) {
            syncAndRefresh(showToast = false)
        } else {
            refreshAllViews()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private fun setupNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_insights -> {
                    binding.containerInsights.visibility = View.VISIBLE
                    binding.containerTimeline.visibility = View.GONE
                    true
                }
                R.id.nav_timeline -> {
                    binding.containerInsights.visibility = View.GONE
                    binding.containerTimeline.visibility = View.VISIBLE
                    true
                }
                else -> false
            }
        }
    }

    private fun setupClicks() {
        binding.btnGrantPermission.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        binding.btnSync.setOnClickListener {
            if (!collector.hasUsageStatsPermission()) {
                Toast.makeText(this, getString(R.string.toast_grant_first), Toast.LENGTH_SHORT).show()
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                return@setOnClickListener
            }
            syncAndRefresh(showToast = true)
        }

        binding.btnMore.setOnClickListener { anchor ->
            showOverflowMenu(anchor)
        }

        binding.btnToggleHeatmapMode.setOnClickListener {
            heatmap7dMode = !heatmap7dMode
            cachedInsights?.let { bindHeatmap(it) }
        }

        binding.btnPrevDay.setOnClickListener {
            selectedDate = selectedDate.minusDays(1)
            renderTimelineDate()
        }

        binding.btnNextDay.setOnClickListener {
            if (selectedDate.isBefore(LocalDate.now())) {
                selectedDate = selectedDate.plusDays(1)
                renderTimelineDate()
            }
        }

        binding.tvCurrentDate.setOnClickListener {
            DatePickerDialog(
                this,
                { _, year, month, day ->
                    val picked = LocalDate.of(year, month + 1, day)
                    if (!picked.isAfter(LocalDate.now())) {
                        selectedDate = picked
                        renderTimelineDate()
                    }
                },
                selectedDate.year,
                selectedDate.monthValue - 1,
                selectedDate.dayOfMonth
            ).show()
        }
    }

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, getString(R.string.menu_language))
        popup.menu.add(0, 2, 1, getString(R.string.menu_export_csv))
        popup.menu.add(0, 3, 2, getString(R.string.menu_backup_json))
        popup.menu.add(0, 4, 3, getString(R.string.menu_restore_json))

        popup.setOnMenuItemClickListener { item ->
            val dateTag = LocalDate.now().toString().replace("-", "")
            when (item.itemId) {
                1 -> showLanguageDialog()
                2 -> showExportDialog()
                3 -> createBackupLauncher.launch("screen_rhythm_backup_$dateTag.json")
                4 -> openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            }
            true
        }
        popup.show()
    }

    private fun showLanguageDialog() {
        val options = arrayOf(
            getString(R.string.lang_system),
            getString(R.string.lang_en),
            getString(R.string.lang_zh)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_lang_title))
            .setItems(options) { _, which ->
                val locales = when (which) {
                    1 -> LocaleListCompat.forLanguageTags("en")
                    2 -> LocaleListCompat.forLanguageTags("zh-CN")
                    else -> LocaleListCompat.getEmptyLocaleList()
                }
                AppCompatDelegate.setApplicationLocales(locales)
            }
            .show()
    }

    private fun updatePermissionState() {
        val granted = collector.hasUsageStatsPermission()
        binding.layoutPermissionBanner.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun syncAndRefresh(showToast: Boolean) {
        uiScope.launch {
            val inserted = withContext(Dispatchers.IO) {
                collector.syncFromSystem()
            }
            refreshAllViews()
            if (showToast) {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.toast_sync_done, inserted),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun refreshAllViews() {
        uiScope.launch {
            val data = withContext(Dispatchers.IO) {
                val insights = analyzer.getInsightsSummary()
                val timelineReport = if (selectedDate == LocalDate.now()) {
                    insights.todayReport
                } else {
                    analyzer.getDailyReport(selectedDate)
                }
                val totalEvents = dbHelper.getTotalEventCount()
                Triple(insights, timelineReport, totalEvents)
            }
            cachedInsights = data.first
            bindInsights(data.first, data.third)
            bindTimeline(data.second)
        }
    }

    private fun renderTimelineDate() {
        uiScope.launch {
            val report = withContext(Dispatchers.IO) {
                analyzer.getDailyReport(selectedDate)
            }
            bindTimeline(report)
        }
    }

    private fun bindInsights(insights: InsightsSummary, totalEvents: Int) {
        val today = insights.todayReport
        val sleep = today.sleepEstimate

        if (sleep != null) {
            binding.tvHeroSleepDuration.text = formatDuration(this, sleep.durationMs)
            val bedStr = hmFmt.format(Instant.ofEpochMilli(sleep.sleepStartTime))
            val wakeStr = hmFmt.format(Instant.ofEpochMilli(sleep.wakeUpTime))
            binding.tvHeroSleepRange.text = getString(R.string.sleep_range_fmt, bedStr, wakeStr)

            binding.tvSleepQualityBadge.visibility = View.VISIBLE
            binding.tvSleepQualityBadge.text = when (sleep.briefWakeCount) {
                0 -> getString(R.string.sleep_clean_night)
                1 -> getString(R.string.sleep_brief_fmt, 1)
                else -> getString(R.string.sleep_brief_plural_fmt, sleep.briefWakeCount)
            }
        } else {
            binding.tvHeroSleepDuration.text = "--"
            binding.tvHeroSleepRange.text = getString(R.string.sleep_no_data)
            binding.tvSleepQualityBadge.visibility = View.GONE
        }

        // KPI row
        binding.tvKpiScreenTime.text = formatDuration(this, today.totalScreenTimeMs)
        binding.tvKpiPickups.text = today.totalPickups.toString()
        val pct = if (today.totalPickups > 0) {
            (today.quickGlanceCount * 100) / today.totalPickups
        } else {
            0
        }
        binding.tvKpiQuickGlances.text = getString(R.string.kpi_quick_pct_fmt, today.quickGlanceCount, pct)

        // 7-day sleep chart
        binding.sleepTrendView.setData(insights.sleepHistory7d)

        // 24h heatmap
        bindHeatmap(insights)

        // Bedtime culprits
        binding.layoutCulpritsContainer.removeAllViews()
        if (insights.bedtimeCulprits.isEmpty()) {
            binding.tvCulpritsEmpty.visibility = View.VISIBLE
        } else {
            binding.tvCulpritsEmpty.visibility = View.GONE
            val maxDur = insights.bedtimeCulprits.maxOf { it.totalDurationMs }.coerceAtLeast(1L)
            val inflater = LayoutInflater.from(this)
            for (c in insights.bedtimeCulprits) {
                val rowBinding = ItemCulpritRowBinding.inflate(
                    inflater,
                    binding.layoutCulpritsContainer,
                    false
                )
                rowBinding.tvCulpritName.text = c.appName
                rowBinding.tvCulpritMeta.text = getString(
                    R.string.culprits_meta_fmt,
                    formatDuration(this, c.totalDurationMs),
                    c.nightsCount,
                    c.totalTrackedNights
                )
                rowBinding.pbCulprit.progress = ((c.totalDurationMs * 100L) / maxDur).toInt().coerceIn(5, 100)
                binding.layoutCulpritsContainer.addView(rowBinding.root)
            }
        }

        binding.tvSyncFooter.text = getString(R.string.sync_footer_fmt, totalEvents)
    }

    private fun bindHeatmap(insights: InsightsSummary) {
        val buckets = if (heatmap7dMode) insights.hourly7dAvgMs else insights.hourlyTodayMs
        binding.btnToggleHeatmapMode.text = getString(
            if (heatmap7dMode) R.string.heatmap_mode_7d else R.string.heatmap_mode_today
        )
        binding.hourlyHeatmapView.setData(buckets)

        var peakHour = -1
        var peakMs = 0L
        for (h in 0 until 24) {
            if (buckets[h] > peakMs) {
                peakMs = buckets[h]
                peakHour = h
            }
        }
        val quickCount = if (heatmap7dMode) {
            insights.totalQuickGlances7d
        } else {
            insights.todayReport.quickGlanceCount
        }
        binding.tvHeatmapSummary.text = if (peakHour >= 0 && peakMs > 0L) {
            getString(
                R.string.heatmap_summary_fmt,
                peakHour,
                formatDuration(this, peakMs),
                quickCount
            )
        } else {
            getString(R.string.heatmap_empty)
        }
    }

    private fun bindTimeline(report: DailyReport) {
        val today = LocalDate.now()
        val suffix = when (selectedDate) {
            today -> getString(R.string.date_today_suffix)
            today.minusDays(1) -> getString(R.string.date_yesterday_suffix)
            else -> ""
        }
        binding.tvCurrentDate.text = "${selectedDate}$suffix"
        binding.btnNextDay.isEnabled = selectedDate.isBefore(today)

        binding.tvTimelineSummary.text = getString(
            R.string.timeline_summary_fmt,
            report.totalPickups,
            report.quickGlanceCount,
            formatDuration(this, report.totalScreenTimeMs)
        )

        adapter.submitList(report.sessions)
        binding.tvEmptyState.visibility = if (report.sessions.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showExportDialog() {
        val options = arrayOf(
            getString(R.string.export_opt_timeline),
            getString(R.string.export_opt_summary)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_export_title))
            .setItems(options) { _, which ->
                val dateTag = LocalDate.now().toString().replace("-", "")
                if (which == 0) {
                    pendingExportMode = ExportMode.TIMELINE
                    createCsvLauncher.launch("screen_timeline_$dateTag.csv")
                } else {
                    pendingExportMode = ExportMode.SUMMARY
                    createCsvLauncher.launch("daily_rhythm_summary_$dateTag.csv")
                }
            }
            .show()
    }

    private fun writeCsvToUri(uri: Uri, mode: ExportMode) {
        uiScope.launch {
            val success = withContext(Dispatchers.IO) {
                try {
                    val reports = analyzer.getAllDailyReports()
                    val csvText = when (mode) {
                        ExportMode.TIMELINE -> CsvExporter.exportTimelineCsv(this@MainActivity, reports)
                        ExportMode.SUMMARY -> CsvExporter.exportDailySummaryCsv(this@MainActivity, reports)
                    }
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(csvText.toByteArray(Charsets.UTF_8))
                    }
                    true
                } catch (e: Exception) {
                    false
                }
            }
            Toast.makeText(
                this@MainActivity,
                getString(if (success) R.string.toast_export_ok else R.string.toast_export_fail),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun writeBackupToUri(uri: Uri) {
        uiScope.launch {
            val count = withContext(Dispatchers.IO) {
                try {
                    val (jsonText, total) = BackupManager.exportBackupJson(dbHelper)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(jsonText.toByteArray(Charsets.UTF_8))
                    }
                    total
                } catch (e: Exception) {
                    -1
                }
            }
            val msg = if (count >= 0) {
                getString(R.string.toast_backup_ok, count)
            } else {
                getString(R.string.toast_backup_fail)
            }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun restoreBackupFromUri(uri: Uri) {
        uiScope.launch {
            val inserted = withContext(Dispatchers.IO) {
                try {
                    val jsonText = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: return@withContext -1
                    BackupManager.restoreBackupJson(dbHelper, jsonText)
                } catch (e: Exception) {
                    -1
                }
            }
            if (inserted >= 0) {
                refreshAllViews()
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.toast_restore_ok, inserted),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    this@MainActivity,
                    getString(R.string.toast_restore_fail),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}
