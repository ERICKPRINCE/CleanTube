package com.example.cleantube

import android.content.Context
import com.example.cleantube.diag.Diag

/**
 * The old logging entry point, kept so the existing call sites still compile. Everything now goes to the capped, redacted
 * event log in the diag package; the Context argument is no longer needed.
 */
object DiagnosticLog {
    @Suppress("UNUSED_PARAMETER")
    fun info(context: Context, message: String) = Diag.i("app", message)

    @Suppress("UNUSED_PARAMETER")
    fun error(context: Context, message: String, error: Throwable? = null) = Diag.e("app", message, error)

    @Suppress("UNUSED_PARAMETER")
    fun read(context: Context): String = Diag.readAll()
}
