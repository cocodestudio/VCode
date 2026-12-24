package com.cocode.vcode.ide.core.console;

import android.webkit.JavascriptInterface;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * JavaScript interface bridge for forwarding preview WebView console messages
 * and runtime errors to the live console manager and optional activity sink.
 */
public class VCodeConsoleBridge {

    public static final String JS_INTERFACE_NAME = "VCodeConsoleBridge";

    public static final String INJECTION_SCRIPT = ConsoleScript.INJECTION_SCRIPT;

    private final BooleanSupplier trustedOriginCheck;
    @Nullable
    private final Consumer<ConsoleLogEntry> localSink;

    public VCodeConsoleBridge() {
        this(() -> true, null);
    }

    /**
     * Creates an origin-guarded bridge. The origin check runs on the WebView JS Binder
     * thread, so callers must read a pre-computed volatile flag rather than touching WebView.
     */
    public VCodeConsoleBridge(
            @Nullable BooleanSupplier trustedOriginCheck,
            @Nullable Consumer<ConsoleLogEntry> localSink
    ) {
        this.trustedOriginCheck = trustedOriginCheck != null ? trustedOriginCheck : () -> true;
        this.localSink = localSink;
    }

    @JavascriptInterface
    public void postMessage(String json) {
        if (!trustedOriginCheck.getAsBoolean()) return;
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

            ConsoleLogEntry entry = new ConsoleLogEntry(level, msg, time, src);
            LiveConsoleManager.getInstance().addLog(entry);
            if (localSink != null) {
                localSink.accept(entry);
            }
        } catch (Exception ignored) {
        }
    }
}
