package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.language.js.completion.JsMemberCompletionProvider
import com.cocode.vcode.ide.core.language.js.completion.JsTypeResolver
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class LoopCompletionTest : BaseJsAstTest() {

    private val tsEngine = TsAutoCompleteEngine(null)

    private fun labelsFor(code: String, marker: String, useTs: Boolean = false): Set<String> {
        val pos = code.indexOf(marker) + marker.length
        val items: List<CompletionItem> = if (useTs) {
            tsEngine.getSuggestions(code, pos)
        } else {
            getCompletions(code, pos)
        }
        return items.mapNotNull { it.label }.toSet()
    }

    // -------------------------------------------------------------------------
    // 1. Reported failing cases
    // -------------------------------------------------------------------------

    @Test
    fun forOfStringLiteral_resolvesStringMembers() {
        val code = """
            for (const char of "hello") {
              char.
            }
        """.trimIndent()
        val labels = labelsFor(code, "char.")
        assertTrue("Expected toUpperCase: $labels", labels.contains("toUpperCase"))
        assertTrue("Expected trim: $labels", labels.contains("trim"))
        assertTrue("Expected slice: $labels", labels.contains("slice"))
        assertTrue("Expected length: $labels", labels.contains("length"))
    }

    @Test
    fun forInObject_resolvesStringKeys() {
        val code = """
            const user = { name: "Amit", age: 25 };
            for (const key in user) {
              key.
            }
        """.trimIndent()
        val labels = labelsFor(code, "key.")
        assertTrue("Expected toUpperCase: $labels", labels.contains("toUpperCase"))
        assertTrue("Expected trim: $labels", labels.contains("trim"))
        assertTrue("Expected length: $labels", labels.contains("length"))
    }

    @Test
    fun forInArray_resolvesStringNotNumber() {
        val code = """
            const arr = ["a", "b"];
            for (const index in arr) {
              index.
            }
        """.trimIndent()
        val labels = labelsFor(code, "index.")
        assertTrue("Expected toUpperCase: $labels", labels.contains("toUpperCase"))
        assertTrue("Expected trim: $labels", labels.contains("trim"))
        assertTrue("Expected length: $labels", labels.contains("length"))
        assertFalse("for...in index is string, not number: $labels", labels.contains("toFixed"))
    }

    // -------------------------------------------------------------------------
    // 2. Extended JS & TS loop matrix
    // -------------------------------------------------------------------------

    @Test
    fun forOfTemplateLiteral_resolvesStringMembers() {
        val code = """
            const name = "world";
            for (const char of `hi ${'$'}{name}`) {
              char.
            }
        """.trimIndent()
        val labels = labelsFor(code, "char.")
        assertTrue(labels.contains("toUpperCase"))
        assertTrue(labels.contains("trim"))
    }

    @Test
    fun forOfArrayLiterals_numberStringAndObjectShapes() {
        val numCode = """
            for (const n of [1, 2, 3]) {
              n.
            }
        """.trimIndent()
        assertTrue(labelsFor(numCode, "n.").contains("toFixed"))

        val strCode = """
            for (const s of ["a", "b"]) {
              s.
            }
        """.trimIndent()
        assertTrue(labelsFor(strCode, "s.").contains("trim"))

        val objCode = """
            for (const u of [{ name: "Amit", age: 25 }]) {
              u.
            }
        """.trimIndent()
        val objLabels = labelsFor(objCode, "u.")
        assertTrue(objLabels.contains("name"))
        assertTrue(objLabels.contains("age"))
    }

    @Test
    fun forOfSet_jsLiteralAndTsGeneric() {
        val jsCode = """
            for (const v of new Set(["a", "b"])) {
              v.
            }
        """.trimIndent()
        assertTrue(labelsFor(jsCode, "v.").contains("trim"))

        val tsCode = """
            const s: Set<number> = new Set();
            for (const n of s) {
              n.
            }
        """.trimIndent()
        assertTrue(labelsFor(tsCode, "n.", useTs = true).contains("toFixed"))
    }

    @Test
    fun forOfMap_destructuringKeysAndValues() {
        val kCode = """
            const m: Map<string, number> = new Map();
            for (const [k, v] of m) {
              k.
            }
        """.trimIndent()
        assertTrue(labelsFor(kCode, "k.", useTs = true).contains("trim"))

        val vCode = """
            const m: Map<string, number> = new Map();
            for (const [k, v] of m) {
              v.
            }
        """.trimIndent()
        assertTrue(labelsFor(vCode, "v.", useTs = true).contains("toFixed"))

        val keysCode = """
            const m: Map<string, number> = new Map();
            for (const k of m.keys()) {
              k.
            }
        """.trimIndent()
        val keysLabels = labelsFor(keysCode, "k.", useTs = true)
        assertTrue("Expected trim for m.keys(): $keysLabels", keysLabels.contains("trim"))

        val valuesCode = """
            const m: Map<string, number> = new Map();
            for (const v of m.values()) {
              v.
            }
        """.trimIndent()
        val valuesLabels = labelsFor(valuesCode, "v.", useTs = true)
        assertTrue("Expected toFixed for m.values(): $valuesLabels", valuesLabels.contains("toFixed"))
    }

    @Test
    fun forOfObjectAndArrayEntries_destructuring() {
        val objEntries = """
            const user = { name: "Amit", age: 25 };
            for (const [k, v] of Object.entries(user)) {
              k.
            }
        """.trimIndent()
        assertTrue(labelsFor(objEntries, "k.").contains("trim"))

        val arrIdxEntries = """
            const arr = ["a", "b"];
            for (const [idx, val] of arr.entries()) {
              idx.
            }
        """.trimIndent()
        val idxLabels = labelsFor(arrIdxEntries, "idx.")
        assertTrue("Expected toFixed for idx.: $idxLabels", idxLabels.contains("toFixed"))

        val arrValEntries = """
            const arr = ["a", "b"];
            for (const [idx, val] of arr.entries()) {
              val.
            }
        """.trimIndent()
        val valLabels = labelsFor(arrValEntries, "val.")
        assertTrue("Expected trim for val.: $valLabels", valLabels.contains("trim"))
    }

    @Test
    fun forOfObjectDestructuring_propertiesAndAliases() {
        val nameCode = """
            const users = [{ name: "Amit", age: 25 }];
            for (const { name, age: userAge } of users) {
              name.
            }
        """.trimIndent()
        val nameLabels = labelsFor(nameCode, "name.")
        assertTrue("Expected trim for name.: $nameLabels", nameLabels.contains("trim"))

        val ageCode = """
            const users = [{ name: "Amit", age: 25 }];
            for (const { name, age: userAge } of users) {
              userAge.
            }
        """.trimIndent()
        val ageLabels = labelsFor(ageCode, "userAge.")
        assertTrue("Expected toFixed for userAge.: $ageLabels", ageLabels.contains("toFixed"))
    }

    @Test
    fun forOfDomNodeList_resolvesElementMembers() {
        val code = """
            for (const el of document.querySelectorAll("div")) {
              el.
            }
        """.trimIndent()
        val labels = labelsFor(code, "el.")
        assertTrue("Expected classList for el.: $labels", labels.contains("classList"))
        assertTrue("Expected innerHTML for el.: $labels", labels.contains("innerHTML"))

        val prefixCode = """
            for (const el of document.querySelectorAll("div")) {
              el.get
            }
        """.trimIndent()
        val prefixLabels = labelsFor(prefixCode, "el.get")
        assertTrue("Expected getAttribute for el.get: $prefixLabels", prefixLabels.contains("getAttribute"))
    }

    @Test
    fun forOfTypedArray_resolvesNumberMembers() {
        val code = """
            for (const b of new Uint8Array(4)) {
              b.
            }
        """.trimIndent()
        assertTrue(labelsFor(code, "b.").contains("toFixed"))
    }

    @Test
    fun forAwaitOfPromises_unwrapsPromiseType() {
        val code = """
            async function run() {
              const promises: Promise<string>[] = [];
              for await (const item of promises) {
                item.
              }
            }
        """.trimIndent()
        assertTrue(labelsFor(code, "item.", useTs = true).contains("trim"))
    }

    @Test
    fun classicForLoop_resolvesNumberMembers() {
        val code = """
            for (let i = 0; i < 10; i++) {
              i.
            }
        """.trimIndent()
        assertTrue(labelsFor(code, "i.").contains("toFixed"))
    }

    @Test
    fun preDeclaredAndBracelessLoops_resolveMembers() {
        val preDeclared = """
            const user = { name: "Amit" };
            let k;
            for (k in user) {
              k.
            }
        """.trimIndent()
        assertTrue(labelsFor(preDeclared, "k.").contains("trim"))

        val braceless = """
            for (const c of "abc") c.
        """.trimIndent()
        assertTrue(labelsFor(braceless, "c.").contains("toUpperCase"))
    }

    @Test
    fun nestedLoopsAndShadowing_respectInnerScope() {
        val code = """
            for (const x of [1, 2]) {
              for (const x of ["a", "b"]) {
                x.
              }
            }
        """.trimIndent()
        val labels = labelsFor(code, "x.")
        assertTrue("Inner x should be string: $labels", labels.contains("trim"))
        assertFalse("Inner x should not be number: $labels", labels.contains("toFixed"))
    }

    // -------------------------------------------------------------------------
    // 3. Path A synthetic CST parity tests (exact C JNI node annotations)
    // -------------------------------------------------------------------------

    private fun resolveMembersWithSyntheticCst(
        source: String,
        cursorMarker: String,
        setupTree: (JsSyntaxTree) -> Unit
    ): Set<String> {
        val tree = JsSyntaxTree(32)
        setupTree(tree)
        tree.buildNodesByOffset()
        val scopeTree = ScopeTree.build(tree)
        val varTypeMap = ConcurrentHashMap<String, String>()
        val analysis = JsDocumentAnalysis(
            scopeTree, varTypeMap, ConcurrentHashMap(), false,
            null, null, null, tree, null, emptyMap(), emptyList(),
            source.hashCode(), source.length
        )
        val dotPos = source.indexOf(cursorMarker) + cursorMarker.length - 1
        val items = JsMemberCompletionProvider().getMemberCompletions(
            source, dotPos, "", null, analysis, null
        )
        return items.mapNotNull { it.label }.toSet()
    }

    @Test
    fun pathASyntheticCst_allCjniAnnotationsResolveIdentically() {
        val s1 = "for (const char of \"hello\") {\n  char.\n}"
        val l1 = resolveMembersWithSyntheticCst(s1, "char.") { tree ->
            val f = tree.addNode(JsSyntaxTree.N_FOR_STMT, 0, s1.length, 0, null, null, 0)
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 11, 15, f, "char", "@ELEMENT_OF:\"hello\"", JsSyntaxTree.FLAG_CONST)
        }
        assertTrue(l1.contains("toUpperCase"))

        val s2 = "for (const item of [\"a\", \"b\"]) {\n  item.\n}"
        val l2 = resolveMembersWithSyntheticCst(s2, "item.") { tree ->
            val f = tree.addNode(JsSyntaxTree.N_FOR_STMT, 0, s2.length, 0, null, null, 0)
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 11, 15, f, "item", "@ELEMENT_OF:[\"a\", \"b\"]", JsSyntaxTree.FLAG_CONST)
        }
        assertTrue(l2.contains("trim"))

        val s3 = "const user = { name: \"Amit\", age: 25 };\nfor (const [k, v] of Object.entries(user)) {\n  k.\n}"
        val l3 = resolveMembersWithSyntheticCst(s3, "k.") { tree ->
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 0, 39, 0, "user", "@OBJECT", JsSyntaxTree.FLAG_CONST)
            val f = tree.addNode(JsSyntaxTree.N_FOR_STMT, 40, s3.length, 0, null, null, 0)
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 52, 53, f, "k", "@TUPLE_ELEM:0:@ELEMENT_OF:Object.entries(user)", JsSyntaxTree.FLAG_CONST)
        }
        assertTrue(l3.contains("trim"))

        val s4 = "const users = [{ name: \"Amit\", age: 25 }];\nfor (const { name } of users) {\n  name.\n}"
        val l4 = resolveMembersWithSyntheticCst(s4, "name.") { tree ->
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 0, 42, 0, "users", "@ARRAY_OF_INLINE_SHAPE:name,age", JsSyntaxTree.FLAG_CONST)
            val f = tree.addNode(JsSyntaxTree.N_FOR_STMT, 43, s4.length, 0, null, null, 0)
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 56, 60, f, "name", "@PROP_OF:name:@ELEMENT_OF:users", JsSyntaxTree.FLAG_CONST)
        }
        assertTrue(l4.contains("trim"))

        val s5 = "const arr = [\"a\", \"b\"];\nfor (const index in arr) {\n  index.\n}"
        val l5 = resolveMembersWithSyntheticCst(s5, "index.") { tree ->
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 0, 23, 0, "arr", "@ARRAY_OF_STRING", JsSyntaxTree.FLAG_CONST)
            val f = tree.addNode(JsSyntaxTree.N_FOR_STMT, 24, s5.length, 0, null, null, 0)
            tree.addNode(JsSyntaxTree.N_VAR_DECL, 35, 40, f, "index", "@STRING", JsSyntaxTree.FLAG_CONST)
        }
        assertTrue(l5.contains("toUpperCase"))
        assertFalse(l5.contains("toFixed"))
    }
}
