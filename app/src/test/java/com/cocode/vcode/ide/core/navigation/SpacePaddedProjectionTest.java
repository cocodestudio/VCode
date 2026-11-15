package com.cocode.vcode.ide.core.navigation;

import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying the space-padded virtual document projection model in {@link HtmlEmbeddedProjector}.
 * Projections must maintain exact 1:1 line and column coordinate invariants with host HTML documents.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class SpacePaddedProjectionTest {

    @Test
    public void testProjectVirtualText_preservesExactLengthAndNewlines() {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<head>\n" +
                "  <style>\n" +
                "    body { color: red; }\n" +
                "  </style>\n" +
                "</head>\n" +
                "<body>\n" +
                "  <script>\n" +
                "    const greeting = 'hello';\n" +
                "  </script>\n" +
                "</body>\n" +
                "</html>";

        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(2, regions.size());

        HtmlEmbeddedProjector.EmbeddedRegion styleRegion = regions.get(0);
        assertEquals(HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS, styleRegion.type);

        String projectedCss = HtmlEmbeddedProjector.projectVirtualText(html, styleRegion);
        assertEquals("Projected CSS length must match original HTML length exactly", html.length(), projectedCss.length());

        // Verify that original newlines are preserved at the exact same indices
        for (int i = 0; i < html.length(); i++) {
            if (html.charAt(i) == '\n') {
                assertEquals("Newline preserved at index " + i, '\n', projectedCss.charAt(i));
            } else if (html.charAt(i) == '\r') {
                assertEquals("Carriage return preserved at index " + i, '\r', projectedCss.charAt(i));
            }
        }

        // Outside the style region, non-newline characters must be space-padded
        for (int i = 0; i < styleRegion.startOffset; i++) {
            char c = projectedCss.charAt(i);
            assertTrue("Prefix byte at " + i + " must be whitespace", c == ' ' || c == '\n' || c == '\r');
        }
        for (int i = styleRegion.endOffset; i < html.length(); i++) {
            char c = projectedCss.charAt(i);
            assertTrue("Suffix byte at " + i + " must be whitespace", c == ' ' || c == '\n' || c == '\r');
        }

        // Inside the style region, content must match verbatim
        String embeddedStyle = html.substring(styleRegion.startOffset, styleRegion.endOffset);
        String projectedStyle = projectedCss.substring(styleRegion.startOffset, styleRegion.endOffset);
        assertEquals(embeddedStyle, projectedStyle);
    }

    @Test
    public void testVirtualSnapshots_maintainOneToOneCoordinateAlignment() {
        String html = "<html>\n" +
                "<head>\n" +
                "  <style>\n" +
                "    .card { padding: 12px; }\n" +
                "  </style>\n" +
                "</head>\n" +
                "<body>\n" +
                "  <script>\n" +
                "    function calculateTotal(price, tax) {\n" +
                "      return price + tax;\n" +
                "    }\n" +
                "  </script>\n" +
                "</body>\n" +
                "</html>";

        TextSnapshot htmlSnapshot = new TextSnapshot("file:///workspace/index.html", 1, "html", html);
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);

        TextSnapshot cssSnapshot = HtmlEmbeddedProjector.createVirtualCssSnapshot(htmlSnapshot, regions);
        assertNotNull(cssSnapshot);
        assertEquals(htmlSnapshot.getText().length(), cssSnapshot.getText().length());

        TextSnapshot jsSnapshot = HtmlEmbeddedProjector.createVirtualJsSnapshot(htmlSnapshot, regions);
        assertNotNull(jsSnapshot);
        assertEquals(htmlSnapshot.getText().length(), jsSnapshot.getText().length());

        // Locate function identifier in original HTML
        int funcOffset = html.indexOf("calculateTotal");
        assertTrue(funcOffset > 0);

        // Verify that the offset in JS snapshot maps to the exact same text
        String funcNameInJs = jsSnapshot.getText().substring(funcOffset, funcOffset + "calculateTotal".length());
        assertEquals("calculateTotal", funcNameInJs);

        // Verify line and column coordinates match
        com.cocode.vcode.ide.core.lsp.model.LspPosition htmlPos = htmlSnapshot.toPosition(funcOffset);
        com.cocode.vcode.ide.core.lsp.model.LspPosition jsPos = jsSnapshot.toPosition(funcOffset);
        assertEquals(htmlPos.line, jsPos.line);
        assertEquals(htmlPos.character, jsPos.character);
    }

    @Test
    public void testMultipleScriptRegions_projectedCorrectly() {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<body>\n" +
                "  <script>\n" +
                "    const first = 10;\n" +
                "  </script>\n" +
                "  <p>Separator</p>\n" +
                "  <script>\n" +
                "    const second = 20;\n" +
                "  </script>\n" +
                "</body>\n" +
                "</html>";

        TextSnapshot htmlSnapshot = new TextSnapshot("file:///workspace/multi.html", 1, "html", html);
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(2, regions.size());

        TextSnapshot jsSnapshot = HtmlEmbeddedProjector.createVirtualJsSnapshot(htmlSnapshot, regions);
        assertNotNull(jsSnapshot);

        assertTrue(jsSnapshot.getText().contains("const first = 10;"));
        assertTrue(jsSnapshot.getText().contains("const second = 20;"));
        assertFalse("HTML elements must be blanked out in projected JS", jsSnapshot.getText().contains("<p>Separator</p>"));
    }

    @Test
    public void testInlineSingleLineScriptAndStyle_oneToOneCoordinatePreservation() {
        String html = "<div><style>.btn { color: red; }</style><script>let a = 1;</script></div>";

        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(2, regions.size());

        HtmlEmbeddedProjector.EmbeddedRegion styleRegion = regions.get(0);
        HtmlEmbeddedProjector.EmbeddedRegion scriptRegion = regions.get(1);

        String projectedCss = HtmlEmbeddedProjector.projectVirtualText(html, regions, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS);
        String projectedJs = HtmlEmbeddedProjector.projectVirtualText(html, regions, HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS);
        assertNotNull(projectedCss);
        assertNotNull(projectedJs);
        assertEquals(html.length(), projectedCss.length());
        assertEquals(html.length(), projectedJs.length());

        // Every single character outside the active <script> body must be whitespace (' ', '\n', or '\r')
        // with the exception of the terminating ';' injected at scriptRegion.endOffset to prevent statement bleed
        for (int i = 0; i < html.length(); i++) {
            char c = projectedJs.charAt(i);
            if (i >= scriptRegion.startOffset && i < scriptRegion.endOffset) {
                assertEquals(html.charAt(i), c);
            } else if (i == scriptRegion.endOffset) {
                assertEquals(';', c);
            } else {
                assertTrue("Expected whitespace outside <script> body at index " + i + " but found '" + c + "'",
                        c == ' ' || c == '\n' || c == '\r');
            }
        }

        // Every single character outside the active <style> body must be whitespace (' ', '\n', or '\r')
        for (int i = 0; i < html.length(); i++) {
            char c = projectedCss.charAt(i);
            if (i >= styleRegion.startOffset && i < styleRegion.endOffset) {
                assertEquals(html.charAt(i), c);
            } else {
                assertTrue("Expected whitespace outside <style> body at index " + i + " but found '" + c + "'",
                        c == ' ' || c == '\n' || c == '\r');
            }
        }

        // Verify JsLspServer and CssLspServer resolve exact host line/column/UTF-16 coordinates with zero drift
        com.cocode.vcode.ide.core.lsp.LspDocument hostDoc =
                new com.cocode.vcode.ide.core.lsp.LspDocument("file:///workspace/inline.html", html, "html", 1);
        com.cocode.vcode.ide.core.lsp.LspDocument vJs = HtmlEmbeddedProjector.createVirtualJsDocument(hostDoc, regions);
        com.cocode.vcode.ide.core.lsp.LspDocument vCss = HtmlEmbeddedProjector.createVirtualCssDocument(hostDoc, regions);
        assertNotNull(vJs);
        assertNotNull(vCss);

        int letOffset = html.indexOf("let");
        com.cocode.vcode.ide.core.lsp.LspPosition letPos = hostDoc.toPosition(letOffset);
        assertEquals(0, letPos.line);
        assertEquals(letOffset, letPos.character);

        com.cocode.vcode.ide.core.lsp.servers.JsLspServer jsServer = new com.cocode.vcode.ide.core.lsp.servers.JsLspServer();
        com.cocode.vcode.ide.core.lsp.HoverInfo jsHover = jsServer.hover(vJs, letPos);
        assertNotNull("JsLspServer must resolve keyword hover at exact inline <script> host position", jsHover);
        assertEquals(letPos.line, jsHover.getRange().start.line);
        assertEquals(letPos.character, jsHover.getRange().start.character);

        int colorOffset = html.indexOf("color");
        com.cocode.vcode.ide.core.lsp.LspPosition colorPos = hostDoc.toPosition(colorOffset);
        assertEquals(0, colorPos.line);
        assertEquals(colorOffset, colorPos.character);

        com.cocode.vcode.ide.core.lsp.servers.CssLspServer cssServer = new com.cocode.vcode.ide.core.lsp.servers.CssLspServer();
        com.cocode.vcode.ide.core.lsp.HoverInfo cssHover = cssServer.hover(vCss, colorPos);
        assertNotNull("CssLspServer must resolve property hover at exact inline <style> host position", cssHover);
        assertEquals(colorPos.line, cssHover.getRange().start.line);
        assertEquals(colorPos.character, cssHover.getRange().start.character);
    }

    @Test
    public void testClassicScriptProjection_copiesAllInlineClassicScriptsAcrossHtml() {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<head>\n" +
                "  <style>body { margin: 0; }</style>\n" +
                "  <script src=\"bundle.js\"></script>\n" +
                "  <script type=\"module\">import { helper } from './mod.js';</script>\n" +
                "</head>\n" +
                "<body>\n" +
                "  <script>\n" +
                "    function calculateTax(subtotal) {\n" +
                "      return subtotal * 0.1;\n" +
                "    }\n" +
                "  </script>\n" +
                "  <div>Content</div>\n" +
                "  <script>\n" +
                "    const tax = calculateTax(50);\n" +
                "  </script>\n" +
                "</body>\n" +
                "</html>";

        List<HtmlEmbeddedProjector.EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(4, regions.size());

        HtmlEmbeddedProjector.EmbeddedRegion classicScript1 = regions.get(2);
        HtmlEmbeddedProjector.EmbeddedRegion classicScript2 = regions.get(3);
        assertFalse(classicScript1.isModule);
        assertFalse(classicScript2.isModule);

        // Project virtual text for the second classic script region
        String projected = HtmlEmbeddedProjector.projectVirtualText(html, classicScript2);
        assertNotNull(projected);
        assertEquals(html.length(), projected.length());

        // Both classic script contents must be present at exact host offsets
        assertTrue("Earlier classic script must be visible", projected.contains("function calculateTax(subtotal)"));
        assertTrue("Target classic script must be visible", projected.contains("const tax = calculateTax(50);"));

        // Module script, style, and HTML markup must be masked with whitespace
        assertFalse("Module script must not be projected into classic script buffer", projected.contains("import { helper }"));
        assertFalse("Style content must be masked", projected.contains("margin: 0;"));
        assertFalse("HTML tags must be masked", projected.contains("<div>Content</div>"));

        // Verify JsLspServer resolves symbols across earlier script tags
        com.cocode.vcode.ide.core.lsp.LspDocument hostDoc =
                new com.cocode.vcode.ide.core.lsp.LspDocument("file:///workspace/test.html", projected, "javascript", 1);
        int callOffset = html.indexOf("calculateTax(50)");
        com.cocode.vcode.ide.core.lsp.LspPosition callPos = hostDoc.toPosition(callOffset);

        com.cocode.vcode.ide.core.lsp.servers.JsLspServer jsServer = new com.cocode.vcode.ide.core.lsp.servers.JsLspServer();
        com.cocode.vcode.ide.core.lsp.HoverInfo hover = jsServer.hover(hostDoc, callPos);
        assertNotNull("JsLspServer must resolve hover for function declared in earlier <script> block", hover);
        assertTrue(hover.getMarkdownContent().contains("calculateTax"));
    }

    @Test
    public void testMultiScript_singleLineAndAsiBleedPrevention() {
        // 1. Single-line classic scripts without trailing semicolon
        String singleLineHtml = "<script>let a = 1</script><script>let b = a + 1</script>";
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions1 = HtmlEmbeddedProjector.findEmbeddedRegions(singleLineHtml);
        assertEquals(2, regions1.size());

        String projected1 = HtmlEmbeddedProjector.projectVirtualText(singleLineHtml, regions1.get(1));
        assertNotNull(projected1);
        assertEquals(singleLineHtml.length(), projected1.length());

        // Verify that ';' was injected strictly at the end of the first script (at the '<' of </script>)
        int firstScriptEnd = regions1.get(0).endOffset;
        assertEquals(';', projected1.charAt(firstScriptEnd));

        // Verify that hovering 'a' in the second script resolves properly with JsLspServer
        com.cocode.vcode.ide.core.lsp.LspDocument doc1 =
                new com.cocode.vcode.ide.core.lsp.LspDocument("file:///single.html", projected1, "javascript", 1);
        int aRefOffset = singleLineHtml.lastIndexOf("a");
        com.cocode.vcode.ide.core.lsp.LspPosition aRefPos = doc1.toPosition(aRefOffset);

        com.cocode.vcode.ide.core.lsp.servers.JsLspServer jsServer = new com.cocode.vcode.ide.core.lsp.servers.JsLspServer();
        com.cocode.vcode.ide.core.lsp.HoverInfo hover1 = jsServer.hover(doc1, aRefPos);
        assertNotNull("JsLspServer must resolve 'a' in second script without syntax error", hover1);
        assertTrue(hover1.getMarkdownContent().contains("let a"));

        // 2. Multi-line ASI classic scripts: <script>const fn = () => 42</script>\n<script>(fn)()</script>
        String multiLineAsiHtml = "<script>const fn = () => 42</script>\n<script>(fn)()</script>";
        List<HtmlEmbeddedProjector.EmbeddedRegion> regions2 = HtmlEmbeddedProjector.findEmbeddedRegions(multiLineAsiHtml);
        assertEquals(2, regions2.size());

        String projected2 = HtmlEmbeddedProjector.projectVirtualText(multiLineAsiHtml, regions2.get(1));
        assertNotNull(projected2);
        assertEquals(multiLineAsiHtml.length(), projected2.length());

        int firstScriptEnd2 = regions2.get(0).endOffset;
        assertEquals(';', projected2.charAt(firstScriptEnd2));

        com.cocode.vcode.ide.core.lsp.LspDocument doc2 =
                new com.cocode.vcode.ide.core.lsp.LspDocument("file:///asi.html", projected2, "javascript", 1);
        int fnRefOffset = multiLineAsiHtml.lastIndexOf("fn");
        com.cocode.vcode.ide.core.lsp.LspPosition fnRefPos = doc2.toPosition(fnRefOffset);

        com.cocode.vcode.ide.core.lsp.HoverInfo hover2 = jsServer.hover(doc2, fnRefPos);
        assertNotNull("JsLspServer must resolve 'fn' in second script without ASI bleed into call expression", hover2);
        assertTrue("Hover content must resolve signature for fn: " + hover2.getMarkdownContent(),
                hover2.getMarkdownContent().contains("fn("));

        // 3. Multi-style block CSS projection
        String multiStyleHtml = "<style>:root { --brand-color: #ff0000; }</style>\n<div>content</div>\n<style>.box { color: var(--brand-color); }</style>";
        List<HtmlEmbeddedProjector.EmbeddedRegion> styleRegions = HtmlEmbeddedProjector.findEmbeddedRegions(multiStyleHtml);
        assertEquals(2, styleRegions.size());

        String projectedCss = HtmlEmbeddedProjector.projectVirtualText(multiStyleHtml, styleRegions.get(1));
        assertNotNull(projectedCss);
        assertEquals(multiStyleHtml.length(), projectedCss.length());
        assertTrue(projectedCss.contains("--brand-color: #ff0000;"));
        assertTrue(projectedCss.contains(".box { color: var(--brand-color); }"));
    }
}
