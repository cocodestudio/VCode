package com.cocode.vcode.ide.core.lsp.servers

import com.cocode.vcode.ide.core.formatting.FormatterConfigResolver
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.FormatterOptionsOverlay
import com.cocode.vcode.ide.core.language.base.BaseFormatter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.service.TextSnapshot

/**
 * Shared LSP 3.17 formatting and range-formatting helper for in-process language servers.
 * Resolves [FormatterOptions] via [FormatterConfigResolver], honors [CancellationToken],
 * and preserves trailing-newline parity with the original document.
 */
object LspFormattingSupport {

    @JvmStatic
    fun formatDocument(
        doc: TextSnapshot?,
        formatter: BaseFormatter,
        params: DocumentFormattingParams?,
        projectIndex: WorkspaceIndex?,
        languageId: String,
        token: CancellationToken?
    ): List<TextEdit> {
        if (doc == null || params == null) return emptyList()
        if (token != null && token.isCancelled) return emptyList()
        val text = doc.text
        if (text.isEmpty()) return emptyList()

        val options = resolveOptions(doc, params.options, projectIndex, languageId, null)
        val result = formatter.format(text, options, 0, token)
        if (result.skippedReason != null) return emptyList()

        var formatted = result.formattedText
        if (!text.endsWith("\n") && formatted.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length - 1)
        }
        if (formatted == text) return emptyList()
        return listOf(TextEdit(doc.toRange(0, text.length), formatted))
    }

    @JvmStatic
    fun formatRange(
        doc: TextSnapshot?,
        formatter: BaseFormatter,
        params: DocumentRangeFormattingParams?,
        projectIndex: WorkspaceIndex?,
        languageId: String,
        token: CancellationToken?
    ): List<TextEdit> {
        if (doc == null || params == null || params.range == null) return emptyList()
        if (token != null && token.isCancelled) return emptyList()
        val text = doc.text
        if (text.isEmpty()) return emptyList()

        val options = resolveOptions(doc, params.options, projectIndex, languageId, params.range)
        val result = formatter.format(text, options, 0, token)
        if (result.skippedReason != null || !result.changed) return emptyList()

        var formatted = result.formattedText
        if (!text.endsWith("\n") && formatted.endsWith("\n")) {
            formatted = formatted.substring(0, formatted.length - 1)
        }
        if (formatted == text) return emptyList()
        return listOf(TextEdit(doc.toRange(0, text.length), formatted))
    }

    @JvmStatic
    fun resolveOptions(
        doc: TextSnapshot,
        lspOptions: FormattingOptions?,
        projectIndex: WorkspaceIndex?,
        languageId: String,
        range: LspRange?
    ): FormatterOptions {
        val projectRoot = projectIndex?.projectRoot
        val rangeStart = if (range?.start != null) doc.toOffset(range.start) else null
        val rangeEnd = if (range?.end != null) doc.toOffset(range.end) else null
        val callOverrides = FormatterOptionsOverlay(
            tabWidth = lspOptions?.tabSize?.let { FormatterOptions.clampTabWidth(it) },
            useTabs = lspOptions?.let { !it.insertSpaces },
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
            parser = languageId,
            filepath = doc.uri
        )
        return FormatterConfigResolver.INSTANCE.resolve(
            filePath = doc.uri,
            projectRoot = projectRoot,
            languageId = languageId,
            callOverrides = callOverrides
        )
    }
}
