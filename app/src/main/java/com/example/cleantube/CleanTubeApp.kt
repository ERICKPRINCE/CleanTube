package com.example.cleantube

import android.app.Application
import android.util.Log
import com.example.cleantube.diag.Counters
import com.example.cleantube.diag.Diag
import com.example.cleantube.diag.DiagRuntime
import com.example.cleantube.diag.ProcessInfo
import com.example.cleantube.diag.SystemNames

/**
 * The application object. It exists to start the diagnostics (event log, crash file, probes) before anything else runs.
 * Only the main process starts them; a second process, such as LeakCanary's analyser, is left alone.
 */
class CleanTubeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            if (ProcessInfo.isMain(this)) DiagRuntime.start(this)
        } catch (t: Throwable) {
            Log.e("CleanTube", "diagnostics could not start", t)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try {
            val name = SystemNames.trimLevel(level)
            Counters.inc("memory.trim.$name")
            Diag.w("memory", "onTrimMemory $name")
        } catch (_: Throwable) {
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        try {
            Counters.inc("memory.lowMemory")
            Diag.w("memory", "onLowMemory")
        } catch (_: Throwable) {
        }
    }
}
