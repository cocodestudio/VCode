package com.cocode.vcode.ide.core.language.js.format

import com.cocode.vcode.ide.core.language.js.format.JsFormatLexer.Comment
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ArrayExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ArrowFuncExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.BinaryExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.BlockStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.CallExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ClassDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ClassExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ConditionalExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.DoWhileStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.EnumDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ExportDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ExprStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ForStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.FuncExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.FunctionDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.IfStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JsNode
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JsxElement
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.LabeledStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.MemberExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.NonNullExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ObjectExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ParenExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.Program
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ReturnStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.SpreadExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.SwitchStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.TaggedTemplateExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.TemplateExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ThrowStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.TryStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.UnaryExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.VarDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.WhileStmt

/**
 * Attaches leading, trailing (`LineSuffix`), and dangling comments to [JsFormatParser] AST nodes,
 * and marks nodes preceded by `formatter-ignore` directives as ignored.
 */
object JsCommentAttacher {

    fun attach(program: Program, comments: List<Comment>, source: String) {
        if (comments.isEmpty()) return
        for (comment in comments) {
            attachComment(program, comment, source)
        }
    }

    private fun attachComment(root: Program, comment: Comment, source: String) {
        // Walk down to the tightest enclosing container
        val container = findEnclosingContainer(root, comment.start, comment.end)
        val children = directChildrenOf(container)

        if (children.isEmpty()) {
            addDanglingComment(container, comment)
            return
        }

        // Find preceding and following sibling nodes around the comment
        var preceding: JsNode? = null
        var following: JsNode? = null
        for (child in children) {
            if (child.end <= comment.start) {
                preceding = child
            } else if (child.start >= comment.end) {
                following = child
                break
            }
        }

        // Same-line trailing comment (e.g. `const x = 1; // note`)
        if (preceding != null && !hasNewlineBetween(source, preceding.end, comment.start)) {
            if (preceding.trailingComment == null) {
                preceding.trailingComment = comment
                return
            }
        }

        // Leading comment before following node
        if (following != null) {
            following.leadingComments.add(comment)
            if (comment.isIgnoreDirective) {
                following.ignored = true
            }
            return
        }

        // Trailing/dangling comment after last child in container
        addDanglingComment(container, comment)
    }

    private fun findEnclosingContainer(node: JsNode, start: Int, end: Int): JsNode {
        var current: JsNode = node
        while (true) {
            var next: JsNode? = null
            for (child in directChildrenOf(current)) {
                if (child.start <= start && child.end >= end && isContainer(child)) {
                    next = child
                    break
                }
            }
            if (next != null) {
                current = next
            } else {
                return current
            }
        }
    }

    private fun isContainer(node: JsNode): Boolean = when (node) {
        is Program, is BlockStmt, is ObjectExpr, is ArrayExpr, is ClassDecl, is SwitchStmt, is JsxElement -> true
        is ExportDecl -> node.declaration != null
        is IfStmt -> true
        is ForStmt -> true
        is WhileStmt -> true
        is DoWhileStmt -> true
        is TryStmt -> true
        is FunctionDecl -> node.body != null
        is FuncExpr -> true
        is ArrowFuncExpr -> node.bodyBlock != null
        is ClassExpr -> true
        is ExprStmt -> isContainer(node.expr)
        is VarDecl -> node.declarations.any { it.init != null && isContainer(it.init) }
        is ReturnStmt -> node.argument != null && isContainer(node.argument)
        is CallExpr -> node.args.any { isContainer(it) } || isContainer(node.callee)
        is MemberExpr -> isContainer(node.obj)
        is BinaryExpr -> isContainer(node.left) || isContainer(node.right)
        is ParenExpr -> isContainer(node.expr)
        else -> false
    }

    private fun directChildrenOf(node: JsNode): List<JsNode> = when (node) {
        is Program -> node.body
        is BlockStmt -> node.statements
        is ObjectExpr -> node.properties
        is ArrayExpr -> node.elements.filterNotNull()
        is ClassDecl -> node.members
        is SwitchStmt -> node.cases
        is JsxElement -> node.children
        is ExportDecl -> listOfNotNull(node.declaration, node.expr)
        is ExprStmt -> listOf(node.expr)
        is VarDecl -> node.declarations.mapNotNull { it.init }
        is FunctionDecl -> listOfNotNull(node.body)
        is FuncExpr -> listOf(node.body)
        is ArrowFuncExpr -> listOfNotNull(node.bodyBlock, node.bodyExpr)
        is ClassExpr -> listOf(node.decl)
        is IfStmt -> listOfNotNull(node.consequent, node.alternate)
        is ForStmt -> listOf(node.body)
        is WhileStmt -> listOf(node.body)
        is DoWhileStmt -> listOf(node.body)
        is TryStmt -> listOfNotNull(node.block, node.handler, node.finalizer)
        is JsFormatParser.CatchClause -> listOf(node.body)
        is JsFormatParser.SwitchCase -> node.consequent
        is JsFormatParser.ClassMember -> listOfNotNull(node.body, node.init)
        is JsFormatParser.ObjectProp -> listOfNotNull(node.value, node.methodBody)
        is CallExpr -> listOf(node.callee) + node.args
        is MemberExpr -> listOfNotNull(node.obj, node.property)
        is BinaryExpr -> listOf(node.left, node.right)
        is ConditionalExpr -> listOf(node.test, node.consequent, node.alternate)
        is UnaryExpr -> listOf(node.argument)
        is ParenExpr -> listOf(node.expr)
        is SpreadExpr -> listOf(node.argument)
        is NonNullExpr -> listOf(node.expr)
        is ReturnStmt -> listOfNotNull(node.argument)
        is ThrowStmt -> listOf(node.argument)
        is LabeledStmt -> listOf(node.body)
        is TaggedTemplateExpr -> listOf(node.tag, node.template)
        is TemplateExpr -> node.expressions
        else -> emptyList()
    }

    private fun addDanglingComment(container: JsNode, comment: Comment) {
        when (container) {
            is Program -> container.danglingComments.add(comment)
            is BlockStmt -> container.danglingComments.add(comment)
            is ObjectExpr -> container.danglingComments.add(comment)
            is ArrayExpr -> container.danglingComments.add(comment)
            is ClassDecl -> container.danglingComments.add(comment)
            else -> container.leadingComments.add(comment)
        }
    }

    private fun hasNewlineBetween(src: String, start: Int, end: Int): Boolean {
        val safeEnd = end.coerceAtMost(src.length)
        for (i in start.coerceAtLeast(0) until safeEnd) {
            if (src[i] == '\n') return true
        }
        return false
    }
}
