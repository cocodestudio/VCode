package com.cocode.vcode.ide.ui.preview

import org.json.JSONObject

/**
 * Builders for small, escaped JavaScript snippets evaluated inside the preview WebView.
 */
object PreviewBridgeScripts {

    /**
     * Generates a cache-busting stylesheet swap script with a JSON-quoted filename so
     * quotes, backslashes, or newlines in filenames cannot break out of the JS literal.
     */
    @JvmStatic
    fun buildCssHotSwapScript(fileName: String): String {
        val quotedName = JSONObject.quote(fileName)
        return """
            (function() {
              var target = $quotedName;
              var links = document.getElementsByTagName('link');
              for (var i = 0; i < links.length; i++) {
                var link = links[i];
                if (link.rel === 'stylesheet' && link.href && link.href.indexOf(target) !== -1) {
                  link.href = link.href.split('?')[0] + '?t=' + Date.now();
                }
              }
            })();
        """.trimIndent()
    }

    /**
     * Notifies responsive media-query listeners after viewport preset or orientation changes.
     */
    @JvmStatic
    fun buildResizeDispatchScript(): String =
        "window.dispatchEvent(new Event('resize'));"

    /**
     * Evaluates a user REPL expression safely and returns a JSON payload:
     * `{"ok": true|false, "value": "..."}` with circular-reference protection and length capping.
     */
    @JvmStatic
    fun buildReplEvalScript(expression: String): String {
        val quotedExpr = JSONObject.quote(expression)
        val maxLen = ConsoleLogBuffer.MAX_MESSAGE_LENGTH
        return """
            (function() {
              var format = function(val) {
                if (val === undefined) return 'undefined';
                if (val === null) return 'null';
                if (typeof val === 'function') return '[Function: ' + (val.name || 'anonymous') + ']';
                if (typeof val === 'symbol') return String(val);
                if (typeof val === 'bigint') return val.toString() + 'n';
                if (val instanceof Error) return val.stack || val.message || String(val);
                if ((typeof HTMLElement !== 'undefined' && val instanceof HTMLElement)
                    || (typeof Element !== 'undefined' && val instanceof Element)) {
                  return val.outerHTML || ('<' + (val.tagName ? val.tagName.toLowerCase() : 'element') + '>');
                }
                if (typeof val !== 'object') return String(val);
                try {
                  var seen = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
                  var ancestors = [];
                  var out = JSON.stringify(val, function(key, v) {
                    if (v === undefined) return 'undefined';
                    if (typeof v === 'function') return '[Function: ' + (v.name || 'anonymous') + ']';
                    if (typeof v === 'symbol') return String(v);
                    if (typeof v === 'bigint') return v.toString() + 'n';
                    if (v instanceof Error) return v.stack || v.message || String(v);
                    if (v instanceof RegExp) return String(v);
                    if (v !== null && typeof v === 'object' && seen) {
                      while (ancestors.length > 0 && ancestors[ancestors.length - 1] !== this) {
                        seen.delete(ancestors.pop());
                      }
                      if (seen.has(v)) return '[Circular]';
                      seen.add(v);
                      ancestors.push(v);
                    }
                    return v;
                  });
                  return out !== undefined ? out : String(val);
                } catch (e) {
                  try { return String(val); } catch (e2) { return '[Unserializable]'; }
                }
              };
              var clamp = function(text) {
                var s = String(text);
                return s.length > $maxLen ? s.substring(0, $maxLen) : s;
              };
              try {
                var result = (0, eval)($quotedExpr);
                return JSON.stringify({ ok: true, value: clamp(format(result)) });
              } catch (err) {
                return JSON.stringify({ ok: false, value: clamp(format(err)) });
              }
            })();
        """.trimIndent()
    }
}
