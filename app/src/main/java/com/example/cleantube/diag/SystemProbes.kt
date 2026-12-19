package com.example.cleantube.diag

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Why did the last process end? Android 11 and later keep a short history of how each process of the app ended (user swipe,
 * crash, low memory, freeze). It is the one source that explains a silent disappearance, so it is read at every start,
 * written to the event log, and listed in full in the report.
 */
object ExitInfoReader {
    @RequiresApi(Build.VERSION_CODES.R)
    fun read(context: Context, max: Int): List<ExitRecord> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val infos = am.getHistoricalProcessExitReasons(context.packageName, 0, max)
        return infos.map { info ->
            ExitRecord(
                timestampMs = info.timestamp,
                pid = info.pid,
                processName = info.processName,
                reason = info.reason,
                status = info.status,
                importance = info.importance,
                description = info.description,
                pssKb = info.pss,
                rssKb = info.rss,
                trace = if (info.reason == ApplicationExitInfo.REASON_ANR) readTrace(info) else null
            )
        }
    }

    /** The first 8,000 characters of an ANR trace; null when the system kept none. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun readTrace(info: ApplicationExitInfo): String? =
        try {
            info.traceInputStream?.use { stream ->
                stream.bufferedReader().use { reader ->
                    val buffer = CharArray(8000)
                    val count = reader.read(buffer)
                    if (count > 0) String(buffer, 0, count) else null
                }
            }
        } catch (_: Throwable) {
            null
        }

    /** Writes one line per exit that is newer than the last one seen, then remembers the newest. Call from a background thread. */
    fun logNewExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Diag.i("exit", "exit records need Android 11 or newer; this phone has API ${Build.VERSION.SDK_INT}")
            return
        }
        val prefs = context.getSharedPreferences("diag_state", Context.MODE_PRIVATE)
        val last = prefs.getLong("last_exit_ts", 0L)
        var newest = last
        for (record in read(context, 8).sortedBy { it.timestampMs }) {
            if (record.timestampMs <= last) continue
            val level = if (ExitReasons.isAbnormal(record.reason)) Level.WARN else Level.INFO
            val description = record.description?.let { " desc=$it" }.orEmpty()
            Diag.log(
                level,
                "exit",
                "previous process ended: ${SystemNames.exitReason(record.reason)}(${record.reason}) at " +
                    "${DiagRuntime.formatter.time(record.timestampMs)} pid ${record.pid} " +
                    "importance ${SystemNames.importance(record.importance)}$description"
            )
            Counters.inc("exit.${SystemNames.exitReason(record.reason)}")
            if (record.timestampMs > newest) newest = record.timestampMs
        }
        if (newest != last) prefs.edit().putLong("last_exit_ts", newest).apply()
    }

    fun describeAll(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "(needs Android 11 or newer; this phone has API ${Build.VERSION.SDK_INT})"
        val records = read(context, 20)
        if (records.isEmpty()) return "(Android has no exit records for this app yet)"
        return Redactor.redact(records.joinToString("\n\n") { ExitReasons.format(it) { ms -> DiagRuntime.formatter.time(ms) } })
    }
}

/**
 * StrictMode in debug builds: reports disk, network and slow calls on the main thread, and leaked objects, each counted once
 * per place in the app's own code. Release builds do not run it.
 */
object StrictModeSetup {
    val violations = ViolationAggregator()

    fun install() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "strictmode-report").apply { isDaemon = true }
        }
        val threadPolicy = StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog()
        val vmPolicy = StrictMode.VmPolicy.Builder().detectAll().penaltyLog()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            threadPolicy.penaltyListener(executor, StrictMode.OnThreadViolationListener { violation -> report(violation) })
            vmPolicy.penaltyListener(executor, StrictMode.OnVmViolationListener { violation -> report(violation) })
        }
        StrictMode.setThreadPolicy(threadPolicy.build())
        StrictMode.setVmPolicy(vmPolicy.build())
        Diag.i("strictmode", "StrictMode is on (debug build)")
    }

    private fun report(violation: Throwable) {
        try {
            val type = violation.javaClass.simpleName
            Counters.inc("strictmode.$type")
            val kind = violations.record(type, violation.stackTrace.map { it.toString() })
            if (kind != null) Diag.w("strictmode", "$type at ${kind.where}\n${kind.frames}")
        } catch (_: Throwable) {
        }
    }
}

/**
 * Notices when the main thread stops answering. While the app is in the foreground a daemon thread asks the main thread, twice a
 * second, to answer a ping. If it has not answered after two seconds the main thread's stack is written to the event log, and
 * again at four and eight seconds; the first frame in the app's own code is the line that blocked.
 */
object StallWatchdog {
    private val tracker = StallTracker(thresholdMs = 2000)
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var foreground = false

    @Volatile
    private var running = false

    private val ping = Runnable {
        val blocked = tracker.pong(SystemClock.uptimeMillis())
        if (blocked != null) {
            Counters.inc("stall.count")
            Diag.w("stall", "main thread answered again after $blocked ms")
        }
    }

