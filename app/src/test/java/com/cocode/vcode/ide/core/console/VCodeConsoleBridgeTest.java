package com.cocode.vcode.ide.core.console;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class VCodeConsoleBridgeTest {

    private LiveConsoleManager consoleManager;
    private VCodeConsoleBridge bridge;

    @Before
    public void setUp() {
        consoleManager = LiveConsoleManager.getInstance();
        consoleManager.clearLogs();
        bridge = new VCodeConsoleBridge();
    }

    @After
    public void tearDown() {
        consoleManager.clearLogs();
    }

    @Test
    public void testPostMessageForwardsLevelsAndIgnoresMalformedPayloads() {
        bridge.postMessage(null);
        bridge.postMessage("");
        bridge.postMessage("{not valid json");
        assertTrue(consoleManager.getSnapshot().isEmpty());

        bridge.postMessage("{\"level\":\"LOG\",\"msg\":\"hello\",\"time\":100}");
        bridge.postMessage("{\"level\":\"INFO\",\"msg\":\"info\",\"time\":101}");
        bridge.postMessage("{\"level\":\"WARN\",\"msg\":\"warn\",\"time\":102}");
        bridge.postMessage("{\"level\":\"ERROR\",\"msg\":\"Unhandled Promise Rejection: boom\",\"time\":103,\"source\":\"app.js:12\"}");

        List<ConsoleLogEntry> entries = consoleManager.getSnapshot();
        assertEquals(4, entries.size());
        assertEquals(ConsoleLogEntry.Level.LOG, entries.get(0).getLevel());
        assertEquals(ConsoleLogEntry.Level.INFO, entries.get(1).getLevel());
        assertEquals(ConsoleLogEntry.Level.WARN, entries.get(2).getLevel());
        assertEquals(ConsoleLogEntry.Level.ERROR, entries.get(3).getLevel());
        assertEquals("Unhandled Promise Rejection: boom", entries.get(3).getMessage());
        assertEquals("app.js:12", entries.get(3).getSource());
    }

    @Test
    public void testInjectionScriptCoversUnhandledRejectionsAndSafeSerialization() {
        String script = VCodeConsoleBridge.INJECTION_SCRIPT;
        assertTrue(script.contains("window.__vcode_console_injected__"));
        assertTrue(script.contains("unhandledrejection"));
        assertTrue(script.contains("WeakSet"));
        assertTrue(script.contains("[Circular]"));
        assertTrue(script.contains("instanceof Error"));
        assertTrue(script.contains("outerHTML"));
        assertTrue(script.contains("'undefined'"));
        assertTrue(script.contains("[Function:"));
    }
}

