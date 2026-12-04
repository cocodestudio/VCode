package com.cocode.vcode.ide.core.quickfix

import com.cocode.vcode.ide.core.language.md.MdLexer
import com.cocode.vcode.ide.core.language.md.MdParser
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.CodeAction
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.ResourceOperation
import com.cocode.vcode.ide.core.lsp.model.TextEdit
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit
import com.cocode.vcode.ide.core.platform.IdeStringProvider
import com.cocode.vcode.ide.core.service.TextSnapshot
import java.io.File

/**
 * Unified Markdown quick-fix provider: `CreateFolder` + `CreateFile` for broken relative
 * file/image links, closest heading `#anchor` slug repair, and unclosed code fence closure.
 */
class MarkdownQuickFixProvider : LanguageQuickFixProvider {

    override val languageIds: Set<String> = setOf("markdown")

    override fun provideQuickFixes(
        snapshot: TextSnapshot,
        range: LspRange?,
        diagnostics: List<Diagnostic>,
        stringProvider: IdeStringProvider,
        token: CancellationToken?
    ): List<CodeAction> {
        if (diagnostics.isEmpty()) return emptyList()
        val text = snapshot.text
        val uri = snapshot.uri
        val actions = ArrayList<CodeAction>()

        val hasAnchorIssue = diagnostics.any { (it.message ?: "").contains("Broken anchor:") }
        val headingSlugs: Set<String> = if (hasAnchorIssue) {
            val stream = MdLexer.lex(text)
            val tree = MdParser.parseBlocks(stream, text)
            MdParser.extractHeadingSlugs(tree, text).map { it.slug }.toSet()
        } else {
            emptySet()
        }

        for (diag in diagnostics) {
            if (token != null && token.isCancelled) break
            val code = diag.code ?: ""
            val msg = diag.message ?: ""

            // 1. CreateFolder + CreateFile for broken relative links
            if (code == "MD_BROKEN_LINK" || code == "ProblemCode.MD_BROKEN_LINK" ||
                msg.contains("Broken link: target file '") || msg.contains("Broken image link: target file '")
            ) {
                val dataMap = diag.data as? Map<*, *>
                val targetPath = (dataMap?.get("targetPath") as? String)?.takeIf { it.isNotEmpty() }
                    ?: (dataMap?.get("rawPath") as? String)?.takeIf { it.isNotEmpty() }
                    ?: extractQuotedPath(msg)
                if (targetPath.isNotEmpty()) {
                    val targetUri = (dataMap?.get("resolvedTargetUri") as? String)?.takeIf { it.isNotEmpty() }
                        ?: resolveRelativeTargetUri(uri, targetPath)
                    val missingParentDirUri = dataMap?.get("missingParentDirUri") as? String
                    val fileName = File(targetPath).name
                    val initialContent = "# $fileName\n\n"
                    val edit = TextEdit(LspRange(0, 0, 0, 0), initialContent)
                    val wsEdit = WorkspaceEdit(mapOf(targetUri to listOf(edit)))
                    if (!missingParentDirUri.isNullOrEmpty()) {
                        wsEdit.addResourceOperation(ResourceOperation.CreateFolder(missingParentDirUri))
                    }
                    wsEdit.addResourceOperation(
                        ResourceOperation.CreateFile(
                            uri = targetUri,
                            initialContent = initialContent,
                            openAfterCreate = true
                        )
                    )
                    actions.add(
                        CodeAction(
                            "Create missing file '$targetPath'",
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

            // 2. Fix broken anchor slug
            if (msg.contains("Broken anchor: '") && diag.range != null) {
                val brokenSlug = extractQuotedPath(msg).removePrefix("#")
                val bestSlug = findBestMatchingSlug(brokenSlug, headingSlugs)
                if (bestSlug != null) {
                    val startOffset = snapshot.toOffset(diag.range.start)
                    val endOffset = snapshot.toOffset(diag.range.end)
                    if (startOffset in 0 until endOffset && endOffset <= text.length) {
                        val linkSlice = text.substring(startOffset, endOffset)
                        val hashIdx = linkSlice.indexOf('#')
                        if (hashIdx >= 0) {
                            val anchorStart = startOffset + hashIdx
                            val parenEnd = linkSlice.indexOf(')', hashIdx)
                            val anchorEnd = if (parenEnd >= 0) startOffset + parenEnd else endOffset
                            val edit = TextEdit(snapshot.toRange(anchorStart, anchorEnd), "#$bestSlug")
                            val wsEdit = WorkspaceEdit(mapOf(uri to listOf(edit)))
                            actions.add(
                                CodeAction(
                                    "Fix anchor to '#$bestSlug'",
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
            }

            // 3. Close unclosed code block
            if (msg.contains("Unclosed code block")) {
                val eof = snapshot.toPosition(text.length)
                val edit = TextEdit(LspRange(eof, eof), "\n```\n")
                val wsEdit = WorkspaceEdit(mapOf(uri to listOf(edit)))
                actions.add(
                    CodeAction(
                        "Close code block",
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
        return actions
    }

    private fun resolveRelativeTargetUri(baseUri: String, relativePath: String): String {
        val cleanBase = if (baseUri.startsWith("file://")) baseUri.substring(7) else baseUri
        val parent = File(cleanBase).parentFile
        val resolved = if (parent != null) File(parent, relativePath) else File(relativePath)
        return resolved.toURI().toString()
    }

    private fun extractQuotedPath(msg: String): String {
        val q1 = msg.indexOf('\'')
        if (q1 >= 0) {
            val q2 = msg.indexOf('\'', q1 + 1)
            if (q2 > q1) return msg.substring(q1 + 1, q2)
        }
        return ""
    }

    private fun findBestMatchingSlug(broken: String, candidates: Set<String>): String? {
        if (candidates.isEmpty()) return null
        val target = broken.lowercase()
        var best: String? = null
        var bestDist = Int.MAX_VALUE
        for (cand in candidates) {
            if (cand == target) return cand
            val d = levenshtein(target, cand)
            if (d < bestDist) {
                bestDist = d
                best = cand
            }
        }
        return if (best != null && bestDist <= maxOf(3, target.length / 2)) best else null
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = if (a[i - 1] == b[j - 1]) prev else 1 + minOf(prev, minOf(dp[j], dp[j - 1]))
                prev = temp
            }
        }
        return dp[b.length]
    }
}
