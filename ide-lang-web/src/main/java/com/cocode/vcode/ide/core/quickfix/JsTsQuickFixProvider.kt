package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream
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
                        val insertOffset = findImportInsertOffset(text)
                        val pos = snapshot.toPosition(insertOffset)
                        val edit = TextEdit(
                            LspRange(pos, pos),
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

                // 4. Unused declarations (variable, function, class, method, property, TS type)
                code == ProblemCode.JS_UNUSED_FUNCTION.name ||
                    code == ProblemCode.JS_UNUSED_CLASS.name ||
                    code == ProblemCode.JS_UNUSED_METHOD.name ||
                    code == ProblemCode.JS_UNUSED_PROPERTY.name ||
                    code == ProblemCode.TS_UNUSED_TYPE.name ||
                    code == ProblemCode.JS_UNUSED_VARIABLE.name ||
                    msg.contains("is declared but never used") -> {
                    if (diag.range != null) {
                        val symName = (data?.get("name") as? String)?.takeIf { it.isNotEmpty() }
                            ?: extractQuotedName(msg) ?: ""
                        val symKind = data?.get("symbolKind") as? String
                        val isExported = (data?.get("isExported") as? Boolean) == true
                        val isDestructured = (data?.get("isDestructured") as? Boolean) == true
                        val removeTitle = buildUnusedRemovalTitle(code, symKind, symName)
                        val delEdit = computeUnusedDeclRemovalEdit(snapshot, diag, data)
                        actions.add(
                            CodeAction(
                                removeTitle,
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                false,
                                WorkspaceEdit(mapOf(uri to listOf(delEdit))),
                                null,
                                null
                            )
                        )
                        if (symName.isNotEmpty() && !symName.startsWith("_") && !symName.startsWith("#_") && !isExported &&
                            (code == ProblemCode.JS_UNUSED_VARIABLE.name || code == ProblemCode.JS_UNUSED_FUNCTION.name || msg.contains("is declared but never used"))
                        ) {
                            val replacement = if (isDestructured && isShorthandDestructure(text, snapshot.toOffset(diag.range.start))) {
                                "$symName: _$symName"
                            } else {
                                "_$symName"
                            }
                            actions.add(
                                CodeAction(
                                    "Prefix '$symName' with '_'",
                                    CodeActionKind.QUICKFIX,
                                    listOf(diag),
                                    false,
                                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, replacement)))),
                                    null,
                                    null
                                )
                            )
                        }
                    }
                }

                // 5. Duplicate object key -> Delete key + comma cleanly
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
                    val edit = computeCommaSeparatedRemovalEdit(snapshot, diag.range)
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

                // 6. Unreachable code -> Delete (and clean whole line if alone on line)
                code == "JS_UNREACHABLE_CODE" && diag.range != null -> {
                    val s = snapshot.toOffset(diag.range.start)
                    val e = snapshot.toOffset(diag.range.end)
                    val delEdit = if (s in 0..e && e <= text.length) {
                        expandFullLineIfAlone(snapshot, s, e)
                    } else {
                        TextEdit(diag.range, "")
                    }
                    actions.add(
                        CodeAction(
                            "Remove unreachable code",
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(delEdit))),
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

                // 8. Reassignment to const -> change declaration keyword 'const' to 'let' via lexer tokens
                code == "JS_CONST_REASSIGNMENT" && diag.range != null -> {
                    val startOff = snapshot.toOffset(diag.range.start)
                    val endOff = snapshot.toOffset(diag.range.end)
                    val varName = if (startOff in 0 until endOff && endOff <= text.length) {
                        text.substring(startOff, endOff).trim()
                    } else {
                        ""
                    }
                    if (varName.isNotEmpty() && varName.all { it.isLetterOrDigit() || it == '_' || it == '$' }) {
                        val constRange = findConstKeywordRangeForVar(snapshot, varName, startOff)
                        if (constRange != null) {
                            actions.add(
                                CodeAction(
                                    "Change 'const' to 'let' for '$varName'",
                                    CodeActionKind.QUICKFIX,
                                    listOf(diag),
                                    true,
                                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(constRange, "let")))),
                                    null,
                                    null
                                )
                            )
                        }
                    }
                }

                // 9. Console statement -> remove full multi-line statement/line
                code == "JS_CONSOLE_STATEMENT" && diag.range != null -> {
                    val startOff = snapshot.toOffset(diag.range.start)
                    val endOff = snapshot.toOffset(diag.range.end)
                    if (startOff in 0..endOff && endOff <= text.length) {
                        val stmtEnd = findBalancedCallStatementEnd(text, startOff, endOff)
                        val delEdit = expandFullLineIfAlone(snapshot, startOff, stmtEnd)
                        actions.add(
                            CodeAction(
                                "Remove console statement",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                WorkspaceEdit(mapOf(uri to listOf(delEdit))),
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
                                    val header = text.substring(tree.nodeStart[k], bodyStart)
                                    val parenOpen = text.indexOf('(', tree.nodeStart[k])
                                    if (parenOpen in 1 until bodyStart && !header.contains("function*")) {
                                        val isAsync = Regex("""\basync\b""").containsMatchIn(text.substring(tree.nodeStart[k], parenOpen))
                                        val paramsAndRet = text.substring(parenOpen, bodyStart).trim()
                                        val bodyText = text.substring(bodyStart, tree.nodeEnd[k])
                                        val asyncPrefix = if (isAsync) "async " else ""
                                        val replacement = "const $fnName = $asyncPrefix$paramsAndRet => $bodyText"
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
                val startOff = doc.toOffset(LspPosition(sLine, sCol))
                val endOff = doc.toOffset(LspPosition(eLine, eCol))
                if (startOff >= 0 && endOff >= startOff) {
                    return expandFullLineIfAlone(doc, startOff, endOff)
                }
            }
        }

        val startOff = doc.toOffset(diag.range.start)
        val endOff = doc.toOffset(diag.range.end)
        if (startOff in 0 until endOff && endOff <= text.length) {
            // Check if this is the sole named import inside `{ unused }` with a default import before it:
            // e.g. `import def, { unused } from './x'` -> `import def from './x'`
            var braceL = startOff - 1
            while (braceL >= 0 && text[braceL].isWhitespace()) braceL--
            var braceR = endOff
            while (braceR < text.length && text[braceR].isWhitespace()) braceR++
            if (braceL >= 0 && text[braceL] == '{' && braceR < text.length && text[braceR] == '}') {
                var commaBeforeBrace = braceL - 1
                while (commaBeforeBrace >= 0 && text[commaBeforeBrace].isWhitespace()) commaBeforeBrace--
                if (commaBeforeBrace >= 0 && text[commaBeforeBrace] == ',') {
                    return TextEdit(doc.toRange(commaBeforeBrace, braceR + 1), "")
                }
            }
            return computeCommaSeparatedRemovalEdit(doc, diag.range)
        }
        return TextEdit(diag.range, "")
    }

    private fun buildUnusedRemovalTitle(code: String, symKind: String?, symName: String): String {
        val suffix = if (symName.isNotEmpty()) " '$symName'" else ""
        return when (code) {
            ProblemCode.JS_UNUSED_FUNCTION.name -> "Remove unused function$suffix"
            ProblemCode.JS_UNUSED_CLASS.name -> "Remove unused class$suffix"
            ProblemCode.JS_UNUSED_METHOD.name -> when (symKind) {
                "static_method" -> "Remove unused static method$suffix"
                "getter" -> "Remove unused getter$suffix"
                "setter" -> "Remove unused setter$suffix"
                else -> "Remove unused method$suffix"
            }
            ProblemCode.JS_UNUSED_PROPERTY.name -> when (symKind) {
                "static_property" -> "Remove unused static property$suffix"
                "this_property" -> "Remove unused property assignment 'this.$symName'"
                else -> "Remove unused property$suffix"
            }
            ProblemCode.TS_UNUSED_TYPE.name -> when (symKind) {
                "interface" -> "Remove unused interface$suffix"
                "enum" -> "Remove unused enum$suffix"
                else -> "Remove unused type$suffix"
            }
            else -> "Remove unused variable$suffix"
        }
    }

    private fun computeUnusedDeclRemovalEdit(
        doc: TextSnapshot,
        diag: Diagnostic,
        data: Map<*, *>?
    ): TextEdit {
        val text = doc.text
        val isDestructured = (data?.get("isDestructured") as? Boolean) == true
        val isParameter = (data?.get("isParameter") as? Boolean) == true
        val isMultiDecl = (data?.get("isMultiDeclarator") as? Boolean) == true
        val declStart = (data?.get("declStartOffset") as? Number)?.toInt()
        val declEnd = (data?.get("declEndOffset") as? Number)?.toInt()

        if (isDestructured || isParameter) {
            val baseRange = if (declStart != null && declEnd != null && declStart in 0..declEnd && declEnd <= text.length) {
                doc.toRange(declStart, declEnd)
            } else {
                diag.range
            }
            return computeCommaSeparatedRemovalEdit(doc, baseRange)
        }

        if (isMultiDecl && declStart != null && declEnd != null && declStart in 0..declEnd && declEnd <= text.length) {
            return computeCommaSeparatedRemovalEdit(doc, doc.toRange(declStart, declEnd))
        }

        if (declStart != null && declEnd != null && declStart in 0..declEnd && declEnd <= text.length) {
            return expandFullLineIfAlone(doc, declStart, declEnd)
        }

        return computeCommaSeparatedRemovalEdit(doc, diag.range)
    }

    private fun computeCommaSeparatedRemovalEdit(doc: TextSnapshot, range: LspRange): TextEdit {
        val text = doc.text
        val startOff = doc.toOffset(range.start)
        val endOff = doc.toOffset(range.end)
        if (startOff !in 0 until endOff || endOff > text.length) return TextEdit(range, "")

        var after = endOff
        while (after < text.length && (text[after] == ' ' || text[after] == '\t')) after++
        if (after < text.length && text[after] == ',') {
            after++
            while (after < text.length && (text[after] == ' ' || text[after] == '\t')) after++
            if (after < text.length && text[after] == '\n') {
                val ls = text.lastIndexOf('\n', (startOff - 1).coerceAtLeast(0)).let { if (startOff == 0 || it < 0) 0 else it + 1 }
                if (text.substring(ls, startOff).isBlank()) {
                    return TextEdit(doc.toRange(ls, after + 1), "")
                }
            }
            return TextEdit(doc.toRange(startOff, after), "")
        }

        var before = startOff - 1
        while (before >= 0 && (text[before] == ' ' || text[before] == '\t' || text[before] == '\n' || text[before] == '\r')) before--
        if (before >= 0 && text[before] == ',') {
            return TextEdit(doc.toRange(before, endOff), "")
        }

        return expandFullLineIfAlone(doc, startOff, endOff)
    }

    private fun expandFullLineIfAlone(doc: TextSnapshot, startOff: Int, endOff: Int): TextEdit {
        val text = doc.text
        val ls = text.lastIndexOf('\n', (startOff - 1).coerceAtLeast(0)).let { if (startOff == 0 || it < 0) 0 else it + 1 }
        val le = text.indexOf('\n', endOff).let { if (it < 0) text.length else it }
        val beforeBlank = text.substring(ls, startOff).isBlank()
        val afterBlank = text.substring(endOff, le).isBlank()
        if (beforeBlank && afterBlank) {
            val endWithNl = if (le < text.length && text[le] == '\n') le + 1 else le
            return TextEdit(doc.toRange(ls, endWithNl), "")
        }
        var delEnd = endOff
        while (delEnd < text.length && (text[delEnd] == ' ' || text[delEnd] == '\t')) delEnd++
        return TextEdit(doc.toRange(startOff, delEnd), "")
    }

    private fun isShorthandDestructure(text: String, nameStart: Int): Boolean {
        if (nameStart <= 0 || nameStart > text.length) return false
        var b = nameStart - 1
        while (b >= 0 && text[b].isWhitespace()) b--
        return b >= 0 && text[b] != ':'
    }

    private fun findImportInsertOffset(text: String): Int {
        var pos = 0
        val len = text.length
        if (text.startsWith("#!")) {
            val nl = text.indexOf('\n')
            pos = if (nl >= 0) nl + 1 else len
        }
        while (pos < len) {
            while (pos < len && (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\r' || text[pos] == '\n')) pos++
            if (text.startsWith("//", pos)) {
                val nl = text.indexOf('\n', pos)
                pos = if (nl >= 0) nl + 1 else len
            } else if (text.startsWith("/*", pos)) {
                val end = text.indexOf("*/", pos + 2)
                pos = if (end >= 0) end + 2 else len
            } else if (text.startsWith("'use strict'", pos) || text.startsWith("\"use strict\"", pos)) {
                val nl = text.indexOf('\n', pos)
                pos = if (nl >= 0) nl + 1 else len
            } else if (text.startsWith("import", pos) && pos + 6 < len && (text[pos + 6].isWhitespace() || text[pos + 6] == '{' || text[pos + 6] == '*')) {
                val nl = text.indexOf('\n', pos)
                pos = if (nl >= 0) nl + 1 else len
            } else {
                break
            }
        }
        return pos.coerceIn(0, len)
    }

    private fun findConstKeywordRangeForVar(doc: TextSnapshot, varName: String, beforeOffset: Int): LspRange? {
        val text = doc.text
        val stream = JsLexer.tokenize(text) ?: return null
        val len = minOf(text.length, stream.length, beforeOffset.coerceIn(0, text.length))
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        val types = ArrayList<Byte>()
        var i = 0
        while (i < len) {
            val tp = stream.types[i]
            if (tp == TokenStream.TK_WHITESPACE || tp == TokenStream.TK_COMMENT) {
                i++
                continue
            }
            val s = stream.tokenStart[i].coerceIn(0, len)
            var e = i + 1
            while (e < len && stream.types[e] == tp && stream.tokenStart[e] == s) e++
            starts.add(s)
            ends.add(e.coerceAtMost(len))
            types.add(tp)
            i = e
        }
        var lastConstIdx = -1
        for (idx in starts.indices) {
            if (types[idx] == TokenStream.TK_KEYWORD && text.substring(starts[idx], ends[idx]) == "const") {
                if (idx + 1 < starts.size && text.substring(starts[idx + 1], ends[idx + 1]) == varName) {
                    lastConstIdx = idx
                } else if (idx + 1 < starts.size && text.substring(starts[idx + 1], ends[idx + 1]) == "{") {
                    var j = idx + 2
                    var depth = 1
                    while (j < starts.size && depth > 0) {
                        val js = text.substring(starts[j], ends[j])
                        if (js == "{") depth++
                        else if (js == "}") depth--
                        else if (js == varName) {
                            lastConstIdx = idx
                            break
                        }
                        j++
                    }
                }
            }
        }
        if (lastConstIdx < 0) return null
        return doc.toRange(starts[lastConstIdx], ends[lastConstIdx])
    }

    private fun findBalancedCallStatementEnd(text: String, startOff: Int, fallbackEnd: Int): Int {
        val openParen = text.indexOf('(', startOff)
        if (openParen < 0) return fallbackEnd
        var depth = 0
        var inSingle = false
        var inDouble = false
        var inBacktick = false
        var i = openParen
        while (i < text.length) {
            val c = text[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (!inDouble && !inBacktick && c == '\'') inSingle = !inSingle
            else if (!inSingle && !inBacktick && c == '"') inDouble = !inDouble
            else if (!inSingle && !inDouble && c == '`') inBacktick = !inBacktick
            else if (!inSingle && !inDouble && !inBacktick) {
                if (c == '(') depth++
                else if (c == ')') {
                    depth--
                    if (depth == 0) {
                        var end = i + 1
                        while (end < text.length && (text[end] == ' ' || text[end] == '\t')) end++
                        if (end < text.length && text[end] == ';') end++
                        return end
                    }
                }
            }
            i++
        }
        return fallbackEnd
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
        val eqIdx = text.indexOf('=', maxOf(0, startOff))
        val searchFrom = if (eqIdx >= 0) eqIdx + 1 else maxOf(0, startOff)
        val lineEnd = text.indexOf('\n', searchFrom).let { if (it == -1) text.length else it }
        val openBrace = text.indexOf('{', searchFrom)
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
