package com.cocode.vcode.ide.core.extension;

import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FoldingRangeKind;
import com.cocode.vcode.ide.core.provider.CssFoldingRangeProvider;
import com.cocode.vcode.ide.core.provider.HtmlFoldingRangeProvider;
import com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider;
import com.cocode.vcode.ide.core.provider.MarkdownFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying code folding range computation across JavaScript, TypeScript,
 * HTML, and CSS documents, matching opening and closing block boundaries.
 */
public class FoldingRangeTest {

    private JsFoldingRangeProvider jsFoldingProvider;
    private HtmlFoldingRangeProvider htmlFoldingProvider;
    private CssFoldingRangeProvider cssFoldingProvider;

    @Before
    public void setUp() {
        jsFoldingProvider = new JsFoldingRangeProvider();
        htmlFoldingProvider = new HtmlFoldingRangeProvider();
        cssFoldingProvider = new CssFoldingRangeProvider();
    }

    @Test
    public void testJavaScriptFunctionAndClassFoldingRanges() {
        String js = "function calculateTotal(items) {\n" +
                "  let total = 0;\n" +
                "  for (const item of items) {\n" +
                "    total += item.price;\n" +
                "  }\n" +
                "  return total;\n" +
                "}\n" +
                "class AppState {\n" +
                "  state = {};\n" +
                "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/calc.js", 1, "javascript", js);
        List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);

        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());

        boolean hasFunctionRange = false;
        boolean hasClassRange = false;

        for (FoldingRange fr : ranges) {
            if (fr.startLine == 0 && fr.endLine == 5) {
                hasFunctionRange = true;
            } else if (fr.startLine == 7 && fr.endLine == 8) {
                hasClassRange = true;
            }
        }

        assertTrue("Must include folding range for calculateTotal function spanning lines 0 to 5 (closing brace on 6 stays visible)", hasFunctionRange);
        assertTrue("Must include folding range for AppState class spanning lines 7 to 8 (closing brace on 9 stays visible)", hasClassRange);
    }

    @Test
    public void testJavaScriptBlockCommentFolding() {
        String js = "/*\n" +
                " * Copyright (c) 2026 VCode IDE.\n" +
                " * All rights reserved.\n" +
                " */\n" +
                "const x = 10;\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/licensed.js", 1, "javascript", js);
        List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);

        assertNotNull(ranges);
        boolean hasCommentFold = false;
        for (FoldingRange fr : ranges) {
            if (fr.startLine == 0 && fr.endLine == 3 && "comment".equals(fr.kind)) {
                hasCommentFold = true;
                break;
            }
        }
        assertTrue("Must detect multiline block comment folding range", hasCommentFold);
    }

    @Test
    public void testHtmlElementAndCommentFoldingRanges() {
        String html = "<!DOCTYPE html>\n" +
                "<!--\n" +
                "  Multi-line header comment\n" +
                "-->\n" +
                "<div class=\"card\">\n" +
                "  <p>\n" +
                "    Nested text\n" +
                "  </p>\n" +
                "</div>\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/index.html", 1, "html", html);
        List<FoldingRange> ranges = htmlFoldingProvider.provideFoldingRanges(snapshot, null);

        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());

        boolean hasDivFold = false;
        boolean hasCommentFold = false;

        for (FoldingRange fr : ranges) {
            if (fr.startLine == 1 && fr.endLine == 3 && "comment".equals(fr.kind)) {
                hasCommentFold = true;
            } else if (fr.startLine == 4 && fr.endLine == 7) {
                hasDivFold = true;
            }
        }

        assertTrue("Must include HTML comment folding range", hasCommentFold);
        assertTrue("Must include div element folding range excluding closing </div>", hasDivFold);
    }

    @Test
    public void testCssRulesetAndCommentFoldingRanges() {
        String css = "/* Global layout styles */\n" +
                "body {\n" +
                "  margin: 0;\n" +
                "  padding: 0;\n" +
                "}\n" +
                "@media screen and (max-width: 600px) {\n" +
                "  body {\n" +
                "    font-size: 14px;\n" +
                "  }\n" +
                "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/app.css", 1, "css", css);
        List<FoldingRange> ranges = cssFoldingProvider.provideFoldingRanges(snapshot, null);

        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());

        boolean hasBodyFold = false;
        boolean hasMediaFold = false;

        for (FoldingRange fr : ranges) {
            if (fr.startLine == 1 && fr.endLine == 3) {
                hasBodyFold = true;
            } else if (fr.startLine == 5 && fr.endLine == 8) {
                hasMediaFold = true;
            }
        }

        assertTrue("Must include CSS body ruleset folding range excluding closing }", hasBodyFold);
        assertTrue("Must include CSS @media at-rule folding range excluding closing }", hasMediaFold);
    }

    @Test
    public void testIfElseKeepsClosingElseLineVisibleAndFoldable() {
        String js = "if (a) {\n" +
                "  foo();\n" +
                "} else {\n" +
                "  bar();\n" +
                "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/branch.js", 1, "javascript", js);
        List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);

        assertEquals(2, ranges.size());
        assertEquals(0, ranges.get(0).startLine);
        assertEquals(1, ranges.get(0).endLine);
        assertEquals(2, ranges.get(1).startLine);
        assertEquals(3, ranges.get(1).endLine);
    }

    @Test
    public void testDuplicateStartLineDeduplicatesToOutermostAndSkipsEmptyTwoLineBlock() {
        String js = "function outer() { const cfg = {\n" +
                "  a: 1\n" +
                "};\n" +
                "  return cfg;\n" +
                "}\n" +
                "function empty() {\n" +
                "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/dedup.js", 1, "javascript", js);
        List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);

        assertEquals(1, ranges.size());
        assertEquals(0, ranges.get(0).startLine);
        assertEquals(3, ranges.get(0).endLine);
    }

    @Test
    public void testBlockCommentWithTrailingCodeKeepsClosingLineVisible() {
        String js = "/*\n" +
                " * Inline header\n" +
                " */ const x = 1;\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/trailing.js", 1, "javascript", js);
        List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);

        assertEquals(1, ranges.size());
        assertEquals(0, ranges.get(0).startLine);
        assertEquals(1, ranges.get(0).endLine);
        assertEquals("comment", ranges.get(0).kind);
    }

    @Test
    public void testFoldingRangeComputationLatencyUnder5Ms() {
        StringBuilder largeJs = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            largeJs.append("function block").append(i).append("() {\n")
                    .append("  const val = ").append(i).append(";\n")
                    .append("  if (val > 0) {\n")
                    .append("    console.log(val);\n")
                    .append("  }\n")
                    .append("  return val;\n")
                    .append("}\n");
        }
        TextSnapshot snapshot = new TextSnapshot("file:///src/large-fold.js", 1, "javascript", largeJs.toString());

        // Warm up JIT across multiple passes
        for (int i = 0; i < 50; i++) {
            jsFoldingProvider.provideFoldingRanges(snapshot, null);
        }

        long minElapsedMs = Long.MAX_VALUE;
        for (int i = 0; i < 15; i++) {
            long start = System.nanoTime();
            List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            if (elapsedMs < minElapsedMs) {
                minElapsedMs = elapsedMs;
            }
            assertNotNull(ranges);
            assertFalse(ranges.isEmpty());
        }

        assertTrue("Folding range calculation must take < 5 ms (was " + minElapsedMs + " ms)", minElapsedMs < 5);
    }

    @Test
    public void testJavaScriptContiguousImportsCommentsTemplateAndRegion() {
        String js = "import a from 'a';\n" +
                "import b from 'b';\n" +
                "import c from 'c';\n" +
                "// Header line 1\n" +
                "// Header line 2\n" +
                "// #region Helpers\n" +
                "const tpl = `\n" +
                "  hello\n" +
                "`;\n" +
                "switch (x) {\n" +
                "  case 1:\n" +
                "    break;\n" +
                "}\n" +
                "// #endregion\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/step2.js", 1, "javascript", js);
        List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);

        boolean hasImports = false;
        boolean hasLineComments = false;
        boolean hasRegion = false;
        boolean hasTemplate = false;
        boolean hasSwitch = false;
        for (FoldingRange fr : ranges) {
            if (fr.startLine == 0 && fr.endLine == 2 && FoldingRangeKind.IMPORTS.equals(fr.kind)
                    && "3 imports".equals(fr.collapsedText)) {
                hasImports = true;
            } else if (fr.startLine == 3 && fr.endLine == 4 && FoldingRangeKind.COMMENT.equals(fr.kind)) {
                hasLineComments = true;
            } else if (fr.startLine == 5 && fr.endLine == 13 && FoldingRangeKind.REGION.equals(fr.kind)
                    && "Helpers".equals(fr.collapsedText)) {
                hasRegion = true;
            } else if (fr.startLine == 6 && fr.endLine == 7) {
                hasTemplate = true;
            } else if (fr.startLine == 9 && fr.endLine == 11) {
                hasSwitch = true;
            }
        }
        assertTrue("Expected contiguous imports fold", hasImports);
        assertTrue("Expected contiguous // comments fold", hasLineComments);
        assertTrue("Expected #region Helpers fold", hasRegion);
        assertTrue("Expected template literal fold", hasTemplate);
        assertTrue("Expected switch fold", hasSwitch);
    }

    @Test
    public void testTypeScriptInterfaceAndEnumFolding() {
        String ts = "interface User {\n" +
                "  id: number;\n" +
                "  name: string;\n" +
                "}\n" +
                "enum Role {\n" +
                "  Admin,\n" +
                "  Member\n" +
                "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/types.ts", 1, "typescript", ts);
        List<FoldingRange> ranges = jsFoldingProvider.provideFoldingRanges(snapshot, null);

        boolean hasInterface = false;
        boolean hasEnum = false;
        for (FoldingRange fr : ranges) {
            if (fr.startLine == 0 && fr.endLine == 2) {
                hasInterface = true;
            } else if (fr.startLine == 4 && fr.endLine == 6) {
                hasEnum = true;
            }
        }
        assertTrue("Expected interface fold", hasInterface);
        assertTrue("Expected enum fold", hasEnum);
    }

    @Test
    public void testHtmlEmbeddedScriptStyleAndRegion() {
        String html = "<!-- #region Head -->\n" +
                "<style>\n" +
                "  .card {\n" +
                "    color: red;\n" +
                "  }\n" +
                "</style>\n" +
                "<!-- #endregion -->\n" +
                "<script>\n" +
                "  function init() {\n" +
                "    return 1;\n" +
                "  }\n" +
                "</script>\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/index.html", 1, "html", html);
        List<FoldingRange> ranges = htmlFoldingProvider.provideFoldingRanges(snapshot, null);

        boolean hasRegion = false;
        boolean hasCssRule = false;
        boolean hasJsFn = false;
        for (FoldingRange fr : ranges) {
            if (fr.startLine == 0 && fr.endLine == 6 && FoldingRangeKind.REGION.equals(fr.kind)
                    && "Head".equals(fr.collapsedText)) {
                hasRegion = true;
            } else if (fr.startLine == 2 && fr.endLine == 3) {
                hasCssRule = true;
            } else if (fr.startLine == 8 && fr.endLine == 9) {
                hasJsFn = true;
            }
        }
        assertTrue("Expected HTML #region fold", hasRegion);
        assertTrue("Expected embedded CSS rule fold", hasCssRule);
        assertTrue("Expected embedded JS function fold", hasJsFn);
    }

    @Test
    public void testCssAndMarkdownCollapsedTextHints() {
        String css = "/* #region Theme */\n" +
                "/*\n" +
                " * Palette\n" +
                " */\n" +
                ".btn {\n" +
                "  display: flex;\n" +
                "}\n" +
                "/* #endregion */\n";
        List<FoldingRange> cssRanges = cssFoldingProvider.provideFoldingRanges(
                new TextSnapshot("file:///src/app.css", 1, "css", css), null);
        boolean hasCssRegion = false;
        boolean hasCssCommentHint = false;
        for (FoldingRange fr : cssRanges) {
            if (fr.startLine == 0 && fr.endLine == 7 && FoldingRangeKind.REGION.equals(fr.kind)
                    && "Theme".equals(fr.collapsedText)) {
                hasCssRegion = true;
            } else if (fr.startLine == 1 && fr.endLine == 3 && FoldingRangeKind.COMMENT.equals(fr.kind)
                    && "/* ... */".equals(fr.collapsedText)) {
                hasCssCommentHint = true;
            }
        }
        assertTrue("Expected CSS #region Theme fold", hasCssRegion);
        assertTrue("Expected CSS comment collapsedText hint", hasCssCommentHint);

        String md = "```java\n" +
                "int x = 1;\n" +
                "int y = 2;\n" +
                "```\n";
        MarkdownFoldingRangeProvider mdProvider = new MarkdownFoldingRangeProvider();
        List<FoldingRange> mdRanges = mdProvider.provideFoldingRanges(
                new TextSnapshot("file:///README.md", 1, "markdown", md), null);
        boolean hasFenceHint = false;
        for (FoldingRange fr : mdRanges) {
            if (fr.startLine == 0 && fr.endLine == 2 && "```java".equals(fr.collapsedText)) {
                hasFenceHint = true;
            }
        }
        assertTrue("Expected Markdown fence collapsedText hint", hasFenceHint);
    }
}
