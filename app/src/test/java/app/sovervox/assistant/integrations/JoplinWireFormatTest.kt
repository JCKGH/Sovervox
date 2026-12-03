package app.sovervox.assistant.integrations

import app.sovervox.assistant.llm.OpenAiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirrors Joplin's own serializer contract, not ours.
 *
 * Joplin's BaseItem.unserialize walks the content backwards line by line and stops at the first
 * blank line, so a trailing newline makes it read zero properties and the server answers with
 * HTTP 500 "Missing required property: type_". Our own parser tolerated that, which is how the
 * bug shipped. These tests run the payload through a copy of the reference algorithm instead.
 */
class JoplinWireFormatTest {
    private fun referenceUnserialize(content: String): Map<String, String> {
        val lines = content.split("\n")
        val out = mutableMapOf<String, String>()
        for (i in lines.indices.reversed()) {
            val line = lines[i].trim()
            if (line.isEmpty()) break
            val p = line.indexOf(':')
            if (p < 0) throw AssertionError("Invalid property format: $line")
            out[line.substring(0, p).trim()] = line.substring(p + 1).trim()
        }
        return out
    }

    private val id = "0123456789abcdef0123456789abcdef"
    private val parentId = "abcdef0123456789abcdef0123456789"
    private val now = "2026-12-03T12:00:00.000Z"

    @Test
    fun plainNotePayloadParsesWithReferenceParser() {
        val client = NotesClient(OpenAiClient.defaultHttpClient())
        val raw = client.buildJoplinNotePayload(id, "Grocery List", "- Milk", parentId, now)
        assertFalse("payload must not end with a newline", raw.endsWith("\n"))
        val meta = referenceUnserialize(raw)
        assertEquals("1", meta["type_"])
        assertEquals(id, meta["id"])
        assertEquals(parentId, meta["parent_id"])
        assertEquals(now, meta["created_time"])
        assertEquals(now, meta["updated_time"])
        assertEquals("0", meta["encryption_applied"])
    }

    @Test
    fun encryptedNoteEnvelopeParsesWithReferenceParser() {
        val client = NotesClient(OpenAiClient.defaultHttpClient())
        val envelope = client.buildEncryptedJoplinNoteEnvelope(
            id = id,
            parentId = parentId,
            nowIso = now,
            cipherText = "JED010000220a$id:AAAA:BBBB:CCCC",
        )
        assertFalse("envelope must not end with a newline", envelope.endsWith("\n"))
        val meta = referenceUnserialize(envelope)
        assertEquals("1", meta["type_"])
        assertEquals("1", meta["encryption_applied"])
        assertEquals(now, meta["created_time"])
        assertNotNull(meta["encryption_cipher_text"])
        // The cipher text itself contains colons and must survive intact.
        assertEquals("JED010000220a$id:AAAA:BBBB:CCCC", meta["encryption_cipher_text"])
    }

    @Test
    fun trailingNewlineIsWhatBreaksTheReferenceParser() {
        val client = NotesClient(OpenAiClient.defaultHttpClient())
        val raw = client.buildJoplinNotePayload(id, "T", "B", parentId, now)
        val broken = referenceUnserialize("$raw\n")
        assertTrue("regression guard: a trailing newline hides every property", broken.isEmpty())
    }

    @Test
    fun roundTripThroughOurOwnParserStillWorks() {
        val client = NotesClient(OpenAiClient.defaultHttpClient())
        val raw = client.buildJoplinNotePayload(id, "Grocery List", "- Milk\n- Eggs", parentId, now)
        val parsed = client.parseJoplinNote(raw)
        assertNotNull(parsed)
        assertEquals("Grocery List", parsed?.first)
        assertEquals("- Milk\n- Eggs", parsed?.second)
    }
}
