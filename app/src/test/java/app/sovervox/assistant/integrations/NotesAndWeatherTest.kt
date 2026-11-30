package app.sovervox.assistant.integrations

import app.sovervox.assistant.llm.OpenAiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesAndWeatherTest {
    @Test
    fun joplinRawPayloadRoundTripsTitleAndBody() {
        val client = NotesClient(OpenAiClient.defaultHttpClient())
        val raw = client.buildJoplinNotePayload(
            id = "0123456789abcdef0123456789abcdef",
            title = "Grocery List",
            body = "- Milk\n- Eggs",
            parentId = "abcdef0123456789abcdef0123456789",
            nowIso = "2026-11-28T12:00:00.000Z",
        )
        val parsed = client.parseJoplinNote(raw)
        assertNotNull(parsed)
        assertEquals("Grocery List", parsed?.first)
        assertEquals("- Milk\n- Eggs", parsed?.second)
    }

    @Test
    fun joplinE2eeStringV1EncryptsAndDecryptsRoundTrip() {
        val mkId = "0123456789abcdef0123456789abcdef"
        val mkPlainHex = "a1b2c3d4".repeat(64)
        val noteRaw = "Secret Plan\n\nBuy oat milk & café beans\n\nid: $mkId\ntype_: 1\n"
        val encrypted = JoplinE2ee.encryptStringV1(noteRaw, mkId, mkPlainHex)
        assertTrue(encrypted.startsWith("JED010000220a$mkId"))
        val decrypted = JoplinE2ee.decryptString(encrypted, mkPlainHex)
        assertEquals(noteRaw, decrypted)
    }

    @Test
    fun weatherFormatterParsesOpenMeteoResponse() {
        val client = WeatherClient(OpenAiClient.defaultHttpClient())
        val sample = """
            {
              "current": {
                "temperature_2m": 64.2,
                "apparent_temperature": 62.0,
                "relative_humidity_2m": 55,
                "weather_code": 2,
                "wind_speed_10m": 7.4
              },
              "daily": {
                "time": ["2026-11-28", "2026-11-29"],
                "weather_code": [2, 61],
                "temperature_2m_max": [68.0, 59.0],
                "temperature_2m_min": [49.0, 44.0],
                "precipitation_probability_max": [10, 80]
              }
            }
        """.trimIndent()
        val formatted = client.formatForecastJson(sample, "Austin", fahrenheit = true)
        assertTrue(formatted.contains("Weather for Austin:"))
        assertTrue(formatted.contains("64°F"))
        assertTrue(formatted.contains("Partly cloudy"))
        assertTrue(formatted.contains("rain chance 80%"))
    }
}
