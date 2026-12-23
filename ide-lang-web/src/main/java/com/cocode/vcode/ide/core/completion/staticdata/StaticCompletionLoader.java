package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.language.css.CssDefinitions;
import com.cocode.vcode.ide.core.language.js.JsDocumentationProvider;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.utils.ColorParser;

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
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * High-performance one-time loader and in-memory registry for unified static language metadata.
 *
 * Consolidates HTML, CSS, JavaScript, and JSON specifications into immutable in-memory models.
 * Binary cache serialization (v2_html.bin, v2_css.bin, v2_js.bin) allows cold startup loads in
 * under 2ms without JSON parsing overhead.
 */
public final class StaticCompletionLoader {

    // Unified specification asset paths
    public static final String HTML_DATA_ASSET = "data/html.json";
    public static final String CSS_DATA_ASSET = "data/css.json";
    public static final String JS_DATA_ASSET = "data/javascript.json";
    public static final String JSDOC_DATA_ASSET = "data/jsdoc.json";

    // Backward-compatible asset path constants for test injection
    public static final String JS_KEYWORDS_ASSET = "completions/js_keywords.json";
    public static final String JS_BUILTINS_ASSET = "completions/js_builtins.json";
    public static final String HTML_TAGS_ASSET = "completions/html_tags.json";
    public static final String HTML_ATTRIBUTES_ASSET = "completions/html_attributes.json";
    public static final String CSS_PROPERTIES_ASSET = "completions/css_properties.json";
    public static final String CSS_VALUES_ASSET = "completions/css_values.json";
    public static final String CSS_COLORS_ASSET = "completions/css_colors.json";
    public static final String JSON_SCHEMAS_ASSET = "data/json_schemas.json";
    public static final String MARKDOWN_DATA_ASSET = "data/markdown.json";
    public static final String TS_DATA_ASSET = "data/typescript.json";
    public static final String HTML_BLANK_TEMPLATE_ASSET = "templates/template_blank.html";

    private static final int BINARY_CACHE_MAGIC = 0x56434D50; // "VCMP"
    private static final int BINARY_CACHE_VERSION = 13;
    private static volatile File customCacheDirForTest;
    private static volatile Runnable beforeBinaryCacheAccessHook;
    private static final Object lock = new Object();
    private static final Object BINARY_CACHE_IO_LOCK = new Object();

    // --- Unified Specification Models ---
    private static volatile HtmlSpecification htmlSpecificationCache;
    private static volatile CssSpecification cssSpecificationCache;
    private static volatile JsSpecification jsSpecificationCache;
    private static volatile JsDocSpec jsDocSpecificationCache;
    private static volatile JsonSchemaSpec jsonSchemaSpecCache;
    private static volatile MarkdownSpec markdownSpecCache;
    private static volatile TsSpecification tsSpecCache;

    // --- Cached raw static state ---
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

    // --- Unified Specifications Public API ------------------------------------

    public static HtmlSpecification getHtmlSpecification() {
        if (htmlSpecificationCache == null) {
            loadHtmlData();
        }
        return htmlSpecificationCache;
    }

    public static CssSpecification getCssSpecification() {
        if (cssSpecificationCache == null) {
            loadCssData();
        }
        return cssSpecificationCache;
    }

    public static JsSpecification getJsSpecification() {
        if (jsSpecificationCache == null) {
            loadJsData();
        }
        return jsSpecificationCache;
    }

    public static JsDocSpec getJsDocSpecification() {
        JsDocSpec cached = jsDocSpecificationCache;
        if (cached != null) {
            return cached;
        }
        synchronized (lock) {
            if (jsDocSpecificationCache == null) {
                String json = StaticAssetReader.readAsset(JSDOC_DATA_ASSET);
                jsDocSpecificationCache = JsDocSpec.fromJson(json);
            }
            return jsDocSpecificationCache;
        }
    }

    // --- Public Getters (100% Backward Compatible) ----------------------------

    public static StaticCompletionItem[] getJsKeywords() {
        if (jsKeywordsCache == null) {
            loadJsData();
        }
        return jsKeywordsCache != null ? jsKeywordsCache : new StaticCompletionItem[0];
    }

    public static StaticCompletionItem[] getHtmlTags() {
        if (htmlTagsCache == null) {
            loadHtmlData();
        }
        return htmlTagsCache != null ? htmlTagsCache : new StaticCompletionItem[0];
    }

    public static String[] getHtmlGlobalAttributes() {
        if (htmlGlobalAttributesCache == null) {
            loadHtmlData();
        }
        return htmlGlobalAttributesCache != null ? htmlGlobalAttributesCache : new String[0];
    }

    public static String[] getHtmlGlobalAttributePrefixes() {
        if (htmlGlobalAttributePrefixesCache == null) {
            loadHtmlData();
        }
        return htmlGlobalAttributePrefixesCache != null ? htmlGlobalAttributePrefixesCache : new String[0];
    }

    public static StaticCompletionItem[] getCssProperties() {
        if (cssPropertiesCache == null) {
            loadCssData();
        }
        return cssPropertiesCache != null ? cssPropertiesCache : new StaticCompletionItem[0];
    }

    public static StaticCompletionItem getCssProperty(String name) {
        if (name == null) return null;
        if (cssPropertyMapCache == null) {
            loadCssData();
        }
        return cssPropertyMapCache != null ? cssPropertyMapCache.get(name.toLowerCase()) : null;
    }

    public static String[] getCssColors() {
        if (cssColorsCache == null) {
            loadCssData();
        }
        return cssColorsCache != null ? cssColorsCache : new String[0];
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
        if (cssColorFunctionsCache == null) {
            loadCssData();
        }
        return cssColorFunctionsCache != null ? cssColorFunctionsCache : new String[0];
    }

    public static String[] getCssGlobalFunctions() {
        if (cssGlobalFunctionsCache == null) {
            loadCssData();
        }
        return cssGlobalFunctionsCache != null ? cssGlobalFunctionsCache : new String[0];
    }

    public static StaticCompletionItem[] getJsonSnippets() {
        if (jsonSnippetsCache == null) {
            loadJsonSnippetsFromAssets();
        }
        return jsonSnippetsCache != null ? jsonSnippetsCache : new StaticCompletionItem[0];
    }

    public static List<StreamingCompletionReader.HtmlAttributeEntry> getHtmlAttributes() {
        if (htmlAttributesCache == null) {
            loadHtmlData();
        }
        return htmlAttributesCache != null ? htmlAttributesCache : Collections.emptyList();
    }

    public static List<StreamingCompletionReader.JsBuiltinEntry> getJsBuiltins() {
        if (jsBuiltinsCache == null) {
            loadJsData();
        }
        return jsBuiltinsCache != null ? jsBuiltinsCache : Collections.emptyList();
    }

    public static StreamingCompletionReader.CssValuesData getCssValuesData() {
        if (cssValuesDataCache == null) {
            loadCssData();
        }
        return cssValuesDataCache != null ? cssValuesDataCache :
                new StreamingCompletionReader.CssValuesData(new String[0], new String[0], new String[0], new String[0]);
    }

    // --- Consolidated CompletionItem Registries & TwoTierIndexes -------

