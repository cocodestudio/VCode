package com.cocode.vcode.ide.views;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying WordWrapHelper tab expansion and surrogate pair guard.
 */
public class WordWrapHelperTabAndSurrogateTest {

    @Test
    public void testWordWrapExpandsTabs() {
        // Line has tabs: "\t\tHello World"
        // With tabSize = 4, first "\t" advances to 4, second "\t" advances to 8.
        // "\t\tHello " is 8 + 6 = 14 cols.
        // "World" adds 5 cols -> total visual width = 19 cols.
        String line = "\t\tHello World";
        int charsPerRow = 16; // Must wrap because visual width 19 > 16

        int[] breaks = WordWrapHelper.computeLineWrapBreaks(line, line.length(), charsPerRow, 4);
        assertNotNull("Line with expanded tabs exceeding charsPerRow should wrap", breaks);
        assertTrue(breaks.length >= 2);

        // Break should occur at word boundary before "World"
        int sr0Start = WordWrapHelper.getSubRowStart(breaks, 0);
        int sr0End = WordWrapHelper.getSubRowEnd(breaks, 0, line.length());
        assertEquals("\t\tHello ", line.substring(sr0Start, sr0End));
    }

    @Test
    public void testSurrogatePairNeverSplitByWrapBreak() {
        // Line with surrogate pairs placed near the wrapping threshold
        // "ABCDEF 🚀🚀🚀 XYZ"
        // '🚀' is surrogate pair \uD83D\uDE80
        String line = "ABCDEF 🚀🚀🚀 XYZ";
        int charsPerRow = 10;

        int[] breaks = WordWrapHelper.computeLineWrapBreaks(line, line.length(), charsPerRow, 4);
        assertNotNull("Line should wrap", breaks);

        for (int sr = 0; sr < breaks.length; sr++) {
            int breakCol = breaks[sr];
            if (breakCol > 0 && breakCol < line.length()) {
                char ch = line.charAt(breakCol);
                assertTrue("Wrap break must never land on a low surrogate", !Character.isLowSurrogate(ch));
                char prev = line.charAt(breakCol - 1);
                assertTrue("Wrap break must never split after a high surrogate", !Character.isHighSurrogate(prev));
            }
        }
    }
}
