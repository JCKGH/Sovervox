package app.sovervox.assistant.voice

import android.content.res.AssetManager

/**
 * Minimal SentencePiece Unigram encoder for sherpa-onnx's open-vocabulary KWS zipformer model (`kws/bpe.model`).
 * Turns any user-chosen wake phrase (e.g. "Hey Voxa", "Hey Jarvis", "Computer") into the exact BPE token sequence
 * that sherpa-onnx KeywordSpotter expects.
 */
object WakePhraseEncoder {
    private const val SPACE_CHAR = '\u2581'
    private const val UNK_PENALTY = 10f

    internal data class Piece(val text: String, val score: Float, val normal: Boolean)

    internal class Model(
        val pieces: Map<String, Float>,
        val maxLen: Int,
        val unkScore: Float,
    )

    internal fun parseBpeModel(bytes: ByteArray): Model {
        val r = ProtoReader(bytes, 0, bytes.size)
        val pieces = HashMap<String, Float>()
        var minScore = 0f
        var sawNormal = false

        while (!r.done) {
            val (field, wire) = r.tag()
            if (field == 1 && wire == 2) {
                val p = parsePiece(r.message())
                if (p.normal && p.text.isNotEmpty()) {
                    pieces.putIfAbsent(p.text, p.score)
                    if (!sawNormal || p.score < minScore) {
                        minScore = p.score
                        sawNormal = true
                    }
                }
            } else {
                r.skip(wire)
            }
        }
        require(pieces.isNotEmpty()) { "Invalid SentencePiece bpe.model: no pieces" }
        val maxLen = pieces.keys.maxOf { it.codePointCount(0, it.length) }
        return Model(pieces, maxLen, minScore - UNK_PENALTY)
    }

    private fun parsePiece(r: ProtoReader): Piece {
        var text = ""
        var score = 0f
        var type = 1 // NORMAL
        while (!r.done) {
            val (field, wire) = r.tag()
            when {
                field == 1 && wire == 2 -> text = r.string()
                field == 2 && wire == 5 -> score = Float.fromBits(r.fixed32())
                field == 3 && wire == 0 -> type = r.varint().toInt()
                else -> r.skip(wire)
            }
        }
        return Piece(text, score, type == 1 || type == 4)
    }

    internal fun parseKnownTokens(tokensTxt: String): Set<String> =
        tokensTxt.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { it.substringBefore(' ') }
            .toSet()

