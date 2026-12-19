package com.example.cleantube.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbesTest {
    // ---- names -------------------------------------------------------------------------------------------------

    @Test
    fun everyExitReasonOfAndroid11To14HasItsName() {
        val names = (0..16).map { SystemNames.exitReason(it) }
        assertEquals(
            listOf(
                "UNKNOWN", "EXIT_SELF", "SIGNALED", "LOW_MEMORY", "CRASH", "CRASH_NATIVE", "ANR",
                "INITIALIZATION_FAILURE", "PERMISSION_CHANGE", "EXCESSIVE_RESOURCE_USAGE", "USER_REQUESTED",
                "USER_STOPPED", "DEPENDENCY_DIED", "OTHER", "FREEZER", "PACKAGE_STATE_CHANGE", "PACKAGE_UPDATED"
            ),
            names
        )
        assertEquals("REASON_99", SystemNames.exitReason(99))
        assertEquals(names.size, names.toSet().size)
        assertTrue((0..16).all { SystemNames.exitExplanation(it).isNotBlank() })
        assertEquals("no explanation known", SystemNames.exitExplanation(99))
    }

    @Test
    fun otherCodesHaveNames() {
        assertEquals("FOREGROUND_SERVICE", SystemNames.importance(125))
        assertEquals("CACHED", SystemNames.importance(400))
        assertEquals("IMPORTANCE_7", SystemNames.importance(7))
        assertEquals("RESTRICTED", SystemNames.standbyBucket(45))
        assertEquals("WORKING_SET", SystemNames.standbyBucket(20))
        assertEquals("BUCKET_1", SystemNames.standbyBucket(1))
        assertEquals("off", SystemNames.dataSaver(1))
        assertEquals("on, and this app is restricted", SystemNames.dataSaver(3))
        assertEquals("UI_HIDDEN", SystemNames.trimLevel(20))
        assertEquals("COMPLETE", SystemNames.trimLevel(80))
        assertEquals("LEVEL_7", SystemNames.trimLevel(7))
        assertEquals("NONE (blocked)", SystemNames.notificationImportance(0))
        assertEquals("LOW", SystemNames.notificationImportance(2))
    }

    @Test
    fun abnormalExitsAreTheOnesTheAppDidNotChoose() {
        assertTrue(listOf(2, 3, 4, 5, 6, 7, 9, 12).all { ExitReasons.isAbnormal(it) })
        assertFalse(listOf(0, 1, 8, 10, 11, 13, 14, 15, 16).any { ExitReasons.isAbnormal(it) })
    }

    @Test
    fun anExitRecordReadsAsOneBlock() {
        val record = ExitRecord(
            timestampMs = 1000, pid = 4321, processName = "com.example.cleantube.debug", reason = 10, status = 0,
            importance = 125, description = "user request after killing", pssKb = 2048, rssKb = 4096, trace = null
        )
        assertEquals(
            "T1000  USER_REQUESTED(10)  pid 4321  com.example.cleantube.debug\n" +
                "    swiped away from recents, Force stop, or Stop in Active apps\n" +
                "    importance FOREGROUND_SERVICE, status 0, memory pss 2.0 MB rss 4.0 MB\n" +
                "    description: user request after killing",
            ExitReasons.format(record) { "T$it" }
        )
    }

    @Test
    fun aTraceIsIndentedAndCappedAndMissingFieldsAreSkipped() {
        val trace = (1..100).joinToString("\n") { "frame $it" }
        val text = ExitReasons.format(
            ExitRecord(5, 1, null, 6, 0, 100, "  ", 0, 0, trace)
        ) { "T$it" }
        assertTrue(text, text.startsWith("T5  ANR(6)  pid 1\n    Android declared it not responding (a freeze)\n"))
        assertFalse(text, text.contains("description:"))
        assertFalse(text, text.contains("memory pss"))
        assertTrue(text, text.contains("\n    trace:\n      frame 1\n"))
        assertTrue(text, text.contains("      frame 60"))
        assertFalse(text, text.contains("frame 61"))
    }

    // ---- freeze detector ---------------------------------------------------------------------------------------

    @Test
    fun aMainThreadThatAnswersInTimeIsNeverReported() {
        val t = StallTracker(thresholdMs = 2000)
        assertTrue(t.tick(0) is StallTracker.Action.PostPing)
        assertNull(t.pong(100))
        assertTrue(t.tick(500) is StallTracker.Action.PostPing)
        assertNull(t.pong(520))
    }

    @Test
    fun aBlockedMainThreadIsSampledAtOneTwoAndFourThresholdsThenReportedWhenItRecovers() {
        val t = StallTracker(thresholdMs = 2000, maxSamples = 3)
        assertTrue(t.tick(0) is StallTracker.Action.PostPing)
        assertTrue(t.tick(1500) is StallTracker.Action.None)
        val first = t.tick(2000) as StallTracker.Action.Sample
        assertEquals(2000L, first.blockedMs)
        assertEquals(1, first.number)
        assertTrue(t.tick(2500) is StallTracker.Action.None)
        val second = t.tick(4100) as StallTracker.Action.Sample
        assertEquals(2, second.number)
        assertTrue(t.tick(6000) is StallTracker.Action.None)
        val third = t.tick(8000) as StallTracker.Action.Sample
        assertEquals(3, third.number)
        assertTrue(t.tick(20000) is StallTracker.Action.None)       // no more than three samples
        assertEquals(20500L, t.pong(20500))
        assertTrue(t.tick(21000) is StallTracker.Action.PostPing)   // and it starts over
    }

    @Test
    fun aLateAnswerBelowTheThresholdIsNotAStallAndAPongWithoutPingIsIgnored() {
        val t = StallTracker(thresholdMs = 2000)
        assertNull(t.pong(5))
        t.tick(0)
        t.tick(1900)
        assertNull(t.pong(1950))
        t.tick(3000)
        t.tick(5100)
        t.reset()
        assertNull(t.pong(6000))
    }

    // ---- StrictMode --------------------------------------------------------------------------------------------

    private val frames = listOf(
        "dalvik.system.BlockGuard.onReadFromDisk(BlockGuard.java:1)",
        "java.io.File.exists(File.java:1)",
        "com.example.cleantube.OfflineRepository.items(OfflineRepository.kt:200)",
        "com.example.cleantube.MainActivity.onCreate(MainActivity.kt:132)"
    )

    @Test
    fun aViolationIsCountedByTypeAndFirstAppFrame() {
        val agg = ViolationAggregator()
        val first = agg.record("DiskReadViolation", frames)
        assertNotNull(first)
        assertEquals("com.example.cleantube.OfflineRepository.items(OfflineRepository.kt:200)", first!!.where)
        assertTrue(first.frames.startsWith("    at dalvik.system.BlockGuard.onReadFromDisk"))
        assertNull(agg.record("DiskReadViolation", frames))
        assertNull(agg.record("DiskReadViolation", frames))
        assertNotNull(agg.record("DiskWriteViolation", frames))            // another type, same place
        assertEquals(2, agg.kindCount())
        val summary = agg.summary()
        assertTrue(summary, summary.startsWith("DiskReadViolation x3 at com.example.cleantube.OfflineRepository.items"))
        assertTrue(summary, summary.contains("DiskWriteViolation x1"))
    }

    @Test
    fun violationsWithNoAppFrameAreOnlyCounted() {
        val agg = ViolationAggregator()
        assertNull(agg.record("NonSdkApiUsedViolation", listOf("org.chromium.android_webview.AwContents.x(AwContents.java:1)")))
        assertEquals(1, agg.ignored)
        assertEquals("(none recorded; 1 without an app frame)", agg.summary())
    }

    @Test
    fun theNumberOfKindsIsCapped() {
        val agg = ViolationAggregator(maxKinds = 2)
        for (i in 1..5) agg.record("V$i", listOf("com.example.cleantube.A.f$i(A.kt:$i)"))
        assertEquals(2, agg.kindCount())
        assertEquals(3, agg.ignored)
    }

    // ---- system log tail ---------------------------------------------------------------------------------------

    private fun logLine(second: Int, level: String, tag: String, message: String) =
        "12-07 12:00:%02d.123  100  200 %s %-8s: %s".format(second, level, tag, message)

    @Test
    fun theLogTailKeepsTheNewestLinesRedactedAndCapped() {
        val words = listOf("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet")
        val lines = words.mapIndexed { i, w -> logLine(i + 1, "I", "tag", "line $w a$i@example.org") }
        val text = LogcatTail.process(lines, maxLines = 3, maxChars = 10_000, redact = Redactor::redact)
        assertEquals(3, text.lines().size)
        assertTrue(text, text.contains("line hotel <email>"))
        assertFalse(text, text.contains("line golf"))

        val capped = LogcatTail.process(lines, maxLines = 10, maxChars = 150, redact = Redactor::redact)
        assertTrue(capped.length <= 150)
        assertTrue(capped, capped.lines().first().contains("line "))      // starts on a line boundary
        assertTrue(capped.endsWith("line juliet <email>"))

        val long = LogcatTail.process(listOf("x".repeat(1000)), 5, 10_000, redact = { it })
        assertEquals(400, long.length)
        assertEquals("", LogcatTail.process(emptyList(), 5, 100) { it })
    }

    @Test
    fun aLineRepeatedManyTimesIsCollapsedAndTheRestSurvives() {
        val noisy = (1..200).map {
            logLine(it % 60, "E", "mali_winsys", "EGLint new_window_surface() [1080x2340] Unrecognised pixel format: 0x${1000 + it}")
        }
        val frames = (1..100).map {
            logLine(it % 60, "I", "View", "setRequestedFrameRate frameRate=29.$it BackgroundWebView{abc$it V.E 0,0-1080,1925}")
        }
        val interesting = listOf(
            logLine(5, "W", "CleanTube", "service: audio service created"),
            logLine(30, "E", "AndroidRuntime", "FATAL EXCEPTION: main")
        )
        // interleave so that the noise sits between the interesting lines
        val all = listOf(interesting[0]) + noisy + frames + listOf(interesting[1])
        val out = LogcatTail.collapse(all)
        assertTrue(out.contains(interesting[0]))
        assertTrue(out.contains(interesting[1]))
        assertEquals(1, out.count { it.contains("similar lines left out: E mali_winsys") })
        assertEquals(1, out.count { it.contains("similar lines left out: I View") })
        assertTrue("noise must shrink to a handful of lines, got ${out.size}", out.size <= 2 + 2 * (2 + 1 + 1))
        assertTrue(out.any { it.contains("197 similar lines left out") })
        assertTrue(out.any { it.contains("97 similar lines left out") })
        // the first two and the last of each kind stay, so the time span is visible
        assertEquals(3, out.count { it.contains("mali_winsys:") })
        assertEquals(interesting[1], out.last())
    }

    @Test
    fun aFewRepeatsAndUnparsedLinesAreLeftAlone() {
        val eight = (1..8).map { logLine(it, "I", "tag", "same message $it") }
        assertEquals(eight, LogcatTail.collapse(eight))
        // a line that is not in the log format is its own kind: a few of them stay, many are collapsed like any other repeat
        val few = List(4) { "--------- beginning of main" }
        assertEquals(few, LogcatTail.collapse(few))
        val many = List(12) { "--------- beginning of main" }
        val collapsed = LogcatTail.collapse(many)
        assertEquals(4, collapsed.size)
        assertEquals(3, collapsed.count { it.startsWith("---------") })
        assertTrue(collapsed.toString(), collapsed.any { it.contains("[9 similar lines left out") })
        assertEquals(emptyList<String>(), LogcatTail.collapse(emptyList()))
    }

    @Test
    fun crashTracesAreNeverShortenedHoweverOftenTheirFramesRepeat() {
        val frames = listOf(
            "FATAL EXCEPTION: main",
            "Process: com.example.cleantube.debug, PID: 100",
            "java.lang.RuntimeException: Unable to start service",
            "\tat com.example.Thread.handleServiceArgs(Thread.java:6566)",
            "\tat com.example.Looper.loop(Looper.java:422)",
            "Caused by: com.example.StartNotAllowedException: not allowed"
        )
        val traces = (1..12).flatMap { n -> frames.map { logLine(n, "E", "AndroidRuntime", it) } }
        assertEquals(traces, LogcatTail.collapse(traces))
        assertTrue(LogcatTail.collapse(traces).none { it.contains("similar lines left out") })
    }

    @Test
    fun theSameLineFromTwoLogBuffersIsKeptOnceAndNoisyOnesAreStillCollapsed() {
        val a = logLine(1, "E", "AndroidRuntime", "FATAL EXCEPTION: main")
        val b = logLine(1, "E", "AndroidRuntime", "\tat a.B.c(B.kt:1)")
        assertEquals(listOf(a, b), LogcatTail.collapse(listOf(a, a, b, b)))
        // the same text at different times is not a copy
        val later = logLine(2, "E", "AndroidRuntime", "FATAL EXCEPTION: main")
        assertEquals(listOf(a, later), LogcatTail.collapse(listOf(a, later)))
        // unparsed lines are never treated as copies of each other
        assertEquals(listOf("--------- beginning of main", "--------- beginning of main"), LogcatTail.collapse(List(2) { "--------- beginning of main" }))
    }

    @Test
    fun theKeyIgnoresNumbersAddressesAndInstanceIds() {
        val a = logLine(1, "I", "VRI[MainActivity]@991e21e", "call setFrame 0x7f12ab 1080x1925 at 12345")
        val b = logLine(9, "I", "VRI[MainActivity]@abc0001", "call setFrame 0x7f99ff 1080x1926 at 99999")
        assertEquals(LogcatTail.key(a), LogcatTail.key(b))
        assertFalse(LogcatTail.key(a) == LogcatTail.key(logLine(1, "W", "VRI[MainActivity]@991e21e", "call setFrame 0x7f12ab 1080x1925 at 12345")))
        assertFalse(LogcatTail.key(a) == LogcatTail.key(logLine(1, "I", "Other", "call setFrame 0x7f12ab 1080x1925 at 12345")))
    }

    // ---- download engine report --------------------------------------------------------------------------------

    private val goodHeader = """
        [debug] Command-line config: ['-v', 'about:blank']
        [debug] Encodings: locale utf-8, fs utf-8, pref utf-8, out utf-8, error utf-8, screen utf-8
        [debug] yt-dlp version nightly@2026.12.09.232938 from yt-dlp/yt-dlp-nightly-builds [abc123def] (zip)
        [debug] Python 3.8.1 (CPython aarch64 64bit) - Linux-5.15 (OpenSSL 1.1.1w  11 Sep 2023)
        [debug] exe versions: ffmpeg 6.0 (setts), ffprobe 6.0
        [debug] Optional libraries: Cryptodome-3.21.0, certifi-2025.1.31, requests-2.32.3
        [debug] JS runtimes: quickjs-ng-0.10.1
        [debug] Proxy map: {}
        [generic] Extracting URL: about:blank
        ERROR: [generic] Unable to download webpage: <urlopen error unknown url type: about>
    """.trimIndent()

    @Test
    fun theEngineLinesAreFoundAndAJavaScriptEngineMakesTheCheckPass() {
        val s = EngineInfo.parse(goodHeader)
        assertEquals("nightly@2026.12.09.232938 from yt-dlp/yt-dlp-nightly-builds [abc123def] (zip)", s.version)
        assertTrue(s.python!!.startsWith("3.8.1"))
        assertEquals("quickjs-ng-0.10.1", s.jsRuntimes)
        assertTrue(s.ffmpeg!!.startsWith("ffmpeg 6.0"))
        val r = EngineInfo.evaluate(goodHeader, 3456)
        assertEquals(CheckStatus.OK, r.status)
        assertTrue(r.detail, r.detail.contains("JavaScript engine: quickjs-ng-0.10.1"))
        assertTrue(r.detail, r.detail.contains("took 3.5 s"))
    }

    @Test
    fun theSolverScriptsAreNamedWhenYtDlpListsThemAndOtherwiseTheLineSaysTheyAreFetched() {
        val without = EngineInfo.parse(goodHeader)
        assertTrue(without.librariesReported)
        assertNull(without.solverScripts)
        val detailWithout = EngineInfo.evaluate(goodHeader, 1000).detail
        assertTrue(detailWithout, detailWithout.contains("solver scripts: not bundled"))

        val with = goodHeader.replace("requests-2.32.3", "requests-2.32.3, yt_dlp_ejs-0.3.1")
        assertEquals("yt_dlp_ejs-0.3.1", EngineInfo.parse(with).solverScripts)
        val detailWith = EngineInfo.evaluate(with, 1000).detail
        assertTrue(detailWith, detailWith.contains("solver scripts: yt_dlp_ejs-0.3.1"))
        assertEquals(CheckStatus.OK, EngineInfo.evaluate(with, 1000).status)

        val unreported = goodHeader.lines().filterNot { it.contains("Optional libraries") }.joinToString("\n")
        assertFalse(EngineInfo.parse(unreported).librariesReported)
        assertFalse(EngineInfo.evaluate(unreported, 1000).detail.contains("solver scripts"))
    }

    @Test
    fun noJavaScriptEngineIsAFailAndAMissingLineIsAWarning() {
        val none = goodHeader.replace("JS runtimes: quickjs-ng-0.10.1", "JS runtimes: none")
        val r = EngineInfo.evaluate(none, 900)
        assertEquals(CheckStatus.FAIL, r.status)
        assertTrue(r.detail, r.detail.contains("YouTube downloads fail"))

        val missing = goodHeader.lines().filterNot { it.contains("JS runtimes") }.joinToString("\n")
        val w = EngineInfo.evaluate(missing, 900)
        assertEquals(CheckStatus.WARN, w.status)
        assertTrue(w.detail, w.detail.contains("not reported"))
    }

    @Test
    fun outputWithoutAVersionLineIsAWarningThatQuotesTheFirstLine() {
        val r = EngineInfo.evaluate("\n  Traceback (most recent call last):\n  boom", 10)
        assertEquals(CheckStatus.WARN, r.status)
        assertTrue(r.detail, r.detail.contains("Traceback (most recent call last):"))
        assertEquals(CheckStatus.WARN, EngineInfo.evaluate("", 10).status)
        assertTrue(EngineInfo.evaluate("", 10).detail.contains("(nothing)"))
    }

    @Test
    fun theProbeLineIsFoundByItsMarker() {
        val lines = listOf("a", "I CleanTubeProbe: probe-1234", "b")
        assertTrue(LogcatTail.containsMarker(lines, "probe-1234"))
        assertFalse(LogcatTail.containsMarker(lines, "probe-9999"))
    }

    // ---- throttle ----------------------------------------------------------------------------------------------

    @Test
    fun theFirstFewPassThenEveryFiftiethAndKeysAreIndependent() {
        val t = Throttle(firstN = 3, thenEvery = 50)
        val passed = (1..120).filter { t.shouldLog("a") }
        assertEquals(listOf(1, 2, 3, 50, 100), passed)
        assertTrue(t.shouldLog("b"))
        assertEquals(120, t.count("a"))
        assertEquals(1, t.count("b"))
    }

    @Test
    fun theThrottleForgetsEverythingWhenItHasTooManyKeys() {
        val t = Throttle(firstN = 1, thenEvery = 1000, maxKeys = 3)
        for (k in listOf("a", "b", "c")) assertTrue(t.shouldLog(k))
        assertFalse(t.shouldLog("a"))
        assertTrue(t.shouldLog("d"))          // map was full: cleared, "d" counts as new
        assertTrue(t.shouldLog("a"))          // and "a" is new again
    }

    // ---- page hooks --------------------------------------------------------------------------------------------

    @Test
    fun hostsAndSourcesAreExtractedForTheLog() {
        assertEquals("m.youtube.com", WebDiag.hostOf("https://m.youtube.com/watch?v=x"))
        assertEquals("example.com", WebDiag.hostOf("https://user:pw@Example.com:8443/a#b"))
        assertEquals("", WebDiag.hostOf("not a url"))
        assertEquals("", WebDiag.hostOf(null))
        assertEquals("https://x.test/a.js:12", WebDiag.source("https://x.test/a.js", 12))
        assertEquals("https://x.test/a.js", WebDiag.source("https://x.test/a.js", 0))
        assertEquals("", WebDiag.source("", 3))
        assertEquals("", WebDiag.source(null, 3))
    }

    @Test
    fun theWebViewsProcessPrioritiesHaveNames() {
        assertEquals("waived (lowest)", WebDiag.rendererPriorityName(0))
        assertEquals("bound", WebDiag.rendererPriorityName(1))
        assertEquals("important (same as the app)", WebDiag.rendererPriorityName(2))
        assertEquals("unknown (7)", WebDiag.rendererPriorityName(7))
        assertEquals("unknown (-1)", WebDiag.rendererPriorityName(-1))
    }

    // ---- what the page's video reports, and the sound state --------------------------------------------------------

    @Test
    fun aKnownVideoEventBecomesALogLine() {
        assertEquals(
            "page video pause: t=12.3 muted=false volume=1.00 ready=4 net=2",
            PlaybackDiag.mediaEventLine("pause", "t=12.3 muted=false volume=1.00 ready=4 net=2")
        )
        assertEquals("page video guard-resume: t=1.0", PlaybackDiag.mediaEventLine(" Guard-Resume ", "t=1.0"))
    }

    @Test
    fun anUnknownOrMissingKindIsDropped() {
        assertNull(PlaybackDiag.mediaEventLine("cookie", "a=b"))
        assertNull(PlaybackDiag.mediaEventLine("", "x"))
        assertNull(PlaybackDiag.mediaEventLine(null, "x"))
    }

    @Test
    fun theDetailIsCutAndCleanedBecauseThePageIsNotTrusted() {
        assertEquals("a?b?c", PlaybackDiag.cleanDetail("a\nb\tc"))
        assertEquals("x?y?", PlaybackDiag.cleanDetail("x<y>"))
        assertEquals("paused=false t=3.5", PlaybackDiag.cleanDetail("\"paused=false t=3.5\""))
        assertEquals("", PlaybackDiag.cleanDetail(null))
        assertEquals(120, PlaybackDiag.cleanDetail("a".repeat(500)).length)
    }

    @Test
    fun theSoundLineSaysWhatAndroidReports() {
        assertEquals(
            "music playing on the phone: yes; media volume 7 of 15; media muted: no; active playback sessions: 2",
            PlaybackDiag.audioLine(true, 7, 15, false, 2)
        )
        assertEquals(
            "music playing on the phone: no; media volume 0 of 15; media muted: yes; active playback sessions: unknown",
            PlaybackDiag.audioLine(false, 0, 15, true, -1)
        )
    }

    @Test
    fun theEventBudgetLetsInAFewAndTheWindowSlides() {
        val budget = EventBudget(max = 3, windowMs = 1000L)
        assertTrue(budget.tryTake(0L))
        assertTrue(budget.tryTake(100L))
        assertTrue(budget.tryTake(200L))
        assertFalse(budget.tryTake(300L))       // full
        assertFalse(budget.tryTake(1000L))      // the first is exactly one window old: still counts
        assertTrue(budget.tryTake(1001L))       // now it has expired
        assertFalse(budget.tryTake(1002L))      // 100 / 200 / 1001 are inside the window
        assertTrue(budget.tryTake(1101L))       // 100 expired
    }
}
