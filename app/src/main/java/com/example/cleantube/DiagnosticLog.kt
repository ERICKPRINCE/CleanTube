package com.example.cleantube

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DiagnosticLog {
    private const val tag = "CleanTube"
    private const val fileName = "cleantube-diagnostics.log"
    private val lock = Any()

    fun info(context: Context, message: String) = write(context, Log.INFO, "INFO", message, null)

    fun error(context: Context, message: String, error: Throwable? = null) =
        write(context, Log.ERROR, "ERROR", message, error)

    fun file(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, fileName)

    fun read(context: Context): String =
        synchronized(lock) {
            file(context).takeIf(File::exists)?.readText().orEmpty()
        }

    private fun write(
        context: Context,
        priority: Int,
        level: String,
        message: String,
        error: Throwable?
    ) {
        val suffix = error?.let { " | ${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
        val line = "${timestamp()} [$level] $message$suffix"
        Log.println(priority, tag, line)
        synchronized(lock) {
            runCatching {
                file(context).apply {
                    parentFile?.mkdirs()
                    appendText("$line\n")
                }
            }.onFailure {
                Log.e(tag, "Unable to write diagnostics file", it)
            }
        }
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
}
