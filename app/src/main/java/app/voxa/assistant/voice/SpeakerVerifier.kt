package app.voxa.assistant.voice

import android.content.Context
import app.voxa.assistant.config.SecretStore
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
        val emb = extractEmbedding(samples) ?: error("Could not extract voiceprint — speak clearly for 2-3 seconds.")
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
     * Returns true if the audio matches the enrolled owner voiceprint above [threshold] (default 0.55),
     * or if speaker verification isn't enrolled/ready.
     */
    fun verifySamples(samples: FloatArray, threshold: Float = 0.55f): Pair<Boolean, Float> {
        val stored = loadStoredEmbeddings()
        if (stored.isEmpty() || !isModelReady()) return true to 1f
        val probe = extractEmbedding(samples) ?: return false to 0f
        val best = stored.maxOf { cosineSimilarity(it, probe) }
        return (best >= threshold) to best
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
