package com.example.cleantube

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import java.io.File

data class OfflineItem(
    val id: Long,
    val title: String,
    val channel: String,
    val formatLabel: String,
    val fileName: String,
    val downloadId: Long,
    val isAudioOnly: Boolean,
    var isCompleted: Boolean
)

data class StreamOption(
    val label: String,
    val url: String,
    val extension: String,
    val isAudioOnly: Boolean
)

class OfflineRepository(private val context: Context) {
    private val metadataFile = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
        "offline-items.json"
    )
    private val downloadManager = context.getSystemService(DownloadManager::class.java)

    suspend fun fetchStreamOptions(videoUrl: String): Triple<String, String, List<StreamOption>> =
        withContext(Dispatchers.IO) {
            val cleanUrl = normalizeYoutubeUrl(videoUrl)
            DiagnosticLog.info(context, "Fetching streams for normalized URL $cleanUrl")
            OkHttpDownloader.initExtractor()
            val extractor = ServiceList.YouTube.getStreamExtractor(cleanUrl)
            extractor.fetchPage()
            val streams = extractor.videoStreams
                .filter { !it.url.isNullOrBlank() && it.format?.mimeType?.contains("mp4") == true }
                .map {
                    StreamOption(
                        "${it.resolution} MP4",
                        it.url.orEmpty(),
                        "mp4",
                        false
                    )
                }
                .sortedByDescending { it.label.filter(Char::isDigit).toIntOrNull() ?: 0 }
            val audio = extractor.audioStreams
                .filter { !it.url.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate }
                ?.let { StreamOption("Audio M4A", it.url.orEmpty(), "m4a", true) }
            DiagnosticLog.info(
                context,
                "NewPipe extracted ${streams.size} video stream(s) and ${if (audio == null) 0 else 1} audio stream(s)"
            )
            Triple(
                extractor.name.orEmpty(),
                extractor.uploaderName.orEmpty(),
                (streams + listOfNotNull(audio))
            )
        }

    fun normalizeYoutubeUrl(rawUrl: String): String {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return rawUrl
        val host = uri.host.orEmpty().lowercase()
        val videoId = when {
            host.contains("youtu.be") -> uri.pathSegments.lastOrNull()
            uri.getQueryParameter("v").orEmpty().isNotBlank() -> uri.getQueryParameter("v")
            host.contains("youtube.com") && uri.pathSegments.firstOrNull() == "shorts" ->
                uri.pathSegments.getOrNull(1)
            host.contains("youtube.com") && uri.pathSegments.firstOrNull() == "embed" ->
                uri.pathSegments.getOrNull(1)
            else -> null
        }?.substringBefore("&")?.substringBefore("?")
        return if (!videoId.isNullOrBlank()) {
            "https://www.youtube.com/watch?v=${Uri.encode(videoId)}"
        } else {
            rawUrl
        }
    }

    fun enqueueDownload(title: String, channel: String, option: StreamOption): Long {
        DiagnosticLog.info(context, "Enqueueing ${option.label} download for '$title'")
        val safeName = title.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        val fileName = "$safeName.${option.extension}"
        val request = DownloadManager.Request(Uri.parse(option.url))
            .setTitle(title)
            .setDescription(option.label)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_DOWNLOADS,
                fileName
            )
        CookieManager.getInstance().getCookie(option.url)
            ?.takeIf { it.isNotBlank() }
            ?.let { request.addRequestHeader("Cookie", it) }
        OkHttpDownloader.webViewUserAgent
            .takeIf { it.isNotBlank() }
            ?.let { request.addRequestHeader("User-Agent", it) }
        request.addRequestHeader("Referer", "https://www.youtube.com/")
        val downloadId = downloadManager.enqueue(request)
        DiagnosticLog.info(context, "DownloadManager accepted download id=$downloadId")
        val items = items().toMutableList()
        items += OfflineItem(
            id = System.currentTimeMillis(),
            title = title,
            channel = channel,
            formatLabel = option.label,
            fileName = fileName,
            downloadId = downloadId,
            isAudioOnly = option.isAudioOnly,
            isCompleted = false
        )
        save(items)
        return downloadId
    }

    fun items(): List<OfflineItem> {
        if (!metadataFile.exists()) return emptyList()
        val array = JSONArray(metadataFile.readText())
        return buildList {
            for (i in 0 until array.length()) {
                val value = array.getJSONObject(i)
                add(
                    OfflineItem(
                        value.getLong("id"),
                        value.getString("title"),
                        value.getString("channel"),
                        value.getString("formatLabel"),
                        value.getString("fileName"),
                        value.getLong("downloadId"),
                        value.getBoolean("isAudioOnly"),
                        value.getBoolean("isCompleted")
                    )
                )
            }
        }
    }

    fun markCompleted(downloadId: Long) {
        val updated = items().map {
            if (it.downloadId == downloadId) it.copy(isCompleted = true) else it
        }
        save(updated)
    }

    fun delete(item: OfflineItem) {
        downloadManager.remove(item.downloadId)
        File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            item.fileName
        ).delete()
        save(items().filterNot { it.id == item.id })
    }

    fun fileFor(item: OfflineItem): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), item.fileName)

    private fun save(items: List<OfflineItem>) {
        metadataFile.parentFile?.mkdirs()
        val array = JSONArray()
        items.forEach {
            array.put(
                JSONObject().apply {
                    put("id", it.id)
                    put("title", it.title)
                    put("channel", it.channel)
                    put("formatLabel", it.formatLabel)
                    put("fileName", it.fileName)
                    put("downloadId", it.downloadId)
                    put("isAudioOnly", it.isAudioOnly)
                    put("isCompleted", it.isCompleted)
                }
            )
        }
        metadataFile.writeText(array.toString())
    }
}
