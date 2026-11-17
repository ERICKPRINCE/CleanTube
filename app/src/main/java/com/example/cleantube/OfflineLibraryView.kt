package com.example.cleantube

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

class OfflineLibraryView(
    context: Context,
    private val repository: OfflineRepository,
    private val onBack: () -> Unit,
    private val onPlay: (OfflineItem) -> Unit,
    private val onDownloadControl: (OfflineItem, String) -> Unit
) : LinearLayout(context) {
    private val progressViews = mutableMapOf<String, Pair<ProgressBar, TextView>>()
    private val boundItems = mutableMapOf<String, OfflineItem>()
    init {
        orientation = VERTICAL
        setBackgroundColor(resources.getColor(R.color.library_background, context.theme))
        LayoutInflater.from(context).inflate(R.layout.offline_library_screen, this, true)
        findViewById<Button>(R.id.library_back_button).setOnClickListener { onBack() }
        refresh()
    }

    fun refresh() {
        renderItems(repository.items())
    }

    fun renderItems(savedItems: List<OfflineItem>) {
        val scrollView = findViewById<ScrollView>(R.id.library_scroll)
        val scrollPosition = scrollView.scrollY
        val list = findViewById<LinearLayout>(R.id.library_items)
        progressViews.clear()
        boundItems.clear()
        list.removeAllViews()
        findViewById<TextView>(R.id.library_count).text = resources.getQuantityString(
            R.plurals.library_saved_count,
            savedItems.size,
            savedItems.size
        )

        if (savedItems.isEmpty()) {
            val emptyState = LayoutInflater.from(context)
                .inflate(R.layout.offline_library_empty, list, false)
            emptyState.findViewById<Button>(R.id.library_browse_button)
                .setOnClickListener { onBack() }
            list.addView(emptyState)
            scrollView.post { scrollView.scrollTo(0, scrollPosition) }
            return
        }

        savedItems.forEach { item ->
            val card = LayoutInflater.from(context)
                .inflate(R.layout.offline_library_item, list, false)
            card.findViewById<ImageView>(R.id.library_media_icon).apply {
                contentDescription = context.getString(
                    if (item.isAudioOnly) R.string.library_audio_item else R.string.library_video_item
                )
                setImageResource(
                    if (item.isAudioOnly) R.drawable.ic_library_audio else R.drawable.ic_library_video
                )
            }
            card.findViewById<TextView>(R.id.library_item_title).text = item.title
            card.findViewById<TextView>(R.id.library_item_channel).apply {
                if (item.channel.isBlank()) {
                    visibility = View.GONE
                } else {
                    text = item.channel
                }
            }
            card.findViewById<TextView>(R.id.library_item_details).text =
                "${item.actualResolution ?: item.formatLabel} • " +
                    "${item.actualSizeMb ?: context.getString(R.string.library_size_unavailable)}"
            card.findViewById<TextView>(R.id.library_item_status).apply {
                text = context.getString(
                    when (item.status) {
                        "COMPLETED" -> R.string.library_status_completed
                        "DOWNLOADING" -> R.string.library_status_downloading
                        "QUEUED" -> R.string.library_status_queued
                        "PAUSED" -> R.string.library_status_paused
                        "FAILED", "ERROR" -> R.string.library_status_failed
                        else -> R.string.library_status_saved
                    }
                )
                setTextColor(resources.getColor(
                    when (item.status) {
                        "COMPLETED" -> R.color.library_success
                        "FAILED", "ERROR" -> R.color.library_error
                        else -> R.color.library_accent
                    },
                    context.theme
                ))
                setBackgroundResource(
                    when (item.status) {
                        "COMPLETED" -> R.drawable.library_status_complete
                        "FAILED", "ERROR" -> R.drawable.library_status_failed
                        else -> R.drawable.library_status_pending
                    }
                )
            }
            card.findViewById<TextView>(R.id.library_item_error).apply {
                item.errorReason?.let { errorReason ->
                    text = errorReason
                    visibility = View.VISIBLE
                } ?: run {
                    visibility = View.GONE
                }
            }
            progressViews[item.id] =
                card.findViewById<ProgressBar>(R.id.library_download_progress_bar) to
                    card.findViewById(R.id.library_download_progress_text)
            boundItems[item.id] = item
            updateItemProgress(item, repository.downloadProgress.value[item.id])
            card.findViewById<Button>(R.id.library_play_button).apply {
                text = context.getString(
                    when (item.status) {
                        "DOWNLOADING" -> R.string.download_pause
                        "PAUSED" -> R.string.download_resume
                        "QUEUED" -> R.string.download_queued
                        else -> R.string.library_play_button
                    }
                )
                isEnabled = when (item.status) {
                    "DOWNLOADING", "PAUSED" -> true
                    else -> item.status == "COMPLETED" && item.isCompleted
                }
                setOnClickListener {
                    when (item.status) {
                        "DOWNLOADING" -> onDownloadControl(item, OfflineDownloadService.ACTION_PAUSE)
                        "PAUSED" -> onDownloadControl(item, OfflineDownloadService.ACTION_RESUME)
                        "COMPLETED" -> if (item.isCompleted) onPlay(item)
                    }
                }
            }
            card.findViewById<Button>(R.id.library_delete_button).apply {
                text = context.getString(
                    if (item.status in setOf("DOWNLOADING", "QUEUED", "PAUSED")) {
                        R.string.download_cancel
                    } else {
                        R.string.library_delete_button
                    }
                )
                setOnClickListener {
                    if (item.status in setOf("DOWNLOADING", "QUEUED", "PAUSED")) {
                        onDownloadControl(item, OfflineDownloadService.ACTION_CANCEL)
                    } else {
                        repository.delete(item)
                        refresh()
                    }
                }
            }
            list.addView(card)
        }
        scrollView.post { scrollView.scrollTo(0, scrollPosition) }
    }

    fun updateProgress(progress: Map<String, DownloadProgress>) {
        boundItems.forEach { (id, item) -> updateItemProgress(item, progress[id]) }
    }

    private fun updateItemProgress(item: OfflineItem, progress: DownloadProgress?) {
        val (bar, label) = progressViews[item.id] ?: return
        val active = item.status in setOf("DOWNLOADING", "QUEUED", "PAUSED")
        val container = bar.parent as View
        container.visibility = if (active) View.VISIBLE else View.GONE
        if (!active) return

        val displayedProgress = progress ?: if (item.status == "PAUSED") {
            DownloadProgress(
                item.progressPercent,
                item.downloadedBytes,
                item.totalBytes
            )
        } else {
            DownloadProgress.starting()
        }
        label.text = when (item.status) {
            "PAUSED" -> "${context.getString(R.string.download_paused)} · ${displayedProgress.summary()}"
            "QUEUED" -> context.getString(R.string.download_queued)
            else -> displayedProgress.summary()
        }
        bar.isIndeterminate = displayedProgress.isIndeterminate
        if (!bar.isIndeterminate) bar.progress = displayedProgress.percent ?: 0
        bar.visibility = if (item.status == "QUEUED") View.GONE else View.VISIBLE
    }
}
