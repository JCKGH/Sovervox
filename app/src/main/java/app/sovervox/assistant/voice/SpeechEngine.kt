package app.sovervox.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.speech.tts.TextToSpeech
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
import java.util.Locale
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
) {
    val local = LocalSherpaSpeech(ctx)
    companion object {
        private const val SAMPLE_RATE = 16_000
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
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

    @Volatile
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var cloudLatch: java.util.concurrent.CountDownLatch? = null

    @Volatile
    private var androidTts: TextToSpeech? = null

    @Volatile
    private var androidTtsReady = false

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun stopRecording() {
        stopRequested = true
    }

    fun stopSpeaking() {
        local.stopSpeaking()
        cloudLatch?.countDown()
        cloudLatch = null
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        runCatching { File(ctx.cacheDir, "sovervox_tts.mp3").delete() }
        runCatching { androidTts?.stop() }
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
                    heardSpeech = true
                    lastSpeechMs = now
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

    fun speak(cfg: SovervoxConfig, apiKey: String?, text: String) {
        if (text.isBlank()) return
        stopSpeaking()
        val spoken = text.replace(Regex("[*_`#]+"), "").take(1_600)

        if (cfg.useLocalTts && local.availableLocalTtsBundle(cfg.preferKittenTts) != null) {
            val localRes = local.speak(
                text = spoken,
                speakerId = cfg.localTtsSpeakerId,
                preferKitten = cfg.preferKittenTts,
            )
            if (localRes.isSuccess) return
        }

        val audioResult = runCatching {
            val base = cfg.ttsBaseUrl.trim().trimEnd('/')
            val url = if (base.endsWith("/audio/speech")) base else "$base/audio/speech"
            val payload = JSONObject().apply {
                put("model", cfg.ttsModel.trim())
                put("voice", cfg.ttsVoice.trim())
                put("input", spoken)
                put("response_format", "mp3")
            }
            val req = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .apply { if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer ${apiKey.trim()}") }
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("TTS HTTP ${resp.code}")
                resp.body?.bytes() ?: error("Empty TTS audio")
            }
        }

        val bytes = audioResult.getOrNull()
        if (bytes != null && bytes.isNotEmpty()) {
            val tmp = File(ctx.cacheDir, "sovervox_tts.mp3")
            tmp.writeBytes(bytes)
            val latch = java.util.concurrent.CountDownLatch(1)
            cloudLatch = latch
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                setDataSource(tmp.absolutePath)
                setOnCompletionListener {
                    it.release()
                    if (mediaPlayer === it) mediaPlayer = null
                    tmp.delete()
                    latch.countDown()
                }
                setOnErrorListener { player, _, _ ->
                    player.release()
                    if (mediaPlayer === player) mediaPlayer = null
                    tmp.delete()
                    latch.countDown()
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = mp
            runCatching { latch.await(90, java.util.concurrent.TimeUnit.SECONDS) }
            if (cloudLatch === latch) cloudLatch = null
            return
        }

        if (cfg.useAndroidTtsFallback) {
            speakAndroidFallback(spoken)
        }
    }

    private fun speakAndroidFallback(text: String) {
        if (androidTts == null) {
            androidTts = TextToSpeech(ctx.applicationContext) { status ->
                androidTtsReady = status == TextToSpeech.SUCCESS
                if (androidTtsReady) {
                    androidTts?.language = Locale.getDefault()
                    androidTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sovervox_reply")
                }
            }
        } else if (androidTtsReady) {
            androidTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sovervox_reply")
        }
    }
}
