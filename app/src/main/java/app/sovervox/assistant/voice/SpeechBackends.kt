package app.sovervox.assistant.voice

import app.sovervox.assistant.config.SovervoxConfig
import java.io.File

/**
 * What became of one local synthesis attempt. The distinction matters: only a failure that happened
 * before any sample reached the speaker may be followed by another backend, because starting a second
 * voice on top of (or right after) a half-spoken sentence is what made replies double up.
 */
sealed interface LocalSpeakOutcome {
    /** Spoken start to finish. */
    data object Spoken : LocalSpeakOutcome

    /** Superseded or stopped. Audio either never started or was cut short; never fall back. */
    data object Canceled : LocalSpeakOutcome

    /** [emittedAudio] is true once any sample was handed to the track. */
    data class Failed(val error: Throwable, val emittedAudio: Boolean) : LocalSpeakOutcome
}

/** Local on-device voice, plus the small surface the rest of the app already used. */
interface LocalSpeech {
    fun hasLocalTts(preferKitten: Boolean): Boolean

    /** Fire-and-forget compatibility wrapper; returns failure for cancellation and errors. */
    fun speak(
        text: String,
        speakerId: Int = 3,
        speed: Float = 1.0f,
        preferKitten: Boolean = false,
    ): Result<Unit> = runCatching {
        when (val outcome = speakTracked(text, speakerId, speed, preferKitten)) {
            LocalSpeakOutcome.Spoken -> Unit
            LocalSpeakOutcome.Canceled -> error("Local speech canceled.")
            is LocalSpeakOutcome.Failed -> throw outcome.error
        }
    }

    /**
     * Speaks [text] and reports how it ended. [isCurrent] is polled while synthesizing and playing so a
     * newer request (or a stop) aborts the attempt instead of overlapping it.
     */
    fun speakTracked(
        text: String,
        speakerId: Int = 3,
        speed: Float = 1.0f,
        preferKitten: Boolean = false,
        isCurrent: () -> Boolean = { true },
    ): LocalSpeakOutcome

    fun stopSpeaking()

    fun isLocalSttReady(): Boolean

    fun transcribePcm(pcm16Le: ByteArray, sampleRate: Int = 16_000): Result<String>

    fun prewarmStt()

    fun prewarmTts(preferKitten: Boolean)
}

/** Network TTS + its player. Only ever one playback at a time; [stop] must be idempotent. */
interface CloudVoice {
    /** Blocking download of one utterance, mp3 bytes. */
    fun synthesize(cfg: SovervoxConfig, apiKey: String?, text: String): ByteArray

    /**
     * Starts playing [file] and takes ownership of deleting it. Returns false when [stillWanted] turned
     * false before playback began (nothing was started). [onDone] fires once with the error, or null.
     */
    fun play(file: File, stillWanted: () -> Boolean, onDone: (Throwable?) -> Unit): Boolean

    fun stop()
}

/** Platform TTS, last resort when neither local nor network audio could start. */
interface SpeechTts {
    /** Speaks once ready; init is async, so [stillWanted] is re-checked before speaking. */
    fun speak(text: String, stillWanted: () -> Boolean)

    /** Drops any not-yet-spoken text and silences current speech. */
    fun stop()

    fun release()
}
