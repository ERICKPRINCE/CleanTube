package com.example.cleantube.diag

import com.example.cleantube.WatchChrome

/**
 * Debug aids for the second-bar fix on the Watch page (ui05).
 * Log lines: "ui chrome ext=…dp" when the extra page height changes, and "ui chrome probe …" when what the page reports changes it.
 * Check, in every build: where YouTube's own bottom bar sits relative to CleanTube's (read from the page, read-only).
 * Debug tool, debug build only: switch the extra height off and on, to compare.
 */
object WatchChromeDebug {
    fun register(debuggable: Boolean) {
        DiagRegistry.addCheck(DiagCheck("uichrome", "YouTube's bottom bar against ours") { chromeCheck() })
        if (!debuggable) return
        DiagRegistry.addTool(
            DiagTool(
                "uichrometoggle",
                "Switch the extra page height off or on",
                "Off: YouTube's own bottom bar shows above CleanTube's, as before ui05. On: it goes under ours. " +
                    "Open a start-page or Shorts view first, run this, close Logs and compare."
            ) { WatchChrome.current?.get()?.toggle() ?: "The main screen is not open." }
        )
    }

    private fun chromeCheck(): CheckResult {
        val chrome = WatchChrome.current?.get() ?: return CheckResult(CheckStatus.SKIPPED, "the main screen is not open")
        if (!chrome.onWatchPage) return CheckResult(CheckStatus.SKIPPED, "the Watch page is not showing; open it and run the check again")
        val probe = chrome.probeBlocking(3000L)
            ?: return CheckResult(CheckStatus.WARN, "the page did not answer in 3 seconds; it may still be loading")
        val applied = chrome.appliedDp
        if (!probe.found) {
            return CheckResult(CheckStatus.OK, "YouTube's bar is not on this page, so there is nothing to hide (page extended by $applied dp)")
        }
        val barDp = probe.viewport - probe.top
        val facts = "YouTube's bar is ${probe.position}, $barDp dp high, its bottom edge ${probe.viewport - probe.bottom} dp above the page's bottom; " +
            "the page is extended by $applied dp"
        if (!chrome.enabled) return CheckResult(CheckStatus.SKIPPED, "the extra height is switched off from Logs; $facts")
        if (probe.position != "fixed") return CheckResult(CheckStatus.OK, "the bar is not a fixed bar, so it was left alone; $facts")
        val stillShowing = (probe.viewport - applied) - probe.top
        return if (stillShowing > 2) {
            CheckResult(CheckStatus.WARN, "$stillShowing dp of YouTube's bar still show above ours; $facts")
        } else {
            CheckResult(CheckStatus.OK, "YouTube's bar is hidden under ours; $facts")
        }
    }
}
