package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.language.api.LanguageHub
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState
import com.cocode.vcode.ide.core.vfs.VirtualFile
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Extensible registry and runner for modular diagnostic rules.
 * Supports multi-lane execution with cooperative cancellation token checks between rule passes.
 */
class DiagnosticRuleRegistry {

    private val rules = CopyOnWriteArrayList<DiagnosticRule>()

    fun registerRule(rule: DiagnosticRule) {
        if (!rules.contains(rule)) {
            rules.add(rule)
        }
    }

    fun unregisterRule(ruleId: String) {
        rules.removeIf { it.id == ruleId }
    }

    fun getAllRules(): List<DiagnosticRule> = Collections.unmodifiableList(rules)

    fun getRulesForLanguage(languageId: String): List<DiagnosticRule> {
        val lang = languageId.lowercase(Locale.ROOT)
        return rules.filter { r ->
            r.supportedLanguages.any { it.equals(lang, ignoreCase = true) }
        }
    }

    fun getRulesForLane(languageId: String, lane: DiagnosticLane?): List<DiagnosticRule> {
        if (lane == null) return getRulesForLanguage(languageId)
        val lang = languageId.lowercase(Locale.ROOT)
        return rules.filter { r ->
            r.lane == lane && r.supportedLanguages.any { it.equals(lang, ignoreCase = true) }
        }
    }

    fun runRules(
        languageId: String,
        lane: DiagnosticLane?,
        file: VirtualFile,
        parse: IndexedParseState,
        out: DiagnosticCollector,
        token: CancellationToken?
    ) {
        val activeRules = getRulesForLane(languageId, lane)
        for (rule in activeRules) {
            if (token != null && token.isCancelled) return
            rule.check(file, parse, out, token)
            if (token != null && token.isCancelled) return
        }
    }

    @JvmOverloads
    fun parseDocument(
        file: VirtualFile,
        text: String,
        languageId: String,
        existingTree: Any? = null
    ): IndexedParseState =
        LanguageHub.getInstance().parseForDiagnostics(file, text, languageId, existingTree)

    companion object {
        @Volatile
        private var sInstance: DiagnosticRuleRegistry? = null

        @JvmStatic
        fun getInstance(): DiagnosticRuleRegistry {
            val existing = sInstance
            if (existing != null) {
                LanguageHub.getInstance().initializeDefaults()
                return existing
            }
            return synchronized(DiagnosticRuleRegistry::class.java) {
                var inst = sInstance
                if (inst == null) {
                    inst = DiagnosticRuleRegistry()
                    sInstance = inst
                }
                LanguageHub.getInstance().initializeDefaults()
                inst
            }
        }
    }
}
