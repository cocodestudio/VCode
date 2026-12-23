package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.snippet.TextMateSnippet;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the schema invariants of {@code data/typescript.json}, {@code snippets/typescript.json},
 * {@code completion_presentation.json}, and the JS/TS deduplication boundary in {@code data/javascript.json}.
 */
public class TsCatalogAndSpecTest {

    @Before
    public void setUp() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @After
    public void tearDown() {
        StaticCompletionLoader.resetForTest();
        StaticAssetReader.resetForTest();
    }

    @Test
    public void typescriptJsonHasZeroRawPipesAndValidSections() {
        String raw = StaticAssetReader.readAsset(StaticCompletionLoader.TS_DATA_ASSET);
        assertNotNull("data/typescript.json must be readable", raw);
        assertFalse("data/typescript.json must not contain raw '|' characters", raw.contains("|"));

        TsSpecification spec = StaticCompletionLoader.getTsSpecification();
        assertFalse("TsSpecification must load non-empty", spec.isEmpty());

        assertEquals(34, spec.keywords.size());
        Set<String> kwNames = new HashSet<>();
        for (TsSpecification.KeywordEntry entry : spec.keywords) {
            assertTrue("Duplicate keyword: " + entry.name, kwNames.add(entry.name));
            assertTrue("Short description for keyword " + entry.name, entry.description.length() >= 25);
            assertTrue("Invalid docUrl for keyword " + entry.name, entry.docUrl.startsWith("https://"));
        }
        assertTrue(kwNames.containsAll(Arrays.asList(
                "satisfies", "override", "accessor", "asserts", "infer",
                "keyof", "readonly", "unique", "out", "using", "namespace", "module")));
        assertTrue("namespace should note ES module preference",
                spec.findKeyword("namespace").description.toLowerCase().contains("es module"));
        assertTrue("module should note ES module preference",
                spec.findKeyword("module").description.toLowerCase().contains("es module"));

        assertEquals(12, spec.primitiveTypes.size());
        Set<String> primNames = new HashSet<>();
        for (TsSpecification.PrimitiveTypeEntry entry : spec.primitiveTypes) {
            assertTrue("Duplicate primitive: " + entry.name, primNames.add(entry.name));
            assertTrue("Short description for primitive " + entry.name, entry.description.length() >= 25);
            assertTrue("Invalid docUrl for primitive " + entry.name, entry.docUrl.startsWith("https://"));
        }
        assertTrue(primNames.containsAll(Arrays.asList(
                "string", "number", "boolean", "any", "unknown", "void",
                "never", "object", "symbol", "bigint", "null", "undefined")));

        assertEquals(22, spec.utilityTypes.size());
        Set<String> utilNames = new HashSet<>();
        for (TsSpecification.UtilityTypeEntry entry : spec.utilityTypes) {
            assertTrue("Duplicate utility type: " + entry.name, utilNames.add(entry.name));
            assertTrue("Missing <${1:...}> snippet for " + entry.name,
                    entry.snippet.contains("<${1:") && entry.snippet.endsWith(">"));
            assertTrue("Short description for utility " + entry.name, entry.description.length() >= 25);
            assertTrue("Invalid docUrl for utility " + entry.name, entry.docUrl.startsWith("https://"));
        }
        assertTrue(utilNames.containsAll(Arrays.asList(
                "Awaited", "NoInfer", "Partial", "Required", "Readonly", "Record",
                "Pick", "Omit", "Exclude", "Extract", "NonNullable", "Parameters",
                "ConstructorParameters", "ReturnType", "InstanceType", "ThisParameterType",
                "OmitThisParameter", "ThisType", "Uppercase", "Lowercase", "Capitalize", "Uncapitalize")));

        assertTrue("Expected at least 40 builtinTypes", spec.builtinTypes.size() >= 40);
        Set<String> builtinNames = new HashSet<>();
        for (TsSpecification.BuiltinTypeEntry entry : spec.builtinTypes) {
            assertTrue("Duplicate builtinType: " + entry.name, builtinNames.add(entry.name));
            assertTrue("Short description for builtinType " + entry.name, entry.description.length() >= 25);
            assertTrue("Invalid docUrl for builtinType " + entry.name, entry.docUrl.startsWith("https://"));
        }
        assertTrue(builtinNames.containsAll(Arrays.asList(
                "Array", "Promise", "Map", "Set", "Date", "RegExp", "Function", "Error",
                "HTMLElement", "Element", "Node", "Document", "Event", "MouseEvent",
                "KeyboardEvent", "TouchEvent", "FocusEvent", "PointerEvent",
                "Response", "Request", "Headers", "FormData", "URL", "URLSearchParams",
                "ReadonlyArray", "ReadonlyMap", "ReadonlySet", "PromiseLike", "ArrayLike",
                "Iterable", "AsyncIterable", "PropertyKey", "Disposable", "AsyncDisposable",
                "ClassDecoratorContext", "ClassMethodDecoratorContext", "ClassGetterDecoratorContext",
                "ClassSetterDecoratorContext", "ClassFieldDecoratorContext", "ClassAccessorDecoratorContext")));

        assertEquals(8, spec.directives.size());
        int commentCount = 0;
        int tripleSlashCount = 0;
        Set<String> directiveNames = new HashSet<>();
        for (TsSpecification.DirectiveEntry entry : spec.directives) {
            assertTrue("Duplicate directive: " + entry.name, directiveNames.add(entry.name));
            assertTrue("Short description for directive " + entry.name, entry.description.length() >= 25);
            assertTrue("Invalid docUrl for directive " + entry.name, entry.docUrl.startsWith("https://"));
            if ("comment".equals(entry.kind)) commentCount++;
            if ("tripleSlash".equals(entry.kind)) tripleSlashCount++;
        }
        assertEquals(4, commentCount);
        assertEquals(4, tripleSlashCount);
        assertTrue("@ts-ignore must note preferring @ts-expect-error",
                spec.findDirective("@ts-ignore").description.contains("@ts-expect-error"));
    }

