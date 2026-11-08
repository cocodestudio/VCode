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
}

