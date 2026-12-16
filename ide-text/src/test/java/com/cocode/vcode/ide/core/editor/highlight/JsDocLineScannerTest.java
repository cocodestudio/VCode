package com.cocode.vcode.ide.core.editor.highlight;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM unit tests for {@link JsDocLineScanner}.
 */
public class JsDocLineScannerTest {

    private static final int C_COMMENT = 0xFF565F89;
    private static final int C_KEYWORD = 0xFF6340E0;
    private static final int C_TYPE = 0xFF2463D6;
    private static final int C_OP = 0xFF0B7285;
    private static final int C_STR = 0xFF1A7F37;
    private static final int C_NUM = 0xFFB84A00;
    private static final int C_BOOL = 0xFFC14661;
    private static final int C_ATTR = 0xFF8A5A00;

    private static final JsDocLineScanner.JsDocColors COLORS = new JsDocLineScanner.JsDocColors(
            C_COMMENT, C_KEYWORD, C_TYPE, C_OP, C_STR, C_NUM, C_BOOL, C_ATTR);

    private static void assertNonOverlappingAndSorted(List<HighlightToken> tokens, int lineLen) {
        int prevEnd = 0;
        for (HighlightToken t : tokens) {
            assertTrue("startCol (" + t.startCol + ") must be >= prevEnd (" + prevEnd + ")", t.startCol >= prevEnd);
            assertTrue("endCol (" + t.endCol + ") must be > startCol (" + t.startCol + ")", t.endCol > t.startCol);
            assertTrue("endCol (" + t.endCol + ") must be <= lineLen (" + lineLen + ")", t.endCol <= lineLen);
            prevEnd = t.endCol;
        }
    }

