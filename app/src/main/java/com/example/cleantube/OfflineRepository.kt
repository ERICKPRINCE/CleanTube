package com.example.cleantube

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.os.SystemClock
import android.webkit.CookieManager
import com.example.cleantube.diag.Counters
import com.example.cleantube.diag.Diag
import com.example.cleantube.diag.DiagInfo
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

    /**
     * Starts the download engine. It only works on files on the phone: yt-dlp is no longer updated here, so a download never
     * waits for the network before it starts (the update is a button in Logs, see EngineUpdater).
     */
    suspend fun initialize() = withContext(Dispatchers.IO) {
        if (initialized) return@withContext
        val asked = SystemClock.elapsedRealtime()
        initMutex.withLock {
            if (initialized) {
                val waited = SystemClock.elapsedRealtime() - asked
                if (waited >= 200) Diag.i("engine", "a request waited $waited ms for yt-dlp to finish starting")
                return@withLock
            }
            val started = SystemClock.elapsedRealtime()
            directory.mkdirs()
            recoverInterruptedItems()
            try {
                YoutubeDL.getInstance().init(context.applicationContext)
                FFmpeg.getInstance().init(context.applicationContext)
            } catch (error: Throwable) {
                Diag.e("engine", "yt-dlp could not start (after ${SystemClock.elapsedRealtime() - started} ms)", error)
                throw error
            }
            initialized = true
            val took = SystemClock.elapsedRealtime() - started
            val version = EngineFiles.readVersion(EngineFiles.ytDlpFile(context.applicationContext.noBackupFilesDir))
            Diag.i("engine", EngineLog.ready(version, took))
        }
    }

    /** An update replaces the yt-dlp file, so a download that is about to start waits until the update has finished (at most a minute). */
    private suspend fun awaitEngineUpdate(id: String) {
        if (!EngineUpdater.isRunning) return
        val started = SystemClock.elapsedRealtime()
        Diag.i("engine", "id=$id: waiting for the yt-dlp update to finish before starting")
        while (EngineUpdater.isRunning && SystemClock.elapsedRealtime() - started < 60_000) delay(250)
        Diag.i("engine", "id=$id: waited ${SystemClock.elapsedRealtime() - started} ms for the update")
    }

    /** Null when the address is not a single YouTube video; the reason is in the log, and the screen has already told the person. */
    suspend fun enqueueDownload(rawUrl: String, pageTitle: String, preset: QualityPreset): OfflineItem? =
        withContext(Dispatchers.IO) {
            val verdict = DownloadUrl.check(rawUrl)
            logUrlVerdict("queue", verdict)
            val cleanUrl = verdict.url ?: return@withContext null
            initialize()
            val id = "${System.currentTimeMillis()}-${System.nanoTime()}"
            val item = OfflineItem(
                id = id,
                title = pageTitle,
                channel = "",
                sourceUrl = cleanUrl,
                formatLabel = preset.label,
                presetName = preset.name,
                fileName = "$id.${if (preset.isAudioOnly) "m4a" else "mp4"}",
                isAudioOnly = preset.isAudioOnly,
                isCompleted = false,
                status = "QUEUED"
            )
            // checked under the same lock that adds the entry, so two taps in quick succession cannot both get in
            val duplicate = synchronized(lock) {
                val existing = itemsLocked()
                QueueRules.openDuplicate(existing, cleanUrl, preset.name) ?: run {
                    save(existing + item)
                    publishItemsLocked()
                    null
                }
            }
            if (duplicate != null) {
                Diag.w("download", "refused (queue): ${QueueRules.logLine(duplicate)}")
                Counters.inc("download.refused.duplicate")
                return@withContext null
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
        // the library file can be edited or damaged, so the address is checked again before yt-dlp sees it
        val verdict = DownloadUrl.check(item.sourceUrl)
        logUrlVerdict("start", verdict)
        val cleanUrl = verdict.url ?: run {
            updateItem(id) {
                it.status = "FAILED"
                it.errorReason = verdict.reason.take(140)
            }
            controls.remove(id)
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
            awaitEngineUpdate(id)
            cookieFile = exportWebViewCookies()
            val options = DownloadOptions.build(
                outputTemplate = File(directory, "$id.%(ext)s").absolutePath,
                preset = preset,
                cookieFile = cookieFile?.takeIf(File::exists)?.absolutePath,
                userAgent = webViewUserAgent
            )
            val request = buildRequest(cleanUrl, options)
            DiagnosticLog.info(context, "yt-dlp starting id=$id preset=${preset.name} url=$cleanUrl")
            Diag.i("download", "id=$id: yt-dlp options ${DownloadOptions.describe(options)}")
            YoutubeDL.getInstance().execute(request, id) { percent, etaSeconds, line ->
                if (controls.containsKey(id)) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
                } else {
                    val progress = parser.parse(percent, etaSeconds, line.orEmpty())
                    parser.takeNewSample()?.let { Diag.i("download", "progress line without a total size: $it") }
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
                    val mediaInfo = readMediaInfoOrUnknown(output, preset)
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
                    DiagnosticLog.info(context, "yt-dlp completed id=$id file=${output.name} (${mediaInfo.first}, ${mediaInfo.second})")
                }
            }
        } catch (cancelled: CancellationException) {
            // The service was stopped while this download waited to start (an engine update, a stop from Logs, Android reclaiming the
            // service). The item is kept so it can be resumed, and the cancellation goes on.
            when (controls.remove(id)) {
                DownloadControl.CANCEL -> removeDownload(id)
                else -> markPaused(id)
            }
            Diag.i("download", "id=$id: stopped with the service before it finished; kept as Paused")
            throw cancelled
        } catch (error: Throwable) {
            when (controls.remove(id)) {
                DownloadControl.PAUSE -> markPaused(id)
                DownloadControl.CANCEL -> removeDownload(id)
                else -> {
                    // the card gets one plain sentence; yt-dlp's own text goes to the log, redacted and cut short
                    val report = DownloadErrors.classify(error.message, item.title)
                    updateItem(id) {
                        it.status = "FAILED"
                        it.errorReason = report.plain
                    }
                    Counters.inc("download.failed.${report.kind.key}")
                    Diag.e("download", DownloadErrors.logLine(id, report))
                    DiagnosticLog.error(context, "yt-dlp failed id=$id", error)
                    if (report.kind == DownloadFailure.CERTIFICATE) logCertificateProblem(id)
                }
            }
        } finally {
            cookieFile?.delete()
            _downloadProgress.update { it - id }
            runCatching {
                val stats = parser.stats()
                if (stats.lines > 0) Diag.i("download", "id=$id: ${stats.summary()}")
            }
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

    /** A certificate failure is usually the network's doing (a VPN, a proxy, a sign-in page), so the log says which one was in use. */
    private fun logCertificateProblem(id: String) {
        runCatching {
            val network = DiagInfo.networkState(context)
            Diag.e(
                "download",
                "id=$id: yt-dlp could not verify a certificate; network ${network.kind}, validated ${network.validated}, " +
                    "VPN ${network.vpn}. The HTTPS to YouTube line under Run checks shows the phone's own view of the same connection"
            )
        }
    }

    /**
     * The options come from [DownloadOptions], which has no certificate bypass (removed in M05); a download that fails on a
     * certificate is reported by the failure handler in the download function.
     */
    private fun buildRequest(cleanUrl: String, options: List<YtDlpOption>) = YoutubeDLRequest(cleanUrl).apply {
        options.forEach { option ->
            val value = option.value
            if (value == null) addOption(option.name) else addOption(option.name, value)
        }
    }

    /** Every address that is accepted or refused is logged with the reason; the log never holds the text that was refused. */
    private fun logUrlVerdict(where: String, verdict: UrlVerdict) {
        if (verdict.accepted) Diag.i("download", "address accepted ($where): ${verdict.reason}")
        else Diag.w("download", "address refused ($where): ${verdict.reason}")
    }

    private fun readMediaInfo(file: File, preset: QualityPreset): Pair<String, String> {
        val sizeMb = sizeText(file)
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

    /** The picture size is a nicety for the card: a file yt-dlp finished is not failed because Android could not read its header. */
    private fun readMediaInfoOrUnknown(file: File, preset: QualityPreset): Pair<String, String> =
        try {
            readMediaInfo(file, preset)
        } catch (error: Exception) {
            Diag.w("download", "could not read the picture size of a finished file; the card shows Unknown", error)
            Counters.inc("download.mediainfo.failed")
            "Unknown" to sizeText(file)
        }

    private fun sizeText(file: File): String = String.format(java.util.Locale.US, "%.1f MB", file.length() / (1024.0 * 1024.0))

    /**
     * The download service's last resort. [downloadItem] handles every failure it expects, so anything that reaches the service is a
     * bug or a rare Android error. The item ends as Failed instead of staying Downloading; the service logs the exception itself.
     */
    fun failAfterCrash(id: String, error: Throwable) {
        controls.remove(id)
        _downloadProgress.update { it - id }
        Counters.inc("download.failed.${DownloadFailure.INTERNAL.key}")
        runCatching {
            updateItem(id) {
                if (it.status == "DOWNLOADING" || it.status == "QUEUED") {
                    it.status = "FAILED"
                    it.errorReason = DownloadFailure.INTERNAL.plain
                }
            }
        }.onFailure { Diag.e("download", "id=$id: could not mark the item as failed (${error.javaClass.simpleName} came first)", it) }
    }

    /** Items that were waiting behind the running download when the service went away: Paused now (resumable), not Queued until the next launch. */
    fun pauseWaiting(ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val values = itemsLocked().toMutableList()
            var changed = false
            values.forEach {
                if (it.id in ids && it.status == "QUEUED") {
                    it.status = "PAUSED"
                    changed = true
                }
            }
            if (changed) {
                save(values)
                publishItemsLocked()
            }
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
