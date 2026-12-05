@file:JvmName("DocBuilders")

package com.cocode.vcode.ide.core.formatting.doc

/**
 * Ergonomic builders for constructing Wadler-Lindig [Doc] trees.
 */
fun text(value: String): Doc = if (value.isEmpty()) Doc.EMPTY else Doc.Text(value)

val line: Doc = Doc.Line.NORMAL
val softline: Doc = Doc.Line.SOFT
val hardline: Doc = Doc.Line.HARD
val literalline: Doc = Doc.Line.LITERAL
val lineSuffixBoundary: Doc = Doc.LineSuffixBoundary
val breakParent: Doc = Doc.BreakParent
val trim: Doc = Doc.Trim
val emptyDoc: Doc = Doc.EMPTY

fun cursor(placeholder: Int = 0): Doc = Doc.Cursor(placeholder)

fun concat(vararg parts: Doc): Doc {
    if (parts.isEmpty()) return Doc.EMPTY
    if (parts.size == 1) return parts[0]
    val flat = ArrayList<Doc>(parts.size)
    for (p in parts) {
        if (p is Doc.Concat) {
            flat.addAll(p.parts)
        } else if (p != Doc.EMPTY) {
            flat.add(p)
        }
    }
    return when (flat.size) {
        0 -> Doc.EMPTY
        1 -> flat[0]
        else -> Doc.Concat(flat)
    }
}

fun concat(parts: List<Doc>): Doc {
    if (parts.isEmpty()) return Doc.EMPTY
    if (parts.size == 1) return parts[0]
    val flat = ArrayList<Doc>(parts.size)
    for (p in parts) {
        if (p is Doc.Concat) {
            flat.addAll(p.parts)
        } else if (p != Doc.EMPTY) {
            flat.add(p)
        }
    }
    return when (flat.size) {
        0 -> Doc.EMPTY
        1 -> flat[0]
        else -> Doc.Concat(flat)
    }
}

@JvmOverloads
fun group(contents: Doc, shouldBreak: Boolean = false, id: Any? = null): Doc =
    Doc.Group(contents = contents, shouldBreak = shouldBreak, id = id)

@JvmOverloads
fun conditionalGroup(states: List<Doc>, id: Any? = null): Doc {
    require(states.isNotEmpty()) { "ConditionalGroup requires at least one state" }
    return Doc.ConditionalGroup(states = states, id = id)
}

fun indent(contents: Doc): Doc = Doc.Indent(contents)

fun dedent(contents: Doc): Doc = Doc.Dedent(contents)

fun align(spaces: Int, contents: Doc): Doc = Doc.Align(contents = contents, spaces = spaces)

fun align(prefix: String, contents: Doc): Doc = Doc.Align(contents = contents, prefix = prefix)

fun dedentToRoot(contents: Doc): Doc = Doc.Align.root(contents)

fun fill(parts: List<Doc>): Doc = Doc.Fill(parts)

fun fill(vararg parts: Doc): Doc = Doc.Fill(parts.toList())

@JvmOverloads
fun ifBreak(breakContents: Doc, flatContents: Doc = Doc.EMPTY, groupId: Any? = null): Doc =
    Doc.IfBreak(breakContents = breakContents, flatContents = flatContents, groupId = groupId)

fun lineSuffix(contents: Doc): Doc = Doc.LineSuffix(contents)

fun join(separator: Doc, parts: List<Doc>): Doc {
    if (parts.isEmpty()) return Doc.EMPTY
    if (parts.size == 1) return parts[0]
    val list = ArrayList<Doc>(parts.size * 2 - 1)
    for (i in parts.indices) {
        if (i > 0) list.add(separator)
        list.add(parts[i])
    }
    return Doc.Concat(list)
}
