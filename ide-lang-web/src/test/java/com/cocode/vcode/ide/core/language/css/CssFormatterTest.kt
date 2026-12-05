package com.cocode.vcode.ide.core.language.css

import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem
import com.cocode.vcode.ide.core.lsp.servers.CssLspServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CssFormatterTest {

    private val formatter = CssFormatter()

    @Test
    fun formatsOneSelectorPerLineAndPreservesAttributeAndFunctionalCommas() {
        val css = """
            [data-x="a,b"], .btn:hover, :is(.a, .b) {
              COLOR: #AABBCC;
              background: rgb(0,0,0);
              width: calc(100%-20px);
              --Main-Color: #FFFFFF;
              border-color: var(--Main-Color);
            }
        """.trimIndent()

        val res = formatter.format(css, FormatterOptions(printWidth = 80, tabWidth = 2))
        val expected = """
            [data-x="a,b"],
            .btn:hover,
            :is(.a, .b) {
              color: #aabbcc;
              background: rgb(0, 0, 0);
              width: calc(100% - 20px);
              --Main-Color: #ffffff;
              border-color: var(--Main-Color);
            }
        """.trimIndent() + "\n"
        assertEquals(expected, res.formattedText)
        assertEquals(expected, formatter.format(res.formattedText, FormatterOptions(printWidth = 80, tabWidth = 2)).formattedText)
    }

    @Test
    fun wrapsMediaQueriesAtPrintWidthAndForcesOneSelectorPerLineInsideNestedBlocks() {
        val css = """
            @media (min-width:768px), (orientation:landscape) {
              .first, .second {
                display: flex;
              }
            }
        """.trimIndent()

        val res = formatter.format(css, FormatterOptions(printWidth = 45, tabWidth = 2))
        assertTrue(res.formattedText.contains("@media (min-width: 768px),\n(orientation: landscape) {"))
        assertTrue(res.formattedText.contains("  .first,\n  .second {\n    display: flex;\n  }"))
        assertEquals(res.formattedText, formatter.format(res.formattedText, FormatterOptions(printWidth = 45, tabWidth = 2)).formattedText)

        // Single-condition @media stays on one line
        val singleMedia = "@media (min-width:768px) { .a { color: red; } }"
        val singleRes = formatter.format(singleMedia, FormatterOptions(printWidth = 80, tabWidth = 2))
        assertTrue(singleRes.formattedText.startsWith("@media (min-width: 768px) {"))
        assertEquals(singleRes.formattedText, formatter.format(singleRes.formattedText, FormatterOptions(printWidth = 80, tabWidth = 2)).formattedText)
    }

    @Test
    fun supportsScssNestingLineCommentsAndIgnoreDirectives() {
        val scss = """
            // Component styles
            .card {
              padding: 8px; // inline note
              &:hover, &:focus {
                color: #FFF;
              }
              /* formatter-ignore */
              .raw {   margin:0;   padding:0; }
            }
        """.trimIndent()

        val res = formatter.format(scss, FormatterOptions(tabWidth = 2))
        assertTrue(res.formattedText.contains("// Component styles"))
        assertTrue(res.formattedText.contains("  padding: 8px; // inline note"))
        assertTrue(res.formattedText.contains("  &:hover,\n  &:focus {\n    color: #fff;\n  }"))
        assertTrue(res.formattedText.contains("  /* formatter-ignore */\n  .raw {   margin:0;   padding:0; }"))
        assertEquals(res.formattedText, formatter.format(res.formattedText, FormatterOptions(tabWidth = 2)).formattedText)
    }

    @Test
    fun bailsOutOnSyntaxErrors() {
        val broken = ".card { color: red;"
        val res = formatter.format(broken, FormatterOptions.DEFAULT)
        assertEquals(SkipReason.SYNTAX_ERROR, res.skippedReason)
        assertFalse(res.changed)
        assertEquals(broken, res.formattedText)
    }

    @Test
    fun lspServerSupportsRangeFormattingAndCancellation() {
        val server = CssLspServer()
        assertTrue(server.capabilities.hasFormatting())
        assertTrue(server.capabilities.hasRangeFormatting())

        val uri = "file:///workspace/app.css"
        val css = ".a{color:red;}\n.b{color:#FFF;}\n"
        server.didOpen(TextDocumentItem(uri, "css", 1, css))

        val rangeEdits = server.rangeFormatting(
            DocumentRangeFormattingParams(
                uri,
                LspRange(LspPosition(1, 0), LspPosition(1, 15)),
                FormattingOptions(2, true)
            ),
            CancellationToken()
        )
        assertEquals(1, rangeEdits.size)
        assertTrue(rangeEdits[0].newText.startsWith(".a{color:red;}"))
        assertTrue(rangeEdits[0].newText.contains(".b {\n  color: #fff;\n}"))
    }
}
