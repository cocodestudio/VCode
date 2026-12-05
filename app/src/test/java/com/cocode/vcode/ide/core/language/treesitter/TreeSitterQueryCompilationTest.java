package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.css.CssSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.js.JsSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.md.MarkdownSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.ts.TsSyntaxHighlighter;

import org.junit.Test;

import java.util.List;

/**
 * Validates syntax query compilation integrity and fallback delegation across
 * all supported languages (JavaScript, TypeScript, HTML, CSS, JSON, and Markdown).
 */
public class TreeSitterQueryCompilationTest {

    @Test
    public void testNativeQueryExecutionWhenAvailable() {
        if (!NativeTreeSitterBridge.isAvailable()) {
            return;
        }

        // JavaScript: verify "this" and "super" named nodes query without syntax error
        String js = "class Animal {\n" +
                "    constructor() {\n" +
                "        this.speed = 10;\n" +
                "    }\n" +
                "    move() {\n" +
                "        return super.move() + this.speed;\n" +
                "    }\n" +
                "}\n";
        verifyNativeTokens(NativeTreeSitterBridge.LANG_JAVASCRIPT, js);

        // TypeScript: verify interfaces, types, this, and super
        String ts = "interface Point {\n" +
                "    x: number;\n" +
                "    y: number;\n" +
                "}\n" +
                "class Vector {\n" +
                "    origin: Point;\n" +
                "    reset() { this.origin = null; }\n" +
                "}\n";
        verifyNativeTokens(NativeTreeSitterBridge.LANG_TYPESCRIPT, ts);

        // HTML: verify angle brackets and tags
        String html = "<!DOCTYPE html>\n<html>\n<body class=\"main\">\n  <p>Text</p>\n</body>\n</html>\n";
        verifyNativeTokens(NativeTreeSitterBridge.LANG_HTML, html);

        // CSS: verify plain values, units, selectors, and brackets
        String css = ".container {\n    display: flex;\n    width: 100px;\n    color: red;\n}\n";
        verifyNativeTokens(NativeTreeSitterBridge.LANG_CSS, css);

        // JSON: verify booleans, null, strings, numbers, and brackets
        String json = "{\n  \"status\": true,\n  \"count\": 42,\n  \"data\": null\n}\n";
        verifyNativeTokens(NativeTreeSitterBridge.LANG_JSON, json);

        // Markdown: verify ATX headings, fences, and code blocks
        String md = "# Heading 1\n```javascript\nconst value = 10;\n```\n";
        verifyNativeTokens(NativeTreeSitterBridge.LANG_MARKDOWN, md);
    }

    private void verifyNativeTokens(int langId, String code) {
        TextSource source = TextSource.from(code);
        long parser = NativeTreeSitterBridge.nativeNewParser(langId);
        assertTrue("Parser handle must be non-zero", parser != 0L);
        try {
            long tree = NativeTreeSitterBridge.nativeParse(parser, source, source.getUtf8Bytes(), 0L, 0L);
            assertTrue("Tree handle must be non-zero", tree != 0L);
            try {
                int[] tokens = NativeTreeSitterBridge.nativeGetViewportHighlightTokens(tree, 0, code.length());
                assertNotNull("Tokens array must not be null when query compiles cleanly", tokens);
                assertTrue("Tokens array must contain highlight elements", tokens.length > 0);
                assertEquals("Token data array length must be multiple of 7", 0, tokens.length % 7);
            } finally {
                NativeTreeSitterBridge.nativeDeleteTree(tree);
            }
        } finally {
            NativeTreeSitterBridge.nativeDeleteParser(parser);
        }
    }

    @Test
    public void testFallbackHighlighterDelegationOnAllLanguages() {
        // JavaScript fallback
        try (TreeSitterSyntaxHighlighter hl = new TreeSitterSyntaxHighlighter("javascript", JsSyntaxHighlighter.forTest())) {
            Content content = new Content("const total = 100;\nreturn total;\n");
            hl.highlightViewport(content, 0, 1);
            assertFalse(content.getLine(0).tokens.isEmpty());
            assertFalse(content.getLine(1).tokens.isEmpty());
        }

        // TypeScript fallback
        try (TreeSitterSyntaxHighlighter hl = new TreeSitterSyntaxHighlighter("typescript", TsSyntaxHighlighter.forTest())) {
            Content content = new Content("type ID = string;\nconst id: ID = 'abc';\n");
            hl.highlightViewport(content, 0, 1);
            assertFalse(content.getLine(0).tokens.isEmpty());
            assertFalse(content.getLine(1).tokens.isEmpty());
        }

        // HTML fallback
        try (TreeSitterSyntaxHighlighter hl = new TreeSitterSyntaxHighlighter("html", HtmlSyntaxHighlighter.forTest())) {
            Content content = new Content("<div id=\"box\">\n  <span class=\"label\">Hello</span>\n</div>\n");
            hl.highlightViewport(content, 0, 2);
            assertFalse(content.getLine(0).tokens.isEmpty());
            assertFalse(content.getLine(1).tokens.isEmpty());
            assertFalse(content.getLine(2).tokens.isEmpty());
        }

        // CSS fallback
        try (TreeSitterSyntaxHighlighter hl = new TreeSitterSyntaxHighlighter("css", CssSyntaxHighlighter.forTest())) {
            Content content = new Content(".card {\n  margin: 10px;\n}\n");
            hl.highlightViewport(content, 0, 2);
            assertFalse(content.getLine(0).tokens.isEmpty());
            assertFalse(content.getLine(1).tokens.isEmpty());
        }

        // JSON fallback
        try (TreeSitterSyntaxHighlighter hl = new TreeSitterSyntaxHighlighter("json", JsonSyntaxHighlighter.forTest())) {
            Content content = new Content("{\n  \"key\": \"value\",\n  \"active\": true\n}\n");
            hl.highlightViewport(content, 0, 3);
            assertFalse(content.getLine(1).tokens.isEmpty());
            assertFalse(content.getLine(2).tokens.isEmpty());
        }

        // Markdown fallback
        try (TreeSitterSyntaxHighlighter hl = new TreeSitterSyntaxHighlighter("markdown", MarkdownSyntaxHighlighter.forTest())) {
            Content content = new Content("# Title\n\n```js\nconsole.log(1);\n```\n");
            hl.highlightViewport(content, 0, 4);
            assertFalse(content.getLine(0).tokens.isEmpty());
            assertFalse(content.getLine(2).tokens.isEmpty());
        }
    }

    @Test
    public void testNullRawTokensDelegatesDirectlyToFallback() {
        JsSyntaxHighlighter fallback = JsSyntaxHighlighter.forTestWithColors(1, 2, 3, 4, 5, 6, 7);
        try (TreeSitterSyntaxHighlighter highlighter = new TreeSitterSyntaxHighlighter("javascript", fallback)) {
            Content content = new Content("const x = 5;\nconst y = 10;\n");
            highlighter.highlightViewport(content, 0, 1);

            List<HighlightToken> line0 = content.getLine(0).tokens;
            assertNotNull("Line 0 tokens must be populated by fallback", line0);
            assertFalse("Line 0 tokens must not be empty", line0.isEmpty());

            List<HighlightToken> line1 = content.getLine(1).tokens;
            assertNotNull("Line 1 tokens must be populated by fallback", line1);
            assertFalse("Line 1 tokens must not be empty", line1.isEmpty());
        }
    }
}

