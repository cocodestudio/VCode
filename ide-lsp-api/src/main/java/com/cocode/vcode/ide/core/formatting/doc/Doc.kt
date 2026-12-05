package com.cocode.vcode.ide.core.formatting.doc

/**
 * Wadler-Lindig intermediate document representation (Doc IR).
 * Built as a lightweight sealed hierarchy so printers can lay out nodes
 * iteratively without deep recursion.
 */
sealed interface Doc {
    data class Text(val value: String) : Doc

    data class Line(
        val soft: Boolean = false,
        val hard: Boolean = false,
        val literal: Boolean = false
    ) : Doc {
        companion object {
            @JvmField val NORMAL = Line(soft = false, hard = false, literal = false)
            @JvmField val SOFT = Line(soft = true, hard = false, literal = false)
            @JvmField val HARD = Line(soft = false, hard = true, literal = false)
            @JvmField val LITERAL = Line(soft = false, hard = true, literal = true)
        }
    }

    data class Concat(val parts: List<Doc>) : Doc

    data class Group(
        val contents: Doc,
        val shouldBreak: Boolean = false,
        val id: Any? = null
    ) : Doc

    data class ConditionalGroup(
        val states: List<Doc>,
        val id: Any? = null
    ) : Doc

    data class Indent(val contents: Doc) : Doc

    data class Dedent(val contents: Doc) : Doc

    data class Align(
        val contents: Doc,
        val spaces: Int = 0,
        val prefix: String? = null
    ) : Doc {
        companion object {
            fun root(contents: Doc): Align = Align(contents = contents, spaces = Int.MIN_VALUE, prefix = null)
        }
    }

    data class Fill(val parts: List<Doc>) : Doc

    data class IfBreak(
        val breakContents: Doc,
        val flatContents: Doc = EMPTY,
        val groupId: Any? = null
    ) : Doc

    data class LineSuffix(val contents: Doc) : Doc

    data object LineSuffixBoundary : Doc

    data object BreakParent : Doc

    data object Trim : Doc

    data class Cursor(val placeholder: Int = 0) : Doc

    companion object {
        @JvmField
        val EMPTY: Doc = Text("")
    }
}
