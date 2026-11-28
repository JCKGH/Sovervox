package app.voxa.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File

/**
 * On-device STT (NVIDIA Parakeet TDT 0.6B v3 int8) and TTS (Kokoro v1.0 or Kitten Nano 0.8) via sherpa-onnx.
 * Zero audio leaves the phone when local speech is enabled.
 */
class LocalSherpaSpeech(private val ctx: Context) {
    private val sttLock = Any()
    private val ttsLock = Any()
    private var recognizer: OfflineRecognizer? = null
    private var tts: OfflineTts? = null
    private var ttsBundleLoaded: LocalVoiceBundle? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var stopFlag = false

    fun isLocalSttReady(): Boolean = LocalModelManager.isInstalled(ctx, LocalVoiceBundle.STT_PARAKEET_V3)

    fun availableLocalTtsBundle(preferKitten: Boolean): LocalVoiceBundle? {
        val order = if (preferKitten) {
            listOf(LocalVoiceBundle.TTS_KITTEN_NANO, LocalVoiceBundle.TTS_KOKORO_V1)
        } else {
            listOf(LocalVoiceBundle.TTS_KOKORO_V1, LocalVoiceBundle.TTS_KITTEN_NANO)
        }
        return order.firstOrNull { LocalModelManager.isInstalled(ctx, it) }
    }

    fun transcribePcm(pcm16Le: ByteArray, sampleRate: Int = 16_000): Result<String> = runCatching {
        val floats = FloatArray(pcm16Le.size / 2)
        for (i in floats.indices) {
            val lo = pcm16Le[i * 2].toInt() and 0xFF
            val hi = pcm16Le[i * 2 + 1].toInt()
            val sample = (hi shl 8) or lo
            floats[i] = sample / 32768f
        }
        transcribeFloats(floats, sampleRate).getOrThrow()
    }

    fun transcribeFloats(samples: FloatArray, sampleRate: Int = 16_000): Result<String> = runCatching {
        synchronized(sttLock) {
            val rec = recognizer ?: loadRecognizer().also { recognizer = it }
            val stream = rec.createStream()
            try {
                stream.acceptWaveform(samples, sampleRate)
                rec.decode(stream)
                rec.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        }
    }

    fun speak(text: String, speakerId: Int = 0, speed: Float = 1.0f, preferKitten: Boolean = false): Result<Unit> = runCatching {
        val clean = sanitizeForEspeak(text)
        if (clean.isEmpty()) return@runCatching
        stopFlag = false

        synchronized(ttsLock) {
            val bundle = availableLocalTtsBundle(preferKitten)
                ?: error("No local TTS voice model downloaded.")
            val engine = if (tts != null && ttsBundleLoaded == bundle) {
                tts!!
            } else {
                tts?.release()
                loadTts(bundle).also {
                    tts = it
                    ttsBundleLoaded = bundle
                }
            }

            val sr = engine.sampleRate().takeIf { it > 0 } ?: 24_000
            val genCfg = GenerationConfig(
                sid = speakerId.coerceAtLeast(0),
                speed = speed.coerceIn(0.6f, 1.8f),
                extra = if (bundle == LocalVoiceBundle.TTS_KOKORO_V1) mapOf("lang" to "en-us") else null,
            )

            val generated = engine.generateWithConfig(clean, genCfg)
            if (stopFlag || generated.samples.isEmpty()) return@runCatching
            playFloatPcm(generated.samples, generated.sampleRate.takeIf { it > 0 } ?: sr)
        }
    }

    fun stopSpeaking() {
        stopFlag = true
        runCatching {
            activeTrack?.pause()
            activeTrack?.flush()
            activeTrack?.release()
        }
        activeTrack = null
    }

    fun releaseAll() {
        stopSpeaking()
        synchronized(sttLock) {
            recognizer?.release()
            recognizer = null
        }
        synchronized(ttsLock) {
            tts?.release()
            tts = null
            ttsBundleLoaded = null
        }
    }

    private fun loadRecognizer(): OfflineRecognizer {
        require(isLocalSttReady()) { "Parakeet v3 local STT model is not downloaded." }
        val p = LocalModelManager.bundleDir(ctx, LocalVoiceBundle.STT_PARAKEET_V3).absolutePath
        return OfflineRecognizer(
            null,
            OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = "$p/encoder.int8.onnx",
                        decoder = "$p/decoder.int8.onnx",
                        joiner = "$p/joiner.int8.onnx",
                    ),
                    tokens = "$p/tokens.txt",
                    modelType = "nemo_transducer",
                    numThreads = 4,
                    debug = false,
                    provider = "cpu",
                ),
                decodingMethod = "greedy_search",
            ),
        )
    }

    private fun loadTts(bundle: LocalVoiceBundle): OfflineTts {
        val espeakDir = LocalModelManager.ensureEspeakData(ctx)
            ?: error("Could not prepare espeak-ng-data for local TTS.")
        require(File(espeakDir, "phontab").isFile && File(espeakDir, "phondata").isFile) {
            "Incomplete espeak-ng-data directory."
        }
        val p = LocalModelManager.bundleDir(ctx, bundle).absolutePath
        val modelCfg = when (bundle) {
            LocalVoiceBundle.TTS_KOKORO_V1 -> OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "$p/model.onnx",
                    voices = "$p/voices.bin",
                    tokens = "$p/tokens.txt",
                    dataDir = espeakDir.absolutePath,
                    lang = "en-us",
                ),
                numThreads = 4,
                debug = false,
                provider = "cpu",
            )
            LocalVoiceBundle.TTS_KITTEN_NANO -> OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(
                    model = "$p/model.fp32.onnx",
                    voices = "$p/voices.bin",
                    tokens = "$p/tokens.txt",
                    dataDir = espeakDir.absolutePath,
                ),
                numThreads = 4,
                debug = false,
                provider = "cpu",
            )
            LocalVoiceBundle.STT_PARAKEET_V3 -> error("Not a TTS bundle")
        }
        return OfflineTts(
            null,
            OfflineTtsConfig(
                model = modelCfg,
                maxNumSentences = 1,
                silenceScale = 0.2f,
            ),
        )
    }

    private fun playFloatPcm(samples: FloatArray, sampleRate: Int) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        ).coerceAtLeast(sampleRate * 4 / 4)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuf, sampleRate * 4))
            .build()

        activeTrack = track
        try {
            track.play()
            var offset = 0
            val chunk = 4096
            while (!stopFlag && offset < samples.size) {
                val n = minOf(chunk, samples.size - offset)
                val written = track.write(samples, offset, n, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
            }
            if (!stopFlag) {
                // Allow tail buffer to drain
                val drainMs = ((minBuf.toLong() / 4L) * 1000L / sampleRate).coerceIn(80L, 400L)
                Thread.sleep(drainMs)
            }
        } finally {
            runCatching {
                track.pause()
                track.flush()
                track.release()
            }
            if (activeTrack === track) activeTrack = null
        }
    }

    companion object {
        internal fun sanitizeForEspeak(raw: String): String = raw
            .replace(Regex("[*_`#~]+"), " ")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(1_200)
    }
}
