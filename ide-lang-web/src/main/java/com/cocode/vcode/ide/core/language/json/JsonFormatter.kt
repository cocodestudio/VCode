package com.cocode.vcode.ide.core.language.json

import com.cocode.vcode.ide.core.formatting.EndOfLine
import com.cocode.vcode.ide.core.formatting.EolNormalizer
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.FormatterResult
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.formatting.doc.DocPrinter
import com.cocode.vcode.ide.core.language.base.BaseFormatter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.OperationCancelledException
import java.nio.charset.StandardCharsets

/**
 * Lossless Doc-IR formatter for JSON and JSONC documents.
 */
class JsonFormatter : BaseFormatter() {

    override fun format(code: String?): String {
        if (code.isNullOrEmpty()) return ""
        val opts = if (indentUnit == "\t") {
            FormatterOptions(useTabs = true)
        } else {
            FormatterOptions(tabWidth = FormatterOptions.clampTabWidth(indentUnit.length))
        }
        return format(code, opts, 0, null).formattedText
    }

    override fun format(
        code: String,
        options: FormatterOptions,
        cursorOffset: Int,
        token: CancellationToken?
    ): FormatterResult {
        if (code.isEmpty()) return FormatterResult.unchanged(code, cursorOffset)
        if (token != null && token.isCancelled) {
            return FormatterResult.unchanged(code, cursorOffset, SkipReason.CANCELLED)
        }
        if (code.toByteArray(StandardCharsets.UTF_8).size > MAX_FORMAT_FILE_BYTES) {
            return FormatterResult.unchanged(code, cursorOffset, SkipReason.TOO_LARGE)
        }

        return try {
            val targetEol: EndOfLine = EolNormalizer.resolveEol(options.endOfLine, code)
            val lfSource = EolNormalizer.normalizeToLf(code)
            val allowComments = JsonFormatParser.isJsoncFile(options.parser, options.filepath)
            val parsed = JsonFormatParser.parse(lfSource, allowComments, token)
            if (parsed.hasErrors || (parsed.root == null && parsed.leadingComments.isEmpty())) {
                return FormatterResult.unchanged(code, cursorOffset, SkipReason.SYNTAX_ERROR)
            }

            val doc = JsonDocBuilder.build(parsed, lfSource, options)
            val printed = DocPrinter.print(doc, options, token, targetEol)
            val formatted = printed.text

            // Range formatting support: splice only lines intersecting [rangeStart, rangeEnd]
            val finalOutput = if (options.rangeStart > 0 || options.rangeEnd < code.length) {
                spliceRange(code, formatted, options.rangeStart, options.rangeEnd)
            } else {
                formatted
            }

            val clampedCursor = cursorOffset.coerceIn(0, finalOutput.length)
            FormatterResult.formatted(finalOutput, clampedCursor, code)
        } catch (_: OperationCancelledException) {
            FormatterResult.unchanged(code, cursorOffset, SkipReason.CANCELLED)
        }
    }

    private fun spliceRange(original: String, formatted: String, rangeStart: Int, rangeEnd: Int): String {
        val safeStart = rangeStart.coerceIn(0, original.length)
        val safeEnd = rangeEnd.coerceIn(safeStart, original.length)
        if (safeStart == 0 && safeEnd >= original.length) return formatted
        val origLines = original.split('\n')
        val fmtLines = formatted.split('\n')
        if (origLines.size != fmtLines.size) {
            // Structural line count changed; return full formatted output when range covers multi-line block
            return formatted
        }
        val startLine = original.substring(0, safeStart).count { it == '\n' }
        val endLine = original.substring(0, safeEnd).count { it == '\n' }
        val out = origLines.toMutableList()
        for (lineIdx in startLine..endLine.coerceAtMost(out.lastIndex)) {
            out[lineIdx] = fmtLines[lineIdx]
        }
        return out.joinToString("\n")
    }
}
