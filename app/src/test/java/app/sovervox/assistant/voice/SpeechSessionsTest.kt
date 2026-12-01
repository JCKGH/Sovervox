package app.sovervox.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Session bookkeeping decides fallback vs silence; the slot decides who may release whom. */
class SpeechSessionsTest {
    private class Clock {
        var epoch = 0L
        fun bump() = ++epoch
    }

    @Test
    fun canceledBeforeAnyAudioIsCanceledNotFailed() {
        val clock = Clock()
        val e = clock.bump()
        val session = LocalSpeakSession(e, { clock.epoch != e })
        clock.bump()
        assertTrue(session.outcome(IllegalStateException("boom")) is LocalSpeakOutcome.Canceled)
    }

    @Test
    fun stoppedAfterAudioKeepsEmittedEvidence() {
        val clock = Clock()
        val e = clock.bump()
        val session = LocalSpeakSession(e, { clock.epoch != e })
        session.markEmitted()
        clock.bump()
        val outcome = session.outcome(IllegalStateException("boom"))
        assertTrue(outcome is LocalSpeakOutcome.Canceled)
        assertTrue(session.emittedAudio)
    }

    @Test
    fun failureWithoutCancellationCarriesEmittedFlag() {
        val session = LocalSpeakSession(1, { false })
        val clean = session.outcome(IllegalStateException("load")) as LocalSpeakOutcome.Failed
        assertEquals(false, clean.emittedAudio)
        session.markEmitted()
        val partial = session.outcome(IllegalStateException("write")) as LocalSpeakOutcome.Failed
        assertEquals(true, partial.emittedAudio)
    }

    @Test
    fun externalGuardCancelsEvenWithoutEpochChange() {
        var active = false
        val session = LocalSpeakSession(1, { false }, { active })
        assertEquals(LocalSpeakOutcome.Canceled, session.outcome(null))
        active = true
        assertEquals(LocalSpeakOutcome.Spoken, session.outcome(null))
    }

    @Test
    fun slotReleasesOnlyItsOwnOwner() {
        val slot = PlaybackSlot()
        var firstStops = 0
        var secondStops = 0
        assertTrue(slot.claim(1, { true }) { firstStops++ })
        assertTrue(slot.claim(2, { true }) { secondStops++ })
        slot.release(1)
        assertEquals(1, firstStops)
        assertEquals(0, secondStops)
        slot.release(2)
        assertEquals(1, secondStops)
    }

    @Test
    fun claimIsRefusedOnceStaleAndStopsNothing() {
        val slot = PlaybackSlot()
        var stops = 0
        assertEquals(false, slot.claim(3, { false }) { stops++ })
        assertEquals(0, stops)
        slot.release(3)
        assertEquals(0, stops)
    }

    @Test
    fun releaseIsIdempotent() {
        val slot = PlaybackSlot()
        var stops = 0
        slot.claim(1, { true }) { stops++ }
        slot.release(1)
        slot.release(1)
        slot.releaseAll()
        assertEquals(1, stops)
    }

    @Test fun replacingThePlaybackWaitsUntilThePreviousGlobalStopHasReturned() {
        val slot = PlaybackSlot()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val claiming = java.util.concurrent.CountDownLatch(1)
        val order = java.util.concurrent.CopyOnWriteArrayList<String>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            assertTrue(slot.claim(1, { true }) {
                entered.countDown()
                check(release.await(3, java.util.concurrent.TimeUnit.SECONDS))
                order.add("old stopped")
            })
            val old = pool.submit { slot.release(1) }
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val next = pool.submit {
                claiming.countDown()
                assertTrue(slot.claim(2, { true }) {})
                order.add("new playing")
            }
            assertTrue(claiming.await(2, java.util.concurrent.TimeUnit.SECONDS))
            try { next.get(150, java.util.concurrent.TimeUnit.MILLISECONDS) }
            catch (_: java.util.concurrent.TimeoutException) { /* previous stop is still finishing */ }
            release.countDown()
            next.get(2, java.util.concurrent.TimeUnit.SECONDS)
            old.get(2, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf("old stopped", "new playing"), order)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun delayedOlderClaimNeverDisplacesNewerOwner() {
        val slot = PlaybackSlot()
        var newerStops = 0
        var olderStops = 0
        assertTrue(slot.claim(2, { true }) { newerStops++ })
        // A worker that was slow to claim must not overwrite the reply that already took over.
        assertFalse(slot.claim(1, { true }) { olderStops++ })
        assertEquals(1, olderStops)
        assertEquals(0, newerStops)
        slot.release(1)
        assertEquals(0, newerStops)
        slot.releaseAll()
        assertEquals(1, newerStops)
    }

    @Test
    fun staleClaimInstallsNothing() {
        val slot = PlaybackSlot()
        var stops = 0
        assertFalse(slot.claim(4, { false }) { stops++ })
        slot.releaseAll()
        assertEquals(0, stops)
    }
}
