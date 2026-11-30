package com.cocode.vcode.ide.core.snippet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.snippet.ast.ChoiceNode;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import com.cocode.vcode.ide.core.snippet.ast.PlaceholderNode;
import com.cocode.vcode.ide.core.snippet.ast.SnippetNode;
import com.cocode.vcode.ide.core.snippet.ast.TabstopNode;
import com.cocode.vcode.ide.core.snippet.ast.TextNode;
import com.cocode.vcode.ide.core.snippet.ast.VariableNode;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Unit test suite for TextMate and VS Code snippet parsing, AST construction,
 * mirror linking, and variable resolution.
 */
public class TextMateSnippetParserTest {

    @Test
    public void testLiteralTextWithoutVariables() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("function helloWorld(): void {\n  return;\n}");
        assertNotNull(snippet);
        assertEquals("function helloWorld(): void {\n  return;\n}", snippet.toPlainText());

        List<SnippetNode> roots = snippet.getRootNodes();
        // Since no $0 was specified, an implicit $0 is appended at the end
        assertTrue(roots.get(0) instanceof TextNode);
        assertEquals("function helloWorld(): void {\n  return;\n}", ((TextNode) roots.get(0)).getText());
        assertTrue(roots.get(roots.size() - 1) instanceof TabstopNode);
        assertEquals(0, ((TabstopNode) roots.get(roots.size() - 1)).getIndex());
    }

    @Test
    public void testSimpleTabstopsAndOrdering() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("first: $2, second: $1, last: $0");
        assertNotNull(snippet);
        assertEquals(Arrays.asList(1, 2, 0), snippet.getOrderedTabstops());

        TabstopNode primary1 = snippet.getPrimaryTabstop(1);
        assertNotNull(primary1);
        assertEquals(1, primary1.getIndex());

        TabstopNode primary2 = snippet.getPrimaryTabstop(2);
        assertNotNull(primary2);
        assertEquals(2, primary2.getIndex());

        TabstopNode primary0 = snippet.getPrimaryTabstop(0);
        assertNotNull(primary0);
        assertEquals(0, primary0.getIndex());

        // In plain text, tabstops contribute no characters
        assertEquals("first: , second: , last: ", snippet.toPlainText());
    }

    @Test
    public void testBracketedTabstops() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("${1} -> ${2}");
        assertEquals(Arrays.asList(1, 2, 0), snippet.getOrderedTabstops());
        assertEquals(" -> ", snippet.toPlainText());
    }

    @Test
    public void testPlaceholdersWithDefaults() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("for (let ${1:i} = 0; ${1:i} < ${2:array}.length; ${1:i}++) {\n  $0\n}");
        assertNotNull(snippet);
        assertEquals("for (let i = 0; i < array.length; i++) {\n  \n}", snippet.toPlainText());

        assertEquals(Arrays.asList(1, 2, 0), snippet.getOrderedTabstops());

        TabstopNode primary1 = snippet.getPrimaryTabstop(1);
        assertTrue(primary1 instanceof PlaceholderNode);
        PlaceholderNode placeholder1 = (PlaceholderNode) primary1;
        assertEquals("i", placeholder1.toPlainText());

        // Check mirror occurrences for tabstop 1
        List<TabstopNode> mirrors1 = snippet.getMirrorTabstops(1);
        assertEquals(2, mirrors1.size());
    }

    @Test
    public void testNestedPlaceholders() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("${1:console.log(${2:item})}");
        assertNotNull(snippet);
        assertEquals("console.log(item)", snippet.toPlainText());

        assertEquals(Arrays.asList(1, 2, 0), snippet.getOrderedTabstops());

        TabstopNode primary1 = snippet.getPrimaryTabstop(1);
        assertTrue(primary1 instanceof PlaceholderNode);
        PlaceholderNode p1 = (PlaceholderNode) primary1;
        assertEquals(3, p1.getChildren().size());
        assertEquals("console.log(", ((TextNode) p1.getChildren().get(0)).getText());
        assertTrue(p1.getChildren().get(1) instanceof PlaceholderNode);
        assertEquals(")", ((TextNode) p1.getChildren().get(2)).getText());

        PlaceholderNode p2 = (PlaceholderNode) p1.getChildren().get(1);
        assertEquals(2, p2.getIndex());
        assertEquals("item", p2.toPlainText());
    }

    @Test
    public void testChoiceElements() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("display: ${1|flex,grid,block,inline-block|};");
        assertNotNull(snippet);
        assertEquals("display: flex;", snippet.toPlainText());

        TabstopNode primary1 = snippet.getPrimaryTabstop(1);
        assertTrue(primary1 instanceof ChoiceNode);
        ChoiceNode choice = (ChoiceNode) primary1;
        assertEquals(Arrays.asList("flex", "grid", "block", "inline-block"), choice.getChoices());
    }

    @Test
    public void testChoiceEscapedCharacters() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("${1|a\\,b,c\\|d,e\\\\f|}");
        assertNotNull(snippet);

        TabstopNode primary1 = snippet.getPrimaryTabstop(1);
        assertTrue(primary1 instanceof ChoiceNode);
        ChoiceNode choice = (ChoiceNode) primary1;
        assertEquals(Arrays.asList("a,b", "c|d", "e\\f"), choice.getChoices());
        assertEquals("a,b", choice.toPlainText());
    }

    @Test
    public void testEscapedSyntax() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("\\$foo \\{bar\\} \\\\");
        assertNotNull(snippet);
        assertEquals("$foo {bar} \\", snippet.toPlainText());
        assertFalse(snippet.hasPlaceholders());
    }

    @Test
    public void testMirrorSynchronizationGrouping() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("<$1>${2:content}</$1>");
        assertNotNull(snippet);
        assertEquals(Arrays.asList(1, 2, 0), snippet.getOrderedTabstops());

        List<TabstopNode> tabstop1Nodes = snippet.getAllTabstops(1);
        assertEquals(2, tabstop1Nodes.size());

        TabstopNode primary1 = snippet.getPrimaryTabstop(1);
        assertNotNull(primary1);
        assertEquals(1, primary1.getIndex());

        List<TabstopNode> mirrors1 = snippet.getMirrorTabstops(1);
        assertEquals(1, mirrors1.size());
        assertEquals(1, mirrors1.get(0).getIndex());
    }

    @Test
    public void testVariableResolutionWithActiveResolver() {
        Map<String, String> customVars = new HashMap<>();
        customVars.put("CUSTOM_VAR", "CustomValue");

        SnippetVariableResolver resolver = new SnippetVariableResolver.Builder()
                .setFilePath("/projects/vcode/src/App.js")
                .setWorkspaceRoot("/projects/vcode")
                .setSelectedText("selectedText")
                .setFileType(FileType.JAVASCRIPT)
                .setVariable("OVERRIDE", "resolvedOverride")
                .build();

        ParsedSnippet snippet = TextMateSnippetParser.parse(
                "class $TM_FILENAME_BASE {\n" +
                "  $LINE_COMMENT File: $TM_FILENAME\n" +
                "  $BLOCK_COMMENT_START In: $RELATIVE_FILEPATH $BLOCK_COMMENT_END\n" +
                "  const selection = \"$TM_SELECTED_TEXT\";\n" +
                "  const over = \"$OVERRIDE\";\n" +
                "  const def = \"${UNDEFINED_VAR:default_val}\";\n" +
                "}",
                resolver
        );

        String result = snippet.toPlainText();
        assertTrue(result.contains("class App {"));
        assertTrue(result.contains("// File: App.js"));
        assertTrue(result.contains("/* In: src/App.js */"));
        assertTrue(result.contains("const selection = \"selectedText\";"));
        assertTrue(result.contains("const over = \"resolvedOverride\";"));
        assertTrue(result.contains("const def = \"default_val\";"));
    }

    @Test
    public void testVariableDateAndTimeVariables() {
        SnippetVariableResolver resolver = new SnippetVariableResolver.Builder().build();
        ParsedSnippet snippet = TextMateSnippetParser.parse(
                "year: $CURRENT_YEAR, month: $CURRENT_MONTH, date: $CURRENT_DATE",
                resolver
        );
        String text = snippet.toPlainText();
        assertTrue(text.matches("year: \\d{4}, month: \\d{2}, date: \\d{2}"));
    }

    @Test
    public void testMalformedSyntaxRecoversGracefully() {
        // Unclosed bracket
        ParsedSnippet snippet1 = TextMateSnippetParser.parse("foo${1");
        assertNotNull(snippet1);
        assertEquals("foo${1", snippet1.toPlainText());

        // Unclosed placeholder with text
        ParsedSnippet snippet2 = TextMateSnippetParser.parse("prefix ${1:unclosed");
        assertNotNull(snippet2);
        assertEquals("prefix unclosed", snippet2.toPlainText());

        // Unclosed choice
        ParsedSnippet snippet3 = TextMateSnippetParser.parse("choice: ${1|a,b,c");
        assertNotNull(snippet3);
        assertEquals("choice: a", snippet3.toPlainText());

        // Trailing lone dollar
        ParsedSnippet snippet4 = TextMateSnippetParser.parse("price: $");
        assertNotNull(snippet4);
        assertEquals("price: $", snippet4.toPlainText());
    }

    @Test
    public void testPlaceholderWithInnerTabstop() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("${1:start $2 middle $3 end}");
        assertNotNull(snippet);
        assertEquals(Arrays.asList(1, 2, 3, 0), snippet.getOrderedTabstops());
        assertEquals("start  middle  end", snippet.toPlainText());
    }

    @Test
    public void testEmptyPlaceholder() {
        ParsedSnippet snippet = TextMateSnippetParser.parse("${1:}");
        assertNotNull(snippet);
        assertEquals(Arrays.asList(1, 0), snippet.getOrderedTabstops());
        assertEquals("", snippet.toPlainText());
    }

    @Test
    public void testAstRoundTripSerialization() {
        String original = "function ${1:name}(${2:params}): ${3:void} {\n  $0\n}";
        ParsedSnippet snippet = TextMateSnippetParser.parse(original);
        assertNotNull(snippet);
        assertEquals("function name(params): void {\n  \n}", snippet.toPlainText());
        assertEquals(original, snippet.toSnippetString());
    }
}

