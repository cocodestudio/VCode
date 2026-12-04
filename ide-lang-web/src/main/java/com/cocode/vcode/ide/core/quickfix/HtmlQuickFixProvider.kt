package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.CodeAction
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.ResourceOperation
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.io.File
import java.util.Locale

/**
 * Unified HTML quick-fix provider: native HTML fixes (`alt`, `button type`, `meta charset`,
 * `rel="noopener noreferrer"`, unclosed tags, `CreateFolder`+`CreateFile` for missing linked files)
 * plus coordinate-safe delegation into embedded `<style>`, `<script>`, and `<script type="application/json">`
 * regions using their actual projected virtual [TextSnapshot]s.
 */
class HtmlQuickFixProvider(
    private val cssProvider: CssQuickFixProvider = CssQuickFixProvider(),
    private val jsTsProvider: JsTsQuickFixProvider = JsTsQuickFixProvider(),
    private val jsonProvider: JsonQuickFixProvider = JsonQuickFixProvider()
) : LanguageQuickFixProvider {

    override val languageIds: Set<String> = setOf("html")

    override fun provideQuickFixes(
        snapshot: TextSnapshot,
        range: LspRange?,
        diagnostics: List<Diagnostic>,
        stringProvider: IdeStringProvider,
        token: CancellationToken?
    ): List<CodeAction> {
        val text = snapshot.text
        if (text.isEmpty()) return emptyList()
        val hostUri = snapshot.hostUri
        val actions = ArrayList<CodeAction>()

        val regions = HtmlEmbeddedProjector.findEmbeddedRegions(text)
        if (regions.isNotEmpty()) {
            delegateEmbeddedRegions(snapshot, regions, range, diagnostics, stringProvider, token, actions)
        }

        for (diag in diagnostics) {
            if (token != null && token.isCancelled) break
            addNativeHtmlFixes(snapshot, hostUri, diag, stringProvider, actions)
        }

        return actions
    }

    private fun delegateEmbeddedRegions(
        hostSnapshot: TextSnapshot,
        regions: List<HtmlEmbeddedProjector.EmbeddedRegion>,
        range: LspRange?,
        diagnostics: List<Diagnostic>,
        stringProvider: IdeStringProvider,
        token: CancellationToken?,
        out: MutableList<CodeAction>
    ) {
        val hostUri = hostSnapshot.hostUri
        val cssDiags = ArrayList<Diagnostic>()
        val classicJsDiags = ArrayList<Diagnostic>()
        val moduleJsDiags = HashMap<HtmlEmbeddedProjector.EmbeddedRegion, MutableList<Diagnostic>>()
        val jsonDiags = HashMap<HtmlEmbeddedProjector.EmbeddedRegion, MutableList<Diagnostic>>()

        for (diag in diagnostics) {
            val start = diag.range?.start ?: continue
            val off = hostSnapshot.toOffset(start)
            val reg = HtmlEmbeddedProjector.getRegionAt(regions, off) ?: continue
            when (reg.type) {
                HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS -> cssDiags.add(diag)
                HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS -> {
                    if (reg.isModule) {
                        moduleJsDiags.getOrPut(reg) { ArrayList() }.add(diag)
                    } else {
                        classicJsDiags.add(diag)
                    }
                }
                HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JSON -> {
                    jsonDiags.getOrPut(reg) { ArrayList() }.add(diag)
                }
            }
        }

        val cursorRegion = range?.start?.let { HtmlEmbeddedProjector.getRegionAt(regions, hostSnapshot.toOffset(it)) }

        if (cssDiags.isNotEmpty() || cursorRegion?.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
            val vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(hostSnapshot, regions)
            if (vCss != null) {
                val subActions = cssProvider.provideQuickFixes(vCss, range, cssDiags, stringProvider, token)
                for (a in subActions) out.add(remapActionToHost(a, vCss.uri, hostUri))
            }
        }

        if (classicJsDiags.isNotEmpty() ||
            (cursorRegion?.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && !cursorRegion.isModule)
        ) {
            val vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(hostSnapshot, regions)
            if (vJs != null) {
                val subActions = jsTsProvider.provideQuickFixes(vJs, range, classicJsDiags, stringProvider, token)
                for (a in subActions) out.add(remapActionToHost(a, vJs.uri, hostUri))
            }
        }

        val modRegionsToRun = LinkedHashSet<HtmlEmbeddedProjector.EmbeddedRegion>(moduleJsDiags.keys)
        if (cursorRegion != null && cursorRegion.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && cursorRegion.isModule) {
            modRegionsToRun.add(cursorRegion)
        }
        for (modReg in modRegionsToRun) {
            val vMod = HtmlEmbeddedProjector.createVirtualJsSnapshot(hostSnapshot, regions, modReg) ?: continue
            val subActions = jsTsProvider.provideQuickFixes(
                vMod, range, moduleJsDiags[modReg].orEmpty(), stringProvider, token
            )
            for (a in subActions) out.add(remapActionToHost(a, vMod.uri, hostUri))
        }

        val jsonRegionsToRun = LinkedHashSet<HtmlEmbeddedProjector.EmbeddedRegion>(jsonDiags.keys)
        if (cursorRegion != null && cursorRegion.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JSON) {
            jsonRegionsToRun.add(cursorRegion)
        }
        for (jsonReg in jsonRegionsToRun) {
            val vJson = HtmlEmbeddedProjector.createVirtualJsonSnapshot(hostSnapshot, jsonReg) ?: continue
            val subActions = jsonProvider.provideQuickFixes(
                vJson, range, jsonDiags[jsonReg].orEmpty(), stringProvider, token
            )
            for (a in subActions) out.add(remapActionToHost(a, vJson.uri, hostUri))
        }
    }

    private fun remapActionToHost(action: CodeAction, virtualUri: String, hostUri: String): CodeAction {
        val edit = action.edit ?: return action
        if (!edit.changes.containsKey(virtualUri)) return action
        val remappedChanges = HashMap<String, List<TextEdit>>(edit.changes.size)
        for ((k, v) in edit.changes) {
            val targetKey = if (k == virtualUri) hostUri else k
            val existing = remappedChanges[targetKey]
            if (existing == null) {
                remappedChanges[targetKey] = v
            } else {
                remappedChanges[targetKey] = existing + v
            }
        }
        val remappedEdit = WorkspaceEdit(remappedChanges, edit.resourceOperations)
        return CodeAction(
            action.title,
            action.kind,
            action.diagnostics,
            action.isPreferred,
            remappedEdit,
            action.command,
            action.data
        )
    }

    private fun addNativeHtmlFixes(
        doc: TextSnapshot,
        uri: String,
        diag: Diagnostic,
        stringProvider: IdeStringProvider,
        actions: MutableList<CodeAction>
    ) {
        val text = doc.text
        val code = diag.code ?: ""
        val msg = diag.message ?: ""

        // 1. Missing alt="" on <img>
        if (code == "HTML_MISSING_ALT" || msg.contains("missing 'alt'")) {
            val offset = doc.toOffset(diag.range.start)
            var tagStart = text.lastIndexOf("<img", maxOf(0, offset))
            if (tagStart == -1) tagStart = offset
            val gt = text.indexOf('>', tagStart)
            if (gt > tagStart) {
                val insertOffset = if (gt > 0 && text[gt - 1] == '/') gt - 1 else gt
                val pos = doc.toPosition(insertOffset)
                val edit = TextEdit(LspRange(pos, pos), " alt=\"\"")
                actions.add(
                    CodeAction(
                        "Add alt=\"\" attribute",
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

        // 2. Missing type="button" on <button>
        if (code == "HTML_BUTTON_MISSING_TYPE" || (msg.contains("missing 'type'") && msg.contains("button"))) {
            val offset = doc.toOffset(diag.range.start)
            var tagStart = text.lastIndexOf("<button", maxOf(0, offset))
            if (tagStart == -1) tagStart = offset
            val gt = text.indexOf('>', tagStart)
            if (gt > tagStart) {
                val insertOffset = if (gt > 0 && text[gt - 1] == '/') gt - 1 else gt
                val pos = doc.toPosition(insertOffset)
                val edit = TextEdit(LspRange(pos, pos), " type=\"button\"")
                actions.add(
                    CodeAction(
                        "Add type=\"button\" attribute",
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

        // 3. Missing <meta charset="UTF-8">
        if (code == "HTML_MISSING_CHARSET" || msg.contains("charset")) {
            val headIdx = indexOfIgnoreCase(text, "<head>")
            val insertOffset: Int
            val insertText: String
            if (headIdx >= 0) {
                insertOffset = headIdx + 6
                insertText = "\n    <meta charset=\"UTF-8\">"
            } else {
                val htmlIdx = indexOfIgnoreCase(text, "<html>")
                if (htmlIdx >= 0) {
                    insertOffset = htmlIdx + 6
                    insertText = "\n<head>\n    <meta charset=\"UTF-8\">\n</head>"
                } else {
                    insertOffset = 0
                    insertText = "<meta charset=\"UTF-8\">\n"
                }
            }
            val pos = doc.toPosition(insertOffset)
            val edit = TextEdit(LspRange(pos, pos), insertText)
            actions.add(
                CodeAction(
                    "Add <meta charset=\"UTF-8\">",
                    CodeActionKind.QUICKFIX,
                    listOf(diag),
                    true,
                    WorkspaceEdit(mapOf(uri to listOf(edit))),
                    null,
                    null
                )
            )
        }

        // 4. target="_blank" missing rel="noopener noreferrer"
        if (code == "HTML_TARGET_BLANK_SECURITY" || msg.contains("noopener")) {
            val offset = doc.toOffset(diag.range.start)
            var tagStart = text.lastIndexOf("<a", maxOf(0, offset))
            if (tagStart == -1) tagStart = offset
            val gt = text.indexOf('>', tagStart)
            if (gt > tagStart) {
                val pos = doc.toPosition(gt)
                val edit = TextEdit(LspRange(pos, pos), " rel=\"noopener noreferrer\"")
                actions.add(
                    CodeAction(
                        "Add rel=\"noopener noreferrer\"",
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

        // 5. Unclosed HTML tag -> Insert closing tag </tag>
        if (code == "HTML_UNCLOSED_TAG" || code == "ProblemCode.HTML_UNCLOSED_TAG" ||
            msg.contains("Unclosed tag")
        ) {
            val tagName = ((diag.data as? Map<*, *>)?.get("tag") as? String)?.takeIf { it.isNotEmpty() }
                ?: extractTagNameFromMsg(msg)
            if (tagName.isNotEmpty()) {
                val title = stringProvider.format(
                    IdeStringProvider.KEY_QUICK_FIX_INSERT_CLOSING_TAG,
                    "Insert closing tag </%1\$s>",
                    tagName
                )
                val lastLine = maxOf(0, doc.lineCount - 1)
                val lastCol = doc.getLine(lastLine).length
                val endRange = LspRange(
                    com.cocode.vcode.ide.core.lsp.model.LspPosition(lastLine, lastCol),
                    com.cocode.vcode.ide.core.lsp.model.LspPosition(lastLine, lastCol)
                )
                val edit = TextEdit(endRange, "</$tagName>\n")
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

        // 6. Missing linked external file -> CreateFolder + CreateFile
        val dataMap = diag.data as? Map<*, *>
        if (code == "HTML_MISSING_LINKED_FILE" && dataMap != null) {
            val rawPath = dataMap["rawPath"] as? String ?: ""
            val targetUri = dataMap["resolvedTargetUri"] as? String ?: ""
            val missingParentDirUri = dataMap["missingParentDirUri"] as? String
            if (rawPath.isNotEmpty() && targetUri.isNotEmpty()) {
                val fileName = File(rawPath).name
                val starter = when {
                    rawPath.endsWith(".css", ignoreCase = true) -> "/* $fileName */\n"
                    rawPath.endsWith(".js", ignoreCase = true) || rawPath.endsWith(".mjs", ignoreCase = true) -> "// $fileName\n"
                    else -> ""
                }
                val wsEdit = WorkspaceEdit()
                if (!missingParentDirUri.isNullOrEmpty()) {
                    wsEdit.addResourceOperation(ResourceOperation.CreateFolder(missingParentDirUri))
                }
                wsEdit.addResourceOperation(
                    ResourceOperation.CreateFile(
                        uri = targetUri,
                        initialContent = starter,
                        openAfterCreate = true
                    )
                )
                actions.add(
                    CodeAction(
                        "Create missing file '$rawPath'",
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

        // 7. Missing lang attribute on <html>
        if (code == "HTML_MISSING_LANG" || (msg.contains("lang") && msg.contains("<html"))) {
            val htmlStart = indexOfIgnoreCase(text, "<html")
            if (htmlStart >= 0) {
                val gt = text.indexOf('>', htmlStart)
                if (gt > htmlStart && !text.substring(htmlStart, gt).contains("lang=", ignoreCase = true)) {
                    val pos = doc.toPosition(gt)
                    actions.add(
                        CodeAction(
                            "Add lang=\"en\" to <html>",
                            CodeActionKind.QUICKFIX,
                            listOf(diag),
                            true,
                            WorkspaceEdit(mapOf(uri to listOf(TextEdit(LspRange(pos, pos), " lang=\"en\"")))),
                            null,
                            null
                        )
                    )
                }
            }
        }

        // 8. Missing viewport <meta>
        if (code == "HTML_MISSING_VIEWPORT" || msg.contains("viewport")) {
            val headIdx = indexOfIgnoreCase(text, "<head>")
            val (insertOffset, insertText) = if (headIdx >= 0) {
                (headIdx + 6) to "\n    <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">"
            } else {
                val htmlIdx = indexOfIgnoreCase(text, "<html>")
                if (htmlIdx >= 0) {
                    (htmlIdx + 6) to "\n<head>\n    <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n</head>"
                } else {
                    0 to "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n"
                }
            }
            val pos = doc.toPosition(insertOffset)
            actions.add(
                CodeAction(
                    "Add viewport <meta> tag",
                    CodeActionKind.QUICKFIX,
                    listOf(diag),
                    true,
                    WorkspaceEdit(mapOf(uri to listOf(TextEdit(LspRange(pos, pos), insertText)))),
                    null,
                    null
                )
            )
        }

        // 9. Missing or empty <title>
        if (code == "HTML_MISSING_TITLE" || code == "HTML_EMPTY_TITLE" ||
            msg.contains("<title>")
        ) {
            val emptyTitleMatch = Regex("(?is)<title>(\\s*)</title>").find(text)
            if (emptyTitleMatch != null) {
                val innerRange = doc.toRange(emptyTitleMatch.groups[1]!!.range.first, emptyTitleMatch.groups[1]!!.range.last + 1)
                actions.add(
                    CodeAction(
                        "Add page title",
                        CodeActionKind.QUICKFIX,
                        listOf(diag),
                        true,
                        WorkspaceEdit(mapOf(uri to listOf(TextEdit(innerRange, "Document")))),
                        null,
                        null
                    )
                )
            } else {
                val headIdx = indexOfIgnoreCase(text, "<head>")
                val (insertOffset, insertText) = if (headIdx >= 0) {
                    (headIdx + 6) to "\n    <title>Document</title>"
                } else {
                    0 to "<title>Document</title>\n"
                }
                val pos = doc.toPosition(insertOffset)
                actions.add(
                    CodeAction(
                        "Add <title>Document</title>",
                        CodeActionKind.QUICKFIX,
                        listOf(diag),
                        true,
                        WorkspaceEdit(mapOf(uri to listOf(TextEdit(LspRange(pos, pos), insertText)))),
                        null,
                        null
                    )
                )
            }
        }

        // 10. Void element closing tag or stray closing tag -> Delete tag
        if ((code == "HTML_VOID_ELEMENT_CLOSING" || code == "HTML_STRAY_CLOSING_TAG" ||
                msg.contains("Void element") || msg.contains("Stray closing tag")) &&
            diag.range != null
        ) {
            val s = doc.toOffset(diag.range.start)
            val e = doc.toOffset(diag.range.end)
            if (s in 0 until e && e <= text.length && text.substring(s, e).trimStart().startsWith("</")) {
                val title = if (code == "HTML_VOID_ELEMENT_CLOSING" || msg.contains("Void element")) {
                    "Remove closing tag for void element"
                } else {
                    "Remove stray closing tag"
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
        }

        // 11. Duplicate attribute or redundant type attribute -> Delete attribute
        if ((code == "HTML_DUPLICATE_ATTR" || code == "HTML_REDUNDANT_TYPE_ATTR" ||
                msg.contains("Duplicate attribute") || msg.contains("Redundant 'type'")) &&
            diag.range != null
        ) {
            val s = doc.toOffset(diag.range.start)
            val e = doc.toOffset(diag.range.end)
            if (s in 0 until e && e <= text.length) {
                val delStart = if (s > 0 && text[s - 1] == ' ') s - 1 else s
                val title = if (code == "HTML_REDUNDANT_TYPE_ATTR" || msg.contains("Redundant 'type'")) {
                    "Remove redundant 'type' attribute"
                } else {
                    "Remove duplicate attribute"
                }
                actions.add(
                    CodeAction(
                        title,
                        CodeActionKind.QUICKFIX,
                        listOf(diag),
                        true,
                        WorkspaceEdit(mapOf(uri to listOf(TextEdit(doc.toRange(delStart, e), "")))),
                        null,
                        null
                    )
                )
            }
        }

        // 12. <script src=...> missing defer
        if ((code == "HTML_SCRIPT_MISSING_DEFER" || msg.contains("defer")) && diag.range != null) {
            val offset = doc.toOffset(diag.range.start)
            var tagStart = text.lastIndexOf("<script", maxOf(0, offset))
            if (tagStart == -1) tagStart = offset
            val gt = text.indexOf('>', tagStart)
            if (gt > tagStart && !text.substring(tagStart, gt).contains("defer", ignoreCase = true)) {
                val pos = doc.toPosition(gt)
                actions.add(
                    CodeAction(
                        "Add 'defer' attribute to <script>",
                        CodeActionKind.QUICKFIX,
                        listOf(diag),
                        true,
                        WorkspaceEdit(mapOf(uri to listOf(TextEdit(LspRange(pos, pos), " defer")))),
                        null,
                        null
                    )
                )
            }
        }

        // 13. <img> missing loading="lazy"
        if ((code == "HTML_LAZY_LOADING" || msg.contains("loading=\"lazy\"")) && diag.range != null) {
            val offset = doc.toOffset(diag.range.start)
            var tagStart = text.lastIndexOf("<img", maxOf(0, offset))
            if (tagStart == -1) tagStart = offset
            val gt = text.indexOf('>', tagStart)
            if (gt > tagStart && !text.substring(tagStart, gt).contains("loading=", ignoreCase = true)) {
                val insertOffset = if (gt > 0 && text[gt - 1] == '/') gt - 1 else gt
                val pos = doc.toPosition(insertOffset)
                actions.add(
                    CodeAction(
                        "Add loading=\"lazy\" to <img>",
                        CodeActionKind.QUICKFIX,
                        listOf(diag),
                        true,
                        WorkspaceEdit(mapOf(uri to listOf(TextEdit(LspRange(pos, pos), " loading=\"lazy\"")))),
                        null,
                        null
                    )
                )
            }
        }
    }

    private fun extractTagNameFromMsg(msg: String?): String {
        if (msg == null) return ""
        val start = msg.indexOf('\'')
        if (start >= 0) {
            val end = msg.indexOf('\'', start + 1)
            if (end > start) {
                return msg.substring(start + 1, end).replace("<", "").replace(">", "").trim()
            }
        }
        return ""
    }

    private fun indexOfIgnoreCase(text: String, needle: String): Int =
        text.lowercase(Locale.ROOT).indexOf(needle.lowercase(Locale.ROOT))
}
