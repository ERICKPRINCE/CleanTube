package com.example.cleantube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import com.example.cleantube.diag.Diag
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thumbnails for finished videos: one frame of the video file, made on a background thread and kept in the app's cache folder
 * (and, for a short while, in memory). The library file is never touched. A thumbnail that cannot be made is remembered for the
 * rest of the process, so a bad file is tried once, not on every redraw.
 */
object ThumbnailStore {
    class Stats(val files: Int, val bytes: Long, val generated: Int, val failures: Int, val recentFailures: List<String>)

    private const val FOLDER = "thumbs"
    private const val WIDTH = 320

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "thumbs").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val pending = HashSet<String>()
    private val failedIds = HashSet<String>()
    private val recent = ArrayList<String>()
    private val generatedCount = AtomicInteger()
    private val failureCount = AtomicInteger()

    /** Debug tool: the next thumbnail that has to be made fails on purpose. */
    @Volatile
    var failNext = false

    /** Called on the main thread after a thumbnail has been made, so the screen can redraw. */
    @Volatile
    var listener: (() -> Unit)? = null

    fun cached(id: String): Bitmap? = memory.get(id)

    fun request(context: Context, file: File, id: String) {
        synchronized(pending) {
            if (id in pending || id in failedIds) return
            pending.add(id)
        }
        val appContext = context.applicationContext
        executor.execute {
            val started = SystemClock.elapsedRealtime()
            try {
                val stored = fromDisk(appContext, id)
                val bitmap = stored ?: generate(appContext, file, id)
                memory.put(id, bitmap)
                if (stored == null) {
                    generatedCount.incrementAndGet()
                    Diag.i("ui", "thumb id=${id.take(8)} ok ms=${SystemClock.elapsedRealtime() - started}")
                }
                main.post { listener?.invoke() }
            } catch (t: Throwable) {
                failureCount.incrementAndGet()
                synchronized(pending) { failedIds.add(id) }
                val reason = "${id.take(8)}: ${t.javaClass.simpleName} ${t.message.orEmpty()}".trim()
                synchronized(recent) {
                    recent.add(reason)
                    while (recent.size > 5) recent.removeAt(0)
                }
                Diag.w("ui", "thumb id=${id.take(8)} failed: ${t.javaClass.simpleName} ${t.message.orEmpty()}")
            } finally {
                synchronized(pending) { pending.remove(id) }
            }
        }
    }

    private fun folder(context: Context): File = File(context.cacheDir, FOLDER).apply { mkdirs() }

    private fun fromDisk(context: Context, id: String): Bitmap? {
        val file = File(folder(context), "$id.jpg")
        if (!file.isFile) return null
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
        if (bitmap == null) file.delete()
        return bitmap
    }

    private fun generate(context: Context, video: File, id: String): Bitmap {
        if (failNext) {
            failNext = false
            throw IllegalStateException("failure requested from Logs")
        }
        if (!video.isFile) throw IllegalStateException("the video file is missing")
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(video.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val atUs = minOf(durationMs / 10, 10_000L) * 1000L
            val frame = retriever.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: throw IllegalStateException("no frame could be read")
            val height = maxOf(1, frame.height * WIDTH / maxOf(1, frame.width))
            val scaled = Bitmap.createScaledBitmap(frame, WIDTH, height, true)
            if (scaled !== frame) frame.recycle()
            val target = File(folder(context), "$id.jpg")
            val temp = File(folder(context), "$id.tmp")
            FileOutputStream(temp).use { scaled.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (!temp.renameTo(target)) temp.delete()
            return scaled
        } finally {
            retriever.release()
        }
    }

    /** Removes thumbnails of items that are no longer in the library. Runs on the background thread. */
    fun prune(context: Context, liveIds: Set<String>) {
        val appContext = context.applicationContext
        executor.execute {
            try {
                val files = folder(appContext).listFiles() ?: return@execute
                for (file in files) {
                    val id = file.name.substringBeforeLast('.')
                    if (id !in liveIds) {
                        file.delete()
                        memory.remove(id)
                    }
                }
            } catch (t: Throwable) {
                Diag.w("ui", "thumb prune failed: ${t.javaClass.simpleName}")
            }
        }
    }

    fun exists(context: Context, id: String): Boolean = File(folder(context), "$id.jpg").isFile

    fun stats(context: Context): Stats {
        val files = folder(context).listFiles()?.filter { it.isFile } ?: emptyList()
        val recentCopy = synchronized(recent) { ArrayList(recent) }
        return Stats(files.size, files.sumOf { it.length() }, generatedCount.get(), failureCount.get(), recentCopy)
    }

    fun clear(context: Context): String {
        val files = folder(context).listFiles()?.filter { it.isFile } ?: emptyList()
        val bytes = files.sumOf { it.length() }
        files.forEach { it.delete() }
        memory.evictAll()
        synchronized(pending) { failedIds.clear() }
        return "Deleted ${files.size} thumbnails (${bytes / 1024} KB)."
    }
}
