package com.cocode.vcode.ide.core.formatting

/**
 * Immutable configuration and result contracts for VCode's Doc-IR formatting engine.
 */
enum class QuoteProps {
    AS_NEEDED,
    CONSISTENT,
    PRESERVE;

    companion object {
        @JvmStatic
        fun fromConfigValue(raw: String?): QuoteProps? = when (raw?.trim()?.lowercase()) {
            "as-needed", "as_needed", "asneeded" -> AS_NEEDED
            "consistent" -> CONSISTENT
            "preserve" -> PRESERVE
            else -> null
        }
    }
}

enum class TrailingComma {
    ALL,
    ES5,
    NONE;

    companion object {
        @JvmStatic
        fun fromConfigValue(raw: String?): TrailingComma? = when (raw?.trim()?.lowercase()) {
            "all" -> ALL
            "es5" -> ES5
            "none" -> NONE
            else -> null
        }
    }
}

enum class ArrowParens {
    ALWAYS,
    AVOID;

    companion object {
        @JvmStatic
        fun fromConfigValue(raw: String?): ArrowParens? = when (raw?.trim()?.lowercase()) {
            "always" -> ALWAYS
            "avoid" -> AVOID
            else -> null
        }
    }
}

enum class ProseWrap {
    ALWAYS,
    NEVER,
    PRESERVE;

    companion object {
        @JvmStatic
        fun fromConfigValue(raw: String?): ProseWrap? = when (raw?.trim()?.lowercase()) {
            "always" -> ALWAYS
            "never" -> NEVER
            "preserve" -> PRESERVE
            else -> null
        }
    }
}

enum class HtmlWhitespaceSensitivity {
    CSS,
    STRICT,
    IGNORE;

    companion object {
        @JvmStatic
        fun fromConfigValue(raw: String?): HtmlWhitespaceSensitivity? = when (raw?.trim()?.lowercase()) {
            "css" -> CSS
            "strict" -> STRICT
            "ignore" -> IGNORE
            else -> null
        }
    }
}

enum class EndOfLine {
    LF,
    CRLF,
    CR,
    AUTO;

    companion object {
        @JvmStatic
        fun fromConfigValue(raw: String?): EndOfLine? = when (raw?.trim()?.lowercase()) {
            "lf" -> LF
            "crlf" -> CRLF
            "cr" -> CR
            "auto" -> AUTO
            else -> null
        }
    }
}

enum class EmbeddedLanguageFormatting {
    AUTO,
    OFF;

    companion object {
        @JvmStatic
        fun fromConfigValue(raw: String?): EmbeddedLanguageFormatting? = when (raw?.trim()?.lowercase()) {
            "auto" -> AUTO
            "off" -> OFF
            else -> null
        }
    }
}

enum class SkipReason {
    SYNTAX_ERROR,
    NO_PRAGMA,
    TOO_LARGE,
    CANCELLED,
    UNSUPPORTED
}

data class FormatterResult @JvmOverloads constructor(
    val formattedText: String,
    val cursorOffset: Int,
    val changed: Boolean,
    val skippedReason: SkipReason? = null
) {
    companion object {
        @JvmStatic
        @JvmOverloads
        fun unchanged(
            originalText: String,
            cursorOffset: Int = 0,
            skippedReason: SkipReason? = null
        ): FormatterResult {
            val safeCursor = cursorOffset.coerceIn(0, originalText.length)
            return FormatterResult(
                formattedText = originalText,
                cursorOffset = safeCursor,
                changed = false,
                skippedReason = skippedReason
            )
        }

        @JvmStatic
        fun formatted(
            formattedText: String,
            cursorOffset: Int,
            originalText: String
        ): FormatterResult {
            val safeCursor = cursorOffset.coerceIn(0, formattedText.length)
            return FormatterResult(
                formattedText = formattedText,
                cursorOffset = safeCursor,
                changed = formattedText != originalText,
                skippedReason = null
            )
        }
    }
}

