package com.habittracker.screenlog.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.habittracker.screenlog.R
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
            val ctx = binding.root.context
            val startStr = timeFmt.format(Instant.ofEpochMilli(session.startTime))
            val endStr = if (session.isOngoing) {
                ctx.getString(R.string.session_ongoing)
            } else {
                timeFmt.format(Instant.ofEpochMilli(session.endTime))
            }

            binding.tvTimeRange.text = "$startStr → $endStr"
            binding.tvDurationBadge.text = formatDuration(ctx, session.durationMs)
            binding.tvQuickBadge.visibility = if (session.isQuickGlance) View.VISIBLE else View.GONE

            val lastApp = session.lastAppBeforeOff
            if (lastApp != null) {
                binding.ivLastAppIcon.visibility = View.VISIBLE
                binding.ivLastAppIcon.setImageDrawable(AppIconLoader.getIcon(ctx, lastApp.packageName))
                binding.tvLastApp.text = ctx.getString(
                    R.string.session_last_app_fmt,
                    lastApp.appName,
                    formatDuration(ctx, lastApp.durationMs)
                )
            } else {
                binding.ivLastAppIcon.visibility = View.GONE
                binding.tvLastApp.text = ctx.getString(R.string.session_last_app_none)
            }

            binding.tvAppBreakdown.text = if (session.appUsages.isEmpty()) {
                ctx.getString(R.string.session_no_apps)
            } else {
                session.appUsages.joinToString("  ·  ") {
                    "${it.appName} ${formatDuration(ctx, it.durationMs)}"
                }
            }
        }
    }
}
