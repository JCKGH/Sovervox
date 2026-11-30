package app.sovervox.assistant.voice

import app.sovervox.assistant.voice.MicSilenceRecovery.Action
import org.junit.Assert.assertEquals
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
