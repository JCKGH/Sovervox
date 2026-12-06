package app.sovervox.assistant.assistant

import android.app.KeyguardManager
import app.sovervox.assistant.config.SovervoxConfig
import app.sovervox.assistant.llm.ToolCallRequest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LockedHomeDispatchTest {
    private val server = MockWebServer()
    private lateinit var controller: AssistantController
    private lateinit var config: SovervoxConfig

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        controller = AssistantController(app) { "fixture" }
        server.start()
        config = SovervoxConfig(homeAssistantUrl = server.url("/").toString())
    }

    @After fun tearDown() { server.shutdown() }

    private fun call(domain: String, service: String, id: String?, data: String? = null, lockedAtStart: Boolean = true): Pair<String, Boolean> {
        val args = JSONObject().put("domain", domain).put("service", service).put("entity_id", id).put("data_json", data)
        return callRaw(args, lockedAtStart)
    }

    private fun callRaw(args: JSONObject, lockedAtStart: Boolean = true): Pair<String, Boolean> = runBlocking {
        controller.executeTool(ToolCallRequest("fixture", "ha_call_service", args.toString()), config, "fixture", false, lockedAtStart)
    }

    @Test fun lockedLightThroughGenericTurnOnGetsANarrowLightRequestNotAnUnlockCard() {
        server.enqueue(MockResponse().setBody("[]"))
        val (message, blocked) = call("homeassistant", "turn_on", "light.kitchen")
        assertFalse(message, blocked)
        assertNull(controller.state.value.pendingUnlock)
        assertEquals(1, server.requestCount)
        val sent = server.takeRequest()
        assertEquals("/api/services/light/turn_on", sent.path)
        assertEquals("light.kitchen", JSONObject(sent.body.readUtf8()).getString("entity_id"))
    }

    @Test fun everydayServicesReachOnlyTheirExplicitTargets() {
        for ((d, s, id, data) in listOf(
            listOf("light", "turn_on", "light.desk", "{\"brightness_pct\":45}"),
            listOf("homeassistant", "turn_off", "switch.lamp", "{}"),
            listOf("homeassistant", "turn_off", "switch.garage_lights", "{}"),
            listOf("climate", "set_temperature", "climate.hall", "{\"temperature\":20}"),
            listOf("fan", "set_percentage", "fan.room", "{\"percentage\":50}"),
            listOf("humidifier", "set_humidity", "humidifier.room", "{\"humidity\":45}"),
        )) {
            server.enqueue(MockResponse().setBody("[]"))
            val (message, blocked) = call(d, s, id, data)
            assertFalse(message, blocked)
            assertTrue(message, message.startsWith("Called "))
            val sent = server.takeRequest()
            assertEquals("/api/services/${id.substringBefore('.')}/$s", sent.path)
            val body = JSONObject(sent.body.readUtf8())
            assertEquals(id, body.remove("entity_id"))
            assertEquals(JSONObject(data).toString(), body.toString())
        }
        server.enqueue(MockResponse().setBody("[]"))
        val (message, blocked) = callRaw(
            JSONObject().put("domain", "light").put("service", "turn_off").put("entity_id", JSONArray(listOf("light.desk", "light.hall"))),
        )
        assertFalse(message, blocked)
        val group = server.takeRequest()
        assertEquals("/api/services/light/turn_off", group.path)
        assertEquals("[\"light.desk\",\"light.hall\"]", JSONObject(group.body.readUtf8()).getJSONArray("entity_id").toString())
        assertNull(controller.state.value.pendingUnlock)
    }

    @Test fun locksSecurityHelpersAndUnscopedActionsNeverReachHomeWhileLocked() {
        server.enqueue(MockResponse().setBody("[]")) // An unexpected POST should fail immediately, not time out.
        for ((d, s, id, data) in listOf(
            listOf("lock", "lock", "lock.entry", null), listOf("alarm_control_panel", "alarm_arm_home", "alarm_control_panel.house", null),
            listOf("cover", "close_cover", "cover.garage", null), listOf("homeassistant", "turn_off", "input_boolean.entry", null),
            listOf("scene", "turn_on", "scene.evening", null), listOf("script", "turn_on", "script.morning", null),
            listOf("automation", "trigger", "automation.evening", null), listOf("siren", "turn_off", "siren.hall", null),
            listOf("switch", "turn_off", "switch.garage_door", null), listOf("switch", "turn_on", "switch.camera_privacy", null),
            listOf("switch", "turn_on", "switch.gate2", null), listOf("switch", "turn_on", "switch.entry_bolt", null),
            listOf("light", "turn_on", "all", null),
            listOf("homeassistant", "turn_on", null, null), listOf("light", "turn_on", "light.desk", "{\"area_id\":\"hall\"}"),
            listOf("light", "unknown", "light.desk", null),
        )) {
            server.enqueue(MockResponse().setBody("[]")) // a regression should fail, not hang
            assertTrue("$d.$s / $id", call(d!!, s!!, id, data).second)
            assertNotNull(controller.state.value.pendingUnlock)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun ambiguousOrMalformedDataIsRejectedRatherThanBroadeningTheCall() {
        for (data in listOf("not-json", "{} {}", "{\"entity_id\":\"light.other\"}")) {
            server.enqueue(MockResponse().setBody("[]"))
            assertTrue(call("light", "turn_on", "light.desk", data).first.startsWith("Invalid"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun blankEmptyAndMismatchedTargetsAreRejectedBeforeTheUnlockChoice() {
        val cases = listOf(
            listOf("light", "turn_on", "", null),                 // explicit empty string
            listOf("light", "turn_on", "   ", null),              // blank string
            listOf("light", "turn_on", "light.desk,", null),      // trailing empty element
            listOf("light", "turn_on", "light.desk,,light.hall", null),
            listOf("light", "turn_on", " desk", null),            // no domain
            listOf("light", "turn_on", "light.Desk", null),       // entity IDs are lowercase
            listOf("light", "turn_on", "light.desk extra", null),
            listOf("light", "turn_on", "switch.lamp", null),      // explicit domain mismatch
            listOf("homeassistant", "turn_on", "light.desk,lock.entry", null), // mixed domains
            listOf("light", "turn_on", "", "{\"entity_id\":\"light.desk\"}"),  // conflicting blank
            listOf("light", "turn_on", null, "{\"entity_id\":\"\"}"),
            listOf("light", "turn_on", null, "{\"entity_id\":[]}"),
            listOf("light", "turn_on", null, "{\"entity_id\":[\"light.desk\",\"\"]}"),
            listOf("light", "turn_on", null, "{\"entity_id\":\"light.desk,switch.lamp\"}"),
        )
        for ((d, s, id, data) in cases) {
            val (message, blocked) = call(d!!, s!!, id, data)
            assertTrue("$d.$s [$id] -> $message", message.startsWith("Invalid"))
            assertFalse("$d.$s [$id] must not reach the unlock card", blocked)
            assertNull("$d.$s [$id] left a pending card", controller.state.value.pendingUnlock)
        }
        // The tool may pass entity_id as a JSON array instead of a string.
        for (args in listOf(
            JSONObject().put("domain", "light").put("service", "turn_on").put("entity_id", JSONArray()),
            JSONObject().put("domain", "light").put("service", "turn_on").put("entity_id", JSONArray(listOf("light.desk", ""))),
            JSONObject().put("domain", "homeassistant").put("service", "turn_on").put("entity_id", JSONArray(listOf("light.desk", "lock.entry"))),
            JSONObject().put("domain", "light").put("service", "turn_on").put("entity_id", JSONArray(listOf("desk"))),
        )) {
            val (message, blocked) = callRaw(args)
            assertTrue("$args -> $message", message.startsWith("Invalid"))
            assertFalse("$args must not reach the unlock card", blocked)
            assertNull("$args left a pending card", controller.state.value.pendingUnlock)
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun absentTargetsStayBehindUnlockAndAskToResolveTheDevice() {
        for (data in listOf(null, "{}")) {
            val (_, blocked) = call("light", "turn_on", null, data)
            assertTrue(blocked)
            val card = requireNotNull(controller.state.value.pendingUnlock)
            assertTrue(card.reason, card.reason.contains("which device", ignoreCase = true))
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun plainlyNamedGarageLightsStayEverydayWhileGarageDoorRelaysNeedUnlock() {
        server.enqueue(MockResponse().setBody("[]"))
        assertFalse(call("homeassistant", "turn_off", "switch.garage_lights").second)
        assertNull(controller.state.value.pendingUnlock)
        assertEquals("/api/services/switch/turn_off", server.takeRequest().path)
        assertTrue(call("switch", "turn_off", "switch.garage_door").second)
        assertNotNull(controller.state.value.pendingUnlock)
        assertEquals(1, server.requestCount)
    }

    @Test fun concatenatedEntryNamesStayBehindUnlockWhileTheirLightsStayEveryday() {
        // "frontdoor" / "garagedoor" have no underscore before the keyword; they must still be protected.
        for (id in listOf("switch.frontdoor", "switch.backdoor", "switch.garagedoor", "switch.front_gate")) {
            assertTrue(id, call("switch", "turn_off", id).second)
            assertNotNull(id, controller.state.value.pendingUnlock)
        }
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody("[]"))
        assertFalse(call("homeassistant", "turn_off", "switch.frontdoor_lights").second)
        assertEquals("/api/services/switch/turn_off", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test fun relockingDuringConfirmationStopsThePreviouslyUnlockedSecurityCommand() = runBlocking {
        val keyguard = shadowOf(RuntimeEnvironment.getApplication().getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(false)
        server.enqueue(MockResponse().setBody("[]"))
        val turn = async(start = CoroutineStart.UNDISPATCHED) {
            controller.executeTool(ToolCallRequest("fixture", "ha_call_service", """{"domain":"lock","service":"lock","entity_id":"lock.fixture"}"""), config, "fixture", false, false)
        }
        assertNotNull(controller.state.value.pendingConfirmation)
        keyguard.setKeyguardLocked(true)
        controller.resolveConfirmation(true)
        assertTrue(turn.await().second)
        assertNull("A request that began unlocked must never become a replayable unlock card", controller.state.value.pendingUnlock)
        assertEquals(0, server.requestCount)
    }

    @Test fun relockDuringRoutineDispatchNeverSendsOrQueuesThePrivateRequest() {
        val app = RuntimeEnvironment.getApplication()
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(false)
        controller = AssistantController(app) { keyguard.setKeyguardLocked(true); "fixture" }
        server.enqueue(MockResponse().setBody("[]"))
        assertTrue(call("light", "turn_on", "light.desk", lockedAtStart = false).second)
        assertNull(controller.state.value.pendingUnlock)
        assertEquals(0, server.requestCount)
    }

    @Test fun lockedLightStateLookupIsReadOnly() = runBlocking {
        server.enqueue(MockResponse().setBody("""[{"entity_id":"light.desk","state":"on","attributes":{"friendly_name":"Desk lamp"}}]"""))
        val (message, blocked) = controller.executeTool(ToolCallRequest("fixture", "ha_list_entities", """{"domain":"light","query":"desk"}"""), config, "fixture", false, true)
        assertFalse(blocked)
        assertTrue(message, message.contains("Desk lamp = on"))
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/api/states", req.path)
    }
}
