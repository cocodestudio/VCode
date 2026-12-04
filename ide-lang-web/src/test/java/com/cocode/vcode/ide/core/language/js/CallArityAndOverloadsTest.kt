package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.language.js.completion.JsTypeResolver
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.LspLocation
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer
import com.cocode.vcode.ide.core.lsp.servers.JsSignatureParser
import com.cocode.vcode.ide.core.model.Problem
import com.cocode.vcode.ide.core.service.TextSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CallArityAndOverloadsTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun analyzePathB(code: String, fileName: String = "test.ts"): List<Problem> {
        val file = File(tempFolder.root, fileName)
        file.writeText(code)
        val tokens = JsLexer.tokenize(code)
        val tree = JsParser.parseFull(code, tokens)
        tree.buildNodesByOffset()
        val scopeTree = ScopeTree.build(tree)
        val out = ArrayList<Problem>()
        JsSemanticLinter.analyze(file, code, tokens, tree, scopeTree, null, out)
        return out
    }

    private fun hasArityProblem(problems: List<Problem>): Boolean =
        problems.any {
            it.code == ProblemCode.JS_TOO_FEW_ARGUMENTS.name ||
                it.code == ProblemCode.JS_TOO_MANY_ARGUMENTS.name
        }

    @Test
    fun pathASyntheticCstParity_callArgsSpreadOptionalAndNewExpr() {
        val code = "function greet(a: string, b?: number) {}\ngreet(\"hi\");\ngreet(...args);\nnew User(\"Amit\", 25);\n"
        val tree = JsSyntaxTree(64)

        // function greet(a, b?)
        val fnGreet = tree.addNode(JsSyntaxTree.N_FUNC_DECL, 0, 40, 0, "greet", null, JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, 15, 24, fnGreet, "a", "string", JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, 26, 36, fnGreet, "b", "number", JsSyntaxTree.FLAG_DEFAULT)
        tree.addNode(JsSyntaxTree.N_BLOCK, 38, 40, fnGreet, null, null, JsSyntaxTree.FLAG_NONE)

        // greet("hi") -> 1 N_PARAM child
        val c1Start = code.indexOf("greet(\"hi\")")
        val c1 = tree.addNode(JsSyntaxTree.N_CALL_EXPR, c1Start, c1Start + "greet(\"hi\")".length, 0, "greet", null, JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, c1Start + 6, c1Start + 10, c1, null, null, JsSyntaxTree.FLAG_NONE)

        // greet(...args) -> 1 N_PARAM child with FLAG_REST
        val c2Start = code.indexOf("greet(...args)")
        val c2 = tree.addNode(JsSyntaxTree.N_CALL_EXPR, c2Start, c2Start + "greet(...args)".length, 0, "greet", null, JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, c2Start + 6, c2Start + 13, c2, null, null, JsSyntaxTree.FLAG_REST)

        // class User { constructor(name, age) {} } + new User("Amit", 25)
        val clsUser = tree.addNode(JsSyntaxTree.N_CLASS_DECL, 0, 0, 0, "User", null, JsSyntaxTree.FLAG_NONE)
        val ctorUser = tree.addNode(JsSyntaxTree.N_METHOD, 0, 0, clsUser, "constructor", null, JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, 0, 0, ctorUser, "name", null, JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, 0, 0, ctorUser, "age", null, JsSyntaxTree.FLAG_NONE)

        val c3Start = code.indexOf("new User(\"Amit\", 25)")
        val c3 = tree.addNode(JsSyntaxTree.N_CALL_EXPR, c3Start, c3Start + "new User(\"Amit\", 25)".length, 0, "User", null, JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, c3Start + 9, c3Start + 15, c3, null, null, JsSyntaxTree.FLAG_NONE)
        tree.addNode(JsSyntaxTree.N_PARAM, c3Start + 17, c3Start + 19, c3, null, null, JsSyntaxTree.FLAG_NONE)

        tree.buildNodesByOffset()
        val scope = ScopeTree.build(tree)
        val out = ArrayList<Problem>()
        JsSemanticLinter.analyze(File(tempFolder.root, "synthetic.ts"), code, JsLexer.tokenize(code), tree, scope, null, out)
        assertFalse("Valid Path A synthetic calls must produce 0 arity errors: $out", hasArityProblem(out))
    }

    @Test
    fun allArityCombinationsProduceZeroFalsePositives() {
        val validCode = """
            function add(a: number, b: number) { return a + b; }
            add(1, 2);
            add(
              1,
              2
            );
            const arrow = (x: number, y: number) => x + y;
            arrow(1, 2);
            function opt(a: number, b?: number, c = 3) { return a + (b || 0) + c; }
            opt(1);
            opt(1, 2);
            opt(1, 2, 3);
            function variadic(a: number, ...rest: number[]) { return a + rest.length; }
            variadic(1);
            variadic(1, 2, 3, 4);
            function destruct({ a, b }: { a: number; b: number }) { return a + b; }
            destruct({ a: 1, b: 2 });
            function onClick(this: HTMLElement, ev: Event) { return ev; }
            onClick(new Event("click"));
            const arrArgs = [1, 2];
            add(...arrArgs);
            function outer(x: number, cb: (a: number, b: number) => number) { return cb(x, x); }
            outer(add(1, 2), (a, b) => a + b);
            function genericId<T>(val: T): T { return val; }
            genericId<string>("ok");
            add?.(1, 2);
            function parse(x: string): number;
            function parse(x: string, radix: number): number;
            function parse(x: string, radix?: number): number { return Number(x); }
            parse("10");
            parse("10", 16);
        """.trimIndent()

        val problems = analyzePathB(validCode)
        assertFalse("Valid JS/TS calls must have 0 arity warnings: $problems", hasArityProblem(problems))

        val badOverload = """
            function parse(x: string): number;
            function parse(x: string, radix: number): number;
            function parse(x: string, radix?: number): number { return Number(x); }
            parse("10", 16, 99);
        """.trimIndent()
        val badProblems = analyzePathB(badOverload)
        assertTrue(
            "Invalid 3-arg call to 1/2-arg overloads must report arity warning: $badProblems",
            badProblems.any { it.code == ProblemCode.JS_TOO_MANY_ARGUMENTS.name && it.message.contains("No overload") }
        )
    }

    @Test
    fun crossFileOverloadsInSignatureHelpAndHover_esModulesReexportsCjsClassesAndInterfaces() {
        val dir = tempFolder.newFolder("proj")
        val libFile = File(dir, "lib.ts")
        val barrelFile = File(dir, "barrel.ts")
        val cjsFile = File(dir, "cjs.js")
        val consumerFile = File(dir, "consumer.ts")

        val libCode = """
            /** Parses a value */
            export function parse(x: string): number;
            /** Parses with radix */
            export function parse(x: string, radix: number): number;
            export function parse(x: string, radix?: number): number { return 0; }

            export class Api {
                constructor(url: string);
                constructor(url: string, timeout: number);
                constructor(url: string, timeout?: number) {}
                fetch(id: number): string;
                fetch(ids: number[]): string[];
                fetch(arg: any): any { return arg; }
            }

            export interface Formatter {
                format(v: string): string;
                format(v: number): string;
            }

            export function compute(x: string): string;
            export function compute(x: number): number;
            export function compute(x: any): any { return x; }
        """.trimIndent()
        libFile.writeText(libCode)

        val barrelCode = "export { parse as parsedFn } from './lib';\nexport * from './lib';\n"
        barrelFile.writeText(barrelCode)

        val cjsCode = """
            function fmt(a: string): string;
            function fmt(a: string, upper: boolean): string;
            function fmt(a: string, upper?: boolean): string { return a; }
            module.exports = { fmt };
        """.trimIndent()
        cjsFile.writeText(cjsCode)

        val consumerCode = """
            import { parsedFn, Api, Formatter, compute } from './barrel';
            import * as mod from './lib';
            const { fmt } = require('./cjs');
            parsedFn("1", 16);
            mod.parse("1");
            fmt("hi");
            const api = new Api("https://x");
            api.fetch(1);
            let f: Formatter;
            f.format(1);
            const r1 = compute("a");
            const r2 = compute(1);
        """.trimIndent()
        consumerFile.writeText(consumerCode)

        val idx = WorkspaceIndex.getInstance()
        for (f in listOf(libFile, barrelFile, cjsFile, consumerFile)) {
            val txt = f.readText()
            val tok = JsLexer.tokenize(txt)
            val tr = JsParser.parseFull(txt, tok)
            tr.buildNodesByOffset()
            val sc = ScopeTree.build(tr)
            idx.updateParseResult(f.absolutePath, ParseResult(f, txt, tok, tr, sc, ParseResult.MODE_FULL))
            idx.updateDocumentSnapshot(f.absolutePath, txt, if (f.name.endsWith(".ts")) "typescript" else "javascript")
        }

        val snap = TextSnapshot(consumerFile.absolutePath, 1, "typescript", consumerCode)

        // 1. Barrel re-exported aliased overload signatureHelp (and activeSignature = 1 on 2nd arg)
        val parsedCallLine = consumerCode.lines().indexOfFirst { it.contains("parsedFn(") }
        val parsedHelp = JsSignatureParser.parse(snap, LspPosition(parsedCallLine, consumerCode.lines()[parsedCallLine].indexOf("16")))
        assertNotNull("Barrel re-exported overload signatureHelp should resolve", parsedHelp)
        assertEquals("Implementation signature must be hidden when >=2 public overloads exist", 2, parsedHelp!!.signatures.size)
        assertEquals(1, parsedHelp.activeSignature)

        // 2. Namespace import mod.parse(...)
        val modLine = consumerCode.lines().indexOfFirst { it.contains("mod.parse(") }
        val modHelp = JsSignatureParser.parse(snap, LspPosition(modLine, consumerCode.lines()[modLine].indexOf("\"1\"")))
        assertNotNull("Namespace import overload signatureHelp should resolve", modHelp)
        assertEquals(2, modHelp!!.signatures.size)

        // 3. CommonJS require overload
        val cjsLine = consumerCode.lines().indexOfFirst { it.contains("fmt(") }
        val cjsHelp = JsSignatureParser.parse(snap, LspPosition(cjsLine, consumerCode.lines()[cjsLine].indexOf("\"hi\"")))
        assertNotNull("CommonJS overload signatureHelp should resolve", cjsHelp)
        assertEquals(2, cjsHelp!!.signatures.size)

        // 4. Cross-file class constructor & method overloads
        val ctorLine = consumerCode.lines().indexOfFirst { it.contains("new Api(") }
        val ctorHelp = JsSignatureParser.parse(snap, LspPosition(ctorLine, consumerCode.lines()[ctorLine].indexOf("\"https")))
        assertNotNull("Cross-file constructor overloads should resolve", ctorHelp)
        assertEquals(2, ctorHelp!!.signatures.size)

        val fetchLine = consumerCode.lines().indexOfFirst { it.contains("api.fetch(") }
        val fetchHelp = JsSignatureParser.parse(snap, LspPosition(fetchLine, consumerCode.lines()[fetchLine].indexOf("1)")))
        assertNotNull("Cross-file method overloads should resolve", fetchHelp)
        assertEquals(2, fetchHelp!!.signatures.size)

        // 5. Cross-file interface method overloads
        val fmtLine = consumerCode.lines().indexOfFirst { it.contains("f.format(") }
        val fmtHelp = JsSignatureParser.parse(snap, LspPosition(fmtLine, consumerCode.lines()[fmtLine].indexOf("1)")))
        assertNotNull("Cross-file interface method overloads should resolve", fmtHelp)
        assertEquals(2, fmtHelp!!.signatures.size)

        // 6. Cross-file Hover with multiple overload cards
        val lsp = JsLspServer(idx)
        val importLine = 0
        val parsedImportCol = consumerCode.lines()[importLine].indexOf("parsedFn") + 2
        val hover = lsp.hover(snap, LspPosition(importLine, parsedImportCol))
        assertNotNull("Cross-file hover should resolve", hover)
        assertTrue("Cross-file hover must carry >=2 overload cards", hover!!.hasMultipleOverloads())
        assertEquals(2, hover.overloadContents.size)

        // 7. Overload return-type resolution
        val cTree = JsParser.parseFull(consumerCode, JsLexer.tokenize(consumerCode)).also { it.buildNodesByOffset() }
        val cScope = ScopeTree.build(cTree)
        val retStr = JsTypeResolver.resolveCallReturnType("compute(\"a\")", consumerCode.indexOf("compute(\"a\")"), consumerCode, cTree, cScope, emptyMap(), consumerFile)
        val retNum = JsTypeResolver.resolveCallReturnType("compute(1)", consumerCode.indexOf("compute(1)"), consumerCode, cTree, cScope, emptyMap(), consumerFile)
        assertEquals("string", retStr)
        assertEquals("number", retNum)
    }

    @Test
    fun scanBackwardFromCursor_ignoresCommasInsideGenericTypeArgs() {
        val code = "fn(new Map<string, number>(), \"second\");"
        val offset = code.indexOf("\"second\"") + 2
        val scan = JsSignatureParser.scanBackwardFromCursor(code, offset)
        assertNotNull(scan)
        assertEquals(1, scan!!.activeParameterIndex)
    }
}
