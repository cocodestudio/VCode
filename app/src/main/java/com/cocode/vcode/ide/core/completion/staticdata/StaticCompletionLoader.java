package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.lsp.FeatureFlags;
import com.cocode.vcode.ide.core.model.CompletionItem;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One-time loader and consolidated in-memory registry for all static completion datasets.
 *
 * Each dataset is parsed once on first use (or warmed up on background startup) and cached
 * in process memory. Subsequent calls return the same in-memory collections and TwoTierIndex
 * structures, eliminating constructor latency and runtime GC pauses.
 */
public final class StaticCompletionLoader {

    // Asset paths (relative to the assets root).
    public static final String JS_KEYWORDS_ASSET = "completions/js_keywords.json";
    public static final String JS_BUILTINS_ASSET = "completions/js_builtins.json";
    public static final String HTML_TAGS_ASSET = "completions/html_tags.json";
    public static final String HTML_ATTRIBUTES_ASSET = "completions/html_attributes.json";
    public static final String CSS_PROPERTIES_ASSET = "completions/css_properties.json";
    public static final String CSS_VALUES_ASSET = "completions/css_values.json";
    public static final String CSS_COLORS_ASSET = "completions/css_colors.json";
    public static final String JSON_SNIPPETS_ASSET = "completions/json_snippets.json";
    public static final String JSON_SCHEMAS_ASSET = "completions/json_schemas.json";
    public static final String HTML_BLANK_TEMPLATE_ASSET = "templates/template_blank.html";

    private static final int BINARY_CACHE_MAGIC = 0x56434D50; // "VCMP"
    private static final int BINARY_CACHE_VERSION = 1;
    private static volatile File customCacheDirForTest;
    private static final Object lock = new Object();

    // --- Cached raw static state ----------------------------------------
    private static volatile StaticCompletionItem[] jsKeywordsCache;
    private static volatile StaticCompletionItem[] htmlTagsCache;
    private static volatile String[] htmlGlobalAttributesCache;
    private static volatile String[] htmlGlobalAttributePrefixesCache;
    private static volatile StaticCompletionItem[] cssPropertiesCache;
    private static volatile Map<String, StaticCompletionItem> cssPropertyMapCache;
    private static volatile String[] cssColorsCache;
    private static volatile Set<String> cssColorPropertiesCache;
    private static volatile String[] cssColorFunctionsCache;
    private static volatile String[] cssGlobalFunctionsCache;
    private static volatile StaticCompletionItem[] jsonSnippetsCache;
    private static volatile List<StreamingCompletionReader.HtmlAttributeEntry> htmlAttributesCache;
    private static volatile List<StreamingCompletionReader.JsBuiltinEntry> jsBuiltinsCache;
    private static volatile StreamingCompletionReader.CssValuesData cssValuesDataCache;

    // --- Consolidated CompletionItem registries & TwoTierIndex caches ---
    private static volatile List<CompletionItem> htmlTagCompletionItemsCache;
    private static volatile TwoTierIndex htmlTagIndexCache;
    private static volatile Map<String, List<CompletionItem>> htmlTagAttributeMapCache;
    private static volatile String htmlBoilerplateCache;

    private static volatile List<CompletionItem> cssPropertyCompletionItemsCache;
    private static volatile TwoTierIndex cssPropertyIndexCache;
    private static volatile Map<String, List<String>> cssPropertyValueMapCache;
    private static volatile List<CompletionItem> cssHtmlTagCompletionItemsCache;
    private static volatile TwoTierIndex cssHtmlTagIndexCache;
    private static volatile List<CompletionItem> cssColorCompletionItemsCache;
    private static volatile TwoTierIndex cssColorIndexCache;
    private static volatile List<CompletionItem> cssGlobalFunctionItemsCache;

    private static volatile List<CompletionItem> jsKeywordCompletionItemsCache;
    private static volatile TwoTierIndex jsKeywordIndexCache;

    private static volatile List<CompletionItem> jsonSnippetCompletionItemsCache;
    private static volatile TwoTierIndex jsonSnippetIndexCache;
    private static volatile Map<String, List<CompletionItem>> jsonSchemaKeysMapCache;

    private StaticCompletionLoader() {
    }

    // --- Public API ----------------------------------------------------

    public static StaticCompletionItem[] getJsKeywords() {
        if (jsKeywordsCache == null) loadJsKeywordsFromAssets();
        return jsKeywordsCache;
    }

    public static StaticCompletionItem[] getHtmlTags() {
        if (htmlTagsCache == null) loadHtmlTagsFromAssets();
        return htmlTagsCache;
    }

    /**
     * Attributes valid on every element (e.g. {@code id},
     * {@code class}, {@code style}, {@code title}, {@code role}).
     */
    public static String[] getHtmlGlobalAttributes() {
        if (htmlGlobalAttributesCache == null) loadHtmlTagsFromAssets();
        return htmlGlobalAttributesCache;
    }

    /**
     * Prefix-matched global attributes ({@code data-},
     * {@code aria-}). The completion engine should offer
     * {@code <typed-prefix>-...} variants.
     */
    public static String[] getHtmlGlobalAttributePrefixes() {
        if (htmlGlobalAttributePrefixesCache == null) loadHtmlTagsFromAssets();
        return htmlGlobalAttributePrefixesCache;
    }

    public static StaticCompletionItem[] getCssProperties() {
        if (cssPropertiesCache == null) loadCssPropertiesFromAssets();
        return cssPropertiesCache;
    }

    /**
     * Case-insensitive lookup of a CSS property by name.
     */
    public static StaticCompletionItem getCssProperty(String name) {
        if (name == null) return null;
        if (cssPropertyMapCache == null) loadCssPropertiesFromAssets();
        return cssPropertyMapCache.get(name.toLowerCase());
    }

