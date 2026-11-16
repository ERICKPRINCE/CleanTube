package com.example.cleantube

import android.webkit.CookieManager
import okhttp3.OkHttpClient
import okhttp3.Request as OkHttpRequest
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import java.util.concurrent.TimeUnit

class OkHttpDownloader private constructor(
    private val client: OkHttpClient,
    private val webViewUserAgent: String,
    private val appContext: android.content.Context
) : Downloader() {
    override fun execute(request: Request): Response {
        DiagnosticLog.info(
            appContext,
            "HTTP ${request.httpMethod()} ${request.url()}"
        )
        val builder = OkHttpRequest.Builder().url(request.url())
        request.headers().forEach { (name, values) ->
            values.forEach { builder.addHeader(name, it) }
        }
        val cookies = CookieManager.getInstance().getCookie(request.url())
        if (!cookies.isNullOrBlank() && request.headers().keys.none { it.equals("Cookie", true) }) {
            builder.header("Cookie", cookies)
        }
        if (webViewUserAgent.isNotBlank() &&
            request.headers().keys.none { it.equals("User-Agent", true) }
        ) {
            builder.header("User-Agent", webViewUserAgent)
        }
        val body = request.dataToSend()?.let {
            okhttp3.RequestBody.create(null, it)
        }
        if (request.httpMethod() == "POST") {
            builder.post(body ?: okhttp3.RequestBody.create(null, ByteArray(0)))
        } else {
            builder.get()
        }
        return try {
            client.newCall(builder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                DiagnosticLog.info(
                    appContext,
                    "HTTP response ${response.code} ${response.message}; body=${body.length} chars"
                )
                Response(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    body,
                    response.request.url.toString()
                )
            }
        } catch (error: Exception) {
            DiagnosticLog.error(appContext, "HTTP request failed: ${request.url()}", error)
            throw error
        }
    }

    companion object {
        @Volatile
        var webViewUserAgent: String = ""
        @Volatile
        var appContext: android.content.Context? = null

        fun initExtractor() {
            val client = OkHttpClient.Builder()
                .callTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
            val context = appContext ?: return
            NewPipe.init(OkHttpDownloader(client, webViewUserAgent, context))
        }
    }
}
