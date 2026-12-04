package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.util.Collections
import java.util.Locale

/**
 * Unified per-language analyzer interface for fast syntactic and slow semantic diagnostic passes.
 */
interface LanguageDiagnosticAnalyzer {
    val languageIds: Set<String>

    fun analyzeFast(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> =
        Collections.emptyList()

    fun analyzeSlow(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> =
        Collections.emptyList()

    fun supports(languageId: String?): Boolean {
        if (languageId.isNullOrBlank()) return false
        val normalized = languageId.lowercase(Locale.ROOT)
        return languageIds.any { it.equals(normalized, ignoreCase = true) }
    }
}
