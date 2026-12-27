package app.sovervox.assistant.voice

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

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class LocalVoiceOption(
    val id: Int,
    val label: String,
    val code: String,
)

/**
 * On-device STT (NVIDIA Parakeet TDT 0.6B v3 int8) and streaming TTS (Kokoro v1.0 or Kitten Nano 0.8)
 * via sherpa-onnx. Audio never leaves the phone when local speech is enabled.
 */
class LocalSherpaSpeech(private val ctx: Context) : LocalSpeech {
    private val sttLock = Any()
    private val ttsLock = Any()
    private val sessionLock = Any()
    private var recognizer: OfflineRecognizer? = null
    private var tts: OfflineTts? = null
    private var ttsBundleLoaded: LocalVoiceBundle? = null

    @Volatile
    private var activeTrack: AudioTrack? = null


    /** Bumped by every stop so a running attempt notices it lost the speaker. */
    @Volatile
    private var session = 0L

    // Release heavy ~900 MB local STT/TTS ONNX models after 12 minutes of inactivity so idle RAM drops
    // from ~1 GB down to ~100 MB without impacting responsiveness during active conversations.
    private val idleUnloadExec = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "sovervox-idle-unload").apply { isDaemon = true }
    }
    private var idleUnloadTask: ScheduledFuture<*>? = null
    private val idleUnloadLock = Any()

    private fun scheduleIdleUnload() {
        synchronized(idleUnloadLock) {
            idleUnloadTask?.cancel(false)
            idleUnloadTask = idleUnloadExec.schedule(
                {
                    if (activeTrack == null) {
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
                },
                12L,
                TimeUnit.MINUTES,
            )
        }
    }

    override fun isLocalSttReady(): Boolean = LocalModelManager.isInstalled(ctx, LocalVoiceBundle.STT_PARAKEET_V3)

    override fun hasLocalTts(preferKitten: Boolean): Boolean = availableLocalTtsBundle(preferKitten) != null

    fun availableLocalTtsBundle(preferKitten: Boolean): LocalVoiceBundle? {
        val order = if (preferKitten) {
            listOf(LocalVoiceBundle.TTS_KITTEN_NANO, LocalVoiceBundle.TTS_KOKORO_V1)
        } else {
            listOf(LocalVoiceBundle.TTS_KOKORO_V1, LocalVoiceBundle.TTS_KITTEN_NANO)
        }
        return order.firstOrNull { LocalModelManager.isInstalled(ctx, it) }
    }

    /**
     * Preloads Parakeet STT in the background while the user is speaking so transcription starts
     * immediately when speech ends rather than paying ONNX load latency afterward.
     */
    override fun prewarmStt() {
        if (!isLocalSttReady()) return
        synchronized(sttLock) {
            if (recognizer == null) {
                runCatching { recognizer = loadRecognizer() }
            }
        }
    }

    /** Preloads local TTS in the background while the LLM is generating a response. */
    override fun prewarmTts(preferKitten: Boolean) {
        val bundle = availableLocalTtsBundle(preferKitten) ?: return
        synchronized(ttsLock) {
            if (tts == null || ttsBundleLoaded != bundle) {
                runCatching {
                    tts?.release()
                    tts = loadTts(bundle)
                    ttsBundleLoaded = bundle
                }
            }
        }
    }

    override fun transcribePcm(pcm16Le: ByteArray, sampleRate: Int): Result<String> = runCatching {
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
                scheduleIdleUnload()
            }
        }
    }

    /**
     * Streams synthesized sentences directly into AudioTrack via [TtsStreamCallback] so playback starts
     * as soon as the first sentence is ready instead of waiting for the entire reply.
     */
    override fun speakTracked(
        text: String,
        speakerId: Int,
        speed: Float,
        preferKitten: Boolean,
        isCurrent: () -> Boolean,
    ): LocalSpeakOutcome {
        val clean = sanitizeForEspeak(text)
        if (clean.isEmpty()) return LocalSpeakOutcome.Spoken
        val epoch = synchronized(sessionLock) {
            if (!isCurrent()) return LocalSpeakOutcome.Canceled
            silenceTrackLocked()
            ++session
        }
        val attempt = LocalSpeakSession(epoch, { session != epoch }, isCurrent)
        if (attempt.cancelled()) return LocalSpeakOutcome.Canceled

        var out: AudioTrack? = null
        try {
            // The shared engine is only held while synthesizing. Draining a started track (which can last
            // seconds) is unbounded work, so the next reply must not wait behind the lock for it.
            val rendered = synchronized(ttsLock) render@{
                if (attempt.cancelled()) return@render null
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
                val maxSid = (engine.numSpeakers() - 1).coerceAtLeast(0)
                val safeSid = speakerId.coerceIn(0, maxSid)
                val genCfg = GenerationConfig(
                    sid = safeSid,
                    speed = speed.coerceIn(0.6f, 1.8f),
                    extra = if (bundle == LocalVoiceBundle.TTS_KOKORO_V1) mapOf("lang" to "en-us") else null,
                )

                // Own track per attempt: a replacing request stops this one, it never inherits its samples.
                val track = buildAudioTrack(sr)
                out = track
                synchronized(sessionLock) {
                    if (attempt.cancelled()) return@render null
                    activeTrack = track
                }
                var started = false
                var totalFramesWritten = 0L

                val cb = TtsStreamCallback { chunk ->
                    if (attempt.cancelled()) return@TtsStreamCallback false
                    if (chunk.isEmpty()) return@TtsStreamCallback true
                    if (!started) {
                        synchronized(sessionLock) {
                            if (attempt.cancelled()) return@TtsStreamCallback false
                            track.play()
                            started = true
                        }
                    }
                    val written = try {
                        writeChunk(track, chunk, attempt)
                    } catch (t: Throwable) {
                        if (attempt.cancelled()) 0 else throw t
                    }
                    totalFramesWritten += written
                    if (attempt.cancelled()) false else written == chunk.size
                }
                engine.generateWithConfigAndCallback(clean, genCfg, cb)
                cb.failure()?.let { throw it }
                check(totalFramesWritten > 0L || attempt.cancelled()) { "Local TTS returned no audio." }
                Rendered(track, totalFramesWritten, sr)
            }

            if (rendered != null && rendered.frames > 0L && !attempt.cancelled()) {
                drain(rendered.track, rendered.frames, rendered.sampleRate, attempt)
            }
            return attempt.outcome(null)
        } catch (t: Throwable) {
            return attempt.outcome(t)
        } finally {
            out?.let { track ->
                synchronized(sessionLock) {
                    if (activeTrack === track) activeTrack = null
                    if (attempt.cancelled()) {
                        runCatching { track.pause() }
                        runCatching { track.flush() }
                    } else {
                        runCatching { track.stop() }
                    }
                    runCatching { track.release() }
                }
            }
            scheduleIdleUnload()
        }
    }

    private class Rendered(val track: AudioTrack, val frames: Long, val sampleRate: Int)

    /** Waits for the buffer to reach the speaker so the reply's tail is not chopped off. */
    private fun drain(track: AudioTrack, frames: Long, sampleRate: Int, attempt: LocalSpeakSession) {
        val maxWaitMs = ((frames * 1000L / sampleRate) + 1_500L).coerceAtMost(90_000L)
        val deadline = System.currentTimeMillis() + maxWaitMs
        var lastHead = -1L
        var stuckTicks = 0
        while (!attempt.cancelled() && System.currentTimeMillis() < deadline) {
            val head = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            if (head >= frames) break
            if (head == lastHead) {
                stuckTicks++
                if (stuckTicks > 25) break // ~1.25s stalled safety break
            } else {
                lastHead = head
                stuckTicks = 0
            }
            Thread.sleep(((frames - head) * 1000L / sampleRate).coerceIn(20L, 60L))
        }
        if (!attempt.cancelled()) Thread.sleep(120L)
    }

    internal fun writeChunk(track: AudioTrack, samples: FloatArray, attempt: LocalSpeakSession): Int {
        var offset = 0
        while (!attempt.cancelled() && offset < samples.size) {
            val n = minOf(4096, samples.size - offset)
            val written = track.write(samples, offset, n, AudioTrack.WRITE_BLOCKING)
            if (written <= 0) {
                if (attempt.cancelled()) break
                error("AudioTrack rejected a PCM write ($written).")
            }
            attempt.markEmitted()
            offset += written
        }
        return offset
    }

    private fun buildAudioTrack(sampleRate: Int): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        ).coerceAtLeast(sampleRate * 4 / 4)

        return AudioTrack.Builder()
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
            .setBufferSizeInBytes(maxOf(minBuf, sampleRate * 4 * 4))
            .build().apply {
                runCatching { setStartThresholdInFrames(sampleRate / 10) }
                AudioRoute.applyPreferredOutput(ctx, this)
            }
    }

    private fun silenceTrackLocked() {
        val track = activeTrack ?: return
        activeTrack = null
        runCatching { track.pause() }
        runCatching { track.flush() }
    }

    override fun stopSpeaking() {
        synchronized(sessionLock) {
            ++session
            silenceTrackLocked() // The interrupted worker still releases its own track in finally.
        }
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
            LocalVoiceBundle.STT_PARAKEET_V3, LocalVoiceBundle.SPEAKER_TITANET -> error("Not a TTS bundle")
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

    companion object {
        /** Curated Kokoro v1.0 multi-lang English speaker IDs matching voices.bin */
        val KOKORO_VOICES: List<LocalVoiceOption> = listOf(
            LocalVoiceOption(3, "Heart — US Female (Warm, default)", "af_heart"),
            LocalVoiceOption(2, "Bella — US Female (Clear)", "af_bella"),
            LocalVoiceOption(0, "Alloy — US Female", "af_alloy"),
            LocalVoiceOption(1, "Aoede — US Female", "af_aoede"),
            LocalVoiceOption(6, "Nicole — US Female (Soft)", "af_nicole"),
            LocalVoiceOption(7, "Nova — US Female", "af_nova"),
            LocalVoiceOption(9, "Sarah — US Female", "af_sarah"),
            LocalVoiceOption(10, "Sky — US Female", "af_sky"),
            LocalVoiceOption(11, "Adam — US Male", "am_adam"),
            LocalVoiceOption(12, "Echo — US Male", "am_echo"),
            LocalVoiceOption(14, "Fenrir — US Male", "am_fenrir"),
            LocalVoiceOption(16, "Michael — US Male (Clear)", "am_michael"),
            LocalVoiceOption(18, "Puck — US Male", "am_puck"),
            LocalVoiceOption(20, "Alice — UK Female", "bf_alice"),
            LocalVoiceOption(21, "Emma — UK Female", "bf_emma"),
            LocalVoiceOption(25, "George — UK Male", "bm_george"),
            LocalVoiceOption(26, "Lewis — UK Male", "bm_lewis"),
        )

        /** Kitten Nano 0.8 speaker IDs (0-7: pairs of male/female expressive voices) */
        val KITTEN_VOICES: List<LocalVoiceOption> = listOf(
            LocalVoiceOption(7, "Kitten Female 5 (Clear, default)", "expr_voice_5_f"),
            LocalVoiceOption(6, "Kitten Male 5", "expr_voice_5_m"),
            LocalVoiceOption(5, "Kitten Female 4", "expr_voice_4_f"),
            LocalVoiceOption(4, "Kitten Male 4", "expr_voice_4_m"),
            LocalVoiceOption(3, "Kitten Female 3", "expr_voice_3_f"),
            LocalVoiceOption(2, "Kitten Male 3", "expr_voice_3_m"),
            LocalVoiceOption(1, "Kitten Female 2", "expr_voice_2_f"),
            LocalVoiceOption(0, "Kitten Male 2", "expr_voice_2_m"),
        )

        internal fun sanitizeForEspeak(raw: String): String = raw
            .replace(Regex("[*_`#~]+"), " ")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(1_200)
    }
}
