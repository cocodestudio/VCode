package com.cocode.vcode.ide.core.language.html

import com.cocode.vcode.ide.core.formatting.EndOfLine
import com.cocode.vcode.ide.core.formatting.EolNormalizer
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.FormatterResult
import com.cocode.vcode.ide.core.formatting.PragmaUtils
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.formatting.doc.DocPrinter
import com.cocode.vcode.ide.core.language.base.BaseFormatter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.OperationCancelledException
import java.nio.charset.StandardCharsets

/**
 * Lossless Doc-IR formatter for HTML documents with recursive formatting
 * for embedded <script> and <style> blocks.
 */
open class HtmlFormatter @JvmOverloads constructor(indent: String? = null) : BaseFormatter() {

    init {
        if (!indent.isNullOrEmpty()) {
            setIndentUnit(indent)
        }
    }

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
        if (options.requirePragma && !PragmaUtils.hasPragma(code)) {
            return FormatterResult.unchanged(code, cursorOffset, SkipReason.NO_PRAGMA)
        }

        return try {
            val targetEol: EndOfLine = EolNormalizer.resolveEol(options.endOfLine, code)
            val lfSource = EolNormalizer.normalizeToLf(code)
            val parsed = HtmlFormatParser.parse(lfSource, token)
            if (parsed.hasErrors) {
                return FormatterResult.unchanged(code, cursorOffset, SkipReason.SYNTAX_ERROR)
            }

            if (options.rangeStart > 0 || options.rangeEnd < code.length) {
                return formatSubRange(code, lfSource, parsed, options, cursorOffset, token, targetEol)
            }

            val doc = HtmlDocBuilder.build(parsed, lfSource, options, token)
            var formatted = DocPrinter.print(doc, options, token, targetEol).text
            if (options.insertPragma) {
                formatted = PragmaUtils.insertPragma(formatted, options.parser ?: "html")
            }
            FormatterResult.formatted(formatted, cursorOffset.coerceIn(0, formatted.length), code)
        } catch (_: OperationCancelledException) {
            FormatterResult.unchanged(code, cursorOffset, SkipReason.CANCELLED)
        }
    }

    private fun formatSubRange(
        originalCode: String,
        lfSource: String,
        parsed: HtmlFormatParser.HtmlDocument,
        options: FormatterOptions,
        cursorOffset: Int,
        token: CancellationToken?,
        targetEol: EndOfLine
    ): FormatterResult {
        val safeStart = options.rangeStart.coerceIn(0, lfSource.length)
        val safeEnd = options.rangeEnd.coerceIn(safeStart, lfSource.length)
        val matching = parsed.children.filter {
            !(it is HtmlFormatParser.TextNode && it.raw.isBlank()) &&
                it.end > safeStart &&
                it.start < safeEnd
        }
        if (matching.isEmpty()) {
            return FormatterResult.unchanged(originalCode, cursorOffset)
        }
        val spanStart = matching.first().start
        val spanEnd = matching.last().end
        val subDoc = HtmlFormatParser.HtmlDocument(matching, hasErrors = false)
        val doc = HtmlDocBuilder.build(subDoc, lfSource, options, token)
        val formattedSlice = DocPrinter.print(doc, options, token, targetEol).text.trimEnd('\n', '\r')
        val replaced = lfSource.substring(0, spanStart) + formattedSlice + lfSource.substring(spanEnd)
        val finalOut = EolNormalizer.applyEol(replaced, targetEol)
        return FormatterResult.formatted(finalOut, cursorOffset.coerceIn(0, finalOut.length), originalCode)
    }
}
