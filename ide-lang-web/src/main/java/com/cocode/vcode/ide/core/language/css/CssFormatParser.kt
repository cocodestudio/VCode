package com.cocode.vcode.ide.core.language.css

import com.cocode.vcode.ide.core.lsp.CancellationToken

/**
 * Lossless, comment-aware recursive-descent parser for CSS, SCSS, and LESS.
 */
object CssFormatParser {

    data class CssComment(
        val text: String,
        val isLineComment: Boolean,
        val hasBlankLineBefore: Boolean,
        val start: Int,
        val end: Int
    ) {
        val isIgnoreDirective: Boolean
            get() = text.contains("formatter-ignore")
    }

    sealed interface CssNode {
        val start: Int
        val end: Int
        val leadingComments: List<CssComment>
        val trailingComment: CssComment?
        val hasBlankLineBefore: Boolean
        val ignored: Boolean
    }

    data class CssStylesheet(
        val items: List<CssNode>,
        val trailingComments: List<CssComment>,
        val hasErrors: Boolean
    )

    data class CssRule(
        val rawSelector: String,
        val body: List<CssNode>,
        val innerTrailingComments: List<CssComment>,
        override val leadingComments: List<CssComment>,
        override val trailingComment: CssComment?,
        override val hasBlankLineBefore: Boolean,
        override val ignored: Boolean,
        override val start: Int,
        override val end: Int
    ) : CssNode

    data class CssAtRule(
        val rawHeader: String,
        val body: List<CssNode>?,
        val innerTrailingComments: List<CssComment>,
        override val leadingComments: List<CssComment>,
        override val trailingComment: CssComment?,
        override val hasBlankLineBefore: Boolean,
        override val ignored: Boolean,
        override val start: Int,
        override val end: Int
    ) : CssNode

    data class CssDeclaration(
        val property: String,
        val value: String,
        override val leadingComments: List<CssComment>,
        override val trailingComment: CssComment?,
        override val hasBlankLineBefore: Boolean,
        override val ignored: Boolean,
        override val start: Int,
        override val end: Int
    ) : CssNode

    data class CssCommentNode(
        val comment: CssComment,
        override val hasBlankLineBefore: Boolean
    ) : CssNode {
        override val start: Int get() = comment.start
        override val end: Int get() = comment.end
        override val leadingComments: List<CssComment> get() = emptyList()
        override val trailingComment: CssComment? get() = null
        override val ignored: Boolean get() = false
    }

    fun parse(source: String, token: CancellationToken? = null): CssStylesheet {
        val parser = Parser(source, token)
        return parser.parseStylesheet()
    }

