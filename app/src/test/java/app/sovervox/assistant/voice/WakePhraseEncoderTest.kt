package app.sovervox.assistant.voice

import app.sovervox.assistant.assistant.PendingUnlockResume
import app.sovervox.assistant.assistant.UnlockResumeAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun loadModel(): Pair<WakePhraseEncoder.Model, Set<String>> {
        val bpeFile = File("src/main/assets/kws/bpe.model")
        val tokensFile = File("src/main/assets/kws/tokens.txt")
        assertTrue("Expected kws/bpe.model to exist; run ./tools/fetch_voice_assets.sh", bpeFile.isFile)
        assertTrue("Expected kws/tokens.txt to exist", tokensFile.isFile)
        return WakePhraseEncoder.parseBpeModel(bpeFile.readBytes()) to
            WakePhraseEncoder.parseKnownTokens(tokensFile.readText())
    }

    /** Every selectable wake phrase must survive BPE encoding using only real tokens.txt entries. */
    @Test
    fun allSelectableWakePhrasesEncodeToKnownTokens() {
        val (model, known) = loadModel()
        for (phrase in listOf("Hey Vox", "Hey Sover", "Hey Sovervox")) {
            val raw = WakePhraseEncoder.encodeTokens(model, phrase)
            assertTrue("'$phrase' encoded to nothing", raw.isNotEmpty())
            val unknown = raw.filterNot { it in known }
            assertTrue("'$phrase' produced out-of-vocabulary tokens $unknown", unknown.isEmpty())
        }
    }

    /** Variant expansion must be loss-free: no alias may be dropped for being out-of-vocabulary. */
    @Test
    fun everyExpandedVariantProducesAKeywordLine() {
        val (model, known) = loadModel()
        for (phrase in listOf("Hey Vox", "Hey Sover", "Hey Sovervox")) {
            val variants = WakePhraseEncoder.expandVariants(phrase)
            val distinct = variants.distinctBy { it.uppercase() }
            val lines = WakePhraseEncoder.buildKeywordLines(model, known, distinct.joinToString(","))
                .lines()
                .filter { it.isNotBlank() }
            assertEquals("Some '$phrase' variants were dropped as out-of-vocabulary", distinct.size, lines.size)
            for (line in lines) {
                assertEquals(3, line.substringAfter(" :").split(" ").size)
                val tokens = line.substringBefore(" :").split(" ")
                assertTrue("Unknown token in keyword line: $line", tokens.all { it in known })
            }
        }
    }

    @Test
    fun soverAndSovervoxHaveTheRequiredPhoneticAliases() {
        val sover = WakePhraseEncoder.expandVariants("Hey Sover").map { it.lowercase() }
        for (alias in listOf("hey sober", "hey silver", "hey so far", "hey server", "hay sover", "hay sober")) {
            assertTrue("Missing 'Hey Sover' alias '$alias'", alias in sover)
        }
        val sovervox = WakePhraseEncoder.expandVariants("Hey Sovervox").map { it.lowercase() }
        for (alias in listOf("sober box", "sober fox", "hay sovervox", "sover vox", "soverbox")) {
            assertTrue("Missing 'Hey Sovervox' alias '$alias'", sovervox.any { it.contains(alias) })
        }
    }

    @Test
    fun unlockResumeActionsDriveTheFollowUpStep() {
        val prompt = PendingUnlockResume(prompt = "p", reason = "r", spokenInput = false)
        assertEquals(UnlockResumeAction.SUBMIT_PROMPT, prompt.action)
        assertEquals(false, prompt.fromOverlay)
        assertFalse(prompt.action.launchesPhotoFlow)

        val camera = prompt.copy(action = UnlockResumeAction.TAKE_PHOTO, fromOverlay = true)
        val gallery = prompt.copy(action = UnlockResumeAction.PICK_PHOTO, fromOverlay = true)
        assertTrue(camera.action.launchesPhotoFlow)
        assertTrue(gallery.action.launchesPhotoFlow)
        assertTrue(camera.fromOverlay)
    }
}