    internal fun encodeTokens(model: Model, phrase: String): List<String> {
        val cleaned = phrase.uppercase()
            .replace(Regex("[^A-Z' ]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return emptyList()
        val norm = "$SPACE_CHAR${cleaned.replace(' ', SPACE_CHAR)}"
        val cps = norm.codePoints().toArray()
        val n = cps.size
        val best = FloatArray(n + 1)
        val from = IntArray(n + 1) { -1 }
        val piece = arrayOfNulls<String>(n + 1)

        for (start in 0 until n) {
            if (start > 0 && from[start] < 0) continue
            val here = best[start]
            var matchedSingle = false
            for (len in 1..minOf(model.maxLen, n - start)) {
                val sub = String(cps, start, len)
                val sc = model.pieces[sub] ?: continue
                val cand = here + sc
                val end = start + len
                if (from[end] < 0 || cand > best[end]) {
                    best[end] = cand
                    from[end] = start
                    piece[end] = sub
                }
                if (len == 1) matchedSingle = true
            }
            if (!matchedSingle) {
                val cand = here + model.unkScore
                val end = start + 1
                if (from[end] < 0 || cand > best[end]) {
                    best[end] = cand
                    from[end] = start
                    piece[end] = String(cps, start, 1)
                }
            }
        }

        val out = ArrayList<String>()
        var at = n
        while (at > 0) {
            out += piece[at]!!
            at = from[at]
        }
        out.reverse()
        return out
    }

    /**
     * Builds sherpa-onnx `keywords` lines for one or more comma-separated wake phrases.
     * Example output: `▁HEY ▁V O X A :1.50 #0.25 @HEY_VOXA`
     */
    fun buildKeywordLines(
        assets: AssetManager,
        rawPhrases: String,
        boost: Float = 1.5f,
        threshold: Float = 0.25f,
    ): String {
        val modelBytes = assets.open("kws/bpe.model").use { it.readBytes() }
        val knownTokens = parseKnownTokens(assets.open("kws/tokens.txt").use { it.readBytes().toString(Charsets.UTF_8) })
        val model = parseBpeModel(modelBytes)
        return buildKeywordLines(model, knownTokens, rawPhrases, boost, threshold)
    }

    internal fun buildKeywordLines(
        model: Model,
        knownTokens: Set<String>,
        rawPhrases: String,
        boost: Float = 1.5f,
        threshold: Float = 0.25f,
    ): String {
        val lines = rawPhrases.split(',', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.uppercase() }
            .mapNotNull { phrase ->
                val toks = encodeTokens(model, phrase)
                if (toks.isEmpty() || !toks.all { it in knownTokens }) return@mapNotNull null
                val label = phrase.uppercase().replace(Regex("[^A-Z0-9]+"), "_").trim('_').ifEmpty { "WAKE" }
                "${toks.joinToString(" ")} :${"%.2f".format(java.util.Locale.US, boost)} #${"%.2f".format(java.util.Locale.US, threshold)} @$label"
            }
        return lines.joinToString("\n")
    }

    /**
     * Generates lightweight phonetic/ASR spelling aliases for out-of-vocabulary or tech words so
     * sherpa-onnx's GigaSpeech zipformer KWS spots them reliably (e.g. "Hey Voxa" also listens for
     * "Hey Boxa"/"Hey Vaxa", "Hey Graphene" also listens for "Hey Grafeen"/"Hey Graphine").
     */
    fun expandVariants(rawPhrases: String): List<String> {
        val base = rawPhrases.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val out = LinkedHashSet<String>()
        for (p in base) {
            out += p
            val low = p.lowercase()
            if (Regex("\\bvox\\b", RegexOption.IGNORE_CASE).containsMatchIn(low)) {
                out += p.replace(Regex("\\bvox\\b", RegexOption.IGNORE_CASE), "Box")
                out += p.replace(Regex("\\bvox\\b", RegexOption.IGNORE_CASE), "Fox")
                out += p.replace(Regex("\\bvox\\b", RegexOption.IGNORE_CASE), "Vocks")
                out += p.replace(Regex("\\bvox\\b", RegexOption.IGNORE_CASE), "Vax")
                out += p.replace(Regex("\\bvox\\b", RegexOption.IGNORE_CASE), "Walks")
                out += p.replace(Regex("\\bvox\\b", RegexOption.IGNORE_CASE), "Folks")
            }
            if ("sovervox" in low) {
                out += p.replace(Regex("sovervox", RegexOption.IGNORE_CASE), "Sover Vox")
                out += p.replace(Regex("sovervox", RegexOption.IGNORE_CASE), "Soverbox")
                out += p.replace(Regex("sovervox", RegexOption.IGNORE_CASE), "Sovervax")
                out += p.replace(Regex("sovervox", RegexOption.IGNORE_CASE), "Sover fox")
                out += p.replace(Regex("sovervox", RegexOption.IGNORE_CASE), "Sober box")
                out += p.replace(Regex("sovervox", RegexOption.IGNORE_CASE), "Sober fox")
            }
            // Standalone "Sover" (e.g. "Hey Sover") — the ASR-friendly spellings all encode to
            // tokens that exist in kws/tokens.txt (▁SO + BER / ▁S IL VER / ▁SO ▁F AR / ▁S ER VER).
            if (Regex("\\bsover\\b", RegexOption.IGNORE_CASE).containsMatchIn(low)) {
                out += p.replace(Regex("\\bsover\\b", RegexOption.IGNORE_CASE), "Sober")
                out += p.replace(Regex("\\bsover\\b", RegexOption.IGNORE_CASE), "Silver")
                out += p.replace(Regex("\\bsover\\b", RegexOption.IGNORE_CASE), "So Far")
                out += p.replace(Regex("\\bsover\\b", RegexOption.IGNORE_CASE), "Server")
                if (low.startsWith("hey ")) {
                    out += "Hay " + p.substring(4).replace(Regex("\\bsover\\b", RegexOption.IGNORE_CASE), "Sober")
                }
            }
            if ("voxa" in low) {
                out += p.replace(Regex("voxa", RegexOption.IGNORE_CASE), "Vaxa")
                out += p.replace(Regex("voxa", RegexOption.IGNORE_CASE), "Boxa")
                out += p.replace(Regex("voxa", RegexOption.IGNORE_CASE), "Foxa")
            }
            if ("graphene" in low) {
                out += p.replace(Regex("graphene", RegexOption.IGNORE_CASE), "Grafeen")
                out += p.replace(Regex("graphene", RegexOption.IGNORE_CASE), "Graphine")
                out += p.replace(Regex("graphene", RegexOption.IGNORE_CASE), "Graffine")
                out += p.replace(Regex("graphene", RegexOption.IGNORE_CASE), "Graffeen")
            }
            if (low.startsWith("hey ")) {
                // Also accept "A ..." or "Hay ..." when speakers say "Hey" quickly
                out += "Hay " + p.substring(4)
            }
        }
        return out.toList()
    }

    private class ProtoReader(private val b: ByteArray, private var pos: Int, private val end: Int) {
        val done: Boolean get() = pos >= end

        fun varint(): Long {
            var v = 0L
            var shift = 0
            while (true) {
                require(pos < end && shift < 64) { "Truncated varint" }
                val x = b[pos++].toInt() and 0xFF
                v = v or ((x and 0x7F).toLong() shl shift)
                if (x < 0x80) return v
                shift += 7
            }
        }

        fun tag(): Pair<Int, Int> {
            val t = varint()
            return (t ushr 3).toInt() to (t and 7).toInt()
        }

        fun fixed32(): Int {
            require(end - pos >= 4) { "Truncated fixed32" }
            val v = (b[pos].toInt() and 0xFF) or
                ((b[pos + 1].toInt() and 0xFF) shl 8) or
                ((b[pos + 2].toInt() and 0xFF) shl 16) or
                ((b[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }

        fun message(): ProtoReader {
            val len = varint().toInt()
            require(len in 0..(end - pos)) { "Invalid length" }
            return ProtoReader(b, pos, pos + len).also { pos += len }
        }

        fun string(): String {
            val len = varint().toInt()
            require(len in 0..(end - pos)) { "Invalid string length" }
            return String(b, pos, len, Charsets.UTF_8).also { pos += len }
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> {
                    require(end - pos >= 8)
                    pos += 8
                }
                2 -> {
                    val len = varint().toInt()
                    require(len in 0..(end - pos))
                    pos += len
                }
                5 -> {
                    require(end - pos >= 4)
                    pos += 4
                }
                else -> error("Unsupported wire type $wire")
            }
        }
    }
}