    public static String[] getCssColors() {
        if (cssColorsCache == null) loadCssColorsFromAssets();
        return cssColorsCache;
    }

    public static Set<String> getCssColorProperties() {
        if (cssColorPropertiesCache == null) {
            Set<String> colorProps = new HashSet<>();
            StaticCompletionItem[] props = getCssProperties();
            if (props != null) {
                for (StaticCompletionItem item : props) {
                    if (item != null && item.acceptsColor && item.label != null) {
                        colorProps.add(item.label.toLowerCase());
                    }
                }
            }
            cssColorPropertiesCache = Collections.unmodifiableSet(colorProps);
        }
        return cssColorPropertiesCache;
    }

    public static String[] getCssColorFunctions() {
        if (cssColorFunctionsCache == null) loadCssColorsFromAssets();
        return cssColorFunctionsCache;
    }

    public static String[] getCssGlobalFunctions() {
        if (cssGlobalFunctionsCache == null) loadCssColorsFromAssets();
        return cssGlobalFunctionsCache;
    }

    public static StaticCompletionItem[] getJsonSnippets() {
        if (jsonSnippetsCache == null) loadJsonSnippetsFromAssets();
        return jsonSnippetsCache;
    }

    public static List<StreamingCompletionReader.HtmlAttributeEntry> getHtmlAttributes() {
        if (htmlAttributesCache == null) {
            synchronized (lock) {
                if (htmlAttributesCache == null) {
                    try (java.io.InputStream is = StaticAssetReader.openAssetStream(HTML_ATTRIBUTES_ASSET)) {
                        if (is != null) {
                            htmlAttributesCache = Collections.unmodifiableList(StreamingCompletionReader.readHtmlAttributes(is));
                        } else {
                            htmlAttributesCache = Collections.emptyList();
                        }
                    } catch (Exception e) {
                        htmlAttributesCache = Collections.emptyList();
                    }
                }
            }
        }
        return htmlAttributesCache;
    }

    public static List<StreamingCompletionReader.JsBuiltinEntry> getJsBuiltins() {
        if (jsBuiltinsCache == null) {
            synchronized (lock) {
                if (jsBuiltinsCache == null) {
                    try (java.io.InputStream is = StaticAssetReader.openAssetStream(JS_BUILTINS_ASSET)) {
                        if (is != null) {
                            jsBuiltinsCache = Collections.unmodifiableList(StreamingCompletionReader.readJsBuiltins(is));
                        } else {
                            jsBuiltinsCache = Collections.emptyList();
                        }
                    } catch (Exception e) {
                        jsBuiltinsCache = Collections.emptyList();
                    }
                }
            }
        }
        return jsBuiltinsCache;
    }

    public static StreamingCompletionReader.CssValuesData getCssValuesData() {
        if (cssValuesDataCache == null) {
            synchronized (lock) {
                if (cssValuesDataCache == null) {
                    try (java.io.InputStream is = StaticAssetReader.openAssetStream(CSS_VALUES_ASSET)) {
                        if (is != null) {
                            cssValuesDataCache = StreamingCompletionReader.readCssValues(is);
                        } else {
                            cssValuesDataCache = new StreamingCompletionReader.CssValuesData(null, null, null, null);
                        }
                    } catch (Exception e) {
                        cssValuesDataCache = new StreamingCompletionReader.CssValuesData(null, null, null, null);
                    }
                }
            }
        }
        return cssValuesDataCache;
    }

    // --- Consolidated CompletionItem Registries & TwoTierIndexes -------

    public static List<CompletionItem> getHtmlTagCompletionItems() {
        if (htmlTagCompletionItemsCache == null) {
            synchronized (lock) {
                if (htmlTagCompletionItemsCache == null) {
                    StaticCompletionItem[] tags = getHtmlTags();
                    List<CompletionItem> list = new ArrayList<>(tags.length);
                    for (StaticCompletionItem t : tags) {
                        SnippetCursorParser.Result r = SnippetCursorParser.parse(t.insertText);
                        String insert = r != null ? r.insertText : t.insertText;
                        int offset = r != null ? r.cursorOffset : 0;
                        list.add(new CompletionItem(t.label, insert,
                                "HTML " + (t.detail == null ? "tag" : t.detail),
                                CompletionItem.Type.TAG, offset));
                    }
                    htmlTagCompletionItemsCache = Collections.unmodifiableList(list);
                }
            }
        }
        return htmlTagCompletionItemsCache;
    }

    public static TwoTierIndex getHtmlTagIndex() {
        if (htmlTagIndexCache == null) {
            synchronized (lock) {
                if (htmlTagIndexCache == null) {
                    htmlTagIndexCache = new TwoTierIndex(getHtmlTagCompletionItems());
                }
            }
        }
        return htmlTagIndexCache;
    }

    public static Map<String, List<CompletionItem>> getHtmlTagAttributeMap() {
        if (htmlTagAttributeMapCache == null) {
            synchronized (lock) {
                if (htmlTagAttributeMapCache == null) {
                    StaticCompletionItem[] tags = getHtmlTags();
                    Map<String, List<CompletionItem>> map = new LinkedHashMap<>();
                    com.cocode.vcode.ide.core.language.html.HtmlDefinitions.ensureLoaded();
                    List<CompletionItem> globalAttrs = com.cocode.vcode.ide.core.language.html.HtmlDefinitions.getGlobalAttrs();

                    for (StaticCompletionItem t : tags) {
                        List<CompletionItem> attrList = new ArrayList<>(globalAttrs);
                        if (t.attributes != null) {
                            for (int j = 0; j < t.attributes.length; j++) {
                                String attr = t.attributes[j];
                                String insert = HtmlStaticCompletionDispatcher.isHtmlBooleanAttribute(attr)
                                        ? attr : attr + "=\"|\"";
                                attrList.add(0, new CompletionItem(attr, insert,
                                        (t.detail == null || t.detail.isEmpty()) ? t.label : t.detail,
                                        CompletionItem.Type.ATTRIBUTE, 0));
                            }
                        }
                        map.put(t.label.toLowerCase(), Collections.unmodifiableList(attrList));
                    }
                    htmlTagAttributeMapCache = Collections.unmodifiableMap(map);
                }
            }
        }
        return htmlTagAttributeMapCache;
    }

