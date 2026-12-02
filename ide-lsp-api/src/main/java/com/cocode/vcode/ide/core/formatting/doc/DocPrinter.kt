package com.cocode.vcode.ide.core.formatting.doc

import com.cocode.vcode.ide.core.formatting.EndOfLine
import com.cocode.vcode.ide.core.formatting.EolNormalizer
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.lsp.CancellationToken
import java.util.IdentityHashMap

/**
 * Result of printing a [Doc] tree, including the remapped cursor offset if a [Doc.Cursor] was present.
 */
data class PrintedDoc(
    val text: String,
    val cursorOffset: Int
)

/**
 * Iterative (stack-safe) Wadler-Lindig Doc IR layout printer.
 *
 * Uses an explicit command stack and linear-time `fits(...)` lookahead against [FormatterOptions.printWidth].
 * Supports [Doc.LineSuffix] trailing comments, [Doc.Fill], [Doc.ConditionalGroup], [Doc.Align],
 * [Doc.Trim], [Doc.BreakParent] propagation, [Doc.Cursor] tracking, and [CancellationToken].
 */
object DocPrinter {

    private enum class Mode {
        FLAT,
        BREAK
    }

    private sealed interface AlignSegment {
        data object IndentUnit : AlignSegment
        data class Spaces(val count: Int) : AlignSegment
        data class TextPrefix(val text: String) : AlignSegment
    }

    private class IndentSpec(
        val width: Int,
        val segments: List<AlignSegment>
    ) {
        fun render(useTabs: Boolean, tabWidth: Int): String {
            if (segments.isEmpty()) return ""
            val sb = StringBuilder(width)
            for (seg in segments) {
                when (seg) {
                    is AlignSegment.IndentUnit -> {
                        if (useTabs) sb.append('\t') else repeat(tabWidth) { sb.append(' ') }
                    }
                    is AlignSegment.Spaces -> repeat(seg.count) { sb.append(' ') }
                    is AlignSegment.TextPrefix -> sb.append(seg.text)
                }
            }
            return sb.toString()
        }

        fun pushIndent(tabWidth: Int): IndentSpec {
            val next = ArrayList<AlignSegment>(segments.size + 1)
            next.addAll(segments)
            next.add(AlignSegment.IndentUnit)
            return IndentSpec(width + tabWidth, next)
        }

        fun popIndent(tabWidth: Int): IndentSpec {
            if (segments.isEmpty()) return this
            val last = segments.last()
            val delta = when (last) {
                is AlignSegment.IndentUnit -> tabWidth
                is AlignSegment.Spaces -> last.count
                is AlignSegment.TextPrefix -> last.text.length
            }
            return IndentSpec((width - delta).coerceAtLeast(0), segments.dropLast(1))
        }

        fun pushSpaces(count: Int): IndentSpec {
            if (count <= 0) return this
            val next = ArrayList<AlignSegment>(segments.size + 1)
            next.addAll(segments)
            next.add(AlignSegment.Spaces(count))
            return IndentSpec(width + count, next)
        }

        fun pushPrefix(prefix: String): IndentSpec {
            if (prefix.isEmpty()) return this
            val next = ArrayList<AlignSegment>(segments.size + 1)
            next.addAll(segments)
            next.add(AlignSegment.TextPrefix(prefix))
            return IndentSpec(width + prefix.length, next)
        }

        companion object {
            val ROOT = IndentSpec(0, emptyList())
        }
    }

    private data class PrintCmd(
        val indent: IndentSpec,
        val mode: Mode,
        val doc: Doc
    )

