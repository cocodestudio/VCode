package com.cocode.vcode.ide.ui.preview;

import com.cocode.vcode.ide.core.console.ConsoleLogEntry;
import com.cocode.vcode.ide.core.console.LiveConsoleManager;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Verifies ring-buffer bounds, pending queue caps, and per-message truncation for
 * {@link ConsoleLogBuffer} and {@link LiveConsoleManager}.
 */
public class PreviewConsoleBatchingTest {

    @Before
    public void setUp() {
        LiveConsoleManager.resetForTest();
    }

    @After
    public void tearDown() {
        LiveConsoleManager.resetForTest();
    }

    @Test
    public void thousandMessagesAreCappedAtMaxConsoleLinesWithAccurateOmittedCount() {
        ConsoleLogBuffer buffer = new ConsoleLogBuffer();
        for (int i = 0; i < 1000; i++) {
            buffer.enqueue(ConsoleLogEntry.Level.LOG, "msg-" + i, 1000L + i, "", false, false);
        }

        ConsoleSnapshot snapshot = buffer.drainIntoDisplayed();
        assertEquals(ConsoleLogBuffer.MAX_CONSOLE_LINES, snapshot.getEntries().size());
        assertEquals(1000, snapshot.getTotalReceived());
        assertEquals(1000 - ConsoleLogBuffer.MAX_CONSOLE_LINES, snapshot.getOmittedCount());
        assertEquals("msg-599", snapshot.getEntries().get(snapshot.getEntries().size() - 1).getMessage());
    }

    @Test
    public void oversizedConsoleMessageIsTruncated() {
        StringBuilder huge = new StringBuilder(10_000);
        for (int i = 0; i < 10_000; i++) {
            huge.append('A');
        }

        ConsoleLogBuffer buffer = new ConsoleLogBuffer();
        buffer.enqueue(ConsoleLogEntry.Level.LOG, huge.toString(), 1234L, "", false, false);
        ConsoleSnapshot snapshot = buffer.drainIntoDisplayed();

        String stored = snapshot.getEntries().get(0).getMessage();
        assertEquals(ConsoleLogBuffer.MAX_MESSAGE_LENGTH, stored.length());
        assertTrue(stored.endsWith("… (truncated)"));
    }

    @Test
    public void liveConsoleManagerTruncatesOversizedMessagesAndCapsCapacity() {
        LiveConsoleManager manager = new LiveConsoleManager();
        StringBuilder huge = new StringBuilder(5_000);
        for (int i = 0; i < 5_000; i++) {
            huge.append('B');
        }

        for (int i = 0; i < 550; i++) {
            manager.addLog(new ConsoleLogEntry(
                    ConsoleLogEntry.Level.LOG,
                    i == 549 ? huge.toString() : "line-" + i,
                    1000L + i,
                    "app.js:1"
            ));
        }

        assertEquals(500, manager.getSnapshot().size());
        String lastMsg = manager.getSnapshot().get(499).getMessage();
        assertEquals(2_000, lastMsg.length());
        assertTrue(lastMsg.endsWith("… (truncated)"));
    }
}
