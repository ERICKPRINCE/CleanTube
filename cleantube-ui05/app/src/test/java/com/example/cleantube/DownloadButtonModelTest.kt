package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadButtonModelTest {
    private fun item(status: String, completed: Boolean = false, id: String = status) = DownloadFacts(id, status, completed, null)

    @Test
    fun noItemMeansDownload() {
        assertEquals(DownloadButtonState.DOWNLOAD, DownloadButtonModel.stateFor(emptyList()))
        assertNull(DownloadButtonModel.pick(emptyList()))
    }

    @Test
    fun runningAndQueuedItemsShowTheRing() {
        assertEquals(DownloadButtonState.DOWNLOADING, DownloadButtonModel.stateFor(listOf(item("DOWNLOADING"))))
        assertEquals(DownloadButtonState.DOWNLOADING, DownloadButtonModel.stateFor(listOf(item("QUEUED"))))
    }

    @Test
    fun aPausedItemShowsPaused() {
        assertEquals(DownloadButtonState.PAUSED, DownloadButtonModel.stateFor(listOf(item("PAUSED"))))
    }

    @Test
    fun aFinishedItemNeedsItsFile() {
        assertEquals(DownloadButtonState.DOWNLOADED, DownloadButtonModel.stateFor(listOf(item("COMPLETED", completed = true))))
        assertEquals(DownloadButtonState.DOWNLOAD, DownloadButtonModel.stateFor(listOf(item("COMPLETED", completed = false))))
    }

    @Test
    fun failedAndErrorShowFailed() {
        assertEquals(DownloadButtonState.FAILED, DownloadButtonModel.stateFor(listOf(item("FAILED"))))
        assertEquals(DownloadButtonState.FAILED, DownloadButtonModel.stateFor(listOf(item("ERROR"))))
    }

    @Test
    fun anActiveItemWinsOverFinishedAndFailedOnes() {
        val list = listOf(item("FAILED", id = "a"), item("COMPLETED", completed = true, id = "b"), item("PAUSED", id = "c"))
        assertEquals("c", DownloadButtonModel.pick(list)?.id)
        assertEquals(DownloadButtonState.PAUSED, DownloadButtonModel.stateFor(list))
    }

    @Test
    fun aFinishedItemWinsOverAFailedOne() {
        val list = listOf(item("FAILED", id = "a"), item("COMPLETED", completed = true, id = "b"))
        assertEquals("b", DownloadButtonModel.pick(list)?.id)
    }

    @Test
    fun anUnknownStatusIsIgnored() {
        assertEquals(DownloadButtonState.DOWNLOAD, DownloadButtonModel.stateFor(listOf(item("SOMETHING_NEW"))))
    }

    @Test
    fun everyItemGetsARowStateAndUnusableOnesShowAsFailed() {
        assertEquals(DownloadButtonState.FAILED, DownloadButtonModel.rowState(item("SOMETHING_NEW")))
        assertEquals(DownloadButtonState.FAILED, DownloadButtonModel.rowState(item("COMPLETED", completed = false)))
        assertEquals(DownloadButtonState.DOWNLOADED, DownloadButtonModel.rowState(item("COMPLETED", completed = true)))
        assertEquals(DownloadButtonState.PAUSED, DownloadButtonModel.rowState(item("PAUSED")))
    }

    @Test
    fun rowsListRunningThenFailedThenFinished() {
        val list = listOf(
            item("COMPLETED", completed = true, id = "done"),
            item("FAILED", id = "failed"),
            item("QUEUED", id = "queued"),
            item("PAUSED", id = "paused")
        )
        val ordered = list.sortedBy { DownloadButtonModel.listRank(it) }.map { it.id }
        assertEquals(listOf("queued", "paused", "failed", "done"), ordered)
    }
}
