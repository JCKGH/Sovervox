package app.sovervox.assistant.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechEngineTest {
    @Test
    fun pcmToWavWritesValidRiffHeader() {
        val pcm = ByteArray(3200) { 0 }
        val wav = SpeechEngine.pcmToWav(pcm, sampleRate = 16_000)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }
}
