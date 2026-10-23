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
}
