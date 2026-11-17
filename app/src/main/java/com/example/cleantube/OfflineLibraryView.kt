package com.example.cleantube

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class OfflineLibraryView(
    context: Context,
    private val repository: OfflineRepository,
    private val onBack: () -> Unit,
    private val onPlay: (OfflineItem) -> Unit
) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        setBackgroundColor(resources.getColor(R.color.library_background, context.theme))
        LayoutInflater.from(context).inflate(R.layout.offline_library_screen, this, true)
        findViewById<Button>(R.id.library_back_button).setOnClickListener { onBack() }
        refresh()
    }

    fun refresh() {
        val savedItems = repository.items()
        val scrollView = findViewById<ScrollView>(R.id.library_scroll)
        val scrollPosition = scrollView.scrollY
        val list = findViewById<LinearLayout>(R.id.library_items)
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
                text = item.status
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
            card.findViewById<Button>(R.id.library_play_button).apply {
                isEnabled = item.status == "COMPLETED" && item.isCompleted
                setOnClickListener { onPlay(item) }
            }
            card.findViewById<Button>(R.id.library_delete_button).setOnClickListener {
                repository.delete(item)
                refresh()
            }
            list.addView(card)
        }
        scrollView.post { scrollView.scrollTo(0, scrollPosition) }
    }
}