    fun start() {
        if (running) return
        running = true
        val thread = Thread({ loop() }, "stall-watchdog")
        thread.isDaemon = true
        thread.start()
    }

    fun setForeground(value: Boolean) {
        foreground = value
        if (!value) tracker.reset()
    }

    private fun loop() {
        while (running) {
            try {
                Thread.sleep(500)
                if (!foreground) continue
                when (val action = tracker.tick(SystemClock.uptimeMillis())) {
                    is StallTracker.Action.PostPing -> main.post(ping)
                    is StallTracker.Action.Sample -> sample(action)
                    is StallTracker.Action.None -> Unit
                }
            } catch (_: InterruptedException) {
                return
            } catch (_: Throwable) {
            }
        }
    }

    private fun sample(action: StallTracker.Action.Sample) {
        val frames = Looper.getMainLooper().thread.stackTrace.map { it.toString() }
        val firstApp = frames.firstOrNull { it.startsWith("com.example.cleantube") } ?: "(none in the app's code)"
        Counters.inc("stall.samples")
        Diag.w(
            "stall",
            "main thread blocked for ${action.blockedMs} ms (sample ${action.number}); first app frame: $firstApp\n" +
                frames.take(25).joinToString("\n") { "    at $it" }
        )
    }
}

/**
 * Reads the end of the system log. Without developer options the app can still ask `logcat` for its own entries on most
 * phones; the report says plainly when this phone refuses.
 */
object LogcatReader {
    class Result(val ok: Boolean, val lines: List<String>, val note: String)

    fun read(maxLines: Int, timeoutMs: Long = 4000): Result {
        var process: Process? = null
        try {
            val started: Process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", maxLines.toString())
                .redirectErrorStream(true)
                .start()
            process = started
            val lines = ArrayList<String>()
            val reader = Thread({
                try {
                    started.inputStream.bufferedReader().useLines { sequence ->
                        for (line in sequence) synchronized(lines) { lines.add(line) }
                    }
                } catch (_: Throwable) {
                }
            }, "diag-logcat")
            reader.isDaemon = true
            reader.start()
            reader.join(timeoutMs)
            val finished = !reader.isAlive
            if (!finished) started.destroy()
            val copy = synchronized(lines) { ArrayList(lines) }
            val note = when {
                !finished -> "stopped after $timeoutMs ms"
                copy.isEmpty() -> "the system log returned no lines"
                else -> "ok"
            }
            return Result(copy.isNotEmpty(), copy, note)
        } catch (t: Throwable) {
            return Result(false, emptyList(), "could not run logcat: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }
}

/**
 * Writes one memory line a minute while the process lives, and one each time the app comes to or leaves the screen. The first
 * reports showed the system ending the app twice in ten minutes with nothing in the log before it: a kill by the memory
 * manager sends no warning, so the trend leading up to it is the only evidence. Samples are taken on their own thread,
 * never on the main thread.
 */
object MemorySampler {
    private const val EVERY_SECONDS = 60L

    @Volatile
    private var pool: ScheduledExecutorService? = null

    @Synchronized
    fun start(context: Context) {
        if (pool != null) return
        val app = context.applicationContext
        val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "diag-memory").apply { isDaemon = true }
        }
        scheduler.scheduleWithFixedDelay({ sample(app, "minute") }, EVERY_SECONDS, EVERY_SECONDS, TimeUnit.SECONDS)
        scheduler.execute { sample(app, "start") }
        pool = scheduler
    }

    /** Takes a sample now, on the sampler's thread. */
    fun snapshot(context: Context, reason: String) {
        val scheduler = pool ?: return
        val app = context.applicationContext
        try {
            scheduler.execute { sample(app, reason) }
        } catch (_: Throwable) {
        }
    }

    private fun sample(app: Context, reason: String) {
        try {
            Diag.i("memory", "$reason: ${DiagInfo.memoryLine(app)}")
        } catch (_: Throwable) {
            // a failed sample must not cancel the schedule
        }
    }
}

/**
 * Asks Android what it thinks of the phone's sound and writes one line for the event log. Called a few seconds after the app is
 * left with a video playing, and again when it comes back, so a report can say whether the sound was still on. Each call is a
 * few quick system calls; it never throws.
 */
object AudioSampler {
    fun snapshot(context: Context, reason: String) {
        try {
            val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val sessions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) manager.activePlaybackConfigurations.size else -1
            val line = PlaybackDiag.audioLine(
                manager.isMusicActive,
                manager.getStreamVolume(AudioManager.STREAM_MUSIC),
                manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                manager.isStreamMute(AudioManager.STREAM_MUSIC),
                sessions
            )
            Diag.i("playback", "$reason: $line")
        } catch (t: Throwable) {
            Diag.w("playback", "could not read the sound state ($reason)", t)
        }
    }
}
