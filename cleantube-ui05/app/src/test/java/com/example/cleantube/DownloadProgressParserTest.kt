package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressParserTest {
    @Test
    fun parsesBytesSpeedPercentageAndEta() {
        val progress = DownloadProgressParser().parse(
            9f,
            -1L,
            "[download] 9.0% of ~614.00MiB at 2.00MiB/s ETA 00:20"
        )

        assertEquals(9, progress.percent)
        assertEquals(614L * 1024L * 1024L, progress.totalBytes)
        assertEquals((614L * 1024L * 1024L * 9L + 50L) / 100L, progress.downloadedBytes)
        assertEquals(2L * 1024L * 1024L, progress.speedBytesPerSecond)
        assertEquals(20L, progress.etaSeconds)
    }

    @Test
    fun unknownAndMalformedOutputRemainIndeterminate() {
        val progress = DownloadProgressParser().parse(Float.NaN, -1L, "not a progress line")

        assertNull(progress.percent)
        assertNull(progress.totalBytes)
        assertNull(progress.downloadedBytes)
        assertTrue(progress.isIndeterminate)
    }

    @Test
    fun combinesProgressAcrossSeparateMediaStreams() {
        val parser = DownloadProgressParser()
        parser.parse(100f, 0L, "[download] 100.0% of 10.00MiB")

        val secondStream = parser.parse(0f, -1L, "[download] 0.0% of 5.00MiB")

        assertEquals(66, secondStream.percent)
        assertEquals(10L * 1024L * 1024L, secondStream.downloadedBytes)
        assertEquals(15L * 1024L * 1024L, secondStream.totalBytes)
    }

    @Test
    fun processingIsNotReportedAsReadyUntilTheRepositoryCompletes() {
        val progress = DownloadProgressParser().parse(
            100f,
            0L,
            "[Merger] Merging formats into \"video.mp4\""
        )

        assertEquals(DownloadPhase.PROCESSING, progress.phase)
        assertEquals(100, progress.percent)
        assertFalse(progress.summary().contains("Ready to play"))
        assertTrue(progress.summary().contains("Preparing"))
    }

    @Test
    fun formatsByteCountsForHumanReadableTransferDetails() {
        assertEquals("1.0 MB", DownloadProgress.formatBytes(1024L * 1024L))
    }

    @Test
    fun notificationStateExposesPauseCancelAndResumeAtTheRightTimes() {
        val active = testItem("DOWNLOADING")
        val activeState = DownloadNotificationState.create(
            active,
            DownloadProgress(9, 59L * 1024 * 1024, 614L * 1024 * 1024),
            pausedLabel = "Paused",
            queuedLabel = "Queued",
            startingLabel = "Starting"
        )
        assertEquals(9, activeState.percent)
        assertTrue(activeState.text.contains("59.0 MB / 614.0 MB"))
        assertTrue(activeState.canPause)
        assertTrue(activeState.canCancel)
        assertFalse(activeState.canResume)

        val paused = testItem("PAUSED").apply {
            progressPercent = 34
            downloadedBytes = 34L * 1024
            totalBytes = 100L * 1024
        }
        val pausedState = DownloadNotificationState.create(paused, null, "Paused", "Queued", "Starting")
        assertTrue(pausedState.isPaused)
        assertTrue(pausedState.text.contains("34%"))
        assertTrue(pausedState.canResume)
        assertTrue(pausedState.canCancel)
        assertFalse(pausedState.canPause)

        val queuedState = DownloadNotificationState.create(
            testItem("QUEUED"),
            null,
            "Paused",
            "Queued",
            "Starting"
        )
        assertEquals("Queued", queuedState.text)
        assertTrue(queuedState.canCancel)
        assertFalse(queuedState.canPause)
    }

    private fun testItem(status: String) = OfflineItem(
        id = "notification-test",
        title = "Video",
        channel = "",
        sourceUrl = "https://example.test/video",
        formatLabel = "720p",
        presetName = QualityPreset.HD_720.name,
        fileName = "notification-test.mp4",
        isAudioOnly = false,
        isCompleted = false,
        status = status
    )
}