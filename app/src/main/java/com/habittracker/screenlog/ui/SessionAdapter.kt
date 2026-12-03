package com.habittracker.screenlog.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.habittracker.screenlog.data.ScreenSession
import com.habittracker.screenlog.data.formatDuration
import com.habittracker.screenlog.databinding.ItemSessionBinding
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class SessionAdapter : RecyclerView.Adapter<SessionAdapter.SessionViewHolder>() {

    private val items = mutableListOf<ScreenSession>()
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")
        .withZone(ZoneId.systemDefault())

    fun submitList(newItems: List<ScreenSession>) {
        items.clear()
        items.addAll(newItems.reversed())
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SessionViewHolder {
        val binding = ItemSessionBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SessionViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SessionViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class SessionViewHolder(
        private val binding: ItemSessionBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(session: ScreenSession) {
            val startStr = timeFmt.format(Instant.ofEpochMilli(session.startTime))
            val endStr = if (session.isOngoing) {
                "使用中"
            } else {
                timeFmt.format(Instant.ofEpochMilli(session.endTime))
            }

            binding.tvTimeRange.text = "$startStr → $endStr"
            binding.tvDurationBadge.text = formatDuration(session.durationMs)

            val lastApp = session.lastAppBeforeOff
            binding.tvLastApp.text = if (lastApp != null) {
                "息屏前：${lastApp.appName} (${formatDuration(lastApp.durationMs)})"
            } else {
                "息屏前：仅亮屏 / 桌面查看"
            }

            binding.tvAppBreakdown.text = if (session.appUsages.isEmpty()) {
                "本次亮屏未打开第三方应用"
            } else {
                session.appUsages.joinToString("  ·  ") {
                    "${it.appName} ${formatDuration(it.durationMs)}"
                }
            }
        }
    }
}
