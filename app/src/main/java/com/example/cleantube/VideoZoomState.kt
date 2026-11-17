package com.example.cleantube

class VideoZoomState(private val maximumScale: Float = 3f) {
    var scale: Float = 1f
        private set

    init {
        require(maximumScale >= 1f && maximumScale.isFinite())
    }

    val isZoomed: Boolean
        get() = scale > 1f

    fun scaleBy(factor: Float): Float {
        if (!factor.isFinite() || factor <= 0f) return scale
        scale = (scale * factor).coerceIn(1f, maximumScale)
        return scale
    }

    fun reset(): Float {
        scale = 1f
        return scale
    }
}