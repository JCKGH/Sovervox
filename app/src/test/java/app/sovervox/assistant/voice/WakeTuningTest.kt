package app.sovervox.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the wake-word frontier: every preset must land inside 0.12..0.25, the frontier must loosen
 * with higher stored sensitivity, and legacy saved values must convert predictably.
 */
class WakeTuningTest {
    @Test
    fun `balanced preset lands on 0_135 with the 2_2 boost`() {
        val tuning = WakeTuning.forSensitivity(0.18f)
        assertEquals(0.135f, tuning.threshold, 0.0001f)
        assertEquals(2.2f, tuning.boost, 0.0001f)
    }

    @Test
    fun `legacy saved thresholds convert exactly as documented`() {
        // Existing installs saved 0.25 (old default) and 0.35 (old strict) before the preset re-shuffle.
        assertEquals(0.1875f, WakeTuning.forSensitivity(0.25f).threshold, 0.0001f)
        assertEquals(0.25f, WakeTuning.forSensitivity(0.35f).threshold, 0.0001f)
        assertEquals(0.25f, WakeTuning.forSensitivity(0.70f).threshold, 0.0001f)
        assertEquals(0.12f, WakeTuning.forSensitivity(0.10f).threshold, 0.0001f)
    }

    @Test
    fun `high preset clamps to the 0_12 floor`() {
        val tuning = WakeTuning.forSensitivity(0.14f)
        assertEquals(0.12f, tuning.threshold, 0.0001f)
        assertEquals(2.3f, tuning.boost, 0.0001f)
    }

    @Test
    fun `strict preset keeps the 2_0 boost and 0_1875 threshold`() {
        val tuning = WakeTuning.forSensitivity(0.25f)
        assertEquals(0.1875f, tuning.threshold, 0.0001f)
        assertEquals(2.0f, tuning.boost, 0.0001f)
    }

    @Test
    fun `every sensitivity lands inside the clamp range and never inverts`() {
        var previous = 0f
        var s = 0.10f
        while (s <= 0.70f) {
            val t = WakeTuning.forSensitivity(s)
            assertTrue("threshold out of range at $s: ${t.threshold}", t.threshold in 0.12f..0.25f)
            assertTrue("boost out of range at $s: ${t.boost}", t.boost in 2.0f..2.3f)
            assertTrue("threshold regressed at $s", t.threshold >= previous)
            previous = t.threshold
            s += 0.01f
        }
    }

    @Test
    fun `invalid sensitivity falls back to balanced`() {
        assertEquals(0.135f, WakeTuning.forSensitivity(0f).threshold, 0.0001f)
        assertEquals(0.135f, WakeTuning.forSensitivity(Float.NaN).threshold, 0.0001f)
    }
}
