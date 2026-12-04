package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.language.api.LanguageHub
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.CodeAction
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * SPI for per-language quick-fix and refactoring code action providers.
 */
interface LanguageQuickFixProvider {
    val languageIds: Set<String>

    fun provideQuickFixes(
        snapshot: TextSnapshot,
        range: LspRange?,
        diagnostics: List<Diagnostic>,
        stringProvider: IdeStringProvider,
        token: CancellationToken?
    ): List<CodeAction>

    fun supports(languageId: String?): Boolean {
        if (languageId.isNullOrBlank()) return false
        val normalized = languageId.lowercase(Locale.ROOT)
        return languageIds.any { it.equals(normalized, ignoreCase = true) }
    }
}

/**
 * Single authoritative quick-fix orchestrator with canonical `(title, editFingerprint)`
 * deduplication so duplicate quick fixes never reach UI menus.
 */
object QuickFixEngine {

    private val providers = CopyOnWriteArrayList<LanguageQuickFixProvider>()

    @JvmStatic
    fun registerProvider(provider: LanguageQuickFixProvider?) {
        if (provider != null && !providers.contains(provider)) {
            providers.add(provider)
        }
    }

    @JvmStatic
    fun unregisterProvider(provider: LanguageQuickFixProvider?) {
        if (provider != null) {
            providers.remove(provider)
        }
    }

    @JvmStatic
    fun getProvidersForLanguage(languageId: String?): List<LanguageQuickFixProvider> {
        LanguageHub.getInstance().initializeDefaults()
        if (languageId.isNullOrBlank()) return Collections.emptyList()
        return providers.filter { it.supports(languageId) }
    }

    @JvmStatic
    @JvmOverloads
    fun provideQuickFixes(
        snapshot: TextSnapshot,
        range: LspRange?,
        diagnostics: List<Diagnostic>,
        stringProvider: IdeStringProvider = IdeStringProvider.fallback(),
        token: CancellationToken? = null
    ): List<CodeAction> {
        if (token != null && token.isCancelled) return Collections.emptyList()
        val activeProviders = getProvidersForLanguage(snapshot.languageId)
        if (activeProviders.isEmpty()) return Collections.emptyList()

        val collected = ArrayList<CodeAction>()
        for (provider in activeProviders) {
            if (token != null && token.isCancelled) break
            try {
                collected.addAll(provider.provideQuickFixes(snapshot, range, diagnostics, stringProvider, token))
            } catch (_: Throwable) {
            }
        }
        return deduplicateActions(collected)
    }

    /**
     * Deduplicates [CodeAction]s by `(normalizedTitle, editFingerprint)`, preferring
     * `isPreferred` actions when identical edits collide.
     */
    @JvmStatic
    fun deduplicateActions(actions: List<CodeAction>?): List<CodeAction> {
        if (actions.isNullOrEmpty()) return Collections.emptyList()
        val seen = LinkedHashMap<String, CodeAction>(actions.size)
        for (action in actions) {
            val key = "${action.title.trim().lowercase(Locale.ROOT)}|${editFingerprint(action.edit)}"
            val existing = seen[key]
            if (existing == null || (!existing.isPreferred && action.isPreferred)) {
                seen[key] = action
            }
        }
        return ArrayList(seen.values)
    }

    private fun editFingerprint(edit: WorkspaceEdit?): String {
        if (edit == null) return "no-edit"
        val sb = StringBuilder()
        if (!edit.changes.isNullOrEmpty()) {
            val sortedUris = edit.changes.keys.sorted()
            for (u in sortedUris) {
                sb.append("C:").append(u).append('[')
                val edits = edit.changes[u].orEmpty().sortedWith(
                    compareBy<com.cocode.vcode.ide.core.lsp.model.TextEdit> { it.range?.start?.line ?: -1 }
                        .thenBy { it.range?.start?.character ?: -1 }
                        .thenBy { it.range?.end?.line ?: -1 }
                        .thenBy { it.range?.end?.character ?: -1 }
                        .thenBy { it.newText ?: "" }
                )
                for (te in edits) {
                    val r = te.range
                    sb.append(r?.start?.line ?: -1).append(':')
                        .append(r?.start?.character ?: -1).append('-')
                        .append(r?.end?.line ?: -1).append(':')
                        .append(r?.end?.character ?: -1).append('=')
                        .append(te.newText ?: "").append(';')
                }
                sb.append(']')
            }
        }
        if (!edit.resourceOperations.isNullOrEmpty()) {
            for (op in edit.resourceOperations) {
                sb.append("R:").append(op.toString()).append(';')
            }
        }
        return sb.toString()
    }
}
