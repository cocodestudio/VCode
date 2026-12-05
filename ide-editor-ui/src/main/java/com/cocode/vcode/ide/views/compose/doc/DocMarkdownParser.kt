package com.cocode.vcode.ide.views.compose.doc

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.cocode.vcode.ide.views.compose.theme.VCodeColors

/**
 * Pure-Kotlin block and inline markdown parser for hover and signature documentation.
 * Preserves generics (e.g. `Map<K, V>`) and HTML tags verbatim without HTML tag stripping.
 */
object DocMarkdownParser {

    sealed interface Block {
        data class CodeBlock(val language: String, val code: String) : Block
        data class Heading(val level: Int, val text: String) : Block
        data class JsDocTag(
            val tag: String,
            val paramName: String?,
            val typeText: String?,
            val description: String
        ) : Block
        data class BulletItem(val text: String) : Block
        data class Paragraph(val text: String) : Block
    }

    /**
     * Extracts the top declaration banner (leading fenced code block, `###` heading,
     * or first embedded code fence) into the header slot and returns the remaining markdown body.
     */
    fun extractHoverHeaderAndBody(rawMarkdown: String?): Pair<String?, String> {
        if (rawMarkdown.isNullOrBlank()) return null to ""
        val raw = rawMarkdown.trim()
        var headerText: String? = null
        var docMarkdown = raw

        if (raw.startsWith("```")) {
            val firstNewline = raw.indexOf('\n')
            val closingBackticks = raw.indexOf("```", 3)
            if (firstNewline > 0 && closingBackticks > firstNewline) {
                headerText = raw.substring(firstNewline + 1, closingBackticks).trim()
                docMarkdown = raw.substring(closingBackticks + 3).trim()
            }
        } else if (raw.startsWith("### ")) {
            val newline = raw.indexOf('\n')
            if (newline > 0) {
                var title = raw.substring(4, newline).trim()
                if (title.startsWith("`") && title.endsWith("`") && title.length >= 2) {
                    title = title.substring(1, title.length - 1)
                }
                headerText = title
                docMarkdown = raw.substring(newline + 1).trim()
                if (docMarkdown.startsWith("```")) {
                    val fn = docMarkdown.indexOf('\n')
                    val cb = docMarkdown.indexOf("```", 3)
                    if (fn > 0 && cb > fn) {
                        headerText = docMarkdown.substring(fn + 1, cb).trim()
                        docMarkdown = docMarkdown.substring(cb + 3).trim()
                    }
                }
            }
        }

        if (headerText == null) {
            val codeBlockStart = raw.indexOf("```")
            if (codeBlockStart >= 0) {
                val firstNewline = raw.indexOf('\n', codeBlockStart)
                val closingBackticks = raw.indexOf("```", codeBlockStart + 3)
                if (firstNewline > codeBlockStart && closingBackticks > firstNewline) {
                    headerText = raw.substring(firstNewline + 1, closingBackticks).trim()
                    val before = raw.substring(0, codeBlockStart).trim()
                    val after = raw.substring(closingBackticks + 3).trim()
                    docMarkdown = listOf(before, after).filter { it.isNotEmpty() }.joinToString("\n\n")
                }
            }
        }

        return headerText?.takeIf { it.isNotEmpty() } to docMarkdown
    }

