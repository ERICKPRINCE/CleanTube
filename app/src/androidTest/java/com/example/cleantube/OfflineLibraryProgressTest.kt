package com.example.cleantube

import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineLibraryProgressTest {
    @Test
    fun activeDownloadShowsLiveProgressAndPauseCancelControls() = onMainThread {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val actions = mutableListOf<String>()
        val view = OfflineLibraryView(
            context,
            OfflineRepository.getInstance(context),
            onBack = {},
            onPlay = {},
            onDownloadControl = { _, action -> actions += action }
        )
        val item = testItem("DOWNLOADING")
        view.renderItems(listOf(item))
        view.updateProgress(
            mapOf(item.id to DownloadProgress(9, 59L * 1024 * 1024, 614L * 1024 * 1024))
        )

        val progress = view.findViewById<ProgressBar>(R.id.library_download_progress_bar)
        val progressLabel = view.findViewById<TextView>(R.id.library_download_progress_text)
        val play = view.findViewById<Button>(R.id.library_play_button)
        val cancel = view.findViewById<Button>(R.id.library_delete_button)
        assertEquals(View.VISIBLE, progress.visibility)
        assertEquals(9, progress.progress)
        assertTrue(progressLabel.text.contains("9%"))
        // For a running download this button is the Pause control, so it must be enabled.
        assertTrue(play.isEnabled)
        assertEquals(context.getString(R.string.download_pause), play.text)
        assertEquals(context.getString(R.string.download_cancel), cancel.text)

        play.performClick()
        cancel.performClick()
        assertEquals(
            listOf(OfflineDownloadService.ACTION_PAUSE, OfflineDownloadService.ACTION_CANCEL),
            actions
        )
    }

    @Test
    fun pausedDownloadCanResumeAndCannotBePlayed() = onMainThread {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val actions = mutableListOf<String>()
        val view = OfflineLibraryView(
            context,
            OfflineRepository.getInstance(context),
            onBack = {},
            onPlay = {},
            onDownloadControl = { _, action -> actions += action }
        )
        val item = testItem("PAUSED").apply {
            progressPercent = 34
            downloadedBytes = 34L * 1024L
            totalBytes = 100L * 1024L
        }
        view.renderItems(listOf(item))

        val play = view.findViewById<Button>(R.id.library_play_button)
        assertTrue(play.isEnabled)
        play.performClick()
        assertEquals(listOf(OfflineDownloadService.ACTION_RESUME), actions)
        assertEquals(34, view.findViewById<ProgressBar>(R.id.library_download_progress_bar).progress)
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