package com.example.cleantube.diag

/**
 * The logic of the probes that need no Android classes: names for Android's numeric codes, the exit record, the freeze
 * state machine, the StrictMode de-duplication, the system-log tail and the rate limiter. The Android calls that feed
 * them are in the files that import android.*, and each of those is a thin wrapper around one of these.
 */
object SystemNames {
    /** `ApplicationExitInfo.getReason()`, Android 11 and later. */
    fun exitReason(reason: Int): String = when (reason) {
        0 -> "UNKNOWN"
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        else -> "REASON_$reason"
    }

    fun exitExplanation(reason: Int): String = when (reason) {
        1 -> "the app ended itself"
        2 -> "killed by a signal (the system or a native crash; see the description)"
        3 -> "Android ended it because the phone was low on memory"
        4 -> "an uncaught Java or Kotlin exception (the stack trace is under Crashes)"
        5 -> "a native crash"
        6 -> "Android declared it not responding (a freeze)"
        7 -> "it failed while starting"
        8 -> "a permission was changed in Settings"
        9 -> "Android stopped it for using too many resources"
        10 -> "swiped away from recents, Force stop, or Stop in Active apps"
        11 -> "the Android user or profile was stopped"
        12 -> "a process it depends on died"
        13 -> "another reason; see the description"
        14 -> "frozen by the system's app freezer"
        15, 16 -> "the app was updated or its state changed"
        else -> "no explanation known"
    }

    /** `RunningAppProcessInfo.IMPORTANCE_*` values. */
    fun importance(value: Int): String = when (value) {
        100 -> "FOREGROUND"
        125 -> "FOREGROUND_SERVICE"
        150 -> "TOP_SLEEPING"
        200 -> "VISIBLE"
        230 -> "PERCEPTIBLE"
        270 -> "CANT_SAVE_STATE"
        300 -> "SERVICE"
        400 -> "CACHED"
        1000 -> "GONE"
        else -> "IMPORTANCE_$value"
    }

    /** `UsageStatsManager.getAppStandbyBucket()`, Android 9 and later. */
    fun standbyBucket(value: Int): String = when (value) {
        5 -> "EXEMPTED"
        10 -> "ACTIVE"
        20 -> "WORKING_SET"
        30 -> "FREQUENT"
        40 -> "RARE"
        45 -> "RESTRICTED"
        50 -> "NEVER"
        else -> "BUCKET_$value"
    }

    /** `ConnectivityManager.getRestrictBackgroundStatus()`, Data Saver. */
    fun dataSaver(value: Int): String = when (value) {
        1 -> "off"
        2 -> "on, but this app is allowed"
        3 -> "on, and this app is restricted"
        else -> "unknown ($value)"
    }

    /** `ComponentCallbacks2.onTrimMemory(level)`. */
    fun trimLevel(level: Int): String = when (level) {
        5 -> "RUNNING_MODERATE"
        10 -> "RUNNING_LOW"
        15 -> "RUNNING_CRITICAL"
        20 -> "UI_HIDDEN"
        40 -> "BACKGROUND"
        60 -> "MODERATE"
        80 -> "COMPLETE"
        else -> "LEVEL_$level"
    }

    /** `NotificationManager.IMPORTANCE_*`. */
    fun notificationImportance(value: Int): String = when (value) {
        0 -> "NONE (blocked)"
        1 -> "MIN"
        2 -> "LOW"
        3 -> "DEFAULT"
        4 -> "HIGH"
        5 -> "MAX"
        else -> "IMPORTANCE_$value"
    }
}

/** One entry of `ApplicationExitInfo`, copied into plain fields so it can be formatted and tested here. */
class ExitRecord(
    val timestampMs: Long,
    val pid: Int,
    val processName: String?,
    val reason: Int,
    val status: Int,
    val importance: Int,
    val description: String?,
    val pssKb: Long,
    val rssKb: Long,
    val trace: String?
)

object ExitReasons {
    /** True for the reasons that mean the app did not end by itself or by the user: worth a warning line. */
    fun isAbnormal(reason: Int): Boolean = reason in setOf(2, 3, 4, 5, 6, 7, 9, 12)

