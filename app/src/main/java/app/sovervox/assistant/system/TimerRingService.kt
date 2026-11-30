package app.sovervox.assistant.system

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Rings a finished timer until it is acknowledged.
 *
 * A notification channel sound only plays once (~2 s), which is too easy to miss for a timer, so
 * this foreground service loops the alarm tone for up to [MAX_RING_MS] and owns the Stop action.
 */
class TimerRingService : Service() {
    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_LABEL = "label"
        private const val ACTION_STOP = "app.sovervox.assistant.TIMER_RING_STOP"
        private const val MAX_RING_MS = 5 * 60_000L

        fun start(ctx: Context, id: String, label: String?) {
            val i = Intent(ctx, TimerRingService::class.java)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_LABEL, label)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, TimerRingService::class.java))
        }
    }

    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(EXTRA_ID) ?: "timer"
        val label = intent?.getStringExtra(EXTRA_LABEL)?.takeIf { it.isNotBlank() }
        startForeground(TimerScheduler.firedId(id), buildNotification(id, label))
        startRinging()
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, MAX_RING_MS)
        return START_NOT_STICKY
    }

    private fun startRinging() {
        if (player != null) return
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(this@TimerRingService, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
    }

    private fun buildNotification(id: String, label: String?): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        TimerScheduler.ensureChannel(this)
        val stop = PendingIntent.getService(
            this,
            id.hashCode(),
            Intent(this, TimerRingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this,
            id.hashCode() + 1,
            Intent(this, app.sovervox.assistant.ui.MainActivity::class.java).apply {
                putExtra(TimerScheduler.EXTRA_TIMER_FIRED, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, TimerScheduler.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(label?.let { "$it — timer done" } ?: "Timer done")
            .setContentText("Tap to open Sovervox")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setVibrate(longArrayOf(0, 600, 400, 600))
            .addAction(0, "Stop", stop)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(timeout)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        super.onDestroy()
    }
}
