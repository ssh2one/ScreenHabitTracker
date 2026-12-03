package com.habittracker.screenlog.ui

import android.app.DatePickerDialog
import android.content.Intent
import android.content.res.ColorStateList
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
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.button.MaterialButton
import com.habittracker.screenlog.R
import com.habittracker.screenlog.data.DailyReport
import com.habittracker.screenlog.data.EvaluatedSleepPoint
import com.habittracker.screenlog.data.EventDatabaseHelper
import com.habittracker.screenlog.data.InsightsSummary
import com.habittracker.screenlog.data.PrefsManager
import com.habittracker.screenlog.data.RhythmMode
import com.habittracker.screenlog.data.SessionAnalyzer
import com.habittracker.screenlog.data.SleepRhythmEvaluator
import com.habittracker.screenlog.data.SleepTier
import com.habittracker.screenlog.data.SolarTermHelper
import com.habittracker.screenlog.data.TcmSeason
import com.habittracker.screenlog.data.UsageLogCollector
import com.habittracker.screenlog.data.formatDuration
import com.habittracker.screenlog.databinding.ActivityMainBinding
import com.habittracker.screenlog.databinding.ItemCulpritRowBinding
import com.habittracker.screenlog.export.BackupManager
import com.habittracker.screenlog.export.CsvExporter
import com.habittracker.screenlog.widget.SleepWidgetProvider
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
import java.time.temporal.ChronoUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var collector: UsageLogCollector
    private lateinit var analyzer: SessionAnalyzer
    private lateinit var dbHelper: EventDatabaseHelper
    private lateinit var prefs: PrefsManager
    private val adapter = SessionAdapter()
    private val uiScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var selectedDate: LocalDate = LocalDate.now()
    private var pendingExportMode: ExportMode = ExportMode.TIMELINE
    private var heatmapPeriodMode: Boolean = false
    private var cachedInsights: InsightsSummary? = null
    private var cachedTotalEvents: Int = 0
    private var lastAutoSyncMs: Long = 0L

    private var activeRangePreset: RangePreset = RangePreset.DAYS_7
    private var customStartDate: LocalDate = LocalDate.now().minusDays(13)
    private var customEndDate: LocalDate = LocalDate.now()

    private val hmFmt = DateTimeFormatter.ofPattern("HH:mm")
        .withZone(ZoneId.systemDefault())
    private val shortMdFmt = DateTimeFormatter.ofPattern("MM/dd")

    private enum class ExportMode {
        TIMELINE, SUMMARY
    }

    private enum class RangePreset {
        DAYS_7, DAYS_14, DAYS_30, CUSTOM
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
        prefs = PrefsManager(this)

        SyncWorker.schedule(this)

        binding.rvTimeline.layoutManager = LinearLayoutManager(this)
        binding.rvTimeline.adapter = adapter

        setupNavigation()
        setupClicks()
        updateRangeButtonStyles()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionState()
        val now = System.currentTimeMillis()
        if (collector.hasUsageStatsPermission() && (now - lastAutoSyncMs >= AUTO_SYNC_COOLDOWN_MS)) {
            lastAutoSyncMs = now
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
            lastAutoSyncMs = System.currentTimeMillis()
            syncAndRefresh(showToast = true)
        }

        binding.btnMore.setOnClickListener { anchor ->
            showOverflowMenu(anchor)
        }

        binding.btnRange7d.setOnClickListener { selectRangePreset(RangePreset.DAYS_7) }
        binding.btnRange14d.setOnClickListener { selectRangePreset(RangePreset.DAYS_14) }
        binding.btnRange30d.setOnClickListener { selectRangePreset(RangePreset.DAYS_30) }
        binding.btnRangeCustom.setOnClickListener { showCustomRangePickers() }

        binding.btnToggleRhythmMode.setOnClickListener {
            prefs.rhythmMode = if (prefs.rhythmMode == RhythmMode.MODERN) {
                RhythmMode.TCM_SEASONAL
            } else {
                RhythmMode.MODERN
            }
            cachedInsights?.let { bindInsights(it, cachedTotalEvents) }
            SleepWidgetProvider.updateAllWidgets(this)
        }

        binding.btnToggleHeatmapMode.setOnClickListener {
            heatmapPeriodMode = !heatmapPeriodMode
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

    private fun selectRangePreset(preset: RangePreset) {
        activeRangePreset = preset
        updateRangeButtonStyles()
        refreshAllViews()
    }

    private fun showCustomRangePickers() {
        val today = LocalDate.now()
        val startPicker = DatePickerDialog(
            this,
            { _, sYear, sMonth, sDay ->
                val pickedStart = LocalDate.of(sYear, sMonth + 1, sDay).let {
                    if (it.isAfter(today)) today else it
                }
                val endPicker = DatePickerDialog(
                    this,
                    { _, eYear, eMonth, eDay ->
                        val pickedEnd = LocalDate.of(eYear, eMonth + 1, eDay).let {
                            if (it.isAfter(today)) today else it
                        }
                        if (pickedStart.isAfter(pickedEnd)) {
                            customStartDate = pickedEnd
                            customEndDate = pickedStart
                        } else {
                            customStartDate = pickedStart
                            customEndDate = pickedEnd
                        }
                        // Cap extreme range at 90 days to protect Canvas height
                        val span = ChronoUnit.DAYS.between(customStartDate, customEndDate)
                        if (span > 89) {
                            customStartDate = customEndDate.minusDays(89)
                        }
                        activeRangePreset = RangePreset.CUSTOM
                        updateRangeButtonStyles()
                        refreshAllViews()
                    },
                    customEndDate.year,
                    customEndDate.monthValue - 1,
                    customEndDate.dayOfMonth
                )
                endPicker.setTitle(getString(R.string.dialog_pick_end))
                endPicker.show()
            },
            customStartDate.year,
            customStartDate.monthValue - 1,
            customStartDate.dayOfMonth
        )
        startPicker.setTitle(getString(R.string.dialog_pick_start))
        startPicker.show()
    }

    private fun getActiveDateRange(): Pair<LocalDate, LocalDate> {
        val today = LocalDate.now()
        return when (activeRangePreset) {
            RangePreset.DAYS_7 -> today.minusDays(6) to today
            RangePreset.DAYS_14 -> today.minusDays(13) to today
            RangePreset.DAYS_30 -> today.minusDays(29) to today
            RangePreset.CUSTOM -> customStartDate to customEndDate
        }
    }

    private fun getActiveRangeLabel(): String {
        return when (activeRangePreset) {
            RangePreset.DAYS_7 -> getString(R.string.range_label_days, 7)
            RangePreset.DAYS_14 -> getString(R.string.range_label_days, 14)
            RangePreset.DAYS_30 -> getString(R.string.range_label_days, 30)
            RangePreset.CUSTOM -> "${shortMdFmt.format(customStartDate)}–${shortMdFmt.format(customEndDate)}"
        }
    }

    private fun updateRangeButtonStyles() {
        val activeBg = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.primary_container))
        val activeText = ContextCompat.getColor(this, R.color.primary)
        val inactiveBg = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.card_bg))
        val inactiveText = ContextCompat.getColor(this, R.color.text_secondary)

        fun styleBtn(btn: MaterialButton, selected: Boolean) {
            btn.backgroundTintList = if (selected) activeBg else inactiveBg
            btn.setTextColor(if (selected) activeText else inactiveText)
        }

        styleBtn(binding.btnRange7d, activeRangePreset == RangePreset.DAYS_7)
        styleBtn(binding.btnRange14d, activeRangePreset == RangePreset.DAYS_14)
        styleBtn(binding.btnRange30d, activeRangePreset == RangePreset.DAYS_30)
        styleBtn(binding.btnRangeCustom, activeRangePreset == RangePreset.CUSTOM)

        binding.btnRangeCustom.text = if (activeRangePreset == RangePreset.CUSTOM) {
            "${shortMdFmt.format(customStartDate)}–${shortMdFmt.format(customEndDate)}"
        } else {
            getString(R.string.range_custom)
        }
    }

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, getString(R.string.menu_target_bedtime))
        popup.menu.add(0, 2, 1, getString(R.string.menu_language))
        popup.menu.add(0, 3, 2, getString(R.string.menu_export_csv))
        popup.menu.add(0, 4, 3, getString(R.string.menu_backup_json))
        popup.menu.add(0, 5, 4, getString(R.string.menu_restore_json))

        popup.setOnMenuItemClickListener { item ->
            val dateTag = LocalDate.now().toString().replace("-", "")
            when (item.itemId) {
                1 -> showTargetBedtimeDialog()
                2 -> showLanguageDialog()
                3 -> showExportDialog()
                4 -> createBackupLauncher.launch("screen_rhythm_backup_$dateTag.json")
                5 -> openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            }
            true
        }
        popup.show()
    }

    private fun showTargetBedtimeDialog() {
        val candidates = intArrayOf(-150, -120, -90, -60, -30, 0, 30, 60)
        val labels = candidates.map { SleepRhythmEvaluator.formatRelativeMinutes(it) }.toTypedArray()
        val currentIdx = candidates.indexOf(prefs.modernTargetBedtimeMinutes).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_bedtime_title))
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val chosenMin = candidates[which]
                prefs.modernTargetBedtimeMinutes = chosenMin
                cachedInsights?.let { bindInsights(it, cachedTotalEvents) }
                SleepWidgetProvider.updateAllWidgets(this)
                Toast.makeText(
                    this,
                    getString(R.string.toast_bedtime_saved, labels[which]),
                    Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            }
            .show()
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
            SleepWidgetProvider.updateAllWidgets(this@MainActivity)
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
        val (rangeStart, rangeEnd) = getActiveDateRange()
        uiScope.launch {
            val data = withContext(Dispatchers.IO) {
                val insights = analyzer.getInsightsSummary(rangeStart, rangeEnd)
                val timelineReport = if (selectedDate == LocalDate.now()) {
                    insights.todayReport
                } else {
                    analyzer.getDailyReport(selectedDate)
                }
                val totalEvents = dbHelper.getTotalEventCount()
                Triple(insights, timelineReport, totalEvents)
            }
            cachedInsights = data.first
            cachedTotalEvents = data.third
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
        val mode = prefs.rhythmMode
        val targetMin = prefs.modernTargetBedtimeMinutes
        val today = insights.todayReport
        val sleep = today.sleepEstimate
        val rangeLabel = getActiveRangeLabel()

        // Hero Card 1: Last Night Sleep
        if (sleep != null) {
            binding.tvHeroSleepDuration.text = formatDuration(this, sleep.durationMs)
            val bedStr = hmFmt.format(Instant.ofEpochMilli(sleep.sleepStartTime))
            val wakeStr = hmFmt.format(Instant.ofEpochMilli(sleep.wakeUpTime))
            binding.tvHeroSleepRange.text = getString(R.string.sleep_range_fmt, bedStr, wakeStr)

            val tier = SleepRhythmEvaluator.evaluate(today.date, sleep, mode, targetMin)
            bindTierPill(tier)

            binding.tvSleepQualityBadge.visibility = View.VISIBLE
            binding.tvSleepQualityBadge.text = when (sleep.briefWakeCount) {
                0 -> getString(R.string.sleep_clean_night)
                1 -> getString(R.string.sleep_brief_fmt, 1)
                else -> getString(R.string.sleep_brief_plural_fmt, sleep.briefWakeCount)
            }
        } else {
            binding.tvHeroSleepDuration.text = "--"
            binding.tvHeroSleepRange.text = getString(R.string.sleep_no_data)
            binding.tvSleepTierBadge.visibility = View.GONE
            binding.tvSleepQualityBadge.visibility = View.GONE
        }

        // KPI Row
        binding.tvKpiScreenTime.text = formatDuration(this, today.totalScreenTimeMs)
        binding.tvKpiPickups.text = today.totalPickups.toString()
        val pct = if (today.totalPickups > 0) {
            (today.quickGlanceCount * 100) / today.totalPickups
        } else {
            0
        }
        binding.tvKpiQuickGlances.text = getString(R.string.kpi_quick_pct_fmt, today.quickGlanceCount, pct)

        // Hero Card 2: Sleep & Wake Rhythm + Mode Toggle + TCM Banner
        binding.tvSleepTrendTitle.text = getString(R.string.card_sleep_trend_title_fmt, rangeLabel)
        binding.btnToggleRhythmMode.text = getString(
            if (mode == RhythmMode.MODERN) R.string.mode_modern else R.string.mode_tcm
        )

        if (mode == RhythmMode.MODERN) {
            binding.layoutSeasonBanner.visibility = View.GONE
            binding.tvSleepTrendSub.text = getString(
                R.string.card_sleep_trend_sub_modern,
                SleepRhythmEvaluator.formatRelativeMinutes(targetMin)
            )
        } else {
            binding.tvSleepTrendSub.text = getString(R.string.card_sleep_trend_sub_tcm)
            binding.layoutSeasonBanner.visibility = View.VISIBLE
            val seasonInfo = SolarTermHelper.getSeasonInfo(LocalDate.now())
            val termDateStr = shortMdFmt.format(seasonInfo.startTermDate)
            val (titleRes, descRes) = when (seasonInfo.season) {
                TcmSeason.SPRING -> R.string.season_spring_title to R.string.season_spring_desc
                TcmSeason.SUMMER -> R.string.season_summer_title to R.string.season_summer_desc
                TcmSeason.AUTUMN -> R.string.season_autumn_title to R.string.season_autumn_desc
                TcmSeason.WINTER -> R.string.season_winter_title to R.string.season_winter_desc
            }
            binding.tvSeasonTitle.text = getString(titleRes, termDateStr)
            binding.tvSeasonDesc.text = getString(descRes)
        }

        // Range Averages
        val avg = insights.sleepAverages
        binding.tvSleepAverages.text = if (avg != null) {
            getString(
                R.string.sleep_avg_fmt,
                SleepRhythmEvaluator.formatRelativeHour(avg.avgBedRelHour),
                SleepRhythmEvaluator.formatRelativeHour(avg.avgWakeRelHour),
                formatDuration(this, avg.avgDurationMs),
                avg.validNights
            )
        } else {
            getString(R.string.sleep_avg_empty)
        }

        // Evaluate every day's bar individually (handles cross-season ranges accurately)
        val evaluatedPoints = insights.sleepHistory.map { pt ->
            val tier = pt.estimate?.let { est ->
                SleepRhythmEvaluator.evaluate(pt.date, est, mode, targetMin)
            }
            EvaluatedSleepPoint(pt.date, pt.estimate, tier)
        }
        val refBedHour = SleepRhythmEvaluator.getReferenceBedHour(mode, targetMin)
        binding.sleepTrendView.setData(evaluatedPoints, refBedHour)

        // Hero Card 3: 24h Heatmap
        bindHeatmap(insights)

        // Hero Card 4: Bedtime Culprits with real app icons
        binding.tvCulpritsTitle.text = getString(R.string.card_culprits_title_fmt, rangeLabel)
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
                rowBinding.ivCulpritIcon.setImageDrawable(AppIconLoader.getIcon(this, c.packageName))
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

    private fun bindTierPill(tier: SleepTier) {
        val (textRes, bgRes, colorRes) = when (tier) {
            SleepTier.IDEAL_GREEN -> Triple(R.string.tier_ideal, R.drawable.bg_pill_ideal, R.color.sleep_ideal)
            SleepTier.BUFFER_BLUE -> Triple(R.string.tier_buffer, R.drawable.bg_pill_buffer, R.color.sleep_buffer)
            SleepTier.WARN_ORANGE -> Triple(R.string.tier_warn, R.drawable.bg_pill_amber, R.color.sleep_warn)
        }
        binding.tvSleepTierBadge.visibility = View.VISIBLE
        binding.tvSleepTierBadge.text = getString(textRes)
        binding.tvSleepTierBadge.setBackgroundResource(bgRes)
        binding.tvSleepTierBadge.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun bindHeatmap(insights: InsightsSummary) {
        val buckets = if (heatmapPeriodMode) insights.hourlyPeriodAvgMs else insights.hourlyTodayMs
        binding.btnToggleHeatmapMode.text = getString(
            if (heatmapPeriodMode) R.string.heatmap_mode_7d else R.string.heatmap_mode_today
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
        val quickCount = if (heatmapPeriodMode) {
            insights.totalQuickGlancesInRange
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
                SleepWidgetProvider.updateAllWidgets(this@MainActivity)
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

    companion object {
        private const val AUTO_SYNC_COOLDOWN_MS = 15_000L
    }
}
