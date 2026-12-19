package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoZoomStateTest {
    @Test
    fun zoomIsBoundedAndResettable() {
        val zoom = VideoZoomState(maximumScale = 2.5f)

        assertEquals(2f, zoom.scaleBy(2f), 0f)
        assertEquals(2.5f, zoom.scaleBy(2f), 0f)
        assertTrue(zoom.isZoomed)
        assertEquals(1f, zoom.reset(), 0f)
        assertFalse(zoom.isZoomed)
    }

    @Test
    fun zoomDoesNotGoBelowOneAndRejectsInvalidFactors() {
        val zoom = VideoZoomState()
        zoom.scaleBy(2f)

        assertEquals(1f, zoom.scaleBy(0.1f), 0f)
        assertEquals(1f, zoom.scaleBy(Float.NaN), 0f)
        assertEquals(1f, zoom.scaleBy(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, zoom.scaleBy(-1f), 0f)
    }
}