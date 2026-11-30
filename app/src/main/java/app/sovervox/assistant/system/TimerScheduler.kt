package app.sovervox.assistant.system

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import app.sovervox.assistant.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Countdown timers that belong to Sovervox itself instead of the Clock app.
 *
 * Handing ACTION_SET_TIMER to a clock app looks like it works and then doesn't: Google Clock keeps
 * its countdown in the app process, so a timer started from the assistant while the screen is
 * locked can be torn down with the activity and never ring (alarms survive because they live in
 * AlarmManager). setAlarmClock() below is exact, Doze-proof and independent of any other app.
 */
object TimerScheduler {
    const val EXTRA_TIMER_FIRED = "sovervox_timer_fired"

    private const val PREFS = "sovervox_timers"
    private const val KEY_ACTIVE = "active"
    const val CHANNEL_ID = "sovervox_timers_v2"

    private const val ACTION_FIRE = "app.sovervox.assistant.TIMER_FIRE"
    private const val ACTION_CANCEL = "app.sovervox.assistant.TIMER_CANCEL"
    private const val ACTION_STOP = "app.sovervox.assistant.TIMER_STOP"

    fun schedule(ctx: Context, seconds: Int, label: String?): Result<String> = runCatching {
        require(seconds > 0) { "Timer duration must be positive." }
        ensureChannel(ctx)
        val app = ctx.applicationContext
        val id = UUID.randomUUID().toString()
        val at = System.currentTimeMillis() + seconds * 1000L
        val cleanLabel = label?.trim()?.takeIf { it.isNotBlank() }

        saveTimer(app, TimerEntry(id, at, cleanLabel))

        val fire = pending(app, ACTION_FIRE, id, 1)
        val showApp = PendingIntent.getActivity(
            app,
            id.hashCode(),
            Intent(app, MainActivity::class.java).apply {
                putExtra(EXTRA_TIMER_FIRED, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager(app).setAlarmClock(AlarmManager.AlarmClockInfo(at, showApp), fire)

        // Quiet ongoing notification so the countdown is visible and cancellable from the shade.
        notify(
            app,
            ongoingId(id),
            NotificationCompat.Builder(app, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(timerText(cleanLabel, seconds))
                .setContentText("Tap cancel to stop it")
                .setOngoing(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
                .setContentIntent(showApp)
                .addAction(0, "Cancel", pending(app, ACTION_CANCEL, id, 2))
                .build(),
        )
        "Timer set for ${formatDuration(seconds)}" + (cleanLabel?.let { " ($it)" }.orEmpty()) + "."
    }

    fun cancelAll(ctx: Context): Int {
        val app = ctx.applicationContext
        val entries = loadTimers(app)
        val am = alarmManager(app)
        entries.forEach {
            am.cancel(pending(app, ACTION_FIRE, it.id, 1))
            notificationManager(app).cancel(ongoingId(it.id))
        }
        saveAll(app, emptyList())
        return entries.size
    }

    /** Re-arm everything after a reboot; expired entries still ring once, immediately. */
    fun restore(ctx: Context) {
        val app = ctx.applicationContext
        val entries = loadTimers(app)
        if (entries.isEmpty()) return
        ensureChannel(app)
        val now = System.currentTimeMillis()
        val keep = ArrayList<TimerEntry>()
        entries.forEach { entry ->
            if (entry.at <= now) {
                fireNow(app, entry)
            } else {
                keep += entry
                alarmManager(app).setAlarmClock(
                    AlarmManager.AlarmClockInfo(entry.at, null),
                    pending(app, ACTION_FIRE, entry.id, 1),
                )
            }
        }
        saveAll(app, keep)
    }

    private fun fireNow(app: Context, entry: TimerEntry) {
        notificationManager(app).cancel(ongoingId(entry.id))
        TimerRingService.start(app, entry.id, entry.label)
    }

    class TimerReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val app = context.applicationContext
            val id = intent?.getStringExtra("id") ?: return
            when (intent.action) {
                ACTION_FIRE -> {
                    val entry = loadTimers(app).firstOrNull { it.id == id }
                    saveAll(app, loadTimers(app).filterNot { it.id == id })
                    fireNow(app, entry ?: TimerEntry(id, System.currentTimeMillis(), null))
                }
                ACTION_CANCEL -> {
                    alarmManager(app).cancel(pending(app, ACTION_FIRE, id, 1))
                    notificationManager(app).cancel(ongoingId(id))
                    saveAll(app, loadTimers(app).filterNot { it.id == id })
                }
                ACTION_STOP -> TimerRingService.stop(app)
            }
        }
    }

    fun ensureChannel(ctx: Context) {
        val nm = notificationManager(ctx)
        // Always (re)create: an existing channel keeps its old sound unless it is written again,
        // which made early builds double-ring (channel ding + looping service).

        // Recreating is the only way to actually clear a previously-set channel sound: posting a
        // channel with setSound(null) onto an existing id keeps the old alarm tone.
        runCatching { nm.deleteNotificationChannel(CHANNEL_ID) }
        val channel = NotificationChannel(CHANNEL_ID, "Timers", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Countdown timers started by Sovervox"
            enableVibration(true)
            // The ringing itself comes from TimerRingService (loops until acknowledged), so the
            // channel stays silent to avoid a stray single ding on top of it.
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun timerText(label: String?, seconds: Int) =
        (label?.let { "$it — " } ?: "Timer — ") + formatDuration(seconds)

    private fun pending(app: Context, action: String, id: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            app,
            (id.hashCode() and 0x3FFF) * 8 + requestCode,
            Intent(app, TimerReceiver::class.java).apply {
                this.action = action
                putExtra("id", id)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun alarmManager(ctx: Context) = ctx.getSystemService(AlarmManager::class.java)
    private fun notificationManager(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    private fun notify(ctx: Context, id: Int, n: android.app.Notification) {
        runCatching { notificationManager(ctx).notify(id, n) }
    }

    private fun ongoingId(id: String) = 10_000 + (id.hashCode() and 0x3FFF)
    fun firedId(id: String) = 20_000 + (id.hashCode() and 0x3FFF)

    private data class TimerEntry(val id: String, val at: Long, val label: String?)

    private fun loadTimers(ctx: Context): List<TimerEntry> = runCatching {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ACTIVE, null) ?: return emptyList()
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            TimerEntry(o.optString("id"), o.optLong("at"), o.optString("label").takeIf { it.isNotBlank() })
        }
    }.getOrDefault(emptyList())

    private fun saveTimer(ctx: Context, entry: TimerEntry) = saveAll(ctx, loadTimers(ctx) + entry)

    private fun saveAll(ctx: Context, entries: List<TimerEntry>) {
        val arr = JSONArray()
        entries.forEach {
            arr.put(JSONObject().put("id", it.id).put("at", it.at).put("label", it.label ?: ""))
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ACTIVE, arr.toString()).apply()
    }

    fun formatDuration(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            m > 0 -> String.format(Locale.US, "%d:%02d", m, s)
            else -> String.format(Locale.US, "0:%02d", s)
        }
    }
}
