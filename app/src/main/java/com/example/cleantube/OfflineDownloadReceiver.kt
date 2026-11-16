package com.example.cleantube

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class OfflineDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "android.intent.action.DOWNLOAD_COMPLETE") {
            val id = intent.getLongExtra("extra_download_id", -1L)
            DiagnosticLog.info(context, "DownloadManager completed broadcast id=$id")
            id.takeIf { it >= 0 }?.let { OfflineRepository(context).markCompleted(it) }
        }
    }
}
