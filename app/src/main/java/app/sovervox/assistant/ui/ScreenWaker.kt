package app.sovervox.assistant.ui

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock

/**
 * Turns the display on before an assist session is attached from a headset/car voice trigger.
 * Android drops FLAG_TURN_SCREEN_ON when showSession() is called while the display is dozing, so the
 * popup would otherwise stay behind a dark screen. Mirrors WakeWordService.wakeScreen().
 */
internal object ScreenWaker {
    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    fun wake(ctx: Context) {
        val pm = runCatching { ctx.applicationContext.getSystemService(PowerManager::class.java) }.getOrNull() ?: return
        runCatching {
            PowerManager::class.java
                .getMethod("wakeUp", Long::class.javaPrimitiveType, String::class.java)
                .invoke(pm, SystemClock.uptimeMillis(), "sovervox:assist")
        }
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
            @Suppress("DEPRECATION")
            wakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "sovervox:wake_screen",
            ).apply {
                setReferenceCounted(false)
                acquire(10_000L)
            }
        }
    }
}
