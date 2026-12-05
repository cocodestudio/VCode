package com.cocode.vcode.ide.core.editor.text;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;

/**
 * Unit tests for UTF-8 byte length tracking and column-to-byte offset mapping in {@link ContentLine}.
 */
public class ContentLineUtf8Test {

    @Test
    public void testEmptyLine() {
        ContentLine line = new ContentLine();
        assertEquals(0, line.length());
        assertEquals(0, line.getUtf8ByteLength());
        assertEquals(0, line.getUtf8ByteOffset(0));
    }

    @Test
    public void testAsciiLine() {
        String str = "Hello, World!";
        ContentLine line = new ContentLine(str);
        assertEquals(str.length(), line.length());
        assertEquals(str.getBytes(StandardCharsets.UTF_8).length, line.getUtf8ByteLength());
        for (int i = 0; i <= str.length(); i++) {
            assertEquals(i, line.getUtf8ByteOffset(i));
        }
    }

    @Test
    public void testMultiByteAndSurrogatePairs() {
        // 'A' -> 1 byte (0x41 <= 0x7F)
        // 'é' -> 2 bytes (0x00E9 <= 0x7FF)
        // '中' -> 3 bytes (0x4E2D BMP)
        // '🚀' (U+1F680) -> surrogate pair \uD83D\uDE80 -> 4 bytes
        String str = "Aé中🚀B";
        ContentLine line = new ContentLine(str);

        // UTF-16 code units:
        // index 0: 'A'
        // index 1: 'é'
        // index 2: '中'
        // index 3: '\uD83D' (high surrogate)
        // index 4: '\uDE80' (low surrogate)
        // index 5: 'B'
        assertEquals(6, line.length());

        // UTF-8 bytes:
        // 'A' = 1 byte
        // 'é' = 2 bytes
        // '中' = 3 bytes
        // '🚀' = 4 bytes
        // 'B' = 1 byte
        // Total = 1 + 2 + 3 + 4 + 1 = 11 bytes
        int expectedTotalBytes = str.getBytes(StandardCharsets.UTF_8).length;
        assertEquals(11, expectedTotalBytes);
        assertEquals(expectedTotalBytes, line.getUtf8ByteLength());

        assertEquals(0, line.getUtf8ByteOffset(0));
        assertEquals(1, line.getUtf8ByteOffset(1)); // after 'A'
        assertEquals(3, line.getUtf8ByteOffset(2)); // after 'é'
        assertEquals(6, line.getUtf8ByteOffset(3)); // after '中'
        // Between high and low surrogate: high surrogate adds 4 bytes
        assertEquals(10, line.getUtf8ByteOffset(4));
        assertEquals(10, line.getUtf8ByteOffset(5)); // after low surrogate ('🚀')
        assertEquals(11, line.getUtf8ByteOffset(6)); // after 'B'
    }

    @Test
    public void testIncrementalInsertAndDelete() {
        ContentLine line = new ContentLine("Hello");
        assertEquals(5, line.getUtf8ByteLength());

        // Insert surrogate pair in the middle
        line.insert(5, " 🚀");
        // "Hello 🚀" -> 5 + 1 + 4 = 10 bytes
        assertEquals(10, line.getUtf8ByteLength());

        // Insert 2-byte and 3-byte characters
        line.insert(0, "é中");
        // "é中Hello 🚀" -> 2 + 3 + 10 = 15 bytes
        assertEquals(15, line.getUtf8ByteLength());

        // Delete 'é' (2 bytes)
        line.delete(0, 1);
        assertEquals(13, line.getUtf8ByteLength());

        // Delete surrogate pair '🚀' at end
        int rocketStart = line.length() - 2;
        line.delete(rocketStart, line.length());
        // Remaining: "中Hello " -> 3 + 5 + 1 = 9 bytes
        assertEquals(9, line.getUtf8ByteLength());
    }

    @Test
    public void testAppendFromUpdatesUtf8Len() {
        ContentLine line1 = new ContentLine("Hello");
        ContentLine line2 = new ContentLine(" 🌍");

        line1.appendFrom(line2, 0);
        // "Hello 🌍" -> 5 + 1 + 4 = 10 bytes
        assertEquals(10, line1.getUtf8ByteLength());
        assertEquals(10, line1.getUtf8ByteOffset(line1.length()));
    }

