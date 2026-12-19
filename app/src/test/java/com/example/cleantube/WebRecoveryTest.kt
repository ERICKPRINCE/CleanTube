package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRecoveryTest {
    // ---- which page to load again -------------------------------------------------------------------------------

    @Test
    fun anOrdinaryPageIsLoadedAgain() {
        assertEquals("https://m.youtube.com/watch?v=abc", WebRecovery.reloadUrl("https://m.youtube.com/watch?v=abc"))
        assertEquals("http://example.test/", WebRecovery.reloadUrl("  http://example.test/  "))
        assertEquals("HTTPS://M.YOUTUBE.COM/", WebRecovery.reloadUrl("HTTPS://M.YOUTUBE.COM/"))
    }

    @Test
    fun anythingElseGoesBackToTheStartPage() {
        assertEquals(WebRecovery.START_URL, WebRecovery.reloadUrl(""))
        assertEquals(WebRecovery.START_URL, WebRecovery.reloadUrl("   "))
        assertEquals(WebRecovery.START_URL, WebRecovery.reloadUrl("chrome://crash"))
        assertEquals(WebRecovery.START_URL, WebRecovery.reloadUrl("about:blank"))
        assertEquals(WebRecovery.START_URL, WebRecovery.reloadUrl("javascript:void(0)"))
        assertEquals(WebRecovery.START_URL, WebRecovery.reloadUrl("file:///sdcard/page.html"))
    }

    // ---- how often a reload is allowed --------------------------------------------------------------------------

    @Test
    fun threeReloadsInTheWindowAreAllowedAndTheFourthIsNot() {
        val limiter = ReloadLimiter(maxReloads = 3, windowMs = 120_000L)
        assertTrue(limiter.tryReload(0L))
        assertTrue(limiter.tryReload(10_000L))
        assertTrue(limiter.tryReload(20_000L))
        assertFalse(limiter.tryReload(30_000L))
    }

    @Test
    fun theWindowSlidesAndTheEdgeStillCounts() {
        val limiter = ReloadLimiter(maxReloads = 3, windowMs = 120_000L)
        assertTrue(limiter.tryReload(0L))
        assertTrue(limiter.tryReload(1_000L))
        assertTrue(limiter.tryReload(2_000L))
        assertFalse(limiter.tryReload(120_000L))   // exactly one window after the first: it still counts
        assertTrue(limiter.tryReload(120_001L))    // one millisecond later it has expired
    }

    @Test
    fun aRefusedReloadIsNotCounted() {
        val limiter = ReloadLimiter(maxReloads = 3, windowMs = 120_000L)
        assertTrue(limiter.tryReload(0L))
        assertTrue(limiter.tryReload(50_000L))
        assertTrue(limiter.tryReload(100_000L))
        repeat(5) { assertFalse(limiter.tryReload(110_000L)) }
        assertTrue(limiter.tryReload(120_001L))    // the one at 0 expired; refusals left no trace
        assertFalse(limiter.tryReload(150_000L))   // 50,000 / 100,000 / 120,001 are inside the window
        assertTrue(limiter.tryReload(170_001L))    // 50,000 expired
    }

    @Test
    fun theLimitsCanBeChosen() {
        val limiter = ReloadLimiter(maxReloads = 1, windowMs = 1_000L)
        assertTrue(limiter.tryReload(0L))
        assertFalse(limiter.tryReload(500L))
        assertTrue(limiter.tryReload(1_001L))
    }

    @Test
    fun theDefaultsAreThreeReloadsInTwoMinutes() {
        val limiter = ReloadLimiter()
        assertTrue(limiter.tryReload(0L))
        assertTrue(limiter.tryReload(1L))
        assertTrue(limiter.tryReload(2L))
        assertFalse(limiter.tryReload(3L))
        assertTrue(limiter.tryReload(120_001L))
    }
}
