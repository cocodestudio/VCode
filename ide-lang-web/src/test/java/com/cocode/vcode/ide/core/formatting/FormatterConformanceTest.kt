package com.cocode.vcode.ide.core.formatting

import com.cocode.vcode.ide.core.language.base.BaseFormatter
import com.cocode.vcode.ide.core.language.css.CssFormatter
import com.cocode.vcode.ide.core.language.html.HtmlFormatter
import com.cocode.vcode.ide.core.language.js.JsFormatter
import com.cocode.vcode.ide.core.language.json.JsonFormatter
import com.cocode.vcode.ide.core.language.md.MarkdownFormatter
import com.cocode.vcode.ide.core.language.ts.TsFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Cross-language conformance, idempotency, syntax-error bailout, size-guard,
 * and pragma verification suite across all 6 Doc-IR formatters.
 */
class FormatterConformanceTest {

    private fun assertIdempotent(formatter: BaseFormatter, input: String, options: FormatterOptions = FormatterOptions.DEFAULT): String {
        val first = formatter.format(input, options, 0, null)
        assertNull("Expected no skip reason, got ${first.skippedReason}", first.skippedReason)
        val second = formatter.format(first.formattedText, options, 0, null)
        assertEquals("Formatter must be strictly idempotent", first.formattedText, second.formattedText)
        assertFalse("Second pass must report changed == false", second.changed)
        return first.formattedText
    }

    @Test
    fun jsDefaultAndCustomOptionsConformanceAndIdempotency() {
        val js = JsFormatter()
        val input = "const greet = (name) => { return { msg: \"hi \" + name, list: [1, 2], }; };"

        val defaultOut = assertIdempotent(js, input, FormatterOptions.DEFAULT)
        assertTrue(defaultOut.contains("const greet = (name) => {"))
        assertTrue(defaultOut.contains("msg: \"hi \" + name"))

        val customOpts = FormatterOptions(
            singleQuote = true,
            semi = false,
            trailingComma = TrailingComma.NONE,
            arrowParens = ArrowParens.AVOID,
            bracketSpacing = false
        )
        val customOut = assertIdempotent(js, input, customOpts)
        assertTrue(customOut.contains("name => {"))
        assertTrue(customOut.contains("'hi ' + name"))
        assertFalse(customOut.contains(";"))
    }

    @Test
    fun tsAndJsxConformanceAndIdempotency() {
        val ts = TsFormatter()
        val tsInput = """
            interface User{id:number;name:string}
            enum Role{Admin="ADMIN",Guest="GUEST"}
            function wrap<T>(v:T):Array<T>{return[v];}
        """.trimIndent()
        val tsOut = assertIdempotent(ts, tsInput, FormatterOptions.DEFAULT)
        assertTrue(tsOut.contains("interface User {"))
        assertTrue(tsOut.contains("enum Role {"))
        assertTrue(tsOut.contains("function wrap<T>(v: T): Array<T>"))

        val js = JsFormatter()
        val jsxInput = "const el = <Button label=\"Save\" disabled={false} />;"
        val jsxOpts = FormatterOptions(
            jsxSingleQuote = true,
            bracketSameLine = true,
            singleAttributePerLine = true,
            printWidth = 40
        )
        val jsxOut = assertIdempotent(js, jsxInput, jsxOpts)
        assertTrue(jsxOut.contains("label='Save'"))
        assertTrue(jsxOut.contains("disabled={false} />"))
    }

    @Test
    fun cssAndScssConformanceAndIdempotency() {
        val css = CssFormatter()
        val input = """
            .btn, .link {
              --accent: #FF00AA;
              color: #FFFFFF;
              padding: calc(4px + 8px);
              background: rgb(10, 20, 30);
              &:hover { color: #000000; }
            }
            @media (min-width: 768px), (orientation: landscape) { .btn { display: flex; } }
        """.trimIndent()
        val out = assertIdempotent(css, input, FormatterOptions.DEFAULT)
        assertTrue(out.contains("--accent: #ff00aa;"))
        assertTrue(out.contains("color: #ffffff;"))
        assertTrue(out.contains("padding: calc(4px + 8px);"))
        assertTrue(out.contains("background: rgb(10, 20, 30);"))
        assertTrue(out.contains("&:hover {"))
    }

