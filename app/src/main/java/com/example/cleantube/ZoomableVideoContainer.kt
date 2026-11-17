package com.example.cleantube

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout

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

    private fun applyScale(scale: Float) {
        findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)?.apply {
            scaleX = scale
            scaleY = scale
        }
        onZoomChanged?.invoke(zoomState.isZoomed)
    }
}