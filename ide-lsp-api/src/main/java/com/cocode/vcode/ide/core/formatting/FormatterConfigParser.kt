package com.cocode.vcode.ide.core.formatting

import org.json.JSONArray
import org.json.JSONObject

/**
 * Zero-dependency dual-format `.formatterrc` parser and serializer.
 *
 * Auto-detects JSONC (when the first non-whitespace, non-comment character is `{`)
 * vs. clean flat YAML (`key: value` with `#` comments and optional indented per-language blocks).
 * Unknown keys and malformed lines are skipped safely without throwing.
 */
object FormatterConfigParser {

    @JvmStatic
    fun parse(raw: String?): FormatterOptionsOverlay {
        if (raw.isNullOrBlank()) return FormatterOptionsOverlay.EMPTY
        val text = if (raw[0] == '\uFEFF') raw.substring(1) else raw
        return if (looksLikeJsonc(text)) {
            parseJsonc(text)
        } else {
            parseFlatYaml(text)
        }
    }

    @JvmStatic
    fun serializeToYaml(options: FormatterOptions): String {
        val sb = StringBuilder(512)
        sb.append("# VCode Formatter Configuration\n")
        sb.append("printWidth: ").append(options.printWidth).append('\n')
        sb.append("tabWidth: ").append(options.tabWidth).append('\n')
        sb.append("useTabs: ").append(options.useTabs).append('\n')
        sb.append("semi: ").append(options.semi).append('\n')
        sb.append("singleQuote: ").append(options.singleQuote).append('\n')
        sb.append("quoteProps: ").append(quotePropsToConfig(options.quoteProps)).append('\n')
        sb.append("jsxSingleQuote: ").append(options.jsxSingleQuote).append('\n')
        sb.append("trailingComma: ").append(options.trailingComma.name.lowercase()).append('\n')
        sb.append("bracketSpacing: ").append(options.bracketSpacing).append('\n')
        sb.append("bracketSameLine: ").append(options.bracketSameLine).append('\n')
        sb.append("arrowParens: ").append(options.arrowParens.name.lowercase()).append('\n')
        sb.append("requirePragma: ").append(options.requirePragma).append('\n')
        sb.append("insertPragma: ").append(options.insertPragma).append('\n')
        sb.append("proseWrap: ").append(options.proseWrap.name.lowercase()).append('\n')
        sb.append("htmlWhitespaceSensitivity: ").append(options.htmlWhitespaceSensitivity.name.lowercase()).append('\n')
        sb.append("vueIndentScriptAndStyle: ").append(options.vueIndentScriptAndStyle).append('\n')
        sb.append("endOfLine: ").append(options.endOfLine.name.lowercase()).append('\n')
        sb.append("embeddedLanguageFormatting: ").append(options.embeddedLanguageFormatting.name.lowercase()).append('\n')
        sb.append("singleAttributePerLine: ").append(options.singleAttributePerLine).append('\n')
        return sb.toString()
    }

    private fun quotePropsToConfig(qp: QuoteProps): String = when (qp) {
        QuoteProps.AS_NEEDED -> "as-needed"
        QuoteProps.CONSISTENT -> "consistent"
        QuoteProps.PRESERVE -> "preserve"
    }

    private fun looksLikeJsonc(text: String): Boolean {
        var i = 0
        val len = text.length
        while (i < len) {
            val c = text[i]
            if (c.isWhitespace()) {
                i++
                continue
            }
            if (c == '/' && i + 1 < len) {
                if (text[i + 1] == '/') {
                    val nl = text.indexOf('\n', i + 2)
                    i = if (nl == -1) len else nl + 1
                    continue
                }
                if (text[i + 1] == '*') {
                    val end = text.indexOf("*/", i + 2)
                    i = if (end == -1) len else end + 2
                    continue
                }
            }
            if (c == '#') {
                val nl = text.indexOf('\n', i + 1)
                i = if (nl == -1) len else nl + 1
                continue
            }
            return c == '{'
        }
        return false
    }

    private fun parseJsonc(raw: String): FormatterOptionsOverlay {
        return try {
            val stripped = stripJsoncCommentsAndTrailingCommas(raw)
            val root = JSONObject(stripped)
            parseJsonObject(root)
        } catch (_: Throwable) {
            FormatterOptionsOverlay.EMPTY
        }
    }

