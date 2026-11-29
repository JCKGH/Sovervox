package app.voxa.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WakePhraseEncoderTest {
    @Test
    fun encodesWakePhrasesWithRealBpeModel() {
        val bpeFile = File("src/main/assets/kws/bpe.model")
        val tokensFile = File("src/main/assets/kws/tokens.txt")
        assertTrue("Expected kws/bpe.model to exist; run ./tools/fetch_voice_assets.sh", bpeFile.isFile)
        assertTrue("Expected kws/tokens.txt to exist", tokensFile.isFile)

        val model = WakePhraseEncoder.parseBpeModel(bpeFile.readBytes())
        val known = WakePhraseEncoder.parseKnownTokens(tokensFile.readText())

        val lines = WakePhraseEncoder.buildKeywordLines(model, known, "Hey Voxa, Hey Computer")
        val split = lines.lines().filter { it.isNotBlank() }
        assertEquals(2, split.size)
        assertTrue(split[0].contains("@HEY_VOXA"))
        assertTrue(split[0].contains(":1.50 #0.25"))
        assertTrue(split[1].contains("@HEY_COMPUTER"))
    }

    @Test
    fun ringBufferKeepsMostRecentSamples() {
        val ring = FloatRingBuffer(4)
        ring.push(floatArrayOf(1f, 2f, 3f))
        ring.push(floatArrayOf(4f, 5f, 6f))
        val out = ring.drain()
        assertEquals(listOf(3f, 4f, 5f, 6f), out.toList())
        assertEquals(0, ring.drain().size)
    }

    @Test
    fun sanitizesTextForEspeak() {
        val clean = LocalSherpaSpeech.sanitizeForEspeak("**Done!** Check https://example.com\n\tnow.")
        assertEquals("Done! Check now.", clean)
    }

    @Test
    fun ttsStreamCallbackDeclaresExactJniInvokeSignature() {
        val method = TtsStreamCallback::class.java.getMethod("invoke", FloatArray::class.java)
        assertEquals(Int::class.javaObjectType, method.returnType)
        val variants = WakePhraseEncoder.expandVariants("Hey Sovervox")
        assertTrue(variants.any { it.equals("Hey Sovervox", ignoreCase = true) })
        assertTrue(variants.any { it.contains("Soverbox", ignoreCase = true) })
    }
}
