package com.cocode.vcode.ide.core.language.ts;

import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.language.css.CssAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.html.HtmlEmbeddedCompletionRouter;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsContextScanner;
import com.cocode.vcode.ide.core.language.js.JsDocumentationProvider;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.lsp.servers.TsLspServer;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end pure-JVM tests verifying TypeScript type-position completion, tier ranking,
 * utility snippet templates, comment/triple-slash directives, hover documentation,
 * non-leakage into plain JavaScript, and embedded HTML script state isolation.
 */
public class TsCompletionAndHoverUnificationTest {

    private TsAutoCompleteEngine tsEngine;
    private TsLspServer tsLspServer;
    private JsLspServer jsLspServer;

    @Before
    public void setUp() {
        StaticCompletionLoader.getTsSpecification();
        StaticCompletionLoader.getJsSpecification();
        tsEngine = new TsAutoCompleteEngine();
        tsLspServer = new TsLspServer();
        jsLspServer = new JsLspServer();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @Test
    public void typeAnnotationRankingPrioritizesDocumentSymbolsOverUtilitiesAndBuiltins() {
        String code = "interface Person { id: number; }\nlet x: P";
        List<CompletionItem> items = tsEngine.getSuggestions(code, code.length());

        int personIdx = indexOfLabel(items, "Person");
        int partialIdx = indexOfLabel(items, "Partial");
        int promiseIdx = indexOfLabel(items, "Promise");

        assertTrue("Expected Person in type completions", personIdx >= 0);
        assertTrue("Expected Partial in type completions", partialIdx >= 0);
        assertTrue("Expected Promise in type completions", promiseIdx >= 0);
        assertTrue("Document symbol Person must rank ahead of utility Partial", personIdx < partialIdx);
        assertTrue("Utility Partial must rank ahead of builtin Promise", partialIdx < promiseIdx);
    }

    @Test
    public void utilityTypeCompletionsIncludeSnippetTemplatesAndHandbookDocs() {
        assertUtilitySnippet("let x: Aw", "Awaited", "Awaited<${1:Type}>");
        assertUtilitySnippet("let x: NoI", "NoInfer", "NoInfer<${1:Type}>");
        assertUtilitySnippet("let x: Rec", "Record", "Record<${1:Keys}, ${2:Type}>");
    }

    @Test
    public void modernTypeIntroducersTriggerTypePositionAndRuntimeTypeofStaysRuntime() {
        assertTrue(JsContextScanner.isTypeAnnotationPosition("const cfg = {} satisfies ", 25, ""));
        assertTrue(JsContextScanner.isTypeAnnotationPosition("type K = keyof ", 15, ""));
        assertTrue(JsContextScanner.isTypeAnnotationPosition("type U<T> = T extends Array<infer ", 34, ""));
        assertTrue(JsContextScanner.isTypeAnnotationPosition("function ok(v: unknown): asserts v is ", 38, ""));
        assertTrue(JsContextScanner.isTypeAnnotationPosition("let arr: readonly ", 18, ""));
        assertTrue(JsContextScanner.isTypeAnnotationPosition("const x: typeof ", 16, ""));
        assertTrue(JsContextScanner.isTypeAnnotationPosition("type T = typeof ", 16, ""));

        assertFalse("if (typeof x === 'string') must stay runtime",
                JsContextScanner.isTypeAnnotationPosition("if (typeof ", 11, ""));
        assertFalse("const t = typeof x must stay runtime",
                JsContextScanner.isTypeAnnotationPosition("const t = typeof ", 17, ""));
        assertFalse("return typeof x must stay runtime",
                JsContextScanner.isTypeAnnotationPosition("return typeof ", 14, ""));
    }

    @Test
    public void scopeKeywordsRankProperlyAndInterfacePropertyUsesTextMatePlaceholder() {
        for (String[] pair : new String[][]{
                {"inter", "interface"},
                {"satis", "satisfies"},
                {"overr", "override"},
                {"readon", "readonly"}
        }) {
            List<CompletionItem> items = tsEngine.getSuggestions(pair[0], pair[0].length());
            int idx = indexOfLabel(items, pair[1]);
            assertTrue("Expected " + pair[1] + " for prefix " + pair[0], idx >= 0);
            CompletionItem item = items.get(idx);
            assertTrue(pair[1] + " must rank near the top (index=" + idx + ")", idx < 5);
            assertTrue(pair[1] + " sortScore must exceed 100", item.getSortScore() > 100);
            assertNotNull(pair[1] + " must carry documentation", item.getDocumentation());
            assertFalse(pair[1] + " documentation must not be empty", item.getDocumentation().isEmpty());
        }

        String code = "interface User { name: string; age: number; }\nconst u: User = {  };";
        int cursor = code.indexOf("{  }") + 2;
        List<CompletionItem> props = tsEngine.getSuggestions(code, cursor);
        CompletionItem nameProp = findLabel(props, "name");
        assertNotNull("Expected interface property 'name'", nameProp);
        assertEquals("name: $0", nameProp.getEffectiveInsertText());
        assertTrue(nameProp.isSnippet());
        assertFalse("Legacy pipe cursor marker must not appear", nameProp.getEffectiveInsertText().contains("|"));
    }

    @Test
    public void commentAndTripleSlashDirectivesCompleteCleanlyWithoutCommentNoise() {
        String atCode = "// @";
        List<CompletionItem> atItems = tsEngine.getSuggestions(atCode, atCode.length());
        assertTrue(atItems.size() == 4);
        int expectErrIdx = indexOfLabel(atItems, "@ts-expect-error");
        int ignoreIdx = indexOfLabel(atItems, "@ts-ignore");
        assertTrue(expectErrIdx >= 0 && ignoreIdx >= 0);
        assertTrue("@ts-expect-error must rank ahead of @ts-ignore", expectErrIdx < ignoreIdx);
        assertEquals(1, atItems.get(expectErrIdx).getReplaceLength());
        assertEquals(InsertTextFormat.SNIPPET, atItems.get(expectErrIdx).insertTextFormat);

        String expCode = "// @ts-exp";
        List<CompletionItem> expItems = tsEngine.getSuggestions(expCode, expCode.length());
        CompletionItem expItem = findLabel(expItems, "@ts-expect-error");
        assertNotNull(expItem);
        assertEquals(7, expItem.getReplaceLength());

        String refCode = "/// <ref";
        List<CompletionItem> refItems = tsEngine.getSuggestions(refCode, refCode.length());
        assertEquals(4, refItems.size());
        assertEquals(8, refItems.get(0).getReplaceLength());
        assertEquals(0, refItems.get(0).getReplaceAfterLength());

        String autoClosedRef = "/// <ref>";
        List<CompletionItem> closedItems = tsEngine.getSuggestions(autoClosedRef, autoClosedRef.length() - 1);
        assertEquals(4, closedItems.size());
        assertEquals(8, closedItems.get(0).getReplaceLength());
        assertEquals(1, closedItems.get(0).getReplaceAfterLength());

        assertTrue(tsEngine.getSuggestions("// hello world", 14).isEmpty());
        assertTrue(tsEngine.getSuggestions("// TODO: check", 14).isEmpty());
    }

    @Test
    public void hoverReturnsDocsForTsSymbolsAndDirectivesAndNeverLeaksIntoPlainJs() {
        for (String symbol : Arrays.asList(
                "accessor", "asserts", "unique", "out", "satisfies", "override", "namespace",
                "string", "number", "boolean", "object", "symbol", "bigint", "unknown", "never",
                "Awaited", "NoInfer", "Partial", "Exclude", "Uppercase",
                "ReadonlyArray", "Disposable", "ClassDecoratorContext")) {
            Hover hover = hoverAt("file:///test.ts", "typescript", symbol, 0);
            assertNotNull("Expected hover for TS symbol: " + symbol, hover);
            assertNotNull(hover.contents);
            String val = hover.contents.value;
            assertTrue("Hover for " + symbol + " must link to docs: " + val, val.contains("https://"));
            assertFalse("Hover for " + symbol + " must not be mislabeled JavaScript Keyword",
                    val.contains("JavaScript Keyword"));
        }

        Hover expectErrHover = hoverAt("file:///d.ts", "typescript", "// @ts-expect-error", 6);
        assertNotNull(expectErrHover);
        assertTrue(expectErrHover.contents.value.contains("@ts-expect-error"));

        Hover ignoreHover = hoverAt("file:///d.ts", "typescript", "// @ts-ignore", 6);
        assertNotNull(ignoreHover);
        assertTrue("Hover on @ts-ignore should prefer @ts-expect-error",
                ignoreHover.contents.value.contains("@ts-expect-error"));

        Hover typesRefHover = hoverAt("file:///d.ts", "typescript", "/// <reference types=\"node\" />", 10);
        assertNotNull(typesRefHover);
        assertTrue(typesRefHover.contents.value.contains("types"));

        Hover libRefHover = hoverAt("file:///d.ts", "typescript", "/// <reference lib=\"es2022\" />", 10);
        assertNotNull(libRefHover);
        assertTrue(libRefHover.contents.value.contains("lib"));

        assertNull("Plain comment hover must return null",
                hoverAt("file:///d.ts", "typescript", "// just a note", 5));

        // Zero TS leakage into plain JavaScript
        assertNull(JsDocumentationProvider.resolveKeywordDoc("interface", "javascript"));
        assertNull(JsDocumentationProvider.resolveIdentifierDoc("Partial", "javascript"));
        assertNull(jsLspServer.hover(new TextSnapshot("file:///plain.js", 1, "javascript", "satisfies"), new LspPosition(0, 2)));
        assertNull(jsLspServer.hover(new TextSnapshot("file:///plain.js", 1, "javascript", "Partial"), new LspPosition(0, 2)));

        assertNotNull(JsDocumentationProvider.resolveKeywordDoc("using", "javascript"));
        assertNotNull(JsDocumentationProvider.resolveKeywordDoc("as", "javascript"));
    }

    @Test
    public void htmlEmbeddedRouterResetsTsEngineStateAcrossFileSwitches() {
        HtmlEmbeddedCompletionRouter router = new HtmlEmbeddedCompletionRouter(
                new CssAutoCompleteEngine(), new JsAutoCompleteEngine());

        String pageA = "<html><body><div id=\"alphaOnlyId\"></div><script lang=\"ts\">\nconst a = 1;\n</script></body></html>";
        router.setCurrentFile(new File("pageA.html"));
        int cursorA = pageA.indexOf("const a") + 7;
        router.tryEmbeddedRegionCompletions(pageA, cursorA, "const a", null);

        String pageB = "<html><body><div id=\"betaOnlyId\"></div><script lang=\"ts\">\ndocument.getElementById(\"\");\n</script></body></html>";
        router.setCurrentFile(new File("pageB.html"));
        int cursorB = pageB.indexOf("getElementById(\"") + "getElementById(\"".length();
        List<CompletionItem> itemsB = router.tryEmbeddedRegionCompletions(pageB, cursorB, "document.getElementById(\"", null);

        assertNotNull(itemsB);
        assertTrue("Expected betaOnlyId in pageB <script lang=\"ts\">", indexOfLabel(itemsB, "betaOnlyId") >= 0);
        assertEquals("Stale alphaOnlyId from pageA must not leak into pageB", -1, indexOfLabel(itemsB, "alphaOnlyId"));
    }

    private void assertUtilitySnippet(String code, String label, String expectedSnippet) {
        List<CompletionItem> items = tsEngine.getSuggestions(code, code.length());
        CompletionItem item = findLabel(items, label);
        assertNotNull("Expected utility type " + label, item);
        assertEquals(expectedSnippet, item.getEffectiveInsertText());
        assertEquals(InsertTextFormat.SNIPPET, item.insertTextFormat);
        assertEquals("utility", item.getLabelDetails() != null ? item.getLabelDetails().description : null);
        assertTrue(item.getDocumentation().contains("https://"));
    }

    private Hover hoverAt(String uri, String langId, String text, int col) {
        return tsLspServer.hover(new TextSnapshot(uri, 1, langId, text), new LspPosition(0, col));
    }

    private static int indexOfLabel(List<CompletionItem> items, String label) {
        for (int i = 0; i < items.size(); i++) {
            if (label.equals(items.get(i).getLabel())) {
                return i;
            }
        }
        return -1;
    }

    private static CompletionItem findLabel(List<CompletionItem> items, String label) {
        int idx = indexOfLabel(items, label);
        return idx >= 0 ? items.get(idx) : null;
    }
}
