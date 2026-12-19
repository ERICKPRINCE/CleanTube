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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
    var actualSizeMb: String? = null,
    var progressPercent: Int? = null,
    var downloadedBytes: Long? = null,
    var totalBytes: Long? = null
)

class OfflineRepository private constructor(private val context: Context) {
    private val directory = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
        "CleanTubeDownloads"
    )
    private val metadataFile = File(directory, "offline-items.json")
    private val lock = Any()
    private val controls = ConcurrentHashMap<String, DownloadControl>()
    private val _items = MutableStateFlow<List<OfflineItem>>(emptyList())
    val itemsFlow = _items.asStateFlow()
    private val _downloadProgress = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloadProgress = _downloadProgress.asStateFlow()
    @Volatile
    var webViewUserAgent: String = ""
    private val initMutex = Mutex()
    @Volatile
    private var initialized = false

    suspend fun initialize() = withContext(Dispatchers.IO) {
        initMutex.withLock {
            if (initialized) return@withLock
            directory.mkdirs()
            recoverInterruptedItems()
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

    suspend fun enqueueDownload(rawUrl: String, pageTitle: String, preset: QualityPreset): OfflineItem =
        withContext(Dispatchers.IO) {
            initialize()
            val id = "${System.currentTimeMillis()}-${System.nanoTime()}"
            val item = OfflineItem(
                id = id,
                title = pageTitle,
                channel = "",
                sourceUrl = normalizeYoutubeUrl(rawUrl),
                formatLabel = preset.label,
                presetName = preset.name,
                fileName = "$id.${if (preset.isAudioOnly) "m4a" else "mp4"}",
                isAudioOnly = preset.isAudioOnly,
                isCompleted = false,
                status = "QUEUED"
            )
            synchronized(lock) {
                save(itemsLocked() + item)
                publishItemsLocked()
            }
            item
        }

    suspend fun resumeDownload(id: String) = withContext(Dispatchers.IO) {
        controls.remove(id)
        updateItem(id) {
            it.status = "DOWNLOADING"
            it.errorReason = null
        }
    }

    suspend fun downloadItem(id: String) = withContext(Dispatchers.IO) {
        val item = items().firstOrNull { it.id == id } ?: run {
            controls.remove(id)
            return@withContext
        }
        val preset = QualityPreset.values().firstOrNull { it.name == item.presetName }
            ?: run {
                updateItem(id) {
                    it.status = "FAILED"
                    it.errorReason = "Unknown download format"
                }
                return@withContext
            }
        val parser = DownloadProgressParser()
        var cookieFile: File? = null
        try {
            _downloadProgress.update { it + (id to DownloadProgress.starting()) }
            updateItem(id) {
                it.status = "DOWNLOADING"
                it.errorReason = null
            }
            cookieFile = exportWebViewCookies()
            val request = buildRequest(
                item.sourceUrl,
                File(directory, "$id.%(ext)s").absolutePath,
                preset,
                cookieFile
            )
            DiagnosticLog.info(context, "yt-dlp starting id=$id preset=${preset.name} url=${item.sourceUrl}")
            YoutubeDL.getInstance().execute(request, id) { percent, etaSeconds, line ->
                if (controls.containsKey(id)) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
                } else {
                    val progress = parser.parse(percent, etaSeconds, line.orEmpty())
                    _downloadProgress.update { it + (id to progress) }
                }
            }
            when (controls.remove(id)) {
                DownloadControl.PAUSE -> markPaused(id)
                DownloadControl.CANCEL -> removeDownload(id)
                else -> {
                    val output = directory.listFiles()
                        ?.filter { it.name.startsWith("$id.") && !it.name.endsWith(".part") }
                        ?.maxByOrNull { it.lastModified() }
                        ?: error("yt-dlp completed without producing a media file")
                    val mediaInfo = readMediaInfo(output, preset)
                    synchronized(lock) {
                        when (controls.remove(id)) {
                            DownloadControl.PAUSE -> markPaused(id)
                            DownloadControl.CANCEL -> removeDownload(id)
                            else -> updateItem(id) {
                                it.fileName = output.name
                                it.actualResolution = mediaInfo.first
                                it.actualSizeMb = mediaInfo.second
                                it.status = "COMPLETED"
                                it.isCompleted = true
                                it.progressPercent = 100
                                it.downloadedBytes = output.length()
                                it.totalBytes = output.length()
                                it.errorReason = null
                            }
                        }
                    }
                    DiagnosticLog.info(context, "yt-dlp completed id=$id file=${output.name}")
                }
            }
        } catch (error: Exception) {
            when (controls.remove(id)) {
                DownloadControl.PAUSE -> markPaused(id)
                DownloadControl.CANCEL -> removeDownload(id)
                else -> {
                    updateItem(id) {
                        it.status = "FAILED"
                        it.errorReason = error.message?.take(140) ?: "Download failed"
                    }
                    DiagnosticLog.error(context, "yt-dlp failed id=$id", error)
                }
            }
        } finally {
            cookieFile?.delete()
            _downloadProgress.update { it - id }
        }
    }

    fun pauseDownload(id: String) {
        synchronized(lock) {
            val item = itemsLocked().firstOrNull { it.id == id } ?: return
            if (item.status != "DOWNLOADING") return
            controls[id] = DownloadControl.PAUSE
        }
        runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
    }

    suspend fun cancelDownload(id: String) = withContext(Dispatchers.IO) {
        val active = synchronized(lock) {
            val item = itemsLocked().firstOrNull { it.id == id } ?: return@withContext
            if (item.status == "COMPLETED") {
                removeDownload(id)
                return@withContext
            }
            if (_downloadProgress.value.containsKey(id)) {
                controls[id] = DownloadControl.CANCEL
                true
            } else {
                removeDownload(id)
                false
            }
        }
        if (active) runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
    }

    private fun markPaused(id: String) {
        val progress = _downloadProgress.value[id]
        updateItem(id) {
            it.status = "PAUSED"
            progress?.let { value ->
                it.progressPercent = value.percent
                it.downloadedBytes = value.downloadedBytes
                it.totalBytes = value.totalBytes
            }
        }
    }

    private fun removeDownload(id: String) {
        synchronized(lock) {
            directory.listFiles()?.filter { it.name.startsWith("$id.") }?.forEach(File::delete)
            save(itemsLocked().filterNot { it.id == id })
            controls.remove(id)
            _downloadProgress.update { it - id }
            publishItemsLocked()
        }
    }

    fun items(): List<OfflineItem> {
        return synchronized(lock) { itemsLocked() }
    }

    private fun itemsLocked(): List<OfflineItem> {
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
                        value.optString("actualSizeMb").ifBlank { null },
                        value.optInt("progressPercent", -1).takeIf { it >= 0 },
                        value.optLong("downloadedBytes", -1L).takeIf { it >= 0L },
                        value.optLong("totalBytes", -1L).takeIf { it >= 0L }
                    )
                )
            }
        }
    }

    fun delete(item: OfflineItem) {
        synchronized(lock) {
            directory.listFiles()?.filter { it.name.startsWith("${item.id}.") }?.forEach(File::delete)
            save(itemsLocked().filterNot { it.id == item.id })
            publishItemsLocked()
        }
    }

    private fun updateItem(id: String, update: (OfflineItem) -> Unit) {
        synchronized(lock) {
            val values = itemsLocked().toMutableList()
            val item = values.firstOrNull { it.id == id } ?: return
            update(item)
            save(values)
            publishItemsLocked()
        }
    }

    private fun publishItemsLocked() {
        _items.value = itemsLocked().map(OfflineItem::copy)
    }

    private fun recoverInterruptedItems() {
        synchronized(lock) {
            val values = itemsLocked().toMutableList()
            var changed = false
            values.forEach { item ->
                if (item.status == "DOWNLOADING" || item.status == "QUEUED") {
                    item.status = "PAUSED"
                    item.errorReason = null
                    changed = true
                }
            }
            if (changed) save(values)
            publishItemsLocked()
        }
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
        // YouTube's n challenge needs a JavaScript engine (the library supplies one) and the solver scripts it runs; a yt-dlp
        // that does not carry the scripts fetches them from GitHub, one that does ignores this
        addOption("--remote-components", "ejs:github")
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
                put("progressPercent", item.progressPercent)
                put("downloadedBytes", item.downloadedBytes)
                put("totalBytes", item.totalBytes)
            })
        }
        metadataFile.writeText(array.toString())
    }

    companion object {
        @Volatile
        private var instance: OfflineRepository? = null

        fun getInstance(context: Context): OfflineRepository = instance ?: synchronized(this) {
            instance ?: OfflineRepository(context.applicationContext).also { instance = it }
        }
    }
}
