package com.cocode.vcode.ide.core.language.html

import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting
import com.cocode.vcode.ide.core.formatting.EndOfLine
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.HtmlWhitespaceSensitivity
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.formatting.doc.Doc
import com.cocode.vcode.ide.core.formatting.doc.concat
import com.cocode.vcode.ide.core.formatting.doc.group
import com.cocode.vcode.ide.core.formatting.doc.hardline
import com.cocode.vcode.ide.core.formatting.doc.indent
import com.cocode.vcode.ide.core.formatting.doc.line
import com.cocode.vcode.ide.core.formatting.doc.literalline
import com.cocode.vcode.ide.core.formatting.doc.softline
import com.cocode.vcode.ide.core.formatting.doc.text
import com.cocode.vcode.ide.core.language.css.CssFormatter
import com.cocode.vcode.ide.core.language.js.JsFormatter
import com.cocode.vcode.ide.core.language.json.JsonFormatter
import com.cocode.vcode.ide.core.language.ts.TsFormatter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import java.util.Locale

/**
 * Converts a parsed [HtmlFormatParser.HtmlDocument] into a Wadler-Lindig [Doc] tree.
 */
object HtmlDocBuilder {

    private val VERBATIM_TAGS: Set<String> = setOf("pre", "textarea", "code")

    fun build(
        doc: HtmlFormatParser.HtmlDocument,
        lfSource: String,
        options: FormatterOptions,
        token: CancellationToken? = null
    ): Doc {
        val parts = mutableListOf<Doc>()
        val nonBlank = filterMeaningfulRootNodes(doc.children)
        for (i in nonBlank.indices) {
            token?.throwIfCancelled()
            val node = nonBlank[i]
            if (i > 0) {
                parts.add(hardline)
                if (hasBlankLineBetween(doc.children, nonBlank[i - 1], node)) {
                    parts.add(hardline)
                }
            }
            parts.add(buildNode(node, lfSource, options, depth = 0, token = token))
        }
        if (parts.isNotEmpty()) {
            parts.add(hardline)
        }
        return concat(parts)
    }

    fun buildNode(
        node: HtmlFormatParser.HtmlNode,
        lfSource: String,
        options: FormatterOptions,
        depth: Int,
        token: CancellationToken?
    ): Doc {
        token?.throwIfCancelled()
        if (node.ignored) {
            return verbatimDoc(lfSource.substring(node.start, node.end))
        }
        return when (node) {
            is HtmlFormatParser.DoctypeNode -> text(node.raw.trim())
            is HtmlFormatParser.CommentNode -> verbatimDoc(node.raw.trim())
            is HtmlFormatParser.CDataNode -> verbatimDoc(node.raw)
            is HtmlFormatParser.TextNode -> buildTextDoc(node.raw)
            is HtmlFormatParser.ElementNode -> buildElement(node, lfSource, options, depth, token)
        }
    }

    private fun buildElement(
        node: HtmlFormatParser.ElementNode,
        lfSource: String,
        options: FormatterOptions,
        depth: Int,
        token: CancellationToken?
    ): Doc {
        val lowerName = node.tagName.lowercase(Locale.ROOT)
        if (lowerName in VERBATIM_TAGS) {
            return verbatimDoc(lfSource.substring(node.start, node.end))
        }

        val openTag = buildOpenTag(node, options)
        if (node.isVoid || node.selfClosing) {
            return openTag
        }

        val closeTag = text("</${node.tagName}>")

        if (lowerName == "script" || lowerName == "style") {
            return buildEmbeddedElement(node, lowerName, openTag, closeTag, options, depth, token)
        }

        if (node.children.isEmpty() || node.children.all { it is HtmlFormatParser.TextNode && it.raw.isBlank() }) {
            return concat(openTag, closeTag)
        }

        val hasInlineElement = node.children.any {
            it is HtmlFormatParser.ElementNode && it.tagName.lowercase(Locale.ROOT) in HtmlFormatParser.INLINE_TAGS
        }
        val hasOnlyInlineChildren = hasInlineElement && node.children.any {
            it is HtmlFormatParser.TextNode && it.raw.isNotBlank()
        } && node.children.all {
            it is HtmlFormatParser.TextNode ||
                (it is HtmlFormatParser.ElementNode && it.tagName.lowercase(Locale.ROOT) in HtmlFormatParser.INLINE_TAGS)
        }
        if (isWhitespaceSensitive(lowerName, options) ||
            (options.htmlWhitespaceSensitivity == HtmlWhitespaceSensitivity.CSS && hasOnlyInlineChildren)
        ) {
            return buildInlineChildrenElement(
                node,
                openTag,
                closeTag,
                lfSource,
                options,
                depth,
                trimOuterWhitespace = !isWhitespaceSensitive(lowerName, options),
                token = token
            )
        }

        return buildBlockChildrenElement(node, openTag, closeTag, lfSource, options, depth, token)
    }

