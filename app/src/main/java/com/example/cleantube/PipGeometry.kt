package com.example.cleantube

import kotlin.math.roundToInt

data class VideoRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

object PipGeometry {
    fun aspectRatio(ratio: Float): Float =
        (if (ratio.isFinite() && ratio > 0f) ratio else 16f / 9f).coerceIn(1f / 2.39f, 2.39f)

    fun fitVideo(bounds: VideoRect, ratio: Float): VideoRect {
        if (bounds.width <= 0 || bounds.height <= 0 || !ratio.isFinite() || ratio <= 0f) return bounds
        val width = minOf(bounds.width, (bounds.height * ratio).roundToInt()).coerceAtLeast(1)
        val height = minOf(bounds.height, (bounds.width / ratio).roundToInt()).coerceAtLeast(1)
        val left = bounds.left + (bounds.width - width) / 2
        val top = bounds.top + (bounds.height - height) / 2
        return VideoRect(left, top, left + width, top + height)
    }
}