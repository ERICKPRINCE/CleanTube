package com.example.cleantube

/** The five looks of the round Download button. */
enum class DownloadButtonState { DOWNLOAD, DOWNLOADING, PAUSED, DOWNLOADED, FAILED }

/** What the button and the Downloads rows need to know about one library item. */
data class DownloadFacts(val id: String, val status: String, val isCompleted: Boolean, val percent: Int?)

/** Decides which item the button shows and what it looks like. Plain Kotlin, so it is unit-tested without Android. */
object DownloadButtonModel {
    fun stateOf(facts: DownloadFacts): DownloadButtonState = when (facts.status) {
        "DOWNLOADING", "QUEUED" -> DownloadButtonState.DOWNLOADING
        "PAUSED" -> DownloadButtonState.PAUSED
        "COMPLETED" -> if (facts.isCompleted) DownloadButtonState.DOWNLOADED else DownloadButtonState.DOWNLOAD
        "FAILED", "ERROR" -> DownloadButtonState.FAILED
        else -> DownloadButtonState.DOWNLOAD
    }

    /** A running or paused download wins over a finished one, which wins over a failed one. Null when there is nothing to show. */
    fun pick(candidates: List<DownloadFacts>): DownloadFacts? =
        candidates.filter { stateOf(it) != DownloadButtonState.DOWNLOAD }.minByOrNull { rank(stateOf(it)) }

    fun stateFor(candidates: List<DownloadFacts>): DownloadButtonState =
        pick(candidates)?.let { stateOf(it) } ?: DownloadButtonState.DOWNLOAD

    /** On the Downloads screen every item has a row, so an item with no usable state is shown as failed. */
    fun rowState(facts: DownloadFacts): DownloadButtonState =
        stateOf(facts).let { if (it == DownloadButtonState.DOWNLOAD) DownloadButtonState.FAILED else it }

    /** Order of the rows: running and paused first, then failed, then finished. */
    fun listRank(facts: DownloadFacts): Int = when (rowState(facts)) {
        DownloadButtonState.DOWNLOADING, DownloadButtonState.PAUSED -> 0
        DownloadButtonState.FAILED, DownloadButtonState.DOWNLOAD -> 1
        DownloadButtonState.DOWNLOADED -> 2
    }

    private fun rank(state: DownloadButtonState): Int = when (state) {
        DownloadButtonState.DOWNLOADING, DownloadButtonState.PAUSED -> 0
        DownloadButtonState.DOWNLOADED -> 1
        DownloadButtonState.FAILED -> 2
        DownloadButtonState.DOWNLOAD -> 3
    }
}
