package com.cocode.vcode.ide.core.console;

/**
 * Pure-Java holder for the preview browser console interception script injected into HTML documents.
 */
public final class ConsoleScript {

    private ConsoleScript() {
    }

    public static final String INJECTION_SCRIPT =
            "(function() {" +
            "  if (window.__vcode_console_injected__) return;" +
            "  window.__vcode_console_injected__ = true;" +
            // Capture native JSON.stringify early so user code replacing it cannot break the bridge.
            "  var _jsonStringify = (typeof JSON !== 'undefined' && JSON.stringify) ? JSON.stringify.bind(JSON) : null;" +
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
            "      if (!_jsonStringify) return String(arg);" +
            "      var seen = typeof WeakSet !== 'undefined' ? new WeakSet() : null;" +
            "      var ancestors = [];" +
            "      var result = _jsonStringify(arg, function(key, val) {" +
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
            "  var extractSource = function() {" +
            "    try {" +
            "      var stack = new Error().stack;" +
            "      if (!stack) return '';" +
            "      var lines = stack.split('\\n');" +
            "      for (var i = 1; i < lines.length; i++) {" +
            "        var line = lines[i].trim();" +
            "        if (!line || line.indexOf('extractSource') !== -1 || line.indexOf('send') !== -1 || line.indexOf('__vcode_console') !== -1) continue;" +
            "        if (i >= 3) {" +
            "          var m = line.match(/((?:https?|file):\\/\\/[^\\s)]+|[^\\s()]+:\\d+:\\d+)/);" +
            "          return m ? m[1] : line;" +
            "        }" +
            "      }" +
            "    } catch (e) {}" +
            "    return '';" +
            "  };" +
            "  var send = function(level, args, source) {" +
            "    try {" +
            "      var msg = Array.prototype.slice.call(args).map(serialize).join(' ');" +
            "      if (window.VCodeConsoleBridge && _jsonStringify) {" +
            "        var payload = { level: level, msg: msg, time: Date.now(), source: source || '' };" +
            "        window.VCodeConsoleBridge.postMessage(_jsonStringify(payload));" +
            "      }" +
            "    } catch(err) {}" +
            "  };" +
            "  var origLog = console.log, origInfo = console.info, origWarn = console.warn, origError = console.error;" +
            "  console.log = function() { if (origLog) origLog.apply(console, arguments); send('LOG', arguments, extractSource()); };" +
            "  console.info = function() { if (origInfo) origInfo.apply(console, arguments); send('INFO', arguments, extractSource()); };" +
            "  console.warn = function() { if (origWarn) origWarn.apply(console, arguments); send('WARN', arguments, extractSource()); };" +
            "  console.error = function() { if (origError) origError.apply(console, arguments); send('ERROR', arguments, extractSource()); };" +
            "  window.onerror = function(msg, url, line, col, err) {" +
            "    var src = (url || '') + ':' + (line || 0) + ':' + (col || 0);" +
            "    var detail = msg + (url ? ' at ' + src : '');" +
            "    if (err && err.stack && detail.indexOf(err.stack) === -1) { detail += '\\n' + err.stack; }" +
            "    send('ERROR', [detail], url ? src : '');" +
            "  };" +
            "  if (window.addEventListener) {" +
            "    window.addEventListener('unhandledrejection', function(event) {" +
            "      var reason = event && typeof event === 'object' && ('reason' in event) ? event.reason : event;" +
            "      send('ERROR', ['Unhandled Promise Rejection:', reason], '');" +
            "    });" +
            "  }" +
            "})();";
}
