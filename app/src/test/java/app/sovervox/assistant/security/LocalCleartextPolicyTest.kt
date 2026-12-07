package app.sovervox.assistant.security

import app.sovervox.assistant.llm.OpenAiClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress

class LocalCleartextPolicyTest {
    @Test
    fun allowsLoopbackPrivateLanTailscaleAndIpv6Ula() {
        val allowed = listOf(
            "127.0.0.1",
            "127.0.1.1",
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.2",
            "192.168.0.50",
            "100.64.0.1",
            "100.127.255.254",
            "169.254.1.1",
            "::1",
            "fd7a:115c:a1e0::1",
            "fc00::1",
            "fe80::1",
        )
        for (ip in allowed) {
            val addr = LocalCleartextPolicy.parseNumericIp(ip)
            assertNotNull("Expected numeric parse for $ip", addr)
            assertTrue("Expected $ip to be allowed for local HTTP", LocalCleartextPolicy.isLocalAddress(addr!!))
        }
    }

    @Test
    fun blocksPublicIpv4AndIpv6Addresses() {
        val blocked = listOf(
            "1.1.1.1",
            "8.8.8.8",
            "93.184.216.34",
            "100.63.255.255", // just below Tailscale/CGNAT 100.64.0.0/10
            "100.128.0.1",    // just above Tailscale/CGNAT 100.64.0.0/10
            "172.15.255.255",
            "172.32.0.1",
            "192.169.0.1",
            "2606:4700:4700::1111",
        )
        for (ip in blocked) {
            val addr = LocalCleartextPolicy.parseNumericIp(ip)
            assertNotNull("Expected numeric parse for $ip", addr)
            assertFalse("Expected $ip to be blocked for cleartext HTTP", LocalCleartextPolicy.isLocalAddress(addr!!))
        }
    }

    @Test
    fun parseNumericIpDoesNotTreatDomainNamesAsNumeric() {
        assertNull(LocalCleartextPolicy.parseNumericIp("api.venice.ai"))
        assertNull(LocalCleartextPolicy.parseNumericIp("ollama.local"))
        assertNull(LocalCleartextPolicy.parseNumericIp("999.1.1.1"))
    }

    @Test
    fun defaultHttpClientAllowsLoopbackHttpAndBlocksPublicIpHttp() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("ok"))
            val client = OpenAiClient.defaultHttpClient()

            // Loopback HTTP works
            client.newCall(Request.Builder().url(server.url("/health")).build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("ok", resp.body?.string())
            }

            // Public IP HTTP is blocked immediately without connecting
            val err = runCatching {
                client.newCall(Request.Builder().url("http://93.184.216.34/v1/models").build()).execute().close()
            }.exceptionOrNull()
            assertTrue("Expected IOException for public HTTP, got $err", err is IOException)
            assertTrue(err!!.message.orEmpty().contains("Cleartext HTTP"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchesModelsAndChatsAgainstPrivateLanCleartextHost() {
        // Verify LocalCleartextPolicy accepts a real LAN IP URL without tripping network security policy.
        val url = okhttp3.HttpUrl.Builder().scheme("http").host("192.168.1.2").port(8000).addPathSegments("v1/models").build()
        val lanAddr = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 2))
        LocalCleartextPolicy.requireAllowed(url, lanAddr)

        val tailscaleUrl = okhttp3.HttpUrl.Builder().scheme("http").host("100.100.10.2").port(8000).addPathSegments("v1/models").build()
        val tsAddr = InetAddress.getByAddress(byteArrayOf(100, 100, 10, 2))
        LocalCleartextPolicy.requireAllowed(tailscaleUrl, tsAddr)
    }

    @Test
    fun requireAllowedBlocksPublicResolvedPeerEvenForLocalLookingHostname() {
        val url = okhttp3.HttpUrl.Builder().scheme("http").host("evil.local").build()
        val publicAddr = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        val err = runCatching { LocalCleartextPolicy.requireAllowed(url, publicAddr) }.exceptionOrNull()
        assertTrue("DNS rebinding to public IP must be blocked", err is IOException)
    }
}
