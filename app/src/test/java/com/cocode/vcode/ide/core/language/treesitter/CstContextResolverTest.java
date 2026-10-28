package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.css.CssContextScanner;
import com.cocode.vcode.ide.core.language.html.HtmlTagParser;
import com.cocode.vcode.ide.core.language.js.JsContextScanner;
import com.cocode.vcode.ide.core.language.json.JsonContextScanner;

import org.junit.Test;

/**
 * Validates Concrete Syntax Tree (CST) context resolution across JavaScript,
 * TypeScript, HTML, CSS, and JSON auto-completion workflows.
 */
public class CstContextResolverTest {

    @Test
    public void testJsDotAccessChainedCalls() {
        String code = "const res = getConfig().nested.data;";
        int dotIndex = code.indexOf(".data");
        assertTrue("Dot position must be found", dotIndex >= 0);
        int cursor = dotIndex + 1; // Right after dot before 'data'

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("javascript");
            try (ParseResult pr = parser.parse(TextSource.from(code), null)) {
                assertNotNull(pr);
                CstContextResolver.JsCstContext ctx = CstContextResolver.resolveJs(pr, code, cursor, false);
                assertEquals(CstContextResolver.JsContextKind.DOT_ACCESS, ctx.kind);
                assertNotNull("Receiver expression must not be null", ctx.receiverExpression);
                assertEquals("getConfig().nested", ctx.receiverExpression);
            } finally {
                parser.close();
            }
        } else {
            // Verify fallback pathway operates safely without throwing
            CstContextResolver.JsCstContext ctx = CstContextResolver.resolveJs(null, code, cursor, false);
            assertNotNull(ctx);
        }
    }

    @Test
    public void testJsImportPathAndSpecifierContext() {
        String code = "import { parseService } from './services/parser';";
        int pathCursor = code.indexOf("./services") + 2;
        int specifierCursor = code.indexOf("parseService") + 5;

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("javascript");
            try (ParseResult pr = parser.parse(TextSource.from(code), null)) {
                assertNotNull(pr);

                CstContextResolver.JsCstContext pathCtx = CstContextResolver.resolveJs(pr, code, pathCursor, false);
                assertEquals(CstContextResolver.JsContextKind.IMPORT_PATH, pathCtx.kind);
                assertTrue(pathCtx.isRelativeImport);

                CstContextResolver.JsCstContext specCtx = CstContextResolver.resolveJs(pr, code, specifierCursor, false);
                assertEquals(CstContextResolver.JsContextKind.IMPORT_SPECIFIER, specCtx.kind);
            } finally {
                parser.close();
            }
        }
    }

    @Test
    public void testTypeScriptGenericTypePosition() {
        String code = "type Registry<T> = Map<string, T>;";
        int cursor = code.indexOf("string") + 2;

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("typescript");
            try (ParseResult pr = parser.parse(TextSource.from(code), null)) {
                assertNotNull(pr);
                CstContextResolver.JsCstContext ctx = CstContextResolver.resolveJs(pr, code, cursor, true);
                assertEquals(CstContextResolver.JsContextKind.TYPE_POSITION, ctx.kind);
            } finally {
                parser.close();
            }
        }
    }

    @Test
    public void testJsonPathAndKeyResolution() {
        String json = "{\n"
                + "  \"dependencies\": {\n"
                + "    \"express\": \"^4.18.2\"\n"
                + "  }\n"
                + "}\n";

        int keyCursor = json.indexOf("express") + 3;
        int valueCursor = json.indexOf("^4.18.2") + 2;

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("json");
            try (ParseResult pr = parser.parse(TextSource.from(json), null)) {
                assertNotNull(pr);

                CstContextResolver.JsonCstContext keyCtx = CstContextResolver.resolveJson(pr, json, keyCursor);
                assertEquals(CstContextResolver.JsonContextKind.KEY, keyCtx.kind);
                assertFalse("Property path must not be empty", keyCtx.propertyPath.isEmpty());
                assertEquals("dependencies", keyCtx.propertyPath.get(0));

                CstContextResolver.JsonCstContext valCtx = CstContextResolver.resolveJson(pr, json, valueCursor);
                assertEquals(CstContextResolver.JsonContextKind.VALUE, valCtx.kind);
                assertEquals("express", valCtx.activeKey);
                assertFalse("Property path must not be empty", valCtx.propertyPath.isEmpty());
                assertEquals("dependencies", valCtx.propertyPath.get(0));

                JsonContextScanner.JsonContext legacy = valCtx.toLegacyJsonContext();
                assertEquals(JsonContextScanner.ContextType.OBJECT_VALUE, legacy.type);
                assertEquals("express", legacy.activeKey);
            } finally {
                parser.close();
            }
        }
    }

    @Test
    public void testHtmlContextResolution() {
        String html = "<div id=\"main\" class=\"container\"></div>";
        int tagCursor = 3; // Inside "div"
        int attrKeyCursor = html.indexOf("class") + 2;
        int attrValCursor = html.indexOf("container") + 3;

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("html");
            try (ParseResult pr = parser.parse(TextSource.from(html), null)) {
                assertNotNull(pr);

                CstContextResolver.HtmlCstContext tagCtx = CstContextResolver.resolveHtml(pr, html, tagCursor);
                assertEquals(CstContextResolver.HtmlContextKind.TAG, tagCtx.kind);
                assertEquals("div", tagCtx.tagName);

                CstContextResolver.HtmlCstContext attrKeyCtx = CstContextResolver.resolveHtml(pr, html, attrKeyCursor);
                assertEquals(CstContextResolver.HtmlContextKind.ATTRIBUTE_NAME, attrKeyCtx.kind);
                assertEquals("div", attrKeyCtx.tagName);

                CstContextResolver.HtmlCstContext attrValCtx = CstContextResolver.resolveHtml(pr, html, attrValCursor);
                assertEquals(CstContextResolver.HtmlContextKind.ATTRIBUTE_VALUE, attrValCtx.kind);
                assertEquals("div", attrValCtx.tagName);
                assertEquals("class", attrValCtx.attributeName);

                HtmlTagParser.HtmlContext legacy = attrValCtx.toLegacyHtmlContext();
                assertTrue(legacy.isInsideAttributeValue);
                assertEquals("div", legacy.currentTagName);
                assertEquals("class", legacy.currentAttributeName);
            } finally {
                parser.close();
            }
        }
    }

    @Test
    public void testCssContextResolution() {
        String css = ".card {\n  color: red;\n}\n";
        int selCursor = 3; // Inside ".card"
        int propNameCursor = css.indexOf("color") + 2;
        int propValCursor = css.indexOf("red") + 1;

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("css");
            try (ParseResult pr = parser.parse(TextSource.from(css), null)) {
                assertNotNull(pr);

                CstContextResolver.CssCstContext selCtx = CstContextResolver.resolveCss(pr, css, selCursor, false);
                assertEquals(CstContextResolver.CssContextKind.SELECTOR, selCtx.kind);

                CstContextResolver.CssCstContext propNameCtx = CstContextResolver.resolveCss(pr, css, propNameCursor, false);
                assertEquals(CstContextResolver.CssContextKind.PROPERTY_NAME, propNameCtx.kind);

                CstContextResolver.CssCstContext propValCtx = CstContextResolver.resolveCss(pr, css, propValCursor, false);
                assertEquals(CstContextResolver.CssContextKind.PROPERTY_VALUE, propValCtx.kind);
                assertEquals("color", propValCtx.propertyName);

                CssContextScanner.CssContext legacy = propValCtx.toLegacyCssContext();
                assertEquals(CssContextScanner.ContextType.PROPERTY_VALUE, legacy.type);
                assertEquals("color", legacy.propertyName);
            } finally {
                parser.close();
            }
        }
    }

    @Test
    public void testGracefulFallbackWhenNull() {
        CstContextResolver.JsCstContext jsFallback = CstContextResolver.resolveJs(null, "const a = 1;", 5, false);
        assertNotNull(jsFallback);

        CstContextResolver.JsonCstContext jsonFallback = CstContextResolver.resolveJson(null, "{}", 1);
        assertNotNull(jsonFallback);

        CstContextResolver.HtmlCstContext htmlFallback = CstContextResolver.resolveHtml(null, "<p>", 2);
        assertNotNull(htmlFallback);

        CstContextResolver.CssCstContext cssFallback = CstContextResolver.resolveCss(null, "a { }", 2, false);
        assertNotNull(cssFallback);
    }
}

