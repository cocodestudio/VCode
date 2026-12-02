package com.cocode.vcode.ide.core.language.html

import com.cocode.vcode.ide.core.lsp.CancellationToken
import java.util.Locale

/**
 * Lossless HTML parser for the Doc-IR formatter.
 * Captures exact source offsets for every node, handles raw-text elements
 * (<script>, <style>, <pre>, <textarea>, <code>), and tracks <!-- formatter-ignore -->.
 */
object HtmlFormatParser {

    val VOID_TAGS: Set<String> = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr"
    )

    val INLINE_TAGS: Set<String> = setOf(
        "a", "abbr", "acronym", "b", "bdi", "bdo", "big", "br", "button",
        "cite", "code", "data", "del", "dfn", "em", "i", "img", "input",
        "ins", "kbd", "label", "map", "mark", "meter", "output", "picture",
        "progress", "q", "ruby", "s", "samp", "select", "small", "span",
        "strong", "sub", "sup", "textarea", "time", "tt", "u", "var", "wbr"
    )

    private val VERBATIM_RAW_TAGS: Set<String> = setOf("pre", "textarea", "code")
    private val EMBEDDED_RAW_TAGS: Set<String> = setOf("script", "style")

    data class HtmlAttribute(
        val name: String,
        val value: String?,
        val quoteChar: Char?,
        val start: Int,
        val end: Int
    )

    sealed class HtmlNode {
        abstract val start: Int
        abstract val end: Int
        abstract var ignored: Boolean
    }

    data class DoctypeNode(
        val raw: String,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : HtmlNode()

    data class CommentNode(
        val raw: String,
        val isIgnoreDirective: Boolean,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : HtmlNode()

    data class CDataNode(
        val raw: String,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : HtmlNode()

    data class TextNode(
        val raw: String,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : HtmlNode()

    data class ElementNode(
        val tagName: String,
        val attributes: List<HtmlAttribute>,
        val selfClosing: Boolean,
        val isVoid: Boolean,
        val children: MutableList<HtmlNode>,
        val rawInnerText: String?,
        val openTagEnd: Int,
        val closeTagStart: Int,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : HtmlNode()

    data class HtmlDocument(
        val children: List<HtmlNode>,
        val hasErrors: Boolean
    )

    fun parse(source: String, token: CancellationToken? = null): HtmlDocument {
        val parser = Parser(source, token)
        return parser.parseDocument()
    }

    private class Parser(
        private val src: String,
        private val token: CancellationToken?
    ) {
        private var pos = 0
        private var hasErrors = false
        private val len = src.length
        private var iterCount = 0

        fun parseDocument(): HtmlDocument {
            val children = parseChildren(stopAtTag = null)
            markIgnoredSiblings(children)
            return HtmlDocument(children, hasErrors)
        }

        private fun checkCancel() {
            if ((++iterCount and 255) == 0) {
                token?.throwIfCancelled()
            }
        }

        private fun parseChildren(stopAtTag: String?): MutableList<HtmlNode> {
            val nodes = mutableListOf<HtmlNode>()
            while (pos < len) {
                checkCancel()
                if (src[pos] == '<') {
                    if (startsWithIgnoreCase("<!--")) {
                        nodes.add(parseComment())
                        continue
                    }
                    if (startsWithIgnoreCase("<![CDATA[")) {
                        nodes.add(parseCData())
                        continue
                    }
                    if (startsWithIgnoreCase("<!DOCTYPE") || startsWithIgnoreCase("<!")) {
                        nodes.add(parseDoctype())
                        continue
                    }
                    if (pos + 1 < len && src[pos + 1] == '/') {
                        val closeStart = pos
                        val closeName = peekCloseTagName()
                        if (stopAtTag != null && closeName.equals(stopAtTag, ignoreCase = true)) {
                            consumeCloseTag()
                            return nodes
                        }
                        // Unexpected closing tag
                        hasErrors = true
                        consumeCloseTag()
                        nodes.add(TextNode(src.substring(closeStart, pos), closeStart, pos))
                        continue
                    }
                    if (pos + 1 < len && isTagNameStart(src[pos + 1])) {
                        nodes.add(parseElement())
                        continue
                    }
                    // Bare '<' in text
                    val textStart = pos
                    pos++
                    while (pos < len && src[pos] != '<') pos++
                    nodes.add(TextNode(src.substring(textStart, pos), textStart, pos))
                } else {
                    val textStart = pos
                    while (pos < len && src[pos] != '<') {
                        checkCancel()
                        pos++
                    }
                    nodes.add(TextNode(src.substring(textStart, pos), textStart, pos))
                }
            }
            if (stopAtTag != null) {
                // Unclosed element
                hasErrors = true
            }
            return nodes
        }

        private fun parseComment(): CommentNode {
            val start = pos
            val closeIdx = src.indexOf("-->", pos + 4)
            if (closeIdx < 0) {
                hasErrors = true
                pos = len
                val raw = src.substring(start, pos)
                return CommentNode(raw, isIgnoreDirective(raw), start, pos)
            }
            pos = closeIdx + 3
            val raw = src.substring(start, pos)
            return CommentNode(raw, isIgnoreDirective(raw), start, pos)
        }

        private fun parseCData(): CDataNode {
            val start = pos
            val closeIdx = src.indexOf("]]>", pos + 9)
            if (closeIdx < 0) {
                hasErrors = true
                pos = len
                return CDataNode(src.substring(start, pos), start, pos)
            }
            pos = closeIdx + 3
            return CDataNode(src.substring(start, pos), start, pos)
        }

        private fun parseDoctype(): DoctypeNode {
            val start = pos
            while (pos < len && src[pos] != '>') pos++
            if (pos < len && src[pos] == '>') pos++ else hasErrors = true
            return DoctypeNode(src.substring(start, pos), start, pos)
        }

        private fun parseElement(): ElementNode {
            val start = pos
            pos++ // skip '<'
            val nameStart = pos
            while (pos < len && isTagNameChar(src[pos])) pos++
            val tagName = src.substring(nameStart, pos)
            val lowerName = tagName.lowercase(Locale.ROOT)

            val attributes = mutableListOf<HtmlAttribute>()
            var selfClosing = false

            while (pos < len) {
                checkCancel()
                skipWs()
                if (pos >= len) {
                    hasErrors = true
                    break
                }
                if (src[pos] == '/' && pos + 1 < len && src[pos + 1] == '>') {
                    selfClosing = true
                    pos += 2
                    break
                }
                if (src[pos] == '>') {
                    pos++
                    break
                }
                val attrStart = pos
                val attrNameStart = pos
                while (pos < len && !src[pos].isWhitespace() && src[pos] != '=' && src[pos] != '>' && !(src[pos] == '/' && pos + 1 < len && src[pos + 1] == '>')) {
                    pos++
                }
                val attrName = src.substring(attrNameStart, pos)
                if (attrName.isEmpty()) {
                    hasErrors = true
                    pos++
                    continue
                }
                skipWs()
                var attrValue: String? = null
                var quoteChar: Char? = null
                if (pos < len && src[pos] == '=') {
                    pos++ // skip '='
                    skipWs()
                    if (pos < len && (src[pos] == '"' || src[pos] == '\'')) {
                        val q = src[pos]
                        quoteChar = q
                        pos++
                        val valStart = pos
                        while (pos < len && src[pos] != q) pos++
                        attrValue = src.substring(valStart, pos)
                        if (pos < len && src[pos] == q) pos++ else hasErrors = true
                    } else {
                        val valStart = pos
                        while (pos < len && !src[pos].isWhitespace() && src[pos] != '>' && !(src[pos] == '/' && pos + 1 < len && src[pos + 1] == '>')) {
                            pos++
                        }
                        attrValue = src.substring(valStart, pos)
                    }
                }
                attributes.add(HtmlAttribute(attrName, attrValue, quoteChar, attrStart, pos))
            }

            val openTagEnd = pos
            val isVoid = lowerName in VOID_TAGS
            if (selfClosing || isVoid) {
                return ElementNode(
                    tagName = tagName,
                    attributes = attributes,
                    selfClosing = selfClosing,
                    isVoid = isVoid,
                    children = mutableListOf(),
                    rawInnerText = null,
                    openTagEnd = openTagEnd,
                    closeTagStart = openTagEnd,
                    start = start,
                    end = openTagEnd
                )
            }

            if (lowerName in EMBEDDED_RAW_TAGS || lowerName in VERBATIM_RAW_TAGS) {
                val closeMatch = findRawCloseTag(lowerName, pos)
                if (closeMatch == null) {
                    hasErrors = true
                    val raw = src.substring(openTagEnd, len)
                    pos = len
                    return ElementNode(
                        tagName = tagName,
                        attributes = attributes,
                        selfClosing = false,
                        isVoid = false,
                        children = mutableListOf(),
                        rawInnerText = raw,
                        openTagEnd = openTagEnd,
                        closeTagStart = len,
                        start = start,
                        end = len
                    )
                }
                val (closeStart, closeEnd) = closeMatch
                val raw = src.substring(openTagEnd, closeStart)
                pos = closeEnd
                return ElementNode(
                    tagName = tagName,
                    attributes = attributes,
                    selfClosing = false,
                    isVoid = false,
                    children = mutableListOf(),
                    rawInnerText = raw,
                    openTagEnd = openTagEnd,
                    closeTagStart = closeStart,
                    start = start,
                    end = pos
                )
            }

            val children = parseChildren(stopAtTag = lowerName)
            markIgnoredSiblings(children)
            return ElementNode(
                tagName = tagName,
                attributes = attributes,
                selfClosing = false,
                isVoid = false,
                children = children,
                rawInnerText = null,
                openTagEnd = openTagEnd,
                closeTagStart = pos,
                start = start,
                end = pos
            )
        }

        private fun findRawCloseTag(lowerTagName: String, fromIndex: Int): Pair<Int, Int>? {
            var idx = fromIndex
            val needle = "</$lowerTagName"
            while (idx < len) {
                val found = src.indexOf("</", idx)
                if (found < 0) return null
                if (found + needle.length <= len &&
                    src.regionMatches(found, needle, 0, needle.length, ignoreCase = true)
                ) {
                    var after = found + needle.length
                    while (after < len && src[after].isWhitespace()) after++
                    if (after < len && src[after] == '>') {
                        return Pair(found, after + 1)
                    }
                }
                idx = found + 2
            }
            return null
        }

        private fun peekCloseTagName(): String {
            var p = pos + 2
            while (p < len && src[p].isWhitespace()) p++
            val s = p
            while (p < len && isTagNameChar(src[p])) p++
            return src.substring(s, p)
        }

        private fun consumeCloseTag() {
            while (pos < len && src[pos] != '>') pos++
            if (pos < len && src[pos] == '>') pos++ else hasErrors = true
        }

        private fun skipWs() {
            while (pos < len && src[pos].isWhitespace()) pos++
        }

        private fun startsWithIgnoreCase(prefix: String): Boolean {
            return src.regionMatches(pos, prefix, 0, prefix.length, ignoreCase = true)
        }

        private fun isTagNameStart(c: Char): Boolean = c.isLetter() || c == '_' || c == ':'
        private fun isTagNameChar(c: Char): Boolean = c.isLetterOrDigit() || c == '-' || c == '_' || c == ':' || c == '.'

        private fun isIgnoreDirective(raw: String): Boolean {
            val inner = raw.removePrefix("<!--").removeSuffix("-->").trim()
            return inner.equals("formatter-ignore", ignoreCase = true)
        }

        private fun markIgnoredSiblings(children: List<HtmlNode>) {
            var ignoreNext = false
            for (child in children) {
                if (child is CommentNode && child.isIgnoreDirective) {
                    ignoreNext = true
                    continue
                }
                if (child is TextNode && child.raw.isBlank()) {
                    continue
                }
                if (ignoreNext) {
                    child.ignored = true
                    ignoreNext = false
                }
            }
        }
    }
}
