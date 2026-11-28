package app.voxa.assistant.ui

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownFormatterTest {
    @Test
    fun rendersBoldItalicHeadingsListsAndInlineCode() {
        val input = """
            ## Today's Plan
            - **Call Mom** at *3pm*
            - Run `adb install`
        """.trimIndent()
        val parsed = MarkdownFormatter.parse(input)
        assertEquals("Today's Plan\n• Call Mom at 3pm\n• Run adb install", parsed.text)
        assertTrue(parsed.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertTrue(parsed.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }
}
