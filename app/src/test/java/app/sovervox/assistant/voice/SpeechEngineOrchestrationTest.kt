package app.sovervox.assistant.voice

import android.content.Context
import android.content.ContextWrapper
import app.sovervox.assistant.config.SovervoxConfig
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Drives the real [SpeechEngine.speak] orchestration against controllable local/cloud/platform voices.
 * Only one of them may ever be audible: the assertions are on overlap (an active-voice probe), on which
 * backend got invoked after a cancellation, and on who is allowed to stop whom.
 */
class SpeechEngineOrchestrationTest {
    /** Only a writable cache dir is needed; every audio backend is faked. */
    private class FakeContext(private val cache: File) : ContextWrapper(null) {
        override fun getCacheDir() = cache

        override fun getApplicationContext(): Context = this
    }

    private class OverlapProbe {
        private val active = AtomicInteger()
        val peak = AtomicInteger()

        fun enter() {
            val now = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            }

        fun exit() = active.decrementAndGet()

        fun current() = active.get()
    }

    private class FakeLocal(private val probe: OverlapProbe) : LocalSpeech {
        enum class Mode { SPOKEN, FAIL_BEFORE_EMIT, FAIL_AFTER_EMIT }

        @Volatile
        var available = true

        @Volatile
        var mode = Mode.SPOKEN

        val texts = CopyOnWriteArrayList<String>()
        val outcomes = CopyOnWriteArrayList<LocalSpeakOutcome>()
        val calls = ConcurrentHashMap<String, Call>()

        @Volatile
        private var current: Call? = null

        class Call {
            val playing = CountDownLatch(1)
            val release = CountDownLatch(1)
            private val entered = AtomicBoolean(false)

            @Volatile
            var cancelled = false

            fun enterProbe(probe: OverlapProbe) {
                if (entered.compareAndSet(false, true)) probe.enter()
            }

            fun exitProbe(probe: OverlapProbe) {
                if (entered.compareAndSet(true, false)) probe.exit()
            }
        }

        override fun hasLocalTts(preferKitten: Boolean) = available

        override fun isLocalSttReady() = false

        override fun transcribePcm(pcm16Le: ByteArray, sampleRate: Int): Result<String> = Result.success("")

        override fun prewarmStt() {}

        override fun prewarmTts(preferKitten: Boolean) {}

        private fun record(outcome: LocalSpeakOutcome): LocalSpeakOutcome {
            outcomes += outcome
            return outcome
        }

        override fun speakTracked(
            text: String,
            speakerId: Int,
            speed: Float,
            preferKitten: Boolean,
            isCurrent: () -> Boolean,
        ): LocalSpeakOutcome {
            val call = Call()
            calls[text] = call
            texts += text
            stopSpeaking()
            current = call
            try {
                if (call.cancelled) return record(LocalSpeakOutcome.Canceled)
                when (mode) {
                    Mode.FAIL_BEFORE_EMIT -> {
                        call.playing.countDown()
                        call.release.await(3, TimeUnit.SECONDS)
                        return record(LocalSpeakOutcome.Failed(IOException("no voice model"), false))
                    }
                    Mode.FAIL_AFTER_EMIT -> {
                        call.enterProbe(probe)
                        call.playing.countDown()
                        call.release.await(3, TimeUnit.SECONDS)
                        return record(LocalSpeakOutcome.Failed(IOException("mid stream"), true))
                    }
                    Mode.SPOKEN -> {
                        call.enterProbe(probe)
                        call.playing.countDown()
                        call.release.await(3, TimeUnit.SECONDS)
                        val outcome = if (call.cancelled || !isCurrent()) {
                            LocalSpeakOutcome.Canceled
                        } else {
                            LocalSpeakOutcome.Spoken
                        }
                        return record(outcome)
                    }
                }
            } finally {
                call.exitProbe(probe)
                if (current === call) current = null
            }
        }

        override fun stopSpeaking() {
            current?.let {
                it.cancelled = true
                it.release.countDown()
                it.exitProbe(probe)
            }
        }
    }

