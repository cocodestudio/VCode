package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.formatting.ArrowParens;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.TrailingComma;
import com.cocode.vcode.ide.core.language.ts.TsFormatter;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying default formatting rules (tabWidth = 2, printWidth = 80, trailingComma = ALL)
 * and custom option overrides across JsFormatter and TsFormatter.
 */
public class JsFormatterTest {

    private final JsFormatter formatter = new JsFormatter();
    private final TsFormatter tsFormatter = new TsFormatter();

    @Test
    public void testImportStatementFormatting() {
        String input = "import { getAmm }\nfrom\n'app.js'";
        String expected = "import { getAmm } from \"app.js\";\n";
        assertEquals(expected, formatter.format(input));

        String inputUnspaced = "import {foo,bar} from 'app.js';";
        String expectedUnspaced = "import { foo, bar } from \"app.js\";\n";
        assertEquals(expectedUnspaced, formatter.format(inputUnspaced));
    }

    @Test
    public void testExportStatementFormatting() {
        String input = "export { foo, bar }\nfrom\n'app.js'";
        String expected = "export { foo, bar } from \"app.js\";\n";
        assertEquals(expected, formatter.format(input));

        String inputLocal = "export { foo, bar }";
        String expectedLocal = "export { foo, bar };\n";
        assertEquals(expectedLocal, formatter.format(inputLocal));
    }

    @Test
    public void testMultipleDotChainingWithPrintWidth() {
        String shortChain = "result.toFixed(2).toChar().toUpperCase();";
        assertEquals("result.toFixed(2).toChar().toUpperCase();\n", formatter.format(shortChain));

        String longChain = "veryLongObjectName.firstMethodCall(arg1).secondMethodCall(arg2).thirdMethodCall(arg3).fourthMethodCall(arg4);";
        String wrapped = formatter.format(longChain);
        assertTrue(wrapped.contains("\n  .secondMethodCall(arg2)"));
    }

    @Test
    public void testSingleDotAccessPreserved() {
        String input = "console.log(\"hello world\");";
        assertEquals("console.log(\"hello world\");\n", formatter.format(input));

        String memberAccess = "let len = arr.length;";
        assertEquals("let len = arr.length;\n", formatter.format(memberAccess));
    }

    @Test
    public void testDefaultTwoSpaceIndentInsideFunction() {
        String input = "function calc() {\nlet result = 10;\nreturn result;\n}";
        String expected = "function calc() {\n  let result = 10;\n  return result;\n}\n";
        assertEquals(expected, formatter.format(input));
    }

    @Test
    public void testTypeScriptImportAndChaining() {
        String tsImport = "import type { User }\nfrom\n'./user'";
        String expectedImport = "import type { User } from \"./user\";\n";
        assertEquals(expectedImport, tsFormatter.format(tsImport));

        String tsChain = "result.toFixed(2).toChar().toUpperCase();";
        assertEquals("result.toFixed(2).toChar().toUpperCase();\n", tsFormatter.format(tsChain));
    }

    @Test
    public void testOptionalChainingPreserved() {
        String input = "user?.profile?.address?.zipCode;";
        assertEquals("user?.profile?.address?.zipCode;\n", formatter.format(input));
    }

    @Test
    public void testPreserveVerbatimSpansWithDots() {
        String input = "console.log(\"a.b.c.d\");";
        assertEquals("console.log(\"a.b.c.d\");\n", formatter.format(input));

        String templateInput = "console.log(`value is ${a.b.c}`);";
        assertEquals("console.log(`value is ${a.b.c}`);\n", formatter.format(templateInput));
    }

    @Test
    public void testLongImportStatementBreaksToMultilineAtPrintWidth() {
        String input = "import { alphaSpecifier, betaSpecifier, gammaSpecifier, deltaSpecifier, epsilonSpecifier } from 'app.js'";
        String expected = "import {\n" +
                "  alphaSpecifier,\n" +
                "  betaSpecifier,\n" +
                "  gammaSpecifier,\n" +
                "  deltaSpecifier,\n" +
                "  epsilonSpecifier,\n" +
                "} from \"app.js\";\n";
        assertEquals(expected, formatter.format(input));
    }

    @Test
    public void testLongObjectLiteralBreaksWithTrailingCommaAll() {
        String input = "let obj = {firstName: \"Adeel\", languageName: \"JS\", appName: \"VCode\", versionTag: \"6.0.0\"}";
        String expected = "let obj = {\n" +
                "  firstName: \"Adeel\",\n" +
                "  languageName: \"JS\",\n" +
                "  appName: \"VCode\",\n" +
                "  versionTag: \"6.0.0\",\n" +
                "};\n";
        assertEquals(expected, formatter.format(input));
    }

    @Test
    public void testShortObjectLiteralPreservedOnSingleLine() {
        String input = "let point = { x: 1, y: 2 };";
        assertEquals("let point = { x: 1, y: 2 };\n", formatter.format(input));
    }

    @Test
    public void testCustomOptionOverrides() {
        String input = "const fn = (x) => { return { a: 'hi', b: 'there', c: 'world', d: 'vcode' }; };";
        FormatterOptions custom = new FormatterOptions(
                40,
                4,
                false,
                false,
                true,
                com.cocode.vcode.ide.core.formatting.QuoteProps.AS_NEEDED,
                false,
                TrailingComma.NONE,
                false,
                false,
                ArrowParens.AVOID
        );
        String out = formatter.format(input, custom, 0, null).getFormattedText();
        assertTrue(out.contains("x => {"));
        assertTrue(out.contains("    return {"));
        assertTrue(out.contains("'hi'"));
        assertTrue(!out.contains(";\n"));
        assertTrue(!out.contains("'vcode',"));
    }
}
