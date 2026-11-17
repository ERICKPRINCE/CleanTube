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

class DownloadProgressParser {
    private var previousPercent: Double? = null
    private var completedBytes = 0L
    private var completedTotal = 0L
    private var streamBytes = 0L
    private var streamTotal: Long? = null

    fun parse(progress: Float, etaSeconds: Long, line: String): DownloadProgress {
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
        val eta = ETA.find(line)?.groupValues?.getOrNull(1)?.let(::parseEta) ?: etaSeconds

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
        val TOTAL_BYTES = Regex("\\bof\\s+~?([0-9]+(?:\\.[0-9]+)?\\s*[KMGT]?i?B)", RegexOption.IGNORE_CASE)
        val SPEED = Regex("\\bat\\s+~?([0-9]+(?:\\.[0-9]+)?\\s*[KMGT]?i?B)/s", RegexOption.IGNORE_CASE)
        val ETA = Regex("\\bETA\\s+([0-9:]+)", RegexOption.IGNORE_CASE)

        private fun Double.pow(exponent: Int): Double {
            var result = 1.0
            repeat(exponent) { result *= 1024.0 }
            return result
        }
    }
}