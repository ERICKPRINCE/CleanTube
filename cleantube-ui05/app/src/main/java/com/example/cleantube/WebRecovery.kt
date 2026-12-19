package com.example.cleantube

/**
 * The rules for coming back after the web page's own process (the WebView "renderer") is gone, either because Android ended
 * it to get memory back or because it crashed. No Android classes, so the rules are unit-tested.
 */
object WebRecovery {
    const val START_URL = "https://m.youtube.com"

    /**
     * The page to load again: the one that was open, if it is an ordinary web address. Anything else (empty, or a
     * debug address such as the one the "crash the web page" tool opens) goes back to the start page, so a lost
     * process can never lead to loading the very address that killed it.
     */
    fun reloadUrl(currentPageUrl: String): String {
        val url = currentPageUrl.trim()
        val ordinary = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
        return if (ordinary) url else START_URL
    }
}

/**
 * Allows at most [maxReloads] reloads inside any window of [windowMs]. Without it, a page that kills its process again and
 * again would reload for ever. Times come from the caller (a monotonic clock), so the tests need no clock.
 */
class ReloadLimiter(private val maxReloads: Int = 3, private val windowMs: Long = 120_000L) {
    private val times = ArrayDeque<Long>()

    /** True, and the reload is counted, when it is allowed; false, and nothing is counted, when the limit is reached. */
    fun tryReload(nowMs: Long): Boolean {
        while (times.isNotEmpty() && nowMs - times.first() > windowMs) times.removeFirst()
        if (times.size >= maxReloads) return false
        times.addLast(nowMs)
        return true
    }
}
