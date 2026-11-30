package com.cocode.vcode.ide.core.console;

import android.webkit.JavascriptInterface;

import org.json.JSONObject;

/**
 * JavaScript interface bridge for forwarding preview WebView console messages
 * and runtime errors to the live console manager.
 */
public class VCodeConsoleBridge {

    public static final String JS_INTERFACE_NAME = "VCodeConsoleBridge";

    public static final String INJECTION_SCRIPT = ConsoleScript.INJECTION_SCRIPT;

    @JavascriptInterface
    public void postMessage(String json) {
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(json);
            String levelStr = obj.optString("level", "LOG");
            String msg = obj.optString("msg", "");
            long time = obj.optLong("time", System.currentTimeMillis());
            String src = obj.optString("source", "");

            ConsoleLogEntry.Level level;
            if ("ERROR".equalsIgnoreCase(levelStr)) {
                level = ConsoleLogEntry.Level.ERROR;
            } else if ("WARN".equalsIgnoreCase(levelStr)) {
                level = ConsoleLogEntry.Level.WARN;
            } else if ("INFO".equalsIgnoreCase(levelStr)) {
                level = ConsoleLogEntry.Level.INFO;
            } else {
                level = ConsoleLogEntry.Level.LOG;
            }

            LiveConsoleManager.getInstance().addLog(new ConsoleLogEntry(level, msg, time, src));
        } catch (Exception ignored) {
        }
    }
}
