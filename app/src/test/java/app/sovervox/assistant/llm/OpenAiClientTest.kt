package app.sovervox.assistant.llm

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiClientTest {
    @Test
    fun buildsVeniceParametersWhenUsingVenice() {
        val body = OpenAiClient.buildRequestJson(
            model = "deepseek-v4-1-flash-1017-uncensored",
            messages = listOf(JSONObject().put("role", "user").put("content", "hi")),
            tools = ToolDefinitions.all(true, true, true, true),
            isVenice = true,
            disableThinking = true,
            enableVeniceWebSearch = true,
        )
        val vp = body.getJSONObject("venice_parameters")
        assertTrue(vp.getBoolean("disable_thinking"))
        assertTrue(vp.getBoolean("strip_thinking_response"))
        assertEquals("auto", vp.getString("enable_web_search"))
        assertFalse(vp.getBoolean("include_venice_system_prompt"))
        assertEquals("auto", body.getString("tool_choice"))
    }

    @Test
    fun omitsVeniceParametersForLocalTailnetEndpoint() {
        val body = OpenAiClient.buildRequestJson(
            model = "qwen3-32b",
            messages = listOf(JSONObject().put("role", "user").put("content", "hi")),
            tools = JSONArray(),
            isVenice = false,
            disableThinking = true,
            enableVeniceWebSearch = true,
        )
        assertFalse(body.has("venice_parameters"))
        assertFalse(body.has("tools"))
    }

    @Test
    fun parsesToolCallsAndTextReplies() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "choices": [{
                        "message": {
                          "role": "assistant",
                          "content": "<think>hidden reasoning</think>",
                          "tool_calls": [{
                            "id": "call_1",
                            "type": "function",
                            "function": {
                              "name": "set_alarm",
                              "arguments": "{\"hour\":7,\"minute\":30,\"label\":\"Wake up\"}"
                            }
                          }]
                        }
                      }]
                    }
                    """.trimIndent(),
                ),
            )
            val client = OpenAiClient()
            val res = client.chat(
                baseUrl = server.url("/v1").toString(),
                apiKey = "test-key",
                model = "test-model",
                messages = listOf(JSONObject().put("role", "user").put("content", "set alarm 7:30")),
                tools = ToolDefinitions.all(false, false, false, false),
                disableThinking = true,
                enableVeniceWebSearch = false,
            )
            assertTrue(res is LlmTurnResult.ToolCalls)
            val calls = (res as LlmTurnResult.ToolCalls).calls
            assertEquals(1, calls.size)
            assertEquals("set_alarm", calls[0].name)
            assertEquals(7, calls[0].arguments().getInt("hour"))
            assertEquals(30, calls[0].arguments().getInt("minute"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun stripsThinkBlocksFromPlainTextReply() {
        val parsed = OpenAiClient.parseResponse(
            """
            {
              "choices": [{
                "message": {
                  "role": "assistant",
                  "content": "<think>internal thought</think>Alarm is set for 7:30 AM."
                }
              }]
            }
            """.trimIndent(),
        )
        assertTrue(parsed is LlmTurnResult.TextReply)
        assertEquals("Alarm is set for 7:30 AM.", (parsed as LlmTurnResult.TextReply).text)
    }

    @Test
    fun parsesVeniceModelCatalogIntoDropdownBuckets() {
        val raw = """
            {
              "data": [
                {"id": "deepseek-v4-1-flash", "type": "text", "model_spec": {"capabilities": {"supportsFunctionCalling": true, "supportsVision": false}}},
                {"id": "gemini-4-neon", "type": "text", "model_spec": {"capabilities": {"supportsFunctionCalling": true, "supportsVision": true}}},
                {"id": "nvidia/parakeet-tdt-0.6b-v3", "type": "asr"},
                {"id": "tts-kokoro", "type": "tts", "model_spec": {"voices": ["af_heart", "am_michael"]}}
              ]
            }
        """.trimIndent()
        val cat = OpenAiClient().parseModelCatalog(raw)
        assertEquals(listOf("deepseek-v4-1-flash", "gemini-4-neon"), cat.chatModels)
        // `supportsVision` is absent for models that still accept images, so deepseek-v4 is matched by name too.
        assertEquals(listOf("deepseek-v4-1-flash", "gemini-4-neon"), cat.visionModels)
        assertEquals(listOf("nvidia/parakeet-tdt-0.6b-v3"), cat.sttModels)
        assertEquals(listOf("tts-kokoro"), cat.ttsModels)
        assertEquals(listOf("af_heart", "am_michael"), cat.ttsVoicesByModel["tts-kokoro"])
    }

    @Test
    fun normalizesBaseUrlWhenFullEndpointPathIsPasted() {
        assertEquals("http://192.168.1.2:8000/v1", OpenAiClient.normalizeBaseUrl("http://192.168.1.2:8000/v1/chat/completions"))
        assertEquals("http://192.168.1.2:8000/v1", OpenAiClient.normalizeBaseUrl("http://192.168.1.2:8000/v1/chat/completions/"))
        assertEquals("http://192.168.1.2:8000/v1", OpenAiClient.normalizeBaseUrl("http://192.168.1.2:8000/v1/models"))
        assertEquals("http://192.168.1.2:8000/v1", OpenAiClient.normalizeBaseUrl("http://192.168.1.2:8000/v1/"))
    }

    @Test
    fun fetchesModelsWhenUserPastesChatCompletionsUrl() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """{"data":[{"id":"lfm3-1.7b-int4"}]}""",
                ),
            )
            val client = OpenAiClient()
            val cat = client.fetchModelCatalog(server.url("/v1/chat/completions").toString(), null).getOrThrow()
            assertEquals(listOf("lfm3-1.7b-int4"), cat.chatModels)
            assertEquals("/v1/models", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }
}
