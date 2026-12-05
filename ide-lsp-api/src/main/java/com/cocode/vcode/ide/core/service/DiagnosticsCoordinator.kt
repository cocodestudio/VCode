package com.cocode.vcode.ide.core.service

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine
import com.cocode.vcode.ide.core.diagnostic.DiagnosticLane
import com.cocode.vcode.ide.core.diagnostic.DiagnosticRuleRegistry
import com.cocode.vcode.ide.core.language.api.LanguageHub
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem
import com.cocode.vcode.ide.core.vfs.VirtualFile
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates fast syntactic and slow semantic diagnostic passes with lane isolation,
 * token-guarded commits, and active diagnostic caching per canonical URI.
 */
class DiagnosticsCoordinator(
    private val scheduler: Scheduler,
    private val languageHub: LanguageHub,
    private val documentSync: DocumentSyncCoordinator
) {

    interface InvalidationListener {
        fun onProblemsUpdated(uri: String, problems: @JvmSuppressWildcards List<Problem>)
    }

    private val activeDiagnostics = ConcurrentHashMap<String, List<Diagnostic>>()
    private val dependentRefreshTokens = ConcurrentHashMap<String, CancellationToken>()
    @Volatile
    private var invalidationListener: InvalidationListener? = null

    fun setInvalidationListener(listener: InvalidationListener?) {
        this.invalidationListener = listener
    }

    fun shutdown() {
        activeDiagnostics.clear()
        dependentRefreshTokens.values.forEach { it.cancel() }
        dependentRefreshTokens.clear()
        DiagnosticEngine.clearAllLaneCaches()
    }

    fun onDocumentClosed(uri: String) {
        DiagnosticEngine.clearLaneCache(uri)
        val key = DocumentStore.canonicalize(uri)
        if (key != null) {
            activeDiagnostics.remove(key)
            dependentRefreshTokens.remove(key)?.cancel()
        }
    }

    fun setActiveDiagnostics(uri: String, diagnostics: List<Diagnostic>?) {
        val key = DocumentStore.canonicalize(uri) ?: return
        if (diagnostics.isNullOrEmpty()) {
            activeDiagnostics.remove(key)
        } else {
            activeDiagnostics[key] = Collections.unmodifiableList(ArrayList(diagnostics))
        }
    }

    fun getActiveDiagnostics(uri: String): List<Diagnostic> {
        val key = DocumentStore.canonicalize(uri) ?: return Collections.emptyList()
        return activeDiagnostics[key] ?: Collections.emptyList()
    }

    /**
     * Schedules a debounced slow-lane diagnostic refresh for any affected URI that is
     * currently open in [DocumentStore], cancelling any in-flight dependent refresh for that URI.
     */
    fun invalidateDependentOpenDocuments(affectedUris: Set<String>?) {
        if (affectedUris.isNullOrEmpty()) return
        val store = DocumentStore.getInstance()
        for (rawUri in affectedUris) {
            val canonical = DocumentStore.canonicalize(rawUri) ?: continue
            if (!store.isDocumentOpen(canonical)) continue

            val token = CancellationToken()
            dependentRefreshTokens.put(canonical, token)?.cancel()
            requestSlowProblems(canonical, token, object : Callback<List<Problem>> {
                override fun onResult(result: List<Problem>?) {
                    dependentRefreshTokens.remove(canonical, token)
                    if (!token.isCancelled && result != null) {
                        invalidationListener?.onProblemsUpdated(canonical, result)
                    }
                }

                override fun onError(errorMessage: String?) {
                    dependentRefreshTokens.remove(canonical, token)
                }
            })
        }
    }

    fun requestDiagnostics(
        uri: String,
        token: CancellationToken?,
        cb: Callback<List<Diagnostic>>
    ) {
        scheduler.runOnDiagnostic {
            try {
                if (token != null && token.isCancelled) return@runOnDiagnostic
                val snapshot = documentSync.resolveSnapshot(uri)
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList())
                    return@runOnDiagnostic
                }

                val vFile = resolveVirtualFile(uri)
                val fallbackFile = resolveFallbackFile(uri, vFile)
                val fastProblems = collectFastProblems(uri, snapshot, vFile, fallbackFile, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic

                val slowProblems = collectSlowProblems(uri, snapshot, vFile, fallbackFile, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic

                DiagnosticEngine.updateFastLane(uri, fastProblems, token)
                val mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic

                val mergedDiags = DiagnosticCollector.toDiagnostics(mergedProblems)
                setActiveDiagnostics(uri, mergedDiags)
                deliverResult(cb, mergedDiags)
            } catch (t: Throwable) {
                deliverError(cb, t.message)
            }
        }
    }

    fun requestFastDiagnostics(
        uri: String,
        token: CancellationToken?,
        cb: Callback<List<Diagnostic>>
    ) {
        requestFastProblems(uri, token, object : Callback<List<Problem>> {
            override fun onResult(result: List<Problem>?) {
                cb.onResult(DiagnosticCollector.toDiagnostics(result))
            }

            override fun onError(errorMessage: String?) {
                cb.onError(errorMessage)
            }
        })
    }

    fun requestSlowDiagnostics(
        uri: String,
        token: CancellationToken?,
        cb: Callback<List<Diagnostic>>
    ) {
        requestSlowProblems(uri, token, object : Callback<List<Problem>> {
            override fun onResult(result: List<Problem>?) {
                cb.onResult(DiagnosticCollector.toDiagnostics(result))
            }

            override fun onError(errorMessage: String?) {
                cb.onError(errorMessage)
            }
        })
    }

    fun requestFastProblems(
        uri: String,
        token: CancellationToken?,
        cb: Callback<List<Problem>>
    ) {
        scheduler.runOnDiagnostic {
            try {
                if (token != null && token.isCancelled) return@runOnDiagnostic
                val snapshot = documentSync.resolveSnapshot(uri)
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList())
                    return@runOnDiagnostic
                }

                val vFile = resolveVirtualFile(uri)
                val fallbackFile = resolveFallbackFile(uri, vFile)
                val fastProblems = collectFastProblems(uri, snapshot, vFile, fallbackFile, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic

                val mergedProblems = DiagnosticEngine.updateFastLane(uri, fastProblems, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems))
                deliverResult(cb, mergedProblems)
            } catch (t: Throwable) {
                deliverError(cb, t.message)
            }
        }
    }

    fun requestSlowProblems(
        uri: String,
        token: CancellationToken?,
        cb: Callback<List<Problem>>
    ) {
        scheduler.runOnDiagnostic {
            try {
                if (token != null && token.isCancelled) return@runOnDiagnostic
                val snapshot = documentSync.resolveSnapshot(uri)
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList())
                    return@runOnDiagnostic
                }

                val vFile = resolveVirtualFile(uri)
                val fallbackFile = resolveFallbackFile(uri, vFile)
                val slowProblems = collectSlowProblems(uri, snapshot, vFile, fallbackFile, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic

                val mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems))
                deliverResult(cb, mergedProblems)
            } catch (t: Throwable) {
                deliverError(cb, t.message)
            }
        }
    }

    fun requestProblems(
        uri: String,
        token: CancellationToken?,
        cb: Callback<List<Problem>>
    ) {
        scheduler.runOnDiagnostic {
            try {
                if (token != null && token.isCancelled) return@runOnDiagnostic
                val snapshot = documentSync.resolveSnapshot(uri)
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList())
                    return@runOnDiagnostic
                }

                val vFile = resolveVirtualFile(uri)
                val fallbackFile = resolveFallbackFile(uri, vFile)
                val fastProblems = collectFastProblems(uri, snapshot, vFile, fallbackFile, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic

                val slowProblems = collectSlowProblems(uri, snapshot, vFile, fallbackFile, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic

                DiagnosticEngine.updateFastLane(uri, fastProblems, token)
                val mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token)
                if (token != null && token.isCancelled) return@runOnDiagnostic
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems))
                deliverResult(cb, mergedProblems)
            } catch (t: Throwable) {
                deliverError(cb, t.message)
            }
        }
    }

    fun enrichDiagnosticsWithActiveData(
        uri: String,
        diagnostics: List<Diagnostic>?
    ): List<Diagnostic> {
        if (diagnostics.isNullOrEmpty()) return Collections.emptyList()
        val active = activeDiagnostics[DocumentStore.canonicalize(uri)]
        if (active.isNullOrEmpty()) return diagnostics

        val result = ArrayList<Diagnostic>(diagnostics.size)
        for (d in diagnostics) {
            if (d.data != null) {
                result.add(d)
                continue
            }
            var matched: Diagnostic? = null
            for (act in active) {
                if (act.data == null) continue
                val codeMatch = (d.code != null && d.code == act.code) || (d.code == null && act.code == null)
                if (codeMatch) {
                    if (d.range != null && act.range != null) {
                        if (d.range.start != null && act.range.start != null &&
                            d.range.start.line == act.range.start.line
                        ) {
                            matched = act
                            break
                        }
                    } else {
                        matched = act
                        break
                    }
                }
            }
            if (matched != null) {
                result.add(Diagnostic(d.range, d.severity, d.code, d.source, d.message, d.tags, matched.data))
            } else {
                result.add(d)
            }
        }
        return result
    }

    private fun resolveVirtualFile(uri: String): VirtualFile =
        DefaultVirtualFileSystem.getInstance().findFile(uri) ?: VirtualFile.fromPath(uri)

    private fun resolveFallbackFile(uri: String, vFile: VirtualFile): File {
        val javaFile = vFile.toJavaFile()
        if (javaFile != null) return javaFile
        val normalized = DiagnosticCollector.normalizeUriKey(uri)
        return File(normalized ?: uri)
    }

    private fun parseForDiagnostics(
        uri: String,
        vFile: VirtualFile,
        snapshot: TextSnapshot,
        token: CancellationToken?
    ): IndexedParseState? {
        var existingTree: Any? = null
        documentSync.acquireCstLease(uri, snapshot, token).use { lease ->
            if (token != null && token.isCancelled) return null
            if (lease != null && !lease.isClosed) {
                existingTree = lease.syntaxTreeAttachment
            }
        }
        return DiagnosticRuleRegistry.getInstance().parseDocument(
            vFile, snapshot.text, snapshot.languageId, existingTree
        )
    }

    private fun collectFastProblems(
        uri: String,
        snapshot: TextSnapshot,
        vFile: VirtualFile,
        fallbackFile: File,
        token: CancellationToken?
    ): List<Problem> {
        val unifiedAnalyzers = DiagnosticEngine.getAnalyzersForLanguage(snapshot.languageId)
        if (unifiedAnalyzers.isNotEmpty()) {
            val diags = ArrayList<Diagnostic>()
            for (analyzer in unifiedAnalyzers) {
                if (token != null && token.isCancelled) return Collections.emptyList()
                diags.addAll(analyzer.analyzeFast(snapshot, token))
            }
            return DiagnosticEngine.deduplicateAndSort(
                fallbackFile,
                DiagnosticCollector.toProblems(diags, fallbackFile)
            )
        }

        val parse = parseForDiagnostics(uri, vFile, snapshot, token)
        if (parse == null || (token != null && token.isCancelled)) {
            return Collections.emptyList()
        }

        val collector = DiagnosticCollector()
        DiagnosticRuleRegistry.getInstance().runRules(
            snapshot.languageId, DiagnosticLane.FAST, vFile, parse, collector, token
        )
        if (token != null && token.isCancelled) return Collections.emptyList()

        val fastProblems = ArrayList(DiagnosticCollector.toProblems(collector.getDiagnostics(), fallbackFile))
        val resolvedType = resolveFileTypeForDiagnostics(snapshot.languageId, vFile)
        val syntacticFallback = DiagnosticEngine.runSyntacticLint(fallbackFile, snapshot.text, resolvedType)
        if (syntacticFallback.isNotEmpty()) {
            val coveredLines = HashSet<Int>(fastProblems.size)
            for (existing in fastProblems) {
                coveredLines.add(existing.line)
            }
            for (p in syntacticFallback) {
                if (!coveredLines.contains(p.line)) {
                    fastProblems.add(p)
                }
            }
        }
        return DiagnosticEngine.deduplicateAndSort(fallbackFile, fastProblems)
    }

    private fun collectSlowProblems(
        uri: String,
        snapshot: TextSnapshot,
        vFile: VirtualFile,
        fallbackFile: File,
        token: CancellationToken?
    ): List<Problem> {
        val unifiedAnalyzers = DiagnosticEngine.getAnalyzersForLanguage(snapshot.languageId)
        if (unifiedAnalyzers.isNotEmpty()) {
            val diags = ArrayList<Diagnostic>()
            for (analyzer in unifiedAnalyzers) {
                if (token != null && token.isCancelled) return Collections.emptyList()
                diags.addAll(analyzer.analyzeSlow(snapshot, token))
            }
            return DiagnosticEngine.deduplicateAndSort(
                fallbackFile,
                DiagnosticCollector.toProblems(diags, fallbackFile)
            )
        }

        // Fallback when no unified LanguageDiagnosticAnalyzer is registered: prefer the language
        // server diagnostic provider as primary, and only supplement with DiagnosticRuleRegistry
        // rules if no server provider exists — eliminating dual slow-lane execution.
        val diagProvider = languageHub.getDiagnosticProvider(snapshot.languageId)
        if (diagProvider != null) {
            val serverDiags = diagProvider.provideDiagnostics(snapshot, token)
            if (token != null && token.isCancelled) return Collections.emptyList()
            val serverProblems = DiagnosticCollector.toProblems(serverDiags, fallbackFile)
            return DiagnosticEngine.deduplicateAndSort(fallbackFile, serverProblems)
        }

        val parse = parseForDiagnostics(uri, vFile, snapshot, token)
        if (parse == null || (token != null && token.isCancelled)) {
            return Collections.emptyList()
        }
        val collector = DiagnosticCollector()
        DiagnosticRuleRegistry.getInstance().runRules(
            snapshot.languageId, DiagnosticLane.SLOW, vFile, parse, collector, token
        )
        if (token != null && token.isCancelled) return Collections.emptyList()
        return DiagnosticEngine.deduplicateAndSort(
            fallbackFile,
            DiagnosticCollector.toProblems(collector.getDiagnostics(), fallbackFile)
        )
    }

    private fun resolveFileTypeForDiagnostics(languageId: String?, vFile: VirtualFile): FileType {
        val byName = FileType.fromFileName(vFile.name)
        if (byName != FileType.TEXT) return byName
        if (languageId == null) return FileType.TEXT
        val descriptor = languageHub.getDescriptor(languageId)
        return descriptor?.fileType ?: FileType.TEXT
    }

    private fun <T> deliverResult(callback: Callback<T>, result: T?) {
        scheduler.runOnMain { callback.onResult(result) }
    }

    private fun <T> deliverError(callback: Callback<T>, message: String?) {
        scheduler.runOnMain { callback.onError(message) }
    }
}