data class FormatterOptions @JvmOverloads constructor(
    val printWidth: Int = 80,
    val tabWidth: Int = 2,
    val useTabs: Boolean = false,
    val semi: Boolean = true,
    val singleQuote: Boolean = false,
    val quoteProps: QuoteProps = QuoteProps.AS_NEEDED,
    val jsxSingleQuote: Boolean = false,
    val trailingComma: TrailingComma = TrailingComma.ALL,
    val bracketSpacing: Boolean = true,
    val bracketSameLine: Boolean = false,
    val arrowParens: ArrowParens = ArrowParens.ALWAYS,
    val rangeStart: Int = 0,
    val rangeEnd: Int = Int.MAX_VALUE,
    val parser: String? = null,
    val filepath: String? = null,
    val requirePragma: Boolean = false,
    val insertPragma: Boolean = false,
    val proseWrap: ProseWrap = ProseWrap.PRESERVE,
    val htmlWhitespaceSensitivity: HtmlWhitespaceSensitivity = HtmlWhitespaceSensitivity.CSS,
    val vueIndentScriptAndStyle: Boolean = false,
    val endOfLine: EndOfLine = EndOfLine.LF,
    val embeddedLanguageFormatting: EmbeddedLanguageFormatting = EmbeddedLanguageFormatting.AUTO,
    val singleAttributePerLine: Boolean = false
) {
    init {
        require(printWidth in 40..200) { "printWidth must be in 40..200, got $printWidth" }
        require(tabWidth in 1..16) { "tabWidth must be in 1..16, got $tabWidth" }
        require(rangeStart >= 0) { "rangeStart must be >= 0, got $rangeStart" }
    }

    fun indentString(level: Int = 1): String {
        if (level <= 0) return ""
        val unit = if (useTabs) "\t" else " ".repeat(tabWidth)
        return unit.repeat(level)
    }

    companion object {
        @JvmField
        val DEFAULT = FormatterOptions()

        @JvmStatic
        fun clampPrintWidth(value: Int): Int = value.coerceIn(40, 200)

        @JvmStatic
        fun clampTabWidth(value: Int): Int = value.coerceIn(1, 16)
    }
}

/**
 * Partial field-by-field overlay used for layered configuration resolution.
 */