    public static List<CompletionItem> getHtmlTagCompletionItems() {
        if (htmlTagCompletionItemsCache == null) {
            synchronized (lock) {
                if (htmlTagCompletionItemsCache == null) {
                    HtmlSpecification spec = getHtmlSpecification();
                    StaticCompletionItem[] tags = spec != null ? spec.tags : getHtmlTags();
                    List<CompletionItem> list = new ArrayList<>(tags.length);
                    for (StaticCompletionItem t : tags) {
                        String insert = t.insertText;
                        if (insert != null && insert.contains("|") && !insert.contains("$")) {
                            insert = insert.replace("|", "$0");
                        }
                        CompletionItem tagItem = new CompletionItem(t.label, insert, "", CompletionItem.Type.TAG, 0);
                        CompletionPresentationNormalizer.applyKind(tagItem, "html.tag");
                        HtmlSpecification.TagMetadata meta = spec != null
                                ? spec.tagMetadataMap.get(t.label.toLowerCase(java.util.Locale.ROOT))
                                : null;
                        if (meta != null && meta.deprecated) {
                            tagItem.setProximityBoost(-1000);
                            tagItem.setSortScore(-1000);
                        }
                        String doc = com.cocode.vcode.ide.core.language.html.HtmlDocumentationProvider.formatElementMarkdown(meta);
                        if (doc == null || doc.isEmpty()) {
                            doc = StreamingCompletionReader.getLazyDocumentation("html", t.label);
                        }
                        if (doc == null || doc.isEmpty()) {
                            doc = t.detail;
                        }
                        if (doc != null && !doc.isEmpty()) {
                            tagItem.setDocumentation(doc);
                        }
                        list.add(tagItem);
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
            // Ensure HTML definitions are loaded before acquiring the static loader lock to prevent
            // lock inversion deadlocks with threads that synchronize on HtmlDefinitions.class first.
            com.cocode.vcode.ide.core.language.html.HtmlDefinitions.ensureLoaded();
            List<CompletionItem> globalAttrs = com.cocode.vcode.ide.core.language.html.HtmlDefinitions.getGlobalAttrs();

            synchronized (lock) {
                if (htmlTagAttributeMapCache == null) {
                    StaticCompletionItem[] tags = getHtmlTags();
                    Map<String, List<CompletionItem>> map = new LinkedHashMap<>();

                    for (StaticCompletionItem t : tags) {
                        List<CompletionItem> attrList = new ArrayList<>(globalAttrs);
                        if (t.attributes != null) {
                            for (int j = 0; j < t.attributes.length; j++) {
                                String attr = t.attributes[j];
                                boolean isBool = HtmlStaticCompletionDispatcher.isHtmlBooleanAttribute(attr);
                                String insert = isBool ? attr : attr + "=\"\"";
                                CompletionItem attrItem = new CompletionItem(attr, insert, "",
                                        CompletionItem.Type.ATTRIBUTE, computeAttrCursorOffset(insert));
                                CompletionPresentationNormalizer.applyKind(attrItem,
                                        isBool ? "html.booleanAttribute" : "html.attribute");
                                attrList.add(0, attrItem);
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
                        String boilerplate = template.replace("  <body>\n\n  </body>", "  <body>\n    $0\n  </body>")
                                .replace("  <body>\r\n\r\n  </body>", "  <body>\r\n    $0\r\n  </body>")
                                .replace("<body>\n\n", "<body>\n    $0\n")
                                .replace("<body>\r\n\r\n", "<body>\r\n    $0\r\n");
                        if (!boilerplate.contains("$0")) {
                            boilerplate = boilerplate.replace("<body>", "<body>\n    $0");
                        }
                        htmlBoilerplateCache = boilerplate;
                    } else {
                        htmlBoilerplateCache = "<!DOCTYPE html>\n<html>\n<head>\n    <title>${1:Document}</title>\n</head>\n<body>\n    $0\n</body>\n</html>";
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
                    CssSpecification spec = getCssSpecification();
                    StaticCompletionItem[] props = spec != null ? spec.properties : getCssProperties();
                    List<CompletionItem> list = new ArrayList<>(props.length);
                    for (StaticCompletionItem p : props) {
                        CompletionItem propItem = new CompletionItem(p.label, p.label + ": |;",
                                "", CompletionItem.Type.CSS_PROPERTY, 0);
                        CompletionPresentationNormalizer.applyKind(propItem, "css.property");
                        String lower = p.label.toLowerCase(java.util.Locale.ROOT);
                        CssSpecification.PropertyMetadata meta = spec != null ? spec.propertyMetadataMap.get(lower) : null;
                        if (meta != null && meta.deprecated) {
                            propItem.setProximityBoost(-1000);
                        } else if (p.label.startsWith("-")) {
                            propItem.setProximityBoost(-500);
                        }
                        String doc = meta != null
                                ? com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.formatPropertyMarkdown(meta)
                                : null;
                        if (doc == null || doc.isEmpty()) {
                            doc = StreamingCompletionReader.getLazyDocumentation("css_prop", p.label);
                        }
                        if (doc == null || doc.isEmpty()) {
                            doc = p.detail;
                        }
                        if (doc != null && !doc.isEmpty()) {
                            propItem.setDocumentation(doc);
                        }
                        list.add(propItem);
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
                        CompletionItem tagItem = new CompletionItem(t.label, t.label + " ", "",
                                CompletionItem.Type.TAG, 0);
                        CompletionPresentationNormalizer.applyKind(tagItem, "html.tag");
                        list.add(tagItem);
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
            // Compute outside lock so ColorParser.parse() never nests under StaticCompletionLoader.lock.
            CssSpecification spec = getCssSpecification();
            String[] colors = spec != null ? spec.colors : getCssColors();
            String[] colorFuncs = spec != null ? spec.colorFunctions : getCssColorFunctions();
            Map<String, String> colorHexMap = spec != null ? spec.colorHexMap : Collections.emptyMap();
            Map<String, String> systemColors = spec != null ? spec.systemColors : Collections.emptyMap();
            List<CompletionItem> list = new ArrayList<>(colors.length + systemColors.size() + colorFuncs.length);
            for (String c : colors) {
                CompletionItem cItem = new CompletionItem(c, c, "", CompletionItem.Type.CSS_VALUE, 0);
                String hex = colorHexMap.get(c.toLowerCase(java.util.Locale.ROOT));
                if (hex != null && hex.startsWith("#")) {
                    CompletionPresentationNormalizer.applyOrigin(cItem, null, hex);
                    Integer parsed = ColorParser.parse(hex);
                    if (parsed != null) {
                        cItem.setCustomColor(parsed);
                    }
                    cItem.setDocumentation("### `" + c + "`\n\nNamed CSS color (`" + hex + "`).");
                } else {
                    CompletionPresentationNormalizer.applyKind(cItem, "css.color");
                    Integer parsed = ColorParser.parse(hex != null ? hex : c);
                    if (parsed != null) {
                        cItem.setCustomColor(parsed);
                    }
                    cItem.setDocumentation(hex != null && !hex.isEmpty()
                            ? "### `" + c + "`\n\nCSS color keyword (`" + hex + "`)."
                            : "### `" + c + "`\n\nCSS color keyword.");
                }
                list.add(cItem);
            }
            for (Map.Entry<String, String> sys : systemColors.entrySet()) {
                CompletionItem sysItem = new CompletionItem(sys.getKey(), sys.getKey(), "", CompletionItem.Type.CSS_VALUE, 0);
                CompletionPresentationNormalizer.applyKind(sysItem, "css.color");
                sysItem.setProximityBoost(-50);
                sysItem.setDocumentation("### `" + sys.getKey() + "`\n\nCSS Color 4 system color: " + sys.getValue());
                list.add(sysItem);
            }
            for (String cf : colorFuncs) {
                String label;
                if (cf.contains("$")) {
                    int p = cf.indexOf('(');
                    label = p > 0 ? cf.substring(0, p) + "()" : com.cocode.vcode.ide.core.snippet.TextMateSnippetParser.renderPlain(cf);
                } else {
                    label = cf.replace("|", "");
                }
                CompletionItem cfItem = new CompletionItem(label, cf, "", CompletionItem.Type.CSS_VALUE, 0);
                CompletionPresentationNormalizer.applyKind(cfItem, "css.function");
                // Keep CSS functions below property-specific values (120) and CSS-wide keywords (60).
                cfItem.setProximityBoost(10);
                String fnKey = label;
                int open = fnKey.indexOf('(');
                if (open > 0) fnKey = fnKey.substring(0, open);
                CssSpecification.FunctionMetadata fm = spec != null
                        ? spec.functionMetadataMap.get(fnKey.toLowerCase(java.util.Locale.ROOT))
                        : null;
                String doc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.formatFunctionMarkdown(fm);
                if (doc != null && !doc.isEmpty()) {
                    cfItem.setDocumentation(doc);
                }
                list.add(cfItem);
            }
            List<CompletionItem> built = Collections.unmodifiableList(list);
            synchronized (lock) {
                if (cssColorCompletionItemsCache == null) {
                    cssColorCompletionItemsCache = built;
                }
            }
        }
        return cssColorCompletionItemsCache;
    }

    public static TwoTierIndex getCssColorIndex() {
        if (cssColorIndexCache == null) {
            List<CompletionItem> items = getCssColorCompletionItems();
            synchronized (lock) {
                if (cssColorIndexCache == null) {
                    cssColorIndexCache = new TwoTierIndex(items);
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
                        String label;
                        if (f.contains("$")) {
                            int p = f.indexOf('(');
                            label = p > 0 ? f.substring(0, p) + "()" : com.cocode.vcode.ide.core.snippet.TextMateSnippetParser.renderPlain(f);
                        } else {
                            label = f.replace("|", "");
                        }
                        CompletionItem funcItem = new CompletionItem(label, f, "", CompletionItem.Type.CSS_VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(funcItem, "css.function");
                        // Keep CSS functions below property-specific values (120) and CSS-wide keywords (60).
                        funcItem.setProximityBoost(10);
                        String doc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getFunctionMarkdown(label);
                        if (doc != null && !doc.isEmpty()) {
                            funcItem.setDocumentation(doc);
                        }
                        list.add(funcItem);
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
                        String insertText = k.insertText;
                        if (insertText != null && insertText.contains("|") && !insertText.contains("$")) {
                            insertText = insertText.replace("|", "$0");
                        }
                        CompletionItem.Type type = CompletionItem.Type.KEYWORD;
                        if ("BUILTIN".equalsIgnoreCase(k.type)) {
                            type = CompletionItem.Type.BUILTIN;
                        } else if ("SNIPPET".equalsIgnoreCase(k.type)) {
                            type = CompletionItem.Type.SNIPPET;
                        }
                        CompletionItem kwItem = new CompletionItem(k.label, insertText, "", type, 0);
                        if (type == CompletionItem.Type.SNIPPET || com.cocode.vcode.ide.core.snippet.TextMateSnippetParser.containsSnippetSyntax(insertText)) {
                            kwItem.setSnippet(true);
                            kwItem.setInsertTextFormat(com.cocode.vcode.ide.core.lsp.model.InsertTextFormat.SNIPPET);
                        }
                        if (type == CompletionItem.Type.KEYWORD) {
                            CompletionPresentationNormalizer.applyKind(kwItem, "js.keyword");
                        } else if (type == CompletionItem.Type.BUILTIN) {
                            CompletionPresentationNormalizer.applyKind(kwItem,
                                    "Global".equalsIgnoreCase(k.detail) ? "js.global" : "js.builtin");
                        } else if (type == CompletionItem.Type.SNIPPET) {
                            CompletionPresentationNormalizer.applyKind(kwItem, "snippet");
                        } else {
                            CompletionPresentationNormalizer.applyOrigin(kwItem, null, k.detail);
                        }
                        String doc = com.cocode.vcode.ide.core.language.js.JsDocumentationProvider.resolveIdentifierDoc(k.label, "javascript");
                        if (doc == null || doc.isEmpty()) {
                            doc = StreamingCompletionReader.getLazyDocumentation(type == CompletionItem.Type.BUILTIN ? "js_builtin" : "keyword", k.label);
                        }
                        if (doc == null || doc.isEmpty()) {
                            doc = k.detail;
                        }
                        if (doc != null && !doc.isEmpty()) {
                            kwItem.setDocumentation(doc);
                        }
                        JsSpecification spec = getJsSpecification();
                        if (spec != null && spec.isDeprecatedGlobal(k.label)) {
                            kwItem.setProximityBoost(-1000);
                            if (doc == null || !doc.contains("@deprecated")) {
                                kwItem.setDocumentation(doc == null || doc.isEmpty() ? "@deprecated" : "@deprecated\n\n" + doc);
                            }
                        }
                        list.add(kwItem);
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
                        list.add(new CompletionItem(k.label, k.insertText, k.detail,
                                CompletionItem.Type.SNIPPET, 0));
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

    public static JsonSchemaSpec getJsonSchemaSpec() {
        JsonSchemaSpec cached = jsonSchemaSpecCache;
        if (cached != null) {
            return cached;
        }
        synchronized (lock) {
            if (jsonSchemaSpecCache == null) {
                String json = StaticAssetReader.readAsset(JSON_SCHEMAS_ASSET);
                jsonSchemaSpecCache = JsonSchemaSpec.fromJson(json);
            }
            return jsonSchemaSpecCache;
        }
    }

    public static MarkdownSpec getMarkdownSpec() {
        MarkdownSpec cached = markdownSpecCache;
        if (cached != null) {
            return cached;
        }
        synchronized (lock) {
            if (markdownSpecCache == null) {
                String json = StaticAssetReader.readAsset(MARKDOWN_DATA_ASSET);
                markdownSpecCache = MarkdownSpec.fromJson(json);
            }
            return markdownSpecCache;
        }
    }

    public static TsSpecification getTsSpecification() {
        TsSpecification cached = tsSpecCache;
        if (cached != null) {
            return cached;
        }
        synchronized (lock) {
            if (tsSpecCache == null) {
                try {
                    String json = StaticAssetReader.readAsset(TS_DATA_ASSET);
                    tsSpecCache = TsSpecification.fromJson(json);
                } catch (Exception e) {
                    IdeLogger.Global.w("StaticCompletionLoader", "Failed to load " + TS_DATA_ASSET, e);
                    tsSpecCache = TsSpecification.EMPTY;
                }
            }
            return tsSpecCache;
        }
    }

    public static Map<String, List<CompletionItem>> getJsonSchemaKeysMap() {
        if (jsonSchemaKeysMapCache == null) {
            JsonSchemaSpec spec = getJsonSchemaSpec();
            synchronized (lock) {
                if (jsonSchemaKeysMapCache == null) {
                    Map<String, List<CompletionItem>> map = new LinkedHashMap<>();
                    String[] legacyKeys = {
                            "package.json",
                            "tsconfig.json",
                            "tsconfig_compilerOptions",
                            ".eslintrc.json",
                            "manifest.json"
                    };
                    for (String legacyKey : legacyKeys) {
                        Map<String, JsonSchemaSpec.PropertySpec> props = null;
                        if ("tsconfig_compilerOptions".equals(legacyKey)) {
                            JsonSchemaSpec.SchemaDefinition tsSchema = spec.getSchema("tsconfig.json");
                            JsonSchemaSpec.PropertySpec compilerOpts = tsSchema != null
                                    ? tsSchema.getProperty("compilerOptions")
                                    : null;
                            if (compilerOpts != null && !compilerOpts.properties.isEmpty()) {
                                props = compilerOpts.properties;
                            }
                        } else {
                            JsonSchemaSpec.SchemaDefinition schema = spec.getSchema(legacyKey);
                            if (schema != null && !schema.properties.isEmpty()) {
                                props = schema.properties;
                            }
                        }
                        if (props != null) {
                            List<CompletionItem> items = new ArrayList<>(props.size());
                            for (JsonSchemaSpec.PropertySpec prop : props.values()) {
                                String insertSnippet = buildJsonSchemaInsertText(prop);
                                CompletionItem.Type type = insertSnippet.contains("$")
                                        ? CompletionItem.Type.SNIPPET
                                        : CompletionItem.Type.JSON_KEY;
                                CompletionItem item = new CompletionItem(prop.name, insertSnippet, "", type, 0);
                                CompletionPresentationNormalizer.applyKind(item, "json.key");
                                if (!prop.description.isEmpty()) {
                                    item.setDocumentation(prop.description);
                                }
                                items.add(item);
                            }
                            map.put(legacyKey, Collections.unmodifiableList(items));
                        }
                    }
                    jsonSchemaKeysMapCache = Collections.unmodifiableMap(map);
                }
            }
        }
        return jsonSchemaKeysMapCache;
    }

    private static String buildJsonSchemaInsertText(JsonSchemaSpec.PropertySpec prop) {
        if (prop.insertText != null && !prop.insertText.isEmpty()) {
            return prop.insertText;
        }
        if ("object".equals(prop.type)) {
            return "\"" + prop.name + "\": {\n  $0\n}";
        }
        if ("array".equals(prop.type)) {
            return "\"" + prop.name + "\": [$0]";
        }
        if ("boolean".equals(prop.type)) {
            String def = prop.defaultValue != null ? prop.defaultValue : "true";
            return "\"" + prop.name + "\": ${1:" + def + "}";
        }
        if ("integer".equals(prop.type) || "number".equals(prop.type)) {
            String def = prop.defaultValue != null ? prop.defaultValue : "0";
            return "\"" + prop.name + "\": ${1:" + def + "}";
        }
        if (prop.defaultValue != null && !prop.defaultValue.isEmpty()) {
            return "\"" + prop.name + "\": \"${1:" + prop.defaultValue + "}\"";
        }
        return "\"" + prop.name + "\": \"$0\"";
    }

    /**
     * Eagerly parses and warms all static-completion datasets and TwoTierIndexes in RAM.
     * Dispatched on app startup to guarantee zero UI latency when opening any editor.
     */
    public static void warmUp() {
        getJsSpecification();
        getJsKeywords();
        getJsKeywordCompletionItems();
        getJsKeywordIndex();

        getHtmlSpecification();
        getHtmlTags();
        getHtmlGlobalAttributes();
        getHtmlGlobalAttributePrefixes();
        getHtmlTagCompletionItems();
        getHtmlTagIndex();
        getHtmlTagAttributeMap();
        getHtmlBoilerplate();
        com.cocode.vcode.ide.core.language.html.HtmlDefinitions.ensureLoaded();

        getCssSpecification();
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
        getJsonSchemaSpec();
        getJsonSchemaKeysMap();
        getJsDocSpecification();
        getMarkdownSpec();
        getTsSpecification();

        com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine.loadBuiltinTypeTable();

        // Evict raw unparsed JSON strings from StaticAssetReader to reclaim heap memory
        StaticAssetReader.clearRawJsonStrings();
    }

    // --- Reset (test-only) ---------------------------------------------

    public static void clearRawJsonStrings() {
        StaticAssetReader.clearRawJsonStrings();
    }

    public static synchronized void resetForTest() {
        StaticAssetReader.resetForTest();
        htmlSpecificationCache = null;
        cssSpecificationCache = null;
        jsSpecificationCache = null;
        jsDocSpecificationCache = null;
        jsonSchemaSpecCache = null;
        markdownSpecCache = null;
        tsSpecCache = null;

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
        clearBinaryCaches();
        JsStaticCompletionDispatcher.clearCachesForTest();
        HtmlStaticCompletionDispatcher.clearCachesForTest();
        CssStaticCompletionDispatcher.clearCachesForTest();
        JsonStaticCompletionDispatcher.clearCachesForTest();
        com.cocode.vcode.ide.core.diagnostic.util.KnownElements.resetForTest();
        com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine.resetForTest();
    }

    /** Deletes persisted binary completion caches so updated bundled assets are re-parsed cleanly. */
    public static void clearBinaryCaches() {
        try {
            File cacheDir = getCacheDirectory();
            new File(cacheDir, "v2_html.bin").delete();
            new File(cacheDir, "v2_css.bin").delete();
            new File(cacheDir, "v2_js.bin").delete();
        } catch (Throwable ignored) {
        }
    }

    // --- Data Loaders & Binary Cache Management -----------------------

    public static void loadHtmlData() {
        synchronized (lock) {
            if (htmlSpecificationCache != null) return;

            // 1. Check for test overrides on legacy asset path
            if (StaticAssetReader.hasAssetOverride(HTML_TAGS_ASSET)) {
                String legacyOverride = StaticAssetReader.readAsset(HTML_TAGS_ASSET);
                if (!legacyOverride.isEmpty()) {
                    List<String> gAttrs = new ArrayList<>();
                    List<String> gPrefixes = new ArrayList<>();
                    StaticCompletionItem[] tags = parseHtmlTags(legacyOverride, gAttrs, gPrefixes);
                    HtmlSpecification spec = new HtmlSpecification(
                            tags, gAttrs.toArray(new String[0]), gPrefixes.toArray(new String[0]),
                            null, null, null, null, null, null);
                    setHtmlSpecification(spec);
                    return;
                }
            }

            // 2. Try warm start from binary cache
            File cacheFile = getBinaryCacheFile("v2_html.bin");
            HtmlSpecification cached = loadHtmlSpecificationFromBinaryCache(cacheFile);
            if (cached != null && cached.tags.length > 0) {
                setHtmlSpecification(cached);
                return;
            }

            // 3. Cold start: read and parse data/html.json
            String json = StaticAssetReader.readAsset(HTML_DATA_ASSET);
            HtmlSpecification spec = parseHtmlSpecification(json);
            if (spec.tags.length > 0 || StaticAssetReader.getAssetProvider() != null
                    || StaticAssetReader.hasAssetOverride(HTML_DATA_ASSET)) {
                setHtmlSpecification(spec);
            }

            // 4. Save to binary disk cache asynchronously
            if (spec != null && spec.tags.length > 0) {
                final HtmlSpecification finalSpec = spec;
                scheduleBinaryCacheSave("v2_html.bin", () ->
                        saveHtmlSpecificationToBinaryCache(getBinaryCacheFile("v2_html.bin"), finalSpec));
            }
        }
    }

    public static void loadCssData() {
        synchronized (lock) {
            if (cssSpecificationCache != null) return;

            // 1. Check for test overrides on legacy asset path
            if (StaticAssetReader.hasAssetOverride(CSS_PROPERTIES_ASSET) || StaticAssetReader.hasAssetOverride(CSS_COLORS_ASSET)) {
                String legacyPropsOverride = StaticAssetReader.hasAssetOverride(CSS_PROPERTIES_ASSET)
                        ? StaticAssetReader.readAsset(CSS_PROPERTIES_ASSET) : "";
                String legacyColorsOverride = StaticAssetReader.hasAssetOverride(CSS_COLORS_ASSET)
                        ? StaticAssetReader.readAsset(CSS_COLORS_ASSET) : "";
                if (!legacyPropsOverride.isEmpty() || !legacyColorsOverride.isEmpty()) {
                    StaticCompletionItem[] props = !legacyPropsOverride.isEmpty()
                            ? parseCssProperties(legacyPropsOverride)
                            : new StaticCompletionItem[0];
                    Map<String, StaticCompletionItem> pMap = indexCssProperties(props);
                    CssColorSets colorSets = !legacyColorsOverride.isEmpty()
                            ? parseCssColors(legacyColorsOverride)
                            : new CssColorSets();
                    CssSpecification spec = new CssSpecification(
                            props, pMap, new String[0], new String[0], new String[0],
                            Collections.emptyList(), Collections.emptyList(),
                            colorSets.colors, Collections.emptyMap(), colorSets.colorFunctions,
                            colorSets.globalFunctions, Collections.emptyList(), Collections.emptyList());
                    setCssSpecification(spec);
                    return;
                }
            }

            // 2. Try warm start from binary cache
            File cacheFile = getBinaryCacheFile("v2_css.bin");
            CssSpecification cached = loadCssSpecificationFromBinaryCache(cacheFile);
            if (cached != null && cached.properties.length > 0
                    && cached.pseudoItems != null && !cached.pseudoItems.isEmpty()
                    && cached.atRuleItems != null && !cached.atRuleItems.isEmpty()) {
                setCssSpecification(cached);
                return;
            }

            // 3. Cold start: read and parse data/css.json
            String json = StaticAssetReader.readAsset(CSS_DATA_ASSET);
            CssSpecification spec = parseCssSpecification(json);
            if (spec.properties.length > 0 || StaticAssetReader.getAssetProvider() != null
                    || StaticAssetReader.hasAssetOverride(CSS_DATA_ASSET)) {
                setCssSpecification(spec);
            }

            // 4. Save to binary disk cache asynchronously
            if (spec != null && spec.properties.length > 0) {
                final CssSpecification finalSpec = spec;
                scheduleBinaryCacheSave("v2_css.bin", () ->
                        saveCssSpecificationToBinaryCache(getBinaryCacheFile("v2_css.bin"), finalSpec));
            }
        }
    }

    public static void loadJsData() {
        synchronized (lock) {
            if (jsSpecificationCache != null) return;

            // 1. Check for test overrides on legacy asset path
            if (StaticAssetReader.hasAssetOverride(JS_KEYWORDS_ASSET)) {
                String legacyOverride = StaticAssetReader.readAsset(JS_KEYWORDS_ASSET);
                if (!legacyOverride.isEmpty()) {
                    StaticCompletionItem[] kws = parseJsKeywords(legacyOverride);
                    Set<String> kwSet = new HashSet<>();
                    for (StaticCompletionItem item : kws) {
                        if (item.label != null && !item.label.contains(" ") && !item.label.contains(".")) {
                            kwSet.add(item.label);
                        }
                    }
                    JsSpecification spec = new JsSpecification(
                            kws, kwSet, Collections.emptySet(), Collections.emptySet(), Collections.emptySet(),
                            new String[0][0], new String[0], Collections.emptyMap(), Collections.emptyMap(),
                            Collections.emptySet(), Collections.emptyMap(), Collections.emptyMap(),
                            Collections.emptyMap(), Collections.emptyMap(), Collections.emptyList());
                    setJsSpecification(spec);
                    return;
                }
            }

            // 2. Try warm start from binary cache
            File cacheFile = getBinaryCacheFile("v2_js.bin");
            JsSpecification cached = loadJsSpecificationFromBinaryCache(cacheFile);
            if (cached != null && cached.keywords.length > 0) {
                setJsSpecification(cached);
                return;
            }

            // 3. Cold start: read and parse data/javascript.json
            String json = StaticAssetReader.readAsset(JS_DATA_ASSET);
            JsSpecification spec = parseJsSpecification(json);
            if (spec.keywords.length > 0 || StaticAssetReader.getAssetProvider() != null
                    || StaticAssetReader.hasAssetOverride(JS_DATA_ASSET)) {
                setJsSpecification(spec);
            }

            // 4. Save to binary disk cache asynchronously
            if (spec != null && spec.keywords.length > 0) {
                final JsSpecification finalSpec = spec;
                scheduleBinaryCacheSave("v2_js.bin", () ->
                        saveJsSpecificationToBinaryCache(getBinaryCacheFile("v2_js.bin"), finalSpec));
            }
        }
    }

    private static void setHtmlSpecification(HtmlSpecification spec) {
        htmlSpecificationCache = spec;
        htmlTagsCache = spec.tags;
        htmlGlobalAttributesCache = spec.globalAttributes;
        htmlGlobalAttributePrefixesCache = spec.globalAttributePrefixes;
        htmlAttributesCache = spec.attributes;
        if (spec.tags != null) {
            for (StaticCompletionItem tag : spec.tags) {
                if (tag.detail != null && !tag.detail.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("html", tag.label, tag.detail);
                }
            }
        }
        if (spec.globalAttributeItems != null) {
            for (CompletionItem item : spec.globalAttributeItems) {
                String doc = item.getDocumentation();
                if (doc != null && !doc.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("html_attr", item.getLabel(), doc);
                }
            }
        }
        if (spec.eventAttributeItems != null) {
            for (CompletionItem item : spec.eventAttributeItems) {
                String doc = item.getDocumentation();
                if (doc != null && !doc.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("html_attr", item.getLabel(), doc);
                }
            }
        }
        if (spec.attributes != null) {
            for (StreamingCompletionReader.HtmlAttributeEntry ae : spec.attributes) {
                if (ae.documentation != null && !ae.documentation.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("html_attr", ae.attribute, ae.documentation);
                }
            }
        }
    }

    private static void setCssSpecification(CssSpecification spec) {
        cssSpecificationCache = spec;
        cssPropertiesCache = spec.properties;
        cssPropertyMapCache = spec.propertyMap;
        cssColorsCache = spec.colors;
        cssColorFunctionsCache = spec.colorFunctions;
        cssGlobalFunctionsCache = spec.globalFunctions;
        String[] globals = spec.globalValues != null && !spec.globalValues.isEmpty()
                ? spec.globalValues.keySet().toArray(new String[0])
                : new String[0];
        cssValuesDataCache = new StreamingCompletionReader.CssValuesData(
                globals, spec.colors, spec.colorFunctions, spec.globalFunctions);
        if (spec.properties != null) {
            for (StaticCompletionItem p : spec.properties) {
                CssSpecification.PropertyMetadata meta = spec.propertyMetadataMap.get(p.label.toLowerCase(java.util.Locale.ROOT));
                String doc = meta != null && !meta.description.isEmpty()
                        ? com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.formatPropertyMarkdown(meta)
                        : p.detail;
                if (doc != null && !doc.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("css_prop", p.label, doc);
                }
            }
        }
        if (spec.atRuleMetadataMap != null) {
            for (CssSpecification.AtRuleMetadata ar : spec.atRuleMetadataMap.values()) {
                if (ar.description != null && !ar.description.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("css_at_rule", ar.name, ar.description);
                }
            }
        }
        if (spec.pseudoMetadataMap != null) {
            for (CssSpecification.PseudoMetadata pm : spec.pseudoMetadataMap.values()) {
                if (pm.description != null && !pm.description.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("css_pseudo", pm.name, pm.description);
                }
            }
        }
        if (spec.functionMetadataMap != null) {
            for (CssSpecification.FunctionMetadata fm : spec.functionMetadataMap.values()) {
                if (fm.description != null && !fm.description.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("css_fn", fm.name, fm.description);
                }
            }
        }
    }

    private static void setJsSpecification(JsSpecification spec) {
        jsSpecificationCache = spec;
        jsKeywordsCache = spec.keywords;
        jsBuiltinsCache = spec.builtins;
        if (spec.builtins != null) {
            for (StreamingCompletionReader.JsBuiltinEntry be : spec.builtins) {
                if (be.documentation != null && !be.documentation.isEmpty()) {
                    StreamingCompletionReader.registerDocumentation("js_builtin", be.name, be.documentation);
                }
            }
        }
    }

    private static void loadJsonSnippetsFromAssets() {
        if (jsonSnippetsCache != null) return;
        // Fetch snippets outside StaticCompletionLoader.lock to avoid lock-ordering cycles with LanguageHub.
        List<com.cocode.vcode.ide.core.snippet.TextMateSnippet> tmSnippets =
                com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry.getInstance().getSnippets("json");
        StaticCompletionItem[] arr = new StaticCompletionItem[tmSnippets.size()];
        for (int i = 0; i < tmSnippets.size(); i++) {
            com.cocode.vcode.ide.core.snippet.TextMateSnippet s = tmSnippets.get(i);
            arr[i] = new StaticCompletionItem(s.getPrefix(), s.getBody(), s.getDescription(), "SNIPPET");
        }
        synchronized (lock) {
            if (jsonSnippetsCache == null) {
                jsonSnippetsCache = arr;
            }
        }
    }

    // --- Specification JSON Parsers -----------------------------------

    public static HtmlSpecification parseHtmlSpecification(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new HtmlSpecification(new StaticCompletionItem[0], new String[0], new String[0],
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyMap(), Collections.emptyList());
        }

        List<StaticCompletionItem> tags = new ArrayList<>();
        List<String> globalAttrs = new ArrayList<>();
        List<String> prefixes = new ArrayList<>();
        List<CompletionItem> globalItems = new ArrayList<>();
        List<CompletionItem> eventItems = new ArrayList<>();
        List<CompletionItem> doctypeItems = new ArrayList<>();
        List<CompletionItem> entityItems = new ArrayList<>();
        Map<String, String[]> attrValuesMap = new LinkedHashMap<>();
        List<StreamingCompletionReader.HtmlAttributeEntry> attrEntries = new ArrayList<>();
        Set<String> booleanAttrs = new java.util.LinkedHashSet<>();
        Map<String, String> valueDocsMap = new LinkedHashMap<>();
        Map<String, HtmlSpecification.TagMetadata> tagMetaMap = new LinkedHashMap<>();
        Map<String, HtmlSpecification.AttrMetadata> globalMetaMap = new LinkedHashMap<>();
        Map<String, HtmlSpecification.AttrMetadata> eventMetaMap = new LinkedHashMap<>();

        try {
            JSONObject root = new JSONObject(json);

            // Boolean attributes (parsed first so global/attribute items can reuse it)
            JSONArray boolArr = root.optJSONArray("booleanAttributes");
            if (boolArr != null) {
                for (int i = 0; i < boolArr.length(); i++) {
                    String b = boolArr.optString(i, "");
                    if (!b.isEmpty()) {
                        booleanAttrs.add(b.toLowerCase(java.util.Locale.ROOT));
                    }
                }
            }

            // Tags
            JSONArray tagsArr = root.optJSONArray("tags");
            if (tagsArr != null) {
                for (int i = 0; i < tagsArr.length(); i++) {
                    JSONObject obj = tagsArr.getJSONObject(i);
                    String name = obj.optString("name", obj.optString("tag", ""));
                    boolean isVoid = obj.optBoolean("void", obj.optBoolean("selfClosing", false));
                    String desc = obj.optString("description", obj.optString("detail", ""));
                    String mdnUrl = obj.optString("mdnUrl", "");
                    boolean deprecated = obj.optBoolean("deprecated", false);
                    boolean experimental = obj.optBoolean("experimental", false);
                    String[] attrs = readStringArray(obj, "attributes");
                    String snippet = obj.optString("snippet", isVoid ? "<" + name + ">" : "<" + name + ">$0</" + name + ">");
                    if (snippet == null || snippet.isEmpty()) {
                        snippet = isVoid ? "<" + name + ">" : "<" + name + ">$0</" + name + ">";
                    }
                    tags.add(new StaticCompletionItem(name, snippet, desc, "TAG", attrs, null, false, isVoid));
                    tagMetaMap.put(name.toLowerCase(java.util.Locale.ROOT),
                            new HtmlSpecification.TagMetadata(name, isVoid, desc, mdnUrl, deprecated, experimental, attrs, snippet));

                    if (!desc.isEmpty()) {
                        StreamingCompletionReader.registerDocumentation("html", name, desc);
                    }
                }
            }

            // Global attributes
            JSONArray gAttrsArr = root.optJSONArray("globalAttributes");
            if (gAttrsArr != null) {
                for (int i = 0; i < gAttrsArr.length(); i++) {
                    Object val = gAttrsArr.get(i);
                    String name;
                    String desc = "";
                    String insertText = null;
                    boolean deprecated = false;
                    if (val instanceof JSONObject) {
                        JSONObject o = (JSONObject) val;
                        name = o.optString("name", o.optString("label", ""));
                        desc = o.optString("description", o.optString("detail", ""));
                        insertText = o.optString("insertText", null);
                        deprecated = o.optBoolean("deprecated", false);
                    } else {
                        name = String.valueOf(val);
                    }
                    String lowerName = name.toLowerCase(java.util.Locale.ROOT);
                    globalAttrs.add(name);
                    boolean isBool = booleanAttrs.contains(lowerName);
                    if (insertText == null) {
                        insertText = isBool ? name : name + "=\"\"";
                    }
                    CompletionItem gItem = new CompletionItem(name, insertText, "",
                            CompletionItem.Type.ATTRIBUTE, computeAttrCursorOffset(insertText));
                    CompletionPresentationNormalizer.applyKind(gItem,
                            isBool ? "html.booleanAttribute" : "html.globalAttribute");
                    if (deprecated) {
                        gItem.setProximityBoost(-1000);
                        gItem.setSortScore(-1000);
                    }
                    if (!desc.isEmpty()) {
                        gItem.setDocumentation(desc);
                        StreamingCompletionReader.registerDocumentation("html_attr", name, desc);
                    }
                    globalItems.add(gItem);
                    globalMetaMap.put(lowerName,
                            new HtmlSpecification.AttrMetadata(name, desc, insertText, deprecated, lowerName.startsWith("aria-")));
                }
            }

            // Global attribute prefixes
            JSONArray pArr = root.optJSONArray("globalAttributePrefixes");
            if (pArr != null) {
                for (int i = 0; i < pArr.length(); i++) {
                    prefixes.add(pArr.getString(i));
                }
            } else {
                prefixes.add("data-");
                prefixes.add("aria-");
            }

            // Event attributes
            JSONArray evArr = root.optJSONArray("eventAttributes");
            if (evArr != null) {
                for (int i = 0; i < evArr.length(); i++) {
                    JSONObject o = evArr.getJSONObject(i);
                    String name = o.optString("name", o.optString("label", ""));
                    String desc = o.optString("description", o.optString("detail", ""));
                    String insertText = o.optString("insertText", name + "=\"\"");
                    boolean deprecated = o.optBoolean("deprecated", false);
                    CompletionItem evItem = new CompletionItem(name, insertText, "", CompletionItem.Type.ATTRIBUTE,
                            computeAttrCursorOffset(insertText));
                    CompletionPresentationNormalizer.applyKind(evItem, "html.eventAttribute");
                    if (deprecated) {
                        evItem.setProximityBoost(-1000);
                        evItem.setSortScore(-1000);
                    }
                    if (!desc.isEmpty()) {
                        evItem.setDocumentation(desc);
                        StreamingCompletionReader.registerDocumentation("html_attr", name, desc);
                    }
                    eventItems.add(evItem);
                    eventMetaMap.put(name.toLowerCase(java.util.Locale.ROOT),
                            new HtmlSpecification.AttrMetadata(name, desc, insertText, deprecated, false));
                }
            }

            // Doctypes
            JSONArray dtArr = root.optJSONArray("doctypes");
            if (dtArr != null) {
                for (int i = 0; i < dtArr.length(); i++) {
                    JSONObject o = dtArr.getJSONObject(i);
                    String name = o.optString("name", o.optString("label", ""));
                    String desc = o.optString("description", o.optString("detail", ""));
                    String insertText = o.optString("insertText", name);
                    CompletionItem dtItem = new CompletionItem(name, insertText, "", CompletionItem.Type.SNIPPET, 0);
                    CompletionPresentationNormalizer.applyKind(dtItem, "html.doctype");
                    if (!desc.isEmpty()) {
                        dtItem.setDocumentation(desc);
                    }
                    doctypeItems.add(dtItem);
                }
            }

            // Entities
            JSONArray entArr = root.optJSONArray("entities");
            if (entArr != null) {
                for (int i = 0; i < entArr.length(); i++) {
                    JSONObject o = entArr.getJSONObject(i);
                    String name = o.optString("name", o.optString("label", ""));
                    String desc = o.optString("description", o.optString("detail", ""));
                    CompletionItem entItem = new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0);
                    CompletionPresentationNormalizer.applyKind(entItem, "html.entity");
                    if (!desc.isEmpty()) {
                        entItem.setDocumentation(desc);
                    }
                    entityItems.add(entItem);
                }
            }

            // Attribute values (preserving tag-scoped "tag.attr" and generic "attr" keys in lowercase)
            JSONObject valObj = root.optJSONObject("attributeValues");
            if (valObj != null) {
                Iterator<String> it = valObj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONArray arr = valObj.optJSONArray(k);
                    if (arr != null) {
                        String[] vals = new String[arr.length()];
                        for (int i = 0; i < arr.length(); i++) vals[i] = arr.getString(i);
                        attrValuesMap.put(k.toLowerCase(java.util.Locale.ROOT), vals);
                    }
                }
            }

            // Value documentation
            JSONObject valDocsObj = root.optJSONObject("valueDocs");
            if (valDocsObj != null) {
                Iterator<String> it = valDocsObj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String doc = valDocsObj.optString(k, "");
                    if (!doc.isEmpty()) {
                        valueDocsMap.put(k.toLowerCase(java.util.Locale.ROOT), doc);
                    }
                }
            }

            // Attributes
            JSONArray attrArr = root.optJSONArray("attributes");
            if (attrArr != null) {
                for (int i = 0; i < attrArr.length(); i++) {
                    JSONObject o = attrArr.getJSONObject(i);
                    String attr = o.optString("attribute", o.optString("name", ""));
                    String detail = o.optString("detail", "");
                    String doc = o.optString("documentation", o.optString("doc", ""));
                    String[] elements = readStringArray(o, "elements");
                    String[] values = readStringArray(o, "values");
                    attrEntries.add(new StreamingCompletionReader.HtmlAttributeEntry(attr, detail, doc, elements, values));
                    if (!doc.isEmpty()) {
                        StreamingCompletionReader.registerDocumentation("html_attr", attr, doc);
                    }
                }
            }

        } catch (Exception ignored) {
        }

        return new HtmlSpecification(
                tags.toArray(new StaticCompletionItem[0]),
                globalAttrs.toArray(new String[0]),
                prefixes.toArray(new String[0]),
                globalItems,
                eventItems,
                doctypeItems,
                entityItems,
                attrValuesMap,
                attrEntries,
                booleanAttrs,
                valueDocsMap,
                tagMetaMap,
                globalMetaMap,
                eventMetaMap
        );
    }

    private static int computeAttrCursorOffset(String insertText) {
        if (insertText != null && insertText.endsWith("=\"\"")
                && !insertText.contains("|") && !insertText.contains("$")) {
            return insertText.length() - 1;
        }
        return 0;
    }

    public static CssSpecification parseCssSpecification(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new CssSpecification(new StaticCompletionItem[0], Collections.emptyMap(),
                    new String[0], new String[0], new String[0], Collections.emptyList(),
                    Collections.emptyList(), new String[0], Collections.emptyMap(),
                    new String[0], new String[0], Collections.emptyList(), Collections.emptyList());
        }

        List<StaticCompletionItem> properties = new ArrayList<>();
        Map<String, CssSpecification.PropertyMetadata> propertyMetadataMap = new LinkedHashMap<>();
        List<String> atRules = new ArrayList<>();
        Map<String, CssSpecification.AtRuleMetadata> atRuleMetadataMap = new LinkedHashMap<>();
        List<String> pseudoClasses = new ArrayList<>();
        List<String> pseudoElements = new ArrayList<>();
        Map<String, CssSpecification.PseudoMetadata> pseudoMetadataMap = new LinkedHashMap<>();
        List<CompletionItem> pseudoItems = new ArrayList<>();
        List<CompletionItem> atRuleItems = new ArrayList<>();
        List<String> colors = new ArrayList<>();
        Map<String, String> colorHexMap = new LinkedHashMap<>();
        Map<String, String> systemColors = new LinkedHashMap<>();
        Map<String, String> systemColorLowerMap = new LinkedHashMap<>();
        List<String> colorFunctions = new ArrayList<>();
        List<String> globalFunctions = new ArrayList<>();
        Map<String, CssSpecification.FunctionMetadata> functionMetadataMap = new LinkedHashMap<>();
        Map<String, String> globalValues = new LinkedHashMap<>();
        List<CssSpecification.UnitMetadata> units = new ArrayList<>();
        Map<String, CssSpecification.UnitMetadata> unitMap = new LinkedHashMap<>();
        Map<String, List<CssSpecification.DescriptorMetadata>> descriptorMap = new LinkedHashMap<>();
        Map<String, String> valueDocs = new LinkedHashMap<>();
        List<String> mediaKeywords = new ArrayList<>();
        List<CssDefinitions.MediaFeatureEntry> mediaFeatures = new ArrayList<>();

        try {
            JSONObject root = new JSONObject(json);

            // Properties
            JSONArray propsArr = root.optJSONArray("properties");
            if (propsArr != null) {
                for (int i = 0; i < propsArr.length(); i++) {
                    JSONObject o = propsArr.getJSONObject(i);
                    String name = o.optString("name", o.optString("property", ""));
                    String desc = o.optString("description", o.optString("detail", ""));
                    String syntax = o.optString("syntax", "");
                    String mdnUrl = o.optString("mdnUrl", "");
                    boolean deprecated = o.optBoolean("deprecated", false);
                    String[] vals = readStringArray(o, "values");
                    boolean acceptsColor = o.optBoolean("acceptsColor", false);
                    properties.add(new StaticCompletionItem(name, name, desc, "PROPERTY", null, vals, acceptsColor, false));
                    if (!name.isEmpty()) {
                        propertyMetadataMap.put(name.toLowerCase(java.util.Locale.ROOT),
                                new CssSpecification.PropertyMetadata(name, desc, syntax, mdnUrl, vals, acceptsColor, deprecated));
                    }
                    if (!desc.isEmpty()) {
                        StreamingCompletionReader.registerDocumentation("css_prop", name, desc);
                    }
                }
            }

            // At-rules
            JSONArray arArr = root.optJSONArray("atRules");
            if (arArr != null) {
                for (int i = 0; i < arArr.length(); i++) {
                    atRules.add(arArr.getString(i));
                }
            }

            // At-rule items (with documentation, mdnUrl, deprecated, and ranking boost)
            JSONArray arItemArr = root.optJSONArray("atRuleItems");
            if (arItemArr != null) {
                for (int i = 0; i < arItemArr.length(); i++) {
                    Object elem = arItemArr.get(i);
                    if (elem instanceof JSONObject) {
                        JSONObject o = (JSONObject) elem;
                        String label = o.optString("label", "");
                        String insertText = o.optString("insertText", label + " ");
                        String detail = o.optString("detail", "");
                        String mdnUrl = o.optString("mdnUrl", "");
                        boolean deprecated = o.optBoolean("deprecated", false);
                        CompletionItem arItem = new CompletionItem(label, insertText, "", CompletionItem.Type.CSS_VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(arItem, "css.atRule");
                        CssSpecification.AtRuleMetadata meta = new CssSpecification.AtRuleMetadata(label, detail, mdnUrl, deprecated);
                        if (!label.isEmpty()) {
                            atRuleMetadataMap.put(label.toLowerCase(java.util.Locale.ROOT), meta);
                        }
                        if (deprecated) {
                            arItem.setProximityBoost(-1000);
                        } else if (label.startsWith("@-")) {
                            arItem.setProximityBoost(-500);
                        }
                        String md = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.formatAtRuleMarkdown(meta);
                        if (md != null && !md.isEmpty()) {
                            arItem.setDocumentation(md);
                        } else if (!detail.isEmpty()) {
                            arItem.setDocumentation(detail);
                        }
                        atRuleItems.add(arItem);
                    } else if (elem instanceof String) {
                        String s = (String) elem;
                        CompletionItem arItem = new CompletionItem(s, s + " ", "", CompletionItem.Type.CSS_VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(arItem, "css.atRule");
                        if (s.startsWith("@-")) {
                            arItem.setProximityBoost(-500);
                        }
                        atRuleItems.add(arItem);
                    }
                }
            }

            // Pseudo-classes
            JSONArray pcArr = root.optJSONArray("pseudoClasses");
            if (pcArr != null) {
                for (int i = 0; i < pcArr.length(); i++) {
                    pseudoClasses.add(pcArr.getString(i));
                }
            }

            // Pseudo-elements
            JSONArray peArr = root.optJSONArray("pseudoElements");
            if (peArr != null) {
                for (int i = 0; i < peArr.length(); i++) {
                    pseudoElements.add(peArr.getString(i));
                }
            }

            // Pseudos (with documentation, mdnUrl, deprecated, and ranking boost)
            JSONArray pArr = root.optJSONArray("pseudos");
            if (pArr != null) {
                for (int i = 0; i < pArr.length(); i++) {
                    Object elem = pArr.get(i);
                    if (elem instanceof JSONObject) {
                        JSONObject o = (JSONObject) elem;
                        String pLabel = o.optString("label", "");
                        boolean isElement = pLabel.startsWith("::");
                        String rawDoc = o.optString("detail", "");
                        String mdnUrl = o.optString("mdnUrl", "");
                        boolean deprecated = o.optBoolean("deprecated", false);
                        CompletionItem pItem = new CompletionItem(
                                pLabel,
                                o.optString("insertText", ""),
                                "",
                                CompletionItem.Type.CSS_VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(pItem,
                                isElement ? "css.pseudoElement" : "css.pseudoClass");
                        CssSpecification.PseudoMetadata meta = new CssSpecification.PseudoMetadata(
                                pLabel, rawDoc, mdnUrl, isElement, deprecated);
                        if (!pLabel.isEmpty()) {
                            pseudoMetadataMap.put(pLabel.toLowerCase(java.util.Locale.ROOT), meta);
                        }
                        if (deprecated) {
                            pItem.setProximityBoost(-1000);
                        } else if (pLabel.startsWith(":-") || pLabel.startsWith("::-")) {
                            pItem.setProximityBoost(-500);
                        }
                        String md = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.formatPseudoMarkdown(meta);
                        if (md != null && !md.isEmpty()) {
                            pItem.setDocumentation(md);
                        } else if (!rawDoc.isEmpty()) {
                            pItem.setDocumentation(rawDoc);
                        }
                        pseudoItems.add(pItem);
                    } else if (elem instanceof String) {
                        String s = (String) elem;
                        boolean isElement = s.startsWith("::");
                        CompletionItem pItem = new CompletionItem(s, s.startsWith(":") ? s.substring(1) : s, "", CompletionItem.Type.CSS_VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(pItem,
                                isElement ? "css.pseudoElement" : "css.pseudoClass");
                        if (s.startsWith(":-") || s.startsWith("::-")) {
                            pItem.setProximityBoost(-500);
                        }
                        pseudoItems.add(pItem);
                    }
                }
            }

            // Colors
            JSONObject colorsObj = root.optJSONObject("colors");
            if (colorsObj != null) {
                Iterator<String> it = colorsObj.keys();
                while (it.hasNext()) {
                    String name = it.next();
                    String hex = colorsObj.getString(name);
                    colors.add(name);
                    colorHexMap.put(name.toLowerCase(java.util.Locale.ROOT), hex);
                }
            }

            // System colors (CSS Color 4)
            JSONObject sysObj = root.optJSONObject("systemColors");
            if (sysObj != null) {
                Iterator<String> it = sysObj.keys();
                while (it.hasNext()) {
                    String name = it.next();
                    String desc = sysObj.optString(name, "");
                    systemColors.put(name, desc);
                    systemColorLowerMap.put(name.toLowerCase(java.util.Locale.ROOT), desc);
                }
            }

            // Color functions
            JSONArray cfArr = root.optJSONArray("colorFunctions");
            if (cfArr != null) {
                for (int i = 0; i < cfArr.length(); i++) colorFunctions.add(cfArr.getString(i));
            }

            // Global functions
            JSONArray gfArr = root.optJSONArray("globalFunctions");
            if (gfArr != null) {
                for (int i = 0; i < gfArr.length(); i++) globalFunctions.add(gfArr.getString(i));
            }

            // Function docs
            JSONObject fnDocsObj = root.optJSONObject("functionDocs");
            if (fnDocsObj != null) {
                Iterator<String> it = fnDocsObj.keys();
                while (it.hasNext()) {
                    String name = it.next();
                    JSONObject entry = fnDocsObj.optJSONObject(name);
                    if (entry != null) {
                        functionMetadataMap.put(name.toLowerCase(java.util.Locale.ROOT),
                                new CssSpecification.FunctionMetadata(
                                        name,
                                        entry.optString("signature", ""),
                                        entry.optString("description", ""),
                                        entry.optString("mdnUrl", "")));
                    }
                }
            }

            // Global CSS-wide values
            JSONObject gvObj = root.optJSONObject("globalValues");
            if (gvObj != null) {
                Iterator<String> it = gvObj.keys();
                while (it.hasNext()) {
                    String kw = it.next();
                    globalValues.put(kw.toLowerCase(java.util.Locale.ROOT), gvObj.optString(kw, ""));
                }
            }

            // Units
            JSONArray unitsArr = root.optJSONArray("units");
            if (unitsArr != null) {
                for (int i = 0; i < unitsArr.length(); i++) {
                    JSONObject u = unitsArr.optJSONObject(i);
                    if (u != null) {
                        String name = u.optString("name", "");
                        if (!name.isEmpty()) {
                            CssSpecification.UnitMetadata um = new CssSpecification.UnitMetadata(
                                    name, u.optString("category", ""), u.optString("description", ""));
                            units.add(um);
                            unitMap.put(name.toLowerCase(java.util.Locale.ROOT), um);
                        }
                    }
                }
            }

            // At-rule descriptors
            JSONObject descObj = root.optJSONObject("descriptors");
            if (descObj != null) {
                Iterator<String> it = descObj.keys();
                while (it.hasNext()) {
                    String atRule = it.next();
                    JSONArray arr = descObj.optJSONArray(atRule);
                    if (arr == null) continue;
                    List<CssSpecification.DescriptorMetadata> list = new ArrayList<>(arr.length());
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject d = arr.optJSONObject(i);
                        if (d != null) {
                            list.add(new CssSpecification.DescriptorMetadata(
                                    d.optString("name", ""),
                                    d.optString("description", ""),
                                    readStringArray(d, "values")));
                        }
                    }
                    descriptorMap.put(atRule.toLowerCase(java.util.Locale.ROOT), Collections.unmodifiableList(list));
                }
            }

            // Value docs
            JSONObject vdObj = root.optJSONObject("valueDocs");
            if (vdObj != null) {
                Iterator<String> it = vdObj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    valueDocs.put(k.toLowerCase(java.util.Locale.ROOT), vdObj.optString(k, ""));
                }
            }

            // Media keywords
            JSONArray mkArr = root.optJSONArray("mediaKeywords");
            if (mkArr != null) {
                for (int i = 0; i < mkArr.length(); i++) mediaKeywords.add(mkArr.getString(i));
            }

            // Media features
            JSONArray mfArr = root.optJSONArray("mediaFeatures");
            if (mfArr != null) {
                for (int i = 0; i < mfArr.length(); i++) {
                    JSONObject o = mfArr.getJSONObject(i);
                    mediaFeatures.add(new CssDefinitions.MediaFeatureEntry(
                            o.optString("label", ""),
                            o.optString("insertText", "")));
                }
            }

        } catch (Exception ignored) {
        }

        StaticCompletionItem[] propArray = properties.toArray(new StaticCompletionItem[0]);
        return new CssSpecification(
                propArray,
                indexCssProperties(propArray),
                propertyMetadataMap,
                atRules.toArray(new String[0]),
                atRuleMetadataMap,
                pseudoClasses.toArray(new String[0]),
                pseudoElements.toArray(new String[0]),
                pseudoMetadataMap,
                pseudoItems,
                atRuleItems,
                colors.toArray(new String[0]),
                colorHexMap,
                systemColors,
                systemColorLowerMap,
                colorFunctions.toArray(new String[0]),
                globalFunctions.toArray(new String[0]),
                functionMetadataMap,
                globalValues,
                units,
                unitMap,
                descriptorMap,
                valueDocs,
                mediaKeywords,
                mediaFeatures
        );
    }

    public static JsSpecification parseJsSpecification(String json) {
        if (json == null || json.trim().isEmpty()) {
            return new JsSpecification(new StaticCompletionItem[0], Collections.emptySet(),
                    Collections.emptySet(), Collections.emptySet(), Collections.emptySet(),
                    new String[0][0], new String[0], Collections.emptyMap(), Collections.emptyMap(),
                    Collections.emptySet(), Collections.emptyMap(), Collections.emptyMap(),
                    Collections.emptyMap(), Collections.emptyMap(), Collections.emptyList());
        }

        List<StaticCompletionItem> keywords = new ArrayList<>();
        Set<String> keywordSet = new HashSet<>();
        Set<String> globals = new HashSet<>();
        Set<String> nodeGlobals = new HashSet<>();
        Set<String> asyncApis = new HashSet<>();
        List<String[]> dotMethodsList = new ArrayList<>();
        List<String> eventNames = new ArrayList<>();
        Map<String, String[]> prototypeMethods = new LinkedHashMap<>();
        Map<String, String> chainReturnTypes = new LinkedHashMap<>();
        Set<String> promiseFunctions = new HashSet<>();
        Map<String, Map<String, JsStandardLibrary.SignatureInfo>> signaturesByContainer = new LinkedHashMap<>();
        Map<String, Map<String, JsSpecification.PropertyMemberInfo>> lspPropertiesByContainer = new LinkedHashMap<>();
        Map<String, JsStandardLibrary.SignatureInfo> globalSignatures = new LinkedHashMap<>();
        Map<String, JsStandardLibrary.SignatureInfo> prototypeSignaturesByName = new LinkedHashMap<>();
        Map<String, String> builtinTypes = new LinkedHashMap<>();
        List<StreamingCompletionReader.JsBuiltinEntry> builtins = new ArrayList<>();
        Map<String, JsDocumentationProvider.JsDocItem> keywordDocs = new LinkedHashMap<>();
        Map<String, JsDocumentationProvider.JsDocItem> globalDocs = new LinkedHashMap<>();
        Map<String, JsDocumentationProvider.JsDocItem> memberDocs = new LinkedHashMap<>();
        Set<String> deprecatedGlobals = new HashSet<>();
        Set<String> deprecatedMembers = new HashSet<>();
        Set<String> propertyMemberNames = new HashSet<>();

        try {
            JSONObject root = new JSONObject(json);

            // Keywords
            JSONArray kwArr = root.optJSONArray("keywords");
            if (kwArr != null) {
                for (int i = 0; i < kwArr.length(); i++) {
                    JSONObject o = kwArr.getJSONObject(i);
                    String label = o.optString("label", o.optString("name", ""));
                    String insertText = o.optString("insertText", o.optString("snippet", label));
                    String detail = o.optString("detail", "Keyword");
                    String type = o.optString("type", "KEYWORD");
                    keywords.add(new StaticCompletionItem(label, insertText, detail, type, null, null, false, false));
                    if (!label.contains(" ") && !label.contains(".")) {
                        keywordSet.add(label);
                    }
                }
            }

            // Globals
            JSONArray gArr = root.optJSONArray("globals");
            if (gArr != null) {
                for (int i = 0; i < gArr.length(); i++) globals.add(gArr.getString(i));
            }

            // Node globals
            JSONArray ngArr = root.optJSONArray("nodeGlobals");
            if (ngArr != null) {
                for (int i = 0; i < ngArr.length(); i++) nodeGlobals.add(ngArr.getString(i));
            }

            // Async APIs
            JSONArray aaArr = root.optJSONArray("asyncApis");
            if (aaArr != null) {
                for (int i = 0; i < aaArr.length(); i++) asyncApis.add(aaArr.getString(i));
            }

            // Dot methods
            JSONObject dmObj = root.optJSONObject("dotMethods");
            if (dmObj != null) {
                Iterator<String> it = dmObj.keys();
                while (it.hasNext()) {
                    String container = it.next();
                    JSONArray arr = dmObj.getJSONArray(container);
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < arr.length(); i++) {
                        if (i > 0) sb.append(',');
                        sb.append(arr.getString(i));
                    }
                    dotMethodsList.add(new String[]{container, sb.toString()});
                }
            }

            // Event names
            JSONArray evArr = root.optJSONArray("eventNames");
            if (evArr != null) {
                for (int i = 0; i < evArr.length(); i++) eventNames.add(evArr.getString(i));
            }

            // Prototypes
            JSONObject protoObj = root.optJSONObject("prototypes");
            if (protoObj != null) {
                Iterator<String> it = protoObj.keys();
                while (it.hasNext()) {
                    String receiver = it.next();
                    JSONArray arr = protoObj.getJSONArray(receiver);
                    String[] methods = new String[arr.length()];
                    for (int i = 0; i < arr.length(); i++) {
                        Object entry = arr.get(i);
                        if (entry instanceof JSONObject) {
                            JSONObject obj = (JSONObject) entry;
                            String name = obj.optString("name", "");
                            methods[i] = name;
                            String snippetTemplate = obj.optString("snippetTemplate", obj.optString("snippet", null));
                            String signature = obj.optString("signature", name);
                            String doc = obj.optString("doc", "");
                            boolean deprecated = obj.optBoolean("deprecated", false);
                            if (snippetTemplate != null && !snippetTemplate.isEmpty() && snippetTemplate.indexOf('(') < 0) {
                                propertyMemberNames.add(name);
                            }
                            if (deprecated) {
                                deprecatedMembers.add(receiver + "." + name);
                            }
                            String protoContainer = "__" + receiver.toLowerCase(java.util.Locale.US) + "__";
                            if (snippetTemplate != null && !snippetTemplate.isEmpty() && snippetTemplate.indexOf('(') < 0) {
                                Map<String, JsSpecification.PropertyMemberInfo> pMap =
                                        lspPropertiesByContainer.computeIfAbsent(protoContainer, k -> new LinkedHashMap<>());
                                pMap.putIfAbsent(name, new JsSpecification.PropertyMemberInfo(name, signature, doc, snippetTemplate, deprecated));
                                continue;
                            }
                            Map<String, JsStandardLibrary.SignatureInfo> cMap =
                                    signaturesByContainer.computeIfAbsent(protoContainer, k -> new HashMap<>());
                            if (!cMap.containsKey(name) || (snippetTemplate != null && !snippetTemplate.isEmpty())) {
                                List<String> params = new ArrayList<>();
                                int open = signature.indexOf('(');
                                int close = signature.lastIndexOf(')');
                                if (open >= 0 && close > open) {
                                    String paramStr = signature.substring(open + 1, close).trim();
                                    if (!paramStr.isEmpty()) {
                                        for (String p : paramStr.split(",")) params.add(p.trim());
                                    }
                                }
                                JsStandardLibrary.SignatureInfo sig = new JsStandardLibrary.SignatureInfo(name, signature, doc, params, snippetTemplate);
                                cMap.put(name, sig);
                                prototypeSignaturesByName.putIfAbsent(name, sig);
                            }
                        } else {
                            methods[i] = String.valueOf(entry);
                        }
                    }
                    prototypeMethods.put(receiver, methods);
                }
            }

            // Chain return types
            JSONObject chainObj = root.optJSONObject("chainReturnTypes");
            if (chainObj != null) {
                Iterator<String> it = chainObj.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    chainReturnTypes.put(k, chainObj.getString(k));
                }
            }

            // Promise functions
            JSONArray pfArr = root.optJSONArray("promiseFunctions");
            if (pfArr != null) {
                for (int i = 0; i < pfArr.length(); i++) promiseFunctions.add(pfArr.getString(i));
            }

            // LSP members
            JSONObject lspObj = root.optJSONObject("lspMembers");
            if (lspObj != null) {
                Iterator<String> cKeys = lspObj.keys();
                while (cKeys.hasNext()) {
                    String container = cKeys.next();
                    JSONArray members = lspObj.getJSONArray(container);
                    Map<String, JsStandardLibrary.SignatureInfo> cMap =
                            signaturesByContainer.computeIfAbsent(container, k -> new HashMap<>());

                    for (int i = 0; i < members.length(); i++) {
                        JSONObject m = members.getJSONObject(i);
                        String name = m.optString("name", "");
                        if (name.isEmpty()) continue;
                        String kind = m.optString("kind", "fn");
                        String detail = m.optString("detail", name);
                        String doc = m.optString("doc", "");
                        String snippetTemplate = m.optString("snippetTemplate", m.optString("snippet", null));
                        boolean deprecated = m.optBoolean("deprecated", false);
                        if (deprecated) {
                            deprecatedMembers.add(container + "." + name);
                        }
                        if (!"fn".equals(kind)) {
                            Map<String, JsSpecification.PropertyMemberInfo> pMap =
                                    lspPropertiesByContainer.computeIfAbsent(container, k -> new LinkedHashMap<>());
                            pMap.put(name, new JsSpecification.PropertyMemberInfo(name, detail, doc, snippetTemplate, deprecated));
                            propertyMemberNames.add(name);
                            continue;
                        }
                        List<String> params = new ArrayList<>();

                        if (m.has("params")) {
                            JSONArray pArr = m.getJSONArray("params");
                            for (int p = 0; p < pArr.length(); p++) params.add(pArr.getString(p));
                        } else {
                            int open = detail.indexOf('(');
                            int close = detail.lastIndexOf(')');
                            if (open >= 0 && close > open) {
                                String paramStr = detail.substring(open + 1, close).trim();
                                if (!paramStr.isEmpty()) {
                                    String[] parts = paramStr.split(",");
                                    for (String part : parts) params.add(part.trim());
                                }
                            }
                        }

                        JsStandardLibrary.SignatureInfo sig = new JsStandardLibrary.SignatureInfo(name, detail, doc, params, snippetTemplate);
                        cMap.put(name, sig);

                        if ("__global__".equals(container) || "window".equals(container)) {
                            globalSignatures.putIfAbsent(name, sig);
                        }
                        if (container.startsWith("__") && !"__global__".equals(container)) {
                            prototypeSignaturesByName.putIfAbsent(name, sig);
                        }
                    }
                }
            }

            // Builtin types (hierarchical or flat)
            JSONObject btObj = root.optJSONObject("builtinTypes");
            if (btObj != null) {
                Iterator<String> keys = btObj.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    Object val = btObj.get(key);
                    if (val instanceof JSONObject) {
                        JSONObject methods = (JSONObject) val;
                        Iterator<String> mKeys = methods.keys();
                        while (mKeys.hasNext()) {
                            String m = mKeys.next();
                            builtinTypes.put(key + "." + m, methods.getString(m));
                        }
                    } else if (val instanceof String) {
                        builtinTypes.put(key, (String) val);
                    }
                }
            }

            // Builtins classes & documentation
            JSONArray bArr = root.optJSONArray("builtins");
            if (bArr != null) {
                for (int i = 0; i < bArr.length(); i++) {
                    JSONObject o = bArr.getJSONObject(i);
                    String name = o.optString("name", "");
                    String kind = o.optString("kind", "CLASS");
                    String detail = o.optString("detail", "");
                    String doc = o.optString("documentation", "");
                    String[] staticMethods = readStringArray(o, "staticMethods");
                    String[] instanceMethods = readStringArray(o, "instanceMethods");
                    String[] constants = readStringArray(o, "constants");
                    builtins.add(new StreamingCompletionReader.JsBuiltinEntry(name, kind, detail, doc,
                            staticMethods, instanceMethods, constants));
                    if (!doc.isEmpty()) {
                        StreamingCompletionReader.registerDocumentation("js_builtin", name, doc);
                    }
                }
            }

            // Deprecated globals
            JSONArray depArr = root.optJSONArray("deprecatedGlobals");
            if (depArr != null) {
                for (int i = 0; i < depArr.length(); i++) {
                    String g = depArr.optString(i, "");
                    if (!g.isEmpty()) deprecatedGlobals.add(g);
                }
            }

            // Documentation (keywords, globals, members)
            JSONObject docRoot = root.optJSONObject("documentation");
            if (docRoot != null) {
                readDocMap(docRoot.optJSONObject("keywords"), keywordDocs);
                readDocMap(docRoot.optJSONObject("globals"), globalDocs);
                readDocMap(docRoot.optJSONObject("members"), memberDocs);
                for (Map.Entry<String, JsDocumentationProvider.JsDocItem> e : globalDocs.entrySet()) {
                    if (e.getValue().deprecated) deprecatedGlobals.add(e.getKey());
                }
                for (Map.Entry<String, JsDocumentationProvider.JsDocItem> e : memberDocs.entrySet()) {
                    if (e.getValue().deprecated) deprecatedMembers.add(e.getKey());
                }
            }

        } catch (Exception e) {
            IdeLogger.Global.get().w("StaticCompletionLoader", "Failed to parse data/javascript.json", e);
        }

        String[][] dotMethodsArray = dotMethodsList.toArray(new String[0][0]);
        return new JsSpecification(
                keywords.toArray(new StaticCompletionItem[0]),
                keywordSet,
                globals,
                nodeGlobals,
                asyncApis,
                dotMethodsArray,
                eventNames.toArray(new String[0]),
                prototypeMethods,
                chainReturnTypes,
                promiseFunctions,
                signaturesByContainer,
                globalSignatures,
                prototypeSignaturesByName,
                builtinTypes,
                builtins,
                keywordDocs,
                globalDocs,
                memberDocs,
                lspPropertiesByContainer,
                deprecatedGlobals,
                deprecatedMembers,
                propertyMemberNames
        );
    }

    // --- Direct-from-JSON loaders (test injection entry points) --------

    public static StaticCompletionItem[] parseJsKeywords(String json) {
        return parseFlatItemArray(json, false);
    }

    public static StaticCompletionItem[] parseHtmlTags(String json) {
        return parseHtmlTags(json, new ArrayList<>(), new ArrayList<>());
    }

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
                if (tag == null) tag = o.optString("name", o.optString("element", ""));
                String snippet = o.optString("snippet", "<" + tag + ">|</" + tag + ">");
                String detail = o.optString("detail", "");
                boolean selfClosing = o.optBoolean("selfClosing", o.optBoolean("void", false));
                String[] attrs = readStringArray(o, "attributes");
                out.add(new StaticCompletionItem(
                        tag, snippet, detail, "TAG",
                        attrs, null, false, selfClosing));
            }
        } catch (JSONException e) {
        }
        return out.toArray(new StaticCompletionItem[0]);
    }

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
                if (property == null) property = o.optString("name", o.optString("label", ""));
                String detail = o.optString("detail", "");
                String[] values = readStringArray(o, "values");
                boolean acceptsColor = o.optBoolean("acceptsColor", false);
                out.add(new StaticCompletionItem(
                        property, property, detail, "PROPERTY",
                        null, values, acceptsColor, false));
            }
        } catch (JSONException e) {
        }
        return out.toArray(new StaticCompletionItem[0]);
    }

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
                if (arr == null) arr = root.optJSONArray("keywords");
                if (arr == null) arr = new JSONArray();
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String label = o.optString("label", o.optString("name", ""));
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
        }
        return out.toArray(new StaticCompletionItem[0]);
    }

