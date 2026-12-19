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
import com.example.cleantube.diag.Counters
import com.example.cleantube.diag.Diag
import com.example.cleantube.diag.DiagFaults
import com.example.cleantube.diag.DiagRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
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
    /**
     * A coroutine that throws with no handler takes the whole app down. A download is guarded where it runs (see [startNext]);
     * this handler is for everything else the service launches. It logs the exception and ends the service if nothing is left to do.
     */
    private val failureHandler = CoroutineExceptionHandler { _, error ->
        runCatching {
            Diag.e("service", "download service: an exception reached the service's handler (active=$activeItemId)", error)
            Counters.inc("service.exception")
            stopIfIdle("an exception in the service")
        }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + failureHandler)
    private val queue = ArrayDeque<String>()
    private lateinit var repository: OfflineRepository
    private var activeItemId: String? = null
    private var workerRunning = false
    private var foregroundStarted = false
    private var lastProgressNotificationAt = 0L
    private var pendingProgressNotification: Job? = null

    /** Why the service ended, for the log and Run checks. The default stands for a stop that came from outside (stopService, Android). */
    private var stopReason = "stopped from outside (stopService, or Android reclaiming the service)"

    override fun onCreate() {
        super.onCreate()
        Diag.i("service", "download service created")
        ServiceStatus.shared.downloadCreated(SystemClock.elapsedRealtime())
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
        // Android wants the foreground notification within seconds of startForegroundService, whatever the command turns out to be
        if (!startForegroundNow(buildNotification())) {
            stopSelf()
            return START_NOT_STICKY
        }
        val action = intent?.action
        val itemId = intent?.getStringExtra(EXTRA_ITEM_ID)
        when (action) {
            ACTION_PAUSE -> {
                if (itemId != null) repository.pauseDownload(itemId)
                // a Pause for an item that is not downloading starts no work; without this the service and its notification would linger
                if (!workerRunning) stopIfIdle("pause for an item that is not downloading")
            }
            ACTION_CANCEL -> if (itemId != null) {
                queue.remove(itemId)
                serviceScope.launch { repository.cancelDownload(itemId); startNext() }
            } else {
                stopIfIdle("cancel without an item")
            }
            ACTION_RESUME -> if (itemId != null) {
                serviceScope.launch {
                    repository.initialize()
                    repository.resumeDownload(itemId)
                    queue.addLast(itemId)
                    startNext()
                }
            } else {
                stopIfIdle("resume without an item")
            }
            ACTION_ENQUEUE -> {
                val url = intent?.getStringExtra(EXTRA_URL).orEmpty()
                val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
                val presetName = intent?.getStringExtra(EXTRA_PRESET).orEmpty()
                serviceScope.launch {
                    repository.initialize()
                    val preset = QualityPreset.values().firstOrNull { it.name == presetName }
                    if (url.isNotBlank() && preset != null) {
                        val item = repository.enqueueDownload(url, title, preset)
                        if (item != null) {
                            queue.addLast(item.id)
                            startNext()
                        } else {
                            stopIfIdle("the address was refused or the download is already in the library")
                        }
                    } else {
                        stopIfIdle("enqueue without an address or quality")
                    }
                }
            }
            ACTION_DEBUG_THROW -> if (DiagRuntime.debuggable) {
                Diag.w("service", "download service: throwing on purpose (Logs > Debug tools)")
                serviceScope.launch { throw IllegalStateException("Forced service exception (Logs > Debug tools)") }
            } else {
                stopIfIdle("a debug action in a release build")
            }
            else -> stopIfIdle("a start command with no work (action=$action)")
        }
        reportWork()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        Diag.i(
            "service",
            "download service destroyed ($stopReason; active=$activeItemId, queued=${queue.size}, worker running=$workerRunning)"
        )
        // Whatever is still going when the service goes away ends as Paused (it can be resumed), not stuck as Downloading or Queued
        runCatching { activeItemId?.takeIf { workerRunning }?.let(repository::pauseDownload) }
        pauseWaitingItems()
        ServiceStatus.shared.downloadDestroyed(SystemClock.elapsedRealtime(), stopReason)
        serviceScope.cancel()
        super.onDestroy()
    }

    /** Android 15 ends a data-sync foreground service after 6 hours and gives it seconds to stop, or it ends the app with an error. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Diag.w(
            "service",
            "download service timed out (startId=$startId, fgsType=$fgsType, active=$activeItemId, queued=${queue.size}): " +
                "pausing what is running and stopping"
        )
        Counters.inc("service.timeout")
        stopReason = "Android's time limit for a data-sync service"
        runCatching { activeItemId?.let(repository::pauseDownload) }
        pauseWaitingItems()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        foregroundStarted = false
        runCatching { notificationManager().notify(TIMEOUT_NOTIFICATION_ID, timeoutNotification()) }
        // stopSelf() with no id: stopSelf(startId) does nothing when a newer start command has arrived since
        stopSelf()
    }

    /**
     * Items waiting behind the running download live only in this service's memory. When the service goes away they are marked
     * Paused at once (resumable from the Offline tab) instead of staying Queued until the next launch.
     */
    private fun pauseWaitingItems() {
        val waiting = queue.toList()
        queue.clear()
        if (waiting.isEmpty()) return
        Thread({ runCatching { repository.pauseWaiting(waiting) } }, "cleantube-pause-waiting").start()
    }

    private fun reportWork() {
        ServiceStatus.shared.downloadWork(SystemClock.elapsedRealtime(), activeItemId, queue.size)
    }

    private fun startNext() {
        if (workerRunning) return
        val nextId = queue.pollFirst() ?: run {
            stopIfIdle("the queue is empty")
            return
        }
        workerRunning = true
        activeItemId = nextId
        reportWork()
        serviceScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // Logs > Debug tools > "Fail the next download" arms this once; it throws where downloadItem's own handler cannot see it
                    if (DiagRuntime.debuggable && DiagFaults.consumeWorkerFault()) {
                        throw IllegalStateException("Injected failure from Logs > Debug tools")
                    }
                    repository.downloadItem(nextId)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // downloadItem handles the failures it expects; anything that gets here is a bug or a rare Android error.
                // Without this the item would stay Downloading and the exception would end the app.
                Diag.e("service", "download service: the download of $nextId threw; marking it as failed", error)
                Counters.inc("service.worker.exception")
                runCatching { repository.failAfterCrash(nextId, error) }
            } finally {
                workerRunning = false
                activeItemId = null
                reportWork()
            }
            startNext()
        }
    }

    private fun stopIfIdle(reason: String) {
        if (workerRunning || queue.isNotEmpty()) {
            Diag.i("service", "download service keeps running ($reason): worker running=$workerRunning, queued=${queue.size}")
            return
        }
        val paused = runCatching { repository.items().firstOrNull { it.status == "PAUSED" } }.getOrNull()
        stopReason = reason
        Diag.i("service", "download service stopping ($reason); a paused item is waiting: ${paused != null}")
        if (paused != null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            notificationManager().notify(NOTIFICATION_ID, buildNotification(paused))
        } else if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    /** False when Android refused: an app in the background may not start a foreground service (Android 12 and later). */
    private fun startForegroundNow(notification: Notification): Boolean {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            if (!foregroundStarted) Diag.i("service", "download service: startForeground ok (data sync)")
            foregroundStarted = true
            true
        } catch (error: RuntimeException) {
            // a service that cannot go foreground has no job, so it stops instead of taking the app down
            Diag.e("service", "Android refused startForeground for the download service; stopping it", error)
            Counters.inc("service.startforeground.refused")
            stopReason = "Android refused startForeground"
            false
        }
    }

    private fun timeoutNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            TIMEOUT_NOTIFICATION_ID,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_SHOW_DOWNLOADS, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_library_download)
            .setContentTitle(getString(R.string.download_notification_title))
            .setContentText(getString(R.string.download_timed_out))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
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
        /** Debug builds only (Logs > Debug tools); a release build ignores it. */
        const val ACTION_DEBUG_THROW = "com.example.cleantube.download.DEBUG_THROW"
        const val EXTRA_URL = "download_url"
        const val EXTRA_TITLE = "download_title"
        const val EXTRA_PRESET = "download_preset"
        const val EXTRA_ITEM_ID = "download_item_id"
        const val EXTRA_SHOW_DOWNLOADS = "show_downloads"
        private const val CHANNEL_ID = "offline_downloads"
        private const val NOTIFICATION_ID = 4012
        private const val TIMEOUT_NOTIFICATION_ID = 4013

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

        /** Debug tool only: starts the service and makes it throw inside its own coroutine, to show that the app survives. */
        fun debugThrow(context: android.content.Context) {
            val intent = Intent(context, OfflineDownloadService::class.java).setAction(ACTION_DEBUG_THROW)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}