    fun format(record: ExitRecord, formatTime: (Long) -> String): String {
        val out = StringBuilder()
        out.append(formatTime(record.timestampMs))
            .append("  ")
            .append(SystemNames.exitReason(record.reason)).append('(').append(record.reason).append(')')
            .append("  pid ").append(record.pid)
        record.processName?.let { out.append("  ").append(it) }
        out.append("\n    ").append(SystemNames.exitExplanation(record.reason))
        out.append("\n    importance ").append(SystemNames.importance(record.importance))
            .append(", status ").append(record.status)
        if (record.pssKb > 0 || record.rssKb > 0) {
            out.append(", memory pss ").append(Sizes.human(record.pssKb * 1024))
                .append(" rss ").append(Sizes.human(record.rssKb * 1024))
        }
        if (!record.description.isNullOrBlank()) out.append("\n    description: ").append(record.description)
        if (!record.trace.isNullOrBlank()) {
            out.append("\n    trace:")
            for (line in record.trace.lines().take(60)) out.append("\n      ").append(line.take(200))
        }
        return out.toString()
    }
}

/**
 * Decides when the main thread counts as frozen. The watchdog thread calls [tick] every half second: the first call posts a
 * ping to the main thread, later calls say when it has been unanswered for the threshold, twice and four times as long
 * (a stack sample each time). When the main thread answers, [pong] gives the total time it was blocked, if it was.
 */
class StallTracker(private val thresholdMs: Long = 2000, private val maxSamples: Int = 3) {
    sealed class Action {
        object None : Action()
        object PostPing : Action()
        class Sample(val blockedMs: Long, val number: Int) : Action()
    }

    private var pingSentAt = -1L
    private var samples = 0

    @Synchronized
    fun tick(now: Long): Action {
        if (pingSentAt < 0) {
            pingSentAt = now
            samples = 0
            return Action.PostPing
        }
        val blocked = now - pingSentAt
        if (samples < maxSamples && blocked >= (thresholdMs shl samples)) {
            samples++
            return Action.Sample(blocked, samples)
        }
        return Action.None
    }

    /** The total blocked time when the answered ping had been reported as a stall; null otherwise. */
    @Synchronized
    fun pong(now: Long): Long? {
        if (pingSentAt < 0) return null
        val blocked = now - pingSentAt
        val reported = samples > 0
        pingSentAt = -1
        samples = 0
        return if (reported) blocked else null
    }

    @Synchronized
    fun reset() {
        pingSentAt = -1
        samples = 0
    }
}

/**
 * Counts StrictMode violations by kind and place. Only violations with a frame in the app count: the rest come from
 * the system or the WebView itself and cannot be fixed here.
 */
class ViolationAggregator(private val appPrefix: String = "com.example.cleantube", private val maxKinds: Int = 60) {
    class Kind(val type: String, val where: String, var count: Int, val frames: String)

    private val kinds = LinkedHashMap<String, Kind>()

    @Volatile
    var ignored = 0
        private set

    /** The new kind the first time a type and place are seen; null for repeats and for violations with no app frame. */
    @Synchronized
    fun record(type: String, frames: List<String>): Kind? {
        val appFrame = frames.firstOrNull { it.startsWith(appPrefix) }
        if (appFrame == null) {
            ignored++
            return null
        }
        val key = "$type@$appFrame"
        val existing = kinds[key]
        if (existing != null) {
            existing.count++
            return null
        }
        if (kinds.size >= maxKinds) {
            ignored++
            return null
        }
        val kind = Kind(type, appFrame, 1, frames.take(14).joinToString("\n") { "    at $it" })
        kinds[key] = kind
        return kind
    }

    @Synchronized
    fun summary(): String {
        if (kinds.isEmpty()) return "(none recorded; $ignored without an app frame)"
        val out = StringBuilder()
        for (kind in kinds.values.sortedByDescending { it.count }) {
            out.append(kind.type).append(" x").append(kind.count).append(" at ").append(kind.where).append('\n')
        }
        out.append("($ignored more without an app frame, ignored)")
        return out.toString()
    }

    @Synchronized
    fun kindCount(): Int = kinds.size
}

/**
 * Shapes the lines read from the system log: repeats collapsed, newest lines only, each cut and redacted, the whole under
 * a size cap. The first reports showed why the collapsing matters: a phone repeats one drawing or driver line many times a
 * second, and 200 lines of that covered three seconds and nothing else.
 */
object LogcatTail {
    private const val KEEP_FIRST = 2

    /** A kind of line has to repeat more often than this before any of it is dropped. */
    private const val COLLAPSE_ABOVE = 8

