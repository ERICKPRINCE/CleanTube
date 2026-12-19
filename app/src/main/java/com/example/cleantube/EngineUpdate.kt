package com.example.cleantube

import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.zip.Inflater
import javax.net.ssl.SSLException

// The yt-dlp copy the app runs: which build it is, where it lives, and the rules for replacing it on request. Plain Kotlin with
// no Android or library imports, so the rules run in JVM unit tests. The calls into the download library are in EngineUpdater.

/** Which build of yt-dlp the Update button fetches. The names are the ones yt-dlp prints for itself (stable@..., nightly@...). */
enum class EngineChannel(val logName: String, val title: String, val blurb: String) {
    STABLE("stable", "Stable", "a release, made about once a month"),
    NIGHTLY("nightly", "Nightly", "built every day; fixes for YouTube changes arrive here first")
}

/** A yt-dlp build as its own version.py states it. */
class EngineVersion(val version: String, val channel: String?, val origin: String?, val commit: String?) {
    /** The way yt-dlp prints it, nightly@2026.12.14.235905, or just the number when the file names no channel. */
    val display: String get() = if (channel == null) version else "$channel@$version"

    /** For the log and the report: [display], where it came from and the start of its commit, as yt-dlp prints them. */
    val detail: String
        get() = buildString {
            append(display)
            if (origin != null) append(" from ").append(origin)
            if (commit != null) append(" [").append(commit.take(9)).append(']')
        }

    companion object {
        // only plain values are kept, so nothing odd in a file can end up in the log
        private val SAFE = Regex("^[A-Za-z0-9._/+@-]{1,80}$")

        /** Reads the text of yt_dlp/version.py. The version is required; the other lines are read when they hold a plain value. */
        fun parse(versionPy: String): EngineVersion? {
            val version = value(versionPy, "__version__") ?: return null
            return EngineVersion(version, value(versionPy, "CHANNEL"), value(versionPy, "ORIGIN"), value(versionPy, "RELEASE_GIT_HEAD"))
        }

        private fun value(text: String, name: String): String? {
            val line = Regex("(?m)^[ \\t]*" + Regex.escape(name) + "[ \\t]*=[ \\t]*['\"]([^'\"\\r\\n]*)['\"]")
            return line.find(text)?.groupValues?.get(1)?.takeIf { SAFE.matches(it) }
        }
    }
}

object EngineFiles {
    private const val VERSION_ENTRY = "yt_dlp/version.py"

    /** Where the download library keeps the yt-dlp it runs, as its source builds the path: noBackupFilesDir/youtubedl-android/yt-dlp/yt-dlp. */
    fun ytDlpFile(noBackupFilesDir: File): File = File(File(File(noBackupFilesDir, "youtubedl-android"), "yt-dlp"), "yt-dlp")

