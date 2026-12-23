package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.completion.staticdata.JsSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.completion.staticdata.TsSpecification;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * Centralized, shared repository for JavaScript and TypeScript keywords,
 * built-in identifiers, and booleans.
 * Populated dynamically from unified JavaScript specifications.
 */
public final class JsKeywords {

    public static final Set<String> JS_KEYWORDS = new HashSet<>();
    public static final Set<String> TS_KEYWORDS = new TreeSet<>(Arrays.asList(
            "abstract", "accessor", "any", "as", "asserts", "bigint", "boolean", "declare",
            "enum", "get", "implements", "infer", "interface", "is", "keyof",
            "module", "namespace", "never", "number", "object", "out", "override",
            "private", "protected", "public", "readonly", "satisfies", "set",
            "string", "symbol", "type", "unique", "unknown", "using"
    ));
    public static final Set<String> TS_UTILITY_TYPES = new HashSet<>(Arrays.asList(
            "Partial", "Required", "Readonly", "Pick", "Omit", "Record",
            "Exclude", "Extract", "NonNullable", "ReturnType", "Parameters", "Awaited"
    ));
    private static final String[] DEFAULT_BUILTINS = {
            "console", "window", "document", "Math", "JSON", "Promise",
            "Object", "Array", "String", "Number", "Boolean", "RegExp",
            "Date", "Error", "Map", "Set", "Symbol", "Proxy", "Reflect",
            "globalThis", "NaN", "Infinity"
    };
    public static final Set<String> JS_BUILTINS = new HashSet<>(Arrays.asList(DEFAULT_BUILTINS));
    public static final Set<String> JS_BOOLEANS = new HashSet<>(Arrays.asList(
            "true", "false", "null", "undefined"
    ));
    public static final Set<String> ALL_JS_TS_KEYWORDS = new HashSet<>();
    private static final Object lock = new Object();
    private static volatile boolean loaded = false;

    static {
        ensureLoaded();
    }

    private JsKeywords() {
    }

    public static void ensureLoaded() {
        if (loaded) return;
        synchronized (lock) {
            if (loaded) return;
            loadKeywords();
            loaded = true;
        }
    }

    public static void resetForTest() {
        synchronized (lock) {
            loaded = false;
            JS_KEYWORDS.clear();
            ALL_JS_TS_KEYWORDS.clear();
            JS_BUILTINS.clear();
            JS_BUILTINS.addAll(Arrays.asList(DEFAULT_BUILTINS));
        }
    }

    private static void loadKeywords() {
        JS_KEYWORDS.clear();

        try {
            JsSpecification spec = StaticCompletionLoader.getJsSpecification();
            if (spec != null && !spec.keywordSet.isEmpty()) {
                JS_KEYWORDS.addAll(spec.keywordSet);
            } else {
                StaticCompletionItem[] items = StaticCompletionLoader.getJsKeywords();
                if (items != null) {
                    for (StaticCompletionItem item : items) {
                        if (item.label != null && !item.label.contains(" ") && !item.label.contains(".")) {
                            JS_KEYWORDS.add(item.label);
                        }
                    }
                }
            }
            if (spec != null && spec.builtins != null && !spec.builtins.isEmpty()) {
                JS_BUILTINS.clear();
                for (com.cocode.vcode.ide.core.completion.staticdata.StreamingCompletionReader.JsBuiltinEntry entry : spec.builtins) {
                    if (entry != null && entry.name != null && !entry.name.isEmpty()) {
                        JS_BUILTINS.add(entry.name);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        ALL_JS_TS_KEYWORDS.clear();
        ALL_JS_TS_KEYWORDS.addAll(JS_KEYWORDS);
        ALL_JS_TS_KEYWORDS.addAll(TS_KEYWORDS);
    }

    public static boolean isJsKeyword(String word) {
        if (word == null) return false;
        ensureLoaded();
        return JS_KEYWORDS.contains(word);
    }

    public static boolean isTsKeyword(String word) {
        if (word == null) return false;
        TsSpecification tsSpec = StaticCompletionLoader.getTsSpecification();
        if (tsSpec != null && !tsSpec.isEmpty()) {
            return tsSpec.findKeyword(word) != null;
        }
        return TS_KEYWORDS.contains(word);
    }

    public static boolean isTsUtilityType(String word) {
        if (word == null) return false;
        TsSpecification tsSpec = StaticCompletionLoader.getTsSpecification();
        if (tsSpec != null && !tsSpec.isEmpty()) {
            return tsSpec.findUtilityType(word) != null;
        }
        return TS_UTILITY_TYPES.contains(word);
    }
}
