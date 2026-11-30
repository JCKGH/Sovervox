package app.sovervox.assistant.voice

/** Wake recorder handoff to the UI, with recovery if no voice session ever starts. */
internal class WakeHandoff(private val elapsedMs: () -> Long) {
    @Volatile private var reservedAt: Long? = null
    val pending: Boolean get() = reservedAt != null

    // Start the grace period at *this* handoff, not the first paused iteration of a past turn.
    @Synchronized fun reserve() { reservedAt = elapsedMs() }
    @Synchronized fun consume() { reservedAt = null }

    @Synchronized fun releaseIfAbandoned(noOwner: () -> Boolean): Boolean {
        val start = reservedAt ?: return false
        if (elapsedMs() - start < 1_500L || !noOwner()) return false
        reservedAt = null
        return true
    }
}
