package com.example.cleantube

import android.content.Context
import android.net.TrafficStats
import android.os.SystemClock
import com.example.cleantube.diag.Counters
import com.example.cleantube.diag.Diag
import com.example.cleantube.diag.DiagInfo
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDL.UpdateChannel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Replaces the yt-dlp copy on request (Logs > Update yt-dlp). Nothing here runs at launch: the app used to fetch the newest
 * nightly build at every start, which made the first download wait for the network and ran code from the internet without
 * anyone asking. The rules and the words are in EngineUpdate.kt; this file only makes the library call.
 *
 * The library (read in its source, version 0.17.2) checks GitHub for the newest release of the chosen channel, downloads the
 * "yt-dlp" file, deletes the old copy and puts the new one in its place. It does not check a checksum or a signature, and the
 * call that asks GitHub has no time limit, so the screen stops waiting on its own and the update goes on in the background.
 */
object EngineUpdater {
    // the network calls of the update carry this tag, so StrictMode does not flag them as untagged sockets
    private const val TRAFFIC_TAG = 0x4559

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "engine-update").apply { isDaemon = true }
    }
    private val busy = AtomicBoolean(false)

    @Volatile
    private var last: EngineUpdateOutcome? = null

    val isRunning: Boolean get() = busy.get()

    /** Reads the file on the phone, so it is called off the main thread. */
    fun installedVersion(context: Context): EngineVersion? =
        EngineFiles.readVersion(EngineFiles.ytDlpFile(context.applicationContext.noBackupFilesDir))

    /** The line at the top of Logs. Reads a file, so it is called off the main thread. */
    fun statusText(context: Context): String = EngineRules.statusLine(installedVersion(context), isRunning, last?.text)

    /** Starts one update on its own thread. [onDone] is called on that thread, whatever happens. */
    fun start(context: Context, channel: EngineChannel, onDone: (EngineUpdateOutcome) -> Unit) {
        val app = context.applicationContext
        if (!busy.compareAndSet(false, true)) {
            onDone(EngineUpdateOutcome(EngineUpdateOutcome.Kind.REFUSED, "An update is already running. Wait for it to finish.", "update refused: one is already running"))
            return
        }
        worker.execute {
            val outcome = try {
                runUpdate(app, channel)
            } catch (error: Throwable) {
                Diag.e("engine", "update stopped by an unexpected error", error)
                EngineUpdateOutcome(
                    EngineUpdateOutcome.Kind.FAILED,
                    "The update did not work (${error.javaClass.simpleName}). The event log has the details.",
                    "update stopped: ${error.javaClass.simpleName}"
                )
            } finally {
                busy.set(false)
            }
            if (outcome.kind != EngineUpdateOutcome.Kind.REFUSED) last = outcome
            try {
                onDone(outcome)
            } catch (error: Throwable) {
                Diag.e("engine", "the update answer could not be shown", error)
            }
        }
    }

    private fun runUpdate(app: Context, channel: EngineChannel): EngineUpdateOutcome {
        val repository = OfflineRepository.getInstance(app)
        // the new file replaces the one a running download reads, so nothing may be queued or running
        EngineRules.updateBlockedBy(repository.items())?.let { reason ->
            Diag.w("engine", "update refused: downloads are queued or running")
            Counters.inc("engine.update.refused")
            return EngineUpdateOutcome(EngineUpdateOutcome.Kind.REFUSED, reason, "update refused: downloads are queued or running")
        }
        // the library needs yt-dlp to be started; this returns at once when it already is
        try {
            runBlocking { repository.initialize() }
        } catch (error: Throwable) {
            Diag.e("engine", "update stopped: yt-dlp did not start", error)
            Counters.inc("engine.update.failed")
            return EngineUpdateOutcome(
                EngineUpdateOutcome.Kind.FAILED,
                "yt-dlp did not start, so it cannot be updated (${error.javaClass.simpleName}).",
                "update stopped: yt-dlp did not start: ${error.javaClass.simpleName}"
            )
        }
        val before = installedVersion(app)
        val network = try {
            DiagInfo.networkState(app).let { "${it.kind}, validated ${it.validated}, metered ${it.metered}, VPN ${it.vpn}" }
        } catch (_: Throwable) {
            "unknown"
        }
        Diag.i("engine", EngineLog.updateRequested(channel, before, network))
        val libraryChannel: UpdateChannel = when (channel) {
            EngineChannel.STABLE -> UpdateChannel._STABLE
            EngineChannel.NIGHTLY -> UpdateChannel._NIGHTLY
        }
        val started = SystemClock.elapsedRealtime()
        var status: String? = null
        var error: Throwable? = null
        TrafficStats.setThreadStatsTag(TRAFFIC_TAG)
        try {
            val answer = YoutubeDL.getInstance().updateYoutubeDL(app, libraryChannel)
            status = answer?.toString()
        } catch (failure: Throwable) {
            error = failure
        } finally {
            TrafficStats.clearThreadStatsTag()
        }
        val took = SystemClock.elapsedRealtime() - started
        val after = installedVersion(app)
        val failure = error
        return if (failure != null) {
            val outcome = EngineRules.failed(channel, failure, before, after, took)
            Diag.e("engine", outcome.logLine, failure)
            Counters.inc("engine.update.failed")
            outcome
        } else {
            val outcome = EngineRules.finished(channel, status, before, after, took)
            Diag.i("engine", outcome.logLine)
            Counters.inc("engine.update.${outcome.kind.name.lowercase()}")
            outcome
        }
    }
}
