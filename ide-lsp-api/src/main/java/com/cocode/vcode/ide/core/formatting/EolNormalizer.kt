package com.cocode.vcode.ide.core.formatting

/**
 * Line-ending detection, input normalization, and output conversion utilities.
 */
object EolNormalizer {

    @JvmStatic
    fun detectDominantEol(text: String): EndOfLine {
        var lf = 0
        var crlf = 0
        var cr = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val c = text[i]
            if (c == '\r') {
                if (i + 1 < len && text[i + 1] == '\n') {
                    crlf++
                    i += 2
                    continue
                } else {
                    cr++
                }
            } else if (c == '\n') {
                lf++
            }
            i++
        }
        return when {
            crlf > lf && crlf >= cr -> EndOfLine.CRLF
            cr > lf && cr > crlf -> EndOfLine.CR
            else -> EndOfLine.LF
        }
    }

    @JvmStatic
    fun resolveEol(option: EndOfLine, sourceText: String): EndOfLine {
        return if (option == EndOfLine.AUTO) detectDominantEol(sourceText) else option
    }

    @JvmStatic
    fun eolString(eol: EndOfLine): String = when (eol) {
        EndOfLine.CRLF -> "\r\n"
        EndOfLine.CR -> "\r"
        EndOfLine.LF, EndOfLine.AUTO -> "\n"
    }

    @JvmStatic
    fun normalizeToLf(text: String): String {
        if (text.indexOf('\r') == -1) return text
        val sb = StringBuilder(text.length)
        var i = 0
        val len = text.length
        while (i < len) {
            val c = text[i]
            if (c == '\r') {
                sb.append('\n')
                if (i + 1 < len && text[i + 1] == '\n') {
                    i++
                }
            } else {
                sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    @JvmStatic
    fun applyEol(lfText: String, target: EndOfLine): String {
        if (target == EndOfLine.LF || target == EndOfLine.AUTO) return lfText
        val eol = eolString(target)
        val sb = StringBuilder(lfText.length + 16)
        for (i in lfText.indices) {
            val c = lfText[i]
            if (c == '\n') {
                sb.append(eol)
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }
}
