package com.cocode.vcode.ide.core.diagnostic.analyzers

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector
import com.cocode.vcode.ide.core.diagnostic.LanguageDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.language.json.JsonLinter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.service.TextSnapshot

/**
 * Unified JSON/JSONC diagnostic analyzer combining Tree-sitter fast syntax errors
 * with [JsonLinter] schema, trailing-comma, comment, and duplicate-key checks.
 */
class JsonDiagnosticAnalyzer : LanguageDiagnosticAnalyzer {

    override val languageIds: Set<String> = setOf("json", "jsonc")

    override fun analyzeFast(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> {
        val effectiveSnapshot = if (snapshot.uri.endsWith(".jsonc") && snapshot.languageId != "jsonc") {
            TextSnapshot(snapshot.uri, snapshot.version, "jsonc", snapshot.text)
        } else {
            snapshot
        }
        return DiagnosticAnalyzerHelpers.extractTreeSitterFastDiagnostics(
            effectiveSnapshot,
            token,
            useBracketFallback = false
        )
    }

    override fun analyzeSlow(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> {
        if (token != null && token.isCancelled) return emptyList()
        val text = snapshot.text
        if (text.isBlank()) return emptyList()

        val file = DiagnosticAnalyzerHelpers.snapshotToFile(snapshot)
        val rawProblems = JsonLinter.analyze(file, text)
        if (rawProblems.isNullOrEmpty()) return emptyList()

        val out = ArrayList<Diagnostic>(rawProblems.size)
        for (p in rawProblems) {
            if (token != null && token.isCancelled) break
            if (p.line <= 0) continue

            val base = DiagnosticCollector.toDiagnostic(p)
            var data = base.data
            if (p.code == ProblemCode.JSON_DUPLICATE_KEY.name && data == null) {
                val keyName = extractQuotedKey(p.message)
                if (!keyName.isNullOrEmpty()) {
                    data = mapOf("key" to keyName)
                }
            }
            out.add(
                Diagnostic(
                    base.range,
                    base.severity,
                    base.code,
                    "json",
                    base.message,
                    base.tags,
                    data,
                    base.customQuickFixes
                )
            )
        }
        return out
    }

    private fun extractQuotedKey(msg: String?): String? {
        if (msg == null) return null
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) return msg.substring(q1 + 1, q2)
        }
        return null
    }
}
