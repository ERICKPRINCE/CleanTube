package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadUrlTest {
    private val id = "dQw4w9WgXcQ"
    private val canonical = "https://www.youtube.com/watch?v=$id"

    private fun accepted(address: String): UrlVerdict {
        val verdict = DownloadUrl.check(address)
        assertTrue("$address should be accepted but: ${verdict.reason}", verdict.accepted)
        return verdict
    }

    private fun refused(address: String?): UrlVerdict {
        val verdict = DownloadUrl.check(address)
        assertFalse("$address should be refused", verdict.accepted)
        assertNull(verdict.url)
        assertNull(verdict.videoId)
        return verdict
    }

    // ---- what is accepted, and what it becomes ------------------------------------------------------------------

    @Test
    fun aWatchAddressBecomesTheCanonicalOne() {
        val verdict = accepted("https://www.youtube.com/watch?v=$id")
        assertEquals(canonical, verdict.url)
        assertEquals(id, verdict.videoId)
    }

    @Test
    fun everythingBesidesTheVideoIdIsDropped() {
        assertEquals(canonical, accepted("https://m.youtube.com/watch?v=$id&list=PLabc&index=2&pp=ygUF%3D#t=5").url)
        assertEquals(canonical, accepted("https://youtu.be/$id?si=abc&t=30").url)
        assertEquals(canonical, accepted("https://www.youtube.com/watch?feature=share&v=$id").url)
    }

    @Test
    fun theOtherFormsOfAVideoAddressAreAccepted() {
        assertEquals("https://www.youtube.com/watch?v=abcDEF_-123", accepted("https://www.youtube.com/shorts/abcDEF_-123").url)
        assertEquals(canonical, accepted("https://www.youtube.com/embed/$id").url)
        assertEquals(canonical, accepted("https://www.youtube.com/live/$id").url)
        assertEquals(canonical, accepted("https://www.youtube.com/v/$id").url)
    }

    @Test
    fun everyYouTubeHostIsAccepted() {
        listOf("www.youtube.com", "m.youtube.com", "music.youtube.com", "youtube.com").forEach {
            assertEquals(canonical, accepted("https://$it/watch?v=$id").url)
        }
    }

    @Test
    fun theHostAndSchemeAreNotCaseSensitive() {
        assertEquals(canonical, accepted("HTTPS://WWW.YouTube.COM/watch?v=$id").url)
    }

    @Test
    fun surroundingSpacesAndTheStandardPortAreFine() {
        assertEquals(canonical, accepted("  https://www.youtube.com/watch?v=$id \n").url)
        assertEquals(canonical, accepted("\thttps://www.youtube.com/watch?v=$id\t").url)
        assertEquals(canonical, accepted("https://www.youtube.com:443/watch?v=$id").url)
    }

    @Test
    fun aVideoIdThatStartsWithADashIsStillOnlyEverAnAddressThatStartsWithHttps() {
        val verdict = accepted("https://youtu.be/-abcdefghij")
        assertEquals("https://www.youtube.com/watch?v=-abcdefghij", verdict.url)
        assertTrue(verdict.url!!.startsWith("https://"))
    }

    @Test
    fun anAcceptedAddressAlwaysHasTheSameShape() {
        val shape = Regex("^https://www\\.youtube\\.com/watch\\?v=[A-Za-z0-9_-]{11}$")
        listOf(
            "https://www.youtube.com/watch?v=$id&x=1",
            "https://youtu.be/$id/extra/segments",
            "https://m.youtube.com/shorts/$id?feature=share",
            "https://www.youtube.com/watch/?v=$id"
        ).forEach { assertTrue(it, shape.matches(accepted(it).url!!)) }
    }

    @Test
    fun anAcceptedAddressSaysWhatItWasInTheLog() {
        assertEquals("video $id on m.youtube.com", accepted("https://m.youtube.com/watch?v=$id").reason)
    }

    // ---- what is refused ---------------------------------------------------------------------------------------

    @Test
    fun nothingToDownloadIsRefusedWithTheOldMessage() {
        listOf(null, "", "   ", "\n").forEach { assertEquals("No video page is open", refused(it).reason) }
    }

    @Test
    fun anythingThatStartsWithADashIsRefused() {
        listOf("-o /sdcard/x", "--exec rm -rf /", "-", "  --version").forEach {
            assertTrue(it, refused(it).reason.contains("starts with a dash"))
        }
    }

    @Test
    fun onlyHttpsIsAccepted() {
        assertTrue(refused("http://www.youtube.com/watch?v=$id").reason.contains("https"))
        assertTrue(refused("ftp://www.youtube.com/watch?v=$id").reason.contains("https"))
        assertTrue(refused("file:///etc/passwd").reason.contains("https"))
        assertTrue(refused("content://media/external/video/1").reason.contains("https"))
    }

    @Test
    fun textThatIsNotAnAddressIsRefused() {
        assertTrue(refused("javascript:alert(1)").reason.contains("not a web address"))
        assertTrue(refused("notaurl").reason.contains("not a web address"))
        assertTrue(refused("//www.youtube.com/watch?v=$id").reason.contains("not a web address"))
    }

    @Test
    fun otherSitesAreRefusedAndNamed() {
        val reason = refused("https://example.com/watch?v=$id").reason
        assertTrue(reason, reason.contains("example.com"))
    }

    @Test
    fun hostNamesThatOnlyLookLikeYouTubeAreRefused() {
        listOf(
            "https://youtube.com.evil.example/watch?v=$id",
            "https://www.youtube.com.evil.example/watch?v=$id",
            "https://notyoutube.com/watch?v=$id",
            "https://evilyoutube.com/watch?v=$id",
            "https://youtube.com-evil.example/watch?v=$id",
            "https://www.youtu.be.evil.example/$id",
            "https://www.youtube.co/watch?v=$id"
        ).forEach { assertTrue(it, refused(it).reason.startsWith("Only YouTube videos")) }
    }

    @Test
    fun aUserNameInTheAddressIsRefusedWhicheverSideOfTheAtSignTheHostIsOn() {
        assertTrue(refused("https://www.youtube.com@evil.example/watch?v=$id").reason.contains("user name"))
        assertTrue(refused("https://evil.example@www.youtube.com/watch?v=$id").reason.contains("user name"))
        assertTrue(refused("https://user:pass@www.youtube.com/watch?v=$id").reason.contains("user name"))
    }

    @Test
    fun anUnusualPortIsRefused() {
        assertTrue(refused("https://www.youtube.com:8443/watch?v=$id").reason.contains("port"))
        assertTrue(refused("https://www.youtube.com:80/watch?v=$id").reason.contains("port"))
    }

    @Test
    fun spacesAndLineBreaksInsideAnAddressAreRefused() {
        listOf(
            "https://www.youtube.com/watch?v=$id -o /sdcard/x",
            "https://www.youtube.com/watch?v=$id\n--exec x",
            "https://www.youtube.com/watch?v=$id\t--exec",
            "https://www.youtube.com/wa tch?v=$id",
            "https://www.youtube.com/watch?v=$id\u0000"
        ).forEach { assertTrue(it, refused(it).reason.contains("space or a line break")) }
    }

    @Test
    fun pagesThatAreNotASingleVideoAreRefused() {
        listOf(
            "https://www.youtube.com/",
            "https://m.youtube.com/",
            "https://www.youtube.com/@somechannel",
            "https://www.youtube.com/playlist?list=PLabcdefghijk",
            "https://www.youtube.com/results?search_query=cats",
            "https://www.youtube.com/watch",
            "https://www.youtube.com/watch?list=PLabcdefghijk",
            "https://youtu.be/",
            "https://www.youtube.com/shorts/"
        ).forEach { assertTrue(it, refused(it).reason.contains("not a single video")) }
    }

    @Test
    fun aVideoIdThatIsNotElevenSafeCharactersIsRefused() {
        listOf(
            "https://www.youtube.com/watch?v=",
            "https://www.youtube.com/watch?v=dQw4w9WgXc",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQQ",
            "https://www.youtube.com/watch?v=dQw4w9WgXc!",
            "https://www.youtube.com/watch?v=dQw4w9WgXc;",
            "https://www.youtube.com/watch?v=dQw4w9WgX%20",
            "https://www.youtube.com/watch?v=..%2f..%2fetc",
            "https://youtu.be/dQw4w9WgXc%00"
        ).forEach { assertTrue(it, refused(it).reason.contains("no usable video id")) }
    }

    @Test
    fun onlyTheFirstVParameterCounts() {
        assertEquals(canonical, accepted("https://www.youtube.com/watch?v=$id&v=evilevilevi").url)
        assertTrue(refused("https://www.youtube.com/watch?v=bad&v=$id").reason.contains("no usable video id"))
    }

    // ---- what the person and the log are shown ---------------------------------------------------------------

    @Test
    fun aRefusalNeverRepeatsThePathOrTheQuery() {
        val reason = refused("https://example.com/private/path?token=SECRET123&k=v").reason
        assertFalse(reason, reason.contains("SECRET123"))
        assertFalse(reason, reason.contains("private"))
        assertFalse(reason, reason.contains("token"))
    }

    @Test
    fun aStrangeOrVeryLongHostNameIsShownCleanAndShort() {
        val long = "a".repeat(200)
        val reason = refused("https://$long.example/watch?v=$id").reason
        assertTrue(reason.length < 160)
        assertTrue(refused("https://[::1]/watch?v=$id").reason.contains("another site"))
        assertFalse(refused("https://ex%0Aample.com/x").reason.contains("%"))
    }
}
