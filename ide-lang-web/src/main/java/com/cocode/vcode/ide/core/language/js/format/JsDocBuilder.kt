package com.cocode.vcode.ide.core.language.js.format

import com.cocode.vcode.ide.core.formatting.ArrowParens
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.QuoteProps
import com.cocode.vcode.ide.core.formatting.TrailingComma
import com.cocode.vcode.ide.core.formatting.doc.Doc
import com.cocode.vcode.ide.core.formatting.doc.breakParent
import com.cocode.vcode.ide.core.formatting.doc.concat
import com.cocode.vcode.ide.core.formatting.doc.group
import com.cocode.vcode.ide.core.formatting.doc.hardline
import com.cocode.vcode.ide.core.formatting.doc.ifBreak
import com.cocode.vcode.ide.core.formatting.doc.indent
import com.cocode.vcode.ide.core.formatting.doc.join
import com.cocode.vcode.ide.core.formatting.doc.line
import com.cocode.vcode.ide.core.formatting.doc.lineSuffix
import com.cocode.vcode.ide.core.formatting.doc.softline
import com.cocode.vcode.ide.core.formatting.doc.text
import com.cocode.vcode.ide.core.language.js.format.JsFormatLexer.TokType
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ArrayExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ArrowFuncExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.AsOrSatisfiesExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.BinaryExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.BlockStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.CallExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ClassDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ClassExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ClassMember
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ConditionalExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.DoWhileStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.EmptyStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.EnumDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ExportDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.Expr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ExprStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ForStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.FuncExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.FunctionDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.IdentExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.IfStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ImportDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.InterfaceDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JsNode
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JsxChild
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JsxElement
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JsxExprContainer
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JsxText
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.JumpStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.LabeledStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.LiteralExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.MemberExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.NonNullExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ObjectExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.Param
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ParenExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.Program
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ReturnStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.SpreadExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.Stmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.SwitchStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.TaggedTemplateExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.TemplateExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.ThrowStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.TryStmt
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.TypeAliasDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.UnaryExpr
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.VarDecl
import com.cocode.vcode.ide.core.language.js.format.JsFormatParser.WhileStmt

/**
 * Converts a [JsFormatParser.Program] AST with attached comments into a Wadler-Lindig [Doc] tree,
 * honoring every JS/TS/JSX option in [FormatterOptions].
 */
object JsDocBuilder {

    private val IDENTIFIER_KEY_REGEX = Regex("^[a-zA-Z_$][a-zA-Z0-9_$]*$")

    fun build(program: Program, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        buildStmtList(program.body, program.danglingComments, source, options, parts)
        if (parts.isNotEmpty()) {
            parts.add(hardline)
        }
        return concat(parts)
    }

    private fun semi(options: FormatterOptions): Doc =
        if (options.semi) text(";") else Doc.EMPTY

    private fun trailingCommaDoc(options: FormatterOptions, isTypeOrParams: Boolean = false): Doc =
        when (options.trailingComma) {
            TrailingComma.ALL -> ifBreak(text(","), Doc.EMPTY)
            TrailingComma.ES5 -> if (isTypeOrParams) Doc.EMPTY else ifBreak(text(","), Doc.EMPTY)
            TrailingComma.NONE -> Doc.EMPTY
        }

    private fun buildStmtList(
        stmts: List<Stmt>,
        danglingComments: List<JsFormatLexer.Comment>,
        source: String,
        options: FormatterOptions,
        out: MutableList<Doc>
    ) {
        for (i in stmts.indices) {
            val s = stmts[i]
            if (i > 0) {
                out.add(hardline)
                if (s.hasBlankLineBefore && s.leadingComments.none { it.hasBlankLineBefore }) {
                    out.add(hardline)
                }
            }
            out.add(wrapWithComments(s, source) { buildStmt(s, source, options) })
        }
        for (c in danglingComments) {
            if (out.isNotEmpty()) {
                out.add(hardline)
                if (c.hasBlankLineBefore) out.add(hardline)
            }
            out.add(text(c.text))
        }
    }

    private inline fun wrapWithComments(
        node: JsNode,
        source: String,
        buildBody: () -> Doc
    ): Doc {
        val parts = ArrayList<Doc>()
        for (i in node.leadingComments.indices) {
            val c = node.leadingComments[i]
            if (i > 0 && c.hasBlankLineBefore) parts.add(hardline)
            if (c.isBlock && !c.text.contains('\n') && !c.hasNewlineBefore) {
                parts.add(text(c.text))
                parts.add(text(" "))
            } else {
                parts.add(text(c.text))
                parts.add(hardline)
            }
        }
        if (node.ignored) {
            parts.add(text(source.substring(node.start, node.end).trim()))
        } else {
            parts.add(buildBody())
        }
        node.trailingComment?.let { tc ->
            parts.add(lineSuffix(text(" ${tc.text}")))
        }
        return concat(parts)
    }

