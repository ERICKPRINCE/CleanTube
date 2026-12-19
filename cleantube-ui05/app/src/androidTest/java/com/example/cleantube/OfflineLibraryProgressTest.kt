package com.example.cleantube

import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLibraryProgressTest {
    @Test
    fun activeDownloadShowsLiveProgressAndItsStatusIconOpensTheMenu() = onMainThread {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val menus = mutableListOf<Pair<String, DownloadButtonState>>()
        val view = OfflineLibraryView(
            context,
            OfflineRepository.getInstance(context),
            onBack = {},
            onPlay = {},
            onItemMenu = { item, state -> menus.add(item.status to state) }
        )
        val item = testItem("DOWNLOADING")
        view.renderItems(listOf(item))
        view.updateProgress(
            mapOf(item.id to DownloadProgress(9, 59L * 1024 * 1024, 614L * 1024 * 1024))
        )

        val meta = view.findViewById<TextView>(R.id.downloads_row_meta)
        assertTrue(meta.text.contains("9%"))
        view.findViewById<FrameLayout>(R.id.downloads_status_slot).getChildAt(0).performClick()
        assertEquals(listOf("DOWNLOADING" to DownloadButtonState.DOWNLOADING), menus)
    }

    @Test
    fun pausedDownloadShowsPausedAndItsMenuOpensWithThePausedState() = onMainThread {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val menus = mutableListOf<Pair<String, DownloadButtonState>>()
        val view = OfflineLibraryView(
            context,
            OfflineRepository.getInstance(context),
            onBack = {},
            onPlay = {},
            onItemMenu = { item, state -> menus.add(item.status to state) }
        )
        val item = testItem("PAUSED").apply {
            progressPercent = 34
            downloadedBytes = 34L * 1024L
            totalBytes = 100L * 1024L
        }
        view.renderItems(listOf(item))

        val meta = view.findViewById<TextView>(R.id.downloads_row_meta)
        assertTrue(meta.text.contains(context.getString(R.string.download_paused)))
        assertTrue(meta.text.contains("34%"))
        view.findViewById<FrameLayout>(R.id.downloads_status_slot).getChildAt(0).performClick()
        assertEquals(listOf("PAUSED" to DownloadButtonState.PAUSED), menus)
    }

    private fun testItem(status: String) = OfflineItem(
        id = "test-download",
        title = "Test video",
        channel = "",
        sourceUrl = "https://example.test/video",
        formatLabel = "720p HD",
        presetName = QualityPreset.HD_720.name,
        fileName = "test-download.mp4",
        isAudioOnly = false,
        isCompleted = false,
        status = status
    )

    private fun onMainThread(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }
}
