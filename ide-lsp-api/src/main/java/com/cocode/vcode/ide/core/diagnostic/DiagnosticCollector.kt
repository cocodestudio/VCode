package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.UriNormalizer
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.model.DiagnosticTag
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.core.service.DocumentStore
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe accumulator and two-lane problem cache for diagnostic passes.
 * Keeps fast-lane (syntactic) and slow-lane (semantic) results isolated per canonical URI.
 */
class DiagnosticCollector {

    private val diagnostics = ArrayList<Diagnostic>()
    private val problems = ArrayList<Problem>()

    private val fastLaneCache = ConcurrentHashMap<String, List<Problem>>()
    private val slowLaneCache = ConcurrentHashMap<String, List<Problem>>()
    private val laneLock = Any()

    @Synchronized
    fun report(diagnostic: Diagnostic?) {
        if (diagnostic != null) {
            diagnostics.add(diagnostic)
        }
    }

    @Synchronized
    fun report(problem: Problem?) {
        if (problem != null) {
            problems.add(problem)
            diagnostics.add(toDiagnostic(problem))
        }
    }

    @Synchronized
    fun reportAll(items: List<Diagnostic>?) {
        if (items != null) {
            diagnostics.addAll(items)
        }
    }

    @Synchronized
    fun getDiagnostics(): List<Diagnostic> =
        Collections.unmodifiableList(ArrayList(diagnostics))

    @Synchronized
    fun getProblems(fallbackFile: File?): List<Problem> {
        if (problems.isNotEmpty()) {
            return Collections.unmodifiableList(ArrayList(problems))
        }
        return toProblems(diagnostics, fallbackFile)
    }

    @JvmOverloads
    fun updateFastLane(
        uri: String?,
        fastProblems: List<Problem>?,
        token: CancellationToken? = null
    ): List<Problem> {
        val key = normalizeUriKey(uri) ?: return Collections.emptyList()
        val snapshot = snapshotList(fastProblems)
        synchronized(laneLock) {
            val fallbackFile = extractFallbackFile(snapshot, key)
            if (token != null && token.isCancelled) {
                return mergeLocked(key, fallbackFile)
            }
            fastLaneCache[key] = snapshot
            return mergeLocked(key, fallbackFile)
        }
    }

    @JvmOverloads
    fun updateSlowLane(
        uri: String?,
        slowProblems: List<Problem>?,
        token: CancellationToken? = null
    ): List<Problem> {
        val key = normalizeUriKey(uri) ?: return Collections.emptyList()
        val snapshot = snapshotList(slowProblems)
        synchronized(laneLock) {
            val fallbackFile = extractFallbackFile(snapshot, key)
            if (token != null && token.isCancelled) {
                return mergeLocked(key, fallbackFile)
            }
            slowLaneCache[key] = snapshot
            return mergeLocked(key, fallbackFile)
        }
    }

    @JvmOverloads
    fun updateFastLaneDiagnostics(
        uri: String?,
        fallbackFile: File?,
        fastDiagnostics: List<Diagnostic>?,
        token: CancellationToken? = null
    ): List<Problem> {
        val resolved = fallbackFile ?: fileFromUri(uri)
        return updateFastLane(uri, toProblems(fastDiagnostics, resolved), token)
    }

    @JvmOverloads
    fun updateSlowLaneDiagnostics(
        uri: String?,
        fallbackFile: File?,
        slowDiagnostics: List<Diagnostic>?,
        token: CancellationToken? = null
    ): List<Problem> {
        val resolved = fallbackFile ?: fileFromUri(uri)
        return updateSlowLane(uri, toProblems(slowDiagnostics, resolved), token)
    }

    fun getMergedProblems(uri: String?): List<Problem> {
        val key = normalizeUriKey(uri) ?: return Collections.emptyList()
        synchronized(laneLock) {
            return mergeLocked(key, fileFromUri(key))
        }
    }

    fun getFastLaneCache(): ConcurrentHashMap<String, List<Problem>> = fastLaneCache

    fun getSlowLaneCache(): ConcurrentHashMap<String, List<Problem>> = slowLaneCache

    fun clearUri(uri: String?) {
        val key = normalizeUriKey(uri) ?: return
        synchronized(laneLock) {
            fastLaneCache.remove(key)
            slowLaneCache.remove(key)
            fastLaneCache.keys.removeIf { k -> DocumentStore.isSameOrChildPath(k, key) }
            slowLaneCache.keys.removeIf { k -> DocumentStore.isSameOrChildPath(k, key) }
        }
    }

    fun clearLanes() {
        synchronized(laneLock) {
            fastLaneCache.clear()
            slowLaneCache.clear()
        }
    }

