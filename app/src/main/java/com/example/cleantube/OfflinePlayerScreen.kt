package com.example.cleantube

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.FrameLayout
import androidx.media3.ui.PlayerView

class OfflinePlayerScreen(
    context: Context,
    title: String,
    isAudioOnly: Boolean,
    onBack: () -> Unit,
    onFullscreen: () -> Unit,
    onZoom: () -> Unit
) : FrameLayout(context) {
    val playerView: PlayerView
    private val zoomContainer: ZoomableVideoContainer
    private val zoomButton: TextView
    private val fullscreenButton: TextView
    private val titleView: TextView
    private val backButton: TextView
    private val isAudioOnly: Boolean
    var onVideoBoundsChanged: (() -> Unit)? = null

    init {
        LayoutInflater.from(context).inflate(R.layout.offline_player_screen, this, true)
        playerView = findViewById(R.id.offline_player_view)
        zoomContainer = findViewById(R.id.offline_zoom_container)
        zoomButton = findViewById(R.id.offline_zoom_button)
        fullscreenButton = findViewById(R.id.offline_fullscreen_button)
        titleView = findViewById(R.id.offline_player_title)
        backButton = findViewById(R.id.offline_player_back_button)
        this.isAudioOnly = isAudioOnly
        titleView.text = title
        zoomButton.visibility = if (isAudioOnly) View.GONE else View.VISIBLE
        fullscreenButton.visibility = if (isAudioOnly) View.GONE else View.VISIBLE
        backButton.setOnClickListener { onBack() }
        fullscreenButton.setOnClickListener { onFullscreen() }
        zoomButton.setOnClickListener { onZoom() }
        zoomContainer.onZoomChanged = { isZoomed ->
            zoomButton.setText(if (isZoomed) R.string.player_zoom_reset else R.string.player_zoom_in)
            zoomButton.contentDescription = context.getString(
                if (isZoomed) R.string.player_zoom_reset_description
                else R.string.player_zoom_in_description
            )
            onVideoBoundsChanged?.invoke()
        }
    }

    fun setFullscreen(fullscreen: Boolean) {
        fullscreenButton.setText(
            if (fullscreen) R.string.player_exit_fullscreen else R.string.player_fullscreen
        )
        fullscreenButton.contentDescription = context.getString(
            if (fullscreen) R.string.player_exit_fullscreen
            else R.string.player_fullscreen_description
        )
        zoomContainer.setZoomEnabled(fullscreen && !isAudioOnly)
    }

    fun toggleZoom() {
        zoomContainer.toggleZoom()
    }

    fun resetZoom() {
        zoomContainer.resetZoom()
    }

    fun setInPictureInPicture(inPictureInPicture: Boolean) {
        playerView.useController = !inPictureInPicture
        findViewById<View>(R.id.offline_player_toolbar).visibility =
            if (inPictureInPicture) View.GONE else View.VISIBLE
    }
}