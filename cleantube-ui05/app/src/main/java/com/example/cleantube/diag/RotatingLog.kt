package com.example.cleantube.diag

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * The event log on disk: two files of at most [maxBytes] each (`events.log` and `events.1.log`). When the current file
 * is full it becomes the previous one and the oldest lines are gone, so the log can never grow past about twice the cap.
 * All methods are safe to call from any thread; a failing disk never throws out of here.
 */
class RotatingLog(
    private val dir: File,
    baseName: String = "events",
    private val maxBytes: Long = 256 * 1024
) {
    private val lock = Any()
    private val current = File(dir, "$baseName.log")
    private val previous = File(dir, "$baseName.1.log")
    private var out: BufferedOutputStream? = null
    private var size = 0L

    @Volatile
    var failures = 0
        private set

    /** Appends each line followed by a newline, rotating first when the current file would pass the cap. */
    fun append(lines: List<String>) {
        if (lines.isEmpty()) return
        synchronized(lock) {
            try {
                for (line in lines) {
                    val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
                    var stream = open()
                    if (size > 0 && size + bytes.size > maxBytes) {
                        rotate()
                        stream = open()
                    }
                    stream.write(bytes)
                    size += bytes.size
                }
                out?.flush()
            } catch (t: Throwable) {
                failures++
                closeQuietly()
            }
        }
    }

    /** The previous file followed by the current one, as text. Empty when nothing was written yet. */
    fun readAll(): String = synchronized(lock) {
        try {
            out?.flush()
            val first = if (previous.exists()) previous.readText(Charsets.UTF_8) else ""
            val second = if (current.exists()) current.readText(Charsets.UTF_8) else ""
            first + second
        } catch (t: Throwable) {
            failures++
            ""
        }
    }

    fun totalBytes(): Long = synchronized(lock) {
        (if (previous.exists()) previous.length() else 0L) + (if (current.exists()) current.length() else 0L)
    }

    fun fileCount(): Int = synchronized(lock) {
        (if (previous.exists()) 1 else 0) + (if (current.exists()) 1 else 0)
    }

    fun clear() {
        synchronized(lock) {
            closeQuietly()
            previous.delete()
            current.delete()
            size = 0L
        }
    }

    private fun open(): BufferedOutputStream {
        out?.let { return it }
        dir.mkdirs()
        size = if (current.exists()) current.length() else 0L
        val stream = BufferedOutputStream(FileOutputStream(current, true), 16 * 1024)
        out = stream
        return stream
    }

    private fun rotate() {
        closeQuietly()
        previous.delete()
        if (!current.renameTo(previous)) current.delete()
        size = 0L
    }

    private fun closeQuietly() {
        try {
            out?.close()
        } catch (_: Throwable) {
        }
        out = null
    }
}
