package com.cocode.vcode.ide.core.language.json

import com.cocode.vcode.ide.core.lsp.CancellationToken

/**
 * Lossless, comment-aware recursive-descent parser for JSON and JSONC.
 */
object JsonFormatParser {

    data class JsonComment(
        val text: String,
        val isBlock: Boolean,
        val hasBlankLineBefore: Boolean,
        val start: Int,
        val end: Int
    ) {
        val isIgnoreDirective: Boolean
            get() = text.contains("formatter-ignore")
    }

    sealed interface JsonValue {
        val start: Int
        val end: Int
    }

    data class JsonString(
        val raw: String,
        override val start: Int,
        override val end: Int
    ) : JsonValue

    data class JsonNumber(
        val raw: String,
        val normalized: String,
        override val start: Int,
        override val end: Int
    ) : JsonValue

    data class JsonLiteral(
        val value: String,
        override val start: Int,
        override val end: Int
    ) : JsonValue

    data class JsonProperty(
        val key: JsonString,
        val value: JsonValue,
        val leadingComments: List<JsonComment>,
        val trailingComment: JsonComment?,
        val hasBlankLineBefore: Boolean,
        val ignored: Boolean,
        val start: Int,
        val end: Int
    )

    data class JsonElement(
        val value: JsonValue,
        val leadingComments: List<JsonComment>,
        val trailingComment: JsonComment?,
        val hasBlankLineBefore: Boolean,
        val ignored: Boolean,
        val start: Int,
        val end: Int
    )

    data class JsonObject(
        val properties: List<JsonProperty>,
        val innerTrailingComments: List<JsonComment>,
        override val start: Int,
        override val end: Int
    ) : JsonValue

    data class JsonArray(
        val elements: List<JsonElement>,
        val innerTrailingComments: List<JsonComment>,
        override val start: Int,
        override val end: Int
    ) : JsonValue

    data class JsonDocument(
        val root: JsonValue?,
        val leadingComments: List<JsonComment>,
        val trailingComments: List<JsonComment>,
        val rootIgnored: Boolean,
        val hasErrors: Boolean
    )

    private enum class TokType {
        LBRACE, RBRACE, LBRACKET, RBRACKET, COLON, COMMA,
        STRING, NUMBER, LITERAL, COMMENT, EOF, ERROR
    }

    private data class Token(
        val type: TokType,
        val text: String,
        val start: Int,
        val end: Int,
        val isBlockComment: Boolean = false,
        val blankLinesBefore: Int = 0
    )

    fun isJsoncFile(parser: String?, filepath: String?): Boolean {
        if (parser.equals("jsonc", ignoreCase = true)) return true
        val path = filepath?.trim()?.lowercase() ?: return false
        return path.endsWith(".jsonc") ||
            path.endsWith("/tsconfig.json") || path == "tsconfig.json" ||
            path.endsWith("/jsconfig.json") || path == "jsconfig.json" ||
            path.endsWith("/.eslintrc.json") || path == ".eslintrc.json" ||
            path.contains("/.vscode/") && path.endsWith(".json")
    }

    fun parse(
        source: String,
        allowComments: Boolean,
        token: CancellationToken? = null
    ): JsonDocument {
        val tokens = tokenize(source, allowComments, token)
        if (tokens.any { it.type == TokType.ERROR }) {
            return JsonDocument(null, emptyList(), emptyList(), rootIgnored = false, hasErrors = true)
        }
        val parser = Parser(source, tokens, allowComments, token)
        return parser.parseDocument()
    }

