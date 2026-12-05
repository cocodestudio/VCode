package com.cocode.vcode.ide.core.language.md

import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.ProseWrap
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem
import com.cocode.vcode.ide.core.lsp.servers.MarkdownLspServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownFormatterEngineTest {

    private val formatter = MarkdownFormatter()

    @Test
    fun preservesCSharpHeadingThematicBreakAndNormalizesLists() {
        val input = """
            # C#
            * * *
            * first item
            + second item
        """.trimIndent()

        val out = formatter.format(input, FormatterOptions.DEFAULT, 0, null).formattedText
        assertTrue(out.contains("# C#\n"))
        assertTrue(out.contains("* * *\n"))
        assertTrue(out.contains("- first item\n"))
        assertTrue(out.contains("- second item\n"))
    }

    @Test
    fun handlesEscapedPipesAndInlineCodeInGfmTables() {
        val input = """
            | Syntax | Example |
            | :--- | ---: |
            | Escaped \| pipe | `a | b` |
        """.trimIndent()

        val out = formatter.format(input, FormatterOptions.DEFAULT, 0, null).formattedText
        assertTrue(out.contains("Escaped \\| pipe"))
        assertTrue(out.contains("`a | b`"))
        assertTrue(out.contains(":---"))
        assertTrue(out.contains("---:"))
    }

    @Test
    fun respectsFourBacktickFencesAndEmbeddedFormatting() {
        val input = """
            ````markdown
            ```js
            const a=1
            ```
            ````

            ```js
            const x="hello";
            ```

            ```json
            {"a":1,"b":2.0,}
            ```
        """.trimIndent()

        val autoOpts = FormatterOptions(
            singleQuote = true,
            semi = false,
            embeddedLanguageFormatting = EmbeddedLanguageFormatting.AUTO
        )
        val out = formatter.format(input, autoOpts, 0, null).formattedText
        assertTrue(out.contains("````markdown\n```js\nconst a=1\n```\n````"))
        assertTrue(out.contains("```js\nconst x = 'hello'\n```"))
        assertFalse(out.contains("const x = 'hello';"))
        assertTrue(out.contains("```json\n{\n  \"a\": 1,\n  \"b\": 2\n}\n```"))

        val offOut = formatter.format(
            input,
            autoOpts.copy(embeddedLanguageFormatting = EmbeddedLanguageFormatting.OFF),
            0,
            null
        ).formattedText
        assertTrue(offOut.contains("const x=\"hello\";"))
    }

    @Test
    fun honorsProseWrapModes() {
        val input = "This is a long paragraph that should wrap cleanly when proseWrap is always enabled and unwrap when never is set.\n"

        val alwaysOut = formatter.format(
            input,
            FormatterOptions(printWidth = 40, proseWrap = ProseWrap.ALWAYS),
            0,
            null
        ).formattedText
        assertTrue(alwaysOut.trimEnd().lines().size >= 3)
        assertTrue(alwaysOut.trimEnd().lines().all { it.length <= 40 })

        val wrappedInput = "First line\nsecond line\nthird line.\n"
        val neverOut = formatter.format(
            wrappedInput,
            FormatterOptions(proseWrap = ProseWrap.NEVER),
            0,
            null
        ).formattedText
        assertEquals("First line second line third line.\n", neverOut)

        val preserveOut = formatter.format(
            wrappedInput,
            FormatterOptions(proseWrap = ProseWrap.PRESERVE),
            0,
            null
        ).formattedText
        assertEquals(wrappedInput, preserveOut)
    }

    @Test
    fun lspServerRangeFormattingIgnoreAndIdempotency() {
        val server = MarkdownLspServer()
        assertTrue(server.capabilities.hasRangeFormatting())

        val uri = "file:///test/README.md"
        val content = "<!-- formatter-ignore -->\n*   keep this\n\n* normalize this\n"
        server.didOpen(TextDocumentItem(uri, "markdown", 1, content))

        val edits = server.rangeFormatting(
            DocumentRangeFormattingParams(
                TextDocumentIdentifier(uri),
                LspRange(LspPosition(3, 0), LspPosition(3, 16)),
                FormattingOptions(2, true)
            ),
            CancellationToken()
        )
        assertEquals(1, edits.size)
        assertTrue(edits[0].newText.contains("- normalize this"))
        assertTrue(edits[0].newText.contains("*   keep this"))

        val once = formatter.format(content, FormatterOptions.DEFAULT, 0, null).formattedText
        val twice = formatter.format(once, FormatterOptions.DEFAULT, 0, null).formattedText
        assertEquals(once, twice)
    }
}
