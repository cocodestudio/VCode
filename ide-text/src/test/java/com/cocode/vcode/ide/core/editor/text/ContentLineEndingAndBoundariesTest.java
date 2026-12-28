package com.cocode.vcode.ide.core.editor.text;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class ContentLineEndingAndBoundariesTest {

    @Test
    public void prepareLoadAndLoadText_normalizesCrlfTracksLineEndingAndRoundTripsFaithfully() {
        Content crlfDoc = new Content();
        Content.LoadedLines loadedCrlf = Content.prepareLoad("alpha\r\nbeta\r\ngamma");
        crlfDoc.applyLoaded(loadedCrlf);

        assertEquals(LineEnding.CRLF, crlfDoc.getLineEnding());
        assertEquals(3, crlfDoc.lineCount());
        assertEquals("alpha\nbeta\ngamma", crlfDoc.getText());
        assertFalse(crlfDoc.getText().contains("\r"));
        assertEquals("alpha\r\nbeta\r\ngamma", crlfDoc.toFullTextWithLineEnding());
        assertEquals("alpha\nbeta\ngamma", crlfDoc.toString(LineEnding.LF));

        Content lfDoc = new Content();
        lfDoc.loadText("one\ntwo\nthree");
        assertEquals(LineEnding.LF, lfDoc.getLineEnding());
        assertEquals("one\ntwo\nthree", lfDoc.toFullTextWithLineEnding());

        Content bareCrDoc = new Content();
        bareCrDoc.loadText("a\rb\rc");
        assertEquals(LineEnding.LF, bareCrDoc.getLineEnding());
        assertEquals(3, bareCrDoc.lineCount());
        assertEquals("a\nb\nc", bareCrDoc.getText());
        assertFalse(bareCrDoc.getText().contains("\r"));
    }

    @Test
    public void insertAndReplace_normalizeIncomingCrlfWithoutCorruptingOffsets() {
        Content doc = new Content("hello world");
        doc.insert(0, 5, "\r\nline2\rline3");
        assertEquals("hello\nline2\nline3 world", doc.getText());
        assertEquals(3, doc.lineCount());
        assertFalse(doc.getText().contains("\r"));

        int expectedLen = "hello\nline2\nline3 world".length();
        assertEquals(expectedLen, doc.totalLength());
        assertEquals(new ContentPosition(1, 0), doc.positionAt(6));

        doc.replace(1, 0, 1, 5, "two\r\nplus");
        assertEquals("hello\ntwo\nplus\nline3 world", doc.getText());
        assertEquals(4, doc.lineCount());
        assertFalse(doc.getText().contains("\r"));
    }

    @Test
    public void stepLeftRightAndSnapBoundary_neverSplitSurrogatePairsOrCrlf() {
        String emoji = "a\uD83D\uDE00b"; // a + 😀 + b (indices: 0='a', 1=high, 2=low, 3='b', 4=end)
        assertEquals(1, TextBoundaries.snapBoundary(emoji, 2, false));
        assertEquals(3, TextBoundaries.snapBoundary(emoji, 2, true));

        assertEquals(1, TextBoundaries.stepRight(emoji, 0));
        assertEquals(3, TextBoundaries.stepRight(emoji, 1));
        assertEquals(4, TextBoundaries.stepRight(emoji, 3));
        assertEquals(4, TextBoundaries.stepRight(emoji, 4));

        assertEquals(3, TextBoundaries.stepLeft(emoji, 4));
        assertEquals(1, TextBoundaries.stepLeft(emoji, 3));
        assertEquals(0, TextBoundaries.stepLeft(emoji, 1));
        assertEquals(0, TextBoundaries.stepLeft(emoji, 0));

        String rawCrlf = "x\r\ny"; // indices: 0='x', 1='\r', 2='\n', 3='y', 4=end
        assertEquals(1, TextBoundaries.snapBoundary(rawCrlf, 2, false));
        assertEquals(3, TextBoundaries.snapBoundary(rawCrlf, 2, true));
        assertEquals(3, TextBoundaries.stepRight(rawCrlf, 1));
        assertEquals(1, TextBoundaries.stepLeft(rawCrlf, 3));
    }

    @Test
    public void offsetByCodePointsClamped_walksEmojiSafelyAndClampsAtEdges() {
        String s = "x\uD83D\uDE00\uD83D\uDE80y"; // x + 😀 + 🚀 + y
        assertEquals(5, TextBoundaries.offsetByCodePointsClamped(s, 0, 3));
        assertEquals(6, TextBoundaries.offsetByCodePointsClamped(s, 0, 100));
        assertEquals(1, TextBoundaries.offsetByCodePointsClamped(s, 6, -3));
        assertEquals(0, TextBoundaries.offsetByCodePointsClamped(s, 6, -100));
        // Starting mid-surrogate snaps in the travel direction before advancing one code point.
        assertEquals(5, TextBoundaries.offsetByCodePointsClamped(s, 2, 1));
        assertEquals(0, TextBoundaries.offsetByCodePointsClamped(s, 2, -1));
    }

    @Test
    public void resolveImeCursorPosition_followsAndroidSpecForPositiveZeroAndNegativePositions() {
        String result = "ab\uD83D\uDE00cd"; // length 6; inserted "ab" at 0
        assertEquals(2, TextBoundaries.resolveImeCursorPosition(0, 2, 1, result));
        // newCursorPosition = 2 lands at index 3 (mid-surrogate) and snaps forward past 😀 to 4.
        assertEquals(4, TextBoundaries.resolveImeCursorPosition(0, 2, 2, result));
        assertEquals(0, TextBoundaries.resolveImeCursorPosition(0, 2, 0, result));
        assertEquals(1, TextBoundaries.resolveImeCursorPosition(2, 2, -1, result));
        assertEquals(0, TextBoundaries.resolveImeCursorPosition(2, 2, -100, result));
        assertEquals(result.length(), TextBoundaries.resolveImeCursorPosition(2, 2, 100, result));

        // Zero-length insert with negative/positive bounds snaps safely off surrogate midpoint.
        assertEquals(2, TextBoundaries.resolveImeCursorPosition(3, 0, 0, result));
    }

    @Test
    public void findWordOrTokenRange_handlesIdentifiersPunctuationRunsWhitespaceAndUnicodeEmoji() {
        String line = "foo_bar ===   \uD83D\uDE00$x";
        // Identifier
        assertEquals(new TextBoundaries.Range(0, 7), TextBoundaries.findWordOrTokenRange(line, 2));
        // Touching identifier end prefers identifier
        assertEquals(new TextBoundaries.Range(0, 7), TextBoundaries.findWordOrTokenRange(line, 7));
        // Punctuation run
        assertEquals(new TextBoundaries.Range(8, 11), TextBoundaries.findWordOrTokenRange(line, 9));
        // Whitespace run
        assertEquals(new TextBoundaries.Range(11, 14), TextBoundaries.findWordOrTokenRange(line, 12));
        // Emoji followed by identifier
        assertEquals(new TextBoundaries.Range(14, 16), TextBoundaries.findWordOrTokenRange(line, 15));
        assertEquals(new TextBoundaries.Range(16, 18), TextBoundaries.findWordOrTokenRange(line, 17));

        // Word jump boundaries remain surrogate-safe
        assertEquals(7, TextBoundaries.findNextWordBoundary(line, 0));
        assertEquals(11, TextBoundaries.findNextWordBoundary(line, 7));
        assertEquals(14, TextBoundaries.findPreviousWordBoundary(line, 16));
    }
}
