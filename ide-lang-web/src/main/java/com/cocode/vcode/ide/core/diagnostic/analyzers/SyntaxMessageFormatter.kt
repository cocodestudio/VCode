package com.cocode.vcode.ide.core.diagnostic.analyzers

/**
 * Formats syntax and missing-token errors into actionable, language-aware diagnostic messages
 * using the exact source line, surrounding tokens, and grammar context.
 */
object SyntaxMessageFormatter {

    @JvmStatic
    @JvmOverloads
    fun format(
        langId: String?,
        sourceText: String?,
        startRow: Int,
        startCol: Int,
        endRow: Int,
        endCol: Int,
        isMissing: Boolean,
        missingSymbol: String? = null,
        parentContext: String? = null
    ): String {
        val normLang = normalizeLang(langId)
        val displayLang = displayLangName(normLang)
        val text = sourceText ?: ""
        val lineText = extractLine(text, startRow)
        val trimmedLine = lineText.trim()
        val safeCol = startCol.coerceIn(0, lineText.length)
        val safeEndCol = if (startRow == endRow) endCol.coerceIn(safeCol, lineText.length) else lineText.length
        val beforeCursor = lineText.substring(0, safeCol).trimEnd()
        val snippet = if (safeEndCol > safeCol) lineText.substring(safeCol, safeEndCol).trim() else ""

        // 1. Explicit missing symbol from Tree-sitter or caller
        if (!missingSymbol.isNullOrBlank()) {
            return when (missingSymbol) {
                ")" -> "Expected ')' to close expression"
                "}" -> if (normLang == "css") "Expected '}' to close CSS rule" else "Expected '}' to close block"
                "]" -> "Expected ']' to close array"
                ">" -> "Expected '>' to close HTML tag"
                ":" -> if (normLang == "json") "Expected ':' after JSON property name" else "Expected ':' after CSS property"
                ";" -> "Expected ';' at end of $displayLang statement"
                "\"", "'" -> "Unterminated string literal"
                "`" -> "Unterminated template literal"
                else -> "Expected '$missingSymbol' in $displayLang ${parentContext ?: "statement"}"
            }
        }

        // 2. Trailing member access '.' or '?.' (e.g. "foo." or "const x = obj.")
        if ((normLang == "javascript" || normLang == "typescript") &&
            (beforeCursor.endsWith("?.") || beforeCursor.endsWith(".") || snippet == "." || snippet == "?.")
        ) {
            val op = if (beforeCursor.endsWith("?.") || snippet == "?.") "?." else "."
            return "Expected property or method name after '$op'"
        }

        // 3. Incomplete assignment ('const x = ;' or 'let a =')
        if ((normLang == "javascript" || normLang == "typescript") &&
            (Regex("""\b(?:const|let|var)\s+[a-zA-Z_$][a-zA-Z0-9_$]*(?:\s*:\s*[^=]+)?\s*=\s*;?\s*$""").containsMatchIn(trimmedLine) ||
                beforeCursor.endsWith("=") && !beforeCursor.endsWith("==") && !beforeCursor.endsWith("=>") && !beforeCursor.endsWith("!="))
        ) {
            return "Expected expression after '='"
        }

        // 4. Empty condition or header ('if ()', 'while ()', 'for ()')
        if ((normLang == "javascript" || normLang == "typescript")) {
            if (Regex("""\bif\s*\(\s*\)""").containsMatchIn(trimmedLine)) {
                return "Expected condition inside 'if (...)'"
            }
            if (Regex("""\bwhile\s*\(\s*\)""").containsMatchIn(trimmedLine)) {
                return "Expected condition inside 'while (...)'"
            }
            if (Regex("""\bfor\s*\(\s*\)""").containsMatchIn(trimmedLine)) {
                return "Incomplete 'for' statement header"
            }
        }

        // 5. Unterminated string or template literal on the line
        if (hasUnclosedQuote(lineText, '`')) {
            return "Unterminated template literal"
        }
        if (hasUnclosedQuote(lineText, '"') || hasUnclosedQuote(lineText, '\'')) {
            return if (normLang == "html") {
                "Unterminated attribute value in HTML tag"
            } else {
                "Unterminated string literal"
            }
        }

        // 6. Language-specific missing delimiter & structure checks
        when (normLang) {
            "css" -> {
                if (trimmedLine.isNotEmpty() && !trimmedLine.contains(":") && !trimmedLine.contains("{") && !trimmedLine.contains("}")) {
                    val propCandidate = trimmedLine.split(Regex("""\s+""")).firstOrNull()?.trim().orEmpty()
                    if (propCandidate.isNotEmpty() && propCandidate.all { it.isLetterOrDigit() || it == '-' }) {
                        return "Expected ':' after CSS property '$propCandidate'"
                    }
                }
                if (beforeCursor.endsWith(":")) {
                    return "Expected property value after ':'"
                }
                if (isMissing || trimmedLine.contains("{") && !text.contains("}")) {
                    return "Expected '}' to close CSS rule"
                }
            }
            "json" -> {
                if (trimmedLine.endsWith(",")) {
                    return "Trailing comma is not allowed in JSON"
                }
                if (beforeCursor.endsWith(":")) {
                    return "Expected JSON value after ':'"
                }
                if (trimmedLine.startsWith("\"") && trimmedLine.contains("\"") && !trimmedLine.contains(":")) {
                    return "Expected ':' after JSON property name"
                }
                if (isMissing) {
                    return "Expected ',' or '}' after JSON property"
                }
            }
            "html" -> {
                val tagMatch = Regex("""<([a-zA-Z][a-zA-Z0-9-]*)[^>]*$""").find(beforeCursor + snippet)
                if (tagMatch != null) {
                    return "Expected '>' to close '<${tagMatch.groupValues[1]}>' start tag"
                }
            }
        }

        // 7. Unclosed delimiter on line/before cursor
        val unclosed = findLastUnclosedDelimiter(beforeCursor)
        if (unclosed != null) {
            return when (unclosed) {
                '(' -> "Expected ')' to close expression"
                '[' -> "Expected ']' to close array"
                '{' -> if (normLang == "css") "Expected '}' to close CSS rule" else "Expected '}' to close block"
                else -> "Incomplete $displayLang expression"
            }
        }

        // 8. Missing-node fallback (never "Syntax error: missing element")
        if (isMissing) {
            return if (trimmedLine.isEmpty() || safeCol >= lineText.trimEnd().length) {
                "Incomplete $displayLang statement at end of line"
            } else {
                "Expected token before '${trimmedLine.take(24)}' in $displayLang ${parentContext ?: "statement"}"
            }
        }

        // 9. General fallback (never bare "Syntax error" or "Syntax error near '.'")
        if (snippet.isNotEmpty() && snippet != "." && snippet.length <= 24) {
            return "Unexpected token '$snippet' in $displayLang ${parentContext ?: "statement"}"
        }
        if (trimmedLine.isNotEmpty()) {
            return "Invalid $displayLang syntax near '${trimmedLine.take(28)}'"
        }
        return "Incomplete $displayLang statement at end of line"
    }