    // --- Binary Cache Serialization & Deserialization ------------------

    public static void setCustomCacheDirForTest(File dir) {
        customCacheDirForTest = dir;
    }

    public static File getCacheDirectory() {
        if (customCacheDirForTest != null) {
            if (!customCacheDirForTest.exists()) customCacheDirForTest.mkdirs();
            return customCacheDirForTest;
        }
        File filesRoot = com.cocode.vcode.ide.core.platform.StoragePaths.Global.get().filesDir();
        File baseDir = filesRoot != null
                ? filesRoot
                : new File(System.getProperty("java.io.tmpdir", "."));
        File cacheDir = new File(baseDir, ".vcode/cache/completions");
        if (!cacheDir.exists()) {
            cacheDir.mkdirs();
        }
        return cacheDir;
    }

    public static void setBeforeBinaryCacheAccessHook(Runnable hook) {
        beforeBinaryCacheAccessHook = hook;
    }

    private static File getBinaryCacheFile(String fileName) {
        Runnable hook = beforeBinaryCacheAccessHook;
        if (hook != null) {
            hook.run();
        }
        return new File(getCacheDirectory(), fileName);
    }

    private static void scheduleBinaryCacheSave(String name, Runnable task) {
        try {
            com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler.getInstance().runOnIo(task);
        } catch (Throwable t) {
            com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler.newDaemonThread("vcode-cache-" + name, task).start();
        }
    }

