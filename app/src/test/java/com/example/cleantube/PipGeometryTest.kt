package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Test

class PipGeometryTest {
    @Test
    fun animationSourceExcludesVideoLetterboxing() {
        assertEquals(
            VideoRect(0, 100, 1600, 1000),
            PipGeometry.fitVideo(VideoRect(0, 0, 1600, 1100), 16f / 9f)
        )
        assertEquals(
            VideoRect(350, 50, 1250, 1650),
            PipGeometry.fitVideo(VideoRect(0, 50, 1600, 1650), 9f / 16f)
        )
    }

    @Test
    fun pipRatioAcceptsPortraitAndClampsUnsupportedDimensions() {
        assertEquals(9f / 16f, PipGeometry.aspectRatio(9f / 16f), 0f)
        assertEquals(2.39f, PipGeometry.aspectRatio(10f), 0f)
        assertEquals(1f / 2.39f, PipGeometry.aspectRatio(0.01f), 0f)
        for (invalid in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(16f / 9f, PipGeometry.aspectRatio(invalid), 0f)
        }
    }

    @Test
    fun unknownDimensionsDoNotProduceInvalidBounds() {
        val empty = VideoRect(0, 0, 0, 0)
        val bounds = VideoRect(0, 0, 1600, 900)

        assertEquals(empty, PipGeometry.fitVideo(empty, 16f / 9f))
        assertEquals(bounds, PipGeometry.fitVideo(bounds, Float.NaN))
        assertEquals(bounds, PipGeometry.fitVideo(bounds, 0f))
    }
}