    private class FakeCloud(private val probe: OverlapProbe) : CloudVoice {
        val synthesized = CopyOnWriteArrayList<String>()
        val played = CopyOnWriteArrayList<String>()
        val files = CopyOnWriteArrayList<String>()
        val stopped = CopyOnWriteArrayList<String>()
        val downloads = ConcurrentHashMap<String, CountDownLatch>()
        val playGates = ConcurrentHashMap<String, CountDownLatch>()

        @Volatile
        var failDownload = false

        @Volatile
        var failStart = false

        private class Active(val text: String, val onDone: (Throwable?) -> Unit) {
            val exited = AtomicBoolean(false)
        }

        @Volatile
        private var active: Active? = null

        override fun synthesize(cfg: SovervoxConfig, apiKey: String?, text: String): ByteArray {
            synthesized += text
            downloads[text]?.await(3, TimeUnit.SECONDS)
            if (failDownload) throw IOException("offline")
            return text.toByteArray()
        }

        override fun play(file: File, stillWanted: () -> Boolean, onDone: (Throwable?) -> Unit): Boolean {
            val text = file.readText()
            // Models the window between a claim winning and the player actually starting.
            playGates[text]?.await(3, TimeUnit.SECONDS)
            if (!stillWanted()) return false
            if (failStart) {
                onDone(IOException("prepare failed"))
                return false
            }
            probe.enter()
            active = Active(text, onDone)
            // Recorded last so a test that waits for this text also sees the probe already entered.
            played += text
            files += file.name
            return true
        }

        /** Ends the current utterance with an error while it is audibly playing. */
        fun failPlayback() {
            val current = active ?: return
            active = null
            if (current.exited.compareAndSet(false, true)) probe.exit()
            current.onDone(IOException("mid stream"))
        }

        fun finishPlayback() {
            val current = active ?: return
            active = null
            if (current.exited.compareAndSet(false, true)) probe.exit()
            current.onDone(null)
        }

        override fun stop() {
            val current = active ?: return
            active = null
            stopped += current.text
            if (current.exited.compareAndSet(false, true)) probe.exit()
        }
    }

    private class FakeTts(private val probe: OverlapProbe) : SpeechTts {
        val spoken = CopyOnWriteArrayList<String>()

        @Volatile
        var blocked = true

        private class Utterance(val text: String, val stillWanted: () -> Boolean) {
            val done = CountDownLatch(1)
            val playing = AtomicBoolean(false)
            val aborted = AtomicBoolean(false)
        }

        @Volatile
        private var pending: Utterance? = null

        @Volatile
        private var current: Utterance? = null

        fun hasPending() = pending != null

        fun finishUtterance() {
            val utterance = current ?: return
            if (utterance.playing.compareAndSet(true, false)) probe.exit()
            utterance.done.countDown()
        }

        /** Models the engine finishing its asynchronous init. */
        fun becomeReady() {
            blocked = false
            val waiting = pending ?: return
            pending = null
            speakNow(waiting)
        }

        private fun speakNow(utterance: Utterance) {
            if (!utterance.stillWanted()) return
            spoken += utterance.text
            if (utterance.playing.compareAndSet(false, true)) probe.enter()
            current = utterance
        }

        override fun speak(text: String, stillWanted: () -> Boolean) {
            val utterance = Utterance(text, stillWanted)
            current = utterance
            if (blocked) {
                pending = utterance
                // The real engine stays in speak through init and playback; mirror that so the turn (and the
                // playback ownership) is held exactly as it would be on device.
                val deadline = System.currentTimeMillis() + 3_000
                while (blocked && !utterance.aborted.get() && System.currentTimeMillis() < deadline) Thread.sleep(2)
            } else {
                speakNow(utterance)
            }
            if (!utterance.aborted.get()) runCatching { utterance.done.await(3, TimeUnit.SECONDS) }
        }