    private fun buildStmt(stmt: Stmt, source: String, options: FormatterOptions): Doc = when (stmt) {
        is EmptyStmt -> text(";")
        is BlockStmt -> buildBlock(stmt, source, options)
        is ExprStmt -> concat(buildExpr(stmt.expr, source, options), semi(options))
        is ImportDecl -> buildImportDecl(stmt, options)
        is ExportDecl -> buildExportDecl(stmt, source, options)
        is VarDecl -> buildVarDecl(stmt, source, options, withSemi = true)
        is FunctionDecl -> buildFunctionDecl(stmt, source, options)
        is ClassDecl -> buildClassDecl(stmt, source, options)
        is InterfaceDecl -> buildInterfaceDecl(stmt)
        is TypeAliasDecl -> concat(
            text(buildString {
                if (stmt.isDeclare) append("declare ")
                append("type ").append(stmt.name)
                if (stmt.typeParams != null) append(normalizeTypeText(stmt.typeParams))
                append(" = ").append(normalizeTypeText(stmt.rawType))
            }),
            semi(options)
        )
        is EnumDecl -> buildEnumDecl(stmt, source, options)
        is IfStmt -> buildIfStmt(stmt, source, options)
        is ForStmt -> buildForStmt(stmt, source, options)
        is WhileStmt -> concat(
            text("while ("),
            buildExpr(stmt.test, source, options),
            text(") "),
            wrapWithComments(stmt.body, source) { buildStmt(stmt.body, source, options) }
        )
        is DoWhileStmt -> concat(
            text("do "),
            wrapWithComments(stmt.body, source) { buildStmt(stmt.body, source, options) },
            text(" while ("),
            buildExpr(stmt.test, source, options),
            text(")"),
            semi(options)
        )
        is SwitchStmt -> buildSwitchStmt(stmt, source, options)
        is TryStmt -> buildTryStmt(stmt, source, options)
        is ReturnStmt -> if (stmt.argument == null) {
            concat(text("return"), semi(options))
        } else {
            concat(text("return "), buildExpr(stmt.argument, source, options), semi(options))
        }
        is ThrowStmt -> concat(text("throw "), buildExpr(stmt.argument, source, options), semi(options))
        is JumpStmt -> if (stmt.label != null) {
            concat(text("${stmt.keyword} ${stmt.label}"), semi(options))
        } else {
            concat(text(stmt.keyword), semi(options))
        }
        is LabeledStmt -> concat(
            text("${stmt.label}: "),
            wrapWithComments(stmt.body, source) { buildStmt(stmt.body, source, options) }
        )
    }

    private fun buildBlock(block: BlockStmt, source: String, options: FormatterOptions): Doc {
        if (block.statements.isEmpty() && block.danglingComments.isEmpty()) {
            return text("{}")
        }
        val inner = ArrayList<Doc>()
        buildStmtList(block.statements, block.danglingComments, source, options, inner)
        return concat(
            text("{"),
            indent(concat(hardline, concat(inner))),
            hardline,
            text("}")
        )
    }

    private fun buildImportDecl(decl: ImportDecl, options: FormatterOptions): Doc {
        val prefixParts = ArrayList<Doc>()
        prefixParts.add(text(if (decl.isType) "import type " else "import "))

        val srcLiteral = formatStringLiteral(decl.source, options.singleQuote)
        if (decl.defaultImport == null && decl.namespaceImport == null && decl.namedImports.isEmpty()) {
            prefixParts.add(text(srcLiteral))
            prefixParts.add(semi(options))
            return concat(prefixParts)
        }

        val clauses = ArrayList<Doc>()
        if (decl.defaultImport != null) {
            clauses.add(text(decl.defaultImport))
        }
        if (decl.namespaceImport != null) {
            clauses.add(text("* as ${decl.namespaceImport}"))
        }
        if (decl.namedImports.isNotEmpty()) {
            val specDocs = decl.namedImports.map { s ->
                val base = buildString {
                    if (s.isType) append("type ")
                    append(s.imported)
                    if (s.local != null) append(" as ").append(s.local)
                }
                text(base)
            }
            val edge = if (options.bracketSpacing) line else softline
            val namedGroup = group(
                concat(
                    text("{"),
                    indent(concat(edge, join(concat(text(","), line), specDocs), trailingCommaDoc(options))),
                    edge,
                    text("}")
                )
            )
            clauses.add(namedGroup)
        }

        prefixParts.add(join(text(", "), clauses))
        prefixParts.add(text(" from $srcLiteral"))
        prefixParts.add(semi(options))
        return group(concat(prefixParts))
    }

    private fun buildExportDecl(decl: ExportDecl, source: String, options: FormatterOptions): Doc {
        if (decl.isDefault) {
            if (decl.declaration != null) {
                return concat(
                    text("export default "),
                    wrapWithComments(decl.declaration, source) { buildStmt(decl.declaration, source, options) }
                )
            }
            return concat(
                text("export default "),
                buildExpr(decl.expr!!, source, options),
                semi(options)
            )
        }
        if (decl.isAll) {
            val srcLit = formatStringLiteral(decl.source ?: "\"\"", options.singleQuote)
            val kw = if (decl.isType) "export type * " else "export * "
            val alias = if (decl.namespaceAlias != null) "as ${decl.namespaceAlias} " else ""
            return concat(text("${kw}${alias}from $srcLit"), semi(options))
        }
        if (decl.declaration != null) {
            return concat(
                text("export "),
                wrapWithComments(decl.declaration, source) { buildStmt(decl.declaration, source, options) }
            )
        }
        val specDocs = decl.specifiers.map { s ->
            val str = buildString {
                if (s.isType) append("type ")
                append(s.local)
                if (s.exported != null) append(" as ").append(s.exported)
            }
            text(str)
        }
        val edge = if (options.bracketSpacing) line else softline
        val namedGroup = group(
            concat(
                text(if (decl.isType) "export type {" else "export {"),
                indent(concat(edge, join(concat(text(","), line), specDocs), trailingCommaDoc(options))),
                edge,
                text("}"),
                if (decl.source != null) text(" from ${formatStringLiteral(decl.source, options.singleQuote)}") else Doc.EMPTY,
                semi(options)
            )
        )
        return namedGroup
    }

