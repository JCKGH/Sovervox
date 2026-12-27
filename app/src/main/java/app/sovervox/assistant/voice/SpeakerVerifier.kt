package app.sovervox.assistant.voice

import android.content.Context
import app.sovervox.assistant.config.SecretStore
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import org.json.JSONArray
import java.io.File
import kotlin.math.sqrt

/**
 * On-device Speaker Verification (Voiceprint) using NVIDIA TitaNet-Small via sherpa-onnx.
 *
 * Enrolled embedding is encrypted via hardware-backed Android Keystore ([SecretStore]); raw audio
 * never leaves the phone and is never written to disk.
 */
class SpeakerVerifier(private val ctx: Context) {
    companion object {
        const val SECRET_VOICEPRINT = "owner_voiceprint_embedding"
        /** Similarity below which a multi-second capture is clearly background/non-owner sound. */
        const val BACKGROUND_NOISE_REJECT = 0.12f
        private const val SAMPLE_RATE = 16_000
        private const val MIN_SAMPLES = SAMPLE_RATE / 2 // 0.5s minimum
    }

    private val lock = Any()
    private var extractor: SpeakerEmbeddingExtractor? = null

    fun isModelReady(): Boolean = LocalModelManager.isInstalled(ctx, LocalVoiceBundle.SPEAKER_TITANET)

    fun isEnrolled(): Boolean = SecretStore.has(ctx, SECRET_VOICEPRINT)

    fun clearEnrollment() {
        SecretStore.delete(ctx, SECRET_VOICEPRINT)
    }

    fun enrollFromFloats(samples: FloatArray): Result<Int> = runCatching {
        val emb = extractEmbedding(VoiceprintProbe.prepare(samples))
            ?: error("Could not extract voiceprint — speak clearly for 2-3 seconds.")
        val existing = loadStoredEmbeddings().toMutableList()
        existing += emb
        val trimmed = existing.takeLast(3)
        val root = JSONArray()
        trimmed.forEach { vec ->
            val arr = JSONArray()
            vec.forEach { arr.put(it.toDouble()) }
            root.put(arr)
        }
        SecretStore.save(ctx, SECRET_VOICEPRINT, root.toString())
        trimmed.size
    }

    fun enrollFromWav(wavBytes: ByteArray): Result<Int> {
        if (wavBytes.size <= 44) return Result.failure(IllegalArgumentException("Recording too short."))
        return enrollFromFloats(pcm16ToFloats(wavBytes, offset = 44))
    }

    /**
     * Returns true if the audio matches the enrolled owner voiceprint above [threshold] (default 0.36
     * for short ~1-2s wake phrases, calibrated for TitaNet-Small), or if speaker verification isn't
     * enrolled/ready. Uses both centroid (mean) and per-sample max cosine similarity.
     */
    fun verifySamples(samples: FloatArray, threshold: Float = 0.36f): Pair<Boolean, Float> {
        val stored = loadStoredEmbeddings()
        if (stored.isEmpty() || !isModelReady()) return true to 1f
        val probe = extractEmbedding(VoiceprintProbe.prepare(samples)) ?: return false to 0f
        val bestSingle = stored.maxOf { cosineSimilarity(it, probe) }
        val centroid = averageNormalized(stored)
        val simCentroid = if (centroid != null) cosineSimilarity(centroid, probe) else bestSingle
        val score = maxOf(bestSingle, simCentroid)
        return (score >= threshold) to score
    }

    private fun averageNormalized(vecs: List<FloatArray>): FloatArray? {
        if (vecs.isEmpty()) return null
        val dim = vecs[0].size
        if (dim == 0 || vecs.any { it.size != dim }) return null
        val out = FloatArray(dim)
        for (v in vecs) {
            val n = sqrt(v.sumOf { it.toDouble() * it.toDouble() }).toFloat().coerceAtLeast(1e-6f)
            for (i in 0 until dim) out[i] += v[i] / n
        }
        val norm = sqrt(out.sumOf { it.toDouble() * it.toDouble() }).toFloat().coerceAtLeast(1e-6f)
        for (i in 0 until dim) out[i] /= norm
        return out
    }

    fun release() {
        synchronized(lock) {
            extractor?.release()
            extractor = null
        }
    }

