package com.example.cleantube

import java.util.Locale

/**
 * Tells a certificate problem from other download failures, so the person sees one plain sentence instead of a Python
 * error, and the event log says which network the phone was on. The wording of yt-dlp's errors changes between versions,
 * so this looks for the few phrases that only a certificate problem produces and leaves everything else alone.
 */
object CertificateErrors {
    private val MARKERS = listOf(
        "certificate_verify_failed",
        "certificate verify failed",
        "certificateverifyerror",
        "sslcertverificationerror",
        "unable to get local issuer certificate",
        "unable to get issuer certificate",
        "self signed certificate",
        "self-signed certificate",
        "certificate has expired",
        "certificate is not yet valid",
        "certpathvalidatorexception",
        "trust anchor for certification path",
        "no subjectaltnames"
    )

    /** What the Offline tab shows for a download that failed on a certificate; short enough for its 140-character limit. */
    const val PLAIN_REASON = "Certificate check failed. Check the phone's date, time and VPN, then retry. Details: Logs."

    fun isCertificateError(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val text = message.lowercase(Locale.ROOT)
        return MARKERS.any(text::contains)
    }
}