    private fun buildVarDecl(decl: VarDecl, source: String, options: FormatterOptions, withSemi: Boolean): Doc {
        val parts = ArrayList<Doc>()
        if (decl.isDeclare) parts.add(text("declare "))
        parts.add(text("${decl.kind} "))
        val declDocs = decl.declarations.map { d ->
            val p = ArrayList<Doc>()
            p.add(text(formatBindingPattern(d.id, options)))
            if (d.definite) p.add(text("!"))
            if (d.typeAnnotation != null) p.add(text(": ${normalizeTypeText(d.typeAnnotation)}"))
            if (d.init != null) {
                p.add(text(" = "))
                p.add(buildExpr(d.init, source, options))
            }
            concat(p)
        }
        parts.add(join(text(", "), declDocs))
        if (withSemi) parts.add(semi(options))
        return concat(parts)
    }

    private fun buildFunctionDecl(decl: FunctionDecl, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        for (d in decl.decorators) {
            parts.add(text(d))
            parts.add(hardline)
        }
        val header = StringBuilder()
        if (decl.isDeclare) header.append("declare ")
        if (decl.isAsync) header.append("async ")
        header.append("function")
        if (decl.isGenerator) header.append("*")
        if (decl.name != null) header.append(" ").append(decl.name)
        if (decl.typeParams != null) header.append(normalizeTypeText(decl.typeParams))
        parts.add(text(header.toString()))
        parts.add(buildParamsGroup(decl.params, source, options))
        if (decl.returnType != null) parts.add(text(": ${normalizeTypeText(decl.returnType)}"))
        if (decl.body != null) {
            parts.add(text(" "))
            parts.add(buildBlock(decl.body, source, options))
        } else {
            parts.add(semi(options))
        }
        return concat(parts)
    }

    private fun buildParamsGroup(params: List<Param>, source: String, options: FormatterOptions): Doc {
        if (params.isEmpty()) return text("()")
        val paramDocs = params.map { p ->
            val sb = ArrayList<Doc>()
            if (p.isRest) sb.add(text("..."))
            sb.add(text(formatBindingPattern(p.nameOrPattern, options)))
            if (p.optional) sb.add(text("?"))
            if (p.typeAnnotation != null) sb.add(text(": ${normalizeTypeText(p.typeAnnotation)}"))
            if (p.defaultValue != null) {
                sb.add(text(" = "))
                sb.add(buildExpr(p.defaultValue, source, options))
            }
            concat(sb)
        }
        return group(
            concat(
                text("("),
                indent(concat(softline, join(concat(text(","), line), paramDocs), trailingCommaDoc(options, isTypeOrParams = true))),
                softline,
                text(")")
            )
        )
    }

    private fun buildClassDecl(decl: ClassDecl, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        for (d in decl.decorators) {
            parts.add(text(d))
            parts.add(hardline)
        }
        val header = StringBuilder()
        if (decl.isDeclare) header.append("declare ")
        if (decl.isAbstract) header.append("abstract ")
        header.append("class")
        if (decl.name != null) header.append(" ").append(decl.name)
        if (decl.typeParams != null) header.append(normalizeTypeText(decl.typeParams))
        if (decl.superClass != null) header.append(" extends ").append(decl.superClass)
        if (decl.implementsList.isNotEmpty()) header.append(" implements ").append(decl.implementsList.joinToString(", "))
        parts.add(text("$header "))

        if (decl.members.isEmpty() && decl.danglingComments.isEmpty()) {
            parts.add(text("{}"))
            return concat(parts)
        }

        val memberDocs = ArrayList<Doc>()
        for (i in decl.members.indices) {
            val m = decl.members[i]
            if (i > 0) {
                memberDocs.add(hardline)
                if (m.hasBlankLineBefore) memberDocs.add(hardline)
            }
            memberDocs.add(wrapWithComments(m, source) { buildClassMember(m, source, options) })
        }
        for (c in decl.danglingComments) {
            if (memberDocs.isNotEmpty()) memberDocs.add(hardline)
            memberDocs.add(text(c.text))
        }
        parts.add(text("{"))
        parts.add(indent(concat(hardline, concat(memberDocs))))
        parts.add(hardline)
        parts.add(text("}"))
        return concat(parts)
    }