    private fun buildOpenTag(node: HtmlFormatParser.ElementNode, options: FormatterOptions): Doc {
        val isSelfClose = node.isVoid || node.selfClosing
        if (node.attributes.isEmpty()) {
            return if (isSelfClose) text("<${node.tagName} />") else text("<${node.tagName}>")
        }

        val sep = if (options.singleAttributePerLine) hardline else line
        val attrParts = mutableListOf<Doc>()
        for (i in node.attributes.indices) {
            if (i > 0) attrParts.add(sep)
            attrParts.add(buildAttribute(node.attributes[i]))
        }

        val closing = if (isSelfClose) {
            if (options.bracketSameLine) text(" />") else concat(line, text("/>"))
        } else {
            if (options.bracketSameLine) text(">") else concat(softline, text(">"))
        }

        return group(
            concat(
                text("<${node.tagName}"),
                indent(concat(sep, concat(attrParts))),
                closing
            )
        )
    }

    private fun buildAttribute(attr: HtmlFormatParser.HtmlAttribute): Doc {
        val value = attr.value ?: return text(attr.name)
        val escaped = value.replace("\"", "&quot;")
        return text("${attr.name}=\"$escaped\"")
    }

    private fun buildEmbeddedElement(
        node: HtmlFormatParser.ElementNode,
        lowerName: String,
        openTag: Doc,
        closeTag: Doc,
        options: FormatterOptions,
        depth: Int,
        token: CancellationToken?
    ): Doc {
        val raw = node.rawInnerText ?: ""
        if (raw.isBlank()) {
            return concat(openTag, closeTag)
        }

        if (options.embeddedLanguageFormatting == EmbeddedLanguageFormatting.OFF) {
            return concat(openTag, verbatimDoc(raw), closeTag)
        }

        val embeddedOpts = options.copy(
            rangeStart = 0,
            rangeEnd = Int.MAX_VALUE,
            requirePragma = false,
            insertPragma = false,
            endOfLine = EndOfLine.LF
        )

        val formattedResult = formatEmbeddedCode(lowerName, node, raw, embeddedOpts, token)
        if (formattedResult == null) {
            return concat(openTag, verbatimDoc(raw), closeTag)
        }

        val trimmed = formattedResult.trimEnd('\n', '\r')
        if (trimmed.isEmpty()) {
            return concat(openTag, closeTag)
        }

        val innerLines = trimmed.split('\n')
        val bodyDocs = mutableListOf<Doc>()
        for (i in innerLines.indices) {
            if (i > 0) bodyDocs.add(hardline)
            bodyDocs.add(text(innerLines[i]))
        }

        val shouldIndentBody = depth > 0 || options.vueIndentScriptAndStyle
        val contentDoc = if (shouldIndentBody) {
            indent(concat(hardline, concat(bodyDocs)))
        } else {
            concat(hardline, concat(bodyDocs))
        }

        return concat(openTag, contentDoc, hardline, closeTag)
    }

    private fun formatEmbeddedCode(
        lowerTagName: String,
        node: HtmlFormatParser.ElementNode,
        raw: String,
        options: FormatterOptions,
        token: CancellationToken?
    ): String? {
        if (lowerTagName == "style") {
            val res = CssFormatter().format(raw, options, 0, token)
            return if (res.skippedReason == SkipReason.SYNTAX_ERROR) null else res.formattedText
        }

        val typeAttr = node.attributes.firstOrNull { it.name.equals("type", ignoreCase = true) }?.value
            ?.trim()?.lowercase(Locale.ROOT)
        val langAttr = node.attributes.firstOrNull { it.name.equals("lang", ignoreCase = true) }?.value
            ?.trim()?.lowercase(Locale.ROOT)

        return when {
            typeAttr == "application/json" || typeAttr == "importmap" || typeAttr == "application/ld+json" -> {
                val res = JsonFormatter().format(raw, options, 0, token)
                if (res.skippedReason == SkipReason.SYNTAX_ERROR) null else res.formattedText
            }
            langAttr == "ts" || langAttr == "tsx" || typeAttr == "text/typescript" -> {
                val res = TsFormatter().format(raw, options, 0, token)
                if (res.skippedReason == SkipReason.SYNTAX_ERROR) null else res.formattedText
            }
            typeAttr == null || typeAttr == "text/javascript" || typeAttr == "application/javascript" || typeAttr == "module" -> {
                val res = JsFormatter().format(raw, options, 0, token)
                if (res.skippedReason == SkipReason.SYNTAX_ERROR) null else res.formattedText
            }
            else -> null
        }
    }

