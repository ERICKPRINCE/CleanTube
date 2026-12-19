package com.example.cleantube.diag

import com.example.cleantube.DownloadButtonController

/**
 * Debug aids for the round Download button (ui02).
 * Log lines: "ui dlbutton" when it shows or hides and when its look changes, with the item's status and the video's URL.
 * Check, in every build: the look on screen against what the library says it should be.
 * Debug tools, debug build only: step the real button through its looks, and open the quality sheet without downloading.
 */
object DownloadUiDebug {
    fun register(debuggable: Boolean) {
        DiagRegistry.addCheck(DiagCheck("uidlbutton", "Download button against the library") { buttonCheck() })
        if (!debuggable) return
        DiagRegistry.addTool(
            DiagTool(
                "uidlpreview",
                "Preview the download button states",
                "Steps the real button on a video page through Download, Downloading at 25 and 70 percent, Paused, Downloaded and " +
                    "Failed, 3 seconds each, without downloading anything. Open a video first, run this, then close Logs to watch."
            ) { controller()?.preview() ?: "The main screen is not open." }
        )
        DiagRegistry.addTool(
            DiagTool(
                "uidlsheet",
                "Open the quality sheet",
                "Shows the quality sheet without starting a download. Choosing a quality only writes a log line. Close Logs to see it."
            ) { openSheet() }
        )
    }

    private fun controller(): DownloadButtonController? = DownloadButtonController.current?.get()

    private fun openSheet(): String {
        val controller = controller() ?: return "The main screen is not open."
        controller.previewQualitySheet()
        return "The sheet is open behind this screen. Close Logs to see it."
    }

    private fun buttonCheck(): CheckResult {
        val controller = controller() ?: return CheckResult(CheckStatus.SKIPPED, "the main screen is not open")
        val snapshot = controller.snapshot()
        if (snapshot.previewing) return CheckResult(CheckStatus.SKIPPED, "the preview tool is running; run the check after it ends")
        if (!snapshot.wanted) {
            return CheckResult(CheckStatus.SKIPPED, "no video page is open, so the button is hidden; open a video and run the check again")
        }
        val facts = "the page has ${snapshot.matching} library item(s); the button shows ${snapshot.shown} and the library says ${snapshot.expected}"
        return if (snapshot.shown == snapshot.expected) {
            CheckResult(CheckStatus.OK, facts)
        } else {
            CheckResult(CheckStatus.WARN, "the button and the library disagree: $facts")
        }
    }
}
