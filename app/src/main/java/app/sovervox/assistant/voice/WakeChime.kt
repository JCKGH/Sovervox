package app.sovervox.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioTrack
import android.app.NotificationManager
import android.os.Handler
import android.os.Looper
import app.sovervox.assistant.config.ConfigStore

/**
 * The short "ready to listen" chime played once the microphone of a voice turn is actually live.
 *
 * It is generated in code (two soft rising notes) instead of shipping a binary asset, so there is
 * nothing extra for the F-Droid scanner to explain. It is skipped on silent, in Do Not Disturb or
 * with the media volume at zero — i.e. exactly when the user asked the phone to stay quiet.
 */
internal object WakeChime {
    private const val SAMPLE_RATE = 16_000
    private const val AMPLITUDE = 0.22f

    // A rising two-note cue: short pickup, softer landing. ~150 ms total.
    private val notes = listOf(
        660.0 to 55,
        990.0 to 95,
    )

    private val handler = Handler(Looper.getMainLooper())
    private var active: AudioTrack? = null
    private var cached: ShortArray? = null

    fun play(ctx: Context, ignoreQuietMode: Boolean = false) {
        // Everything (config read, synthesis, playback) happens on the main thread so the audio
        // capture loop that calls this is not held up.
        handler.post { start(ctx.applicationContext, ignoreQuietMode) }
    }

    private fun start(ctx: Context, ignoreQuietMode: Boolean) {
        if (!ConfigStore.load(ctx).wakeChimeEnabled) return
        if (!shouldPlay(ctx, ignoreQuietMode)) return
        val pcm = cached ?: synthesise().also { cached = it }
        if (pcm.isEmpty()) return

        val track = runCatching {
            AudioTrack(
                AudioAttributes.Builder()
                    // Media usage rather than sonification: STREAM_SYSTEM is aliased to the ring
                    // stream, and the ring volume is 0 on a vibrate-mode phone, so a sonification
                    // cue would be silent exactly when the waker most wants to hear it.
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
                android.media.AudioFormat.Builder()
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
                pcm.size * 2,
                AudioTrack.MODE_STATIC,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            )
        }.getOrNull() ?: return

        active?.let { previous ->
            runCatching { previous.stop() }
            runCatching { previous.release() }
        }
        active = track
        runCatching {
            // Prefer the connected headphones/car so the cue is audible where the user is listening.
            AudioRoute.applyPreferredOutput(ctx, track)
            track.write(pcm, 0, pcm.size)
            track.play()
        }.onFailure {
            runCatching { track.release() }
            if (active === track) active = null
            return
        }
        handler.postDelayed({
            if (active === track) {
                runCatching { track.stop() }
                runCatching { track.release() }
                active = null
            }
        }, pcm.size * 1000L / SAMPLE_RATE + 150L)
    }

    /** True unless the user clearly asked for no sound right now. */
    private fun shouldPlay(ctx: Context, ignoreQuietMode: Boolean): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        // Media volume zero means nothing can be heard on either the speaker or the headset.
        if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return false
        // A headset-triggered session is an explicit request to talk/listen through the headset, so it
        // plays even when the phone's ringer is silent or Do Not Disturb is on.
        if (ignoreQuietMode) return true
        // Silent and Do Not Disturb are the two ways of saying "stay quiet". Vibrate still speaks
        // for a readiness cue, so it is allowed. With Bluetooth headphones connected the ringer mode
        // does not govern their media stream, so a silent phone must not swallow the cue.
        if (am.ringerMode == AudioManager.RINGER_MODE_SILENT && !AudioRoute.hasBluetoothOutput(ctx)) return false
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL) return false
        return true
    }

    private fun synthesise(): ShortArray {
        val total = notes.sumOf { (SAMPLE_RATE * it.second) / 1000 }
        val out = ShortArray(total)
        var index = 0
        for ((freq, ms) in notes) {
            val count = (SAMPLE_RATE * ms) / 1000
            val attack = (SAMPLE_RATE * 4) / 1000
            for (i in 0 until count) {
                val t = i.toDouble() / SAMPLE_RATE
                // Soft attack, exponential decay. Both notes need their own attack or the second
                // onset clicks.
                val envelope = Math.min(i.toDouble() / attack, Math.exp(-4.5 * i / count))
                val value = Math.sin(2.0 * Math.PI * freq * t) * envelope * AMPLITUDE
                out[index++] = (value * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort()
            }
        }
        return out
    }
}
