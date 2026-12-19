package com.example.cleantube.diag

import java.io.File
import java.util.IdentityHashMap

/** Stack traces as text, with a cap on frames and causes and protection against cause cycles. */
object CrashFormat {
    fun stackText(error: Throwable, maxFrames: Int = 30, maxCauses: Int = 6): String {
        val out = StringBuilder()
        val seen = IdentityHashMap<Throwable, Boolean>()
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth <= maxCauses && seen.put(current, true) == null) {
            if (depth > 0) out.append("Caused by: ")
            out.append(current.javaClass.name)
            val message = try {
                current.message
            } catch (_: Throwable) {
                null
            }
            if (message != null) out.append(": ").append(message)
            out.append('\n')
            val frames = current.stackTrace
            val shown = minOf(frames.size, maxFrames)
            for (i in 0 until shown) out.append("    at ").append(frames[i].toString()).append('\n')
            if (frames.size > shown) out.append("    ... ").append(frames.size - shown).append(" more\n")
            current = current.cause
            depth++
        }
        return out.toString().trimEnd()
    }
}

/** Crash files, one per crash, newest kept: `crash-<epoch millis>.txt`. */
class CrashStore(private val dir: File, private val keep: Int = 5) {
    /** Returns the file, or null when the disk refused; never throws. */
    fun write(epochMs: Long, text: String): File? = try {
        dir.mkdirs()
        val file = File(dir, "crash-$epochMs.txt")
        file.writeText(text, Charsets.UTF_8)
        files().drop(keep).forEach { it.delete() }
        file
    } catch (_: Throwable) {
        null
    }

    /** Newest first. */
    fun files(): List<File> =
        (dir.listFiles() ?: emptyArray<File>())
            .filter { it.name.startsWith("crash-") && it.name.endsWith(".txt") }
            .sortedByDescending { epochOf(it) }

    fun epochOf(file: File): Long =
        file.name.removePrefix("crash-").removeSuffix(".txt").toLongOrNull() ?: 0L

    fun count(): Int = files().size

    /** (epoch, text) for the newest [max] crashes, each text cut to [maxChars]. */
    fun readRecent(max: Int, maxChars: Int): List<Pair<Long, String>> =
        files().take(max).map { file ->
            val text = try {
                file.readText(Charsets.UTF_8)
            } catch (t: Throwable) {
                "(could not read ${file.name}: ${t.javaClass.simpleName})"
            }
            epochOf(file) to (if (text.length > maxChars) text.substring(0, maxChars) + "\n...(cut)" else text)
        }
}

/**
 * Installed as the default uncaught-exception handler. It writes the crash to a file first, then hands the exception to
 * the handler that was there before, so Android still shows its crash dialog and ends the process. Whatever goes wrong
 * inside this class is swallowed: a diagnostic must never make a crash worse.
 */
class CrashHandler(
    private val store: CrashStore,
    private val previous: Thread.UncaughtExceptionHandler?,
    private val header: () -> String,
    private val recentLines: () -> List<String>,
    private val redact: (String) -> String,
    private val clock: () -> Long,
    private val formatTime: (Long) -> String,
    private val flushLog: (Long) -> Unit,
    private val logLine: (String, Throwable) -> Unit
) : Thread.UncaughtExceptionHandler {
    @Volatile
    private var handling = false

    override fun uncaughtException(thread: Thread, error: Throwable) {
        if (!handling) {
            handling = true
            try {
                val now = clock()
                val text = buildString {
                    append("CleanTube crash\n")
                    append("Time: ").append(formatTime(now)).append('\n')
                    append("Thread: ").append(thread.name).append('\n')
                    append(try { header() } catch (_: Throwable) { "" })
                    append("\nException:\n")
                    append(CrashFormat.stackText(error))
                    append("\n\nLast events before the crash:\n")
                    val lines = try { recentLines() } catch (_: Throwable) { emptyList() }
                    for (line in lines.takeLast(60)) append(line).append('\n')
                }
                store.write(now, redact(text))
                logLine("Uncaught exception on thread ${thread.name}", error)
                flushLog(500)
            } catch (_: Throwable) {
            }
        }
        try {
            previous?.uncaughtException(thread, error)
        } catch (_: Throwable) {
        }
    }
}
