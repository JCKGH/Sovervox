package app.voxa.assistant.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp

/**
 * Lightweight Compose Markdown renderer for assistant replies.
 * Handles headings (# / ## / ###), bullet/numbered lists, bold (**text**), italic (*text*),
 * bold-italic (***text***), inline code (`code`), and fenced code blocks (```...```).
 */
object MarkdownFormatter {
    private val INLINE_TOKEN = Regex("(`[^`\\n]+`|\\*\\*\\*[^*\\n]+\\*\\*\\*|\\*\\*[^*\\n]+\\*\\*|__[^_\\n]+__|(?<!\\*)\\*[^*\\n]+\\*(?!\\*))")

    fun parse(
        markdown: String,
        codeBg: Color = Color(0xFF0E131D),
        codeFg: Color = Color(0xFF9AC5B0),
        headingColor: Color = Color(0xFFE6EBF5),
    ): AnnotatedString = buildAnnotatedString {
        val lines = markdown.replace("\r\n", "\n").split('\n')
        var inCodeBlock = false
        var idx = 0

        while (idx < lines.size) {
            val line = lines[idx]
            val trimmed = line.trimStart()

            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                idx++
                continue
            }

            if (idx > 0 && length > 0) {
                append('\n')
            }

            if (inCodeBlock) {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        color = codeFg,
                        fontSize = 13.sp,
                    ),
                ) {
                    append(line)
                }
                idx++
                continue
            }

            when {
                trimmed.startsWith("### ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, color = headingColor)) {
                        appendInline(trimmed.removePrefix("### "), codeBg, codeFg)
                    }
                }
                trimmed.startsWith("## ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, color = headingColor)) {
                        appendInline(trimmed.removePrefix("## "), codeBg, codeFg)
                    }
                }
                trimmed.startsWith("# ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp, color = headingColor)) {
                        appendInline(trimmed.removePrefix("# "), codeBg, codeFg)
                    }
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    append("• ")
                    appendInline(trimmed.substring(2), codeBg, codeFg)
                }
                else -> appendInline(line, codeBg, codeFg)
            }
            idx++
        }
    }

    private fun AnnotatedString.Builder.appendInline(text: String, codeBg: Color, codeFg: Color) {
        var cursor = 0
        for (m in INLINE_TOKEN.findAll(text)) {
            if (m.range.first > cursor) {
                append(text.substring(cursor, m.range.first))
            }
            val tok = m.value
            when {
                tok.startsWith("`") && tok.endsWith("`") && tok.length >= 2 -> {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, color = codeFg)) {
                        append(tok.substring(1, tok.length - 1))
                    }
                }
                tok.startsWith("***") && tok.endsWith("***") && tok.length >= 6 -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) {
                        append(tok.substring(3, tok.length - 3))
                    }
                }
                (tok.startsWith("**") && tok.endsWith("**") || tok.startsWith("__") && tok.endsWith("__")) && tok.length >= 4 -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(tok.substring(2, tok.length - 2))
                    }
                }
                tok.startsWith("*") && tok.endsWith("*") && tok.length >= 2 -> {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(tok.substring(1, tok.length - 1))
                    }
                }
                else -> append(tok)
            }
            cursor = m.range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}