    private fun tokenize(
        src: String,
        allowComments: Boolean,
        token: CancellationToken?
    ): List<Token> {
        val out = ArrayList<Token>(src.length / 8 + 8)
        val len = src.length
        var i = 0
        var blankLines = 0
        var ops = 0

        while (i < len) {
            if ((++ops and 0xFF) == 0) token?.throwIfCancelled()
            val c = src[i]
            if (c == ' ' || c == '\t' || c == '\r') {
                i++
                continue
            }
            if (c == '\n') {
                // Count consecutive newlines after the first as blank lines
                var nlCount = 0
                while (i < len && (src[i] == '\n' || src[i] == '\r' || src[i] == ' ' || src[i] == '\t')) {
                    if (src[i] == '\n') nlCount++
                    i++
                }
                if (nlCount >= 2) blankLines++
                continue
            }

            val currentBlank = blankLines
            blankLines = 0

            when (c) {
                '{' -> { out.add(Token(TokType.LBRACE, "{", i, i + 1, blankLinesBefore = currentBlank)); i++ }
                '}' -> { out.add(Token(TokType.RBRACE, "}", i, i + 1, blankLinesBefore = currentBlank)); i++ }
                '[' -> { out.add(Token(TokType.LBRACKET, "[", i, i + 1, blankLinesBefore = currentBlank)); i++ }
                ']' -> { out.add(Token(TokType.RBRACKET, "]", i, i + 1, blankLinesBefore = currentBlank)); i++ }
                ':' -> { out.add(Token(TokType.COLON, ":", i, i + 1, blankLinesBefore = currentBlank)); i++ }
                ',' -> { out.add(Token(TokType.COMMA, ",", i, i + 1, blankLinesBefore = currentBlank)); i++ }
                '"', '\'' -> {
                    val quoteChar = c
                    val start = i
                    i++
                    var closed = false
                    while (i < len) {
                        val sc = src[i]
                        if (sc == '\\') {
                            if (i + 1 >= len) break
                            i += 2
                        } else if (sc == quoteChar) {
                            i++
                            closed = true
                            break
                        } else if (sc == '\n' || sc == '\r') {
                            break
                        } else {
                            i++
                        }
                    }
                    if (!closed) {
                        out.add(Token(TokType.ERROR, src.substring(start, i), start, i))
                        return out
                    }
                    val rawToken = src.substring(start, i)
                    val normalizedString = if (quoteChar == '\'') normalizeSingleQuotedString(rawToken) else rawToken
                    out.add(Token(TokType.STRING, normalizedString, start, i, blankLinesBefore = currentBlank))
                }
                '/' -> {
                    if (!allowComments || i + 1 >= len) {
                        out.add(Token(TokType.ERROR, "/", i, i + 1))
                        return out
                    }
                    val next = src[i + 1]
                    if (next == '/') {
                        val start = i
                        i += 2
                        while (i < len && src[i] != '\n' && src[i] != '\r') i++
                        out.add(Token(TokType.COMMENT, src.substring(start, i), start, i, isBlockComment = false, blankLinesBefore = currentBlank))
                    } else if (next == '*') {
                        val start = i
                        i += 2
                        var closed = false
                        while (i + 1 < len) {
                            if (src[i] == '*' && src[i + 1] == '/') {
                                i += 2
                                closed = true
                                break
                            }
                            i++
                        }
                        if (!closed) {
                            out.add(Token(TokType.ERROR, src.substring(start, len), start, len))
                            return out
                        }
                        out.add(Token(TokType.COMMENT, src.substring(start, i), start, i, isBlockComment = true, blankLinesBefore = currentBlank))
                    } else {
                        out.add(Token(TokType.ERROR, "/", i, i + 1))
                        return out
                    }
                }
                '-', in '0'..'9' -> {
                    val start = i
                    val numEnd = scanJsonNumber(src, i)
                    if (numEnd <= start) {
                        out.add(Token(TokType.ERROR, src.substring(start, (start + 1).coerceAtMost(len)), start, (start + 1).coerceAtMost(len)))
                        return out
                    }
                    i = numEnd
                    out.add(Token(TokType.NUMBER, src.substring(start, i), start, i, blankLinesBefore = currentBlank))
                }
                't', 'f', 'n' -> {
                    val start = i
                    val lit = when {
                        src.startsWith("true", i) -> "true"
                        src.startsWith("false", i) -> "false"
                        src.startsWith("null", i) -> "null"
                        else -> null
                    }
                    if (lit == null || (i + lit.length < len && src[i + lit.length].isLetterOrDigit())) {
                        out.add(Token(TokType.ERROR, src.substring(start, (start + 1).coerceAtMost(len)), start, (start + 1).coerceAtMost(len)))
                        return out
                    }
                    i += lit.length
                    out.add(Token(TokType.LITERAL, lit, start, i, blankLinesBefore = currentBlank))
                }
                else -> {
                    out.add(Token(TokType.ERROR, c.toString(), i, i + 1))
                    return out
                }
            }
        }
        out.add(Token(TokType.EOF, "", len, len, blankLinesBefore = blankLines))
        return out
    }

