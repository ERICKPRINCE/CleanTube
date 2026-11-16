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
    private val webViewUserAgent: String
) : Downloader() {
    override fun execute(request: Request): Response {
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
        client.newCall(builder.build()).execute().use { response ->
            return Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                response.body?.string().orEmpty(),
                response.request.url.toString()
            )
        }
    }

    companion object {
        @Volatile
        var webViewUserAgent: String = ""

        fun initExtractor() {
            val client = OkHttpClient.Builder()
                .callTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
            NewPipe.init(OkHttpDownloader(client, webViewUserAgent))
        }
    }
}
