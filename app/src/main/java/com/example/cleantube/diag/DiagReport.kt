package com.example.cleantube.diag

import android.content.Context

/**
 * Builds the text file the user attaches in the chat. It is assembled from independent sections, so one that fails shows as one
 * line and the rest still arrive. Call it from a background thread: it reads files, runs the checks and the system log.
 */
object DiagReport {
    const val FORMAT = 1

    fun build(context: Context): String {
        Diag.flush(1500)
        val formatter = DiagRuntime.formatter
        val eventLog = Diag.readAll()
        val preamble = buildString {
            append("CleanTube diagnostic report\n")
            append("Report format: ").append(FORMAT).append('\n')
            append("Generated: ").append(formatter.time(System.currentTimeMillis())).append('\n')
            append("Cookies, tokens, e-mail and IP addresses are removed; video IDs are kept.\n")
            append("Attach this file in the chat.\n")
        }
        val sections = listOf(
            ReportSection("Build and device", 8_000) { DiagInfo.buildAndDevice(context) },
            ReportSection("Storage and memory", 4_000) { DiagInfo.storageAndMemory(context) },
            ReportSection("Network and power", 4_000) { DiagInfo.networkAndPower(context) },
            ReportSection("Notes from you", 8_000) {
                Redactor.redact(DiagRuntime.notes.readAll { formatter.time(it) }).ifBlank { "(none)" }
            },
            ReportSection("Crashes (newest first)", 40_000) { crashes() },
            ReportSection("Why earlier processes ended", 16_000) { ExitInfoReader.describeAll(context) },
            ReportSection("Freezes of the main thread", 12_000) { EventLogFilter.byTag(eventLog, "stall", 12) },
            ReportSection("StrictMode (debug build only)", 12_000) { strictMode(eventLog) },
            ReportSection("Checks", 8_000) { CheckRunner.format(CheckRunner.runAll(DiagRegistry.checks(), 4_000)) },
            ReportSection("Counters", 4_000) { Counters.format() },
            ReportSection("System log tail (this app only)", 50_000, Keep.TAIL) { systemLog() },
            ReportSection("Event log (oldest first)", 300_000, Keep.TAIL) { eventLog.ifBlank { "(empty)" } }
        )
        return ReportBuilder.build(preamble, sections)
    }

    private fun crashes(): String {
        val list = DiagRuntime.crashStore.readRecent(3, 12_000)
        if (list.isEmpty()) return "(none recorded)"
        return list.joinToString("\n\n") { (at, text) -> "--- crash at ${DiagRuntime.formatter.time(at)} ---\n$text" }
    }

    private fun strictMode(eventLog: String): String {
        if (!DiagRuntime.debuggable) return "(off: StrictMode runs in the debug build only)"
        return StrictModeSetup.violations.summary() + "\n\n" + EventLogFilter.byTag(eventLog, "strictmode", 10)
    }

    private fun systemLog(): String {
        val result = LogcatReader.read(500)
        if (!result.ok) return "(not available on this phone: ${result.note})"
        return LogcatTail.process(result.lines, 400, 45_000) { Redactor.redact(it) }
    }
}
