package com.cocode.vcode.ide.core.diagnostic.analyzers

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector
import com.cocode.vcode.ide.core.diagnostic.LanguageDiagnosticAnalyzer
import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.language.js.JsCrossFileGraphExtractor
import com.cocode.vcode.ide.core.language.js.JsLinter
import com.cocode.vcode.ide.core.language.js.JsLexer
import com.cocode.vcode.ide.core.language.js.JsParser
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree
import com.cocode.vcode.ide.core.language.ts.TsLinter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.index.CrossFileUsageGraph
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.model.DiagnosticTag
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.io.File
import java.util.regex.Pattern

/**
 * Unified JS/JSX/TS/TSX diagnostic analyzer combining Tree-sitter fast syntax errors,
 * [JsLinter]/[TsLinter] checks, cross-file unused variable/import detection via
 * [WorkspaceIndex.isExportedSymbolConsumedExternally], and missing relative module checks.
 */
class JsTsDiagnosticAnalyzer : LanguageDiagnosticAnalyzer {

    override val languageIds: Set<String> = setOf(
        "javascript",
        "javascriptreact",
        "typescript",
        "typescriptreact",
        "js",
        "ts"
    )

    override fun analyzeFast(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> =
        DiagnosticAnalyzerHelpers.extractTreeSitterFastDiagnostics(snapshot, token, useBracketFallback = true)

    override fun analyzeSlow(snapshot: TextSnapshot, token: CancellationToken?): List<Diagnostic> {
        if (token != null && token.isCancelled) return emptyList()
        val text = snapshot.text
        if (text.isBlank()) return emptyList()

        val file = DiagnosticAnalyzerHelpers.snapshotToFile(snapshot)
        val lang = snapshot.languageId.lowercase()
        val isTs = lang.contains("typescript") || lang == "ts" ||
            snapshot.uri.endsWith(".ts") || snapshot.uri.endsWith(".tsx")
        val sourceName = if (isTs) "ts" else "javascript"

        val index: WorkspaceIndex? = try {
            WorkspaceIndex.getInstance()
        } catch (_: Throwable) {
            null
        }

        val rawProblems = if (isTs) {
            TsLinter.analyze(file, text, index)
        } else {
            JsLinter.analyze(file, text, index)
        }

        val hostUri = snapshot.hostUri
        val graphInfo = JsCrossFileGraphExtractor.extract(hostUri, text, null)
        val out = ArrayList<Diagnostic>()

        if (!rawProblems.isNullOrEmpty()) {
            for (p in rawProblems) {
                if (token != null && token.isCancelled) return emptyList()
                if (p.line <= 0) continue

                val base = DiagnosticCollector.toDiagnostic(p)
                var severity = base.severity
                var tags = base.tags
                var data = base.data

                if (p.code == ProblemCode.JS_UNUSED_VARIABLE.name ||
                    p.message.contains("is declared but never used")
                ) {
                    val varName = extractUnusedVarName(p.message)
                    if (varName != null) {
                        if (varName.startsWith("_")) continue
                        val isExported = graphInfo.exports.namedExports.contains(varName) ||
                            graphInfo.exports.commonJsExports.contains(varName) ||
                            graphInfo.exports.classicGlobals.contains(varName) ||
                            graphInfo.exports.defaultExportLocalName == varName
                        val isDefault = graphInfo.exports.defaultExportLocalName == varName
                        if (isExported && index != null &&
                            (index.isExportedSymbolConsumedExternally(hostUri, varName, isDefault) ||
                                (graphInfo.exports.classicGlobals.contains(varName) &&
                                    index is WorkspaceIndexService &&
                                    index.crossFileUsageGraph.isClassicGlobalReferencedExternally(hostUri, varName)))
                        ) {
                            continue
                        }
                        if (data == null) {
                            data = mapOf("name" to varName, "isParameter" to false)
                        }
                    }
                    tags = listOf(DiagnosticTag.UNNECESSARY)
                } else if (p.code == ProblemCode.JS_CONSOLE_STATEMENT.name) {
                    severity = DiagnosticSeverity.INFORMATION
                } else if ((p.code == ProblemCode.JS_UNDEFINED_VARIABLE.name || p.code == "JS_UNDEFINED_VARIABLE") &&
                    data == null && index != null
                ) {
                    val sym = extractSingleQuotedSymbol(p.message)
                    if (sym != null) {
                        val suggested = resolveSuggestedModule(file, sym, index)
                        if (suggested != null) {
                            data = mapOf("missingSymbol" to sym, "suggestedModule" to suggested)
                        }
                    }
                }

                val formattedMsg = if (base.message.equals("Syntax error", ignoreCase = true) ||
                    base.message.equals("Syntax error: missing element", ignoreCase = true)
                ) {
                    SyntaxMessageFormatter.format(
                        if (isTs) "typescript" else "javascript",
                        text,
                        base.range.start.line,
                        base.range.start.character,
                        base.range.end.line,
                        base.range.end.character,
                        false
                    )
                } else {
                    base.message
                }

                out.add(
                    Diagnostic(
                        base.range,
                        severity,
                        base.code,
                        sourceName,
                        formattedMsg,
                        tags,
                        data,
                        base.customQuickFixes
                    )
                )
            }
        }

        if (token != null && token.isCancelled) return emptyList()
        checkUnusedImportsAndMissingModules(snapshot, text, sourceName, out, token)
        checkUnusedLocalDeclarations(snapshot, text, sourceName, index, graphInfo, out, token)
        checkLooseEquality(text, sourceName, out, token)
        checkUnreachableAndDuplicateKeys(text, sourceName, out, token)

        return out
    }

    private fun checkUnusedImportsAndMissingModules(
        snapshot: TextSnapshot,
        text: String,
        sourceName: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val importRanges = ArrayList<IntRange>()
        val importMatcher = PAT_IMPORT_STMT.matcher(text)
        while (importMatcher.find()) {
            importRanges.add(importMatcher.start() until importMatcher.end())
        }
        val reqMatcher = PAT_REQUIRE_STMT.matcher(text)
        while (reqMatcher.find()) {
            importRanges.add(reqMatcher.start() until reqMatcher.end())
        }

        // Check ES6 imports
        val esMatcher = PAT_IMPORT_STMT.matcher(text)
        while (esMatcher.find()) {
            if (token != null && token.isCancelled) return
            val clause = esMatcher.group(1)?.trim() ?: continue
            val specifier = esMatcher.group(2) ?: continue
            val stmtStart = esMatcher.start()
            val stmtEnd = esMatcher.end()
            val stmtRange = DiagnosticAnalyzerHelpers.toRange(text, stmtStart, stmtEnd)

            val localBindings = ArrayList<Pair<String, IntRange>>()
            val importedSymbolNames = ArrayList<String>()

            val braceOpen = clause.indexOf('{')
            val braceClose = clause.lastIndexOf('}')
            if (braceOpen >= 0 && braceClose > braceOpen) {
                val beforeBrace = clause.substring(0, braceOpen).trim().trimEnd(',').trim()
                if (beforeBrace.isNotEmpty() && isIdent(beforeBrace)) {
                    val idx = text.indexOf(beforeBrace, stmtStart)
                    if (idx >= 0) localBindings.add(beforeBrace to (idx until idx + beforeBrace.length))
                    importedSymbolNames.add("default")
                }
                val inside = clause.substring(braceOpen + 1, braceClose)
                val insideBase = text.indexOf(inside, stmtStart + braceOpen)
                var searchFrom = maxOf(0, insideBase)
                for (part in inside.split(',')) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val asParts = trimmed.split(Regex("\\s+as\\s+"))
                    val orig = asParts[0].trim()
                    val local = if (asParts.size == 2) asParts[1].trim() else orig
                    if (orig.isNotEmpty()) importedSymbolNames.add(orig)
                    if (local.isNotEmpty() && isIdent(local)) {
                        val pos = text.indexOf(trimmed, searchFrom)
                        if (pos >= 0) {
                            val localOffset = if (asParts.size == 2) pos + trimmed.lastIndexOf(local) else pos
                            localBindings.add(local to (localOffset until localOffset + local.length))
                            searchFrom = pos + trimmed.length
                        }
                    }
                }
            } else if (clause.contains("*")) {
                val nsMatcher = PAT_NS_ALIAS.matcher(clause)
                if (nsMatcher.find()) {
                    val alias = nsMatcher.group(1)
                    if (!alias.isNullOrEmpty()) {
                        val pos = text.indexOf(alias, stmtStart)
                        if (pos >= 0) localBindings.add(alias to (pos until pos + alias.length))
                    }
                }
            } else if (isIdent(clause)) {
                val idx = text.indexOf(clause, stmtStart)
                if (idx >= 0) localBindings.add(clause to (idx until idx + clause.length))
                importedSymbolNames.add("default")
            }

            // Missing relative module check
            if (!snapshot.isEmbeddedVirtual && (specifier.startsWith("./") || specifier.startsWith("../"))) {
                val resolved = CrossFileUsageGraph.resolveRelativeModule(snapshot.hostUri, specifier) { candidate ->
                    DiagnosticAnalyzerHelpers.fileExistsInWorkspace(candidate)
                }
                if (resolved == null) {
                    val specPos = text.indexOf(specifier, stmtStart)
                    val range = if (specPos >= 0) {
                        DiagnosticAnalyzerHelpers.toRange(text, specPos, specPos + specifier.length)
                    } else {
                        stmtRange
                    }
                    out.add(
                        Diagnostic(
                            range,
                            DiagnosticSeverity.ERROR,
                            "JS_MISSING_MODULE",
                            sourceName,
                            "Cannot find module '$specifier'",
                            null,
                            DiagnosticAnalyzerHelpers.buildMissingFileData(snapshot.hostUri, specifier, importedSymbolNames)
                        )
                    )
                }
            }

            // Unused import check
            val isSingleBinding = localBindings.size == 1
            for ((localName, span) in localBindings) {
                if (localName.startsWith("_")) continue
                if (!isIdentifierUsedOutsideRanges(text, localName, importRanges)) {
                    val specRange = DiagnosticAnalyzerHelpers.toRange(text, span.first, span.last + 1)
                    val data = HashMap<String, Any>()
                    data["specifierName"] = localName
                    data["isEntireImportStatement"] = isSingleBinding
                    data["stmtStartLine"] = stmtRange.start.line
                    data["stmtStartCol"] = stmtRange.start.character
                    data["stmtEndLine"] = stmtRange.end.line
                    data["stmtEndCol"] = stmtRange.end.character
                    out.add(
                        Diagnostic(
                            specRange,
                            DiagnosticSeverity.WARNING,
                            "JS_UNUSED_IMPORT",
                            sourceName,
                            "'$localName' is imported but never used",
                            listOf(DiagnosticTag.UNNECESSARY),
                            data
                        )
                    )
                }
            }
        }
    }

