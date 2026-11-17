package com.example.cleantube

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDL.UpdateChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

enum class QualityPreset(
    val label: String,
    val formatSelector: String,
    val sortOrder: String,
    val isAudioOnly: Boolean
) {
    HD_1080("1080p Full HD (MP4)", "bv*[height<=1080]+ba[ext=m4a]/b[height<=1080]", "res:1080,vcodec:h264,acodec:m4a", false),
    HD_720("720p HD (MP4)", "bv*[height<=720]+ba[ext=m4a]/b[height<=720]", "res:720,vcodec:h264,acodec:m4a", false),
    SD_360("360p Data Saver (MP4)", "bv*[height<=360]+ba[ext=m4a]/b[height<=360]", "res:360,vcodec:h264,acodec:m4a", false),
    AUDIO("Audio Only (M4A)", "ba[ext=m4a]/ba", "abr,acodec:m4a", true)
}

data class OfflineItem(
    val id: String,
    var title: String,
    var channel: String,
    var sourceUrl: String,
    var formatLabel: String,
    var presetName: String,
    var fileName: String,
    var isAudioOnly: Boolean,
    var isCompleted: Boolean,
    var status: String,
    var errorReason: String? = null,
    var actualResolution: String? = null,
    var actualSizeMb: String? = null
)

data class DownloadProgress(val percent: Int, val label: String)

