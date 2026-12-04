package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.language.js.JsLexer
import com.cocode.vcode.ide.core.language.js.JsParser
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.CodeAction
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.ResourceOperation
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.io.File
import java.util.regex.Pattern

/**
 * Unified JS/JSX/TS/TSX quick-fix provider covering Insert, Replace, Delete,
 * `CreateFolder`, and `CreateFile` operations.
 */
class JsTsQuickFixProvider : LanguageQuickFixProvider {

    override val languageIds: Set<String> = setOf(
        "javascript",
        "javascriptreact",
        "typescript",
        "typescriptreact",
        "js",
        "ts"
    )

    override fun provideQuickFixes(
        snapshot: TextSnapshot,
        range: LspRange?,
        diagnostics: List<Diagnostic>,
        stringProvider: IdeStringProvider,
        token: CancellationToken?
    ): List<CodeAction> {
        val text = snapshot.text
        val uri = snapshot.uri
        val actions = ArrayList<CodeAction>()

        for (diag in diagnostics) {
            if (token != null && token.isCancelled) break
            val code = diag.code ?: ""
            val msg = diag.message ?: ""
            val data = diag.data as? Map<*, *>

            when {
                // 1. Auto-import for undeclared variable
                (code == "JS_UNDEFINED_VARIABLE" || code == "ProblemCode.JS_UNDEFINED_VARIABLE") && data != null -> {
                    val missingSymbol = data["missingSymbol"] as? String
                    val suggestedModule = data["suggestedModule"] as? String
                    if (!missingSymbol.isNullOrEmpty() && !suggestedModule.isNullOrEmpty()) {
                        val title = stringProvider.format(
                            IdeStringProvider.KEY_QUICK_FIX_ADD_IMPORT,
                            "Add import { %1\$s } from '%2\$s'",
                            missingSymbol,
                            suggestedModule
                        )
                        val edit = TextEdit(
                            LspRange(LspPosition(0, 0), LspPosition(0, 0)),
                            "import { $missingSymbol } from '$suggestedModule';\n"
                        )
                        actions.add(
                            CodeAction(
                                title,
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                WorkspaceEdit(mapOf(uri to listOf(edit))),
                                null,
                                null
                            )
                        )
                    }
                }

                // 2. Missing relative module -> CreateFolder + CreateFile with export stubs
                code == "JS_MISSING_MODULE" && data != null -> {
                    val rawPath = data["rawPath"] as? String ?: ""
                    val targetUri = data["resolvedTargetUri"] as? String ?: ""
                    val missingParentDirUri = data["missingParentDirUri"] as? String
                    val importedSymbols = (data["importedSymbols"] as? List<*>)
                        ?.mapNotNull { it as? String }
                        .orEmpty()
                    if (rawPath.isNotEmpty() && targetUri.isNotEmpty()) {
                        val stubContent = buildModuleStubContent(importedSymbols)
                        val wsEdit = WorkspaceEdit()
                        if (!missingParentDirUri.isNullOrEmpty()) {
                            wsEdit.addResourceOperation(ResourceOperation.CreateFolder(missingParentDirUri))
                        }
                        wsEdit.addResourceOperation(
                            ResourceOperation.CreateFile(
                                uri = targetUri,
                                initialContent = stubContent,
                                openAfterCreate = true
                            )
                        )
                        actions.add(
                            CodeAction(
                                "Create missing module '$rawPath'",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                wsEdit,
                                null,
                                null
                            )
                        )
                    }
                }

                // 3. Unused import -> Delete whole line or single specifier
                code == "JS_UNUSED_IMPORT" && diag.range != null -> {
                    val edit = computeUnusedImportRemovalEdit(snapshot, diag, data)
                    actions.add(
                        CodeAction(
                            "Remove unused import",
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(edit))),
                            null,
                            null
                        )
                    )
                }

                // 4. Unused variable -> Delete declaration OR Replace with '_' prefix
                (code == "JS_UNUSED_VARIABLE" || msg.contains("is declared but never used")) &&
                    diag.range != null -> {
                    val delEdit = computeUnusedVariableRemovalEdit(snapshot, diag.range)
                    actions.add(
                        CodeAction(
                            "Remove unused variable",
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            false,
                            WorkspaceEdit(mapOf(uri to listOf(delEdit))),
                            null,
                            null
                        )
                    )
                    val varName = (data?.get("name") as? String)?.takeIf { it.isNotEmpty() }
                        ?: extractQuotedName(msg)
                    if (!varName.isNullOrEmpty() && !varName.startsWith("_")) {
                        val prefixEdit = TextEdit(diag.range, "_$varName")
                        actions.add(
                            CodeAction(
                                "Prefix '$varName' with '_'",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                false,
                                WorkspaceEdit(mapOf(uri to listOf(prefixEdit))),
                                null,
                                null
                            )
                        )
                    }
                }

                // 5. Duplicate object key -> Delete
                code == "JS_DUPLICATE_KEY" && diag.range != null -> {
                    val key = data?.get("key") as? String ?: ""
                    val title = if (key.isNotEmpty()) {
                        stringProvider.format(
                            IdeStringProvider.KEY_QUICK_FIX_REMOVE_DUPLICATE_KEY,
                            "Remove duplicate key '%1\$s'",
                            key
                        )
                    } else {
                        "Remove duplicate key"
                    }
                    actions.add(
                        CodeAction(
                            title,
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, "")))),
                            null,
                            null
                        )
                    )
                }

                // 6. Unreachable code -> Delete
                code == "JS_UNREACHABLE_CODE" && diag.range != null -> {
                    actions.add(
                        CodeAction(
                            "Remove unreachable code",
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, "")))),
                            null,
                            null
                        )
                    )
                }

                    // 7. Loose equality -> Replace == with === or != with !==
                code == "JS_LOOSE_EQUALITY" && diag.range != null -> {
                    val startOff = snapshot.toOffset(diag.range.start)
                    val endOff = snapshot.toOffset(diag.range.end)
                    if (startOff in 0 until endOff && endOff <= text.length) {
                        val op = text.substring(startOff, endOff)
                        val strict = if (op == "==") "===" else "!=="
                        actions.add(
                            CodeAction(
                                "Replace '$op' with '$strict'",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, strict)))),
                                null,
                                null
                            )
                        )
                    }
                }

                // 8. Reassignment to const -> change declaration keyword 'const' to 'let'
                code == "JS_CONST_REASSIGNMENT" && diag.range != null -> {
                    val startOff = snapshot.toOffset(diag.range.start)
                    val endOff = snapshot.toOffset(diag.range.end)
                    val varName = if (startOff in 0 until endOff && endOff <= text.length) {
                        text.substring(startOff, endOff).trim()
                    } else {
                        ""
                    }
                    if (varName.isNotEmpty() && varName.all { it.isLetterOrDigit() || it == '_' || it == '$' }) {
                        val declPattern = Pattern.compile("\\bconst\\b(?=\\s+" + Pattern.quote(varName) + "\\b)")
                        val m = declPattern.matcher(text.substring(0, startOff.coerceIn(0, text.length)))
                        var lastMatchStart = -1
                        var lastMatchEnd = -1
                        while (m.find()) {
                            lastMatchStart = m.start()
                            lastMatchEnd = m.end()
                        }
                        if (lastMatchStart >= 0) {
                            actions.add(
                                CodeAction(
                                    "Change 'const' to 'let' for '$varName'",
                                    CodeActionKind.QUICKFIX,
                                    listOf(diag),
                                    true,
                                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(snapshot.toRange(lastMatchStart, lastMatchEnd), "let")))),
                                    null,
                                    null
                                )
                            )
                        }
                    }
                }

                // 9. Console statement -> remove statement/line
                code == "JS_CONSOLE_STATEMENT" && diag.range != null -> {
                    val startOff = snapshot.toOffset(diag.range.start)
                    val endOff = snapshot.toOffset(diag.range.end)
                    if (startOff in 0..endOff && endOff <= text.length) {
                        var lineStart = text.lastIndexOf('\n', (startOff - 1).coerceAtLeast(0))
                        lineStart = if (startOff == 0 || lineStart < 0) 0 else lineStart + 1
                        var lineEnd = text.indexOf('\n', endOff)
                        val lineEndWithNl = if (lineEnd < 0) text.length else lineEnd + 1
                        val lineText = text.substring(lineStart, if (lineEnd < 0) text.length else lineEnd).trim()
                        val editRange = if (lineText.startsWith("console.") && lineText.endsWith(";")) {
                            snapshot.toRange(lineStart, lineEndWithNl)
                        } else if (lineText.startsWith("console.") && lineText.endsWith(")")) {
                            snapshot.toRange(lineStart, lineEndWithNl)
                        } else {
                            diag.range
                        }
                        actions.add(
                            CodeAction(
                                "Remove console statement",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                WorkspaceEdit(mapOf(uri to listOf(TextEdit(editRange, "")))),
                                null,
                                null
                            )
                        )
                    }
                }
            }

            // TypeScript-specific quick fixes
            if (ProblemCode.TS_EXPLICIT_ANY.name == code && diag.range != null) {
                val startOff = snapshot.toOffset(diag.range.start)
                val endOff = snapshot.toOffset(diag.range.end)
                if (msg.contains("'as any'")) {
                    actions.add(
                        CodeAction(
                            "Replace 'as any' with 'as unknown'",
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, "as unknown")))),
                            null,
                            null
                        )
                    )
                } else if (startOff in 0 until endOff && endOff <= text.length) {
                    val slice = text.substring(startOff, endOff).trim()
                    if (slice == "any") {
                        actions.add(
                            CodeAction(
                                "Replace 'any' with 'unknown'",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, "unknown")))),
                                null,
                                null
                            )
                        )
                    } else if (slice.startsWith(":") && slice.endsWith("any")) {
                        actions.add(
                            CodeAction(
                                "Replace ': any' with ': unknown'",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, ": unknown")))),
                                null,
                                null
                            )
                        )
                    }
                }
            }
            if ((ProblemCode.TS_NON_NULL_ASSERTION.name == code || code == "TS_NON_NULL_ASSERTION") &&
                diag.range != null
            ) {
                val startOff = snapshot.toOffset(diag.range.start)
                val endOff = snapshot.toOffset(diag.range.end)
                if (startOff in 0 until endOff && endOff <= text.length) {
                    val bangOff = if (text[endOff - 1] == '!') endOff - 1 else -1
                    if (bangOff >= 0) {
                        actions.add(
                            CodeAction(
                                "Remove non-null assertion '!'",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                WorkspaceEdit(mapOf(uri to listOf(TextEdit(snapshot.toRange(bangOff, bangOff + 1), "")))),
                                null,
                                null
                            )
                        )
                    }
                }
            }
            if (ProblemCode.TS_INTERFACE_NOT_IMPLEMENTED.name == code ||
                msg.contains("incorrectly implements interface")
            ) {
                createImplementInterfaceAction(snapshot, diag)?.let { actions.add(it) }
            }
            if ((ProblemCode.TS_MISSING_PROPERTIES.name == code || msg.contains("missing required property")) &&
                diag.range != null
            ) {
                createAddMissingPropertiesAction(snapshot, diag)?.let { actions.add(it) }
            }
        }

        // Refactoring intention: convert function declaration to arrow function
        if (range?.start != null && text.isNotEmpty()) {
            val cursorOffset = snapshot.toOffset(range.start)
            if (cursorOffset in 0 until text.length) {
                val tree = JsParser.parseFull(text, JsLexer.tokenize(text))
                if (tree != null) {
                    for (k in 1 until tree.nodeCount) {
                        if (tree.nodeType[k] == JsSyntaxTree.N_FUNC_DECL &&
                            cursorOffset in tree.nodeStart[k]..tree.nodeEnd[k]
                        ) {
                            val fnName = tree.nodeName[k]
                            if (!fnName.isNullOrEmpty()) {
                                var bodyStart = -1
                                var ch = tree.nodeChild[k]
                                while (ch > 0) {
                                    if (tree.nodeType[ch] == JsSyntaxTree.N_BLOCK) {
                                        bodyStart = tree.nodeStart[ch]
                                        break
                                    }
                                    ch = tree.nodeSibling[ch]
                                }
                                if (bodyStart > tree.nodeStart[k]) {
                                    val parenOpen = text.indexOf('(', tree.nodeStart[k])
                                    if (parenOpen in 1 until bodyStart) {
                                        val paramsText = text.substring(parenOpen, bodyStart).trim()
                                        val bodyText = text.substring(bodyStart, tree.nodeEnd[k])
                                        val replacement = "const $fnName = $paramsText => $bodyText"
                                        val fnRange = snapshot.toRange(tree.nodeStart[k], tree.nodeEnd[k])
                                        actions.add(
                                            CodeAction(
                                                "Convert function '$fnName' to arrow function",
                                                CodeActionKind.REFACTOR_REWRITE,
                                                WorkspaceEdit(mapOf(uri to listOf(TextEdit(fnRange, replacement))))
                                            )
                                        )
                                    }
                                }
                            }
                            break
                        }
                    }
                }
            }
        }

        return actions
    }

    private fun buildModuleStubContent(importedSymbols: List<String>): String {
        if (importedSymbols.isEmpty()) return "// Generated module\n"
        val sb = StringBuilder()
        for (sym in importedSymbols) {
            if (sym == "default") {
                sb.append("export default function () {\n}\n")
            } else {
                sb.append("export function $sym() {\n}\n")
            }
        }
        return sb.toString()
    }

    private fun computeUnusedImportRemovalEdit(
        doc: TextSnapshot,
        diag: Diagnostic,
        data: Map<*, *>?
    ): TextEdit {
        val text = doc.text
        val isEntire = (data?.get("isEntireImportStatement") as? Boolean) == true
        if (isEntire && data != null) {
            val sLine = (data["stmtStartLine"] as? Number)?.toInt()
            val sCol = (data["stmtStartCol"] as? Number)?.toInt()
            val eLine = (data["stmtEndLine"] as? Number)?.toInt()
            val eCol = (data["stmtEndCol"] as? Number)?.toInt()
            if (sLine != null && sCol != null && eLine != null && eCol != null) {
                var startOff = doc.toOffset(LspPosition(sLine, sCol))
                var endOff = doc.toOffset(LspPosition(eLine, eCol))
                if (startOff >= 0 && endOff >= startOff) {
                    while (startOff > 0 && text[startOff - 1] != '\n') startOff--
                    if (endOff < text.length && text[endOff] == '\r') endOff++
                    if (endOff < text.length && text[endOff] == '\n') endOff++
                    return TextEdit(doc.toRange(startOff, endOff), "")
                }
            }
        }

        val startOff = doc.toOffset(diag.range.start)
        val endOff = doc.toOffset(diag.range.end)
        if (startOff in 0 until endOff && endOff <= text.length) {
            // Check for trailing comma after specifier
            var after = endOff
            while (after < text.length && (text[after] == ' ' || text[after] == '\t')) after++
            if (after < text.length && text[after] == ',') {
                after++
                while (after < text.length && (text[after] == ' ' || text[after] == '\t')) after++
                return TextEdit(doc.toRange(startOff, after), "")
            }
            // Check for leading comma before specifier
            var before = startOff - 1
            while (before >= 0 && (text[before] == ' ' || text[before] == '\t')) before--
            if (before >= 0 && text[before] == ',') {
                return TextEdit(doc.toRange(before, endOff), "")
            }
        }
        return TextEdit(diag.range, "")
    }

    private fun computeUnusedVariableRemovalEdit(doc: TextSnapshot, range: LspRange): TextEdit {
        val text = doc.text
        val startOff = doc.toOffset(range.start)
        val endOff = doc.toOffset(range.end)
        if (startOff < 0 || endOff < startOff || startOff >= text.length) {
            return TextEdit(range, "")
        }
        var lineStart = startOff
        while (lineStart > 0 && text[lineStart - 1] != '\n') lineStart--
        var lineEnd = endOff
        while (lineEnd < text.length && text[lineEnd] != '\n') lineEnd++
        val lineEndWithNewline = if (lineEnd < text.length && text[lineEnd] == '\n') lineEnd + 1 else lineEnd

        val trimmedBefore = text.substring(lineStart, startOff).trim()
        var initEnd = endOff
        var p = endOff
        while (p < lineEnd && Character.isWhitespace(text[p])) p++
        if (p < lineEnd && text[p] == '=') {
            p++
            var parenDepth = 0
            var braceDepth = 0
            var bracketDepth = 0
            while (p < lineEnd) {
                val c = text[p]
                if (c == '(') parenDepth++
                else if (c == ')' && parenDepth > 0) parenDepth--
                else if (c == '{') braceDepth++
                else if (c == '}' && braceDepth > 0) braceDepth--
                else if (c == '[') bracketDepth++
                else if (c == ']' && bracketDepth > 0) bracketDepth--
                else if (parenDepth == 0 && braceDepth == 0 && bracketDepth == 0 && (c == ',' || c == ';')) {
                    break
                }
                p++
            }
            initEnd = p
        }

        var afterInit = initEnd
        while (afterInit < lineEnd && Character.isWhitespace(text[afterInit])) afterInit++
        val hasTrailingComma = afterInit < lineEnd && text[afterInit] == ','
        var commaBefore = -1
        var b = startOff - 1
        while (b >= lineStart) {
            val c = text[b]
            if (c == ',') {
                commaBefore = b
                break
            } else if (!Character.isWhitespace(c)) {
                break
            }
            b--
        }

        if (hasTrailingComma) {
            var removeEnd = afterInit + 1
            while (removeEnd < lineEnd && Character.isWhitespace(text[removeEnd])) removeEnd++
            return TextEdit(doc.toRange(startOff, removeEnd), "")
        } else if (commaBefore >= 0) {
            return TextEdit(doc.toRange(commaBefore, initEnd), "")
        }

        if (trimmedBefore == "const" || trimmedBefore == "let" || trimmedBefore == "var" || trimmedBefore.isEmpty()) {
            return TextEdit(doc.toRange(lineStart, lineEndWithNewline), "")
        }
        return TextEdit(range, "")
    }

    private fun createImplementInterfaceAction(doc: TextSnapshot, diag: Diagnostic): CodeAction? {
        val msg = diag.message ?: return null
        val m = PAT_IMPLEMENTS_IFACE.matcher(msg)
        if (!m.find()) return null
        val className = m.group(1) ?: return null
        val ifaceName = m.group(2) ?: return null
        val missingMethod = m.group(3) ?: return null

        val text = doc.text
        val tree = JsParser.parseFull(text, JsLexer.tokenize(text)) ?: return null
        var classNode = -1
        for (i in 1 until tree.nodeCount) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && className == tree.nodeName[i]) {
                classNode = i
                break
            }
        }
        if (classNode <= 0) return null
        var closeBraceIdx = -1
        for (idx in (tree.nodeEnd[classNode] - 1) downTo tree.nodeStart[classNode]) {
            if (text[idx] == '}') {
                closeBraceIdx = idx
                break
            }
        }
        if (closeBraceIdx == -1) return null

        val stub = "\n    $missingMethod(): void {\n        throw new Error(\"Method not implemented.\");\n    }\n"
        val insertPos = doc.toPosition(closeBraceIdx)
        val edit = TextEdit(LspRange(insertPos, insertPos), stub)
        return CodeAction(
            "Implement missing method '$missingMethod()' of interface '$ifaceName'",
            CodeActionKind.QUICKFIX,
            listOf(diag),
            true,
            WorkspaceEdit(mapOf(doc.uri to listOf(edit))),
            null,
            null
        )
    }

    private fun createAddMissingPropertiesAction(doc: TextSnapshot, diag: Diagnostic): CodeAction? {
        val msg = diag.message ?: return null
        val m = PAT_MISSING_PROP.matcher(msg)
        if (!m.find()) return null
        val missingProp = m.group(1) ?: return null
        val text = doc.text
        val startOff = doc.toOffset(diag.range.start)
        val lineEnd = text.indexOf('\n', maxOf(0, startOff)).let { if (it == -1) text.length else it }
        val openBrace = text.indexOf('{', maxOf(0, startOff))
        if (openBrace < 0 || openBrace > lineEnd + 200) return null

        val insertPos = doc.toPosition(openBrace + 1)
        val edit = TextEdit(LspRange(insertPos, insertPos), " $missingProp: undefined,")
        return CodeAction(
            "Add missing property '$missingProp'",
            CodeActionKind.QUICKFIX,
            listOf(diag),
            true,
            WorkspaceEdit(mapOf(doc.uri to listOf(edit))),
            null,
            null
        )
    }

    private fun extractQuotedName(msg: String?): String? {
        if (msg == null) return null
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) return msg.substring(q1 + 1, q2)
        }
        return null
    }

    companion object {
        private val PAT_IMPLEMENTS_IFACE = Pattern.compile(
            "Class '([^']+)' incorrectly implements interface '([^']+)'. Missing method: '([^']+)'"
        )
        private val PAT_MISSING_PROP = Pattern.compile("missing required property '([^']+)'")
    }
}
