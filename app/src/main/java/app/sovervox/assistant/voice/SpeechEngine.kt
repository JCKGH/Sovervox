package app.sovervox.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import app.sovervox.assistant.config.SovervoxConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Modular Speech I/O engine:
 * - Records 16kHz mono PCM WAV with silence detection / manual stop
 * - Sends to any OpenAI-compatible STT endpoint (Venice Parakeet, local faster-whisper/Speaches on tailnet)
 * - Plays replies via OpenAI-compatible TTS endpoint (Venice Kokoro, local Piper) with optional Android TTS fallback
 */
class SpeechEngine(
    private val ctx: Context,
    private val http: OkHttpClient,
    val local: LocalSpeech = LocalSherpaSpeech(ctx),
    private val cloudVoice: CloudVoice = CloudTtsPlayback(ctx, http),
    private val systemTts: SpeechTts = AndroidTtsVoice(ctx),
) {
    companion object {
        private const val SAMPLE_RATE = 16_000
        private val WAV_MEDIA = "audio/wav".toMediaType()

        internal fun pcmToWav(pcm: ByteArray, sampleRate: Int = SAMPLE_RATE): ByteArray {
            val totalDataLen = pcm.size + 36
            val byteRate = sampleRate * 2
            val out = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray(Charsets.US_ASCII))
            out.putInt(totalDataLen)
            out.put("WAVE".toByteArray(Charsets.US_ASCII))
            out.put("fmt ".toByteArray(Charsets.US_ASCII))
            out.putInt(16) // PCM chunk size
            out.putShort(1) // PCM format
            out.putShort(1) // Mono
            out.putInt(sampleRate)
            out.putInt(byteRate)
            out.putShort(2) // Block align
            out.putShort(16) // Bits per sample
            out.put("data".toByteArray(Charsets.US_ASCII))
            out.putInt(pcm.size)
            out.put(pcm)
            return out.array()
        }
    }

    @Volatile
    private var stopRequested = false

    /** Bumped by every new request and every stop; only the matching epoch is allowed to speak. */
    private val epoch = java.util.concurrent.atomic.AtomicLong()

    private val playback = PlaybackSlot()

    /** Serializes stop against request registration only; never held while audio plays. */
    private val registration = Any()

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun stopRecording() {
        stopRequested = true
    }

    /**
     * Records 16kHz PCM audio using Silero VAD (same neural speech detector as Robot) so normal pauses
     * mid-sentence or soft-spoken syllables never cut you off early. Falls back to adaptive RMS only if
     * Silero VAD cannot load.
     */
    @SuppressLint("MissingPermission")
    fun recordUntilSilence(
        maxDurationMs: Long = 30_000L,
        silenceStopMs: Long = 2_000L,
        noSpeechTimeoutMs: Long = 7_500L,
        /** Audio shorter than this is not counted as the start of speech (the ready chime). */
        speechGuardMs: Long = 0L,
        onAmplitude: (Float) -> Unit = {},
    ): ByteArray? {
        if (!hasRecordPermission()) return null
        stopRequested = false
        val frameSize = 512 // 32 ms at 16 kHz (matches Silero VAD)
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(SAMPLE_RATE / 4 * 2)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return null
        }

        val vad = runCatching {
            Vad(
                ctx.assets,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = "vad/silero_vad.onnx",
                        threshold = 0.42f,
                        minSilenceDuration = 0.25f,
                        minSpeechDuration = 0.20f,
                        windowSize = frameSize,
                        maxSpeechDuration = 30.0f,
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                ),
            )
        }.getOrNull()

        val pcmOut = ByteArrayOutputStream()
        val shortBuf = ShortArray(frameSize)
        val floatBuf = FloatArray(frameSize)
        val byteBuf = ByteArray(frameSize * 2)
        val startMs = System.currentTimeMillis()
        var heardSpeech = false
        var lastSpeechMs = startMs
        var noiseFloor = 180f

        try {
            recorder.startRecording()
            while (!stopRequested) {
                val now = System.currentTimeMillis()
                if (now - startMs >= maxDurationMs) break
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                if (read <= 0) continue

                var sumSq = 0.0
                for (i in 0 until read) {
                    val s = shortBuf[i].toInt()
                    sumSq += s * s
                    floatBuf[i] = s / 32768f
                    byteBuf[i * 2] = (s and 0xFF).toByte()
                    byteBuf[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                }
                pcmOut.write(byteBuf, 0, read * 2)

                val rms = sqrt(sumSq / read).toFloat()
                onAmplitude((rms / 6500f).coerceIn(0f, 1f))

                val isSpeech = if (vad != null && read == frameSize) {
                    vad.acceptWaveform(floatBuf)
                    val detected = vad.isSpeechDetected()
                    while (!vad.empty()) vad.pop()
                    // Also count clear energy above adaptive noise floor so soft trailing syllables keep speech alive
                    detected || (heardSpeech && rms > maxOf(noiseFloor * 1.8f, 260f))
                } else {
                    if (!heardSpeech) noiseFloor = (noiseFloor * 0.92f + rms * 0.08f).coerceIn(100f, 900f)
                    rms > maxOf(noiseFloor * 2.2f, 320f)
                }

                if (!isSpeech && !heardSpeech) {
                    noiseFloor = (noiseFloor * 0.92f + rms * 0.08f).coerceIn(100f, 900f)
                }

                if (isSpeech) {
                    // The ready chime is a tone, not the user: it must not start the silence
                    // countdown, or the turn would close 2s after the beep while they draw breath.
                    if (now - startMs >= speechGuardMs) {
                        heardSpeech = true
                        lastSpeechMs = now
                    }
                } else if (heardSpeech && (now - lastSpeechMs) >= silenceStopMs) {
                    break
                } else if (!heardSpeech && (now - startMs) >= noSpeechTimeoutMs) {
                    break
                }
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            runCatching { vad?.release() }
            onAmplitude(0f)
        }

        val raw = pcmOut.toByteArray()
        if (raw.size < SAMPLE_RATE / 2) return null // < 0.25s
        return pcmToWav(raw)
    }

    fun transcribe(cfg: SovervoxConfig, apiKey: String?, wavBytes: ByteArray): Result<String> {
        if (cfg.useLocalStt && local.isLocalSttReady() && wavBytes.size > 44) {
            val pcm = wavBytes.copyOfRange(44, wavBytes.size)
            val localRes = local.transcribePcm(pcm, SAMPLE_RATE)
            if (localRes.isSuccess) return localRes
        }
        return transcribeCloud(cfg, apiKey, wavBytes)
    }

    private fun transcribeCloud(cfg: SovervoxConfig, apiKey: String?, wavBytes: ByteArray): Result<String> = runCatching {
        val base = cfg.sttBaseUrl.trim().trimEnd('/')
        val url = if (base.endsWith("/audio/transcriptions")) base else "$base/audio/transcriptions"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wavBytes.toRequestBody(WAV_MEDIA))
            .addFormDataPart("model", cfg.sttModel.trim())
            .addFormDataPart("response_format", "json")
            .build()
        val req = Request.Builder()
            .url(url)
            .post(body)
            .apply { if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer ${apiKey.trim()}") }
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("STT HTTP ${resp.code}: ${text.take(180)}")
            runCatching { JSONObject(text).optString("text") }.getOrDefault(text).trim()
        }
    }

    /**
     * Speaks [text] on the best available backend and returns once the audio has finished (or was stopped).
     * A newer request always wins: everything below is gated on [isCurrent] plus this engine's own epoch,
     * so superseded work can neither start a second voice nor stop the reply that replaced it.
     */
    fun speak(cfg: SovervoxConfig, apiKey: String?, text: String, isCurrent: () -> Boolean = { true }) {
        if (text.isBlank()) return
        // A caller whose turn is already gone must leave live audio alone instead of stopping it.
        val epoch = beginRequest(isCurrent) ?: return
        val alive = { this.epoch.get() == epoch && isCurrent() }
        val spoken = text.replace(Regex("[*_`#]+"), "").take(1_600)

        if (cfg.useLocalTts && local.hasLocalTts(cfg.preferKittenTts)) {
            val outcome = local.speakTracked(
                text = spoken,
                speakerId = cfg.localTtsSpeakerId,
                preferKitten = cfg.preferKittenTts,
            ) { alive() }
            when (outcome) {
                LocalSpeakOutcome.Spoken, LocalSpeakOutcome.Canceled -> return
                // Half a sentence in the user's ear must not be followed by a second voice; a failure
                // before the first sample may still fall back, but only while this request is still live.
                is LocalSpeakOutcome.Failed -> if (outcome.emittedAudio || !alive()) return
            }
        }
        if (!alive()) return

        val bytes = runCatching { cloudVoice.synthesize(cfg, apiKey, spoken) }.getOrNull()
        if (!alive()) return
        if (bytes != null && bytes.isNotEmpty()) {
            playCloud(epoch, bytes, spoken, cfg.useAndroidTtsFallback, alive)
        } else if (cfg.useAndroidTtsFallback) {
            speakSystem(epoch, spoken, alive)
        }
    }

    private fun playCloud(
        epoch: Long,
        bytes: ByteArray,
        spoken: String,
        allowSystemFallback: Boolean,
        alive: () -> Boolean,
    ) {
        // One file per request: a replacement can write its own audio without truncating ours.
        val file = File(ctx.cacheDir, "sovervox_tts_$epoch.mp3")
        if (runCatching { file.writeBytes(bytes) }.isFailure) {
            runCatching { file.delete() }
            if (allowSystemFallback) speakSystem(epoch, spoken, alive)
            return
        }

        val done = java.util.concurrent.CountDownLatch(1)
        // Losing the claim must not stop the player of the reply that won it, so the owner closure only
        // touches the backend once this request actually owns the slot.
        val owned = java.util.concurrent.atomic.AtomicBoolean()
        val claimed = playback.claim(epoch, alive) {
            if (owned.get()) cloudVoice.stop()
            runCatching { file.delete() }
            done.countDown()
        }
        if (!claimed) {
            runCatching { file.delete() }
            return
        }
        owned.set(true)

        val started = runCatching {
            cloudVoice.play(file, alive) { done.countDown() }
        }.getOrDefault(false)
        if (!started) {
            // Never reached the speaker (prepare/start failed), so a fallback voice cannot overlap anything.
            playback.release(epoch)
            runCatching { file.delete() }
            if (allowSystemFallback) speakSystem(epoch, spoken, alive)
            return
        }

        runCatching { done.await(90, java.util.concurrent.TimeUnit.SECONDS) }
        playback.release(epoch)
        // Audio that did start stays the only voice, even when it ended in a mid-stream error.
    }

    /**
     * Blocks through init and playback so the caller's turn stays live while the platform voice talks —
     * otherwise a follow-up listener could grab the mic over it.
     */
    private fun speakSystem(epoch: Long, spoken: String, alive: () -> Boolean) {
        if (!alive()) return
        val owned = java.util.concurrent.atomic.AtomicBoolean()
        val claimed = playback.claim(epoch, alive) { if (owned.get()) systemTts.stop() }
        if (!claimed) return
        owned.set(true)
        runCatching { systemTts.speak(spoken, alive) }
        playback.release(epoch)
    }

    /** Stops local, network and platform speech and invalidates every in-flight request. */
    fun stopSpeaking() = synchronized(registration) { stopAndAdvance() }

    /**
     * Registers this request as the newest. The check and the stop/take-over run under the same short lock,
     * so an already-canceled caller can neither silence live audio nor claim the slot it just freed.
     * Returns the epoch to use, or null when [isCurrent] is already false.
     */
    private fun beginRequest(isCurrent: () -> Boolean): Long? = synchronized(registration) {
        if (!isCurrent()) return@synchronized null
        stopAndAdvance()
        epoch.get()
    }

    /** Caller holds [registration]; every step is bounded (pause/flush, player release, TTS stop). */
    private fun stopAndAdvance() {
        epoch.incrementAndGet()
        local.stopSpeaking()
        playback.releaseAll()
        runCatching { systemTts.stop() }
    }
}