    private static void writeSafeUtf(DataOutputStream dos, String s) throws IOException {
        if (s == null) {
            dos.writeUTF("");
        } else if (s.length() > 32000) {
            dos.writeUTF(s.substring(0, 32000));
        } else {
            dos.writeUTF(s);
        }
    }

    // --- HTML Binary Cache ---

    public static HtmlSpecification loadHtmlSpecificationFromBinaryCache(File file) {
        if (!file.exists() || file.length() < 8) return null;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_CACHE_MAGIC || version != BINARY_CACHE_VERSION) {
                return null;
            }

            int boolCount = dis.readShort();
            Set<String> booleanAttrs = new java.util.LinkedHashSet<>(boolCount);
            for (int i = 0; i < boolCount; i++) booleanAttrs.add(dis.readUTF());

            int tagCount = dis.readInt();
            StaticCompletionItem[] tags = new StaticCompletionItem[tagCount];
            Map<String, HtmlSpecification.TagMetadata> tagMetaMap = new LinkedHashMap<>(tagCount);
            for (int i = 0; i < tagCount; i++) {
                String label = dis.readUTF();
                String insertText = dis.readUTF();
                String detail = dis.readUTF();
                String type = dis.readUTF();
                boolean selfClosing = dis.readBoolean();
                String mdnUrl = dis.readUTF();
                boolean deprecated = dis.readBoolean();
                boolean experimental = dis.readBoolean();
                int attrCount = dis.readShort();
                String[] attrs = new String[attrCount];
                for (int j = 0; j < attrCount; j++) {
                    attrs[j] = dis.readUTF();
                }
                tags[i] = new StaticCompletionItem(label, insertText, detail, type, attrs, null, false, selfClosing);
                tagMetaMap.put(label.toLowerCase(java.util.Locale.ROOT),
                        new HtmlSpecification.TagMetadata(label, selfClosing, detail, mdnUrl, deprecated, experimental, attrs, insertText));
            }

