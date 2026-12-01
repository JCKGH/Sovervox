package app.sovervox.assistant.voice

/**
 * Bookkeeping for a single local utterance. Cancellation never triggers a fallback, and a failure
 * carries whether audio already started, so a partly delivered reply is never repeated.
 */
internal class LocalSpeakSession(
    val epoch: Long,
    private val isCancelled: () -> Boolean,
    private val isCurrent: () -> Boolean = { true },
) {
    @Volatile
    var emittedAudio = false
        private set

    fun cancelled(): Boolean = isCancelled() || !isCurrent()

    fun markEmitted() {
        emittedAudio = true
    }

    fun outcome(error: Throwable?): LocalSpeakOutcome = when {
        cancelled() -> LocalSpeakOutcome.Canceled
        error == null -> LocalSpeakOutcome.Spoken
        else -> LocalSpeakOutcome.Failed(error, emittedAudio)
    }
}

/**
 * The old backend stop must finish before another worker can start playing. Only the short handoff is
 * serialized: no caller does synthesis, preparation or waits for playback while holding this monitor.
 */
internal class PlaybackSlot {
    private class Owner(val epoch: Long, val stop: () -> Unit)
    private var owner: Owner? = null

    @Synchronized fun claim(epoch: Long, stillWanted: () -> Boolean, stop: () -> Unit): Boolean {
        if (!stillWanted()) return false
        if ((owner?.epoch ?: Long.MIN_VALUE) > epoch) {
            runCatching { stop() } // dispose the uninstalled candidate, never the installed playback
            return false
        }
        releaseAll()
        if (!stillWanted()) return false
        owner = Owner(epoch, stop)
        return true
    }

    @Synchronized fun release(epoch: Long) {
        if (owner?.epoch == epoch) releaseAll()
    }

    @Synchronized fun releaseAll() {
        val previous = owner ?: return
        owner = null
        runCatching { previous.stop() }
    }
}
