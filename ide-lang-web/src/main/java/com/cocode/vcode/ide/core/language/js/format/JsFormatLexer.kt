package com.cocode.vcode.ide.core.language.js.format

import com.cocode.vcode.ide.core.lsp.CancellationToken

/**
 * Context-sensitive lexer for ES2024 JavaScript, TypeScript, and JSX/TSX.
 *
 * Distinguishes regex literals (`/pattern/flags`) from division (`/`, `/=`),
 * tracks nested template literal `${...}` expressions, and preserves all
 * line and block comments with exact source offsets.
 */
object JsFormatLexer {

    enum class TokType {
        IDENT,
        KEYWORD,
        NUMBER,
        STRING,
        REGEX,
        TEMPLATE_NOSUB,
        TEMPLATE_HEAD,
        TEMPLATE_MIDDLE,
        TEMPLATE_TAIL,
        PUNCT,
        EOF,
        ERROR
    }

    data class Token(
        val type: TokType,
        val text: String,
        val start: Int,
        val end: Int,
        val blankLinesBefore: Int,
        val hasNewlineBefore: Boolean
    )

    data class Comment(
        val text: String,
        val isBlock: Boolean,
        val start: Int,
        val end: Int,
        val blankLinesBefore: Int,
        val hasNewlineBefore: Boolean
    ) {
        val isIgnoreDirective: Boolean
            get() = text.contains("formatter-ignore")

        val hasBlankLineBefore: Boolean
            get() = blankLinesBefore > 0
    }

    data class LexResult(
        val tokens: List<Token>,
        val comments: List<Comment>,
        val hasErrors: Boolean
    )

    private val KEYWORDS = setOf(
        "abstract", "as", "async", "await", "break", "case", "catch", "class",
        "const", "continue", "debugger", "declare", "default", "delete", "do",
        "else", "enum", "export", "extends", "false", "finally", "for", "from",
        "function", "get", "if", "implements", "import", "in", "infer",
        "instanceof", "interface", "is", "keyof", "let", "module", "namespace",
        "new", "null", "of", "override", "package", "private", "protected",
        "public", "readonly", "return", "satisfies", "set", "static", "super",
        "switch", "this", "throw", "true", "try", "type", "typeof", "var",
        "void", "while", "with", "yield"
    )

    private val REGEX_PRECEDING_KEYWORDS = setOf(
        "return", "throw", "case", "default", "delete", "void", "typeof",
        "in", "instanceof", "of", "new", "await", "yield", "else", "do", "export"
    )

    private val REGEX_PRECEDING_PUNCTS = setOf(
        "(", "[", "{", ",", ";", ":", "?", "=", "=>", "...",
        "+", "-", "*", "/", "%", "**", "&", "|", "^", "!", "~",
        "<", ">", "<=", ">=", "==", "===", "!=", "!==",
        "&&", "||", "??", "<<", ">>", ">>>",
        "+=", "-=", "*=", "/=", "%=", "**=", "&=", "|=", "^=",
        "&&=", "||=", "??=", "<<=", ">>=", ">>>="
    )

    private val THREE_AND_FOUR_CHAR_OPS = arrayOf(
        ">>>=", "===", "!==", ">>>", "<<=", ">>=", "**=", "&&=", "||=", "??=", "..."
    )

    private val TWO_CHAR_OPS = arrayOf(
        "=>", "?.","++", "--", "**", "??", "&&", "||", "==", "!=", "<=", ">=",
        "<<", ">>", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^="
    )

