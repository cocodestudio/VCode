package com.cocode.vcode.ide.core.diagnostic.analyzers

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector
import com.cocode.vcode.ide.core.diagnostic.LanguageDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.language.md.MarkdownLinter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.service.TextSnapshot

/**
 * Unified Markdown diagnostic analyzer combining Tree-sitter fast syntax errors
 * with [MarkdownLinter] rules and `MissingFileData` enrichment for broken links.
 */
class MarkdownDiagnosticAnalyzer : LanguageDiagnosticAnalyzer {

    override val languageIds: Set<String> = setOf("markdown")

    override fun analyzeFast(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> =
        DiagnosticAnalyzerHelpers.extractTreeSitterFastDiagnostics(snapshot, token, useBracketFallback = false)

    override fun analyzeSlow(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> {
        if (token != null && token.isCancelled) return emptyList()
        val text = snapshot.text
        if (text.isBlank()) return emptyList()

        val file = DiagnosticAnalyzerHelpers.snapshotToFile(snapshot)
        val rawProblems = MarkdownLinter.analyze(file, text)
        if (rawProblems.isNullOrEmpty()) return emptyList()

        val out = ArrayList<Diagnostic>(rawProblems.size)
        for (p in rawProblems) {
            if (token != null && token.isCancelled) break
            if (p.line <= 0) continue

            val base = DiagnosticCollector.toDiagnostic(p)
            var data = base.data
            if (p.code == ProblemCode.MD_BROKEN_LINK.name && data == null) {
                val targetPath = extractQuotedPath(p.message)
                if (!targetPath.isNullOrEmpty()) {
                    data = DiagnosticAnalyzerHelpers.buildMissingFileData(snapshot.hostUri, targetPath)
                }
            }
            out.add(
                Diagnostic(
                    base.range,
                    base.severity,
                    base.code,
                    "markdown",
                    base.message,
                    base.tags,
                    data,
                    base.customQuickFixes
                )
            )
        }
        return out
    }

    private fun extractQuotedPath(msg: String?): String? {
        if (msg == null) return null
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) return msg.substring(q1 + 1, q2)
        }
        return null
    }
}
