package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.language.js.completion.JsMemberCompletionProvider
import com.cocode.vcode.ide.core.language.js.completion.JsTypeResolver
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class CallbackAndHofCompletionTest : BaseJsAstTest() {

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

    private fun labelsFor(code: String, marker: String): Set<String> {
        val pos = code.indexOf(marker) + marker.length
        val items: List<CompletionItem> = getCompletions(code, pos)
        return items.mapNotNull { it.label }.toSet()
    }

    private fun labelsForAllMarkers(code: String, marker: String): Set<String> {
        val pos = code.lastIndexOf(marker) + marker.length
        val items: List<CompletionItem> = getCompletions(code, pos)
        return items.mapNotNull { it.label }.toSet()
    }

    // -------------------------------------------------------------------------
    // 1. Direct array literal receiver & 1st / 2nd / 3rd params
    // -------------------------------------------------------------------------

    @Test
    fun arrayLiteralForEach_resolvesItemIndexAndArrayParams() {
        val itemCode = """
            ["a", "b"].forEach((item, index, arr) => {
              item.
            });
        """.trimIndent()
        val itemLabels = labelsFor(itemCode, "item.")
        assertTrue("Expected string methods on item: $itemLabels", itemLabels.contains("toUpperCase"))

        val indexCode = """
            ["a", "b"].forEach((item, index, arr) => {
              index.
            });
        """.trimIndent()
        val indexLabels = labelsFor(indexCode, "index.")
        assertTrue("Expected number methods on index: $indexLabels", indexLabels.contains("toFixed"))

        val arrCode = """
            ["a", "b"].forEach((item, index, arr) => {
              arr.
            });
        """.trimIndent()
        val arrLabels = labelsFor(arrCode, "arr.")
        assertTrue("Expected array methods on arr: $arrLabels", arrLabels.contains("push") && arrLabels.contains("map"))
        assertFalse("arr must not be typed as number: $arrLabels", arrLabels.contains("toFixed"))
    }

    // -------------------------------------------------------------------------
    // 2. Single unparenthesized arrow param & object shape array
    // -------------------------------------------------------------------------

    @Test
    fun objectShapeArrayForEach_singleUnparenthesizedParam() {
        val code = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(u => {
              u.
            });
        """.trimIndent()

        val labels = labelsFor(code, "u.")
        assertTrue("Expected name & age on u: $labels", labels.contains("name") && labels.contains("age"))
    }

    // -------------------------------------------------------------------------
    // 3. Destructured callback param + 2nd index param
    // -------------------------------------------------------------------------

    @Test
    fun destructuredObjectCallbackParam_resolvesPropTypesAndIndex() {
        val nameCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(({ name, age }, i) => {
              name.
            });
        """.trimIndent()
        val nameLabels = labelsFor(nameCode, "name.")
        assertTrue("Expected string methods on destructured name: $nameLabels", nameLabels.contains("toUpperCase"))

        val ageCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(({ name, age }, i) => {
              age.
            });
        """.trimIndent()
        val ageLabels = labelsFor(ageCode, "age.")
        assertTrue("Expected number methods on destructured age: $ageLabels", ageLabels.contains("toFixed"))

        val iCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(({ name, age }, i) => {
              i.
            });
        """.trimIndent()
        val iLabels = labelsFor(iCode, "i.")
        assertTrue("Expected number methods on 2nd param i: $iLabels", iLabels.contains("toFixed"))
    }

    // -------------------------------------------------------------------------
    // 4. Regular function expression callback (Path B & Path A synthetic CST)
    // -------------------------------------------------------------------------

    @Test
    fun functionExpressionCallback_resolvesParamAndIndex() {
        val uCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(function (u, idx) {
              u.
            });
        """.trimIndent()
        assertTrue(labelsFor(uCode, "u.").containsAll(listOf("name", "age")))

        val idxCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(function (u, idx) {
              idx.
            });
        """.trimIndent()
        assertTrue(labelsFor(idxCode, "idx.").contains("toFixed"))
    }

    @Test
    fun pathASyntheticCst_functionExpressionAndDestructuredParams() {
        val code = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(function (u, idx) {
              u.
              idx.
            });
        """.trimIndent()

        // Simulate Path A (nativeFlattenToSyntaxTree) where N_PARAM has null nodeTypeAnn
        val tree = JsSyntaxTree(32)
        val usersDecl = tree.addNode(JsSyntaxTree.N_VAR_DECL, 0, 42, 0, "users", "@ARRAY_OF_INLINE_SHAPE:name,age", JsSyntaxTree.FLAG_CONST)
        assertTrue(usersDecl > 0)
        val callId = tree.addNode(JsSyntaxTree.N_CALL_EXPR, 43, code.length, 0, "users.forEach", null, 0)
        val fnId = tree.addNode(JsSyntaxTree.N_FUNC_DECL, 57, code.length - 2, callId, null, null, 0)
        val uOffset = code.indexOf("u, idx")
        tree.addNode(JsSyntaxTree.N_PARAM, uOffset, uOffset + 1, fnId, "u", null, 0)
        val idxOffset = code.indexOf("idx)")
        tree.addNode(JsSyntaxTree.N_PARAM, idxOffset, idxOffset + 3, fnId, "idx", null, 0)
        tree.addNode(JsSyntaxTree.N_BLOCK, code.indexOf('{'), code.length - 2, fnId, null, null, 0)
        tree.buildNodesByOffset()

        val scopeTree = ScopeTree.build(tree)
        val analysis = buildSyntheticAnalysis(code, tree, scopeTree)
        val uDot = code.indexOf("u.") + 1
        val uType = JsTypeResolver.inferCallbackParamType("u", uDot, code, analysis, null)
        assertEquals("@ELEMENT_OF:users", uType)
        val resolvedU = JsTypeResolver.resolveElementType(code, uType, uDot, tree, scopeTree, emptyMap())
        assertEquals("@INLINE_SHAPE:name,age", resolvedU)

        val idxDot = code.indexOf("idx.") + 3
        val idxType = JsTypeResolver.inferCallbackParamType("idx", idxDot, code, analysis, null)
        assertEquals("@NUMBER", idxType)
    }

    @Test
    fun pathASyntheticCst_destructuredObjectPatternParam() {
        val code = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(({ name, age }, i) => {
              name.
              i.
            });
        """.trimIndent()

        val tree = JsSyntaxTree(32)
        tree.addNode(JsSyntaxTree.N_VAR_DECL, 0, 42, 0, "users", "@ARRAY_OF_INLINE_SHAPE:name,age", JsSyntaxTree.FLAG_CONST)
        val callId = tree.addNode(JsSyntaxTree.N_CALL_EXPR, 43, code.length, 0, "users.forEach", null, 0)
        val arrowId = tree.addNode(JsSyntaxTree.N_ARROW_FUNC, 57, code.length - 2, callId, null, null, 0)
        val destructParamId = tree.addNode(JsSyntaxTree.N_PARAM, 58, 71, arrowId, "{destructure}", null, 0)
        tree.addNode(JsSyntaxTree.N_PARAM, 60, 64, destructParamId, "name", "@DESTRUCTURE_PROP:name", 0)
        tree.addNode(JsSyntaxTree.N_PARAM, 66, 69, destructParamId, "age", "@DESTRUCTURE_PROP:age", 0)
        tree.addNode(JsSyntaxTree.N_PARAM, 73, 74, arrowId, "i", null, 0)
        tree.addNode(JsSyntaxTree.N_BLOCK, code.indexOf('{', 70), code.length - 2, arrowId, null, null, 0)
        tree.buildNodesByOffset()

        val scopeTree = ScopeTree.build(tree)
        val analysis = buildSyntheticAnalysis(code, tree, scopeTree)
        val nameDot = code.lastIndexOf("name.") + 4
        val nameType = JsTypeResolver.inferCallbackParamType("name", nameDot, code, analysis, null)
        assertEquals("@STRING", nameType)

        val iDot = code.lastIndexOf("i.") + 1
        val iType = JsTypeResolver.inferCallbackParamType("i", iDot, code, analysis, null)
        assertEquals("@NUMBER", iType)
    }

    // -------------------------------------------------------------------------
    // 5. Chained HOFs & reduce / sort
    // -------------------------------------------------------------------------

    @Test
    fun chainedFilterMapForEach_resolvesMappedElementType() {
        val code = """
            const users = [{ name: "Amit", age: 25 }];
            users.filter(u => u.age > 18).map(u => u.name).forEach(n => {
              n.
            });
        """.trimIndent()

        val labels = labelsFor(code, "n.")
        assertTrue("Expected string methods on mapped n: $labels", labels.contains("toUpperCase") && labels.contains("trim"))
    }

    @Test
    fun reduceAndSortCallbacks_resolveAccumulatorAndElements() {
        val curCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.reduce((acc, cur, idx, arr) => {
              cur.
            });
        """.trimIndent()
        assertTrue(labelsFor(curCode, "cur.").containsAll(listOf("name", "age")))

        val idxCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.reduce((acc, cur, idx, arr) => {
              idx.
            });
        """.trimIndent()
        assertTrue(labelsFor(idxCode, "idx.").contains("toFixed"))

        val arrCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.reduce((acc, cur, idx, arr) => {
              arr.
            });
        """.trimIndent()
        assertTrue(labelsFor(arrCode, "arr.").contains("push"))

        val sortACode = """
            const users = [{ name: "Amit", age: 25 }];
            users.sort((a, b) => {
              a.
            });
        """.trimIndent()
        assertTrue(labelsFor(sortACode, "a.").containsAll(listOf("name", "age")))

        val sortBCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.sort((a, b) => {
              b.
            });
        """.trimIndent()
        assertTrue(labelsFor(sortBCode, "b.").containsAll(listOf("name", "age")))
    }

    // -------------------------------------------------------------------------
    // 6. Set, Map, NodeList, TypedArray .forEach()
    // -------------------------------------------------------------------------

    @Test
    fun setAndMapForEach_resolveCorrectValAndKeyTypes() {
        val setValCode = """
            new Set(["a"]).forEach((val, val2, s) => {
              val.
            });
        """.trimIndent()
        assertTrue(labelsFor(setValCode, "val.").contains("toUpperCase"))

        val setVal2Code = """
            new Set(["a"]).forEach((val, val2, s) => {
              val2.
            });
        """.trimIndent()
        assertTrue(labelsFor(setVal2Code, "val2.").contains("toUpperCase"))

        val setSCode = """
            new Set(["a"]).forEach((val, val2, s) => {
              s.
            });
        """.trimIndent()
        assertTrue(labelsFor(setSCode, "s.").contains("has"))

        val mapVCode = """
            const m = new Map([["k", 1]]);
            m.forEach((v, k, mp) => {
              v.
            });
        """.trimIndent()
        val vLabels = labelsFor(mapVCode, "v.")
        assertTrue("Map value should be number: $vLabels", vLabels.contains("toFixed"))

        val mapKCode = """
            const m = new Map([["k", 1]]);
            m.forEach((v, k, mp) => {
              k.
            });
        """.trimIndent()
        val kLabels = labelsFor(mapKCode, "k.")
        assertTrue("Map key should be string: $kLabels", kLabels.contains("toUpperCase"))

        val mapMpCode = """
            const m = new Map([["k", 1]]);
            m.forEach((v, k, mp) => {
              mp.
            });
        """.trimIndent()
        val mpLabels = labelsFor(mapMpCode, "mp.")
        assertTrue("Map 3rd param should be Map: $mpLabels", mpLabels.contains("get"))
    }

    @Test
    fun domQuerySelectorAllAndTypedArrayForEach_resolveElementsAndIndex() {
        val domElCode = """
            document.querySelectorAll("div").forEach((el, idx) => {
              el.
            });
        """.trimIndent()
        assertTrue(labelsFor(domElCode, "el.").contains("classList"))

        val domIdxCode = """
            document.querySelectorAll("div").forEach((el, idx) => {
              idx.
            });
        """.trimIndent()
        assertTrue(labelsFor(domIdxCode, "idx.").contains("toFixed"))

        val typedBCode = """
            new Uint8Array(4).forEach((b, i) => {
              b.
            });
        """.trimIndent()
        assertTrue(labelsFor(typedBCode, "b.").contains("toFixed"))

        val typedICode = """
            new Uint8Array(4).forEach((b, i) => {
              i.
            });
        """.trimIndent()
        assertTrue(labelsFor(typedICode, "i.").contains("toFixed"))
    }

    // -------------------------------------------------------------------------
    // 7. Promise.resolve().then, fetch().then().then(), and .catch()
    // -------------------------------------------------------------------------

    @Test
    fun promiseResolveThenAndCatch_resolveInnerTypes() {
        val promiseCode = """
            Promise.resolve("hi").then(res => {
              res.
            });
        """.trimIndent()
        assertTrue(labelsFor(promiseCode, "res.").contains("toUpperCase"))

        val catchCode = """
            Promise.reject(new Error("boom")).catch(err => {
              err.
            });
        """.trimIndent()
        assertTrue(labelsFor(catchCode, "err.").containsAll(listOf("message", "stack")))
    }

    @Test
    fun fetchSecondThen_doesNotMistypeAsResponse() {
        val code = """
            fetch("/api/data").then(r => r.json()).then(d => {
              d.
            });
        """.trimIndent()
        val dLabels = labelsFor(code, "d.")
        assertFalse("Second .then(d) must not be mistyped as Response: $dLabels", dLabels.contains("ok") && dLabels.contains("statusText"))
    }

    // -------------------------------------------------------------------------
    // 8. Unclosed mid-typing callback & CstContextResolver ERROR recovery
    // -------------------------------------------------------------------------

    @Test
    fun unclosedCallbacksWhileTyping_recoverReceiverAndElementTypes() {
        val unclosedArrow = """
            const users = [{ name: "Amit", age: 25 }];
            users.forEach(u => {
              u.
        """.trimIndent()
        assertTrue(labelsForAllMarkers(unclosedArrow, "u.").containsAll(listOf("name", "age")))

        val unclosedChained = """
            const users = [{ name: "Amit", age: 25 }];
            users.filter(u => u.age > 18).map(u => u.name).forEach(n => {
              n.
        """.trimIndent()
        assertTrue(labelsForAllMarkers(unclosedChained, "n.").contains("toUpperCase"))
    }

    @Test
    fun cstContextResolver_recoversUnclosedForAndCatch() {
        val code = """
            const users = [{ name: "Amit", age: 25 }];
            for (const u of users) {
              u.
        """.trimIndent()
        val tree = JsSyntaxTree(16)
        tree.addNode(JsSyntaxTree.N_VAR_DECL, 0, 42, 0, "users", "@ARRAY_OF_INLINE_SHAPE:name,age", JsSyntaxTree.FLAG_CONST)
        tree.buildNodesByOffset()
        val scopeTree = ScopeTree.build(tree)
        val varMap = ConcurrentHashMap<String, String>()
        CstContextResolver.populateScopeAndTypesFromLease(null, code, scopeTree, varMap, tree)
        val scopeAtCursor = scopeTree.findScopeAt(code.length, tree)
        val sym = scopeTree.lookupSymbol("u", scopeAtCursor, code.length, tree)
        assertNotEquals(null, sym)
        assertEquals("@ELEMENT_OF:users", tree.nodeTypeAnn[sym!![1]])
    }
}
