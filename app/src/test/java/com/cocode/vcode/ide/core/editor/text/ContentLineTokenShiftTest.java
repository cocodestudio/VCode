package com.cocode.vcode.ide.core.editor.text;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

/**
 * Verifies synchronous token shifting on insert/delete mutations in {@link ContentLine}
 * and copy-on-write safety for concurrent canvas readers.
 */
public class ContentLineTokenShiftTest {

    private static HighlightToken tok(int start, int end, int color) {
        return new HighlightToken(0, start, end, color, HighlightToken.TYPE_KEYWORD, false, false, 0, null);
    }

    @Test
    public void testShiftTokensOnInsertShiftsLaterAndExtendsEnclosingToken() {
        ContentLine line = new ContentLine("const value = 42;");
        List<HighlightToken> initial = new ArrayList<>();
        initial.add(tok(0, 5, 1));   // "const"
        initial.add(tok(6, 11, 2));  // "value"
        initial.add(tok(14, 16, 3)); // "42"
        line.setTokens(initial);
        assertFalse(line.isTokensDirty());

        // Insert inside "const" boundary? No — insert 3 chars strictly inside "value" (col 8).
        line.shiftTokensOnInsert(8, 3);

        List<HighlightToken> updated = line.getTokens();
        assertNotNull(updated);
        assertNotSame("Shifting must replace list reference rather than mutating in place", initial, updated);
        assertEquals("Original snapshot held by renderer must remain untouched", 6, initial.get(1).startCol);
        assertEquals("Original snapshot held by renderer must remain untouched", 11, initial.get(1).endCol);

        // "const" before col 8 is unchanged
        assertEquals(0, updated.get(0).startCol);
        assertEquals(5, updated.get(0).endCol);
        // "value" spans across col 8 -> grows to [6, 14)
        assertEquals(6, updated.get(1).startCol);
        assertEquals(14, updated.get(1).endCol);
        // "42" after col 8 shifts right by +3 -> [17, 19)
        assertEquals(17, updated.get(2).startCol);
        assertEquals(19, updated.get(2).endCol);

        // Insert at start boundary of "const" (col 0) shifts everything right
        line.shiftTokensOnInsert(0, 2);
        List<HighlightToken> afterPrefix = line.getTokens();
        assertEquals(2, afterPrefix.get(0).startCol);
        assertEquals(7, afterPrefix.get(0).endCol);
        assertEquals(8, afterPrefix.get(1).startCol);
        assertEquals(16, afterPrefix.get(1).endCol);
    }

    @Test
    public void testShiftTokensOnDeleteShrinksPrunesAndShifts() {
        ContentLine line = new ContentLine("let alpha = 100;");
        List<HighlightToken> initial = new ArrayList<>();
        initial.add(tok(0, 3, 1));   // "let"
        initial.add(tok(4, 9, 2));   // "alpha"
        initial.add(tok(12, 15, 3)); // "100"
        line.setTokens(initial);

        // Delete [2, 6): cuts tail of "let" (col 2..3) and head of "alpha" (col 4..6)
        line.shiftTokensOnDelete(2, 4);

        List<HighlightToken> updated = line.getTokens();
        assertNotNull(updated);
        assertNotSame(initial, updated);
        assertEquals(3, updated.size());

        // "let" [0, 3) overlapping [2, 6) trims to [0, 2)
        assertEquals(0, updated.get(0).startCol);
        assertEquals(2, updated.get(0).endCol);
        // "alpha" [4, 9) overlapping [2, 6) trims left part down to col 2 and shifts end (9 - 4 = 5)
        assertEquals(2, updated.get(1).startCol);
        assertEquals(5, updated.get(1).endCol);
        // "100" after col 6 shifts left by 4 -> [8, 11)
        assertEquals(8, updated.get(2).startCol);
        assertEquals(11, updated.get(2).endCol);

        // Now delete across all of [0, 6) -> prunes "let" and "alpha" completely, shifts "100" left by 6 -> [2, 5)
        line.shiftTokensOnDelete(0, 6);
        List<HighlightToken> pruned = line.getTokens();
        assertEquals(1, pruned.size());
        assertEquals(2, pruned.get(0).startCol);
        assertEquals(5, pruned.get(0).endCol);
    }

    @Test
    public void testContentLineInsertAndDeleteSynchronouslyShiftTokensAndMarkDirty() {
        ContentLine line = new ContentLine("const x = 1;");
        List<HighlightToken> tokens = new ArrayList<>();
        tokens.add(tok(0, 5, 1));  // "const"
        tokens.add(tok(10, 11, 3)); // "1"
        line.setTokens(tokens);
        assertFalse(line.isTokensDirty());

        line.insert(6, "var_");
        assertTrue("Line insert must mark tokens dirty for background re-parse", line.isTokensDirty());
        List<HighlightToken> afterInsert = line.getTokens();
        assertNotNull(afterInsert);
        assertEquals(0, afterInsert.get(0).startCol);
        assertEquals(5, afterInsert.get(0).endCol);
        assertEquals(14, afterInsert.get(1).startCol);
        assertEquals(15, afterInsert.get(1).endCol);

        line.setTokens(afterInsert);
        assertFalse(line.isTokensDirty());

        line.delete(6, 10);
        assertTrue("Line delete must mark tokens dirty for background re-parse", line.isTokensDirty());
        List<HighlightToken> afterDelete = line.getTokens();
        assertNotNull(afterDelete);
        assertEquals(10, afterDelete.get(1).startCol);
        assertEquals(11, afterDelete.get(1).endCol);
    }
}

