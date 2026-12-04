package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.language.api.LanguageHub
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.core.vfs.VfsLifecycleHooks
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Central orchestrator and SPI registry for code diagnostics and linting across all supported languages.
 */
class DiagnosticEngine {

    fun interface SyntacticLinterPort {
        fun lint(file: File?, text: String, type: FileType?): List<Problem>
    }

    companion object {
        private const val MAX_PROBLEMS = 60

        private val providers = CopyOnWriteArrayList<DiagnosticProvider>()
        private val analyzers = CopyOnWriteArrayList<LanguageDiagnosticAnalyzer>()

        @Volatile
        private var syntacticLinter: SyntacticLinterPort =
            SyntacticLinterPort { _, _, _ -> Collections.emptyList() }

        private val laneCollector = DiagnosticCollector()

        @JvmField
        val fastLaneCache: ConcurrentHashMap<String, List<Problem>> = laneCollector.getFastLaneCache()

        @JvmField
        val slowLaneCache: ConcurrentHashMap<String, List<Problem>> = laneCollector.getSlowLaneCache()

        init {
            VfsLifecycleHooks.register(object : VfsLifecycleHooks.Listener {
                override fun onClearDiagnosticCache(uriOrKey: String) {
                    clearLaneCache(uriOrKey)
                }
            })
        }

    @JvmStatic
    fun getLaneCollector(): DiagnosticCollector = laneCollector

    @JvmStatic
    @JvmOverloads
    fun updateFastLane(
        uri: String?,
        fastProblems: List<Problem>?,
        token: CancellationToken? = null
    ): List<Problem> = laneCollector.updateFastLane(uri, fastProblems, token)

    @JvmStatic
    @JvmOverloads
    fun updateSlowLane(
        uri: String?,
        slowProblems: List<Problem>?,
        token: CancellationToken? = null
    ): List<Problem> = laneCollector.updateSlowLane(uri, slowProblems, token)

    @JvmStatic
    @JvmOverloads
    fun updateFastLaneDiagnostics(
        uri: String?,
        fallbackFile: File?,
        fastDiagnostics: List<Diagnostic>?,
        token: CancellationToken? = null
    ): List<Problem> = laneCollector.updateFastLaneDiagnostics(uri, fallbackFile, fastDiagnostics, token)

    @JvmStatic
    @JvmOverloads
    fun updateSlowLaneDiagnostics(
        uri: String?,
        fallbackFile: File?,
        slowDiagnostics: List<Diagnostic>?,
        token: CancellationToken? = null
    ): List<Problem> = laneCollector.updateSlowLaneDiagnostics(uri, fallbackFile, slowDiagnostics, token)

    @JvmStatic
    fun getMergedProblems(uri: String?): List<Problem> = laneCollector.getMergedProblems(uri)

    @JvmStatic
    fun clearLaneCache(uri: String?) = laneCollector.clearUri(uri)

    @JvmStatic
    fun clearAllLaneCaches() = laneCollector.clearLanes()

    @JvmStatic
    fun shiftCachedProblemsOnEdit(
        uri: String?,
        startLine1Based: Int,
        startCol1Based: Int,
        lineDelta: Int,
        colDelta: Int
    ) {
        laneCollector.shiftCachedProblems(uri, startLine1Based, startCol1Based, lineDelta, colDelta)
    }

    @JvmStatic
    fun setSyntacticLinter(linter: SyntacticLinterPort?) {
        syntacticLinter = linter ?: SyntacticLinterPort { _, _, _ -> Collections.emptyList() }
    }

    @JvmStatic
    fun registerAnalyzer(analyzer: LanguageDiagnosticAnalyzer?) {
        if (analyzer != null && !analyzers.contains(analyzer)) {
            analyzers.add(analyzer)
        }
    }

    @JvmStatic
    fun unregisterAnalyzer(analyzer: LanguageDiagnosticAnalyzer?) {
        if (analyzer != null) {
            analyzers.remove(analyzer)
        }
    }

    @JvmStatic
    fun getAnalyzersForLanguage(languageId: String?): List<LanguageDiagnosticAnalyzer> {
        LanguageHub.getInstance().initializeDefaults()
        if (languageId.isNullOrBlank()) return Collections.emptyList()
        return analyzers.filter { it.supports(languageId) }
    }

    @JvmStatic
    fun registerProvider(provider: DiagnosticProvider?) {
        if (provider != null && !providers.contains(provider)) {
            providers.add(provider)
        }
    }

    @JvmStatic
    fun unregisterProvider(provider: DiagnosticProvider?) {
        if (provider != null) {
            providers.remove(provider)
        }
    }

    @JvmStatic
    fun getProviders(): List<DiagnosticProvider> {
        LanguageHub.getInstance().initializeDefaults()
        return Collections.unmodifiableList(providers)
    }

    @JvmStatic
    fun runSyntacticLint(file: File?, text: String?, type: FileType?): List<Problem> {
        LanguageHub.getInstance().initializeDefaults()
        if (text.isNullOrEmpty()) return ArrayList()
        return try {
            ArrayList(syntacticLinter.lint(file, text, type))
        } catch (_: Throwable) {
            ArrayList()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun runSemanticLint(
        file: File?,
        text: String?,
        type: FileType?,
        index: WorkspaceIndex?,
        token: CancellationToken? = null
    ): List<Problem> {
        if (text.isNullOrEmpty()) return ArrayList()
        if (token != null && token.isCancelled) return ArrayList()
        val problems = ArrayList<Problem>()
        val path = file?.absolutePath

        LanguageHub.getInstance().initializeDefaults()
        for (provider in providers) {
            if (token != null && token.isCancelled) break
            try {
                if (provider.canLint(type, path)) {
                    val results = provider.lint(file, text, type, index, token)
                    if (results != null) {
                        problems.addAll(results)
                    }
                }
            } catch (e: Throwable) {
                if (token != null && token.isCancelled) break
                problems.add(
                    Problem(
                        file, 1, 1, 1,
                        "Internal Linter Error (${provider.id}): ${e.message}",
                        Problem.Severity.ERROR
                    )
                )
            }
        }
        return problems
    }

    @JvmStatic
    @JvmOverloads
    fun analyze(
        file: File?,
        text: String?,
        type: FileType?,
        index: WorkspaceIndex? = null,
        token: CancellationToken? = null
    ): List<Problem> {
        if (text.isNullOrEmpty()) return ArrayList()
        if (token != null && token.isCancelled) return ArrayList()

        val problems = ArrayList<Problem>()
        problems.addAll(runSyntacticLint(file, text, type))
        if (token != null && token.isCancelled) return problems
        problems.addAll(runSemanticLint(file, text, type, index, token))

        return deduplicateAndSort(file, problems)
    }

    @JvmStatic
    fun analyze(file: File?, text: String?, type: FileType?, token: CancellationToken?): List<Problem> =
        analyze(file, text, type, null, token)

    @JvmStatic
    fun deduplicateAndSort(file: File?, problems: List<Problem>?): List<Problem> {
        var result = deduplicate(problems)

        result.sortWith(
            compareBy<Problem> { it.severity.ordinal }
                .thenBy { it.line }
                .thenBy { it.column }
        )

        if (result.size > MAX_PROBLEMS) {
            val total = result.size
            result = ArrayList(result.subList(0, MAX_PROBLEMS))
            result.add(
                Problem(
                    file,
                    0,
                    0,
                    1,
                    "${total - MAX_PROBLEMS} more issues not shown — fix current errors first",
                    Problem.Severity.INFO
                )
            )
        }
        return result
    }

    private fun deduplicate(problems: List<Problem>?): ArrayList<Problem> {
        if (problems.isNullOrEmpty()) return ArrayList()
        val byKey = LinkedHashMap<String, Problem>(problems.size)
        for (p in problems) {
            if (p == null) continue
            val key = canonicalDedupKey(p)
            val existing = byKey[key]
            if (existing == null || shouldReplace(p, existing)) {
                byKey[key] = p
            }
        }
        return ArrayList(byKey.values)
    }

    private fun canonicalDedupKey(p: Problem): String {
        val canonicalUri = DiagnosticCollector.normalizeUriKey(p.file?.absolutePath) ?: ""
        val normCode = p.code?.trim()?.uppercase(Locale.ROOT) ?: ""
        val normMsg = p.message?.trim()?.lowercase(Locale.ROOT) ?: ""
        return "$canonicalUri:${p.line}:${p.column}:$normCode:$normMsg"
    }

    private fun shouldReplace(candidate: Problem, existing: Problem): Boolean {
        if (candidate.severity.ordinal < existing.severity.ordinal) return true
        if (candidate.severity.ordinal > existing.severity.ordinal) return false
        return hasRicherMetadata(candidate, existing)
    }

    private fun hasRicherMetadata(candidate: Problem, existing: Problem): Boolean {
        if (existing.data == null && candidate.data != null) return true
        if (existing.customQuickFixes.isNullOrEmpty() && !candidate.customQuickFixes.isNullOrEmpty()) return true
        if (existing.code.isNullOrEmpty() && !candidate.code.isNullOrEmpty()) return true
        if (existing.source.isNullOrEmpty() && !candidate.source.isNullOrEmpty()) return true
        if (!existing.isUnnecessary && candidate.isUnnecessary) return true
        return !existing.isDeprecated && candidate.isDeprecated
    }
    }
}