            int gAttrCount = dis.readShort();
            String[] globalAttrs = new String[gAttrCount];
            for (int i = 0; i < gAttrCount; i++) globalAttrs[i] = dis.readUTF();

            int prefixCount = dis.readShort();
            String[] prefixes = new String[prefixCount];
            for (int i = 0; i < prefixCount; i++) prefixes[i] = dis.readUTF();

            int gItemCount = dis.readShort();
            List<CompletionItem> globalItems = new ArrayList<>(gItemCount);
            Map<String, HtmlSpecification.AttrMetadata> globalMetaMap = new LinkedHashMap<>(gItemCount);
            for (int i = 0; i < gItemCount; i++) {
                String gLabel = dis.readUTF();
                String gInsert = dis.readUTF();
                String gDetail = dis.readUTF();
                String gDoc = dis.readUTF();
                boolean gDeprecated = dis.readBoolean();
                String lower = gLabel.toLowerCase(java.util.Locale.ROOT);
                CompletionItem gItem = new CompletionItem(gLabel, gInsert, gDetail, CompletionItem.Type.ATTRIBUTE,
                        computeAttrCursorOffset(gInsert));
                CompletionPresentationNormalizer.applyKind(gItem,
                        booleanAttrs.contains(lower) ? "html.booleanAttribute" : "html.globalAttribute");
                if (gDeprecated) {
                    gItem.setProximityBoost(-1000);
                    gItem.setSortScore(-1000);
                }
                if (!gDoc.isEmpty()) {
                    gItem.setDocumentation(gDoc);
                }
                globalItems.add(gItem);
                globalMetaMap.put(lower, new HtmlSpecification.AttrMetadata(gLabel, gDoc, gInsert, gDeprecated, lower.startsWith("aria-")));
            }

