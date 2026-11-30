package com.cocode.vcode.ide.core.language.html;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * Validates angle bracket highlighting (<, >, </, />) and embedded section tokenization
 * for HTML tags, processing instructions, and DOCTYPE declarations.
 */
public class HtmlAngleBracketsTest {

    private static final int C_TAG = 0xFFF7768E;
    private static final int C_ATTR = 0xFFE0AF68;
    private static final int C_VALUE = 0xFF9ECE6A;
    private static final int C_BRACKET = 0xFF7DCFFF;
    private static final int C_COMMENT = 0xFF565F89;
    private static final int C_JS_IDENTIFIER = 0xFF7DCFFF;

    private HtmlSyntaxHighlighter highlighter;

    @Before
    public void setUp() {
        highlighter = HtmlSyntaxHighlighter.forTestWithColors(
                C_TAG, C_ATTR, C_VALUE, C_BRACKET, C_COMMENT, C_JS_IDENTIFIER
        );
    }

    @Test
    public void testOpeningAndClosingAngleBrackets() {
        String html = "<div class=\"wrapper\"><p>Hello</p></div>";
        List<HighlightToken> tokens = highlighter.tokenizeLine(html, 0, 0);
        assertFalse("Tokens must not be empty", tokens.isEmpty());

        int bracketCount = 0;
        boolean foundOpeningLt = false;
        boolean foundClosingGt = false;
        boolean foundSlashGt = false;

        for (HighlightToken token : tokens) {
            String text = html.substring(token.startCol, token.endCol);
            if (token.color == C_BRACKET) {
                bracketCount++;
                if ("<".equals(text) && token.startCol == 0) {
                    foundOpeningLt = true;
                }
                if (">".equals(text)) {
                    foundClosingGt = true;
                }
                if ("</".equals(text)) {
                    foundSlashGt = true;
                }
            }
        }

        assertTrue("Initial < must be highlighted with bracket color", foundOpeningLt);
        assertTrue("> delimiters must be highlighted with bracket color", foundClosingGt);
        assertTrue("</ closing prefix must be highlighted with bracket color", foundSlashGt);
        assertTrue("Total bracket tokens must be at least 4", bracketCount >= 4);
    }

    @Test
    public void testSelfClosingTagAngleBrackets() {
        String html = "<img src=\"logo.png\" alt=\"Logo\" />";
        List<HighlightToken> tokens = highlighter.tokenizeLine(html, 0, 0);

        boolean foundOpen = false;
        boolean foundSelfClose = false;

        for (HighlightToken token : tokens) {
            String text = html.substring(token.startCol, token.endCol);
            if (token.color == C_BRACKET) {
                if ("<".equals(text)) {
                    foundOpen = true;
                } else if ("/>".equals(text)) {
                    foundSelfClose = true;
                }
            }
        }

        assertTrue("Self closing tag must have < bracket token", foundOpen);
        assertTrue("Self closing tag must have /> bracket token", foundSelfClose);
    }

    @Test
    public void testDoctypeAndComments() {
        String html = "<!DOCTYPE html>";
        List<HighlightToken> tokens = highlighter.tokenizeLine(html, 0, 0);

        boolean foundBang = false;
        boolean foundGt = false;

        for (HighlightToken token : tokens) {
            String text = html.substring(token.startCol, token.endCol);
            if (token.color == C_BRACKET) {
                if (">".equals(text)) {
                    foundGt = true;
                }
            } else if (token.color == C_TAG || token.color == C_ATTR) {
                if ("DOCTYPE".equalsIgnoreCase(text) || "html".equalsIgnoreCase(text)) {
                    foundBang = true;
                }
            }
        }

        assertTrue("DOCTYPE declaration should contain tag/attribute tokens", foundBang);
        assertTrue("DOCTYPE closing > should carry bracket color", foundGt);
    }

    @Test
    public void testEmbeddedStyleAndScriptBlocks() {
        // Line 1: <style>
        List<HighlightToken> styleOpenTokens = highlighter.tokenizeLine("<style>", 0, 0);
        assertFalse(styleOpenTokens.isEmpty());

        // Line 2: body { margin: 0; } (inside style)
        int state = highlighter.getLastLineState();
        List<HighlightToken> cssTokens = highlighter.tokenizeLine("body { margin: 0; }", 1, state);
        assertFalse("CSS inside <style> must produce tokens", cssTokens.isEmpty());

        // Line 3: </style>
        state = highlighter.getLastLineState();
        List<HighlightToken> styleCloseTokens = highlighter.tokenizeLine("</style>", 2, state);
        assertFalse(styleCloseTokens.isEmpty());

        // Line 4: <script>
        state = highlighter.getLastLineState();
        List<HighlightToken> scriptOpenTokens = highlighter.tokenizeLine("<script>", 3, state);
        assertFalse(scriptOpenTokens.isEmpty());

        // Line 5: const greeting = "hello"; (inside script)
        state = highlighter.getLastLineState();
        List<HighlightToken> jsTokens = highlighter.tokenizeLine("const greeting = \"hello\";", 4, state);
        assertFalse("JavaScript inside <script> must produce tokens", jsTokens.isEmpty());
    }
}

