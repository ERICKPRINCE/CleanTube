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
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.example.cleantube.diag.Diag

class AudioKeepAliveService : Service() {
    companion object {
        private const val CHANNEL_ID = "cleantube_bg_audio"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP = "com.example.cleantube.STOP_AUDIO"
    }

    private var audioWakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        Diag.i("service", "audio service created")
        ServiceStatus.shared.audioCreated()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Diag.i("service", "audio service start command action=${intent?.action} startId=$startId flags=$flags")
        if (intent?.action == ACTION_STOP) {
            Diag.i("service", "audio service stop requested")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent == null) {
            // Android starts a sticky service again after its process was killed, with no intent. Nothing is playing any more,
            // and an app in the background may not go foreground (the phone's first reports show that crash), so stop.
            Diag.w("service", "audio service restarted by the system with no intent: stopping")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: RuntimeException) {
            // Android 12 and later refuse this while the app is in the background (ForegroundServiceStartNotAllowedException).
            // A service that cannot go foreground has no job, so it stops instead of taking the app down.
            Diag.e("service", "Android refused startForeground; stopping the audio service", e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        Diag.i("service", "audio service: startForeground ok (media playback)")
        acquireWakeLock()
        // Not sticky: after a kill the player in the web page is gone, so a restarted service would only hold a wake lock.
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        val held = audioWakeLock?.isHeld == true
        audioWakeLock?.let { wakeLock ->
            if (wakeLock.isHeld) {
                wakeLock.release()
            }
        }
        audioWakeLock = null
        // how long the lock was held goes to the log, and Run checks warns about a lock that outlives the service
        val heldMs = ServiceStatus.shared.audioWakeLockReleased(SystemClock.elapsedRealtime())
        if (heldMs != null) Diag.i("service", "audio wake lock released after ${ServiceRules.duration(heldMs)}")
        ServiceStatus.shared.audioDestroyed()
        Diag.i("service", "audio service destroyed (wake lock was held: $held)")
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (audioWakeLock?.isHeld == true) return
        val powerManager = getSystemService(PowerManager::class.java)
        audioWakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "CleanTube::AudioWakeLock"
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
        ServiceStatus.shared.audioWakeLockAcquired(SystemClock.elapsedRealtime())
        Diag.i("service", "audio wake lock acquired")
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, AudioKeepAliveService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("CleanTube Background Audio")
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "CleanTube background audio",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
