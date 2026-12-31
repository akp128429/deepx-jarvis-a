package ai.skydive.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.app.PendingIntent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import ai.skydive.agent.R
import ai.skydive.agent.voice.PlaybackAudioCaptureController
import ai.skydive.agent.voice.VoiceAssistantEngine

/**
 * Foreground owner for user-consented playback capture.
 * Projection result data is received only from the system consent activity and is never persisted.
 */
class PlaybackAudioCaptureService : Service() {
    companion object {
        const val ACTION_START = "ai.skydive.agent.action.START_PLAYBACK_CAPTURE"
        const val ACTION_STOP = "ai.skydive.agent.action.STOP_PLAYBACK_CAPTURE"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        private const val CHANNEL_ID = "playback_audio_capture"
        private const val NOTIFICATION_ID = 7402
    }

    private var controller: PlaybackAudioCaptureController? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Media audio context",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Visible while Deepx is listening to user-approved media playback."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (controller != null) return START_NOT_STICKY

        val stopIntent = Intent(this, PlaybackAudioCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            NOTIFICATION_ID,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skydive_notif)
            .setContentTitle("Deepx media context active")
            .setContentText("User-approved media audio capture is running.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_media_pause, "Stop listening", stopPendingIntent)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA) as? Intent
            }
            val voice = VoiceAssistantEngine.getShared(applicationContext).second
            val next = PlaybackAudioCaptureController(applicationContext, voice) { state ->
                if (state == PlaybackAudioCaptureController.State.IDLE ||
                    state == PlaybackAudioCaptureController.State.SOURCE_BLOCKED ||
                    state == PlaybackAudioCaptureController.State.ERROR
                ) {
                    stopSelf()
                }
            }
            controller = next
            if (!next.start(resultCode, resultData)) {
                stopCapture()
                stopSelf()
            }
        } catch (_: Throwable) {
            stopCapture()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun stopCapture() {
        runCatching { controller?.close() }
        controller = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
