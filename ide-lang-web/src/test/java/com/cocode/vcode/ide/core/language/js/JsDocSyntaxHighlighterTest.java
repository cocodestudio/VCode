package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.md.MarkdownSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.ts.TsSyntaxHighlighter;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end JSDoc highlighting tests across JS, TS, HTML {@code <script>}, and Markdown fenced blocks.
 */
public class JsDocSyntaxHighlighterTest {

    private static final SyntaxColorPalette PALETTE = SyntaxColorPalette.DEFAULT;

    private static boolean containsToken(List<HighlightToken> tokens, String line, String slice, int tokenType) {
        int idx = line.indexOf(slice);
        if (idx < 0) return false;
        int end = idx + slice.length();
        for (HighlightToken t : tokens) {
            if (t.startCol == idx && t.endCol == end && t.tokenType == tokenType) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void testJsSyntaxHighlighterHighlightsJsDocAndKeepsPlainCommentsPlain() {
        String src = ""
                + "/**\n"
                + " * @param {string} name\n"
                + " * @param {{ id: number }} [opt=\"a\"]\n"
                + " */\n"
                + "/* @param {string} plain */\n"
                + "// @param {string} lineComment\n";
        Content content = new Content(src);
        JsSyntaxHighlighter hl = new JsSyntaxHighlighter(PALETTE);
        hl.highlightViewport(content, 0, content.lineCount() - 1);

        List<HighlightToken> l1 = content.getLine(1).getTokens();
        assertTrue(containsToken(l1, content.getLine(1).toLineString(), "@param", HighlightToken.TYPE_KEYWORD));
        assertTrue(containsToken(l1, content.getLine(1).toLineString(), "string", HighlightToken.TYPE_TYPE));
        assertTrue(containsToken(l1, content.getLine(1).toLineString(), "name", HighlightToken.TYPE_ATTRIBUTE));

        List<HighlightToken> l2 = content.getLine(2).getTokens();
        assertTrue(containsToken(l2, content.getLine(2).toLineString(), "number", HighlightToken.TYPE_TYPE));
        assertTrue(containsToken(l2, content.getLine(2).toLineString(), "\"a\"", HighlightToken.TYPE_STRING));

        // Plain /* ... */ and // ... must stay TYPE_COMMENT only
        List<HighlightToken> l4 = content.getLine(4).getTokens();
        assertEquals(1, l4.size());
        assertEquals(HighlightToken.TYPE_COMMENT, l4.get(0).tokenType);

        List<HighlightToken> l5 = content.getLine(5).getTokens();
        assertEquals(1, l5.size());
        assertEquals(HighlightToken.TYPE_COMMENT, l5.get(0).tokenType);
    }

    @Test
    public void testTsSyntaxHighlighterResumesTsAfterJsDoc() {
        String src = ""
                + "/**\n"
                + " * @typeParam T\n"
                + " * @remarks Details\n"
                + " */\n"
                + "interface Box<T> { value: T; }\n";
        Content content = new Content(src);
        TsSyntaxHighlighter hl = new TsSyntaxHighlighter(PALETTE);
        hl.highlightViewport(content, 0, content.lineCount() - 1);

        List<HighlightToken> l1 = content.getLine(1).getTokens();
        assertTrue(containsToken(l1, content.getLine(1).toLineString(), "@typeParam", HighlightToken.TYPE_KEYWORD));
        assertTrue(containsToken(l1, content.getLine(1).toLineString(), "T", HighlightToken.TYPE_ATTRIBUTE));

        // Line 4 must resume normal TS keyword highlighting for "interface"
        List<HighlightToken> l4 = content.getLine(4).getTokens();
        int kwColor = PALETTE.getColor(SyntaxColorPalette.COLOR_JS_KEYWORD);
        boolean foundInterface = false;
        for (HighlightToken t : l4) {
            if (t.startCol == 0 && t.endCol == 9 && t.color == kwColor) {
                foundInterface = true;
                break;
            }
        }
        assertTrue("Expected TS 'interface' keyword highlighted after JSDoc", foundInterface);
    }

    @Test
    public void testHtmlSyntaxHighlighterSupportsJsAndTsScriptJsDoc() {
        String src = ""
                + "<!-- @param {string} htmlComment -->\n"
                + "<script lang=\"ts\">\n"
                + "/**\n"
                + " * @param {HTMLElement} el\n"
                + " */\n"
                + "interface Props { id: string; }\n"
                + "</script>\n";
        Content content = new Content(src);
        HtmlSyntaxHighlighter hl = new HtmlSyntaxHighlighter(PALETTE);
        hl.highlightViewport(content, 0, content.lineCount() - 1);

        // HTML comment stays plain
        List<HighlightToken> l0 = content.getLine(0).getTokens();
        assertEquals(1, l0.size());
        assertFalse(containsToken(l0, content.getLine(0).toLineString(), "@param", HighlightToken.TYPE_KEYWORD));

        // Embedded JSDoc inside <script lang="ts">
        List<HighlightToken> l3 = content.getLine(3).getTokens();
        assertTrue(containsToken(l3, content.getLine(3).toLineString(), "@param", HighlightToken.TYPE_KEYWORD));
        assertTrue(containsToken(l3, content.getLine(3).toLineString(), "HTMLElement", HighlightToken.TYPE_TYPE));
        assertTrue(containsToken(l3, content.getLine(3).toLineString(), "el", HighlightToken.TYPE_ATTRIBUTE));

        // TypeScript "interface" inside <script lang="ts">
        List<HighlightToken> l5 = content.getLine(5).getTokens();
        int kwColor = PALETTE.getColor(SyntaxColorPalette.COLOR_JS_KEYWORD);
        boolean foundInterface = false;
        for (HighlightToken t : l5) {
            if (t.startCol == 0 && t.endCol == 9 && t.color == kwColor) {
                foundInterface = true;
                break;
            }
        }
        assertTrue("Expected TS 'interface' highlighted inside <script lang=\"ts\">", foundInterface);
    }

    @Test
    public void testMarkdownSyntaxHighlighterFencedJsAndTsJsDoc() {
        String src = ""
                + "```ts\n"
                + "/**\n"
                + " * @returns {Promise<string>}\n"
                + " */\n"
                + "```\n"
                + "# Heading\n";
        Content content = new Content(src);
        MarkdownSyntaxHighlighter hl = new MarkdownSyntaxHighlighter(PALETTE);
        hl.highlightViewport(content, 0, content.lineCount() - 1);

        List<HighlightToken> l2 = content.getLine(2).getTokens();
        assertTrue(containsToken(l2, content.getLine(2).toLineString(), "@returns", HighlightToken.TYPE_KEYWORD));
        assertTrue(containsToken(l2, content.getLine(2).toLineString(), "Promise", HighlightToken.TYPE_TYPE));
        assertTrue(containsToken(l2, content.getLine(2).toLineString(), "string", HighlightToken.TYPE_TYPE));

        // Markdown heading resumes after closing fence
        List<HighlightToken> l5 = content.getLine(5).getTokens();
        assertFalse(l5.isEmpty());
        assertEquals(PALETTE.getColor(SyntaxColorPalette.COLOR_MD_HEADER), l5.get(0).color);
    }

    @Test
    public void testHtmlScriptBit31JsDocStateUnpackAndConvergence() {
        String[] tags = {"<script>", "<script lang=\"ts\">"};
        for (String openTag : tags) {
            String src = ""
                    + openTag + "\n"
                    + "/**\n"
                    + " * @param {string} id\n"
                    + " * @returns {number}\n"
                    + " */\n"
                    + "const x = 1;\n"
                    + "</script>\n";
            Content content = new Content(src);
            HtmlSyntaxHighlighter hl = new HtmlSyntaxHighlighter(PALETTE);
            hl.highlightViewport(content, 0, content.lineCount() - 1);

            int afterScriptTag = hl.computeEndState(content.getLine(0), 0);
            int afterJsDocOpen = hl.computeEndState(content.getLine(1), afterScriptTag);
            // Bit 26 (inJsDoc) shifted << 5 lands on bit 31 (sign bit).
            assertTrue("Expected bit 31 set for inJsDoc inside " + openTag, afterJsDocOpen < 0);
            int unpacked = afterJsDocOpen >>> 5;
            assertEquals("Unsigned >>> 5 must not sign-extend bits 27..31", 0, unpacked >>> 27);

            List<HighlightToken> l2 = content.getLine(2).getTokens();
            assertTrue(containsToken(l2, content.getLine(2).toLineString(), "@param", HighlightToken.TYPE_KEYWORD));
            assertTrue(containsToken(l2, content.getLine(2).toLineString(), "string", HighlightToken.TYPE_TYPE));
            assertTrue(containsToken(l2, content.getLine(2).toLineString(), "id", HighlightToken.TYPE_ATTRIBUTE));

            List<HighlightToken> l3 = content.getLine(3).getTokens();
            assertTrue(containsToken(l3, content.getLine(3).toLineString(), "@returns", HighlightToken.TYPE_KEYWORD));
            assertTrue(containsToken(l3, content.getLine(3).toLineString(), "number", HighlightToken.TYPE_TYPE));

            int afterParam = hl.computeEndState(content.getLine(2), afterJsDocOpen);
            int afterReturns = hl.computeEndState(content.getLine(3), afterParam);
            int afterJsDocClose = hl.computeEndState(content.getLine(4), afterReturns);
            assertEquals("State after */ must converge back to normal script state", afterScriptTag, afterJsDocClose);
        }
    }
}
