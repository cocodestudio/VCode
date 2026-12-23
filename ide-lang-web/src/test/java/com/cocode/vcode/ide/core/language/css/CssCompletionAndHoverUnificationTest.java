package com.cocode.vcode.ide.core.language.css;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.hover.CssHoverProvider;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.CssLspServer;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies end-to-end unification between CssAutoCompleteEngine, CssContextScanner,
 * CssDocumentationProvider, CssHoverProvider, and CssLspServer.hover over data/css.json.
 */
public class CssCompletionAndHoverUnificationTest {

    private CssAutoCompleteEngine engine;
    private CssHoverProvider hoverProvider;
    private CssLspServer lspServer;

    @Before
    public void setUp() {
        StaticCompletionLoader.getCssSpecification();
        CssDefinitions.loadCssDefinitions();
        engine = new CssAutoCompleteEngine();
        hoverProvider = new CssHoverProvider();
        lspServer = new CssLspServer();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
    }

    private static Map<String, CompletionItem> indexByLabel(List<CompletionItem> items) {
        Map<String, CompletionItem> map = new HashMap<>();
        for (CompletionItem ci : items) {
            map.putIfAbsent(ci.getLabel(), ci);
        }
        return map;
    }

    @Test
    public void modernPropertyValuesCaseInsensitivityAndDocs() {
        String textWrap = ".card { text-wrap: ";
        Map<String, CompletionItem> tw = indexByLabel(engine.getSuggestions(textWrap, textWrap.length()));
        for (String v : new String[]{"balance", "pretty", "wrap", "nowrap", "stable"}) {
            assertTrue("Missing text-wrap value: " + v, tw.containsKey(v));
        }
        assertFalse("balance must carry documentation", tw.get("balance").getDocumentation().isEmpty());
        assertFalse("pretty must carry documentation", tw.get("pretty").getDocumentation().isEmpty());

        // revert-layer global keyword present with docs
        assertTrue("Missing revert-layer in " + tw.keySet(), tw.containsKey("revert-layer"));
        assertFalse("revert-layer must carry documentation", tw.get("revert-layer").getDocumentation().isEmpty());

        // Color scheme, overflow, display, container-type
        String cs = ".x { color-scheme: ";
        Map<String, CompletionItem> csMap = indexByLabel(engine.getSuggestions(cs, cs.length()));
        for (String v : new String[]{"light", "dark", "normal", "only"}) {
            assertTrue("Missing color-scheme value: " + v, csMap.containsKey(v));
        }

        String ov = ".x { overflow: ";
        assertTrue(indexByLabel(engine.getSuggestions(ov, ov.length())).containsKey("clip"));

        String disp = ".x { display: ";
        assertTrue(indexByLabel(engine.getSuggestions(disp, disp.length())).containsKey("inline-grid"));

        String ct = ".x { container-type: ";
        Map<String, CompletionItem> ctMap = indexByLabel(engine.getSuggestions(ct, ct.length()));
        assertTrue(ctMap.containsKey("inline-size"));
        assertTrue(ctMap.containsKey("scroll-state"));

        // Case-insensitive uppercase properties
        String upDisp = ".x { DISPLAY: fl";
        assertTrue(indexByLabel(engine.getSuggestions(upDisp, upDisp.length())).containsKey("flex"));

        String upCanvas = ".x { COLOR: Can";
        Map<String, CompletionItem> canvasMap = indexByLabel(engine.getSuggestions(upCanvas, upCanvas.length()));
        assertTrue(canvasMap.containsKey("CanvasText"));
        assertFalse(canvasMap.get("CanvasText").getDocumentation().isEmpty());

        String upAccent = ".x { COLOR: Acc";
        assertTrue(indexByLabel(engine.getSuggestions(upAccent, upAccent.length())).containsKey("AccentColor"));

        String upReb = ".x { COLOR: reb";
        Map<String, CompletionItem> rebMap = indexByLabel(engine.getSuggestions(upReb, upReb.length()));
        assertTrue(rebMap.containsKey("rebeccapurple"));
        assertTrue(rebMap.get("rebeccapurple").getDocumentation().contains("#663399"));

        // Modern functions with documentation
        String fnVal = ".x { background: ok";
        CompletionItem oklch = indexByLabel(engine.getSuggestions(fnVal, fnVal.length())).get("oklch()");
        assertNotNull("Expected oklch() in completions", oklch);
        assertFalse("oklch() must carry docs", oklch.getDocumentation().isEmpty());

        String ancVal = ".x { top: an";
        CompletionItem anchor = indexByLabel(engine.getSuggestions(ancVal, ancVal.length())).get("anchor()");
        assertNotNull("Expected anchor() in completions", anchor);
        assertFalse("anchor() must carry docs", anchor.getDocumentation().isEmpty());

        String scrVal = ".x { animation-timeline: scr";
        CompletionItem scroll = indexByLabel(engine.getSuggestions(scrVal, scrVal.length())).get("scroll()");
        assertNotNull("Expected scroll() in completions", scroll);
        assertFalse("scroll() must carry docs", scroll.getDocumentation().isEmpty());

        String cbVal = ".x { transition-timing-function: cu";
        CompletionItem cb = indexByLabel(engine.getSuggestions(cbVal, cbVal.length())).get("cubic-bezier()");
        assertNotNull("Expected cubic-bezier() in completions", cb);
        assertFalse("cubic-bezier() must carry docs", cb.getDocumentation().isEmpty());
    }