    private fun checkUnusedLocalDeclarations(
        snapshot: TextSnapshot,
        text: String,
        sourceName: String,
        index: WorkspaceIndex?,
        graphInfo: JsCrossFileGraphExtractor.Result,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val tree = JsParser.parseFull(text, JsLexer.tokenize(text)) ?: return
        val hostUri = snapshot.hostUri
        for (i in 1 until tree.nodeCount) {
            if (token != null && token.isCancelled) return
            val type = tree.nodeType[i]
            if (type != JsSyntaxTree.N_VAR_DECL && type != JsSyntaxTree.N_FUNC_DECL) continue
            val parent = tree.nodeParent[i]
            if (parent in 1 until tree.nodeCount && tree.nodeType[parent] == JsSyntaxTree.N_IMPORT) continue

            val name = tree.nodeName[i]
            if (name.isNullOrBlank() || name.startsWith("_") || !isIdent(name)) continue

            val isExported = (parent in 1 until tree.nodeCount && tree.nodeType[parent] == JsSyntaxTree.N_EXPORT) ||
                graphInfo.exports.namedExports.contains(name) ||
                graphInfo.exports.commonJsExports.contains(name) ||
                graphInfo.exports.classicGlobals.contains(name) ||
                graphInfo.exports.defaultExportLocalName == name
            val isDefault = graphInfo.exports.defaultExportLocalName == name
            if (isExported && index != null &&
                (index.isExportedSymbolConsumedExternally(hostUri, name, isDefault) ||
                    (graphInfo.exports.classicGlobals.contains(name) &&
                        index is WorkspaceIndexService &&
                        index.crossFileUsageGraph.isClassicGlobalReferencedExternally(hostUri, name)))
            ) {
                continue
            }

            val declStart = tree.nodeStart[i].coerceIn(0, text.length)
            val declEnd = tree.nodeEnd[i].coerceIn(declStart, text.length)
            val nameIdx = text.indexOf(name, declStart)
            if (nameIdx < 0 || nameIdx >= declEnd) continue

            val nameSpan = nameIdx until (nameIdx + name.length)
            if (!isIdentifierUsedOutsideRanges(text, name, listOf(nameSpan))) {
                val range = DiagnosticAnalyzerHelpers.toRange(text, nameIdx, nameIdx + name.length)
                out.add(
                    Diagnostic(
                        range,
                        DiagnosticSeverity.WARNING,
                        "JS_UNUSED_VARIABLE",
                        sourceName,
                        "'$name' is declared but never used",
                        listOf(DiagnosticTag.UNNECESSARY),
                        mapOf("name" to name, "isParameter" to false)
                    )
                )
            }
        }
    }