    @Test
    public void typescriptSnippetsAndPresentationLabelsAreComplete() throws Exception {
        List<TextMateSnippet> snippets = TextMateSnippetRegistry.getInstance().getSnippets("typescript");
        assertEquals(28, snippets.size());
        Set<String> prefixes = new HashSet<>();
        for (TextMateSnippet s : snippets) {
            assertTrue("Duplicate TS snippet prefix: " + s.getPrefix(), prefixes.add(s.getPrefix()));
        }
        assertTrue(prefixes.containsAll(Arrays.asList(
                "importType", "exportType", "satisfies", "assertGuard",
                "declareModule", "declareGlobal", "typedConst", "overrideMethod", "usingResource")));

        String presRaw = StaticAssetReader.readAsset("data/completion_presentation.json");
        assertNotNull(presRaw);
        JSONObject kindLabels = new JSONObject(presRaw).getJSONObject("kindLabels");
        assertEquals("type", kindLabels.getString("ts.primitive"));
        assertEquals("utility", kindLabels.getString("ts.utility"));
        assertEquals("directive", kindLabels.getString("ts.directive"));
        assertEquals("namespace", kindLabels.getString("ts.namespace"));
    }

    @Test
    public void javascriptJsonExcludesTsExclusiveDocsAndRetainsJsKeywords() {
        JsSpecification jsSpec = StaticCompletionLoader.getJsSpecification();
        assertNotNull(jsSpec);

        for (String tsOnly : Arrays.asList("interface", "satisfies", "keyof", "Partial", "Awaited", "unknown", "never")) {
            assertFalse("TS-exclusive doc must not live in javascript.json: " + tsOnly,
                    jsSpec.keywordDocs.containsKey(tsOnly));
        }

        for (String jsKw : Arrays.asList("as", "get", "set", "using", "void", "async", "await")) {
            assertTrue("Standard JS keyword doc must remain in javascript.json: " + jsKw,
                    jsSpec.keywordDocs.containsKey(jsKw));
        }
    }
}