    /** The build inside a yt-dlp file, or null when the file is missing, is not a zip, or holds no version.py. Starts no process. */
    fun readVersion(file: File): EngineVersion? {
        return try {
            PrefixedZip.readEntry(file, VERSION_ENTRY, 20_000)?.let { EngineVersion.parse(String(it, Charsets.UTF_8)) }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Reads one small entry from a zip file that has other bytes in front of the zip part. yt-dlp's file is like that: a
 * "#!/usr/bin/env python3" line, then a zip whose offsets still count from the start of the zip part. Python and the JDK's zip
 * reader accept that; Android's may not, so the read is done here. Zip64 and encrypted entries are not handled (null).
 */
object PrefixedZip {
    private const val END_OF_DIRECTORY = 0x06054b50
    private const val DIRECTORY_ENTRY = 0x02014b50
    private const val LOCAL_HEADER = 0x04034b50
    private const val MAX_DIRECTORY = 4_000_000L

    fun readEntry(file: File, name: String, maxBytes: Int): ByteArray? {
        if (!file.isFile) return null
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            if (length < 22) return null
            // the end record is 22 bytes plus a comment of up to 65535 bytes, at the very end of the file
            val tailSize = minOf(length, 22L + 65_535L).toInt()
            val tail = ByteArray(tailSize)
            raf.seek(length - tailSize)
            raf.readFully(tail)
            var at = tailSize - 22
            while (at >= 0 && le32(tail, at) != END_OF_DIRECTORY) at--
            if (at < 0) return null
            val count = le16(tail, at + 10)
            val directorySize = u32(tail, at + 12)
            val directoryOffset = u32(tail, at + 16)
            if (count == 0xFFFF || directorySize == 0xFFFFFFFFL || directoryOffset == 0xFFFFFFFFL) return null
            val endAt = length - tailSize + at
            // the bytes in front of the zip part: where the end record is, minus where the zip says the directory ends
            val prefix = endAt - directorySize - directoryOffset
            if (prefix < 0 || directorySize > MAX_DIRECTORY) return null
            val directory = ByteArray(directorySize.toInt())
            raf.seek(prefix + directoryOffset)
            raf.readFully(directory)
            var p = 0
            for (i in 0 until count) {
                if (p + 46 > directory.size || le32(directory, p) != DIRECTORY_ENTRY) return null
                val flags = le16(directory, p + 8)
                val method = le16(directory, p + 10)
                val compressed = u32(directory, p + 20)
                val size = u32(directory, p + 24)
                val nameLength = le16(directory, p + 28)
                val extraLength = le16(directory, p + 30)
                val commentLength = le16(directory, p + 32)
                val localOffset = u32(directory, p + 42)
                if (p + 46 + nameLength > directory.size) return null
                if (String(directory, p + 46, nameLength, Charsets.UTF_8) == name) {
                    if (flags and 1 != 0 || size > maxBytes || compressed > 2L * maxBytes) return null
                    return readData(raf, prefix + localOffset, method, compressed.toInt(), size.toInt())
                }
                p += 46 + nameLength + extraLength + commentLength
            }
            return null
        }
    }

    private fun readData(raf: RandomAccessFile, localAt: Long, method: Int, compressed: Int, size: Int): ByteArray? {
        val header = ByteArray(30)
        raf.seek(localAt)
        raf.readFully(header)
        if (le32(header, 0) != LOCAL_HEADER) return null
        raf.seek(localAt + 30 + le16(header, 26) + le16(header, 28))
        val raw = ByteArray(compressed)
        raf.readFully(raw)
        return when (method) {
            0 -> if (compressed == size) raw else null
            8 -> inflate(raw, size)
            else -> null
        }
    }

    private fun inflate(raw: ByteArray, size: Int): ByteArray? {
        val inflater = Inflater(true)
        try {
            inflater.setInput(raw)
            val out = ByteArray(size)
            var done = 0
            while (done < size) {
                val n = inflater.inflate(out, done, size - done)
                if (n == 0 && (inflater.finished() || inflater.needsInput() || inflater.needsDictionary())) break
                done += n
            }
            return if (done == size) out else null
        } finally {
            inflater.end()
        }
    }

    private fun le16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, at: Int): Int = le16(b, at) or (le16(b, at + 2) shl 16)

    private fun u32(b: ByteArray, at: Int): Long = le32(b, at).toLong() and 0xFFFFFFFFL
}

/** What the Update button ends with: [text] for the person, [logLine] for the event log. */
class EngineUpdateOutcome(val kind: Kind, val text: String, val logLine: String) {
    enum class Kind { UPDATED, CURRENT, REFUSED, FAILED }
}

/** The words and rules around replacing yt-dlp: what blocks an update, what the question says, what the answer says. */
object EngineRules {
    const val DOWNLOAD_SIZE = "about 3 MB"

    // an update replaces the file a running download is reading, so nothing may be queued or running
    private val OPEN = setOf("QUEUED", "DOWNLOADING")

    fun updateBlockedBy(items: List<OfflineItem>): String? {
        val open = items.count { it.status in OPEN }
        return when (open) {
            0 -> null
            1 -> "A download is running or waiting. Update after it has finished."
            else -> "$open downloads are running or waiting. Update after they have finished."
        }
    }

    /** The question the person is asked before anything is downloaded. */
    fun confirmText(installed: EngineVersion?, channel: EngineChannel, onMobileData: Boolean): String {
        val parts = ArrayList<String>()
        parts += "Installed now: ${installed?.display ?: "an unknown build"}."
        parts += "This downloads the newest ${channel.title} build of yt-dlp from GitHub ($DOWNLOAD_SIZE) and uses it from the next download on."
        if (installed?.channel != null && installed.channel != channel.logName) {
            parts += "That is not the channel of the installed build, so it can be older. If downloads stop working afterwards, update again on the other channel."
        }
        if (onMobileData) parts += "You are on mobile data, which may cost money."
        parts += "Downloads must be finished first. The update takes up to a minute."
        return parts.joinToString("\n\n")
    }

    /** The line at the top of Logs. [lastResult] is the answer of the latest update since the app started, if there was one. */
    fun statusLine(installed: EngineVersion?, updating: Boolean, lastResult: String?): String {
        val first = when {
            updating -> "yt-dlp: an update is running now."
            installed != null -> "yt-dlp: ${installed.display} (updated only when you ask)"
            else -> "yt-dlp: version unknown (the installed copy could not be read). Update yt-dlp replaces it."
        }
        return if (lastResult == null) first else "$first\nLast update since the app started: $lastResult"
    }

