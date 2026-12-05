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
                val targetReg = cursorRegion?.takeIf { it.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS }
                    ?: cssDiags.firstOrNull()?.range?.start?.let { HtmlEmbeddedProjector.getRegionAt(regions, hostSnapshot.toOffset(it)) }
                for (a in subActions) out.add(remapActionToHost(a, vCss.uri, hostUri, hostSnapshot, targetReg))
            }
        }

        if (classicJsDiags.isNotEmpty() ||
            (cursorRegion?.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && !cursorRegion.isModule)
        ) {
            val vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(hostSnapshot, regions)
            if (vJs != null) {
                val subActions = jsTsProvider.provideQuickFixes(vJs, range, classicJsDiags, stringProvider, token)
                val targetReg = cursorRegion?.takeIf { it.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS && !it.isModule }
                    ?: classicJsDiags.firstOrNull()?.range?.start?.let { HtmlEmbeddedProjector.getRegionAt(regions, hostSnapshot.toOffset(it)) }
                for (a in subActions) out.add(remapActionToHost(a, vJs.uri, hostUri, hostSnapshot, targetReg))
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
            for (a in subActions) out.add(remapActionToHost(a, vMod.uri, hostUri, hostSnapshot, modReg))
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
            for (a in subActions) out.add(remapActionToHost(a, vJson.uri, hostUri, hostSnapshot, jsonReg))
        }
    }

    private fun remapActionToHost(
        action: CodeAction,
        virtualUri: String,
        hostUri: String,
        hostSnapshot: TextSnapshot,
        region: HtmlEmbeddedProjector.EmbeddedRegion?
    ): CodeAction {
        val edit = action.edit ?: return action
        if (!edit.changes.containsKey(virtualUri)) return action
        val remappedChanges = HashMap<String, List<TextEdit>>(edit.changes.size)
        for ((k, v) in edit.changes) {
            val targetKey = if (k == virtualUri) hostUri else k
            val mappedEdits = if (k == virtualUri && region != null) {
                v.map { te -> remapTextEditToRegion(te, hostSnapshot, region) }
            } else {
                v
            }
            val existing = remappedChanges[targetKey]
            if (existing == null) {
                remappedChanges[targetKey] = mappedEdits
            } else {
                remappedChanges[targetKey] = existing + mappedEdits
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

    private fun remapTextEditToRegion(
        edit: TextEdit,
        hostSnapshot: TextSnapshot,
        region: HtmlEmbeddedProjector.EmbeddedRegion
    ): TextEdit {
        val r = edit.range ?: return edit
        val startOff = hostSnapshot.toOffset(r.start)
        val endOff = hostSnapshot.toOffset(r.end)
        // Translate top-of-file (0, 0) insertions (e.g. auto-imports) to the start of the embedded region
        if (startOff == 0 && endOff == 0 && region.startOffset > 0) {
            val hostText = hostSnapshot.text
            var insOff = region.startOffset
            if (insOff < region.endOffset && hostText[insOff] == '\n') insOff++
            val pos = hostSnapshot.toPosition(insOff)
            return TextEdit(LspRange(pos, pos), edit.newText)
        }
        val clampedStart = startOff.coerceIn(region.startOffset, region.endOffset)
        val clampedEnd = endOff.coerceIn(clampedStart, region.endOffset)
        if (clampedStart != startOff || clampedEnd != endOff) {
            return TextEdit(hostSnapshot.toRange(clampedStart, clampedEnd), edit.newText)
        }
        return edit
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
            val tagStart = findOpenTagStart(text, offset, "img")
            val gt = findTagCloseGt(text, tagStart)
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
            val tagStart = findOpenTagStart(text, offset, "button")
            val gt = findTagCloseGt(text, tagStart)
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
            val (insertOffset, insertText) = computeHeadInsertion(text, "<meta charset=\"UTF-8\">")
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
            val tagStart = findOpenTagStart(text, offset, "a")
            val gt = findTagCloseGt(text, tagStart)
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

        // 5. Unclosed HTML tag -> Insert closing tag </tag> at the structural boundary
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
                val edit = computeUnclosedTagCloseEdit(doc, text, diag, tagName)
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
            val htmlMatch = PAT_HTML_TAG.find(text)
            if (htmlMatch != null) {
                val htmlStart = htmlMatch.range.first
                val gt = findTagCloseGt(text, htmlStart)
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
            val (insertOffset, insertText) = computeHeadInsertion(
                text,
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">"
            )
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
                val (insertOffset, insertText) = computeHeadInsertion(text, "<title>Document</title>")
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
                val delStart = if (s > 0 && (text[s - 1] == ' ' || text[s - 1] == '\t')) s - 1 else s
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
            val tagStart = findOpenTagStart(text, offset, "script")
            val gt = findTagCloseGt(text, tagStart)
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
            val tagStart = findOpenTagStart(text, offset, "img")
            val gt = findTagCloseGt(text, tagStart)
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

    private fun computeUnclosedTagCloseEdit(
        doc: TextSnapshot,
        text: String,
        diag: Diagnostic,
        tagName: String
    ): TextEdit {
        val openStart = doc.toOffset(diag.range.start).coerceIn(0, text.length)
        val openGt = findTagCloseGt(text, openStart)
        val contentStart = if (openGt >= 0) openGt + 1 else doc.toOffset(diag.range.end).coerceIn(openStart, text.length)

        val stack = ArrayDeque<String>()
        var boundary = text.length
        var hasChildTag = false
        var i = contentStart
        while (i < text.length) {
            if (text[i] == '<') {
                if (text.startsWith("<!--", i)) {
                    val cEnd = text.indexOf("-->", i + 4)
                    i = if (cEnd >= 0) cEnd + 3 else text.length
                    continue
                }
                if (i + 1 < text.length && text[i + 1] == '!') {
                    val dEnd = findTagCloseGt(text, i)
                    i = if (dEnd >= 0) dEnd + 1 else text.length
                    continue
                }
                val isClosing = i + 1 < text.length && text[i + 1] == '/'
                var ns = if (isClosing) i + 2 else i + 1
                while (ns < text.length && text[ns].isWhitespace()) ns++
                var ne = ns
                while (ne < text.length && (text[ne].isLetterOrDigit() || text[ne] == '-' || text[ne] == '_' || text[ne] == ':')) {
                    ne++
                }
                if (ne > ns) {
                    val name = text.substring(ns, ne).lowercase(Locale.ROOT)
                    val gt = findTagCloseGt(text, i)
                    val tagEnd = if (gt >= 0) gt + 1 else text.length
                    val isSelfClosing = (gt > 0 && text[gt - 1] == '/') || name in VOID_TAGS
                    if (isClosing) {
                        if (stack.contains(name)) {
                            while (stack.isNotEmpty()) {
                                if (stack.removeLast() == name) break
                            }
                        } else {
                            // Reached closing tag of an enclosing parent
                            boundary = i
                            break
                        }
                    } else {
                        hasChildTag = true
                        if (name == "script" || name == "style") {
                            val closeNeedle = "</$name"
                            val rawClose = text.lowercase(Locale.ROOT).indexOf(closeNeedle, tagEnd)
                            if (rawClose >= 0) {
                                val rawGt = text.indexOf('>', rawClose)
                                i = if (rawGt >= 0) rawGt + 1 else text.length
                                continue
                            }
                        }
                        if (!isSelfClosing) {
                            stack.addLast(name)
                        }
                    }
                    i = tagEnd
                    continue
                }
            }
            i++
        }

        val openLineStart = text.lastIndexOf('\n', (openStart - 1).coerceAtLeast(0)).let { if (openStart == 0 || it < 0) 0 else it + 1 }
        val openIndent = text.substring(openLineStart, openStart).takeWhile { it == ' ' || it == '\t' }
        val openLineEnd = text.indexOf('\n', contentStart).let { if (it < 0) text.length else it }

        // Inline case: no child tags and content is on the opening line (or single-line)
        val afterOpenLineBlank = boundary <= openLineEnd ||
            text.substring(openLineEnd, boundary).isBlank()
        if (!hasChildTag && afterOpenLineBlank) {
            var ins = minOf(boundary, openLineEnd)
            while (ins > contentStart && (text[ins - 1] == ' ' || text[ins - 1] == '\t' || text[ins - 1] == '\r')) {
                ins--
            }
            val pos = doc.toPosition(ins)
            return TextEdit(LspRange(pos, pos), "</$tagName>")
        }

        // Multi-line block case: insert before enclosing parent's closing tag or at EOF
        if (boundary < text.length) {
            val parentLineStart = text.lastIndexOf('\n', (boundary - 1).coerceAtLeast(0)).let { if (boundary == 0 || it < 0) 0 else it + 1 }
            return if (text.substring(parentLineStart, boundary).isBlank()) {
                val pos = doc.toPosition(parentLineStart)
                TextEdit(LspRange(pos, pos), "$openIndent</$tagName>\n")
            } else {
                val pos = doc.toPosition(boundary)
                TextEdit(LspRange(pos, pos), "</$tagName>")
            }
        }

        val eofPos = doc.toPosition(text.length)
        val eofText = if (text.endsWith("\n")) "$openIndent</$tagName>\n" else "\n$openIndent</$tagName>"
        return TextEdit(LspRange(eofPos, eofPos), eofText)
    }

    private fun findOpenTagStart(text: String, offset: Int, tagName: String): Int {
        val lower = text.lowercase(Locale.ROOT)
        val target = "<${tagName.lowercase(Locale.ROOT)}"
        var pos = offset.coerceIn(0, text.length)
        while (pos >= 0) {
            val idx = lower.lastIndexOf(target, pos)
            if (idx < 0) break
            val after = idx + target.length
            if (after >= lower.length || lower[after].isWhitespace() || lower[after] == '>' || lower[after] == '/') {
                return idx
            }
            pos = idx - 1
        }
        return offset.coerceIn(0, text.length)
    }

    private fun findTagCloseGt(text: String, fromOffset: Int): Int {
        var inSingle = false
        var inDouble = false
        var i = fromOffset.coerceAtLeast(0)
        while (i < text.length) {
            val c = text[i]
            if (!inDouble && c == '\'') inSingle = !inSingle
            else if (!inSingle && c == '"') inDouble = !inDouble
            else if (!inSingle && !inDouble && c == '>') return i
            i++
        }
        return -1
    }

    private fun computeHeadInsertion(text: String, elementHtml: String): Pair<Int, String> {
        val headMatch = PAT_HEAD_TAG.find(text)
        if (headMatch != null) {
            val gt = findTagCloseGt(text, headMatch.range.first)
            if (gt >= 0) return (gt + 1) to "\n    $elementHtml"
        }
        val htmlMatch = PAT_HTML_TAG.find(text)
        if (htmlMatch != null) {
            val gt = findTagCloseGt(text, htmlMatch.range.first)
            if (gt >= 0) return (gt + 1) to "\n<head>\n    $elementHtml\n</head>"
        }
        val doctypeMatch = PAT_DOCTYPE_TAG.find(text)
        if (doctypeMatch != null) {
            val gt = findTagCloseGt(text, doctypeMatch.range.first)
            if (gt >= 0) {
                val ins = if (gt + 1 < text.length && text[gt + 1] == '\n') gt + 2 else gt + 1
                val prefix = if (gt + 1 < text.length && text[gt + 1] == '\n') "" else "\n"
                return ins to "$prefix$elementHtml\n"
            }
        }
        return 0 to "$elementHtml\n"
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

    companion object {
        private val PAT_HEAD_TAG = Regex("(?is)<head\\b")
        private val PAT_HTML_TAG = Regex("(?is)<html\\b")
        private val PAT_DOCTYPE_TAG = Regex("(?is)<!doctype\\b")
        private val VOID_TAGS = setOf(
            "area", "base", "br", "col", "embed", "hr", "img", "input",
            "link", "meta", "param", "source", "track", "wbr"
        )
    }
}
