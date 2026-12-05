package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.language.html.HtmlAutoCompleteEngine
import com.cocode.vcode.ide.core.language.js.completion.JsMemberChainResolver
import com.cocode.vcode.ide.core.lsp.model.CompletionItem
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WebApiAndEmbeddedCompletionTest : BaseJsAstTest() {

    private fun labelsFor(code: String, marker: String): Set<String> {
        val pos = code.indexOf(marker) + marker.length
        val items: List<CompletionItem> = getCompletions(code, pos)
        return items.mapNotNull { it.label }.toSet()
    }

    @Test
    fun webApiInstances_resolvePrototypeMembers() {
        val usp = """
            const q = new URLSearchParams();
            q.
        """.trimIndent()
        assertTrue(labelsFor(usp, "q.").containsAll(listOf("get", "getAll", "append", "has", "set", "sort")))

        val hdr = """
            const h = new Headers();
            h.
        """.trimIndent()
        assertTrue(labelsFor(hdr, "h.").containsAll(listOf("get", "append", "has", "set", "getSetCookie")))

        val req = """
            const r = new Request("/api");
            r.
        """.trimIndent()
        assertTrue(labelsFor(req, "r.").containsAll(listOf("url", "method", "headers", "json", "text", "blob")))

        val blob = """
            const b = new Blob(["hi"]);
            b.
        """.trimIndent()
        assertTrue(labelsFor(blob, "b.").containsAll(listOf("size", "type", "text", "slice")))

        val ac = """
            const c = new AbortController();
            c.
        """.trimIndent()
        assertTrue(labelsFor(ac, "c.").containsAll(listOf("signal", "abort")))

        val ta = """
            const buf = new Uint8Array(8);
            buf.
        """.trimIndent()
        assertTrue(labelsFor(ta, "buf.").containsAll(listOf("subarray", "byteLength", "byteOffset", "BYTES_PER_ELEMENT", "set")))
    }

    @Test
    fun primitiveInternalTags_bigIntSymbolFunction_resolveMembers() {
        val tree = JsSyntaxTree(4)
        val biLabels = JsMemberChainResolver.getTypeMembers(tree, "@BIGINT", "").map { it.label }.toSet()
        assertTrue(biLabels.containsAll(listOf("toString", "valueOf", "toLocaleString")))

        val symLabels = JsMemberChainResolver.getTypeMembers(tree, "@SYMBOL", "").map { it.label }.toSet()
        assertTrue(symLabels.containsAll(listOf("description", "toString", "valueOf")))

        val fnLabels = JsMemberChainResolver.getTypeMembers(tree, "@FUNCTION", "").map { it.label }.toSet()
        assertTrue(fnLabels.containsAll(listOf("call", "apply", "bind", "name", "length")))
    }

    @Test
    fun stringSplitIndexing_andArrayAt_resolveElementTypes() {
        val splitCode = """
            const parts = "a,b".split(",");
            parts[0].
        """.trimIndent()
        assertTrue(labelsFor(splitCode, "parts[0].").containsAll(listOf("toUpperCase", "trim")))

        val atCode = """
            const users = [{ name: "Amit", age: 25 }];
            users.at(0).
        """.trimIndent()
        assertTrue(labelsFor(atCode, "users.at(0).").containsAll(listOf("name", "age")))
    }

    @Test
    fun importMeta_resolvesModuleMetadataMembers() {
        val code = """
            import.meta.
        """.trimIndent()
        val labels = labelsFor(code, "import.meta.")
        assertTrue(labels.containsAll(listOf("url", "resolve", "dirname", "filename", "env")))
    }

    @Test
    fun htmlEmbeddedScript_resolvesForEachAndForOfCompletions() {
        val htmlEngine = HtmlAutoCompleteEngine(null)
        htmlEngine.setCurrentFile(File("embedded_test.html"))

        val forEachHtml = """
            <html>
            <body>
            <script>
              const users = [{ name: "Amit", age: 25 }];
              users.forEach(u => {
                u.
              });
            </script>
            </body>
            </html>
        """.trimIndent()
        val fePos = forEachHtml.indexOf("u.") + 2
        val feLabels = htmlEngine.getSuggestions(forEachHtml, fePos).mapNotNull { it.label }.toSet()
        assertTrue("Expected name & age inside <script> forEach: $feLabels", feLabels.containsAll(listOf("name", "age")))

        val forOfHtml = """
            <html>
            <body>
            <script>
              const users = [{ name: "Amit", age: 25 }];
              for (const u of users) {
                u.
              }
            </script>
            </body>
            </html>
        """.trimIndent()
        val foPos = forOfHtml.indexOf("u.") + 2
        val foLabels = htmlEngine.getSuggestions(forOfHtml, foPos).mapNotNull { it.label }.toSet()
        assertTrue("Expected name & age inside <script> for...of: $foLabels", foLabels.containsAll(listOf("name", "age")))
    }
}