    @JvmStatic
    @JvmOverloads
    fun print(
        doc: Doc,
        options: FormatterOptions = FormatterOptions.DEFAULT,
        token: CancellationToken? = null,
        resolvedEol: EndOfLine = options.endOfLine
    ): PrintedDoc {
        val forcedBreaks = propagateBreaks(doc, token)
        val newLine = EolNormalizer.eolString(resolvedEol)
        val widthLimit = options.printWidth
        val tabWidth = options.tabWidth
        val useTabs = options.useTabs

        val out = StringBuilder(256)
        val cmds = ArrayDeque<PrintCmd>()
        cmds.addLast(PrintCmd(IndentSpec.ROOT, Mode.BREAK, doc))

        val lineSuffixes = ArrayList<PrintCmd>()
        val groupModes = HashMap<Any, Mode>()
        var pos = 0
        var cursorOffset = -1
        var ops = 0

        while (cmds.isNotEmpty()) {
            if ((++ops and 0xFF) == 0) {
                token?.throwIfCancelled()
            }

            val cmd = cmds.removeLast()
            val indent = cmd.indent
            val mode = cmd.mode
            val node = cmd.doc

            when (node) {
                is Doc.Text -> {
                    if (node.value.isNotEmpty()) {
                        out.append(node.value)
                        val lastNl = node.value.lastIndexOf('\n')
                        pos = if (lastNl >= 0) {
                            node.value.length - lastNl - 1
                        } else {
                            pos + node.value.length
                        }
                    }
                }

                is Doc.Concat -> {
                    for (i in node.parts.size - 1 downTo 0) {
                        cmds.addLast(PrintCmd(indent, mode, node.parts[i]))
                    }
                }

                is Doc.Indent -> {
                    cmds.addLast(PrintCmd(indent.pushIndent(tabWidth), mode, node.contents))
                }

                is Doc.Dedent -> {
                    cmds.addLast(PrintCmd(indent.popIndent(tabWidth), mode, node.contents))
                }

                is Doc.Align -> {
                    val nextIndent = when {
                        node.spaces == Int.MIN_VALUE -> IndentSpec.ROOT
                        node.prefix != null -> indent.pushPrefix(node.prefix)
                        node.spaces > 0 -> indent.pushSpaces(node.spaces)
                        else -> indent
                    }
                    cmds.addLast(PrintCmd(nextIndent, mode, node.contents))
                }

                is Doc.Trim -> {
                    pos = trimTrailingHorizontalWhitespace(out, pos)
                }

                is Doc.Cursor -> {
                    cursorOffset = out.length
                }

                is Doc.BreakParent -> {
                    // Handled in propagateBreaks pre-pass.
                }

                is Doc.LineSuffix -> {
                    lineSuffixes.add(PrintCmd(indent, mode, node.contents))
                }

                is Doc.LineSuffixBoundary -> {
                    if (lineSuffixes.isNotEmpty()) {
                        cmds.addLast(PrintCmd(indent, mode, Doc.Line.HARD))
                    }
                }

                is Doc.Group -> {
                    val mustBreak = node.shouldBreak || forcedBreaks.containsKey(node)
                    val chosenMode = if (!mustBreak && fits(
                            PrintCmd(indent, Mode.FLAT, node.contents),
                            cmds,
                            widthLimit - pos,
                            tabWidth,
                            groupModes,
                            forcedBreaks,
                            hasLineSuffix = lineSuffixes.isNotEmpty()
                        )
                    ) {
                        Mode.FLAT
                    } else {
                        Mode.BREAK
                    }
                    if (node.id != null) {
                        groupModes[node.id] = chosenMode
                    }
                    cmds.addLast(PrintCmd(indent, chosenMode, node.contents))
                }

                is Doc.ConditionalGroup -> {
                    val states = node.states
                    if (states.isNotEmpty()) {
                        var chosenDoc = states.last()
                        var chosenMode = Mode.BREAK
                        if (!forcedBreaks.containsKey(node)) {
                            for (i in 0 until states.size - 1) {
                                val candidate = states[i]
                                if (fits(
                                        PrintCmd(indent, Mode.FLAT, candidate),
                                        cmds,
                                        widthLimit - pos,
                                        tabWidth,
                                        groupModes,
                                        forcedBreaks,
                                        hasLineSuffix = lineSuffixes.isNotEmpty()
                                    )
                                ) {
                                    chosenDoc = candidate
                                    chosenMode = Mode.FLAT
                                    break
                                }
                            }
                        }
                        if (node.id != null) {
                            groupModes[node.id] = chosenMode
                        }
                        cmds.addLast(PrintCmd(indent, chosenMode, chosenDoc))
                    }
                }

                is Doc.IfBreak -> {
                    val targetMode = if (node.groupId != null) {
                        groupModes[node.groupId] ?: mode
                    } else {
                        mode
                    }
                    val chosen = if (targetMode == Mode.BREAK) node.breakContents else node.flatContents
                    if (chosen != Doc.EMPTY) {
                        cmds.addLast(PrintCmd(indent, mode, chosen))
                    }
                }

                is Doc.Fill -> {
                    val parts = node.parts
                    when (parts.size) {
                        0 -> Unit
                        1 -> cmds.addLast(PrintCmd(indent, mode, parts[0]))
                        2 -> {
                            val content = parts[0]
                            val whitespace = parts[1]
                            val contentFlat = PrintCmd(indent, Mode.FLAT, content)
                            val wsFlat = PrintCmd(indent, Mode.FLAT, whitespace)
                            val contentFits = fits(contentFlat, emptyDeque(), widthLimit - pos, tabWidth, groupModes, forcedBreaks, false)
                            val pairFits = fits(wsFlat, singleDeque(contentFlat), widthLimit - pos, tabWidth, groupModes, forcedBreaks, false)
                            if (pairFits) {
                                cmds.addLast(wsFlat)
                                cmds.addLast(contentFlat)
                            } else if (contentFits) {
                                cmds.addLast(PrintCmd(indent, Mode.BREAK, whitespace))
                                cmds.addLast(contentFlat)
                            } else {
                                cmds.addLast(PrintCmd(indent, Mode.BREAK, whitespace))
                                cmds.addLast(PrintCmd(indent, Mode.BREAK, content))
                            }
                        }
                        else -> {
                            val content = parts[0]
                            val whitespace = parts[1]
                            val nextContent = parts[2]
                            val remaining = Doc.Fill(parts.subList(2, parts.size))

                            val contentFlat = PrintCmd(indent, Mode.FLAT, content)
                            val wsFlat = PrintCmd(indent, Mode.FLAT, whitespace)
                            val nextFlat = PrintCmd(indent, Mode.FLAT, nextContent)

                            val tripleQueue = ArrayDeque<PrintCmd>(2)
                            tripleQueue.addLast(wsFlat)
                            tripleQueue.addLast(contentFlat)
                            val tripleFits = fits(nextFlat, tripleQueue, widthLimit - pos, tabWidth, groupModes, forcedBreaks, false)

                            if (tripleFits) {
                                cmds.addLast(PrintCmd(indent, mode, remaining))
                                cmds.addLast(wsFlat)
                                cmds.addLast(contentFlat)
                            } else {
                                val contentFits = fits(contentFlat, emptyDeque(), widthLimit - pos, tabWidth, groupModes, forcedBreaks, false)
                                cmds.addLast(PrintCmd(indent, mode, remaining))
                                cmds.addLast(PrintCmd(indent, Mode.BREAK, whitespace))
                                cmds.addLast(PrintCmd(indent, if (contentFits) Mode.FLAT else Mode.BREAK, content))
                            }
                        }
                    }
                }

                is Doc.Line -> {
                    if (mode == Mode.FLAT && !node.hard) {
                        if (!node.soft) {
                            out.append(' ')
                            pos += 1
                        }
                    } else {
                        if (lineSuffixes.isNotEmpty()) {
                            // Flush queued suffixes before emitting this newline.
                            cmds.addLast(cmd)
                            for (i in lineSuffixes.size - 1 downTo 0) {
                                cmds.addLast(lineSuffixes[i])
                            }
                            lineSuffixes.clear()
                        } else if (node.literal) {
                            out.append(newLine)
                            pos = 0
                        } else {
                            trimTrailingHorizontalWhitespace(out, pos)
                            out.append(newLine)
                            val indentStr = indent.render(useTabs, tabWidth)
                            out.append(indentStr)
                            pos = indent.width
                        }
                    }
                }
            }

            if (cmds.isEmpty() && lineSuffixes.isNotEmpty()) {
                for (i in lineSuffixes.size - 1 downTo 0) {
                    cmds.addLast(lineSuffixes[i])
                }
                lineSuffixes.clear()
            }
        }

        val text = out.toString()
        val finalCursor = if (cursorOffset >= 0) cursorOffset.coerceIn(0, text.length) else 0
        return PrintedDoc(text = text, cursorOffset = finalCursor)
    }

