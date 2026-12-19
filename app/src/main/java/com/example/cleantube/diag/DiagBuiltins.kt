package com.example.cleantube.diag

import android.content.ClipboardManager
import android.content.Intent
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.example.cleantube.DownloadOptions
import com.example.cleantube.DownloadUrl
import com.example.cleantube.OfflineDownloadService
import com.example.cleantube.QualityPreset
import com.example.cleantube.ServiceRules
import com.example.cleantube.ServiceStatus
import java.util.UUID

/**
 * The checks and debug tools every build has. Later milestones add their own with [DiagRegistry.addCheck] and
 * [DiagRegistry.addTool]; they show up in Logs without any change here.
 *
 * Checks only read; they exist in release builds too. Tools crash or flood on purpose, so they are registered in debug builds only.
 */
object DiagBuiltins {
    private const val GB = 1024L * 1024L * 1024L
    private const val MB = 1024L * 1024L
    private const val DIAG_TRAFFIC_TAG = 0x4449

    fun register() {
        DiagRegistry.addCheck(DiagCheck("storage", "Storage") { storage() })
        DiagRegistry.addCheck(DiagCheck("network", "Network") { network() })
        // one real HTTPS connection (a few seconds when the network is slow), so it gets more time than the quick checks
        DiagRegistry.addCheck(DiagCheck("tls", "HTTPS to YouTube", timeoutMs = 20_000) { tls() })
        DiagRegistry.addCheck(DiagCheck("battery", "Battery and background limits") { battery() })
        DiagRegistry.addCheck(DiagCheck("notifications", "Notifications") { notifications() })
        DiagRegistry.addCheck(DiagCheck("webview", "WebView") { webView() })
        DiagRegistry.addCheck(DiagCheck("diagnostics", "Diagnostics store") { store() })
        DiagRegistry.addCheck(DiagCheck("systemlog", "System log access") { systemLog() })
        // starting yt-dlp (a Python program) takes seconds, so this check gets more time than the others
        DiagRegistry.addCheck(DiagCheck("engine", "Download engine", timeoutMs = 30_000) { EngineProbe.run(context()) })
        DiagRegistry.addCheck(DiagCheck("services", "Background services") { services() })

        if (DiagRuntime.debuggable) {
            DiagRegistry.addTool(
                DiagTool(
                    "crash",
                    "Test crash (the app closes)",
                    "Throws an exception on the main thread. After you reopen the app, Crashes in the report starts with it."
                ) { testCrash() }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "freeze",
                    "Freeze the UI for 6 seconds",
                    "Blocks the main thread. Do not touch the screen until it ends; the report then lists the freeze and the line that blocked."
                ) { freeze() }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "flood",
                    "Write 1,000 log lines",
                    "Writes a burst of short lines to prove the log keeps up. It uses about a fifth of the log's space, so older lines stay."
                ) { flood() }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "kill",
                    "Kill the app like a low-memory kill",
                    "Ends the app's process at once, with no crash file, the way Android does when memory runs short. " +
                        "Reopen it later; the report's exit records then show a kill by signal."
                ) { kill() }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "webcrash",
                    "Crash the web page's process (in 10 s)",
                    "Ends the web view's own process, as Android does when memory is short. The app should stay open and load the page " +
                        "again. Stay on screen to watch it, or press Home and come back after a minute."
                ) { DiagActions.crashWebProcess?.invoke() ?: "The main screen is not open." }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "urlcheck",
                    "Check the address on the clipboard",
                    "Copy a link first (a YouTube share link, a Short, or anything else). Shows whether a download would accept it, " +
                        "the address yt-dlp would get and the options for 720p. Nothing is downloaded."
                ) { urlCheck() }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "servicestop",
                    "Stop the download service now",
                    "Asks Android to stop the download service, as it does when it reclaims one. A running download should end as Paused " +
                        "(not stuck as Downloading), and CleanTube should leave Active apps once the service is gone."
                ) { stopDownloadService() }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "servicethrow",
                    "Force a service exception",
                    "Starts the download service and throws inside it. The app must stay open and the service should stop by itself; " +
                        "Logs then shows the exception under service."
                ) { forceServiceException() }
            )
            DiagRegistry.addTool(
                DiagTool(
                    "failnext",
                    "Fail the next download with an exception",
                    "Arms a one-time fault: the next download you start throws inside the service. Its card should end as Failed with " +
                        "an unexpected-error sentence, the app should stay open, and the download after it should work normally."
                ) { failNextDownload() }
            )
        }
    }

    private fun context() = DiagRuntime.appContext()

    // ---- checks ------------------------------------------------------------------------------------------------

    private fun storage(): CheckResult {
        val space = DiagInfo.internalSpace(context())
        val text = "${Sizes.human(space.freeBytes)} free of ${Sizes.human(space.totalBytes)}"
        return when {
            space.freeBytes < 300 * MB -> CheckResult(CheckStatus.FAIL, "$text: downloads will fail")
            space.freeBytes < GB -> CheckResult(CheckStatus.WARN, "$text: low for video downloads")
            else -> CheckResult(CheckStatus.OK, text)
        }
    }

    private fun network(): CheckResult {
        val n = DiagInfo.networkState(context())
        val dataSaver = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) DiagInfo.dataSaver(context()) else 1
        return when {
            !n.connected -> CheckResult(CheckStatus.WARN, "not connected")
            !n.validated -> CheckResult(CheckStatus.WARN, "${n.kind} is connected but Android has not confirmed internet access (sign-in page?)")
            dataSaver == 3 -> CheckResult(CheckStatus.WARN, "${n.kind}, but Data Saver restricts this app in the background")
            else -> CheckResult(CheckStatus.OK, "${n.kind}, validated, metered ${n.metered}, VPN ${n.vpn}")
        }
    }

    private fun tls(): CheckResult {
        // a tagged socket is not reported as untagged traffic by StrictMode in debug builds
        TrafficStats.setThreadStatsTag(DIAG_TRAFFIC_TAG)
        try {
            return TlsProbe.run()
        } finally {
            TrafficStats.clearThreadStatsTag()
        }
    }

    private fun battery(): CheckResult {
        val ctx = context()
        val problems = ArrayList<String>()
        var failed = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (DiagInfo.backgroundRestricted(ctx)) {
                problems.add("background use is restricted for this app")
                failed = true
            }
            val bucket = DiagInfo.standbyBucket(ctx)
            if (bucket >= 45) {
                problems.add("standby bucket ${SystemNames.standbyBucket(bucket)}")
                failed = true
            } else if (bucket >= 40) {
                problems.add("standby bucket ${SystemNames.standbyBucket(bucket)}")
            }
        }
        if (DiagInfo.powerSaveOn(ctx)) problems.add("power saver is on")
        if (DiagInfo.ignoringBatteryOptimisation(ctx) == false) problems.add("this app is not exempt from battery optimisation")
        return when {
            failed -> CheckResult(CheckStatus.FAIL, problems.joinToString("; "))
            problems.isNotEmpty() -> CheckResult(CheckStatus.WARN, problems.joinToString("; "))
            else -> CheckResult(CheckStatus.OK, "no limits found")
        }
    }

    private fun notifications(): CheckResult {
        val s = DiagInfo.notificationState(context())
        return when {
            !s.enabled -> CheckResult(CheckStatus.WARN, "notifications are off: download and playback controls will not show")
            s.permissionGranted == false -> CheckResult(CheckStatus.WARN, "the notification permission is not granted")
            s.blockedChannels.isNotEmpty() -> CheckResult(CheckStatus.WARN, "blocked channels: ${s.blockedChannels.joinToString()}")
            else -> CheckResult(CheckStatus.OK, "enabled; channels: ${s.channels}")
        }
    }

    private fun webView(): CheckResult {
        val version = DiagInfo.webViewVersion()
        return if (version == null) CheckResult(CheckStatus.WARN, "version unknown on this Android version") else CheckResult(CheckStatus.OK, version)
    }

    private fun store(): CheckResult {
        val s = Diag.stats() ?: return CheckResult(CheckStatus.FAIL, "the event log did not start")
        val text = "event log ${Sizes.human(s.bytesOnDisk)}, ${s.linesWritten} lines written, ${s.linesDropped} dropped, " +
            "${s.writeFailures} write failures, ${s.internalErrors} internal errors"
        return if (s.writeFailures > 0 || s.internalErrors > 0) CheckResult(CheckStatus.WARN, text) else CheckResult(CheckStatus.OK, text)
    }

    /** Writes one line to the system log and looks for it again: proves whether the System log tail in the report works. */
    private fun systemLog(): CheckResult {
        val marker = "probe-" + UUID.randomUUID().toString().substring(0, 8)
        Log.i("CleanTubeProbe", marker)
        val result = LogcatReader.read(300, 3000)
        return when {
            !result.ok -> CheckResult(CheckStatus.WARN, "this phone does not let the app read the system log (${result.note}); the report goes without it")
            LogcatTail.containsMarker(result.lines, marker) -> CheckResult(CheckStatus.OK, "readable (${result.lines.size} lines)")
            else -> CheckResult(CheckStatus.WARN, "the system log is readable but did not show this app's newest line")
        }
    }

    /** Whether the download service and the audio service are running, why the download service last stopped, and the wake lock's time held. */
    private fun services(): CheckResult = ServiceRules.evaluate(ServiceStatus.shared.snapshot(SystemClock.elapsedRealtime()))

    // ---- debug tools -------------------------------------------------------------------------------------------

    private fun testCrash(): String {
        Diag.w("tool", "Test crash requested from Logs")
        Handler(Looper.getMainLooper()).postDelayed({
            throw IllegalStateException("Test crash from Logs > Debug tools")
        }, 300)
        return "The app will close in a moment. Reopen it, then open Logs and share the report."
    }

    private fun freeze(): String {
        Diag.w("tool", "Freeze requested from Logs: blocking the main thread for 6 s")
        // Starts after a short delay so the screen can first show what is about to happen.
        Handler(Looper.getMainLooper()).postDelayed({ Thread.sleep(6000) }, 400)
        return "The screen will not respond for 6 seconds. Wait, then open Logs and share the report."
    }

    private fun flood(): String {
        val padding = "x".repeat(40)
        for (i in 1..1000) Diag.d("flood", "line $i $padding")
        Diag.flush(5000)
        val s = Diag.stats() ?: return "Wrote 1,000 lines."
        return "Wrote 1,000 lines. The log on disk is ${Sizes.human(s.bytesOnDisk)} in ${s.filesOnDisk} file(s); " +
            "its cap is 512 KB. Dropped lines: ${s.linesDropped}."
    }

    private fun kill(): String {
        Diag.w("tool", "Process kill requested from Logs")
        // A short delay lets the screen show what is about to happen; the log is written out before the process goes.
        Handler(Looper.getMainLooper()).postDelayed({
            Diag.flush(500)
            Process.killProcess(Process.myPid())
        }, 400)
        return "The app will vanish in a moment, like a low-memory kill. Reopen it later, then open Logs and share the report."
    }

    private fun urlCheck(): String {
        val clipboard = context().getSystemService(ClipboardManager::class.java)
        val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context())?.toString().orEmpty()
        if (text.isBlank()) return "The clipboard is empty. Copy a link first, then run this tool again."
        val verdict = DownloadUrl.check(text)
        // the log gets the verdict only; the text that was checked may hold things that should not be kept
        Diag.i("tool", "urlcheck: ${if (verdict.accepted) "accepted" else "refused"}, ${verdict.reason}")
        if (!verdict.accepted) return "Refused: ${verdict.reason}."
        val options = DownloadOptions.build("<downloads folder>/<id>.%(ext)s", QualityPreset.HD_720, "<cookie file>", "<user agent>")
        return "Accepted: ${verdict.reason}.\n\nAddress given to yt-dlp:\n${verdict.url}\n\nOptions at 720p:\n${DownloadOptions.describe(options)}"
    }

    private fun stopDownloadService(): String {
        val ctx = context()
        val wasRunning = ctx.stopService(Intent(ctx, OfflineDownloadService::class.java))
        Diag.w("tool", "Stop the download service requested from Logs (it was running: $wasRunning)")
        return if (wasRunning) {
            "Asked Android to stop the download service. A running download should now show Paused. Run checks, Background services, " +
                "says why the service stopped."
        } else {
            "The download service was not running, so nothing was stopped."
        }
    }

    private fun forceServiceException(): String {
        Diag.w("tool", "Force a service exception requested from Logs")
        OfflineDownloadService.debugThrow(context())
        return "Started the download service and made it throw inside its own coroutine. The app should stay open and the service " +
            "should stop by itself; open Logs to see the exception under service."
    }

    private fun failNextDownload(): String {
        DiagFaults.armWorkerFault()
        Diag.w("tool", "Armed: the next download will throw inside the download service")
        return "Armed once. Start a download now: its card should end as Failed with an unexpected-error sentence, the app should stay open, " +
            "and the download after that should work normally."
    }
}
