package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.CodeAction
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.service.TextSnapshot

/**
 * Unified JSON/JSONC quick-fix provider: missing required `package.json` properties,
 * trailing comma removal, single/unquoted key normalization, and duplicate key removal.
 */
class JsonQuickFixProvider : LanguageQuickFixProvider {

    override val languageIds: Set<String> = setOf("json", "jsonc")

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
            val msg = diag.message ?: ""
            val code = diag.code ?: ""

            // 1. Missing required schema properties in package.json
            if (msg.contains("Missing required property", ignoreCase = true)) {
                val propName = extractQuotedName(msg)
                val braceIdx = text.indexOf('{')
                if (braceIdx >= 0) {
                    val insertText = when (propName) {
                        "name" -> "\n  \"name\": \"my-package\","
                        "version" -> "\n  \"version\": \"1.0.0\","
                        else -> "\n  \"$propName\": \"\","
                    }
                    val insPos = snapshot.toPosition(braceIdx + 1)
                    val wsEdit = WorkspaceEdit(mapOf(uri to listOf(TextEdit(LspRange(insPos, insPos), insertText))))
                    actions.add(
                        CodeAction(
                            "Add missing required property '$propName'",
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

            // 2. Remove illegal trailing comma
            if (msg.lowercase().contains("trailing comma") && diag.range?.start != null) {
                val startOffset = snapshot.toOffset(diag.range.start)
                val endOffset = snapshot.toOffset(diag.range.end)
                if (startOffset in 0 until text.length) {
                    var commaIdx = -1
                    for (k in startOffset..minOf(text.length - 1, endOffset)) {
                        if (text[k] == ',') {
                            commaIdx = k
                            break
                        }
                    }
                    if (commaIdx == -1) {
                        for (k in maxOf(0, startOffset - 2)..minOf(text.length - 1, startOffset + 2)) {
                            if (text[k] == ',') {
                                commaIdx = k
                                break
                            }
                        }
                    }
                    if (commaIdx >= 0) {
                        var delEnd = commaIdx + 1
                        while (delEnd < text.length && (text[delEnd] == ' ' || text[delEnd] == '\t')) {
                            delEnd++
                        }
                        val wsEdit = WorkspaceEdit(mapOf(uri to listOf(TextEdit(snapshot.toRange(commaIdx, delEnd), ""))))
                        actions.add(
                            CodeAction(
                                "Remove trailing comma",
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
            }

            // 3. Convert single quotes or unquoted keys to valid double quotes
            if ((msg.contains("double quotes") || msg.contains("Strings must use double quotes")) &&
                diag.range != null
            ) {
                val startOffset = snapshot.toOffset(diag.range.start)
                val endOffset = snapshot.toOffset(diag.range.end)
                if (startOffset >= 0 && endOffset > startOffset && endOffset <= text.length) {
                    val target = text.substring(startOffset, endOffset)
                    if (target.startsWith("'") && target.endsWith("'") && target.length >= 2) {
                        val inner = target.substring(1, target.length - 1)
                        val converted = "\"" + inner.replace("\"", "\\\"") + "\""
                        val wsEdit = WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, converted))))
                        actions.add(
                            CodeAction(
                                "Convert single quotes to valid double quotes",
                                CodeActionKind.QUICKFIX,
                                listOf(diag),
                                true,
                                wsEdit,
                                null,
                                null
                            )
                        )
                    } else if (!target.startsWith("\"")) {
                        val converted = "\"$target\""
                        val wsEdit = WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, converted))))
                        actions.add(
                            CodeAction(
                                "Enclose key in double quotes",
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
            }

            // 4. Remove duplicate key
            if ((code == "JSON_DUPLICATE_KEY" || msg.contains("Duplicate object key")) &&
                diag.range != null
            ) {
                val keyName = ((diag.data as? Map<*, *>)?.get("key") as? String)?.takeIf { it.isNotEmpty() }
                    ?: extractQuotedName(msg)
                val title = if (keyName.isNotEmpty()) {
                    stringProvider.format(
                        IdeStringProvider.KEY_QUICK_FIX_REMOVE_DUPLICATE_KEY,
                        "Remove duplicate key '%1\$s'",
                        keyName
                    )
                } else {
                    "Remove duplicate key"
                }
                val startOffset = snapshot.toOffset(diag.range.start)
                val editRange = if (startOffset >= 0 && msg.contains("Duplicate object key")) {
                    var lineStart = text.lastIndexOf('\n', startOffset)
                    lineStart = if (lineStart == -1) 0 else lineStart + 1
                    var lineEnd = text.indexOf('\n', startOffset)
                    lineEnd = if (lineEnd == -1) text.length else lineEnd + 1
                    snapshot.toRange(lineStart, lineEnd)
                } else {
                    diag.range
                }
                val wsEdit = WorkspaceEdit(mapOf(uri to listOf(TextEdit(editRange, ""))))
                actions.add(
                    CodeAction(
                        title,
                        CodeActionKind.QUICKFIX,
                        listOf(diag),
                        true,
                        wsEdit,
                        null,
                        null
                    )
                )
            }

            // 5. Remove disallowed comments in JSON
            if ((code == "JSON_COMMENTS_DISALLOWED" || msg.contains("Comments are not allowed", ignoreCase = true)) &&
                diag.range != null
            ) {
                val startOff = snapshot.toOffset(diag.range.start)
                val endOff = snapshot.toOffset(diag.range.end)
                if (startOff in 0 until endOff && endOff <= text.length) {
                    val lineStart = text.lastIndexOf('\n', (startOff - 1).coerceAtLeast(0)).let { if (startOff == 0 || it < 0) 0 else it + 1 }
                    val lineEnd = text.indexOf('\n', endOff).let { if (it < 0) text.length else it + 1 }
                    val beforeOnLine = text.substring(lineStart, startOff).trim()
                    val afterOnLine = text.substring(endOff, if (lineEnd > lineStart && text[lineEnd - 1] == '\n') lineEnd - 1 else lineEnd).trim()
                    val editRange = if (beforeOnLine.isEmpty() && afterOnLine.isEmpty()) {
                        snapshot.toRange(lineStart, lineEnd)
                    } else {
                        diag.range
                    }
                    actions.add(
                        CodeAction(
                            "Remove comment",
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
        return actions
    }

    private fun extractQuotedName(msg: String): String {
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) return msg.substring(q1 + 1, q2)
        }
        val dq1 = msg.indexOf('"')
        if (dq1 >= 0) {
            val dq2 = msg.indexOf('"', dq1 + 1)
            if (dq2 > dq1) return msg.substring(dq1 + 1, dq2)
        }
        return ""
    }
}