    /**
     * Splits a selector or media-query list on `,` only at paren/bracket/string depth 0.
     */
    fun splitTopLevelCommas(raw: String): List<String> {
        val out = ArrayList<String>()
        var paren = 0
        var bracket = 0
        var inQuote = 0.toChar()
        var segStart = 0
        var i = 0
        val len = raw.length

        while (i < len) {
            val c = raw[i]
            if (inQuote != 0.toChar()) {
                if (c == '\\' && i + 1 < len) {
                    i += 2
                    continue
                }
                if (c == inQuote) inQuote = 0.toChar()
                i++
                continue
            }
            when (c) {
                '"', '\'' -> inQuote = c
                '(' -> paren++
                ')' -> if (paren > 0) paren--
                '[' -> bracket++
                ']' -> if (bracket > 0) bracket--
                ',' -> if (paren == 0 && bracket == 0) {
                    val part = raw.substring(segStart, i).trim()
                    if (part.isNotEmpty()) out.add(part)
                    segStart = i + 1
                }
            }
            i++
        }
        val tail = raw.substring(segStart).trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    private class Parser(
        private val src: String,
        private val cancelToken: CancellationToken?
    ) {
        private val len = src.length
        private var pos = 0
        var hasErrors = false
        private var ops = 0

        fun parseStylesheet(): CssStylesheet {
            val items = ArrayList<CssNode>()
            val pendingComments = ArrayList<CssComment>()
            var blankBefore = skipWsAndComments(pendingComments)

            while (pos < len && !hasErrors) {
                if ((++ops and 0xFF) == 0) cancelToken?.throwIfCancelled()
                if (src[pos] == '}') {
                    hasErrors = true
                    break
                }
                val node = parseStatement(pendingComments.toList(), blankBefore)
                pendingComments.clear()
                if (node != null) items.add(node)
                blankBefore = skipWsAndComments(pendingComments)
            }

            return CssStylesheet(items, pendingComments, hasErrors)
        }

        private fun parseBlockBody(
            itemsOut: MutableList<CssNode>,
            trailingCommentsOut: MutableList<CssComment>
        ) {
            // Skip opening '{'
            pos++
            val pending = ArrayList<CssComment>()
            var blankBefore = skipWsAndComments(pending)

            while (pos < len && !hasErrors) {
                if ((++ops and 0xFF) == 0) cancelToken?.throwIfCancelled()
                if (src[pos] == '}') {
                    pos++
                    trailingCommentsOut.addAll(pending)
                    return
                }
                val node = parseStatement(pending.toList(), blankBefore)
                pending.clear()
                if (node != null) itemsOut.add(node)
                blankBefore = skipWsAndComments(pending)
            }

            // Reached EOF without closing '}'
            hasErrors = true
            trailingCommentsOut.addAll(pending)
        }

        private fun parseStatement(
            leadingComments: List<CssComment>,
            blankBefore: Boolean
        ): CssNode? {
            if (pos >= len) return null
            val ignored = leadingComments.any { it.isIgnoreDirective }
            val start = pos

            if (src[pos] == '@') {
                return parseAtRule(start, leadingComments, blankBefore, ignored)
            }

            // Scan ahead at paren/bracket/string depth 0 to see whether ';' or '{' comes first.
            val delim = scanToStatementDelimiter(pos)
            if (delim.hasLexError) {
                hasErrors = true
                pos = len
                return null
            }

            return if (delim.kind == '{') {
                val rawSel = src.substring(start, delim.offset).trim()
                pos = delim.offset
                val body = ArrayList<CssNode>()
                val innerTrailing = ArrayList<CssComment>()
                parseBlockBody(body, innerTrailing)
                val end = pos
                val trailing = tryTakeSameLineTrailingComment(end)
                CssRule(
                    rawSelector = rawSel,
                    body = body,
                    innerTrailingComments = innerTrailing,
                    leadingComments = leadingComments,
                    trailingComment = trailing,
                    hasBlankLineBefore = blankBefore,
                    ignored = ignored,
                    start = start,
                    end = end
                )
            } else {
                // Declaration ending at ';', '}', or EOF
                val rawDecl = src.substring(start, delim.offset).trim()
                val end = if (delim.kind == ';') delim.offset + 1 else delim.offset
                pos = end

                val colonIdx = findTopLevelColon(rawDecl)
                if (colonIdx <= 0) {
                    if (rawDecl.isNotEmpty()) hasErrors = true
                    return null
                }
                val prop = rawDecl.substring(0, colonIdx).trim()
                val value = rawDecl.substring(colonIdx + 1).trim()
                val trailing = tryTakeSameLineTrailingComment(end)
                CssDeclaration(
                    property = prop,
                    value = value,
                    leadingComments = leadingComments,
                    trailingComment = trailing,
                    hasBlankLineBefore = blankBefore,
                    ignored = ignored,
                    start = start,
                    end = end
                )
            }
        }

        private fun parseAtRule(
            start: Int,
            leadingComments: List<CssComment>,
            blankBefore: Boolean,
            ignored: Boolean
        ): CssAtRule? {
            val delim = scanToStatementDelimiter(start)
            if (delim.hasLexError) {
                hasErrors = true
                pos = len
                return null
            }

            return if (delim.kind == '{') {
                val header = src.substring(start, delim.offset).trim()
                pos = delim.offset
                val body = ArrayList<CssNode>()
                val innerTrailing = ArrayList<CssComment>()
                parseBlockBody(body, innerTrailing)
                val end = pos
                val trailing = tryTakeSameLineTrailingComment(end)
                CssAtRule(
                    rawHeader = header,
                    body = body,
                    innerTrailingComments = innerTrailing,
                    leadingComments = leadingComments,
                    trailingComment = trailing,
                    hasBlankLineBefore = blankBefore,
                    ignored = ignored,
                    start = start,
                    end = end
                )
            } else {
                val header = src.substring(start, delim.offset).trim()
                val end = if (delim.kind == ';') delim.offset + 1 else delim.offset
                pos = end
                val trailing = tryTakeSameLineTrailingComment(end)
                CssAtRule(
                    rawHeader = header,
                    body = null,
                    innerTrailingComments = emptyList(),
                    leadingComments = leadingComments,
                    trailingComment = trailing,
                    hasBlankLineBefore = blankBefore,
                    ignored = ignored,
                    start = start,
                    end = end
                )
            }
        }

        private data class DelimResult(val kind: Char, val offset: Int, val hasLexError: Boolean = false)

        private fun scanToStatementDelimiter(from: Int): DelimResult {
            var i = from
            var paren = 0
            var bracket = 0
            var inQuote = 0.toChar()

            while (i < len) {
                val c = src[i]
                if (inQuote != 0.toChar()) {
                    if (c == '\\' && i + 1 < len) {
                        i += 2
                        continue
                    }
                    if (c == inQuote) inQuote = 0.toChar()
                    i++
                    continue
                }
                if (c == '"' || c == '\'') {
                    inQuote = c
                    i++
                    continue
                }
                if (c == '/' && i + 1 < len) {
                    if (src[i + 1] == '*') {
                        val end = src.indexOf("*/", i + 2)
                        if (end < 0) return DelimResult('\u0000', len, hasLexError = true)
                        i = end + 2
                        continue
                    }
                    if (src[i + 1] == '/') {
                        val nl = src.indexOf('\n', i + 2)
                        i = if (nl < 0) len else nl + 1
                        continue
                    }
                }
                when (c) {
                    '(' -> paren++
                    ')' -> if (paren > 0) paren-- else return DelimResult('\u0000', i, hasLexError = true)
                    '[' -> bracket++
                    ']' -> if (bracket > 0) bracket-- else return DelimResult('\u0000', i, hasLexError = true)
                    '{', ';', '}' -> if (paren == 0 && bracket == 0) {
                        return DelimResult(c, i)
                    }
                }
                i++
            }
            if (inQuote != 0.toChar() || paren > 0 || bracket > 0) {
                return DelimResult('\u0000', len, hasLexError = true)
            }
            return DelimResult('\u0000', len)
        }

        private fun findTopLevelColon(decl: String): Int {
            var paren = 0
            var bracket = 0
            var inQuote = 0.toChar()
            var i = 0
            while (i < decl.length) {
                val c = decl[i]
                if (inQuote != 0.toChar()) {
                    if (c == '\\' && i + 1 < decl.length) {
                        i += 2
                        continue
                    }
                    if (c == inQuote) inQuote = 0.toChar()
                    i++
                    continue
                }
                when (c) {
                    '"', '\'' -> inQuote = c
                    '(' -> paren++
                    ')' -> if (paren > 0) paren--
                    '[' -> bracket++
                    ']' -> if (bracket > 0) bracket--
                    ':' -> if (paren == 0 && bracket == 0) return i
                }
                i++
            }
            return -1
        }

        private fun skipWsAndComments(commentsOut: MutableList<CssComment>): Boolean {
            var hasBlankLine = false
            while (pos < len) {
                val c = src[pos]
                if (c.isWhitespace()) {
                    var nlCount = 0
                    while (pos < len && src[pos].isWhitespace()) {
                        if (src[pos] == '\n') nlCount++
                        pos++
                    }
                    if (nlCount >= 2) hasBlankLine = true
                    continue
                }
                if (c == '/' && pos + 1 < len) {
                    if (src[pos + 1] == '*') {
                        val cStart = pos
                        val end = src.indexOf("*/", pos + 2)
                        if (end < 0) {
                            hasErrors = true
                            pos = len
                            return hasBlankLine
                        }
                        pos = end + 2
                        commentsOut.add(
                            CssComment(src.substring(cStart, pos), isLineComment = false, hasBlankLineBefore = hasBlankLine, start = cStart, end = pos)
                        )
                        hasBlankLine = false
                        continue
                    }
                    if (src[pos + 1] == '/') {
                        val cStart = pos
                        val nl = src.indexOf('\n', pos + 2)
                        pos = if (nl < 0) len else nl
                        commentsOut.add(
                            CssComment(src.substring(cStart, pos), isLineComment = true, hasBlankLineBefore = hasBlankLine, start = cStart, end = pos)
                        )
                        hasBlankLine = false
                        continue
                    }
                }
                break
            }
            return hasBlankLine
        }

        private fun tryTakeSameLineTrailingComment(afterOffset: Int): CssComment? {
            var i = pos
            while (i < len && (src[i] == ' ' || src[i] == '\t')) i++
            if (i + 1 < len && src[i] == '/') {
                if (src[i + 1] == '/') {
                    val nl = src.indexOf('\n', i + 2)
                    val end = if (nl < 0) len else nl
                    pos = end
                    return CssComment(src.substring(i, end), isLineComment = true, hasBlankLineBefore = false, start = i, end = end)
                }
                if (src[i + 1] == '*') {
                    val endIdx = src.indexOf("*/", i + 2)
                    if (endIdx >= 0) {
                        val end = endIdx + 2
                        var hasNlInside = false
                        for (k in afterOffset until end) {
                            if (src[k] == '\n') {
                                hasNlInside = true
                                break
                            }
                        }
                        if (!hasNlInside) {
                            pos = end
                            return CssComment(src.substring(i, end), isLineComment = false, hasBlankLineBefore = false, start = i, end = end)
                        }
                    }
                }
            }
            return null
        }
    }
}