    @Test
    public void testSurrogatePairSplitAndJoinAtEditBoundaries() {
        // Isolated surrogates encode as 3 bytes each in UTF-8/WTF-8.
        ContentLine highOnly = new ContentLine("\uD83D");
        assertEquals(3, highOnly.getUtf8ByteLength());
        assertEquals(3, highOnly.getUtf8ByteOffset(1));

        ContentLine lowOnly = new ContentLine("\uDE80");
        assertEquals(3, lowOnly.getUtf8ByteLength());
        assertEquals(3, lowOnly.getUtf8ByteOffset(1));

        // Completing an isolated high surrogate with a low surrogate forms a 4-byte pair (+1 byte).
        highOnly.insert(1, "\uDE80");
        assertEquals("🚀", highOnly.toLineString());
        assertEquals(4, highOnly.getUtf8ByteLength());
        assertEquals(4, highOnly.getUtf8ByteOffset(2));

        // Completing an isolated low surrogate by inserting a high surrogate in front -> 4 bytes.
        lowOnly.insert(0, "\uD83D");
        assertEquals("🚀", lowOnly.toLineString());
        assertEquals(4, lowOnly.getUtf8ByteLength());

        // Splitting an existing surrogate pair with an ASCII char turns 4 bytes into 3 + 1 + 3 = 7.
        ContentLine split = new ContentLine("🚀");
        split.insert(1, "a");
        assertEquals(7, split.getUtf8ByteLength());
        assertEquals(0, split.getUtf8ByteOffset(0));
        assertEquals(3, split.getUtf8ByteOffset(1));
        assertEquals(4, split.getUtf8ByteOffset(2));
        assertEquals(7, split.getUtf8ByteOffset(3));

        // Deleting the inserted separator re-joins the surrogate pair back to 4 bytes.
        split.delete(1, 2);
        assertEquals("🚀", split.toLineString());
        assertEquals(4, split.getUtf8ByteLength());
        assertEquals(4, split.getUtf8ByteOffset(2));

        // Deleting half of a surrogate pair leaves a 3-byte isolated surrogate.
        ContentLine dropLow = new ContentLine("🚀");
        dropLow.delete(1, 2);
        assertEquals(3, dropLow.getUtf8ByteLength());
        assertEquals(3, dropLow.getUtf8ByteOffset(1));

        ContentLine dropHigh = new ContentLine("🚀");
        dropHigh.delete(0, 1);
        assertEquals(3, dropHigh.getUtf8ByteLength());
        assertEquals(3, dropHigh.getUtf8ByteOffset(1));

        // Appending a low surrogate onto a trailing high surrogate via appendFrom -> 4 bytes total.
        ContentLine tailHigh = new ContentLine("a\uD83D");
        ContentLine headLow = new ContentLine("\uDE80b");
        assertEquals(4, tailHigh.getUtf8ByteLength());
        assertEquals(4, headLow.getUtf8ByteLength());
        tailHigh.appendFrom(headLow, 0);
        assertEquals("a🚀b", tailHigh.toLineString());
        assertEquals(6, tailHigh.getUtf8ByteLength());
        assertEquals(6, tailHigh.getUtf8ByteOffset(tailHigh.length()));
    }

    @Test
    public void testGetUtf8ByteOffsetFastPathsAndBoundaryClamping() {
        ContentLine ascii = new ContentLine("abcdef");
        assertEquals(0, ascii.getUtf8ByteOffset(-3));
        assertEquals(0, ascii.getUtf8ByteOffset(0));
        assertEquals(6, ascii.getUtf8ByteOffset(6));
        assertEquals(6, ascii.getUtf8ByteOffset(999));

        ContentLine multiByte = new ContentLine("aé🚀b");
        assertEquals(0, multiByte.getUtf8ByteOffset(-1));
        assertEquals(0, multiByte.getUtf8ByteOffset(0));
        assertEquals(1, multiByte.getUtf8ByteOffset(1));
        assertEquals(3, multiByte.getUtf8ByteOffset(2));
        assertEquals(7, multiByte.getUtf8ByteOffset(4));
        assertEquals(multiByte.getUtf8ByteLength(), multiByte.getUtf8ByteOffset(multiByte.length()));
        assertEquals(multiByte.getUtf8ByteLength(), multiByte.getUtf8ByteOffset(multiByte.length() + 50));
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void testCharAtNegativeThrows() {
        ContentLine line = new ContentLine("hello");
        line.charAt(-1);
    }

    @Test(expected = IndexOutOfBoundsException.class)
    public void testCharAtLengthThrows() {
        ContentLine line = new ContentLine("hello");
        line.charAt(5);
    }

    @Test
    public void testCharAtValidReturnsChar() {
        ContentLine line = new ContentLine("hello");
        assertEquals('h', line.charAt(0));
        assertEquals('o', line.charAt(4));
    }
}

