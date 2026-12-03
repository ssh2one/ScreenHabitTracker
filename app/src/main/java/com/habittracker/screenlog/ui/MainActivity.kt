package com.habittracker.screenlog.ui

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.habittracker.screenlog.data.DailyReport
import com.habittracker.screenlog.data.EventDatabaseHelper
import com.habittracker.screenlog.data.SessionAnalyzer
import com.habittracker.screenlog.data.UsageLogCollector
import com.habittracker.screenlog.data.formatDuration
import com.habittracker.screenlog.databinding.ActivityMainBinding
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

    private val shortTimeFmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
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

        setupClicks()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionState()
        if (collector.hasUsageStatsPermission()) {
            syncAndRender(showToast = false)
        } else {
            renderSelectedDate()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
    }

    private fun setupClicks() {
        binding.btnGrantPermission.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }

        binding.btnSync.setOnClickListener {
            if (!collector.hasUsageStatsPermission()) {
                Toast.makeText(this, "请先开启「使用情况访问权限」", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                return@setOnClickListener
            }
            syncAndRender(showToast = true)
        }

        binding.btnExport.setOnClickListener {
            showExportDialog()
        }

        binding.btnPrevDay.setOnClickListener {
            selectedDate = selectedDate.minusDays(1)
            renderSelectedDate()
        }

        binding.btnNextDay.setOnClickListener {
            if (selectedDate.isBefore(LocalDate.now())) {
                selectedDate = selectedDate.plusDays(1)
                renderSelectedDate()
            }
        }

        binding.tvCurrentDate.setOnClickListener {
            DatePickerDialog(
                this,
                { _, year, month, day ->
                    val picked = LocalDate.of(year, month + 1, day)
                    if (!picked.isAfter(LocalDate.now())) {
                        selectedDate = picked
                        renderSelectedDate()
                    }
                },
                selectedDate.year,
                selectedDate.monthValue - 1,
                selectedDate.dayOfMonth
            ).show()
        }
    }

    private fun updatePermissionState() {
        val granted = collector.hasUsageStatsPermission()
        binding.layoutPermissionBanner.visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun syncAndRender(showToast: Boolean) {
        uiScope.launch {
            val inserted = withContext(Dispatchers.IO) {
                collector.syncFromSystem()
            }
            renderSelectedDate()
            if (showToast) {
                Toast.makeText(
                    this@MainActivity,
                    "同步完成，新增 $inserted 条系统事件",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun renderSelectedDate() {
        val today = LocalDate.now()
        val suffix = when (selectedDate) {
            today -> " (今天)"
            today.minusDays(1) -> " (昨天)"
            else -> ""
        }
        binding.tvCurrentDate.text = "${selectedDate}$suffix"
        binding.btnNextDay.isEnabled = selectedDate.isBefore(today)

        uiScope.launch {
            val (report, totalEvents) = withContext(Dispatchers.IO) {
                analyzer.getDailyReport(selectedDate) to dbHelper.getTotalEventCount()
            }
            bindReport(report, totalEvents)
        }
    }

    private fun bindReport(report: DailyReport, totalEvents: Int) {
        val sleep = report.sleepEstimate
        binding.tvSleepSummary.text = if (sleep != null) {
            val sleepStr = shortTimeFmt.format(Instant.ofEpochMilli(sleep.sleepStartTime))
            val wakeStr = hmFmt.format(Instant.ofEpochMilli(sleep.wakeUpTime))
            val briefNote = if (sleep.briefWakeCount > 0) {
                " · 夜间短亮屏 ${sleep.briefWakeCount} 次"
            } else {
                ""
            }
            "入睡 $sleepStr → 起床 $wakeStr（${formatDuration(sleep.durationMs)}$briefNote）"
        } else {
            "暂无完整夜间息屏区间（需至少连续息屏 2 小时）"
        }

        val topAppText = report.topApps(1).firstOrNull()?.let {
            " · 最常用：${it.appName}"
        } ?: ""
        binding.tvDailyStats.text =
            "当日亮屏 ${report.totalPickups} 次 · 累计 ${formatDuration(report.totalScreenTimeMs)}$topAppText"

        binding.tvSyncStatus.text = "本地已持久化 $totalEvents 条原始事件（每 6 小时自动增量同步）"

        adapter.submitList(report.sessions)
        binding.tvEmptyState.visibility = if (report.sessions.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showExportDialog() {
        val options = arrayOf(
            "亮屏时间轴明细 CSV（每次开/关屏与App时长）",
            "每日作息汇总 CSV（睡眠估算 + 每日汇总 + Top3）"
        )
        AlertDialog.Builder(this)
            .setTitle("选择导出内容（UTF-8 BOM，Excel 直接打开不乱码）")
            .setItems(options) { _, which ->
                val dateTag = LocalDate.now().toString().replace("-", "")
                if (which == 0) {
                    pendingExportMode = ExportMode.TIMELINE
                    createCsvLauncher.launch("screen_timeline_$dateTag.csv")
                } else {
                    pendingExportMode = ExportMode.SUMMARY
                    createCsvLauncher.launch("daily_sleep_summary_$dateTag.csv")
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
                        ExportMode.TIMELINE -> CsvExporter.exportTimelineCsv(reports)
                        ExportMode.SUMMARY -> CsvExporter.exportDailySummaryCsv(reports)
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
                if (success) "CSV 导出成功" else "导出失败，请重试",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
