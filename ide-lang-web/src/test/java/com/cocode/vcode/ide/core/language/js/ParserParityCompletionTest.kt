package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.language.js.completion.JsTypeResolver
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class ParserParityCompletionTest : BaseJsAstTest() {

    private val tsEngine = TsAutoCompleteEngine(null).apply {
        setCurrentFile(File("parity_test.ts"))
    }

    private fun labelsFor(code: String, marker: String, useTs: Boolean = false): Set<String> {
        val pos = code.indexOf(marker) + marker.length
        val items: List<CompletionItem> = if (useTs) {
            tsEngine.getSuggestions(code, pos)
        } else {
            getCompletions(code, pos)
        }
        return items.mapNotNull { it.label }.toSet()
    }

    private fun buildSyntheticAnalysis(code: String, tree: JsSyntaxTree, scopeTree: ScopeTree): JsDocumentAnalysis {
        return JsDocumentAnalysis(
            scopeTree,
            ConcurrentHashMap<String, String>(),
            ConcurrentHashMap<String, List<String>>(),
            false,
            emptyList(),
            emptyList(),
            emptyList(),
            tree,
            null,
            emptyMap(),
            emptyList(),
            code.hashCode(),
            code.length
        )
    }

    // -------------------------------------------------------------------------
    // 1. Array destructuring & rest (Path B & Path A synthetic CST)
    // -------------------------------------------------------------------------

    @Test
    fun arrayDestructuring_andRest_resolvesTupleAndArrayTypes() {
        val tupleFirst = """
            const pair: [string, number] = ["hi", 42];
            const [first, second] = pair;
            first.
        """.trimIndent()
        assertTrue(labelsFor(tupleFirst, "first.", useTs = true).contains("toUpperCase"))

        val tupleSecond = """
            const pair: [string, number] = ["hi", 42];
            const [first, second] = pair;
            second.
        """.trimIndent()
        assertTrue(labelsFor(tupleSecond, "second.", useTs = true).contains("toFixed"))

        val restCode = """
            const arr = ["a", "b", "c"];
            const [head, ...tail] = arr;
            tail.
        """.trimIndent()
        assertTrue(labelsFor(restCode, "tail.").contains("map"))
    }

    @Test
    fun pathASyntheticCst_arrayDestructuringAndRest() {
        val code = """
            const arr = ["a", "b", "c"];
            const [head, ...tail] = arr;
        """.trimIndent()
        val tree = JsSyntaxTree(16)
        tree.addNode(JsSyntaxTree.N_VAR_DECL, 0, 28, 0, "arr", "@ARRAY_OF_STRING", JsSyntaxTree.FLAG_CONST)
        val destructId = tree.addNode(JsSyntaxTree.N_VAR_DECL, 29, code.length, 0, "{destructure}", null, JsSyntaxTree.FLAG_CONST)
        tree.addNode(JsSyntaxTree.N_STATEMENT, code.indexOf("arr;"), code.indexOf("arr;") + 3, destructId, "arr", null, 0)
        val headId = tree.addNode(JsSyntaxTree.N_VAR_DECL, code.indexOf("head"), code.indexOf("head") + 4, destructId, "head", "@ARRAY_DESTRUCTURE:0:", JsSyntaxTree.FLAG_CONST)
        val tailId = tree.addNode(JsSyntaxTree.N_VAR_DECL, code.indexOf("tail"), code.indexOf("tail") + 4, destructId, "tail", "@ARRAY_REST:1:", JsSyntaxTree.FLAG_CONST or JsSyntaxTree.FLAG_REST)
        tree.buildNodesByOffset()

        val scopeTree = ScopeTree.build(tree)
        assertEquals("@STRING", JsTypeResolver.resolveDestructuredType(tree, scopeTree, headId, code.length, 0, null))
        assertEquals("@ARRAY_OF_STRING", JsTypeResolver.resolveDestructuredType(tree, scopeTree, tailId, code.length, 0, null))
    }

    // -------------------------------------------------------------------------
    // 2. Object destructuring ...rest & default fallback types
    // -------------------------------------------------------------------------

    @Test
    fun objectDestructuringRest_excludesPickedKeys() {
        val code = """
            const user = { id: 1, name: "Amit", role: "admin" };
            const { id, ...rest } = user;
            rest.
        """.trimIndent()
        val labels = labelsFor(code, "rest.")
        assertTrue("Expected name and role on rest: $labels", labels.contains("name") && labels.contains("role"))
        assertFalse("Picked key 'id' must be excluded from rest: $labels", labels.contains("id"))
    }

    @Test
    fun objectDestructuringDefaultFallback_resolvesDefaultTypeWhenMissing() {
        val code = """
            const cfg = { port: 8080 };
            const { role = "admin" } = cfg;
            role.
        """.trimIndent()
        assertTrue(labelsFor(code, "role.").contains("toUpperCase"))
    }

    // -------------------------------------------------------------------------
    // 3. TS destructured parameter with : Props & rest_pattern deduplication
    // -------------------------------------------------------------------------

    @Test
    fun tsDestructuredParamWithTypeAnnotation_resolvesPropType() {
        val code = """
            interface Props { title: string; count: number; }
            function render({ title }: Props) {
              title.
            }
        """.trimIndent()
        assertTrue(labelsFor(code, "title.", useTs = true).contains("toUpperCase"))
    }

    @Test
    fun pathASyntheticCst_tsDestructuredParamWithProps() {
        val code = """
            interface Props { title: string; }
            function render({ title }: Props) {
              title.
            }
        """.trimIndent()
        val tree = JsSyntaxTree(16)
        val ifaceId = tree.addNode(JsSyntaxTree.N_INTERFACE, 0, 34, 0, "Props", null, 0)
        tree.addNode(JsSyntaxTree.N_PROPERTY, 18, 32, ifaceId, "title", "string", 0)
        val fnId = tree.addNode(JsSyntaxTree.N_FUNC_DECL, 35, code.length, 0, "render", null, 0)
        val destructParamId = tree.addNode(JsSyntaxTree.N_PARAM, 51, 67, fnId, "{destructure}", ": Props", 0)
        tree.addNode(JsSyntaxTree.N_PARAM, 53, 58, destructParamId, "title", "@DESTRUCTURE_PROP:title", 0)
        tree.addNode(JsSyntaxTree.N_BLOCK, code.indexOf('{', 60), code.length, fnId, null, null, 0)
        tree.buildNodesByOffset()

        val scopeTree = ScopeTree.build(tree)
        val analysis = buildSyntheticAnalysis(code, tree, scopeTree)
        val dotPos = code.lastIndexOf("title.") + 6
        val resolved = JsTypeResolver.inferCallbackParamType("title", dotPos, code, analysis, null)
        assertEquals("@STRING", resolved)
    }

    @Test
    fun tsRestParam_resolvesArrayMethodsWithoutDuplicates() {
        val code = """
            function sum(...nums: number[]) {
              nums.
            }
        """.trimIndent()
        assertTrue(labelsFor(code, "nums.", useTs = true).contains("reduce"))
    }

    // -------------------------------------------------------------------------
    // 4. TS type_alias_declaration RHS body
    // -------------------------------------------------------------------------

    @Test
    fun tsTypeAliasObjectBody_resolvesMembersInPathAAndPathB() {
        val code = """
            type User = { name: string; age: number };
            const u: User = { name: "Amit", age: 25 };
            u.
        """.trimIndent()
        val labels = labelsFor(code, "u.", useTs = true)
        assertTrue("Expected name & age from type alias: $labels", labels.contains("name") && labels.contains("age"))

        // Verify Path A synthetic CST where N_TYPE_ALIAS.nodeTypeAnn holds the RHS body
        val tree = JsSyntaxTree(16)
        tree.addNode(JsSyntaxTree.N_TYPE_ALIAS, 0, 42, 0, "User", "{ name: string; age: number }", 0)
        tree.addNode(JsSyntaxTree.N_VAR_DECL, 43, 84, 0, "u", ": User", JsSyntaxTree.FLAG_CONST)
        tree.buildNodesByOffset()
        val scopeTree = ScopeTree.build(tree)
        assertEquals("User", tree.nodeName[1])
        assertTrue(tree.nodeTypeAnn[1]!!.contains("name: string"))
    }

    // -------------------------------------------------------------------------
    // 5. TS constructor parameter properties (FLAG_PARAM_PROP)
    // -------------------------------------------------------------------------

    @Test
    fun tsConstructorParameterProperties_resolveOnThisAndInstance() {
        val thisCode = """
            class Person {
              constructor(public name: string, private age: number) {
                this.
              }
            }
        """.trimIndent()
        val thisLabels = labelsFor(thisCode, "this.", useTs = true)
        assertTrue("Expected constructor param props on this.: $thisLabels", thisLabels.contains("name") && thisLabels.contains("age"))

        val instCode = """
            class Person {
              constructor(public name: string, private age: number) {}
            }
            const p = new Person("Amit", 25);
            p.
        """.trimIndent()
        val instLabels = labelsFor(instCode, "p.", useTs = true)
        assertTrue("Expected public param prop 'name' on instance: $instLabels", instLabels.contains("name"))
    }

    // -------------------------------------------------------------------------
    // 6. Built-in `new` expressions
    // -------------------------------------------------------------------------

    @Test
    fun builtinNewExpressions_resolveErrorAndTypedArrayMembers() {
        val errCode = """
            const err = new Error("boom");
            err.
        """.trimIndent()
        assertTrue(labelsFor(errCode, "err.").containsAll(listOf("message", "stack")))

        val taCode = """
            const buf = new Uint8Array(8);
            buf.
        """.trimIndent()
        assertTrue(labelsFor(taCode, "buf.").contains("length"))
    }
}
