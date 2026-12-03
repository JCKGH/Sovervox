package app.sovervox.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeLevelGateTest {

    @Test
    fun `far-field speech above the room floor opens the spotter`() {
        assertTrue(WakeLevelGate.isLoud(rms = 900f, floor = 220f))
        // a phrase at arm's length in a quiet room: still well under a near-talk VAD
        assertTrue(WakeLevelGate.isLoud(rms = 640f, floor = 220f))
        // soft, from across the room
        assertTrue(WakeLevelGate.isLoud(rms = 480f, floor = 220f))
    }

    @Test
    fun `room tone on its own does not open the spotter`() {
        // floor * 2.0 is the trigger, so quiet-room tone stays closed
        assertFalse(WakeLevelGate.isLoud(rms = 250f, floor = 220f))
        assertFalse(WakeLevelGate.isLoud(rms = 420f, floor = 220f))
    }

    @Test
    fun `the floor rises with a noisy room so the gate does not stay open`() {
        var floor = 220f
        // a steady fan is room tone, so it moves the floor like any other quiet frame
        repeat(200) {
            if (WakeLevelGate.shouldTrack(1_100f, floor)) floor = WakeLevelGate.nextFloor(floor, 1_100f)
        }
        assertTrue("floor should climb toward the room", floor > 900f)
        // speech at the same level as the room is no longer "loud" by itself
        assertFalse(WakeLevelGate.isLoud(rms = 1_100f, floor = floor))
    }

    @Test
    fun `a loud phrase does not drag the floor up`() {
        val floor = 200f
        assertTrue(WakeLevelGate.isLoud(2_400f, floor))
        assertFalse(WakeLevelGate.shouldTrack(2_400f, floor))
    }

    @Test
    fun `the floor falls again in a quiet room but is clamped`() {
        var floor = 1_100f
        repeat(500) { floor = WakeLevelGate.nextFloor(floor, 40f) }
        assertEquals(WakeLevelGate.MIN_FLOOR, floor, 0.001f)
    }

    @Test
    fun `the floor is clamped at the loud end`() {
        var floor = 200f
        repeat(2_000) { floor = WakeLevelGate.nextFloor(floor, 9_000f) }
        assertEquals(WakeLevelGate.MAX_FLOOR, floor, 0.001f)
    }

    @Test
    fun `a quiet room gets a real lift`() {
        assertEquals(WakeLevelGate.KWS_MAX_GAIN, WakeLevelGate.kwsGain(50f), 0.001f)
        assertEquals(8f, WakeLevelGate.kwsGain(100f), 0.001f)
        assertEquals(2f, WakeLevelGate.kwsGain(600f), 0.001f)
        // never attenuates a room that is already loud enough
        assertEquals(1f, WakeLevelGate.kwsGain(1_500f), 0.001f)
    }

    @Test
    fun `amplify scales and clips instead of overflowing`() {
        val out = WakeLevelGate.amplify(floatArrayOf(0.1f, -0.1f, 0.9f), 4f)
        assertEquals(0.4f, out[0], 0.0001f)
        assertEquals(-0.4f, out[1], 0.0001f)
        assertEquals(1f, out[2], 0.0001f)
        // a gain of 1 must not copy the buffer
        val same = floatArrayOf(0.5f)
        assertTrue(WakeLevelGate.amplify(same, 1f) === same)
    }
}
