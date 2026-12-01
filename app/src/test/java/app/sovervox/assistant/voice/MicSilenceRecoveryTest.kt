package app.sovervox.assistant.voice

import app.sovervox.assistant.voice.MicSilenceRecovery.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicSilenceRecoveryTest {

    @Test
    fun `silence inside the grace window keeps waiting`() {
        assertEquals(Action.WAIT, MicSilenceRecovery.decide(0L, 0))
        assertEquals(Action.WAIT, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS - 1, 0))
        // A recorder that only just started is given the same grace period, whatever happened before
        assertEquals(Action.WAIT, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS - 1, 5))
    }

    @Test
    fun `silence past the grace window restarts the recorder in place first`() {
        assertEquals(Action.SOFT_RESTART, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS, 0))
        assertEquals(Action.SOFT_RESTART, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS * 3, 1))
    }

    @Test
    fun `silence that survives every soft restart rebuilds with the other audio source`() {
        val exhausted = MicSilenceRecovery.MAX_SOFT_RESTARTS
        assertEquals(Action.REBUILD_WITH_OTHER_SOURCE, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS, exhausted))
        assertEquals(Action.REBUILD_WITH_OTHER_SOURCE, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS, exhausted + 1))
    }

    @Test
    fun `another app capturing keeps the listener out of the way past the grace window`() {
        // Keyboard dictation holds the mic: never restart, whatever the ladder says.
        assertEquals(Action.WAIT, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS, 0, otherClientRecording = true))
        assertEquals(Action.WAIT, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS * 10, 0, otherClientRecording = true))
        assertEquals(Action.WAIT, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS * 10, 9, otherClientRecording = true))
    }

    @Test
    fun `once the other app stops, recovery resumes from the start of the ladder`() {
        assertEquals(Action.SOFT_RESTART, MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS, 0, otherClientRecording = false))
    }

    @Test
    fun `own recordings are not treated as another app`() {
        assertFalse(MicSilenceRecovery.otherClientRecording(listOf(1041), 1041))
        assertFalse(MicSilenceRecovery.otherClientRecording(emptyList(), 1041))
    }

    @Test
    fun `a lone anonymized config is still us`() {
        // Android reports session 0 when it hides the owner; one entry cannot be somebody else.
        assertFalse(MicSilenceRecovery.otherClientRecording(listOf(0), 1041))
        assertFalse(MicSilenceRecovery.otherClientRecording(listOf(0), 0))
    }

    @Test
    fun `keyboard dictation is another app`() {
        // Ours plus FUTO's session: the foreign session is the signal.
        assertTrue(MicSilenceRecovery.otherClientRecording(listOf(1041, 1073), 1041))
        // Identity fully hidden: the count is all we have.
        assertTrue(MicSilenceRecovery.otherClientRecording(listOf(0, 0), 1041))
        // Our own recorder was rebuilt and reports no session yet.
        assertTrue(MicSilenceRecovery.otherClientRecording(listOf(1041, 1073), 0))
    }

    @Test
    fun `recovery never stalls on the same source forever`() {
        // Walk the whole ladder: exactly MAX_SOFT_RESTARTS restarts, then a source switch.
        var restarts = 0
        var action = MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS, restarts)
        while (action == Action.SOFT_RESTART) {
            restarts++
            action = MicSilenceRecovery.decide(MicSilenceRecovery.GRACE_MS, restarts)
        }
        assertEquals(MicSilenceRecovery.MAX_SOFT_RESTARTS, restarts)
        assertEquals(Action.REBUILD_WITH_OTHER_SOURCE, action)
    }
}