            int evCount = dis.readShort();
            List<CompletionItem> eventItems = new ArrayList<>(evCount);
            Map<String, HtmlSpecification.AttrMetadata> eventMetaMap = new LinkedHashMap<>(evCount);
            for (int i = 0; i < evCount; i++) {
                String evLabel = dis.readUTF();
                String evInsert = dis.readUTF();
                String evDetail = dis.readUTF();
                String evDoc = dis.readUTF();
                boolean evDeprecated = dis.readBoolean();
                CompletionItem evItem = new CompletionItem(evLabel, evInsert, evDetail, CompletionItem.Type.ATTRIBUTE,
                        computeAttrCursorOffset(evInsert));
                CompletionPresentationNormalizer.applyKind(evItem, "html.eventAttribute");
                if (evDeprecated) {
                    evItem.setProximityBoost(-1000);
                    evItem.setSortScore(-1000);
                }
                if (!evDoc.isEmpty()) {
                    evItem.setDocumentation(evDoc);
                }
                eventItems.add(evItem);
                eventMetaMap.put(evLabel.toLowerCase(java.util.Locale.ROOT),
                        new HtmlSpecification.AttrMetadata(evLabel, evDoc, evInsert, evDeprecated, false));
            }

            int dtCount = dis.readShort();
            List<CompletionItem> dtItems = new ArrayList<>(dtCount);
            for (int i = 0; i < dtCount; i++) {
                CompletionItem dtItem = new CompletionItem(dis.readUTF(), dis.readUTF(), dis.readUTF(), CompletionItem.Type.SNIPPET, 0);
                String dtDoc = dis.readUTF();
                CompletionPresentationNormalizer.applyKind(dtItem, "html.doctype");
                if (!dtDoc.isEmpty()) {
                    dtItem.setDocumentation(dtDoc);
                }
                dtItems.add(dtItem);
            }

            int entCount = dis.readShort();
            List<CompletionItem> entItems = new ArrayList<>(entCount);
            for (int i = 0; i < entCount; i++) {
                CompletionItem entItem = new CompletionItem(dis.readUTF(), dis.readUTF(), dis.readUTF(), CompletionItem.Type.VALUE, 0);
                String entDoc = dis.readUTF();
                CompletionPresentationNormalizer.applyKind(entItem, "html.entity");
                if (!entDoc.isEmpty()) {
                    entItem.setDocumentation(entDoc);
                }
                entItems.add(entItem);
            }

            int valMapCount = dis.readShort();
            Map<String, String[]> attrValues = new LinkedHashMap<>(valMapCount);
            for (int i = 0; i < valMapCount; i++) {
                String k = dis.readUTF();
                int count = dis.readShort();
                String[] vals = new String[count];
                for (int j = 0; j < count; j++) vals[j] = dis.readUTF();
                attrValues.put(k, vals);
            }

            int valDocsCount = dis.readShort();
            Map<String, String> valueDocs = new LinkedHashMap<>(valDocsCount);
            for (int i = 0; i < valDocsCount; i++) {
                valueDocs.put(dis.readUTF(), dis.readUTF());
            }

            int attrEntryCount = dis.readShort();
            List<StreamingCompletionReader.HtmlAttributeEntry> attrEntries = new ArrayList<>(attrEntryCount);
            for (int i = 0; i < attrEntryCount; i++) {
                String attr = dis.readUTF();
                String detail = dis.readUTF();
                String doc = dis.readUTF();
                int elemCount = dis.readShort();
                String[] elems = new String[elemCount];
                for (int j = 0; j < elemCount; j++) elems[j] = dis.readUTF();
                int vCount = dis.readShort();
                String[] vals = new String[vCount];
                for (int j = 0; j < vCount; j++) vals[j] = dis.readUTF();
                attrEntries.add(new StreamingCompletionReader.HtmlAttributeEntry(attr, detail, doc, elems, vals));
            }

            return new HtmlSpecification(tags, globalAttrs, prefixes, globalItems, eventItems,
                    dtItems, entItems, attrValues, attrEntries,
                    booleanAttrs, valueDocs, tagMetaMap, globalMetaMap, eventMetaMap);
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveHtmlSpecificationToBinaryCache(File file, HtmlSpecification spec) {
        synchronized (BINARY_CACHE_IO_LOCK) {
            saveHtmlSpecificationToBinaryCacheLocked(file, spec);
        }
    }

    private static void saveHtmlSpecificationToBinaryCacheLocked(File file, HtmlSpecification spec) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
            dos.writeInt(BINARY_CACHE_MAGIC);
            dos.writeInt(BINARY_CACHE_VERSION);

            dos.writeShort(spec.booleanAttributes.size());
            for (String b : spec.booleanAttributes) writeSafeUtf(dos, b);

            dos.writeInt(spec.tags.length);
            for (StaticCompletionItem item : spec.tags) {
                HtmlSpecification.TagMetadata meta = spec.tagMetadataMap.get(item.label.toLowerCase(java.util.Locale.ROOT));
                writeSafeUtf(dos, item.label);
                writeSafeUtf(dos, item.insertText);
                writeSafeUtf(dos, item.detail);
                writeSafeUtf(dos, item.type);
                dos.writeBoolean(item.selfClosing);
                writeSafeUtf(dos, meta != null ? meta.mdnUrl : "");
                dos.writeBoolean(meta != null && meta.deprecated);
                dos.writeBoolean(meta != null && meta.experimental);
                if (item.attributes != null) {
                    dos.writeShort(item.attributes.length);
                    for (String a : item.attributes) writeSafeUtf(dos, a);
                } else {
                    dos.writeShort(0);
                }
            }

            dos.writeShort(spec.globalAttributes.length);
            for (String ga : spec.globalAttributes) writeSafeUtf(dos, ga);

            dos.writeShort(spec.globalAttributePrefixes.length);
            for (String p : spec.globalAttributePrefixes) writeSafeUtf(dos, p);

            dos.writeShort(spec.globalAttributeItems.size());
            for (CompletionItem ci : spec.globalAttributeItems) {
                HtmlSpecification.AttrMetadata gm = spec.globalAttrMetaMap.get(ci.getLabel().toLowerCase(java.util.Locale.ROOT));
                writeSafeUtf(dos, ci.getLabel());
                writeSafeUtf(dos, ci.getInsertText());
                writeSafeUtf(dos, ci.getDetail());
                writeSafeUtf(dos, ci.getDocumentation());
                dos.writeBoolean(gm != null && gm.deprecated);
            }

            dos.writeShort(spec.eventAttributeItems.size());
            for (CompletionItem ci : spec.eventAttributeItems) {
                HtmlSpecification.AttrMetadata em = spec.eventAttrMetaMap.get(ci.getLabel().toLowerCase(java.util.Locale.ROOT));
                writeSafeUtf(dos, ci.getLabel());
                writeSafeUtf(dos, ci.getInsertText());
                writeSafeUtf(dos, ci.getDetail());
                writeSafeUtf(dos, ci.getDocumentation());
                dos.writeBoolean(em != null && em.deprecated);
            }

            dos.writeShort(spec.doctypeItems.size());
            for (CompletionItem ci : spec.doctypeItems) {
                writeSafeUtf(dos, ci.getLabel());
                writeSafeUtf(dos, ci.getInsertText());
                writeSafeUtf(dos, ci.getDetail());
                writeSafeUtf(dos, ci.getDocumentation());
            }

            dos.writeShort(spec.entityItems.size());
            for (CompletionItem ci : spec.entityItems) {
                writeSafeUtf(dos, ci.getLabel());
                writeSafeUtf(dos, ci.getInsertText());
                writeSafeUtf(dos, ci.getDetail());
                writeSafeUtf(dos, ci.getDocumentation());
            }

            dos.writeShort(spec.attributeValues.size());
            for (Map.Entry<String, String[]> e : spec.attributeValues.entrySet()) {
                writeSafeUtf(dos, e.getKey());
                dos.writeShort(e.getValue().length);
                for (String v : e.getValue()) writeSafeUtf(dos, v);
            }

            dos.writeShort(spec.valueDocs.size());
            for (Map.Entry<String, String> e : spec.valueDocs.entrySet()) {
                writeSafeUtf(dos, e.getKey());
                writeSafeUtf(dos, e.getValue());
            }

            dos.writeShort(spec.attributes.size());
            for (StreamingCompletionReader.HtmlAttributeEntry ae : spec.attributes) {
                writeSafeUtf(dos, ae.attribute);
                writeSafeUtf(dos, ae.detail);
                writeSafeUtf(dos, ae.documentation);
                dos.writeShort(ae.elements.length);
                for (String el : ae.elements) writeSafeUtf(dos, el);
                dos.writeShort(ae.values.length);
                for (String val : ae.values) writeSafeUtf(dos, val);
            }