    private fun buildClassMember(m: ClassMember, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        for (d in m.decorators) {
            parts.add(text(d))
            parts.add(hardline)
        }
        if (m.isStaticBlock && m.body != null) {
            parts.add(text("static "))
            parts.add(buildBlock(m.body, source, options))
            return concat(parts)
        }
        val prefix = StringBuilder()
        for (mod in m.modifiers) {
            if (mod == "*") continue
            prefix.append(mod).append(" ")
        }
        if (m.kind == "get" || m.kind == "set") prefix.append(m.kind).append(" ")
        if ("*" in m.modifiers) prefix.append("*")
        prefix.append(m.key ?: "")

        if (m.kind == "field") {
            parts.add(text(prefix.toString()))
            if (m.typeAnnotation != null) parts.add(text(": ${normalizeTypeText(m.typeAnnotation)}"))
            if (m.init != null) {
                parts.add(text(" = "))
                parts.add(buildExpr(m.init, source, options))
            }
            parts.add(semi(options))
        } else {
            if (m.typeParams != null) prefix.append(m.typeParams)
            parts.add(text(prefix.toString()))
            parts.add(buildParamsGroup(m.params ?: emptyList(), source, options))
            if (m.returnType != null) parts.add(text(": ${normalizeTypeText(m.returnType)}"))
            if (m.body != null) {
                parts.add(text(" "))
                parts.add(buildBlock(m.body, source, options))
            } else {
                parts.add(semi(options))
            }
        }
        return concat(parts)
    }

    private fun buildInterfaceDecl(decl: InterfaceDecl): Doc {
        val header = StringBuilder()
        if (decl.isDeclare) header.append("declare ")
        header.append("interface ").append(decl.name)
        if (decl.typeParams != null) header.append(normalizeTypeText(decl.typeParams))
        if (decl.extendsList.isNotEmpty()) header.append(" extends ").append(decl.extendsList.joinToString(", "))
        header.append(" ").append(decl.rawBody)
        return text(header.toString())
    }

    private fun buildEnumDecl(decl: EnumDecl, source: String, options: FormatterOptions): Doc {
        val header = StringBuilder()
        if (decl.isDeclare) header.append("declare ")
        if (decl.isConst) header.append("const ")
        header.append("enum ").append(decl.name).append(" ")
        if (decl.members.isEmpty()) return text("$header{}")
        val memDocs = decl.members.map { m ->
            if (m.init != null) {
                concat(text("${m.name} = "), buildExpr(m.init, source, options))
            } else {
                text(m.name)
            }
        }
        return concat(
            text("$header{"),
            indent(concat(hardline, join(concat(text(","), hardline), memDocs), if (options.trailingComma != TrailingComma.NONE) text(",") else Doc.EMPTY)),
            hardline,
            text("}")
        )
    }

    private fun buildIfStmt(stmt: IfStmt, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        parts.add(text("if ("))
        parts.add(buildExpr(stmt.test, source, options))
        parts.add(text(") "))
        parts.add(wrapWithComments(stmt.consequent, source) { buildStmt(stmt.consequent, source, options) })
        if (stmt.alternate != null) {
            parts.add(if (stmt.consequent is BlockStmt) text(" else ") else concat(hardline, text("else ")))
            parts.add(wrapWithComments(stmt.alternate, source) { buildStmt(stmt.alternate, source, options) })
        }
        return concat(parts)
    }

    private fun buildForStmt(stmt: ForStmt, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        parts.add(text(if (stmt.isAwait) "for await (" else "for ("))
        if (stmt.kind == "in" || stmt.kind == "of") {
            if (stmt.initVar != null) {
                parts.add(buildVarDecl(stmt.initVar, source, options, withSemi = false))
            } else {
                parts.add(text(stmt.leftRaw ?: ""))
            }
            parts.add(text(" ${stmt.kind} "))
            parts.add(buildExpr(stmt.right!!, source, options))
        } else {
            if (stmt.initVar != null) {
                parts.add(buildVarDecl(stmt.initVar, source, options, withSemi = false))
            } else if (stmt.initExpr != null) {
                parts.add(buildExpr(stmt.initExpr, source, options))
            }
            parts.add(text(";"))
            if (stmt.test != null) {
                parts.add(text(" "))
                parts.add(buildExpr(stmt.test, source, options))
            }
            parts.add(text(";"))
            if (stmt.update != null) {
                parts.add(text(" "))
                parts.add(buildExpr(stmt.update, source, options))
            }
        }
        parts.add(text(") "))
        parts.add(wrapWithComments(stmt.body, source) { buildStmt(stmt.body, source, options) })
        return concat(parts)
    }

    private fun buildSwitchStmt(stmt: SwitchStmt, source: String, options: FormatterOptions): Doc {
        val caseDocs = ArrayList<Doc>()
        for (i in stmt.cases.indices) {
            val c = stmt.cases[i]
            if (i > 0) {
                caseDocs.add(hardline)
                if (c.hasBlankLineBefore) caseDocs.add(hardline)
            }
            val header = if (c.test != null) {
                concat(text("case "), buildExpr(c.test, source, options), text(":"))
            } else {
                text("default:")
            }
            if (c.consequent.isEmpty()) {
                caseDocs.add(header)
            } else {
                val stmtsDoc = ArrayList<Doc>()
                buildStmtList(c.consequent, emptyList(), source, options, stmtsDoc)
                caseDocs.add(concat(header, indent(concat(hardline, concat(stmtsDoc)))))
            }
        }
        return concat(
            text("switch ("),
            buildExpr(stmt.discriminant, source, options),
            text(") {"),
            if (caseDocs.isEmpty()) Doc.EMPTY else indent(concat(hardline, concat(caseDocs))),
            hardline,
            text("}")
        )
    }

