package com.example.cleantube.diag

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Severity of an event-log line. NOTE is a line the user typed with Add a note. */
enum class Level(val letter: Char, val androidPriority: Int) {
    DEBUG('D', 3),
    INFO('I', 4),
    WARN('W', 5),
    ERROR('E', 6),
    NOTE('N', 4)
}

/**
 * Turns one event into one record of the event log:
 * `2026-12-07T12:45:03.123+03:00 I [main] tag: message`. A message with several lines (a stack trace) keeps them all;
 * the continuation lines start with four spaces, so a record always begins with a digit.
 */
class LineFormatter(private val zone: ZoneId, private val maxChars: Int = 3000) {
    private val timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")

    fun time(epochMs: Long): String = timestamp.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    fun format(epochMs: Long, level: Level, thread: String, tag: String, message: String): String {
        val clean = sanitize(message)
        val body = if (clean.length > maxChars) {
            clean.substring(0, maxChars) + " ...(+${clean.length - maxChars} chars)"
        } else {
            clean
        }
        val head = "${time(epochMs)} ${level.letter} [${sanitize(thread).take(24)}] ${sanitize(tag).take(24)}: "
        return head + body.replace("\n", "\n    ")
    }

    companion object {
        /** Drops carriage returns and replaces other control characters (except tab and newline) with a space. */
        fun sanitize(text: String): String {
            var clean = true
            for (ch in text) {
                if (ch == '\r' || (ch < ' ' && ch != '\n' && ch != '\t') || ch == '\u007f') {
                    clean = false
                    break
                }
            }
            if (clean) return text
            val out = StringBuilder(text.length)
            for (ch in text) {
                when {
                    ch == '\r' -> Unit
                    ch < ' ' && ch != '\n' && ch != '\t' -> out.append(' ')
                    ch == '\u007f' -> out.append(' ')
                    else -> out.append(ch)
                }
            }
            return out.toString()
        }
    }
}
