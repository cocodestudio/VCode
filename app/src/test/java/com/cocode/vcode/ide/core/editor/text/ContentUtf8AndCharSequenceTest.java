package com.cocode.vcode.ide.core.editor.text;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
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

    @Test
    public void testSequentialAndRandomCharAtAcrossEmptyAndMultilineLines() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            if (i % 7 == 0) {
                sb.append('\n'); // empty line
            } else {
                sb.append("line_").append(i).append("_value\n");
            }
        }
        sb.append("tail");
        String doc = sb.toString();
        Content content = new Content(doc);

        // Full sequential forward scan exercises same-line + next-line cache hits
        for (int i = 0; i < doc.length(); i++) {
            assertEquals("Sequential mismatch at " + i, doc.charAt(i), content.charAt(i));
        }

        // Random backward/forward jumps
        int[] probes = {doc.length() - 1, 0, doc.length() / 2, 17, doc.length() - 5, 1, 0};
        for (int p : probes) {
            assertEquals("Jump mismatch at " + p, doc.charAt(p), content.charAt(p));
        }

        // Mutate document and confirm CursorCache invalidates cleanly
        content.insert(3, 0, "INSERTED\n");
        String updated = content.toString();
        for (int i = 0; i < updated.length(); i++) {
            assertEquals("Post-mutation mismatch at " + i, updated.charAt(i), content.charAt(i));
        }

        // Regex across Content using Pattern.matcher
        Matcher m = Pattern.compile("line_150_value").matcher(content);
        assertTrue(m.find());
        assertEquals("line_150_value", m.group());
    }

    @Test
    public void testSubSequenceReturnsZeroCopyView() {
        Content content = new Content("alpha\nbeta\ngamma");
        CharSequence slice = content.subSequence(3, 13); // "ha\nbeta\nga"
        assertEquals(10, slice.length());
        assertEquals("ha\nbeta\nga", slice.toString());
        for (int i = 0; i < slice.length(); i++) {
            assertEquals("ha\nbeta\nga".charAt(i), slice.charAt(i));
        }

        // Nested subSequence stays lightweight and accurate
        CharSequence nested = slice.subSequence(3, 7);
        assertEquals(4, nested.length());
        assertEquals("beta", nested.toString());
        assertEquals("", content.subSequence(4, 4));
    }

    @Test
    public void testContentSurrogateSplitAndMergeUtf8Consistency() {
        Content content = new Content("A🚀B");
        assertEquals(6, content.getUtf8ByteOffset(0, 4));

        // Splitting surrogate pair across a newline via Content.insert leaves 3-byte surrogates on each line
        content.insert(0, 2, "\n");
        assertEquals(2, content.lineCount());
        assertEquals(4, content.getLine(0).getUtf8ByteLength()); // "A" (1) + lone high surrogate (3)
        assertEquals(4, content.getLine(1).getUtf8ByteLength()); // lone low surrogate (3) + "B" (1)
        assertEquals(5, content.queryUtf8PrefixSum(0)); // line 0 (4) + '\n' (1)
        assertEquals(5, content.getUtf8ByteOffset(1, 0));

        // Deleting the newline rejoins the surrogate pair into 4 bytes again
        content.delete(0, 2, 1, 0);
        assertEquals("A🚀B", content.toString());
        assertEquals(1, content.lineCount());
        assertEquals(6, content.getLine(0).getUtf8ByteLength());
    }

    @Test
    public void testThreadLocalCursorCacheIsolationAndConcurrentVersionBump() throws Exception {
        StringBuilder initial = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            initial.append("row_").append(i).append("_content\n");
        }
        Content content = new Content(initial.toString());

        // Scan half on main thread so main thread's CursorCache sits around middle of doc,
        // then mutate and verify both threads observe consistent post-mutation characters.
        assertEquals('r', content.charAt(0));
        int mid = content.length() / 2;
        content.charAt(mid);

        AtomicReference<Throwable> workerError = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                for (int round = 0; round < 5; round++) {
                    String snapshot;
                    content.acquireReadLock();
                    try {
                        snapshot = content.getText();
                        int len = content.length();
                        assertEquals(snapshot.length(), len);
                        for (int i = 0; i < len; i++) {
                            assertEquals(snapshot.charAt(i), content.charAt(i));
                        }
                    } finally {
                        content.releaseReadLock();
                    }
                    Thread.yield();
                }
            } catch (Throwable t) {
                workerError.set(t);
            }
        });
        worker.start();
        for (int r = 0; r < 5; r++) {
            content.insert(r, 0, "// prefix\n");
        }
        worker.join(5000);
        if (workerError.get() != null) {
            throw new AssertionError("Concurrent reader failed", workerError.get());
        }

        String finalDoc = content.toString();
        for (int i = 0; i < finalDoc.length(); i++) {
            assertEquals("Post-concurrent mismatch at " + i, finalDoc.charAt(i), content.charAt(i));
        }
    }

    @Test
    public void testBackwardSingleLineAndJumpCharAt() {
        String doc = "first\n\n中🚀\nend\n";
        Content content = new Content(doc);

        // Prime CursorCache at the end of the document, then step strictly backward char by char.
        assertEquals(doc.length(), content.length());
        assertEquals('\n', content.charAt(doc.length() - 1));
        for (int i = doc.length() - 1; i >= 0; i--) {
            assertEquals("Backward sequential mismatch at " + i, doc.charAt(i), content.charAt(i));
        }

        // Jump to the end and verify multi-line backward jumps fall back cleanly to positionAtLocked.
        assertEquals('\n', content.charAt(doc.length() - 1));
        assertEquals('i', content.charAt(1)); // jumps across empty line + CJK/surrogate line back to line 0
        assertEquals("🚀", content.subSequence(8, 10).toString());
        assertEquals(doc.charAt(8), content.charAt(8));
        assertEquals(doc.charAt(9), content.charAt(9));
        assertEquals('\n', content.charAt(6)); // empty line 1
        assertEquals('n', content.charAt(12)); // last text line 3
        assertEquals('s', content.charAt(3)); // backward multi-line jump back to line 0
    }

    @Test
    public void testContentSubSequenceToStringBulkEdgeCases() {
        String doc = "alpha\n\nbeta 🚀\ngamma\n";
        Content content = new Content(doc);

        assertEquals("", content.subSequence(0, 0).toString());
        assertEquals("", content.subSequence(doc.length(), doc.length()).toString());
        assertEquals("alpha", content.subSequence(0, 5).toString());
        assertEquals("pha\n\nbeta 🚀\ngam", content.subSequence(2, 18).toString());
        assertEquals("gamma\n", content.subSequence(15, doc.length()).toString());

        CharSequence multi = content.subSequence(5, doc.length());
        assertEquals("\n\nbeta 🚀\ngamma\n", multi.toString());
        assertEquals("\nbeta 🚀\nga", multi.subSequence(1, 12).toString());

        content.insert(1, 0, "inserted");
        assertEquals("\ninserted", content.subSequence(5, 14).toString());
    }
}