    private fun buildTryStmt(stmt: TryStmt, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        parts.add(text("try "))
        parts.add(buildBlock(stmt.block, source, options))
        if (stmt.handler != null) {
            parts.add(text(" catch"))
            if (stmt.handler.param != null) parts.add(text(" (${stmt.handler.param})"))
            parts.add(text(" "))
            parts.add(buildBlock(stmt.handler.body, source, options))
        }
        if (stmt.finalizer != null) {
            parts.add(text(" finally "))
            parts.add(buildBlock(stmt.finalizer, source, options))
        }
        return concat(parts)
    }

    // --- Expressions ---
    private fun buildExpr(expr: Expr, source: String, options: FormatterOptions): Doc {
        return wrapWithComments(expr, source) {
            when (expr) {
                is IdentExpr -> text(expr.name)
                is LiteralExpr -> when (expr.tokType) {
                    TokType.STRING -> text(formatStringLiteral(expr.raw, options.singleQuote))
                    else -> text(expr.raw)
                }
                is TemplateExpr -> buildTemplateExpr(expr, source, options)
                is TaggedTemplateExpr -> concat(buildExpr(expr.tag, source, options), buildTemplateExpr(expr.template, source, options))
                is ArrayExpr -> buildArrayExpr(expr, source, options)
                is ObjectExpr -> buildObjectExpr(expr, source, options)
                is SpreadExpr -> concat(text("..."), buildExpr(expr.argument, source, options))
                is ParenExpr -> concat(text("("), buildExpr(expr.expr, source, options), text(")"))
                is UnaryExpr -> if (expr.prefix) {
                    val space = if (expr.op.first().isLetter()) " " else ""
                    concat(text("${expr.op}$space"), buildExpr(expr.argument, source, options))
                } else {
                    concat(buildExpr(expr.argument, source, options), text(expr.op))
                }
                is BinaryExpr -> if (expr.op == ",") {
                    concat(buildExpr(expr.left, source, options), text(", "), buildExpr(expr.right, source, options))
                } else {
                    concat(buildExpr(expr.left, source, options), text(" ${expr.op} "), buildExpr(expr.right, source, options))
                }
                is ConditionalExpr -> group(
                    concat(
                        buildExpr(expr.test, source, options),
                        indent(concat(line, text("? "), buildExpr(expr.consequent, source, options), line, text(": "), buildExpr(expr.alternate, source, options)))
                    )
                )
                is AsOrSatisfiesExpr -> concat(buildExpr(expr.expr, source, options), text(" ${expr.op} ${expr.typeText}"))
                is NonNullExpr -> concat(buildExpr(expr.expr, source, options), text("!"))
                is MemberExpr, is CallExpr -> buildChainOrCall(expr, source, options)
                is ArrowFuncExpr -> buildArrowFunc(expr, source, options)
                is FuncExpr -> buildFuncExpr(expr, source, options)
                is ClassExpr -> buildClassDecl(expr.decl, source, options)
                is JsxElement -> buildJsxElement(expr, source, options)
            }
        }
    }

    private fun buildTemplateExpr(expr: TemplateExpr, source: String, options: FormatterOptions): Doc {
        if (expr.expressions.isEmpty()) return text(expr.quasis.firstOrNull() ?: "``")
        val parts = ArrayList<Doc>()
        for (i in expr.expressions.indices) {
            parts.add(text(expr.quasis[i]))
            parts.add(buildExpr(expr.expressions[i], source, options))
        }
        parts.add(text(expr.quasis.last()))
        return concat(parts)
    }

    private fun buildArrayExpr(arr: ArrayExpr, source: String, options: FormatterOptions): Doc {
        if (arr.elements.isEmpty() && arr.danglingComments.isEmpty()) return text("[]")
        val hasComments = arr.danglingComments.isNotEmpty() || arr.elements.any {
            it != null && (it.leadingComments.isNotEmpty() || it.trailingComment != null)
        }
        val elemDocs = arr.elements.map { e ->
            if (e == null) Doc.EMPTY else buildExpr(e, source, options)
        }
        val inner = ArrayList<Doc>()
        inner.add(join(concat(text(","), line), elemDocs))
        if (arr.elements.lastOrNull() == null) inner.add(text(","))
        else inner.add(trailingCommaDoc(options))
        for (c in arr.danglingComments) {
            inner.add(hardline)
            inner.add(text(c.text))
        }
        if (hasComments) inner.add(breakParent)
        return group(
            concat(text("["), indent(concat(softline, concat(inner))), softline, text("]")),
            shouldBreak = hasComments
        )
    }

