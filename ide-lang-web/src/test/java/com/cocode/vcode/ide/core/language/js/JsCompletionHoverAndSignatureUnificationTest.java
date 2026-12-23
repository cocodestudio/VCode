package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.UndeclaredVariableRule;
import com.cocode.vcode.ide.core.language.ts.TsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end pure-JVM tests verifying JS completion, hover, signature safety,
 * ES2022-2026 chained return inference, deprecation ranking, diagnostics, and
 * TypeScript inheritance across the unified JsSpecification pipeline.
 */
public class JsCompletionHoverAndSignatureUnificationTest {

    private JsAutoCompleteEngine jsEngine;
    private TsAutoCompleteEngine tsEngine;
    private JsLspServer lspServer;

    @Before
    public void setUp() {
        StaticCompletionLoader.getJsSpecification();
        JsStandardLibrary.ensureLoaded();
        jsEngine = new JsAutoCompleteEngine();
        tsEngine = new TsAutoCompleteEngine();
        lspServer = new JsLspServer();
    }

    @Test
    public void propertiesNeverExposeCallableSignaturesAndReceiverLookupIsScoped() {
        assertNull(JsStandardLibrary.getBuiltinSignature("document.body", null));
        assertNull(JsStandardLibrary.getBuiltinSignature("Math.PI", null));
        assertNull(JsStandardLibrary.getBuiltinSignature("Symbol.dispose", null));
        assertNull(JsStandardLibrary.getBuiltinSignature("arr.length", "@ARRAY"));

        JsStandardLibrary.SignatureInfo arrAt = JsStandardLibrary.getBuiltinSignature("x.at", "@ARRAY");
        JsStandardLibrary.SignatureInfo strAt = JsStandardLibrary.getBuiltinSignature("x.at", "@STRING");
        assertNotNull(arrAt);
        assertNotNull(strAt);

        assertNotNull(JsStandardLibrary.getBuiltinSignature("u.get", "@URLSEARCHPARAMS"));
        assertNotNull(JsStandardLibrary.getBuiltinSignature("h.get", "@HEADERS"));
        assertNotNull(JsStandardLibrary.getBuiltinSignature("s.throwIfAborted", "@ABORT_SIGNAL"));
        assertNotNull(JsStandardLibrary.getBuiltinSignature("it.take", "@ITERATOR"));
        assertNotNull(JsStandardLibrary.getBuiltinSignature("b.text", "@BLOB"));
    }

