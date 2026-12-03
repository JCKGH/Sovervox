package app.sovervox.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceprintProbeTest {
    private val rate = 16_000

    /** Noise floor of a quiet room, roughly what a far-field probe carries between words. */
    private fun silence(ms: Int): FloatArray = FloatArray(rate * ms / 1000) { 0.004f }

    private fun speech(ms: Int, amplitude: Float): FloatArray =
        FloatArray(rate * ms / 1000) { i ->
            if ((i / 80) % 2 == 0) amplitude else -amplitude
        }

    @Test
    fun `leading and trailing silence is trimmed away`() {
        val clip = silence(1_200) + speech(900, 0.05f) + silence(400)
        val trimmed = VoiceprintProbe.trimToSpeech(clip)
        // speech plus the 100 ms margin on each side, well under the original 2.5 s
        assertTrue("trimmed to ${trimmed.size} samples", trimmed.size in (rate * 1_000 / 1000)..(rate * 1_200 / 1000))
        // the trimmed clip keeps the loud part
        val peak = trimmed.maxOf { kotlin.math.abs(it) }
        assertEquals(0.05f, peak, 0.0001f)
    }

    @Test
    fun `a quiet far-field phrase is normalised to the same level as a close one`() {
        val far = VoiceprintProbe.prepare(silence(800) + speech(900, 0.02f) + silence(300))
        val near = VoiceprintProbe.prepare(silence(200) + speech(900, 0.60f) + silence(300))
        assertEquals(0.85f, far.maxOf { kotlin.math.abs(it) }, 0.001f)
        assertEquals(0.85f, near.maxOf { kotlin.math.abs(it) }, 0.001f)
    }

    @Test
    fun `an already loud clip is not boosted into clipping`() {
        val loud = speech(600, 0.95f)
        val prepared = VoiceprintProbe.prepare(loud)
        assertTrue(prepared.maxOf { kotlin.math.abs(it) } <= 1f)
    }

    @Test
    fun `digitally silent clips pass through untouched`() {
        val quiet = FloatArray(rate)
        assertEquals(quiet.size, VoiceprintProbe.prepare(quiet).size)
    }

    @Test
    fun `a clip shorter than the minimum keeps its length`() {
        val short = speech(40, 0.1f)
        assertEquals(short.size, VoiceprintProbe.trimToSpeech(short).size)
    }

    @Test
    fun `trimming a clip that is all speech keeps at least a quarter second`() {
        val all = speech(800, 0.05f)
        assertTrue(VoiceprintProbe.trimToSpeech(all).size >= rate / 4)
    }
}
