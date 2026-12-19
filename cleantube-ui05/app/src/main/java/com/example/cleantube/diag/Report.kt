package com.example.cleantube.diag

import java.io.File
import java.util.TreeMap
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/** Which end of an over-long section survives: the start (crashes) or the end (logs). */
enum class Keep { HEAD, TAIL }

class ReportSection(
    val title: String,
    val maxChars: Int = 20_000,
    val keep: Keep = Keep.HEAD,
    val body: () -> String
)

/**
 * Joins the sections into one text file. A section that throws becomes one line saying so and the report carries on;
 * a section that is too long is cut at a line boundary with a note saying how much went.
 */
object ReportBuilder {
    fun build(preamble: String, sections: List<ReportSection>): String {
        val out = StringBuilder(preamble)
        if (!preamble.endsWith("\n")) out.append('\n')
        for (section in sections) {
            out.append("\n==== ").append(section.title).append(" ====\n")
            val text = try {
                section.body()
            } catch (t: Throwable) {
                "(this section failed: ${t.javaClass.simpleName}: ${t.message})"
            }
            out.append(cap(text.trimEnd(), section.maxChars, section.keep)).append('\n')
        }
        return out.toString()
    }

    fun cap(text: String, maxChars: Int, keep: Keep): String {
        if (text.length <= maxChars) return text
        return when (keep) {
            Keep.HEAD -> {
                var cut = text.lastIndexOf('\n', maxChars)
                if (cut <= 0) cut = maxChars
                text.substring(0, cut) + "\n...(${text.length - cut} more characters cut)"
            }
            Keep.TAIL -> {
                var cut = text.indexOf('\n', text.length - maxChars)
                cut = if (cut < 0) text.length - maxChars else cut + 1
                "...(${cut} earlier characters cut)\n" + text.substring(cut)
            }
        }
    }
}

/** Named numbers that later milestones fill in (players created, wake locks held...); they appear in every report. */
class CounterSet {
    private val values = ConcurrentHashMap<String, AtomicLong>()

    fun inc(name: String, by: Long = 1) {
        values.computeIfAbsent(name) { AtomicLong() }.addAndGet(by)
    }

    fun set(name: String, value: Long) {
        values.computeIfAbsent(name) { AtomicLong() }.set(value)
    }

    fun get(name: String): Long = values[name]?.get() ?: 0L

    fun snapshot(): Map<String, Long> {
        val sorted = TreeMap<String, Long>()
        for ((key, value) in values) sorted[key] = value.get()
        return sorted
    }

    fun format(): String {
        val snap = snapshot()
        if (snap.isEmpty()) return "(none yet)"
        return snap.entries.joinToString("\n") { "${it.key} = ${it.value}" }
    }
}

object Counters {
    private val all = CounterSet()
    fun inc(name: String, by: Long = 1) = all.inc(name, by)
    fun set(name: String, value: Long) = all.set(name, value)
    fun get(name: String): Long = all.get(name)
    fun snapshot(): Map<String, Long> = all.snapshot()
    fun format(): String = all.format()
}

/** Notes the user typed with Add a note, one per line in a small file; the oldest go first. */
class NotesStore(private val file: File, private val maxNotes: Int = 60, private val maxChars: Int = 2000) {
    private val lock = Any()

    fun add(epochMs: Long, text: String) {
        val flat = text.replace("\r", "").replace("\n", " / ").trim().take(maxChars)
        if (flat.isEmpty()) return
        synchronized(lock) {
            try {
                file.parentFile?.mkdirs()
                val lines = (if (file.exists()) file.readLines(Charsets.UTF_8) else emptyList()) + "$epochMs\t$flat"
                file.writeText(lines.takeLast(maxNotes).joinToString("\n") + "\n", Charsets.UTF_8)
            } catch (_: Throwable) {
            }
        }
    }

    fun readAll(formatTime: (Long) -> String): String = synchronized(lock) {
        try {
            if (!file.exists()) return@synchronized ""
            file.readLines(Charsets.UTF_8).mapNotNull { line ->
                val tab = line.indexOf('\t')
                val at = if (tab > 0) line.substring(0, tab).toLongOrNull() else null
                if (at == null) null else formatTime(at) + "  " + line.substring(tab + 1)
            }.joinToString("\n")
        } catch (_: Throwable) {
            ""
        }
    }

    fun count(): Int = synchronized(lock) {
        try {
            if (file.exists()) file.readLines(Charsets.UTF_8).count { it.isNotBlank() } else 0
        } catch (_: Throwable) {
            0
        }
    }
}

