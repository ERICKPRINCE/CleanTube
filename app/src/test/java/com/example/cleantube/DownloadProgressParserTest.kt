package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun readsAnEstimatedTotalThatHasSpacesAfterTheTilde() {
        // yt-dlp pads the estimated size of a fragmented download as "~ 50.00MiB" (REL-17).
        val progress = DownloadProgressParser().parse(
            10f,
            -1L,
            "[download]  10.0% of ~  50.00MiB at  2.00MiB/s ETA 00:20 (frag 3/30)"
        )

        assertEquals(50L * 1024L * 1024L, progress.totalBytes)
        assertEquals(5L * 1024L * 1024L, progress.downloadedBytes)
        assertEquals(2L * 1024L * 1024L, progress.speedBytesPerSecond)
        assertEquals(20L, progress.etaSeconds)
        assertEquals(10, progress.percent)
    }

    @Test
    fun readsEstimatesWithoutPaddingAndExactSizesWithPadding() {
        val tight = DownloadProgressParser().parse(
            20f,
            -1L,
            "[download] 20.0% of ~100.00MiB at 1.00MiB/s ETA 01:20"
        )
        assertEquals(100L * 1024L * 1024L, tight.totalBytes)
        assertEquals(80L, tight.etaSeconds)

        val padded = DownloadProgressParser().parse(
            20f,
            -1L,
            "[download]  20.0% of   100.00MiB at     1.00MiB/s ETA 01:20"
        )
        assertEquals(100L * 1024L * 1024L, padded.totalBytes)
        assertEquals(1024L * 1024L, padded.speedBytesPerSecond)
    }

    @Test
    fun unknownSpeedAndEtaStayEmpty() {
        val progress = DownloadProgressParser().parse(
            0f,
            -1L,
            "[download]   0.0% of ~  35.71MiB at  Unknown B/s ETA Unknown"
        )

        assertNotNull(progress.totalBytes)
        assertNull(progress.speedBytesPerSecond)
        assertNull(progress.etaSeconds)
        assertEquals(0, progress.percent)
    }

    @Test
    fun parsesEtaInMinutesAndHours() {
        fun eta(text: String) =
            DownloadProgressParser().parse(5f, -1L, "[download] 5.0% of 10.00MiB ETA $text").etaSeconds

        assertEquals(20L, eta("00:20"))
        assertEquals(80L, eta("01:20"))
        assertEquals(3723L, eta("1:02:03"))
        // Minutes or seconds above 59 are not a time, so the value passed in (-1, unknown) is kept.
        assertNull(eta("01:75"))
    }

    @Test
    fun usesTheProgressArgumentWhenTheLineHasNoPercent() {
        val progress = DownloadProgressParser().parse(42f, 7L, "some other output")

        assertEquals(42, progress.percent)
        assertEquals(7L, progress.etaSeconds)
    }

    @Test
    fun aFinishedStreamNeverShowsMoreThan99Percent() {
        val progress = DownloadProgressParser().parse(100f, 0L, "[download] 100.0% of 10.00MiB")

        assertEquals(99, progress.percent)
    }

    @Test
    fun summaryJoinsPercentSizeSpeedAndEta() {
        val summary = DownloadProgress(
            percent = 50,
            downloadedBytes = 5L * 1024L * 1024L,
            totalBytes = 10L * 1024L * 1024L,
            speedBytesPerSecond = 1024L * 1024L,
            etaSeconds = 5L
        ).summary()

        assertEquals("50% \u00b7 5.0 MB / 10.0 MB \u00b7 1.0 MB/s \u00b7 5s left", summary)
    }

    @Test
    fun summaryWithoutAPercentSaysDownloading() {
        assertEquals("Downloading", DownloadProgress(null).summary())
    }

    @Test
    fun startingProgressIsIndeterminate() {
        val starting = DownloadProgress.starting()

        assertTrue(starting.isIndeterminate)
        assertTrue(starting.summary().startsWith("Starting"))
    }

    @Test
    fun formatsByteCountsAtEachUnit() {
        assertEquals("0 B", DownloadProgress.formatBytes(0L))
        assertEquals("1023 B", DownloadProgress.formatBytes(1023L))
        assertEquals("1.0 KB", DownloadProgress.formatBytes(1024L))
        assertEquals("1.5 GB", DownloadProgress.formatBytes(1536L * 1024L * 1024L))
        assertEquals("\u2014", DownloadProgress.formatBytes(-1L))
    }

    @Test
    fun finishedAndMissingItemsOfferNoControls() {
        val done = DownloadNotificationState.create(testItem("COMPLETED"), null, "Paused", "Queued", "Starting")
        assertFalse(done.canPause)
        assertFalse(done.canResume)
        assertFalse(done.canCancel)

        val missing = DownloadNotificationState.create(null, null, "Paused", "Queued", "Starting")
        assertEquals("Starting", missing.text)
        assertFalse(missing.canCancel)
        assertTrue(missing.isIndeterminate)
    }

    @Test
    fun statsCountProgressLinesAndWhatEachOneGave() {
        val parser = DownloadProgressParser()
        parser.parse(0f, -1L, "[youtube] abc: Downloading webpage")
        parser.parse(0f, -1L, "[download]   0.0% of ~  54.00MiB at  Unknown B/s ETA Unknown (frag 0/20)")
        parser.parse(50f, 23L, "[download]  50.0% of ~  54.00MiB at    1.20MiB/s ETA 00:23 (frag 10/20)")
        parser.parse(50f, 23L, "[download] Destination: video.f137.mp4")
        parser.parse(100f, 0L, "[Merger] Merging formats into \"video.mp4\"")

        val stats = parser.stats()

        assertEquals(5, stats.lines)
        assertEquals(2, stats.progressLines)
        assertEquals(2, stats.withTotalSize)
        assertEquals(1, stats.withSpeed)
        assertEquals(1, stats.withEta)
        assertEquals(54L * 1024L * 1024L, stats.knownTotalBytes)
        assertNull(parser.takeNewSample())
    }

    @Test
    fun theTotalKnownCoversEveryStreamOfTheDownload() {
        val parser = DownloadProgressParser()
        parser.parse(100f, 0L, "[download] 100.0% of 10.00MiB")
        parser.parse(0f, -1L, "[download] 0.0% of 5.00MiB")

        assertEquals(15L * 1024L * 1024L, parser.stats().knownTotalBytes)
    }

    @Test
    fun aProgressLineWithoutATotalLeavesAFewCleanedSamples() {
        val parser = DownloadProgressParser(sampleLimit = 2)
        val taken = mutableListOf<String>()
        repeat(5) { index ->
            parser.parse(index.toFloat(), -1L, "[download]  $index.0% of   N/A at  Unknown B/s ETA Unknown")
            parser.takeNewSample()?.let(taken::add)
        }

        assertEquals(
            listOf(
                "[download] 0.0% of N/A at Unknown B/s ETA Unknown",
                "[download] 1.0% of N/A at Unknown B/s ETA Unknown"
            ),
            taken
        )
        assertNull(parser.takeNewSample())
        assertEquals(5, parser.stats().progressLines)
        assertEquals(0, parser.stats().withTotalSize)
        assertNull(parser.stats().knownTotalBytes)
    }

    @Test
    fun samplesAreCleanedAndShortened() {
        val parser = DownloadProgressParser()
        parser.parse(5f, -1L, "[download]\t 5.0% of\t\"My video: it's 100%\"  <b>" + "x".repeat(300))

        val sample = parser.takeNewSample()!!

        assertTrue(sample.length <= 140)
        assertFalse(sample.contains("\t"))
        assertFalse(sample.contains("\""))
        assertFalse(sample.contains("<"))
        assertTrue(sample, sample.startsWith("[download] 5.0% of ?My video: it?s 100%?"))
    }

    @Test
    fun theSummaryNamesWhatWasRead() {
        val parser = DownloadProgressParser()
        parser.parse(10f, -1L, "[download]  10.0% of ~  50.00MiB at  2.00MiB/s ETA 00:20 (frag 3/30)")
        parser.parse(11f, -1L, "[download]  11.0% of   N/A at  Unknown B/s ETA Unknown")

        assertEquals(
            "2 progress lines in 2 lines read; total size in 1 of 2, speed in 1 of 2, time left in 1 of 2; " +
                "total size known: 50.0 MB",
            parser.stats().summary()
        )
        assertTrue(DownloadProgressParser().stats().summary().endsWith("total size known: no"))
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