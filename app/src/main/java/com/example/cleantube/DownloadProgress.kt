package com.example.cleantube

import java.util.Locale
import kotlin.math.roundToLong

enum class DownloadControl {
    PAUSE,
    CANCEL
}

enum class DownloadPhase {
    STARTING,
    TRANSFERRING,
    PROCESSING
}

data class DownloadNotificationState(
    val text: String,
    val percent: Int?,
    val isIndeterminate: Boolean,
    val isPaused: Boolean,
    val canPause: Boolean,
    val canResume: Boolean,
    val canCancel: Boolean
) {
    companion object {
        fun create(
            item: OfflineItem?,
            progress: DownloadProgress?,
            pausedLabel: String,
            queuedLabel: String,
            startingLabel: String
        ): DownloadNotificationState {
            val isPaused = item?.status == "PAUSED"
            val savedProgress = item?.takeIf { isPaused }?.let {
                DownloadProgress(it.progressPercent, it.downloadedBytes, it.totalBytes)
            }
            val current = progress ?: savedProgress
            val text = when {
                isPaused -> listOfNotNull(
                    pausedLabel,
                    current?.takeIf { it.percent != null || it.downloadedBytes != null }?.summary()
                ).joinToString(" · ")
                item?.status == "QUEUED" -> queuedLabel
                current != null -> current.summary()
                else -> startingLabel
            }
            return DownloadNotificationState(
                text = text,
                percent = current?.percent,
                isIndeterminate = current?.isIndeterminate ?: true,
                isPaused = isPaused,
                canPause = item?.status == "DOWNLOADING",
                canResume = isPaused,
                canCancel = item?.status in setOf("DOWNLOADING", "QUEUED", "PAUSED")
            )
        }
    }
}

data class DownloadProgress(
    val percent: Int?,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val speedBytesPerSecond: Long? = null,
    val etaSeconds: Long? = null,
    val phase: DownloadPhase = DownloadPhase.TRANSFERRING
) {
    val isIndeterminate: Boolean get() = percent == null

    fun summary(): String = when (phase) {
        DownloadPhase.STARTING -> "Starting download…"
        DownloadPhase.PROCESSING -> "Preparing your download…"
        DownloadPhase.TRANSFERRING -> buildList {
            add(percent?.let { "$it%" } ?: "Downloading")
            if (downloadedBytes != null && totalBytes != null) {
                add("${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}")
            }
            speedBytesPerSecond?.takeIf { it > 0L }?.let { add("${formatBytes(it)}/s") }
            etaSeconds?.takeIf { it >= 0L }?.let { add("${it}s left") }
        }.joinToString(" · ")
    }

    companion object {
        fun starting() = DownloadProgress(null, phase = DownloadPhase.STARTING)

        fun formatBytes(bytes: Long): String {
            if (bytes < 0L) return "—"
            val units = listOf("B", "KB", "MB", "GB", "TB")
            var value = bytes.toDouble()
            var unitIndex = 0
            while (value >= 1024.0 && unitIndex < units.lastIndex) {
                value /= 1024.0
                unitIndex++
            }
            return if (unitIndex == 0) "$bytes ${units[unitIndex]}"
            else String.format(Locale.US, "%.1f %s", value, units[unitIndex])
        }
    }
}

/**
 * What the progress parser saw during one download: counts and a few cleaned sample lines, nothing else, so it can go into
 * the diagnostic report. It shows on real yt-dlp output whether sizes, speeds and times are being read (REL-17).
 */
data class ProgressLineStats(
    val lines: Int,
    val progressLines: Int,
    val withTotalSize: Int,
    val withSpeed: Int,
    val withEta: Int,
    val knownTotalBytes: Long?
) {
    fun summary(): String = buildString {
        append("$progressLines progress lines in $lines lines read; total size in $withTotalSize of $progressLines, ")
        append("speed in $withSpeed of $progressLines, time left in $withEta of $progressLines; total size known: ")
        append(knownTotalBytes?.let { DownloadProgress.formatBytes(it) } ?: "no")
    }
}

class DownloadProgressParser(private val sampleLimit: Int = 3) {
    private var lines = 0
    private var progressLines = 0
    private var withTotalSize = 0
    private var withSpeed = 0
    private var withEta = 0
    private var samplesKept = 0
    private var sampleToTake: String? = null
    private var previousPercent: Double? = null
    private var completedBytes = 0L
    private var completedTotal = 0L
    private var streamBytes = 0L
    private var streamTotal: Long? = null