    /**
     * Converts a `'...'` string literal into a strict `"..."` JSON string literal:
     * unescapes `\'` -> `'`, escapes unescaped `"` -> `\"`, and preserves all other escapes verbatim.
     */
    private fun normalizeSingleQuotedString(raw: String): String {
        val inner = raw.substring(1, raw.length - 1)
        val sb = StringBuilder(inner.length + 4)
        sb.append('"')
        var i = 0
        val len = inner.length
        while (i < len) {
            val c = inner[i]
            if (c == '\\' && i + 1 < len) {
                val next = inner[i + 1]
                if (next == '\'') {
                    sb.append('\'')
                } else {
                    sb.append('\\').append(next)
                }
                i += 2
            } else if (c == '"') {
                sb.append("\\\"")
                i++
            } else {
                sb.append(c)
                i++
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun scanJsonNumber(src: String, start: Int): Int {
        val len = src.length
        var i = start
        if (i < len && src[i] == '-') i++
        if (i >= len) return -1
        if (src[i] == '0') {
            i++
            if (i < len && src[i] in '0'..'9') return -1 // Leading zeros disallowed in JSON
        } else if (src[i] in '1'..'9') {
            while (i < len && src[i] in '0'..'9') i++
        } else {
            return -1
        }
        if (i < len && src[i] == '.') {
            i++
            if (i >= len || src[i] !in '0'..'9') return -1
            while (i < len && src[i] in '0'..'9') i++
        }
        if (i < len && (src[i] == 'e' || src[i] == 'E')) {
            i++
            if (i < len && (src[i] == '+' || src[i] == '-')) i++
            if (i >= len || src[i] !in '0'..'9') return -1
            while (i < len && src[i] in '0'..'9') i++
        }
        return i
    }

    fun normalizeNumber(raw: String): String {
        val eIdx = raw.indexOfAny(charArrayOf('e', 'E'))
        val mantissa = if (eIdx >= 0) raw.substring(0, eIdx) else raw
        val expPart = if (eIdx >= 0) raw.substring(eIdx + 1) else null

        val dotIdx = mantissa.indexOf('.')
        val normMantissa = if (dotIdx >= 0) {
            var end = mantissa.length
            while (end > dotIdx + 1 && mantissa[end - 1] == '0') end--
            if (end == dotIdx + 1) mantissa.substring(0, dotIdx) else mantissa.substring(0, end)
        } else {
            mantissa
        }

        if (expPart == null) return normMantissa
        var expSign = ""
        var expDigitsStart = 0
        if (expPart.startsWith("-")) {
            expSign = "-"
            expDigitsStart = 1
        } else if (expPart.startsWith("+")) {
            expDigitsStart = 1
        }
        var expDigits = expPart.substring(expDigitsStart).trimStart('0')
        if (expDigits.isEmpty()) expDigits = "0"
        return "${normMantissa}e$expSign$expDigits"
    }

    private class Parser(
        private val src: String,
        private val tokens: List<Token>,
        private val allowTrailingComma: Boolean,
        private val cancelToken: CancellationToken?
    ) {
        private var pos = 0
        var hasErrors = false

        private fun peek(): Token = tokens[pos]

        private fun advance(): Token = tokens[pos++]

        private fun collectComments(): List<JsonComment> {
            val list = ArrayList<JsonComment>()
            while (peek().type == TokType.COMMENT) {
                val t = advance()
                list.add(JsonComment(t.text, t.isBlockComment, t.blankLinesBefore > 0, t.start, t.end))
            }
            return list
        }

        private fun tryTakeSameLineTrailingComment(afterOffset: Int): JsonComment? {
            if (peek().type != TokType.COMMENT) return null
            val next = peek()
            if (!hasNewlineBetween(afterOffset, next.start)) {
                val t = advance()
                return JsonComment(t.text, t.isBlockComment, false, t.start, t.end)
            }
            return null
        }

        private fun hasNewlineBetween(start: Int, end: Int): Boolean {
            for (k in start until end.coerceAtMost(src.length)) {
                if (src[k] == '\n') return true
            }
            return false
        }

        fun parseDocument(): JsonDocument {
            val leading = collectComments()
            if (peek().type == TokType.EOF) {
                return JsonDocument(null, leading, emptyList(), rootIgnored = false, hasErrors = leading.isEmpty())
            }
            val rootIgnored = leading.any { it.isIgnoreDirective }
            val root = parseValue()
            val trailing = collectComments()
            if (peek().type != TokType.EOF) {
                hasErrors = true
            }
            return JsonDocument(root, leading, trailing, rootIgnored, hasErrors)
        }

        private fun parseValue(): JsonValue? {
            cancelToken?.throwIfCancelled()
            val t = peek()
            return when (t.type) {
                TokType.LBRACE -> parseObject()
                TokType.LBRACKET -> parseArray()
                TokType.STRING -> {
                    advance()
                    JsonString(t.text, t.start, t.end)
                }
                TokType.NUMBER -> {
                    advance()
                    JsonNumber(t.text, normalizeNumber(t.text), t.start, t.end)
                }
                TokType.LITERAL -> {
                    advance()
                    JsonLiteral(t.text, t.start, t.end)
                }
                else -> {
                    hasErrors = true
                    null
                }
            }
        }

        private fun parseObject(): JsonObject {
            val open = advance()
            val props = ArrayList<JsonProperty>()
            var innerComments = collectComments()

            while (peek().type != TokType.RBRACE && peek().type != TokType.EOF && !hasErrors) {
                val keyTok = peek()
                if (keyTok.type != TokType.STRING) {
                    hasErrors = true
                    break
                }
                advance()
                val keyNode = JsonString(keyTok.text, keyTok.start, keyTok.end)
                val blankBefore = keyTok.blankLinesBefore > 0 || innerComments.any { it.hasBlankLineBefore }

                val preColonComments = collectComments()
                if (peek().type != TokType.COLON) {
                    hasErrors = true
                    break
                }
                advance()
                val postColonComments = collectComments()

                val valNode = parseValue()
                if (valNode == null) {
                    hasErrors = true
                    break
                }

                var trailing = tryTakeSameLineTrailingComment(valNode.end)
                var hasComma = false
                if (peek().type == TokType.COMMA) {
                    val commaTok = advance()
                    hasComma = true
                    if (trailing == null) {
                        trailing = tryTakeSameLineTrailingComment(commaTok.end)
                    }
                }

                val allLeading = ArrayList<JsonComment>(innerComments.size + preColonComments.size + postColonComments.size)
                allLeading.addAll(innerComments)
                allLeading.addAll(preColonComments)
                allLeading.addAll(postColonComments)

                val ignored = allLeading.any { it.isIgnoreDirective }
                props.add(
                    JsonProperty(
                        key = keyNode,
                        value = valNode,
                        leadingComments = allLeading,
                        trailingComment = trailing,
                        hasBlankLineBefore = blankBefore,
                        ignored = ignored,
                        start = keyNode.start,
                        end = valNode.end
                    )
                )

                innerComments = collectComments()
                if (peek().type == TokType.RBRACE) {
                    if (hasComma && !allowTrailingComma) {
                        // Trailing comma is stripped on output; accept in lenient JSON too
                    }
                    break
                }
                if (!hasComma) {
                    hasErrors = true
                    break
                }
            }

            if (peek().type != TokType.RBRACE) {
                hasErrors = true
                return JsonObject(props, innerComments, open.start, src.length)
            }
            val close = advance()
            return JsonObject(props, innerComments, open.start, close.end)
        }

        private fun parseArray(): JsonArray {
            val open = advance()
            val elems = ArrayList<JsonElement>()
            var innerComments = collectComments()

            while (peek().type != TokType.RBRACKET && peek().type != TokType.EOF && !hasErrors) {
                val firstTok = peek()
                val blankBefore = firstTok.blankLinesBefore > 0 || innerComments.any { it.hasBlankLineBefore }
                val valNode = parseValue()
                if (valNode == null) {
                    hasErrors = true
                    break
                }

                var trailing = tryTakeSameLineTrailingComment(valNode.end)
                var hasComma = false
                if (peek().type == TokType.COMMA) {
                    val commaTok = advance()
                    hasComma = true
                    if (trailing == null) {
                        trailing = tryTakeSameLineTrailingComment(commaTok.end)
                    }
                }

                val ignored = innerComments.any { it.isIgnoreDirective }
                elems.add(
                    JsonElement(
                        value = valNode,
                        leadingComments = innerComments,
                        trailingComment = trailing,
                        hasBlankLineBefore = blankBefore,
                        ignored = ignored,
                        start = valNode.start,
                        end = valNode.end
                    )
                )

                innerComments = collectComments()
                if (peek().type == TokType.RBRACKET) {
                    break
                }
                if (!hasComma) {
                    hasErrors = true
                    break
                }
            }

            if (peek().type != TokType.RBRACKET) {
                hasErrors = true
                return JsonArray(elems, innerComments, open.start, src.length)
            }
            val close = advance()
            return JsonArray(elems, innerComments, open.start, close.end)
        }
    }
}
