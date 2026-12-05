package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.language.js.JsSyntaxHighlighter;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Validates viewport syntax tokenization, multi-line span partitioning,
 * token type resolution, and fallback safety in {@link TreeSitterSyntaxHighlighter}.
 */
public class TreeSitterHighlightingTest {

    @Test
    public void testHighlighterInitializationAndFallback() {
        JsSyntaxHighlighter fallback = JsSyntaxHighlighter.forTest();
        try (TreeSitterSyntaxHighlighter highlighter = new TreeSitterSyntaxHighlighter("javascript", fallback)) {
            assertEquals("javascript", highlighter.getLanguageId());
            assertEquals(fallback, highlighter.getFallbackHighlighter());

            String lineStr = "const total = 42;";
            List<HighlightToken> tokens = highlighter.tokenizeLine(lineStr, 0, 0);
            assertNotNull("Tokens from fallback line tokenization must not be null", tokens);
            assertFalse("Tokens list should not be empty for code line", tokens.isEmpty());
        }
    }

    @Test
    public void testViewportHighlightingWithContent() {
        JsSyntaxHighlighter fallback = JsSyntaxHighlighter.forTest();
        try (TreeSitterSyntaxHighlighter highlighter = new TreeSitterSyntaxHighlighter("javascript", fallback)) {
            String code = "function computeSum(a, b) {\n" +
                    "    const result = a + b;\n" +
                    "    return result;\n" +
                    "}";

            Content content = new Content(code);
            assertEquals(4, content.lineCount());

            // Request highlighting on viewport range 0 to 2
            highlighter.highlightViewport(content, 0, 2);

            for (int r = 0; r <= 2; r++) {
                List<HighlightToken> lineTokens = content.getLine(r).tokens;
                assertNotNull("Line " + r + " tokens must be initialized", lineTokens);
                for (HighlightToken token : lineTokens) {
                    assertEquals("Token line index must match line", r, token.line);
                    assertTrue("Token startCol must be non-negative", token.startCol >= 0);
                    assertTrue("Token endCol must be strictly greater than startCol", token.endCol > token.startCol);
                    assertTrue("Token endCol must not exceed line length", token.endCol <= content.lineLength(r));
                }
            }

            // Line 3 is outside the requested range and was not highlighted
            // Highlight full range 0 to 3
            List<HighlightToken> allTokens = highlighter.highlightLines(content, 0, 3);
            assertNotNull("allTokens must not be null", allTokens);
            assertFalse("allTokens must not be empty", allTokens.isEmpty());
        }
    }

    @Test
    public void testMultiLineSpanSplitting() {
        JsSyntaxHighlighter fallback = JsSyntaxHighlighter.forTest();
        try (TreeSitterSyntaxHighlighter highlighter = new TreeSitterSyntaxHighlighter("javascript", fallback)) {
            String code = "/* Start multi-line comment\n" +
                    "   middle line of comment\n" +
                    "   end of comment */\n" +
                    "const value = 100;";

            Content content = new Content(code);
            highlighter.highlightViewport(content, 0, 3);

            for (int r = 0; r <= 3; r++) {
                List<HighlightToken> lineTokens = content.getLine(r).tokens;
                assertNotNull("Line " + r + " tokens must be initialized", lineTokens);
                for (HighlightToken token : lineTokens) {
                    assertTrue("startCol must be within line bounds", token.startCol >= 0);
                    assertTrue("endCol must be within line bounds", token.endCol <= content.lineLength(r));
                }
            }
        }
    }

    @Test
    public void testSafeNullAndEmptyContentHandling() {
        try (TreeSitterSyntaxHighlighter highlighter = new TreeSitterSyntaxHighlighter("javascript", null)) {
            highlighter.highlightViewport(null, 0, 5);
            List<HighlightToken> tokens = highlighter.highlightLines(null, 0, 5);
            assertNotNull("Tokens for null content must be non-null empty list", tokens);
            assertTrue("Tokens list must be empty", tokens.isEmpty());

        Content emptyContent = new Content("");
        highlighter.highlightViewport(emptyContent, 5, 2);
        List<HighlightToken> emptyTokens = highlighter.highlightLines(emptyContent, 5, 2);
        assertNotNull("Tokens for inverted bounds must be empty list", emptyTokens);
        assertTrue("Tokens list must be empty", emptyTokens.isEmpty());
    }
}

    @Test
    public void testUtf8ByteOffsetsAndMultibyteViewportHighlighting() {
        JsSyntaxHighlighter fallback = JsSyntaxHighlighter.forTest();
        try (TreeSitterSyntaxHighlighter highlighter = new TreeSitterSyntaxHighlighter("javascript", fallback)) {
            String code = "const greeting = \"你好🚀\";\n" +
                    "const label = \"café\";\n" +
                    "function done() { return true; }\n";
            Content content = new Content(code);
            highlighter.setContent(content);

            int startByte = content.getUtf8ByteOffset(1, 0);
            int endByte = content.getUtf8ByteOffset(2, content.getLineLength(2));
            int expectedStartByte = "const greeting = \"你好🚀\";\n".getBytes(StandardCharsets.UTF_8).length;
            int expectedEndByte = ("const greeting = \"你好🚀\";\n" +
                    "const label = \"café\";\n" +
                    "function done() { return true; }").getBytes(StandardCharsets.UTF_8).length;
            assertEquals("Line 0 UTF-8 bytes + newline must match startByte", expectedStartByte, startByte);
            assertEquals("Viewport end byte offset must match UTF-8 bytes through end of line 2", expectedEndByte, endByte);

            highlighter.highlightViewport(content, 1, 2);
            for (int r = 1; r <= 2; r++) {
                List<HighlightToken> lineTokens = content.getLine(r).getTokens();
                assertNotNull("Viewport line " + r + " must receive tokens", lineTokens);
                assertFalse("Viewport line " + r + " must not be empty", lineTokens.isEmpty());
                for (HighlightToken token : lineTokens) {
                    assertTrue("Token columns must stay within UTF-16 line bounds",
                            token.startCol >= 0 && token.endCol <= content.lineLength(r));
                }
            }

            // Edit a multi-byte line and re-highlight viewport safely
            content.insert(1, 6, "ext_");
            highlighter.highlightViewport(content, 0, 2);
            List<HighlightToken> editedLineTokens = content.getLine(1).getTokens();
            assertNotNull(editedLineTokens);
            assertFalse(editedLineTokens.isEmpty());
        }
    }
}