    private fun buildObjectExpr(obj: ObjectExpr, source: String, options: FormatterOptions): Doc {
        if (obj.properties.isEmpty() && obj.danglingComments.isEmpty()) return text("{}")

        val quoteMode = determineObjectQuoteMode(obj, options)
        val hasComments = obj.danglingComments.isNotEmpty() || obj.properties.any {
            it.leadingComments.isNotEmpty() || it.trailingComment != null
        }

        val propDocs = obj.properties.map { p ->
            wrapWithComments(p, source) {
                if (p.isSpread) {
                    concat(text("..."), buildExpr(p.value!!, source, options))
                } else {
                    val keyDoc = if (p.isComputed) {
                        concat(text("["), buildExpr(p.keyExpr!!, source, options), text("]"))
                    } else {
                        text(formatObjectKey(p.key ?: "", quoteMode, options.singleQuote))
                    }
                    when {
                        p.kind == "method" || p.kind == "get" || p.kind == "set" -> {
                            val prefixStr = buildString {
                                if (p.isAsync) append("async ")
                                if (p.kind == "get" || p.kind == "set") append("${p.kind} ")
                                if (p.isGenerator) append("*")
                            }
                            concat(
                                if (prefixStr.isEmpty()) Doc.EMPTY else text(prefixStr),
                                keyDoc,
                                buildParamsGroup(p.methodParams ?: emptyList(), source, options),
                                if (p.methodReturnType != null) text(": ${p.methodReturnType}") else Doc.EMPTY,
                                text(" "),
                                buildBlock(p.methodBody!!, source, options)
                            )
                        }
                        p.shorthand -> if (p.value != null) {
                            concat(keyDoc, text(" = "), buildExpr(p.value, source, options))
                        } else {
                            keyDoc
                        }
                        else -> concat(keyDoc, text(": "), buildExpr(p.value!!, source, options))
                    }
                }
            }
        }

        val inner = ArrayList<Doc>()
        for (i in propDocs.indices) {
            if (i > 0) {
                inner.add(text(","))
                inner.add(line)
                if (obj.properties[i].hasBlankLineBefore) inner.add(hardline)
            }
            inner.add(propDocs[i])
        }
        if (obj.properties.isNotEmpty()) inner.add(trailingCommaDoc(options))
        for (c in obj.danglingComments) {
            inner.add(hardline)
            inner.add(text(c.text))
        }
        if (hasComments) inner.add(breakParent)

        val edge = if (options.bracketSpacing) line else softline
        return group(
            concat(text("{"), indent(concat(edge, concat(inner))), edge, text("}")),
            shouldBreak = hasComments || obj.isMultiline
        )
    }

