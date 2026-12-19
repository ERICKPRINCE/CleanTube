package com.example.cleantube.diag

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.time.ZoneId

/**
 * Starts the diagnostics once, from [com.example.cleantube.CleanTubeApp]. Every step runs on its own inside a try block, so a
 * failure in one probe cannot stop the app or the other probes. The crash handler goes first.
 */
object DiagRuntime {
    private const val LOG_TAG = "CleanTube"

    private var context: Context? = null

    lateinit var formatter: LineFormatter
        private set
    lateinit var crashStore: CrashStore
        private set
    lateinit var notes: NotesStore
        private set

    @Volatile
    var debuggable: Boolean = false
        private set

    @Volatile
    var started: Boolean = false
        private set

    fun appContext(): Context = context ?: throw IllegalStateException("diagnostics have not started")

    fun start(app: Application) {
        if (started) return
        context = app
        debuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val base = File(app.filesDir, "diag")
        formatter = LineFormatter(ZoneId.systemDefault())
        crashStore = CrashStore(File(base, "crashes"))
        notes = NotesStore(File(base, "notes.txt"))
        Diag.install(
            DiagLogger(
                log = RotatingLog(base),
                formatter = formatter,
                mirror = { level, tag, message -> Log.println(level.androidPriority, LOG_TAG, "$tag: $message") }
            )
        )
        started = true

        step("crash handler") { installCrashHandler(app) }
        step("process start line") {
            Diag.i(
                "app",
                "process start pid=${Process.myPid()} name=${ProcessInfo.name(app)} version=${DiagInfo.versionName(app)} " +
                    "debuggable=$debuggable android=${Build.VERSION.RELEASE}/${Build.VERSION.SDK_INT} " +
                    "device=${Build.MANUFACTURER} ${Build.MODEL}"
            )
        }
        step("lifecycle logger") { app.registerActivityLifecycleCallbacks(LifecycleLogger()) }
        step("checks and tools") { DiagBuiltins.register() }
        step("ui aids") { UiDebug.register(app, debuggable) }
        if (debuggable) step("StrictMode") { StrictModeSetup.install() }
        step("stall watchdog") { StallWatchdog.start() }
        step("memory samples") { MemorySampler.start(app) }
        step("exit records") {
            val thread = Thread({
                try {
                    ExitInfoReader.logNewExits(app)
                } catch (t: Throwable) {
                    Diag.e("exit", "could not read the exit records", t)
                }
            }, "diag-exit-records")
            thread.isDaemon = true
            thread.start()
        }
    }

    private fun step(name: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.e(LOG_TAG, "diagnostics step failed: $name", t)
            Diag.e("diag", "start-up step failed: $name", t)
        }
    }

    private fun installCrashHandler(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(
            CrashHandler(
                store = crashStore,
                previous = previous,
                header = { DiagInfo.shortHeader(app) },
                recentLines = { Diag.recent(100) },
                redact = Redactor::redact,
                clock = System::currentTimeMillis,
                formatTime = { formatter.time(it) },
                flushLog = { Diag.flush(it) },
                logLine = { message, error -> Diag.e("crash", message, error) }
            )
        )
    }
}

/** Which process this is: the app also gets a second process when LeakCanary is added in a later milestone. */
object ProcessInfo {
    fun name(app: Application): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return Application.getProcessName()
        return try {
            String(File("/proc/self/cmdline").readBytes(), Charsets.UTF_8).trim('\u0000')
        } catch (_: Throwable) {
            app.packageName
        }
    }

    fun isMain(app: Application): Boolean = name(app) == app.packageName

    fun uptimeMs(): Long = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
}

/** Logs every activity's lifecycle and tells the freeze detector when the app is in the foreground. */
class LifecycleLogger : Application.ActivityLifecycleCallbacks {
    private var startedCount = 0

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        Diag.i("lifecycle", "${activity.localClassName} created (restored=${savedInstanceState != null})")
    }

    override fun onActivityStarted(activity: Activity) {
        startedCount++
        StallWatchdog.setForeground(startedCount > 0)
        Diag.i("lifecycle", "${activity.localClassName} started")
        MemorySampler.snapshot(activity, "app on screen")
    }

    override fun onActivityResumed(activity: Activity) {
        Diag.i("lifecycle", "${activity.localClassName} resumed")
    }

    override fun onActivityPaused(activity: Activity) {
        Diag.i("lifecycle", "${activity.localClassName} paused (pip=${pipOf(activity)})")
    }

    override fun onActivityStopped(activity: Activity) {
        startedCount--
        StallWatchdog.setForeground(startedCount > 0)
        Diag.i(
            "lifecycle",
            "${activity.localClassName} stopped (pip=${pipOf(activity)}, changingConfig=${activity.isChangingConfigurations})"
        )
        MemorySampler.snapshot(activity, "app left the screen")
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
        Diag.d("lifecycle", "${activity.localClassName} saving state")
    }

    override fun onActivityDestroyed(activity: Activity) {
        Diag.i(
            "lifecycle",
            "${activity.localClassName} destroyed (finishing=${activity.isFinishing}, changingConfig=${activity.isChangingConfigurations})"
        )
    }

    private fun pipOf(activity: Activity): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInPictureInPictureMode
}
