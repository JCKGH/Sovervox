package app.sovervox.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechEndpointTrackerTest {
    private val frameMs = 32L

    private fun tracker(
        silenceStopMs: Long = 2_000L,
        noSpeechTimeoutMs: Long = 7_500L,
        speechGuardMs: Long = 260L,
    ) = SpeechEndpointTracker(silenceStopMs, noSpeechTimeoutMs, speechGuardMs)

    /** Runs [durationMs] of frames and returns the time of the first stopping verdict, if any. */
    private fun run(
        t: SpeechEndpointTracker,
        fromMs: Long,
        durationMs: Long,
        rms: Float,
        vad: Boolean,
    ): Pair<Long, SpeechEndpointTracker.Verdict>? {
        var now = fromMs
        val end = fromMs + durationMs
        while (now < end) {
            now += frameMs
            val verdict = t.onFrame(now, rms, vad)
            if (verdict == SpeechEndpointTracker.Verdict.STOP_SILENCE ||
                verdict == SpeechEndpointTracker.Verdict.STOP_NO_SPEECH
            ) {
                return now to verdict
            }
        }
        return null
    }

    @Test
    fun `road noise after speech ends the turn on the normal pause`() {
        val t = tracker()
        t.start(0L)
        // Speech: 1.2 s of a voice well above the road noise.
        assertTrue(run(t, 0L, 1_200L, rms = 3_000f, vad = true) == null)
        assertTrue(t.heardSpeech)
        // Car interior: steady road noise, VAD is honest (no speech).
        val stopped = run(t, 1_200L, 5_000L, rms = 900f, vad = false)
        assertTrue("listening never stopped", stopped != null)
        val (at, why) = stopped!!
        assertEquals(SpeechEndpointTracker.Verdict.STOP_SILENCE, why)
        // 0.45 s energy grace + 2 s configured pause; must not approach the 30 s cap.
        assertTrue("stopped too late: ${at - 1_200} ms", at - 1_200 <= 2_000L + SpeechEndpointTracker.ENERGY_GRACE_MS + 2 * frameMs)
    }

    @Test
    fun `loud road noise cannot hold the microphone open through the energy fallback`() {
        val t = tracker()
        t.start(0L)
        run(t, 0L, 800L, rms = 4_000f, vad = true)
        assertTrue(t.heardSpeech)
        // Speech stops abruptly but the road is still roaring (above the old 260/floor*1.8 fallback).
        val stopped = run(t, 800L, 6_000L, rms = 3_500f, vad = false)
        assertTrue("stuck listening under road noise", stopped != null)
        assertEquals(SpeechEndpointTracker.Verdict.STOP_SILENCE, stopped!!.second)
        assertTrue("stop was not close to the configured pause: ${stopped.first - 800} ms",
            stopped.first - 800 <= 2_000L + SpeechEndpointTracker.ENERGY_GRACE_MS + 2 * frameMs)
    }

    @Test
    fun `stubborn VAD on steady road noise is eventually outvoted by the floor`() {
        val t = tracker()
        t.start(0L)
        // Worst case: Silero calls steady road noise speech from the very first frame.
        val stopped = run(t, 0L, 14_000L, rms = 1_200f, vad = true)
        assertTrue("steady noise never ended the turn", stopped != null)
        assertTrue("noise rejected only after the hard cap: ${stopped!!.first} ms", stopped.first < 12_000L)
    }

    @Test
    fun `sustained quiet speech is not gated away by the noise floor`() {
        for (rms in listOf(200f, 250f, 300f, 600f)) {
            val t = tracker()
            t.start(0L)
            var last = SpeechEndpointTracker.Verdict.CONTINUE
            var now = 0L
            while (now < 15_000L) {
                now += frameMs
                last = t.onFrame(now, rms, vadDetected = true)
                assertTrue("quiet speech at rms=$rms stopped at ${now}ms: $last",
                    last != SpeechEndpointTracker.Verdict.STOP_SILENCE &&
                        last != SpeechEndpointTracker.Verdict.STOP_NO_SPEECH)
            }
            assertTrue("quiet speech at rms=$rms never registered", t.heardSpeech)
            assertEquals(SpeechEndpointTracker.Verdict.SPEECH, last)
        }
    }

    @Test
    fun `loud stubborn VAD noise ends before the hard duration cap`() {
        for (rms in listOf(1_200f, 3_500f, 4_000f)) {
            val t = tracker()
            t.start(0L)
            val stopped = run(t, 0L, 20_000L, rms = rms, vad = true)
            assertTrue("loud VAD noise at rms=$rms never ended", stopped != null)
            assertTrue("loud VAD noise at rms=$rms held on to ${stopped!!.first} ms", stopped.first < 14_000L)
        }
    }

    @Test
    fun `owner-confirmed loud speech is not cut off by the floor`() {
        val t = tracker()
        t.start(0L)
        assertTrue(run(t, 0L, 3_000L, rms = 3_000f, vad = true) == null)
        // The recorder re-checks the owner every 2 s and refreshes the confirmation window.
        var now = 3_000L
        while (now < 15_000L) {
            t.confirmOwner(now)
            assertTrue("owner-confirmed speech was cut at ${now}ms",
                run(t, now, 2_000L, rms = 3_000f, vad = true) == null)
            now += 2_000L
        }
        assertTrue(t.heardSpeech)
    }

    @Test
    fun `a soft trailing syllable is kept for the short grace window only`() {
        val t = tracker(silenceStopMs = 1_200L)
        t.start(0L)
        run(t, 0L, 600L, rms = 3_000f, vad = true)
        // VAD loses the soft syllable, but the level is still high; grace should preserve it briefly
        // and then end the turn rather than holding until max duration.
        val now = 600L + frameMs
        assertEquals(SpeechEndpointTracker.Verdict.SPEECH, t.onFrame(now, 3_000f, vadDetected = false))
        val stopped = run(t, now, 4_000L, rms = 3_000f, vad = false)
        assertTrue(stopped != null)
        assertEquals(SpeechEndpointTracker.Verdict.STOP_SILENCE, stopped!!.second)
        assertTrue(stopped.first - 600L <= SpeechEndpointTracker.ENERGY_GRACE_MS + 1_200L + 3 * frameMs)
    }

    @Test
    fun `normal pauses shorter than the configured window do not end speech`() {
        val t = tracker(silenceStopMs = 2_000L)
        t.start(0L)
        run(t, 0L, 1_000L, rms = 2_400f, vad = true)
        // 1.2 s pause (< 2 s)
        assertTrue(run(t, 1_000L, 1_200L, rms = 120f, vad = false) == null)
        // speech resumes
        var now = 2_200L + frameMs
        assertEquals(SpeechEndpointTracker.Verdict.SPEECH, t.onFrame(now, 2_800f, true))
        assertTrue(t.heardSpeech)
    }

    @Test
    fun `nobody speaking times out without opening the turn`() {
        val t = tracker()
        t.start(0L)
        val stopped = run(t, 0L, 10_000L, rms = 80f, vad = false)
        assertTrue(stopped != null)
        assertEquals(SpeechEndpointTracker.Verdict.STOP_NO_SPEECH, stopped!!.second)
        assertFalse(t.heardSpeech)
        assertEquals(7_520L, stopped.first)
    }

    @Test
    fun `the ready chime before the guard does not count as speech`() {
        val t = tracker()
        t.start(0L)
        assertEquals(SpeechEndpointTracker.Verdict.CONTINUE, t.onFrame(100L, 3_000f, true))
        assertFalse(t.heardSpeech)
        assertEquals(SpeechEndpointTracker.Verdict.SPEECH, t.onFrame(400L, 2_000f, true))
        assertTrue(t.heardSpeech)
    }
}