    /** Lines with these tags are never dropped: a crash trace with lines missing is worse than none. */
    private val NEVER_COLLAPSED = setOf("AndroidRuntime", "DEBUG", "libc", "System.err", "StrictMode")

    private val THREADTIME = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+([VDIWEF])\s+(.*?)\s*:\s(.*)$""")
    private val INSTANCE = Regex("@[0-9a-fA-F]+")
    private val HEX = Regex("0x[0-9a-fA-F]+")
    private val DIGITS = Regex("[0-9]+")

    private class Parsed(val level: String, val tag: String, val message: String)

    private fun parse(line: String): Parsed? {
        val m = THREADTIME.find(line) ?: return null
        return Parsed(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }

    /** What makes two lines "the same line": level, tag and message, with numbers and addresses ignored. */
    internal fun key(line: String): String {
        val p = parse(line) ?: return line
        val tag = p.tag.replace(INSTANCE, "@#")
        val message = p.message.replace(HEX, "0x#").replace(DIGITS, "#").take(160)
        return "${p.level}|$tag|$message"
    }

    private fun label(line: String): String {
        val p = parse(line) ?: return line.take(40)
        return "${p.level} ${p.tag}"
    }

    /**
     * The same system log line can come twice, once from each log buffer it was written to (a crash goes to the main and the
     * crash buffer). Identical neighbouring lines that carry a time stamp are kept once.
     */
    private fun dropRepeatedCopies(lines: List<String>): List<String> {
        val out = ArrayList<String>(lines.size)
        for (line in lines) {
            if (out.isNotEmpty() && out.last() == line && parse(line) != null) continue
            out.add(line)
        }
        return out
    }

    /**
     * Keeps the first [KEEP_FIRST] lines of each kind and the last one, drops the ones between, and puts a marker line before
     * the last one that says how many were left out. Only a kind that repeats more than [COLLAPSE_ABOVE] times is touched,
     * and lines of the [NEVER_COLLAPSED] tags (crash traces) are not touched at all.
     */
    fun collapse(lines: List<String>): List<String> {
        val unique = dropRepeatedCopies(lines)
        if (unique.size <= KEEP_FIRST + 1) return unique
        val parsed = unique.map { parse(it) }
        val keys = unique.map { key(it) }
        val exempt = parsed.map { it != null && it.tag in NEVER_COLLAPSED }
        val total = HashMap<String, Int>()
        for (i in unique.indices) if (!exempt[i]) total[keys[i]] = (total[keys[i]] ?: 0) + 1
        val seen = HashMap<String, Int>()
        val out = ArrayList<String>(unique.size)
        for (i in unique.indices) {
            if (exempt[i]) {
                out.add(unique[i])
                continue
            }
            val k = keys[i]
            val n = (seen[k] ?: 0) + 1
            seen[k] = n
            val all = total.getValue(k)
            if (all <= COLLAPSE_ABOVE || n <= KEEP_FIRST) {
                out.add(unique[i])
            } else if (n == all) {
                out.add("    [${all - KEEP_FIRST - 1} similar lines left out: ${label(unique[i])}]")
                out.add(unique[i])
            }
        }
        return out
    }

    fun process(lines: List<String>, maxLines: Int, maxChars: Int, redact: (String) -> String): String {
        val kept = collapse(lines).takeLast(maxLines).map { redact(it.take(400)) }
        val text = kept.joinToString("\n")
        if (text.length <= maxChars) return text
        val cut = text.indexOf('\n', text.length - maxChars)
        return if (cut < 0) text.takeLast(maxChars) else text.substring(cut + 1)
    }

    fun containsMarker(lines: List<String>, marker: String): Boolean = lines.any { it.contains(marker) }
}

/**
 * Reads what yt-dlp prints about itself when it is started with -v: its version and which JavaScript engine it found.
 * YouTube downloads need that engine, and the first reports showed them failing without one. Pure text work; the code that
 * starts yt-dlp is EngineProbe.
 */
object EngineInfo {
    class Summary(
        val version: String?,
        val python: String?,
        val jsRuntimes: String?,
        val ffmpeg: String?,
        /** True when yt-dlp printed its "Optional libraries" line at all. */
        val librariesReported: Boolean,
        /** The solver-script package (for example yt_dlp_ejs-0.3.1) when yt-dlp lists it, otherwise null. */
        val solverScripts: String?
    )

    private const val DEBUG = "[debug] "
    private val SOLVER = Regex("yt[_-]dlp[_-]ejs[^,\\s]*", RegexOption.IGNORE_CASE)

    fun parse(output: String): Summary {
        var version: String? = null
        var python: String? = null
        var js: String? = null
        var ffmpeg: String? = null
        var librariesReported = false
        var solver: String? = null
        for (raw in output.lineSequence()) {
            val line = raw.trim()
            if (!line.startsWith(DEBUG)) continue
            val text = line.substring(DEBUG.length)
            when {
                text.startsWith("yt-dlp version ") && version == null -> version = text.removePrefix("yt-dlp version ").take(120)
                text.startsWith("Python ") && python == null -> python = text.removePrefix("Python ").take(60)
                text.startsWith("JS runtimes: ") && js == null -> js = text.removePrefix("JS runtimes: ").take(120)
                text.startsWith("exe versions: ") && ffmpeg == null -> ffmpeg = text.removePrefix("exe versions: ").take(160)
                text.startsWith("Optional libraries: ") && !librariesReported -> {
                    librariesReported = true
                    solver = SOLVER.find(text)?.value?.take(60)
                }
            }
        }
        return Summary(version, python, js, ffmpeg, librariesReported, solver)
    }

    /** Turns the start-up lines into one check line. No JavaScript engine is a FAIL: YouTube downloads cannot work without it. */
    fun evaluate(output: String, tookMs: Long): CheckResult {
        val s = parse(output)
        val took = "took " + String.format(java.util.Locale.ROOT, "%.1f", tookMs / 1000.0) + " s"
        val version = s.version
        if (version == null) {
            val first = output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(200)
            return CheckResult(
                CheckStatus.WARN,
                "yt-dlp ran but printed no version line ($took); first line: ${first.ifEmpty { "(nothing)" }}"
            )
        }
        val js = s.jsRuntimes
        val parts = ArrayList<String>()
        parts.add("yt-dlp $version")
        s.python?.let { parts.add("Python $it") }
        parts.add("JavaScript engine: ${js ?: "not reported"}")
        // the solver scripts are what the JavaScript engine runs; when yt-dlp does not carry them, the downloads ask it to fetch them
        if (s.librariesReported) parts.add("solver scripts: ${s.solverScripts ?: "not bundled (downloads ask yt-dlp to fetch them)"}")
        s.ffmpeg?.let { parts.add("exe versions: $it") }
        parts.add(took)
        val status = when {
            js == null -> CheckStatus.WARN
            js.trim().equals("none", ignoreCase = true) -> CheckStatus.FAIL
            else -> CheckStatus.OK
        }
        val text = parts.joinToString("; ")
        return CheckResult(status, if (status == CheckStatus.FAIL) "$text. Without one, YouTube downloads fail" else text)
    }
}

/** Lets the first few occurrences of each key through, then every Nth one: noisy pages cannot flood the log. */
class Throttle(private val firstN: Int = 3, private val thenEvery: Int = 50, private val maxKeys: Int = 300) {
    private val counts = HashMap<String, Int>()

    @Synchronized
    fun shouldLog(key: String): Boolean {
        if (counts.size >= maxKeys && !counts.containsKey(key)) counts.clear()
        val n = (counts[key] ?: 0) + 1
        counts[key] = n
        return n <= firstN || n % thenEvery == 0
    }

    @Synchronized
    fun count(key: String): Int = counts[key] ?: 0
}

/** Turns what the page and the WebView report into short event-log lines. No Android classes: the hooks in MainActivity call this. */
object WebDiag {
    private val throttle = Throttle(firstN = 3, thenEvery = 50)

    fun page(event: String, url: String?) {
        Diag.i("web", "page $event ${url.orEmpty()}")
    }

    fun console(level: String, message: String?, sourceId: String?, line: Int) {
        Counters.inc("web.console.$level")
        val text = message.orEmpty()
        val interesting = level == "ERROR" || level == "WARNING" || text.contains("CleanTube", ignoreCase = true)
        if (!interesting) return
        if (!throttle.shouldLog("$level|${text.take(80)}")) return
        val where = source(sourceId, line)
        Diag.log(
            if (level == "ERROR") Level.WARN else Level.INFO,
            "web",
            "console $level: ${text.take(400)}${if (where.isEmpty()) "" else " ($where)"}"
        )
    }

    fun httpError(status: Int, method: String?, url: String?, mainFrame: Boolean) {
        Counters.inc("web.http.$status")
        val host = hostOf(url)
        if (!mainFrame && !throttle.shouldLog("http $status $host")) return
        Diag.w("web", "http $status ${method.orEmpty()} ${url.orEmpty()} mainFrame=$mainFrame")
    }

    fun loadError(code: Int, description: String?, url: String?, mainFrame: Boolean) {
        Counters.inc("web.loadError")
        Diag.w("web", "load error $code ${description.orEmpty()} mainFrame=$mainFrame url=${url.orEmpty()}")
    }

    /** The WebView's own process ended. [didCrash] tells a crash from Android ending it; [priorityAtExit] is the WebView's renderer priority number. */
    fun processGone(didCrash: Boolean, priorityAtExit: Int, appOnScreen: Boolean) {
        Counters.inc(if (didCrash) "web.processGone.crashed" else "web.processGone.endedByAndroid")
        val how = if (didCrash) "it crashed" else "it did not crash, Android ended it (usually for memory)"
        val onScreen = if (appOnScreen) "yes" else "no"
        Diag.w("web", "web page process lost: $how; priority at exit: ${rendererPriorityName(priorityAtExit)}; app on screen: $onScreen")
    }

    /** Names for the WebView renderer priorities 0, 1 and 2. */
    fun rendererPriorityName(priority: Int): String = when (priority) {
        0 -> "waived (lowest)"
        1 -> "bound"
        2 -> "important (same as the app)"
        else -> "unknown ($priority)"
    }

    /** `sourceId:line` for a console message, with the script's URL cut to host and path by the redactor later. */
    fun source(sourceId: String?, line: Int): String {
        if (sourceId.isNullOrBlank()) return ""
        return if (line > 0) "$sourceId:$line" else sourceId
    }

    fun hostOf(url: String?): String {
        if (url == null) return ""
        val start = url.indexOf("://")
        if (start < 0) return ""
        val rest = url.substring(start + 3)
        val end = rest.indexOfAny(charArrayOf('/', '?', '#'))
        return (if (end >= 0) rest.substring(0, end) else rest).substringAfterLast('@').substringBefore(':').lowercase()
    }
}

/**
 * Allows at most [max] events inside any window of [windowMs]. The page can call the app's bridge as often as it likes, so
 * what it reports about its video is counted here before it reaches the log. Safe to call from any thread.
 */
class EventBudget(private val max: Int, private val windowMs: Long) {
    private val times = ArrayDeque<Long>()

    @Synchronized
    fun tryTake(nowMs: Long): Boolean {
        while (times.isNotEmpty() && nowMs - times.first() > windowMs) times.removeFirst()
        if (times.size >= max) return false
        times.addLast(nowMs)
        return true
    }
}

/**
 * Turns what the page's video reports about itself, and what Android says about sound, into short event-log lines. Leaving
 * the app is when the sound has been cutting out, so these lines are what the next report is read for. The page is not
 * trusted with the log: only known kinds get through and the detail is cut and cleaned. No Android classes.
 */
object PlaybackDiag {
    private val KINDS = setOf("play", "pause", "ended", "volumechange", "error", "stalled", "guard-resume", "guard-volume")
    private val UNSAFE = Regex("[^A-Za-z0-9 =.,:_/-]")

    /** The log line for a video event the page sent, or null when the kind is not one of the known ones. */
    fun mediaEventLine(kind: String?, detail: String?): String? {
        val name = kind?.trim()?.lowercase() ?: return null
        if (name !in KINDS) return null
        return "page video $name: ${cleanDetail(detail)}"
    }

    /** The text of one reading, cut to 120 characters, with everything but letters, digits and a few signs replaced by ?. */
    fun cleanDetail(detail: String?): String {
        val text = (detail ?: "").trim().trim('"').take(120)
        return UNSAFE.replace(text, "?")
    }

    /** What Android says about sound right now; [activeSessions] is below zero when the phone cannot say. */
    fun audioLine(musicActive: Boolean, volume: Int, maxVolume: Int, muted: Boolean, activeSessions: Int): String {
        val sessions = if (activeSessions < 0) "unknown" else activeSessions.toString()
        return "music playing on the phone: ${yesNo(musicActive)}; media volume $volume of $maxVolume; " +
            "media muted: ${yesNo(muted)}; active playback sessions: $sessions"
    }

    private fun yesNo(value: Boolean): String = if (value) "yes" else "no"
}
