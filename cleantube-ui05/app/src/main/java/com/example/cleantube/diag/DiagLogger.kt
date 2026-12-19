package com.example.cleantube.diag

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The event logger. A call to [log] formats and redacts the line on the calling thread (a few microseconds), keeps it in a
 * small in-memory ring and queues it; a daemon thread writes the queue to the [RotatingLog]. Nothing here touches the
 * disk on the caller's thread, so logging from the main thread does not trip StrictMode, and nothing here throws.
 */
class DiagLogger(
    private val log: RotatingLog?,
    private val formatter: LineFormatter,
    private val redact: (String) -> String = Redactor::redact,
    private val clock: () -> Long = System::currentTimeMillis,
    private val mirror: ((Level, String, String) -> Unit)? = null,
    private val ringCapacity: Int = 400,
    queueCapacity: Int = 10_000,
    threadName: String = "diag-writer"
) {
    private sealed class Entry {
        class Line(val text: String) : Entry()
        class Flush(val latch: CountDownLatch) : Entry()
    }

    private val queue = LinkedBlockingQueue<Entry>(queueCapacity)
    private val ring = ArrayDeque<String>()
    private val ringLock = Any()
    private val dropped = AtomicLong(0)
    private val written = AtomicLong(0)
    private val internalErrors = AtomicLong(0)

    @Volatile
    private var stopped = false
    private val writer = Thread({ drain() }, threadName).apply {
        isDaemon = true
        start()
    }

    fun log(level: Level, tag: String, message: String, error: Throwable? = null) {
        logAt(clock(), Thread.currentThread().name, level, tag, message, error)
    }

    fun logAt(epochMs: Long, thread: String, level: Level, tag: String, message: String, error: Throwable?) {
        try {
            val text = if (error == null) message else message + "\n" + CrashFormat.stackText(error, 12, 4)
            val safe = redact(text)
            val line = formatter.format(epochMs, level, thread, tag, safe)
            synchronized(ringLock) {
                ring.addLast(line)
                while (ring.size > ringCapacity) ring.removeFirst()
            }
            try {
                mirror?.invoke(level, tag, safe)
            } catch (_: Throwable) {
                internalErrors.incrementAndGet()
            }
            if (!queue.offer(Entry.Line(line))) dropped.incrementAndGet()
        } catch (_: Throwable) {
            internalErrors.incrementAndGet()
        }
    }

    /** The newest [count] formatted lines since this logger started, from memory. */
    fun recent(count: Int): List<String> = synchronized(ringLock) { ring.toList().takeLast(count) }

    /** Waits until everything queued so far is on disk; false when that took longer than [timeoutMs]. */
    fun flush(timeoutMs: Long): Boolean {
        if (log == null) return true
        return try {
            val latch = CountDownLatch(1)
            if (!queue.offer(Entry.Flush(latch), timeoutMs, TimeUnit.MILLISECONDS)) false
            else latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            false
        }
    }

    /** Everything on disk (previous file, then current), after a flush. */
    fun readAll(): String {
        flush(1000)
        return log?.readAll().orEmpty()
    }

    fun stats(): Stats = Stats(
        linesWritten = written.get(),
        linesDropped = dropped.get(),
        internalErrors = internalErrors.get(),
        writeFailures = log?.failures ?: 0,
        bytesOnDisk = log?.totalBytes() ?: 0L,
        filesOnDisk = log?.fileCount() ?: 0
    )

    data class Stats(
        val linesWritten: Long,
        val linesDropped: Long,
        val internalErrors: Long,
        val writeFailures: Int,
        val bytesOnDisk: Long,
        val filesOnDisk: Int
    )

    fun shutdown() {
        stopped = true
        writer.interrupt()
    }

    private fun drain() {
        val batch = ArrayList<Entry>(256)
        while (!stopped) {
            try {
                val first = queue.poll(1, TimeUnit.SECONDS) ?: continue
                batch.add(first)
                queue.drainTo(batch, 255)
                writeBatch(batch)
            } catch (_: InterruptedException) {
                return
            } catch (_: Throwable) {
                internalErrors.incrementAndGet()
            } finally {
                for (entry in batch) if (entry is Entry.Flush) entry.latch.countDown()
                batch.clear()
            }
        }
    }

    private fun writeBatch(batch: List<Entry>) {
        val lines = ArrayList<String>(batch.size + 1)
        val lost = dropped.getAndSet(0)
        if (lost > 0) {
            lines.add(
                formatter.format(clock(), Level.WARN, "diag-writer", "diag", "$lost log lines were dropped: the writer was too busy")
            )
        }
        for (entry in batch) if (entry is Entry.Line) lines.add(entry.text)
        if (lines.isNotEmpty()) {
            try {
                log?.append(lines)
                written.addAndGet(lines.size.toLong())
            } catch (_: Throwable) {
                internalErrors.incrementAndGet()
            }
        }
    }
}

/**
 * The one place the rest of the app logs to. Lines logged before [install] (for example from a content provider that
 * starts before the Application) are kept, up to 200, and replayed with their original times.
 */
object Diag {
    private class Pending(
        val at: Long,
        val thread: String,
        val level: Level,
        val tag: String,
        val message: String,
        val error: Throwable?
    )

    private val lock = Any()
    private var pending: ArrayList<Pending>? = ArrayList()

    @Volatile
    private var logger: DiagLogger? = null

    fun install(newLogger: DiagLogger) {
        val early: List<Pending>
        synchronized(lock) {
            logger = newLogger
            early = pending ?: emptyList()
            pending = null
        }
        for (p in early) newLogger.logAt(p.at, p.thread, p.level, p.tag, p.message, p.error)
    }

    fun log(level: Level, tag: String, message: String, error: Throwable? = null) {
        try {
            val current = logger
            if (current != null) {
                current.log(level, tag, message, error)
                return
            }
            var queued = false
            synchronized(lock) {
                val list = pending
                if (list != null) {
                    if (list.size < 200) {
                        list.add(Pending(System.currentTimeMillis(), Thread.currentThread().name, level, tag, message, error))
                    }
                    queued = true
                }
            }
            if (!queued) logger?.log(level, tag, message, error)
        } catch (_: Throwable) {
        }
    }

    fun d(tag: String, message: String, error: Throwable? = null) = log(Level.DEBUG, tag, message, error)
    fun i(tag: String, message: String, error: Throwable? = null) = log(Level.INFO, tag, message, error)
    fun w(tag: String, message: String, error: Throwable? = null) = log(Level.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = log(Level.ERROR, tag, message, error)
    fun note(text: String) = log(Level.NOTE, "note", text)

    fun recent(count: Int): List<String> = logger?.recent(count) ?: emptyList()
    fun flush(timeoutMs: Long): Boolean = logger?.flush(timeoutMs) ?: false
    fun readAll(): String = logger?.readAll().orEmpty()
    fun stats(): DiagLogger.Stats? = logger?.stats()
    fun isInstalled(): Boolean = logger != null
}
