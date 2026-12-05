package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.language.css.CssLexer
import com.cocode.vcode.ide.core.language.css.CssParser
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.CodeAction
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.util.Locale
import java.util.regex.Pattern

/**
 * Unified CSS/SCSS quick-fix provider: unknown property replacement, margin shorthand,
 * `@media` px-to-rem/em conversion, and empty ruleset deletion.
 */
class CssQuickFixProvider : LanguageQuickFixProvider {

    override val languageIds: Set<String> = setOf("css", "scss")

    override fun provideQuickFixes(
        snapshot: TextSnapshot,
        range: LspRange?,
        diagnostics: List<Diagnostic>,
        stringProvider: IdeStringProvider,
        token: CancellationToken?
    ): List<CodeAction> {
        val text = snapshot.text
        if (text.isEmpty()) return emptyList()
        val uri = snapshot.uri
        val actions = ArrayList<CodeAction>()

        for (diag in diagnostics) {
            if (token != null && token.isCancelled) break
            val code = diag.code ?: ""
            val dataMap = diag.data as? Map<*, *>
            if ((code == "CSS_UNKNOWN_PROPERTY" || code == "ProblemCode.CSS_UNKNOWN_PROPERTY") &&
                dataMap != null
            ) {
                val suggested = dataMap["suggestedProperty"] as? String
                if (!suggested.isNullOrEmpty() && diag.range != null) {
                    val title = stringProvider.format(
                        IdeStringProvider.KEY_QUICK_FIX_CHANGE_PROPERTY,
                        "Change to '%1\$s'",
                        suggested
                    )
                    val wsEdit = WorkspaceEdit(mapOf(uri to listOf(TextEdit(diag.range, suggested))))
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
            } else if ((code == "CSS_IMPORTANT_USAGE" || (diag.message ?: "").contains("!important")) &&
                diag.range != null
            ) {
                val startOff = snapshot.toOffset(diag.range.start)
                val endOff = snapshot.toOffset(diag.range.end)
                val lineStart = text.lastIndexOf('\n', (startOff - 1).coerceAtLeast(0)).let { if (startOff == 0 || it < 0) 0 else it + 1 }
                val lineEnd = text.indexOf('\n', startOff).let { if (it < 0) text.length else it }
                val impIdx = text.indexOf("!important", maxOf(lineStart, startOff))
                val impRange = if (impIdx in lineStart until lineEnd) {
                    val delStart = if (impIdx > lineStart && text[impIdx - 1] == ' ') impIdx - 1 else impIdx
                    snapshot.toRange(delStart, impIdx + "!important".length)
                } else if (startOff in 0 until endOff && endOff <= text.length && text.substring(startOff, endOff).contains("!important")) {
                    diag.range
                } else {
                    null
                }
                if (impRange != null) {
                    actions.add(
                        CodeAction(
                            "Remove '!important'",
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(TextEdit(impRange, "")))),
                            null,
                            null
                        )
                    )
                }
            } else if ((code == "CSS_DUPLICATE_PROPERTY" || code == "CSS_VAR_UNUSED" ||
                    (diag.message ?: "").contains("Duplicate property") ||
                    (diag.message ?: "").contains("Unused CSS custom property")) &&
                diag.range != null
            ) {
                val startOff = snapshot.toOffset(diag.range.start)
                val endOff = snapshot.toOffset(diag.range.end)
                if (startOff in 0..endOff && endOff <= text.length) {
                    val delRange = computeCssDeclarationRemovalRange(snapshot, text, startOff, endOff)
                    val title = if (code == "CSS_VAR_UNUSED" || (diag.message ?: "").contains("Unused CSS custom property")) {
                        "Remove unused CSS variable"
                    } else {
                        "Remove duplicate property"
                    }
                    actions.add(
                        CodeAction(
                            title,
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(TextEdit(delRange, "")))),
                            null,
                            null
                        )
                    )
                }
            } else if ((code == "CSS_MEDIA_PX_UNIT" || ((diag.message ?: "").contains("@media") && (diag.message ?: "").contains("px"))) &&
                diag.range != null
            ) {
                val startOff = snapshot.toOffset(diag.range.start)
                val endOff = snapshot.toOffset(diag.range.end)
                if (startOff in 0 until endOff && endOff <= text.length) {
                    val slice = text.substring(startOff, endOff)
                    val m = PAT_PX_UNIT.matcher(slice)
                    if (m.find()) {
                        val pxVal = m.group(1)?.toDoubleOrNull()
                        if (pxVal != null) {
                            val remVal = pxVal / 16.0
                            val remStr = formatMediaVal(remVal) + "rem"
                            val emStr = formatMediaVal(remVal) + "em"
                            val pxRange = snapshot.toRange(startOff + m.start(), startOff + m.end())
                            actions.add(
                                CodeAction(
                                    "Convert breakpoint to '$remStr'",
                                    CodeActionKind.QUICKFIX,
                                    listOf(diag),
                                    true,
                                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(pxRange, remStr)))),
                                    null,
                                    null
                                )
                            )
                            actions.add(
                                CodeAction(
                                    "Convert breakpoint to '$emStr'",
                                    CodeActionKind.QUICKFIX,
                                    listOf(diag),
                                    true,
                                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(pxRange, emStr)))),
                                    null,
                                    null
                                )
                            )
                        }
                    }
                }
            }
        }

        if (range?.start != null) {
            val cursorOffset = snapshot.toOffset(range.start)
            if (cursorOffset in 0..text.length) {
                addMarginAutoShorthandActions(snapshot, cursorOffset, actions)
                addMediaQueryUnitConversionActions(snapshot, cursorOffset, actions)
                addEmptyRuleDeleteActions(snapshot, cursorOffset, actions)
            }
        }

        return actions
    }

    private fun addMarginAutoShorthandActions(
        doc: TextSnapshot,
        cursorOffset: Int,
        actions: MutableList<CodeAction>
    ) {
        val text = doc.text
        val uri = doc.uri
        var blockStart = -1
        var depth = 0
        for (i in (cursorOffset.coerceAtMost(text.length) - 1) downTo 0) {
            when (text[i]) {
                '}' -> depth++
                '{' -> {
                    if (depth == 0) {
                        blockStart = i
                        break
                    }
                    depth--
                }
            }
        }
        if (blockStart == -1) return
        var blockEnd = -1
        var fwdDepth = 0
        for (i in (blockStart + 1) until text.length) {
            when (text[i]) {
                '{' -> fwdDepth++
                '}' -> {
                    if (fwdDepth == 0) {
                        blockEnd = i
                        break
                    }
                    fwdDepth--
                }
            }
        }
        if (blockEnd == -1) return

        val blockContent = text.substring(blockStart, blockEnd)
        val mlMatcher = PAT_MARGIN_LEFT_AUTO.matcher(blockContent)
        val mrMatcher = PAT_MARGIN_RIGHT_AUTO.matcher(blockContent)
        if (mlMatcher.find() && mrMatcher.find()) {
            val mlStart = blockStart + mlMatcher.start()
            val mlEnd = blockStart + mlMatcher.end()
            val mrStart = blockStart + mrMatcher.start()
            val mrEnd = blockStart + mrMatcher.end()

            val firstStart = minOf(mlStart, mrStart)
            val firstEnd = if (firstStart == mlStart) mlEnd else mrEnd
            val secondStart = maxOf(mlStart, mrStart)
            val secondEnd = if (secondStart == mlStart) mlEnd else mrEnd

            var deleteStart = secondStart
            var deleteEnd = secondEnd
            var lineStart = secondStart
            while (lineStart > 0 && text[lineStart - 1] != '\n') lineStart--
            var lineEnd = secondEnd
            while (lineEnd < text.length && text[lineEnd] != '\n') lineEnd++
            val lineEndWithNewline = if (lineEnd < text.length && text[lineEnd] == '\n') lineEnd + 1 else lineEnd

            if (text.substring(lineStart, secondStart).trim().isEmpty() &&
                text.substring(secondEnd, lineEnd).trim().isEmpty()
            ) {
                deleteStart = lineStart
                deleteEnd = lineEndWithNewline
            } else {
                while (deleteEnd < text.length && Character.isWhitespace(text[deleteEnd]) && text[deleteEnd] != '\n') {
                    deleteEnd++
                }
            }

            val edit = WorkspaceEdit()
            edit.addEdit(uri, TextEdit(doc.toRange(firstStart, firstEnd), "margin: 0 auto;"))
            edit.addEdit(uri, TextEdit(doc.toRange(deleteStart, deleteEnd), ""))
            actions.add(CodeAction("Replace with 'margin: 0 auto;' shorthand", CodeActionKind.QUICKFIX, edit))
        }
    }

    private fun addMediaQueryUnitConversionActions(
        doc: TextSnapshot,
        cursorOffset: Int,
        actions: MutableList<CodeAction>
    ) {
        val text = doc.text
        val uri = doc.uri
        var lineStart = text.lastIndexOf('\n', cursorOffset)
        lineStart = if (lineStart == -1) 0 else lineStart + 1
        var lineEnd = text.indexOf('\n', cursorOffset)
        if (lineEnd == -1) lineEnd = text.length

        val line = text.substring(lineStart, lineEnd)
        if (!line.contains("@media") || !line.contains("px")) return

        val m = PAT_PX_UNIT.matcher(line)
        while (m.find()) {
            val matchStart = lineStart + m.start()
            val matchEnd = lineStart + m.end()
            val pxVal = m.group(1)?.toDoubleOrNull() ?: continue
            val remVal = pxVal / 16.0
            val remStr = formatMediaVal(remVal) + "rem"
            val emStr = formatMediaVal(remVal) + "em"
            val range = doc.toRange(matchStart, matchEnd)

            actions.add(
                CodeAction(
                    "Convert breakpoint to '$remStr'",
                    CodeActionKind.QUICKFIX,
                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(range, remStr))))
                )
            )
            actions.add(
                CodeAction(
                    "Convert breakpoint to '$emStr'",
                    CodeActionKind.QUICKFIX,
                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(range, emStr))))
                )
            )
        }
    }

    private fun addEmptyRuleDeleteActions(
        doc: TextSnapshot,
        cursorOffset: Int,
        actions: MutableList<CodeAction>
    ) {
        val text = doc.text
        val uri = doc.uri
        val tree = CssParser.parse(CssLexer.tokenize(text), text)
        for (i in 1 until tree.nodeCount) {
            if (tree.nodeType[i] == CssSyntaxTree.N_RULE) {
                val start = tree.nodeStart[i]
                val end = tree.nodeEnd[i]
                if (cursorOffset in start..end) {
                    var hasDecl = false
                    var child = tree.nodeChild[i]
                    while (child != 0) {
                        if (tree.nodeType[child] == CssSyntaxTree.N_DECLARATION) {
                            hasDecl = true
                            break
                        }
                        child = tree.nodeSibling[child]
                    }
                    if (!hasDecl) {
                        var delEnd = end
                        if (delEnd < text.length && text[delEnd] == '\n') delEnd++
                        actions.add(
                            CodeAction(
                                "Remove empty rule block",
                                CodeActionKind.QUICKFIX,
                                WorkspaceEdit(mapOf(uri to listOf(TextEdit(doc.toRange(start, delEnd), ""))))
                            )
                        )
                        break
                    }
                }
            }
        }
    }

    private fun computeCssDeclarationRemovalRange(
        doc: TextSnapshot,
        text: String,
        startOff: Int,
        endOff: Int
    ): LspRange {
        val lineStart = text.lastIndexOf('\n', (startOff - 1).coerceAtLeast(0)).let { if (startOff == 0 || it < 0) 0 else it + 1 }
        val lineEnd = text.indexOf('\n', endOff).let { if (it < 0) text.length else it }
        // Find end of the CSS declaration (up to ';' or '}' on the same rule)
        var declEnd = endOff
        while (declEnd < text.length && text[declEnd] != ';' && text[declEnd] != '}' && text[declEnd] != '\n') {
            declEnd++
        }
        if (declEnd < text.length && text[declEnd] == ';') declEnd++
        val beforeBlank = text.substring(lineStart, startOff).isBlank()
        val afterBlank = text.substring(declEnd, lineEnd).isBlank()
        if (beforeBlank && afterBlank) {
            val endWithNl = if (lineEnd < text.length && text[lineEnd] == '\n') lineEnd + 1 else lineEnd
            return doc.toRange(lineStart, endWithNl)
        }
        var delStart = startOff
        while (delStart > lineStart && (text[delStart - 1] == ' ' || text[delStart - 1] == '\t')) delStart--
        return doc.toRange(delStart, declEnd)
    }

    private fun formatMediaVal(valNum: Double): String {
        if (valNum == kotlin.math.floor(valNum)) {
            return valNum.toInt().toString()
        }
        return String.format(Locale.US, "%.3f", valNum).replace(Regex("0+$"), "").replace(Regex("\\.$"), "")
    }

    companion object {
        private val PAT_MARGIN_LEFT_AUTO = Pattern.compile("""(?i)(margin-left\s*:\s*auto\s*;?)""")
        private val PAT_MARGIN_RIGHT_AUTO = Pattern.compile("""(?i)(margin-right\s*:\s*auto\s*;?)""")
        private val PAT_PX_UNIT = Pattern.compile("""(\d+(?:\.\d+)?)\s*px\b""")
    }
}