    @Test
    public void atRuleDescriptorsModernContainersAndInlineStyleGuard() {
        // @property descriptor names & values (after a declaration so we are past the '{' guard)
        String propDesc = "@property --angle { syntax: \"*\"; ";
        List<CompletionItem> propItems = engine.getSuggestions(propDesc, propDesc.length());
        Map<String, CompletionItem> propMap = indexByLabel(propItems);
        assertTrue(propMap.containsKey("syntax"));
        assertTrue(propMap.containsKey("inherits"));
        assertTrue(propMap.containsKey("initial-value"));
        assertTrue("Descriptor boost should exceed standard properties",
                propMap.get("inherits").getProximityBoost() > 0);

        String propInherits = "@property --angle { inherits: ";
        Map<String, CompletionItem> inhMap = indexByLabel(engine.getSuggestions(propInherits, propInherits.length()));
        assertTrue(inhMap.containsKey("true"));
        assertTrue(inhMap.containsKey("false"));

        // @font-face descriptor value
        String ff = "@font-face { font-display: ";
        Map<String, CompletionItem> ffMap = indexByLabel(engine.getSuggestions(ff, ff.length()));
        for (String v : new String[]{"swap", "fallback", "optional", "block", "auto"}) {
            assertTrue("Missing font-display value: " + v, ffMap.containsKey(v));
        }

        // @view-transition descriptor value
        String vt = "@view-transition { navigation: ";
        Map<String, CompletionItem> vtMap = indexByLabel(engine.getSuggestions(vt, vt.length()));
        assertTrue(vtMap.containsKey("auto"));
        assertTrue(vtMap.containsKey("none"));

        // Modern container rules (@layer, @scope, @starting-style)
        String layer = "@layer base { .card { dis";
        assertTrue(indexByLabel(engine.getSuggestions(layer, layer.length())).containsKey("display"));

        String scope = "@scope (.card) { p { col";
        assertTrue(indexByLabel(engine.getSuggestions(scope, scope.length())).containsKey("color"));

        String starting = "@starting-style { dialog { opa";
        assertTrue(indexByLabel(engine.getSuggestions(starting, starting.length())).containsKey("opacity"));

        // Inline HTML style="..." must suppress @-rules
        String inlineAt = "@";
        CssContextScanner.CssContext inlineCtx = CssContextScanner.scan(inlineAt, inlineAt.length(), true);
        assertFalse("Inline style must not resolve AT_RULE",
                inlineCtx.type == CssContextScanner.ContextType.AT_RULE);
        List<CompletionItem> inlineItems = engine.getSuggestions(inlineAt, inlineAt.length(), true);
        Map<String, CompletionItem> inlineMap = indexByLabel(inlineItems);
        assertFalse("Inline style must not suggest @media", inlineMap.containsKey("@media"));
        assertFalse("Inline style must not suggest @keyframes", inlineMap.containsKey("@keyframes"));
    }

