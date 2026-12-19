package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadErrorsTest {
    private fun kind(raw: String?) = DownloadErrors.classify(raw).kind

    private val jsWarning =
        "WARNING: [youtube] No supported JavaScript runtime could be found. YouTube extraction without a JS runtime has been " +
            "deprecated, and some formats may be missing. See  https://github.com/yt-dlp/yt-dlp/wiki/EJS  for details on installing one."

    // ---- the sentences themselves ------------------------------------------------------------------------------

    @Test
    fun everySentenceFitsTheCardAndHidesTheMachinery() {
        for (failure in DownloadFailure.values()) {
            assertTrue("${failure.key} is too long: ${failure.plain.length}", failure.plain.length <= 140)
            assertTrue("${failure.key} should end like a sentence", failure.plain.endsWith("."))
            for (word in listOf("Traceback", "Exception", "http", "yt_dlp", "Errno")) {
                assertFalse("${failure.key} mentions $word", failure.plain.contains(word))
            }
        }
    }

    @Test
    fun keysAreUniqueAndLowerCaseWithDashes() {
        val keys = DownloadFailure.values().map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { key -> key.all { it in 'a'..'z' || it == '-' } })
        assertTrue(keys.contains("unclassified"))
    }

    // ---- what YouTube says when it blocks the download ----------------------------------------------------------

    @Test
    fun theBotCheckIsAYouTubeBlockWhichEverApostropheIsUsed() {
        val curly = "ERROR: [youtube] dQw4w9WgXcQ: Sign in to confirm you\u2019re not a bot. Use --cookies-from-browser or --cookies for " +
            "the authentication. See  https://github.com/yt-dlp/yt-dlp/wiki/FAQ#how-do-i-pass-cookies-to-yt-dlp  for how to manually pass cookies."
        assertEquals(DownloadFailure.BLOCKED, kind(curly))
        assertEquals(DownloadFailure.BLOCKED, kind(curly.replace('\u2019', '\'')))
        assertEquals("YouTube blocked this download. Update yt-dlp in Logs, then try again.", DownloadErrors.classify(curly).plain)
    }

    @Test
    fun forbiddenAndPoTokenFailuresAreBlocks() {
        assertEquals(DownloadFailure.BLOCKED, kind("ERROR: unable to download video data: HTTP Error 403: Forbidden"))
        assertEquals(
            DownloadFailure.BLOCKED,
            kind("ERROR: [youtube] abc: The following content is not available on this app. Watch this content on the latest version of YouTube")
        )
    }

    @Test
    fun theAgeCheckIsNotTheBotCheck() {
        assertEquals(
            DownloadFailure.AGE_RESTRICTED,
            kind("ERROR: [youtube] abc: Sign in to confirm your age. This video may be inappropriate for some users.")
        )
    }

    @Test
    fun rateLimitsAreToldApart() {
        assertEquals(
            DownloadFailure.RATE_LIMITED,
            kind(
                "ERROR: [youtube] abc: This content isn't available, try again later. The current session has been rate-limited by " +
                    "YouTube for up to an hour."
            )
        )
        assertEquals(DownloadFailure.RATE_LIMITED, kind("ERROR: unable to download video data: HTTP Error 429: Too Many Requests"))
    }

    // ---- the video itself --------------------------------------------------------------------------------------

    @Test
    fun membersOnlyGeoLiveAndRemovedVideosGetTheirOwnSentences() {
        assertEquals(
            DownloadFailure.MEMBERS_ONLY,
            kind("ERROR: [youtube] abc: Join this channel to get access to members-only content like this video, and other exclusive perks.")
        )
        assertEquals(
            DownloadFailure.GEO_BLOCKED,
            kind("ERROR: [youtube] abc: Video unavailable. The uploader has not made this video available in your country")
        )
        assertEquals(DownloadFailure.LIVE, kind("ERROR: [youtube] abc: This live event will begin in 2 hours."))
        assertEquals(DownloadFailure.LIVE, kind("ERROR: [youtube] abc: Premieres in 4 hours"))
        assertEquals(
            DownloadFailure.UNAVAILABLE,
            kind("ERROR: [youtube] abc: Private video. Sign in if you've been granted access to this video")
        )
        assertEquals(DownloadFailure.UNAVAILABLE, kind("ERROR: [youtube] abc: Video unavailable. This video has been removed by the uploader"))
        assertEquals(
            DownloadFailure.UNAVAILABLE,
            kind("ERROR: [youtube] abc: This video is no longer available because the YouTube account associated with this video has been terminated.")
        )
    }

    @Test
    fun anAddressYtDlpDoesNotKnowIsSaidSo() {
        assertEquals(DownloadFailure.UNSUPPORTED, kind("ERROR: Unsupported URL: https://example.com/page"))
    }

    // ---- the network (airplane mode, dead zones) ---------------------------------------------------------------

    @Test
    fun aDroppedConnectionIsANetworkFailureHoweverPythonWordsIt() {
        val messages = listOf(
            "ERROR: unable to download video data: <urlopen error [Errno 101] Network is unreachable>",
            "ERROR: [youtube] abc: Unable to download webpage: <urlopen error [Errno -2] Name or service not known> (caused by URLError(gaierror(-2, 'Name or service not known')))",
            "ERROR: unable to download video data: The read operation timed out",
            "ERROR: [download] Got error: ('Connection aborted.', ConnectionResetError(104, 'Connection reset by peer'))",
            "ERROR: [youtube] abc: Unable to download API page: HTTPSConnectionPool(host='www.youtube.com', port=443): Max retries exceeded " +
                "(Caused by NewConnectionError('Failed to establish a new connection: [Errno 7] No address associated with hostname'))",
            "ERROR: unable to download video data: [Errno 110] Connection timed out"
        )
        for (message in messages) assertEquals(message, DownloadFailure.NETWORK, kind(message))
    }

    @Test
    fun serverErrorsAreNotTheUsersNetwork() {
        assertEquals(DownloadFailure.SERVER, kind("ERROR: unable to download video data: HTTP Error 503: Service Unavailable"))
    }

    @Test
    fun aSocketRefusedByAndroidIsNotAFileProblem() {
        assertEquals(
            DownloadFailure.NETWORK_BLOCKED,
            kind("ERROR: [youtube] abc: Unable to download webpage: <urlopen error [Errno 13] Permission denied>")
        )
        assertEquals(
            DownloadFailure.STORAGE,
            kind("ERROR: unable to open for writing: [Errno 13] Permission denied: '/storage/emulated/0/Android/data/x/files/Movies/a.mp4.part'")
        )
    }

    @Test
    fun certificateFailuresKeepTheirM05Sentence() {
        val report = DownloadErrors.classify(
            "ERROR: [youtube] abc: Unable to download webpage: [SSL: CERTIFICATE_VERIFY_FAILED] certificate verify failed: " +
                "unable to get local issuer certificate (_ssl.c:1006)"
        )
        assertEquals(DownloadFailure.CERTIFICATE, report.kind)
        assertEquals(CertificateErrors.PLAIN_REASON, report.plain)
    }

    @Test
    fun aFullPhoneIsNamed() {
        assertEquals(DownloadFailure.STORAGE, kind("ERROR: unable to write data: [Errno 28] No space left on device"))
    }

    // ---- the JavaScript runtime --------------------------------------------------------------------------------

    @Test
    fun aMissingJavaScriptRuntimeIsNamedWhenTheFormatsAreHidden() {
        val raw = "$jsWarning\nERROR: [youtube] abc: Requested format is not available. Use --list-formats for a list of available formats"
        val report = DownloadErrors.classify(raw)
        assertEquals(DownloadFailure.NO_JS_RUNTIME, report.kind)
        assertTrue(report.jsRuntimeWarning)
        assertTrue(report.plain.contains("JavaScript runtime"))
        assertEquals(DownloadFailure.NO_JS_RUNTIME, kind("WARNING: [youtube] abc: n challenge solving failed: Some formats may be missing.\nERROR: [youtube] abc: Only images are available for download."))
    }

    @Test
    fun theSameErrorWithoutTheWarningIsJustNoFormat() {
        val report = DownloadErrors.classify("ERROR: [youtube] abc: Requested format is not available. Use --list-formats for a list of available formats")
        assertEquals(DownloadFailure.NO_FORMAT, report.kind)
        assertFalse(report.jsRuntimeWarning)
        assertEquals(DownloadFailure.NO_FORMAT, kind("ERROR: [youtube] abc: Only images are available for download. use --list-formats to see them"))
    }

    @Test
    fun theWarningAloneDoesNotHideARealCause() {
        // the warning is printed on every YouTube run without a runtime, so it must not turn a network failure into a "runtime" failure
        val report = DownloadErrors.classify("$jsWarning\nERROR: [youtube] abc: Unable to download webpage: <urlopen error [Errno -2] Name or service not known>")
        assertEquals(DownloadFailure.NETWORK, report.kind)
        assertTrue(report.jsRuntimeWarning)
    }

    @Test
    fun aMissingPoTokenBehindAHiddenFormatIsABlock() {
        val raw = "WARNING: [youtube] abc: android client https formats require a GVS PO Token which was not provided. They will be skipped " +
            "as they may yield HTTP Error 403.\nERROR: [youtube] abc: Requested format is not available. Use --list-formats for a list of available formats"
        assertEquals(DownloadFailure.BLOCKED, kind(raw))
    }

    // ---- the engine and everything else ------------------------------------------------------------------------

    @Test
    fun processingAndEngineFailuresAreSeparate() {
        assertEquals(DownloadFailure.PROCESSING, kind("ERROR: Postprocessing: Conversion failed!"))
        assertEquals(
            DownloadFailure.ENGINE,
            kind("Traceback (most recent call last):\n  File \"yt-dlp\", line 1, in <module>\nModuleNotFoundError: No module named 'yt_dlp'")
        )
    }

    @Test
    fun aPythonTracebackCausedByTheNetworkIsStillANetworkFailure() {
        val raw = "Traceback (most recent call last):\n  File \"socket.py\", line 954, in getaddrinfo\nsocket.gaierror: [Errno -2] Name or service not known"
        assertEquals(DownloadFailure.NETWORK, kind(raw))
    }

    @Test
    fun anErrorFittingNothingIsFlaggedUnclassified() {
        val report = DownloadErrors.classify("ERROR: [youtube] abc: Something nobody has seen before")
        assertEquals(DownloadFailure.UNCLASSIFIED, report.kind)
        assertEquals("Download failed. The reason is in Logs.", report.plain)
        val line = DownloadErrors.logLine("123-456", report)
        assertTrue(line, line.contains("kind=unclassified (unclassified: no category fits this error)"))
        assertTrue(line, line.contains("Something nobody has seen before"))
    }

    @Test
    fun emptyAndMissingTextAreUnclassifiedWithNoDetail() {
        for (raw in listOf(null, "", "   \n ")) {
            val report = DownloadErrors.classify(raw)
            assertEquals(DownloadFailure.UNCLASSIFIED, report.kind)
            assertEquals("", report.detail)
            assertFalse(report.jsRuntimeWarning)
        }
    }

    // ---- what reaches the log ----------------------------------------------------------------------------------

    @Test
    fun theLogGetsTheLastErrorLineNotTheWholeOutput() {
        val raw = "WARNING: first\nERROR: [youtube] abc: first failure\nWARNING: retrying\nERROR: [youtube] abc: Video unavailable\n"
        val report = DownloadErrors.classify(raw)
        assertEquals("ERROR: [youtube] abc: Video unavailable", report.detail)
        assertEquals(DownloadFailure.UNAVAILABLE, report.kind)
    }

    @Test
    fun theLogLineNamesTheCategoryAndTheRuntimeWarning() {
        val report = DownloadErrors.classify("$jsWarning\nERROR: [youtube] abc: Video unavailable")
        assertEquals(
            "id=7: failed: kind=unavailable, js-runtime-warning=yes, error line: ERROR: [youtube] abc: Video unavailable",
            DownloadErrors.logLine("7", report)
        )
    }

    @Test
    fun theLogLineNeverHoldsSignedParametersAddressesOrEmail() {
        val raw = "ERROR: unable to download video data: HTTP Error 403: Forbidden for url " +
            "https://rr1---sn-abc.googlevideo.com/videoplayback?expire=1766000000&ei=XYZ&ip=203.0.113.9&sig=SECRETSIGNATURE123&id=o-AB" +
            " (account someone@example.com, peer 203.0.113.9)"
        val detail = DownloadErrors.classify(raw).detail
        for (secret in listOf("SECRETSIGNATURE123", "203.0.113.9", "someone@example.com", "expire=")) {
            assertFalse("$secret leaked: $detail", detail.contains(secret))
        }
        assertTrue(detail.contains("googlevideo.com"))
    }

    @Test
    fun aKnownVideoTitleIsNeverLogged() {
        val title = "My Secret Holiday Vlog"
        val report = DownloadErrors.classify("ERROR: [youtube] abc: Unable to download webpage for 'my secret holiday vlog': timed out", title)
        assertFalse(report.detail, report.detail.contains("Holiday", ignoreCase = true))
        assertTrue(report.detail, report.detail.contains("<title>"))
        assertEquals(DownloadFailure.NETWORK, report.kind)
    }

    @Test
    fun theSiteNameInAPageTitleIsNotTreatedAsTheVideoTitle() {
        val plainSite = DownloadErrors.classify("ERROR: [youtube] abc: Video unavailable", "YouTube")
        assertEquals("ERROR: [youtube] abc: Video unavailable", plainSite.detail)
        val withSuffix = DownloadErrors.classify("ERROR: [youtube] abc: unavailable for Cats Compilation", "Cats Compilation - YouTube")
        assertEquals("ERROR: [youtube] abc: unavailable for <title>", withSuffix.detail)
    }

    @Test
    fun theDetailIsCutShort() {
        val long = "ERROR: [youtube] abc: " + "unavailable ".repeat(2000)
        val detail = DownloadErrors.classify(long).detail
        assertTrue(detail.length <= DownloadErrors.DETAIL_MAX_CHARS + 3)
        assertTrue(detail.endsWith("..."))
        assertNotNull(DownloadErrors.classify(long).kind)
    }

    @Test
    fun noTextEverMakesTheClassifierThrow() {
        val nasty = listOf("\u0000", "ERROR:", "ERROR: ", "\n\n\nERROR:\n", "a".repeat(100_000), "ERROR: " + "\u2019".repeat(50), "💥 ERROR: 💥")
        for (raw in nasty) assertNotNull(DownloadErrors.classify(raw, "title"))
    }
}