    public static String getHtmlBoilerplate() {
        if (htmlBoilerplateCache == null) {
            synchronized (lock) {
                if (htmlBoilerplateCache == null) {
                    String template = StaticAssetReader.readAsset(HTML_BLANK_TEMPLATE_ASSET);
                    if (template != null && !template.trim().isEmpty()) {
                        String boilerplate = template.replace("  <body>\n\n  </body>", "  <body>\n    |\n  </body>")
                                .replace("  <body>\r\n\r\n  </body>", "  <body>\r\n    |\r\n  </body>")
                                .replace("<body>\n\n", "<body>\n    |\n")
                                .replace("<body>\r\n\r\n", "<body>\r\n    |\r\n");
                        if (!boilerplate.contains("|")) {
                            boilerplate = boilerplate.replace("<body>", "<body>\n    |");
                        }
                        htmlBoilerplateCache = boilerplate;
                    } else {
                        htmlBoilerplateCache = "<!DOCTYPE html>\n<html>\n<head>\n    <title>|</title>\n</head>\n<body>\n</body>\n</html>";
                    }
                }
            }
        }
        return htmlBoilerplateCache;
    }

    public static List<CompletionItem> getCssPropertyCompletionItems() {
        if (cssPropertyCompletionItemsCache == null) {
            synchronized (lock) {
                if (cssPropertyCompletionItemsCache == null) {
                    StaticCompletionItem[] props = getCssProperties();
                    List<CompletionItem> list = new ArrayList<>(props.length);
                    for (StaticCompletionItem p : props) {
                        list.add(new CompletionItem(p.label, p.label + ": |;",
                                p.detail != null ? p.detail : "", CompletionItem.Type.CSS_PROPERTY, 0));
                    }
                    cssPropertyCompletionItemsCache = Collections.unmodifiableList(list);
                }
            }
        }
        return cssPropertyCompletionItemsCache;
    }

    public static TwoTierIndex getCssPropertyIndex() {
        if (cssPropertyIndexCache == null) {
            synchronized (lock) {
                if (cssPropertyIndexCache == null) {
                    cssPropertyIndexCache = new TwoTierIndex(getCssPropertyCompletionItems());
                }
            }
        }
        return cssPropertyIndexCache;
    }

    public static Map<String, List<String>> getCssPropertyValueMap() {
        if (cssPropertyValueMapCache == null) {
            synchronized (lock) {
                if (cssPropertyValueMapCache == null) {
                    StaticCompletionItem[] props = getCssProperties();
                    Map<String, List<String>> map = new LinkedHashMap<>(props.length * 2);
                    for (StaticCompletionItem p : props) {
                        if (p.values != null) {
                            List<String> vals = new ArrayList<>(p.values.length);
                            Collections.addAll(vals, p.values);
                            map.put(p.label.toLowerCase(), Collections.unmodifiableList(vals));
                        }
                    }
                    cssPropertyValueMapCache = Collections.unmodifiableMap(map);
                }
            }
        }
        return cssPropertyValueMapCache;
    }

    public static List<CompletionItem> getCssHtmlTagCompletionItems() {
        if (cssHtmlTagCompletionItemsCache == null) {
            synchronized (lock) {
                if (cssHtmlTagCompletionItemsCache == null) {
                    StaticCompletionItem[] tags = getHtmlTags();
                    List<CompletionItem> list = new ArrayList<>(tags.length);
                    for (StaticCompletionItem t : tags) {
                        list.add(new CompletionItem(t.label, t.label + " ",
                                (t.detail == null || t.detail.isEmpty()) ? "HTML Element" : t.detail,
                                CompletionItem.Type.TAG, 0));
                    }
                    cssHtmlTagCompletionItemsCache = Collections.unmodifiableList(list);
                }
            }
        }
        return cssHtmlTagCompletionItemsCache;
    }

    public static TwoTierIndex getCssHtmlTagIndex() {
        if (cssHtmlTagIndexCache == null) {
            synchronized (lock) {
                if (cssHtmlTagIndexCache == null) {
                    cssHtmlTagIndexCache = new TwoTierIndex(getCssHtmlTagCompletionItems());
                }
            }
        }
        return cssHtmlTagIndexCache;
    }

    public static List<CompletionItem> getCssColorCompletionItems() {
        if (cssColorCompletionItemsCache == null) {
            synchronized (lock) {
                if (cssColorCompletionItemsCache == null) {
                    String[] colors = getCssColors();
                    String[] colorFuncs = getCssColorFunctions();
                    List<CompletionItem> list = new ArrayList<>(colors.length + colorFuncs.length);
                    for (String c : colors) {
                        list.add(new CompletionItem(c, c, "Named color", CompletionItem.Type.CSS_VALUE, 0));
                    }
                    for (String cf : colorFuncs) {
                        String label = cf.replace("|", "");
                        list.add(new CompletionItem(label, cf, "Color function", CompletionItem.Type.CSS_VALUE, 0));
                    }
                    cssColorCompletionItemsCache = Collections.unmodifiableList(list);
                }
            }
        }
        return cssColorCompletionItemsCache;
    }

    public static TwoTierIndex getCssColorIndex() {
        if (cssColorIndexCache == null) {
            synchronized (lock) {
                if (cssColorIndexCache == null) {
                    cssColorIndexCache = new TwoTierIndex(getCssColorCompletionItems());
                }
            }
        }
        return cssColorIndexCache;
    }

