package com.example.cleantube

import com.example.cleantube.diag.Redactor
import java.util.Locale

/**
 * The kinds of download failure the person is told about in one plain sentence. [key] is what the event log and the counters
 * use; [plain] is what the failed card shows, kept under the card's old 140-character limit. yt-dlp's own text stays in Logs
 * (see [DownloadErrors.logLine]).
 */
enum class DownloadFailure(val key: String, val plain: String) {
    CERTIFICATE("certificate", CertificateErrors.PLAIN_REASON),
    STORAGE("storage", "No room to save this on the phone, or the folder can't be written. Free some space, then retry."),
    NETWORK_BLOCKED("network-blocked", "Android blocked the app's network access. Check Data Saver and battery limits (Logs > Run checks), then retry."),
    AGE_RESTRICTED("age-restricted", "This video is age-restricted and needs a signed-in account, so it can't be downloaded."),
    BLOCKED("blocked", "YouTube blocked this download. Update yt-dlp in Logs, then try again."),
    RATE_LIMITED("rate-limited", "YouTube is limiting this connection. Wait a few minutes, then try again."),
    MEMBERS_ONLY("members-only", "This video is for channel members only, so it can't be downloaded."),
    GEO_BLOCKED("geo-blocked", "This video isn't available in your country."),
    LIVE("live", "This is a live stream or a premiere that isn't over yet. Try again after it ends."),
    UNSUPPORTED("unsupported", "yt-dlp does not support this address."),
    NO_JS_RUNTIME("no-js-runtime", "yt-dlp has no JavaScript runtime here, so YouTube hides this video's files. Details: Logs."),
    NO_FORMAT("no-format", "YouTube offered no file in this quality. Pick another quality, or update yt-dlp."),
    UNAVAILABLE("unavailable", "This video is private, removed or unavailable, so it can't be downloaded."),
    NETWORK("network", "The connection to YouTube dropped or timed out. Check the network, then retry."),
    SERVER("server", "YouTube had a server problem. Try again later."),
    PROCESSING("processing", "Joining the video and audio failed. Details: Logs."),
    ENGINE("engine", "The download engine (yt-dlp) failed to run. Update it in Logs, or reinstall the app."),
    INTERNAL("internal", "CleanTube hit an unexpected error. Details: Logs."),
    UNCLASSIFIED("unclassified", "Download failed. The reason is in Logs.")
}

/**
 * What [DownloadErrors.classify] found: the category, the last error line of yt-dlp's output (already redacted and cut short,
 * safe for the log) and whether the output mentioned the JavaScript runtime anywhere.
 */
class FailureReport(val kind: DownloadFailure, val detail: String, val jsRuntimeWarning: Boolean) {
    val plain: String get() = kind.plain
}

/**
 * Turns the text of a failed yt-dlp run into a [FailureReport]. The wording of yt-dlp's errors changes between versions, so
 * each category is a short list of phrases that only that failure produces; an error that fits none is [DownloadFailure.UNCLASSIFIED]
 * and says so in the log, which is how new wording gets noticed. Plain Kotlin, covered by unit tests with real-looking messages.
 *
 * yt-dlp prints warnings and errors together, so the decision is made on the last "ERROR:" line, not on the whole text: the
 * JavaScript-runtime warning, for one, appears on every YouTube run without a runtime and says nothing about the cause of
 * an unrelated failure.
 */
object DownloadErrors {
    /** The log keeps this many characters of yt-dlp's last error line. */
    const val DETAIL_MAX_CHARS = 300
    private const val MIN_TITLE_CHARS = 5
    private val SITE_SUFFIX = Regex("""\s*[-|\u2013\u2014]\s*YouTube\s*$""", RegexOption.IGNORE_CASE)

    private class Rule(val kind: DownloadFailure, val markers: List<String>, val pattern: Regex? = null) {
        fun matches(text: String): Boolean = markers.any(text::contains) || pattern?.containsMatchIn(text) == true
    }

    private val JS_MARKERS = listOf(
        "javascript runtime", "js runtime", "challenge solving failed", "signature solving failed", "challenge solver", "wiki/ejs"
    )

