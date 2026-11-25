package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Real-user simulated IntelliSense and autocompletion tests.
 * Validates:
 * 1. Code completions & parameter suggestions
 * 2. Variable / Function / Method / Scope boundaries
 * 3. Dot completions on Objects, Arrays, Primitives, and Chained calls
 * 4. 'this' and 'super' resolution in Classes and Object literals
 */
public class RealUserIntelliSenseTest extends BaseJsAstTest {

    private List<String> getLabels(List<CompletionItem> items) {
        List<String> labels = new ArrayList<>();
        if (items != null) {
            for (CompletionItem item : items) {
                labels.add(item.getLabel());
            }
        }
        return labels;
    }

    // =========================================================================
    // SECTION 1: Code completions & Parameter / Local Symbol suggestions
    // =========================================================================

    @Test
    public void testFunctionParametersAvailableInsideFunction() {
        String code = "function calculateTotal(price, taxRate) {\n    p\n}";
        int offset = code.indexOf("\n    p") + "\n    p".length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected parameter 'price' to be suggested inside calculateTotal body. Suggestions: " + labels,
                labels.contains("price"));
    }

    @Test
    public void testFunctionSecondParameterAvailable() {
        String code = "function calculateTotal(price, taxRate) {\n    tax\n}";
        int offset = code.indexOf("\n    tax") + "\n    tax".length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected parameter 'taxRate' to be suggested inside calculateTotal body. Suggestions: " + labels,
                labels.contains("taxRate"));
    }

    @Test
    public void testArrowFunctionParameterAvailable() {
        String code = "const names = ['Alice', 'Bob'];\nnames.forEach(person => {\n    per\n});";
        int offset = code.indexOf("\n    per") + "\n    per".length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected arrow function parameter 'person' in suggestions. Suggestions: " + labels,
                labels.contains("person"));
    }

    // =========================================================================
    // SECTION 2: Variable / Function / Method / Scope
    // =========================================================================

    @Test
    public void testBlockScopeVariableNotLeakedOutsideBlock() {
        String code = "function testScope() {\n" +
                "    if (true) {\n" +
                "        const innerSecret = 42;\n" +
                "    }\n" +
                "    inn\n" +
                "}";
        int offset = code.indexOf("\n    inn") + "\n    inn".length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertFalse("Block-scoped 'innerSecret' should NOT be suggested outside its if-block. Suggestions: " + labels,
                labels.contains("innerSecret"));
    }

    @Test
    public void testForOfLoopVariableVisibleInsideLoopOnly() {
        String code = "const items = [1, 2, 3];\n" +
                "for (const singleItem of items) {\n" +
                "    sing\n" +
                "}\n" +
                "sing";
        int insideOffset = code.indexOf("\n    sing") + "\n    sing".length();
        List<String> insideLabels = getLabels(getCompletions(code, insideOffset));
        assertTrue("Loop variable 'singleItem' must be visible inside loop body. Inside: " + insideLabels,
                insideLabels.contains("singleItem"));

        int outsideOffset = code.lastIndexOf("sing") + 4;
        List<String> outsideLabels = getLabels(getCompletions(code, outsideOffset));
        assertFalse("Loop variable 'singleItem' must NOT be visible outside loop body. Outside: " + outsideLabels,
                outsideLabels.contains("singleItem"));
    }

    @Test
    public void testDestructuredVariableInScope() {
        String code = "const { width, height } = getDimensions();\nwid";
        int offset = code.length();
        List<String> labels = getLabels(getCompletions(code, offset));

        assertTrue("Destructured variable 'width' should be in scope. Labels: " + labels,
                labels.contains("width"));
    }

    // =========================================================================
    // SECTION 3: Dot completions (Objects, Arrays, Primitives, Chaining)
    // =========================================================================

    @Test
    public void testObjectLiteralDotCompletions() {
        String code = "const user = {\n" +
                "    id: 101,\n" +
                "    name: 'Alex',\n" +
                "    greet() { return 'Hi'; }\n" +
                "};\n" +
                "user.";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'id' in user. completions: " + labels, labels.contains("id"));
        assertTrue("Expected 'name' in user. completions: " + labels, labels.contains("name"));
        assertTrue("Expected 'greet' in user. completions: " + labels, labels.contains("greet"));
    }

    @Test
    public void testNestedObjectLiteralDotCompletions() {
        String code = "const config = {\n" +
                "    server: {\n" +
                "        host: 'localhost',\n" +
                "        port: 8080\n" +
                "    }\n" +
                "};\n" +
                "config.server.";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'host' in config.server. completions: " + labels, labels.contains("host"));
        assertTrue("Expected 'port' in config.server. completions: " + labels, labels.contains("port"));
    }

    @Test
    public void testArrayLiteralDotCompletions() {
        String code = "const numbers = [1, 2, 3];\nnumbers.";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'map' in Array completions: " + labels, labels.contains("map"));
        assertTrue("Expected 'filter' in Array completions: " + labels, labels.contains("filter"));
        assertTrue("Expected 'length' in Array completions: " + labels, labels.contains("length"));
        assertTrue("Expected 'push' in Array completions: " + labels, labels.contains("push"));
    }

    @Test
    public void testChainedArrayMethodsDotCompletion() {
        String code = "const list = [1, 2, 3];\nlist.map(x => x * 2).";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Chained array call should suggest Array methods (e.g. filter): " + labels,
                labels.contains("filter"));
        assertTrue("Chained array call should suggest Array length: " + labels,
                labels.contains("length"));
    }

    @Test
    public void testStringPrimitiveDotCompletions() {
        String code = "const title = 'VCode IDE';\ntitle.";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'toUpperCase' on string: " + labels, labels.contains("toUpperCase"));
        assertTrue("Expected 'split' on string: " + labels, labels.contains("split"));
        assertTrue("Expected 'length' on string: " + labels, labels.contains("length"));
    }

    // =========================================================================
    // SECTION 4: 'this' and 'super' in Classes & Object literals
    // =========================================================================

    @Test
    public void testThisInClassMethods() {
        String code = "class Task {\n" +
                "    constructor(title) {\n" +
                "        this.title = title;\n" +
                "        this.completed = false;\n" +
                "    }\n" +
                "    markDone() {\n" +
                "        this.\n" +
                "    }\n" +
                "}";
        int offset = code.indexOf("this.\n") + "this.".length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'title' in this. completions inside class: " + labels, labels.contains("title"));
        assertTrue("Expected 'completed' in this. completions inside class: " + labels, labels.contains("completed"));
        assertTrue("Expected 'markDone' in this. completions inside class: " + labels, labels.contains("markDone"));
    }

    @Test
    public void testThisInObjectLiteralMethod() {
        String code = "const counter = {\n" +
                "    count: 0,\n" +
                "    increment() {\n" +
                "        this.\n" +
                "    }\n" +
                "};";
        int offset = code.indexOf("this.\n") + "this.".length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'count' in this. inside object literal: " + labels, labels.contains("count"));
        assertTrue("Expected 'increment' in this. inside object literal: " + labels, labels.contains("increment"));
    }

    @Test
    public void testSuperInDerivedClass() {
        String code = "class Shape {\n" +
                "    draw() {}\n" +
                "    getArea() {}\n" +
                "}\n" +
                "class Circle extends Shape {\n" +
                "    draw() {\n" +
                "        super.\n" +
                "    }\n" +
                "}";
        int offset = code.indexOf("super.\n") + "super.".length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'draw' in super. completions: " + labels, labels.contains("draw"));
        assertTrue("Expected 'getArea' in super. completions: " + labels, labels.contains("getArea"));
    }

    @Test
    public void testClassInstanceCompletions() {
        String code = "class Animal {\n" +
                "    eat() {}\n" +
                "}\n" +
                "class Cat extends Animal {\n" +
                "    meow() {}\n" +
                "}\n" +
                "const myCat = new Cat();\n" +
                "myCat.";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected 'meow' on Cat instance: " + labels, labels.contains("meow"));
        assertTrue("Expected inherited 'eat' on Cat instance: " + labels, labels.contains("eat"));
    }

    // =========================================================================
    // SECTION 5: User reported live scenarios (Inference without semicolons & ASI)
    // =========================================================================

    @Test
    public void testStringMemberCompletionsForDeclaredVariable() {
        String code = "const name = \"Adeel\";\nname.";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected string members for 'name.' but got: " + labels,
                labels.contains("toLowerCase") || labels.contains("toUpperCase") || labels.contains("slice"));
    }

    @Test
    public void testNumberMemberCompletionsWithoutSemicolon() {
        String code = "const age = 22\nage.";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected number members for 'age.' without semicolon: " + labels,
                labels.contains("toFixed") || labels.contains("toString") || labels.contains("valueOf"));
    }

    @Test
    public void testVariableCompletionWithoutSemicolon() {
        String code = "const age = 22\na";
        int offset = code.length();
        List<CompletionItem> suggestions = getCompletions(code, offset);
        List<String> labels = getLabels(suggestions);

        assertTrue("Expected variable 'age' in completions when typing 'a' on newline without semicolon: " + labels,
                labels.contains("age"));
    }

    @Test
    public void testAutoImportExcludesCurrentFile() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);
        File currentAppFile = new File("app.js");
        engine.setCurrentFile(currentAppFile);

        // In empty file, typing 'na' must not suggest 'name' as auto-import from app.js
        String code = "na";
        List<CompletionItem> suggestions = engine.getSuggestions(code, code.length());
        List<String> labels = getLabels(suggestions);

        for (CompletionItem item : suggestions) {
            if ("name".equals(item.getLabel()) && item.getDetail() != null && item.getDetail().contains("Auto-import")) {
                assertFalse("Auto-import for active file 'app.js' must never be offered: " + item.getDetail(),
                        item.getDetail().contains("app.js"));
            }
        }
    }
}

