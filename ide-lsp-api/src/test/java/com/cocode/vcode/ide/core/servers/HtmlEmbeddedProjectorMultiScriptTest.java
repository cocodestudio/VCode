package com.cocode.vcode.ide.core.servers;

import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector.EmbeddedRegion;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests for {@link HtmlEmbeddedProjector} multi-script projection,
 * offset-preserving lexical error recovery, and classic vs. module/TS region flags.
 */
public class HtmlEmbeddedProjectorMultiScriptTest {

    @Test
    public void unclosedBraceInFirstScriptIsClosedInGapWithoutShiftingOffsets() {
        String html = "<script>if (true) {</script>\n<script>const msg = \"hi\"; msg.</script>";
        List<EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(2, regions.size());

        EmbeddedRegion second = regions.get(1);
        String vJs = HtmlEmbeddedProjector.projectVirtualText(html, regions, EmbeddedRegion.TYPE_JS, second);
        assertNotNull(vJs);
        assertEquals("Virtual JS length must equal HTML length", html.length(), vJs.length());

        String secondBody = "const msg = \"hi\"; msg.";
        int hostSecondStart = html.indexOf(secondBody);
        assertEquals("Second script start offset must remain exact", secondBody,
                vJs.substring(hostSecondStart, hostSecondStart + secondBody.length()));

        String gap = vJs.substring(regions.get(0).endOffset, second.startOffset);
        assertTrue("Gap after broken first script must contain closing '}'", gap.contains("}"));
        assertTrue("Gap after broken first script must terminate statement with ';'", gap.contains(";"));
    }

    @Test
    public void unclosedBlockCommentInFirstScriptDoesNotSwallowSecondScript() {
        String html = "<script>/* unclosed comment</script>\n<script>const ok = 1; ok.</script>";
        List<EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(2, regions.size());

        EmbeddedRegion second = regions.get(1);
        String vJs = HtmlEmbeddedProjector.projectVirtualText(html, regions, EmbeddedRegion.TYPE_JS, second);
        assertNotNull(vJs);
        assertEquals(html.length(), vJs.length());

        String gap = vJs.substring(regions.get(0).endOffset, second.startOffset);
        assertTrue("Gap must close unclosed block comment", gap.contains("*/"));

        String secondBody = "const ok = 1; ok.";
        int hostSecondStart = html.indexOf(secondBody);
        assertEquals(secondBody, vJs.substring(hostSecondStart, hostSecondStart + secondBody.length()));
    }

    @Test
    public void unclosedStringAndTemplateLiteralInFirstScriptDoNotSwallowSecondScript() {
        String[] unclosed = {
                "<script>const s = \"hello</script>\n<script>const ok = 1;</script>",
                "<script>const s = 'hello</script>\n<script>const ok = 1;</script>",
                "<script>const s = `hello</script>\n<script>const ok = 1;</script>"
        };
        String[] expectedCloses = {"\"", "'", "`"};

        for (int i = 0; i < unclosed.length; i++) {
            String html = unclosed[i];
            List<EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
            assertEquals(2, regions.size());

            EmbeddedRegion second = regions.get(1);
            String vJs = HtmlEmbeddedProjector.projectVirtualText(html, regions, EmbeddedRegion.TYPE_JS, second);
            assertNotNull(vJs);
            assertEquals(html.length(), vJs.length());

            String gap = vJs.substring(regions.get(0).endOffset, second.startOffset);
            assertTrue("Gap must close unclosed quote " + expectedCloses[i], gap.contains(expectedCloses[i]));

            String secondBody = "const ok = 1;";
            int hostSecondStart = html.indexOf(secondBody);
            assertEquals(secondBody, vJs.substring(hostSecondStart, hostSecondStart + secondBody.length()));
        }
    }

    @Test
    public void excessiveDelimiterImbalanceBlanksBrokenSiblingScript() {
        // 9 unclosed '{' exceeds MAX_REPAIR_DELIMITERS (8), so the broken sibling is blanked out.
        String html = "<script>{{{{{{{{{</script><script>const safe = 1;</script>";
        List<EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(2, regions.size());

        EmbeddedRegion first = regions.get(0);
        EmbeddedRegion second = regions.get(1);
        String vJs = HtmlEmbeddedProjector.projectVirtualText(html, regions, EmbeddedRegion.TYPE_JS, second);
        assertNotNull(vJs);
        assertEquals(html.length(), vJs.length());

        String firstSlice = vJs.substring(first.startOffset, first.endOffset);
        assertEquals("Broken sibling script must be blanked", "         ", firstSlice);

        String secondBody = "const safe = 1;";
        int hostSecondStart = html.indexOf(secondBody);
        assertEquals(secondBody, vJs.substring(hostSecondStart, hostSecondStart + secondBody.length()));
    }

    @Test
    public void moduleScriptIsIsolatedAndTsClassicFlagMatchesTypeAttribute() {
        String html = "<script>const a = 1;</script>"
                + "<script type=\"module\">const m = 2;</script>"
                + "<script lang=\"ts\">const tClassic = 3;</script>"
                + "<script lang=\"ts\" type=\"module\">const tMod = 4;</script>";

        List<EmbeddedRegion> regions = HtmlEmbeddedProjector.findEmbeddedRegions(html);
        assertEquals(4, regions.size());

        assertFalse(regions.get(0).isModule);
        assertFalse(regions.get(0).isTypeScript);

        assertTrue(regions.get(1).isModule);
        assertFalse(regions.get(1).isTypeScript);

        assertFalse("Classic <script lang=\"ts\"> must not be forced into module mode", regions.get(2).isModule);
        assertTrue(regions.get(2).isTypeScript);

        assertTrue("<script lang=\"ts\" type=\"module\"> must be module mode", regions.get(3).isModule);
        assertTrue(regions.get(3).isTypeScript);

        // Module projection must contain only the module script body.
        String modVirtual = HtmlEmbeddedProjector.projectVirtualText(html, regions.get(1));
        assertNotNull(modVirtual);
        assertEquals(html.length(), modVirtual.length());
        assertTrue(modVirtual.contains("const m = 2;"));
        assertFalse("Module projection must not leak classic bindings", modVirtual.contains("const a = 1;"));
        assertFalse("Module projection must not leak sibling TS bindings", modVirtual.contains("const tClassic = 3;"));
    }
}
