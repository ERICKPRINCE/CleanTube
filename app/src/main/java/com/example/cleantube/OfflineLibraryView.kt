package com.example.cleantube

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class OfflineLibraryView(
    context: Context,
    private val repository: OfflineRepository,
    private val onBack: () -> Unit,
    private val onPlay: (OfflineItem) -> Unit
) : LinearLayout(context) {
    private val list = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(16, 8, 16, 16)
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.WHITE)
        val top = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 16, 16, 8)
        }
        top.addView(TextView(context).apply {
            text = "Offline Library"
            textSize = 20f
            setTextColor(Color.BLACK)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        top.addView(Button(context).apply {
            text = "Back to YouTube"
            setOnClickListener { onBack() }
        })
        addView(top)
        addView(ScrollView(context).apply { addView(list) }, LayoutParams(-1, 0, 1f))
        refresh()
    }

    fun refresh() {
        list.removeAllViews()
        repository.items().forEach { item ->
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(12, 12, 12, 12)
                setBackgroundColor(Color.rgb(245, 245, 245))
            }
            card.addView(TextView(context).apply {
                text = item.title
                textSize = 16f
                setTextColor(Color.BLACK)
            })
            card.addView(TextView(context).apply {
                text = "${item.actualResolution ?: item.formatLabel} • " +
                    "${item.actualSizeMb ?: "Size unavailable"} • ${item.status}" +
                    (item.errorReason?.let { "\n$it" } ?: "")
                setTextColor(Color.DKGRAY)
            })
            val actions = LinearLayout(context)
            actions.addView(Button(context).apply {
                text = "Play"
                isEnabled = item.status == "COMPLETED" && item.isCompleted
                setOnClickListener { onPlay(item) }
            })
            actions.addView(Button(context).apply {
                text = "Delete"
                setOnClickListener {
                    repository.delete(item)
                    refresh()
                }
            })
            card.addView(actions)
            list.addView(card, LayoutParams(-1, LayoutParams.WRAP_CONTENT).apply {
                setMargins(0, 0, 0, 12)
            })
        }
        if (repository.items().isEmpty()) {
            list.addView(TextView(context).apply {
                text = "No offline videos yet."
                setTextColor(Color.DKGRAY)
                setPadding(0, 24, 0, 0)
            })
        }
    }
}
