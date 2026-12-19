package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Test

class WatchChromePolicyTest {
    private fun ext(
        found: Boolean = true,
        position: String = "fixed",
        display: String = "block",
        visibility: String = "visible",
        top: Int = 744,
        bottom: Int = 800,
        viewport: Int = 800
    ) = WatchChromePolicy.extensionDp(found, position, display, visibility, top, bottom, viewport)

    @Test
    fun aFixedBarAtTheBottomIsPushedDownByItsHeight() {
        assertEquals(56, ext())
    }

    @Test
    fun noBarMeansNothingToDo() {
        assertEquals(0, ext(found = false))
    }

    @Test
    fun aBarThatIsNotFixedOrNotShownIsLeftAlone() {
        assertEquals(0, ext(position = "absolute"))
        assertEquals(0, ext(display = "none"))
        assertEquals(0, ext(visibility = "hidden"))
    }

    @Test
    fun aBarThatIsNotAtTheBottomEdgeIsLeftAlone() {
        assertEquals(0, ext(bottom = 700))
        assertEquals(56, ext(bottom = 798))
    }

    @Test
    fun heightsOutsideTheSaneRangeAreLeftAlone() {
        assertEquals(0, ext(top = 790))
        assertEquals(0, ext(top = 500))
        assertEquals(24, ext(top = 776))
        assertEquals(140, ext(top = 660))
    }

    @Test
    fun theContentMarginIsTheBarLessTheExtension() {
        assertEquals(8, WatchChromePolicy.contentMarginDp(64, 56))
        assertEquals(64, WatchChromePolicy.contentMarginDp(64, 0))
        assertEquals(-36, WatchChromePolicy.contentMarginDp(64, 100))
    }
}