    @Test
    public void importantAndNumericUnitCompletions() {
        // !important without double-bang duplication
        String bangOnly = ".a { color: red !";
        List<CompletionItem> bangItems = engine.getSuggestions(bangOnly, bangOnly.length());
        assertEquals(1, bangItems.size());
        assertEquals("!important", bangItems.get(0).getLabel());
        assertEquals("!important", bangItems.get(0).getInsertText());
        assertEquals(1, bangItems.get(0).getReplaceLength());
        assertFalse(bangItems.get(0).getDocumentation().isEmpty());

        String bangPrefix = ".a { color: red !imp";
        List<CompletionItem> bangPrefItems = engine.getSuggestions(bangPrefix, bangPrefix.length());
        assertEquals(1, bangPrefItems.size());
        assertEquals("!important", bangPrefItems.get(0).getInsertText());
        assertEquals(4, bangPrefItems.get(0).getReplaceLength());

        // Numeric unit completion preserves digits (replaceLength only covers unit prefix)
        String unitText = ".a { height: 100d";
        Map<String, CompletionItem> unitMap = indexByLabel(engine.getSuggestions(unitText, unitText.length()));
        for (String u : new String[]{"dvh", "dvw", "dvi", "dvb", "dvmin", "dvmax"}) {
            assertTrue("Missing unit: " + u, unitMap.containsKey(u));
            assertEquals("Unit replaceLength must only cover 'd'", 1, unitMap.get(u).getReplaceLength());
            assertFalse("Unit must carry documentation: " + u, unitMap.get(u).getDocumentation().isEmpty());
        }

        // Plain keyword prefix must NOT trigger numeric units
        String kwPrefix = ".a { display: f";
        Map<String, CompletionItem> kwMap = indexByLabel(engine.getSuggestions(kwPrefix, kwPrefix.length()));
        assertTrue(kwMap.containsKey("flex"));
        assertTrue(kwMap.containsKey("flow-root"));
        assertFalse("Plain keyword prefix must not suggest 'fr' unit", kwMap.containsKey("fr"));

        // Identifiers containing digits (e.g. custom property) must NOT trigger unit completions
        String customDigit = ".a { color: var(--h2d";
        Map<String, CompletionItem> cdMap = indexByLabel(engine.getSuggestions(customDigit, customDigit.length()));
        assertFalse("Custom property containing digits must not trigger unit completion", cdMap.containsKey("dvh"));
    }

    @Test
    public void rankingDemotesVendorAndDeprecatedItems() {
        String emptyProps = ".a { color: red; ";
        List<CompletionItem> propItems = engine.getSuggestions(emptyProps, emptyProps.length());
        assertFalse(propItems.isEmpty());
        assertFalse("First property on empty prefix must not be vendor-prefixed: " + propItems.get(0).getLabel(),
                propItems.get(0).getLabel().startsWith("-"));

        String clipPrefix = ".a { clip";
        List<CompletionItem> clipItems = engine.getSuggestions(clipPrefix, clipPrefix.length());
        int clipPathIdx = -1;
        int clipIdx = -1;
        for (int i = 0; i < clipItems.size(); i++) {
            String lbl = clipItems.get(i).getLabel();
            if ("clip-path".equals(lbl)) clipPathIdx = i;
            if ("clip".equals(lbl)) clipIdx = i;
        }
        assertTrue("Expected both clip-path and clip", clipPathIdx >= 0 && clipIdx >= 0);
        assertTrue("Standard clip-path must rank ahead of deprecated clip", clipPathIdx < clipIdx);
        assertTrue("Deprecated clip must include @deprecated in doc",
                clipItems.get(clipIdx).getDocumentation().contains("@deprecated"));

        // Standard pseudos rank ahead of vendor/deprecated pseudos
        String pseudoText = "a:h";
        List<CompletionItem> pseudoItems = engine.getSuggestions(pseudoText, pseudoText.length());
        assertFalse(pseudoItems.isEmpty());
        assertTrue("First pseudo for 'a:h' should be standard",
                !pseudoItems.get(0).getLabel().startsWith(":-"));
    }

