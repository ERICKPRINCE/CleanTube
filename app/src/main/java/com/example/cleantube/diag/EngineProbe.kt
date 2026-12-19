package com.example.cleantube.diag

import android.content.Context
import android.os.SystemClock
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest

/**
 * Starts yt-dlp once with -v and an address that cannot be downloaded, only to read the lines it prints about itself: its
 * version and which JavaScript engine it found. YouTube downloads need that engine, and the first reports showed them
 * failing without one. Nothing is downloaded and the network is not used. The reading of the lines is [EngineInfo].
 *
 * The answer is kept for five minutes, so sharing several reports in a row starts yt-dlp once.
 */
object EngineProbe {
    private const val KEEP_MS = 5 * 60 * 1000L
    private const val PROCESS_ID = "diag-engine"

    @Volatile
    private var keptAt = 0L

    @Volatile
    private var kept: CheckResult? = null

    fun run(context: Context): CheckResult {
        val now = SystemClock.elapsedRealtime()
        val earlier = kept
        if (earlier != null && now - keptAt < KEEP_MS) return earlier
        val result = probe(context.applicationContext)
        // an answer that names the JavaScript engine (or says there is none) can be reused; a failure to start is asked again
        if (result.detail.contains("; JavaScript engine: ")) {
            kept = result
            keptAt = now
        }
        return result
    }

    private fun probe(app: Context): CheckResult {
        val started = SystemClock.elapsedRealtime()
        try {
            YoutubeDL.getInstance().init(app)
        } catch (t: Throwable) {
            return CheckResult(CheckStatus.FAIL, "yt-dlp could not start: ${t.javaClass.simpleName}: ${t.message.orEmpty().take(200)}")
        }
        val request = YoutubeDLRequest("about:blank").apply { addOption("-v") }
        val output = try {
            YoutubeDL.getInstance().execute(request, PROCESS_ID) { _, _, _ -> }
            ""
        } catch (t: Throwable) {
            // yt-dlp stops with an error for this address, as intended; the library puts what it printed in the message
            t.message.orEmpty()
        }
        return EngineInfo.evaluate(output, SystemClock.elapsedRealtime() - started)
    }
}