    private fun buildBlockChildrenElement(
        node: HtmlFormatParser.ElementNode,
        openTag: Doc,
        closeTag: Doc,
        lfSource: String,
        options: FormatterOptions,
        depth: Int,
        token: CancellationToken?
    ): Doc {
        val meaningful = node.children.filter { !(it is HtmlFormatParser.TextNode && it.raw.isBlank()) }
        if (meaningful.isEmpty()) {
            return concat(openTag, closeTag)
        }

        if (meaningful.size == 1 && meaningful[0] is HtmlFormatParser.TextNode && !meaningful[0].ignored) {
            val textVal = collapseTextWhitespace((meaningful[0] as HtmlFormatParser.TextNode).raw)
            return group(
                concat(
                    openTag,
                    indent(concat(softline, text(textVal))),
                    softline,
                    closeTag
                )
            )
        }

        val childParts = mutableListOf<Doc>()
        for (i in meaningful.indices) {
            if (i > 0) childParts.add(hardline)
            childParts.add(buildNode(meaningful[i], lfSource, options, depth + 1, token))
        }

        return concat(
            openTag,
            indent(concat(hardline, concat(childParts))),
            hardline,
            closeTag
        )
    }

    private fun buildInlineChildrenElement(
        node: HtmlFormatParser.ElementNode,
        openTag: Doc,
        closeTag: Doc,
        lfSource: String,
        options: FormatterOptions,
        depth: Int,
        trimOuterWhitespace: Boolean,
        token: CancellationToken?
    ): Doc {
        val parts = mutableListOf<Doc>()
        val lastIdx = node.children.lastIndex
        for (i in node.children.indices) {
            val child = node.children[i]
            if (child is HtmlFormatParser.TextNode) {
                if (child.raw.isEmpty()) continue
                if (child.raw.isBlank()) {
                    if (!(trimOuterWhitespace && (i == 0 || i == lastIdx))) {
                        parts.add(line)
                    }
                } else {
                    val hasLeadingWs = child.raw.first().isWhitespace() && !(trimOuterWhitespace && i == 0)
                    val hasTrailingWs = child.raw.last().isWhitespace() && !(trimOuterWhitespace && i == lastIdx)
                    val collapsed = collapseTextWhitespace(child.raw)
                    if (hasLeadingWs) parts.add(line)
                    parts.add(text(collapsed))
                    if (hasTrailingWs) parts.add(line)
                }
            } else {
                parts.add(buildNode(child, lfSource, options, depth + 1, token))
            }
        }
        return group(concat(openTag, indent(concat(parts)), closeTag))
    }

    private fun isWhitespaceSensitive(lowerTagName: String, options: FormatterOptions): Boolean {
        return when (options.htmlWhitespaceSensitivity) {
            HtmlWhitespaceSensitivity.STRICT -> true
            HtmlWhitespaceSensitivity.IGNORE -> false
            HtmlWhitespaceSensitivity.CSS -> lowerTagName in HtmlFormatParser.INLINE_TAGS
        }
    }

    private fun buildTextDoc(raw: String): Doc {
        val collapsed = collapseTextWhitespace(raw)
        return if (collapsed.isEmpty()) Doc.EMPTY else text(collapsed)
    }

    private fun collapseTextWhitespace(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val sb = StringBuilder(trimmed.length)
        var prevWs = false
        for (c in trimmed) {
            if (c.isWhitespace()) {
                if (!prevWs) {
                    sb.append(' ')
                    prevWs = true
                }
            } else {
                sb.append(c)
                prevWs = false
            }
        }
        return sb.toString()
    }

    private fun verbatimDoc(raw: String): Doc {
        if (!raw.contains('\n')) return text(raw)
        val lines = raw.split('\n')
        val parts = mutableListOf<Doc>()
        for (i in lines.indices) {
            if (i > 0) parts.add(literalline)
            parts.add(text(lines[i]))
        }
        return concat(parts)
    }

    private fun filterMeaningfulRootNodes(children: List<HtmlFormatParser.HtmlNode>): List<HtmlFormatParser.HtmlNode> {
        return children.filter { !(it is HtmlFormatParser.TextNode && it.raw.isBlank()) }
    }

    private fun hasBlankLineBetween(
        allChildren: List<HtmlFormatParser.HtmlNode>,
        prev: HtmlFormatParser.HtmlNode,
        next: HtmlFormatParser.HtmlNode
    ): Boolean {
        val prevIdx = allChildren.indexOf(prev)
        val nextIdx = allChildren.indexOf(next)
        if (prevIdx < 0 || nextIdx <= prevIdx) return false
        var newlines = 0
        for (i in (prevIdx + 1) until nextIdx) {
            val node = allChildren[i]
            if (node is HtmlFormatParser.TextNode) {
                newlines += node.raw.count { it == '\n' }
            }
        }
        return newlines >= 2
    }
}