    @Test
    fun htmlWithEmbeddedScriptStyleAndVerbatimTagsConformance() {
        val html = HtmlFormatter()
        val input = """
            <!DOCTYPE html>
            <html>
            <head><style>body{color:#FFFFFF;}</style></head>
            <body>
            <pre>  keep   me  </pre>
            <code>a  <  b</code>
            <img src="a.png" alt="pic">
            <script>const x="ok";</script>
            </body>
            </html>
        """.trimIndent()

        val autoOut = assertIdempotent(
            html,
            input,
            FormatterOptions(singleQuote = true, semi = false, embeddedLanguageFormatting = EmbeddedLanguageFormatting.AUTO)
        )
        assertTrue(autoOut.contains("<pre>  keep   me  </pre>"))
        assertTrue(autoOut.contains("<code>a  <  b</code>"))
        assertTrue(autoOut.contains("<img src=\"a.png\" alt=\"pic\" />"))
        assertTrue(autoOut.contains("color: #ffffff;"))
        assertTrue(autoOut.contains("const x = 'ok'"))

        val offOut = assertIdempotent(
            html,
            input,
            FormatterOptions(embeddedLanguageFormatting = EmbeddedLanguageFormatting.OFF)
        )
        assertTrue(offOut.contains("body{color:#FFFFFF;}"))
        assertTrue(offOut.contains("const x=\"ok\";"))
    }

    @Test
    fun jsonAndJsoncConformanceAndIdempotency() {
        val json = JsonFormatter()
        val strictInput = "{'name': 'vcode', \"version\": 2.0, \"tags\": [\"a\", \"b\",],}"
        val strictOut = assertIdempotent(json, strictInput, FormatterOptions(filepath = "package.json"))
        assertTrue(strictOut.contains("\"name\": \"vcode\""))
        assertTrue(strictOut.contains("\"version\": 2"))

        val jsoncInput = "// header\n{ \"a\": 1, /* inline */ \"b\": 2 }\n"
        val jsoncOut = assertIdempotent(json, jsoncInput, FormatterOptions(filepath = "tsconfig.json"))
        assertTrue(jsoncOut.contains("// header"))
        assertTrue(jsoncOut.contains("/* inline */"))
    }

    @Test
    fun markdownWithEmbeddedFencesConformanceAndIdempotency() {
        val md = MarkdownFormatter()
        val input = """
            # C#
            * * *
            * one
            + two

            | Key | Value |
            | :--- | ---: |
            | Esc \| pipe | `x | y` |

            ````markdown
            ```js
            const raw=1
            ```
            ````

            ```js
            const msg="hi";
            ```
        """.trimIndent()

        val out = assertIdempotent(
            md,
            input,
            FormatterOptions(singleQuote = true, semi = false, embeddedLanguageFormatting = EmbeddedLanguageFormatting.AUTO)
        )
        assertTrue(out.contains("# C#"))
        assertTrue(out.contains("* * *"))
        assertTrue(out.contains("- one"))
        assertTrue(out.contains("- two"))
        assertTrue(out.contains("Esc \\| pipe"))
        assertTrue(out.contains("`x | y`"))
        assertTrue(out.contains("````markdown\n```js\nconst raw=1\n```\n````"))
        assertTrue(out.contains("```js\nconst msg = 'hi'\n```"))
    }

    @Test
    fun syntaxErrorBailoutReturnsUnchangedText() {
        val cases = listOf(
            JsFormatter() to "function broken( { return 1;",
            TsFormatter() to "interface Broken { a: ;;;",
            CssFormatter() to ".broken { color: red",
            HtmlFormatter() to "<div class=\"unclosed",
            JsonFormatter() to "{ \"a\": }"
        )
        for ((formatter, broken) in cases) {
            val res = formatter.format(broken, FormatterOptions.DEFAULT, 0, null)
            assertEquals(SkipReason.SYNTAX_ERROR, res.skippedReason)
            assertFalse(res.changed)
            assertEquals(broken, res.formattedText)
        }
    }

    @Test
    fun sizeGuardAndPragmaEnforcementWorkAcrossFormatters() {
        val large = "const x = 1;\n".repeat(90_000) // > 1 MB
        val js = JsFormatter()
        val largeRes = js.format(large, FormatterOptions.DEFAULT, 0, null)
        assertEquals(SkipReason.TOO_LARGE, largeRes.skippedReason)
        assertFalse(largeRes.changed)

        val noPragma = "const x=1;"
        val requireRes = js.format(noPragma, FormatterOptions(requirePragma = true), 0, null)
        assertEquals(SkipReason.NO_PRAGMA, requireRes.skippedReason)
        assertFalse(requireRes.changed)

        val withPragma = "/** @format */\nconst x=1;"
        val formattedWithPragma = js.format(withPragma, FormatterOptions(requirePragma = true), 0, null)
        assertNull(formattedWithPragma.skippedReason)
        assertTrue(formattedWithPragma.formattedText.contains("const x = 1;"))

        val inserted = js.format(noPragma, FormatterOptions(insertPragma = true, parser = "javascript"), 0, null)
        assertTrue(inserted.formattedText.contains("@format"))
        assertTrue(inserted.formattedText.contains("const x = 1;"))
    }
}