    // The first rule that matches the error line wins, so the specific rules come before the general ones.
    private val RULES = listOf(
        Rule(
            DownloadFailure.STORAGE,
            listOf(
                "no space left", "errno 28", "errno 122", "disk quota", "not enough space", "read-only file system", "errno 30",
                "unable to open for writing", "unable to write", "failed to write"
            )
        ),
        // Android refuses a socket with EACCES when Data Saver or a background limit blocks the app; a file error mentions a path and is caught above
        Rule(DownloadFailure.NETWORK_BLOCKED, listOf("errno 13")),
        Rule(DownloadFailure.AGE_RESTRICTED, listOf("confirm your age", "age-restricted", "age restricted", "inappropriate for some users")),
        Rule(
            DownloadFailure.BLOCKED,
            listOf(
                "not a bot", "confirm you're not", "confirm you are not", "sign in to confirm", "http error 403", "403: forbidden",
                "po token", "po_token", "not available on this app"
            )
        ),
        Rule(
            DownloadFailure.RATE_LIMITED,
            listOf("http error 429", "too many requests", "rate-limited", "rate limited", "rate limit", "isn't available, try again later")
        ),
        Rule(DownloadFailure.MEMBERS_ONLY, listOf("members-only", "members only", "join this channel", "channel's members")),
        Rule(DownloadFailure.GEO_BLOCKED, listOf("in your country", "geo restricted", "geo-restricted", "geoblock")),
        Rule(DownloadFailure.LIVE, listOf("live event", "live stream recording", "premieres in", "premiere will begin")),
        Rule(DownloadFailure.UNSUPPORTED, listOf("unsupported url", "is not a valid url")),
        Rule(DownloadFailure.NO_JS_RUNTIME, JS_MARKERS),
        Rule(
            DownloadFailure.NO_FORMAT,
            listOf("requested format is not available", "only images are available", "no video formats found", "no formats found")
        ),
        Rule(
            DownloadFailure.UNAVAILABLE,
            listOf(
                "video unavailable", "this video is unavailable", "this video is not available", "video is not available",
                "private video", "this video is private", "has been removed", "no longer available", "has been terminated",
                "http error 404", "does not exist"
            )
        ),
        Rule(
            DownloadFailure.NETWORK,
            listOf(
                "name or service not known", "temporary failure in name resolution", "no address associated with hostname",
                "nodename nor servname", "gaierror", "unknownhostexception", "unable to resolve host", "network is unreachable",
                "no route to host", "connection reset", "connection aborted", "connection refused", "connection timed out",
                "connection error", "failed to establish a new connection", "max retries exceeded", "remote end closed",
                "incompleteread", "incomplete read", "broken pipe", "timed out", "timeout", "unexpected eof",
                "eof occurred in violation of protocol", "urlerror", "transporterror",
                "errno -2", "errno -3", "errno 101", "errno 104", "errno 110", "errno 111", "errno 113"
            )
        ),
        Rule(DownloadFailure.SERVER, emptyList(), Regex("""http error 5\d\d""")),
        Rule(
            DownloadFailure.PROCESSING,
            listOf("postprocessing", "ffmpeg", "ffprobe", "conversion failed", "invalid data found when processing input", "unable to merge")
        ),
        Rule(
            DownloadFailure.ENGINE,
            listOf(
                "traceback (most recent call last)", "modulenotfounderror", "no module named", "importerror", "zipimport",
                "not a zip file", "bad zip", "syntaxerror", "unsatisfiedlinkerror", "not initialized", "not initialised",
                "failed to initialize", "could not initialize", "exec format error"
            )
        )
    )

    /**
     * [raw] is the exception text yt-dlp's wrapper gave. [knownTitle] is the title of the item, which is taken out of the log text
     * if it appears there (an error line should not carry one, but the log must never hold a video title).
     */
    fun classify(raw: String?, knownTitle: String? = null): FailureReport {
        val original = raw.orEmpty()
        val all = normalise(original)
        val jsWarning = JS_MARKERS.any(all::contains)
        val errorLine = lastErrorLine(original)
        val tail = errorLine ?: lastNonBlankLine(original)
        val focus = if (errorLine != null) normalise(errorLine) else all
        return FailureReport(decide(all, focus, jsWarning), detail(tail, knownTitle), jsWarning)
    }

    /** One line for the event log: the category (or "unclassified"), whether the JavaScript warning was present, and the redacted error line. */
    fun logLine(id: String, report: FailureReport): String {
        val note = if (report.kind == DownloadFailure.UNCLASSIFIED) " (unclassified: no category fits this error)" else ""
        val js = if (report.jsRuntimeWarning) "yes" else "no"
        return "id=$id: failed: kind=${report.kind.key}$note, js-runtime-warning=$js, error line: ${report.detail}"
    }

    private fun decide(all: String, focus: String, jsWarning: Boolean): DownloadFailure {
        if (all.isBlank()) return DownloadFailure.UNCLASSIFIED
        if (CertificateErrors.isCertificateError(all)) return DownloadFailure.CERTIFICATE
        val rule = RULES.firstOrNull { it.matches(focus) } ?: return DownloadFailure.UNCLASSIFIED
        if (rule.kind != DownloadFailure.NO_FORMAT) return rule.kind
        // "format not available" is what yt-dlp says when YouTube hid the files; the warnings printed before it name the cause
        return when {
            jsWarning -> DownloadFailure.NO_JS_RUNTIME
            all.contains("po token") || all.contains("po_token") || all.contains("http error 403") -> DownloadFailure.BLOCKED
            else -> DownloadFailure.NO_FORMAT
        }
    }

    private fun normalise(text: String): String =
        text.lowercase(Locale.ROOT).replace('\u2019', '\'').replace('\u2018', '\'')

    private fun lastErrorLine(text: String): String? {
        val at = text.lastIndexOf("ERROR:")
        if (at < 0) return null
        return text.substring(at).lineSequence().first()
    }

    private fun lastNonBlankLine(text: String): String = text.lineSequence().map(String::trim).lastOrNull { it.isNotEmpty() }.orEmpty()

    private fun detail(tail: String, knownTitle: String?): String {
        var text = tail.trim()
        // a page title ends with " - YouTube"; that part is the site's name, not the video's, and "[youtube]" must stay readable
        val title = knownTitle.orEmpty().replace(SITE_SUFFIX, "").trim()
        if (title.length >= MIN_TITLE_CHARS && !title.equals("youtube", ignoreCase = true)) {
            text = text.replace(title, "<title>", ignoreCase = true)
        }
        text = Redactor.redact(text).replace(Regex("\\s+"), " ").trim()
        return if (text.length > DETAIL_MAX_CHARS) text.substring(0, DETAIL_MAX_CHARS) + "..." else text
    }
}
