package app.sovervox.assistant.ui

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

    @Test
    fun attachesClickableLinkAnnotationsForMarkdownAndBareUrls() {
        val parsed = MarkdownFormatter.parse("See [GrapheneOS](https://grapheneos.org) or https://example.com/docs.")
        assertEquals("See GrapheneOS or https://example.com/docs.", parsed.text)
        val links = parsed.getLinkAnnotations(0, parsed.text.length)
        assertEquals(2, links.size)
    }
}