data class FormatterOptionsOverlay(
    val printWidth: Int? = null,
    val tabWidth: Int? = null,
    val useTabs: Boolean? = null,
    val semi: Boolean? = null,
    val singleQuote: Boolean? = null,
    val quoteProps: QuoteProps? = null,
    val jsxSingleQuote: Boolean? = null,
    val trailingComma: TrailingComma? = null,
    val bracketSpacing: Boolean? = null,
    val bracketSameLine: Boolean? = null,
    val arrowParens: ArrowParens? = null,
    val rangeStart: Int? = null,
    val rangeEnd: Int? = null,
    val parser: String? = null,
    val filepath: String? = null,
    val requirePragma: Boolean? = null,
    val insertPragma: Boolean? = null,
    val proseWrap: ProseWrap? = null,
    val htmlWhitespaceSensitivity: HtmlWhitespaceSensitivity? = null,
    val vueIndentScriptAndStyle: Boolean? = null,
    val endOfLine: EndOfLine? = null,
    val embeddedLanguageFormatting: EmbeddedLanguageFormatting? = null,
    val singleAttributePerLine: Boolean? = null,
    val perLanguage: Map<String, FormatterOptionsOverlay> = emptyMap()
) {
    fun mergeOnto(base: FormatterOptions): FormatterOptions {
        return FormatterOptions(
            printWidth = FormatterOptions.clampPrintWidth(printWidth ?: base.printWidth),
            tabWidth = FormatterOptions.clampTabWidth(tabWidth ?: base.tabWidth),
            useTabs = useTabs ?: base.useTabs,
            semi = semi ?: base.semi,
            singleQuote = singleQuote ?: base.singleQuote,
            quoteProps = quoteProps ?: base.quoteProps,
            jsxSingleQuote = jsxSingleQuote ?: base.jsxSingleQuote,
            trailingComma = trailingComma ?: base.trailingComma,
            bracketSpacing = bracketSpacing ?: base.bracketSpacing,
            bracketSameLine = bracketSameLine ?: base.bracketSameLine,
            arrowParens = arrowParens ?: base.arrowParens,
            rangeStart = (rangeStart ?: base.rangeStart).coerceAtLeast(0),
            rangeEnd = rangeEnd ?: base.rangeEnd,
            parser = parser ?: base.parser,
            filepath = filepath ?: base.filepath,
            requirePragma = requirePragma ?: base.requirePragma,
            insertPragma = insertPragma ?: base.insertPragma,
            proseWrap = proseWrap ?: base.proseWrap,
            htmlWhitespaceSensitivity = htmlWhitespaceSensitivity ?: base.htmlWhitespaceSensitivity,
            vueIndentScriptAndStyle = vueIndentScriptAndStyle ?: base.vueIndentScriptAndStyle,
            endOfLine = endOfLine ?: base.endOfLine,
            embeddedLanguageFormatting = embeddedLanguageFormatting ?: base.embeddedLanguageFormatting,
            singleAttributePerLine = singleAttributePerLine ?: base.singleAttributePerLine
        )
    }

    fun mergeWith(higher: FormatterOptionsOverlay): FormatterOptionsOverlay {
        val mergedLangs = if (perLanguage.isEmpty() && higher.perLanguage.isEmpty()) {
            emptyMap()
        } else {
            val map = LinkedHashMap(perLanguage)
            for ((lang, overlay) in higher.perLanguage) {
                val existing = map[lang]
                map[lang] = existing?.mergeWith(overlay) ?: overlay
            }
            map
        }
        return FormatterOptionsOverlay(
            printWidth = higher.printWidth ?: printWidth,
            tabWidth = higher.tabWidth ?: tabWidth,
            useTabs = higher.useTabs ?: useTabs,
            semi = higher.semi ?: semi,
            singleQuote = higher.singleQuote ?: singleQuote,
            quoteProps = higher.quoteProps ?: quoteProps,
            jsxSingleQuote = higher.jsxSingleQuote ?: jsxSingleQuote,
            trailingComma = higher.trailingComma ?: trailingComma,
            bracketSpacing = higher.bracketSpacing ?: bracketSpacing,
            bracketSameLine = higher.bracketSameLine ?: bracketSameLine,
            arrowParens = higher.arrowParens ?: arrowParens,
            rangeStart = higher.rangeStart ?: rangeStart,
            rangeEnd = higher.rangeEnd ?: rangeEnd,
            parser = higher.parser ?: parser,
            filepath = higher.filepath ?: filepath,
            requirePragma = higher.requirePragma ?: requirePragma,
            insertPragma = higher.insertPragma ?: insertPragma,
            proseWrap = higher.proseWrap ?: proseWrap,
            htmlWhitespaceSensitivity = higher.htmlWhitespaceSensitivity ?: htmlWhitespaceSensitivity,
            vueIndentScriptAndStyle = higher.vueIndentScriptAndStyle ?: vueIndentScriptAndStyle,
            endOfLine = higher.endOfLine ?: endOfLine,
            embeddedLanguageFormatting = higher.embeddedLanguageFormatting ?: embeddedLanguageFormatting,
            singleAttributePerLine = higher.singleAttributePerLine ?: singleAttributePerLine,
            perLanguage = mergedLangs
        )
    }

    fun forLanguage(languageId: String?): FormatterOptionsOverlay {
        if (languageId.isNullOrBlank() || perLanguage.isEmpty()) return this
        val normalized = languageId.trim().lowercase()
        val langOverlay = perLanguage[normalized] ?: return this
        return this.copy(perLanguage = emptyMap()).mergeWith(langOverlay)
    }

    companion object {
        @JvmField
        val EMPTY = FormatterOptionsOverlay()
    }
}
