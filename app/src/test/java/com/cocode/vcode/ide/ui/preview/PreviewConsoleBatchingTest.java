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
 * {@link PreviewActivity.ConsoleLogBuffer} and {@link LiveConsoleManager}.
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
        PreviewActivity.ConsoleLogBuffer buffer = new PreviewActivity.ConsoleLogBuffer();
        for (int i = 0; i < 1000; i++) {
            buffer.enqueue(" LOG ", "msg-" + i, 0, 0, 1000L + i);
        }

        assertTrue(buffer.drainPending());
        assertEquals(PreviewActivity.MAX_CONSOLE_LINES, buffer.getDisplayed().size());
        assertEquals(1000, buffer.getTotalReceived());
        assertEquals(1000 - PreviewActivity.MAX_CONSOLE_LINES, buffer.getEvictedCount());
        assertEquals("msg-599", buffer.getDisplayed().peekLast().message);
    }

    @Test
    public void oversizedConsoleMessageIsTruncated() {
        StringBuilder huge = new StringBuilder(10_000);
        for (int i = 0; i < 10_000; i++) {
            huge.append('A');
        }

        PreviewActivity.ConsoleLogBuffer buffer = new PreviewActivity.ConsoleLogBuffer();
        buffer.enqueue(" LOG ", huge.toString(), 0, 0, 1234L);
        assertTrue(buffer.drainPending());

        String stored = buffer.getDisplayed().peekFirst().message;
        assertEquals(PreviewActivity.MAX_MESSAGE_LENGTH, stored.length());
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
