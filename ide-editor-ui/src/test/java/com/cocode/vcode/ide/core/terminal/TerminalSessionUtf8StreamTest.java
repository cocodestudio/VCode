package com.cocode.vcode.ide.core.terminal;

import android.content.Context;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies UTF-8 multi-byte carry-over buffering across arbitrary read boundaries in TerminalSession.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class TerminalSessionUtf8StreamTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context context;
    private File projectRoot;
    private CharsetDecoder decoder;
    private ByteArrayOutputStream carryOver;

    @Before
    public void setUp() throws IOException {
        context = RuntimeEnvironment.getApplication();
        projectRoot = tempFolder.newFolder("Utf8Proj");
        decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        carryOver = new ByteArrayOutputStream();
    }

    @Test
    public void testTwoByteCharacterSplitAcrossReads() {
        byte[] full = "café!".getBytes(StandardCharsets.UTF_8);
        // 'c','a','f' = 0..3; 'é' = 0xC3, 0xA9 (3..5); '!' = 5..6
        byte[] chunk1 = new byte[]{full[0], full[1], full[2], full[3]};
        byte[] chunk2 = new byte[]{full[4], full[5]};

        String part1 = TerminalSession.decodeUtf8Chunk(chunk1, chunk1.length, carryOver, decoder);
        assertEquals("caf", part1);
        assertEquals(1, carryOver.size());

        String part2 = TerminalSession.decodeUtf8Chunk(chunk2, chunk2.length, carryOver, decoder);
        assertEquals("é!", part2);
        assertEquals(0, carryOver.size());
    }

    @Test
    public void testThreeByteBoxDrawingAndCurrencySplitAtEveryOffset() {
        String source = "┌── € 中文 ──┐";
        byte[] raw = source.getBytes(StandardCharsets.UTF_8);

        // Feed byte-by-byte through decodeUtf8Chunk
        StringBuilder rebuilt = new StringBuilder();
        byte[] oneByte = new byte[1];
        for (byte b : raw) {
            oneByte[0] = b;
            rebuilt.append(TerminalSession.decodeUtf8Chunk(oneByte, 1, carryOver, decoder));
        }
        rebuilt.append(TerminalSession.flushUtf8CarryOver(carryOver, decoder));

        assertEquals(source, rebuilt.toString());
        assertFalse("Must never produce Unicode replacement characters on valid splits",
                rebuilt.toString().contains("\uFFFD"));
    }

    @Test
    public void testFourByteSurrogateEmojiSplitAcrossAllFourBytes() {
        // '🚀' = F0 9F 9A 80, '🎉' = F0 9F 8E 89
        String expected = "Launch 🚀 complete 🎉!";
        byte[] raw = expected.getBytes(StandardCharsets.UTF_8);

        // Split after 2 bytes of first emoji and 3 bytes of second emoji
        int rocketStart = "Launch ".getBytes(StandardCharsets.UTF_8).length;
        int split1 = rocketStart + 2; // cuts F0 9F | 9A 80

        StringBuilder out = new StringBuilder();
        byte[] c1 = slice(raw, 0, split1);
        out.append(TerminalSession.decodeUtf8Chunk(c1, c1.length, carryOver, decoder));
        assertEquals("Launch ", out.toString());
        assertEquals(2, carryOver.size());

        // Single middle continuation byte (0x9A) still leaves emoji incomplete (3 of 4 bytes)
        byte[] c2 = slice(raw, split1, split1 + 1);
        out.append(TerminalSession.decodeUtf8Chunk(c2, c2.length, carryOver, decoder));
        assertEquals("Launch ", out.toString());
        assertEquals(3, carryOver.size());

        // Final byte completes rocket + carries partial party emoji if split again
        int partyStart = "Launch 🚀 complete ".getBytes(StandardCharsets.UTF_8).length;
        int split2 = partyStart + 3; // cuts F0 9F 8E | 89
        byte[] c3 = slice(raw, split1 + 1, split2);
        out.append(TerminalSession.decodeUtf8Chunk(c3, c3.length, carryOver, decoder));
        assertEquals("Launch 🚀 complete ", out.toString());
        assertEquals(3, carryOver.size());

        byte[] c4 = slice(raw, split2, raw.length);
        out.append(TerminalSession.decodeUtf8Chunk(c4, c4.length, carryOver, decoder));
        assertEquals(expected, out.toString());
        assertEquals(0, carryOver.size());
    }

    @Test
    public void testMalformedBytesDoNotStallCarryOverAndRecoverCleanly() {
        // Invalid truncated lead 0xF0 followed by incomplete 0xC3 from 'é' (C3 A9)
        byte[] c1 = new byte[]{(byte) 0xF0, (byte) 0xC3};
        byte[] c2 = new byte[]{(byte) 0xA9, 'o', 'k'};

        String p1 = TerminalSession.decodeUtf8Chunk(c1, c1.length, carryOver, decoder);
        assertEquals("\uFFFD", p1);
        assertEquals(1, carryOver.size());

        String p2 = TerminalSession.decodeUtf8Chunk(c2, c2.length, carryOver, decoder);
        assertEquals("éok", p2);
        assertEquals(0, carryOver.size());

        // Orphaned continuation byte followed by plain ASCII
        byte[] c3 = new byte[]{'a', (byte) 0x80, 'b'};
        String p3 = TerminalSession.decodeUtf8Chunk(c3, c3.length, carryOver, decoder);
        assertEquals("a\uFFFDb", p3);
        assertEquals(0, carryOver.size());

        // Overlong lead 0xC0 or >= 0xF5 flushed cleanly
        byte[] c4 = new byte[]{(byte) 0xF5};
        String p4 = TerminalSession.decodeUtf8Chunk(c4, c4.length, carryOver, decoder);
        assertEquals("\uFFFD", p4);
        assertEquals(0, carryOver.size());
    }

    @Test
    public void testEofFlushesIncompleteTrailingCarryOver() {
        // Incomplete 3-byte UTF-8 prefix left at stream EOF
        byte[] truncated = new byte[]{'O', 'K', (byte) 0xE2, (byte) 0x82};
        String p1 = TerminalSession.decodeUtf8Chunk(truncated, truncated.length, carryOver, decoder);
        assertEquals("OK", p1);
        assertEquals(2, carryOver.size());

        String tail = TerminalSession.flushUtf8CarryOver(carryOver, decoder);
        assertEquals("\uFFFD", tail);
        assertEquals(0, carryOver.size());
    }

    @Test
    public void testLiveDaemonStreamLoopPreservesAnsiAndMultiByteOutputAcrossTinyReads() {
        TerminalSession session = new TerminalSession(context, projectRoot);
        String payload = "\033[32m┌───┐\033[0m\r\n│🚀 €│\r\n└───┘\r\n";
        final byte[] raw = payload.getBytes(StandardCharsets.UTF_8);

        // InputStream yielding 1 to 2 bytes per read() call to force multi-byte splits everywhere
        InputStream chunkedStream = new InputStream() {
            private int offset = 0;

            @Override
            public int read() {
                if (offset >= raw.length) return -1;
                return raw[offset++] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (offset >= raw.length) return -1;
                int n = Math.min(len, Math.min(2, raw.length - offset));
                System.arraycopy(raw, offset, b, off, n);
                offset += n;
                return n;
            }
        };

        session.readTestStream(chunkedStream);
        String terminalText = session.getBuffer().getAllText();

        assertTrue("Box drawing top should be intact", terminalText.contains("┌───┐"));
        assertTrue("Emoji and Euro sign should be intact", terminalText.contains("│🚀 €│"));
        assertTrue("Box drawing bottom should be intact", terminalText.contains("└───┘"));
        assertFalse("Split multi-byte stream must not corrupt characters into U+FFFD",
                terminalText.contains("\uFFFD"));
    }

    @Test
    public void testMultipleSequentialSplitChunksResetCarryOverCleanly() {
        // Split 1: "item " + first 2 bytes of Euro (€ = E2 82 AC)
        byte[] euro = "€".getBytes(StandardCharsets.UTF_8);
        byte[] chunk1 = new byte[]{'i', 't', 'e', 'm', ' ', euro[0], euro[1]};
        String res1 = TerminalSession.decodeUtf8Chunk(chunk1, chunk1.length, carryOver, decoder);
        assertEquals("item ", res1);
        assertEquals(2, carryOver.size());

        // Complete split 1: remaining byte of Euro + suffix " ok"
        byte[] chunk2 = new byte[]{euro[2], ' ', 'o', 'k', ' '};
        String res2 = TerminalSession.decodeUtf8Chunk(chunk2, chunk2.length, carryOver, decoder);
        assertEquals("€ ok ", res2);
        assertEquals(0, carryOver.size());

        // Split 2: new split sequence must not duplicate or accumulate prior carry-over bytes
        byte[] rocket = "🚀".getBytes(StandardCharsets.UTF_8); // 4 bytes
        byte[] chunk3 = new byte[]{rocket[0], rocket[1]};
        String res3 = TerminalSession.decodeUtf8Chunk(chunk3, chunk3.length, carryOver, decoder);
        assertEquals("", res3);
        assertEquals(2, carryOver.size());

        // Complete split 2
        byte[] chunk4 = new byte[]{rocket[2], rocket[3], '!'};
        String res4 = TerminalSession.decodeUtf8Chunk(chunk4, chunk4.length, carryOver, decoder);
        assertEquals("🚀!", res4);
        assertEquals(0, carryOver.size());
    }

    @Test
    public void testMalformedFourByteSequenceForcesFlushWithoutStalling() {
        // Four consecutive invalid continuation/lead bytes that cannot resolve into a UTF-8 sequence
        byte[] malformed = new byte[]{(byte) 0xE0, (byte) 0x80, (byte) 0x80, (byte) 0x80};
        String res = TerminalSession.decodeUtf8Chunk(malformed, malformed.length, carryOver, decoder);
        assertFalse("Malformed 4-byte stream must produce replacement characters", res.isEmpty());
        assertTrue(res.contains("\uFFFD"));
        assertEquals("Carry-over stream must be completely drained on 4-byte flush", 0, carryOver.size());
    }

    private static byte[] slice(byte[] src, int from, int to) {
        byte[] copy = new byte[to - from];
        System.arraycopy(src, from, copy, 0, copy.length);
        return copy;
    }
}
