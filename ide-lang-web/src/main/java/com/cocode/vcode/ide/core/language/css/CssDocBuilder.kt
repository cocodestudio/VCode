package com.cocode.vcode.ide.core.language.css

import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.doc.Doc
import com.cocode.vcode.ide.core.formatting.doc.concat
import com.cocode.vcode.ide.core.formatting.doc.group
import com.cocode.vcode.ide.core.formatting.doc.hardline
import com.cocode.vcode.ide.core.formatting.doc.indent
import com.cocode.vcode.ide.core.formatting.doc.join
import com.cocode.vcode.ide.core.formatting.doc.line
import com.cocode.vcode.ide.core.formatting.doc.lineSuffix
import com.cocode.vcode.ide.core.formatting.doc.text

/**
 * Converts a [CssFormatParser.CssStylesheet] into a Wadler-Lindig [Doc] tree.
 */
object CssDocBuilder {

    fun build(sheet: CssFormatParser.CssStylesheet, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        buildNodeList(sheet.items, sheet.trailingComments, source, options, parts, isTopLevel = true)
        if (parts.isNotEmpty()) {
            parts.add(hardline)
        }
        return concat(parts)
    }

    private fun buildNodeList(
        nodes: List<CssFormatParser.CssNode>,
        trailingComments: List<CssFormatParser.CssComment>,
        source: String,
        options: FormatterOptions,
        out: MutableList<Doc>,
        isTopLevel: Boolean
    ) {
        for (i in nodes.indices) {
            val node = nodes[i]
            if (i > 0) {
                out.add(hardline)
                val prevIsBlock = nodes[i - 1] is CssFormatParser.CssRule ||
                    (nodes[i - 1] as? CssFormatParser.CssAtRule)?.body != null
                val currIsBlock = node is CssFormatParser.CssRule ||
                    (node as? CssFormatParser.CssAtRule)?.body != null
                if (node.hasBlankLineBefore || (isTopLevel && (prevIsBlock || currIsBlock))) {
                    out.add(hardline)
                }
            }
            out.add(buildNode(node, source, options))
        }
        for (c in trailingComments) {
            if (out.isNotEmpty()) {
                out.add(hardline)
                if (c.hasBlankLineBefore) out.add(hardline)
            }
            out.add(text(c.text))
        }
    }

    private fun buildNode(node: CssFormatParser.CssNode, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        for (i in node.leadingComments.indices) {
            val c = node.leadingComments[i]
            if (i > 0 && c.hasBlankLineBefore) parts.add(hardline)
            parts.add(text(c.text))
            parts.add(hardline)
        }

        if (node.ignored) {
            parts.add(text(source.substring(node.start, node.end).trim()))
        } else {
            when (node) {
                is CssFormatParser.CssRule -> parts.add(buildRule(node, source, options))
                is CssFormatParser.CssAtRule -> parts.add(buildAtRule(node, source, options))
                is CssFormatParser.CssDeclaration -> parts.add(buildDeclaration(node, options))
                is CssFormatParser.CssCommentNode -> parts.add(text(node.comment.text))
            }
        }

        if (node.trailingComment != null) {
            parts.add(lineSuffix(text(" ${node.trailingComment!!.text}")))
        }
        return concat(parts)
    }

    private fun buildRule(rule: CssFormatParser.CssRule, source: String, options: FormatterOptions): Doc {
        val selectors = CssFormatParser.splitTopLevelCommas(rule.rawSelector)
            .map { text(normalizeSelector(it)) }
        val selectorDoc = when {
            selectors.isEmpty() -> text(normalizeSelector(rule.rawSelector))
            selectors.size == 1 -> selectors[0]
            else -> join(concat(text(","), hardline), selectors)
        }
        val bodyParts = ArrayList<Doc>()
        buildNodeList(rule.body, rule.innerTrailingComments, source, options, bodyParts, isTopLevel = false)
        return if (bodyParts.isEmpty()) {
            concat(selectorDoc, text(" {}"))
        } else {
            concat(
                selectorDoc,
                text(" {"),
                indent(concat(hardline, concat(bodyParts))),
                hardline,
                text("}")
            )
        }
    }

    private fun buildAtRule(atRule: CssFormatParser.CssAtRule, source: String, options: FormatterOptions): Doc {
        val headerDoc = formatAtRuleHeader(atRule.rawHeader)
        val body = atRule.body ?: return concat(headerDoc, text(";"))

        val bodyParts = ArrayList<Doc>()
        buildNodeList(body, atRule.innerTrailingComments, source, options, bodyParts, isTopLevel = false)
        return if (bodyParts.isEmpty()) {
            concat(headerDoc, text(" {}"))
        } else {
            concat(
                headerDoc,
                text(" {"),
                indent(concat(hardline, concat(bodyParts))),
                hardline,
                text("}")
            )
        }
    }

    private fun formatAtRuleHeader(rawHeader: String): Doc {
        val parts = CssFormatParser.splitTopLevelCommas(rawHeader)
        if (parts.size <= 1) {
            return text(normalizeAtHeaderSegment(rawHeader))
        }
        val docs = parts.map { text(normalizeAtHeaderSegment(it)) }
        return group(join(concat(text(","), line), docs))
    }

