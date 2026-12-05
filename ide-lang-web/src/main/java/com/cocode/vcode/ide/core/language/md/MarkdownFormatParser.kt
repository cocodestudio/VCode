package com.cocode.vcode.ide.core.language.md

import com.cocode.vcode.ide.core.lsp.CancellationToken

/**
 * Lossless block-level Markdown parser for the Doc-IR formatter.
 * Handles 4+ backtick/tilde fences, thematic breaks (* * *), ATX headings (# C#),
 * escaped-pipe and inline-code-safe GFM tables, lists, blockquotes, and <!-- formatter-ignore -->.
 */
object MarkdownFormatParser {

    enum class TableAlignment {
        NONE,
        LEFT,
        CENTER,
        RIGHT
    }

    sealed class MdBlock {
        abstract val start: Int
        abstract val end: Int
        abstract var ignored: Boolean
    }

    data class FrontmatterBlock(
        val raw: String,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class BlankLineBlock(
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class CommentBlock(
        val raw: String,
        val isIgnoreDirective: Boolean,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class HeadingBlock(
        val indent: String,
        val level: Int,
        val text: String,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class ThematicBreakBlock(
        val raw: String,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class FencedCodeBlock(
        val indent: String,
        val fenceChar: Char,
        val fenceLength: Int,
        val info: String,
        val code: String,
        val closed: Boolean,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class TableBlock(
        val rows: List<List<String>>,
        val alignments: List<TableAlignment>,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class ListItemBlock(
        val indent: String,
        val marker: String,
        val isOrdered: Boolean,
        val content: String,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class BlockquoteBlock(
        val lines: List<String>,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class ParagraphBlock(
        val lines: List<String>,
        override val start: Int,
        override val end: Int,
        override var ignored: Boolean = false
    ) : MdBlock()

    data class MdDocument(
        val blocks: List<MdBlock>,
        val hasErrors: Boolean = false
    )

    private data class LineSlice(
        val text: String,
        val start: Int,
        val end: Int
    )

    fun parse(source: String, token: CancellationToken? = null): MdDocument {
        val lines = splitLinesWithOffsets(source)
        val blocks = mutableListOf<MdBlock>()
        var i = 0
        var iterCount = 0

        // Optional YAML/TOML frontmatter at line 0
        if (lines.isNotEmpty() && (lines[0].text.trim() == "---" || lines[0].text.trim() == "+++")) {
            val delim = lines[0].text.trim()
            var closeIdx = -1
            for (j in 1 until lines.size) {
                if (lines[j].text.trim() == delim) {
                    closeIdx = j
                    break
                }
            }
            if (closeIdx > 0) {
                val start = lines[0].start
                val end = lines[closeIdx].end
                blocks.add(FrontmatterBlock(source.substring(start, end), start, end))
                i = closeIdx + 1
            }
        }

        while (i < lines.size) {
            if ((++iterCount and 255) == 0) token?.throwIfCancelled()
            val line = lines[i]
            val trimmed = line.text.trim()

            if (trimmed.isEmpty()) {
                blocks.add(BlankLineBlock(line.start, line.end))
                i++
                continue
            }

            // HTML comment / formatter-ignore directive
            if (trimmed.startsWith("<!--") && trimmed.endsWith("-->")) {
                val inner = trimmed.removePrefix("<!--").removeSuffix("-->").trim()
                val isIgnore = inner.equals("formatter-ignore", ignoreCase = true)
                blocks.add(CommentBlock(line.text, isIgnore, line.start, line.end))
                i++
                continue
            }

            // Fenced code block (3+ backticks or tildes)
            val fenceOpen = parseFenceOpen(line.text)
            if (fenceOpen != null) {
                val (indent, fenceChar, fenceLen, info) = fenceOpen
                var j = i + 1
                var closed = false
                while (j < lines.size) {
                    if ((++iterCount and 255) == 0) token?.throwIfCancelled()
                    if (isFenceClose(lines[j].text, fenceChar, fenceLen)) {
                        closed = true
                        break
                    }
                    j++
                }
                val codeLines = if (closed) lines.subList(i + 1, j) else lines.subList(i + 1, lines.size)
                val code = codeLines.joinToString("\n") { it.text }
                val endIdx = if (closed) j else lines.size - 1
                blocks.add(
                    FencedCodeBlock(
                        indent = indent,
                        fenceChar = fenceChar,
                        fenceLength = fenceLen,
                        info = info,
                        code = code,
                        closed = closed,
                        start = line.start,
                        end = lines[endIdx].end
                    )
                )
                i = endIdx + 1
                continue
            }

            // Thematic break (* * *, ---, ___) — checked BEFORE list items
            if (isThematicBreak(line.text)) {
                blocks.add(ThematicBreakBlock(line.text.trim(), line.start, line.end))
                i++
                continue
            }

            // ATX Heading (# Heading)
            val heading = parseHeading(line.text)
            if (heading != null) {
                blocks.add(
                    HeadingBlock(
                        indent = heading.first,
                        level = heading.second,
                        text = heading.third,
                        start = line.start,
                        end = line.end
                    )
                )
                i++
                continue
            }

            // GFM Table: current line has pipes AND next line is a valid separator row
            if (i + 1 < lines.size && looksLikeTableRow(trimmed) && isTableSeparatorRow(lines[i + 1].text.trim())) {
                val headerCells = splitTableRow(trimmed)
                val sepCells = splitTableRow(lines[i + 1].text.trim())
                if (headerCells.isNotEmpty() && sepCells.isNotEmpty()) {
                    val alignments = sepCells.map { parseAlignment(it) }
                    val rows = mutableListOf<List<String>>()
                    rows.add(headerCells)
                    var j = i + 2
                    while (j < lines.size) {
                        val rowTrimmed = lines[j].text.trim()
                        if (rowTrimmed.isEmpty() || !looksLikeTableRow(rowTrimmed) || parseFenceOpen(lines[j].text) != null) {
                            break
                        }
                        rows.add(splitTableRow(rowTrimmed))
                        j++
                    }
                    blocks.add(TableBlock(rows, alignments, line.start, lines[j - 1].end))
                    i = j
                    continue
                }
            }

            // List item (- , * , + , 1. , 1) )
            val listItem = parseListItem(line.text)
            if (listItem != null) {
                blocks.add(
                    ListItemBlock(
                        indent = listItem.indent,
                        marker = listItem.marker,
                        isOrdered = listItem.isOrdered,
                        content = listItem.content,
                        start = line.start,
                        end = line.end
                    )
                )
                i++
                continue
            }

            // Blockquote (> ...)
            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                var j = i
                while (j < lines.size && lines[j].text.trim().startsWith(">")) {
                    quoteLines.add(lines[j].text)
                    j++
                }
                blocks.add(BlockquoteBlock(quoteLines, line.start, lines[j - 1].end))
                i = j
                continue
            }

            // Paragraph
            val paraLines = mutableListOf<String>()
            var j = i
            while (j < lines.size) {
                val cur = lines[j].text
                val curTrimmed = cur.trim()
                if (curTrimmed.isEmpty() ||
                    parseFenceOpen(cur) != null ||
                    isThematicBreak(cur) ||
                    parseHeading(cur) != null ||
                    parseListItem(cur) != null ||
                    curTrimmed.startsWith(">") ||
                    (curTrimmed.startsWith("<!--") && curTrimmed.endsWith("-->")) ||
                    (j + 1 < lines.size && looksLikeTableRow(curTrimmed) && isTableSeparatorRow(lines[j + 1].text.trim()))
                ) {
                    break
                }
                paraLines.add(cur)
                j++
            }
            if (paraLines.isEmpty()) {
                paraLines.add(line.text)
                j = i + 1
            }
            blocks.add(ParagraphBlock(paraLines, line.start, lines[j - 1].end))
            i = j
        }

        // Mark blocks preceded by <!-- formatter-ignore -->
        var ignoreNext = false
        for (block in blocks) {
            if (block is CommentBlock && block.isIgnoreDirective) {
                ignoreNext = true
                continue
            }
            if (block is BlankLineBlock) continue
            if (ignoreNext) {
                block.ignored = true
                ignoreNext = false
            }
        }

        return MdDocument(blocks)
    }

    private fun splitLinesWithOffsets(source: String): List<LineSlice> {
        val result = mutableListOf<LineSlice>()
        var start = 0
        val len = source.length
        while (start <= len) {
            val nl = source.indexOf('\n', start)
            if (nl < 0) {
                result.add(LineSlice(source.substring(start, len), start, len))
                break
            } else {
                result.add(LineSlice(source.substring(start, nl), start, nl))
                start = nl + 1
                if (start == len) {
                    result.add(LineSlice("", len, len))
                    break
                }
            }
        }
        return result
    }

    private data class FenceOpen(val indent: String, val ch: Char, val length: Int, val info: String)

    private fun parseFenceOpen(line: String): FenceOpen? {
        var i = 0
        var spaces = 0
        while (i < line.length && line[i] == ' ' && spaces < 3) {
            spaces++
            i++
        }
        if (i >= line.length) return null
        val ch = line[i]
        if (ch != '`' && ch != '~') return null
        var count = 0
        while (i < line.length && line[i] == ch) {
            count++
            i++
        }
        if (count < 3) return null
        val info = line.substring(i).trim()
        if (ch == '`' && info.contains('`')) return null
        return FenceOpen(line.substring(0, spaces), ch, count, info)
    }

    private fun isFenceClose(line: String, fenceChar: Char, minLength: Int): Boolean {
        var i = 0
        var spaces = 0
        while (i < line.length && line[i] == ' ' && spaces < 3) {
            spaces++
            i++
        }
        if (i >= line.length || line[i] != fenceChar) return false
        var count = 0
        while (i < line.length && line[i] == fenceChar) {
            count++
            i++
        }
        if (count < minLength) return false
        while (i < line.length) {
            if (!line[i].isWhitespace()) return false
            i++
        }
        return true
    }

    private fun isThematicBreak(line: String): Boolean {
        var i = 0
        var spaces = 0
        while (i < line.length && line[i] == ' ' && spaces < 3) {
            spaces++
            i++
        }
        if (i >= line.length) return false
        val marker = line[i]
        if (marker != '*' && marker != '-' && marker != '_') return false
        var count = 0
        while (i < line.length) {
            val c = line[i]
            if (c == marker) {
                count++
            } else if (c != ' ' && c != '\t') {
                return false
            }
            i++
        }
        return count >= 3
    }

    private fun parseHeading(line: String): Triple<String, Int, String>? {
        var i = 0
        var spaces = 0
        while (i < line.length && line[i] == ' ' && spaces < 3) {
            spaces++
            i++
        }
        val indent = line.substring(0, spaces)
        var hashes = 0
        while (i < line.length && line[i] == '#' && hashes <= 6) {
            hashes++
            i++
        }
        if (hashes !in 1..6) return null

        var rest = line.substring(i).trim()
        // Strip optional closing hashes ONLY if preceded by whitespace (so "# C#" stays "# C#")
        var end = rest.length
        while (end > 0 && rest[end - 1] == '#') end--
        if (end < rest.length && (end == 0 || rest[end - 1].isWhitespace())) {
            rest = rest.substring(0, end).trimEnd()
        }
        return Triple(indent, hashes, rest)
    }

    private data class ParsedListItem(val indent: String, val marker: String, val isOrdered: Boolean, val content: String)

    private fun parseListItem(line: String): ParsedListItem? {
        var i = 0
        while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
        if (i >= line.length) return null
        val indent = line.substring(0, i)
        val c = line[i]
        if ((c == '-' || c == '*' || c == '+') && i + 1 < line.length && (line[i + 1] == ' ' || line[i + 1] == '\t')) {
            val content = line.substring(i + 2).trimStart()
            return ParsedListItem(indent, "-", false, content)
        }
        if (c.isDigit()) {
            var j = i
            while (j < line.length && line[j].isDigit() && j - i < 9) j++
            if (j < line.length && (line[j] == '.' || line[j] == ')') && j + 1 < line.length && (line[j + 1] == ' ' || line[j + 1] == '\t')) {
                val marker = line.substring(i, j + 1)
                val content = line.substring(j + 2).trimStart()
                return ParsedListItem(indent, marker, true, content)
            }
        }
        return null
    }

    private fun looksLikeTableRow(trimmed: String): Boolean {
        if (trimmed.isEmpty()) return false
        return trimmed.contains('|')
    }

    private fun isTableSeparatorRow(trimmed: String): Boolean {
        if (!trimmed.contains('|') && !trimmed.contains('-')) return false
        val cells = splitTableRow(trimmed)
        if (cells.isEmpty()) return false
        for (cell in cells) {
            val c = cell.trim()
            if (c.isEmpty()) return false
            var idx = 0
            if (c[idx] == ':') idx++
            var dashes = 0
            while (idx < c.length && c[idx] == '-') {
                dashes++
                idx++
            }
            if (dashes < 1) return false
            if (idx < c.length && c[idx] == ':') idx++
            if (idx != c.length) return false
        }
        return true
    }

    private fun parseAlignment(cell: String): TableAlignment {
        val c = cell.trim()
        val left = c.startsWith(":")
        val right = c.endsWith(":")
        return when {
            left && right -> TableAlignment.CENTER
            left -> TableAlignment.LEFT
            right -> TableAlignment.RIGHT
            else -> TableAlignment.NONE
        }
    }

    /**
     * Splits a GFM table row into trimmed cells while respecting escaped pipes (`\|`)
     * and backtick inline code spans (`` `a | b` ``).
     */
    fun splitTableRow(trimmedRow: String): List<String> {
        var s = trimmedRow
        if (s.startsWith("|")) s = s.substring(1)
        if (s.endsWith("|") && !isEscaped(s, s.length - 1)) {
            s = s.substring(0, s.length - 1)
        }

        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        var inCode = false
        var codeTickCount = 0

        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                current.append(c).append(s[i + 1])
                i += 2
                continue
            }
            if (c == '`') {
                var ticks = 0
                while (i < s.length && s[i] == '`') {
                    ticks++
                    current.append('`')
                    i++
                }
                if (!inCode) {
                    inCode = true
                    codeTickCount = ticks
                } else if (ticks == codeTickCount) {
                    inCode = false
                    codeTickCount = 0
                }
                continue
            }
            if (c == '|' && !inCode) {
                cells.add(current.toString().trim())
                current.setLength(0)
                i++
                continue
            }
            current.append(c)
            i++
        }
        cells.add(current.toString().trim())
        return cells
    }

    private fun isEscaped(s: String, index: Int): Boolean {
        var backslashes = 0
        var i = index - 1
        while (i >= 0 && s[i] == '\\') {
            backslashes++
            i--
        }
        return (backslashes and 1) == 1
    }
}