    /**
     * Iterative pre-pass that marks every [Doc.Group] / [Doc.ConditionalGroup] containing
     * a [Doc.BreakParent] or a hard/literal [Doc.Line] (or a child broken group).
     */
    private fun propagateBreaks(root: Doc, token: CancellationToken?): IdentityHashMap<Doc, Boolean> {
        val broken = IdentityHashMap<Doc, Boolean>()
        data class Frame(val doc: Doc, val groupStackDepth: Int)

        val groupStack = ArrayList<Doc>()
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root, 0))
        var ops = 0

        while (stack.isNotEmpty()) {
            if ((++ops and 0xFF) == 0) {
                token?.throwIfCancelled()
            }
            val frame = stack.removeLast()
            while (groupStack.size > frame.groupStackDepth) {
                groupStack.removeAt(groupStack.size - 1)
            }

            when (val d = frame.doc) {
                is Doc.BreakParent -> markAncestorsBroken(groupStack, broken)
                is Doc.Line -> if (d.hard) markAncestorsBroken(groupStack, broken)
                is Doc.Group -> {
                    if (d.shouldBreak) {
                        broken[d] = true
                        markAncestorsBroken(groupStack, broken)
                    }
                    groupStack.add(d)
                    stack.addLast(Frame(d.contents, groupStack.size))
                }
                is Doc.ConditionalGroup -> {
                    groupStack.add(d)
                    if (d.states.isNotEmpty()) {
                        stack.addLast(Frame(d.states[0], groupStack.size))
                    }
                }
                is Doc.Concat -> {
                    val depth = groupStack.size
                    for (i in d.parts.size - 1 downTo 0) {
                        stack.addLast(Frame(d.parts[i], depth))
                    }
                }
                is Doc.Indent -> stack.addLast(Frame(d.contents, groupStack.size))
                is Doc.Dedent -> stack.addLast(Frame(d.contents, groupStack.size))
                is Doc.Align -> stack.addLast(Frame(d.contents, groupStack.size))
                is Doc.IfBreak -> {
                    val depth = groupStack.size
                    stack.addLast(Frame(d.flatContents, depth))
                    stack.addLast(Frame(d.breakContents, depth))
                }
                is Doc.Fill -> {
                    val depth = groupStack.size
                    for (i in d.parts.size - 1 downTo 0) {
                        stack.addLast(Frame(d.parts[i], depth))
                    }
                }
                is Doc.LineSuffix,
                is Doc.LineSuffixBoundary,
                is Doc.Text,
                is Doc.Trim,
                is Doc.Cursor -> Unit
            }
        }
        return broken
    }

    private fun markAncestorsBroken(groupStack: List<Doc>, broken: IdentityHashMap<Doc, Boolean>) {
        for (i in groupStack.size - 1 downTo 0) {
            val g = groupStack[i]
            if (broken.put(g, true) == true) break
        }
    }

    private fun fits(
        next: PrintCmd,
        restCommands: ArrayDeque<PrintCmd>,
        remainingWidth: Int,
        tabWidth: Int,
        groupModes: Map<Any, Mode>,
        forcedBreaks: IdentityHashMap<Doc, Boolean>,
        hasLineSuffix: Boolean
    ): Boolean {
        if (remainingWidth < 0) return false
        var width = remainingWidth
        var restIdx = restCommands.size - 1
        val localStack = ArrayDeque<PrintCmd>()
        localStack.addLast(next)
        var lineSuffixActive = hasLineSuffix

        while (width >= 0) {
            val cmd = if (localStack.isNotEmpty()) {
                localStack.removeLast()
            } else if (restIdx >= 0) {
                restCommands.elementAt(restIdx--)
            } else {
                return true
            }

            val indent = cmd.indent
            val mode = cmd.mode
            when (val doc = cmd.doc) {
                is Doc.Text -> {
                    val nl = doc.value.indexOf('\n')
                    if (nl >= 0) {
                        width -= nl
                        return width >= 0
                    }
                    width -= doc.value.length
                }
                is Doc.Concat -> {
                    for (i in doc.parts.size - 1 downTo 0) {
                        localStack.addLast(PrintCmd(indent, mode, doc.parts[i]))
                    }
                }
                is Doc.Indent -> localStack.addLast(PrintCmd(indent.pushIndent(tabWidth), mode, doc.contents))
                is Doc.Dedent -> localStack.addLast(PrintCmd(indent.popIndent(tabWidth), mode, doc.contents))
                is Doc.Align -> {
                    val nextIndent = when {
                        doc.spaces == Int.MIN_VALUE -> IndentSpec.ROOT
                        doc.prefix != null -> indent.pushPrefix(doc.prefix)
                        doc.spaces > 0 -> indent.pushSpaces(doc.spaces)
                        else -> indent
                    }
                    localStack.addLast(PrintCmd(nextIndent, mode, doc.contents))
                }
                is Doc.Group -> {
                    val groupMode = if (doc.shouldBreak || forcedBreaks.containsKey(doc)) Mode.BREAK else mode
                    localStack.addLast(PrintCmd(indent, groupMode, doc.contents))
                }
                is Doc.ConditionalGroup -> {
                    if (doc.states.isNotEmpty()) {
                        localStack.addLast(PrintCmd(indent, mode, doc.states.first()))
                    }
                }
                is Doc.IfBreak -> {
                    val targetMode = if (doc.groupId != null) groupModes[doc.groupId] ?: mode else mode
                    val branch = if (targetMode == Mode.BREAK) doc.breakContents else doc.flatContents
                    if (branch != Doc.EMPTY) {
                        localStack.addLast(PrintCmd(indent, mode, branch))
                    }
                }
                is Doc.Fill -> {
                    for (i in doc.parts.size - 1 downTo 0) {
                        localStack.addLast(PrintCmd(indent, mode, doc.parts[i]))
                    }
                }
                is Doc.Line -> {
                    if (mode == Mode.FLAT && !doc.hard) {
                        if (!doc.soft) width -= 1
                    } else {
                        return true
                    }
                }
                is Doc.LineSuffix -> {
                    lineSuffixActive = true
                }
                is Doc.LineSuffixBoundary -> {
                    if (lineSuffixActive) return false
                }
                is Doc.BreakParent -> return false
                is Doc.Trim,
                is Doc.Cursor -> Unit
            }
        }
        return false
    }

    private fun trimTrailingHorizontalWhitespace(sb: StringBuilder, currentPos: Int): Int {
        var pos = currentPos
        while (sb.isNotEmpty()) {
            val last = sb[sb.length - 1]
            if (last == ' ' || last == '\t') {
                sb.deleteCharAt(sb.length - 1)
                if (pos > 0) pos--
            } else {
                break
            }
        }
        return pos
    }

    private fun emptyDeque(): ArrayDeque<PrintCmd> = ArrayDeque(0)

    private fun singleDeque(cmd: PrintCmd): ArrayDeque<PrintCmd> {
        val d = ArrayDeque<PrintCmd>(1)
        d.addLast(cmd)
        return d
    }
}
