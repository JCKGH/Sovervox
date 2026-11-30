package app.sovervox.assistant.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp

/**
 * Lightweight Compose Markdown renderer for assistant replies.
 * Handles headings (# / ## / ###), bullet lists, bold (**text**), italic (*text*),
 * bold-italic (***text***), inline code (`code`), fenced code blocks (```...```),
 * Markdown links ([label](https://...)), and bare https:// URLs as clickable links.
 */
object MarkdownFormatter {
    private val INLINE_TOKEN = Regex(
        "(\\[[^\\]\\n]+]\\(https?://[^\\s)\\n]+\\)" +
            "|https?://[^\\s<>()\\]\\n]+" +
            "|`[^`\\n]+`" +
            "|\\*\\*\\*[^*\\n]+\\*\\*\\*" +
            "|\\*\\*[^*\\n]+\\*\\*" +
            "|__[^_\\n]+__" +
            "|(?<!\\*)\\*[^*\\n]+\\*(?!\\*))",
    )

    fun parse(
        markdown: String,
        codeBg: Color = Color(0xFF0E131D),
        codeFg: Color = Color(0xFF9AC5B0),
        headingColor: Color = Color(0xFFE6EBF5),
        linkColor: Color = Color(0xFF7CB2FF),
        onOpenUrl: ((String) -> Unit)? = null,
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
                        appendInline(trimmed.removePrefix("### "), codeBg, codeFg, linkColor, onOpenUrl)
                    }
                }
                trimmed.startsWith("## ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, color = headingColor)) {
                        appendInline(trimmed.removePrefix("## "), codeBg, codeFg, linkColor, onOpenUrl)
                    }
                }
                trimmed.startsWith("# ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp, color = headingColor)) {
                        appendInline(trimmed.removePrefix("# "), codeBg, codeFg, linkColor, onOpenUrl)
                    }
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    append("• ")
                    appendInline(trimmed.substring(2), codeBg, codeFg, linkColor, onOpenUrl)
                }
                else -> appendInline(line, codeBg, codeFg, linkColor, onOpenUrl)
            }
            idx++
        }
    }

    private fun AnnotatedString.Builder.appendInline(
        text: String,
        codeBg: Color,
        codeFg: Color,
        linkColor: Color,
        onOpenUrl: ((String) -> Unit)?,
    ) {
        val linkStyle = TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline,
            ),
        )
        var cursor = 0
        for (m in INLINE_TOKEN.findAll(text)) {
            if (m.range.first > cursor) {
                append(text.substring(cursor, m.range.first))
            }
            val tok = m.value
            when {
                tok.startsWith("[") && tok.contains("](") && tok.endsWith(")") -> {
                    val splitIdx = tok.indexOf("](")
                    val label = tok.substring(1, splitIdx)
                    val url = tok.substring(splitIdx + 2, tok.length - 1).trimEnd('.', ',', ';', '!', '?')
                    val link = LinkAnnotation.Url(
                        url = url,
                        styles = linkStyle,
                        linkInteractionListener = onOpenUrl?.let { cb -> { cb(url) } },
                    )
                    withLink(link) { append(label) }
                }
                tok.startsWith("http://") || tok.startsWith("https://") -> {
                    val cleanUrl = tok.trimEnd('.', ',', ';', '!', '?')
                    val trailing = tok.substring(cleanUrl.length)
                    val link = LinkAnnotation.Url(
                        url = cleanUrl,
                        styles = linkStyle,
                        linkInteractionListener = onOpenUrl?.let { cb -> { cb(cleanUrl) } },
                    )
                    withLink(link) { append(cleanUrl) }
                    if (trailing.isNotEmpty()) append(trailing)
                }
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