    private fun checkLooseEquality(
        text: String,
        sourceName: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val m = PAT_LOOSE_EQ.matcher(text)
        while (m.find()) {
            if (token != null && token.isCancelled) return
            val op = m.group(1) ?: continue
            val start = m.start(1)
            val end = m.end(1)
            if (isInsideStringOrLineComment(text, start)) continue
            val preferred = if (op == "==") "===" else "!=="
            out.add(
                Diagnostic(
                    DiagnosticAnalyzerHelpers.toRange(text, start, end),
                    DiagnosticSeverity.INFORMATION,
                    "JS_LOOSE_EQUALITY",
                    sourceName,
                    "Use '$preferred' instead of '$op'"
                )
            )
        }
    }

    private fun checkUnreachableAndDuplicateKeys(
        text: String,
        sourceName: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val tokens = JsLexer.tokenize(text)
        val tree = JsParser.parseFull(text, tokens) ?: return
        for (i in 1 until tree.nodeCount) {
            if (token != null && token.isCancelled) return
            if (tree.nodeType[i] == JsSyntaxTree.N_BLOCK) {
                var terminated = false
                var terminatingKeyword = "terminating statement"
                var child = tree.nodeChild[i]
                var guard = 0
                while (child in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
                    val childType = tree.nodeType[child]
                    if (terminated) {
                        if (childType != JsSyntaxTree.N_FUNC_DECL) {
                            val s = tree.nodeStart[child].coerceIn(0, text.length)
                            val e = tree.nodeEnd[child].coerceIn(s, text.length)
                            out.add(
                                Diagnostic(
                                    DiagnosticAnalyzerHelpers.toRange(text, s, e),
                                    DiagnosticSeverity.WARNING,
                                    "JS_UNREACHABLE_CODE",
                                    sourceName,
                                    "Unreachable code after '$terminatingKeyword'",
                                    listOf(DiagnosticTag.UNNECESSARY),
                                    mapOf("unreachable" to true)
                                )
                            )
                            break
                        }
                    } else if (isTerminatingStatement(text, tree, child)) {
                        terminated = true
                        val s = tree.nodeStart[child].coerceIn(0, text.length)
                        val e = tree.nodeEnd[child].coerceIn(s, text.length)
                        val stmt = text.substring(s, e).trimStart()
                        terminatingKeyword = when {
                            stmt.startsWith("return") -> "return"
                            stmt.startsWith("throw") -> "throw"
                            stmt.startsWith("break") -> "break"
                            stmt.startsWith("continue") -> "continue"
                            else -> "terminating statement"
                        }
                    }
                    child = tree.nodeSibling[child]
                }
            } else if (tree.nodeType[i] == JsSyntaxTree.N_OBJECT_LITERAL) {
                val seenKeys = HashSet<String>()
                var child = tree.nodeChild[i]
                var guard = 0
                while (child in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
                    val keyName = tree.nodeName[child]
                    if (!keyName.isNullOrEmpty() && !seenKeys.add(keyName)) {
                        val s = tree.nodeStart[child]
                        val e = if (tree.nodeEnd[child] > s) tree.nodeEnd[child] else s + keyName.length
                        out.add(
                            Diagnostic(
                                DiagnosticAnalyzerHelpers.toRange(text, s, e),
                                DiagnosticSeverity.WARNING,
                                "JS_DUPLICATE_KEY",
                                sourceName,
                                "Duplicate object key '$keyName'",
                                null,
                                mapOf("key" to keyName)
                            )
                        )
                    }
                    child = tree.nodeSibling[child]
                }
            }
        }
    }

