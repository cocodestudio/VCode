package com.cocode.vcode.ide.core.diagnostic.analyzers

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector
import com.cocode.vcode.ide.core.diagnostic.LanguageDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.language.css.CssLinter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticTag
import com.cocode.vcode.ide.core.service.TextSnapshot

/**
 * Unified CSS/SCSS diagnostic analyzer combining Tree-sitter fast syntax errors
 * with [CssLinter] rules, `UNNECESSARY`/`DEPRECATED` tags, and fuzzy property suggestions.
 */
class CssDiagnosticAnalyzer : LanguageDiagnosticAnalyzer {

    override val languageIds: Set<String> = setOf("css", "scss")

    override fun analyzeFast(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> =
        DiagnosticAnalyzerHelpers.extractTreeSitterFastDiagnostics(snapshot, token, useBracketFallback = false)

    override fun analyzeSlow(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> {
        if (token != null && token.isCancelled) return emptyList()
        val text = snapshot.text
        if (text.isBlank()) return emptyList()

        val file = DiagnosticAnalyzerHelpers.snapshotToFile(snapshot)
        val rawProblems = CssLinter.analyze(file, text)
        if (rawProblems.isNullOrEmpty()) return emptyList()

        val out = ArrayList<Diagnostic>(rawProblems.size)
        for (p in rawProblems) {
            if (token != null && token.isCancelled) break
            if (p.line <= 0) continue

            val base = DiagnosticCollector.toDiagnostic(p)
            var tags = base.tags
            var data = base.data

            when (p.code) {
                ProblemCode.CSS_VAR_UNUSED.name -> {
                    tags = listOf(DiagnosticTag.UNNECESSARY)
                }
                ProblemCode.CSS_DEPRECATED_PROPERTY.name -> {
                    tags = listOf(DiagnosticTag.DEPRECATED)
                }
                ProblemCode.CSS_UNKNOWN_PROPERTY.name -> {
                    if (data == null) {
                        val propName = extractQuotedProp(p.message)
                        if (!propName.isNullOrEmpty()) {
                            val suggestion = DiagnosticAnalyzerHelpers.findClosestCssProperty(propName.lowercase())
                            val map = HashMap<String, Any>()
                            map["property"] = propName
                            if (suggestion != null) {
                                map["suggestedProperty"] = suggestion
                            }
                            data = map
                        }
                    }
                }
            }

            out.add(
                Diagnostic(
                    base.range,
                    base.severity,
                    base.code,
                    "css",
                    base.message,
                    tags,
                    data,
                    base.customQuickFixes
                )
            )
        }
        return out
    }

    private fun extractQuotedProp(msg: String?): String? {
        if (msg == null) return null
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) return msg.substring(q1 + 1, q2)
        }
        return null
    }
}
