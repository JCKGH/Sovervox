package app.sovervox.assistant.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeHandoffTest {
    @Test fun `each dark trigger gets its own handoff even after a long idle`() {
        var now = 10_000L
        val gate = WakeHandoff { now }
        gate.reserve()
        assertTrue(gate.pending)
        assertFalse(gate.releaseIfAbandoned { true })
        gate.consume()
        now += 80_000L
        gate.reserve()
        now += 42 // observed watchdog firing before the second screen had even lit
        assertFalse("the wake recorder must not reclaim a new handoff", gate.releaseIfAbandoned { true })
        assertTrue(gate.pending)
        now += 5_000L
        assertFalse("a live mic owner must not be preempted", gate.releaseIfAbandoned { false })
        assertTrue("a failed UI launch must not leave the listener deaf", gate.releaseIfAbandoned { true })
        assertFalse(gate.pending)
    }
}
