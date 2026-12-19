package com.example.cleantube

import kotlin.math.abs

/** Decides whether YouTube's own bottom bar can be pushed under CleanTube's, and by how much. Plain Kotlin, unit-tested. */
object WatchChromePolicy {
    const val MIN_DP = 24
    const val MAX_DP = 140

    /**
     * [position], [display] and [visibility] are the bar's computed CSS values. [top], [bottom] and [viewport] are in CSS pixels,
     * which are dp in the WebView. Returns the height in dp to push down, or 0 when the bar should be left alone.
     */
    fun extensionDp(
        found: Boolean,
        position: String,
        display: String,
        visibility: String,
        top: Int,
        bottom: Int,
        viewport: Int
    ): Int {
        if (!found) return 0
        if (position != "fixed" || display == "none" || visibility == "hidden") return 0
        if (abs(bottom - viewport) > 2) return 0
        val height = viewport - top
        return if (height in MIN_DP..MAX_DP) height else 0
    }

    /** The bottom margin of the content area: the bar's height, less what is pushed down under it. */
    fun contentMarginDp(barDp: Int, extensionDp: Int): Int = barDp - extensionDp
}