    @JvmStatic
    fun formatFromOffsets(langId: String?, sourceText: String?, startOffset: Int, endOffset: Int): String {
        val text = sourceText ?: ""
        val s = startOffset.coerceIn(0, text.length)
        val e = endOffset.coerceIn(s, text.length)
        val startRow = countNewlines(text, s)
        val startCol = s - (text.lastIndexOf('\n', (s - 1).coerceAtLeast(0)).let { if (s == 0 || it < 0) -1 else it } + 1)
        val endRow = countNewlines(text, e)
        val endCol = e - (text.lastIndexOf('\n', (e - 1).coerceAtLeast(0)).let { if (e == 0 || it < 0) -1 else it } + 1)
        return format(langId, text, startRow, startCol, endRow, endCol, isMissing = false)
    }

    private fun normalizeLang(langId: String?): String {
        val l = langId?.trim()?.lowercase().orEmpty()
        return when {
            l.contains("typescript") || l == "ts" || l == "tsx" -> "typescript"
            l.contains("javascript") || l == "js" || l == "jsx" || l == "mjs" || l == "cjs" -> "javascript"
            l.contains("html") -> "html"
            l.contains("css") || l.contains("scss") -> "css"
            l.contains("json") -> "json"
            l.contains("markdown") || l == "md" -> "markdown"
            else -> l
        }
    }

    private fun displayLangName(normLang: String): String = when (normLang) {
        "javascript" -> "JavaScript"
        "typescript" -> "TypeScript"
        "html" -> "HTML"
        "css" -> "CSS"
        "json" -> "JSON"
        "markdown" -> "Markdown"
        else -> "code"
    }

    private fun extractLine(text: String, row: Int): String {
        if (text.isEmpty() || row < 0) return ""
        var curRow = 0
        var lineStart = 0
        for (i in text.indices) {
            if (curRow == row) {
                lineStart = i
                break
            }
            if (text[i] == '\n') {
                curRow++
                if (curRow == row) {
                    lineStart = i + 1
                    break
                }
            }
        }
        if (curRow != row) return ""
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        return text.substring(lineStart, lineEnd).trimEnd('\r')
    }

    private fun countNewlines(text: String, offset: Int): Int {
        var count = 0
        val limit = offset.coerceIn(0, text.length)
        for (i in 0 until limit) {
            if (text[i] == '\n') count++
        }
        return count
    }

    private fun hasUnclosedQuote(line: String, quote: Char): Boolean {
        var open = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (c == quote) open = !open
            i++
        }
        return open
    }

    private fun findLastUnclosedDelimiter(text: String): Char? {
        val stack = ArrayDeque<Char>()
        for (c in text) {
            when (c) {
                '(', '[', '{' -> stack.addLast(c)
                ')' -> if (stack.lastOrNull() == '(') stack.removeLast()
                ']' -> if (stack.lastOrNull() == '[') stack.removeLast()
                '}' -> if (stack.lastOrNull() == '{') stack.removeLast()
            }
        }
        return stack.lastOrNull()
    }
}
