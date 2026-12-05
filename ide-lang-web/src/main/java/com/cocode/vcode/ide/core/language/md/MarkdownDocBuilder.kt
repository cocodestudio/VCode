package com.cocode.vcode.ide.core.language.md

import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting
import com.cocode.vcode.ide.core.formatting.EndOfLine
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.ProseWrap
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.formatting.doc.Doc
import com.cocode.vcode.ide.core.formatting.doc.concat
import com.cocode.vcode.ide.core.formatting.doc.fill
import com.cocode.vcode.ide.core.formatting.doc.hardline
import com.cocode.vcode.ide.core.formatting.doc.line
import com.cocode.vcode.ide.core.formatting.doc.literalline
import com.cocode.vcode.ide.core.formatting.doc.text
import com.cocode.vcode.ide.core.language.css.CssFormatter
import com.cocode.vcode.ide.core.language.html.HtmlFormatter
import com.cocode.vcode.ide.core.language.js.JsFormatter
import com.cocode.vcode.ide.core.language.json.JsonFormatter
import com.cocode.vcode.ide.core.language.ts.TsFormatter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import java.util.Locale

/**
 * Converts a parsed [MarkdownFormatParser.MdDocument] into a Wadler-Lindig [Doc] tree.
 */
object MarkdownDocBuilder {

    fun build(
        doc: MarkdownFormatParser.MdDocument,
        lfSource: String,
        options: FormatterOptions,
        token: CancellationToken? = null
    ): Doc {
        val parts = mutableListOf<Doc>()
        var prevWasBlank = false
        var hasContent = false

        for (block in doc.blocks) {
            token?.throwIfCancelled()
            if (block is MarkdownFormatParser.BlankLineBlock) {
                if (hasContent) prevWasBlank = true
                continue
            }

            if (hasContent) {
                parts.add(hardline)
                if (prevWasBlank) {
                    parts.add(hardline)
                }
            }
            prevWasBlank = false
            hasContent = true
            parts.add(buildBlock(block, lfSource, options, token))
        }

        if (hasContent) {
            parts.add(hardline)
        }
        return concat(parts)
    }

    private fun buildBlock(
        block: MarkdownFormatParser.MdBlock,
        lfSource: String,
        options: FormatterOptions,
        token: CancellationToken?
    ): Doc {
        if (block.ignored) {
            return verbatimDoc(lfSource.substring(block.start, block.end))
        }
        return when (block) {
            is MarkdownFormatParser.FrontmatterBlock -> verbatimDoc(block.raw)
            is MarkdownFormatParser.BlankLineBlock -> Doc.EMPTY
            is MarkdownFormatParser.CommentBlock -> verbatimDoc(block.raw.trimEnd())
            is MarkdownFormatParser.HeadingBlock -> buildHeading(block)
            is MarkdownFormatParser.ThematicBreakBlock -> text(block.raw)
            is MarkdownFormatParser.FencedCodeBlock -> buildFencedCode(block, options, token)
            is MarkdownFormatParser.TableBlock -> buildTable(block)
            is MarkdownFormatParser.ListItemBlock -> text("${block.indent}${block.marker} ${block.content}")
            is MarkdownFormatParser.BlockquoteBlock -> buildBlockquote(block)
            is MarkdownFormatParser.ParagraphBlock -> buildParagraph(block, options)
        }
    }

    private fun buildHeading(block: MarkdownFormatParser.HeadingBlock): Doc {
        val hashes = "#".repeat(block.level)
        return if (block.text.isEmpty()) {
            text("${block.indent}$hashes")
        } else {
            text("${block.indent}$hashes ${block.text}")
        }
    }

    private fun buildFencedCode(
        block: MarkdownFormatParser.FencedCodeBlock,
        options: FormatterOptions,
        token: CancellationToken?
    ): Doc {
        val fence = block.fenceChar.toString().repeat(block.fenceLength)
        val openLine = if (block.info.isEmpty()) "${block.indent}$fence" else "${block.indent}$fence${block.info}"
        val closeLine = "${block.indent}$fence"

        val formattedCode = if (options.embeddedLanguageFormatting == EmbeddedLanguageFormatting.AUTO && block.code.isNotBlank()) {
            formatEmbeddedBlock(block.info, block.code, options, token) ?: block.code
        } else {
            block.code
        }

        val parts = mutableListOf<Doc>()
        parts.add(text(openLine))
        if (formattedCode.isNotEmpty()) {
            parts.add(hardline)
            parts.add(verbatimDoc(formattedCode))
        }
        if (block.closed) {
            parts.add(hardline)
            parts.add(text(closeLine))
        }
        return concat(parts)
    }

    private fun formatEmbeddedBlock(
        info: String,
        code: String,
        options: FormatterOptions,
        token: CancellationToken?
    ): String? {
        val lang = info.trim().split(Regex("\\s+")).firstOrNull()?.lowercase(Locale.ROOT) ?: return null
        if (lang.isEmpty()) return null

        val embeddedOpts = options.copy(
            rangeStart = 0,
            rangeEnd = Int.MAX_VALUE,
            requirePragma = false,
            insertPragma = false,
            endOfLine = EndOfLine.LF
        )

        val result = when (lang) {
            "js", "javascript", "jsx", "mjs", "cjs" -> JsFormatter().format(code, embeddedOpts, 0, token)
            "ts", "typescript", "tsx" -> TsFormatter().format(code, embeddedOpts, 0, token)
            "css", "scss", "less" -> CssFormatter().format(code, embeddedOpts, 0, token)
            "html", "htm" -> HtmlFormatter().format(code, embeddedOpts, 0, token)
            "json", "jsonc" -> JsonFormatter().format(code, embeddedOpts, 0, token)
            else -> return null
        }

        if (result.skippedReason == SkipReason.SYNTAX_ERROR || result.skippedReason == SkipReason.CANCELLED) {
            return null
        }
        return result.formattedText.trimEnd('\n', '\r')
    }

