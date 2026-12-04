package com.cocode.vcode.ide.core.diagnostic.analyzers

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector
import com.cocode.vcode.ide.core.diagnostic.DiagnosticRuleRegistry
import com.cocode.vcode.ide.core.diagnostic.SyntaxErrorRule
import com.cocode.vcode.ide.core.diagnostic.util.KnownElements
import com.cocode.vcode.ide.core.diagnostic.util.LinterUtils
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.core.service.DocumentStore
import com.cocode.vcode.ide.core.service.LanguageServiceFacade
import com.cocode.vcode.ide.core.service.TextSnapshot
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem
import com.cocode.vcode.ide.core.vfs.VirtualFile
import java.io.File

internal object DiagnosticAnalyzerHelpers {

    fun snapshotToFile(snapshot: TextSnapshot): File {
        val raw = snapshot.hostUri
        val path = if (raw.startsWith("file://")) raw.substring(7) else raw
        return File(path)
    }

    fun extractTreeSitterFastDiagnostics(
        snapshot: TextSnapshot,
        token: CancellationToken?,
        useBracketFallback: Boolean
    ): List<Diagnostic> {
        if (token != null && token.isCancelled) return emptyList()
        val text = snapshot.text
        if (text.isBlank()) return emptyList()

        val diags = ArrayList<Diagnostic>()
        if (TreeSitterNativePort.Global.get().isAvailable) {
            try {
                LanguageServiceFacade.getInstance()
                    .acquireCstLease(snapshot.uri, snapshot, token).use { lease ->
                        if (lease != null && !lease.isClosed) {
                            diags.addAll(
                                TreeSitterDiagnosticProvider.getDiagnostics(
                                    lease,
                                    text,
                                    snapshot.languageId
                                )
                            )
                        }
                    }
            } catch (_: Throwable) {
            }
        }
        if (diags.isEmpty()) {
            try {
                val file = snapshotToFile(snapshot)
                val vFile = DefaultVirtualFileSystem.getInstance().findFile(snapshot.hostUri)
                    ?: VirtualFile.fromFile(file)
                val parse = DiagnosticRuleRegistry.getInstance()
                    .parseDocument(vFile, text, snapshot.languageId, null)
                val collector = DiagnosticCollector()
                SyntaxErrorRule().check(vFile, parse, collector, token)
                diags.addAll(collector.getDiagnostics())
            } catch (_: Throwable) {
            }
        }
        if (useBracketFallback && diags.isEmpty()) {
            val bracketProblems = BracketMatcher.findMismatches(snapshotToFile(snapshot), text)
            for (p in bracketProblems) {
                diags.add(DiagnosticCollector.toDiagnostic(p))
            }
        }
        return diags
    }

    fun problemsToDiagnostics(problems: List<Problem>?, source: String): List<Diagnostic> {
        if (problems.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Diagnostic>(problems.size)
        for (p in problems) {
            if (p.line <= 0) continue
            val d = DiagnosticCollector.toDiagnostic(p)
            val effectiveSource = p.source?.takeIf { it.isNotEmpty() } ?: source
            out.add(
                Diagnostic(
                    d.range,
                    d.severity,
                    d.code,
                    effectiveSource,
                    d.message,
                    d.tags,
                    d.data,
                    d.customQuickFixes
                )
            )
        }
        return out
    }

    fun toRange(text: String, startOffset: Int, endOffset: Int): LspRange {
        val safeStart = startOffset.coerceIn(0, text.length)
        val safeEnd = endOffset.coerceIn(safeStart, text.length)
        val startLine = maxOf(0, LinterUtils.getLine(text, safeStart) - 1)
        val startCol = maxOf(0, LinterUtils.getColumn(text, safeStart) - 1)
        val endLine = maxOf(0, LinterUtils.getLine(text, safeEnd) - 1)
        val endCol = maxOf(0, LinterUtils.getColumn(text, safeEnd) - 1)
        return LspRange(LspPosition(startLine, startCol), LspPosition(endLine, endCol))
    }

    fun buildMissingFileData(
        hostUri: String,
        rawPath: String,
        importedSymbols: List<String> = emptyList()
    ): Map<String, Any> {
        val hostPath = if (hostUri.startsWith("file://")) hostUri.substring(7) else hostUri
        val parentDir = File(hostPath).parentFile
        val targetFile = if (parentDir != null) File(parentDir, rawPath) else File(rawPath)
        val targetParent = targetFile.parentFile

        val data = HashMap<String, Any>()
        data["rawPath"] = rawPath
        data["targetPath"] = rawPath
        data["resolvedTargetUri"] = targetFile.absolutePath
        if (targetParent != null && !targetParent.exists()) {
            data["missingParentDirUri"] = targetParent.absolutePath
        }
        data["missingFile"] = true
        if (importedSymbols.isNotEmpty()) {
            data["importedSymbols"] = importedSymbols
        }
        return data
    }

    fun fileExistsInWorkspace(path: String): Boolean {
        if (DocumentStore.getInstance().isDocumentOpen(path)) return true
        val vf = DefaultVirtualFileSystem.getInstance().findFile(path)
        if (vf != null && DefaultVirtualFileSystem.getInstance().exists(vf)) return true
        return File(path).exists()
    }

    fun findClosestCssProperty(input: String): String? {
        KnownElements.ensureLoaded()
        var best: String? = null
        var bestDist = 3
        for (valid in KnownElements.VALID_CSS_PROPERTIES) {
            val d = levenshtein(input, valid)
            if (d < bestDist) {
                bestDist = d
                best = valid
            }
        }
        return best
    }

    private fun levenshtein(a: String, b: String): Int {
        val costs = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            costs[0] = i
            var nw = i - 1
            for (j in 1..b.length) {
                val cj = minOf(
                    1 + minOf(costs[j], costs[j - 1]),
                    if (a[i - 1] == b[j - 1]) nw else nw + 1
                )
                nw = costs[j]
                costs[j] = cj
            }
        }
        return costs[b.length]
    }
}