    public static List<CompletionItem> getCssGlobalFunctionItems() {
        if (cssGlobalFunctionItemsCache == null) {
            synchronized (lock) {
                if (cssGlobalFunctionItemsCache == null) {
                    String[] funcs = getCssGlobalFunctions();
                    List<CompletionItem> list = new ArrayList<>(funcs.length);
                    for (String f : funcs) {
                        String label = f.replace("|", "");
                        list.add(new CompletionItem(label, f, "Function", CompletionItem.Type.CSS_VALUE, 0));
                    }
                    cssGlobalFunctionItemsCache = Collections.unmodifiableList(list);
                }
            }
        }
        return cssGlobalFunctionItemsCache;
    }

    public static List<CompletionItem> getJsKeywordCompletionItems() {
        if (jsKeywordCompletionItemsCache == null) {
            synchronized (lock) {
                if (jsKeywordCompletionItemsCache == null) {
                    StaticCompletionItem[] keywords = getJsKeywords();
                    List<CompletionItem> list = new ArrayList<>(keywords.length);
                    for (StaticCompletionItem k : keywords) {
                        SnippetCursorParser.Result r = SnippetCursorParser.parse(k.insertText);
                        String insertText = r != null ? r.insertText : k.insertText;
                        int cursorOffset = r != null ? r.cursorOffset : 0;
                        CompletionItem.Type type = CompletionItem.Type.KEYWORD;
                        if ("BUILTIN".equalsIgnoreCase(k.type)) {
                            type = CompletionItem.Type.BUILTIN;
                        } else if ("SNIPPET".equalsIgnoreCase(k.type)) {
                            type = CompletionItem.Type.SNIPPET;
                        }
                        list.add(new CompletionItem(k.label, insertText, k.detail, type, cursorOffset));
                    }
                    jsKeywordCompletionItemsCache = Collections.unmodifiableList(list);
                }
            }
        }
        return jsKeywordCompletionItemsCache;
    }

    public static TwoTierIndex getJsKeywordIndex() {
        if (jsKeywordIndexCache == null) {
            synchronized (lock) {
                if (jsKeywordIndexCache == null) {
                    jsKeywordIndexCache = new TwoTierIndex(getJsKeywordCompletionItems());
                }
            }
        }
        return jsKeywordIndexCache;
    }

    public static List<CompletionItem> getJsonSnippetCompletionItems() {
        if (jsonSnippetCompletionItemsCache == null) {
            synchronized (lock) {
                if (jsonSnippetCompletionItemsCache == null) {
                    StaticCompletionItem[] snippets = getJsonSnippets();
                    List<CompletionItem> list = new ArrayList<>(snippets.length);
                    for (StaticCompletionItem k : snippets) {
                        SnippetCursorParser.Result r = SnippetCursorParser.parse(k.insertText);
                        String insertText = r != null ? r.insertText : k.insertText;
                        int cursorOffset = r != null ? r.cursorOffset : 0;
                        list.add(new CompletionItem(k.label, insertText, k.detail,
                                CompletionItem.Type.SNIPPET, cursorOffset));
                    }
                    jsonSnippetCompletionItemsCache = Collections.unmodifiableList(list);
                }
            }
        }
        return jsonSnippetCompletionItemsCache;
    }

    public static TwoTierIndex getJsonSnippetIndex() {
        if (jsonSnippetIndexCache == null) {
            synchronized (lock) {
                if (jsonSnippetIndexCache == null) {
                    jsonSnippetIndexCache = new TwoTierIndex(getJsonSnippetCompletionItems());
                }
            }
        }
        return jsonSnippetIndexCache;
    }