    @Test
    public void unifiedHoverAndMultiByteUtf8Safety() {
        // Unknown symbol returns null (no fabricated stub)
        assertNull(CssDocumentationProvider.getPropertyMarkdown("not-a-real-css-prop"));

        String css = ""
                + "@layer base;\n"
                + "@property --x { inherits: true; }\n"
                + "@font-face { font-display: swap; }\n"
                + "a::before { content: \"→ ★ 🚀\"; }\n"
                + ".box:has(p) { display: flex; text-wrap: balance; color: rebeccapurple; "
                + "border: 1px solid CanvasText; width: 100dvh; background: oklch(0.7 0.15 200); clip: auto; }\n"
                + ".btn { top: anchor(--tip bottom); overflow: revert-layer; }\n";
        TextSnapshot snap = new TextSnapshot("/test.css", 1, "css", css);

        // Compare CssHoverProvider and CssLspServer.hover across representative tokens
        assertHoverMatches(snap, css, "@layer", "@layer", "cascade layer");
        assertHoverMatches(snap, css, "@property", "@property", "custom property");
        assertHoverMatches(snap, css, "inherits", "inherits", "@property descriptor");
        assertHoverMatches(snap, css, "font-display", "font-display", "@font-face descriptor");
        assertHoverMatches(snap, css, ":has", ":has", "relational");
        assertHoverMatches(snap, css, "::before", "::before", "first child");
        assertHoverMatches(snap, css, "text-wrap", "text-wrap", "developer.mozilla.org");
        assertHoverMatches(snap, css, "balance", "balance", "Balances line lengths");
        assertHoverMatches(snap, css, "rebeccapurple", "rebeccapurple", "#663399");
        assertHoverMatches(snap, css, "CanvasText", "CanvasText", "CSS Color 4 system color");
        assertHoverMatches(snap, css, "dvh", "dvh", "viewport unit");
        assertHoverMatches(snap, css, "oklch", "oklch", "Oklch");
        assertHoverMatches(snap, css, "anchor(", "anchor", "anchor element");
        assertHoverMatches(snap, css, "revert-layer", "revert-layer", "cascade layer");

        // Deprecated property shows @deprecated
        Hover clipHover = assertHoverMatches(snap, css, "clip:", "clip", "@deprecated");
        assertTrue(clipHover.getMarkdownContent().contains("developer.mozilla.org"));
    }

    private Hover assertHoverMatches(TextSnapshot snap, String css, String needle, String expectedTerm, String expectedBody) {
        int idx = css.indexOf(needle);
        assertTrue("Needle not found in CSS fixture: " + needle, idx >= 0);
        int probeOffset = idx + (needle.startsWith(":") ? 2 : Math.min(2, needle.length() - 1));
        LspPosition pos = snap.toPosition(probeOffset);
        Hover providerHover = hoverProvider.provideHover(snap, pos, null);
        Hover lspHover = lspServer.hover(snap, pos);

        assertNotNull("CssHoverProvider returned null for " + needle, providerHover);
        assertNotNull("CssLspServer.hover returned null for " + needle, lspHover);
        assertEquals("Hover mismatch between provider and LSP server for " + needle,
                providerHover.getMarkdownContent(), lspHover.getMarkdownContent());
        assertTrue("Hover missing '" + expectedTerm + "' for " + needle + ": " + providerHover.getMarkdownContent(),
                providerHover.getMarkdownContent().toLowerCase().contains(expectedTerm.toLowerCase()));
        assertTrue("Hover missing '" + expectedBody + "' for " + needle + ": " + providerHover.getMarkdownContent(),
                providerHover.getMarkdownContent().toLowerCase().contains(expectedBody.toLowerCase()));
        return providerHover;
    }
}
