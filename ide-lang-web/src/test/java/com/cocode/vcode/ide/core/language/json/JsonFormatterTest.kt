package com.cocode.vcode.ide.core.language.json

import com.cocode.vcode.ide.core.formatting.EndOfLine
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem
import com.cocode.vcode.ide.core.lsp.servers.JsonLspServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonFormatterTest {

    private val formatter = JsonFormatter()

    @Test
    fun expandsNonEmptyObjectsAndKeepsShortArraysInline() {
        val shortObj = """{"a":1,"b":2}"""
        val objRes = formatter.format(shortObj, FormatterOptions(printWidth = 80, tabWidth = 2))
        assertEquals("{\n  \"a\": 1,\n  \"b\": 2\n}\n", objRes.formattedText)
        assertEquals(objRes.formattedText, formatter.format(objRes.formattedText, FormatterOptions(printWidth = 80, tabWidth = 2)).formattedText)

        val emptyObj = formatter.format("{}", FormatterOptions.DEFAULT)
        assertEquals("{}\n", emptyObj.formattedText)

        val shortArr = """[1, 2, 3]"""
        val arrRes = formatter.format(shortArr, FormatterOptions(printWidth = 80))
        assertEquals("[1, 2, 3]\n", arrRes.formattedText)
        assertEquals(arrRes.formattedText, formatter.format(arrRes.formattedText, FormatterOptions(printWidth = 80)).formattedText)

        val arrWithObj = """[{"a":1},{"b":2}]"""
        val arrObjRes = formatter.format(arrWithObj, FormatterOptions(printWidth = 80, tabWidth = 2))
        assertEquals("[\n  {\n    \"a\": 1\n  },\n  {\n    \"b\": 2\n  }\n]\n", arrObjRes.formattedText)
        assertEquals(arrObjRes.formattedText, formatter.format(arrObjRes.formattedText, FormatterOptions(printWidth = 80, tabWidth = 2)).formattedText)
    }

    @Test
    fun normalizesSingleQuotesEscapesNumbersAndTrailingCommas() {
        val guideInput = "{\n  'title': 'Config File',\n  \"version\": 2.0,\n  \"debug\": true,\n}"
        val guideExpected = "{\n  \"title\": \"Config File\",\n  \"version\": 2,\n  \"debug\": true\n}\n"
        val guideRes = formatter.format(guideInput, FormatterOptions(printWidth = 80, tabWidth = 2))
        assertEquals(guideExpected, guideRes.formattedText)
        assertEquals(guideExpected, formatter.format(guideRes.formattedText, FormatterOptions(printWidth = 80, tabWidth = 2)).formattedText)

        val escapedInput = """{'msg': 'it\'s "ok"', "exp": 1.0E+03, "arr": [1, 2, ]}"""
        val escapedExpected = "{\n  \"msg\": \"it's \\\"ok\\\"\",\n  \"exp\": 1e3,\n  \"arr\": [1, 2]\n}\n"
        val escapedRes = formatter.format(escapedInput, FormatterOptions(printWidth = 80, tabWidth = 2))
        assertEquals(escapedExpected, escapedRes.formattedText)
        assertEquals(escapedExpected, formatter.format(escapedRes.formattedText, FormatterOptions(printWidth = 80, tabWidth = 2)).formattedText)
    }

    @Test
    fun preservesJsoncCommentsAndIgnoreDirectiveLosslessly() {
        val jsonc = """
            // Top comment
            {
              /* leading */
              "compilerOptions": {
                "target": "ES2022" // trailing
              },
              // formatter-ignore
              "ugly":   {  "a":1,   "b":2  }
            }
        """.trimIndent()

        val opts = FormatterOptions(parser = "jsonc", filepath = "/workspace/tsconfig.json")
        val res = formatter.format(jsonc, opts)
        assertTrue(res.formattedText.contains("// Top comment"))
        assertTrue(res.formattedText.contains("/* leading */"))
        assertTrue(res.formattedText.contains("\"target\": \"ES2022\" // trailing"))
        assertTrue(res.formattedText.contains("\"ugly\":   {  \"a\":1,   \"b\":2  }"))
        assertEquals(res.formattedText, formatter.format(res.formattedText, opts).formattedText)
    }

    @Test
    fun bailsOutOnGenuineSyntaxErrorsWithoutCorruptingInput() {
        val malformed = """{"a": 1, "b": [2, 3"""
        val res = formatter.format(malformed, FormatterOptions.DEFAULT)
        assertEquals(SkipReason.SYNTAX_ERROR, res.skippedReason)
        assertFalse(res.changed)
        assertEquals(malformed, res.formattedText)

        val unterminatedSingle = "{'a': 'unterminated}"
        val sqRes = formatter.format(unterminatedSingle, FormatterOptions.DEFAULT)
        assertEquals(SkipReason.SYNTAX_ERROR, sqRes.skippedReason)
        assertFalse(sqRes.changed)
        assertEquals(unterminatedSingle, sqRes.formattedText)
    }

    @Test
    fun respectsUseTabsEndOfLineAndCancellation() {
        val input = "{\n\"a\": 1,\n\"b\": 2\n}\n"
        val res = formatter.format(input, FormatterOptions(printWidth = 80, useTabs = true, endOfLine = EndOfLine.CRLF))
        assertEquals("{\r\n\t\"a\": 1,\r\n\t\"b\": 2\r\n}\r\n", res.formattedText)

        val token = CancellationToken().apply { cancel() }
        val cancelled = formatter.format(input, FormatterOptions.DEFAULT, 0, token)
        assertEquals(SkipReason.CANCELLED, cancelled.skippedReason)
    }

    @Test
    fun lspServerSupportsFormattingOptionsAndRangeFormatting() {
        val server = JsonLspServer()
        assertTrue(server.capabilities.hasFormatting())
        assertTrue(server.capabilities.hasRangeFormatting())

        val uri = "file:///workspace/data.json"
        val text = "{\n  \"a\":1,\n  \"b\":2\n}\n"
        server.didOpen(TextDocumentItem(uri, "json", 1, text))

        val edits = server.formatting(
            DocumentFormattingParams(uri, FormattingOptions(4, true)),
            CancellationToken()
        )
        assertEquals(1, edits.size)
        assertTrue(edits[0].newText.contains("    \"a\": 1"))

        val rangeEdits = server.rangeFormatting(
            DocumentRangeFormattingParams(
                uri,
                LspRange(LspPosition(1, 0), LspPosition(1, 8)),
                FormattingOptions(2, true)
            ),
            CancellationToken()
        )
        assertEquals(1, rangeEdits.size)
        assertTrue(rangeEdits[0].newText.contains("  \"a\": 1,"))
    }
}
