package com.cocode.vcode.ide.views.compose.doc

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.annotation.ColorInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import com.cocode.vcode.ide.core.lsp.model.SignatureInformation
import com.cocode.vcode.ide.editor.ui.R
import com.cocode.vcode.ide.views.compose.theme.VCodeColors

/**
 * Shared declaration & signature syntax highlighter producing both Compose [AnnotatedString]
 * for the UI and Android [SpannableStringBuilder] for legacy/test APIs from one tokenizer.
 */
object DeclarationSyntaxHighlighter {

    enum class TokenRole {
        FUNCTION,
        PARAM,
        ACTIVE_PARAM,
        KEYWORD,
        TYPE,
        STRING,
        NUMBER,
        OPERATOR,
        PUNCTUATION,
        COMMENT
    }

    private interface TokenSink {
        val length: Int
        fun append(text: CharSequence)
        fun append(ch: Char)
        fun charAt(index: Int): Char
        fun addStyle(start: Int, end: Int, role: TokenRole, bold: Boolean = false)
    }

    private class ComposeTokenSink(
        private val colors: VCodeColors
    ) : TokenSink {
        private val builder = AnnotatedString.Builder()
        private val raw = StringBuilder()

        override val length: Int get() = raw.length

        override fun append(text: CharSequence) {
            builder.append(text)
            raw.append(text)
        }

        override fun append(ch: Char) {
            builder.append(ch)
            raw.append(ch)
        }

        override fun charAt(index: Int): Char = raw[index]

        override fun addStyle(start: Int, end: Int, role: TokenRole, bold: Boolean) {
            if (start >= end) return
            builder.addStyle(
                SpanStyle(
                    color = role.toComposeColor(colors),
                    fontWeight = if (bold) FontWeight.Bold else null
                ),
                start,
                end
            )
        }

        fun build(): AnnotatedString = builder.toAnnotatedString()
    }