    /**
     * Shifts cached problems in both slow and fast lanes across buffer edits so squiggles
     * stay aligned and deleted/modified spans are evicted before the next debounced pass.
     */
    fun shiftCachedProblems(
        uri: String?,
        startLine1Based: Int,
        startCol1Based: Int,
        lineDelta: Int,
        colDelta: Int
    ) {
        val key = normalizeUriKey(uri) ?: return
        synchronized(laneLock) {
            shiftLaneListLocked(slowLaneCache, key, startLine1Based, startCol1Based, lineDelta, colDelta)
            shiftLaneListLocked(fastLaneCache, key, startLine1Based, startCol1Based, lineDelta, colDelta)
        }
    }

    private fun shiftLaneListLocked(
        cache: ConcurrentHashMap<String, List<Problem>>,
        key: String,
        startLine1Based: Int,
        startCol1Based: Int,
        lineDelta: Int,
        colDelta: Int
    ) {
        val list = cache[key]
        if (list.isNullOrEmpty()) return

        val isDeletion = lineDelta < 0 || (lineDelta == 0 && colDelta < 0)
        val endLine1Based = startLine1Based - lineDelta
        val endCol1Based = startCol1Based - colDelta

        val updated = ArrayList<Problem>(list.size)
        for (problem in list) {
            val pLine = problem.line
            val pCol = problem.column
            val pLen = maxOf(1, problem.length)

            if (isDeletion) {
                if (lineDelta == 0) {
                    if (pLine == startLine1Based) {
                        val delStart = startCol1Based
                        val delEnd = startCol1Based - colDelta
                        val probStart = pCol
                        val probEnd = pCol + pLen
                        if (delStart < probEnd && delEnd > probStart) {
                            continue
                        }
                        if (pCol >= delEnd) {
                            problem.column = maxOf(1, pCol + colDelta)
                            problem.cachedPath = null
                        }
                    }
                } else {
                    if (pLine in (startLine1Based + 1) until endLine1Based) {
                        continue
                    }
                    if (pLine == startLine1Based) {
                        if (pCol + pLen > startCol1Based) {
                            continue
                        }
                    } else if (pLine == endLine1Based) {
                        if (pCol < endCol1Based) {
                            continue
                        }
                        problem.line = startLine1Based
                        problem.column = maxOf(1, pCol + colDelta)
                        problem.cachedPath = null
                    } else if (pLine > endLine1Based) {
                        problem.line = pLine + lineDelta
                        problem.cachedPath = null
                    }
                }
            } else {
                if (pLine > startLine1Based && lineDelta != 0) {
                    problem.line = pLine + lineDelta
                    problem.cachedPath = null
                } else if (pLine == startLine1Based) {
                    val pEnd = pCol + pLen
                    if ((colDelta != 0 || lineDelta != 0) && startCol1Based > pCol && startCol1Based <= pEnd) {
                        continue
                    }
                    if (pCol >= startCol1Based) {
                        problem.line = pLine + lineDelta
                        problem.column = maxOf(1, pCol + colDelta)
                        problem.cachedPath = null
                    }
                }
            }
            updated.add(problem)
        }
        cache[key] = if (updated.isEmpty()) Collections.emptyList() else Collections.unmodifiableList(updated)
    }

    private fun mergeLocked(key: String, fallbackFile: File?): List<Problem> {
        val fast = fastLaneCache[key]
        val slow = slowLaneCache[key]
        if (fast.isNullOrEmpty() && slow.isNullOrEmpty()) {
            return Collections.emptyList()
        }
        val capacity = (fast?.size ?: 0) + (slow?.size ?: 0)
        val combined = ArrayList<Problem>(capacity)
        if (fast != null) combined.addAll(fast)
        if (slow != null) combined.addAll(slow)
        val targetFile = fallbackFile ?: combined.firstOrNull()?.file
        val merged = DiagnosticEngine.deduplicateAndSort(targetFile, combined)
        return Collections.unmodifiableList(merged)
    }

    @Synchronized
    fun size(): Int = diagnostics.size

    @Synchronized
    fun isEmpty(): Boolean = diagnostics.isEmpty() && problems.isEmpty()

    @Synchronized
    fun clear() {
        diagnostics.clear()
        problems.clear()
    }