    @Test
    public void modernStaticAndChainedCompletionsResolveEndToEnd() {
        assertHasLabel(jsEngine.getSuggestions("Promise.", 8), "try");
        assertHasLabel(jsEngine.getSuggestions("Promise.", 8), "withResolvers");
        assertHasLabel(jsEngine.getSuggestions("Array.", 6), "fromAsync");
        assertHasLabel(jsEngine.getSuggestions("Object.", 7), "getOwnPropertyDescriptor");
        assertHasLabel(jsEngine.getSuggestions("Object.", 7), "groupBy");
        assertHasLabel(jsEngine.getSuggestions("RegExp.", 7), "escape");
        assertHasLabel(jsEngine.getSuggestions("Math.", 5), "f16round");
        assertHasLabel(jsEngine.getSuggestions("Math.", 5), "PI");
        assertHasLabel(jsEngine.getSuggestions("URL.", 4), "parse");
        assertHasLabel(jsEngine.getSuggestions("URL.", 4), "canParse");
        assertHasLabel(jsEngine.getSuggestions("AbortSignal.", 12), "timeout");
        assertHasLabel(jsEngine.getSuggestions("AbortSignal.", 12), "any");
        assertHasLabel(jsEngine.getSuggestions("AbortSignal.", 12), "abort");
        assertHasLabel(jsEngine.getSuggestions("Symbol.", 7), "dispose");
        assertHasLabel(jsEngine.getSuggestions("Symbol.", 7), "asyncDispose");
        assertHasLabel(jsEngine.getSuggestions("Intl.", 5), "DurationFormat");
        assertHasLabel(jsEngine.getSuggestions("Intl.", 5), "supportedValuesOf");
        assertHasLabel(jsEngine.getSuggestions("Error.", 6), "isError");

        // Chained Iterator helpers -> @ITERATOR -> .toArray() -> @ARRAY
        String iterCode = "Iterator.from([1, 2, 3]).filter(x => x > 1).";
        List<CompletionItem> iterItems = jsEngine.getSuggestions(iterCode, iterCode.length());
        assertHasLabel(iterItems, "map");
        assertHasLabel(iterItems, "take");
        assertHasLabel(iterItems, "drop");
        assertHasLabel(iterItems, "toArray");

        String iterArrCode = "Iterator.from([1, 2, 3]).filter(x => x > 1).toArray().";
        List<CompletionItem> iterArrItems = jsEngine.getSuggestions(iterArrCode, iterArrCode.length());
        assertHasLabel(iterArrItems, "toSorted");
        assertHasLabel(iterArrItems, "at");
        CompletionItem arrLen = findLabel(iterArrItems, "length");
        assertNotNull(arrLen);
        assertFalse("array.length must not insert ()", arrLen.getEffectiveInsertText().contains("("));

        // AbortSignal chains
        String abortCode = "AbortSignal.timeout(1000).";
        List<CompletionItem> abortItems = jsEngine.getSuggestions(abortCode, abortCode.length());
        assertHasLabel(abortItems, "aborted");
        assertHasLabel(abortItems, "reason");
        assertHasLabel(abortItems, "throwIfAborted");
        assertFalse("aborted must not insert ()", findLabel(abortItems, "aborted").getEffectiveInsertText().contains("("));

        String ctrlCode = "new AbortController().signal.";
        assertHasLabel(jsEngine.getSuggestions(ctrlCode, ctrlCode.length()), "throwIfAborted");

        // ES2025 Set chain
        String setCode = "new Set([1]).union(new Set([2])).";
        List<CompletionItem> setItems = jsEngine.getSuggestions(setCode, setCode.length());
        assertHasLabel(setItems, "intersection");
        assertHasLabel(setItems, "difference");
        assertHasLabel(setItems, "isDisjointFrom");

        // Promise.try & Array.fromAsync chains
        String pTry = "Promise.try(() => 1).";
        assertHasLabel(jsEngine.getSuggestions(pTry, pTry.length()), "then");
        assertHasLabel(jsEngine.getSuggestions(pTry, pTry.length()), "finally");

        String fromAsync = "Array.fromAsync([]).";
        assertHasLabel(jsEngine.getSuggestions(fromAsync, fromAsync.length()), "then");
    }

    @Test
    public void barePropertiesDoNotInsertParentheses() {
        assertBareInsert(jsEngine.getSuggestions("Math.", 5), "PI");
        assertBareInsert(jsEngine.getSuggestions("Symbol.", 7), "dispose");
        assertBareInsert(jsEngine.getSuggestions("document.", 9), "fonts");
        assertBareInsert(jsEngine.getSuggestions("document.", 9), "adoptedStyleSheets");

        String respCode = "fetch('/x').then(r => r.";
        assertBareInsert(jsEngine.getSuggestions(respCode, respCode.length()), "body");

        String elPop = "document.querySelector('div').pop";
        assertBareInsert(jsEngine.getSuggestions(elPop, elPop.length()), "popover");
        String elInert = "document.querySelector('div').ine";
        assertBareInsert(jsEngine.getSuggestions(elInert, elInert.length()), "inert");
        String elShadow = "document.querySelector('div').sha";
        assertBareInsert(jsEngine.getSuggestions(elShadow, elShadow.length()), "shadowRoot");
    }

    @Test
    public void deprecatedApisAreDemotedAndAnnotated() {
        List<CompletionItem> docItems = jsEngine.getSuggestions("document.wri", 12);
        CompletionItem write = findLabel(docItems, "write");
        assertNotNull("document.write completion expected", write);
        assertEquals(-1000, write.getProximityBoost());
        assertTrue(write.getDocumentation().contains("@deprecated"));

        List<CompletionItem> execItems = jsEngine.getSuggestions("document.exec", 13);
        CompletionItem exec = findLabel(execItems, "execCommand");
        assertNotNull("document.execCommand completion expected", exec);
        assertEquals(-1000, exec.getProximityBoost());
        assertTrue(exec.getDocumentation().contains("@deprecated"));

        // Verify deprecated globals flag and hover documentation contract
        assertTrue(JsStandardLibrary.isDeprecatedGlobal("escape"));
        assertTrue(JsStandardLibrary.isDeprecatedGlobal("unescape"));
        assertTrue(StaticCompletionLoader.getJsSpecification().isDeprecatedGlobal("escape"));
        assertTrue(StaticCompletionLoader.getJsSpecification().isDeprecatedGlobal("unescape"));
    }