class OfflineRepository(private val context: Context) {
    private val directory = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
        "CleanTubeDownloads"
    )
    private val metadataFile = File(directory, "offline-items.json")
    val activeProgressMap = ConcurrentHashMap<String, DownloadProgress>()
    @Volatile
    var webViewUserAgent: String = ""
    private val initMutex = Mutex()
    @Volatile
    private var initialized = false

    suspend fun initialize() = withContext(Dispatchers.IO) {
        initMutex.withLock {
            if (initialized) return@withLock
            directory.mkdirs()
            YoutubeDL.getInstance().init(context.applicationContext)
            FFmpeg.getInstance().init(context.applicationContext)
            runCatching {
                YoutubeDL.getInstance().updateYoutubeDL(
                    context.applicationContext,
                    UpdateChannel._NIGHTLY
                )
            }.onSuccess {
                DiagnosticLog.info(context, "yt-dlp update completed: $it")
            }.onFailure {
                DiagnosticLog.error(context, "yt-dlp update failed; using bundled binary", it)
            }
            initialized = true
        }
    }

    suspend fun downloadWithYtDlp(
        rawUrl: String,
        pageTitle: String,
        preset: QualityPreset,
        onStateChanged: () -> Unit
    ) = withContext(Dispatchers.IO) {
        val cleanUrl = normalizeYoutubeUrl(rawUrl)
        initialize()
        val id = System.currentTimeMillis().toString()
        val extension = if (preset.isAudioOnly) "m4a" else "mp4"
        val fileName = "$id.$extension"
        val item = OfflineItem(
            id, pageTitle, "", cleanUrl, preset.label, preset.name, fileName,
            preset.isAudioOnly, false, "DOWNLOADING", null, null, null
        )
        save(items() + item)
        activeProgressMap[id] = DownloadProgress(0, "Starting...")
        onStateChanged()
        try {
            val cookieFile = exportWebViewCookies()
            val request = buildRequest(cleanUrl, File(directory, "$id.%(ext)s").absolutePath, preset, cookieFile)
            DiagnosticLog.info(context, "yt-dlp starting id=$id preset=${preset.name} url=$cleanUrl")
            try {
                YoutubeDL.getInstance().execute(request) { progress, _, line ->
                    val percent = progress.toInt().coerceIn(0, 100)
                    activeProgressMap[id] = DownloadProgress(percent, line ?: "$percent%")
                    onStateChanged()
                }
            } finally {
                cookieFile?.delete()
            }
            val output = directory.listFiles()
                ?.filter { it.name.startsWith("$id.") && it.extension != "json" }
                ?.maxByOrNull { it.lastModified() }
                ?: error("yt-dlp completed without producing a media file")
            item.fileName = output.name
            val mediaInfo = readMediaInfo(output, preset)
            item.actualResolution = mediaInfo.first
            item.actualSizeMb = mediaInfo.second
            item.status = "COMPLETED"
            item.isCompleted = true
            item.errorReason = null
            save(items().map { if (it.id == id) item else it })
            DiagnosticLog.info(context, "yt-dlp completed id=$id file=${output.name}")
        } catch (error: Exception) {
            item.status = "FAILED"
            item.errorReason = error.message?.take(140) ?: "Download failed"
            save(items().map { if (it.id == id) item else it })
            DiagnosticLog.error(context, "yt-dlp failed id=$id", error)
            throw error
        } finally {
            activeProgressMap.remove(id)
            onStateChanged()
        }
    }

    fun items(): List<OfflineItem> {
        if (!metadataFile.exists()) return emptyList()
        val array = JSONArray(metadataFile.readText())
        return buildList {
            for (i in 0 until array.length()) {
                val value = array.getJSONObject(i)
                add(
                    OfflineItem(
                        value.getString("id"),
                        value.optString("title", "Untitled"),
                        value.optString("channel"),
                        value.optString("sourceUrl"),
                        value.optString("formatLabel"),
                        value.optString("presetName"),
                        value.getString("fileName"),
                        value.optBoolean("isAudioOnly"),
                        value.optBoolean("isCompleted"),
                        value.optString("status", if (value.optBoolean("isCompleted")) "COMPLETED" else "FAILED"),
                        value.optString("errorReason").ifBlank { null },
                        value.optString("actualResolution").ifBlank { null },
                        value.optString("actualSizeMb").ifBlank { null }
                    )
                )
            }
        }
    }

    fun delete(item: OfflineItem) {
        File(directory, item.fileName).delete()
        save(items().filterNot { it.id == item.id })
    }

    fun fileFor(item: OfflineItem): File = File(directory, item.fileName)

    private fun buildRequest(
        cleanUrl: String,
        outputTemplate: String,
        preset: QualityPreset,
        cookieFile: File?
    ) = YoutubeDLRequest(cleanUrl).apply {
        addOption("--no-playlist")
        addOption("--no-check-certificates")
        addOption("-o", outputTemplate)
        addOption("-f", preset.formatSelector)
        addOption("-S", preset.sortOrder)
        if (preset.isAudioOnly) addOption("-x").addOption("--audio-format", "m4a")
        else addOption("--merge-output-format", "mp4")
        cookieFile?.takeIf(File::exists)?.let { addOption("--cookies", it.absolutePath) }
        webViewUserAgent.takeIf { it.isNotBlank() }?.let { addOption("--user-agent", it) }
    }

    private fun readMediaInfo(file: File, preset: QualityPreset): Pair<String, String> {
        val sizeMb = String.format(java.util.Locale.US, "%.1f MB", file.length() / (1024.0 * 1024.0))
        if (preset.isAudioOnly) return "Audio (M4A)" to sizeMb
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (width.isNullOrBlank() || height.isNullOrBlank()) "Unknown" to sizeMb
            else "$width x $height" to sizeMb
        } finally {
            retriever.release()
        }
    }

    private fun exportWebViewCookies(): File? {
        val raw = CookieManager.getInstance().getCookie("https://www.youtube.com")
            ?: return null
        val file = File(context.cacheDir, "yt-session-cookies.txt")
        file.bufferedWriter().use { writer ->
            writer.appendLine("# Netscape HTTP Cookie File")
            raw.split(';').map(String::trim).filter { it.contains('=') }.forEach { pair ->
                val separator = pair.indexOf('=')
                val name = pair.substring(0, separator)
                val value = pair.substring(separator + 1)
                writer.appendLine(".youtube.com	TRUE	/	TRUE	2147483647	$name	$value")
            }
        }
        return file
    }

    fun normalizeYoutubeUrl(rawUrl: String): String {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return rawUrl
        val host = uri.host.orEmpty().lowercase()
        val id = when {
            host.contains("youtu.be") -> uri.pathSegments.lastOrNull()
            uri.getQueryParameter("v").orEmpty().isNotBlank() -> uri.getQueryParameter("v")
            uri.pathSegments.firstOrNull() in listOf("shorts", "embed") ->
                uri.pathSegments.getOrNull(1)
            else -> null
        }
        return if (!id.isNullOrBlank()) "https://www.youtube.com/watch?v=${Uri.encode(id)}" else rawUrl
    }

    private fun save(values: List<OfflineItem>) {
        directory.mkdirs()
        val array = JSONArray()
        values.forEach { item ->
            array.put(JSONObject().apply {
                put("id", item.id)
                put("title", item.title)
                put("channel", item.channel)
                put("sourceUrl", item.sourceUrl)
                put("formatLabel", item.formatLabel)
                put("presetName", item.presetName)
                put("fileName", item.fileName)
                put("isAudioOnly", item.isAudioOnly)
                put("isCompleted", item.isCompleted)
                put("status", item.status)
                put("errorReason", item.errorReason)
                put("actualResolution", item.actualResolution)
                put("actualSizeMb", item.actualSizeMb)
            })
        }
        metadataFile.writeText(array.toString())
    }
}