    private class SpannableTokenSink(
        private val sb: SpannableStringBuilder,
        private val palette: IntPalette
    ) : TokenSink {
        override val length: Int get() = sb.length

        override fun append(text: CharSequence) {
            sb.append(text)
        }

        override fun append(ch: Char) {
            sb.append(ch)
        }

        override fun charAt(index: Int): Char = sb[index]

        override fun addStyle(start: Int, end: Int, role: TokenRole, bold: Boolean) {
            if (start >= end) return
            sb.setSpan(
                ForegroundColorSpan(role.toAndroidColor(palette)),
                start,
                end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (bold) {
                sb.setSpan(
                    StyleSpan(Typeface.BOLD),
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
    }

    data class IntPalette(
        @ColorInt val function: Int,
        @ColorInt val param: Int,
        @ColorInt val activeParam: Int,
        @ColorInt val keyword: Int,
        @ColorInt val type: Int,
        @ColorInt val string: Int,
        @ColorInt val number: Int,
        @ColorInt val operator: Int,
        @ColorInt val punctuation: Int,
        @ColorInt val comment: Int
    ) {
        companion object {
            fun fromContext(context: Context?): IntPalette {
                if (context == null) {
                    return IntPalette(0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
                }
                return IntPalette(
                    function = ContextCompat.getColor(context, R.color.vcode_color_js_function),
                    param = ContextCompat.getColor(context, R.color.vcode_color_html_attribute),
                    activeParam = ContextCompat.getColor(context, R.color.vcode_accent_primary),
                    keyword = ContextCompat.getColor(context, R.color.vcode_color_js_keyword),
                    type = ContextCompat.getColor(context, R.color.vcode_color_css_property),
                    string = ContextCompat.getColor(context, R.color.vcode_color_js_string),
                    number = ContextCompat.getColor(context, R.color.vcode_color_js_number),
                    operator = ContextCompat.getColor(context, R.color.vcode_color_js_operator),
                    punctuation = ContextCompat.getColor(context, R.color.vcode_color_json_colon),
                    comment = ContextCompat.getColor(context, R.color.vcode_color_js_comment)
                )
            }
        }
    }

    /**
     * Extracts only the simple method or function name from a signature prefix string,
     * stripping receiver objects, chaining dots, `new` keywords, and generic arguments.
     */
    fun extractMethodName(prefix: String?): String {
        if (prefix == null) return ""
        var result = prefix.trim()
        if (result.startsWith("new ")) {
            result = result.substring(4).trim()
        }
        val genericStart = result.indexOf('<')
        if (genericStart >= 0 && result.endsWith(">")) {
            result = result.substring(0, genericStart).trim()
        }
        val lastDot = result.lastIndexOf('.')
        if (lastDot >= 0) {
            result = result.substring(lastDot + 1).trim()
        }
        while (result.startsWith(".")) {
            result = result.substring(1).trim()
        }
        return result
    }

    fun formatSignatureHeader(
        signature: SignatureInformation,
        activeParameter: Int,
        colors: VCodeColors
    ): AnnotatedString {
        val sink = ComposeTokenSink(colors)
        emitSignatureHeader(signature, activeParameter, sink)
        return sink.build()
    }

    fun formatSignatureHeaderSpannable(
        signature: SignatureInformation,
        activeParameter: Int,
        palette: IntPalette
    ): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        emitSignatureHeader(signature, activeParameter, SpannableTokenSink(sb, palette))
        return sb
    }

    fun highlightDeclaration(text: String?, colors: VCodeColors): AnnotatedString {
        if (text.isNullOrEmpty()) return buildAnnotatedString { }
        val sink = ComposeTokenSink(colors)
        emitDeclarationTokens(text, sink)
        return sink.build()
    }

    fun highlightCodeBlock(text: String?, language: String?, colors: VCodeColors): AnnotatedString {
        if (text.isNullOrEmpty()) return buildAnnotatedString { }
        val sink = ComposeTokenSink(colors)
        when (language?.trim()?.lowercase()) {
            "html", "htm", "svg" -> emitHtmlTokens(text, sink)
            "css", "scss", "less" -> emitCssTokens(text, sink)
            "json", "jsonc" -> emitJsonTokens(text, sink)
            else -> emitDeclarationTokens(text, sink)
        }
        return sink.build()
    }

    fun highlightDeclarationSpannable(text: String?, palette: IntPalette): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        if (text.isNullOrEmpty()) return sb
        emitDeclarationTokens(text, SpannableTokenSink(sb, palette))
        return sb
    }

    fun formatTypeSnippetSpannable(
        sb: SpannableStringBuilder?,
        typeStr: String?,
        palette: IntPalette
    ) {
        if (sb == null || typeStr.isNullOrEmpty()) return
        emitTypeSnippetTokens(typeStr, SpannableTokenSink(sb, palette))
    }

    private fun emitSignatureHeader(
        activeSig: SignatureInformation,
        activeParameter: Int,
        sink: TokenSink
    ) {
        val label = activeSig.label
        val openParen = label.indexOf('(')
        val methodName: String
        var suffix = ""

        if (openParen >= 0) {
            methodName = extractMethodName(label.substring(0, openParen))
            val closeParen = label.lastIndexOf(')')
            suffix = if (closeParen > openParen) label.substring(closeParen) else ")"
        } else {
            methodName = extractMethodName(label)
        }

        val mStart = sink.length
        sink.append(methodName)
        sink.addStyle(mStart, sink.length, TokenRole.FUNCTION, bold = true)

        val params = activeSig.parameters
        if (openParen >= 0 || params.isNotEmpty()) {
            val openStart = sink.length
            sink.append('(')
            sink.addStyle(openStart, sink.length, TokenRole.OPERATOR)

            for (i in params.indices) {
                val param = params[i]
                val paramLabel = param.label
                val isLast = i == params.lastIndex
                val isRest = paramLabel.trim().startsWith("...")
                val isActive = i == activeParameter || (isLast && isRest && activeParameter >= i)

                if (isActive) {
                    val pStart = sink.length
                    sink.append(paramLabel)
                    sink.addStyle(pStart, sink.length, TokenRole.ACTIVE_PARAM, bold = true)
                } else {
                    emitInactiveParameter(paramLabel, sink)
                }

                if (i < params.lastIndex) {
                    val commaStart = sink.length
                    sink.append(", ")
                    sink.addStyle(commaStart, commaStart + 1, TokenRole.PUNCTUATION)
                }
            }

            val closeStart = sink.length
            sink.append(')')
            sink.addStyle(closeStart, sink.length, TokenRole.OPERATOR)

            if (suffix.startsWith(")")) {
                val returnTypePart = suffix.substring(1).trim()
                if (returnTypePart.isNotEmpty()) {
                    if (returnTypePart.startsWith(":")) {
                        sink.append(' ')
                    }
                    emitTypeSnippetTokens(returnTypePart, sink)
                }
            }
        }
    }

    private fun emitInactiveParameter(paramLabel: String, sink: TokenSink) {
        if (paramLabel.isEmpty()) return

        var colonIdx = -1
        var eqIdx = -1
        var depth = 0
        for (i in paramLabel.indices) {
            val c = paramLabel[i]
            if (c == '(' || c == '{' || c == '[' || c == '<') {
                depth++
            } else if (c == ')' || c == '}' || c == ']' || c == '>') {
                if (depth > 0) depth--
            } else if (depth == 0) {
                if (c == ':' && colonIdx == -1) {
                    colonIdx = i
                    break
                } else if (c == '=' && eqIdx == -1) {
                    eqIdx = i
                }
            }
        }

        when {
            colonIdx >= 0 -> {
                emitParameterIdentifier(paramLabel.substring(0, colonIdx), sink)
                emitTypeSnippetTokens(paramLabel.substring(colonIdx), sink)
            }
            eqIdx >= 0 -> {
                emitParameterIdentifier(paramLabel.substring(0, eqIdx), sink)
                emitTypeSnippetTokens(paramLabel.substring(eqIdx), sink)
            }
            else -> emitParameterIdentifier(paramLabel, sink)
        }
    }

    private fun emitParameterIdentifier(rawIdentifier: String, sink: TokenSink) {
        if (rawIdentifier.isEmpty()) return
        var identifier = rawIdentifier
        if (identifier.startsWith("...")) {
            val sStart = sink.length
            sink.append("...")
            sink.addStyle(sStart, sink.length, TokenRole.OPERATOR)
            identifier = identifier.substring(3)
        }
        val pStart = sink.length
        if (identifier.endsWith("?")) {
            sink.append(identifier.substring(0, identifier.length - 1))
            sink.addStyle(pStart, sink.length, TokenRole.PARAM)
            val qStart = sink.length
            sink.append('?')
            sink.addStyle(qStart, sink.length, TokenRole.OPERATOR)
        } else {
            sink.append(identifier)
            sink.addStyle(pStart, sink.length, TokenRole.PARAM)
        }
    }

    private fun emitTypeSnippetTokens(typeStr: String, sink: TokenSink) {
        val len = typeStr.length
        var i = 0
        while (i < len) {
            val c = typeStr[i]
            when {
                c.isWhitespace() -> {
                    sink.append(c)
                    i++
                }
                c == ':' || c == ',' || c == ';' -> {
                    val start = sink.length
                    sink.append(c)
                    sink.addStyle(start, sink.length, TokenRole.PUNCTUATION)
                    i++
                }
                c == '=' && i + 1 < len && typeStr[i + 1] == '>' -> {
                    val start = sink.length
                    sink.append("=>")
                    sink.addStyle(start, sink.length, TokenRole.OPERATOR)
                    i += 2
                }
                c == '.' && i + 2 < len && typeStr[i + 1] == '.' && typeStr[i + 2] == '.' -> {
                    val start = sink.length
                    sink.append("...")
                    sink.addStyle(start, sink.length, TokenRole.OPERATOR)
                    i += 3
                }
                c == '|' || c == '&' || c == '?' || c == '=' ||
                    c == '<' || c == '>' || c == '[' || c == ']' || c == '(' || c == ')' -> {
                    val start = sink.length
                    sink.append(c)
                    sink.addStyle(start, sink.length, TokenRole.OPERATOR)
                    i++
                }
                c == '\'' || c == '"' || c == '`' -> {
                    val start = sink.length
                    i = appendQuotedLiteral(typeStr, i, sink)
                    sink.addStyle(start, sink.length, TokenRole.STRING)
                }
                Character.isDigit(c) -> {
                    val start = sink.length
                    while (i < len && (Character.isDigit(typeStr[i]) || typeStr[i] == '.')) {
                        sink.append(typeStr[i])
                        i++
                    }
                    sink.addStyle(start, sink.length, TokenRole.NUMBER)
                }
                Character.isJavaIdentifierStart(c) -> {
                    val start = sink.length
                    val wordStart = i
                    while (i < len && Character.isJavaIdentifierPart(typeStr[i])) {
                        i++
                    }
                    val word = typeStr.substring(wordStart, i)
                    sink.append(word)
                    val role = if (isPrimitiveType(word)) TokenRole.KEYWORD else TokenRole.TYPE
                    sink.addStyle(start, sink.length, role)
                }
                else -> {
                    sink.append(c)
                    i++
                }
            }
        }
    }

    private fun emitDeclarationTokens(text: String, sink: TokenSink) {
        val len = text.length
        var i = 0
        var parenDepth = 0
        var lastKeyword: String? = null
        var afterKindTag = false

        while (i < len) {
            val c = text[i]

            if (c.isWhitespace()) {
                sink.append(c)
                i++
                continue
            }

            // Kind tags in parentheses at start or after whitespace: (method), (property), (variable)
            if (c == '(' && (sink.length == 0 || sink.charAt(sink.length - 1).isWhitespace())) {
                val closeParen = text.indexOf(')', i)
                if (closeParen > i) {
                    val inside = text.substring(i + 1, closeParen).trim()
                    if (inside.isNotEmpty() &&
                        inside.indexOf(':') < 0 &&
                        inside.indexOf(';') < 0 &&
                        inside.indexOf(',') < 0 &&
                        !inside.contains("=>")
                    ) {
                        val pStart = sink.length
                        sink.append('(')
                        sink.addStyle(pStart, sink.length, TokenRole.OPERATOR)

                        val tStart = sink.length
                        sink.append(inside)
                        sink.addStyle(tStart, sink.length, TokenRole.KEYWORD)

                        val pEnd = sink.length
                        sink.append(')')
                        sink.addStyle(pEnd, sink.length, TokenRole.OPERATOR)

                        afterKindTag = true
                        i = closeParen + 1
                        continue
                    }
                }
            }

            // Line and block comments
            if (c == '/' && i + 1 < len) {
                val nextC = text[i + 1]
                if (nextC == '/') {
                    val endLine = text.indexOf('\n', i).let { if (it < 0) len else it }
                    val cStart = sink.length
                    sink.append(text.subSequence(i, endLine))
                    sink.addStyle(cStart, sink.length, TokenRole.COMMENT)
                    i = endLine
                    continue
                } else if (nextC == '*') {
                    val endBlock = text.indexOf("*/", i + 2).let { if (it < 0) len else it + 2 }
                    val cStart = sink.length
                    sink.append(text.subSequence(i, endBlock))
                    sink.addStyle(cStart, sink.length, TokenRole.COMMENT)
                    i = endBlock
                    continue
                }
            }

            // String literals
            if (c == '\'' || c == '"' || c == '`') {
                val sStart = sink.length
                i = appendQuotedLiteral(text, i, sink)
                sink.addStyle(sStart, sink.length, TokenRole.STRING)
                continue
            }

            // Decorators (@dec)
            if (c == '@' && i + 1 < len && Character.isJavaIdentifierStart(text[i + 1])) {
                val dStart = sink.length
                sink.append('@')
                i++
                while (i < len && Character.isJavaIdentifierPart(text[i])) {
                    sink.append(text[i])
                    i++
                }
                sink.addStyle(dStart, sink.length, TokenRole.KEYWORD)
                continue
            }

            // Private fields/methods (#secret)
            if (c == '#' && i + 1 < len && Character.isJavaIdentifierStart(text[i + 1])) {
                val pStart = sink.length
                sink.append('#')
                i++
                while (i < len && Character.isJavaIdentifierPart(text[i])) {
                    sink.append(text[i])
                    i++
                }
                sink.addStyle(pStart, sink.length, TokenRole.PARAM)
                continue
            }

            // Numeric literals (hex, binary, octal, separators, BigInt)
            if (Character.isDigit(c)) {
                val nStart = sink.length
                if (c == '0' && i + 1 < len && (text[i + 1] == 'x' || text[i + 1] == 'X' || text[i + 1] == 'b' || text[i + 1] == 'B' || text[i + 1] == 'o' || text[i + 1] == 'O')) {
                    sink.append(text[i])
                    sink.append(text[i + 1])
                    i += 2
                    while (i < len && (Character.isLetterOrDigit(text[i]) || text[i] == '_')) {
                        sink.append(text[i])
                        i++
                    }
                } else {
                    while (i < len && (Character.isDigit(text[i]) || text[i] == '.' || text[i] == '_')) {
                        sink.append(text[i])
                        i++
                    }
                    if (i < len && (text[i] == 'e' || text[i] == 'E')) {
                        sink.append(text[i])
                        i++
                        if (i < len && (text[i] == '+' || text[i] == '-')) {
                            sink.append(text[i])
                            i++
                        }
                        while (i < len && (Character.isDigit(text[i]) || text[i] == '_')) {
                            sink.append(text[i])
                            i++
                        }
                    }
                }
                if (i < len && text[i] == 'n') {
                    sink.append('n')
                    i++
                }
                sink.addStyle(nStart, sink.length, TokenRole.NUMBER)
                continue
            }

            // Multi-character operators (?. / ?? / ??= / => / ...)
            if (c == '?' && i + 1 < len && (text[i + 1] == '.' || text[i + 1] == '?')) {
                val oStart = sink.length
                if (text[i + 1] == '?' && i + 2 < len && text[i + 2] == '=') {
                    sink.append("??=")
                    i += 3
                } else {
                    sink.append(text.subSequence(i, i + 2))
                    i += 2
                }
                sink.addStyle(oStart, sink.length, TokenRole.OPERATOR)
                continue
            }
            if (c == '=' && i + 1 < len && text[i + 1] == '>') {
                val oStart = sink.length
                sink.append("=>")
                sink.addStyle(oStart, sink.length, TokenRole.OPERATOR)
                i += 2
                continue
            }
            if (c == '.' && i + 2 < len && text[i + 1] == '.' && text[i + 2] == '.') {
                val oStart = sink.length
                sink.append("...")
                sink.addStyle(oStart, sink.length, TokenRole.OPERATOR)
                i += 3
                continue
            }
            if ((c == '=' || c == '!') && i + 1 < len && text[i + 1] == '=') {
                val oStart = sink.length
                if (i + 2 < len && text[i + 2] == '=') {
                    sink.append(text.subSequence(i, i + 3))
                    i += 3
                } else {
                    sink.append(text.subSequence(i, i + 2))
                    i += 2
                }
                sink.addStyle(oStart, sink.length, TokenRole.OPERATOR)
                continue
            }

            // Single-character operators and punctuation
            if (c == '(') {
                val oStart = sink.length
                sink.append('(')
                sink.addStyle(oStart, sink.length, TokenRole.OPERATOR)
                parenDepth++
                i++
                continue
            }
            if (c == ')') {
                val oStart = sink.length
                sink.append(')')
                sink.addStyle(oStart, sink.length, TokenRole.OPERATOR)
                if (parenDepth > 0) parenDepth--
                i++
                continue
            }
            if (c == ':' || c == ',' || c == ';') {
                val pStart = sink.length
                sink.append(c)
                sink.addStyle(pStart, sink.length, TokenRole.PUNCTUATION)
                i++
                continue
            }
            if (c == '|' || c == '&' || c == '?' || c == '=' || c == '<' || c == '>' ||
                c == '[' || c == ']' || c == '{' || c == '}' || c == '.' ||
                c == '+' || c == '-' || c == '*' || c == '/' || c == '!' ||
                c == '~' || c == '^' || c == '%'
            ) {
                val oStart = sink.length
                sink.append(c)
                sink.addStyle(oStart, sink.length, TokenRole.OPERATOR)
                i++
                continue
            }

            // Identifiers and keywords
            if (Character.isJavaIdentifierStart(c)) {
                val wordStart = i
                while (i < len && Character.isJavaIdentifierPart(text[i])) {
                    i++
                }
                val word = text.substring(wordStart, i)
                val wStart = sink.length
                sink.append(word)

                if (isDeclarationKeyword(word)) {
                    sink.addStyle(wStart, sink.length, TokenRole.KEYWORD)
                    lastKeyword = word
                } else if (isPrimitiveType(word)) {
                    sink.addStyle(wStart, sink.length, TokenRole.KEYWORD)
                } else {
                    val isFunc = isFollowedByParen(text, i)
                    val isReceiver = i < len && text[i] == '.'

                    when {
                        isFunc && lastKeyword !in setOf("class", "interface", "type") -> {
                            sink.addStyle(wStart, sink.length, TokenRole.FUNCTION, bold = true)
                        }
                        lastKeyword in setOf("class", "interface", "type", "enum") -> {
                            sink.addStyle(wStart, sink.length, TokenRole.TYPE, bold = true)
                            lastKeyword = null
                        }
                        lastKeyword in setOf("extends", "implements", "new") -> {
                            sink.addStyle(wStart, sink.length, TokenRole.TYPE)
                            lastKeyword = null
                        }
                        lastKeyword in setOf("const", "let", "var") -> {
                            sink.addStyle(wStart, sink.length, TokenRole.PARAM, bold = true)
                            lastKeyword = null
                        }
                        isReceiver -> {
                            sink.addStyle(wStart, sink.length, TokenRole.TYPE)
                            afterKindTag = false
                        }
                        afterKindTag -> {
                            afterKindTag = false
                            sink.addStyle(wStart, sink.length, TokenRole.PARAM, bold = true)
                        }
                        parenDepth > 0 && isParameterName(text, i) -> {
                            sink.addStyle(wStart, sink.length, TokenRole.PARAM)
                        }
                        word[0].isUpperCase() -> {
                            sink.addStyle(wStart, sink.length, TokenRole.TYPE)
                        }
                        else -> {
                            sink.addStyle(wStart, sink.length, TokenRole.PARAM)
                        }
                    }
                }
                continue
            }

            sink.append(c)
            i++
        }
    }

    private fun appendQuotedLiteral(text: String, startIndex: Int, sink: TokenSink): Int {
        val len = text.length
        val quote = text[startIndex]
        sink.append(quote)
        var i = startIndex + 1
        while (i < len) {
            val ch = text[i]
            sink.append(ch)
            i++
            if (ch == '\\' && i < len) {
                sink.append(text[i])
                i++
            } else if (ch == quote) {
                break
            }
        }
        return i
    }

    private fun isPrimitiveType(word: String): Boolean = word in PRIMITIVE_TYPES

    private fun isDeclarationKeyword(word: String): Boolean = word in DECLARATION_KEYWORDS

    private fun isFollowedByParen(text: String, offset: Int): Boolean {
        val len = text.length
        var k = offset
        while (k < len && text[k].isWhitespace()) k++
        if (k >= len) return false
        val c = text[k]
        if (c == '(') return true
        if (c == '<') {
            var depth = 1
            k++
            while (k < len && depth > 0) {
                when (text[k]) {
                    '<' -> depth++
                    '>' -> depth--
                    '(', ';', '\n' -> break
                }
                k++
            }
            if (depth == 0) {
                while (k < len && text[k].isWhitespace()) k++
                return k < len && text[k] == '('
            }
        }
        return false
    }

    private fun isParameterName(text: String, offset: Int): Boolean {
        val len = text.length
        var k = offset
        while (k < len && text[k].isWhitespace()) k++
        if (k >= len) return false
        val c = text[k]
        return c == ':' || c == '?' || c == '=' || c == ',' || c == ')'
    }

    private fun TokenRole.toComposeColor(colors: VCodeColors): Color = when (this) {
        TokenRole.FUNCTION -> colors.syntaxFunction
        TokenRole.PARAM -> colors.syntaxParam
        TokenRole.ACTIVE_PARAM -> colors.accentPrimary
        TokenRole.KEYWORD -> colors.syntaxKeyword
        TokenRole.TYPE -> colors.syntaxType
        TokenRole.STRING -> colors.syntaxString
        TokenRole.NUMBER -> colors.syntaxNumber
        TokenRole.OPERATOR -> colors.syntaxOperator
        TokenRole.PUNCTUATION -> colors.syntaxPunctuation
        TokenRole.COMMENT -> colors.syntaxComment
    }

    @ColorInt
    private fun TokenRole.toAndroidColor(palette: IntPalette): Int = when (this) {
        TokenRole.FUNCTION -> palette.function
        TokenRole.PARAM -> palette.param
        TokenRole.ACTIVE_PARAM -> palette.activeParam
        TokenRole.KEYWORD -> palette.keyword
        TokenRole.TYPE -> palette.type
        TokenRole.STRING -> palette.string
        TokenRole.NUMBER -> palette.number
        TokenRole.OPERATOR -> palette.operator
        TokenRole.PUNCTUATION -> palette.punctuation
        TokenRole.COMMENT -> palette.comment
    }

    private val PRIMITIVE_TYPES = setOf(
        "number", "string", "boolean", "any", "void", "null", "undefined",
        "symbol", "bigint", "never", "unknown", "object", "true", "false"
    )

    private val DECLARATION_KEYWORDS = setOf(
        "function", "class", "interface", "type", "enum", "extends", "implements",
        "const", "let", "var", "readonly", "static", "async", "await", "new",
        "import", "export", "default", "as", "from", "get", "set",
        "public", "private", "protected", "namespace", "declare", "return",
        "throw", "typeof", "instanceof", "keyof", "in", "of",
        "abstract", "override", "satisfies", "infer", "is", "asserts",
        "module", "unique", "out", "using", "accessor", "yield",
        "debugger", "delete", "void"
    )

    private fun emitHtmlTokens(text: String, sink: TokenSink) {
        val len = text.length
        var i = 0
        var inTag = false
        var expectTagName = false
        while (i < len) {
            val c = text[i]
            if (!inTag && c == '<') {
                if (text.startsWith("<!--", i)) {
                    val end = text.indexOf("-->", i + 4).let { if (it < 0) len else it + 3 }
                    val s = sink.length
                    sink.append(text.subSequence(i, end))
                    sink.addStyle(s, sink.length, TokenRole.COMMENT)
                    i = end
                    continue
                }
                val s = sink.length
                if (i + 1 < len && text[i + 1] == '/') {
                    sink.append("</")
                    i += 2
                } else {
                    sink.append('<')
                    i++
                }
                sink.addStyle(s, sink.length, TokenRole.OPERATOR)
                inTag = true
                expectTagName = true
                continue
            }
            if (inTag) {
                if (c == '/' && i + 1 < len && text[i + 1] == '>') {
                    val s = sink.length
                    sink.append("/>")
                    sink.addStyle(s, sink.length, TokenRole.OPERATOR)
                    inTag = false
                    expectTagName = false
                    i += 2
                    continue
                }
                if (c == '>') {
                    val s = sink.length
                    sink.append('>')
                    sink.addStyle(s, sink.length, TokenRole.OPERATOR)
                    inTag = false
                    expectTagName = false
                    i++
                    continue
                }
                if (c == '"' || c == '\'') {
                    val s = sink.length
                    i = appendQuotedLiteral(text, i, sink)
                    sink.addStyle(s, sink.length, TokenRole.STRING)
                    continue
                }
                if (c == '=') {
                    val s = sink.length
                    sink.append('=')
                    sink.addStyle(s, sink.length, TokenRole.OPERATOR)
                    i++
                    continue
                }
                if (!c.isWhitespace()) {
                    val start = i
                    while (i < len && !text[i].isWhitespace() && text[i] != '>' && text[i] != '/' && text[i] != '=') {
                        i++
                    }
                    val s = sink.length
                    sink.append(text.subSequence(start, i))
                    sink.addStyle(s, sink.length, if (expectTagName) TokenRole.KEYWORD else TokenRole.PARAM)
                    expectTagName = false
                    continue
                }
            }
            sink.append(c)
            i++
        }
    }

    private fun emitCssTokens(text: String, sink: TokenSink) {
        val len = text.length
        var i = 0
        var inValue = false
        while (i < len) {
            val c = text[i]
            if (c == '/' && i + 1 < len && text[i + 1] == '*') {
                val end = text.indexOf("*/", i + 2).let { if (it < 0) len else it + 2 }
                val s = sink.length
                sink.append(text.subSequence(i, end))
                sink.addStyle(s, sink.length, TokenRole.COMMENT)
                i = end
                continue
            }
            if (c == '/' && i + 1 < len && text[i + 1] == '/') {
                val end = text.indexOf('\n', i).let { if (it < 0) len else it }
                val s = sink.length
                sink.append(text.subSequence(i, end))
                sink.addStyle(s, sink.length, TokenRole.COMMENT)
                i = end
                continue
            }
            if (c == '"' || c == '\'') {
                val s = sink.length
                i = appendQuotedLiteral(text, i, sink)
                sink.addStyle(s, sink.length, TokenRole.STRING)
                continue
            }
            if (c == '{' || c == '}' || c == ';') {
                inValue = false
                val s = sink.length
                sink.append(c)
                sink.addStyle(s, sink.length, TokenRole.PUNCTUATION)
                i++
                continue
            }
            if (c == ':') {
                inValue = true
                val s = sink.length
                sink.append(c)
                sink.addStyle(s, sink.length, TokenRole.PUNCTUATION)
                i++
                continue
            }
            if (c == '@') {
                val start = i
                i++
                while (i < len && (text[i].isLetterOrDigit() || text[i] == '-')) i++
                val s = sink.length
                sink.append(text.subSequence(start, i))
                sink.addStyle(s, sink.length, TokenRole.KEYWORD)
                continue
            }
            if (c == '#') {
                val start = i
                i++
                while (i < len && (text[i].isLetterOrDigit() || text[i] == '-' || text[i] == '_')) i++
                val s = sink.length
                sink.append(text.subSequence(start, i))
                sink.addStyle(s, sink.length, if (inValue) TokenRole.NUMBER else TokenRole.TYPE)
                continue
            }
            if (c.isDigit()) {
                val start = i
                while (i < len && (text[i].isLetterOrDigit() || text[i] == '.' || text[i] == '%')) i++
                val s = sink.length
                sink.append(text.subSequence(start, i))
                sink.addStyle(s, sink.length, TokenRole.NUMBER)
                continue
            }
            if (c.isLetter() || c == '-' || c == '_') {
                val start = i
                while (i < len && (text[i].isLetterOrDigit() || text[i] == '-' || text[i] == '_')) i++
                val word = text.substring(start, i)
                val s = sink.length
                sink.append(word)
                val role = when {
                    inValue && i < len && text[i] == '(' -> TokenRole.FUNCTION
                    inValue -> TokenRole.STRING
                    else -> TokenRole.TYPE
                }
                sink.addStyle(s, sink.length, role)
                continue
            }
            sink.append(c)
            i++
        }
    }

    private fun emitJsonTokens(text: String, sink: TokenSink) {
        val len = text.length
        var i = 0
        while (i < len) {
            val c = text[i]
            if (c == '/' && i + 1 < len && text[i + 1] == '/') {
                val end = text.indexOf('\n', i).let { if (it < 0) len else it }
                val s = sink.length
                sink.append(text.subSequence(i, end))
                sink.addStyle(s, sink.length, TokenRole.COMMENT)
                i = end
                continue
            }
            if (c == '/' && i + 1 < len && text[i + 1] == '*') {
                val end = text.indexOf("*/", i + 2).let { if (it < 0) len else it + 2 }
                val s = sink.length
                sink.append(text.subSequence(i, end))
                sink.addStyle(s, sink.length, TokenRole.COMMENT)
                i = end
                continue
            }
            if (c == '"') {
                val s = sink.length
                i = appendQuotedLiteral(text, i, sink)
                var k = i
                while (k < len && text[k].isWhitespace()) k++
                val isKey = k < len && text[k] == ':'
                sink.addStyle(s, sink.length, if (isKey) TokenRole.FUNCTION else TokenRole.STRING)
                continue
            }
            if (c == '{' || c == '}' || c == '[' || c == ']' || c == ':' || c == ',') {
                val s = sink.length
                sink.append(c)
                sink.addStyle(s, sink.length, TokenRole.PUNCTUATION)
                i++
                continue
            }
            if (c == '-' || c.isDigit()) {
                val start = i
                i++
                while (i < len && (text[i].isDigit() || text[i] == '.' || text[i] == 'e' || text[i] == 'E' || text[i] == '+' || text[i] == '-')) i++
                val s = sink.length
                sink.append(text.subSequence(start, i))
                sink.addStyle(s, sink.length, TokenRole.NUMBER)
                continue
            }
            if (c.isLetter()) {
                val start = i
                while (i < len && text[i].isLetter()) i++
                val word = text.substring(start, i)
                val s = sink.length
                sink.append(word)
                if (word == "true" || word == "false" || word == "null") {
                    sink.addStyle(s, sink.length, TokenRole.KEYWORD)
                }
                continue
            }
            sink.append(c)
            i++
        }
    }
}