    private fun buildTable(block: MarkdownFormatParser.TableBlock): Doc {
        val colCount = maxOf(
            block.alignments.size,
            block.rows.maxOfOrNull { it.size } ?: 0
        )
        if (colCount == 0) return Doc.EMPTY

        val widths = IntArray(colCount) { 3 }
        for (row in block.rows) {
            for (c in 0 until colCount) {
                val cell = if (c < row.size) row[c] else ""
                if (cell.length > widths[c]) {
                    widths[c] = cell.length
                }
            }
        }

        val lines = mutableListOf<Doc>()
        // Header row
        lines.add(text(formatTableRow(block.rows[0], widths, colCount)))

        // Separator row
        val sepCells = (0 until colCount).map { c ->
            val align = if (c < block.alignments.size) block.alignments[c] else MarkdownFormatParser.TableAlignment.NONE
            val w = widths[c]
            when (align) {
                MarkdownFormatParser.TableAlignment.LEFT -> ":" + "-".repeat(maxOf(1, w - 1))
                MarkdownFormatParser.TableAlignment.RIGHT -> "-".repeat(maxOf(1, w - 1)) + ":"
                MarkdownFormatParser.TableAlignment.CENTER -> ":" + "-".repeat(maxOf(1, w - 2)) + ":"
                MarkdownFormatParser.TableAlignment.NONE -> "-".repeat(w)
            }
        }
        lines.add(text("| ${sepCells.joinToString(" | ")} |"))

        // Data rows
        for (r in 1 until block.rows.size) {
            lines.add(text(formatTableRow(block.rows[r], widths, colCount)))
        }

        val parts = mutableListOf<Doc>()
        for (i in lines.indices) {
            if (i > 0) parts.add(hardline)
            parts.add(lines[i])
        }
        return concat(parts)
    }

    private fun formatTableRow(row: List<String>, widths: IntArray, colCount: Int): String {
        val sb = StringBuilder("|")
        for (c in 0 until colCount) {
            val cell = if (c < row.size) row[c] else ""
            sb.append(' ').append(cell)
            val pad = widths[c] - cell.length
            if (pad > 0) {
                sb.append(" ".repeat(pad))
            }
            sb.append(" |")
        }
        return sb.toString()
    }

    private fun buildBlockquote(block: MarkdownFormatParser.BlockquoteBlock): Doc {
        val parts = mutableListOf<Doc>()
        for (i in block.lines.indices) {
            if (i > 0) parts.add(hardline)
            parts.add(text(trimTrailingPreservingHardBreak(block.lines[i])))
        }
        return concat(parts)
    }

    private fun buildParagraph(block: MarkdownFormatParser.ParagraphBlock, options: FormatterOptions): Doc {
        if (options.proseWrap == ProseWrap.PRESERVE) {
            val parts = mutableListOf<Doc>()
            for (i in block.lines.indices) {
                if (i > 0) parts.add(hardline)
                parts.add(text(trimTrailingPreservingHardBreak(block.lines[i])))
            }
            return concat(parts)
        }

        // Split into segments separated by explicit hard line breaks (`  ` or `\`)
        val segments = mutableListOf<List<String>>()
        var currentWords = mutableListOf<String>()

        for (i in block.lines.indices) {
            val rawLine = block.lines[i]
            val isHardBreak = i < block.lines.lastIndex && hasExplicitHardBreak(rawLine)
            val cleanLine = rawLine.trim()
            val words = if (cleanLine.isEmpty()) emptyList() else cleanLine.split(Regex("\\s+"))
            currentWords.addAll(words)
            if (isHardBreak) {
                segments.add(currentWords)
                currentWords = mutableListOf()
            }
        }
        if (currentWords.isNotEmpty() || segments.isEmpty()) {
            segments.add(currentWords)
        }

        val segmentDocs = mutableListOf<Doc>()
        for (sIdx in segments.indices) {
            val words = segments[sIdx]
            if (sIdx > 0) {
                segmentDocs.add(text("  "))
                segmentDocs.add(hardline)
            }
            if (options.proseWrap == ProseWrap.NEVER) {
                segmentDocs.add(text(words.joinToString(" ")))
            } else {
                val fillParts = mutableListOf<Doc>()
                for (wIdx in words.indices) {
                    if (wIdx > 0) fillParts.add(line)
                    fillParts.add(text(words[wIdx]))
                }
                segmentDocs.add(fill(fillParts))
            }
        }
        return concat(segmentDocs)
    }

    private fun hasExplicitHardBreak(line: String): Boolean {
        if (line.endsWith("  ")) return true
        if (line.endsWith("\\") && !line.endsWith("\\\\")) return true
        return false
    }

    private fun trimTrailingPreservingHardBreak(line: String): String {
        val len = line.length
        if (len >= 2 && line[len - 1] == ' ' && line[len - 2] == ' ') {
            if (len < 3 || line[len - 3] != ' ') {
                return line
            }
        }
        return line.trimEnd(' ', '\t')
    }

    private fun verbatimDoc(raw: String): Doc {
        if (!raw.contains('\n')) return text(raw)
        val lines = raw.split('\n')
        val parts = mutableListOf<Doc>()
        for (i in lines.indices) {
            if (i > 0) parts.add(literalline)
            parts.add(text(lines[i]))
        }
        return concat(parts)
    }
}