    /** [status] is what the library answered: DONE, ALREADY_UP_TO_DATE, or something else (then the versions decide). */
    fun finished(channel: EngineChannel, status: String?, before: EngineVersion?, after: EngineVersion?, tookMs: Long): EngineUpdateOutcome {
        val was = before?.display ?: "unknown"
        val now = after?.display ?: "unknown"
        val changed = before?.display != after?.display
        val took = seconds(tookMs)
        val updated = status == "DONE" || (status != "ALREADY_UP_TO_DATE" && changed)
        val log = "update finished: channel=${channel.logName}, result=${status ?: "none"}, took $tookMs ms, " +
            if (changed) "was $was, now $now" else "installed $now"
        return if (updated) {
            val text = when {
                changed -> "Updated yt-dlp: $was \u2192 $now ($took)."
                before == null -> "Updated yt-dlp ($took). The version could not be read, so it is not known what changed."
                else -> "Installed the newest ${channel.title} build again: $now ($took)."
            }
            EngineUpdateOutcome(EngineUpdateOutcome.Kind.UPDATED, text, log)
        } else {
            val text = "Already up to date: $now. GitHub has nothing newer on the ${channel.title} channel ($took)."
            EngineUpdateOutcome(EngineUpdateOutcome.Kind.CURRENT, text, log)
        }
    }

    fun failed(channel: EngineChannel, error: Throwable, before: EngineVersion?, after: EngineVersion?, tookMs: Long): EngineUpdateOutcome {
        val tail = when {
            after == null -> ""
            before?.display == after.display -> " yt-dlp stays at ${after.display}."
            // the library puts its own copy back when installing a new one fails
            else -> " yt-dlp is now ${after.display}."
        }
        val log = "update failed: channel=${channel.logName}, took $tookMs ms, ${chainText(error)}, installed ${after?.display ?: "unknown"}"
        return EngineUpdateOutcome(EngineUpdateOutcome.Kind.FAILED, "The update did not work. ${reasonFor(error, channel)}$tail", log)
    }

    /** One plain sentence for why the update failed; the library wraps what really happened, so the whole chain is read. */
    fun reasonFor(error: Throwable, channel: EngineChannel): String {
        val chain = chainOf(error)
        val text = chain.joinToString(" ") { it.message.orEmpty() }
        val code = Regex("HTTP response code: (\\d{3})").find(text)?.groupValues?.get(1)
        return when {
            chain.any { it is UnknownHostException } -> "The phone could not find GitHub (api.github.com). Check the internet connection and try again."
            chain.any { it is SocketTimeoutException } -> "GitHub did not answer in time. Try again on a better connection."
            chain.any { it is ConnectException || it is NoRouteToHostException } -> "The phone could not connect to GitHub. Check the internet connection and try again."
            CertificateErrors.isCertificateError(text) || chain.any { it is SSLException } ->
                "The phone does not trust the connection to GitHub. A VPN, a proxy or a wrong date can cause this."
            code == "403" || code == "429" ->
                "GitHub refused the request, probably because this network has asked too often (the limit is 60 an hour). Try again later or on another network."
            code != null -> "GitHub answered with an error (code $code). Try again later."
            // Android reports every error answer from a web server as "file not found"
            chain.any { it is FileNotFoundException } ->
                "GitHub did not give out the release details. It may be limiting requests from this network, or the page moved. Try again later."
            text.contains("unable to get download url", ignoreCase = true) ->
                "GitHub's newest ${channel.title} release has no yt-dlp file. Try the other channel."
            text.contains("No space left", ignoreCase = true) || text.contains("ENOSPC") -> "The phone is out of storage space."
            else -> "Something went wrong (${chain.first().javaClass.simpleName}). The event log has the details."
        }
    }

    private fun chainOf(error: Throwable): List<Throwable> =
        generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(6).toList()

    /** The exception chain on one line for the log: the class and the start of the message of up to three links. */
    private fun chainText(error: Throwable): String =
        chainOf(error).take(3).joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message.orEmpty().replace('\n', ' ').take(120)}" }

    private fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.1f s", ms / 1000.0)
}

/** The event-log lines about yt-dlp that are not the answer to an update. */
object EngineLog {
    fun ready(version: EngineVersion?, tookMs: Long): String =
        "yt-dlp ready: ${version?.detail ?: "version unknown (the installed copy could not be read)"}; started in $tookMs ms; not updated at launch"

    fun updateRequested(channel: EngineChannel, installed: EngineVersion?, network: String): String =
        "update requested: channel=${channel.logName}, installed ${installed?.display ?: "unknown"}, network $network"
}
