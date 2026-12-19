package com.example.cleantube

import java.util.Locale

// What may be handed to yt-dlp, and how. Plain Kotlin with no Android imports, so the rules run in JVM unit tests.

/** The answer for one address: the address to give yt-dlp, or a reason in plain words for refusing it. */
class UrlVerdict private constructor(
    /** Rebuilt from the video id, never copied from the original text; null when the address was refused. */
    val url: String?,
    val videoId: String?,
    /** For a refusal, what the person is shown; for an accepted address, a short line for the log. */
    val reason: String
) {
    val accepted: Boolean get() = url != null

    companion object {
        fun accept(id: String, host: String) = UrlVerdict("https://www.youtube.com/watch?v=$id", id, "video $id on $host")
        fun reject(reason: String) = UrlVerdict(null, null, reason)
    }
}

/**
 * Only a single YouTube video is downloaded, from an https address on a YouTube host. The address is not cleaned, it is taken
 * apart: the host and the video id are checked, and the address yt-dlp gets is built again from the id. So nothing else in
 * the original text (a second option, a redirect, a query that smuggles something in) can reach yt-dlp, and the result can
 * never begin with a dash, which yt-dlp would read as an option.
 */
object DownloadUrl {
    private val SHAPE = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)([^?#]*)(?:\\?([^#]*))?(?:#.*)?$")
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val ID_IN_PATH = setOf("shorts", "embed", "live", "v")
    private const val MAX_HOST_SHOWN = 60

    fun check(raw: String?): UrlVerdict {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return UrlVerdict.reject("No video page is open")
        if (text.startsWith("-")) return UrlVerdict.reject("That is not a web address (it starts with a dash)")
        if (text.any { it.isWhitespace() || it.isISOControl() }) {
            return UrlVerdict.reject("That address contains a space or a line break")
        }
        val shape = SHAPE.matchEntire(text) ?: return UrlVerdict.reject("That is not a web address")
        val (scheme, authority, path, query) = shape.destructured
        if (!scheme.equals("https", ignoreCase = true)) return UrlVerdict.reject("Only https addresses can be downloaded")
        if (authority.contains('@')) return UrlVerdict.reject("That address contains a user name, which a YouTube address never does")
        val host = authority.substringBefore(':').lowercase(Locale.ROOT)
        val youtu = host == "youtu.be"
        val youtube = host == "youtube.com" || host.endsWith(".youtube.com")
        if (!youtu && !youtube) return UrlVerdict.reject("Only YouTube videos can be downloaded (this address is on ${shown(host)})")
        val port = authority.substringAfter(':', "")
        if (port.isNotEmpty() && port != "443") return UrlVerdict.reject("That address uses an unusual port")
        val segments = path.split('/').filter { it.isNotEmpty() }
        val id = when {
            youtu -> segments.firstOrNull()
            segments.firstOrNull() == "watch" -> queryValue(query, "v")
            segments.firstOrNull() in ID_IN_PATH -> segments.getOrNull(1)
            else -> null
        } ?: return UrlVerdict.reject("This page is not a single video. Open a video first")
        if (!VIDEO_ID.matches(id)) return UrlVerdict.reject("That video address has no usable video id")
        return UrlVerdict.accept(id, host)
    }

    private fun queryValue(query: String, name: String): String? =
        query.split('&').firstOrNull { it.startsWith("$name=") }?.substring(name.length + 1)

    /** A host name goes into a message the person reads, so only plain host characters are kept, and not too many. */
    private fun shown(host: String): String {
        val clean = host.filter { it.isLetterOrDigit() || it == '.' || it == '-' }.take(MAX_HOST_SHOWN)
        return clean.ifEmpty { "another site" }
    }
}

/** One yt-dlp option. A flag has no value. */
class YtDlpOption(val name: String, val value: String? = null)

/**
 * Every option a download passes to yt-dlp, in one place. The address itself is not here: the library puts it after the options.
 * Quality is chosen by the sort order (`-S res:N`, where `res` is the smaller side of the picture), because a height limit in
 * the format filter misreads a vertical video: a Short that is 1080 wide and 1920 high has a height of 1920, so a limit of
 * 720 would reject its 720p version and give a 360p one.
 */
object DownloadOptions {
    /** Only these three values can be anything but fixed text, and none of them is worth printing in a log. */
    private val PLACEHOLDERS = mapOf(
        "-o" to "<output template>",
        "--cookies" to "<cookie file>",
        "--user-agent" to "<web view's user agent>"
    )

    fun build(outputTemplate: String, preset: QualityPreset, cookieFile: String?, userAgent: String?): List<YtDlpOption> {
        val options = ArrayList<YtDlpOption>()
        options += YtDlpOption("--no-playlist")
        // YouTube's n challenge needs a JavaScript engine (the library supplies one) and the solver scripts it runs; a yt-dlp
        // that does not carry the scripts fetches them from GitHub, one that does ignores this
        options += YtDlpOption("--remote-components", "ejs:github")
        options += YtDlpOption("-o", outputTemplate)
        options += YtDlpOption("-f", preset.formatSelector)
        options += YtDlpOption("-S", preset.sortOrder)
        if (preset.isAudioOnly) {
            options += YtDlpOption("-x")
            options += YtDlpOption("--audio-format", "m4a")
        } else {
            options += YtDlpOption("--merge-output-format", "mp4")
        }
        if (!cookieFile.isNullOrBlank()) options += YtDlpOption("--cookies", cookieFile)
        if (!userAgent.isNullOrBlank()) options += YtDlpOption("--user-agent", userAgent)
        return options
    }

    /** The options as one line for the log; paths, cookies and the user agent are named, not printed. */
    fun describe(options: List<YtDlpOption>): String = options.joinToString(" ") { option ->
        val value = option.value ?: return@joinToString option.name
        "${option.name} ${PLACEHOLDERS[option.name] ?: value}"
    }
}
