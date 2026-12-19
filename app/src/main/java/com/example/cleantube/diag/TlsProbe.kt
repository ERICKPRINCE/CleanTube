package com.example.cleantube.diag

import com.example.cleantube.CertificateErrors
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.abs

/** Why an HTTPS connection failed, in one line, and whether the cause was the server's certificate. */
class TlsFailure(val text: String, val certificate: Boolean) {
    companion object {
        /** Reads up to three links of the exception chain; messages are cut so one line stays one line. */
        fun of(error: Throwable): TlsFailure {
            val chain = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(6).toList()
            val certificate = chain.any {
                it is CertificateException || it is CertPathValidatorException || CertificateErrors.isCertificateError(it.message)
            }
            val text = chain.take(3).joinToString(" <- ") {
                "${it.javaClass.simpleName}: ${it.message.orEmpty().replace('\n', ' ').take(120)}"
            }
            return TlsFailure(text, certificate)
        }
    }
}

/** What one HTTPS connection showed. Plain data, so the verdict can be tested without a network. */
class TlsObservation(
    val host: String,
    val protocol: String? = null,
    val cipherSuite: String? = null,
    val issuer: String? = null,
    val notAfterMs: Long? = null,
    /** The server's clock, from the Date header of its answer; null when it was not read. */
    val serverTimeMs: Long? = null,
    /** The phone's clock when that answer arrived. */
    val deviceTimeMs: Long = 0L,
    val failure: TlsFailure? = null
)

object TlsVerdict {
    /** A certificate is checked against the phone's clock, so a clock this far off makes good certificates look bad. */
    const val CLOCK_WARN_MS = 5 * 60_000L
    private const val CLOCK_CLOSE_MS = 2_000L

    fun evaluate(o: TlsObservation): CheckResult {
        o.failure?.let { failure ->
            return if (failure.certificate) {
                CheckResult(
                    CheckStatus.FAIL,
                    "the phone does not trust the certificate of ${o.host} (${failure.text}). " +
                        "A VPN or proxy, a wrong date or an old system can cause this; downloads need it"
                )
            } else {
                CheckResult(CheckStatus.WARN, "could not make an HTTPS connection to ${o.host}: ${failure.text}")
            }
        }
        val skew = o.serverTimeMs?.let { o.deviceTimeMs - it }
        val parts = ArrayList<String>()
        parts += buildString {
            append(o.host).append(": ").append(o.protocol ?: "TLS version unknown")
            o.cipherSuite?.let { append(" (").append(it).append(')') }
        }
        o.issuer?.let { parts += "certificate issued by $it" }
        o.notAfterMs?.let { parts += "valid until ${dateOf(it)}" }
        parts += if (skew != null) "phone clock is ${describeSkew(skew)}" else "server time not read"
        val text = parts.joinToString(", ")
        return if (skew != null && abs(skew) > CLOCK_WARN_MS) {
            CheckResult(CheckStatus.WARN, "$text: a wrong clock makes certificates look expired or not yet valid")
        } else {
            CheckResult(CheckStatus.OK, text)
        }
    }

    fun describeSkew(skewMs: Long): String {
        val size = abs(skewMs)
        if (size < CLOCK_CLOSE_MS) return "within 2 s of the server's"
        val direction = if (skewMs > 0) "ahead of" else "behind"
        val amount = when {
            size < 120_000L -> "${size / 1000} s"
            size < 120 * 60_000L -> "${size / 60_000L} min"
            else -> "${size / 3_600_000L} h"
        }
        return "$amount $direction the server's"
    }

    private fun dateOf(epochMs: Long): String = Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).toLocalDate().toString()

    /** "Sun, 06 Nov 1994 08:49:37 GMT" as an HTTP Date header carries it. */
    fun parseHttpDate(value: String): Long? = runCatching {
        ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull()
}

/**
 * One HTTPS connection from the app itself, the way the web view and the download list make them: the phone's own list of
 * trusted authorities, the host name checked, the phone's clock compared with the server's. yt-dlp has its own copy of the
 * authorities, so this cannot prove a download works; it shows whether the phone's side of the connection is sound when a
 * download fails on a certificate. Sends nothing but a HEAD request for an empty page.
 */
object TlsProbe {
    private const val PORT = 443

    fun run(host: String = "www.youtube.com", timeoutMs: Int = 6_000): CheckResult =
        TlsVerdict.evaluate(observe(host, timeoutMs))

    /** [port] is only ever changed to try the probe against a server of my own. */
    fun observe(host: String, timeoutMs: Int, port: Int = PORT): TlsObservation {
        var open: Socket? = null
        return try {
            val plain = Socket()
            open = plain
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            plain.soTimeout = timeoutMs
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, port, true) as SSLSocket
            open = ssl
            // a bare SSLSocket does not look at the host name unless it is told to
            val parameters = ssl.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = parameters
            ssl.startHandshake()
            val session = ssl.session
            val certificate = session.peerCertificates.firstOrNull() as? X509Certificate
            val serverTime = runCatching { readServerTime(ssl, host) }.getOrNull()
            TlsObservation(
                host = host,
                protocol = session.protocol,
                cipherSuite = session.cipherSuite,
                issuer = certificate?.issuerX500Principal?.name,
                notAfterMs = certificate?.notAfter?.time,
                serverTimeMs = serverTime,
                deviceTimeMs = System.currentTimeMillis()
            )
        } catch (t: Throwable) {
            TlsObservation(host = host, deviceTimeMs = System.currentTimeMillis(), failure = TlsFailure.of(t))
        } finally {
            runCatching { open?.close() }
        }
    }

    private fun readServerTime(ssl: SSLSocket, host: String): Long? {
        val request = "HEAD /generate_204 HTTP/1.1\r\nHost: $host\r\nUser-Agent: CleanTube-diagnostics\r\nConnection: close\r\n\r\n"
        ssl.outputStream.write(request.toByteArray(Charsets.ISO_8859_1))
        ssl.outputStream.flush()
        val reader = ssl.inputStream.bufferedReader(Charsets.ISO_8859_1)
        repeat(40) {
            val line = reader.readLine() ?: return null
            if (line.isEmpty()) return null
            if (line.startsWith("Date:", ignoreCase = true)) return TlsVerdict.parseHttpDate(line.substring(5))
        }
        return null
    }
}