    fun parseBlocks(markdown: String?): List<Block> {
        if (markdown.isNullOrBlank()) return emptyList()
        val lines = markdown.replace("\r\n", "\n").split('\n')
        val blocks = ArrayList<Block>()
        val paragraphLines = ArrayList<String>()

        fun flushParagraph() {
            if (paragraphLines.isNotEmpty()) {
                val text = paragraphLines.joinToString("\n").trim()
                if (text.isNotEmpty()) {
                    blocks.add(Block.Paragraph(text))
                }
                paragraphLines.clear()
            }
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()

            if (trimmed.startsWith("```")) {
                flushParagraph()
                val language = trimmed.substring(3).trim()
                val codeLines = ArrayList<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines.add(lines[i])
                    i++
                }
                // Consume closing fence if present
                if (i < lines.size && lines[i].trim().startsWith("```")) {
                    i++
                }
                val code = codeLines.joinToString("\n").trimEnd()
                if (code.isNotEmpty()) {
                    blocks.add(Block.CodeBlock(language, code))
                }
                continue
            }

            if (trimmed.isEmpty()) {
                flushParagraph()
                i++
                continue
            }

            val headingMatch = HEADING_REGEX.matchEntire(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                blocks.add(
                    Block.Heading(
                        level = headingMatch.groupValues[1].length,
                        text = headingMatch.groupValues[2].trim()
                    )
                )
                i++
                continue
            }

            val jsDoc = parseJsDocLine(trimmed)
            if (jsDoc != null) {
                flushParagraph()
                blocks.add(jsDoc)
                i++
                continue
            }

            val bulletMatch = BULLET_REGEX.matchEntire(trimmed)
            if (bulletMatch != null) {
                flushParagraph()
                blocks.add(Block.BulletItem(bulletMatch.groupValues[1].trim()))
                i++
                continue
            }

            paragraphLines.add(trimmed)
            i++
        }
        flushParagraph()
        return blocks
    }

    /**
     * Converts markdown body into readable plain text for inspection/E2E assertions.
     */
    fun toPlainBodyText(markdown: String?): String {
        val blocks = parseBlocks(markdown)
        if (blocks.isEmpty()) return ""
        return blocks.joinToString("\n") { block ->
            when (block) {
                is Block.CodeBlock -> block.code
                is Block.Heading -> stripInlineSyntax(block.text)
                is Block.JsDocTag -> buildString {
                    append(block.tag)
                    if (!block.paramName.isNullOrEmpty()) {
                        append(' ').append(block.paramName)
                    }
                    if (!block.typeText.isNullOrEmpty()) {
                        append(' ').append('{').append(block.typeText).append('}')
                    }
                    if (block.description.isNotEmpty()) {
                        append(' ').append(stripInlineSyntax(block.description))
                    }
                }
                is Block.BulletItem -> "• ${stripInlineSyntax(block.text)}"
                is Block.Paragraph -> stripInlineSyntax(block.text)
            }
        }.trim()
    }

    fun buildInlineAnnotatedString(
        text: String,
        colors: VCodeColors,
        codeFontFamily: FontFamily,
        linkInteractionListener: LinkInteractionListener? = null
    ): AnnotatedString {
        val builder = AnnotatedString.Builder()
        val len = text.length
        var i = 0

        while (i < len) {
            val c = text[i]

            // Inline code: `code`
            if (c == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) {
                    val code = text.substring(i + 1, close)
                    val start = builder.length
                    builder.append(code)
                    builder.addStyle(
                        SpanStyle(
                            fontFamily = codeFontFamily,
                            color = colors.popupTextPrimary,
                            background = colors.popupInlineCodeBackground
                        ),
                        start,
                        builder.length
                    )
                    i = close + 1
                    continue
                }
            }

            // Link: [label](url)
            if (c == '[') {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < len && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        val url = text.substring(closeBracket + 2, closeParen).trim()
                        val start = builder.length
                        builder.append(label)
                        val end = builder.length
                        builder.addLink(
                            url = LinkAnnotation.Url(
                                url = url,
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        color = colors.accentPrimary,
                                        textDecoration = TextDecoration.Underline,
                                        fontWeight = FontWeight.Medium
                                    )
                                ),
                                linkInteractionListener = linkInteractionListener
                            ),
                            start = start,
                            end = end
                        )
                        i = closeParen + 1
                        continue
                    }
                }
            }

            // Bold: **text**
            if (c == '*' && i + 1 < len && text[i + 1] == '*') {
                val close = text.indexOf("**", i + 2)
                if (close > i + 2) {
                    val inner = text.substring(i + 2, close)
                    val start = builder.length
                    builder.append(
                        buildInlineAnnotatedString(inner, colors, codeFontFamily, linkInteractionListener)
                    )
                    builder.addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, builder.length)
                    i = close + 2
                    continue
                }
            }

            // Italic: *text* (avoid matching mid-identifier asterisks unless closed)
            if (c == '*' && (i + 1 < len && !text[i + 1].isWhitespace())) {
                val close = text.indexOf('*', i + 1)
                if (close > i + 1 && !text[close - 1].isWhitespace()) {
                    val inner = text.substring(i + 1, close)
                    val start = builder.length
                    builder.append(
                        buildInlineAnnotatedString(inner, colors, codeFontFamily, linkInteractionListener)
                    )
                    builder.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, builder.length)
                    i = close + 1
                    continue
                }
            }

            builder.append(c)
            i++
        }

        return builder.toAnnotatedString()
    }

    private fun stripInlineSyntax(text: String): String {
        return text
            .replace(LINK_REGEX, "$1")
            .replace(BOLD_REGEX, "$1")
            .replace(INLINE_CODE_REGEX, "$1")
            .replace(ITALIC_REGEX, "$1")
    }

    private fun parseJsDocLine(line: String): Block.JsDocTag? {
        if (!line.startsWith("@")) return null

        JSDOC_PARAM_TYPED_REGEX.matchEntire(line)?.let { m ->
            return Block.JsDocTag(
                tag = "@param",
                paramName = m.groupValues[2].trim(),
                typeText = m.groupValues[1].trim(),
                description = m.groupValues[3].trim()
            )
        }
        JSDOC_PARAM_BACKTICK_TYPED_REGEX.matchEntire(line)?.let { m ->
            return Block.JsDocTag(
                tag = "@param",
                paramName = m.groupValues[1].trim(),
                typeText = m.groupValues[2].trim(),
                description = m.groupValues[3].trim()
            )
        }
        JSDOC_PARAM_BACKTICK_REGEX.matchEntire(line)?.let { m ->
            return Block.JsDocTag(
                tag = "@param",
                paramName = m.groupValues[1].trim(),
                typeText = null,
                description = m.groupValues[2].trim()
            )
        }
        JSDOC_TYPED_TAG_REGEX.matchEntire(line)?.let { m ->
            return Block.JsDocTag(
                tag = m.groupValues[1],
                paramName = null,
                typeText = m.groupValues[2].trim(),
                description = m.groupValues[3].trim()
            )
        }
        JSDOC_GENERIC_TAG_REGEX.matchEntire(line)?.let { m ->
            return Block.JsDocTag(
                tag = m.groupValues[1],
                paramName = null,
                typeText = null,
                description = m.groupValues[2].trim()
            )
        }
        return null
    }

    private val HEADING_REGEX = Regex("^(#{1,4})\\s+(.+)$")
    private val BULLET_REGEX = Regex("^(?:[-*•])\\s+(.+)$")
    private val JSDOC_PARAM_TYPED_REGEX = Regex("^@param\\s+\\{([^}]+)\\}\\s+(\\[?[a-zA-Z0-9_$.=]+\\]?)(.*)$")
    private val JSDOC_PARAM_BACKTICK_TYPED_REGEX = Regex("^@param\\s+`([a-zA-Z0-9_$.]+):\\s*([^`]+)`(.*)$")
    private val JSDOC_PARAM_BACKTICK_REGEX = Regex("^@param\\s+`([a-zA-Z0-9_$.]+)`(.*)$")
    private val JSDOC_TYPED_TAG_REGEX = Regex("^(@(?:returns?|throws?|exception|typedef|property|type|default))\\s+\\{([^}]+)\\}(.*)$")
    private val JSDOC_GENERIC_TAG_REGEX = Regex("^(@(?:param|returns?|throws?|exception|typedef|property|see|example|deprecated|template|type|default))\\b(.*)$")

    private val LINK_REGEX = Regex("\\[([^\\]]+)]\\([^)]+\\)")
    private val BOLD_REGEX = Regex("\\*\\*([^*]+)\\*\\*")
    private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
    private val ITALIC_REGEX = Regex("(?<!\\*)\\*([^*]+)\\*(?!\\*)")
}
