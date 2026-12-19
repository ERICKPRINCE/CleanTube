package com.example.cleantube

import com.example.cleantube.diag.CheckResult
import com.example.cleantube.diag.CheckStatus

/**
 * Keeps the time a wake lock is held. The audio service has the only wake lock in the app; this turns "held for how long" into a
 * line in the log and a number in Run checks instead of something to guess. Times are SystemClock.elapsedRealtime() values.
 * Plain Kotlin, so ordinary unit tests cover it.
 */
class WakeLockTracker {
    private var heldSince: Long? = null

    var acquisitions: Int = 0
        private set
    var longestHeldMs: Long = 0
        private set
    var totalHeldMs: Long = 0
        private set

    val isHeld: Boolean get() = heldSince != null

    /** False when the lock was already held; the second call changes nothing. */
    fun acquired(now: Long): Boolean {
        if (heldSince != null) return false
        heldSince = now
        acquisitions++
        return true
    }

    /** How long it was held, or null when it was not held. */
    fun released(now: Long): Long? {
        val since = heldSince ?: return null
        heldSince = null
        val held = maxOf(0L, now - since)
        totalHeldMs += held
        if (held > longestHeldMs) longestHeldMs = held
        return held
    }

    /** How long it has been held so far, or null when it is not held. */
    fun heldFor(now: Long): Long? = heldSince?.let { maxOf(0L, now - it) }
}

/**
 * What the two services are doing, for Run checks and the event log. The services write here (from the main thread) and the
 * check reads (from a background thread), so every access goes through one lock. [shared] is the instance the app uses.
 */
class ServiceStatus {
    /** Durations are already worked out against one clock reading, so [ServiceRules] needs no clock. */
    class Snapshot(
        val downloadRunning: Boolean,
        val downloadRunningMs: Long,
        val downloadActiveId: String?,
        val downloadQueued: Int,
        /** How long the running service has had nothing to do; null while it works or when it is stopped. */
        val downloadIdleMs: Long?,
        /** Why it last stopped; null when it has not run since the app started. */
        val downloadLastStop: String?,
        val downloadStoppedMs: Long,
        val audioRunning: Boolean,
        val audioWakeLockHeldMs: Long?,
        val audioWakeLockAcquisitions: Int,
        val audioWakeLockLongestMs: Long
    )

    private val lock = Any()
    private var downloadRunning = false
    private var downloadSince = 0L
    private var downloadActiveId: String? = null
    private var downloadQueued = 0
    private var downloadIdleSince: Long? = null
    private var downloadLastStop: String? = null
    private var downloadLastStopAt = 0L
    private var audioRunning = false
    private val audioWakeLock = WakeLockTracker()

    fun downloadCreated(now: Long) {
        synchronized(lock) {
            downloadRunning = true
            downloadSince = now
            downloadActiveId = null
            downloadQueued = 0
            downloadIdleSince = now
        }
    }

    fun downloadWork(now: Long, activeId: String?, queued: Int) {
        synchronized(lock) {
            downloadActiveId = activeId
            downloadQueued = queued
            downloadIdleSince = if (activeId == null && queued == 0) (downloadIdleSince ?: now) else null
        }
    }

    fun downloadDestroyed(now: Long, reason: String) {
        synchronized(lock) {
            downloadRunning = false
            downloadActiveId = null
            downloadQueued = 0
            downloadIdleSince = null
            downloadLastStop = reason
            downloadLastStopAt = now
        }
    }

    fun audioCreated() {
        synchronized(lock) { audioRunning = true }
    }

    fun audioDestroyed() {
        synchronized(lock) { audioRunning = false }
    }

    fun audioWakeLockAcquired(now: Long) {
        synchronized(lock) { audioWakeLock.acquired(now) }
    }

    /** How long the wake lock had been held, or null when it was not held. */
    fun audioWakeLockReleased(now: Long): Long? = synchronized(lock) { audioWakeLock.released(now) }

    fun snapshot(now: Long): Snapshot = synchronized(lock) {
        Snapshot(
            downloadRunning = downloadRunning,
            downloadRunningMs = if (downloadRunning) maxOf(0L, now - downloadSince) else 0L,
            downloadActiveId = downloadActiveId,
            downloadQueued = downloadQueued,
            downloadIdleMs = if (downloadRunning) downloadIdleSince?.let { maxOf(0L, now - it) } else null,
            downloadLastStop = downloadLastStop,
            downloadStoppedMs = if (downloadLastStop != null) maxOf(0L, now - downloadLastStopAt) else 0L,
            audioRunning = audioRunning,
            audioWakeLockHeldMs = audioWakeLock.heldFor(now),
            audioWakeLockAcquisitions = audioWakeLock.acquisitions,
            audioWakeLockLongestMs = audioWakeLock.longestHeldMs
        )
    }

    companion object {
        /** The instance the services write to and the Run checks read. */
        val shared = ServiceStatus()
    }
}

/** Turns a [ServiceStatus.Snapshot] into the line Run checks shows, and decides when it is worth a warning. */
object ServiceRules {
    /** A service that has had nothing to do for this long should have stopped itself. */
    const val IDLE_WARN_MS = 60_000L

    /** Android ends a data-sync foreground service after 6 hours; a service this old is about to be cut off. */
    const val NEAR_TIMEOUT_MS = 5L * 60 * 60 * 1000 + 30L * 60 * 1000

    const val LONG_WAKE_LOCK_MS = 4L * 60 * 60 * 1000

    fun evaluate(s: ServiceStatus.Snapshot): CheckResult {
        val problems = ArrayList<String>()
        val download = when {
            s.downloadRunning -> {
                val work = s.downloadActiveId?.let { "downloading $it" } ?: "no download active"
                "running ${duration(s.downloadRunningMs)} ($work, ${s.downloadQueued} waiting)"
            }
            s.downloadLastStop != null -> "stopped ${duration(s.downloadStoppedMs)} ago (${s.downloadLastStop})"
            else -> "has not run since the app started"
        }
        val idle = s.downloadIdleMs
        if (s.downloadRunning && idle != null && idle > IDLE_WARN_MS) {
            problems.add("the download service has had nothing to do for ${duration(idle)} but is still running")
        }
        if (s.downloadRunning && s.downloadRunningMs > NEAR_TIMEOUT_MS) {
            problems.add("the download service has run for ${duration(s.downloadRunningMs)}; Android ends a data-sync service after 6 hours")
        }

        val held = s.audioWakeLockHeldMs
        val audio = buildString {
            append(if (s.audioRunning) "running" else "stopped")
            append(", wake lock ")
            append(if (held != null) "held ${duration(held)}" else "not held")
            if (s.audioWakeLockAcquisitions > 0) {
                append(" (taken ${s.audioWakeLockAcquisitions}x, longest ${duration(s.audioWakeLockLongestMs)})")
            }
        }
        if (!s.audioRunning && held != null) problems.add("a wake lock is held although the audio service is not running")
        if (held != null && held > LONG_WAKE_LOCK_MS) problems.add("the audio wake lock has been held for ${duration(held)}")

        val text = "download service $download; audio service $audio"
        return if (problems.isEmpty()) CheckResult(CheckStatus.OK, text) else CheckResult(CheckStatus.WARN, text + "; " + problems.joinToString("; "))
    }

    /** 45 s, 3 min, 2 h 5 min. */
    fun duration(ms: Long): String {
        val seconds = maxOf(0L, ms) / 1000
        return when {
            seconds < 90 -> "$seconds s"
            seconds < 90 * 60 -> "${(seconds + 30) / 60} min"
            else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
        }
    }
}