    private fun normalizeAtHeaderSegment(seg: String): String {
        val collapsed = collapseHorizontalWhitespaceOutsideStrings(seg.trim())
        // Normalize `(min-width:768px)` -> `(min-width: 768px)` inside media queries
        val sb = StringBuilder(collapsed.length + 4)
        var inQuote = 0.toChar()
        var paren = 0
        var i = 0
        while (i < collapsed.length) {
            val c = collapsed[i]
            if (inQuote != 0.toChar()) {
                sb.append(c)
                if (c == '\\' && i + 1 < collapsed.length) sb.append(collapsed[++i])
                else if (c == inQuote) inQuote = 0.toChar()
                i++
                continue
            }
            if (c == '"' || c == '\'') {
                inQuote = c
                sb.append(c)
                i++
                continue
            }
            if (c == '(') paren++
            else if (c == ')' && paren > 0) paren--
            if (c == ':' && paren > 0) {
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.deleteCharAt(sb.length - 1)
                sb.append(": ")
                i++
                while (i < collapsed.length && collapsed[i] == ' ') i++
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun buildDeclaration(decl: CssFormatParser.CssDeclaration, options: FormatterOptions): Doc {
        val prop = decl.property.trim()
        val normProp = if (prop.startsWith("--")) prop else prop.lowercase()
        val normVal = normalizeValue(decl.value, options)
        return text("$normProp: $normVal;")
    }

    fun normalizeSelector(selector: String): String {
        return collapseHorizontalWhitespaceOutsideStrings(selector.trim())
    }

    fun normalizeValue(rawValue: String, options: FormatterOptions): String {
        val collapsed = collapseHorizontalWhitespaceOutsideStrings(rawValue.trim())
        val sb = StringBuilder(collapsed.length + 8)
        var i = 0
        val len = collapsed.length
        var inQuote = 0.toChar()
        var inUrl = false
        var parenDepth = 0
        var calcDepth = 0

        while (i < len) {
            val c = collapsed[i]
            if (inQuote != 0.toChar()) {
                if (c == '\\' && i + 1 < len) {
                    sb.append(c).append(collapsed[++i])
                } else {
                    if (c == inQuote) inQuote = 0.toChar()
                    sb.append(c)
                }
                i++
                continue
            }
            if (c == '"' || c == '\'') {
                inQuote = c
                sb.append(if (options.singleQuote) '\'' else '"')
                i++
                continue
            }

            // Detect `url(` so its contents are preserved verbatim
            if (!inUrl && (c == 'u' || c == 'U') && collapsed.regionMatches(i, "url(", 0, 4, ignoreCase = true)) {
                inUrl = true
                parenDepth = 1
                sb.append("url(")
                i += 4
                continue
            }
            if (inUrl) {
                sb.append(c)
                if (c == '(') parenDepth++
                else if (c == ')') {
                    parenDepth--
                    if (parenDepth <= 0) inUrl = false
                }
                i++
                continue
            }

            // Track `calc(` depth for binary operator spacing
            if ((c == 'c' || c == 'C') && collapsed.regionMatches(i, "calc(", 0, 5, ignoreCase = true)) {
                calcDepth++
                sb.append("calc(")
                i += 5
                continue
            }
            if (c == ')' && calcDepth > 0) {
                calcDepth--
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.deleteCharAt(sb.length - 1)
                sb.append(')')
                i++
                continue
            }

            // Lowercase hex color literals (#FFFFFF -> #ffffff)
            if (c == '#') {
                sb.append('#')
                i++
                val hexStart = i
                while (i < len && isHexDigit(collapsed[i])) {
                    sb.append(collapsed[i].lowercaseChar())
                    i++
                }
                if (i == hexStart) continue
                continue
            }

            // Comma spacing: `rgb(0,0,0)` -> `rgb(0, 0, 0)`
            if (c == ',') {
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.deleteCharAt(sb.length - 1)
                sb.append(", ")
                i++
                while (i < len && collapsed[i] == ' ') i++
                continue
            }

            // Space around +, *, / inside calc(...) (preserving `--custom-prop` and unary `-`)
            if (calcDepth > 0 && (c == '+' || c == '*' || c == '/' || c == '-')) {
                val prev = if (sb.isNotEmpty()) sb[sb.length - 1] else '\u0000'
                val next = if (i + 1 < len) collapsed[i + 1] else '\u0000'
                val isCustomPropHyphen = c == '-' && (prev == '-' || next == '-' || prev.isLetterOrDigit() || prev == '_')
                val isUnaryMinus = c == '-' && (prev == '(' || prev == ' ' || prev == '\u0000') && (next.isDigit() || next == '.')
                if (!isCustomPropHyphen && !isUnaryMinus) {
                    while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.deleteCharAt(sb.length - 1)
                    sb.append(' ').append(c).append(' ')
                    i++
                    while (i < len && collapsed[i] == ' ') i++
                    continue
                }
            }

            // Trim spaces immediately inside `(`
            if (c == '(') {
                sb.append('(')
                i++
                while (i < len && collapsed[i] == ' ') i++
                continue
            }

            sb.append(c)
            i++
        }
        return sb.toString().trim()
    }

    private fun isHexDigit(c: Char): Boolean =
        c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun collapseHorizontalWhitespaceOutsideStrings(input: String): String {
        val sb = StringBuilder(input.length)
        var inQuote = 0.toChar()
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (inQuote != 0.toChar()) {
                sb.append(c)
                if (c == '\\' && i + 1 < input.length) sb.append(input[++i])
                else if (c == inQuote) inQuote = 0.toChar()
                i++
                continue
            }
            if (c == '"' || c == '\'') {
                inQuote = c
                sb.append(c)
                i++
                continue
            }
            if (c.isWhitespace()) {
                if (sb.isNotEmpty() && sb[sb.length - 1] != ' ') sb.append(' ')
                i++
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString().trim()
    }
}
