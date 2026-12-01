package app.sovervox.assistant.assistant

import android.app.KeyguardManager
import android.Manifest
import android.os.Looper
import app.sovervox.assistant.config.ConfigStore
import app.sovervox.assistant.config.SovervoxConfig
import app.sovervox.assistant.llm.ToolCallRequest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class UnlockReplyTest {
    private fun until(description: String, ready: () -> Boolean) {
        repeat(400) {
            shadowOf(Looper.getMainLooper()).idle()
            if (ready()) return
            Thread.sleep(10)
        }
        fail(description)
    }

    @Test fun unlockStopsLockedNarrationBeforeResubmittingExactlyOnce() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        val downloading = CountDownLatch(1)
        val finishDownload = CountDownLatch(1)
        MockWebServer().use { brain -> MockWebServer().use { voice ->
            fun answer(message: String) = MockResponse().setBody("""{"choices":[{"message":$message}]}""")
            brain.enqueue(answer("""{"role":"assistant","tool_calls":[{"id":"a","type":"function","function":{"name":"open_app","arguments":"{}"}}]}"""))
            brain.enqueue(answer("""{"role":"assistant","content":"Unlock first."}"""))
            brain.enqueue(answer("""{"role":"assistant","content":"Resumed once."}"""))
            voice.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    downloading.countDown()
                    finishDownload.await(8, TimeUnit.SECONDS)
                    return MockResponse().setResponseCode(503)
                }
            }
            keyguard.setKeyguardLocked(true)
            ConfigStore.save(app, SovervoxConfig(llmBaseUrl = brain.url("/").toString(), ttsBaseUrl = voice.url("/").toString(),
                useLocalTts = false, useAndroidTtsFallback = false, speakWhenLocked = true, speakReplies = false))
            val controller = AssistantController(app)
            try {
                controller.sendText("Open the requested app")
                until("locked turn must have a real unlock card and in-flight narration") {
                    controller.state.value.pendingUnlock != null && controller.state.value.speaking && downloading.count == 0L
                }
                keyguard.setKeyguardLocked(false)
                controller.onUnlockedResumePending()
                assertFalse("Unlock must revoke outgoing narration immediately, even with an unfinished download", controller.state.value.speaking)
                controller.onUnlockedResumePending() // a duplicate callback must neither cancel nor replay the new turn
                finishDownload.countDown()
                until("the unlocked turn must complete") { controller.state.value.messages.any { it.text == "Resumed once." } }
                assertEquals(3, brain.requestCount)
                assertEquals(1, voice.requestCount) // unlocked preference is muted
                assertEquals(1, controller.state.value.messages.count { it.role == ChatRole.USER })
                assertFalse(controller.state.value.messages.any { it.text == "Unlock first." })
            } finally {
                finishDownload.countDown()
                controller.stopCurrent()
            }
        } }
    }

    private fun toolAnswer(id: String, name: String, arguments: String): MockResponse {
        val escaped = arguments.replace("\\", "\\\\").replace("\"", "\\\"")
        return MockResponse().setBody(
            """{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"$id","type":"function","function":{"name":"$name","arguments":"$escaped"}}]}}]}""",
        )
    }

    private fun textAnswer(text: String) =
        MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"$text"}}]}""")

    private fun quietConfig(llm: MockWebServer, voice: MockWebServer) = SovervoxConfig(
        llmBaseUrl = llm.url("/").toString(),
        ttsBaseUrl = voice.url("/").toString(),
        useLocalTts = false,
        useAndroidTtsFallback = false,
        speakReplies = false,
        speakWhenLocked = false,
        offlineFastPathEnabled = false,
    )

    @Test fun unlockRefreshKeepsAnActionableCardButDoesNotConsumeOrDuplicateIt() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        MockWebServer().use { brain -> MockWebServer().use { voice ->
            brain.enqueue(toolAnswer("a", "ha_call_service", """{"domain":"lock","service":"lock","entity_id":"lock.entry"}"""))
            brain.enqueue(textAnswer("Unlock first."))
            brain.enqueue(textAnswer("Resumed once."))
            keyguard.setKeyguardLocked(true)
            ConfigStore.save(app, quietConfig(brain, voice))
            val controller = AssistantController(app) { "tok" }
            try {
                controller.sendText("Lock the entry door")
                until("the locked request must show an unlock card") {
                    controller.state.value.pendingUnlock != null && !controller.state.value.busy
                }
                // A callback that arrives while the keyguard is still up must not consume the card.
                controller.onUnlockedResumePending()
                assertNotNull(controller.state.value.pendingUnlock)
                assertEquals(2, brain.requestCount)

                // A fingerprint unlock is not permission to run a lock-screen request.
                keyguard.setKeyguardLocked(false)
                controller.refreshVoiceOutputState()
                assertNotNull("The user still needs a visible Continue button", controller.state.value.pendingUnlock)
                assertEquals(2, brain.requestCount)

                controller.requestUnlockAndContinue() // the actual button handler, already unlocked
                until("the pending request must resume exactly once") { controller.state.value.messages.any { it.text == "Resumed once." } }
                assertNull(controller.state.value.pendingUnlock)
                controller.onUnlockedResumePending() // duplicate after consumption
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(3, brain.requestCount)
                assertEquals(1, controller.state.value.messages.count { it.role == ChatRole.USER })
            } finally {
                controller.stopCurrent()
            }
        } }
    }

    @Test fun unlockingBeforeTheProtectedToolArrivesLeavesAVisibleHandoffAndStillRequiresApproval() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        val entered = CountDownLatch(1)
        val respond = CountDownLatch(1)
        val prompt = "Lock the fixture door"
        MockWebServer().use { brain -> MockWebServer().use { home ->
            val round = java.util.concurrent.atomic.AtomicInteger()
            brain.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (round.incrementAndGet()) {
                    1 -> {
                        entered.countDown()
                        check(respond.await(5, TimeUnit.SECONDS))
                        toolAnswer("locked", "ha_call_service", """{"domain":"lock","service":"lock","entity_id":"lock.fixture"}""")
                    }
                    2 -> textAnswer("Use the continue button.")
                    3 -> toolAnswer("resumed", "ha_call_service", """{"domain":"lock","service":"lock","entity_id":"lock.fixture"}""")
                    4 -> textAnswer("Fixture finished.")
                    else -> MockResponse().setResponseCode(500)
                }
            }
            home.enqueue(MockResponse().setBody("[]"))
            keyguard.setKeyguardLocked(true)
            ConfigStore.save(app, quietConfig(brain, home).copy(homeAssistantUrl = home.url("/").toString()))
            val controller = AssistantController(app) { "fixture" }
            try {
                controller.sendText(prompt)
                until("the locked turn must have sent its model request") { entered.count == 0L }
                keyguard.setKeyguardLocked(false) // biometric unlock *before* the protected tool is returned
                respond.countDown()
                until("the outstanding locked turn must finish") { round.get() >= 2 && !controller.state.value.busy }
                assertFalse(controller.state.value.isDeviceLocked)
                assertEquals("No invisible or lost lock-screen request", prompt, controller.state.value.pendingUnlock?.prompt)
                assertEquals(0, home.requestCount)
                controller.refreshVoiceOutputState()
                assertNotNull(controller.state.value.pendingUnlock)
                assertEquals(2, brain.requestCount) // observing an unlocked phone never runs it
                controller.requestUnlockAndContinue()
                controller.requestUnlockAndContinue() // a second tap cannot start another turn
                until("the protected action must still require its native confirmation") { controller.state.value.pendingConfirmation != null }
                assertNull(controller.state.value.pendingUnlock)
                assertEquals(0, home.requestCount)
                controller.resolveConfirmation(true)
                until("the single resumed turn must finish") { controller.state.value.messages.any { it.text == "Fixture finished." } }
                assertEquals(1, home.requestCount)
                assertEquals("/api/services/lock/lock", home.takeRequest().path)
                assertEquals(4, brain.requestCount)
                assertEquals(1, controller.state.value.messages.count { it.role == ChatRole.USER })
            } finally {
                respond.countDown()
                controller.stopCurrent()
            }
        } }
    }

    @Test fun relockMidTurnSkipsRemainingToolsAndLeavesOnlyALockedNote() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        MockWebServer().use { brain -> MockWebServer().use { voice ->
            brain.enqueue(
                MockResponse().setBody(
                    """{"choices":[{"message":{"role":"assistant","tool_calls":[
                       {"id":"a","type":"function","function":{"name":"ha_call_service","arguments":"{\"domain\":\"lock\",\"service\":\"lock\",\"entity_id\":\"lock.entry\"}"}},
                       {"id":"b","type":"function","function":{"name":"ha_call_service","arguments":"{\"domain\":\"light\",\"service\":\"turn_on\",\"entity_id\":\"light.desk\"}"}}
                    ]}}]}""",
                ),
            )
            brain.enqueue(textAnswer("should not be requested"))
            keyguard.setKeyguardLocked(false)
            ConfigStore.save(app, quietConfig(brain, voice))
            val controller = AssistantController(app) { "tok" }
            try {
                controller.sendText("Lock the door and turn the desk light on")
                until("the security action must stop on a confirmation card") { controller.state.value.pendingConfirmation != null }
                keyguard.setKeyguardLocked(true)
                controller.resolveConfirmation(true)
                assertNull(controller.state.value.pendingConfirmation)
                assertFalse(controller.state.value.speaking)
                assertFalse(controller.state.value.listening)
                assertNull("the wait status must not go stale after a tap", controller.state.value.statusLine)

                until("the interrupted turn must end with a locked-only note") {
                    controller.state.value.messages.any { it.text.startsWith("Locked again") }
                }
                assertEquals(1, brain.requestCount) // no model request after detecting the relock
                assertEquals(0, controller.state.value.messages.count { it.role == ChatRole.ASSISTANT }) // no unlocked reply
                assertTrue(controller.state.value.messages.last().text.startsWith("Locked again"))
                assertNull(controller.state.value.pendingUnlock) // no pending replay

                controller.onUnlockedResumePending() // still locked: must be a no-op
                keyguard.setKeyguardLocked(false)
                controller.refreshVoiceOutputState()
                assertEquals(1, brain.requestCount)
                assertEquals(1, controller.state.value.messages.count { it.role == ChatRole.USER })
                controller.onUnlockedResumePending() // stale callback: must not replay
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, brain.requestCount)
            } finally {
                controller.stopCurrent()
            }
        } }
    }

    @Test fun relockWhileTheModelReplyIsInFlightKeepsTheAnswerOffTheKeyguard() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        val requested = CountDownLatch(1)
        val release = CountDownLatch(1)
        MockWebServer().use { brain -> MockWebServer().use { voice ->
            brain.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requested.countDown()
                    release.await(8, TimeUnit.SECONDS)
                    return textAnswer("Unlocked answer.")
                }
            }
            keyguard.setKeyguardLocked(false)
            ConfigStore.save(app, quietConfig(brain, voice))
            val controller = AssistantController(app) { "tok" }
            try {
                controller.sendText("What is my private appointment?")
                assertTrue("the model request must be in flight", requested.await(8, TimeUnit.SECONDS))
                keyguard.setKeyguardLocked(true)
                release.countDown()
                until("the relock must convert the turn into a locked-only note") {
                    controller.state.value.messages.any { it.text.startsWith("Locked again") }
                }
                assertEquals(1, brain.requestCount)
                assertFalse(controller.state.value.messages.any { it.text == "Unlocked answer." })
                assertEquals(1, controller.state.value.messages.size)

                keyguard.setKeyguardLocked(false)
                controller.refreshVoiceOutputState()
                assertEquals(1, controller.state.value.messages.count { it.role == ChatRole.USER })
                assertEquals(1, brain.requestCount)
            } finally {
                release.countDown()
                controller.stopCurrent()
            }
        } }
    }

    @Test fun tappingApproveClearsTheCardAndVoiceWaitStatus() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        keyguard.setKeyguardLocked(false)
        val controller = AssistantController(app) { "tok" }
        val cfg = SovervoxConfig(
            homeAssistantUrl = "http://127.0.0.1:1/",
            useLocalTts = false,
            speakReplies = false,
            voiceConfirmationEnabled = true,
        )
        val turn = async(start = CoroutineStart.UNDISPATCHED) {
            controller.executeTool(
                ToolCallRequest("fixture", "ha_call_service", """{"domain":"lock","service":"lock","entity_id":"lock.entry"}"""),
                cfg,
                "fixture",
                true,
                false,
            )
        }
        assertNotNull(controller.state.value.pendingConfirmation)
        controller.resolveConfirmation(true)
        assertNull(controller.state.value.pendingConfirmation)
        assertFalse(controller.state.value.speaking)
        assertFalse(controller.state.value.listening)
        assertNull(controller.state.value.statusLine)
        turn.await()
        assertFalse(controller.state.value.speaking)
    }

    @Test fun taintedSessionConfirmsEvenARoutineHomeWrite() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        MockWebServer().use { search -> MockWebServer().use { home ->
            search.enqueue(MockResponse().setBody("""{"results":[]}"""))
            home.enqueue(MockResponse().setBody("[]"))
            val controller = AssistantController(app) { "tok" }
            val cfg = SovervoxConfig(
                homeAssistantUrl = home.url("/").toString(),
                searxngUrl = search.url("/").toString(),
                useLocalTts = false,
                speakWhenLocked = false,
            )
            controller.executeTool(ToolCallRequest("s", "web_search", """{"query":"weather"}"""), cfg, "weather", false, true)
            val turn = async(start = CoroutineStart.UNDISPATCHED) {
                controller.executeTool(
                    ToolCallRequest("h", "ha_call_service", """{"domain":"light","service":"turn_on","entity_id":"light.desk"}"""),
                    cfg,
                    "light",
                    false,
                    true,
                )
            }
            assertNotNull("a tainted routine write must still be confirmed", controller.state.value.pendingConfirmation)
            assertEquals(0, home.requestCount)
            controller.resolveConfirmation(true)
            turn.await()
            assertEquals("/api/services/light/turn_on", home.takeRequest().path)
        } }
    }
}
