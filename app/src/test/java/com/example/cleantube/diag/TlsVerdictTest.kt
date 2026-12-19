package com.example.cleantube.diag

import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.time.Instant
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsVerdictTest {
    private val serverNow = Instant.parse("2026-12-15T10:00:00Z").toEpochMilli()
    private val expiry = Instant.parse("2027-02-02T08:00:00Z").toEpochMilli()

    private fun healthy(deviceOffsetMs: Long = 0L, serverTime: Long? = serverNow) = TlsObservation(
        host = "www.youtube.com",
        protocol = "TLSv1.3",
        cipherSuite = "TLS_AES_128_GCM_SHA256",
        issuer = "CN=WR2,O=Google Trust Services,C=US",
        notAfterMs = expiry,
        serverTimeMs = serverTime,
        deviceTimeMs = serverNow + deviceOffsetMs
    )

    @Test
    fun aSoundConnectionIsOkAndNamesVersionIssuerExpiryAndClock() {
        val result = TlsVerdict.evaluate(healthy(deviceOffsetMs = 1_500L))
        assertEquals(CheckStatus.OK, result.status)
        assertTrue(result.detail, result.detail.contains("TLSv1.3 (TLS_AES_128_GCM_SHA256)"))
        assertTrue(result.detail, result.detail.contains("certificate issued by CN=WR2,O=Google Trust Services,C=US"))
        assertTrue(result.detail, result.detail.contains("valid until 2027-02-02"))
        assertTrue(result.detail, result.detail.contains("phone clock is within 2 s of the server's"))
    }

    @Test
    fun aClockAnHourAheadIsAWarningThatExplainsWhy() {
        val result = TlsVerdict.evaluate(healthy(deviceOffsetMs = 3_600_000L))
        assertEquals(CheckStatus.WARN, result.status)
        assertTrue(result.detail, result.detail.contains("phone clock is 60 min ahead of the server's"))
        assertTrue(result.detail, result.detail.contains("expired or not yet valid"))
    }

    @Test
    fun aClockBehindIsSaidToBeBehind() {
        val result = TlsVerdict.evaluate(healthy(deviceOffsetMs = -10 * 60_000L))
        assertEquals(CheckStatus.WARN, result.status)
        assertTrue(result.detail, result.detail.contains("10 min behind the server's"))
    }

    @Test
    fun aSmallClockDifferenceIsOkButStillShown() {
        val result = TlsVerdict.evaluate(healthy(deviceOffsetMs = 90_000L))
        assertEquals(CheckStatus.OK, result.status)
        assertTrue(result.detail, result.detail.contains("90 s ahead of the server's"))
    }

    @Test
    fun theLimitIsFiveMinutes() {
        assertEquals(CheckStatus.OK, TlsVerdict.evaluate(healthy(deviceOffsetMs = TlsVerdict.CLOCK_WARN_MS)).status)
        assertEquals(CheckStatus.WARN, TlsVerdict.evaluate(healthy(deviceOffsetMs = TlsVerdict.CLOCK_WARN_MS + 1_000L)).status)
    }

    @Test
    fun withoutTheServersTimeTheConnectionIsStillOk() {
        val result = TlsVerdict.evaluate(healthy(serverTime = null))
        assertEquals(CheckStatus.OK, result.status)
        assertTrue(result.detail, result.detail.contains("server time not read"))
    }

    @Test
    fun describeSkewRoundsDownAndNamesTheDirection() {
        assertEquals("within 2 s of the server's", TlsVerdict.describeSkew(0))
        assertEquals("within 2 s of the server's", TlsVerdict.describeSkew(-1_999))
        assertEquals("2 s ahead of the server's", TlsVerdict.describeSkew(2_000))
        assertEquals("119 s behind the server's", TlsVerdict.describeSkew(-119_999))
        assertEquals("2 min ahead of the server's", TlsVerdict.describeSkew(120_000))
        assertEquals("119 min ahead of the server's", TlsVerdict.describeSkew(119 * 60_000L + 59_000L))
        assertEquals("2 h behind the server's", TlsVerdict.describeSkew(-2 * 3_600_000L))
    }

    @Test
    fun aCertificateFailureIsAFailWithTheLikelyCauses() {
        val cause = CertPathValidatorException("Trust anchor for certification path not found.")
        val error = SSLHandshakeException("Chain validation failed").apply { initCause(cause) }
        val failure = TlsFailure.of(error)
        assertTrue(failure.certificate)
        val result = TlsVerdict.evaluate(TlsObservation(host = "www.youtube.com", failure = failure))
        assertEquals(CheckStatus.FAIL, result.status)
        assertTrue(result.detail, result.detail.contains("does not trust the certificate of www.youtube.com"))
        assertTrue(result.detail, result.detail.contains("VPN or proxy"))
        assertTrue(result.detail, result.detail.contains("Trust anchor for certification path not found"))
    }

    @Test
    fun aMessageWithACertificatePhraseCountsEvenWithoutACertificateClass() {
        assertTrue(TlsFailure.of(SSLHandshakeException("certificate has expired")).certificate)
    }

    @Test
    fun aNetworkFailureIsAWarningAndNotACertificateProblem() {
        val failure = TlsFailure.of(UnknownHostException("Unable to resolve host \"www.youtube.com\": No address associated with hostname"))
        assertFalse(failure.certificate)
        val result = TlsVerdict.evaluate(TlsObservation(host = "www.youtube.com", failure = failure))
        assertEquals(CheckStatus.WARN, result.status)
        assertTrue(result.detail, result.detail.contains("could not make an HTTPS connection to www.youtube.com"))
        assertTrue(result.detail, result.detail.contains("UnknownHostException"))
        assertFalse(result.detail, result.detail.contains("trust"))
    }

    @Test
    fun theFailureTextKeepsThreeLinksAndShortensLongMessages() {
        val deep = RuntimeException("d".repeat(500), IllegalStateException("e".repeat(500)))
        val error = RuntimeException("a".repeat(500), RuntimeException("b".repeat(500), RuntimeException("c".repeat(500), deep)))
        val text = TlsFailure.of(error).text
        assertEquals(2, " <- ".toRegex().findAll(text).count())
        assertTrue(text.length < 500)
        assertFalse(text.contains("d"))
    }

    @Test
    fun theFailureTextIsOneLine() {
        val text = TlsFailure.of(RuntimeException("first\nsecond\nthird")).text
        assertFalse(text.contains('\n'))
    }

    @Test
    fun anExceptionThatIsItsOwnCauseDoesNotLoopForever() {
        val loop = object : RuntimeException("loop") {
            override val cause: Throwable get() = this
        }
        // an anonymous class has no simple name, so only the message is left in front of the colon
        assertEquals(": loop", TlsFailure.of(loop).text)
    }

    @Test
    fun httpDatesAreReadAsHeadersWriteThem() {
        assertEquals(784111777000L, TlsVerdict.parseHttpDate("Sun, 06 Nov 1994 08:49:37 GMT"))
        assertEquals(784111777000L, TlsVerdict.parseHttpDate("  Sun, 06 Nov 1994 08:49:37 GMT "))
        assertNull(TlsVerdict.parseHttpDate("yesterday"))
        assertNull(TlsVerdict.parseHttpDate(""))
    }
}