    fun lex(source: String, token: CancellationToken? = null): LexResult {
        val tokens = ArrayList<Token>(source.length / 4 + 8)
        val comments = ArrayList<Comment>()
        val len = source.length
        var i = 0
        var nlCount = 0
        var hadNewline = false
        var lastSig: Token? = null
        val templateBraceDepths = ArrayList<Int>()
        var ops = 0

        while (i < len) {
            if ((++ops and 0xFF) == 0) token?.throwIfCancelled()
            val c = source[i]

            if (c == ' ' || c == '\t' || c == '\r') {
                i++
                continue
            }
            if (c == '\n') {
                hadNewline = true
                nlCount++
                i++
                continue
            }

            // Comments
            if (c == '/' && i + 1 < len) {
                val next = source[i + 1]
                if (next == '/') {
                    val start = i
                    i += 2
                    while (i < len && source[i] != '\n' && source[i] != '\r') i++
                    comments.add(
                        Comment(
                            text = source.substring(start, i),
                            isBlock = false,
                            start = start,
                            end = i,
                            blankLinesBefore = if (nlCount >= 2) 1 else 0,
                            hasNewlineBefore = hadNewline
                        )
                    )
                    nlCount = 0
                    hadNewline = false
                    continue
                }
                if (next == '*') {
                    val start = i
                    i += 2
                    var closed = false
                    while (i + 1 < len) {
                        if (source[i] == '*' && source[i + 1] == '/') {
                            i += 2
                            closed = true
                            break
                        }
                        i++
                    }
                    if (!closed) {
                        tokens.add(Token(TokType.ERROR, source.substring(start, len), start, len, 0, hadNewline))
                        return LexResult(tokens, comments, hasErrors = true)
                    }
                    val blockText = source.substring(start, i)
                    comments.add(
                        Comment(
                            text = blockText,
                            isBlock = true,
                            start = start,
                            end = i,
                            blankLinesBefore = if (nlCount >= 2) 1 else 0,
                            hasNewlineBefore = hadNewline
                        )
                    )
                    nlCount = 0
                    hadNewline = blockText.contains('\n')
                    continue
                }
            }

            val blankLines = if (nlCount >= 2) 1 else 0
            val nlBefore = hadNewline
            nlCount = 0
            hadNewline = false

            // Template continuation when closing `}` of `${...}`
            if (c == '}' && templateBraceDepths.isNotEmpty() && templateBraceDepths.last() == 0) {
                templateBraceDepths.removeAt(templateBraceDepths.size - 1)
                val segStart = i
                val res = scanTemplatePart(source, i + 1, isHead = false)
                if (res.error) {
                    tokens.add(Token(TokType.ERROR, source.substring(segStart, len), segStart, len, blankLines, nlBefore))
                    return LexResult(tokens, comments, hasErrors = true)
                }
                val tok = Token(res.type, source.substring(segStart, res.end), segStart, res.end, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                if (res.type == TokType.TEMPLATE_MIDDLE) {
                    templateBraceDepths.add(0)
                }
                i = res.end
                continue
            }

            // Track `{` and `}` inside active `${...}` interpolation
            if (c == '{' && templateBraceDepths.isNotEmpty()) {
                templateBraceDepths[templateBraceDepths.size - 1] = templateBraceDepths.last() + 1
            } else if (c == '}' && templateBraceDepths.isNotEmpty()) {
                templateBraceDepths[templateBraceDepths.size - 1] = templateBraceDepths.last() - 1
            }

            // Template literal start
            if (c == '`') {
                val start = i
                val res = scanTemplatePart(source, i + 1, isHead = true)
                if (res.error) {
                    tokens.add(Token(TokType.ERROR, source.substring(start, len), start, len, blankLines, nlBefore))
                    return LexResult(tokens, comments, hasErrors = true)
                }
                val tok = Token(res.type, source.substring(start, res.end), start, res.end, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                if (res.type == TokType.TEMPLATE_HEAD) {
                    templateBraceDepths.add(0)
                }
                i = res.end
                continue
            }

            // String literals
            if (c == '"' || c == '\'') {
                val start = i
                val end = scanString(source, i, c)
                if (end < 0) {
                    tokens.add(Token(TokType.ERROR, source.substring(start, len), start, len, blankLines, nlBefore))
                    return LexResult(tokens, comments, hasErrors = true)
                }
                val tok = Token(TokType.STRING, source.substring(start, end), start, end, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                i = end
                continue
            }

            // Regex literal vs division `/`
            if (c == '/' && canStartRegex(lastSig)) {
                val start = i
                val end = scanRegex(source, i)
                if (end < 0) {
                    tokens.add(Token(TokType.ERROR, source.substring(start, len), start, len, blankLines, nlBefore))
                    return LexResult(tokens, comments, hasErrors = true)
                }
                val tok = Token(TokType.REGEX, source.substring(start, end), start, end, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                i = end
                continue
            }

            // Numbers
            if (c in '0'..'9' || (c == '.' && i + 1 < len && source[i + 1] in '0'..'9')) {
                val start = i
                val end = scanNumber(source, i)
                val tok = Token(TokType.NUMBER, source.substring(start, end), start, end, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                i = end
                continue
            }

            // Identifiers & Keywords (including `#private`)
            if (isIdentStart(c) || (c == '#' && i + 1 < len && isIdentStart(source[i + 1]))) {
                val start = i
                i++
                while (i < len && isIdentPart(source[i])) i++
                val word = source.substring(start, i)
                val type = if (word in KEYWORDS) TokType.KEYWORD else TokType.IDENT
                val tok = Token(type, word, start, i, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                continue
            }

            // Multi-char operators
            val matchedOp = matchOperator(source, i)
            if (matchedOp != null) {
                val tok = Token(TokType.PUNCT, matchedOp, i, i + matchedOp.length, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                i += matchedOp.length
                continue
            }

            // Single-char punctuation / operator
            if (c in "{}()[];,.:?+-*/%&|^!~<>@=") {
                val tok = Token(TokType.PUNCT, c.toString(), i, i + 1, blankLines, nlBefore)
                tokens.add(tok)
                lastSig = tok
                i++
                continue
            }

            tokens.add(Token(TokType.ERROR, c.toString(), i, i + 1, blankLines, nlBefore))
            return LexResult(tokens, comments, hasErrors = true)
        }

        tokens.add(Token(TokType.EOF, "", len, len, if (nlCount >= 2) 1 else 0, hadNewline))
        return LexResult(tokens, comments, hasErrors = false)
    }

    private fun canStartRegex(last: Token?): Boolean {
        if (last == null) return true
        return when (last.type) {
            TokType.KEYWORD -> last.text in REGEX_PRECEDING_KEYWORDS
            TokType.PUNCT -> last.text in REGEX_PRECEDING_PUNCTS
            else -> false
        }
    }

    private fun matchOperator(src: String, i: Int): String? {
        for (op in THREE_AND_FOUR_CHAR_OPS) {
            if (src.startsWith(op, i)) return op
        }
        for (op in TWO_CHAR_OPS) {
            if (src.startsWith(op, i)) return op
        }
        return null
    }

    private fun scanString(src: String, start: Int, quote: Char): Int {
        var i = start + 1
        val len = src.length
        while (i < len) {
            val c = src[i]
            if (c == '\\') {
                if (i + 1 >= len) return -1
                if (src[i + 1] == '\r' && i + 2 < len && src[i + 2] == '\n') i += 3 else i += 2
                continue
            }
            if (c == quote) return i + 1
            if (c == '\n' || c == '\r') return -1
            i++
        }
        return -1
    }

    private fun scanRegex(src: String, start: Int): Int {
        var i = start + 1
        val len = src.length
        var inClass = false
        while (i < len) {
            val c = src[i]
            if (c == '\\') {
                if (i + 1 >= len) return -1
                if (src[i + 1] == '\n' || src[i + 1] == '\r') return -1
                i += 2
                continue
            }
            if (c == '\n' || c == '\r') return -1
            if (c == '[') inClass = true
            else if (c == ']' && inClass) inClass = false
            else if (c == '/' && !inClass) {
                i++
                while (i < len && src[i].isLetter()) i++
                return i
            }
            i++
        }
        return -1
    }

    private data class TemplateScan(val type: TokType, val end: Int, val error: Boolean)

    private fun scanTemplatePart(src: String, contentStart: Int, isHead: Boolean): TemplateScan {
        var i = contentStart
        val len = src.length
        while (i < len) {
            val c = src[i]
            if (c == '\\') {
                if (i + 1 >= len) return TemplateScan(TokType.ERROR, len, error = true)
                i += 2
                continue
            }
            if (c == '$' && i + 1 < len && src[i + 1] == '{') {
                val type = if (isHead) TokType.TEMPLATE_HEAD else TokType.TEMPLATE_MIDDLE
                return TemplateScan(type, i + 2, error = false)
            }
            if (c == '`') {
                val type = if (isHead) TokType.TEMPLATE_NOSUB else TokType.TEMPLATE_TAIL
                return TemplateScan(type, i + 1, error = false)
            }
            i++
        }
        return TemplateScan(TokType.ERROR, len, error = true)
    }

    private fun scanNumber(src: String, start: Int): Int {
        var i = start
        val len = src.length
        if (src[i] == '0' && i + 1 < len) {
            val next = src[i + 1].lowercaseChar()
            if (next == 'x' || next == 'b' || next == 'o') {
                i += 2
                while (i < len && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                if (i < len && src[i] == 'n') i++
                return i
            }
        }
        while (i < len && (src[i].isDigit() || src[i] == '_')) i++
        if (i < len && src[i] == '.' && !(i + 1 < len && src[i + 1] == '.')) {
            i++
            while (i < len && (src[i].isDigit() || src[i] == '_')) i++
        }
        if (i < len && (src[i] == 'e' || src[i] == 'E')) {
            i++
            if (i < len && (src[i] == '+' || src[i] == '-')) i++
            while (i < len && (src[i].isDigit() || src[i] == '_')) i++
        }
        if (i < len && src[i] == 'n') i++
        return i
    }

    private fun isIdentStart(c: Char): Boolean =
        c.isLetter() || c == '_' || c == '$'

    private fun isIdentPart(c: Char): Boolean =
        c.isLetterOrDigit() || c == '_' || c == '$'
}
