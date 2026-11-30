package app.sovervox.assistant.voice

import org.junit.Assert.*
import org.junit.Test

class WakeReadWindowTest {
    @Test fun `live quiet reads are distinguishable from a stalled recorder`() {
        val w = WakeReadWindow(0L)
        for (ms in 32L..14_976L step 32) {
            assertNull(w.read(ms, 512, rms = 0f, speech = false, silenced = true))
        }
        val quiet = w.read(15_008, 512, 0f, false, true)!!
        assertEquals(469, quiet.reads)
        assertEquals(quiet.reads, quiet.zero)
        assertEquals(quiet.reads, quiet.silenced)
        assertEquals(0, quiet.speech)
        assertEquals(32L, quiet.maxGapMs)
        val stall = w.read(45_008, 512, 380f, true, false)!!
        assertEquals(30_000L, stall.maxGapMs)
        assertEquals(512, stall.samples)
        assertEquals(1, stall.speech)
        assertEquals(0, stall.zero)
    }
}
