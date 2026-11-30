package app.sovervox.assistant.voice

/** Debug-only counters on the existing audio thread. No timer, PCM, or voice identifiers. */
internal class WakeReadWindow(startMs: Long) {
    data class Summary(
        val spanMs: Long, val samples: Int, val reads: Int, val zero: Int,
        val silenced: Int, val speech: Int, val maxGapMs: Long, val peakRms: Int,
    )

    private var from = startMs
    private var lastRead = startMs
    private var samples = 0
    private var reads = 0
    private var zero = 0
    private var muted = 0
    private var voiced = 0
    private var gap = 0L
    private var peak = 0f

    fun read(now: Long, n: Int, rms: Float, speech: Boolean, silenced: Boolean): Summary? {
        samples += n
        reads++
        if (rms == 0f) zero++
        if (speech) voiced++
        if (silenced) muted++
        peak = maxOf(peak, rms)
        gap = maxOf(gap, now - lastRead)
        lastRead = now
        if (now - from < 15_000L) return null
        val summary = Summary(now - from, samples, reads, zero, muted, voiced, gap, peak.toInt())
        from = now
        samples = 0; reads = 0; zero = 0; muted = 0; voiced = 0; gap = 0; peak = 0f
        return summary
    }
}
