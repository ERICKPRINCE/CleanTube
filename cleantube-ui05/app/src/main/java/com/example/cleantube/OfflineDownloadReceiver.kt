package com.example.cleantube

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.DownloadManager

class OfflineDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "android.intent.action.DOWNLOAD_COMPLETE") {
            val id = intent.getLongExtra("extra_download_id", -1L)
            DiagnosticLog.info(context, "DownloadManager completed broadcast id=$id")
            if (id >= 0) {
                val manager = context.getSystemService(DownloadManager::class.java)
                manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val status = cursor.getInt(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                        )
                        val reason = cursor.getInt(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                        )
                        val uri = cursor.getString(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
                        )
                        DiagnosticLog.info(
                            context,
                            "DownloadManager result id=$id status=$status reason=$reason uri=$uri"
                        )
                        DiagnosticLog.info(
                            context,
                            "Legacy DownloadManager broadcast ignored; yt-dlp owns offline downloads"
                        )
                    }
                }
            }
        }
    }
}
