package com.example.cleantube

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

class ZoomableVideoContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    private val zoomState = VideoZoomState()
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                applyScale(zoomState.scaleBy(detector.scaleFactor))
                return true
            }
        }
    )
    private var zoomEnabled = false
    private var isPinching = false
    var onZoomChanged: ((Boolean) -> Unit)? = null

    fun setZoomEnabled(enabled: Boolean) {
        zoomEnabled = enabled
        if (!enabled) resetZoom()
    }

    fun zoomIn() {
        applyScale(zoomState.scaleBy(1.5f))
    }

    fun toggleZoom() {
        if (zoomState.isZoomed) resetZoom() else zoomIn()
    }

    fun resetZoom() {
        applyScale(zoomState.reset())
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!zoomEnabled) return false
        if (event.pointerCount > 1 || isPinching) {
            isPinching = event.actionMasked != MotionEvent.ACTION_UP &&
                event.actionMasked != MotionEvent.ACTION_CANCEL &&
                event.actionMasked != MotionEvent.ACTION_POINTER_UP
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!zoomEnabled) return false
        scaleDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL ||
            event.actionMasked == MotionEvent.ACTION_POINTER_UP
        ) {
            isPinching = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun applyScale(scale: Float) {
        val surface = findViewById<PlayerView>(R.id.offline_player_view)?.videoSurfaceView
        surface?.apply {
            pivotX = width / 2f
            pivotY = height / 2f
            scaleX = scale
            scaleY = scale
        }
        onZoomChanged?.invoke(zoomState.isZoomed)
    }
}