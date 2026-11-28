package app.voxa.assistant.voice

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class ModelFileSpec(
    val name: String,
    val bytes: Long,
    val sha256: String,
    val url: String,
)

enum class LocalVoiceBundle(
    val id: String,
    val title: String,
    val sizeSummary: String,
    val files: List<ModelFileSpec>,
) {
    STT_PARAKEET_V3(
        id = "stt-parakeet-v3",
        title = "Parakeet TDT 0.6B v3 (Local STT)",
        sizeSummary = "~670 MB",
        files = listOf(
            ModelFileSpec(
                name = "encoder.int8.onnx",
                bytes = 652_184_281L,
                sha256 = "acfc2b4456377e15d04f0243af540b7fe7c992f8d898d751cf134c3a55fd2247",
                url = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/2bda32ec70b097a55adaa07d9a7173915b43cc78/encoder.int8.onnx",
            ),
            ModelFileSpec(
                name = "decoder.int8.onnx",
                bytes = 11_845_275L,
                sha256 = "179e50c43d1a9de79c8a24149a2f9bac6eb5981823f2a2ed88d655b24248db4e",
                url = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/2bda32ec70b097a55adaa07d9a7173915b43cc78/decoder.int8.onnx",
            ),
            ModelFileSpec(
                name = "joiner.int8.onnx",
                bytes = 6_355_277L,
                sha256 = "3164c13fc2821009440d20fcb5fdc78bff28b4db2f8d0f0b329101719c0948b3",
                url = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/2bda32ec70b097a55adaa07d9a7173915b43cc78/joiner.int8.onnx",
            ),
            ModelFileSpec(
                name = "tokens.txt",
                bytes = 93_939L,
                sha256 = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
                url = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/2bda32ec70b097a55adaa07d9a7173915b43cc78/tokens.txt",
            ),
        ),
    ),
    TTS_KOKORO_V1(
        id = "tts-kokoro-v1.0",
        title = "Kokoro v1.0 (Local TTS — High Quality)",
        sizeSummary = "~354 MB",
        files = listOf(
            ModelFileSpec(
                name = "model.onnx",
                bytes = 325_560_556L,
                sha256 = "b40f62b166ac8164b0627ef48a0b358eda0985e272fb03ef5252e7206305da11",
                url = "https://huggingface.co/csukuangfj/kokoro-multi-lang-v1_0/resolve/f7b96bb6bef5c5da4d3aa4f4e0498fbbf62dc78b/model.onnx",
            ),
            ModelFileSpec(
                name = "voices.bin",
                bytes = 28_200_960L,
                sha256 = "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29",
                url = "https://huggingface.co/csukuangfj/kokoro-multi-lang-v1_0/resolve/f7b96bb6bef5c5da4d3aa4f4e0498fbbf62dc78b/voices.bin",
            ),
            ModelFileSpec(
                name = "tokens.txt",
                bytes = 687L,
                sha256 = "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425",
                url = "https://huggingface.co/csukuangfj/kokoro-multi-lang-v1_0/resolve/f7b96bb6bef5c5da4d3aa4f4e0498fbbf62dc78b/tokens.txt",
            ),
        ),
    ),
    TTS_KITTEN_NANO(
        id = "tts-kitten-nano-0.8",
        title = "Kitten Nano 0.8 (Local TTS — Fast & Compact)",
        sizeSummary = "~60 MB",
        files = listOf(
            ModelFileSpec(
                name = "model.fp32.onnx",
                bytes = 56_768_002L,
                sha256 = "2174dbf67b58b7b50d7b65294f89c2c53c172834533519b853c579879a04cc22",
                url = "https://huggingface.co/csukuangfj2/kitten-nano-en-v0_8-fp32/resolve/eb4fe4f70801b2eb1c3f45be046ccd553c7575e7/model.fp32.onnx",
            ),
            ModelFileSpec(
                name = "voices.bin",
                bytes = 3_276_800L,
                sha256 = "d520519c4a3519d44fcfcd943ed0b1e3c5da5cee0eea501d922fac1a93cd24dc",
                url = "https://huggingface.co/csukuangfj2/kitten-nano-en-v0_8-fp32/resolve/eb4fe4f70801b2eb1c3f45be046ccd553c7575e7/voices.bin",
            ),
            ModelFileSpec(
                name = "tokens.txt",
                bytes = 1_064L,
                sha256 = "934a4188addc7665dd3410256bb622169242357fbb99d840d9351209b486dabb",
                url = "https://huggingface.co/csukuangfj2/kitten-nano-en-v0_8-fp32/resolve/eb4fe4f70801b2eb1c3f45be046ccd553c7575e7/tokens.txt",
            ),
        ),
    ),
    SPEAKER_TITANET(
        id = "spk-titanet-small",
        title = "TitaNet-Small (Local Owner Voiceprint)",
        sizeSummary = "~40 MB",
        files = listOf(
            ModelFileSpec(
                name = "nemo_en_titanet_small.onnx",
                bytes = 40_257_283L,
                sha256 = "ad4a1802485d8b34c722d2a9d04249662f2ece5d28a7a039063ca22f515a789e",
                url = "https://huggingface.co/csukuangfj/speaker-embedding-models/resolve/0743f301363dec56491a490f6d6cbc9d67f9a3bf/nemo_en_titanet_small.onnx",
            ),
        ),
    );

    val totalBytes: Long get() = files.sumOf { it.bytes }
}

