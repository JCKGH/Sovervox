package app.sovervox.assistant.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import app.sovervox.assistant.voice.SovervoxVoiceInteractionService

/**
 * Entry point for legacy assistant triggers such as a Bluetooth headset's hold-to-talk gesture and a
 * car's HFP voice button. Android's Bluetooth stack starts [Intent.ACTION_VOICE_COMMAND] at an
 * Activity rather than at the active VoiceInteractionService, so registering MainActivity for it used
 * to open the whole app. This invisible activity hands the trigger to the floating popup instead and
 * asks the popup to speak replies even when the phone is locked.
 */
class AssistTriggerActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var settled = false
    private var attempts = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        val locked = runCatching {
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
        if (locked) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        val interactive = runCatching {
            getSystemService(android.os.PowerManager::class.java)?.isInteractive ?: true
        }.getOrDefault(true)
        if (!interactive || locked) ScreenWaker.wake(this)
        // Give the panel a moment to come up if it was off, like WakeWordService does; otherwise
        // hand off immediately.
        if (interactive) {
            tryHandOff()
        } else {
            handler.postDelayed({ tryHandOff() }, WAKE_DISPLAY_SETTLE_MS)
        }
    }

    private fun tryHandOff() {
        if (settled || isFinishing || isDestroyed) return
        val action = intent?.action
        // Only an explicit voice-command trigger (headset / car button) opts out of the lock-screen
        // mute default; a generic ASSIST launch keeps the normal privacy behavior.
        val forceVoice = action == Intent.ACTION_VOICE_COMMAND
        val locked = runCatching {
            getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        }.getOrDefault(false)
        val svc = SovervoxVoiceInteractionService.instance
        val shown = svc != null && runCatching {
            svc.showOverlay(
                fromKeyguard = locked,
                autoListen = true,
                preservePhoto = false,
                forceVoiceOutput = forceVoice,
            )
        }.getOrDefault(false)
        if (shown) {
            settled = true
            finish()
            return
        }
        // On a cold process start the system's VoiceInteractionService binding may still be landing.
        // Give it a short moment before falling back to the full app.
        if (attempts++ < MAX_BIND_WAIT_ATTEMPTS) {
            handler.postDelayed({ tryHandOff() }, BIND_POLL_MS)
            return
        }
        settled = true
        // Fallback when Sovervox is not bound as the system Default Digital Assistant: keep the old
        // full-app launch, but still speak on this explicitly triggered turn.
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    this.action = action ?: Intent.ACTION_VOICE_COMMAND
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    )
                    putExtra(MainActivity.EXTRA_FORCE_VOICE_OUTPUT, forceVoice)
                    putExtra(MainActivity.EXTRA_ASSIST_FALLBACK, true)
                },
            )
        }
        finish()
    }

    override fun onDestroy() {
        settled = true
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private companion object {
        const val BIND_POLL_MS = 50L
        const val MAX_BIND_WAIT_ATTEMPTS = 12 // up to ~600 ms for the assistant service to bind
        const val WAKE_DISPLAY_SETTLE_MS = 220L
    }
}
