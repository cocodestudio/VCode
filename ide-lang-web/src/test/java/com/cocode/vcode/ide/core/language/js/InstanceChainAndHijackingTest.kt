package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine
import com.cocode.vcode.ide.core.language.ts.TsFormatter
import com.cocode.vcode.ide.core.language.ts.TsLinter
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import com.cocode.vcode.ide.core.model.Problem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class InstanceChainAndHijackingTest : BaseJsAstTest() {

    private fun tsLabelsFor(code: String, marker: String, currentFile: File? = null): Set<String> {
        val engine = TsAutoCompleteEngine()
        if (currentFile != null) {
            engine.setCurrentFile(currentFile)
            engine.setWorkspaceRoot(currentFile.parentFile)
        }
        val pos = code.lastIndexOf(marker) + marker.length
        val items: List<CompletionItem> = engine.getSuggestions(code, pos)
        return items.mapNotNull { it.label }.toSet()
    }

    private fun jsLabelsFor(code: String, marker: String): Set<String> {
        val pos = code.lastIndexOf(marker) + marker.length
        return getCompletions(code, pos).mapNotNull { it.label }.toSet()
    }

    @Test
    fun newInstanceVariableAndDirectCall_neverHijacksToString() {
        val code = """
            class User {
                id: number;
                email: string;
            }
            class Api {
                endpoint: string;
                constructor(url: string) {
                    this.endpoint = url;
                }
                fetch(): User {
                    return new User();
                }
                static create(url: string): Api {
                    return new Api(url);
                }
            }
            const api = new Api('url');
            api.
        """.trimIndent()
        val apiLabels = tsLabelsFor(code, "api.")
        assertTrue("Expected Api members, got: $apiLabels", apiLabels.containsAll(listOf("endpoint", "fetch")))
        assertFalse("Must not leak String members: $apiLabels", apiLabels.contains("toUpperCase") || apiLabels.contains("trim"))

        val directNew = code.replace("api.", "new Api('url').")
        val directLabels = tsLabelsFor(directNew, "new Api('url').")
        assertTrue("Expected instance members on new Api('url')., got: $directLabels", directLabels.containsAll(listOf("endpoint", "fetch")))
        assertFalse("new Api('url'). must not leak static-only create(): $directLabels", directLabels.contains("create"))

        val staticLabels = tsLabelsFor(code.replace("api.", "Api."), "Api.")
        assertTrue("Expected static create() on Api., got: $staticLabels", staticLabels.contains("create"))
    }

    @Test
    fun newInstanceVariable_shadowingWindowGlobalsAndSubsequentAssignment() {
        val shadowedName = """
            class Api {
                endpoint: string;
                ping(): boolean { return true; }
            }
            const name = new Api('url');
            name.
        """.trimIndent()
        val nameLabels = tsLabelsFor(shadowedName, "name.")
        assertTrue("Expected Api members for `const name = new Api('url')`, got: $nameLabels",
            nameLabels.containsAll(listOf("endpoint", "ping")))
        assertFalse("Must not leak String members: $nameLabels", nameLabels.contains("toUpperCase"))

        val reassigned = """
            class Api {
                endpoint: string;
                ping(): boolean { return true; }
            }
            let api;
            api = new Api('url');
            api.
        """.trimIndent()
        val reassignedLabels = tsLabelsFor(reassigned, "api.")
        assertTrue("Expected Api members after reassignment, got: $reassignedLabels",
            reassignedLabels.containsAll(listOf("endpoint", "ping")))
    }

    @Test
    fun chainedNewAndAsyncCalls_resolveReturnTypeForTypedAndUntypedClasses() {
        val typedChain = """
            class User {
                username: string;
                save(): void {}
            }
            class Api {
                constructor(url: string) {}
                fetch(): User { return new User(); }
                async fetchAsync(): Promise<User> { return new User(); }
            }
            new Api('url').fetch().
        """.trimIndent()
        assertTrue(tsLabelsFor(typedChain, "new Api('url').fetch().").containsAll(listOf("username", "save")))
        assertTrue(tsLabelsFor(typedChain.replace("new Api('url').fetch().", "(new Api('url').fetch())."), "(new Api('url').fetch()).")
            .containsAll(listOf("username", "save")))

        val storedChain = typedChain.replace("new Api('url').fetch().", "const api = new Api('url'); api.fetch().")
        assertTrue(tsLabelsFor(storedChain, "api.fetch().").containsAll(listOf("username", "save")))

        val awaitedChain = typedChain.replace("new Api('url').fetch().", "const res = await new Api('url').fetchAsync(); res.")
        assertTrue(tsLabelsFor(awaitedChain, "res.").containsAll(listOf("username", "save")))

        val untypedJs = """
            class Api {
                constructor(url) { this.url = url; }
                fetch() { return { ok: true, count: 1 }; }
            }
            new Api('url').fetch().
        """.trimIndent()
        val untypedLabels = jsLabelsFor(untypedJs, "new Api('url').fetch().")
        assertTrue("Expected untyped JS return object keys, got: $untypedLabels",
            untypedLabels.containsAll(listOf("ok", "count")))
    }

    @Test
    fun crossFileImportedApiAndNamespaceImport_resolveInstanceAndChain() {
        val dir = Files.createTempDirectory("vcode_instance_chain_test").toFile()
        try {
            val apiFile = File(dir, "api.ts")
            apiFile.writeText(
                """
                export class User {
                    userId: number;
                    profileUrl: string;
                }
                export class Api {
                    baseUrl: string;
                    constructor(url: string) { this.baseUrl = url; }
                    fetch(): User { return new User(); }
                }
                """.trimIndent()
            )
            val mainFile = File(dir, "main.ts")
            val index = WorkspaceIndex.getInstance()
            index.clear()
            index.updateParseResult(apiFile.absolutePath, parseFile(apiFile.absolutePath, apiFile.readText()))

            val namedImport = """
                import { Api } from './api';
                const api = new Api('url');
                api.
            """.trimIndent()
            mainFile.writeText(namedImport)
            assertTrue(tsLabelsFor(namedImport, "api.", mainFile).containsAll(listOf("baseUrl", "fetch")))

            val chainedImport = """
                import { Api } from './api';
                new Api('url').fetch().
            """.trimIndent()
            mainFile.writeText(chainedImport)
            assertTrue(tsLabelsFor(chainedImport, "new Api('url').fetch().", mainFile).containsAll(listOf("userId", "profileUrl")))

            val nsImport = """
                import * as mod from './api';
                new mod.Api('url').
            """.trimIndent()
            mainFile.writeText(nsImport)
            assertTrue("Expected Api members on `new mod.Api('url').`",
                tsLabelsFor(nsImport, "new mod.Api('url').", mainFile).containsAll(listOf("baseUrl", "fetch")))
        } finally {
            WorkspaceIndex.getInstance().clear()
            dir.deleteRecursively()
        }
    }

    @Test
    fun builtinMethodCollisionsAndShadowedGlobals_areNotHijacked() {
        val collisionCode = """
            class Result {
                resultCode: number;
            }
            class Api {
                replace(a: string): Result { return new Result(); }
                slice(n: number): Result { return new Result(); }
                filter(fn: any): Result { return new Result(); }
                text(): Result { return new Result(); }
                json(): Result { return new Result(); }
                then(cb: any): Result { return new Result(); }
            }
            const api = new Api();
            const r1 = api.replace('x');
            r1.
        """.trimIndent()
        assertTrue(tsLabelsFor(collisionCode, "r1.").contains("resultCode"))
        assertFalse(tsLabelsFor(collisionCode, "r1.").contains("toUpperCase"))

        val r2 = collisionCode.replace("const r1 = api.replace('x');\nr1.", "const r2 = api.slice(1);\nr2.")
        assertTrue(tsLabelsFor(r2, "r2.").contains("resultCode"))

        val r3 = collisionCode.replace("const r1 = api.replace('x');\nr1.", "const r3 = api.filter(null);\nr3.")
        assertTrue(tsLabelsFor(r3, "r3.").contains("resultCode"))

        val shadowedFetch = """
            class User { userName: string; }
            function fetch(): User { return new User(); }
            const u = fetch();
            u.
        """.trimIndent()
        val uLabels = tsLabelsFor(shadowedFetch, "u.")
        assertTrue("Expected userName on shadowed fetch(), got: $uLabels", uLabels.contains("userName"))
        assertFalse("Must not leak Promise.then on shadowed fetch(), got: $uLabels", uLabels.contains("then"))

        val shadowedWindow = """
            const window = { customProp: 1 };
            window.
        """.trimIndent()
        val winLabels = tsLabelsFor(shadowedWindow, "window.")
        assertTrue("Expected customProp on shadowed window, got: $winLabels", winLabels.contains("customProp"))

        val customDomLike = """
            class MyElement { tagCode: number; }
            class UserEvent { userId: number; }
            const el = new MyElement();
            const ev = new UserEvent();
            el.
        """.trimIndent()
        assertTrue(tsLabelsFor(customDomLike, "el.").contains("tagCode"))
        assertFalse(tsLabelsFor(customDomLike, "el.").contains("querySelector"))
        assertTrue(tsLabelsFor(customDomLike.replace("el.", "ev."), "ev.").contains("userId"))
        assertFalse(tsLabelsFor(customDomLike.replace("el.", "ev."), "ev.").contains("preventDefault"))
    }

    @Test
    fun genericsFluentThisFieldsArraysAndMultiStepChains_resolveCleanly() {
        val genericCode = """
            class User { userName: string; }
            class Box<T> {
                value: T;
                constructor(v: T) { this.value = v; }
                unwrap(): T { return this.value; }
            }
            const u = new User();
            new Box<User>(u).
        """.trimIndent()
        assertTrue(tsLabelsFor(genericCode, "new Box<User>(u).").containsAll(listOf("value", "unwrap")))
        val unwrapLabels = tsLabelsFor(genericCode.replace("new Box<User>(u).", "new Box<User>(u).unwrap()."), "new Box<User>(u).unwrap().")
        assertTrue("Expected userName on new Box<User>(u).unwrap()., got: $unwrapLabels", unwrapLabels.contains("userName"))

        val fluentCode = """
            class User { userName: string; }
            class Api {
                fetch(): User { return new User(); }
                static create(url: string): this { return new Api(); }
            }
            class Builder {
                setA(a: number): this { return this; }
                setB(b: number): this { return this; }
                build(): User { return new User(); }
            }
            Api.create('url').fetch().
        """.trimIndent()
        assertTrue(tsLabelsFor(fluentCode, "Api.create('url').fetch().").contains("userName"))
        assertTrue(tsLabelsFor(fluentCode.replace("Api.create('url').fetch().", "const b = new Builder(); b.setA(1).setB(2)."), "b.setA(1).setB(2).")
            .containsAll(listOf("setA", "setB", "build")))

        val fieldAndArrayCode = """
            class Api {
                endpoint: string;
                getChild(): Child { return new Child(); }
            }
            class Child {
                getGrandchild(): Grandchild { return new Grandchild(); }
            }
            class Grandchild {
                leafProp: number;
            }
            class App {
                api = new Api();
                run() {
                    this.api.
                }
            }
            const list = [new Api()];
            list[0].
        """.trimIndent()
        assertTrue(tsLabelsFor(fieldAndArrayCode, "this.api.").containsAll(listOf("endpoint", "getChild")))
        assertTrue(tsLabelsFor(fieldAndArrayCode, "list[0].").containsAll(listOf("endpoint", "getChild")))
        assertTrue(tsLabelsFor(fieldAndArrayCode.replace("list[0].", "for (const a of list) { a."), "a.")
            .containsAll(listOf("endpoint", "getChild")))
        assertTrue(tsLabelsFor(fieldAndArrayCode.replace("list[0].", "const api = new Api(); api.getChild().getGrandchild()."), "api.getChild().getGrandchild().")
            .contains("leafProp"))
    }

    @Test
    fun diagnosticEngineAlignment_arityAndTypeMismatch() {
        val arityCode = """
            class User { id: number; }
            class Api {
                constructor(url: string) {}
                fetch(id: number): User { return new User(); }
                replace(a: string): User { return new User(); }
            }
            function getApi(): Api { return new Api('x'); }

            new Api('url').fetch(1);
            new Api('url').fetch();
            getApi().fetch(1);
            getApi().fetch();
            new Api('url').replace('a');
        """.trimIndent()
        val problems = ArrayList<Problem>()
        val tokens = JsLexer.tokenize(arityCode)
        val tree = JsParser.parseFull(arityCode, tokens)
        tree.buildNodesByOffset()
        val scopeTree = ScopeTree.build(tree)
        JsSemanticLinter.analyze(null, arityCode, tokens, tree, scopeTree, WorkspaceIndex.getInstance(), problems)
        val arityMsgs = problems.map { it.message }
        assertTrue("Expected missing-arg warning for new Api('url').fetch(), got: $arityMsgs",
            arityMsgs.any { it.contains("fetch") && it.contains("expects 1") })
        assertTrue("Expected missing-arg warning for getApi().fetch(), got: $arityMsgs",
            arityMsgs.count { it.contains("fetch") && it.contains("expects 1") } >= 2)
        assertFalse("Must not falsely apply String.prototype.replace arity (expects 2) to Api.replace(a), got: $arityMsgs",
            arityMsgs.any { it.contains("replace") })

        val tsCode = """
            class User { id: number; }
            class Box<T> { constructor(v: T) {} }
            const u = new User();
            const s: string = new Box<User>(u);
        """.trimIndent()
        val tsProblems = TsLinter.analyze(null, tsCode)
        assertFalse("Must not falsely infer new Box<User>(u) as boolean, got: ${tsProblems.map { it.message }}",
            tsProblems.any { it.message.contains("'boolean'") })
    }

    @Test
    fun formatterHandlesNewExpressionsAndChainedNewWithoutStackOverflow() {
        val code = """
            const api = new Api('url');
            const user = new Api('url').fetch();
            const ns = new mod.Api('url');
            const box = new Box<User>(u);
        """.trimIndent()
        val formatted = TsFormatter().format(code, FormatterOptions.DEFAULT).formattedText
        assertTrue("Expected formatted output to contain new Api(\"url\"), got:\n$formatted", formatted.contains("new Api(\"url\")"))
        assertTrue(formatted.contains("new Api(\"url\").fetch()"))
        assertTrue(formatted.contains("new mod.Api(\"url\")"))
        assertTrue(formatted.contains("new Box<User>(u)"))
    }
}
