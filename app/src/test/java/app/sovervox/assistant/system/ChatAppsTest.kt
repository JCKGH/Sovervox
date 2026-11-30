package app.sovervox.assistant.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Config

/**
 * Deep links are easy to get subtly wrong (scheme, plus sign, URL encoding). These are pure
 * string checks so a wrong link fails the build instead of failing silently on the phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ChatAppsTest {
    @Test
    fun `signal link keeps the plus and uses the signal me host`() {
        val app = ChatApps.spec("signal")!!
        assertEquals("sgnl://signal.me/#p/+00000000000", app.link!!("+0 (000) 000-0000", "hi").toString())
        assertEquals("signal", app.id)
        assertFalse(ChatApps.supportsPrefill(app))
    }

    @Test
    fun `openbubbles prefills the body and drops formatting`() {
        val app = ChatApps.spec("openbubbles")!!
        assertEquals(
            "imessage://+00000000000?body=Hello%20there",
            app.link!!("+0 000 000 0000", "Hello there").toString(),
        )
        assertTrue(ChatApps.supportsPrefill(app))
    }

    @Test
    fun `whatsapp uses wa me without a plus and encodes the text`() {
        val app = ChatApps.spec("whatsapp")!!
        assertEquals("https://wa.me/00000000000?text=Hi%20you", app.link!!("+0 000 000 0000", "Hi you").toString())
        assertTrue(ChatApps.supportsPrefill(app))
    }

    @Test
    fun `telegram resolves by phone`() {
        assertEquals(
            "tg://resolve?phone=00000000000",
            ChatApps.spec("telegram")!!.link!!("+0-000-000-0000", "ignored").toString(),
        )
    }

    @Test
    fun `system aliases are not chat apps`() {
        assertNull(ChatApps.spec("default"))
        assertNull(ChatApps.spec(""))
        assertNull(ChatApps.spec("nope"))
    }

    @Test
    fun `sms capable apps request a prefill`() {
        assertTrue(ChatApps.supportsPrefill(ChatApps.spec("google_messages")!!))
    }
}
