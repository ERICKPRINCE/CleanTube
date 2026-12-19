package com.example.cleantube.diag

import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window

/**
 * Counts slow frames while a screen is visible and writes one "ui frames" line every 5 seconds when there were any.
 * Uses the platform's frame metrics (Android 7 and later), so it adds no library.
 */
class FrameWatcher(private val name: String) {
    private val handler = Handler(Looper.getMainLooper())
    private var window: Window? = null
    private var total = 0
    private var slow = 0
    private var worstMs = 0.0

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val ms = metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1_000_000.0
        total++
        if (ms > SLOW_MS) slow++
        if (ms > worstMs) worstMs = ms
    }

    private val flush = object : Runnable {
        override fun run() {
            report()
            handler.postDelayed(this, 5000L)
        }
    }

    fun start(target: Window?) {
        if (target == null || window != null) return
        try {
            target.addOnFrameMetricsAvailableListener(listener, handler)
            window = target
            handler.postDelayed(flush, 5000L)
        } catch (t: Throwable) {
            Diag.w("ui", "frame watcher could not start: ${t.javaClass.simpleName}")
        }
    }

    fun stop() {
        val target = window ?: return
        window = null
        handler.removeCallbacks(flush)
        try {
            target.removeOnFrameMetricsAvailableListener(listener)
        } catch (_: Throwable) {
        }
        report()
    }

    private fun report() {
        if (slow > 0) Diag.i("ui", "frames $name n=$total slow=$slow worst=${Math.round(worstMs)}ms")
        total = 0
        slow = 0
        worstMs = 0.0
    }

    private companion object {
        const val SLOW_MS = 16.7
    }
}
