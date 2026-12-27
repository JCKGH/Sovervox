package app.sovervox.assistant.voice

/**
 * Endpointing state machine for one voice turn.
 *
 * Silero VAD supplies the primary speech signal. Energy is only allowed to extend an utterance for a
 * short grace window after the VAD last heard speech: the old code let any frame above the initial
 * noise floor keep an utterance alive, and in a car the road noise stayed above that floor forever
 * (so the UI sat on “Listening…” until the 30 s hard cap). The noise floor also used to freeze once
 * speech began, which made the same threshold impossible to recover from.
 *
 * Road noise is steady while a voice has syllabic peaks and pauses, so the floor keeps adapting even
 * after speech starts and steady frames are gated against it.
 */
internal class SpeechEndpointTracker(
    private val silenceStopMs: Long,
    private val noSpeechTimeoutMs: Long,
    private val speechGuardMs: Long,
) {
    companion object {
        const val MIN_FLOOR = 70f
        const val MAX_FLOOR = 12_000f
        const val ENERGY_GRACE_MS = 450L
        const val ENERGY_FACTOR = 1.8f
        const val ENERGY_MIN_RMS = 260f
        const val VAD_FLOOR_FACTOR = 1.15f
        const val VAD_MIN_RMS = 110f
        /** Below this level the VAD is trusted directly; a room floor must never gate quiet speech. */
        const val QUIET_SPEECH_RMS = 700f
        const val OWNER_CONFIRM_MS = 4_000L

        private const val FLOOR_DOWN_RATE = 0.20f
        private const val FLOOR_STEADY_RATE = 0.12f
        private const val FLOOR_VAD_SPEECH_RATE = 0.008f
        private const val FLOOR_QUIET_RATE = 0.05f
        private const val STEADY_NOISE_RATIO = 1.30f
    }

    enum class Verdict { SPEECH, CONTINUE, STOP_SILENCE, STOP_NO_SPEECH }

    var noiseFloor = 180f
        private set
    var heardSpeech = false
        private set

    private var startMs = 0L
    private var lastSpeechMs = 0L
    private var lastVadSpeechMs = Long.MIN_VALUE / 2
    private var ownerConfirmedUntilMs = Long.MIN_VALUE / 2

    fun start(nowMs: Long) {
        startMs = nowMs
        lastSpeechMs = nowMs
        lastVadSpeechMs = Long.MIN_VALUE / 2
        ownerConfirmedUntilMs = Long.MIN_VALUE / 2
        heardSpeech = false
        noiseFloor = 180f
    }

    /** A recent owner-voiceprint match means the VAD/floor must not cut this real speech off. */
    fun confirmOwner(nowMs: Long) {
        ownerConfirmedUntilMs = nowMs + OWNER_CONFIRM_MS
    }

    fun onFrame(nowMs: Long, rms: Float, vadDetected: Boolean): Verdict {
        val ownerConfirmed = nowMs <= ownerConfirmedUntilMs
        // Keep learning the road/room floor after speech starts. A steady level (including one the
        // VAD mistakes for speech) is treated as background; speech frames only nudge the floor
        // slowly so a voice cannot drag it up under itself. Owner-confirmed speech never raises it.
        val floorRate = when {
            rms < noiseFloor -> FLOOR_DOWN_RATE
            ownerConfirmed -> 0f
            rms <= noiseFloor * STEADY_NOISE_RATIO -> FLOOR_STEADY_RATE
            !vadDetected -> FLOOR_QUIET_RATE
            else -> FLOOR_VAD_SPEECH_RATE
        }
        if (floorRate > 0f) {
            noiseFloor = (noiseFloor * (1f - floorRate) + rms * floorRate)
                .coerceIn(MIN_FLOOR, MAX_FLOOR)
        }

        // Quiet speech must never be gated away by a floor that rises to meet it. The floor gate is
        // only for loud, sustained VAD-positive sound that could be a road roar misclassified as
        // speech; owner-confirmed speech bypasses it too.
        val vadSpeech = vadDetected && (
            ownerConfirmed ||
                rms <= QUIET_SPEECH_RMS ||
                rms >= maxOf(noiseFloor * VAD_FLOOR_FACTOR, VAD_MIN_RMS)
            )
        val energyGrace = heardSpeech &&
            (nowMs - lastVadSpeechMs) <= ENERGY_GRACE_MS &&
            rms >= maxOf(noiseFloor * ENERGY_FACTOR, ENERGY_MIN_RMS)

        val pastGuard = (nowMs - startMs) >= speechGuardMs
        if ((vadSpeech || energyGrace) && pastGuard) {
            heardSpeech = true
            lastSpeechMs = nowMs
            if (vadSpeech) lastVadSpeechMs = nowMs
            return Verdict.SPEECH
        }

        if (heardSpeech) {
            return if (nowMs - lastSpeechMs >= silenceStopMs) Verdict.STOP_SILENCE else Verdict.CONTINUE
        }
        return if (nowMs - startMs >= noSpeechTimeoutMs) Verdict.STOP_NO_SPEECH else Verdict.CONTINUE
    }
}
