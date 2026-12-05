package com.cocode.vcode.ide.core.language.js.format

import com.cocode.vcode.ide.core.language.js.format.JsFormatLexer.TokType
import com.cocode.vcode.ide.core.language.js.format.JsFormatLexer.Token
import com.cocode.vcode.ide.core.lsp.CancellationToken

/**
 * Lossless recursive-descent AST parser for ES2024 JavaScript, TypeScript, and JSX/TSX.
 */
object JsFormatParser {

    sealed interface JsNode {
        val start: Int
        val end: Int
        val leadingComments: MutableList<JsFormatLexer.Comment>
        var trailingComment: JsFormatLexer.Comment?
        var ignored: Boolean
        val hasBlankLineBefore: Boolean
    }

    abstract class BaseNode(
        override val start: Int,
        override var end: Int,
        override val hasBlankLineBefore: Boolean = false
    ) : JsNode {
        override val leadingComments: MutableList<JsFormatLexer.Comment> = ArrayList()
        override var trailingComment: JsFormatLexer.Comment? = null
        override var ignored: Boolean = false
    }

    class Program(
        val body: MutableList<Stmt>,
        val danglingComments: MutableList<JsFormatLexer.Comment> = ArrayList(),
        val hasErrors: Boolean,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    sealed interface Stmt : JsNode
    sealed interface Expr : JsNode
    sealed interface PropKey : JsNode

    // --- Statements ---
    class BlockStmt(
        val statements: MutableList<Stmt>,
        val danglingComments: MutableList<JsFormatLexer.Comment> = ArrayList(),
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class EmptyStmt(start: Int, end: Int, hasBlankLineBefore: Boolean = false) :
        BaseNode(start, end, hasBlankLineBefore), Stmt

    class ExprStmt(
        val expr: Expr,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class ImportSpecifier(
        val imported: String,
        val local: String?,
        val isType: Boolean,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    class ImportDecl(
        val isType: Boolean,
        val defaultImport: String?,
        val namespaceImport: String?,
        val namedImports: List<ImportSpecifier>,
        val source: String,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class ExportSpecifier(
        val local: String,
        val exported: String?,
        val isType: Boolean,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    class ExportDecl(
        val isDefault: Boolean,
        val isType: Boolean,
        val isAll: Boolean,
        val namespaceAlias: String?,
        val declaration: Stmt?,
        val expr: Expr?,
        val specifiers: List<ExportSpecifier>,
        val source: String?,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class VarDeclarator(
        val id: String,
        val typeAnnotation: String?,
        val definite: Boolean,
        val init: Expr?,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    class VarDecl(
        val kind: String,
        val declarations: List<VarDeclarator>,
        val isDeclare: Boolean = false,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class Param(
        val text: String,
        val isRest: Boolean,
        val nameOrPattern: String,
        val optional: Boolean,
        val typeAnnotation: String?,
        val defaultValue: Expr?,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    class FunctionDecl(
        val isAsync: Boolean,
        val isGenerator: Boolean,
        val isDeclare: Boolean,
        val name: String?,
        val typeParams: String?,
        val params: List<Param>,
        val returnType: String?,
        val body: BlockStmt?,
        val decorators: List<String> = emptyList(),
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class ClassMember(
        val modifiers: List<String>,
        val isStaticBlock: Boolean,
        val kind: String, // "field", "method", "get", "set", "constructor", "staticBlock"
        val key: String?,
        val typeParams: String?,
        val params: List<Param>?,
        val returnType: String?,
        val typeAnnotation: String?,
        val init: Expr?,
        val body: BlockStmt?,
        val decorators: List<String>,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore)

    class ClassDecl(
        val isAbstract: Boolean,
        val isDeclare: Boolean,
        val name: String?,
        val typeParams: String?,
        val superClass: String?,
        val implementsList: List<String>,
        val members: List<ClassMember>,
        val danglingComments: MutableList<JsFormatLexer.Comment> = ArrayList(),
        val decorators: List<String>,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class InterfaceDecl(
        val name: String,
        val typeParams: String?,
        val extendsList: List<String>,
        val rawBody: String,
        val isDeclare: Boolean = false,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class TypeAliasDecl(
        val name: String,
        val typeParams: String?,
        val rawType: String,
        val isDeclare: Boolean = false,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class EnumMember(
        val name: String,
        val init: Expr?,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    class EnumDecl(
        val isConst: Boolean,
        val isDeclare: Boolean,
        val name: String,
        val members: List<EnumMember>,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class IfStmt(
        val test: Expr,
        val consequent: Stmt,
        val alternate: Stmt?,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class ForStmt(
        val isAwait: Boolean,
        val kind: String, // "for", "in", "of"
        val initVar: VarDecl?,
        val initExpr: Expr?,
        val test: Expr?,
        val update: Expr?,
        val leftRaw: String?,
        val right: Expr?,
        val body: Stmt,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class WhileStmt(
        val test: Expr,
        val body: Stmt,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class DoWhileStmt(
        val body: Stmt,
        val test: Expr,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class SwitchCase(
        val test: Expr?, // null for default
        val consequent: MutableList<Stmt>,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore)

    class SwitchStmt(
        val discriminant: Expr,
        val cases: List<SwitchCase>,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class CatchClause(
        val param: String?,
        val body: BlockStmt,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    class TryStmt(
        val block: BlockStmt,
        val handler: CatchClause?,
        val finalizer: BlockStmt?,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class ReturnStmt(
        val argument: Expr?,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class ThrowStmt(
        val argument: Expr,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class JumpStmt(
        val keyword: String,
        val label: String?,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    class LabeledStmt(
        val label: String,
        val body: Stmt,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore), Stmt

    // --- Expressions ---
    class IdentExpr(val name: String, start: Int, end: Int) : BaseNode(start, end), Expr, PropKey
    class LiteralExpr(val raw: String, val tokType: TokType, start: Int, end: Int) : BaseNode(start, end), Expr, PropKey

    class TemplateExpr(
        val quasis: List<String>,
        val expressions: List<Expr>,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class TaggedTemplateExpr(
        val tag: Expr,
        val template: TemplateExpr,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class ArrayExpr(
        val elements: List<Expr?>,
        val danglingComments: MutableList<JsFormatLexer.Comment> = ArrayList(),
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class ObjectProp(
        val isSpread: Boolean,
        val isComputed: Boolean,
        val shorthand: Boolean,
        val kind: String, // "init", "get", "set", "method", "spread"
        val key: String?,
        val keyExpr: Expr?,
        val value: Expr?,
        val methodParams: List<Param>?,
        val methodReturnType: String?,
        val methodBody: BlockStmt?,
        start: Int,
        end: Int,
        hasBlankLineBefore: Boolean = false,
        val isAsync: Boolean = false,
        val isGenerator: Boolean = false
    ) : BaseNode(start, end, hasBlankLineBefore)

    class ObjectExpr(
        val properties: List<ObjectProp>,
        val danglingComments: MutableList<JsFormatLexer.Comment> = ArrayList(),
        start: Int,
        end: Int,
        val isMultiline: Boolean = false
    ) : BaseNode(start, end), Expr

    class SpreadExpr(val argument: Expr, start: Int, end: Int) : BaseNode(start, end), Expr

    class ParenExpr(val expr: Expr, start: Int, end: Int) : BaseNode(start, end), Expr

    class UnaryExpr(
        val op: String,
        val argument: Expr,
        val prefix: Boolean,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class BinaryExpr(
        val op: String,
        val left: Expr,
        val right: Expr,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class ConditionalExpr(
        val test: Expr,
        val consequent: Expr,
        val alternate: Expr,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class AsOrSatisfiesExpr(
        val expr: Expr,
        val op: String, // "as" or "satisfies"
        val typeText: String,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class NonNullExpr(val expr: Expr, start: Int, end: Int) : BaseNode(start, end), Expr

    class MemberExpr(
        val obj: Expr,
        val property: Expr?, // null if dot-ident
        val propName: String?,
        val computed: Boolean,
        val optional: Boolean,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class CallExpr(
        val callee: Expr,
        val typeArgs: String?,
        val args: List<Expr>,
        val optional: Boolean,
        val isNew: Boolean = false,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class ArrowFuncExpr(
        val isAsync: Boolean,
        val typeParams: String?,
        val params: List<Param>,
        val returnType: String?,
        val bodyExpr: Expr?,
        val bodyBlock: BlockStmt?,
        val hadParens: Boolean,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class FuncExpr(
        val isAsync: Boolean,
        val isGenerator: Boolean,
        val name: String?,
        val typeParams: String?,
        val params: List<Param>,
        val returnType: String?,
        val body: BlockStmt,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr

    class ClassExpr(val decl: ClassDecl, start: Int, end: Int) : BaseNode(start, end), Expr

    // --- JSX / TSX ---
    sealed interface JsxChild : JsNode
    class JsxText(val raw: String, start: Int, end: Int) : BaseNode(start, end), JsxChild
    class JsxExprContainer(val expr: Expr?, val rawComment: String?, start: Int, end: Int) : BaseNode(start, end), JsxChild

    class JsxAttr(
        val isSpread: Boolean,
        val name: String?,
        val valueString: String?,
        val valueExpr: Expr?,
        val spreadExpr: Expr?,
        start: Int,
        end: Int
    ) : BaseNode(start, end)

    class JsxElement(
        val tagName: String, // "" for Fragment <>...</>
        val typeArgs: String?,
        val attributes: List<JsxAttr>,
        val selfClosing: Boolean,
        val children: List<JsxChild>,
        start: Int,
        end: Int
    ) : BaseNode(start, end), Expr, JsxChild

    fun parse(
        source: String,
        lexResult: JsFormatLexer.LexResult,
        allowJsx: Boolean = true,
        token: CancellationToken? = null
    ): Program {
        if (lexResult.hasErrors) {
            return Program(ArrayList(), ArrayList(), hasErrors = true, start = 0, end = source.length)
        }
        val parser = Parser(source, lexResult.tokens, allowJsx, token)
        return parser.parseProgram()
    }

    private class Parser(
        private val src: String,
        rawTokens: List<Token>,
        private val allowJsx: Boolean,
        private val cancelToken: CancellationToken?
    ) {
        private val tokens = ArrayList(rawTokens)
        private var pos = 0
        var hasErrors = false
        private var ops = 0

        private fun splitCurrentGtEq() {
            val t = tokens[pos]
            if (t.type == TokType.PUNCT && t.text == ">=") {
                tokens[pos] = Token(TokType.PUNCT, ">", t.start, t.start + 1, t.blankLinesBefore, t.hasNewlineBefore)
                tokens.add(pos + 1, Token(TokType.PUNCT, "=", t.start + 1, t.end, 0, false))
            }
        }

        private fun peek(offset: Int = 0): Token {
            val idx = (pos + offset).coerceAtMost(tokens.size - 1)
            return tokens[idx]
        }

        private fun advance(): Token = tokens[pos++]

        private fun match(type: TokType, text: String? = null): Boolean {
            val t = peek()
            if (t.type != type) return false
            if (text != null && t.text != text) return false
            advance()
            return true
        }

        private fun check(type: TokType, text: String? = null): Boolean {
            val t = peek()
            if (t.type != type) return false
            return text == null || t.text == text
        }

        private fun expect(type: TokType, text: String? = null): Token {
            val t = peek()
            if (t.type == type && (text == null || t.text == text)) {
                return advance()
            }
            hasErrors = true
            return t
        }

        private fun consumeOptionalSemicolon(): Int {
            return if (match(TokType.PUNCT, ";")) tokens[pos - 1].end else tokens[(pos - 1).coerceAtLeast(0)].end
        }

        private fun canFinishStatementWithAsi(): Boolean {
            val t = peek()
            return t.type == TokType.EOF || t.hasNewlineBefore || check(TokType.PUNCT, ";") || check(TokType.PUNCT, "}")
        }

        fun parseProgram(): Program {
            val body = ArrayList<Stmt>()
            while (peek().type != TokType.EOF && !hasErrors) {
                if ((++ops and 0xFF) == 0) cancelToken?.throwIfCancelled()
                val stmt = parseStatement()
                if (stmt != null) {
                    body.add(stmt)
                } else {
                    hasErrors = true
                    break
                }
            }
            return Program(body, ArrayList(), hasErrors, 0, src.length)
        }

        private fun parseDecorators(): List<String> {
            val list = ArrayList<String>()
            while (check(TokType.PUNCT, "@")) {
                val start = advance().start
                val expr = parseLeftHandSideExpr()
                list.add(src.substring(start, expr.end).trim())
            }
            return list
        }

        private fun parseStatement(): Stmt? {
            if ((++ops and 0xFF) == 0) cancelToken?.throwIfCancelled()
            val blankBefore = peek().blankLinesBefore > 0

            if (check(TokType.PUNCT, ";")) {
                val t = advance()
                return EmptyStmt(t.start, t.end, blankBefore)
            }
            if (check(TokType.PUNCT, "{")) {
                return parseBlock(blankBefore)
            }

            val decorators = if (check(TokType.PUNCT, "@")) parseDecorators() else emptyList()

            val t = peek()
            if (t.type == TokType.KEYWORD) {
                when (t.text) {
                    "import" -> if (peek(1).text != "(" && peek(1).text != ".") return parseImportDecl(blankBefore)
                    "export" -> return parseExportDecl(decorators, blankBefore)
                    "const", "let", "var" -> {
                        if (t.text == "const" && peek(1).type == TokType.KEYWORD && peek(1).text == "enum") {
                            return parseEnumDecl(isConst = true, isDeclare = false, blankBefore = blankBefore)
                        }
                        return parseVarDecl(isDeclare = false, blankBefore = blankBefore)
                    }
                    "function" -> return parseFunctionDecl(isAsync = false, isDeclare = false, decorators = decorators, blankBefore = blankBefore)
                    "async" -> if (peek(1).type == TokType.KEYWORD && peek(1).text == "function" && !peek(1).hasNewlineBefore) {
                        advance()
                        return parseFunctionDecl(isAsync = true, isDeclare = false, decorators = decorators, blankBefore = blankBefore)
                    }
                    "class" -> return parseClassDecl(isAbstract = false, isDeclare = false, decorators = decorators, blankBefore = blankBefore)
                    "abstract" -> if (peek(1).type == TokType.KEYWORD && peek(1).text == "class") {
                        advance()
                        return parseClassDecl(isAbstract = true, isDeclare = false, decorators = decorators, blankBefore = blankBefore)
                    }
                    "interface" -> if (peek(1).type == TokType.IDENT || peek(1).type == TokType.KEYWORD) {
                        return parseInterfaceDecl(isDeclare = false, blankBefore = blankBefore)
                    }
                    "type" -> if ((peek(1).type == TokType.IDENT || peek(1).type == TokType.KEYWORD) &&
                        !peek(1).hasNewlineBefore &&
                        (peek(2).text == "=" || peek(2).text == "<")
                    ) {
                        return parseTypeAliasDecl(isDeclare = false, blankBefore = blankBefore)
                    }
                    "enum" -> return parseEnumDecl(isConst = false, isDeclare = false, blankBefore = blankBefore)
                    "declare" -> return parseDeclareStmt(decorators, blankBefore)
                    "if" -> return parseIfStmt(blankBefore)
                    "for" -> return parseForStmt(blankBefore)
                    "while" -> return parseWhileStmt(blankBefore)
                    "do" -> return parseDoWhileStmt(blankBefore)
                    "switch" -> return parseSwitchStmt(blankBefore)
                    "try" -> return parseTryStmt(blankBefore)
                    "return" -> return parseReturnStmt(blankBefore)
                    "throw" -> return parseThrowStmt(blankBefore)
                    "break", "continue" -> return parseJumpStmt(blankBefore)
                    "debugger" -> {
                        val tok = advance()
                        val end = consumeOptionalSemicolon()
                        return JumpStmt("debugger", null, tok.start, end, blankBefore)
                    }
                }
            }

            if (decorators.isNotEmpty()) {
                hasErrors = true
                return null
            }

            // Labeled statement: `label: stmt`
            if ((t.type == TokType.IDENT || t.type == TokType.KEYWORD) && peek(1).type == TokType.PUNCT && peek(1).text == ":") {
                val label = advance()
                advance() // ':'
                val inner = parseStatement() ?: return null
                return LabeledStmt(label.text, inner, label.start, inner.end, blankBefore)
            }

            val start = t.start
            val expr = parseExpression()
            val end = consumeOptionalSemicolon()
            return ExprStmt(expr, start, end.coerceAtLeast(expr.end), blankBefore)
        }

        private fun parseDeclareStmt(decorators: List<String>, blankBefore: Boolean): Stmt? {
            val decTok = advance()
            val next = peek()
            return when {
                next.type == TokType.KEYWORD && (next.text == "const" || next.text == "let" || next.text == "var") ->
                    parseVarDecl(isDeclare = true, blankBefore = blankBefore)
                next.type == TokType.KEYWORD && next.text == "function" ->
                    parseFunctionDecl(isAsync = false, isDeclare = true, decorators = decorators, blankBefore = blankBefore)
                next.type == TokType.KEYWORD && next.text == "class" ->
                    parseClassDecl(isAbstract = false, isDeclare = true, decorators = decorators, blankBefore = blankBefore)
                next.type == TokType.KEYWORD && next.text == "interface" ->
                    parseInterfaceDecl(isDeclare = true, blankBefore = blankBefore)
                next.type == TokType.KEYWORD && next.text == "type" ->
                    parseTypeAliasDecl(isDeclare = true, blankBefore = blankBefore)
                next.type == TokType.KEYWORD && next.text == "enum" ->
                    parseEnumDecl(isConst = false, isDeclare = true, blankBefore = blankBefore)
                else -> {
                    // Fallback: `declare module '...' { ... }`
                    val stmt = parseStatement() ?: return null
                    stmt
                }
            }
        }

        private fun parseBlock(blankBefore: Boolean = false): BlockStmt {
            val open = expect(TokType.PUNCT, "{")
            val stmts = ArrayList<Stmt>()
            while (!check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                val stmt = parseStatement() ?: break
                stmts.add(stmt)
            }
            val close = expect(TokType.PUNCT, "}")
            return BlockStmt(stmts, ArrayList(), open.start, close.end, blankBefore)
        }

        private fun parseImportDecl(blankBefore: Boolean): ImportDecl {
            val startTok = advance() // 'import'
            var isType = false
            if (check(TokType.KEYWORD, "type") && peek(1).text != "from") {
                isType = true
                advance()
            }

            if (check(TokType.STRING)) {
                val srcTok = advance()
                val end = consumeOptionalSemicolon()
                return ImportDecl(isType, null, null, emptyList(), srcTok.text, startTok.start, end, blankBefore)
            }

            var defaultImport: String? = null
            var namespaceImport: String? = null
            val named = ArrayList<ImportSpecifier>()

            if (peek().type == TokType.IDENT || (peek().type == TokType.KEYWORD && peek().text != "from")) {
                defaultImport = advance().text
                if (match(TokType.PUNCT, ",")) {
                    // continue to `*` or `{`
                }
            }

            if (match(TokType.PUNCT, "*")) {
                expect(TokType.KEYWORD, "as")
                namespaceImport = advance().text
            } else if (match(TokType.PUNCT, "{")) {
                while (!check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                    val specStart = peek().start
                    var specIsType = false
                    if (check(TokType.KEYWORD, "type") && peek(1).text != "as" && peek(1).text != "," && peek(1).text != "}") {
                        specIsType = true
                        advance()
                    }
                    val imported = advance().text
                    val local = if (match(TokType.KEYWORD, "as")) advance().text else null
                    val specEnd = tokens[pos - 1].end
                    named.add(ImportSpecifier(imported, local, specIsType, specStart, specEnd))
                    if (!match(TokType.PUNCT, ",")) break
                }
                expect(TokType.PUNCT, "}")
            }

            expect(TokType.KEYWORD, "from")
            val sourceTok = expect(TokType.STRING)
            val end = consumeOptionalSemicolon()
            return ImportDecl(isType, defaultImport, namespaceImport, named, sourceTok.text, startTok.start, end, blankBefore)
        }

        private fun parseExportDecl(decorators: List<String>, blankBefore: Boolean): ExportDecl {
            val startTok = advance() // 'export'
            if (match(TokType.KEYWORD, "default")) {
                if (check(TokType.KEYWORD, "function") || check(TokType.KEYWORD, "async") || check(TokType.KEYWORD, "class") || check(TokType.KEYWORD, "abstract")) {
                    val decl = parseStatement()
                    return ExportDecl(true, false, false, null, decl, null, emptyList(), null, startTok.start, decl?.end ?: startTok.end, blankBefore)
                }
                val expr = parseExpression()
                val end = consumeOptionalSemicolon()
                return ExportDecl(true, false, false, null, null, expr, emptyList(), null, startTok.start, end, blankBefore)
            }

            var isType = false
            if (check(TokType.KEYWORD, "type") && (peek(1).text == "{" || peek(1).text == "*")) {
                isType = true
                advance()
            }

            if (match(TokType.PUNCT, "*")) {
                val alias = if (match(TokType.KEYWORD, "as")) advance().text else null
                expect(TokType.KEYWORD, "from")
                val srcTok = expect(TokType.STRING)
                val end = consumeOptionalSemicolon()
                return ExportDecl(false, isType, true, alias, null, null, emptyList(), srcTok.text, startTok.start, end, blankBefore)
            }

            if (match(TokType.PUNCT, "{")) {
                val specs = ArrayList<ExportSpecifier>()
                while (!check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                    val specStart = peek().start
                    var specIsType = false
                    if (check(TokType.KEYWORD, "type") && peek(1).text != "as" && peek(1).text != "," && peek(1).text != "}") {
                        specIsType = true
                        advance()
                    }
                    val local = advance().text
                    val exported = if (match(TokType.KEYWORD, "as")) advance().text else null
                    val specEnd = tokens[pos - 1].end
                    specs.add(ExportSpecifier(local, exported, specIsType, specStart, specEnd))
                    if (!match(TokType.PUNCT, ",")) break
                }
                expect(TokType.PUNCT, "}")
                val source = if (match(TokType.KEYWORD, "from")) expect(TokType.STRING).text else null
                val end = consumeOptionalSemicolon()
                return ExportDecl(false, isType, false, null, null, null, specs, source, startTok.start, end, blankBefore)
            }

            val decl = parseStatement()
            return ExportDecl(false, isType, false, null, decl, null, emptyList(), null, startTok.start, decl?.end ?: startTok.end, blankBefore)
        }

        private fun parseVarDecl(isDeclare: Boolean, blankBefore: Boolean, consumeSemi: Boolean = true): VarDecl {
            val kindTok = advance()
            val list = ArrayList<VarDeclarator>()
            do {
                val dStart = peek().start
                val id = parseBindingPatternText()
                val definite = match(TokType.PUNCT, "!")
                val typeAnn = if (match(TokType.PUNCT, ":")) parseTypeText() else null
                val init = if (match(TokType.PUNCT, "=")) parseAssignmentExpr() else null
                val dEnd = tokens[pos - 1].end
                list.add(VarDeclarator(id, typeAnn, definite, init, dStart, dEnd))
            } while (match(TokType.PUNCT, ","))

            val end = if (consumeSemi) consumeOptionalSemicolon() else tokens[pos - 1].end
            return VarDecl(kindTok.text, list, isDeclare, kindTok.start, end, blankBefore)
        }

        private fun parseBindingPatternText(): String {
            val start = peek().start
            if (check(TokType.PUNCT, "{") || check(TokType.PUNCT, "[")) {
                skipBalancedPair()
            } else {
                advance()
            }
            return src.substring(start, tokens[pos - 1].end).trim()
        }

        private fun parseFunctionDecl(
            isAsync: Boolean,
            isDeclare: Boolean,
            decorators: List<String>,
            blankBefore: Boolean
        ): FunctionDecl {
            val fnTok = advance() // 'function'
            val isGen = match(TokType.PUNCT, "*")
            val name = if (peek().type == TokType.IDENT) advance().text else null
            val typeParams = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null
            val params = parseParamList()
            val returnType = if (match(TokType.PUNCT, ":")) parseTypeText() else null
            val body = if (check(TokType.PUNCT, "{")) parseBlock() else null
            val end = body?.end ?: consumeOptionalSemicolon()
            return FunctionDecl(isAsync, isGen, isDeclare, name, typeParams, params, returnType, body, decorators, fnTok.start, end, blankBefore)
        }

        private fun parseParamList(): List<Param> {
            expect(TokType.PUNCT, "(")
            val list = ArrayList<Param>()
            while (!check(TokType.PUNCT, ")") && peek().type != TokType.EOF && !hasErrors) {
                val pStart = peek().start
                val isRest = match(TokType.PUNCT, "...")
                // Optional TS constructor parameter modifiers
                while (peek().type == TokType.KEYWORD && peek().text in setOf("public", "private", "protected", "readonly", "override")) {
                    advance()
                }
                val pat = parseBindingPatternText()
                val optional = match(TokType.PUNCT, "?")
                val typeAnn = if (match(TokType.PUNCT, ":")) parseTypeText() else null
                val defVal = if (match(TokType.PUNCT, "=")) parseAssignmentExpr() else null
                val pEnd = tokens[pos - 1].end
                list.add(Param(src.substring(pStart, pEnd).trim(), isRest, pat, optional, typeAnn, defVal, pStart, pEnd))
                if (!match(TokType.PUNCT, ",")) break
            }
            expect(TokType.PUNCT, ")")
            return list
        }

        private fun parseClassDecl(
            isAbstract: Boolean,
            isDeclare: Boolean,
            decorators: List<String>,
            blankBefore: Boolean
        ): ClassDecl {
            val clsTok = advance() // 'class'
            val name = if (peek().type == TokType.IDENT) advance().text else null
            val typeParams = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null
            var superClass: String? = null
            if (match(TokType.KEYWORD, "extends")) {
                val sStart = peek().start
                parseLeftHandSideExpr(allowCalls = true)
                superClass = src.substring(sStart, tokens[pos - 1].end).trim()
            }
            val implementsList = ArrayList<String>()
            if (match(TokType.KEYWORD, "implements")) {
                do {
                    implementsList.add(parseTypeText())
                } while (match(TokType.PUNCT, ","))
            }
            expect(TokType.PUNCT, "{")
            val members = ArrayList<ClassMember>()
            while (!check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                if (match(TokType.PUNCT, ";")) continue
                members.add(parseClassMember())
            }
            val close = expect(TokType.PUNCT, "}")
            return ClassDecl(isAbstract, isDeclare, name, typeParams, superClass, implementsList, members, ArrayList(), decorators, clsTok.start, close.end, blankBefore)
        }

        private fun parseClassMember(): ClassMember {
            val mStart = peek().start
            val blankBefore = peek().blankLinesBefore > 0
            val decorators = if (check(TokType.PUNCT, "@")) parseDecorators() else emptyList()
            val mods = ArrayList<String>()
            while (peek().type == TokType.KEYWORD && peek().text in setOf("public", "private", "protected", "static", "readonly", "abstract", "override", "async", "declare")) {
                if (peek().text == "static" && peek(1).text == "{") {
                    advance()
                    val blk = parseBlock()
                    return ClassMember(mods, true, "staticBlock", null, null, null, null, null, null, blk, decorators, mStart, blk.end, blankBefore)
                }
                mods.add(advance().text)
            }

            var kind = "method"
            if ((check(TokType.KEYWORD, "get") || check(TokType.KEYWORD, "set")) && peek(1).text != "(" && peek(1).text != ":" && peek(1).text != "=") {
                kind = advance().text
            }
            if (match(TokType.PUNCT, "*")) {
                mods.add("*")
            }

            val keyStart = peek().start
            if (check(TokType.PUNCT, "[")) skipBalancedPair() else advance()
            val key = src.substring(keyStart, tokens[pos - 1].end).trim()
            if (key == "constructor") kind = "constructor"

            val optionalOrDefinite = match(TokType.PUNCT, "?") || match(TokType.PUNCT, "!")
            val keyWithSuffix = if (optionalOrDefinite) key + tokens[pos - 1].text else key

            if (check(TokType.PUNCT, "(") || check(TokType.PUNCT, "<")) {
                val tp = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null
                val params = parseParamList()
                val ret = if (match(TokType.PUNCT, ":")) parseTypeText() else null
                val body = if (check(TokType.PUNCT, "{")) parseBlock() else null
                val end = body?.end ?: consumeOptionalSemicolon()
                return ClassMember(mods, false, kind, keyWithSuffix, tp, params, ret, null, null, body, decorators, mStart, end, blankBefore)
            } else {
                val typeAnn = if (match(TokType.PUNCT, ":")) parseTypeText() else null
                val init = if (match(TokType.PUNCT, "=")) parseAssignmentExpr() else null
                val end = consumeOptionalSemicolon()
                return ClassMember(mods, false, "field", keyWithSuffix, null, null, null, typeAnn, init, null, decorators, mStart, end, blankBefore)
            }
        }

        private fun parseInterfaceDecl(isDeclare: Boolean, blankBefore: Boolean): InterfaceDecl {
            val tok = advance() // 'interface'
            val name = advance().text
            val typeParams = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null
            val extendsList = ArrayList<String>()
            if (match(TokType.KEYWORD, "extends")) {
                do {
                    extendsList.add(parseTypeText())
                } while (match(TokType.PUNCT, ","))
            }
            val bodyStart = peek().start
            if (check(TokType.PUNCT, "{")) skipBalancedPair() else hasErrors = true
            val bodyEnd = tokens[(pos - 1).coerceAtLeast(0)].end
            val rawBody = src.substring(bodyStart, bodyEnd)
            return InterfaceDecl(name, typeParams, extendsList, rawBody, isDeclare, tok.start, bodyEnd, blankBefore)
        }

        private fun parseTypeAliasDecl(isDeclare: Boolean, blankBefore: Boolean): TypeAliasDecl {
            val tok = advance() // 'type'
            val name = advance().text
            val typeParams = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null
            expect(TokType.PUNCT, "=")
            val rawType = parseTypeText()
            val end = consumeOptionalSemicolon()
            return TypeAliasDecl(name, typeParams, rawType, isDeclare, tok.start, end, blankBefore)
        }

        private fun parseEnumDecl(isConst: Boolean, isDeclare: Boolean, blankBefore: Boolean): EnumDecl {
            val startTok = advance()
            if (isConst) expect(TokType.KEYWORD, "enum")
            val name = advance().text
            expect(TokType.PUNCT, "{")
            val members = ArrayList<EnumMember>()
            while (!check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                val mStart = peek().start
                val mName = advance().text
                val init = if (match(TokType.PUNCT, "=")) parseAssignmentExpr() else null
                val mEnd = tokens[pos - 1].end
                members.add(EnumMember(mName, init, mStart, mEnd))
                if (!match(TokType.PUNCT, ",")) break
            }
            val close = expect(TokType.PUNCT, "}")
            return EnumDecl(isConst, isDeclare, name, members, startTok.start, close.end, blankBefore)
        }

        private fun parseIfStmt(blankBefore: Boolean): IfStmt {
            val tok = advance()
            expect(TokType.PUNCT, "(")
            val test = parseExpression()
            expect(TokType.PUNCT, ")")
            val cons = parseStatement() ?: EmptyStmt(tok.end, tok.end)
            val alt = if (match(TokType.KEYWORD, "else")) parseStatement() else null
            return IfStmt(test, cons, alt, tok.start, alt?.end ?: cons.end, blankBefore)
        }

        private fun parseForStmt(blankBefore: Boolean): ForStmt {
            val tok = advance()
            val isAwait = match(TokType.KEYWORD, "await")
            expect(TokType.PUNCT, "(")

            if (check(TokType.PUNCT, ";")) {
                advance()
                val test = if (!check(TokType.PUNCT, ";")) parseExpression() else null
                expect(TokType.PUNCT, ";")
                val update = if (!check(TokType.PUNCT, ")")) parseExpression() else null
                expect(TokType.PUNCT, ")")
                val body = parseStatement() ?: EmptyStmt(tok.end, tok.end)
                return ForStmt(isAwait, "for", null, null, test, update, null, null, body, tok.start, body.end, blankBefore)
            }

            if (check(TokType.KEYWORD, "const") || check(TokType.KEYWORD, "let") || check(TokType.KEYWORD, "var")) {
                val vDecl = parseVarDecl(isDeclare = false, blankBefore = false, consumeSemi = false)
                if (check(TokType.KEYWORD, "in") || check(TokType.KEYWORD, "of")) {
                    val kind = advance().text
                    val right = parseExpression()
                    expect(TokType.PUNCT, ")")
                    val body = parseStatement() ?: EmptyStmt(tok.end, tok.end)
                    return ForStmt(isAwait, kind, vDecl, null, null, null, null, right, body, tok.start, body.end, blankBefore)
                }
                expect(TokType.PUNCT, ";")
                val test = if (!check(TokType.PUNCT, ";")) parseExpression() else null
                expect(TokType.PUNCT, ";")
                val update = if (!check(TokType.PUNCT, ")")) parseExpression() else null
                expect(TokType.PUNCT, ")")
                val body = parseStatement() ?: EmptyStmt(tok.end, tok.end)
                return ForStmt(isAwait, "for", vDecl, null, test, update, null, null, body, tok.start, body.end, blankBefore)
            }

            val leftStart = peek().start
            val initExpr = parseExpression(allowIn = false)
            if (check(TokType.KEYWORD, "in") || check(TokType.KEYWORD, "of")) {
                val leftRaw = src.substring(leftStart, initExpr.end).trim()
                val kind = advance().text
                val right = parseExpression()
                expect(TokType.PUNCT, ")")
                val body = parseStatement() ?: EmptyStmt(tok.end, tok.end)
                return ForStmt(isAwait, kind, null, null, null, null, leftRaw, right, body, tok.start, body.end, blankBefore)
            }
            expect(TokType.PUNCT, ";")
            val test = if (!check(TokType.PUNCT, ";")) parseExpression() else null
            expect(TokType.PUNCT, ";")
            val update = if (!check(TokType.PUNCT, ")")) parseExpression() else null
            expect(TokType.PUNCT, ")")
            val body = parseStatement() ?: EmptyStmt(tok.end, tok.end)
            return ForStmt(isAwait, "for", null, initExpr, test, update, null, null, body, tok.start, body.end, blankBefore)
        }

        private fun parseWhileStmt(blankBefore: Boolean): WhileStmt {
            val tok = advance()
            expect(TokType.PUNCT, "(")
            val test = parseExpression()
            expect(TokType.PUNCT, ")")
            val body = parseStatement() ?: EmptyStmt(tok.end, tok.end)
            return WhileStmt(test, body, tok.start, body.end, blankBefore)
        }

        private fun parseDoWhileStmt(blankBefore: Boolean): DoWhileStmt {
            val tok = advance()
            val body = parseStatement() ?: EmptyStmt(tok.end, tok.end)
            expect(TokType.KEYWORD, "while")
            expect(TokType.PUNCT, "(")
            val test = parseExpression()
            expect(TokType.PUNCT, ")")
            val end = consumeOptionalSemicolon()
            return DoWhileStmt(body, test, tok.start, end, blankBefore)
        }

        private fun parseSwitchStmt(blankBefore: Boolean): SwitchStmt {
            val tok = advance()
            expect(TokType.PUNCT, "(")
            val disc = parseExpression()
            expect(TokType.PUNCT, ")")
            expect(TokType.PUNCT, "{")
            val cases = ArrayList<SwitchCase>()
            while (!check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                val cStart = peek().start
                val cBlank = peek().blankLinesBefore > 0
                val test = if (match(TokType.KEYWORD, "case")) {
                    parseExpression()
                } else {
                    expect(TokType.KEYWORD, "default")
                    null
                }
                expect(TokType.PUNCT, ":")
                val stmts = ArrayList<Stmt>()
                while (!check(TokType.KEYWORD, "case") && !check(TokType.KEYWORD, "default") && !check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                    val s = parseStatement() ?: break
                    stmts.add(s)
                }
                val cEnd = tokens[(pos - 1).coerceAtLeast(0)].end
                cases.add(SwitchCase(test, stmts, cStart, cEnd, cBlank))
            }
            val close = expect(TokType.PUNCT, "}")
            return SwitchStmt(disc, cases, tok.start, close.end, blankBefore)
        }

        private fun parseTryStmt(blankBefore: Boolean): TryStmt {
            val tok = advance()
            val blk = parseBlock()
            var handler: CatchClause? = null
            if (check(TokType.KEYWORD, "catch")) {
                val cStart = advance().start
                val param = if (match(TokType.PUNCT, "(")) {
                    val pStart = peek().start
                    while (!check(TokType.PUNCT, ")") && peek().type != TokType.EOF) advance()
                    val pEnd = tokens[pos - 1].end
                    expect(TokType.PUNCT, ")")
                    src.substring(pStart, pEnd).trim()
                } else null
                val cBlk = parseBlock()
                handler = CatchClause(param, cBlk, cStart, cBlk.end)
            }
            val fin = if (match(TokType.KEYWORD, "finally")) parseBlock() else null
            return TryStmt(blk, handler, fin, tok.start, fin?.end ?: handler?.end ?: blk.end, blankBefore)
        }

        private fun parseReturnStmt(blankBefore: Boolean): ReturnStmt {
            val tok = advance()
            if (canFinishStatementWithAsi()) {
                val end = consumeOptionalSemicolon()
                return ReturnStmt(null, tok.start, end, blankBefore)
            }
            val arg = parseExpression()
            val end = consumeOptionalSemicolon()
            return ReturnStmt(arg, tok.start, end, blankBefore)
        }

        private fun parseThrowStmt(blankBefore: Boolean): ThrowStmt {
            val tok = advance()
            val arg = parseExpression()
            val end = consumeOptionalSemicolon()
            return ThrowStmt(arg, tok.start, end, blankBefore)
        }

        private fun parseJumpStmt(blankBefore: Boolean): JumpStmt {
            val tok = advance()
            val label = if (!canFinishStatementWithAsi() && peek().type == TokType.IDENT) advance().text else null
            val end = consumeOptionalSemicolon()
            return JumpStmt(tok.text, label, tok.start, end, blankBefore)
        }

        // --- Expressions ---
        private fun parseExpression(allowIn: Boolean = true): Expr {
            var expr = parseAssignmentExpr(allowIn)
            if (check(TokType.PUNCT, ",")) {
                val start = expr.start
                while (match(TokType.PUNCT, ",")) {
                    val right = parseAssignmentExpr(allowIn)
                    expr = BinaryExpr(",", expr, right, start, right.end)
                }
            }
            return expr
        }

        private fun parseAssignmentExpr(allowIn: Boolean = true): Expr {
            // Look ahead for arrow function: `( ... ) =>`, `async ( ... ) =>`, `<T>(...) =>`, `ident =>`
            tryParseArrowFunction()?.let { return it }

            val left = parseConditionalExpr(allowIn)
            val t = peek()
            if (t.type == TokType.PUNCT && t.text in ASSIGNMENT_OPS) {
                advance()
                val right = parseAssignmentExpr(allowIn)
                return BinaryExpr(t.text, left, right, left.start, right.end)
            }
            return left
        }

        private fun tryParseArrowFunction(): ArrowFuncExpr? {
            val savedPos = pos
            val savedErr = hasErrors
            val startTok = peek()
            var isAsync = false
            if (check(TokType.KEYWORD, "async") && !peek(1).hasNewlineBefore) {
                isAsync = true
                advance()
            }

            // Single unparenthesized identifier param: `x => ...`
            if (peek().type == TokType.IDENT && peek(1).type == TokType.PUNCT && peek(1).text == "=>" && !peek(1).hasNewlineBefore) {
                val idTok = advance()
                advance() // '=>'
                val param = Param(idTok.text, false, idTok.text, false, null, null, idTok.start, idTok.end)
                return finishArrowBody(isAsync, null, listOf(param), null, hadParens = false, startTok.start)
            }

            // Parenthesized or generic arrow: `(a, b) => ...` or `<T>(a: T): R => ...`
            if (check(TokType.PUNCT, "(") || (check(TokType.PUNCT, "<") && !isJsxAhead())) {
                val tp = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null
                if (check(TokType.PUNCT, "(")) {
                    val params = parseParamList()
                    val retType = if (match(TokType.PUNCT, ":")) parseTypeText() else null
                    if (!hasErrors && check(TokType.PUNCT, "=>") && !peek().hasNewlineBefore) {
                        advance() // '=>'
                        return finishArrowBody(isAsync, tp, params, retType, hadParens = true, startTok.start)
                    }
                }
            }

            pos = savedPos
            hasErrors = savedErr
            return null
        }

        private fun finishArrowBody(
            isAsync: Boolean,
            typeParams: String?,
            params: List<Param>,
            returnType: String?,
            hadParens: Boolean,
            start: Int
        ): ArrowFuncExpr {
            return if (check(TokType.PUNCT, "{")) {
                val blk = parseBlock()
                ArrowFuncExpr(isAsync, typeParams, params, returnType, null, blk, hadParens, start, blk.end)
            } else {
                val expr = parseAssignmentExpr()
                ArrowFuncExpr(isAsync, typeParams, params, returnType, expr, null, hadParens, start, expr.end)
            }
        }

        private fun parseConditionalExpr(allowIn: Boolean): Expr {
            val test = parseBinaryExpr(1, allowIn)
            if (match(TokType.PUNCT, "?")) {
                val cons = parseAssignmentExpr(true)
                expect(TokType.PUNCT, ":")
                val alt = parseAssignmentExpr(allowIn)
                return ConditionalExpr(test, cons, alt, test.start, alt.end)
            }
            return test
        }

        private fun parseBinaryExpr(minPrec: Int, allowIn: Boolean): Expr {
            var left = parseUnaryExpr()
            while (true) {
                val t = peek()
                if (t.type == TokType.KEYWORD && (t.text == "as" || t.text == "satisfies")) {
                    advance()
                    val typeText = parseTypeText()
                    left = AsOrSatisfiesExpr(left, t.text, typeText, left.start, tokens[pos - 1].end)
                    continue
                }
                if (t.type == TokType.KEYWORD && t.text == "in" && !allowIn) break
                val prec = binaryPrecedence(t, allowIn)
                if (prec < minPrec) break
                val op = advance().text
                val nextMin = if (op == "**") prec else prec + 1
                val right = parseBinaryExpr(nextMin, allowIn)
                left = BinaryExpr(op, left, right, left.start, right.end)
            }
            return left
        }

        private fun binaryPrecedence(t: Token, allowIn: Boolean): Int {
            if (t.type == TokType.KEYWORD) {
                return when (t.text) {
                    "instanceof" -> 7
                    "in" -> if (allowIn) 7 else -1
                    else -> -1
                }
            }
            if (t.type != TokType.PUNCT) return -1
            return when (t.text) {
                "??" -> 1
                "||" -> 2
                "&&" -> 3
                "|" -> 4
                "^" -> 5
                "&" -> 6
                "==", "!=", "===", "!==" -> 7
                "<", "<=", ">", ">=" -> 8
                "<<", ">>", ">>>" -> 9
                "+", "-" -> 10
                "*", "/", "%" -> 11
                "**" -> 12
                else -> -1
            }
        }

        private fun parseUnaryExpr(): Expr {
            val t = peek()
            if ((t.type == TokType.PUNCT && t.text in UNARY_OPS) ||
                (t.type == TokType.KEYWORD && t.text in UNARY_KEYWORDS)
            ) {
                val opTok = advance()
                val arg = parseUnaryExpr()
                return UnaryExpr(opTok.text, arg, prefix = true, opTok.start, arg.end)
            }
            var expr = parseLeftHandSideExpr()
            if (!peek().hasNewlineBefore && (check(TokType.PUNCT, "++") || check(TokType.PUNCT, "--"))) {
                val opTok = advance()
                expr = UnaryExpr(opTok.text, expr, prefix = false, expr.start, opTok.end)
            }
            return expr
        }

        private fun parseLeftHandSideExpr(allowCalls: Boolean = true): Expr {
            var expr = if (check(TokType.KEYWORD, "new")) {
                val newTok = advance()
                if (check(TokType.PUNCT, ".") && peek(1).text == "target") {
                    advance(); val tgt = advance()
                    IdentExpr("new.target", newTok.start, tgt.end)
                } else {
                    val callee = parseLeftHandSideExpr(allowCalls = false)
                    val tp = if (check(TokType.PUNCT, "<") && looksLikeTypeArgsAhead()) parseTypeParamsText() else null
                    val args = if (check(TokType.PUNCT, "(")) parseArgList() else emptyList()
                    CallExpr(callee, tp, args, optional = false, isNew = true, start = newTok.start, end = tokens[pos - 1].end)
                }
            } else {
                parsePrimaryExpr()
            }

            while (true) {
                val t = peek()
                if (check(TokType.PUNCT, "!") && !t.hasNewlineBefore) {
                    val bang = advance()
                    expr = NonNullExpr(expr, expr.start, bang.end)
                    continue
                }
                if (check(TokType.PUNCT, ".") || check(TokType.PUNCT, "?.")) {
                    val opt = advance().text == "?."
                    if (check(TokType.PUNCT, "[")) {
                        advance()
                        val prop = parseExpression()
                        val close = expect(TokType.PUNCT, "]")
                        expr = MemberExpr(expr, prop, null, computed = true, optional = opt, start = expr.start, end = close.end)
                    } else if (check(TokType.PUNCT, "(") && allowCalls) {
                        val args = parseArgList()
                        expr = CallExpr(expr, null, args, optional = opt, start = expr.start, end = tokens[pos - 1].end)
                    } else {
                        val id = advance()
                        expr = MemberExpr(expr, null, id.text, computed = false, optional = opt, start = expr.start, end = id.end)
                    }
                    continue
                }
                if (check(TokType.PUNCT, "[")) {
                    advance()
                    val prop = parseExpression()
                    val close = expect(TokType.PUNCT, "]")
                    expr = MemberExpr(expr, prop, null, computed = true, optional = false, start = expr.start, end = close.end)
                    continue
                }
                if (allowCalls && check(TokType.PUNCT, "<") && looksLikeTypeArgsAhead() && peekAfterBalancedAngles() == "(") {
                    val tp = parseTypeParamsText()
                    val args = parseArgList()
                    expr = CallExpr(expr, tp, args, optional = false, start = expr.start, end = tokens[pos - 1].end)
                    continue
                }
                if (allowCalls && check(TokType.PUNCT, "(")) {
                    val args = parseArgList()
                    expr = CallExpr(expr, null, args, optional = false, start = expr.start, end = tokens[pos - 1].end)
                    continue
                }
                if (allowCalls && (check(TokType.TEMPLATE_NOSUB) || check(TokType.TEMPLATE_HEAD)) && !t.hasNewlineBefore) {
                    val tmpl = parseTemplateExpr()
                    expr = TaggedTemplateExpr(expr, tmpl, expr.start, tmpl.end)
                    continue
                }
                break
            }
            return expr
        }

        private fun parseArgList(): List<Expr> {
            expect(TokType.PUNCT, "(")
            val args = ArrayList<Expr>()
            while (!check(TokType.PUNCT, ")") && peek().type != TokType.EOF && !hasErrors) {
                if (check(TokType.PUNCT, "...")) {
                    val sp = advance()
                    val arg = parseAssignmentExpr()
                    args.add(SpreadExpr(arg, sp.start, arg.end))
                } else {
                    args.add(parseAssignmentExpr())
                }
                if (!match(TokType.PUNCT, ",")) break
            }
            expect(TokType.PUNCT, ")")
            return args
        }

        private fun parsePrimaryExpr(): Expr {
            val t = peek()
            return when (t.type) {
                TokType.IDENT -> {
                    advance()
                    IdentExpr(t.text, t.start, t.end)
                }
                TokType.NUMBER, TokType.STRING, TokType.REGEX -> {
                    advance()
                    LiteralExpr(t.text, t.type, t.start, t.end)
                }
                TokType.TEMPLATE_NOSUB, TokType.TEMPLATE_HEAD -> parseTemplateExpr()
                TokType.KEYWORD -> when (t.text) {
                    "true", "false", "null", "this", "super" -> {
                        advance()
                        LiteralExpr(t.text, TokType.KEYWORD, t.start, t.end)
                    }
                    "function" -> parseFuncExpr(isAsync = false)
                    "async" -> if (peek(1).type == TokType.KEYWORD && peek(1).text == "function") {
                        advance()
                        parseFuncExpr(isAsync = true)
                    } else {
                        advance()
                        IdentExpr(t.text, t.start, t.end)
                    }
                    "class" -> {
                        val cls = parseClassDecl(isAbstract = false, isDeclare = false, decorators = emptyList(), blankBefore = false)
                        ClassExpr(cls, cls.start, cls.end)
                    }
                    "import" -> {
                        advance()
                        IdentExpr("import", t.start, t.end)
                    }
                    else -> {
                        advance()
                        IdentExpr(t.text, t.start, t.end)
                    }
                }
                TokType.PUNCT -> when (t.text) {
                    "(" -> {
                        val open = advance()
                        val inner = parseExpression()
                        val close = expect(TokType.PUNCT, ")")
                        ParenExpr(inner, open.start, close.end)
                    }
                    "[" -> parseArrayLiteral()
                    "{" -> parseObjectLiteral()
                    "<" -> if (allowJsx && isJsxAhead()) {
                        parseJsxElement()
                    } else {
                        hasErrors = true
                        advance()
                        LiteralExpr(t.text, TokType.ERROR, t.start, t.end)
                    }
                    else -> {
                        hasErrors = true
                        advance()
                        LiteralExpr(t.text, TokType.ERROR, t.start, t.end)
                    }
                }
                else -> {
                    hasErrors = true
                    advance()
                    LiteralExpr(t.text, TokType.ERROR, t.start, t.end)
                }
            }
        }

        private fun parseTemplateExpr(): TemplateExpr {
            val head = advance()
            if (head.type == TokType.TEMPLATE_NOSUB) {
                return TemplateExpr(listOf(head.text), emptyList(), head.start, head.end)
            }
            val quasis = ArrayList<String>()
            val exprs = ArrayList<Expr>()
            quasis.add(head.text)
            while (peek().type != TokType.EOF && !hasErrors) {
                exprs.add(parseExpression())
                val next = peek()
                if (next.type == TokType.TEMPLATE_MIDDLE) {
                    advance()
                    quasis.add(next.text)
                } else if (next.type == TokType.TEMPLATE_TAIL) {
                    advance()
                    quasis.add(next.text)
                    return TemplateExpr(quasis, exprs, head.start, next.end)
                } else {
                    hasErrors = true
                    break
                }
            }
            return TemplateExpr(quasis, exprs, head.start, tokens[(pos - 1).coerceAtLeast(0)].end)
        }

        private fun parseArrayLiteral(): ArrayExpr {
            val open = expect(TokType.PUNCT, "[")
            val elems = ArrayList<Expr?>()
            while (!check(TokType.PUNCT, "]") && peek().type != TokType.EOF && !hasErrors) {
                if (check(TokType.PUNCT, ",")) {
                    advance()
                    elems.add(null) // sparse elision
                    continue
                }
                if (check(TokType.PUNCT, "...")) {
                    val sp = advance()
                    val arg = parseAssignmentExpr()
                    elems.add(SpreadExpr(arg, sp.start, arg.end))
                } else {
                    elems.add(parseAssignmentExpr())
                }
                if (!match(TokType.PUNCT, ",")) break
            }
            val close = expect(TokType.PUNCT, "]")
            return ArrayExpr(elems, ArrayList(), open.start, close.end)
        }

        private fun parseObjectLiteral(): ObjectExpr {
            val open = expect(TokType.PUNCT, "{")
            val props = ArrayList<ObjectProp>()
            val firstHadNewline = !check(TokType.PUNCT, "}") && peek().hasNewlineBefore
            while (!check(TokType.PUNCT, "}") && peek().type != TokType.EOF && !hasErrors) {
                val pStart = peek().start
                val blankBefore = peek().blankLinesBefore > 0
                if (match(TokType.PUNCT, "...")) {
                    val arg = parseAssignmentExpr()
                    props.add(ObjectProp(true, false, false, "spread", null, null, arg, null, null, null, pStart, arg.end, blankBefore))
                    if (!match(TokType.PUNCT, ",")) break
                    continue
                }

                var isAsync = false
                if (check(TokType.KEYWORD, "async") &&
                    peek(1).text != ":" && peek(1).text != "," && peek(1).text != "}" && peek(1).text != "("
                ) {
                    isAsync = true
                    advance()
                }
                val isGen = match(TokType.PUNCT, "*")

                var kind = "init"
                if (!isAsync && !isGen &&
                    (check(TokType.KEYWORD, "get") || check(TokType.KEYWORD, "set")) &&
                    peek(1).text != ":" && peek(1).text != "," && peek(1).text != "}" && peek(1).text != "("
                ) {
                    kind = advance().text
                }

                val computed = check(TokType.PUNCT, "[")
                var keyStr: String? = null
                var keyExpr: Expr? = null
                if (computed) {
                    advance()
                    keyExpr = parseExpression()
                    expect(TokType.PUNCT, "]")
                } else {
                    val kt = advance()
                    keyStr = kt.text
                }

                if (check(TokType.PUNCT, "(") || check(TokType.PUNCT, "<")) {
                    if (kind == "init") kind = "method"
                    val params = parseParamList()
                    val ret = if (match(TokType.PUNCT, ":")) parseTypeText() else null
                    val body = parseBlock()
                    props.add(ObjectProp(false, computed, false, kind, keyStr, keyExpr, null, params, ret, body, pStart, body.end, blankBefore, isAsync, isGen))
                } else if (match(TokType.PUNCT, ":")) {
                    val valExpr = parseAssignmentExpr()
                    props.add(ObjectProp(false, computed, false, "init", keyStr, keyExpr, valExpr, null, null, null, pStart, valExpr.end, blankBefore))
                } else {
                    // Shorthand property `{ a }` or `{ a = 1 }`
                    val defVal = if (match(TokType.PUNCT, "=")) parseAssignmentExpr() else null
                    props.add(ObjectProp(false, false, true, "init", keyStr, null, defVal, null, null, null, pStart, tokens[pos - 1].end, blankBefore))
                }

                if (!match(TokType.PUNCT, ",")) break
            }
            val close = expect(TokType.PUNCT, "}")
            return ObjectExpr(props, ArrayList(), open.start, close.end, isMultiline = props.isNotEmpty() && firstHadNewline)
        }

        private fun parseFuncExpr(isAsync: Boolean): FuncExpr {
            val fnTok = advance()
            val isGen = match(TokType.PUNCT, "*")
            val name = if (peek().type == TokType.IDENT) advance().text else null
            val tp = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null
            val params = parseParamList()
            val ret = if (match(TokType.PUNCT, ":")) parseTypeText() else null
            val body = parseBlock()
            return FuncExpr(isAsync, isGen, name, tp, params, ret, body, fnTok.start, body.end)
        }

        // --- JSX / TSX ---
        private fun isJsxAhead(): Boolean {
            if (!check(TokType.PUNCT, "<")) return false
            if (peek(1).text == ">") return true // Fragment <>
            if (peek(1).type != TokType.IDENT) return false
            // Disambiguate `<T>(x) =>` or `<T extends ...>`
            if (peek(2).text == "extends" || peek(2).text == ",") return false
            if (peek(2).text == ">" && peek(3).text == "(") return false
            return true
        }

        private fun parseJsxElement(): JsxElement {
            val openLt = expect(TokType.PUNCT, "<")
            if (match(TokType.PUNCT, ">")) {
                // Fragment <>...</>
                val children = parseJsxChildren("")
                return JsxElement("", null, emptyList(), selfClosing = false, children = children, start = openLt.start, end = tokens[pos - 1].end)
            }

            val nameStart = peek().start
            advance()
            while (match(TokType.PUNCT, ".")) advance()
            val tagName = src.substring(nameStart, tokens[pos - 1].end).trim()
            val typeArgs = if (check(TokType.PUNCT, "<")) parseTypeParamsText() else null

            val attrs = ArrayList<JsxAttr>()
            while (!check(TokType.PUNCT, ">") && !check(TokType.PUNCT, "/") && peek().type != TokType.EOF && !hasErrors) {
                val aStart = peek().start
                if (match(TokType.PUNCT, "{")) {
                    expect(TokType.PUNCT, "...")
                    val sp = parseExpression()
                    val close = expect(TokType.PUNCT, "}")
                    attrs.add(JsxAttr(true, null, null, null, sp, aStart, close.end))
                } else {
                    val attrName = advance().text
                    if (match(TokType.PUNCT, "=")) {
                        if (check(TokType.STRING)) {
                            val str = advance()
                            attrs.add(JsxAttr(false, attrName, str.text, null, null, aStart, str.end))
                        } else if (match(TokType.PUNCT, "{")) {
                            val expr = parseExpression()
                            val close = expect(TokType.PUNCT, "}")
                            attrs.add(JsxAttr(false, attrName, null, expr, null, aStart, close.end))
                        } else {
                            hasErrors = true
                            break
                        }
                    } else {
                        attrs.add(JsxAttr(false, attrName, null, null, null, aStart, tokens[pos - 1].end))
                    }
                }
            }

            if (match(TokType.PUNCT, "/")) {
                val gt = expect(TokType.PUNCT, ">")
                return JsxElement(tagName, typeArgs, attrs, selfClosing = true, children = emptyList(), start = openLt.start, end = gt.end)
            }

            expect(TokType.PUNCT, ">")
            val children = parseJsxChildren(tagName)
            return JsxElement(tagName, typeArgs, attrs, selfClosing = false, children = children, start = openLt.start, end = tokens[pos - 1].end)
        }

        private fun parseJsxChildren(expectedTag: String): List<JsxChild> {
            val children = ArrayList<JsxChild>()
            while (peek().type != TokType.EOF && !hasErrors) {
                val prevEnd = tokens[(pos - 1).coerceAtLeast(0)].end
                if (check(TokType.PUNCT, "<")) {
                    if (peek(1).text == "/") {
                        // Closing tag `</Tag>` or `</>`
                        if (peek().start > prevEnd) {
                            val rawText = src.substring(prevEnd, peek().start)
                            if (rawText.isNotBlank()) children.add(JsxText(rawText, prevEnd, peek().start))
                        }
                        advance() // '<'
                        advance() // '/'
                        val closeNameStart = peek().start
                        if (!check(TokType.PUNCT, ">")) {
                            advance()
                            while (match(TokType.PUNCT, ".")) advance()
                            val closeName = src.substring(closeNameStart, tokens[pos - 1].end).trim()
                            if (closeName != expectedTag) hasErrors = true
                        } else if (expectedTag.isNotEmpty()) {
                            hasErrors = true
                        }
                        expect(TokType.PUNCT, ">")
                        return children
                    } else {
                        if (peek().start > prevEnd) {
                            val rawText = src.substring(prevEnd, peek().start)
                            if (rawText.isNotBlank()) children.add(JsxText(rawText, prevEnd, peek().start))
                        }
                        children.add(parseJsxElement())
                        continue
                    }
                }

                if (check(TokType.PUNCT, "{")) {
                    if (peek().start > prevEnd) {
                        val rawText = src.substring(prevEnd, peek().start)
                        if (rawText.isNotBlank()) children.add(JsxText(rawText, prevEnd, peek().start))
                    }
                    val open = advance()
                    if (check(TokType.PUNCT, "}")) {
                        val close = advance()
                        val rawInner = src.substring(open.end, close.start).trim()
                        children.add(JsxExprContainer(null, rawInner.ifEmpty { null }, open.start, close.end))
                    } else {
                        val expr = parseExpression()
                        val close = expect(TokType.PUNCT, "}")
                        children.add(JsxExprContainer(expr, null, open.start, close.end))
                    }
                    continue
                }

                // Consume JSX text tokens up to next `<` or `{`
                val textStart = prevEnd
                while (peek().type != TokType.EOF && !check(TokType.PUNCT, "<") && !check(TokType.PUNCT, "{")) {
                    advance()
                }
                val textEnd = peek().start
                if (textEnd > textStart) {
                    val raw = src.substring(textStart, textEnd)
                    if (raw.isNotBlank()) children.add(JsxText(raw, textStart, textEnd))
                }
            }
            hasErrors = true
            return children
        }

        // --- TypeScript type helpers ---
        private fun parseTypeParamsText(): String {
            val start = peek().start
            var depth = 0
            while (peek().type != TokType.EOF) {
                if (depth == 1 && peek().type == TokType.PUNCT && peek().text == ">=") {
                    splitCurrentGtEq()
                }
                val t = advance()
                if (t.type == TokType.PUNCT && t.text == "<") depth++
                else if (t.type == TokType.PUNCT && t.text == ">") {
                    depth--
                    if (depth == 0) break
                } else if (t.type == TokType.PUNCT && t.text == ">>") {
                    depth -= 2
                    if (depth <= 0) break
                }
            }
            return src.substring(start, tokens[pos - 1].end).trim()
        }

        private fun parseTypeText(): String {
            val start = peek().start
            var paren = 0
            var bracket = 0
            var brace = 0
            var angle = 0
            while (peek().type != TokType.EOF) {
                if (angle == 1 && paren == 0 && bracket == 0 && brace == 0 &&
                    peek().type == TokType.PUNCT && peek().text == ">="
                ) {
                    splitCurrentGtEq()
                }
                val t = peek()
                if (paren == 0 && bracket == 0 && brace == 0 && angle == 0) {
                    if (t.type == TokType.PUNCT && t.text in setOf(",", ";", "=", ")", "]", "}", "=>")) {
                        break
                    }
                    if (t.type == TokType.PUNCT && t.text == "{" && pos > 0 && tokens[pos - 1].text != ":" &&
                        tokens[pos - 1].text != "|" && tokens[pos - 1].text != "&" &&
                        tokens[pos - 1].text != "=>" && tokens[pos - 1].text != "=" &&
                        tokens[pos - 1].text != "(" && tokens[pos - 1].text != "[" &&
                        tokens[pos - 1].text != "<" && tokens[pos - 1].text != "extends"
                    ) {
                        // Function return type followed by function body `{`
                        break
                    }
                    if (t.type == TokType.KEYWORD && t.text in setOf("implements", "extends") && start < t.start) {
                        break
                    }
                    if (t.hasNewlineBefore && t.type != TokType.PUNCT) {
                        val prev = tokens[(pos - 1).coerceAtLeast(0)].text
                        if (prev !in setOf("|", "&", ":", "=", "extends", "=>", "?", ",")) break
                    }
                }
                advance()
                if (t.type == TokType.PUNCT) {
                    when (t.text) {
                        "(" -> paren++
                        ")" -> if (paren > 0) paren--
                        "[" -> bracket++
                        "]" -> if (bracket > 0) bracket--
                        "{" -> brace++
                        "}" -> if (brace > 0) brace--
                        "<" -> angle++
                        ">" -> if (angle > 0) angle--
                        ">>" -> angle = (angle - 2).coerceAtLeast(0)
                    }
                }
            }
            val end = tokens[(pos - 1).coerceAtLeast(0)].end
            return if (end >= start) src.substring(start, end).trim() else ""
        }

        private fun looksLikeTypeArgsAhead(): Boolean {
            if (!check(TokType.PUNCT, "<")) return false
            var i = 1
            var depth = 1
            while (pos + i < tokens.size && depth > 0) {
                val t = tokens[pos + i]
                if (t.type == TokType.PUNCT) {
                    when (t.text) {
                        "<" -> depth++
                        ">" -> depth--
                        ">>" -> depth -= 2
                        ";" -> return false
                    }
                }
                i++
            }
            return depth == 0
        }

        private fun peekAfterBalancedAngles(): String? {
            if (!check(TokType.PUNCT, "<")) return null
            var i = 1
            var depth = 1
            while (pos + i < tokens.size && depth > 0) {
                val t = tokens[pos + i]
                if (t.type == TokType.PUNCT) {
                    when (t.text) {
                        "<" -> depth++
                        ">" -> depth--
                        ">>" -> depth -= 2
                    }
                }
                i++
            }
            return if (pos + i < tokens.size) tokens[pos + i].text else null
        }

        private fun skipBalancedPair() {
            val open = advance().text
            val close = when (open) {
                "{" -> "}"
                "[" -> "]"
                "(" -> ")"
                else -> return
            }
            var depth = 1
            while (peek().type != TokType.EOF && depth > 0) {
                val t = advance()
                if (t.type == TokType.PUNCT && t.text == open) depth++
                else if (t.type == TokType.PUNCT && t.text == close) depth--
            }
            if (depth != 0) hasErrors = true
        }
    }

    private val ASSIGNMENT_OPS = setOf(
        "=", "+=", "-=", "*=", "/=", "%=", "**=", "&=", "|=", "^=",
        "<<=", ">>=", ">>>=", "&&=", "||=", "??="
    )

    private val UNARY_OPS = setOf("!", "~", "+", "-", "++", "--")
    private val UNARY_KEYWORDS = setOf("typeof", "void", "delete", "await")
}
