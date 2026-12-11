package com.cocode.vcode.ide.core.language.html;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.model.FileType;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class HtmlSyntaxHighlighterTest {

    private static final int C_TAG = 301;
    private static final int C_ATTR = 302;
    private static final int C_VALUE = 303;
    private static final int C_BRACKET = 304;
    private static final int C_COMMENT = 305;
    private static final int C_JS_IDENTIFIER = 306;

    private HtmlSyntaxHighlighter htmlHighlighter;

    @Before
    public void setUp() {
        htmlHighlighter = HtmlSyntaxHighlighter.forTestWithColors(
                C_TAG, C_ATTR, C_VALUE, C_BRACKET, C_COMMENT, C_JS_IDENTIFIER
        );
    }

    @Test
    public void testUnquotedAttributeValue() {
        String code = "<input type=text>";
        List<HighlightToken> tokens = htmlHighlighter.tokenizeLine(code, 0, 0);

        boolean foundTypeAttr = false;
        boolean foundTextValue = false;

        for (HighlightToken t : tokens) {
            String text = code.substring(t.startCol, t.endCol);
            if ("type".equals(text) && t.color == C_ATTR) {
                foundTypeAttr = true;
            } else if ("text".equals(text) && t.color == C_VALUE) {
                foundTextValue = true;
            }
        }

        assertTrue("Attribute 'type' should be highlighted as attribute", foundTypeAttr);
        assertTrue("Unquoted value 'text' should be highlighted as value", foundTextValue);
    }

    @Test
    public void testHtmlCharacterEntities() {
        String code = "<p>&copy; 2026 &amp;</p>";
        List<HighlightToken> tokens = htmlHighlighter.tokenizeLine(code, 0, 0);

        boolean foundCopyEntity = false;
        boolean foundAmpEntity = false;

        for (HighlightToken t : tokens) {
            String text = code.substring(t.startCol, t.endCol);
            if ("&copy;".equals(text) && t.color == C_VALUE) {
                foundCopyEntity = true;
            } else if ("&amp;".equals(text) && t.color == C_VALUE) {
                foundAmpEntity = true;
            }
        }

        assertTrue("&copy; entity should be highlighted as value/entity", foundCopyEntity);
        assertTrue("&amp; entity should be highlighted as value/entity", foundAmpEntity);
    }

    @Test
    public void testXmlProcessingInstruction() {
        String code = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>";
        List<HighlightToken> tokens = htmlHighlighter.tokenizeLine(code, 0, 0);

        boolean foundXmlTag = false;
        boolean foundVersionAttr = false;
        boolean foundClosePi = false;

        for (HighlightToken t : tokens) {
            String text = code.substring(t.startCol, t.endCol);
            if ("xml".equals(text) && t.color == C_TAG) {
                foundXmlTag = true;
            } else if ("version".equals(text) && t.color == C_ATTR) {
                foundVersionAttr = true;
            } else if ("?>".equals(text) && t.color == C_BRACKET) {
                foundClosePi = true;
            }
        }

        assertTrue("XML processing instruction tag 'xml' should be highlighted as tag", foundXmlTag);
        assertTrue("Processing instruction attribute 'version' should be highlighted as attribute", foundVersionAttr);
        assertTrue("Closing '?>' should be highlighted as bracket", foundClosePi);
    }

    @Test
    public void testEventAttributeValuesColoredWithJsIdentifierColor() {
        String code = "<button class=\"btn\" onclick=\"handleClick(event)\" id=\"submit-btn\">";
        List<HighlightToken> tokens = htmlHighlighter.tokenizeLine(code, 0, 0);

        boolean foundBtnClass = false;
        boolean foundOnClickVal = false;
        boolean foundSubmitId = false;

        for (HighlightToken t : tokens) {
            String text = code.substring(t.startCol, t.endCol);
            if ("\"btn\"".equals(text) && t.color == C_VALUE) {
                foundBtnClass = true;
            } else if ("\"handleClick(event)\"".equals(text) && t.color == C_JS_IDENTIFIER) {
                foundOnClickVal = true;
            } else if ("\"submit-btn\"".equals(text) && t.color == C_VALUE) {
                foundSubmitId = true;
            }
        }

        assertTrue("Class attribute value should have standard value color", foundBtnClass);
        assertTrue("onclick attribute value should have JS identifier color", foundOnClickVal);
        assertTrue("id attribute value should have standard value color", foundSubmitId);
    }

    @Test
    public void testVariousEventAttributes() {
        String code = "<input onchange=\"handleChange()\" oninput=\"handleInput()\">";
        List<HighlightToken> tokens = htmlHighlighter.tokenizeLine(code, 0, 0);

        boolean foundChange = false;
        boolean foundInput = false;

        for (HighlightToken t : tokens) {
            String text = code.substring(t.startCol, t.endCol);
            if ("\"handleChange()\"".equals(text) && t.color == C_JS_IDENTIFIER) {
                foundChange = true;
            } else if ("\"handleInput()\"".equals(text) && t.color == C_JS_IDENTIFIER) {
                foundInput = true;
            }
        }

        assertTrue("onchange value should have JS identifier color", foundChange);
        assertTrue("oninput value should have JS identifier color", foundInput);
    }

    @Test
    public void testSingleQuotedAndUnquotedEventAttribute() {
        String code = "<button onfocus='init()' onblur=blurHandler()>";
        List<HighlightToken> tokens = htmlHighlighter.tokenizeLine(code, 0, 0);

        boolean foundFocus = false;
        boolean foundBlur = false;

        for (HighlightToken t : tokens) {
            String text = code.substring(t.startCol, t.endCol);
            if ("'init()'".equals(text) && t.color == C_JS_IDENTIFIER) {
                foundFocus = true;
            } else if ("blurHandler()".equals(text) && t.color == C_JS_IDENTIFIER) {
                foundBlur = true;
            }
        }

        assertTrue("Single-quoted onfocus value should have JS identifier color", foundFocus);
        assertTrue("Unquoted onblur value should have JS identifier color", foundBlur);
    }

    @Test
    public void testMultiLineEventAttribute() {
        String line1 = "<button onclick=\"";
        String line2 = "    handleClick();";
        String line3 = "\">";

        List<HighlightToken> tokens1 = htmlHighlighter.tokenizeLine(line1, 0, 0);
        int state1 = htmlHighlighter.getLastLineState();

        List<HighlightToken> tokens2 = htmlHighlighter.tokenizeLine(line2, 1, state1);
        int state2 = htmlHighlighter.getLastLineState();

        List<HighlightToken> tokens3 = htmlHighlighter.tokenizeLine(line3, 2, state2);

        boolean line1HasJsIdent = false;
        for (HighlightToken t : tokens1) {
            if (line1.substring(t.startCol, t.endCol).equals("\"") && t.color == C_JS_IDENTIFIER) {
                line1HasJsIdent = true;
            }
        }

        boolean line2HasJsIdent = false;
        for (HighlightToken t : tokens2) {
            if (line2.substring(t.startCol, t.endCol).contains("handleClick") && t.color == C_JS_IDENTIFIER) {
                line2HasJsIdent = true;
            }
        }

        boolean line3HasJsIdent = false;
        for (HighlightToken t : tokens3) {
            if (line3.substring(t.startCol, t.endCol).equals("\"") && t.color == C_JS_IDENTIFIER) {
                line3HasJsIdent = true;
            }
        }

        assertTrue("Line 1 unclosed quote of event attr should have JS identifier color", line1HasJsIdent);
        assertTrue("Line 2 content of event attr should have JS identifier color", line2HasJsIdent);
        assertTrue("Line 3 closing quote of event attr should have JS identifier color", line3HasJsIdent);
    }

    @Test
    public void testScrolledViewportInsideScriptInheritsLineEndState() {
        StringBuilder sb = new StringBuilder();
        sb.append("<html>\n<head>\n<script>\n");
        for (int i = 0; i < 45; i++) {
            sb.append("const count").append(i).append(" = ").append(i).append(";\n");
        }
        int targetCommentLine = 48; // 3 header lines + 45 body lines
        sb.append("// scrolled viewport comment\n");
        sb.append("function computeTotal() {\n");
        sb.append("    return 42;\n");
        sb.append("}\n</script>\n</head>\n</html>");

        Content content = new Content(sb.toString());

        // Jump straight to lines [48, 50] without tokenizing lines 0..47 first.
        htmlHighlighter.highlightViewport(content, targetCommentLine, targetCommentLine + 2);

        List<HighlightToken> commentTokens = content.getLine(targetCommentLine).getTokens();
        assertNotNull(commentTokens);
        assertFalse("Scrolled line inside <script> must be tokenized", commentTokens.isEmpty());
        assertEquals(C_COMMENT, commentTokens.get(0).color);
        assertTrue("Start state of scrolled line inside <script> must not be STATE_NORMAL",
                content.getLine(targetCommentLine).getTokenizerStartState() != 0);

        List<HighlightToken> fnTokens = content.getLine(targetCommentLine + 1).getTokens();
        assertNotNull(fnTokens);
        boolean foundKeyword = false;
        boolean foundFunctionName = false;
        String fnLine = content.getLine(targetCommentLine + 1).toLineString();
        for (HighlightToken t : fnTokens) {
            String tok = fnLine.substring(t.startCol, t.endCol);
            if ("function".equals(tok) && t.color == C_TAG) {
                foundKeyword = true;
            } else if ("computeTotal".equals(tok) && t.color == C_ATTR) {
                foundFunctionName = true;
            }
        }
        assertTrue("Expected embedded JS 'function' keyword in scrolled viewport", foundKeyword);
        assertTrue("Expected embedded JS function name in scrolled viewport", foundFunctionName);
    }

    @Test
    public void testScrolledViewportInsideStyleInheritsLineEndState() {
        StringBuilder sb = new StringBuilder();
        sb.append("<html>\n<head>\n<style>\n");
        for (int i = 0; i < 42; i++) {
            sb.append(".item-").append(i).append(" { margin: ").append(i).append("px; }\n");
        }
        int targetCssLine = 45;
        sb.append("/* scrolled css comment */\n");
        sb.append(".panel {\n");
        sb.append("    color: red;\n");
        sb.append("}\n</style>\n</head>\n</html>");

        Content content = new Content(sb.toString());
        htmlHighlighter.highlightViewport(content, targetCssLine, targetCssLine + 2);

        assertTrue("Start state inside <style> must not be STATE_NORMAL",
                content.getLine(targetCssLine).getTokenizerStartState() != 0);

        List<HighlightToken> commentTokens = content.getLine(targetCssLine).getTokens();
        assertNotNull(commentTokens);
        assertFalse("Scrolled comment inside <style> must be highlighted", commentTokens.isEmpty());
        assertEquals(C_COMMENT, commentTokens.get(0).color);

        List<HighlightToken> propTokens = content.getLine(targetCssLine + 2).getTokens();
        assertNotNull(propTokens);
        assertFalse("Scrolled CSS property inside <style> must be highlighted", propTokens.isEmpty());
    }

    @Test
    public void testEditEarlierLineInvalidatesDownstreamLineEndStates() {
        StringBuilder sb = new StringBuilder();
        sb.append("<html>\n<script>\n// line inside script\n");
        for (int i = 0; i < 40; i++) {
            sb.append("const v").append(i).append(" = ").append(i).append(";\n");
        }
        sb.append("</script>\n</html>");

        Content content = new Content(sb.toString());
        htmlHighlighter.setContent(content);

        int checkLine = 38;
        htmlHighlighter.highlightViewport(content, checkLine, checkLine + 2);
        assertTrue("Before edit, line 38 must start inside STATE_SCRIPT_CONTENT",
                content.getLine(checkLine).getTokenizerStartState() != 0);
        assertFalse("Before edit, JS 'const' line should have tokens",
                content.getLine(checkLine).getTokens().isEmpty());

        // Close the <script> block at line 2 so downstream lines return to STATE_NORMAL HTML
        String line2 = content.getLine(2).toLineString();
        content.replace(2, 0, 2, line2.length(), "</script>");

        htmlHighlighter.highlightViewport(content, checkLine, checkLine + 2);
        assertEquals("After closing </script> above, line 38 must start in STATE_NORMAL",
                0, content.getLine(checkLine).getTokenizerStartState());
        assertTrue("In HTML STATE_NORMAL, plain 'const v... = ...;' text has no HTML tokens",
                content.getLine(checkLine).getTokens().isEmpty());
    }

    @Test
    public void testSingleLineEditEarlyStateConvergence() {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n");
        sb.append("<html>\n");
        sb.append("<body>\n");
        for (int i = 0; i < 40; i++) {
            sb.append("<div class=\"row\">Item ").append(i).append("</div>\n");
        }
        sb.append("</body>\n");
        sb.append("</html>\n");

        Content content = new Content(sb.toString());
        htmlHighlighter.setContent(content);

        // Pre-highlight viewport across the document
        htmlHighlighter.highlightViewport(content, 0, 35);
        int initialStartState = content.getLine(30).getTokenizerStartState();
        assertEquals("Initial start state of line 30 must be normal HTML", 0, initialStartState);

        // Single-line edit on line 10 that keeps end-state unchanged (editing inside tag)
        content.insert(10, 4, " data-test=\"value\"");

        // Highlight downstream viewport
        htmlHighlighter.highlightViewport(content, 25, 35);
        assertEquals("Downstream line start state must remain valid after early convergence",
                0, content.getLine(30).getTokenizerStartState());
        assertNotNull("Downstream line tokens must remain valid", content.getLine(30).getTokens());
        assertFalse("Downstream line tokens must not be empty", content.getLine(30).getTokens().isEmpty());
    }

    @Test
    public void testEnterAndAutoIndentDoesNotPrematurelyConvergeOverShiftedLines() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            sb.append("<div class=\"row\">Item ").append(i).append("</div>\n");
        }
        sb.append("<script>\n"); // line 20
        for (int i = 0; i < 40; i++) {
            sb.append("let jsVar").append(i).append(" = ").append(i).append(";\n"); // lines 21..60
        }
        sb.append("</script>\n");
        sb.append("</html>\n");

        Content content = new Content(sb.toString());
        htmlHighlighter.setContent(content);

        // Pre-compute full document state
        htmlHighlighter.highlightViewport(content, 0, 62);
        assertTrue("Pre-condition: line 50 must start inside <script>",
                content.getLine(50).getTokenizerStartState() != 0);

        // Step 1: User types Enter at line 5 (multi-line insert)
        content.insert(5, 0, "\n");

        // Step 2: Auto-indent immediately inserts spaces on line 6 before any highlight pass
        content.insert(6, 0, "    ");

        // Viewport highlight around shifted line 51 (previously line 50)
        htmlHighlighter.highlightViewport(content, 45, 55);

        // Shifted line 51 must start inside script content without premature convergence over shifted lines
        int shiftedStartState = content.getLine(51).getTokenizerStartState();
        assertTrue("Shifted line 51 must start inside <script> after Enter + auto-indent",
                shiftedStartState != 0);
        List<HighlightToken> tokens = content.getLine(51).getTokens();
        assertNotNull(tokens);
        assertFalse("Shifted line 51 must have JavaScript tokens", tokens.isEmpty());
    }

    @Test
    public void testConsecutiveSingleLineEditsDoNotOverwriteEditedEndLine() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            sb.append("<p>Paragraph ").append(i).append("</p>\n");
        }
        sb.append("<style>\n"); // line 40
        for (int i = 0; i < 25; i++) {
            sb.append(".item").append(i).append(" { color: red; }\n"); // lines 41..65
        }
        sb.append("</style>\n");
        sb.append("</html>\n");

        Content content = new Content(sb.toString());
        htmlHighlighter.setContent(content);

        // Pre-compute full document state
        htmlHighlighter.highlightViewport(content, 0, 66);
        assertTrue("Pre-condition: line 50 must start inside <style>",
                content.getLine(50).getTokenizerStartState() != 0);

        // Edit 1: Single-line edit at line 50 inside <style>
        content.insert(50, 0, "/* test */ ");

        // Edit 2: Single-line edit at earlier line 5 before highlight pass runs
        content.insert(5, 0, " ");

        // Viewport highlight around line 50
        htmlHighlighter.highlightViewport(content, 45, 55);

        // Line 50 must be recomputed accurately inside <style>
        assertTrue("Line 50 must still start inside <style> block",
                content.getLine(50).getTokenizerStartState() != 0);
        List<HighlightToken> tokens = content.getLine(50).getTokens();
        assertNotNull(tokens);
        assertFalse("Line 50 must have tokens", tokens.isEmpty());
    }

    @Test
    public void testEnterAtTopOfLargeFileDoesNotDisableSubsequentSingleLineConvergence() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append("<div class=\"row\">Item ").append(i).append("</div>\n");
        }
        Content content = new Content(sb.toString());
        htmlHighlighter.setContent(content);

        // Step 1: Initial viewport highlight [0, 30]
        htmlHighlighter.highlightViewport(content, 0, 30);
        assertEquals("validUpToLine must reach 30 after initial viewport pass",
                30, htmlHighlighter.getValidUpToLineForTesting());
        assertFalse("hasUnresolvedMultiLineEdit must be false after initial pass",
                htmlHighlighter.hasUnresolvedMultiLineEditForTesting());

        // Step 2: Multi-line edit at line 5 (\n) followed immediately by auto-indent ("    ")
        content.insert(5, 0, "\n");
        content.insert(6, 0, "    ");

        // Run highlightViewport(0, 30) over the edited region
        htmlHighlighter.highlightViewport(content, 0, 30);
        assertEquals("validUpToLine must reach 30 after viewport pass over lines 0..30",
                30, htmlHighlighter.getValidUpToLineForTesting());
        assertFalse("hasUnresolvedMultiLineEdit must reset to false after viewport covers editedEndLine",
                htmlHighlighter.hasUnresolvedMultiLineEditForTesting());

        // Step 3: Set sentinel tokenizer start state on line 10 to detect if ensureStatesUpTo touches it
        content.getLine(10).setTokenizerStartState(999);

        // Step 4: Perform a single-line edit at line 2 that leaves end-state unchanged
        content.insert(2, 4, " data-flag=\"test\"");

        // Step 5: Highlight viewport [15, 30]
        htmlHighlighter.highlightViewport(content, 15, 30);

        // Verify that early convergence occurred at line 2:
        // - validUpToLine must have fast-forwarded to at least 30
        // - line 10's tokenizerStartState must still be the sentinel 999 (not re-scanned)
        assertEquals("Sentinel on line 10 must be preserved without re-scanning lines 3..14",
                999, content.getLine(10).getTokenizerStartState());
        assertTrue("validUpToLine must be at least 30 after early convergence fast-forward",
                htmlHighlighter.getValidUpToLineForTesting() >= 30);
        assertFalse("hasUnresolvedMultiLineEdit must remain false",
                htmlHighlighter.hasUnresolvedMultiLineEditForTesting());
    }

    @Test
    public void testEmbeddedStyleRainbowBracketsSymmetric() {
        String html = "<style>\n"
                + "  @media (min-width: 600px) {\n"
                + "    /* { comment } */\n"
                + "    .box {\n"
                + "      content: \"{ }\";\n"
                + "      width: calc(100% - var(--gap));\n"
                + "    }\n"
                + "  }\n"
                + "</style>";
        Content content = new Content(html);
        htmlHighlighter.highlightViewport(content, 0, content.lineCount() - 1);

        int[] rainbow = new int[]{0xFF111111, 0xFF222222, 0xFF333333, 0xFF444444};
        int depth = 0;
        for (int lineIdx = 0; lineIdx < content.lineCount(); lineIdx++) {
            ContentLine line = content.getLine(lineIdx);
            List<HighlightToken> tokens = new ArrayList<>(line.getTokens());
            int startState = line.getTokenizerStartState();
            BracketMatcher.applyRainbowBrackets(
                    tokens, line.toLineString(), rainbow, depth, startState, lineIdx, FileType.HTML);
            line.setTokens(tokens, true);
            depth = BracketMatcher.computeBracketDepth(line, depth, startState, FileType.HTML);
        }

        // @media '{' on line 1 (depth 0 -> rainbow[0]) must match '}' on line 7 (rainbow[0])
        int mediaOpenColor = findLastTokenColorAt(content.getLine(1).getTokens(), 28);
        int mediaCloseColor = findLastTokenColorAt(content.getLine(7).getTokens(), 2);
        assertEquals(rainbow[0], mediaOpenColor);
        assertEquals(mediaOpenColor, mediaCloseColor);

        // .box '{' on line 3 (depth 1 -> rainbow[1]) must match '}' on line 6 (rainbow[1])
        int boxOpenColor = findLastTokenColorAt(content.getLine(3).getTokens(), 9);
        int boxCloseColor = findLastTokenColorAt(content.getLine(6).getTokens(), 4);
        assertEquals(rainbow[1], boxOpenColor);
        assertEquals(boxOpenColor, boxCloseColor);

        // calc( ... ) on line 5: outer '(' and ')' at depth 2 -> rainbow[2]
        String line5 = content.getLine(5).toLineString();
        int calcOpen = line5.indexOf("calc(") + 4;
        int calcClose = line5.lastIndexOf(')');
        assertEquals(rainbow[2], findLastTokenColorAt(content.getLine(5).getTokens(), calcOpen));
        assertEquals(rainbow[2], findLastTokenColorAt(content.getLine(5).getTokens(), calcClose));
    }

    private static int findLastTokenColorAt(List<HighlightToken> tokens, int col) {
        int color = 0;
        for (HighlightToken t : tokens) {
            if (col >= t.startCol && col < t.endCol && t.color != 0) {
                color = t.color;
            }
        }
        return color;
    }
}
