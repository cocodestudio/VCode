package com.cocode.vcode.ide.core.diagnostic.analyzers

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader
import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector
import com.cocode.vcode.ide.core.diagnostic.LanguageDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.diagnostic.util.KnownElements
import com.cocode.vcode.ide.core.language.html.HtmlLinter
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector
import com.cocode.vcode.ide.core.service.LanguageServiceFacade
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.io.File
import java.util.regex.Pattern

/**
 * Unified HTML diagnostic analyzer covering host HTML rules, external linked-file validation,
 * inline `style="..."` CSS checks, and embedded `<style>`, classic `<script>`, `<script type="module">`,
 * and `<script type="application/json">` regions with virtual URI isolation.
 */
class HtmlDiagnosticAnalyzer(
    private val cssAnalyzer: CssDiagnosticAnalyzer = CssDiagnosticAnalyzer(),
    private val jsAnalyzer: JsTsDiagnosticAnalyzer = JsTsDiagnosticAnalyzer(),
    private val jsonAnalyzer: JsonDiagnosticAnalyzer = JsonDiagnosticAnalyzer()
) : LanguageDiagnosticAnalyzer {

    override val languageIds: Set<String> = setOf("html")

    override fun analyzeFast(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> {
        if (token != null && token.isCancelled) return emptyList()
        val text = snapshot.text
        if (text.isBlank()) return emptyList()

        val diags = ArrayList<Diagnostic>()
        if (TreeSitterNativePort.Global.get().isAvailable) {
            try {
                LanguageServiceFacade.getInstance()
                    .acquireCstLease(snapshot.uri, snapshot, token).use { lease ->
                        if (lease != null && !lease.isClosed) {
                            diags.addAll(TreeSitterDiagnosticProvider.getDiagnostics(lease, text))
                            for (sub in lease.embeddedTrees()) {
                                if (sub != null && sub.nativeTreePtr != 0L) {
                                    diags.addAll(TreeSitterDiagnosticProvider.getDiagnostics(sub.nativeTreePtr, text))
                                }
                            }
                        }
                    }
            } catch (_: Throwable) {
            }
        }
        return diags
    }

    override fun analyzeSlow(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> {
        if (token != null && token.isCancelled) return emptyList()
        val text = snapshot.text
        if (text.isBlank()) return emptyList()

        val hostFile = DiagnosticAnalyzerHelpers.snapshotToFile(snapshot)
        val out = ArrayList<Diagnostic>()

        // 1. Host HTML linter rules
        val htmlProblems = HtmlLinter.analyze(hostFile, text)
        if (!htmlProblems.isNullOrEmpty()) {
            for (p in htmlProblems) {
                if (token != null && token.isCancelled) return emptyList()
                if (p.line <= 0) continue
                val base = DiagnosticCollector.toDiagnostic(p)
                var data = base.data
                if (p.code == ProblemCode.HTML_UNCLOSED_TAG.name && data == null) {
                    val tag = extractTagName(p.message)
                    if (!tag.isNullOrEmpty()) {
                        data = mapOf("tag" to tag, "unclosed" to true)
                    }
                }
                out.add(
                    Diagnostic(
                        base.range,
                        base.severity,
                        base.code,
                        "html",
                        base.message,
                        base.tags,
                        data,
                        base.customQuickFixes
                    )
                )
            }
        }

        // 2. External linked-file existence checks (<script src>, <link href>, <img src>)
        checkExternalReferences(snapshot, text, out, token)
        if (token != null && token.isCancelled) return emptyList()

        // 3. Inline style="..." CSS property validation
        checkInlineStyleAttributes(text, out, token)
        if (token != null && token.isCancelled) return emptyList()

        // 4. Embedded <style>, classic <script>, <script type="module">, and <script type="application/json">
        val regions = HtmlEmbeddedProjector.findEmbeddedRegions(text)
        if (regions.isNotEmpty()) {
            val cssRegions = regions.filter { it.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS }
            if (cssRegions.isNotEmpty()) {
                val vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(snapshot, regions)
                if (vCss != null) {
                    val cssDiags = ArrayList<Diagnostic>()
                    cssDiags.addAll(cssAnalyzer.analyzeFast(vCss, token))
                    cssDiags.addAll(cssAnalyzer.analyzeSlow(vCss, token))
                    filterAndAppendRegionDiags(cssDiags, snapshot, cssRegions, out)
                }
            }

            val classicJsRegions = regions.filter { it.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && !it.isModule }
            if (classicJsRegions.isNotEmpty()) {
                val vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions)
                if (vJs != null) {
                    val jsDiags = ArrayList<Diagnostic>()
                    jsDiags.addAll(jsAnalyzer.analyzeFast(vJs, token))
                    jsDiags.addAll(jsAnalyzer.analyzeSlow(vJs, token))
                    filterAndAppendRegionDiags(jsDiags, snapshot, classicJsRegions, out)
                }
            }

            val moduleJsRegions = regions.filter { it.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && it.isModule }
            for (modRegion in moduleJsRegions) {
                if (token != null && token.isCancelled) return emptyList()
                val vMod = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions, modRegion) ?: continue
                val modDiags = ArrayList<Diagnostic>()
                modDiags.addAll(jsAnalyzer.analyzeFast(vMod, token))
                modDiags.addAll(jsAnalyzer.analyzeSlow(vMod, token))
                filterAndAppendRegionDiags(modDiags, snapshot, listOf(modRegion), out)
            }

            val jsonRegions = regions.filter { it.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JSON }
            for (jsonRegion in jsonRegions) {
                if (token != null && token.isCancelled) return emptyList()
                val vJson = HtmlEmbeddedProjector.createVirtualJsonSnapshot(snapshot, jsonRegion) ?: continue
                val jsonDiags = ArrayList<Diagnostic>()
                jsonDiags.addAll(jsonAnalyzer.analyzeFast(vJson, token))
                jsonDiags.addAll(jsonAnalyzer.analyzeSlow(vJson, token))
                filterAndAppendRegionDiags(jsonDiags, snapshot, listOf(jsonRegion), out)
            }
        }

        return out
    }

    private fun filterAndAppendRegionDiags(
        subDiags: List<Diagnostic>,
        hostSnapshot: TextSnapshot,
        allowedRegions: List<HtmlEmbeddedProjector.EmbeddedRegion>,
        out: MutableList<Diagnostic>
    ) {
        for (d in subDiags) {
            val startPos = d.range?.start ?: continue
            val offset = hostSnapshot.toOffset(startPos)
            if (offset < 0) continue
            if (allowedRegions.any { it.contains(offset) }) {
                out.add(d)
            }
        }
    }

    private fun checkExternalReferences(
        snapshot: TextSnapshot,
        text: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val hostPath = snapshot.hostUri.let { if (it.startsWith("file://")) it.substring(7) else it }
        val hostDir = File(hostPath).parentFile ?: return
        if (!hostDir.exists()) return

        val m = PAT_EXTERNAL_ATTR.matcher(text)
        while (m.find()) {
            if (token != null && token.isCancelled) return
            val rawPath = m.group(2)?.trim() ?: continue
            if (shouldSkipExternalRef(rawPath)) continue

            val cleanRel = rawPath.substringBefore('#').substringBefore('?').trim()
            if (cleanRel.isEmpty()) continue

            val targetFile = File(hostDir, cleanRel)
            if (!DiagnosticAnalyzerHelpers.fileExistsInWorkspace(targetFile.absolutePath)) {
                val valStart = m.start(2)
                val valEnd = m.end(2)
                out.add(
                    Diagnostic(
                        DiagnosticAnalyzerHelpers.toRange(text, valStart, valEnd),
                        DiagnosticSeverity.WARNING,
                        "HTML_MISSING_LINKED_FILE",
                        "html",
                        "Referenced file '$cleanRel' does not exist",
                        null,
                        DiagnosticAnalyzerHelpers.buildMissingFileData(snapshot.hostUri, cleanRel)
                    )
                )
            }
        }
    }

    private fun checkInlineStyleAttributes(
        text: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        KnownElements.ensureLoaded()
        val m = PAT_INLINE_STYLE.matcher(text)
        while (m.find()) {
            if (token != null && token.isCancelled) return
            val styleBody = m.group(1) ?: continue
            val bodyStart = m.start(1)

            val propMatcher = PAT_STYLE_PROP.matcher(styleBody)
            while (propMatcher.find()) {
                val prop = propMatcher.group(1)?.trim() ?: continue
                if (prop.isEmpty() || prop.startsWith("--") || prop.startsWith("-")) continue
                val pLo = prop.lowercase()
                val isKnown = KnownElements.VALID_CSS_PROPERTIES.contains(pLo) ||
                    StaticCompletionLoader.getCssProperty(prop) != null
                if (!isKnown) {
                    val absStart = bodyStart + propMatcher.start(1)
                    val absEnd = bodyStart + propMatcher.end(1)
                    val suggestion = DiagnosticAnalyzerHelpers.findClosestCssProperty(pLo)
                    val data = HashMap<String, Any>()
                    data["property"] = prop
                    if (suggestion != null) {
                        data["suggestedProperty"] = suggestion
                    }
                    out.add(
                        Diagnostic(
                            DiagnosticAnalyzerHelpers.toRange(text, absStart, absEnd),
                            DiagnosticSeverity.WARNING,
                            "CSS_UNKNOWN_PROPERTY",
                            "css",
                            "Unknown CSS property '$prop': not a standard CSS property",
                            null,
                            data
                        )
                    )
                }
            }
        }
    }

    private fun shouldSkipExternalRef(ref: String): Boolean {
        if (ref.isEmpty()) return true
        val lower = ref.lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("//") ||
            lower.startsWith("data:") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("tel:") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("#") ||
            ref.contains("\${") ||
            ref.contains("{{")
    }

    private fun extractTagName(msg: String?): String? {
        if (msg == null) return null
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) {
                return msg.substring(q1 + 1, q2).replace("<", "").replace(">", "").trim()
            }
        }
        return null
    }

    companion object {
        private val PAT_EXTERNAL_ATTR = Pattern.compile(
            """<(?:script|link|img)\b[^>]*?\b(src|href)\s*=\s*["']([^"']+)["']""",
            Pattern.CASE_INSENSITIVE
        )
        private val PAT_INLINE_STYLE = Pattern.compile(
            """\bstyle\s*=\s*"([^"]*)"""",
            Pattern.CASE_INSENSITIVE
        )
        private val PAT_STYLE_PROP = Pattern.compile(
            """(?:^|;)\s*([a-zA-Z_-][a-zA-Z0-9_-]*)\s*:"""
        )
    }
}
