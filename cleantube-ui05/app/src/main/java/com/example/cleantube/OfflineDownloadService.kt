package com.example.cleantube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.cleantube.diag.Diag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque

class OfflineDownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = ArrayDeque<String>()
    private lateinit var repository: OfflineRepository
    private var activeItemId: String? = null
    private var workerRunning = false
    private var foregroundStarted = false
    private var lastProgressNotificationAt = 0L
    private var pendingProgressNotification: Job? = null

    override fun onCreate() {
        super.onCreate()
        Diag.i("service", "download service created")
        repository = OfflineRepository.getInstance(this)
        createNotificationChannel()
        serviceScope.launch {
            repository.downloadProgress.collect { scheduleProgressNotificationUpdate() }
        }
        serviceScope.launch {
            repository.itemsFlow.collect { updateNotification() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Diag.i(
            "service",
            "download service start command action=${intent?.action} item=${intent?.getStringExtra(EXTRA_ITEM_ID)} " +
                "startId=$startId queued=${queue.size} active=$activeItemId"
        )
        startForegroundNow(buildNotification())
        val action = intent?.action
        val itemId = intent?.getStringExtra(EXTRA_ITEM_ID)
        when (action) {
            ACTION_PAUSE -> itemId?.let(repository::pauseDownload)
            ACTION_CANCEL -> itemId?.let { id ->
                queue.remove(id)
                serviceScope.launch { repository.cancelDownload(id); startNext() }
            }
            ACTION_RESUME -> itemId?.let { id ->
                serviceScope.launch {
                    repository.initialize()
                    repository.resumeDownload(id)
                    queue.addLast(id)
                    startNext()
                }
            }
            ACTION_ENQUEUE -> {
                val url = intent.getStringExtra(EXTRA_URL).orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                val presetName = intent.getStringExtra(EXTRA_PRESET).orEmpty()
                serviceScope.launch {
                    repository.initialize()
                    val preset = QualityPreset.values().firstOrNull { it.name == presetName }
                    if (url.isNotBlank() && preset != null) {
                        val item = repository.enqueueDownload(url, title, preset)
                        queue.addLast(item.id)
                        startNext()
                    } else {
                        stopIfIdle()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Diag.i("service", "download service destroyed (active=$activeItemId, queued=${queue.size})")
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Diag.w("service", "download service timed out (startId=$startId, fgsType=$fgsType, active=$activeItemId): pausing it")
        activeItemId?.let(repository::pauseDownload)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        stopSelf(startId)
    }

    private fun startNext() {
        if (workerRunning) return
        val nextId = queue.pollFirst() ?: run {
            stopIfIdle()
            return
        }
        workerRunning = true
        activeItemId = nextId
        serviceScope.launch {
            withContext(Dispatchers.IO) { repository.downloadItem(nextId) }
            workerRunning = false
            activeItemId = null
            startNext()
        }
    }

    private fun stopIfIdle() {
        if (workerRunning || queue.isNotEmpty()) return
        val paused = repository.items().firstOrNull { it.status == "PAUSED" }
        if (paused != null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            notificationManager().notify(NOTIFICATION_ID, buildNotification(paused))
        } else if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun startForegroundNow(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        foregroundStarted = true
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        notificationManager().notify(NOTIFICATION_ID, buildNotification())
    }

    private fun scheduleProgressNotificationUpdate() {
        if (!foregroundStarted) return
        val now = SystemClock.elapsedRealtime()
        val waitMillis = 1_000L - (now - lastProgressNotificationAt)
        if (waitMillis <= 0L) {
            lastProgressNotificationAt = now
            updateNotification()
        } else if (pendingProgressNotification == null) {
            pendingProgressNotification = serviceScope.launch {
                delay(waitMillis)
                pendingProgressNotification = null
                lastProgressNotificationAt = SystemClock.elapsedRealtime()
                updateNotification()
            }
        }
    }

    private fun buildNotification(forcedItem: OfflineItem? = null): Notification {
        val item = forcedItem ?: repository.items().firstOrNull { it.id == activeItemId }
        val progress = item?.let { repository.downloadProgress.value[it.id] }
        val state = DownloadNotificationState.create(
            item,
            progress,
            getString(R.string.download_paused),
            getString(R.string.download_queued),
            getString(R.string.download_starting)
        )
        val contentIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_SHOW_DOWNLOADS, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_library_download)
            .setContentTitle(item?.title ?: getString(R.string.download_notification_title))
            .setContentText(state.text)
            .setContentIntent(contentIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(item?.status != "PAUSED")
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (item?.status in setOf("DOWNLOADING", "QUEUED")) {
            builder.setProgress(100, state.percent ?: 0, state.isIndeterminate)
        }
        if (item != null && state.canPause) {
            builder.addAction(
                0,
                getString(R.string.download_pause),
                serviceAction(ACTION_PAUSE, item.id)
            )
        } else if (item != null && state.canResume) {
            builder.addAction(
                0,
                getString(R.string.download_resume),
                serviceAction(ACTION_RESUME, item.id)
            )
        }
        item?.takeIf { state.canCancel }?.let {
            builder.addAction(0, getString(R.string.download_cancel), serviceAction(ACTION_CANCEL, it.id))
        }
        return builder.build()
    }

    private fun serviceAction(action: String, id: String): PendingIntent {
        val intent = Intent(this, OfflineDownloadService::class.java)
            .setAction(action)
            .putExtra(EXTRA_ITEM_ID, id)
        val requestCode = 31 * action.hashCode() + id.hashCode()
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notificationManager().createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.download_notification_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun notificationManager() = getSystemService(NotificationManager::class.java)

    companion object {
        const val ACTION_ENQUEUE = "com.example.cleantube.download.ENQUEUE"
        const val ACTION_PAUSE = "com.example.cleantube.download.PAUSE"
        const val ACTION_RESUME = "com.example.cleantube.download.RESUME"
        const val ACTION_CANCEL = "com.example.cleantube.download.CANCEL"
        const val EXTRA_URL = "download_url"
        const val EXTRA_TITLE = "download_title"
        const val EXTRA_PRESET = "download_preset"
        const val EXTRA_ITEM_ID = "download_item_id"
        const val EXTRA_SHOW_DOWNLOADS = "show_downloads"
        private const val CHANNEL_ID = "offline_downloads"
        private const val NOTIFICATION_ID = 4012

        fun enqueue(context: android.content.Context, url: String, title: String, preset: QualityPreset) {
            val intent = Intent(context, OfflineDownloadService::class.java)
                .setAction(ACTION_ENQUEUE)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_PRESET, preset.name)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun control(context: android.content.Context, action: String, itemId: String) {
            val intent = Intent(context, OfflineDownloadService::class.java)
                .setAction(action)
                .putExtra(EXTRA_ITEM_ID, itemId)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}