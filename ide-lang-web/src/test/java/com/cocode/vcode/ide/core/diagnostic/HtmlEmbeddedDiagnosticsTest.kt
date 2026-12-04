package com.cocode.vcode.ide.core.diagnostic

import com.cocode.vcode.ide.core.diagnostic.analyzers.HtmlDiagnosticAnalyzer
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector
import com.cocode.vcode.ide.core.service.TextSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HtmlEmbeddedDiagnosticsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val analyzer = HtmlDiagnosticAnalyzer()

    @Test
    fun embeddedVirtualSnapshotsUseDistinctUrisAndPreserveHostUri() {
        val html = "<html><head><style>.a { colr: red; }</style></head>" +
            "<body><script>const x = 1;</script>" +
            "<script type=\"application/json\">{\"a\": 1}</script></body></html>"
        val hostUri = "file:///workspace/index.html"
        val doc = TextSnapshot(hostUri, 1, "html", html)
        val regions = HtmlEmbeddedProjector.findEmbeddedRegions(html)

        val vCss = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions)
        val vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions)
        val jsonRegion = regions.firstOrNull { it.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JSON }
        val vJson = HtmlEmbeddedProjector.createVirtualJsonSnapshot(doc, jsonRegion)

        assertNotNull(vCss)
        assertNotNull(vJs)
        assertNotNull(vJson)
        assertNotEquals(hostUri, vCss!!.uri)
        assertNotEquals(hostUri, vJs!!.uri)
        assertNotEquals(hostUri, vJson!!.uri)
        assertEquals(hostUri, vCss.hostUri)
        assertEquals(hostUri, vJs.hostUri)
        assertEquals(hostUri, vJson.hostUri)
        assertTrue(vCss.isEmbeddedVirtual)
        assertTrue(vJs.isEmbeddedVirtual)
        assertTrue(vJson.isEmbeddedVirtual)
    }

    @Test
    fun detectsEmbeddedCssJsJsonInlineStyleAndMissingExternalScript() {
        val dir = tempFolder.newFolder("html-emb")
        val htmlFile = File(dir, "index.html")
        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8">
              <title>Test</title>
              <style>
                .box { colr: red; }
              </style>
              <script src="./missing.js"></script>
            </head>
            <body>
              <div style="colr: blue;"></div>
              <script>
                const sharedVal = 10;
              </script>
              <script>
                console.log(sharedVal);
              </script>
              <script type="module">
                const modOnly = 1;
              </script>
              <script type="application/json">
                { "a": 1, "a": 2 }
              </script>
            </body>
            </html>
        """.trimIndent()
        htmlFile.writeText(html)

        val snap = TextSnapshot(htmlFile.absolutePath, 1, "html", html)
        val diags = analyzer.analyzeSlow(snap, null)

        assertTrue("Expected CSS_UNKNOWN_PROPERTY from <style> or inline style",
            diags.any { it.code == "CSS_UNKNOWN_PROPERTY" })
        assertTrue("Expected HTML_MISSING_LINKED_FILE for ./missing.js",
            diags.any { it.code == "HTML_MISSING_LINKED_FILE" && it.message.contains("missing.js") })
        assertTrue("Expected JSON_DUPLICATE_KEY from <script type=\"application/json\">",
            diags.any { it.code == "JSON_DUPLICATE_KEY" })
        assertTrue("Expected JS_UNUSED_VARIABLE for isolated module script binding",
            diags.any { it.code == "JS_UNUSED_VARIABLE" && it.message.contains("modOnly") })
    }
}