    private fun extractEmbedding(samples: FloatArray): FloatArray? {
        if (samples.size < MIN_SAMPLES || !isModelReady()) return null
        synchronized(lock) {
            val ext = extractor ?: loadExtractor().also { extractor = it }
            val stream = ext.createStream()
            return try {
                stream.acceptWaveform(samples, SAMPLE_RATE)
                stream.inputFinished()
                if (!ext.isReady(stream)) return null
                ext.compute(stream).takeIf { it.isNotEmpty() && it.all(Float::isFinite) }
            } finally {
                stream.release()
            }
        }
    }

    private fun loadExtractor(): SpeakerEmbeddingExtractor {
        val dir = LocalModelManager.bundleDir(ctx, LocalVoiceBundle.SPEAKER_TITANET)
        val modelPath = File(dir, "nemo_en_titanet_small.onnx").absolutePath
        return SpeakerEmbeddingExtractor(
            null,
            SpeakerEmbeddingExtractorConfig(
                model = modelPath,
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
        )
    }

    private fun loadStoredEmbeddings(): List<FloatArray> {
        val raw = SecretStore.read(ctx, SECRET_VOICEPRINT) ?: return emptyList()
        return runCatching {
            val root = JSONArray(raw)
            buildList {
                for (i in 0 until root.length()) {
                    val arr = root.getJSONArray(i)
                    add(FloatArray(arr.length()) { j -> arr.getDouble(j).toFloat() })
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun pcm16ToFloats(bytes: ByteArray, offset: Int): FloatArray {
        val count = (bytes.size - offset) / 2
        return FloatArray(count) { i ->
            val idx = offset + i * 2
            val lo = bytes[idx].toInt() and 0xFF
            val hi = bytes[idx + 1].toInt()
            ((hi shl 8) or lo) / 32768f
        }
    }

    internal fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom <= 1e-9) 0f else (dot / denom).toFloat()
    }
}

/**
 * Probe conditioning for the owner voiceprint, kept free of Android types so it is unit-tested.
 *
 * Both steps exist for the same reason: a wake phrase spoken at arm's length arrives quieter, with
 * more leading silence, than the close-up clips used for enrolment. Without this the model scores
 * the same speaker lower from across the room and the wake is rejected as a stranger.
 */
internal object VoiceprintProbe {
    private const val SAMPLE_RATE = 16_000

    /**
     * Keeps only the speech region of a clip (20 ms frames, 100 ms margin).
     *
     * Probes are taken from a continuous ring buffer, so a late trigger leaves over a second of
     * silence in front of the phrase. TitaNet averages across the whole input, and that leading
     * silence dilutes the embedding most at a distance, where room tone is relatively loud.
     */
    fun trimToSpeech(samples: FloatArray, frame: Int = SAMPLE_RATE / 50): FloatArray {
        if (frame <= 0 || samples.size <= frame * 4) return samples
        val frames = samples.size / frame
        val energy = FloatArray(frames)
        for (f in 0 until frames) {
            var sum = 0.0
            val base = f * frame
            for (i in 0 until frame) {
                val s = samples[base + i].toDouble()
                sum += s * s
            }
            energy[f] = kotlin.math.sqrt(sum / frame).toFloat()
        }
        var peak = 0f
        for (e in energy) if (e > peak) peak = e
        if (peak <= 1e-4f) return samples
        val gate = peak * 0.10f
        var first = -1
        var last = -1
        for (f in energy.indices) {
            if (energy[f] >= gate) {
                if (first < 0) first = f
                last = f
            }
        }
        if (first < 0) return samples
        val margin = 5
        val start = (first - margin).coerceAtLeast(0) * frame
        val end = (last + margin + 1).coerceAtMost(frames) * frame
        if (end - start < SAMPLE_RATE / 4) return samples
        return samples.copyOfRange(start, end)
    }

    /**
     * Peak-normalise to 0.85 so a far-field probe reaches the model at the same level as a
     * close-up enrolment clip instead of being scored as a different, quieter speaker.
     */
    fun normaliseLevel(samples: FloatArray): FloatArray {
        var peak = 0f
        for (v in samples) {
            val a = kotlin.math.abs(v)
            if (a > peak) peak = a
        }
        if (peak <= 1e-4f || peak >= 0.84f) return samples
        val gain = 0.85f / peak
        return FloatArray(samples.size) { samples[it] * gain }
    }

    fun prepare(samples: FloatArray): FloatArray = normaliseLevel(trimToSpeech(samples))
}