/**
 * Manages SHA-256 verified downloads of on-device STT/TTS models and extraction of bundled espeak-ng data.
 */
object LocalModelManager {
    private const val ESPEAK_MARKER = ".espeak_v1"

    private val ESPEAK_ASSETS = listOf(
        "phontab",
        "phonindex",
        "phondata",
        "intonations",
        "en_dict",
        "lang/gmw/en",
        "lang/gmw/en-US",
        "lang/gmw/en-US-nyc",
        "lang/gmw/en-029",
        "lang/gmw/en-GB-scotland",
        "lang/gmw/en-GB-x-gbclan",
        "lang/gmw/en-GB-x-gbcwmd",
        "lang/gmw/en-GB-x-rp",
    )

    fun bundleDir(ctx: Context, bundle: LocalVoiceBundle): File =
        File(File(ctx.filesDir, "voice_models"), bundle.id)

    fun isInstalled(ctx: Context, bundle: LocalVoiceBundle): Boolean {
        val dir = bundleDir(ctx, bundle)
        if (!File(dir, ".verified").isFile) return false
        return bundle.files.all { f ->
            val target = File(dir, f.name)
            target.isFile && target.length() == f.bytes
        }
    }

    fun deleteBundle(ctx: Context, bundle: LocalVoiceBundle) {
        bundleDir(ctx, bundle).deleteRecursively()
    }

    @Synchronized
    fun ensureEspeakData(ctx: Context): File? {
        val outDir = File(ctx.filesDir, "espeak-ng-data")
        val marker = File(outDir, ESPEAK_MARKER)
        if (marker.isFile && ESPEAK_ASSETS.all { File(outDir, it).isFile }) {
            return outDir
        }
        return runCatching {
            marker.delete()
            for (rel in ESPEAK_ASSETS) {
                val dst = File(outDir, rel)
                dst.parentFile?.mkdirs()
                ctx.assets.open("espeak-ng-data/$rel").use { input ->
                    FileOutputStream(dst).use { output -> input.copyTo(output) }
                }
            }
            marker.writeText("ok")
            outDir
        }.getOrNull()
    }

    /**
     * Downloads every file in [bundle] with resume support and verifies exact byte length + SHA-256.
     */
    fun downloadBundle(
        ctx: Context,
        http: OkHttpClient,
        bundle: LocalVoiceBundle,
        onProgress: (downloadedBytes: Long, totalBytes: Long, label: String) -> Unit,
    ): Result<File> = runCatching {
        val dir = bundleDir(ctx, bundle).apply { mkdirs() }
        val verifiedMark = File(dir, ".verified")
        verifiedMark.delete()

        val downloadClient = http.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val total = bundle.totalBytes
        var doneBefore = 0L

        for (spec in bundle.files) {
            val target = File(dir, spec.name)
            if (target.isFile && target.length() == spec.bytes && sha256File(target) == spec.sha256) {
                doneBefore += spec.bytes
                onProgress(doneBefore, total, "Verified ${spec.name}")
                continue
            }

            val part = File(dir, "${spec.name}.part")
            var existing = if (part.isFile && part.length() < spec.bytes) part.length() else 0L
            if (part.isFile && part.length() >= spec.bytes) {
                part.delete()
                existing = 0L
            }

            val reqBuilder = Request.Builder()
                .url(spec.url)
                .get()
                .header("User-Agent", "VoxaAssistant/0.2")
            if (existing > 0L) {
                reqBuilder.header("Range", "bytes=$existing-")
            }

            downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code !in 200..299) {
                    error("Download failed for ${spec.name}: HTTP ${resp.code}")
                }
                val append = existing > 0L && resp.code == 206
                if (!append) existing = 0L
                val body = resp.body ?: error("Empty response for ${spec.name}")
                val buf = ByteArray(64 * 1024)
                var written = existing
                var lastReport = 0L
                body.byteStream().use { input ->
                    FileOutputStream(part, append).use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 200) {
                                lastReport = now
                                onProgress(doneBefore + written, total, "Downloading ${spec.name}…")
                            }
                        }
                    }
                }
            }

            if (part.length() != spec.bytes) {
                part.delete()
                error("Size mismatch for ${spec.name}: got ${part.length()}, expected ${spec.bytes}")
            }
            onProgress(doneBefore + spec.bytes, total, "Verifying SHA-256 for ${spec.name}…")
            val gotHash = sha256File(part)
            if (gotHash != spec.sha256) {
                part.delete()
                error("SHA-256 mismatch for ${spec.name}")
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            doneBefore += spec.bytes
        }

        verifiedMark.writeText("verified")
        onProgress(total, total, "${bundle.title} ready.")
        dir
    }

    internal fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
