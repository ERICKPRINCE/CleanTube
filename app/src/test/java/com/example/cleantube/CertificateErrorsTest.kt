package com.example.cleantube

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CertificateErrorsTest {
    @Test
    fun ytDlpsCertificateFailuresAreRecognised() {
        val messages = listOf(
            "ERROR: [youtube] dj_zUJNv_zc: Unable to download webpage: [SSL: CERTIFICATE_VERIFY_FAILED] certificate verify failed: " +
                "unable to get local issuer certificate (_ssl.c:1006) (caused by SSLError(\"[SSL: CERTIFICATE_VERIFY_FAILED]\"))",
            "ERROR: Unable to download JSON metadata: certificate verify failed: self signed certificate in certificate chain",
            "ERROR: Unable to download webpage: CertificateVerifyError: certificate has expired",
            "ssl.SSLCertVerificationError: hostname mismatch",
            "javax.net.ssl.SSLHandshakeException: java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.",
            "certificate is not yet valid",
            "No subjectAltNames on the certificate match"
        )
        messages.forEach { assertTrue(it, CertificateErrors.isCertificateError(it)) }
    }

    @Test
    fun theMatchIgnoresCase() {
        assertTrue(CertificateErrors.isCertificateError("certificate_verify_failed"))
        assertTrue(CertificateErrors.isCertificateError("CERTIFICATE VERIFY FAILED"))
    }

    @Test
    fun otherFailuresAreNotCertificateProblems() {
        val messages = listOf(
            "ERROR: [youtube] abc: Sign in to confirm you're not a bot",
            "ERROR: Unable to download webpage: HTTP Error 403: Forbidden",
            "ERROR: Unable to download webpage: <urlopen error [Errno 111] Connection refused>",
            "ERROR: Unable to download webpage: <urlopen error [Errno 7] No address associated with hostname>",
            "[SSL: UNEXPECTED_EOF_WHILE_READING] EOF occurred in violation of protocol (_ssl.c:2406)",
            "ERROR: Requested format is not available",
            "yt-dlp completed without producing a media file"
        )
        messages.forEach { assertFalse(it, CertificateErrors.isCertificateError(it)) }
    }

    @Test
    fun nothingToMatchIsNotAnError() {
        assertFalse(CertificateErrors.isCertificateError(null))
        assertFalse(CertificateErrors.isCertificateError(""))
        assertFalse(CertificateErrors.isCertificateError("   "))
    }

    @Test
    fun thePlainReasonFitsTheOfflineTabsLimit() {
        assertTrue(CertificateErrors.PLAIN_REASON.length <= 140)
        assertTrue(CertificateErrors.PLAIN_REASON.contains("Logs"))
    }
}