    private fun isTerminatingStatement(text: String, tree: JsSyntaxTree, nodeId: Int): Boolean {
        var start = tree.nodeStart[nodeId].coerceIn(0, text.length)
        val end = if (tree.nodeEnd[nodeId] > start) tree.nodeEnd[nodeId].coerceAtMost(text.length) else text.length
        while (start < end && text[start].isWhitespace()) start++
        val kw = listOf("return", "throw", "break", "continue").firstOrNull { text.startsWith(it, start) } ?: return false
        val after = start + kw.length
        return after >= text.length || (!text[after].isLetterOrDigit() && text[after] != '_' && text[after] != '$')
    }

    private fun extractSingleQuotedSymbol(message: String?): String? {
        if (message.isNullOrEmpty()) return null
        val q1 = message.indexOf('\'')
        if (q1 < 0) return null
        val q2 = message.indexOf('\'', q1 + 1)
        if (q2 <= q1 + 1) return null
        return message.substring(q1 + 1, q2).takeIf { isIdent(it) }
    }

    private fun resolveSuggestedModule(
        currentFile: File,
        symbol: String,
        index: WorkspaceIndex
    ): String? {
        return try {
            val defs = index.findDefinitions(symbol) ?: return null
            if (defs.isEmpty()) return null
            val fromPath = currentFile.absolutePath
            val fromDir = currentFile.parentFile ?: return null
            for (loc in defs) {
                val targetUri = loc?.uri ?: continue
                val cleanTarget = if (targetUri.startsWith("file://")) targetUri.substring(7) else targetUri
                val targetFile = File(cleanTarget)
                if (targetFile.absolutePath == fromPath) continue
                val rel = fromDir.toPath().relativize(targetFile.toPath()).toString().replace('\\', '/')
                return if (rel.startsWith(".")) rel else "./$rel"
            }
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun isIdentifierUsedOutsideRanges(
        text: String,
        ident: String,
        excludedRanges: List<IntRange>
    ): Boolean {
        val pat = Pattern.compile("""(?<![a-zA-Z0-9_$.])${Pattern.quote(ident)}(?![a-zA-Z0-9_$])""")
        val m = pat.matcher(text)
        while (m.find()) {
            val pos = m.start()
            if (excludedRanges.none { pos in it }) {
                return true
            }
        }
        return false
    }

    private fun isInsideStringOrLineComment(text: String, offset: Int): Boolean {
        val lineStart = text.lastIndexOf('\n', offset).let { if (it < 0) 0 else it + 1 }
        var inSingle = false
        var inDouble = false
        var inBacktick = false
        var i = lineStart
        while (i < offset) {
            val c = text[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (!inDouble && !inBacktick && c == '\'') inSingle = !inSingle
            else if (!inSingle && !inBacktick && c == '"') inDouble = !inDouble
            else if (!inSingle && !inDouble && c == '`') inBacktick = !inBacktick
            else if (!inSingle && !inDouble && !inBacktick && c == '/' && i + 1 < offset && text[i + 1] == '/') {
                return true
            }
            i++
        }
        return inSingle || inDouble || inBacktick
    }

    private fun extractUnusedVarName(msg: String?): String? {
        if (msg == null) return null
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) return msg.substring(q1 + 1, q2)
        }
        return null
    }

    private fun isIdent(s: String): Boolean {
        if (s.isEmpty() || !Character.isJavaIdentifierStart(s[0])) return false
        for (i in 1 until s.length) {
            if (!Character.isJavaIdentifierPart(s[i])) return false
        }
        return true
    }

    companion object {
        private val PAT_IMPORT_STMT = Pattern.compile(
            """import\s+(?:type\s+)?([^;'"]+?)\s+from\s+['"]([^'"]+)['"]\s*;?"""
        )
        private val PAT_REQUIRE_STMT = Pattern.compile(
            """(?:const|let|var)\s+[^=]+\s*=\s*require\s*\(\s*['"]([^'"]+)['"]\s*\)\s*;?"""
        )
        private val PAT_NS_ALIAS = Pattern.compile("""\*\s+as\s+([a-zA-Z_$][a-zA-Z0-9_$]*)""")
        private val PAT_LOOSE_EQ = Pattern.compile("""(?<![=!])(==|!=)(?!=)""")
    }
}
