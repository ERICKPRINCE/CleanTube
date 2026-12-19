package com.example.cleantube.diag

/**
 * Takes personal data out of text before it is logged, shown or exported.
 *
 * Removed: cookie and authorization headers, secrets written as name=value (tokens, passwords, signatures, session
 * ids), long opaque tokens, JWTs, user-info and signed parameters in URLs, e-mail addresses and IPv4, IPv6 and MAC
 * addresses. Kept: the video id of a YouTube link (v=...) and the host and shape of the path, because those are what
 * is needed to reproduce a problem. Running it twice gives the same result.
 *
 * Plain Kotlin with no Android classes, so it is covered by ordinary unit tests.
 */
object Redactor {
    /** URL parameters that survive: the video id and the start time. Everything else is counted and dropped. */
    private val KEPT_PARAMS = setOf("v", "t")
    private const val MAX_PATH_CHARS = 100
    private const val MAX_INPUT_CHARS = 200_000

    private val SAFE_VALUE = Regex("[A-Za-z0-9_-]{1,16}")
    private val URL = Regex("""https?://[^\s"'<>\\]+""", RegexOption.IGNORE_CASE)
    private val HEADER = Regex(
        """\b(set-cookie|cookie|authorization|proxy-authorization)(\s*[:=]\s*)[^\r\n"']*""",
        RegexOption.IGNORE_CASE
    )
    private val SECRET_PAIR = Regex(
        """\b(access_token|refresh_token|id_token|auth_token|session_token|oauth_token|identity_token|""" +
            """token|password|passwd|pwd|secret|client_secret|api_key|apikey|key|signature|sig|lsig|""" +
            """sapisid|sapisidhash|sid|ssid|hsid|apisid|visitor_data|po_token|sessionid)""" +
            """(["']?\s*[:=]\s*)(["']?)([^\s&;,"'<>)\]]{2,})""",
        RegexOption.IGNORE_CASE
    )
    private val JWT = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*""")
    // Bounded quantifiers keep this linear on long runs of letters; an address has at most 64 characters before the @.
    private val EMAIL = Regex(
        """[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]{1,63}(?:\.[A-Za-z0-9-]{1,63}){0,8}\.[A-Za-z]{2,24}"""
    )
    private val MAC = Regex("""\b[0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){5}\b""")
    private val IPV4 = Regex(
        """(?<![\w./-])(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?![\w-]|\.\d)"""
    )
    private val IPV6 = Regex(
        """(?<![\w:.])(?:(?:[0-9A-Fa-f]{1,4}:){7}[0-9A-Fa-f]{1,4}|""" +
            """(?:[0-9A-Fa-f]{1,4}:){1,7}:(?:[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})?|""" +
            """::[0-9A-Fa-f]{1,4}(?::[0-9A-Fa-f]{1,4}){0,6})(?![\w:])"""
    )
    private val LONG_RUN = Regex("[A-Za-z0-9_-]{32,}")
    private val IPV4_LITERAL = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var text = if (input.length > MAX_INPUT_CHARS) input.substring(0, MAX_INPUT_CHARS) else input
        text = URL.replace(text) { redactUrl(it.value) }
        text = HEADER.replace(text) { it.groupValues[1] + it.groupValues[2] + "<redacted>" }
        text = SECRET_PAIR.replace(text) {
            it.groupValues[1] + it.groupValues[2] + it.groupValues[3] + "<redacted>"
        }
        text = JWT.replace(text, "<jwt>")
        text = EMAIL.replace(text, "<email>")
        text = MAC.replace(text, "<mac>")
        text = IPV4.replace(text, "<ip>")
        text = IPV6.replace(text, "<ip>")
        text = LONG_RUN.replace(text) { if (looksLikeToken(it.value)) "<token>" else it.value }
        return text
    }

    /** One URL: scheme and host stay, user-info and fragment go, the path loses opaque segments, the query keeps v and t. */
    internal fun redactUrl(raw: String): String {
        var url = raw
        var trailing = ""
        while (url.isNotEmpty() && url.last() in ".,;:!?)]}") {
            trailing = url.last() + trailing
            url = url.dropLast(1)
        }
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return raw
        val scheme = url.substring(0, schemeEnd).lowercase()
        var rest = url.substring(schemeEnd + 3)
        val hash = rest.indexOf('#')
        if (hash >= 0) rest = rest.substring(0, hash)
        var query = ""
        val questionMark = rest.indexOf('?')
        if (questionMark >= 0) {
            query = rest.substring(questionMark + 1)
            rest = rest.substring(0, questionMark)
        }
        val slash = rest.indexOf('/')
        var authority = if (slash >= 0) rest.substring(0, slash) else rest
        val path = if (slash >= 0) rest.substring(slash) else ""
        val at = authority.lastIndexOf('@')
        if (at >= 0) authority = authority.substring(at + 1)
        authority = if (isIpLiteral(authority)) "<ip>" else authority.lowercase()
        val kept = ArrayList<String>()
        var removed = 0
        for (param in query.split('&')) {
            if (param.isEmpty()) continue
            val equals = param.indexOf('=')
            val name = (if (equals >= 0) param.substring(0, equals) else param).lowercase()
            val value = if (equals >= 0) param.substring(equals + 1) else ""
            if (name in KEPT_PARAMS && SAFE_VALUE.matches(value)) kept.add("$name=$value") else removed++
        }
        val queryText = if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
        val marker = if (removed > 0) " (+$removed params removed)" else ""
        return "$scheme://$authority${redactPath(path)}$queryText$marker$trailing"
    }

    private fun redactPath(path: String): String {
        if (path.isEmpty()) return ""
        val cleaned = path.split('/').joinToString("/") { segment ->
            if (segment.length >= 25 && looksLikeToken(segment)) "<id>" else segment
        }
        return if (cleaned.length > MAX_PATH_CHARS) cleaned.substring(0, MAX_PATH_CHARS) + "…" else cleaned
    }

    private fun isIpLiteral(authority: String): Boolean {
        if (authority.startsWith("[")) return true
        val host = authority.substringBefore(':')
        return IPV4_LITERAL.matches(host)
    }

    private fun looksLikeToken(text: String): Boolean =
        text.any { it.isDigit() } && text.any { it.isLetter() }
}
