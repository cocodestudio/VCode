package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests validating HTML tag balance diagnostics, CSS property validation,
 * and Markdown broken link rules in the diagnostic pipeline.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class HtmlAndCssDiagnosticsTest {

    private DiagnosticRuleRegistry registry;

    @Before
    public void setUp() {
        registry = DiagnosticRuleRegistry.getInstance();
    }

    @Test
    public void testHtmlUnclosedDivGeneratesErrorDiagnostic() {
        String html = "<div>\n  <p>Hello world</p>\n";
        VirtualFile file = VirtualFile.fromPath("/workspace/index.html");

        IndexedParseState parse = registry.parseDocument(file, html, "html");
        DiagnosticCollector collector = new DiagnosticCollector();
        registry.runRules("html", DiagnosticLane.SLOW, file, parse, collector, null);

        List<Diagnostic> diags = collector.getDiagnostics();
        assertNotNull(diags);
        assertFalse("Unclosed <div> tag must produce an error diagnostic", diags.isEmpty());

        Diagnostic unclosedDiag = null;
        for (Diagnostic d : diags) {
            if ("HTML_UNCLOSED_TAG".equals(d.code)) {
                unclosedDiag = d;
                break;
            }
        }

        assertNotNull("Must report an HTML_UNCLOSED_TAG diagnostic", unclosedDiag);
        assertEquals(DiagnosticSeverity.ERROR, unclosedDiag.severity);
        assertNotNull(unclosedDiag.range);
        assertEquals("html", unclosedDiag.source);

        assertTrue("Diagnostic data must contain tag payload", unclosedDiag.data instanceof Map);
        Map<?, ?> dataMap = (Map<?, ?>) unclosedDiag.data;
        assertEquals("div", dataMap.get("tag"));
        assertEquals(Boolean.TRUE, dataMap.get("unclosed"));
    }

    @Test
    public void testHtmlBalancedTagsGenerateNoDiagnostics() {
        String html = "<div class=\"wrapper\">\n  <p>Balanced content</p>\n</div>";
        VirtualFile file = VirtualFile.fromPath("/workspace/index.html");

        IndexedParseState parse = registry.parseDocument(file, html, "html");
        DiagnosticCollector collector = new DiagnosticCollector();
        registry.runRules("html", DiagnosticLane.SLOW, file, parse, collector, null);

        List<Diagnostic> diags = collector.getDiagnostics();
        assertNotNull(diags);

        boolean hasUnclosed = false;
        for (Diagnostic d : diags) {
            if ("HTML_UNCLOSED_TAG".equals(d.code)) {
                hasUnclosed = true;
                break;
            }
        }
        assertFalse("Balanced HTML tags must not emit unclosed tag diagnostics", hasUnclosed);
    }

    @Test
    public void testHtmlVoidTagsIgnored() {
        String html = "<div class=\"hero\"><img src=\"photo.jpg\"><br><input type=\"text\"></div>";
        VirtualFile file = VirtualFile.fromPath("/workspace/index.html");

        IndexedParseState parse = registry.parseDocument(file, html, "html");
        DiagnosticCollector collector = new DiagnosticCollector();
        registry.runRules("html", DiagnosticLane.SLOW, file, parse, collector, null);

        List<Diagnostic> diags = collector.getDiagnostics();
        assertNotNull(diags);

        for (Diagnostic d : diags) {
            if ("HTML_UNCLOSED_TAG".equals(d.code)) {
                Map<?, ?> dataMap = (Map<?, ?>) d.data;
                String tag = (String) dataMap.get("tag");
                assertFalse("Void tag '<" + tag + ">' must not be flagged as unclosed",
                        "img".equalsIgnoreCase(tag) || "br".equalsIgnoreCase(tag) || "input".equalsIgnoreCase(tag));
            }
        }
    }

    @Test
    public void testCssInvalidPropertyGeneratesWarningWithFuzzySuggestion() {
        String css = "body {\n  colour: red;\n}";
        VirtualFile file = VirtualFile.fromPath("/workspace/style.css");

        IndexedParseState parse = registry.parseDocument(file, css, "css");
        DiagnosticCollector collector = new DiagnosticCollector();
        registry.runRules("css", DiagnosticLane.SLOW, file, parse, collector, null);

        List<Diagnostic> diags = collector.getDiagnostics();
        assertNotNull(diags);
        assertFalse("Unknown CSS property must emit a diagnostic", diags.isEmpty());

        Diagnostic unknownPropDiag = null;
        for (Diagnostic d : diags) {
            if ("CSS_UNKNOWN_PROPERTY".equals(d.code)) {
                unknownPropDiag = d;
                break;
            }
        }

        assertNotNull("Must report a CSS_UNKNOWN_PROPERTY diagnostic", unknownPropDiag);
        assertEquals(DiagnosticSeverity.WARNING, unknownPropDiag.severity);
        assertEquals("css", unknownPropDiag.source);

        assertTrue("Diagnostic data must contain property and fuzzy suggestion payload", unknownPropDiag.data instanceof Map);
        Map<?, ?> dataMap = (Map<?, ?>) unknownPropDiag.data;
        assertEquals("colour", dataMap.get("property"));
        assertEquals("color", dataMap.get("suggestedProperty"));
    }

    @Test
    public void testCssValidPropertiesGenerateNoWarnings() {
        String css = "body {\n  color: red;\n  margin: 10px;\n  padding: 0;\n  background-color: blue;\n}";
        VirtualFile file = VirtualFile.fromPath("/workspace/style.css");

        IndexedParseState parse = registry.parseDocument(file, css, "css");
        DiagnosticCollector collector = new DiagnosticCollector();
        registry.runRules("css", DiagnosticLane.SLOW, file, parse, collector, null);

        List<Diagnostic> diags = collector.getDiagnostics();
        assertNotNull(diags);

        boolean hasUnknown = false;
        for (Diagnostic d : diags) {
            if ("CSS_UNKNOWN_PROPERTY".equals(d.code)) {
                hasUnknown = true;
                break;
            }
        }
        assertFalse("Valid CSS properties must not emit unknown property warnings", hasUnknown);
    }

    @Test
    public void testMarkdownBrokenRelativeLinkGeneratesWarning() {
        String md = "# Guide\n\nSee [API Reference](./docs/missing_api.md) for details.\n";
        VirtualFile file = VirtualFile.fromPath("/workspace/README.md");

        IndexedParseState parse = registry.parseDocument(file, md, "markdown");
        DiagnosticCollector collector = new DiagnosticCollector();
        registry.runRules("markdown", DiagnosticLane.SLOW, file, parse, collector, null);

        List<Diagnostic> diags = collector.getDiagnostics();
        assertNotNull(diags);
        assertFalse("Broken relative link must emit diagnostic", diags.isEmpty());

        Diagnostic brokenLinkDiag = null;
        for (Diagnostic d : diags) {
            if ("MD_BROKEN_LINK".equals(d.code)) {
                brokenLinkDiag = d;
                break;
            }
        }

        assertNotNull("Must report an MD_BROKEN_LINK diagnostic", brokenLinkDiag);
        assertEquals(DiagnosticSeverity.WARNING, brokenLinkDiag.severity);
        assertEquals("markdown", brokenLinkDiag.source);

        assertTrue("Diagnostic data must contain broken link target payload", brokenLinkDiag.data instanceof Map);
        Map<?, ?> dataMap = (Map<?, ?>) brokenLinkDiag.data;
        assertEquals("./docs/missing_api.md", dataMap.get("targetPath"));
        assertEquals(Boolean.TRUE, dataMap.get("missingFile"));
    }
}
