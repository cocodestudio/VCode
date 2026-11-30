package com.cocode.vcode.ide.core.autocomplete;

import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying:
 * 1. Complete removal of the name-guessing substring heuristic (e.g. status. ending in 's' falsely inferred as Array).
 * 2. Elimination of the generic Object.prototype methods fallback (hasOwnProperty, isPrototypeOf, etc.).
 * 3. Correct inversion of completion ranking where local variables and parameters outrank keywords.
 * 4. Strict keyword and snippet suppression when completing after a member access dot.
 * 5. Expansion of maximum visible suggestions limit to 35.
 */
public class RankingAndHeuristicRemovalTest {

    private JsAutoCompleteEngine engine;

    @Before
    public void setUp() {
        engine = new JsAutoCompleteEngine(null);
    }

    @Test
    public void testVariableEndingInSDoesNotSuggestArrayOrObjectMethods() {
        String code = "const status = { code: 200, message: 'OK' };\nstatus.";
        int cursor = code.length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);

        Set<String> labels = new HashSet<>();
        for (CompletionItem item : items) {
            labels.add(item.getLabel());
        }

        // Object literal members should be present
        assertTrue("Expected property 'code' from object literal", labels.contains("code"));
        assertTrue("Expected property 'message' from object literal", labels.contains("message"));

        // False Array prototype methods must NOT appear simply because 'status' ends in 's'
        assertFalse("Array method 'push' must not be suggested for status.", labels.contains("push"));
        assertFalse("Array method 'pop' must not be suggested for status.", labels.contains("pop"));
        assertFalse("Array method 'map' must not be suggested for status.", labels.contains("map"));
        assertFalse("Array method 'filter' must not be suggested for status.", labels.contains("filter"));
        assertFalse("Array method 'slice' must not be suggested for status.", labels.contains("slice"));

        // Raw Object.prototype methods must NOT be dumped
        assertFalse("Object method 'hasOwnProperty' must not be suggested", labels.contains("hasOwnProperty"));
        assertFalse("Object method 'isPrototypeOf' must not be suggested", labels.contains("isPrototypeOf"));
        assertFalse("Object method 'propertyIsEnumerable' must not be suggested", labels.contains("propertyIsEnumerable"));
    }

    @Test
    public void testUntypedReceiverReturnsCleanEmptyListInsteadOfObjectPrototype() {
        String code = "function handle(untypedParam) {\n    untypedParam.\n}";
        int cursor = code.indexOf("untypedParam.") + "untypedParam.".length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);

        Set<String> labels = new HashSet<>();
        for (CompletionItem item : items) {
            labels.add(item.getLabel());
        }

        assertFalse("hasOwnProperty must not be suggested for untyped receiver", labels.contains("hasOwnProperty"));
        assertFalse("isPrototypeOf must not be suggested for untyped receiver", labels.contains("isPrototypeOf"));
        assertFalse("push must not be suggested for untyped receiver", labels.contains("push"));
    }

    @Test
    public void testLocalVariablesAndParametersOutrankKeywords() {
        String code = "function test(index) {\n    const info = 1;\n    in\n}";
        int cursor = code.lastIndexOf("in") + 2;

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);

        List<String> labelOrder = new ArrayList<>();
        for (CompletionItem item : items) {
            labelOrder.add(item.getLabel());
        }

        int idxInfo = labelOrder.indexOf("info");
        int idxIndex = labelOrder.indexOf("index");
        int idxIn = labelOrder.indexOf("in");
        int idxInstanceof = labelOrder.indexOf("instanceof");
        int idxInterface = labelOrder.indexOf("interface");

        assertTrue("Local const 'info' must be present in completions", idxInfo >= 0);
        assertTrue("Parameter 'index' must be present in completions", idxIndex >= 0);

        // Local variable 'info' and parameter 'index' must rank strictly above keywords
        if (idxIn >= 0) {
            assertTrue("info must appear strictly above keyword 'in'", idxInfo < idxIn);
            assertTrue("index must appear strictly above keyword 'in'", idxIndex < idxIn);
        }
        if (idxInstanceof >= 0) {
            assertTrue("info must appear strictly above keyword 'instanceof'", idxInfo < idxInstanceof);
            assertTrue("index must appear strictly above keyword 'instanceof'", idxIndex < idxInstanceof);
        }
        if (idxInterface >= 0) {
            assertTrue("info must appear strictly above keyword 'interface'", idxInfo < idxInterface);
            assertTrue("index must appear strictly above keyword 'interface'", idxIndex < idxInterface);
        }
    }

    @Test
    public void testKeywordsStrictlySuppressedAfterMemberAccessDot() {
        String code = "const user = { name: 'Alice', age: 30 };\nuser.";
        int cursor = code.length();

        List<CompletionItem> items = engine.getSuggestions(code, cursor);
        assertNotNull(items);

        Set<String> labels = new HashSet<>();
        for (CompletionItem item : items) {
            labels.add(item.getLabel());
        }

        // Valid properties should appear
        assertTrue("Property 'name' should appear", labels.contains("name"));
        assertTrue("Property 'age' should appear", labels.contains("age"));

        // Language keywords must never leak into member completion
        assertFalse("Keyword 'function' must not appear after dot", labels.contains("function"));
        assertFalse("Keyword 'class' must not appear after dot", labels.contains("class"));
        assertFalse("Keyword 'import' must not appear after dot", labels.contains("import"));
        assertFalse("Keyword 'const' must not appear after dot", labels.contains("const"));
        assertFalse("Keyword 'let' must not appear after dot", labels.contains("let"));
        assertFalse("Keyword 'return' must not appear after dot", labels.contains("return"));
        assertFalse("Keyword 'if' must not appear after dot", labels.contains("if"));
    }

    @Test
    public void testMaxSuggestionsLimitExpandedTo35() {
        assertEquals("MAX_SUGGESTIONS must be expanded to 35", 35, AutoCompleteEngine.MAX_SUGGESTIONS);
    }
}