            dos.flush();
            }
            if (file.exists()) file.delete();
            tmp.renameTo(file);
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    // --- CSS Binary Cache ---

    public static CssSpecification loadCssSpecificationFromBinaryCache(File file) {
        if (!file.exists() || file.length() < 8) return null;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_CACHE_MAGIC || version != BINARY_CACHE_VERSION) {
                return null;
            }

            int count = dis.readInt();
            StaticCompletionItem[] props = new StaticCompletionItem[count];
            Map<String, CssSpecification.PropertyMetadata> propertyMetadataMap = new LinkedHashMap<>(count * 2);
            for (int i = 0; i < count; i++) {
                String label = dis.readUTF();
                String detail = dis.readUTF();
                String syntax = dis.readUTF();
                String mdnUrl = dis.readUTF();
                boolean acceptsColor = dis.readBoolean();
                boolean deprecated = dis.readBoolean();
                int valCount = dis.readShort();
                String[] vals = new String[valCount];
                for (int j = 0; j < valCount; j++) vals[j] = dis.readUTF();
                props[i] = new StaticCompletionItem(label, label, detail, "PROPERTY", null, vals, acceptsColor, false);
                propertyMetadataMap.put(label.toLowerCase(java.util.Locale.ROOT),
                        new CssSpecification.PropertyMetadata(label, detail, syntax, mdnUrl, vals, acceptsColor, deprecated));
            }

            int atCount = dis.readShort();
            String[] atRules = new String[atCount];
            for (int i = 0; i < atCount; i++) atRules[i] = dis.readUTF();

            int pcCount = dis.readShort();
            String[] pseudoClasses = new String[pcCount];
            for (int i = 0; i < pcCount; i++) pseudoClasses[i] = dis.readUTF();

            int peCount = dis.readShort();
            String[] pseudoElements = new String[peCount];
            for (int i = 0; i < peCount; i++) pseudoElements[i] = dis.readUTF();

            int pItemCount = dis.readShort();
            List<CompletionItem> pseudoItems = new ArrayList<>(pItemCount);
            Map<String, CssSpecification.PseudoMetadata> pseudoMetadataMap = new LinkedHashMap<>(pItemCount * 2);
            for (int i = 0; i < pItemCount; i++) {
                String pLabel = dis.readUTF();
                String pInsert = dis.readUTF();
                String pDetail = dis.readUTF();
                String pDoc = dis.readUTF();
                String pDesc = dis.readUTF();
                String pMdn = dis.readUTF();
                boolean pIsElement = dis.readBoolean();
                boolean pDeprecated = dis.readBoolean();
                int pBoost = dis.readInt();
                CompletionItem pItem = new CompletionItem(pLabel, pInsert, pDetail, CompletionItem.Type.CSS_VALUE, 0);
                CompletionPresentationNormalizer.applyKind(pItem,
                        pIsElement ? "css.pseudoElement" : "css.pseudoClass");
                if (!pDoc.isEmpty()) pItem.setDocumentation(pDoc);
                if (pBoost != 0) pItem.setProximityBoost(pBoost);
                pseudoItems.add(pItem);
                pseudoMetadataMap.put(pLabel.toLowerCase(java.util.Locale.ROOT),
                        new CssSpecification.PseudoMetadata(pLabel, pDesc, pMdn, pIsElement, pDeprecated));
            }

            int atItemCount = dis.readShort();
            List<CompletionItem> atRuleItems = new ArrayList<>(atItemCount);
            Map<String, CssSpecification.AtRuleMetadata> atRuleMetadataMap = new LinkedHashMap<>(atItemCount * 2);
            for (int i = 0; i < atItemCount; i++) {
                String arLabel = dis.readUTF();
                String arInsert = dis.readUTF();
                String arDetail = dis.readUTF();
                String arDoc = dis.readUTF();
                String arDesc = dis.readUTF();
                String arMdn = dis.readUTF();
                boolean arDeprecated = dis.readBoolean();
                int arBoost = dis.readInt();
                CompletionItem arItem = new CompletionItem(arLabel, arInsert, arDetail, CompletionItem.Type.CSS_VALUE, 0);
                CompletionPresentationNormalizer.applyKind(arItem, "css.atRule");
                if (!arDoc.isEmpty()) arItem.setDocumentation(arDoc);
                if (arBoost != 0) arItem.setProximityBoost(arBoost);
                atRuleItems.add(arItem);
                atRuleMetadataMap.put(arLabel.toLowerCase(java.util.Locale.ROOT),
                        new CssSpecification.AtRuleMetadata(arLabel, arDesc, arMdn, arDeprecated));
            }

            int colorCount = dis.readShort();
            String[] colors = new String[colorCount];
            for (int i = 0; i < colorCount; i++) colors[i] = dis.readUTF();

            int hexCount = dis.readShort();
            Map<String, String> colorHexMap = new LinkedHashMap<>(hexCount);
            for (int i = 0; i < hexCount; i++) {
                colorHexMap.put(dis.readUTF(), dis.readUTF());
            }

            int sysCount = dis.readShort();
            Map<String, String> systemColors = new LinkedHashMap<>(sysCount);
            Map<String, String> systemColorLowerMap = new LinkedHashMap<>(sysCount);
            for (int i = 0; i < sysCount; i++) {
                String sName = dis.readUTF();
                String sDesc = dis.readUTF();
                systemColors.put(sName, sDesc);
                systemColorLowerMap.put(sName.toLowerCase(java.util.Locale.ROOT), sDesc);
            }

            int cfCount = dis.readShort();
            String[] colorFunctions = new String[cfCount];
            for (int i = 0; i < cfCount; i++) colorFunctions[i] = dis.readUTF();

            int gfCount = dis.readShort();
            String[] globalFunctions = new String[gfCount];
            for (int i = 0; i < gfCount; i++) globalFunctions[i] = dis.readUTF();

            int fnDocCount = dis.readShort();
            Map<String, CssSpecification.FunctionMetadata> functionMetadataMap = new LinkedHashMap<>(fnDocCount * 2);
            for (int i = 0; i < fnDocCount; i++) {
                String fName = dis.readUTF();
                String fSig = dis.readUTF();
                String fDesc = dis.readUTF();
                String fMdn = dis.readUTF();
                functionMetadataMap.put(fName.toLowerCase(java.util.Locale.ROOT),
                        new CssSpecification.FunctionMetadata(fName, fSig, fDesc, fMdn));
            }

            int gvCount = dis.readShort();
            Map<String, String> globalValues = new LinkedHashMap<>(gvCount);
            for (int i = 0; i < gvCount; i++) {
                globalValues.put(dis.readUTF(), dis.readUTF());
            }

            int unitCount = dis.readShort();
            List<CssSpecification.UnitMetadata> units = new ArrayList<>(unitCount);
            Map<String, CssSpecification.UnitMetadata> unitMap = new LinkedHashMap<>(unitCount * 2);
            for (int i = 0; i < unitCount; i++) {
                String uName = dis.readUTF();
                String uCat = dis.readUTF();
                String uDesc = dis.readUTF();
                CssSpecification.UnitMetadata um = new CssSpecification.UnitMetadata(uName, uCat, uDesc);
                units.add(um);
                unitMap.put(uName.toLowerCase(java.util.Locale.ROOT), um);
            }

            int descRuleCount = dis.readShort();
            Map<String, List<CssSpecification.DescriptorMetadata>> descriptorMap = new LinkedHashMap<>(descRuleCount * 2);
            for (int i = 0; i < descRuleCount; i++) {
                String ruleName = dis.readUTF();
                int dCount = dis.readShort();
                List<CssSpecification.DescriptorMetadata> list = new ArrayList<>(dCount);
                for (int j = 0; j < dCount; j++) {
                    String dName = dis.readUTF();
                    String dDesc = dis.readUTF();
                    int dvCount = dis.readShort();
                    String[] dVals = new String[dvCount];
                    for (int k = 0; k < dvCount; k++) dVals[k] = dis.readUTF();
                    list.add(new CssSpecification.DescriptorMetadata(dName, dDesc, dVals));
                }
                descriptorMap.put(ruleName, Collections.unmodifiableList(list));
            }

            int vdCount = dis.readShort();
            Map<String, String> valueDocs = new LinkedHashMap<>(vdCount);
            for (int i = 0; i < vdCount; i++) {
                valueDocs.put(dis.readUTF(), dis.readUTF());
            }

            int mkCount = dis.readShort();
            List<String> mediaKeywords = new ArrayList<>(mkCount);
            for (int i = 0; i < mkCount; i++) mediaKeywords.add(dis.readUTF());

            int mfCount = dis.readShort();
            List<CssDefinitions.MediaFeatureEntry> mediaFeatures = new ArrayList<>(mfCount);
            for (int i = 0; i < mfCount; i++) {
                mediaFeatures.add(new CssDefinitions.MediaFeatureEntry(dis.readUTF(), dis.readUTF()));
            }

            return new CssSpecification(props, indexCssProperties(props), propertyMetadataMap,
                    atRules, atRuleMetadataMap,
                    pseudoClasses, pseudoElements, pseudoMetadataMap,
                    pseudoItems, atRuleItems,
                    colors, colorHexMap, systemColors, systemColorLowerMap,
                    colorFunctions, globalFunctions, functionMetadataMap,
                    globalValues, units, unitMap, descriptorMap, valueDocs,
                    mediaKeywords, mediaFeatures);
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveCssSpecificationToBinaryCache(File file, CssSpecification spec) {
        synchronized (BINARY_CACHE_IO_LOCK) {
            saveCssSpecificationToBinaryCacheLocked(file, spec);
        }
    }

    private static void saveCssSpecificationToBinaryCacheLocked(File file, CssSpecification spec) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
                dos.writeInt(BINARY_CACHE_MAGIC);
                dos.writeInt(BINARY_CACHE_VERSION);

                dos.writeInt(spec.properties.length);
                for (StaticCompletionItem p : spec.properties) {
                    CssSpecification.PropertyMetadata meta = spec.propertyMetadataMap.get(p.label.toLowerCase(java.util.Locale.ROOT));
                    writeSafeUtf(dos, p.label);
                    writeSafeUtf(dos, p.detail);
                    writeSafeUtf(dos, meta != null ? meta.syntax : "");
                    writeSafeUtf(dos, meta != null ? meta.mdnUrl : "");
                    dos.writeBoolean(p.acceptsColor);
                    dos.writeBoolean(meta != null && meta.deprecated);
                    if (p.values != null) {
                        dos.writeShort(p.values.length);
                        for (String v : p.values) writeSafeUtf(dos, v);
                    } else {
                        dos.writeShort(0);
                    }
                }

                dos.writeShort(spec.atRules.length);
                for (String ar : spec.atRules) writeSafeUtf(dos, ar);

                dos.writeShort(spec.pseudoClasses.length);
                for (String pc : spec.pseudoClasses) writeSafeUtf(dos, pc);

                dos.writeShort(spec.pseudoElements.length);
                for (String pe : spec.pseudoElements) writeSafeUtf(dos, pe);

                dos.writeShort(spec.pseudoItems.size());
                for (CompletionItem ci : spec.pseudoItems) {
                    CssSpecification.PseudoMetadata meta = spec.pseudoMetadataMap.get(ci.getLabel().toLowerCase(java.util.Locale.ROOT));
                    writeSafeUtf(dos, ci.getLabel());
                    writeSafeUtf(dos, ci.getInsertText());
                    writeSafeUtf(dos, ci.getDetail());
                    writeSafeUtf(dos, ci.getDocumentation());
                    writeSafeUtf(dos, meta != null ? meta.description : "");
                    writeSafeUtf(dos, meta != null ? meta.mdnUrl : "");
                    dos.writeBoolean(meta != null ? meta.isElement : ci.getLabel().startsWith("::"));
                    dos.writeBoolean(meta != null && meta.deprecated);
                    dos.writeInt(ci.getProximityBoost());
                }

                dos.writeShort(spec.atRuleItems.size());
                for (CompletionItem ci : spec.atRuleItems) {
                    CssSpecification.AtRuleMetadata meta = spec.atRuleMetadataMap.get(ci.getLabel().toLowerCase(java.util.Locale.ROOT));
                    writeSafeUtf(dos, ci.getLabel());
                    writeSafeUtf(dos, ci.getInsertText());
                    writeSafeUtf(dos, ci.getDetail());
                    writeSafeUtf(dos, ci.getDocumentation());
                    writeSafeUtf(dos, meta != null ? meta.description : "");
                    writeSafeUtf(dos, meta != null ? meta.mdnUrl : "");
                    dos.writeBoolean(meta != null && meta.deprecated);
                    dos.writeInt(ci.getProximityBoost());
                }

                dos.writeShort(spec.colors.length);
                for (String c : spec.colors) writeSafeUtf(dos, c);

                dos.writeShort(spec.colorHexMap.size());
                for (Map.Entry<String, String> e : spec.colorHexMap.entrySet()) {
                    writeSafeUtf(dos, e.getKey());
                    writeSafeUtf(dos, e.getValue());
                }

                dos.writeShort(spec.systemColors.size());
                for (Map.Entry<String, String> e : spec.systemColors.entrySet()) {
                    writeSafeUtf(dos, e.getKey());
                    writeSafeUtf(dos, e.getValue());
                }

                dos.writeShort(spec.colorFunctions.length);
                for (String cf : spec.colorFunctions) writeSafeUtf(dos, cf);

                dos.writeShort(spec.globalFunctions.length);
                for (String gf : spec.globalFunctions) writeSafeUtf(dos, gf);

                dos.writeShort(spec.functionMetadataMap.size());
                for (CssSpecification.FunctionMetadata fm : spec.functionMetadataMap.values()) {
                    writeSafeUtf(dos, fm.name);
                    writeSafeUtf(dos, fm.signature);
                    writeSafeUtf(dos, fm.description);
                    writeSafeUtf(dos, fm.mdnUrl);
                }

                dos.writeShort(spec.globalValues.size());
                for (Map.Entry<String, String> e : spec.globalValues.entrySet()) {
                    writeSafeUtf(dos, e.getKey());
                    writeSafeUtf(dos, e.getValue());
                }

                dos.writeShort(spec.units.size());
                for (CssSpecification.UnitMetadata um : spec.units) {
                    writeSafeUtf(dos, um.name);
                    writeSafeUtf(dos, um.category);
                    writeSafeUtf(dos, um.description);
                }

                dos.writeShort(spec.descriptorMap.size());
                for (Map.Entry<String, List<CssSpecification.DescriptorMetadata>> e : spec.descriptorMap.entrySet()) {
                    writeSafeUtf(dos, e.getKey());
                    List<CssSpecification.DescriptorMetadata> list = e.getValue();
                    dos.writeShort(list.size());
                    for (CssSpecification.DescriptorMetadata dm : list) {
                        writeSafeUtf(dos, dm.name);
                        writeSafeUtf(dos, dm.description);
                        dos.writeShort(dm.values.length);
                        for (String v : dm.values) writeSafeUtf(dos, v);
                    }
                }

                dos.writeShort(spec.valueDocs.size());
                for (Map.Entry<String, String> e : spec.valueDocs.entrySet()) {
                    writeSafeUtf(dos, e.getKey());
                    writeSafeUtf(dos, e.getValue());
                }

                dos.writeShort(spec.mediaKeywords.size());
                for (String mk : spec.mediaKeywords) writeSafeUtf(dos, mk);

                dos.writeShort(spec.mediaFeatures.size());
                for (CssDefinitions.MediaFeatureEntry mfe : spec.mediaFeatures) {
                    writeSafeUtf(dos, mfe.label);
                    writeSafeUtf(dos, mfe.insertText);
                }

                dos.flush();
            }
            if (file.exists()) file.delete();
            tmp.renameTo(file);
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    // --- JS Binary Cache ---

    public static JsSpecification loadJsSpecificationFromBinaryCache(File file) {
        if (!file.exists() || file.length() < 8) return null;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 8192))) {
            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != BINARY_CACHE_MAGIC || version != BINARY_CACHE_VERSION) {
                return null;
            }

            int kwCount = dis.readInt();
            StaticCompletionItem[] keywords = new StaticCompletionItem[kwCount];
            for (int i = 0; i < kwCount; i++) {
                String label = dis.readUTF();
                String insertText = dis.readUTF();
                String detail = dis.readUTF();
                String type = dis.readUTF();
                keywords[i] = new StaticCompletionItem(label, insertText, detail, type, null, null, false, false);
            }

            int kwSetCount = dis.readShort();
            Set<String> keywordSet = new HashSet<>(kwSetCount);
            for (int i = 0; i < kwSetCount; i++) keywordSet.add(dis.readUTF());

            int gCount = dis.readShort();
            Set<String> globals = new HashSet<>(gCount);
            for (int i = 0; i < gCount; i++) globals.add(dis.readUTF());

            int ngCount = dis.readShort();
            Set<String> nodeGlobals = new HashSet<>(ngCount);
            for (int i = 0; i < ngCount; i++) nodeGlobals.add(dis.readUTF());

            int aaCount = dis.readShort();
            Set<String> asyncApis = new HashSet<>(aaCount);
            for (int i = 0; i < aaCount; i++) asyncApis.add(dis.readUTF());

            int dmCount = dis.readShort();
            String[][] dotMethods = new String[dmCount][2];
            for (int i = 0; i < dmCount; i++) {
                dotMethods[i][0] = dis.readUTF();
                dotMethods[i][1] = dis.readUTF();
            }

            int evCount = dis.readShort();
            String[] eventNames = new String[evCount];
            for (int i = 0; i < evCount; i++) eventNames[i] = dis.readUTF();

            int pmCount = dis.readShort();
            Map<String, String[]> prototypeMethods = new LinkedHashMap<>(pmCount);
            for (int i = 0; i < pmCount; i++) {
                String receiver = dis.readUTF();
                int mCount = dis.readShort();
                String[] ms = new String[mCount];
                for (int j = 0; j < mCount; j++) ms[j] = dis.readUTF();
                prototypeMethods.put(receiver, ms);
            }

            int crtCount = dis.readShort();
            Map<String, String> chainReturnTypes = new LinkedHashMap<>(crtCount);
            for (int i = 0; i < crtCount; i++) {
                chainReturnTypes.put(dis.readUTF(), dis.readUTF());
            }

            int pfCount = dis.readShort();
            Set<String> promiseFunctions = new HashSet<>(pfCount);
            for (int i = 0; i < pfCount; i++) promiseFunctions.add(dis.readUTF());

            int scCount = dis.readShort();
            Map<String, Map<String, JsStandardLibrary.SignatureInfo>> signaturesByContainer = new LinkedHashMap<>(scCount);
            Map<String, JsStandardLibrary.SignatureInfo> globalSignatures = new LinkedHashMap<>();
            Map<String, JsStandardLibrary.SignatureInfo> prototypeSignaturesByName = new LinkedHashMap<>();

            for (int i = 0; i < scCount; i++) {
                String container = dis.readUTF();
                int sigCount = dis.readShort();
                Map<String, JsStandardLibrary.SignatureInfo> cMap = new HashMap<>(sigCount);
                for (int j = 0; j < sigCount; j++) {
                    String name = dis.readUTF();
                    String detail = dis.readUTF();
                    String doc = dis.readUTF();
                    int pCount = dis.readShort();
                    List<String> params = new ArrayList<>(pCount);
                    for (int p = 0; p < pCount; p++) params.add(dis.readUTF());
                    String snippetTemplate = dis.readUTF();
                    if (snippetTemplate.isEmpty()) snippetTemplate = null;
                    JsStandardLibrary.SignatureInfo sig = new JsStandardLibrary.SignatureInfo(name, detail, doc, params, snippetTemplate);
                    cMap.put(name, sig);

                    if ("__global__".equals(container) || "window".equals(container)) {
                        globalSignatures.putIfAbsent(name, sig);
                    }
                    if (container.startsWith("__") && !"__global__".equals(container)) {
                        prototypeSignaturesByName.putIfAbsent(name, sig);
                    }
                }
                signaturesByContainer.put(container, cMap);
            }

            int btCount = dis.readShort();
            Map<String, String> builtinTypes = new LinkedHashMap<>(btCount);
            for (int i = 0; i < btCount; i++) {
                builtinTypes.put(dis.readUTF(), dis.readUTF());
            }

            int bCount = dis.readShort();
            List<StreamingCompletionReader.JsBuiltinEntry> builtins = new ArrayList<>(bCount);
            for (int i = 0; i < bCount; i++) {
                String name = dis.readUTF();
                String kind = dis.readUTF();
                String detail = dis.readUTF();
                String doc = dis.readUTF();
                int smCount = dis.readShort();
                String[] sm = new String[smCount];
                for (int j = 0; j < smCount; j++) sm[j] = dis.readUTF();
                int imCount = dis.readShort();
                String[] im = new String[imCount];
                for (int j = 0; j < imCount; j++) im[j] = dis.readUTF();
                int cnCount = dis.readShort();
                String[] cn = new String[cnCount];
                for (int j = 0; j < cnCount; j++) cn[j] = dis.readUTF();
                builtins.add(new StreamingCompletionReader.JsBuiltinEntry(name, kind, detail, doc, sm, im, cn));
            }

            Map<String, JsDocumentationProvider.JsDocItem> keywordDocs = readDocMapBinary(dis);
            Map<String, JsDocumentationProvider.JsDocItem> globalDocs = readDocMapBinary(dis);
            Map<String, JsDocumentationProvider.JsDocItem> memberDocs = readDocMapBinary(dis);

            int propContainerCount = dis.readShort();
            Map<String, Map<String, JsSpecification.PropertyMemberInfo>> lspPropertiesByContainer = new LinkedHashMap<>(propContainerCount);
            for (int i = 0; i < propContainerCount; i++) {
                String container = dis.readUTF();
                int pCount = dis.readShort();
                Map<String, JsSpecification.PropertyMemberInfo> pMap = new LinkedHashMap<>(pCount);
                for (int j = 0; j < pCount; j++) {
                    String name = dis.readUTF();
                    String detail = dis.readUTF();
                    String doc = dis.readUTF();
                    String snip = dis.readUTF();
                    boolean dep = dis.readBoolean();
                    pMap.put(name, new JsSpecification.PropertyMemberInfo(name, detail, doc, snip, dep));
                }
                lspPropertiesByContainer.put(container, pMap);
            }

            int depGlobalCount = dis.readShort();
            Set<String> deprecatedGlobals = new HashSet<>(depGlobalCount);
            for (int i = 0; i < depGlobalCount; i++) deprecatedGlobals.add(dis.readUTF());

            int depMemberCount = dis.readShort();
            Set<String> deprecatedMembers = new HashSet<>(depMemberCount);
            for (int i = 0; i < depMemberCount; i++) deprecatedMembers.add(dis.readUTF());

            int propNameCount = dis.readShort();
            Set<String> propertyMemberNames = new HashSet<>(propNameCount);
            for (int i = 0; i < propNameCount; i++) propertyMemberNames.add(dis.readUTF());

            return new JsSpecification(keywords, keywordSet, globals, nodeGlobals, asyncApis,
                    dotMethods, eventNames, prototypeMethods, chainReturnTypes, promiseFunctions,
                    signaturesByContainer, globalSignatures, prototypeSignaturesByName, builtinTypes, builtins,
                    keywordDocs, globalDocs, memberDocs, lspPropertiesByContainer,
                    deprecatedGlobals, deprecatedMembers, propertyMemberNames);
        } catch (Exception e) {
            return null;
        }
    }

    public static void saveJsSpecificationToBinaryCache(File file, JsSpecification spec) {
        synchronized (BINARY_CACHE_IO_LOCK) {
            saveJsSpecificationToBinaryCacheLocked(file, spec);
        }
    }

    private static void saveJsSpecificationToBinaryCacheLocked(File file, JsSpecification spec) {
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            try (DataOutputStream dos = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 8192))) {
            dos.writeInt(BINARY_CACHE_MAGIC);
            dos.writeInt(BINARY_CACHE_VERSION);

            dos.writeInt(spec.keywords.length);
            for (StaticCompletionItem item : spec.keywords) {
                writeSafeUtf(dos, item.label);
                writeSafeUtf(dos, item.insertText);
                writeSafeUtf(dos, item.detail);
                writeSafeUtf(dos, item.type);
            }

            dos.writeShort(spec.keywordSet.size());
            for (String kw : spec.keywordSet) writeSafeUtf(dos, kw);

            dos.writeShort(spec.globals.size());
            for (String g : spec.globals) writeSafeUtf(dos, g);

            dos.writeShort(spec.nodeGlobals.size());
            for (String ng : spec.nodeGlobals) writeSafeUtf(dos, ng);

            dos.writeShort(spec.asyncApis.size());
            for (String aa : spec.asyncApis) writeSafeUtf(dos, aa);

            dos.writeShort(spec.dotMethods.length);
            for (String[] dm : spec.dotMethods) {
                writeSafeUtf(dos, dm[0]);
                writeSafeUtf(dos, dm[1]);
            }

            dos.writeShort(spec.eventNames.length);
            for (String ev : spec.eventNames) writeSafeUtf(dos, ev);

            dos.writeShort(spec.prototypeMethods.size());
            for (Map.Entry<String, String[]> e : spec.prototypeMethods.entrySet()) {
                writeSafeUtf(dos, e.getKey());
                dos.writeShort(e.getValue().length);
                for (String m : e.getValue()) writeSafeUtf(dos, m);
            }

            dos.writeShort(spec.chainReturnTypes.size());
            for (Map.Entry<String, String> e : spec.chainReturnTypes.entrySet()) {
                writeSafeUtf(dos, e.getKey());
                writeSafeUtf(dos, e.getValue());
            }

            dos.writeShort(spec.promiseFunctions.size());
            for (String pf : spec.promiseFunctions) writeSafeUtf(dos, pf);

            dos.writeShort(spec.signaturesByContainer.size());
            for (Map.Entry<String, Map<String, JsStandardLibrary.SignatureInfo>> ce : spec.signaturesByContainer.entrySet()) {
                writeSafeUtf(dos, ce.getKey());
                dos.writeShort(ce.getValue().size());
                for (Map.Entry<String, JsStandardLibrary.SignatureInfo> se : ce.getValue().entrySet()) {
                    JsStandardLibrary.SignatureInfo sig = se.getValue();
                    writeSafeUtf(dos, sig.name);
                    writeSafeUtf(dos, sig.detail);
                    writeSafeUtf(dos, sig.doc);
                    dos.writeShort(sig.parameters.size());
                    for (String p : sig.parameters) writeSafeUtf(dos, p);
                    writeSafeUtf(dos, sig.snippetTemplate != null ? sig.snippetTemplate : "");
                }
            }

            dos.writeShort(spec.builtinTypes.size());
            for (Map.Entry<String, String> e : spec.builtinTypes.entrySet()) {
                writeSafeUtf(dos, e.getKey());
                writeSafeUtf(dos, e.getValue());
            }

            dos.writeShort(spec.builtins.size());
            for (StreamingCompletionReader.JsBuiltinEntry be : spec.builtins) {
                writeSafeUtf(dos, be.name);
                writeSafeUtf(dos, be.kind);
                writeSafeUtf(dos, be.detail);
                writeSafeUtf(dos, be.documentation);
                dos.writeShort(be.staticMethods.length);
                for (String sm : be.staticMethods) writeSafeUtf(dos, sm);
                dos.writeShort(be.instanceMethods.length);
                for (String im : be.instanceMethods) writeSafeUtf(dos, im);
                dos.writeShort(be.constants.length);
                for (String c : be.constants) writeSafeUtf(dos, c);
            }

            writeDocMapBinary(dos, spec.keywordDocs);
            writeDocMapBinary(dos, spec.globalDocs);
            writeDocMapBinary(dos, spec.memberDocs);

            dos.writeShort(spec.lspPropertiesByContainer.size());
            for (Map.Entry<String, Map<String, JsSpecification.PropertyMemberInfo>> ce : spec.lspPropertiesByContainer.entrySet()) {
                writeSafeUtf(dos, ce.getKey());
                dos.writeShort(ce.getValue().size());
                for (JsSpecification.PropertyMemberInfo prop : ce.getValue().values()) {
                    writeSafeUtf(dos, prop.name);
                    writeSafeUtf(dos, prop.detail);
                    writeSafeUtf(dos, prop.doc);
                    writeSafeUtf(dos, prop.snippetTemplate);
                    dos.writeBoolean(prop.deprecated);
                }
            }

            dos.writeShort(spec.deprecatedGlobals.size());
            for (String g : spec.deprecatedGlobals) writeSafeUtf(dos, g);

            dos.writeShort(spec.deprecatedMembers.size());
            for (String m : spec.deprecatedMembers) writeSafeUtf(dos, m);

            dos.writeShort(spec.propertyMemberNames.size());
            for (String pn : spec.propertyMemberNames) writeSafeUtf(dos, pn);

            dos.flush();
            }
            if (file.exists()) file.delete();
            tmp.renameTo(file);
        } catch (Exception ignored) {
            tmp.delete();
        }
    }

    // --- Helper Utilities ---------------------------------------------

    private static String[] readStringArray(JSONObject o, String key) {
        JSONArray arr = o.optJSONArray(key);
        if (arr == null) return new String[0];
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(arr.optString(i, ""));
        }
        return out.toArray(new String[0]);
    }

    private static void readDocMap(JSONObject obj, Map<String, JsDocumentationProvider.JsDocItem> out) {
        if (obj == null) return;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject entry = obj.optJSONObject(key);
            if (entry == null) continue;
            String signature = entry.optString("signature", "");
            String description = entry.optString("description", "");
            String[] params = readStringArray(entry, "params");
            String returns = entry.optString("returns", "");
            String mdnUrl = entry.optString("mdnUrl", "");
            boolean deprecated = entry.optBoolean("deprecated", false);
            out.put(key, new JsDocumentationProvider.JsDocItem(
                    signature, description, params, returns.isEmpty() ? null : returns, mdnUrl, deprecated));
        }
    }

    private static Map<String, JsDocumentationProvider.JsDocItem> readDocMapBinary(DataInputStream dis) throws IOException {
        int count = dis.readShort();
        Map<String, JsDocumentationProvider.JsDocItem> map = new LinkedHashMap<>(count);
        for (int i = 0; i < count; i++) {
            String key = dis.readUTF();
            String signature = dis.readUTF();
            String description = dis.readUTF();
            int pCount = dis.readShort();
            String[] params = new String[pCount];
            for (int j = 0; j < pCount; j++) params[j] = dis.readUTF();
            String returns = dis.readUTF();
            String mdnUrl = dis.readUTF();
            boolean deprecated = dis.readBoolean();
            map.put(key, new JsDocumentationProvider.JsDocItem(
                    signature, description, params, returns.isEmpty() ? null : returns, mdnUrl, deprecated));
        }
        return map;
    }

    private static void writeDocMapBinary(DataOutputStream dos, Map<String, JsDocumentationProvider.JsDocItem> map) throws IOException {
        dos.writeShort(map.size());
        for (Map.Entry<String, JsDocumentationProvider.JsDocItem> e : map.entrySet()) {
            JsDocumentationProvider.JsDocItem item = e.getValue();
            writeSafeUtf(dos, e.getKey());
            writeSafeUtf(dos, item.signature != null ? item.signature : "");
            writeSafeUtf(dos, item.description != null ? item.description : "");
            dos.writeShort(item.params.length);
            for (String p : item.params) writeSafeUtf(dos, p != null ? p : "");
            writeSafeUtf(dos, item.returns != null ? item.returns : "");
            writeSafeUtf(dos, item.mdnUrl != null ? item.mdnUrl : "");
            dos.writeBoolean(item.deprecated);
        }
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