    public static Map<String, List<CompletionItem>> getJsonSchemaKeysMap() {
        if (jsonSchemaKeysMapCache == null) {
            synchronized (lock) {
                if (jsonSchemaKeysMapCache == null) {
                    Map<String, List<CompletionItem>> map = new LinkedHashMap<>();
                    String jsonStr = StaticAssetReader.readAsset(JSON_SCHEMAS_ASSET);
                    if (jsonStr != null && !jsonStr.trim().isEmpty()) {
                        try {
                            JSONObject root = new JSONObject(jsonStr);
                            java.util.Iterator<String> keys = root.keys();
                            while (keys.hasNext()) {
                                String schemaName = keys.next();
                                JSONArray arr = root.getJSONArray(schemaName);
                                List<CompletionItem> items = new ArrayList<>(arr.length());
                                for (int i = 0; i < arr.length(); i++) {
                                    JSONArray entry = arr.getJSONArray(i);
                                    String key = entry.getString(0);
                                    String insertSnippet = entry.getString(1);
                                    String detail = entry.getString(2);
                                    items.add(new CompletionItem(key, insertSnippet, detail, CompletionItem.Type.JSON_KEY, 0));
                                }
                                map.put(schemaName, Collections.unmodifiableList(items));
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    jsonSchemaKeysMapCache = Collections.unmodifiableMap(map);
                }
            }
        }
        return jsonSchemaKeysMapCache;
    }

    /**
     * Eagerly parses and warms all static-completion datasets and TwoTierIndexes in RAM.
     * Dispatched on app startup to guarantee zero UI latency when opening any editor.
     */
    public static void warmUp() {
        getJsKeywords();
        getJsKeywordCompletionItems();
        getJsKeywordIndex();

        getHtmlTags();
        getHtmlGlobalAttributes();
        getHtmlGlobalAttributePrefixes();
        getHtmlTagCompletionItems();
        getHtmlTagIndex();
        getHtmlTagAttributeMap();
        getHtmlBoilerplate();
        com.cocode.vcode.ide.core.language.html.HtmlDefinitions.ensureLoaded();

        getCssProperties();
        getCssColors();
        getCssColorProperties();
        getCssPropertyCompletionItems();
        getCssPropertyIndex();
        getCssPropertyValueMap();
        getCssHtmlTagCompletionItems();
        getCssHtmlTagIndex();
        getCssColorCompletionItems();
        getCssColorIndex();
        getCssGlobalFunctionItems();
        com.cocode.vcode.ide.core.language.css.CssDefinitions.loadCssDefinitions();

        getJsonSnippets();
        getJsonSnippetCompletionItems();
        getJsonSnippetIndex();
        getJsonSchemaKeysMap();

        com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine.loadBuiltinTypeTable();
    }

    // --- Reset (test-only) ---------------------------------------------

    /**
     * Drop all cached state. Intended for tests that want to
     * inject custom JSON.
     */
    public static synchronized void resetForTest() {
        jsKeywordsCache = null;
        htmlTagsCache = null;
        htmlGlobalAttributesCache = null;
        htmlGlobalAttributePrefixesCache = null;
        cssPropertiesCache = null;
        cssPropertyMapCache = null;
        cssColorsCache = null;
        cssColorPropertiesCache = null;
        cssColorFunctionsCache = null;
        cssGlobalFunctionsCache = null;
        jsonSnippetsCache = null;

        htmlTagCompletionItemsCache = null;
        htmlTagIndexCache = null;
        htmlTagAttributeMapCache = null;
        htmlBoilerplateCache = null;
        cssPropertyCompletionItemsCache = null;
        cssPropertyIndexCache = null;
        cssPropertyValueMapCache = null;
        cssHtmlTagCompletionItemsCache = null;
        cssHtmlTagIndexCache = null;
        cssColorCompletionItemsCache = null;
        cssColorIndexCache = null;
        cssGlobalFunctionItemsCache = null;
        jsKeywordCompletionItemsCache = null;
        jsKeywordIndexCache = null;
        jsonSnippetCompletionItemsCache = null;
        jsonSnippetIndexCache = null;
        jsonSchemaKeysMapCache = null;
        htmlAttributesCache = null;
        jsBuiltinsCache = null;
        cssValuesDataCache = null;
        StreamingCompletionReader.clearDocumentationCacheForTest();

        customCacheDirForTest = null;
        JsStaticCompletionDispatcher.clearCachesForTest();
        HtmlStaticCompletionDispatcher.clearCachesForTest();
        CssStaticCompletionDispatcher.clearCachesForTest();
        JsonStaticCompletionDispatcher.clearCachesForTest();
        com.cocode.vcode.ide.core.diagnostic.util.KnownElements.resetForTest();
    }

    // --- Asset-backed loaders (read from android.content.Context) -----

    private static void loadJsKeywordsFromAssets() {
        synchronized (lock) {
            if (jsKeywordsCache != null) return;
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX) {
                File cacheFile = getBinaryCacheFile("v1_js_keywords.bin");
                StaticCompletionItem[] cached = loadFlatItemsFromBinaryCache(cacheFile);
                if (cached != null && cached.length > 0) {
                    jsKeywordsCache = cached;
                    return;
                }
            }
            String json = StaticAssetReader.readAsset(JS_KEYWORDS_ASSET);
            jsKeywordsCache = parseFlatItemArray(json, /*acceptsColor*/false);
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX && jsKeywordsCache != null) {
                final StaticCompletionItem[] items = jsKeywordsCache;
                scheduleBinaryCacheSave("v1_js_keywords.bin", () ->
                        saveFlatItemsToBinaryCache(getBinaryCacheFile("v1_js_keywords.bin"), items));
            }
        }
    }

    private static void loadHtmlTagsFromAssets() {
        synchronized (lock) {
            if (htmlTagsCache != null) return;
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX) {
                File cacheFile = getBinaryCacheFile("v1_html_tags.bin");
                HtmlTagsBinaryResult cached = loadHtmlTagsFromBinaryCache(cacheFile);
                if (cached != null && cached.tags.length > 0) {
                    htmlTagsCache = cached.tags;
                    htmlGlobalAttributesCache = cached.globalAttributes;
                    htmlGlobalAttributePrefixesCache = cached.globalAttributePrefixes;
                    return;
                }
            }
            String json = StaticAssetReader.readAsset(HTML_TAGS_ASSET);
            List<String> globalAttrs = new ArrayList<>();
            List<String> globalPrefixes = new ArrayList<>();
            htmlTagsCache = parseHtmlTags(json, globalAttrs, globalPrefixes);
            htmlGlobalAttributesCache = globalAttrs.toArray(new String[0]);
            htmlGlobalAttributePrefixesCache = globalPrefixes.toArray(new String[0]);
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX && htmlTagsCache != null) {
                final StaticCompletionItem[] tags = htmlTagsCache;
                final String[] gAttrs = htmlGlobalAttributesCache;
                final String[] prefixes = htmlGlobalAttributePrefixesCache;
                scheduleBinaryCacheSave("v1_html_tags.bin", () ->
                        saveHtmlTagsToBinaryCache(getBinaryCacheFile("v1_html_tags.bin"), tags, gAttrs, prefixes));
            }
        }
    }

    private static void loadCssPropertiesFromAssets() {
        synchronized (lock) {
            if (cssPropertiesCache != null) return;
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX) {
                File cacheFile = getBinaryCacheFile("v1_css_properties.bin");
                StaticCompletionItem[] cached = loadCssPropertiesFromBinaryCache(cacheFile);
                if (cached != null && cached.length > 0) {
                    cssPropertiesCache = cached;
                    cssPropertyMapCache = indexCssProperties(cssPropertiesCache);
                    return;
                }
            }
            String json = StaticAssetReader.readAsset(CSS_PROPERTIES_ASSET);
            cssPropertiesCache = parseCssProperties(json);
            cssPropertyMapCache = indexCssProperties(cssPropertiesCache);
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX && cssPropertiesCache != null) {
                final StaticCompletionItem[] props = cssPropertiesCache;
                scheduleBinaryCacheSave("v1_css_properties.bin", () ->
                        saveCssPropertiesToBinaryCache(getBinaryCacheFile("v1_css_properties.bin"), props));
            }
        }
    }

    private static void loadCssColorsFromAssets() {
        synchronized (lock) {
            if (cssColorsCache != null) return;
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX) {
                File cacheFile = getBinaryCacheFile("v1_css_colors.bin");
                CssColorSets cached = loadCssColorsFromBinaryCache(cacheFile);
                if (cached != null && cached.colors.length > 0) {
                    cssColorsCache = cached.colors;
                    cssColorFunctionsCache = cached.colorFunctions;
                    cssGlobalFunctionsCache = cached.globalFunctions;
                    return;
                }
            }
            String json = StaticAssetReader.readAsset(CSS_COLORS_ASSET);
            CssColorSets s = parseCssColors(json);
            cssColorsCache = s.colors;
            cssColorFunctionsCache = s.colorFunctions;
            cssGlobalFunctionsCache = s.globalFunctions;
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX && cssColorsCache != null) {
                final CssColorSets sets = s;
                scheduleBinaryCacheSave("v1_css_colors.bin", () ->
                        saveCssColorsToBinaryCache(getBinaryCacheFile("v1_css_colors.bin"), sets));
            }
        }
    }

    private static void loadJsonSnippetsFromAssets() {
        synchronized (lock) {
            if (jsonSnippetsCache != null) return;
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX) {
                File cacheFile = getBinaryCacheFile("v1_json_snippets.bin");
                StaticCompletionItem[] cached = loadFlatItemsFromBinaryCache(cacheFile);
                if (cached != null && cached.length > 0) {
                    jsonSnippetsCache = cached;
                    return;
                }
            }
            String json = StaticAssetReader.readAsset(JSON_SNIPPETS_ASSET);
            jsonSnippetsCache = parseFlatItemArray(json, /*acceptsColor*/false);
            if (FeatureFlags.USE_REFACTORED_COMPLETION_INDEX && jsonSnippetsCache != null) {
                final StaticCompletionItem[] snips = jsonSnippetsCache;
                scheduleBinaryCacheSave("v1_json_snippets.bin", () ->
                        saveFlatItemsToBinaryCache(getBinaryCacheFile("v1_json_snippets.bin"), snips));
            }
        }
    }

    // --- Direct-from-JSON loaders (test entry points) ------------------

    /**
     * Public for test injection: parse a JS keywords JSON string
     * into {@link StaticCompletionItem} array.
     */
    public static StaticCompletionItem[] parseJsKeywords(String json) {
        return parseFlatItemArray(json, false);
    }

    /**
     * Public for test injection: parse an HTML tags JSON string.
     */
    public static StaticCompletionItem[] parseHtmlTags(String json) {
        return parseHtmlTags(json, new java.util.ArrayList<>(), new java.util.ArrayList<>());
    }

    /**
     * Overload that also populates {@code outGlobalAttrs} and
     * {@code outGlobalPrefixes}.
     */
    public static StaticCompletionItem[] parseHtmlTags(String json,
                                                       List<String> outGlobalAttrs,
                                                       List<String> outGlobalPrefixes) {
        List<StaticCompletionItem> out = new ArrayList<>();
        try {
            String trimmed = json.trim();
            JSONArray arr;
            if (trimmed.startsWith("[")) {
                arr = new JSONArray(trimmed);
            } else {
                JSONObject root = new JSONObject(trimmed);
                arr = root.optJSONArray("tags");
                if (arr == null) arr = root.optJSONArray("items");
                if (arr == null) arr = new JSONArray();
                JSONArray g = root.optJSONArray("globalAttributes");
                if (g != null) {
                    for (int i = 0; i < g.length(); i++) {
                        outGlobalAttrs.add(g.optString(i, ""));
                    }
                }
                JSONArray p = root.optJSONArray("globalAttributePrefixes");
                if (p != null) {
                    for (int i = 0; i < p.length(); i++) {
                        outGlobalPrefixes.add(p.optString(i, ""));
                    }
                }
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String tag = o.optString("tag", null);
                if (tag == null) tag = o.optString("element", "");
                String snippet = o.optString("snippet", "<" + tag + ">|</" + tag + ">");
                String detail = o.optString("detail", "");
                boolean selfClosing = o.optBoolean("selfClosing", false);
                String[] attrs = readStringArray(o, "attributes");
                out.add(new StaticCompletionItem(
                        tag, snippet, detail, "TAG",
                        attrs, null, false, selfClosing));
            }
        } catch (JSONException e) {
            // Malformed JSON → return empty.
        }
        return out.toArray(new StaticCompletionItem[0]);
    }

    /**
     * Public for test injection: parse a CSS properties JSON string.
     */
    public static StaticCompletionItem[] parseCssProperties(String json) {
        List<StaticCompletionItem> out = new ArrayList<>();
        try {
            String trimmed = json.trim();
            JSONArray arr;
            if (trimmed.startsWith("[")) {
                arr = new JSONArray(trimmed);
            } else {
                JSONObject root = new JSONObject(trimmed);
                arr = root.optJSONArray("items");
                if (arr == null) arr = root.optJSONArray("properties");
                if (arr == null) arr = new JSONArray();
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String property = o.optString("property", null);
                if (property == null) property = o.optString("label", "");
                String detail = o.optString("detail", "");
                String[] values = readStringArray(o, "values");
                boolean acceptsColor = o.optBoolean("acceptsColor", false);
                out.add(new StaticCompletionItem(
                        property, property, detail, "PROPERTY",
                        null, values, acceptsColor, false));
            }
        } catch (JSONException e) {
            // Malformed JSON → return empty.
        }
        return out.toArray(new StaticCompletionItem[0]);
    }

    /**
     * Public for test injection: parse a CSS colors JSON object.
     */
    public static CssColorSets parseCssColors(String json) {
        CssColorSets s = new CssColorSets();
        try {
            JSONObject o = new JSONObject(json);
            s.colors = readStringArray(o, "colors");
            String[] colorFuncs = readStringArray(o, "color_functions");
            if (colorFuncs.length == 0) colorFuncs = readStringArray(o, "colorFunctions");
            s.colorFunctions = colorFuncs;
            String[] globalFuncs = readStringArray(o, "global_functions");
            if (globalFuncs.length == 0) globalFuncs = readStringArray(o, "globalFunctions");
            s.globalFunctions = globalFuncs;
        } catch (JSONException ignored) {
            // Leave defaults.
        }
        return s;
    }

    private static StaticCompletionItem[] parseFlatItemArray(String json, boolean acceptsColorDefault) {
        List<StaticCompletionItem> out = new ArrayList<>();
        try {
            String trimmed = json.trim();
            JSONArray arr;
            if (trimmed.startsWith("[")) {
                arr = new JSONArray(trimmed);
            } else {
                JSONObject root = new JSONObject(trimmed);
                arr = root.optJSONArray("items");
                if (arr == null) arr = new JSONArray();
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String label = o.getString("label");
                String detail = o.optString("detail", "");
                String type = o.optString("type", "KEYWORD");
                String insertText = o.optString("insertText", null);
                if (insertText == null) {
                    insertText = o.optString("snippet", label);
                }
                out.add(new StaticCompletionItem(
                        label, insertText, detail, type,
                        null, null, acceptsColorDefault, false));
            }
        } catch (JSONException e) {
            // Malformed JSON → return empty.
        }
        return out.toArray(new StaticCompletionItem[0]);
    }

    // --- Internal parsers & binary cache management --------------------

    public static void setCustomCacheDirForTest(File dir) {
        customCacheDirForTest = dir;
    }

    public static File getCacheDirectory() {
        if (customCacheDirForTest != null) {
            if (!customCacheDirForTest.exists()) customCacheDirForTest.mkdirs();
            return customCacheDirForTest;
        }
        android.content.Context ctx = StaticAssetReader.getAppContext();
        File baseDir = (ctx != null && ctx.getFilesDir() != null)
                ? ctx.getFilesDir()
                : new File(System.getProperty("java.io.tmpdir", "."));
        File cacheDir = new File(baseDir, ".vcode/cache/completions");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
        return cacheDir;
    }

    private static File getBinaryCacheFile(String fileName) {
        return new File(getCacheDirectory(), fileName);
    }

    private static void scheduleBinaryCacheSave(String name, Runnable task) {
        try {
            com.cocode.vcode.ide.utils.ExecutorProvider.getInstance().runOnIo(task);
        } catch (Throwable t) {
            new Thread(task, "vcode-cache-" + name).start();
        }
    }

    public static final class HtmlTagsBinaryResult {
        public final StaticCompletionItem[] tags;
        public final String[] globalAttributes;
        public final String[] globalAttributePrefixes;

        public HtmlTagsBinaryResult(StaticCompletionItem[] tags, String[] globalAttributes, String[] globalAttributePrefixes) {
            this.tags = tags;
            this.globalAttributes = globalAttributes;
            this.globalAttributePrefixes = globalAttributePrefixes;
        }
    }

    public static HtmlTagsBinaryResult loadHtmlTagsFromBinaryCache(File file) {
        if (!file.exists() || file.length() < 8) return null;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_CACHE_MAGIC || version != BINARY_CACHE_VERSION) {
                return null;
            }
            int tagCount = dis.readInt();
            StaticCompletionItem[] tags = new StaticCompletionItem[tagCount];
            for (int i = 0; i < tagCount; i++) {
                String label = dis.readUTF();
                String insertText = dis.readUTF();
                String detail = dis.readUTF();
                String type = dis.readUTF();
                boolean selfClosing = dis.readBoolean();
                int attrCount = dis.readShort();
                String[] attrs = new String[attrCount];
                for (int j = 0; j < attrCount; j++) {
                    attrs[j] = dis.readUTF();
                }
                tags[i] = new StaticCompletionItem(label, insertText, detail, type, attrs, null, false, selfClosing);
            }
            int globalCount = dis.readShort();
            String[] globalAttrs = new String[globalCount];
            for (int i = 0; i < globalCount; i++) {
                globalAttrs[i] = dis.readUTF();
            }
            int prefixCount = dis.readShort();
            String[] prefixes = new String[prefixCount];
            for (int i = 0; i < prefixCount; i++) {
                prefixes[i] = dis.readUTF();
            }
            return new HtmlTagsBinaryResult(tags, globalAttrs, prefixes);
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveHtmlTagsToBinaryCache(File file, StaticCompletionItem[] tags, String[] globalAttrs, String[] prefixes) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
            dos.writeInt(BINARY_CACHE_MAGIC);
            dos.writeInt(BINARY_CACHE_VERSION);
            dos.writeInt(tags.length);
            for (StaticCompletionItem item : tags) {
                dos.writeUTF(item.label != null ? item.label : "");
                dos.writeUTF(item.insertText != null ? item.insertText : "");
                dos.writeUTF(item.detail != null ? item.detail : "");
                dos.writeUTF(item.type != null ? item.type : "");
                dos.writeBoolean(item.selfClosing);
                if (item.attributes != null) {
                    dos.writeShort(item.attributes.length);
                    for (String a : item.attributes) {
                        dos.writeUTF(a != null ? a : "");
                    }
                } else {
                    dos.writeShort(0);
                }
            }
            dos.writeShort(globalAttrs.length);
            for (String ga : globalAttrs) {
                dos.writeUTF(ga != null ? ga : "");
            }
            dos.writeShort(prefixes.length);
            for (String p : prefixes) {
                dos.writeUTF(p != null ? p : "");
            }
            dos.flush();
            if (file.exists()) file.delete();
            tmp.renameTo(file);
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    public static StaticCompletionItem[] loadCssPropertiesFromBinaryCache(File file) {
        if (!file.exists() || file.length() < 8) return null;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_CACHE_MAGIC || version != BINARY_CACHE_VERSION) {
                return null;
            }
            int count = dis.readInt();
            StaticCompletionItem[] items = new StaticCompletionItem[count];
            for (int i = 0; i < count; i++) {
                String label = dis.readUTF();
                String detail = dis.readUTF();
                boolean acceptsColor = dis.readBoolean();
                int valCount = dis.readShort();
                String[] vals = new String[valCount];
                for (int j = 0; j < valCount; j++) {
                    vals[j] = dis.readUTF();
                }
                items[i] = new StaticCompletionItem(label, label, detail, "PROPERTY", null, vals, acceptsColor, false);
            }
            return items;
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveCssPropertiesToBinaryCache(File file, StaticCompletionItem[] props) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
            dos.writeInt(BINARY_CACHE_MAGIC);
            dos.writeInt(BINARY_CACHE_VERSION);
            dos.writeInt(props.length);
            for (StaticCompletionItem p : props) {
                dos.writeUTF(p.label != null ? p.label : "");
                dos.writeUTF(p.detail != null ? p.detail : "");
                dos.writeBoolean(p.acceptsColor);
                if (p.values != null) {
                    dos.writeShort(p.values.length);
                    for (String v : p.values) {
                        dos.writeUTF(v != null ? v : "");
                    }
                } else {
                    dos.writeShort(0);
                }
            }
            dos.flush();
            if (file.exists()) file.delete();
            tmp.renameTo(file);
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    public static CssColorSets loadCssColorsFromBinaryCache(File file) {
        if (!file.exists() || file.length() < 8) return null;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_CACHE_MAGIC || version != BINARY_CACHE_VERSION) {
                return null;
            }
            CssColorSets s = new CssColorSets();
            int colorCount = dis.readShort();
            s.colors = new String[colorCount];
            for (int i = 0; i < colorCount; i++) {
                s.colors[i] = dis.readUTF();
            }
            int funcCount = dis.readShort();
            s.colorFunctions = new String[funcCount];
            for (int i = 0; i < funcCount; i++) {
                s.colorFunctions[i] = dis.readUTF();
            }
            int gFuncCount = dis.readShort();
            s.globalFunctions = new String[gFuncCount];
            for (int i = 0; i < gFuncCount; i++) {
                s.globalFunctions[i] = dis.readUTF();
            }
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveCssColorsToBinaryCache(File file, CssColorSets sets) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
            dos.writeInt(BINARY_CACHE_MAGIC);
            dos.writeInt(BINARY_CACHE_VERSION);
            dos.writeShort(sets.colors.length);
            for (String c : sets.colors) dos.writeUTF(c != null ? c : "");
            dos.writeShort(sets.colorFunctions.length);
            for (String cf : sets.colorFunctions) dos.writeUTF(cf != null ? cf : "");
            dos.writeShort(sets.globalFunctions.length);
            for (String gf : sets.globalFunctions) dos.writeUTF(gf != null ? gf : "");
            dos.flush();
            if (file.exists()) file.delete();
            tmp.renameTo(file);
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    public static StaticCompletionItem[] loadFlatItemsFromBinaryCache(File file) {
        if (!file.exists() || file.length() < 8) return null;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_CACHE_MAGIC || version != BINARY_CACHE_VERSION) {
                return null;
            }
            int count = dis.readInt();
            StaticCompletionItem[] items = new StaticCompletionItem[count];
            for (int i = 0; i < count; i++) {
                String label = dis.readUTF();
                String insertText = dis.readUTF();
                String detail = dis.readUTF();
                String type = dis.readUTF();
                items[i] = new StaticCompletionItem(label, insertText, detail, type, null, null, false, false);
            }
            return items;
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveFlatItemsToBinaryCache(File file, StaticCompletionItem[] items) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
            dos.writeInt(BINARY_CACHE_MAGIC);
            dos.writeInt(BINARY_CACHE_VERSION);
            dos.writeInt(items.length);
            for (StaticCompletionItem item : items) {
                dos.writeUTF(item.label != null ? item.label : "");
                dos.writeUTF(item.insertText != null ? item.insertText : "");
                dos.writeUTF(item.detail != null ? item.detail : "");
                dos.writeUTF(item.type != null ? item.type : "");
            }
            dos.flush();
            if (file.exists()) file.delete();
            tmp.renameTo(file);
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    private static String[] readStringArray(JSONObject o, String key) {
        JSONArray arr = o.optJSONArray(key);
        if (arr == null) return new String[0];
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(arr.optString(i, ""));
        }
        return out.toArray(new String[0]);
    }

    private static Map<String, StaticCompletionItem> indexCssProperties(StaticCompletionItem[] items) {
        Map<String, StaticCompletionItem> map = new LinkedHashMap<>(items.length * 2);
        Set<String> seen = new HashSet<>();
        for (StaticCompletionItem item : items) {
            String key = item.label.toLowerCase();
            if (seen.add(key)) {
                map.put(key, item);
            }
        }
        return map;
    }

    /**
     * Holder returned by {@link #parseCssColors(String)}.
     */
    public static final class CssColorSets {
        public String[] colors = new String[0];
        public String[] colorFunctions = new String[0];
        public String[] globalFunctions = new String[0];
    }
}
