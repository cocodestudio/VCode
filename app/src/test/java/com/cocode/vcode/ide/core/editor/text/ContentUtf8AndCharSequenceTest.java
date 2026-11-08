package com.cocode.vcode.ide.core.editor.text;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying Content's parallel Fenwick tree (utf8Bit) and CharSequence implementation.
 */
public class ContentUtf8AndCharSequenceTest {

    @Test
    public void testFenwickPrefixSumAndByteOffsets() {
        // Line 0: "Hello" (5 bytes + 1 newline = 6 bytes)
        // Line 1: "World 🚀" (6 + 4 = 10 bytes + 1 newline = 11 bytes)
        // Line 2: "é" (2 bytes, last line)
        String doc = "Hello\nWorld 🚀\né";
        Content content = new Content(doc);

        assertEquals(3, content.lineCount());

        // queryUtf8PrefixSum(line - 1):
        // line 0 -> queryUtf8PrefixSum(-1) = 0
        assertEquals(0, content.queryUtf8PrefixSum(-1));
        // line 1 -> queryUtf8PrefixSum(0) = 5 + 1 ('\n') = 6
        assertEquals(6, content.queryUtf8PrefixSum(0));
        // line 2 -> queryUtf8PrefixSum(1) = 6 + (10 + 1) = 17
        assertEquals(17, content.queryUtf8PrefixSum(1));

        // getUtf8ByteOffset(line, col):
        assertEquals(0, content.getUtf8ByteOffset(0, 0));
        assertEquals(5, content.getUtf8ByteOffset(0, 5));

        // Line 1 start is at byte 6
        assertEquals(6, content.getUtf8ByteOffset(1, 0));
        // Line 1: "World " -> 6 bytes
        assertEquals(12, content.getUtf8ByteOffset(1, 6));
        // Line 1: "World 🚀" -> 6 + 4 = 10 bytes -> offset 16
        assertEquals(16, content.getUtf8ByteOffset(1, 8));

        // Line 2 start is at byte 17
        assertEquals(17, content.getUtf8ByteOffset(2, 0));
        // Line 2: after 'é' (2 bytes) -> byte 19
        assertEquals(19, content.getUtf8ByteOffset(2, 1));
    }

    @Test
    public void testIncrementalUtf8BitUpdates() {
        Content content = new Content("Line1\nLine2");
        // Line 0: 5 bytes + 1 ('\n') = 6
        // Line 1: 5 bytes
        assertEquals(6, content.queryUtf8PrefixSum(0));

        // Single-line insert on line 0: add emoji " 🚀" (5 bytes: 1 space + 4 surrogate)
        content.insert(0, 5, " 🚀");
        // Line 0 is now 10 bytes + 1 ('\n') = 11
        assertEquals(11, content.queryUtf8PrefixSum(0));

        // Delete " 🚀" from line 0
        content.delete(0, 5, 0, 8);
        assertEquals(6, content.queryUtf8PrefixSum(0));
    }

    @Test
    public void testCharSequenceImplementation() {
        String doc = "abc\ndef\nghi";
        Content content = new Content(doc);

        assertEquals(doc.length(), content.length());
        for (int i = 0; i < doc.length(); i++) {
            assertEquals("Mismatch at index " + i, doc.charAt(i), content.charAt(i));
        }

        assertEquals("bc\nd", content.subSequence(1, 5).toString());
        assertEquals(doc, content.toString());

        // Test regex matching directly on Content CharSequence without calling toString()
        Pattern pattern = Pattern.compile("d[a-z]+");
        Matcher matcher = pattern.matcher(content);
        assertTrue("Regex should match on Content CharSequence", matcher.find());
        assertEquals("def", matcher.group());
        assertEquals(4, matcher.start());
        assertEquals(7, matcher.end());
    }

    @Test
    public void testGetPositionFromOffset() {
        Content content = new Content("hello\nworld");
        ContentPosition pos0 = content.getPositionFromOffset(0);
        assertEquals(0, pos0.line);
        assertEquals(0, pos0.column);

        ContentPosition pos1 = content.getPositionFromOffset(6);
        assertEquals(1, pos1.line);
        assertEquals(0, pos1.column);

        ContentPosition out = new ContentPosition(0, 0);
        content.getPositionFromOffset(7, out);
        assertEquals(1, out.line);
        assertEquals(1, out.column);
    }
}