        override fun stop() {
            current?.let { utterance ->
                utterance.aborted.set(true)
                if (utterance.playing.compareAndSet(true, false)) probe.exit()
                utterance.done.countDown()
            }
        }

        override fun release() = stop()
    }

    private val probe = OverlapProbe()
    private val local = FakeLocal(probe)
    private val cloud = FakeCloud(probe)
    private val tts = FakeTts(probe)
    private val cfg = SovervoxConfig(useLocalTts = true, useAndroidTtsFallback = true)

    private lateinit var pool: ExecutorService
    private lateinit var engine: SpeechEngine
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        cacheDir = Files.createTempDirectory("sovervox-speech").toFile()
        engine = SpeechEngine(FakeContext(cacheDir), OkHttpClient(), local, cloud, tts)
        pool = Executors.newFixedThreadPool(4)
    }

    @After
    fun tearDown() {
        engine.stopSpeaking()
        pool.shutdownNow()
        cacheDir.deleteRecursively()
    }

    private fun speak(text: String, isCurrent: () -> Boolean = { true }): Future<*> =
        pool.submit { engine.speak(cfg, null, text, isCurrent) }

    private fun awaitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(2)
        }
        fail(message)
    }

    private fun awaitPlayingLocal(text: String) =
        awaitUntil("local playback of '$text' never started") { local.calls[text]?.playing?.count == 0L }

    @Test
    fun replacingAReplyThatAlreadySpokeDoesNotStartAnotherBackend() {
        val first = speak("one")
        awaitPlayingLocal("one")
        val second = speak("two")
        awaitPlayingLocal("two")
        local.calls.getValue("two").release.countDown()
        second.get(3, TimeUnit.SECONDS)
        first.get(3, TimeUnit.SECONDS)

        assertTrue(local.outcomes.first() is LocalSpeakOutcome.Canceled)
        assertEquals(emptyList<String>(), cloud.synthesized)
        assertEquals(1, probe.peak.get())
    }

    @Test
    fun downloadThatLostTheRaceNeverStartsPlaying() {
        local.available = false
        cloud.downloads["one"] = CountDownLatch(1)
        val first = speak("one")
        awaitUntil("first download") { cloud.synthesized.contains("one") }
        val second = speak("two")
        awaitUntil("second playback") { cloud.played.contains("two") }
        cloud.downloads.getValue("one").countDown()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(listOf("two"), cloud.played)
        assertEquals(1, probe.peak.get())
    }

    @Test
    fun androidInitThatFinishesAfterStopStaysSilent() {
        local.available = false
        cloud.failDownload = true
        val first = speak("hello")
        awaitUntil("tts init pending") { tts.hasPending() }
        engine.stopSpeaking()
        tts.becomeReady()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(emptyList<String>(), tts.spoken)
    }

    @Test
    fun alreadyCanceledCallerLeavesTheLiveReplyAlone() {
        local.available = false
        val first = speak("one")
        awaitUntil("first playback") { cloud.played.contains("one") }
        val second = speak("two") { false }
        second.get(3, TimeUnit.SECONDS)

        assertEquals(listOf("one"), cloud.synthesized)
        assertEquals(listOf("one"), cloud.played)
        assertEquals(emptyList<String>(), cloud.stopped)
        assertEquals(1, probe.current())

        cloud.finishPlayback()
        first.get(3, TimeUnit.SECONDS)
    }

    @Test
    fun midStreamCloudErrorDoesNotStartThePlatformVoice() {
        local.available = false
        val first = speak("one")
        awaitUntil("playback") { cloud.played.contains("one") }
        cloud.failPlayback()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(emptyList<String>(), tts.spoken)
        assertEquals(listOf("one"), cloud.played)
    }

    @Test
    fun cloudStartFailureStillFallsBackToThePlatformVoice() {
        local.available = false
        cloud.failStart = true
        val first = speak("one")
        awaitUntil("tts pending") { tts.hasPending() }
        tts.becomeReady()
        awaitUntil("tts spoke") { tts.spoken.isNotEmpty() }
        tts.finishUtterance()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(listOf("one"), tts.spoken)
        assertEquals(emptyList<String>(), cloud.played)
    }

    @Test
    fun platformSpeechKeepsTheCallLiveUntilItCompletes() {
        local.available = false
        cloud.failDownload = true
        val first = speak("hello")
        awaitUntil("tts init pending") { tts.hasPending() }
        tts.becomeReady()
        awaitUntil("tts started") { tts.spoken.contains("hello") }
        // The caller (a turn's Job) must still be considered busy while the platform voice talks.
        assertFalse("speak returned before the utterance finished", first.isDone)
        tts.finishUtterance()
        first.get(3, TimeUnit.SECONDS)
        assertEquals(listOf("hello"), tts.spoken)
    }

    @Test
    fun partiallySpokenLocalFailureDoesNotReachCloud() {
        local.mode = FakeLocal.Mode.FAIL_AFTER_EMIT
        val first = speak("one")
        awaitPlayingLocal("one")
        local.calls.getValue("one").release.countDown()
        first.get(3, TimeUnit.SECONDS)

        assertTrue(local.outcomes.single() is LocalSpeakOutcome.Failed)
        assertEquals(emptyList<String>(), cloud.synthesized)
    }

    @Test
    fun localFailureBeforeAnyAudioStillFallsBackToCloud() {
        local.mode = FakeLocal.Mode.FAIL_BEFORE_EMIT
        val first = speak("one")
        awaitPlayingLocal("one")
        local.calls.getValue("one").release.countDown()
        awaitUntil("cloud fallback") { cloud.played.contains("one") }
        cloud.finishPlayback()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(listOf("one"), cloud.synthesized)
        assertEquals(1, probe.peak.get())
    }

    @Test
    fun failedLocalWorkIsNotRepeatedOnAnotherBackendAfterCallerCanceled() {
        local.mode = FakeLocal.Mode.FAIL_BEFORE_EMIT
        var active = true
        val first = speak("one") { active }
        awaitPlayingLocal("one")
        active = false
        local.calls.getValue("one").release.countDown()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(emptyList<String>(), cloud.synthesized)
    }

    @Test
    fun eachReplyGetsItsOwnFileAndStopTouchesOnlyTheOldOwner() {
        local.available = false
        val first = speak("one")
        awaitUntil("first playback") { cloud.played.contains("one") }
        val second = speak("two")
        awaitUntil("second playback") { cloud.played.contains("two") }
        first.get(3, TimeUnit.SECONDS)

        assertEquals(2, cloud.files.toSet().size)
        assertEquals(listOf("one"), cloud.stopped)
        assertEquals(1, probe.current())

        cloud.finishPlayback()
        second.get(3, TimeUnit.SECONDS)
        assertEquals(1, probe.peak.get())
    }

    @Test
    fun cloudStartThatArrivesAfterStopIsDropped() {
        local.available = false
        cloud.playGates["one"] = CountDownLatch(1)
        val first = speak("one")
        awaitUntil("download") { cloud.synthesized.contains("one") }
        engine.stopSpeaking()
        cloud.playGates.getValue("one").countDown()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(emptyList<String>(), cloud.played)
        assertEquals(0, probe.current())
    }

    @Test
    fun cloudStartThatArrivesAfterReplacementIsDroppedAndNewOwnerSurvives() {
        local.available = false
        cloud.playGates["one"] = CountDownLatch(1)
        val first = speak("one")
        awaitUntil("download") { cloud.synthesized.contains("one") }
        val second = speak("two")
        awaitUntil("second playback") { cloud.played.contains("two") }
        cloud.playGates.getValue("one").countDown()
        first.get(3, TimeUnit.SECONDS)

        assertEquals(listOf("two"), cloud.played)
        assertEquals(emptyList<String>(), cloud.stopped)
        assertEquals(1, probe.current())

        cloud.finishPlayback()
        second.get(3, TimeUnit.SECONDS)
    }
}
