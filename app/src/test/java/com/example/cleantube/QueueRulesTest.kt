package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRulesTest {
    private val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"

    private fun item(
        status: String,
        preset: String = "HD_720",
        source: String = url,
        id: String = "id-$status-$preset"
    ) = OfflineItem(
        id = id,
        title = "A video",
        channel = "",
        sourceUrl = source,
        formatLabel = "720p HD (MP4)",
        presetName = preset,
        fileName = "$id.mp4",
        isAudioOnly = preset == "AUDIO",
        isCompleted = status == "COMPLETED",
        status = status
    )

    @Test
    fun aQueuedDownloadOfTheSameVideoAtTheSameQualityIsADuplicate() {
        val queued = item("QUEUED")
        assertSame(queued, QueueRules.openDuplicate(listOf(queued), url, "HD_720"))
    }

    @Test
    fun aRunningOrPausedDownloadIsADuplicateToo() {
        assertNotNull(QueueRules.openDuplicate(listOf(item("DOWNLOADING")), url, "HD_720"))
        assertNotNull(QueueRules.openDuplicate(listOf(item("PAUSED")), url, "HD_720"))
    }

    @Test
    fun aFinishedOrFailedDownloadIsNotInTheWay() {
        assertNull(QueueRules.openDuplicate(listOf(item("COMPLETED")), url, "HD_720"))
        assertNull(QueueRules.openDuplicate(listOf(item("FAILED")), url, "HD_720"))
    }

    @Test
    fun anotherQualityOrAnotherVideoIsNotADuplicate() {
        val queued = listOf(item("QUEUED", preset = "HD_720"))
        assertNull(QueueRules.openDuplicate(queued, url, "SD_360"))
        assertNull(QueueRules.openDuplicate(queued, url, "AUDIO"))
        assertNull(QueueRules.openDuplicate(queued, "https://www.youtube.com/watch?v=aaaaaaaaaaa", "HD_720"))
    }

    @Test
    fun anEmptyLibraryHasNoDuplicate() {
        assertNull(QueueRules.openDuplicate(emptyList(), url, "HD_720"))
    }

    @Test
    fun anOlderEntryWithPlaylistAndTimeStampPartsIsStillTheSameVideo() {
        val old = item("QUEUED", source = "https://m.youtube.com/watch?v=dQw4w9WgXcQ&list=PL123&t=42s&pp=abc")
        assertSame(old, QueueRules.openDuplicate(listOf(old), url, "HD_720"))
    }

    @Test
    fun aShareLinkAndAWatchLinkAreTheSameVideo() {
        val shared = item("QUEUED", source = "https://youtu.be/dQw4w9WgXcQ?si=tracking")
        assertNotNull(QueueRules.openDuplicate(listOf(shared), url, "HD_720"))
    }

    @Test
    fun theFirstMatchIsReportedWhenSeveralStandInTheWay() {
        val first = item("QUEUED", id = "first")
        val second = item("PAUSED", id = "second")
        assertSame(first, QueueRules.openDuplicate(listOf(second.copy(status = "COMPLETED"), first, second), url, "HD_720"))
    }

    @Test
    fun anEntryWhoseAddressCannotBeReadIsComparedAsText() {
        val odd = item("QUEUED", source = "not an address")
        assertNull(QueueRules.openDuplicate(listOf(odd), url, "HD_720"))
        assertNotNull(QueueRules.openDuplicate(listOf(odd), "not an address", "HD_720"))
    }

    @Test
    fun theMessageSaysWhereToFindAPausedDownload() {
        assertTrue(QueueRules.message(item("PAUSED")).contains("paused"))
        assertTrue(QueueRules.message(item("PAUSED")).contains("Offline"))
        assertEquals("Already in your downloads at this quality", QueueRules.message(item("QUEUED")))
        assertEquals("Already in your downloads at this quality", QueueRules.message(item("DOWNLOADING")))
    }

    @Test
    fun theLogLineNamesTheEntryAndNeverTheAddress() {
        val line = QueueRules.logLine(item("QUEUED", id = "1797-42"))
        assertEquals("already in the library as id=1797-42, QUEUED, HD_720", line)
        assertFalse(line.contains("youtube"))
        assertFalse(line.contains("dQw4w9WgXcQ"))
    }
}
