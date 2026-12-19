package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class EngineUpdateTest {
    private val nightly = EngineVersion("2026.12.14.235905", "nightly", "yt-dlp/yt-dlp-nightly-builds", "484e9d2105b7f3a8c1d0e5f6a7b8c9d0e1f2a3b4")
    private val olderNightly = EngineVersion("2026.12.10.100000", "nightly", "yt-dlp/yt-dlp-nightly-builds", null)
    private val stable = EngineVersion("2026.12.01", "stable", "yt-dlp/yt-dlp", null)

    private fun item(status: String) = OfflineItem(
        id = "id-$status",
        title = "A video",
        channel = "",
        sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        formatLabel = "720p HD (MP4)",
        presetName = "HD_720",
        fileName = "a.mp4",
        isAudioOnly = false,
        isCompleted = status == "COMPLETED",
        status = status
    )

    // ---- channels --------------------------------------------------------------------------------------------------

    @Test
    fun theTwoChannelsUseTheNamesYtDlpPrintsForItself() {
        assertEquals(listOf("stable", "nightly"), EngineChannel.values().map { it.logName })
        assertEquals(listOf("Stable", "Nightly"), EngineChannel.values().map { it.title })
    }

    // ---- what blocks an update -------------------------------------------------------------------------------------

    @Test
    fun anUpdateIsFreeToStartWhenNothingIsQueuedOrRunning() {
        assertNull(EngineRules.updateBlockedBy(emptyList()))
        assertNull(EngineRules.updateBlockedBy(listOf(item("COMPLETED"), item("FAILED"), item("PAUSED"))))
    }

    @Test
    fun aQueuedOrRunningDownloadBlocksTheUpdate() {
        assertEquals("A download is running or waiting. Update after it has finished.", EngineRules.updateBlockedBy(listOf(item("QUEUED"))))
        assertEquals("A download is running or waiting. Update after it has finished.", EngineRules.updateBlockedBy(listOf(item("DOWNLOADING"), item("COMPLETED"))))
    }

    @Test
    fun severalOpenDownloadsAreCounted() {
        assertEquals(
            "3 downloads are running or waiting. Update after they have finished.",
            EngineRules.updateBlockedBy(listOf(item("QUEUED"), item("DOWNLOADING"), item("QUEUED"), item("PAUSED")))
        )
    }

    // ---- the question ----------------------------------------------------------------------------------------------

    @Test
    fun theQuestionNamesTheInstalledBuildTheChannelAndTheSize() {
        val text = EngineRules.confirmText(nightly, EngineChannel.NIGHTLY, onMobileData = false)
        assertTrue(text.contains("Installed now: nightly@2026.12.14.235905."))
        assertTrue(text.contains("newest Nightly build"))
        assertTrue(text.contains("about 3 MB"))
        assertTrue(text.contains("Downloads must be finished first"))
    }

    @Test
    fun theOtherChannelGetsAWarningTheSameChannelDoesNot() {
        val other = EngineRules.confirmText(nightly, EngineChannel.STABLE, onMobileData = false)
        assertTrue(other.contains("not the channel of the installed build"))
        val same = EngineRules.confirmText(nightly, EngineChannel.NIGHTLY, onMobileData = false)
        assertFalse(same.contains("not the channel"))
    }

    @Test
    fun anUnknownInstalledBuildGetsNoChannelWarning() {
        val text = EngineRules.confirmText(null, EngineChannel.STABLE, onMobileData = false)
        assertTrue(text.contains("Installed now: an unknown build."))
        assertFalse(text.contains("not the channel"))
    }

    @Test
    fun mobileDataIsMentionedOnlyOnMobileData() {
        assertTrue(EngineRules.confirmText(stable, EngineChannel.STABLE, onMobileData = true).contains("mobile data"))
        assertFalse(EngineRules.confirmText(stable, EngineChannel.STABLE, onMobileData = false).contains("mobile data"))
    }

    // ---- the line at the top of Logs -------------------------------------------------------------------------------

    @Test
    fun theStatusLineShowsTheInstalledBuild() {
        assertEquals("yt-dlp: nightly@2026.12.14.235905 (updated only when you ask)", EngineRules.statusLine(nightly, false, null))
    }

    @Test
    fun theStatusLineSaysWhenTheVersionCannotBeRead() {
        val line = EngineRules.statusLine(null, false, null)
        assertTrue(line.startsWith("yt-dlp: version unknown"))
        assertTrue(line.contains("Update yt-dlp"))
    }

    @Test
    fun theStatusLineSaysWhenAnUpdateIsRunning() {
        assertEquals("yt-dlp: an update is running now.", EngineRules.statusLine(nightly, true, null))
    }

    @Test
    fun theStatusLineAddsTheLastAnswer() {
        val line = EngineRules.statusLine(nightly, false, "Already up to date: nightly@2026.12.14.235905.")
        assertEquals(
            "yt-dlp: nightly@2026.12.14.235905 (updated only when you ask)\n" +
                "Last update since the app started: Already up to date: nightly@2026.12.14.235905.",
            line
        )
    }

    // ---- the answer ------------------------------------------------------------------------------------------------

    @Test
    fun aNewerBuildIsReportedAsOldToNew() {
        val outcome = EngineRules.finished(EngineChannel.NIGHTLY, "DONE", olderNightly, nightly, 8_240)
        assertEquals(EngineUpdateOutcome.Kind.UPDATED, outcome.kind)
        assertEquals("Updated yt-dlp: nightly@2026.12.10.100000 → nightly@2026.12.14.235905 (8.2 s).", outcome.text)
        assertEquals(
            "update finished: channel=nightly, result=DONE, took 8240 ms, was nightly@2026.12.10.100000, now nightly@2026.12.14.235905",
            outcome.logLine
        )
    }

    @Test
    fun switchingChannelShowsBothBuilds() {
        val outcome = EngineRules.finished(EngineChannel.STABLE, "DONE", nightly, stable, 5_000)
        assertTrue(outcome.text.contains("nightly@2026.12.14.235905 → stable@2026.12.01"))
    }

    @Test
    fun nothingNewerIsReportedAsUpToDate() {
        val outcome = EngineRules.finished(EngineChannel.NIGHTLY, "ALREADY_UP_TO_DATE", nightly, nightly, 1_830)
        assertEquals(EngineUpdateOutcome.Kind.CURRENT, outcome.kind)
        assertEquals("Already up to date: nightly@2026.12.14.235905. GitHub has nothing newer on the Nightly channel (1.8 s).", outcome.text)
        assertEquals("update finished: channel=nightly, result=ALREADY_UP_TO_DATE, took 1830 ms, installed nightly@2026.12.14.235905", outcome.logLine)
    }

    @Test
    fun theSameBuildInstalledAgainIsSaidSo() {
        val outcome = EngineRules.finished(EngineChannel.STABLE, "DONE", stable, stable, 3_000)
        assertEquals(EngineUpdateOutcome.Kind.UPDATED, outcome.kind)
        assertTrue(outcome.text.contains("again"))
    }

    @Test
    fun unreadableVersionsAreSaidSoInsteadOfPretendingToKnow() {
        val outcome = EngineRules.finished(EngineChannel.NIGHTLY, "DONE", null, null, 3_000)
        assertEquals(EngineUpdateOutcome.Kind.UPDATED, outcome.kind)
        assertTrue(outcome.text.contains("could not be read"))
        assertFalse(outcome.text.contains("again"))
    }

    @Test
    fun anAnswerTheAppDoesNotKnowIsDecidedByTheVersions() {
        assertEquals(EngineUpdateOutcome.Kind.UPDATED, EngineRules.finished(EngineChannel.NIGHTLY, null, olderNightly, nightly, 100).kind)
        assertEquals(EngineUpdateOutcome.Kind.UPDATED, EngineRules.finished(EngineChannel.NIGHTLY, "SOMETHING_NEW", olderNightly, nightly, 100).kind)
        assertEquals(EngineUpdateOutcome.Kind.CURRENT, EngineRules.finished(EngineChannel.NIGHTLY, null, nightly, nightly, 100).kind)
        assertTrue(EngineRules.finished(EngineChannel.NIGHTLY, null, nightly, nightly, 100).logLine.contains("result=none"))
    }

    // ---- failures --------------------------------------------------------------------------------------------------

    /** The library wraps what happened in its own exception, so the tests wrap it too. */
    private fun wrapped(cause: Throwable) = RuntimeException("failed to update youtube-dl", cause)

    @Test
    fun noInternetIsSaidInPlainWords() {
        val reason = EngineRules.reasonFor(wrapped(UnknownHostException("api.github.com")), EngineChannel.NIGHTLY)
        assertTrue(reason.contains("could not find GitHub"))
    }

    @Test
    fun aSlowNetworkIsNotAnUnknownError() {
        assertTrue(EngineRules.reasonFor(wrapped(SocketTimeoutException("timeout")), EngineChannel.NIGHTLY).contains("did not answer in time"))
        assertTrue(EngineRules.reasonFor(wrapped(ConnectException("Failed to connect to api.github.com/140.82.121.5:443")), EngineChannel.NIGHTLY).contains("could not connect"))
    }

    @Test
    fun aBrokenCertificateChainIsNamedAsATrustProblem() {
        val error = wrapped(SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found."))
        assertTrue(EngineRules.reasonFor(error, EngineChannel.STABLE).contains("does not trust"))
    }

    @Test
    fun theGitHubRateLimitIsRecognisedFromTheStatusCode() {
        val limit = IOException("Server returned HTTP response code: 403 for URL: https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")
        assertTrue(EngineRules.reasonFor(wrapped(limit), EngineChannel.STABLE).contains("asked too often"))
        val many = IOException("Server returned HTTP response code: 429 for URL: https://api.github.com/x")
        assertTrue(EngineRules.reasonFor(wrapped(many), EngineChannel.STABLE).contains("asked too often"))
    }

    @Test
    fun otherStatusCodesAreShownAsTheCode() {
        val error = IOException("Server returned HTTP response code: 502 for URL: https://api.github.com/x")
        assertTrue(EngineRules.reasonFor(wrapped(error), EngineChannel.STABLE).contains("code 502"))
    }

    @Test
    fun androidsFileNotFoundForAnErrorAnswerIsNotShownAsAMissingFile() {
        val reason = EngineRules.reasonFor(wrapped(FileNotFoundException("https://api.github.com/repos/yt-dlp/yt-dlp/releases/latest")), EngineChannel.STABLE)
        assertTrue(reason.contains("did not give out the release details"))
        assertFalse(reason.contains("http"))
    }

    @Test
    fun aReleaseWithoutTheFileSuggestsTheOtherChannel() {
        val reason = EngineRules.reasonFor(RuntimeException("unable to get download url"), EngineChannel.NIGHTLY)
        assertEquals("GitHub's newest Nightly release has no yt-dlp file. Try the other channel.", reason)
    }

    @Test
    fun aFullDiskIsNamed() {
        val reason = EngineRules.reasonFor(wrapped(IOException("write failed: ENOSPC (No space left on device)")), EngineChannel.NIGHTLY)
        assertEquals("The phone is out of storage space.", reason)
    }

    @Test
    fun anythingElseNamesTheClassAndPointsToTheLog() {
        val reason = EngineRules.reasonFor(IllegalStateException("instance not initialized"), EngineChannel.NIGHTLY)
        assertEquals("Something went wrong (IllegalStateException). The event log has the details.", reason)
    }

    @Test
    fun theCauseIsFoundSeveralLinksDown() {
        val deep = RuntimeException("a", RuntimeException("b", IOException("c", UnknownHostException("api.github.com"))))
        assertTrue(EngineRules.reasonFor(deep, EngineChannel.NIGHTLY).contains("could not find GitHub"))
    }

    @Test
    fun aFailureSaysWhichBuildIsStillInstalled() {
        val error = wrapped(UnknownHostException("api.github.com"))
        val same = EngineRules.failed(EngineChannel.NIGHTLY, error, nightly, nightly, 4_100)
        assertEquals(EngineUpdateOutcome.Kind.FAILED, same.kind)
        assertTrue(same.text.startsWith("The update did not work. The phone could not find GitHub"))
        assertTrue(same.text.endsWith(" yt-dlp stays at nightly@2026.12.14.235905."))
        val changed = EngineRules.failed(EngineChannel.NIGHTLY, error, nightly, stable, 4_100)
        assertTrue(changed.text.endsWith(" yt-dlp is now stable@2026.12.01."))
        val unknown = EngineRules.failed(EngineChannel.NIGHTLY, error, null, null, 4_100)
        assertTrue(unknown.text.endsWith("try again."))
    }

    @Test
    fun theFailureLogLineKeepsTheChainAndTheTime() {
        val error = wrapped(UnknownHostException("api.github.com"))
        val line = EngineRules.failed(EngineChannel.STABLE, error, stable, stable, 4_100).logLine
        assertEquals(
            "update failed: channel=stable, took 4100 ms, RuntimeException: failed to update youtube-dl <- UnknownHostException: api.github.com, installed stable@2026.12.01",
            line
        )
    }

    // ---- the lines at launch and at the request --------------------------------------------------------------------

    @Test
    fun theLaunchLineHasTheVersionTheTimeAndTheNoUpdateNote() {
        assertEquals(
            "yt-dlp ready: nightly@2026.12.14.235905 from yt-dlp/yt-dlp-nightly-builds [484e9d210]; started in 640 ms; not updated at launch",
            EngineLog.ready(nightly, 640)
        )
        assertTrue(EngineLog.ready(null, 50).contains("version unknown"))
    }

    @Test
    fun theRequestLineHasTheChannelTheInstalledBuildAndTheNetwork() {
        assertEquals(
            "update requested: channel=nightly, installed nightly@2026.12.14.235905, network Wi-Fi, validated true, metered false",
            EngineLog.updateRequested(EngineChannel.NIGHTLY, nightly, "Wi-Fi, validated true, metered false")
        )
        assertTrue(EngineLog.updateRequested(EngineChannel.STABLE, null, "none").contains("installed unknown"))
    }
}
