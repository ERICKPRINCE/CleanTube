package com.example.cleantube

import com.example.cleantube.diag.CheckStatus
import com.example.cleantube.diag.DiagFaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceStateTest {
    private val second = 1_000L
    private val minute = 60 * second
    private val hour = 60 * minute

    // ---- WakeLockTracker ---------------------------------------------------------------------------------------

    @Test
    fun aWakeLockReportsHowLongItWasHeld() {
        val tracker = WakeLockTracker()
        assertFalse(tracker.isHeld)
        assertTrue(tracker.acquired(1_000))
        assertTrue(tracker.isHeld)
        assertEquals(4_000L, tracker.heldFor(5_000))
        assertEquals(4_000L, tracker.released(5_000))
        assertFalse(tracker.isHeld)
        assertNull(tracker.heldFor(9_000))
    }

    @Test
    fun takingAHeldLockAgainChangesNothingAndReleasingAFreeOneReturnsNull() {
        val tracker = WakeLockTracker()
        assertNull(tracker.released(10))
        assertTrue(tracker.acquired(100))
        assertFalse(tracker.acquired(500))
        assertEquals(1, tracker.acquisitions)
        assertEquals(900L, tracker.released(1_000))
        assertNull(tracker.released(2_000))
    }

    @Test
    fun theTrackerKeepsTheLongestAndTheTotal() {
        val tracker = WakeLockTracker()
        tracker.acquired(0); tracker.released(2_000)
        tracker.acquired(10_000); tracker.released(17_000)
        tracker.acquired(20_000); tracker.released(21_000)
        assertEquals(3, tracker.acquisitions)
        assertEquals(7_000L, tracker.longestHeldMs)
        assertEquals(10_000L, tracker.totalHeldMs)
    }

    @Test
    fun aClockThatGoesBackwardsNeverGivesANegativeTime() {
        val tracker = WakeLockTracker()
        tracker.acquired(5_000)
        assertEquals(0L, tracker.heldFor(1_000))
        assertEquals(0L, tracker.released(1_000))
    }

    // ---- ServiceStatus -----------------------------------------------------------------------------------------

    @Test
    fun theDownloadServiceReportsWorkIdleTimeAndWhyItStopped() {
        val status = ServiceStatus()
        var s = status.snapshot(0)
        assertFalse(s.downloadRunning)
        assertNull(s.downloadLastStop)

        status.downloadCreated(1_000)
        status.downloadWork(1_000, null, 0)
        s = status.snapshot(31_000)
        assertTrue(s.downloadRunning)
        assertEquals(30_000L, s.downloadRunningMs)
        assertEquals(30_000L, s.downloadIdleMs)

        status.downloadWork(31_000, "id-1", 2)
        s = status.snapshot(40_000)
        assertEquals("id-1", s.downloadActiveId)
        assertEquals(2, s.downloadQueued)
        assertNull(s.downloadIdleMs)

        status.downloadWork(45_000, null, 0)
        status.downloadWork(50_000, null, 0)
        assertEquals(5_000L, status.snapshot(50_000).downloadIdleMs)

        status.downloadDestroyed(60_000, "the queue is empty")
        s = status.snapshot(90_000)
        assertFalse(s.downloadRunning)
        assertEquals("the queue is empty", s.downloadLastStop)
        assertEquals(30_000L, s.downloadStoppedMs)
        assertEquals(0L, s.downloadRunningMs)
        assertNull(s.downloadIdleMs)
    }

    @Test
    fun theAudioWakeLockIsTrackedThroughTheStatus() {
        val status = ServiceStatus()
        status.audioCreated()
        status.audioWakeLockAcquired(1_000)
        assertEquals(2_000L, status.snapshot(3_000).audioWakeLockHeldMs)
        assertEquals(5_000L, status.audioWakeLockReleased(6_000))
        status.audioDestroyed()
        val s = status.snapshot(7_000)
        assertFalse(s.audioRunning)
        assertNull(s.audioWakeLockHeldMs)
        assertEquals(1, s.audioWakeLockAcquisitions)
        assertEquals(5_000L, s.audioWakeLockLongestMs)
    }

    // ---- the Run checks line -----------------------------------------------------------------------------------

    @Test
    fun aQuietPhoneIsOkAndSaysSo() {
        val result = ServiceRules.evaluate(ServiceStatus().snapshot(0))
        assertEquals(CheckStatus.OK, result.status)
        assertEquals("download service has not run since the app started; audio service stopped, wake lock not held", result.detail)
    }

    @Test
    fun aStoppedServiceSaysWhyAndHowLongAgo() {
        val status = ServiceStatus()
        status.downloadCreated(0)
        status.downloadDestroyed(10 * second, "the queue is empty")
        val result = ServiceRules.evaluate(status.snapshot(10 * second + 3 * minute))
        assertEquals(CheckStatus.OK, result.status)
        assertTrue(result.detail, result.detail.startsWith("download service stopped 3 min ago (the queue is empty);"))
    }

    @Test
    fun aRunningServiceShowsItsWork() {
        val status = ServiceStatus()
        status.downloadCreated(0)
        status.downloadWork(0, "1766-77", 1)
        val result = ServiceRules.evaluate(status.snapshot(2 * minute))
        assertEquals(CheckStatus.OK, result.status)
        assertTrue(result.detail, result.detail.contains("running 2 min (downloading 1766-77, 1 waiting)"))
    }

    @Test
    fun aServiceThatHadNothingToDoForAMinuteIsWarnedAbout() {
        val status = ServiceStatus()
        status.downloadCreated(0)
        status.downloadWork(0, null, 0)
        assertEquals(CheckStatus.OK, ServiceRules.evaluate(status.snapshot(50 * second)).status)
        val result = ServiceRules.evaluate(status.snapshot(2 * minute))
        assertEquals(CheckStatus.WARN, result.status)
        assertTrue(result.detail, result.detail.contains("nothing to do for 2 min but is still running"))
    }

    @Test
    fun aServiceNearTheSixHourLimitIsWarnedAbout() {
        val status = ServiceStatus()
        status.downloadCreated(0)
        status.downloadWork(0, "x", 0)
        assertEquals(CheckStatus.OK, ServiceRules.evaluate(status.snapshot(5 * hour)).status)
        val result = ServiceRules.evaluate(status.snapshot(5 * hour + 40 * minute))
        assertEquals(CheckStatus.WARN, result.status)
        assertTrue(result.detail, result.detail.contains("6 hours"))
    }

    @Test
    fun aWakeLockThatOutlivesTheAudioServiceIsWarnedAbout() {
        val status = ServiceStatus()
        status.audioCreated()
        status.audioWakeLockAcquired(0)
        assertEquals(CheckStatus.OK, ServiceRules.evaluate(status.snapshot(10 * minute)).status)
        status.audioDestroyed()
        val result = ServiceRules.evaluate(status.snapshot(10 * minute))
        assertEquals(CheckStatus.WARN, result.status)
        assertTrue(result.detail, result.detail.contains("held although the audio service is not running"))
    }

    @Test
    fun aVeryLongWakeLockIsWarnedAbout() {
        val status = ServiceStatus()
        status.audioCreated()
        status.audioWakeLockAcquired(0)
        val result = ServiceRules.evaluate(status.snapshot(5 * hour))
        assertEquals(CheckStatus.WARN, result.status)
        assertTrue(result.detail, result.detail.contains("held for 5 h 0 min"))
    }

    @Test
    fun durationsReadInTheRightUnit() {
        assertEquals("0 s", ServiceRules.duration(0))
        assertEquals("45 s", ServiceRules.duration(45 * second))
        assertEquals("89 s", ServiceRules.duration(89 * second))
        assertEquals("2 min", ServiceRules.duration(90 * second))
        assertEquals("3 min", ServiceRules.duration(3 * minute))
        assertEquals("89 min", ServiceRules.duration(89 * minute))
        assertEquals("1 h 30 min", ServiceRules.duration(90 * minute))
        assertEquals("6 h 5 min", ServiceRules.duration(6 * hour + 5 * minute))
        assertEquals("0 s", ServiceRules.duration(-5))
    }

    // ---- the one-shot fault ------------------------------------------------------------------------------------

    @Test
    fun anArmedFaultFiresOnceAndOnlyOnce() {
        while (DiagFaults.consumeWorkerFault()) { /* leave the shared object clean for other tests */ }
        assertFalse(DiagFaults.consumeWorkerFault())
        DiagFaults.armWorkerFault()
        assertTrue(DiagFaults.workerFaultArmed())
        assertTrue(DiagFaults.consumeWorkerFault())
        assertFalse(DiagFaults.workerFaultArmed())
        assertFalse(DiagFaults.consumeWorkerFault())
    }
}