    private fun formatBindingPattern(raw: String, options: FormatterOptions): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return raw
        val sb = StringBuilder(trimmed.length + 8)
        var i = 0
        val len = trimmed.length
        while (i < len) {
            val c = trimmed[i]
            if (c == '"' || c == '\'' || c == '`') {
                sb.append(c)
                i++
                while (i < len) {
                    val sc = trimmed[i]
                    sb.append(sc)
                    if (sc == '\\' && i + 1 < len) {
                        i++
                        sb.append(trimmed[i])
                    } else if (sc == c) {
                        i++
                        break
                    }
                    i++
                }
                continue
            }
            if (c.isWhitespace()) {
                while (i < len && trimmed[i].isWhitespace()) i++
                continue
            }
            when (c) {
                '{' -> {
                    sb.append('{')
                    val nextNonWs = nextNonWsChar(trimmed, i + 1)
                    if (options.bracketSpacing && nextNonWs != '}' && nextNonWs != null) {
                        sb.append(' ')
                    }
                }
                '}' -> {
                    val prevNonWs = if (sb.isNotEmpty()) sb[sb.length - 1] else '\u0000'
                    if (options.bracketSpacing && prevNonWs != '{' && prevNonWs != ' ') {
                        sb.append(' ')
                    }
                    sb.append('}')
                }
                ',' -> sb.append(", ")
                ':' -> sb.append(": ")
                '=' -> sb.append(" = ")
                '.' -> {
                    if (i + 2 < len && trimmed[i + 1] == '.' && trimmed[i + 2] == '.') {
                        sb.append("...")
                        i += 2
                    } else {
                        sb.append(c)
                    }
                }
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    private fun nextNonWsChar(s: String, start: Int): Char? {
        var i = start
        while (i < s.length) {
            if (!s[i].isWhitespace()) return s[i]
            i++
        }
        return null
    }

    private fun determineObjectQuoteMode(obj: ObjectExpr, options: FormatterOptions): QuoteProps {
        if (options.quoteProps != QuoteProps.CONSISTENT) return options.quoteProps
        val anyRequiresQuotes = obj.properties.any { p ->
            !p.isSpread && !p.isComputed && p.key != null && !isSimpleIdentifierKey(p.key) && !isNumericKey(p.key)
        }
        return if (anyRequiresQuotes) QuoteProps.CONSISTENT else QuoteProps.AS_NEEDED
    }

    private fun formatObjectKey(rawKey: String, mode: QuoteProps, singleQuote: Boolean): String {
        val isQuoted = (rawKey.startsWith("\"") && rawKey.endsWith("\"")) || (rawKey.startsWith("'") && rawKey.endsWith("'"))
        if (!isQuoted) {
            return if (mode == QuoteProps.CONSISTENT && !isSimpleIdentifierKey(rawKey)) {
                formatStringLiteral("\"$rawKey\"", singleQuote)
            } else if (mode == QuoteProps.CONSISTENT) {
                formatStringLiteral("\"$rawKey\"", singleQuote)
            } else {
                rawKey
            }
        }
        val inner = rawKey.substring(1, rawKey.length - 1)
        return when (mode) {
            QuoteProps.PRESERVE -> rawKey
            QuoteProps.CONSISTENT -> formatStringLiteral(rawKey, singleQuote)
            QuoteProps.AS_NEEDED -> {
                if (isSimpleIdentifierKey(inner)) inner else formatStringLiteral(rawKey, singleQuote)
            }
        }
    }

    private fun isSimpleIdentifierKey(key: String): Boolean = IDENTIFIER_KEY_REGEX.matches(key)
    private fun isNumericKey(key: String): Boolean = key.isNotEmpty() && key.all { it.isDigit() }

    private fun buildChainOrCall(expr: Expr, source: String, options: FormatterOptions): Doc {
        // Flatten member/call chains to support printWidth-aware chain wrapping
        val links = ArrayList<Expr>()
        var curr: Expr = expr
        while (curr is MemberExpr || (curr is CallExpr && !curr.isNew)) {
            links.add(curr)
            curr = when (curr) {
                is MemberExpr -> curr.obj
                is CallExpr -> curr.callee
                else -> break
            }
        }
        links.reverse()

        // Count dot-member accesses; only wrap chains with >= 2 dot accesses if line exceeds printWidth
        val dotCount = links.count { it is MemberExpr && !it.computed }
        val rootDoc = if (curr is CallExpr && curr.isNew) {
            buildChainLink(curr, source, options, breakBeforeDot = false)
        } else {
            buildExpr(curr, source, options)
        }

        if (dotCount < 2) {
            val parts = ArrayList<Doc>()
            parts.add(rootDoc)
            for (link in links) {
                parts.add(buildChainLink(link, source, options, breakBeforeDot = false))
            }
            return concat(parts)
        }

        // Build groupable chain: receiver stays on first line, each `.prop` / `?.prop` can break cleanly
        val chainParts = ArrayList<Doc>()
        chainParts.add(rootDoc)
        val tailParts = ArrayList<Doc>()
        for (link in links) {
            if (link is MemberExpr && !link.computed) {
                tailParts.add(softline)
                tailParts.add(buildChainLink(link, source, options, breakBeforeDot = false))
            } else {
                tailParts.add(buildChainLink(link, source, options, breakBeforeDot = false))
            }
        }
        chainParts.add(indent(concat(tailParts)))
        return group(concat(chainParts))
    }

    private fun buildChainLink(link: Expr, source: String, options: FormatterOptions, breakBeforeDot: Boolean): Doc = when (link) {
        is MemberExpr -> if (link.computed) {
            concat(text(if (link.optional) "?.[" else "["), buildExpr(link.property!!, source, options), text("]"))
        } else {
            concat(if (breakBeforeDot) softline else Doc.EMPTY, text(if (link.optional) "?.${link.propName}" else ".${link.propName}"))
        }
        is CallExpr -> {
            val prefix = StringBuilder()
            if (link.isNew) prefix.append("new ")
            if (link.optional) prefix.append("?.")
            if (link.typeArgs != null) prefix.append(link.typeArgs)
            val argDocs = link.args.map { buildExpr(it, source, options) }
            val argsGroup = if (argDocs.isEmpty()) {
                text("()")
            } else {
                group(
                    concat(
                        text("("),
                        indent(concat(softline, join(concat(text(","), line), argDocs), trailingCommaDoc(options, isTypeOrParams = true))),
                        softline,
                        text(")")
                    )
                )
            }
            if (link.isNew) {
                concat(text("new "), buildExpr(link.callee, source, options), text(link.typeArgs ?: ""), argsGroup)
            } else {
                concat(text(prefix.toString()), argsGroup)
            }
        }
        else -> Doc.EMPTY
    }

    private fun buildArrowFunc(fn: ArrowFuncExpr, source: String, options: FormatterOptions): Doc {
        val parts = ArrayList<Doc>()
        if (fn.isAsync) parts.add(text("async "))
        if (fn.typeParams != null) parts.add(text(fn.typeParams))

        val canAvoidParens = options.arrowParens == ArrowParens.AVOID &&
            fn.typeParams == null &&
            fn.returnType == null &&
            fn.params.size == 1 &&
            !fn.params[0].isRest &&
            !fn.params[0].optional &&
            fn.params[0].typeAnnotation == null &&
            fn.params[0].defaultValue == null &&
            IDENTIFIER_KEY_REGEX.matches(fn.params[0].nameOrPattern)

        if (canAvoidParens) {
            parts.add(text(fn.params[0].nameOrPattern))
        } else {
            parts.add(buildParamsGroup(fn.params, source, options))
        }
        if (fn.returnType != null) parts.add(text(": ${fn.returnType}"))
        parts.add(text(" => "))
        if (fn.bodyBlock != null) {
            parts.add(buildBlock(fn.bodyBlock, source, options))
        } else {
            parts.add(buildExpr(fn.bodyExpr!!, source, options))
        }
        return concat(parts)
    }

    private fun buildFuncExpr(fn: FuncExpr, source: String, options: FormatterOptions): Doc {
        val header = StringBuilder()
        if (fn.isAsync) header.append("async ")
        header.append("function")
        if (fn.isGenerator) header.append("*")
        if (fn.name != null) header.append(" ").append(fn.name)
        if (fn.typeParams != null) header.append(fn.typeParams)
        return concat(
            text(header.toString()),
            buildParamsGroup(fn.params, source, options),
            if (fn.returnType != null) text(": ${fn.returnType}") else Doc.EMPTY,
            text(" "),
            buildBlock(fn.body, source, options)
        )
    }

    private fun buildJsxElement(el: JsxElement, source: String, options: FormatterOptions): Doc {
        if (el.tagName.isEmpty()) {
            // Fragment <>...</>
            val childrenDoc = buildJsxChildrenDocs(el.children, source, options)
            return if (childrenDoc.isEmpty()) {
                text("<></>")
            } else {
                group(concat(text("<>"), indent(concat(softline, concat(childrenDoc))), softline, text("</>")))
            }
        }

        val attrDocs = el.attributes.map { a ->
            if (a.isSpread) {
                concat(text("{..."), buildExpr(a.spreadExpr!!, source, options), text("}"))
            } else if (a.valueString != null) {
                text("${a.name}=${formatStringLiteral(a.valueString, options.jsxSingleQuote)}")
            } else if (a.valueExpr != null) {
                concat(text("${a.name}={"), buildExpr(a.valueExpr, source, options), text("}"))
            } else {
                text(a.name ?: "")
            }
        }

        val sep = if (options.singleAttributePerLine) hardline else line
        val openAttrs = if (attrDocs.isEmpty()) {
            Doc.EMPTY
        } else {
            indent(concat(line, join(sep, attrDocs)))
        }
        val closeBracket = if (el.selfClosing) {
            if (options.bracketSameLine) text(" />") else concat(line, text("/>"))
        } else {
            if (options.bracketSameLine || attrDocs.isEmpty()) text(">") else concat(softline, text(">"))
        }

        val openTag = group(
            concat(
                text("<${el.tagName}${el.typeArgs ?: ""}"),
                openAttrs,
                closeBracket
            )
        )

        if (el.selfClosing) return openTag
        val childrenDocs = buildJsxChildrenDocs(el.children, source, options)
        return if (childrenDocs.isEmpty()) {
            concat(openTag, text("</${el.tagName}>"))
        } else {
            group(
                concat(
                    openTag,
                    indent(concat(softline, concat(childrenDocs))),
                    softline,
                    text("</${el.tagName}>")
                )
            )
        }
    }

    private fun buildJsxChildrenDocs(children: List<JsxChild>, source: String, options: FormatterOptions): List<Doc> {
        val out = ArrayList<Doc>()
        for (i in children.indices) {
            val child = children[i]
            if (i > 0) out.add(softline)
            when (child) {
                is JsxText -> out.add(text(child.raw.trim().replace(Regex("\\s+"), " ")))
                is JsxExprContainer -> if (child.expr != null) {
                    out.add(concat(text("{"), buildExpr(child.expr, source, options), text("}")))
                } else if (child.rawComment != null) {
                    out.add(text("{${child.rawComment}}"))
                } else {
                    out.add(text("{}"))
                }
                is JsxElement -> out.add(buildJsxElement(child, source, options))
            }
        }
        return out
    }

    fun formatStringLiteral(raw: String, preferSingleQuote: Boolean): String {
        if (raw.length < 2) return raw
        val currentQuote = raw.first()
        val targetQuote = if (preferSingleQuote) '\'' else '"'
        if (currentQuote == targetQuote) return raw
        if (currentQuote != '\'' && currentQuote != '"') return raw

        val inner = raw.substring(1, raw.length - 1)
        // If inner already contains an unescaped targetQuote and no currentQuote, keep original to avoid extra escapes
        val sb = StringBuilder(inner.length + 4)
        sb.append(targetQuote)
        var i = 0
        while (i < inner.length) {
            val c = inner[i]
            if (c == '\\' && i + 1 < inner.length) {
                val next = inner[i + 1]
                if (next == currentQuote) {
                    sb.append(next)
                } else {
                    sb.append('\\').append(next)
                }
                i += 2
            } else if (c == targetQuote) {
                sb.append('\\').append(targetQuote)
                i++
            } else {
                sb.append(c)
                i++
            }
        }
        sb.append(targetQuote)
        return sb.toString()
    }

    private fun normalizeTypeText(raw: String): String {
        val sb = StringBuilder(raw.length + 8)
        var inQuote = 0.toChar()
        var i = 0
        val len = raw.length
        while (i < len) {
            val c = raw[i]
            if (inQuote != 0.toChar()) {
                sb.append(c)
                if (c == '\\' && i + 1 < len) sb.append(raw[++i])
                else if (c == inQuote) inQuote = 0.toChar()
                i++
                continue
            }
            if (c == '"' || c == '\'' || c == '`') {
                inQuote = c
                sb.append(c)
                i++
                continue
            }
            if (c == '|' || c == '&') {
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.deleteCharAt(sb.length - 1)
                sb.append(' ').append(c).append(' ')
                i++
                while (i < len && raw[i] == ' ') i++
                continue
            }
            if (c == ',') {
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.deleteCharAt(sb.length - 1)
                sb.append(", ")
                i++
                while (i < len && raw[i] == ' ') i++
                continue
            }
            if (c == '=' && i + 1 < len && raw[i + 1] == '>') {
                while (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.deleteCharAt(sb.length - 1)
                sb.append(" => ")
                i += 2
                while (i < len && raw[i] == ' ') i++
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString().trim()
    }
}
