package com.example.cleantube

// What may be queued. Plain Kotlin with no Android imports, so the rules run in JVM unit tests.

object QueueRules {
    // a finished download is not "queued": saving a video again after it was saved is allowed
    private val OPEN = setOf("QUEUED", "DOWNLOADING", "PAUSED")

    /** The entry that already stands for this video at this quality and has not finished, or null. */
    fun openDuplicate(items: List<OfflineItem>, cleanUrl: String, presetName: String): OfflineItem? {
        val id = DownloadUrl.check(cleanUrl).videoId
        return items.firstOrNull { item ->
            item.presetName == presetName && item.status in OPEN &&
                // older entries may hold the address as it was copied, with playlist or time parts, so the video id is compared
                (if (id != null) DownloadUrl.check(item.sourceUrl).videoId == id else item.sourceUrl == cleanUrl)
        }
    }

    /** What the person is told when the tap is refused. */
    fun message(existing: OfflineItem): String =
        if (existing.status == "PAUSED") "Already in your downloads, paused. Resume it in the Offline tab"
        else "Already in your downloads at this quality"

    /** For the log: which entry stood in the way, never the address. */
    fun logLine(existing: OfflineItem): String = "already in the library as id=${existing.id}, ${existing.status}, ${existing.presetName}"
}
