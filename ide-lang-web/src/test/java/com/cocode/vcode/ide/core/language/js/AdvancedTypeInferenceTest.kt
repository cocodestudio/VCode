package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.language.js.completion.JsChainResolver
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AdvancedTypeInferenceTest : BaseJsAstTest() {

    private fun labelsFor(code: String, marker: String): Set<String> {
        val pos = code.lastIndexOf(marker) + marker.length
        val items: List<CompletionItem> = getCompletions(code, pos)
        assertFalse(
            "Completion detail must not leak raw @TYPE tags: ${items.map { it.detail }}",
            items.any { it.detail?.startsWith("@") == true }
        )
        return items.mapNotNull { it.label }.toSet()
    }

    @Test
    fun functionAndConciseArrowObjectReturns_preserveTypedShape() {
        val fnCode = """
            function makeUser() {
                return { name: "Amit", age: 25 };
            }
            makeUser().name.
        """.trimIndent()
        assertTrue(labelsFor(fnCode, "makeUser().name.").contains("toUpperCase"))

        val arrowCode = """
            const makeArrow = () => ({ name: "Amit", active: true });
            makeArrow().name.
        """.trimIndent()
        assertTrue(labelsFor(arrowCode, "makeArrow().name.").contains("toUpperCase"))
    }

    @Test
    fun objectSpreadAssignAndShorthand_resolveNestedMemberTypes() {
        val spreadCode = """
            const user = { name: "Amit", age: 25 };
            const merged = { ...user, role: "admin" };
            merged.
        """.trimIndent()
        val spreadLabels = labelsFor(spreadCode, "merged.")
        assertTrue("Expected name/age/role, got: $spreadLabels", spreadLabels.containsAll(listOf("name", "age", "role")))

        val spreadPropCode = """
            const user = { name: "Amit", age: 25 };
            const merged = { ...user, role: "admin" };
            merged.name.
        """.trimIndent()
        assertTrue(labelsFor(spreadPropCode, "merged.name.").contains("toUpperCase"))

        val assignCode = """
            const a = { id: 1 };
            const b = { title: "hi" };
            const c = Object.assign({}, a, b);
            c.title.
        """.trimIndent()
        assertTrue(labelsFor(assignCode, "c.title.").contains("toUpperCase"))

        val shorthandCode = """
            const title = "Hello";
            const item = { title };
            item.title.
        """.trimIndent()
        assertTrue(labelsFor(shorthandCode, "item.title.").contains("toUpperCase"))
    }

    @Test
    fun reassignedVariableAndDynamicPropertyAssignment_inferTypes() {
        val reassigned = """
            let msg;
            msg = "hello";
            msg.
        """.trimIndent()
        assertTrue(labelsFor(reassigned, "msg.").contains("toUpperCase"))

        val dynProp = """
            const obj = {};
            obj.title = "hi";
            obj.
        """.trimIndent()
        assertTrue(labelsFor(dynProp, "obj.").contains("title"))

        val dynPropChain = """
            const obj = {};
            obj.title = "hi";
            obj.title.
        """.trimIndent()
        assertTrue(labelsFor(dynPropChain, "obj.title.").contains("toUpperCase"))
    }

    @Test
    fun tsIntersectionsUnionsGenericsAndUtilities_resolveMembers() {
        val intersection = """
            type A = { id: number };
            type B = { name: string };
            type C = A & B;
            const c: C = { id: 1, name: "x" };
            c.
        """.trimIndent()
        assertTrue(labelsFor(intersection, "c.").containsAll(listOf("id", "name")))

        val union = """
            type U = { aVal: string } | { bVal: number };
            const u: U = { aVal: "hi" };
            u.
        """.trimIndent()
        val unionLabels = labelsFor(union, "u.")
        assertTrue("Expected aVal/bVal, got: $unionLabels", unionLabels.containsAll(listOf("aVal", "bVal")))

        val genericClass = """
            interface User { name: string; age: number; }
            class Box<T> { value: T; }
            const b: Box<User> = new Box();
            b.value.
        """.trimIndent()
        assertTrue(labelsFor(genericClass, "b.value.").containsAll(listOf("name", "age")))

        val utilities = """
            interface User { id: number; name: string; age: number; }
            function build(): User { return { id: 1, name: "a", age: 2 }; }
            const p: Partial<User> = {};
            p.
        """.trimIndent()
        assertTrue(labelsFor(utilities, "p.").containsAll(listOf("id", "name", "age")))

        val pickCode = """
            interface User { id: number; name: string; age: number; }
            const picked: Pick<User, "name"> = { name: "a" };
            picked.
        """.trimIndent()
        val pickedLabels = labelsFor(pickCode, "picked.")
        assertTrue(pickedLabels.contains("name"))
        assertFalse(pickedLabels.contains("age"))

        val omitCode = """
            interface User { id: number; name: string; age: number; }
            const omitted: Omit<User, "age"> = { id: 1, name: "a" };
            omitted.
        """.trimIndent()
        val omittedLabels = labelsFor(omitCode, "omitted.")
        assertTrue(omittedLabels.containsAll(listOf("id", "name")))
        assertFalse(omittedLabels.contains("age"))

        val recordCode = """
            interface User { name: string; }
            const rec: Record<string, User> = {};
            rec["k"].
        """.trimIndent()
        assertTrue(labelsFor(recordCode, "rec[\"k\"].").contains("name"))

        val returnTypeAndAwaited = """
            interface User { name: string; }
            function make(): User { return { name: "a" }; }
            const r: ReturnType<typeof make> = make();
            r.
        """.trimIndent()
        assertTrue(labelsFor(returnTypeAndAwaited, "r.").contains("name"))

        val awaitedCode = """
            interface User { name: string; }
            const u: Awaited<Promise<User>> = { name: "a" };
            u.
        """.trimIndent()
        assertTrue(labelsFor(awaitedCode, "u.").contains("name"))
    }

    @Test
    fun satisfiesNonNullJsDocParamAndControlFlowNarrowing_workEndToEnd() {
        val satisfiesAndNonNull = """
            interface Config { port: number; host: string; }
            const cfg = { port: 8080, host: "localhost" } satisfies Config;
            cfg.port.
        """.trimIndent()
        assertTrue(labelsFor(satisfiesAndNonNull, "cfg.port.").contains("toFixed"))

        val nonNullCode = """
            interface User { name: string; }
            const u: User | null = null;
            u!.name.
        """.trimIndent()
        assertTrue(labelsFor(nonNullCode, "u!.name.").contains("toUpperCase"))

        val jsDocParam = """
            interface User { name: string; }
            /**
             * @param {User} u
             */
            function greet(u) {
                u.
            }
        """.trimIndent()
        assertTrue(labelsFor(jsDocParam, "u.").contains("name"))

        val truthyNarrow = """
            const maybeStr: string | null = null;
            if (maybeStr) {
                maybeStr.
            }
        """.trimIndent()
        val truthyLabels = labelsFor(truthyNarrow, "maybeStr.")
        assertTrue("Expected toUpperCase, got: $truthyLabels", truthyLabels.contains("toUpperCase"))

        val inNarrow = """
            interface A { alpha: string; }
            interface B { beta: number; }
            const item: A | B = { alpha: "ok" };
            if ("alpha" in item) {
                item.
            }
        """.trimIndent()
        val narrowedLabels = labelsFor(inNarrow, "item.")
        assertTrue(narrowedLabels.contains("alpha"))
        assertFalse(narrowedLabels.contains("beta"))
    }

    @Test
    fun barrelReExports_resolveAcrossNamedAndStarExports() {
        val dir = Files.createTempDirectory("vcode_barrel_test").toFile()
        try {
            val userFile = File(dir, "user.ts")
            userFile.writeText(
                """
                export interface User {
                    displayName: string;
                }
                export const defaultUser = { displayName: "Amit" };
                """.trimIndent()
            )
            val indexFile = File(dir, "index.ts")
            indexFile.writeText(
                """
                export { User } from "./user";
                export * from "./user";
                """.trimIndent()
            )
            val mainFile = File(dir, "main.ts")
            mainFile.writeText("")

            WorkspaceIndex.getInstance().indexFile(userFile)
            WorkspaceIndex.getInstance().indexFile(indexFile)

            val namedSym = JsChainResolver.resolveImport("@IMPORT:./index:User", mainFile)
            assertNotNull(namedSym)

            val starSym = JsChainResolver.resolveImport("@IMPORT:./index:defaultUser", mainFile)
            assertNotNull(starSym)
        } finally {
            dir.deleteRecursively()
        }
    }
}
