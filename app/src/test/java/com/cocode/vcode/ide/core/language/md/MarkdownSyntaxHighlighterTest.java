package com.cocode.vcode.ide.core.language.md;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * Validates syntax tokenization for Markdown documents, including ATX headings,
 * fenced code blocks, blockquotes, unordered/ordered lists, and embedded HTML tags.
 */
public class MarkdownSyntaxHighlighterTest {

    private static final int C_HEADER = 0xFF7AA2F7;
    private static final int C_BOLD = 0xFFF7768E;
    private static final int C_ITALIC = 0xFFBB9AF7;
    private static final int C_CODE = 0xFF9ECE6A;
    private static final int C_QUOTE = 0xFF7DCFFF;
    private static final int C_LIST = 0xFFFF9E64;
    private static final int C_LINK = 0xFF89DCEB;
    private static final int C_STRIKE = 0xFF565F89;

    private MarkdownSyntaxHighlighter highlighter;

    @Before
    public void setUp() {
        highlighter = MarkdownSyntaxHighlighter.forTestWithColors(
                C_HEADER, C_BOLD, C_ITALIC, C_CODE, C_QUOTE, C_LIST, C_LINK, C_STRIKE
        );
    }

    @Test
    public void testHeadingsAndBlockquotes() {
        // ATX heading
        String h1 = "# Main Architecture Overview";
        List<HighlightToken> tokensH1 = highlighter.tokenizeLine(h1, 0, 0);
        assertFalse(tokensH1.isEmpty());
        assertEquals("Heading line should carry header color", C_HEADER, tokensH1.get(0).color);

        // Blockquote
        String quote = "> This is an important blockquote note";
        List<HighlightToken> tokensQuote = highlighter.tokenizeLine(quote, 1, 0);
        assertFalse(tokensQuote.isEmpty());
        assertEquals("Blockquote line should carry quote color", C_QUOTE, tokensQuote.get(0).color);
    }

    @Test
    public void testFencedCodeBlocks() {
        // Line 1: opening fence
        String fenceOpen = "```javascript";
        List<HighlightToken> tokens1 = highlighter.tokenizeLine(fenceOpen, 0, 0);
        assertFalse(tokens1.isEmpty());
        assertEquals(C_CODE, tokens1.get(0).color);

        // Line 2: code inside fence
        int state = highlighter.getLastLineState();
        String codeLine = "const greeting = 'hello world';";
        List<HighlightToken> tokens2 = highlighter.tokenizeLine(codeLine, 1, state);
        assertFalse(tokens2.isEmpty());
        assertEquals(C_CODE, tokens2.get(0).color);

        // Line 3: closing fence
        state = highlighter.getLastLineState();
        String fenceClose = "```";
        List<HighlightToken> tokens3 = highlighter.tokenizeLine(fenceClose, 2, state);
        assertFalse(tokens3.isEmpty());
        assertEquals(C_CODE, tokens3.get(0).color);
        assertEquals("State after closing fence should return to normal", 0, highlighter.getLastLineState());
    }

    @Test
    public void testUnorderedAndOrderedLists() {
        String bulletItem = "- First bullet point item";
        List<HighlightToken> tokensBullet = highlighter.tokenizeLine(bulletItem, 0, 0);
        assertFalse(tokensBullet.isEmpty());
        assertEquals("List bullet should carry list color", C_LIST, tokensBullet.get(0).color);

        String numberedItem = "1. First numbered item";
        List<HighlightToken> tokensNumbered = highlighter.tokenizeLine(numberedItem, 1, 0);
        assertFalse(tokensNumbered.isEmpty());
        assertEquals("Numbered list indicator should carry list color", C_LIST, tokensNumbered.get(0).color);
    }

    @Test
    public void testEmbeddedHtmlBlock() {
        String htmlLine = "<div class=\"info-banner\">Embedded HTML content</div>";
        List<HighlightToken> tokens = highlighter.tokenizeLine(htmlLine, 0, 0);
        assertFalse("Embedded HTML line in markdown should produce tokens", tokens.isEmpty());
    }
}

