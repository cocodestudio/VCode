package com.cocode.vcode.ide.core.language.html

import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.HtmlWhitespaceSensitivity
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem
import com.cocode.vcode.ide.core.lsp.servers.HtmlLspServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlFormatterEngineTest {

    private val formatter = HtmlFormatter()

    @Test
    fun preservesPreTextareaCodeAndIgnoreVerbatim() {
        val input = """
            <div>
              <pre>  keep   spaces
                and   indent</pre>
              <textarea>  raw   text  </textarea>
              <code>x  <  y</code>
              <!-- formatter-ignore -->
              <div   class="messy"   id='keep' >ignored</div>
            </div>
        """.trimIndent()

        val result = formatter.format(input, FormatterOptions.DEFAULT, 0, null)
        assertTrue(result.formattedText.contains("<pre>  keep   spaces\n    and   indent</pre>"))
        assertTrue(result.formattedText.contains("<textarea>  raw   text  </textarea>"))
        assertTrue(result.formattedText.contains("<code>x  <  y</code>"))
        assertTrue(result.formattedText.contains("<div   class=\"messy\"   id='keep' >ignored</div>"))
    }

    @Test
    fun honorsBracketSameLineSingleAttributePerLineVoidTagAndVueIndent() {
        val input = """
            <div id="app" class="container" data-role="main"><img src="a.png" alt="pic"></div>
            <script>const x = 1;</script>
        """.trimIndent()

        val opts = FormatterOptions(
            printWidth = 40,
            bracketSameLine = true,
            singleAttributePerLine = true,
            vueIndentScriptAndStyle = true
        )
        val out = formatter.format(input, opts, 0, null).formattedText
        assertTrue(out.contains("<div\n  id=\"app\"\n  class=\"container\"\n  data-role=\"main\">"))
        assertTrue(out.contains("  <img\n    src=\"a.png\"\n    alt=\"pic\" />"))
        assertTrue(out.contains("<script>\n  const x = 1;\n</script>"))
    }

    @Test
    fun honorsHtmlWhitespaceSensitivityModes() {
        val input = "<p>Hello<span>world</span>!</p>"
        val cssOut = formatter.format(
            input,
            FormatterOptions(htmlWhitespaceSensitivity = HtmlWhitespaceSensitivity.CSS),
            0,
            null
        ).formattedText
        assertEquals("<p>Hello<span>world</span>!</p>\n", cssOut)

        val ignoreInput = "<div><span>a</span><span>b</span></div>"
        val ignoreOut = formatter.format(
            ignoreInput,
            FormatterOptions(htmlWhitespaceSensitivity = HtmlWhitespaceSensitivity.IGNORE),
            0,
            null
        ).formattedText
        assertEquals("<div>\n  <span>a</span>\n  <span>b</span>\n</div>\n", ignoreOut)
    }

    @Test
    fun formatsEmbeddedScriptAndStyleWithOptionsPropagation() {
        val input = "<html><head><style>body{color:#FFFFFF;}</style></head><body><script>const msg=\"hi\"</script></body></html>"
        val autoOpts = FormatterOptions(
            tabWidth = 2,
            singleQuote = true,
            semi = false,
            embeddedLanguageFormatting = EmbeddedLanguageFormatting.AUTO
        )
        val autoOut = formatter.format(input, autoOpts, 0, null).formattedText
        assertTrue(autoOut.contains("color: #ffffff;"))
        assertTrue(autoOut.contains("const msg = 'hi'"))
        assertFalse(autoOut.contains("const msg = 'hi';"))

        val offOpts = autoOpts.copy(embeddedLanguageFormatting = EmbeddedLanguageFormatting.OFF)
        val offOut = formatter.format(input, offOpts, 0, null).formattedText
        assertTrue(offOut.contains("body{color:#FFFFFF;}"))
        assertTrue(offOut.contains("const msg=\"hi\""))
    }

    @Test
    fun bailsOutOnSyntaxError() {
        val broken = "<div class=\"unclosed"
        val res = formatter.format(broken, FormatterOptions.DEFAULT, 0, null)
        assertEquals(SkipReason.SYNTAX_ERROR, res.skippedReason)
        assertFalse(res.changed)
        assertEquals(broken, res.formattedText)
    }

    @Test
    fun lspServerRangeFormattingAndIdempotency() {
        val server = HtmlLspServer()
        assertTrue(server.capabilities.hasRangeFormatting())

        val uri = "file:///test/index.html"
        val content = "<div  id='a'>hello</div>\n<div   id='b'>world</div>\n"
        server.didOpen(TextDocumentItem(uri, "html", 1, content))

        val edits = server.rangeFormatting(
            DocumentRangeFormattingParams(
                TextDocumentIdentifier(uri),
                LspRange(LspPosition(1, 0), LspPosition(1, 25)),
                FormattingOptions(2, true)
            ),
            CancellationToken()
        )
        assertEquals(1, edits.size)
        assertTrue(edits[0].newText.contains("<div id=\"b\">world</div>"))

        val once = formatter.format(content, FormatterOptions.DEFAULT, 0, null).formattedText
        val twice = formatter.format(once, FormatterOptions.DEFAULT, 0, null).formattedText
        assertEquals(once, twice)
    }
}
