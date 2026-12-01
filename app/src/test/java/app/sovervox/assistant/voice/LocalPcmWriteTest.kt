package app.sovervox.assistant.voice

import android.media.AudioTrack
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioTrack

@Implements(AudioTrack::class)
class ScriptedPcmTrack : ShadowAudioTrack() {
    companion object { val writes = ArrayDeque<Int>() }
    @Implementation
    fun write(samples: FloatArray, offset: Int, count: Int, mode: Int): Int = writes.removeFirst()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ScriptedPcmTrack::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LocalPcmWriteTest {
    private fun failedWrite(vararg responses: Int): LocalSpeakOutcome.Failed {
        val voice = LocalSherpaSpeech(RuntimeEnvironment.getApplication())
        val session = LocalSpeakSession(1, { false })
        val track = Shadow.newInstanceOf(AudioTrack::class.java)
        ScriptedPcmTrack.writes.clear()
        ScriptedPcmTrack.writes.addAll(responses.toList())
        val failure = runCatching { voice.writeChunk(track, FloatArray(16), session) }.exceptionOrNull()
        assertNotNull("Track write failed but the reply was accepted as spoken", failure)
        return session.outcome(failure) as LocalSpeakOutcome.Failed
    }
    @Test fun failedFirstWriteMayUseAnotherVoice() { assertFalse(failedWrite(AudioTrack.ERROR_DEAD_OBJECT).emittedAudio) }
    @Test fun partialWriteThenFailureMayNotUseAnotherVoice() { assertTrue(failedWrite(8, AudioTrack.ERROR_DEAD_OBJECT).emittedAudio) }
}
