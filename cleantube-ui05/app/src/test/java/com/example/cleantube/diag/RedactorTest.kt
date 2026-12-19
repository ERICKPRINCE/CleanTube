package com.example.cleantube.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactorTest {
    private fun r(text: String) = Redactor.redact(text)

    @Test
    fun youtubeLinkKeepsOnlyTheVideoId() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ (+2 params removed)",
            r("https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=abcDEF123&pp=xyz")
        )
        assertEquals("https://youtu.be/dQw4w9WgXcQ", r("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("https://m.youtube.com/shorts/abcdEFGH123", r("https://m.youtube.com/shorts/abcdEFGH123"))
    }

    @Test
    fun startTimeSurvivesButPlaylistAndTrackingDoNot() {
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=90s (+2 params removed)",
            r("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLabcdefghijklmnopqrstuvwxyz012345&t=90s&si=zzz")
        )
    }

    @Test
    fun signedMediaUrlLosesEveryParameter() {
        val signed = "https://rr3---sn-5hne6nsr.googlevideo.com/videoplayback?expire=1765000000&ei=abc&ip=203.0.113.9" +
            "&id=o-AB&sig=AOq0QJ8w&lsig=AG3C&n=xyz"
        val clean = r(signed)
        assertEquals("https://rr3---sn-5hne6nsr.googlevideo.com/videoplayback (+7 params removed)", clean)
        assertFalse(clean.contains("203.0.113.9"))
        assertFalse(clean.contains("AOq0QJ8w"))
    }

    @Test
    fun userInfoFragmentAndIpHostAreRemoved() {
        assertEquals("https://example.com/a", r("https://user:secret@example.com/a"))
        assertEquals("https://example.com/a", r("https://example.com/a#access_token=abc123"))
        assertEquals("http://<ip>/x", r("http://192.168.1.5:8080/x"))
        assertEquals("http://<ip>/x", r("http://[2001:db8::1]:8080/x"))
        assertEquals("https://example.com/", r("HTTPS://EXAMPLE.com/"))
    }

    @Test
    fun opaquePathSegmentsAndLongPathsAreShortened() {
        assertEquals(
            "https://example.com/x/<id>/y",
            r("https://example.com/x/AbCdEfGhIjKlMnOpQrStUvWxYz123456/y")
        )
        val long = "https://example.com/" + "a/".repeat(80)
        val clean = r(long)
        assertTrue(clean.endsWith("…"))
        assertTrue(clean.length <= "https://example.com".length + 101)
    }

    @Test
    fun punctuationAroundAUrlIsKept() {
        assertEquals("See https://youtu.be/dQw4w9WgXcQ.", r("See https://youtu.be/dQw4w9WgXcQ."))
        assertEquals("(https://example.com/a (+1 params removed)).", r("(https://example.com/a?b=1)."))
    }

    @Test
    fun cookieAndAuthorizationHeadersAreBlanked() {
        assertEquals("Cookie: <redacted>", r("Cookie: SID=abc123; HSID=def456"))
        assertEquals("Set-Cookie: <redacted>", r("Set-Cookie: __Secure-1PSID=xyz; Path=/"))
        assertEquals("Authorization: <redacted>", r("Authorization: Bearer abc.def.ghi"))
        assertEquals("yt-dlp --add-header \"Cookie: <redacted>\" --foo", r("yt-dlp --add-header \"Cookie: abc\" --foo"))
    }

    @Test
    fun secretsWrittenAsNameValueAreBlanked() {
        assertEquals("access_token=<redacted>", r("access_token=ya29.a0AfH6SMB"))
        assertEquals("{\"token\":\"<redacted>\"}", r("{\"token\":\"abc123def\"}"))
        assertEquals("password: <redacted> next", r("password: hunter2 next"))
        assertEquals("po_token=<redacted>&x", r("po_token=MnQ_abc-123&x"))
        // names that merely contain a secret word are left alone
        assertEquals("tokens=5 keyboard=us", r("tokens=5 keyboard=us"))
    }

    @Test
    fun jwtEmailAndHardwareAddressesAreRemoved() {
        assertEquals("<jwt>", r("eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abc-DEF_123"))
        assertEquals("write to <email> now", r("write to jane.doe+x@example.co.ke now"))
        assertEquals("wifi <mac> up", r("wifi aa:bb:cc:dd:ee:ff up"))
    }

    @Test
    fun ipAddressesGoButVersionNumbersStay() {
        assertEquals("connect to <ip> failed", r("connect to 203.0.113.9 failed"))
        assertEquals("peer <ip> and <ip>", r("peer 10.0.0.1 and 255.255.255.255"))
        assertEquals("from <ip> port 443", r("from 2001:db8::1 port 443"))
        assertEquals("loopback <ip>", r("loopback ::1"))
        assertEquals("<ip>%wlan0", r("fe80::1%wlan0"))
        assertEquals("Chrome/138.0.0.0 Mobile", r("Chrome/138.0.0.0 Mobile"))
        assertEquals("WebView 138.0.7204.179", r("WebView 138.0.7204.179"))
        assertEquals("build 1.9.0-m03-debug", r("build 1.9.0-m03-debug"))
        assertEquals("not an address 10.0.0.256", r("not an address 10.0.0.256"))
        assertEquals("at 12:45:03 and 2026-12-07T12:45:03.123+03:00", r("at 12:45:03 and 2026-12-07T12:45:03.123+03:00"))
    }

    @Test
    fun longOpaqueRunsBecomeTokensButWordsAndNumbersDoNot() {
        assertEquals("value <token> end", r("value Ab3Ab3Ab3Ab3Ab3Ab3Ab3Ab3Ab3Ab3Ab3 end"))
        val letters = "a".repeat(60)
        val digits = "1".repeat(60)
        assertEquals(letters, r(letters))
        assertEquals(digits, r(digits))
        assertEquals("id=1765093000123-123456789012345", r("id=1765093000123-123456789012345"))
    }

    @Test
    fun plainTextAndVideoIdsOutsideLinksAreUntouched() {
        val plain = "Download requested for 3 items; id=dQw4w9WgXcQ preset=HD_720"
        assertEquals(plain, r(plain))
        assertEquals("", r(""))
    }

    @Test
    fun runningItTwiceChangesNothingMore() {
        val samples = listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&si=abc&list=PLabc",
            "(https://example.com/a?b=1).",
            "Cookie: SID=abc; x=y and https://user:pw@h.example/p?q=1#f",
            "{\"token\":\"abc123def\",\"email\":\"a@b.co\",\"ip\":\"10.1.2.3\"}",
            "peer 2001:db8::1 mac aa:bb:cc:dd:ee:ff jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abc",
            "https://example.com/" + "a/".repeat(80),
            "http://192.168.1.5:8080/x?y=2"
        )
        for (sample in samples) {
            val once = r(sample)
            assertEquals("not idempotent for: $sample", once, r(once))
        }
    }

    @Test(timeout = 10_000)
    fun hugeInputsAreHandledInLinearTime() {
        val big = "a1".repeat(150_000) + " " + "1.2.3.4 ".repeat(20_000)
        val clean = r(big)
        assertTrue(clean.isNotEmpty())
        val colons = "1:".repeat(100_000)
        assertTrue(r(colons).isNotEmpty())
    }
}
