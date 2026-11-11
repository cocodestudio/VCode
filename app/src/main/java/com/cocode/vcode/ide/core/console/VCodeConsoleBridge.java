package com.cocode.vcode.ide.core.console;

import android.webkit.JavascriptInterface;

import org.json.JSONObject;

/**
 * JavaScript interface bridge for forwarding preview WebView console messages
 * and runtime errors to the live console manager.
 */
public class VCodeConsoleBridge {

    public static final String JS_INTERFACE_NAME = "VCodeConsoleBridge";

    public static final String INJECTION_SCRIPT =
            "(function() {" +
            "  if (window.__vcode_console_injected__) return;" +
            "  window.__vcode_console_injected__ = true;" +
            "  var serialize = function(arg) {" +
            "    if (arg === undefined) return 'undefined';" +
            "    if (arg === null) return 'null';" +
            "    if (typeof arg === 'function') return '[Function: ' + (arg.name || 'anonymous') + ']';" +
            "    if (typeof arg === 'symbol') return String(arg);" +
            "    if (typeof arg === 'bigint') return arg.toString() + 'n';" +
            "    if (arg instanceof Error) return arg.stack || arg.message || String(arg);" +
            "    if ((typeof HTMLElement !== 'undefined' && arg instanceof HTMLElement)" +
            "        || (typeof Element !== 'undefined' && arg instanceof Element)) {" +
            "      return arg.outerHTML || ('<' + (arg.tagName ? arg.tagName.toLowerCase() : 'element') + '>');" +
            "    }" +
            "    if (typeof arg !== 'object') return String(arg);" +
            "    try {" +
            "      var seen = typeof WeakSet !== 'undefined' ? new WeakSet() : null;" +
            "      var ancestors = [];" +
            "      var result = JSON.stringify(arg, function(key, val) {" +
            "        if (val === undefined) return 'undefined';" +
            "        if (typeof val === 'function') return '[Function: ' + (val.name || 'anonymous') + ']';" +
            "        if (typeof val === 'symbol') return String(val);" +
            "        if (typeof val === 'bigint') return val.toString() + 'n';" +
            "        if (val instanceof Error) return val.stack || val.message || String(val);" +
            "        if ((typeof HTMLElement !== 'undefined' && val instanceof HTMLElement)" +
            "            || (typeof Element !== 'undefined' && val instanceof Element)) {" +
            "          return val.outerHTML || ('<' + (val.tagName ? val.tagName.toLowerCase() : 'element') + '>');" +
            "        }" +
            "        if (val instanceof RegExp) return String(val);" +
            "        if (val !== null && typeof val === 'object') {" +
            "          if (seen) {" +
            "            while (ancestors.length > 0 && ancestors[ancestors.length - 1] !== this) {" +
            "              seen.delete(ancestors.pop());" +
            "            }" +
            "            if (seen.has(val)) return '[Circular]';" +
            "            seen.add(val);" +
            "            ancestors.push(val);" +
            "          }" +
            "        }" +
            "        return val;" +
            "      });" +
            "      return result !== undefined ? result : String(arg);" +
            "    } catch (e) {" +
            "      try { return String(arg); } catch (e2) { return '[Unserializable]'; }" +
            "    }" +
            "  };" +
            "  var send = function(level, args) {" +
            "    try {" +
            "      var msg = Array.prototype.slice.call(args).map(serialize).join(' ');" +
            "      if (window.VCodeConsoleBridge) {" +
            "        window.VCodeConsoleBridge.postMessage(JSON.stringify({ level: level, msg: msg, time: Date.now() }));" +
            "      }" +
            "    } catch(err) {}" +
            "  };" +
            "  var origLog = console.log, origInfo = console.info, origWarn = console.warn, origError = console.error;" +
            "  console.log = function() { if (origLog) origLog.apply(console, arguments); send('LOG', arguments); };" +
            "  console.info = function() { if (origInfo) origInfo.apply(console, arguments); send('INFO', arguments); };" +
            "  console.warn = function() { if (origWarn) origWarn.apply(console, arguments); send('WARN', arguments); };" +
            "  console.error = function() { if (origError) origError.apply(console, arguments); send('ERROR', arguments); };" +
            "  window.onerror = function(msg, url, line, col, err) {" +
            "    var detail = msg + (url ? ' at ' + url + ':' + line + ':' + col : '');" +
            "    if (err && err.stack && detail.indexOf(err.stack) === -1) { detail += '\\n' + err.stack; }" +
            "    send('ERROR', [detail]);" +
            "  };" +
            "  if (window.addEventListener) {" +
            "    window.addEventListener('unhandledrejection', function(event) {" +
            "      var reason = event && typeof event === 'object' && ('reason' in event) ? event.reason : event;" +
            "      send('ERROR', ['Unhandled Promise Rejection:', reason]);" +
            "    });" +
            "  }" +
            "})();";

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
