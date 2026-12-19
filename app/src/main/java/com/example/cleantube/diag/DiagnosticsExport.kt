package com.example.cleantube.diag

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Gets the report out of the app, two ways that need no developer options and no extra permission:
 * share it (the file goes to the cache folder and is handed to the share sheet through a FileProvider) or save it to
 * Downloads/CleanTube (MediaStore, Android 10 and later).
 */
object DiagnosticsExport {
    private const val SHARE_DIR = "diag-share"

    fun fileName(context: Context): String {
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(ZonedDateTime.now(ZoneId.systemDefault()))
        return "cleantube-report-${DiagInfo.versionName(context)}-$stamp.txt"
    }

    /** Writes the report into the cache folder (older shared reports are removed) and returns the content URI for it. */
    fun prepareShare(context: Context, text: String): Uri {
        val dir = File(context.cacheDir, SHARE_DIR)
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, fileName(context))
        file.writeText(text, Charsets.UTF_8)
        return FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
    }

    fun launchShare(activity: Activity, uri: Uri, title: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "CleanTube report ${DiagInfo.versionName(activity)}")
            clipData = ClipData.newRawUri("CleanTube report", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(send, title))
    }

    /** Saves the report and returns where it went, in words the user can find it by. Call from a background thread. */
    fun saveToDownloads(context: Context, text: String): String {
        val name = fileName(context)
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CleanTube")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Android refused to create the file in Downloads")
            try {
                val stream = resolver.openOutputStream(uri) ?: throw IOException("could not open the new file")
                stream.use { it.write(bytes) }
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            } catch (t: Throwable) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Throwable) {
                }
                throw t
            }
            return "Downloads/CleanTube/$name"
        }
        // Android 9 and older: no storage permission is asked for, so the file goes to the app's own Download folder.
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("no external storage")
        dir.mkdirs()
        File(dir, name).writeBytes(bytes)
        return "Android/data/${context.packageName}/files/Download/$name"
    }
}