    companion object {
        @JvmStatic
        fun shiftCachedProblemsOnEdit(
            uri: String?,
            startLine1Based: Int,
            startCol1Based: Int,
            lineDelta: Int,
            colDelta: Int
        ) {
            DiagnosticEngine.getLaneCollector().shiftCachedProblems(
                uri, startLine1Based, startCol1Based, lineDelta, colDelta
            )
        }

        @JvmStatic
        fun toProblems(items: List<Diagnostic>?, fallbackFile: File?): List<Problem> {
            if (items.isNullOrEmpty()) return Collections.emptyList()
            val result = ArrayList<Problem>(items.size)
            for (d in items) {
                if (d != null) {
                    result.add(toProblem(d, fallbackFile))
                }
            }
            return Collections.unmodifiableList(result)
        }

        @JvmStatic
        fun toProblem(d: Diagnostic, fallbackFile: File?): Problem {
            val line = d.range?.start?.let { maxOf(1, it.line + 1) } ?: 1
            val col = d.range?.start?.let { maxOf(1, it.character + 1) } ?: 1
            var len = 1
            if (d.range?.start != null && d.range.end != null) {
                len = maxOf(1, d.range.end.character - d.range.start.character)
            }
            val sev = when (d.severity) {
                DiagnosticSeverity.ERROR -> Problem.Severity.ERROR
                DiagnosticSeverity.INFORMATION, DiagnosticSeverity.HINT -> Problem.Severity.INFO
                else -> Problem.Severity.WARNING
            }
            val codeStr = d.code?.takeIf { it.isNotEmpty() }
            val sourceStr = d.source?.takeIf { it.isNotEmpty() }
            val isUnnecessary = d.tags.contains(DiagnosticTag.UNNECESSARY)
            val isDeprecated = d.tags.contains(DiagnosticTag.DEPRECATED)
            val problem = Problem(
                fallbackFile,
                line,
                col,
                len,
                d.message,
                sev,
                codeStr,
                sourceStr,
                d.data,
                isUnnecessary,
                isDeprecated
            )
            if (d.customQuickFixes.isNotEmpty()) {
                problem.customQuickFixes = ArrayList(d.customQuickFixes)
            }
            return problem
        }

        @JvmStatic
        fun toDiagnostics(items: List<Problem>?): List<Diagnostic> {
            if (items.isNullOrEmpty()) return Collections.emptyList()
            val result = ArrayList<Diagnostic>(items.size)
            for (p in items) {
                if (p != null) {
                    result.add(toDiagnostic(p))
                }
            }
            return Collections.unmodifiableList(result)
        }

        @JvmStatic
        fun toDiagnostic(problem: Problem): Diagnostic {
            val line0 = maxOf(0, problem.line - 1)
            val col0 = maxOf(0, problem.column - 1)
            val len = maxOf(1, problem.length)
            val range = LspRange(LspPosition(line0, col0), LspPosition(line0, col0 + len))
            val sev = mapProblemSeverity(problem.severity)
            val codeStr = problem.code ?: ""
            val sourceStr = problem.source ?: "diagnostic"
            val tags = if (problem.isUnnecessary || problem.isDeprecated) {
                ArrayList<DiagnosticTag>(2).apply {
                    if (problem.isUnnecessary) add(DiagnosticTag.UNNECESSARY)
                    if (problem.isDeprecated) add(DiagnosticTag.DEPRECATED)
                }
            } else {
                null
            }
            return Diagnostic(
                range,
                sev,
                codeStr,
                sourceStr,
                problem.message,
                tags,
                problem.data,
                problem.customQuickFixes
            )
        }

        @JvmStatic
        fun normalizeUriKey(uri: String?): String? {
            if (uri.isNullOrEmpty()) return null
            val normalized = UriNormalizer.normalize(uri)
            return if (!normalized.isNullOrEmpty()) normalized else uri
        }

        private fun snapshotList(problems: List<Problem>?): List<Problem> {
            if (problems.isNullOrEmpty()) return Collections.emptyList()
            val copy = ArrayList<Problem>(problems.size)
            for (p in problems) {
                if (p != null) copy.add(p)
            }
            return if (copy.isEmpty()) Collections.emptyList() else Collections.unmodifiableList(copy)
        }

        private fun extractFallbackFile(snapshot: List<Problem>, normalizedKey: String): File? {
            for (p in snapshot) {
                if (p.file != null) return p.file
            }
            return fileFromUri(normalizedKey)
        }

        private fun fileFromUri(uri: String?): File? {
            val key = normalizeUriKey(uri)
            return key?.let { File(it) }
        }

        private fun mapProblemSeverity(severity: Problem.Severity?): DiagnosticSeverity {
            return when (severity) {
                Problem.Severity.ERROR -> DiagnosticSeverity.ERROR
                Problem.Severity.WARNING -> DiagnosticSeverity.WARNING
                Problem.Severity.INFO, null -> DiagnosticSeverity.INFORMATION
            }
        }
    }
}