    @Test
    public void hoverResolvesPropertiesModernApisAndSingleDeprecatedTag() {
        String[] propChecks = {
                JsDocumentationProvider.resolveMemberDoc("document", "body", "javascript"),
                JsDocumentationProvider.resolveMemberDoc("document", "fonts", "javascript"),
                JsDocumentationProvider.resolveMemberDoc("Math", "PI", "javascript"),
                JsDocumentationProvider.resolveMemberDoc("Symbol", "dispose", "javascript"),
                JsDocumentationProvider.resolveMemberDoc("window", "location", "javascript")
        };
        for (String doc : propChecks) {
            assertNotNull("Property hover doc must not be null", doc);
            assertFalse("Property hover doc must not be empty", doc.trim().isEmpty());
        }

        assertNotNull(JsDocumentationProvider.resolveMemberDoc("Promise", "try", "javascript"));
        assertNotNull(JsDocumentationProvider.resolveMemberDoc("Array", "fromAsync", "javascript"));
        assertNotNull(JsDocumentationProvider.resolveMemberDoc("RegExp", "escape", "javascript"));
        assertNotNull(JsDocumentationProvider.resolveMemberDoc("URL", "parse", "javascript"));
        assertNotNull(JsDocumentationProvider.resolveIdentifierDoc("Iterator", "javascript"));
        assertNotNull(JsDocumentationProvider.resolveIdentifierDoc("using", "javascript"));

        for (String depDoc : Arrays.asList(
                JsDocumentationProvider.resolveIdentifierDoc("escape", "javascript"),
                JsDocumentationProvider.resolveIdentifierDoc("unescape", "javascript"),
                JsDocumentationProvider.resolveMemberDoc("document", "write", "javascript"),
                JsDocumentationProvider.resolveMemberDoc("document", "execCommand", "javascript"))) {
            assertNotNull(depDoc);
            assertEquals("Expected exactly one @deprecated marker in: " + depDoc,
                    1, countOccurrences(depDoc, "@deprecated"));
        }

        // End-to-end JsLspServer.hover check on document.body
        String src = "document.body";
        TextSnapshot snap = new TextSnapshot("test.js", 1, "javascript", src);
        Hover hover = lspServer.hover(snap, new LspPosition(0, 10));
        assertNotNull("Hover on document.body must return docs", hover);
        assertNotNull(hover.contents);
        assertTrue(hover.contents.value.contains("body") || hover.contents.value.contains("<body>"));
    }

    @Test
    public void diagnosticsAndTypeScriptInheritModernGlobals() {
        List<String> modernGlobals = Arrays.asList(
                "Iterator", "Temporal", "Float16Array", "SuppressedError",
                "URLPattern", "CookieStore", "ToggleEvent", "CompressionStream", "reportError"
        );
        for (String g : modernGlobals) {
            assertTrue("Expected known global: " + g,
                    UndeclaredVariableRule.isKnownGlobalOrWorkspaceSymbol(null, null, g));
        }

        assertHasLabel(tsEngine.getSuggestions("Promise.", 8), "try");
        assertHasLabel(tsEngine.getSuggestions("AbortSignal.", 12), "timeout");
        assertHasLabel(tsEngine.getSuggestions("Iterator.", 9), "from");
    }

    private static CompletionItem findLabel(List<CompletionItem> items, String label) {
        if (items == null) return null;
        for (CompletionItem ci : items) {
            if (label.equals(ci.getLabel())) return ci;
        }
        return null;
    }

    private static void assertHasLabel(List<CompletionItem> items, String label) {
        assertNotNull("Expected completion label '" + label + "' in " + items, findLabel(items, label));
    }

    private static void assertBareInsert(List<CompletionItem> items, String label) {
        CompletionItem ci = findLabel(items, label);
        assertNotNull("Expected property label '" + label + "'", ci);
        assertFalse("Property '" + label + "' must not insert (): " + ci.getEffectiveInsertText(),
                ci.getEffectiveInsertText().contains("("));
    }

    private static int countOccurrences(String text, String token) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(token, idx)) >= 0) {
            count++;
            idx += token.length();
        }
        return count;
    }
}
