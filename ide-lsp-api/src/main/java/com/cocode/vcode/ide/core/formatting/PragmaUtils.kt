package com.cocode.vcode.ide.core.formatting

/**
 * Leading `@format` pragma detection and insertion utilities.
 */
object PragmaUtils {

    private val PRAGMA_REGEX = Regex("""@format\b""")

    /**
     * Checks whether the leading comment / shebang / frontmatter header contains `@format`.
     */
    @JvmStatic
    fun hasPragma(text: String): Boolean {
        if (text.isEmpty()) return false
        var i = 0
        val len = text.length
        while (i < len && text[i].isWhitespace()) i++
        if (i >= len) return false

        // Skip optional shebang
        if (text.startsWith("#!", i)) {
            val nl = text.indexOf('\n', i)
            if (nl == -1) return false
            i = nl + 1
            while (i < len && text[i].isWhitespace()) i++
        }

        // Check leading block comment (/* ... */)
        if (text.startsWith("/*", i)) {
            val end = text.indexOf("*/", i + 2)
            val slice = if (end >= 0) text.substring(i, end + 2) else text.substring(i)
            return PRAGMA_REGEX.containsMatchIn(slice)
        }

        // Check leading HTML/Markdown comment (<!-- ... -->)
        if (text.startsWith("<!--", i)) {
            val end = text.indexOf("-->", i + 4)
            val slice = if (end >= 0) text.substring(i, end + 3) else text.substring(i)
            return PRAGMA_REGEX.containsMatchIn(slice)
        }

        // Check leading line comments (// ...)
        if (text.startsWith("//", i)) {
            val end = scanLeadingLineCommentsEnd(text, i)
            return PRAGMA_REGEX.containsMatchIn(text.substring(i, end))
        }

        return false
    }

    /**
     * Inserts a language-appropriate `@format` pragma at the top of [text] if not already present.
     */
    @JvmStatic
    fun insertPragma(text: String, languageId: String?): String {
        if (hasPragma(text)) return text
        val lang = languageId?.trim()?.lowercase()
        val pragma = when (lang) {
            "html", "htm", "svg", "xml", "markdown", "md" -> "<!-- @format -->\n\n"
            "css", "scss", "less" -> "/* @format */\n\n"
            "json", "jsonc" -> return text // JSON does not support comments reliably
            else -> "/** @format */\n\n"
        }
        return if (text.startsWith("#!")) {
            val nl = text.indexOf('\n')
            if (nl >= 0) {
                text.substring(0, nl + 1) + pragma + text.substring(nl + 1).trimStart('\n')
            } else {
                text + "\n" + pragma
            }
        } else {
            pragma + text.trimStart('\n')
        }
    }

    private fun scanLeadingLineCommentsEnd(text: String, start: Int): Int {
        var i = start
        val len = text.length
        while (i < len) {
            while (i < len && (text[i] == ' ' || text[i] == '\t')) i++
            if (!text.startsWith("//", i)) break
            val nl = text.indexOf('\n', i)
            if (nl == -1) return len
            i = nl + 1
        }
        return i
    }
}
