package app.sovervox.assistant

import android.media.AudioAttributes
import android.media.AudioManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.sovervox.assistant.assistant.AssistantController
import app.sovervox.assistant.config.ConfigStore
import app.sovervox.assistant.config.SovervoxConfig
import app.sovervox.assistant.llm.OpenAiClient
import app.sovervox.assistant.llm.ToolCallRequest
import app.sovervox.assistant.ui.AssistantOverlaySheet
import app.sovervox.assistant.ui.MainActivity
import app.sovervox.assistant.ui.VoxaTheme
import app.sovervox.assistant.voice.SpeechEngine
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** No home writes, real credentials or saved settings are used by the fixture. Live reads/audio are opt-in. */
@RunWith(AndroidJUnit4::class)
class LockAndSpeechDeviceTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun optedIn(name: String) = InstrumentationRegistry.getArguments().getString(name) == "true"

    @Test fun everydayAndProtectedRequestsUseDifferentLockedRoutes() = runBlocking {
        MockWebServer().use { fake ->
            fake.enqueue(MockResponse().setBody("[]"))
            fake.enqueue(MockResponse().setBody("[]"))
            val cfg = SovervoxConfig(homeAssistantUrl = fake.url("/").toString())
            val controller = AssistantController(ctx) { "fixture" }
            suspend fun command(d: String, s: String, id: String) = controller.executeTool(
                ToolCallRequest("test", "ha_call_service", JSONObject().put("domain", d).put("service", s).put("entity_id", id).toString()),
                cfg, "Fixture", false, true,
            )
            assertFalse(command("homeassistant", "turn_off", "light.fixture").second)
            assertEquals(1, fake.requestCount)
            val sent = fake.takeRequest()
            assertEquals("/api/services/light/turn_off", sent.path)
            assertEquals("light.fixture", JSONObject(sent.body.readUtf8()).getString("entity_id"))
            assertNull(controller.state.value.pendingUnlock)
            assertTrue(command("lock", "lock", "lock.fixture").second)
            assertNotNull(controller.state.value.pendingUnlock)
            // The real keyguard may already be gone; refresh must leave an actionable, unexecuted request.
            controller.refreshVoiceOutputState()
            assertNotNull(controller.state.value.pendingUnlock)
            assertEquals(1, fake.requestCount)
        }
    }

    /** Verify the rendered sheet, not just controller state. Never unlock or change the owner's settings. */
    @Test fun unlockedHandoffRendersAnEnabledContinueButtonWithoutSending() = runBlocking {
        assumeTrue(optedIn("renderHandoff"))
        assumeTrue("Unlock the test device normally first", !ctx.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked)
        val fixture = "Test the fixture door"
        val controller = AssistantController(ctx) { error("A deferred fixture must not ask for a credential") }
        MockWebServer().use { home ->
            home.enqueue(MockResponse().setBody("[]"))
            val (_, deferred) = controller.executeTool(
                ToolCallRequest("display", "ha_call_service", """{"domain":"lock","service":"lock","entity_id":"lock.fixture"}"""),
                SovervoxConfig(homeAssistantUrl = home.url("/").toString()), fixture, false, true,
            )
            assertTrue(deferred)
            controller.refreshVoiceOutputState()
            ActivityScenario.launch(MainActivity::class.java).use { scene ->
                // Render the production overlay with an isolated controller; no real chat is loaded or submitted.
                scene.onActivity { activity -> activity.setContent { VoxaTheme(useDynamicColors = false) {
                    AssistantOverlaySheet(controller, onDismiss = {})
                } } }
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                fun hasHandoff(): Boolean {
                    val root = automation.rootInActiveWindow ?: return false
                    if (root.packageName?.toString() != ctx.packageName) return false
                    var title = false
                    var body = false
                    var button = false
                    fun visit(node: AccessibilityNodeInfo, parent: AccessibilityNodeInfo? = null) {
                        val text = node.text?.toString().orEmpty()
                        if (node.isVisibleToUser) {
                            if (text == "Continue your lock-screen request") title = true
                            if (fixture in text) body = true
                            if (text == "Continue" && listOfNotNull(node, parent).any { it.isEnabled && it.isClickable }) button = true
                        }
                        for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, node) }
                    }
                    visit(root)
                    return title && body && button
                }
                // Never click here: the actual handler's replay/approval path has its own isolated JVM fixture.
                val end = SystemClock.elapsedRealtime() + 8_000
                while (!hasHandoff() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
                assertTrue("The unlocked sheet must show the request and a visible, enabled Continue button", hasHandoff())
                assertEquals("Rendering the card cannot issue a home command", 0, home.requestCount)
            }
        }
    }

    /** Uses the installed app's credential internally; outputs no IDs, names, states or credential. */
    @Test fun configuredLightLookupIsReadOnly() = runBlocking {
        assumeTrue(optedIn("readOnlyHome"))
        val controller = AssistantController(ctx)
        val cfg = ConfigStore.load(ctx)
        assertTrue("No Home Assistant server is configured in this Android profile", cfg.homeAssistantUrl.isNotBlank())
        val (text, blocked) = controller.executeTool(ToolCallRequest("read", "ha_list_entities", "{\"domain\":\"light\"}"),
            cfg, "Light status", false, true)
        assertFalse(blocked)
        // Categorize failures locally. Do not put the response, entity names, URL or credentials in a test log.
        val diagnostic = when {
            "token not configured" in text -> "No Home Assistant token available to Sovervox"
            "No matching Home Assistant" in text -> "Authenticated, but the server returned no light entities"
            "HTTP " in text -> Regex("HTTP [0-9]{3}").find(text)?.value ?: "HTTP failure"
            text.contains("resolve host", true) || text.contains("hostname", true) -> "DNS lookup failed"
            text.contains("timeout", true) || text.contains("timed out", true) -> "Connection timed out"
            text.contains("SSL", true) || text.contains("certificate", true) -> "TLS validation failed"
            text.contains("failed to connect", true) -> "Could not connect to the configured home"
            else -> "No recognizable light state returned by the configured home"
        }
        assertTrue(diagnostic, text.lineSequence().any { it.startsWith("light.") && " = " in it })
    }

    /** Real local synth and speakers. Optional because a device needs downloaded voices and will speak aloud. */
    @Test fun interruptAudibleLocalSpeechAndPlayOnlyItsReplacement() {
        assumeTrue(optedIn("audible"))
        MockWebServer().use { fallback ->
            fallback.enqueue(MockResponse().setResponseCode(503))
            fallback.enqueue(MockResponse().setResponseCode(503))
            val engine = SpeechEngine(ctx, OpenAiClient.defaultHttpClient())
            val prefs = ConfigStore.load(ctx)
            val cfg = SovervoxConfig(ttsBaseUrl = fallback.url("/").toString(), useLocalTts = true, useAndroidTtsFallback = false,
                preferKittenTts = prefs.preferKittenTts, localTtsSpeakerId = prefs.localTtsSpeakerId)
            assertTrue("Download a local voice first", engine.local.hasLocalTts(cfg.preferKittenTts))
            val audio = ctx.getSystemService(AudioManager::class.java)
            fun players() = audio.activePlaybackConfigurations.count { it.audioAttributes.usage == AudioAttributes.USAGE_ASSISTANT }
            fun waitForSpeech() {
                val end = SystemClock.elapsedRealtime() + 20_000
                while (players() == 0 && SystemClock.elapsedRealtime() < end) SystemClock.sleep(25)
                assertEquals("Expected one active assistant playback", 1, players())
            }
            val live = AtomicBoolean(true)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val old = pool.submit { engine.speak(cfg, null, "First voice check. This sentence should be interrupted before it finishes.") { live.get() } }
                waitForSpeech()
                live.set(false)
                engine.stopSpeaking()
                val next = pool.submit { engine.speak(cfg, null, "Second voice check. This is the only reply that should continue.") }
                waitForSpeech()
                val end = SystemClock.elapsedRealtime() + 30_000
                while (!next.isDone && SystemClock.elapsedRealtime() < end) {
                    assertTrue("Overlapping assistant players", players() <= 1)
                    SystemClock.sleep(25)
                }
                old.get(2, TimeUnit.SECONDS)
                next.get(2, TimeUnit.SECONDS)
                assertEquals("An interrupted reply must not request a fallback voice", 0, fallback.requestCount)
            } finally {
                live.set(false)
                engine.stopSpeaking()
                pool.shutdownNow()
            }
        }
    }
}