/** Picks the records of one tag out of the event log text, for the report's Freezes and StrictMode sections. */
object EventLogFilter {
    /**
     * A record starts at a line that begins with a digit (the time) and continues over the lines indented by four spaces.
     * Returns the newest [maxRecords] records whose tag is [tag], oldest first, or a note when there are none.
     */
    fun byTag(log: String, tag: String, maxRecords: Int): String {
        val marker = "] $tag: "
        val records = ArrayList<String>()
        var current: StringBuilder? = null
        var wanted = false
        fun close() {
            val done = current
            if (done != null && wanted) records.add(done.toString().trimEnd())
            current = null
            wanted = false
        }
        for (line in log.lineSequence()) {
            if (line.isNotEmpty() && line[0].isDigit()) {
                close()
                current = StringBuilder(line).append('\n')
                wanted = line.contains(marker)
            } else {
                current?.append(line)?.append('\n')
            }
        }
        close()
        if (records.isEmpty()) return "(none recorded)"
        return records.takeLast(maxRecords).joinToString("\n")
    }
}

enum class CheckStatus(val label: String) { OK("OK  "), WARN("WARN"), FAIL("FAIL"), SKIPPED("SKIP") }

class CheckResult(val status: CheckStatus, val detail: String)

/**
 * A read-only probe. It is started with Run checks and listed in the report; it exists in release builds too.
 * [timeoutMs] replaces the runner's default time limit for a probe that is slow by nature (starting yt-dlp takes seconds).
 */
class DiagCheck(val id: String, val title: String, val timeoutMs: Long? = null, val run: () -> CheckResult)

/** A test that crashes or damages something on purpose to prove recovery. Offered in debug builds only. */
class DiagTool(val id: String, val title: String, val hint: String, val run: () -> String)

/** Where later milestones register their checks and tools; registering the same id again replaces the old entry. */
object DiagRegistry {
    private val checkList = CopyOnWriteArrayList<DiagCheck>()
    private val toolList = CopyOnWriteArrayList<DiagTool>()

    fun addCheck(check: DiagCheck) {
        checkList.removeAll { it.id == check.id }
        checkList.add(check)
    }

    fun addTool(tool: DiagTool) {
        toolList.removeAll { it.id == tool.id }
        toolList.add(tool)
    }

    fun checks(): List<DiagCheck> = checkList.toList()
    fun tools(): List<DiagTool> = toolList.toList()
}

object CheckRunner {
    /**
     * Runs every check at the same time, each with its own time limit counted from the start (the check's own
     * [DiagCheck.timeoutMs], else [perCheckTimeoutMs]); a check that throws or hangs becomes a FAIL line.
     */
    fun runAll(checks: List<DiagCheck>, perCheckTimeoutMs: Long): List<Pair<DiagCheck, CheckResult>> {
        if (checks.isEmpty()) return emptyList()
        val pool = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "diag-check").apply { isDaemon = true }
        }
        try {
            val begun = System.nanoTime()
            val started = checks.map { check -> check to pool.submit(Callable { check.run() }) }
            return started.map { (check, future) ->
                val limitMs = check.timeoutMs ?: perCheckTimeoutMs
                val remainingNanos = limitMs * 1_000_000L - (System.nanoTime() - begun)
                val result = try {
                    future.get(if (remainingNanos > 0L) remainingNanos else 0L, TimeUnit.NANOSECONDS)
                } catch (_: TimeoutException) {
                    future.cancel(true)
                    CheckResult(CheckStatus.FAIL, "did not finish within $limitMs ms")
                } catch (e: ExecutionException) {
                    val cause = e.cause
                    CheckResult(CheckStatus.FAIL, "threw ${cause?.javaClass?.simpleName}: ${cause?.message}")
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    CheckResult(CheckStatus.FAIL, "interrupted")
                }
                check to result
            }
        } finally {
            pool.shutdown()
        }
    }

    fun format(results: List<Pair<DiagCheck, CheckResult>>): String {
        if (results.isEmpty()) return "(no checks registered)"
        return results.joinToString("\n") { (check, result) ->
            "[${result.status.label}] ${check.title}: ${result.detail}"
        }
    }
}

object Sizes {
    fun human(bytes: Long): String {
        if (bytes < 0) return "unknown"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var index = -1
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        return String.format(java.util.Locale.US, "%.1f %s", value, units[index])
    }
}
