package com.example.cleantube.diag

import com.example.cleantube.OfflineLibraryView
import com.example.cleantube.OfflineRepository
import com.example.cleantube.ThumbnailStore

/**
 * Debug aids for the Downloads screen (ui03).
 * Log lines: "ui rows" (items drawn and how long it took), "ui thumb" (each thumbnail made or failed, with the time) and
 * "ui frames downloads" (slow frames while the screen is open, every 5 seconds when there were any).
 * Checks, in every build: the thumbnail cache, and the rows on screen against the library.
 * Debug tools, debug build only: sample rows, clear the thumbnails, make the next thumbnail fail.
 */
object DownloadsDebug {
    fun register(debuggable: Boolean) {
        DiagRegistry.addCheck(DiagCheck("uithumbs", "Thumbnail cache") { thumbnailCheck() })
        DiagRegistry.addCheck(DiagCheck("uidownloads", "Downloads list against the library") { listCheck() })
        DiagRegistry.addCheck(DiagCheck("uiedit", "Edit mode selection") { editCheck() })
        if (!debuggable) return
        DiagRegistry.addTool(
            DiagTool(
                "uisamples",
                "Show or hide sample rows",
                "Adds five made-up rows to the Downloads screen only, never to the library: a very long title, audio only, " +
                    "downloading, paused and failed. Open Downloads first. Run this again to remove them."
            ) { toggleSamples() }
        )
        DiagRegistry.addTool(
            DiagTool(
                "uithumbsclear",
                "Clear thumbnails",
                "Deletes every saved thumbnail. They are made again, one at a time, the next time Downloads is drawn."
            ) { clearThumbnails() }
        )
        DiagRegistry.addTool(
            DiagTool(
                "uithumbfail",
                "Make the next thumbnail fail",
                "The next thumbnail that has to be made fails on purpose, to check the placeholder and the log line. " +
                    "Run Clear thumbnails first, then open Downloads."
            ) { failNext() }
        )
        DiagRegistry.addTool(
            DiagTool(
                "uieditsamples",
                "Edit mode with sample rows",
                "Turns the sample rows on and enters edit mode, to check the tick marks, Select all and the Delete bar. " +
                    "Delete never touches sample rows. Open Downloads first, run this, then close Logs."
            ) { editSamples() }
        )
    }

    private fun thumbnailCheck(): CheckResult {
        val context = DiagRuntime.appContext()
        val stats = ThumbnailStore.stats(context)
        val videos = OfflineRepository.getInstance(context).itemsFlow.value.filter { it.isCompleted && !it.isAudioOnly }
        val missing = videos.count { !ThumbnailStore.exists(context, it.id) }
        val facts = "${stats.files} thumbnails on disk (${stats.bytes / 1024} KB); ${videos.size} finished videos, " +
            "$missing without one; made this session ${stats.generated}, failed ${stats.failures}"
        return if (stats.failures > 0) {
            CheckResult(CheckStatus.WARN, "$facts; last failures: ${stats.recentFailures.joinToString(" | ")}")
        } else {
            CheckResult(CheckStatus.OK, facts)
        }
    }

    private fun listCheck(): CheckResult {
        val view = OfflineLibraryView.current?.get()
            ?: return CheckResult(CheckStatus.SKIPPED, "the Downloads screen has not been opened yet")
        val state = view.debugState()
        if (state.samples) return CheckResult(CheckStatus.SKIPPED, "the sample rows are on; hide them and run the check again")
        val facts = "${state.rows} rows on screen, ${state.libraryIds.size} items in the library"
        return if (state.renderedIds == state.libraryIds) {
            CheckResult(CheckStatus.OK, facts)
        } else {
            val extra = (state.renderedIds - state.libraryIds).size
            val missing = (state.libraryIds - state.renderedIds).size
            CheckResult(CheckStatus.WARN, "the rows and the library differ ($extra extra, $missing missing): $facts")
        }
    }

    private fun toggleSamples(): String {
        val view = OfflineLibraryView.current?.get() ?: return "Open the Downloads screen once first, then run this again."
        val turnOn = !view.samplesOn()
        view.setSamples(turnOn)
        Diag.i("ui", "sample rows ${if (turnOn) "on" else "off"}")
        return if (turnOn) "Five sample rows are on. Close Logs and open Downloads. Run this again to remove them." else "The sample rows are off."
    }

    private fun clearThumbnails(): String {
        val message = ThumbnailStore.clear(DiagRuntime.appContext())
        OfflineLibraryView.current?.get()?.let { view -> view.post { view.rerenderSoon() } }
        Diag.i("ui", "thumbnails cleared from Logs: $message")
        return message
    }

    private fun failNext(): String {
        ThumbnailStore.failNext = true
        return "The next thumbnail that has to be made will fail. Run Clear thumbnails, then open Downloads."
    }

    private fun editCheck(): CheckResult {
        val view = OfflineLibraryView.current?.get()
            ?: return CheckResult(CheckStatus.SKIPPED, "the Downloads screen has not been opened yet")
        val state = view.debugState()
        if (!state.editing) {
            return CheckResult(CheckStatus.SKIPPED, "not in edit mode; open Downloads, tap the pencil, tick a row and run the check again")
        }
        val facts = "${state.selected} rows ticked, the Delete button says ${state.barCount}"
        return if (state.selected == state.barCount) {
            CheckResult(CheckStatus.OK, facts)
        } else {
            CheckResult(CheckStatus.WARN, "the count on the Delete button and the ticked rows differ: $facts")
        }
    }

    private fun editSamples(): String {
        val view = OfflineLibraryView.current?.get() ?: return "Open the Downloads screen once first, then run this again."
        view.enterEditWithSamples()
        return "Sample rows and edit mode are on. Close Logs and open Downloads. Tap Done to leave edit mode."
    }
}