    private static boolean hasToken(List<HighlightToken> tokens, String line, String slice, int expectedType) {
        int idx = line.indexOf(slice);
        if (idx < 0) return false;
        int end = idx + slice.length();
        for (HighlightToken t : tokens) {
            if (t.startCol == idx && t.endCol == end && t.tokenType == expectedType) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void testIsJsDocOpenerDistinguishesRealJsDocFromPlainAndBannerComments() {
        assertTrue(JsDocLineScanner.isJsDocOpener("/**", 0));
        assertTrue(JsDocLineScanner.isJsDocOpener("/** ", 0));
        assertTrue(JsDocLineScanner.isJsDocOpener("  /** @type {number} */", 2));

        assertFalse(JsDocLineScanner.isJsDocOpener("/* @param {string} x */", 0));
        assertFalse(JsDocLineScanner.isJsDocOpener("/**/", 0));
        assertFalse(JsDocLineScanner.isJsDocOpener("/****/", 0));
        assertFalse(JsDocLineScanner.isJsDocOpener("/*** banner", 0));
        assertFalse(JsDocLineScanner.isJsDocOpener("// /**", 0));
    }

    @Test
    public void testBlockTagsAndComplexTypes() {
        String line = " * @param {Promise<Record<string, User>>} users - List of users";
        List<HighlightToken> out = new ArrayList<>();
        int depth = JsDocLineScanner.scanLine(0, line, 0, line.length(), 0, COLORS, out);

        assertEquals(0, depth);
        assertNonOverlappingAndSorted(out, line.length());
        assertTrue(hasToken(out, line, "@param", HighlightToken.TYPE_KEYWORD));
        assertTrue(hasToken(out, line, "Promise", HighlightToken.TYPE_TYPE));
        assertTrue(hasToken(out, line, "Record", HighlightToken.TYPE_TYPE));
        assertTrue(hasToken(out, line, "string", HighlightToken.TYPE_TYPE));
        assertTrue(hasToken(out, line, "User", HighlightToken.TYPE_TYPE));
        assertTrue(hasToken(out, line, "users", HighlightToken.TYPE_ATTRIBUTE));
        assertTrue(hasToken(out, line, "-", HighlightToken.TYPE_OPERATOR));
    }

    @Test
    public void testTsDirectivesUnionsNullableRestAndLiterals() {
        String l1 = " * @type {?string | 'click' | 0 | true | ...HTMLElement}";
        List<HighlightToken> out1 = new ArrayList<>();
        JsDocLineScanner.scanLine(0, l1, 0, l1.length(), 0, COLORS, out1);
        assertNonOverlappingAndSorted(out1, l1.length());
        assertTrue(hasToken(out1, l1, "@type", HighlightToken.TYPE_KEYWORD));
        assertTrue(hasToken(out1, l1, "string", HighlightToken.TYPE_TYPE));
        assertTrue(hasToken(out1, l1, "'click'", HighlightToken.TYPE_STRING));
        assertTrue(hasToken(out1, l1, "0", HighlightToken.TYPE_NUMBER));
        assertTrue(hasToken(out1, l1, "true", HighlightToken.TYPE_BOOLEAN));
        assertTrue(hasToken(out1, l1, "HTMLElement", HighlightToken.TYPE_TYPE));

        String l2 = " * @ts-expect-error legacy overload";
        List<HighlightToken> out2 = new ArrayList<>();
        JsDocLineScanner.scanLine(1, l2, 0, l2.length(), 0, COLORS, out2);
        assertNonOverlappingAndSorted(out2, l2.length());
        assertTrue(hasToken(out2, l2, "@ts-expect-error", HighlightToken.TYPE_KEYWORD));
    }

    @Test
    public void testMultiLineObjectTypeAndOptionalParamDefaults() {
        String l0 = " * @param {{";
        String l1 = " *   id: string,";
        String l2 = " *   count?: number";
        String l3 = " * }} [opts.config=\"dark\"] - Options";

        List<HighlightToken> t0 = new ArrayList<>();
        int d0 = JsDocLineScanner.scanLine(0, l0, 0, l0.length(), 0, COLORS, t0);
        assertEquals(2, d0);
        assertNonOverlappingAndSorted(t0, l0.length());

        List<HighlightToken> t1 = new ArrayList<>();
        int d1 = JsDocLineScanner.scanLine(1, l1, 0, l1.length(), d0, COLORS, t1);
        assertEquals(2, d1);
        assertNonOverlappingAndSorted(t1, l1.length());
        assertTrue(hasToken(t1, l1, "string", HighlightToken.TYPE_TYPE));

        List<HighlightToken> t2 = new ArrayList<>();
        int d2 = JsDocLineScanner.scanLine(2, l2, 0, l2.length(), d1, COLORS, t2);
        assertEquals(2, d2);
        assertNonOverlappingAndSorted(t2, l2.length());
        assertTrue(hasToken(t2, l2, "number", HighlightToken.TYPE_TYPE));

        List<HighlightToken> t3 = new ArrayList<>();
        int d3 = JsDocLineScanner.scanLine(3, l3, 0, l3.length(), d2, COLORS, t3);
        assertEquals(0, d3);
        assertNonOverlappingAndSorted(t3, l3.length());
        assertTrue(hasToken(t3, l3, "opts", HighlightToken.TYPE_ATTRIBUTE));
        assertTrue(hasToken(t3, l3, "config", HighlightToken.TYPE_ATTRIBUTE));
        assertTrue(hasToken(t3, l3, "\"dark\"", HighlightToken.TYPE_STRING));
    }

    @Test
    public void testTemplateAccessInlineTagsAndInlineCode() {
        String tLine = " * @template T, K, V";
        List<HighlightToken> tOut = new ArrayList<>();
        JsDocLineScanner.scanLine(0, tLine, 0, tLine.length(), 0, COLORS, tOut);
        assertTrue(hasToken(tOut, tLine, "@template", HighlightToken.TYPE_KEYWORD));
        assertTrue(hasToken(tOut, tLine, "T", HighlightToken.TYPE_ATTRIBUTE));
        assertTrue(hasToken(tOut, tLine, "K", HighlightToken.TYPE_ATTRIBUTE));
        assertTrue(hasToken(tOut, tLine, "V", HighlightToken.TYPE_ATTRIBUTE));

        String aLine = " * @access private";
        List<HighlightToken> aOut = new ArrayList<>();
        JsDocLineScanner.scanLine(1, aLine, 0, aLine.length(), 0, COLORS, aOut);
        assertTrue(hasToken(aOut, aLine, "@access", HighlightToken.TYPE_KEYWORD));
        assertTrue(hasToken(aOut, aLine, "private", HighlightToken.TYPE_KEYWORD));

        String pLine = " * Calls {@link MyClass#run | Run helper} with `const x = 1` or {@linkplain https://example.com}";
        List<HighlightToken> pOut = new ArrayList<>();
        JsDocLineScanner.scanLine(2, pLine, 0, pLine.length(), 0, COLORS, pOut);
        assertNonOverlappingAndSorted(pOut, pLine.length());
        assertTrue(hasToken(pOut, pLine, "@link", HighlightToken.TYPE_KEYWORD));
        assertTrue(hasToken(pOut, pLine, "MyClass#run", HighlightToken.TYPE_ATTRIBUTE));
        assertTrue(hasToken(pOut, pLine, "`const x = 1`", HighlightToken.TYPE_STRING));
        assertTrue(hasToken(pOut, pLine, "@linkplain", HighlightToken.TYPE_KEYWORD));
        assertTrue(hasToken(pOut, pLine, "https://example.com", HighlightToken.TYPE_STRING));
    }
}
