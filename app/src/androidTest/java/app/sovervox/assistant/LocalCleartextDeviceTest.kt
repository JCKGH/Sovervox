package app.sovervox.assistant

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.sovervox.assistant.llm.LlmTurnResult
import app.sovervox.assistant.llm.OpenAiClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/**
 * Verifies real Android NetworkSecurityPolicy + LocalCleartextPolicy on device:
 * 1. Cleartext HTTP to a public IP is blocked by LocalCleartextPolicy.
 * 2. Cleartext HTTP to a LAN IP (opt-in via -e lanMockUrl http://<lan-ip>:<port>/v1/chat/completions)
 *    passes Android's network_security_config and LocalCleartextPolicy, normalizes the pasted
 *    `/chat/completions` suffix for `/models`, and completes a chat turn without an API key.
 */
@RunWith(AndroidJUnit4::class)
class LocalCleartextDeviceTest {
    @Test
    fun blocksCleartextHttpToPublicIpOnDevice() {
        val client = OpenAiClient.defaultHttpClient()
        val err = runCatching {
            client.newCall(Request.Builder().url("http://93.184.216.34/v1/models").build()).execute().close()
        }.exceptionOrNull()
        assertTrue("Expected IOException for public cleartext HTTP, got $err", err is IOException)
        assertTrue(
            "Expected LocalCleartextPolicy message, got: ${err?.message}",
            err?.message.orEmpty().contains("Cleartext HTTP"),
        )
    }

    @Test
    fun connectsToPrivateLanCleartextMockOverHttpAndNormalizesUrl() {
        val lanUrl = InstrumentationRegistry.getArguments().getString("lanMockUrl").orEmpty()
        assumeTrue("Pass -e lanMockUrl http://<lan-ip>:<port>/v1/chat/completions to exercise live LAN HTTP", lanUrl.isNotBlank())

        val client = OpenAiClient()
        val catalog = client.fetchModelCatalog(lanUrl, null).getOrThrow()
        assertEquals(listOf("lfm3-1.7b-int4"), catalog.chatModels)

        val reply = client.chat(
            baseUrl = lanUrl,
            apiKey = null,
            model = catalog.chatModels.first(),
            messages = listOf(JSONObject().put("role", "user").put("content", "ping")),
            tools = JSONArray(),
            disableThinking = true,
            enableVeniceWebSearch = false,
        )
        assertTrue("Expected TextReply from LAN mock, got $reply", reply is LlmTurnResult.TextReply)
        assertEquals("pong from lan", (reply as LlmTurnResult.TextReply).text)
    }
}