    @Synchronized
    fun parse(progress: Float, etaSeconds: Long, line: String): DownloadProgress {
        lines++
        if (isProcessingLine(line)) {
            return DownloadProgress(
                percent = 100,
                downloadedBytes = (completedBytes + streamBytes).takeIf { it > 0L },
                totalBytes = (completedTotal + (streamTotal ?: 0L)).takeIf { it > 0L },
                phase = DownloadPhase.PROCESSING
            )
        }

        val linePercent = PERCENT.find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val currentPercent = (linePercent ?: progress.toDouble())
            .takeIf { it.isFinite() && it >= 0.0 }
            ?.coerceIn(0.0, 100.0)
        val parsedTotal = TOTAL_BYTES.find(line)?.groupValues?.getOrNull(1)?.let(::parseBytes)
        val parsedSpeed = SPEED.find(line)?.groupValues?.getOrNull(1)?.let(::parseBytes)
        val lineEta = ETA.find(line)?.groupValues?.getOrNull(1)?.let(::parseEta)
        val eta = lineEta ?: etaSeconds
        noteLine(line, parsedTotal, parsedSpeed, lineEta)

        if (currentPercent != null && previousPercent != null && currentPercent + 8.0 < previousPercent!!) {
            streamTotal?.let { total ->
                completedBytes += total
                completedTotal += total
            } ?: run {
                completedBytes += streamBytes
            }
            streamBytes = 0L
            streamTotal = null
        }
        if (parsedTotal != null) streamTotal = parsedTotal
        if (currentPercent != null && streamTotal != null) {
            streamBytes = (streamTotal!! * currentPercent / 100.0).roundToLong().coerceIn(0L, streamTotal!!)
        }
        previousPercent = currentPercent

        val total = (completedTotal + (streamTotal ?: 0L)).takeIf { it > 0L }
        val bytes = (completedBytes + streamBytes).takeIf { it > 0L }
        val overallPercent = if (total != null && bytes != null) {
            (bytes * 100.0 / total).toInt().coerceIn(0, 99)
        } else {
            currentPercent?.toInt()?.coerceIn(0, 99)
        }
        return DownloadProgress(
            percent = overallPercent,
            downloadedBytes = bytes,
            totalBytes = total,
            speedBytesPerSecond = parsedSpeed,
            etaSeconds = eta.takeIf { it >= 0L }
        )
    }

    /** Counts and totals so far; safe to call from another thread than the one parsing. */
    @Synchronized
    fun stats() = ProgressLineStats(
        lines = lines,
        progressLines = progressLines,
        withTotalSize = withTotalSize,
        withSpeed = withSpeed,
        withEta = withEta,
        knownTotalBytes = (completedTotal + (streamTotal ?: 0L)).takeIf { it > 0L }
    )

    /**
     * A cleaned progress line that gave no total size, once, the first few times it happens; null otherwise. The caller logs
     * it, so a download whose sizes are not read leaves its first lines in the report.
     */
    @Synchronized
    fun takeNewSample(): String? = sampleToTake.also { sampleToTake = null }

    private fun noteLine(line: String, total: Long?, speed: Long?, lineEta: Long?) {
        if (!(line.contains("[download]") && PERCENT.containsMatchIn(line))) return
        progressLines++
        if (total != null) withTotalSize++
        else if (samplesKept < sampleLimit) {
            samplesKept++
            sampleToTake = cleanSample(line)
        }
        if (speed != null) withSpeed++
        if (lineEta != null) withEta++
    }

    private fun cleanSample(line: String): String =
        line.trim().replace(WHITESPACE, " ").take(SAMPLE_LENGTH).replace(UNSAFE, "?")

    private fun isProcessingLine(line: String): Boolean {
        val value = line.lowercase(Locale.ROOT)
        return listOf("[merger]", "[extractaudio]", "post-process", "postprocess", "fixup:", "merging formats")
            .any(value::contains)
    }

    private fun parseBytes(value: String): Long? {
        val match = SIZE.matchEntire(value.trim()) ?: return null
        val amount = match.groupValues[1].toDoubleOrNull() ?: return null
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        val exponent = when (unit) {
            "kb", "kib" -> 1
            "mb", "mib" -> 2
            "gb", "gib" -> 3
            "tb", "tib" -> 4
            else -> 0
        }
        return (amount * 1024.0.pow(exponent)).takeIf { it.isFinite() && it <= Long.MAX_VALUE }
            ?.roundToLong()
    }

    private fun parseEta(value: String): Long? {
        val rawParts = value.split(':')
        if (rawParts.size !in 1..3) return null
        val parts = rawParts.map { it.toLongOrNull() ?: return null }
        if (parts.size == 1) return parts.single()
        if (parts.size !in 2..3) return null
        if (parts.drop(1).any { it !in 0L..59L }) return null
        return parts.fold(0L) { total, part -> total * 60L + part }
    }

    private companion object {
        val PERCENT = Regex("([0-9]+(?:\\.[0-9]+)?)%")
        val SIZE = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*([KMGT]?i?B)", RegexOption.IGNORE_CASE)
        // yt-dlp pads an estimated size as "~ 54.00MiB" (a tilde, then spaces), so allow whitespace after the tilde.
        val TOTAL_BYTES = Regex("\\bof\\s+~?\\s*([0-9]+(?:\\.[0-9]+)?\\s*[KMGT]?i?B)", RegexOption.IGNORE_CASE)
        val SPEED = Regex("\\bat\\s+~?\\s*([0-9]+(?:\\.[0-9]+)?\\s*[KMGT]?i?B)/s", RegexOption.IGNORE_CASE)
        val ETA = Regex("\\bETA\\s+([0-9:]+)", RegexOption.IGNORE_CASE)
        val WHITESPACE = Regex("\\s+")
        val UNSAFE = Regex("[^A-Za-z0-9 .,:/%()\\[\\]~=_-]")
        const val SAMPLE_LENGTH = 140

        private fun Double.pow(exponent: Int): Double {
            var result = 1.0
            repeat(exponent) { result *= 1024.0 }
            return result
        }
    }
}