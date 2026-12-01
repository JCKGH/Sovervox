package app.sovervox.assistant.voice

import android.os.Bundle
import android.speech.tts.TextToSpeech
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The platform does not guarantee that stop callbacks precede the next speak call. */
@Implements(TextToSpeech::class)
class HeldTtsShadow : ShadowTextToSpeech() {
    companion object { val ids = LinkedBlockingQueue<String>() }
    @Implementation public override fun speak(text: CharSequence, queueMode: Int, params: Bundle?, utteranceId: String): Int {
        ids.add(utteranceId)
        return if (text == "rejected") TextToSpeech.ERROR else TextToSpeech.SUCCESS
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [HeldTtsShadow::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class AndroidSpeechCallbackTest {
    private fun platform(): ShadowTextToSpeech {
        repeat(400) {
            ShadowTextToSpeech.getLastTextToSpeechInstance()?.let { return shadowOf(it) }
            Thread.sleep(5)
        }
        error("Android TTS was not created")
    }

    @Test fun rejectedUtteranceDoesNotWaitForACallbackThatWillNeverArrive() {
        HeldTtsShadow.ids.clear()
        val backend = AndroidTtsVoice(RuntimeEnvironment.getApplication())
        val worker = Executors.newSingleThreadExecutor()
        try {
            val rejected = worker.submit { backend.speak("rejected") { true } }
            platform().onInitListener.onInit(TextToSpeech.SUCCESS)
            assertNotNull(HeldTtsShadow.ids.poll(2, TimeUnit.SECONDS))
            rejected.get(1, TimeUnit.SECONDS)
        } finally {
            backend.release()
            worker.shutdownNow()
        }
    }

    @Test fun replacementWaitsForSuccessfulPlatformInitAndStoppedTextNeverStarts() {
        HeldTtsShadow.ids.clear()
        val backend = AndroidTtsVoice(RuntimeEnvironment.getApplication())
        val worker = Executors.newFixedThreadPool(2)
        try {
            val first = worker.submit { backend.speak("first") { true } }
            val shadow = platform()
            backend.stop()
            val entered = java.util.concurrent.CountDownLatch(1)
            val second = worker.submit { backend.speak("replacement") { entered.countDown(); true } }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            assertNull("Neither reply may start before engine init", HeldTtsShadow.ids.poll(150, TimeUnit.MILLISECONDS))
            shadow.onInitListener.onInit(TextToSpeech.SUCCESS)
            val id = checkNotNull(HeldTtsShadow.ids.poll(2, TimeUnit.SECONDS))
            shadow.utteranceProgressListener.onDone(id)
            first.get(2, TimeUnit.SECONDS)
            second.get(2, TimeUnit.SECONDS)
            assertTrue("The stopped reply was also queued", HeldTtsShadow.ids.isEmpty())
        } finally {
            backend.release()
            worker.shutdownNow()
        }
    }

    @Test fun delayedStopOfFirstUtteranceDoesNotFinishItsReplacement() {
        HeldTtsShadow.ids.clear()
        val backend = AndroidTtsVoice(RuntimeEnvironment.getApplication())
        val worker = Executors.newSingleThreadExecutor()
        try {
            val first = worker.submit { backend.speak("first") { true } }
            val shadow = platform()
            shadow.onInitListener.onInit(TextToSpeech.SUCCESS)
            val oldId = checkNotNull(HeldTtsShadow.ids.poll(2, TimeUnit.SECONDS))
            backend.stop()
            first.get(2, TimeUnit.SECONDS)
            val second = worker.submit { backend.speak("second") { true } }
            val newId = checkNotNull(HeldTtsShadow.ids.poll(2, TimeUnit.SECONDS))
            assertNotEquals("The platform must be able to distinguish the two replies", oldId, newId)
            shadow.utteranceProgressListener.onStop(oldId, true)
            shadow.utteranceProgressListener.onError(oldId, TextToSpeech.ERROR_OUTPUT)
            shadow.utteranceProgressListener.onDone(oldId)
            try { second.get(100, TimeUnit.MILLISECONDS); fail("The previous voice's callback completed the new reply") }
            catch (_: java.util.concurrent.TimeoutException) { /* current utterance is still speaking */ }
            shadow.utteranceProgressListener.onDone(newId)
            second.get(2, TimeUnit.SECONDS)
        } finally {
            backend.release()
            worker.shutdownNow()
        }
    }
}
