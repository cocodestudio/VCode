package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.formatting.ArrowParens
import com.cocode.vcode.ide.core.formatting.FormatterOptions
import com.cocode.vcode.ide.core.formatting.SkipReason
import com.cocode.vcode.ide.core.formatting.TrailingComma
import com.cocode.vcode.ide.core.language.ts.TsFormatter
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions
import com.cocode.vcode.ide.core.lsp.model.LspPosition
import com.cocode.vcode.ide.core.lsp.model.LspRange
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer
import com.cocode.vcode.ide.core.lsp.servers.TsLspServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsTsFormatterTest {

    private val jsFormatter = JsFormatter()
    private val tsFormatter = TsFormatter()

    @Test
    fun distinguishesRegexLiteralsFromDivisionAndFormatsOperators() {
        val code = """
            const re=/[a-z/]+/gi;
            const d=a/b;
            const flag=!ready;
            const neg=-42;
            const shift=x>>>2;
            const pow=2**8;
            let opt; opt??=1; opt|=2;
        """.trimIndent()

        val res = jsFormatter.format(code, FormatterOptions.DEFAULT)
        assertTrue(res.formattedText.contains("const re = /[a-z/]+/gi;"))
        assertTrue(res.formattedText.contains("const d = a / b;"))
        assertTrue(res.formattedText.contains("const flag = !ready;"))
        assertTrue(res.formattedText.contains("const neg = -42;"))
        assertTrue(res.formattedText.contains("const shift = x >>> 2;"))
        assertTrue(res.formattedText.contains("const pow = 2 ** 8;"))
        assertTrue(res.formattedText.contains("opt ??= 1;"))
        assertTrue(res.formattedText.contains("opt |= 2;"))
        assertEquals(res.formattedText, jsFormatter.format(res.formattedText, FormatterOptions.DEFAULT).formattedText)
    }

    @Test
    fun formatsTemplateLiteralsWithNestedExpressionsAndBackticks() {
        val code = "const msg = `hello \${user.name.toUpperCase()} and \${`nested \${1+2}`}`;"
        val res = jsFormatter.format(code, FormatterOptions.DEFAULT)
        assertEquals("const msg = `hello \${user.name.toUpperCase()} and \${`nested \${1 + 2}`}`;\n", res.formattedText)
        assertEquals(res.formattedText, jsFormatter.format(res.formattedText, FormatterOptions.DEFAULT).formattedText)
    }

    @Test
    fun formatsTypeScriptGenericsInterfacesTypesEnumsAndDecorators() {
        val ts = """
            interface User<T extends object>{id:number;name:string;}
            type Pair<A,B>=[A,B];
            enum Role{Admin=1,User=2}
            @Injectable()
            class Service<T>{
              private items:Array<T>=[];
              getFirst():T|undefined{return this.items[0];}
            }
        """.trimIndent()

        val res = tsFormatter.format(ts, FormatterOptions(tabWidth = 2, trailingComma = TrailingComma.ALL))
        assertTrue(res.formattedText.contains("interface User<T extends object> {"))
        assertTrue(res.formattedText.contains("type Pair<A, B> = [A, B];"))
        assertTrue(res.formattedText.contains("enum Role {"))
        assertTrue(res.formattedText.contains("@Injectable()\nclass Service<T> {"))
        assertTrue(res.formattedText.contains("private items: Array<T> = [];"))
        assertTrue(res.formattedText.contains("getFirst(): T | undefined {"))
        assertEquals(res.formattedText, tsFormatter.format(res.formattedText, FormatterOptions(tabWidth = 2, trailingComma = TrailingComma.ALL)).formattedText)
    }

    @Test
    fun formatsJsxAndTsxRespectingJsxSingleQuoteAndBracketOptions() {
        val jsx = """
            const view = <Button disabled label="Click me" onClick={()=>{save();}} />;
        """.trimIndent()

        val res = jsFormatter.format(jsx, FormatterOptions(jsxSingleQuote = true, bracketSameLine = true))
        assertTrue(res.formattedText.contains("label='Click me'"))
        assertTrue(res.formattedText.contains("/>;"))
        assertEquals(res.formattedText, jsFormatter.format(res.formattedText, FormatterOptions(jsxSingleQuote = true, bracketSameLine = true)).formattedText)

        val multiAttr = """
            const el = <Input name="email" type="text" placeholder="Enter" />;
        """.trimIndent()
        val perLine = jsFormatter.format(multiAttr, FormatterOptions(singleAttributePerLine = true, bracketSameLine = false))
        assertTrue(perLine.formattedText.contains("\n  name=\"email\"\n  type=\"text\"\n  placeholder=\"Enter\"\n/>"))
    }

    @Test
    fun preservesTrailingLineCommentsAndIgnoreDirectives() {
        val code = """
            const a = 1; // keep on same line
            // formatter-ignore
            const ugly   =   {   x:1,   y:2  };
            const b = 2;
        """.trimIndent()

        val res = jsFormatter.format(code, FormatterOptions.DEFAULT)
        assertTrue(res.formattedText.contains("const a = 1; // keep on same line"))
        assertTrue(res.formattedText.contains("// formatter-ignore\nconst ugly   =   {   x:1,   y:2  };"))
        assertTrue(res.formattedText.contains("const b = 2;"))
        assertEquals(res.formattedText, jsFormatter.format(res.formattedText, FormatterOptions.DEFAULT).formattedText)
    }

    @Test
    fun bailsOutOnSyntaxErrors() {
        val broken = "function broken( { return 1;"
        val res = jsFormatter.format(broken, FormatterOptions.DEFAULT)
        assertEquals(SkipReason.SYNTAX_ERROR, res.skippedReason)
        assertFalse(res.changed)
        assertEquals(broken, res.formattedText)
    }

    @Test
    fun lspServersSupportOptionsCancellationAndRangeFormatting() {
        val jsServer = JsLspServer()
        val tsServer = TsLspServer()
        assertTrue(jsServer.capabilities.hasRangeFormatting())
        assertTrue(tsServer.capabilities.hasRangeFormatting())

        val uri = "file:///workspace/index.ts"
        val code = "const a=1;\nfunction f(){return 2;}\n"
        tsServer.didOpen(TextDocumentItem(uri, "typescript", 1, code))

        val fullEdits = tsServer.formatting(DocumentFormattingParams(uri, FormattingOptions(4, true)), CancellationToken())
        assertEquals(1, fullEdits.size)
        assertTrue(fullEdits[0].newText.contains("    return 2;"))

        val rangeEdits = tsServer.rangeFormatting(
            DocumentRangeFormattingParams(uri, LspRange(LspPosition(1, 0), LspPosition(1, 23)), FormattingOptions(2, true)),
            CancellationToken()
        )
        assertEquals(1, rangeEdits.size)
        assertTrue(rangeEdits[0].newText.startsWith("const a=1;\n"))
        assertTrue(rangeEdits[0].newText.contains("  return 2;"))
    }
}