    private fun parseJsonObject(obj: JSONObject): FormatterOptionsOverlay {
        val builder = OverlayBuilder()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.opt(key)
            if (key.equals("overrides", ignoreCase = true) && value is JSONArray) {
                parseOverridesArray(value, builder)
            } else if (value is JSONObject) {
                builder.perLanguage[key.trim().lowercase()] = parseJsonObject(value)
            } else if (value != null && value != JSONObject.NULL) {
                builder.applyKeyValue(key, value.toString())
            }
        }
        return builder.build()
    }

    private fun parseOverridesArray(arr: JSONArray, builder: OverlayBuilder) {
        for (i in 0 until arr.length()) {
            val entry = arr.optJSONObject(i) ?: continue
            val optionsObj = entry.optJSONObject("options") ?: continue
            val overlay = parseJsonObject(optionsObj)
            val filesArr = entry.optJSONArray("files") ?: continue
            for (j in 0 until filesArr.length()) {
                val pattern = filesArr.optString(j, "").trim().lowercase()
                val lang = extractLanguageFromPattern(pattern)
                if (lang != null) {
                    val existing = builder.perLanguage[lang]
                    builder.perLanguage[lang] = existing?.mergeWith(overlay) ?: overlay
                }
            }
        }
    }

    private fun extractLanguageFromPattern(pattern: String): String? {
        val dot = pattern.lastIndexOf('.')
        if (dot < 0 || dot == pattern.length - 1) return null
        return when (val ext = pattern.substring(dot + 1)) {
            "js", "mjs", "cjs", "jsx" -> "javascript"
            "ts", "tsx" -> "typescript"
            "htm", "html" -> "html"
            "css", "scss", "less" -> "css"
            "json", "jsonc" -> "json"
            "md", "markdown" -> "markdown"
            else -> ext
        }
    }

    private fun parseFlatYaml(raw: String): FormatterOptionsOverlay {
        val builder = OverlayBuilder()
        var activeLang: String? = null
        var activeLangBuilder: OverlayBuilder? = null

        val lines = raw.split('\n')
        for (rawLine in lines) {
            val lineNoComment = stripYamlComment(rawLine)
            if (lineNoComment.isBlank()) continue

            val indent = lineNoComment.indexOfFirst { !it.isWhitespace() }
            if (indent < 0) continue
            val trimmed = lineNoComment.substring(indent).trimEnd()
            val colon = trimmed.indexOf(':')
            if (colon <= 0) continue

            val key = unquote(trimmed.substring(0, colon).trim())
            val rawVal = trimmed.substring(colon + 1).trim()

            if (indent == 0) {
                if (activeLang != null && activeLangBuilder != null) {
                    builder.perLanguage[activeLang] = activeLangBuilder.build()
                    activeLang = null
                    activeLangBuilder = null
                }
                if (rawVal.isEmpty()) {
                    // Start of an indented per-language section (e.g. `json:` or `html:`)
                    activeLang = key.lowercase()
                    activeLangBuilder = OverlayBuilder()
                } else {
                    builder.applyKeyValue(key, unquote(rawVal))
                }
            } else if (activeLangBuilder != null && rawVal.isNotEmpty()) {
                activeLangBuilder.applyKeyValue(key, unquote(rawVal))
            }
        }

        if (activeLang != null && activeLangBuilder != null) {
            builder.perLanguage[activeLang] = activeLangBuilder.build()
        }
        return builder.build()
    }

    private fun stripYamlComment(line: String): String {
        var inSingle = false
        var inDouble = false
        for (i in line.indices) {
            val c = line[i]
            if (c == '\\' && inDouble && i + 1 < line.length) continue
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble
            } else if (c == '#' && !inSingle && !inDouble) {
                if (i == 0 || line[i - 1].isWhitespace()) {
                    return line.substring(0, i)
                }
            }
        }
        return line
    }

    private fun unquote(value: String): String {
        if (value.length >= 2) {
            val first = value.first()
            val last = value.last()
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length - 1)
            }
        }
        return value
    }

    private fun stripJsoncCommentsAndTrailingCommas(raw: String): String {
        val noComments = StringBuilder(raw.length)
        var i = 0
        val len = raw.length
        var inString = false
        while (i < len) {
            val c = raw[i]
            if (inString) {
                noComments.append(c)
                if (c == '\\' && i + 1 < len) {
                    noComments.append(raw[++i])
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }
            if (c == '"') {
                inString = true
                noComments.append(c)
                i++
                continue
            }
            if (c == '/' && i + 1 < len) {
                val next = raw[i + 1]
                if (next == '/') {
                    i += 2
                    while (i < len && raw[i] != '\n') i++
                    continue
                }
                if (next == '*') {
                    i += 2
                    while (i + 1 < len && !(raw[i] == '*' && raw[i + 1] == '/')) i++
                    i = if (i + 1 < len) i + 2 else len
                    continue
                }
            }
            noComments.append(c)
            i++
        }

        // Remove trailing commas before } or ]
        val cleaned = StringBuilder(noComments.length)
        val nLen = noComments.length
        inString = false
        var j = 0
        while (j < nLen) {
            val c = noComments[j]
            if (inString) {
                cleaned.append(c)
                if (c == '\\' && j + 1 < nLen) {
                    cleaned.append(noComments[++j])
                } else if (c == '"') {
                    inString = false
                }
                j++
                continue
            }
            if (c == '"') {
                inString = true
                cleaned.append(c)
                j++
                continue
            }
            if (c == ',') {
                var k = j + 1
                while (k < nLen && noComments[k].isWhitespace()) k++
                if (k < nLen && (noComments[k] == '}' || noComments[k] == ']')) {
                    j++
                    continue
                }
            }
            cleaned.append(c)
            j++
        }
        return cleaned.toString()
    }

    private class OverlayBuilder {
        var printWidth: Int? = null
        var tabWidth: Int? = null
        var useTabs: Boolean? = null
        var semi: Boolean? = null
        var singleQuote: Boolean? = null
        var quoteProps: QuoteProps? = null
        var jsxSingleQuote: Boolean? = null
        var trailingComma: TrailingComma? = null
        var bracketSpacing: Boolean? = null
        var bracketSameLine: Boolean? = null
        var arrowParens: ArrowParens? = null
        var rangeStart: Int? = null
        var rangeEnd: Int? = null
        var parser: String? = null
        var filepath: String? = null
        var requirePragma: Boolean? = null
        var insertPragma: Boolean? = null
        var proseWrap: ProseWrap? = null
        var htmlWhitespaceSensitivity: HtmlWhitespaceSensitivity? = null
        var vueIndentScriptAndStyle: Boolean? = null
        var endOfLine: EndOfLine? = null
        var embeddedLanguageFormatting: EmbeddedLanguageFormatting? = null
        var singleAttributePerLine: Boolean? = null
        val perLanguage: MutableMap<String, FormatterOptionsOverlay> = LinkedHashMap()

        fun applyKeyValue(rawKey: String, rawValue: String) {
            val key = rawKey.trim()
            val value = rawValue.trim()
            when (key) {
                "printWidth" -> value.toIntOrNull()?.let { printWidth = FormatterOptions.clampPrintWidth(it) }
                "tabWidth" -> value.toIntOrNull()?.let { tabWidth = FormatterOptions.clampTabWidth(it) }
                "useTabs" -> parseStrictBoolean(value)?.let { useTabs = it }
                "semi" -> parseStrictBoolean(value)?.let { semi = it }
                "singleQuote" -> parseStrictBoolean(value)?.let { singleQuote = it }
                "quoteProps" -> QuoteProps.fromConfigValue(value)?.let { quoteProps = it }
                "jsxSingleQuote" -> parseStrictBoolean(value)?.let { jsxSingleQuote = it }
                "trailingComma" -> TrailingComma.fromConfigValue(value)?.let { trailingComma = it }
                "bracketSpacing" -> parseStrictBoolean(value)?.let { bracketSpacing = it }
                "bracketSameLine" -> parseStrictBoolean(value)?.let { bracketSameLine = it }
                "arrowParens" -> ArrowParens.fromConfigValue(value)?.let { arrowParens = it }
                "rangeStart" -> value.toIntOrNull()?.takeIf { it >= 0 }?.let { rangeStart = it }
                "rangeEnd" -> value.toIntOrNull()?.takeIf { it >= 0 }?.let { rangeEnd = it }
                "parser" -> if (value.isNotEmpty()) parser = value
                "filepath" -> if (value.isNotEmpty()) filepath = value
                "requirePragma" -> parseStrictBoolean(value)?.let { requirePragma = it }
                "insertPragma" -> parseStrictBoolean(value)?.let { insertPragma = it }
                "proseWrap" -> ProseWrap.fromConfigValue(value)?.let { proseWrap = it }
                "htmlWhitespaceSensitivity" ->
                    HtmlWhitespaceSensitivity.fromConfigValue(value)?.let { htmlWhitespaceSensitivity = it }
                "vueIndentScriptAndStyle" -> parseStrictBoolean(value)?.let { vueIndentScriptAndStyle = it }
                "endOfLine" -> EndOfLine.fromConfigValue(value)?.let { endOfLine = it }
                "embeddedLanguageFormatting" ->
                    EmbeddedLanguageFormatting.fromConfigValue(value)?.let { embeddedLanguageFormatting = it }
                "singleAttributePerLine" -> parseStrictBoolean(value)?.let { singleAttributePerLine = it }
            }
        }

        private fun parseStrictBoolean(raw: String): Boolean? = when (raw.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }

        fun build(): FormatterOptionsOverlay = FormatterOptionsOverlay(
            printWidth = printWidth,
            tabWidth = tabWidth,
            useTabs = useTabs,
            semi = semi,
            singleQuote = singleQuote,
            quoteProps = quoteProps,
            jsxSingleQuote = jsxSingleQuote,
            trailingComma = trailingComma,
            bracketSpacing = bracketSpacing,
            bracketSameLine = bracketSameLine,
            arrowParens = arrowParens,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            parser = parser,
            filepath = filepath,
            requirePragma = requirePragma,
            insertPragma = insertPragma,
            proseWrap = proseWrap,
            htmlWhitespaceSensitivity = htmlWhitespaceSensitivity,
            vueIndentScriptAndStyle = vueIndentScriptAndStyle,
            endOfLine = endOfLine,
            embeddedLanguageFormatting = embeddedLanguageFormatting,
            singleAttributePerLine = singleAttributePerLine,
            perLanguage = perLanguage
        )
    }
}
