package com.cocode.vcode.ide.core.language.js;

import android.content.Context;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterCursor;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.completion.staticdata.JsStaticCompletionDispatcher;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.autocomplete.AutoImportHelper;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.index.IndexCatalog;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.data.repository.ProjectRepository;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Context-aware code completion engine for JavaScript and TypeScript.
 *
 * <p>Key behaviors:
 * <ul>
 *   <li>Member items use insertText = just the method name (e.g. "floor(|)"), NOT "Math.floor(|)".
 *       The dot and namespace are already in the document — we only insert after the dot.</li>
 *   <li>Dot completion triggers when cursor is right after '.' (word = "" thanks to getWordBeforeCursor fix).</li>
 *   <li>Chained-call completion: "fetch('url')." → Promise methods; "arr.filter(...)." → Array methods.</li>
 *   <li>Import/require path completion: shows files immediately when cursor is inside quote.</li>
 *   <li>Document symbol indexing is cached — only re-scans when text changes.</li>
 * </ul>
 */
public class JsAutoCompleteEngine extends AutoCompleteEngine {

    protected String getLanguageId() {
        return "javascript";
    }

    public static final Map<String, String> BuiltinTypeTable = new HashMap<>();
    // JSDoc type pattern
    private static final Pattern PAT_JSDOC_TYPE = Pattern.compile("@(?:type|returns?|param)\\s*\\{([^}]+)\\}");

    static {
        loadBuiltinTypeTable();
    }

    // Instance state
    private final List<CompletionItem> builtinItems = new ArrayList<>();

    // Request-scoped analysis & thread-confinement
    private static final int MAX_ANALYSIS_CACHE_SIZE = 64;
    private static final Map<String, JsDocumentAnalysis> ANALYSIS_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, JsDocumentAnalysis>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, JsDocumentAnalysis> eldest) {
                    return size() > MAX_ANALYSIS_CACHE_SIZE;
                }
            }
    );

    private final ThreadLocal<JsDocumentAnalysis> currentAnalysis = new ThreadLocal<>();
    private volatile JsDocumentAnalysis lastAnalysis = JsDocumentAnalysis.EMPTY;

    // Thread-local fallbacks for legacy mutable setters so singletons remain safe across workers
    private final ThreadLocal<List<CompletionItem>> threadScopedHtmlSymbols = new ThreadLocal<>();
    private final ThreadLocal<List<CompletionItem>> threadScopedHtmlIds = new ThreadLocal<>();
    private final ThreadLocal<List<CompletionItem>> threadScopedHtmlClasses = new ThreadLocal<>();
    private final ThreadLocal<Boolean> threadClassicScriptMode = new ThreadLocal<>();

    @NonNull
    public JsDocumentAnalysis getCurrentAnalysis() {
        JsDocumentAnalysis analysis = currentAnalysis.get();
        if (analysis != null) {
            return analysis;
        }
        return lastAnalysis != null ? lastAnalysis : JsDocumentAnalysis.EMPTY;
    }

    public void setScopedHtmlSymbols(@Nullable List<CompletionItem> symbols) {
        this.threadScopedHtmlSymbols.set(symbols != null ? Collections.unmodifiableList(new ArrayList<>(symbols)) : null);
    }

    public void setScopedHtmlIdsAndClasses(@Nullable List<CompletionItem> ids, @Nullable List<CompletionItem> classes) {
        this.threadScopedHtmlIds.set(ids != null ? Collections.unmodifiableList(new ArrayList<>(ids)) : null);
        this.threadScopedHtmlClasses.set(classes != null ? Collections.unmodifiableList(new ArrayList<>(classes)) : null);
    }

    /**
     * Enables classic (non-module) script mode, e.g. for inline {@code <script>} tags
     * or JS files loaded without {@code type="module"}, suppressing ES6 import edits.
     * Confined to the calling thread so singleton instances are never corrupted globally.
     */
    public void setClassicScriptMode(boolean classicScriptMode) {
        this.threadClassicScriptMode.set(classicScriptMode);
    }

    public boolean isClassicScriptMode() {
        JsDocumentAnalysis analysis = currentAnalysis.get();
        if (analysis != null) {
            return analysis.isClassicScriptMode();
        }
        Boolean b = threadClassicScriptMode.get();
        return b != null ? b : false;
    }

    private boolean isScopedHtmlId(@Nullable String token) {
        return getCurrentAnalysis().isScopedHtmlId(token);
    }

    @Nullable
    private List<CompletionItem> getScopedHtmlSymbolsFallback() {
        return threadScopedHtmlSymbols.get();
    }

    @Nullable
    private List<CompletionItem> getScopedHtmlIdsFallback() {
        return threadScopedHtmlIds.get();
    }

    @Nullable
    private List<CompletionItem> getScopedHtmlClassesFallback() {
        return threadScopedHtmlClasses.get();
    }
    public JsAutoCompleteEngine(Context context) {
        super(context);
        if (BuiltinTypeTable.isEmpty()) {
            loadBuiltinTypeTable();
        }
        loadKeywords();
    }

    @Override
    public String getTriggerCharacters() {
        return ".'\"`/@({*:<$";
    }

    /**
     * Loads JavaScript/TypeScript built-in member-to-type mappings dynamically from assets/data/javascript.json.
     * Supports both hierarchical/grouped definitions (e.g. "@STRING": { "split": "@ARRAY" }) and
     * flat key-value pairs (e.g. "@STRING.split": "@ARRAY").
     */
    public static synchronized void loadBuiltinTypeTable() {
        BuiltinTypeTable.clear();
        if (com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader.hasAssetOverride("types/builtin_types.json")) {
            String json = com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader.readAsset("types/builtin_types.json");
            if (json != null && !json.isEmpty()) {
                try {
                    org.json.JSONObject root = new org.json.JSONObject(json);
                    java.util.Iterator<String> keys = root.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        Object val = root.get(key);
                        if (val instanceof org.json.JSONObject) {
                            org.json.JSONObject methods = (org.json.JSONObject) val;
                            java.util.Iterator<String> methodKeys = methods.keys();
                            while (methodKeys.hasNext()) {
                                String method = methodKeys.next();
                                BuiltinTypeTable.put(key + "." + method, methods.getString(method));
                            }
                        } else if (val instanceof String) {
                            BuiltinTypeTable.put(key, (String) val);
                        }
                    }
                } catch (Exception ignored) {
                }
                return;
            }
        }

        com.cocode.vcode.ide.core.completion.staticdata.JsSpecification spec =
                com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader.getJsSpecification();
        if (spec != null && !spec.builtinTypes.isEmpty()) {
            BuiltinTypeTable.putAll(spec.builtinTypes);
        }
    }

    public static synchronized void resetForTest() {
        CACHED_CSS_STYLE_ITEMS = null;
        BuiltinTypeTable.clear();
        ANALYSIS_CACHE.clear();
    }

    /**
     * Resolves the return type for a built-in type member (e.g. "@STRING", "split" -> "@ARRAY").
     * Lazily loads the type table if not yet loaded.
     */
    public static String getBuiltinType(String lookupType, String memberName) {
        if (BuiltinTypeTable.isEmpty()) {
            loadBuiltinTypeTable();
        }
        return BuiltinTypeTable.get(lookupType + "." + memberName);
    }

    private static String getBaseMemberName(String label) {
        if (label == null) return "";
        int paren = label.indexOf('(');
        return (paren >= 0 ? label.substring(0, paren) : label).trim();
    }

    private static boolean isContextualIdentifierName(String name) {
        if (name == null) return false;
        switch (name) {
            case "type":
            case "from":
            case "as":
            case "of":
            case "get":
            case "set":
            case "async":
            case "target":
            case "status":
            case "name":
            case "event":
            case "length":
            case "style":
            case "fetch":
                return true;
            default:
                return false;
        }
    }

    private static boolean isIgnoredClassMember(String name) {
        if (name == null || name.isEmpty()) return true;
        return "constructor".equals(name) || "prototype".equals(name) || "function".equals(name);
    }

    private static boolean isArrowIdentity(String args) {
        if (args == null) return false;
        int arrowIdx = args.indexOf("=>");
        if (arrowIdx == -1) return false;
        String after = args.substring(arrowIdx + 2).trim();
        if (after.isEmpty()) return false;
        for (int i = 0; i < after.length(); i++) {
            char c = after.charAt(i);
            if (i == 0) {
                if (!Character.isLetter(c) && c != '_' && c != '$') return false;
            } else {
                if (!Character.isLetterOrDigit(c) && c != '_' && c != '$') return false;
            }
        }
        return true;
    }

    private static final Set<String> KNOWN_PROPERTY_NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "classList", "style", "dataset", "innerHTML", "outerHTML", "textContent", "innerText", "outerText",
            "id", "className", "tagName", "localName", "parentElement", "parentNode", "children", "childNodes",
            "childElementCount", "firstChild", "lastChild", "firstElementChild", "lastElementChild",
            "nextSibling", "previousSibling", "nextElementSibling", "previousElementSibling",
            "offsetWidth", "offsetHeight", "offsetTop", "offsetLeft", "offsetParent", "clientWidth", "clientHeight",
            "clientTop", "clientLeft", "scrollWidth", "scrollHeight", "scrollTop", "scrollLeft", "hidden",
            "isConnected", "slot", "assignedSlot", "value", "type", "checked", "disabled", "readOnly", "name",
            "form", "min", "max", "step", "placeholder", "required", "maxLength", "minLength", "currentTime",
            "duration", "paused", "muted", "volume", "src", "playbackRate", "length", "size",
            "ok", "status", "statusText", "headers", "url", "redirected",
            "target", "currentTarget", "bubbles", "cancelable", "composed", "timeStamp", "isTrusted",
            "defaultPrevented", "eventPhase", "clientX", "clientY", "pageX", "pageY", "key", "code", "keyCode",
            "altKey", "ctrlKey", "shiftKey", "metaKey", "repeat", "href", "origin", "protocol", "host", "hostname",
            "port", "pathname", "search", "searchParams", "hash"
    )));

    private static volatile List<CompletionItem> CACHED_CSS_STYLE_ITEMS = null;

    public static String camelToKebabCase(String camel) {
        if (camel == null || camel.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < camel.length(); i++) {
            char c = camel.charAt(i);
            if (Character.isUpperCase(c)) {
                sb.append('-').append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String kebabToCamelCase(String kebab) {
        if (kebab == null || kebab.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        boolean upperNext = false;
        for (int i = 0; i < kebab.length(); i++) {
            char c = kebab.charAt(i);
            if (c == '-') {
                upperNext = true;
            } else {
                if (upperNext) {
                    sb.append(Character.toUpperCase(c));
                    upperNext = false;
                } else {
                    sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    public static List<CompletionItem> getCssStyleItems() {
        if (CACHED_CSS_STYLE_ITEMS != null) {
            return CACHED_CSS_STYLE_ITEMS;
        }
        synchronized (JsAutoCompleteEngine.class) {
            if (CACHED_CSS_STYLE_ITEMS != null) return CACHED_CSS_STYLE_ITEMS;
            List<CompletionItem> items = new ArrayList<>();
            String[] methods = {"setProperty", "getPropertyValue", "removeProperty", "item"};
            for (String m : methods) {
                CompletionItem ci = new CompletionItem(m, m + "()", "CSSStyleDeclaration method", CompletionItem.Type.FUNCTION, m.length() + 1);
                ci.setProximityBoost(160);
                items.add(ci);
            }
            CompletionItem cssText = new CompletionItem("cssText", "cssText", "CSSStyleDeclaration property", CompletionItem.Type.VALUE, 0);
            cssText.setProximityBoost(160);
            items.add(cssText);
            CompletionItem len = new CompletionItem("length", "length", "CSSStyleDeclaration property", CompletionItem.Type.VALUE, 0);
            len.setProximityBoost(160);
            items.add(len);

            Set<String> seen = new HashSet<>();
            seen.add("setProperty");
            seen.add("getPropertyValue");
            seen.add("removeProperty");
            seen.add("item");
            seen.add("cssText");
            seen.add("length");

            String[] commonProps = {
                    "backgroundColor", "color", "display", "flexDirection", "justifyContent", "alignItems",
                    "zIndex", "opacity", "transform", "margin", "padding", "width", "height", "fontSize",
                    "fontWeight", "border", "borderRadius", "boxShadow", "cursor", "overflow", "position",
                    "top", "bottom", "left", "right", "textAlign", "lineHeight", "visibility", "whiteSpace"
            };
            for (String p : commonProps) {
                if (seen.add(p)) {
                    CompletionItem ci = new CompletionItem(p, p, "CSS Property", CompletionItem.Type.VALUE, 0);
                    ci.setProximityBoost(150);
                    String kebab = camelToKebabCase(p);
                    String doc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getPropertyMarkdown(kebab);
                    if (doc != null && !doc.isEmpty()) {
                        ci.setDocumentation(doc);
                    }
                    items.add(ci);
                }
            }

            com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem[] cssProps =
                    com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader.getCssProperties();
            if (cssProps != null && cssProps.length > 0) {
                for (com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem item : cssProps) {
                    if (item != null && item.label != null && !item.label.isEmpty() && !item.label.startsWith("-")) {
                        String camel = kebabToCamelCase(item.label);
                        if (seen.add(camel)) {
                            CompletionItem ci = new CompletionItem(camel, camel, "CSS Property", CompletionItem.Type.VALUE, 0);
                            ci.setProximityBoost(140);
                            String doc = com.cocode.vcode.ide.core.language.css.CssDocumentationProvider.getPropertyMarkdown(item.label);
                            if (doc == null || doc.isEmpty()) {
                                doc = item.detail;
                            }
                            if (doc != null && !doc.isEmpty()) {
                                ci.setDocumentation(doc);
                            }
                            items.add(ci);
                        }
                    }
                }
            }
            CACHED_CSS_STYLE_ITEMS = Collections.unmodifiableList(items);
            return CACHED_CSS_STYLE_ITEMS;
        }
    }

    private List<CompletionItem> buildEventMembers(String typeName, String word) {
        List<CompletionItem> items = new ArrayList<>();
        String[] eventProps = {"target", "currentTarget", "type", "bubbles", "cancelable", "composed",
                "timeStamp", "isTrusted", "defaultPrevented", "eventPhase", "clientX", "clientY",
                "pageX", "pageY", "key", "code", "keyCode", "altKey", "ctrlKey", "shiftKey", "metaKey"};
        for (String p : eventProps) {
            CompletionItem ci = new CompletionItem(p, p, "Event property", CompletionItem.Type.VALUE, 0);
            ci.setProximityBoost(140);
            ci.setReplaceLength(word != null ? word.length() : 0);
            items.add(ci);
        }
        String[] eventMethods = {"preventDefault", "stopPropagation", "stopImmediatePropagation"};
        for (String m : eventMethods) {
            CompletionItem ci = new CompletionItem(m, m + "()", "Event method", CompletionItem.Type.FUNCTION, m.length() + 1);
            ci.setProximityBoost(140);
            ci.setReplaceLength(word != null ? word.length() : 0);
            items.add(ci);
        }
        return fuzzyFilter(items, word);
    }

    private static List<String> extractObjectKeys(String text, boolean allowEquals) {
        List<String> keys = new ArrayList<>();
        if (text == null || text.isEmpty()) return keys;
        int len = text.length();
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (Character.isLetter(c) || c == '_' || c == '$') {
                int start = i;
                while (i < len && (Character.isLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_' || text.charAt(i) == '$')) {
                    i++;
                }
                String id = text.substring(start, i);
                while (i < len && Character.isWhitespace(text.charAt(i))) {
                    i++;
                }
                if (i < len) {
                    char next = text.charAt(i);
                    if (next == ':' || (allowEquals && next == '=')) {
                        if (!keys.contains(id)) {
                            keys.add(id);
                        }
                    }
                }
            } else if (c == '"' || c == '\'' || c == '`') {
                char quote = c;
                i++;
                while (i < len && text.charAt(i) != quote) {
                    if (text.charAt(i) == '\\' && i + 1 < len) i++;
                    i++;
                }
                if (i < len) i++;
            } else {
                i++;
            }
        }
        return keys;
    }

    private PathAutoCompleteEngine pathEngine;
    private File workspaceRoot;

    private PathAutoCompleteEngine getPathEngine() {
        if (pathEngine == null) {
            pathEngine = new PathAutoCompleteEngine(context);
            if (workspaceRoot != null) {
                pathEngine.setWorkspaceRoot(workspaceRoot);
            }
        }
        pathEngine.setCurrentFile(currentFile);
        return pathEngine;
    }

    @Override
    public void setCurrentFile(File file) {
        super.setCurrentFile(file);
        this.threadScopedHtmlSymbols.remove();
        this.threadScopedHtmlIds.remove();
        this.threadScopedHtmlClasses.remove();
        this.threadClassicScriptMode.remove();
        if (pathEngine != null) {
            pathEngine.setCurrentFile(file);
        }
    }

    public void setWorkspaceRoot(File root) {
        this.workspaceRoot = root;
        if (pathEngine != null) {
            pathEngine.setWorkspaceRoot(root);
        }
    }

    // Keyword loading
    private void loadKeywords() {
        try {
            List<CompletionItem> items = JsStaticCompletionDispatcher.buildCompletions();
            if (items != null && !items.isEmpty()) {
                builtinItems.addAll(items);
            }
        } catch (Exception ignored) {
        }
        if (builtinItems.isEmpty()) {
            JsKeywords.ensureLoaded();
            for (String kw : JsKeywords.JS_KEYWORDS) {
                builtinItems.add(new CompletionItem(kw, kw, "Keyword", CompletionItem.Type.KEYWORD, 0));
            }
            for (String b : JsKeywords.JS_BUILTINS) {
                builtinItems.add(new CompletionItem(b, b, "Built-in", CompletionItem.Type.BUILTIN, 0));
            }
        }
        try {
            List<CompletionItem> snippets = com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry.getInstance().getSnippetCompletionItems(getLanguageId());
            if (snippets != null && !snippets.isEmpty()) {
                builtinItems.addAll(snippets);
            }
            if ("typescript".equals(getLanguageId())) {
                List<CompletionItem> jsSnippets = com.cocode.vcode.ide.core.snippet.TextMateSnippetRegistry.getInstance().getSnippetCompletionItems("javascript");
                if (jsSnippets != null && !jsSnippets.isEmpty()) {
                    Set<String> existingLabels = new HashSet<>();
                    for (CompletionItem item : builtinItems) {
                        existingLabels.add(item.getLabel());
                    }
                    for (CompletionItem item : jsSnippets) {
                        if (existingLabels.add(item.getLabel())) {
                            builtinItems.add(item);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    // Object literal key suggestions

    // Main entry point
    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos) {
        return getSuggestions(fullText, cursorPos, null);
    }

    public List<CompletionItem> getSuggestions(String fullText, int cursorPos, @Nullable CompletionRequestContext requestContext) {
        if (fullText == null || fullText.isEmpty()) return new ArrayList<>();
        JsDocumentAnalysis analysis = ensureDocumentIndexed(fullText, requestContext);
        currentAnalysis.set(analysis);
        try {
            return computeSuggestionsInternal(fullText, cursorPos, requestContext, analysis);
        } finally {
            currentAnalysis.remove();
        }
    }

    private List<CompletionItem> computeSuggestionsInternal(String fullText, int cursorPos, @Nullable CompletionRequestContext requestContext, @NonNull JsDocumentAnalysis analysis) {
        if (cursorPos < 0 || cursorPos > fullText.length()) return new ArrayList<>();

        String langId = getLanguageId();
        boolean isTs = "typescript".equals(langId);
        JsContextScanner.JsContext ctx;
        try (CstLease lease = acquireActiveCstLease(fullText, langId)) {
            ctx = CstContextResolver.resolveJsContextFromLease(lease, fullText, cursorPos, isTs);
        }

        // 1. Suppress inside regular string literals and comments
        if (isInsideComment(fullText, cursorPos) || ctx.type == JsContextScanner.ContextType.STRING_OR_COMMENT || ctx.isInsideComment) {
            return Collections.emptyList();
        }

        // 2. Import / require module path completion (relative project files or bare npm packages)
        if (ctx.type == JsContextScanner.ContextType.IMPORT_PATH) {
            List<CompletionItem> catalogCompletions = buildCatalogPathCompletions(ctx.importPath);
            if (catalogCompletions != null && !catalogCompletions.isEmpty()) {
                return catalogCompletions;
            }
            if (ctx.isRelativeImport || ctx.importPath.isEmpty() || ctx.importPath.startsWith("./")) {
                List<CompletionItem> fileCompletions = buildFileCompletions(ctx.importPath);
                if (fileCompletions != null && !fileCompletions.isEmpty()) {
                    return fileCompletions;
                }
            }
            return buildBareImportSuggestions(ctx.importPath);
        }

        // 3. Named import and export clause completions
        if (ctx.type == JsContextScanner.ContextType.IMPORT_CLAUSE || ctx.type == JsContextScanner.ContextType.IMPORT_TYPE) {
            List<CompletionItem> importExport = getImportExportSuggestions(fullText, cursorPos, ctx.word);
            if (importExport != null) return importExport;
        }

        // 4. Event name string completions (addEventListener/removeEventListener/on)
        if (ctx.type == JsContextScanner.ContextType.EVENT_NAME) {
            List<CompletionItem> eventItems = new ArrayList<>();
            for (String ev : JsStandardLibrary.EVENT_NAMES) {
                CompletionItem ci = new CompletionItem(ev, ev, "DOM Event", CompletionItem.Type.VALUE, 0);
                ci.setReplaceLength(ctx.word.length());
                eventItems.add(ci);
            }
            return fuzzyFilter(eventItems, ctx.word);
        }

        // 5. DOM getElementById ID string completions
        if (ctx.type == JsContextScanner.ContextType.GET_ELEMENT_BY_ID) {
            List<CompletionItem> ids = collectDomIdCandidates();
            List<CompletionItem> filtered = fuzzyFilter(ids, ctx.word);
            List<CompletionItem> out = new ArrayList<>(filtered.size());
            for (CompletionItem ci : filtered) {
                String label = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
                String insert = ci.getEffectiveInsertText().startsWith("#") ? ci.getEffectiveInsertText().substring(1) : ci.getEffectiveInsertText();
                CompletionItem copy = new CompletionItem(label, insert, ci.getDetail() != null ? ci.getDetail() : "HTML ID", ci.getType(), ci.getCursorOffset());
                copy.setReplaceLength(ctx.word.length());
                out.add(copy);
            }
            return out;
        }

        // DOM getElementsByClassName and classList string completions
        if (ctx.type == JsContextScanner.ContextType.DOM_CLASS_NAME) {
            List<CompletionItem> classes = collectDomClassCandidates();
            List<CompletionItem> filtered = fuzzyFilter(classes, ctx.word);
            List<CompletionItem> out = new ArrayList<>(filtered.size());
            for (CompletionItem ci : filtered) {
                String label = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
                String insert = ci.getEffectiveInsertText().startsWith(".") ? ci.getEffectiveInsertText().substring(1) : ci.getEffectiveInsertText();
                CompletionItem copy = new CompletionItem(label, insert, ci.getDetail() != null ? ci.getDetail() : "CSS Class", ci.getType(), ci.getCursorOffset());
                copy.setReplaceLength(ctx.word.length());
                out.add(copy);
            }
            return out;
        }

        // 6. DOM querySelector / querySelectorAll CSS selector string completions
        if (ctx.type == JsContextScanner.ContextType.DOM_SELECTOR) {
            String token = ctx.word.substring(findSelectorTokenStart(ctx.word));
            List<CompletionItem> candidates = getCompletionItems(token);
            List<CompletionItem> filtered = fuzzyFilter(candidates, token);
            List<CompletionItem> out = new ArrayList<>(filtered.size());
            for (CompletionItem ci : filtered) {
                CompletionItem copy = new CompletionItem(ci);
                copy.setReplaceLength(token.length());
                out.add(copy);
            }
            return out;
        }

        // 7. Dot-member access completions (strictly isolated to object members)
        if (ctx.type == JsContextScanner.ContextType.DOT_MEMBER) {
            List<CompletionItem> members = getMemberCompletions(fullText, ctx.dotOffset, ctx.word, ctx.receiverExpression);
            return members != null ? members : Collections.emptyList();
        }

        // 8. Inside an object literal (after { or ,), suggest known property keys
        List<CompletionItem> objKeys = getObjectLiteralSuggestions(fullText, cursorPos, ctx.word);
        if (objKeys != null) return objKeys;

        if (ctx.word.isEmpty()) {
            if (cursorPos > 0 && fullText.charAt(cursorPos - 1) == '(') {
                return Collections.emptyList();
            }
        }

        String word = ctx.word;

        // Strict guard: if preceding non-whitespace token is a member dot, suppress general scope/keywords
        int checkDot = cursorPos - word.length() - 1;
        checkDot = skipWhitespaceAndCommentsBack(fullText, checkDot);
        if (checkDot >= 0 && fullText.charAt(checkDot) == '.' && !(checkDot >= 2 && fullText.charAt(checkDot - 1) == '.' && fullText.charAt(checkDot - 2) == '.')) {
            List<CompletionItem> members = getMemberCompletions(fullText, checkDot, word, null);
            return members != null ? members : Collections.emptyList();
        }

        // 9. Lexical scope symbols, globals, and keyword completions
        List<CompletionItem> staticItems = JsStaticCompletionDispatcher.buildCompletions();
        List<CompletionItem> baseKeywords = !builtinItems.isEmpty() ? builtinItems : (staticItems != null && !staticItems.isEmpty() ? staticItems : Collections.emptyList());
        List<CompletionItem> filteredKeywords = JsStaticCompletionDispatcher.filterStructural(baseKeywords, fullText, cursorPos);

        List<CompletionItem> all = new ArrayList<>();
        Set<String> added = new HashSet<>();
        for (CompletionItem item : filteredKeywords) {
            if (item.getType() == CompletionItem.Type.SNIPPET) {
                item.setProximityBoost(40); // Tier 5: Template snippets
            } else {
                item.setProximityBoost(70); // Tier 4: Standard keywords and builtins
            }
            all.add(item);
            added.add(item.getLabel());
        }

        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        List<CompletionItem> cachedGenericSymbols = analysis.getGenericSymbols();
        Map<String, CompletionItem> bufferDeclarations = analysis.getBufferDeclarations();
        boolean isHtmlContext = (requestContext != null && requestContext.getScopedHtmlSymbols() != null)
                || !analysis.getScopedHtmlSymbols().isEmpty();
        List<CompletionItem> scopedHtmlSymbols = !analysis.getScopedHtmlSymbols().isEmpty() ? analysis.getScopedHtmlSymbols() : null;
        List<CompletionItem> scopedHtmlIds = !analysis.getScopedHtmlIds().isEmpty() ? analysis.getScopedHtmlIds() : null;

        if (cachedTree != null && cachedScopeTree != null) {
            int currentScope = cachedScopeTree.findScopeAt(cursorPos, cachedTree);
            for (String name : cachedScopeTree.symbols.keySet()) {
                int[] resolved = cachedScopeTree.lookupSymbol(name, currentScope);
                if (resolved != null) {
                    if (added.contains(name)) {
                        boolean shadowedStatic = false;
                        for (int idx = all.size() - 1; idx >= 0; idx--) {
                            CompletionItem existing = all.get(idx);
                            if (existing != null && name.equals(existing.getLabel())
                                    && existing.getType() != CompletionItem.Type.KEYWORD) {
                                all.remove(idx);
                                shadowedStatic = true;
                            }
                        }
                        if (!shadowedStatic && !isContextualIdentifierName(name)) {
                            continue;
                        }
                        if (!shadowedStatic) {
                            for (int idx = all.size() - 1; idx >= 0; idx--) {
                                CompletionItem existing = all.get(idx);
                                if (existing != null && name.equals(existing.getLabel())) {
                                    all.remove(idx);
                                }
                            }
                        }
                    }
                    added.add(name);
                    int scopeId = resolved[0];
                    int nodeId = resolved[1];
                    int kind = resolved[2];
                    CompletionItem.Type type = mapKindToCompletionType(kind);
                    CompletionItem item = new CompletionItem(name, name, getDetailForKind(kind), type, 0);

                    if (nodeId > 0 && nodeId < cachedTree.nodeCount && fullText != null) {
                        int declOffset = cachedTree.nodeStart[nodeId];
                        if (cachedTree.nodeParent[nodeId] > 0 && cachedTree.nodeType[cachedTree.nodeParent[nodeId]] == JsSyntaxTree.N_EXPORT) {
                            declOffset = cachedTree.nodeStart[cachedTree.nodeParent[nodeId]];
                        }
                        DocCommentParser.DocCommentInfo docInfo = null;
                        if (currentFile != null && NativeTreeSitterBridge.isAvailable()) {
                            try (CstLease lease = LanguageServiceFacade.getInstance()
                                    .acquireLatestCstLease(currentFile.getAbsolutePath())) {
                                if (lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L) {
                                    TreeSitterCursor cursor = TreeSitterCursor.fromLease(lease);
                                    if (cursor.isValid()) {
                                        String comment = cursor.getPrecedingComment(declOffset);
                                        if (comment != null && !comment.isEmpty()) {
                                            docInfo = DocCommentParser.parse(comment);
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (docInfo == null || docInfo.isEmpty()) {
                            docInfo = DocCommentParser.extractDoc(fullText, declOffset);
                        }
                        if (docInfo != null && !docInfo.isEmpty()) {
                            item.setDocumentation(docInfo.toMarkdown(item.getLabel(), "javascript"));
                        }
                    }
                    if (scopeId == currentScope && currentScope > 0) {
                        item.setProximityBoost(140); // Tier 1: Innermost local scope variables & parameters
                    } else if (scopeId > 0) {
                        item.setProximityBoost(130); // Enclosing function/block scope
                    } else {
                        item.setProximityBoost(120); // Tier 2: Same-file top-level declarations
                    }
                    all.add(item);
                }
            }
        }

        for (CompletionItem item : cachedGenericSymbols) {
            if (added.add(item.getLabel())) {
                if ("Word".equals(item.getDetail())) {
                    item.setProximityBoost(10); // Low rank for raw text fallback words
                } else {
                    item.setProximityBoost(120); // Tier 2: Same-file top-level declarations & imports
                }
                all.add(item);
            }
        }

        for (Map.Entry<String, CompletionItem> entry : bufferDeclarations.entrySet()) {
            String name = entry.getKey();
            if (cachedScopeTree != null) {
                int currentScope = cachedScopeTree.findScopeAt(cursorPos, cachedTree);
                if (cachedScopeTree.lookupSymbol(name, currentScope) == null) {
                    continue;
                }
            }
            if (added.add(name)) {
                CompletionItem item = new CompletionItem(entry.getValue());
                item.setProximityBoost(135); // Real-time local buffer declaration
                all.add(item);
            }
        }

        if (scopedHtmlSymbols != null) {
            for (CompletionItem item : scopedHtmlSymbols) {
                if (added.add(item.getLabel())) {
                    item.setProximityBoost(100); // Tier 3: HTML linked/embedded globals
                    all.add(item);
                } else {
                    for (CompletionItem existing : all) {
                        if (item.getLabel().equals(existing.getLabel())) {
                            String d = existing.getDetail();
                            String o = item.getDetail();
                            if (d != null && o != null && !d.contains(o)) {
                                existing.setDetail(d + ", " + o);
                            }
                            break;
                        }
                    }
                }
            }
        }

        if (scopedHtmlIds != null) {
            for (CompletionItem item : scopedHtmlIds) {
                if (added.add(item.getLabel())) {
                    CompletionItem copy = new CompletionItem(item.getLabel(), item.getEffectiveInsertText(), "HTML Element #" + item.getLabel(), CompletionItem.Type.VALUE, 0);
                    copy.setProximityBoost(95);
                    all.add(copy);
                }
            }
        }

        WorkspaceIndexService indexService = WorkspaceIndexService.getInstance();
        boolean isClassicScript = isClassicScriptMode() || indexService.isClassicScriptFile(currentFile);
        boolean isExplicitModule = !isClassicScript && indexService.isExplicitModuleScriptFile(currentFile);

        String currentRelPath = null;
        String projectRootStr = null;
        if (!isHtmlContext && (scopedHtmlSymbols == null || !isClassicScript)) {
            projectRootStr = indexService.getProjectRoot();
            if (currentFile != null) {
                File root = ProjectRepository.findProjectRoot(currentFile);
                if (root == null && projectRootStr != null && !projectRootStr.isEmpty()) {
                    root = new File(projectRootStr);
                }
                if (root != null) {
                    currentRelPath = normalizeRelPath(SegmentedSymbolStore.getRelativePath(root, currentFile));
                    projectRootStr = root.getAbsolutePath();
                }
            }
        }

        // Sibling classic-script workspace globals (top-level function/var/let/const/class) at Tier 3, no ES6 import edits
        if (!isHtmlContext && scopedHtmlSymbols == null && !"typescript".equals(langId) && !isExplicitModule) {
            List<IndexSymbolEntry> globalEntries = indexService.queryPrefix(SymbolKey.PREFIX_JS_GLOBAL, 500);
            if (globalEntries != null && !globalEntries.isEmpty()) {
                for (IndexSymbolEntry entry : globalEntries) {
                    if (entry == null) continue;
                    String symName = entry.getName();
                    if (symName == null || symName.isEmpty() || added.contains(symName)) continue;

                    String normRelPath = normalizeRelPath(SymbolKey.extractPath(entry.getKey()));
                    if (!normRelPath.isEmpty()) {
                        String lowerRel = normRelPath.toLowerCase(Locale.ROOT);
                        if (lowerRel.endsWith(".mjs") || lowerRel.endsWith(".ts") || lowerRel.endsWith(".tsx")) {
                            continue;
                        }
                        if (isSameAsCurrentFile(normRelPath, currentRelPath, projectRootStr)) {
                            continue;
                        }
                        if (projectRootStr != null && indexService.isExplicitModuleScriptFile(new File(projectRootStr, normRelPath))) {
                            continue;
                        }
                    }

                    if (!added.add(symName)) continue;
                    CompletionItem globalItem = entry.toCompletionItem(null);
                    if (!normRelPath.isEmpty()) {
                        String baseDetail = globalItem.getDetail();
                        String origin = new File(normRelPath).getName();
                        globalItem.setDetail((baseDetail != null && !baseDetail.isEmpty()) ? baseDetail + " · " + origin : origin);
                    }
                    globalItem.setAutoImportPath(null);
                    globalItem.setProximityBoost(100); // Tier 3: Workspace classic-script globals
                    all.add(globalItem);
                }
            }
        }

        // Auto-import suggestions from workspace binary index for typed identifiers (never in classic <script> buffers)
        if (!isClassicScript && word != null && word.length() >= 2) {
            String lowerWord = word.toLowerCase(Locale.ROOT);
            List<IndexSymbolEntry> symEntries = new ArrayList<>();
            List<IndexSymbolEntry> expEntries = indexService.queryPrefix(SymbolKey.PREFIX_JS_EXPORT_SCOPED + lowerWord, 20);
            if (expEntries != null && !expEntries.isEmpty()) {
                symEntries.addAll(expEntries);
            }
            List<IndexSymbolEntry> symList = indexService.queryPrefix(SymbolKey.PREFIX_JS_SYMBOL + lowerWord, 20);
            if (symList != null && !symList.isEmpty()) {
                symEntries.addAll(symList);
            }
            if (!symEntries.isEmpty()) {
                Set<String> seenAutoImport = new HashSet<>();
                for (IndexSymbolEntry entry : symEntries) {
                    if (entry.getKind() != IndexSymbolEntry.KIND_JS_EXPORT
                            && (entry.getFlags() & IndexSymbolEntry.FLAG_EXPORTED) == 0) {
                        continue;
                    }
                    String symName = entry.getName();
                    if (symName == null || symName.isEmpty()) continue;
                    if (added.contains(symName)) continue;

                    String symKey = entry.getKey();
                    String relPath = SymbolKey.extractPath(symKey);
                    if (relPath == null || relPath.isEmpty()) {
                        int hash = symKey != null ? symKey.indexOf('#') : -1;
                        if (hash >= 0 && hash + 1 < symKey.length()) {
                            relPath = symKey.substring(hash + 1);
                        }
                    }

                    String normRelPath = normalizeRelPath(relPath);
                    if (normRelPath.isEmpty()) continue;
                    if (isSameAsCurrentFile(normRelPath, currentRelPath, projectRootStr)) {
                        continue;
                    }

                    if (!seenAutoImport.add(symName.toLowerCase(Locale.ROOT) + "#" + normRelPath.toLowerCase(Locale.ROOT))) {
                        continue;
                    }

                    String importSpecifier = AutoImportHelper.computeRelativeImportSpecifier(
                            currentFile, normRelPath, projectRootStr);

                    CompletionItem autoItem = new CompletionItem(
                            symName,
                            symName,
                            "Auto-import from " + normRelPath,
                            CompletionItem.Type.FUNCTION,
                            0
                    );
                    autoItem.setAutoImportPath(importSpecifier);
                    autoItem.setProximityBoost(40); // Tier 5: Cross-file auto-imports
                    if (entry.getDocSummary() != null && !entry.getDocSummary().isEmpty()) {
                        autoItem.setDocumentation(entry.getDocSummary());
                    }
                    all.add(autoItem);
                }
            }
        }

        List<CompletionItem> res = fuzzyFilter(all, word);
        List<CompletionItem> out = new ArrayList<>(res.size());
        int replaceLen = word != null ? word.length() : 0;
        for (CompletionItem ci : res) {
            CompletionItem copy = new CompletionItem(ci);
            copy.setReplaceLength(replaceLen);
            out.add(copy);
        }
        return out;
    }

    private static String normalizeRelPath(@Nullable String path) {
        if (path == null || path.isEmpty()) return "";
        String norm = path.replace('\\', '/');
        while (norm.startsWith("./")) {
            norm = norm.substring(2);
        }
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        return norm;
    }

    private boolean isSameAsCurrentFile(String normRelPath, @Nullable String currentRelPath, @Nullable String projectRootStr) {
        if (currentFile != null) {
            String currentName = currentFile.getName();
            if ((normRelPath.equalsIgnoreCase(currentName) || normRelPath.endsWith("/" + currentName))
                    && currentRelPath == null) {
                return true;
            }
            try {
                String targetAbs = projectRootStr != null
                        ? new File(projectRootStr, normRelPath).getCanonicalPath()
                        : new File(normRelPath).getCanonicalPath();
                if (targetAbs.equalsIgnoreCase(currentFile.getCanonicalPath())) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return currentRelPath != null && currentRelPath.equalsIgnoreCase(normRelPath);
    }

    private CompletionItem.Type mapKindToCompletionType(int kind) {
        switch (kind) {
            case JsSyntaxTree.N_CLASS_DECL:
                return CompletionItem.Type.KEYWORD;
            case JsSyntaxTree.N_FUNC_DECL:
            case JsSyntaxTree.N_ARROW_FUNC:
            case JsSyntaxTree.N_METHOD:
                return CompletionItem.Type.FUNCTION;
            default:
                return CompletionItem.Type.VALUE;
        }
    }

    private String getDetailForKind(int kind) {
        switch (kind) {
            case JsSyntaxTree.N_CLASS_DECL:
                return "Class";
            case JsSyntaxTree.N_FUNC_DECL:
            case JsSyntaxTree.N_ARROW_FUNC:
            case JsSyntaxTree.N_METHOD:
                return "Function";
            case JsSyntaxTree.N_PARAM:
                return "Parameter";
            default:
                return "Variable";
        }
    }

    private List<CompletionItem> collectDomIdCandidates() {
        // Keep active HTML buffer isolation intact when HtmlAutoCompleteEngine scopes IDs explicitly.
        List<CompletionItem> scoped = getCurrentAnalysis().getScopedHtmlIds();
        if (scoped != null && !scoped.isEmpty()) {
            return scoped;
        }
        List<CompletionItem> fallback = getScopedHtmlIdsFallback();
        if (fallback != null && !fallback.isEmpty()) {
            return fallback;
        }
        Map<String, CompletionItem> byCleanName = new LinkedHashMap<>();
        List<IndexSymbolEntry> liveIds = WorkspaceIndexService.getInstance().queryPrefix("html:id:");
        if (liveIds != null) {
            for (IndexSymbolEntry entry : liveIds) {
                if (entry == null) continue;
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                String clean = name.startsWith("#") ? name.substring(1) : name;
                if (!clean.isEmpty()) {
                    byCleanName.putIfAbsent(clean, entry.toCompletionItem(null));
                }
            }
        }
        for (CompletionItem ci : ProjectSymbolIndex.getInstance().getHtmlIdItems()) {
            String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) {
                byCleanName.putIfAbsent(clean, ci);
            }
        }
        for (CompletionItem ci : ProjectSymbolIndex.getInstance().getCssIdItems()) {
            String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) {
                byCleanName.putIfAbsent(clean, ci);
            }
        }
        return new ArrayList<>(byCleanName.values());
    }

    private List<CompletionItem> collectDomClassCandidates() {
        List<CompletionItem> scoped = getCurrentAnalysis().getScopedHtmlClasses();
        if (scoped != null && !scoped.isEmpty()) {
            return scoped;
        }
        List<CompletionItem> fallback = getScopedHtmlClassesFallback();
        if (fallback != null && !fallback.isEmpty()) {
            return fallback;
        }
        Map<String, CompletionItem> byCleanName = new LinkedHashMap<>();
        List<IndexSymbolEntry> liveClasses = WorkspaceIndexService.getInstance().queryPrefix("css:class:");
        if (liveClasses != null) {
            for (IndexSymbolEntry entry : liveClasses) {
                if (entry == null) continue;
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                String clean = name.startsWith(".") ? name.substring(1) : name;
                if (!clean.isEmpty()) {
                    byCleanName.putIfAbsent(clean, entry.toCompletionItem(null));
                }
            }
        }
        for (CompletionItem ci : ProjectSymbolIndex.getInstance().getCssClassItems()) {
            String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) {
                byCleanName.putIfAbsent(clean, ci);
            }
        }
        for (CompletionItem ci : ProjectSymbolIndex.getInstance().getHtmlClassItems()) {
            String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) {
                byCleanName.putIfAbsent(clean, ci);
            }
        }
        return new ArrayList<>(byCleanName.values());
    }

    private static int findSelectorTokenStart(String text) {
        if (text == null || text.isEmpty()) return 0;
        for (int i = text.length() - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t' || c == '>' || c == '+' || c == '~' || c == ',') {
                return i + 1;
            }
            if (c == '.' || c == '#') {
                return i;
            }
        }
        return 0;
    }

    @NonNull
    private List<CompletionItem> getCompletionItems(String typedQuery) {
        List<CompletionItem> results = new ArrayList<>();
        String query = typedQuery != null ? typedQuery : "";
        int repLen = query.length();

        // 1. If prefix starts with '#', suggest only HTML/CSS IDs with '#' prefix
        if (query.startsWith("#")) {
            List<CompletionItem> ids = collectDomIdCandidates();
            Set<String> seenIds = new HashSet<>();
            for (CompletionItem ci : ids) {
                String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
                if (clean.isEmpty() || !seenIds.add(clean)) continue;
                CompletionItem item = new CompletionItem("#" + clean, "#" + clean, ci.getDetail() != null ? ci.getDetail() : "HTML ID", ci.getType(), ci.getCursorOffset());
                item.setReplaceLength(repLen);
                results.add(item);
            }
            return results;
        }

        // 2. If prefix starts with '.', suggest only CSS/HTML classes with '.' prefix
        if (query.startsWith(".")) {
            List<CompletionItem> classes = collectDomClassCandidates();
            Set<String> seenClasses = new HashSet<>();
            for (CompletionItem ci : classes) {
                String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
                if (clean.isEmpty() || !seenClasses.add(clean)) continue;
                CompletionItem item = new CompletionItem("." + clean, "." + clean, ci.getDetail() != null ? ci.getDetail() : "CSS Class", ci.getType(), ci.getCursorOffset());
                item.setReplaceLength(repLen);
                results.add(item);
            }
            return results;
        }

        // 3. Otherwise (empty or tag prefix): suggest HTML tags, IDs with '#' prefix, and classes with '.' prefix
        StaticCompletionItem[] tags = StaticCompletionLoader.getHtmlTags();
        if (tags != null) {
            for (StaticCompletionItem tag : tags) {
                CompletionItem tagItem = new CompletionItem(tag.label, tag.label, "HTML Element", CompletionItem.Type.TAG, 0);
                tagItem.setReplaceLength(repLen);
                tagItem.setProximityBoost(60);
                results.add(tagItem);
            }
        }

        List<CompletionItem> ids = collectDomIdCandidates();
        Set<String> seenIds = new HashSet<>();
        for (CompletionItem ci : ids) {
            String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
            if (clean.isEmpty() || !seenIds.add(clean)) continue;
            CompletionItem item = new CompletionItem("#" + clean, "#" + clean, ci.getDetail() != null ? ci.getDetail() : "HTML ID", ci.getType(), ci.getCursorOffset());
            item.setReplaceLength(repLen);
            item.setProximityBoost(70);
            results.add(item);
        }

        List<CompletionItem> classes = collectDomClassCandidates();
        Set<String> seenClasses = new HashSet<>();
        for (CompletionItem ci : classes) {
            String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
            if (clean.isEmpty() || !seenClasses.add(clean)) continue;
            CompletionItem item = new CompletionItem("." + clean, "." + clean, ci.getDetail() != null ? ci.getDetail() : "CSS Class", ci.getType(), ci.getCursorOffset());
            item.setReplaceLength(repLen);
            item.setProximityBoost(70);
            results.add(item);
        }

        return results;
    }

    /**
     * Detects if cursor is in an object literal key position and suggests known keys.
     * Returns null if not in object literal context, empty list if in context but no suggestions.
     *
     * <p>Detects these patterns:
     * <ul>
     *   <li>{@code { | }} — after opening brace</li>
     *   <li>{@code { key: value, | }} — after comma in object</li>
     *   <li>Destructuring: {@code const { | } = obj}</li>
     * </ul>
     */
    private List<CompletionItem> getObjectLiteralSuggestions(String fullText, int cursorPos, String word) {
        if (isInsideTemplateExpression(fullText, cursorPos)) {
            return null;
        }
        // Find the character that precedes the current word (skip whitespace)
        int i = cursorPos - word.length() - 1;
        while (i >= 0 && Character.isWhitespace(fullText.charAt(i))) i--;
        if (i < 0) return null;

        char preceding = fullText.charAt(i);
        // Object key position indicators: after { or after ,
        if (preceding != '{' && preceding != ',') return null;

        // Ensure we are genuinely inside an object literal {...} and not in function call arguments (...), array [...], etc.
        if (!isInsideObjectLiteral(fullText, cursorPos - word.length())) {
            return null;
        }

        // Exclude class bodies, switch statements, and block-level code scopes
        JsSyntaxTree cachedTree = getCurrentAnalysis().getSyntaxTree();
        if (cachedTree != null && cachedTree.nodesByOffset != null && cachedTree.nodeCount > 1) {
            int deepest = 0;
            int minLen = Integer.MAX_VALUE;
            int n = cachedTree.nodeCount - 1;
            int low = 1, high = n;
            int searchIdx = n;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                int midNode = cachedTree.nodesByOffset[mid];
                if (midNode > 0 && midNode < cachedTree.nodeCount && cachedTree.nodeStart[midNode] <= cursorPos) {
                    searchIdx = mid;
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            for (int j = searchIdx; j >= 1; j--) {
                int node = cachedTree.nodesByOffset[j];
                if (node > 0 && node < cachedTree.nodeCount && cursorPos >= cachedTree.nodeStart[node] && cursorPos <= cachedTree.nodeEnd[node]) {
                    int len = cachedTree.nodeEnd[node] - cachedTree.nodeStart[node];
                    if (len < minLen) {
                        minLen = len;
                        deepest = node;
                    }
                }
            }
            if (deepest > 0) {
                int dType = cachedTree.nodeType[deepest];
                if (dType == JsSyntaxTree.N_CLASS_DECL || dType == JsSyntaxTree.N_INTERFACE ||
                        dType == JsSyntaxTree.N_SWITCH_STMT || dType == JsSyntaxTree.N_ENUM ||
                        dType == JsSyntaxTree.N_CASE_CLAUSE || dType == JsSyntaxTree.N_BLOCK) {
                    return null;
                }
            }
        }

        if (preceding == '{') {
            int j = i - 1;
            while (j >= 0 && Character.isWhitespace(fullText.charAt(j))) j--;
            if (j >= 0) {
                char beforeBrace = fullText.charAt(j);
                if (beforeBrace == ')' || beforeBrace == '>' || beforeBrace == '$' || beforeBrace == ']')
                    return null;
                int wEnd = j + 1;
                int wStart = j;
                while (wStart >= 0 && Character.isLetterOrDigit(fullText.charAt(wStart))) wStart--;
                String kwBefore = fullText.substring(wStart + 1, wEnd);
                if ("else".equals(kwBefore) || "try".equals(kwBefore) || "catch".equals(kwBefore)
                        || "finally".equals(kwBefore) || "do".equals(kwBefore) || "switch".equals(kwBefore)
                        || "class".equals(kwBefore) || "interface".equals(kwBefore) || "enum".equals(kwBefore)
                        || "function".equals(kwBefore) || "static".equals(kwBefore)) {
                    return null;
                }
            }
        }

        // We're likely in an object literal — gather keys from same object and similar objects

        // Collect keys already used in this object (to avoid re-suggesting them)
        java.util.Set<String> usedKeys = new java.util.HashSet<>();
        int braceStart = findMatchingBrace(fullText, cursorPos);
        if (braceStart >= 0) {
            String objContent = fullText.substring(braceStart + 1, cursorPos);
            for (String part : objContent.split(",")) {
                int colon = part.indexOf(':');
                String k = colon != -1 ? part.substring(0, colon).trim() : part.trim();
                if (!k.isEmpty()) usedKeys.add(k);
            }
        }

        List<CompletionItem> items = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>(usedKeys);

        if (cachedTree != null) {
            for (String[] shape : cachedTree.shapeTable.values()) {
                if (shape != null) {
                    for (String key : shape) {
                        if (key != null && key.length() > 1 && seen.add(key)) {
                            CompletionItem ci = new CompletionItem(key, key, "Object key", CompletionItem.Type.VALUE, 0);
                            ci.setReplaceLength(word.length());
                            items.add(ci);
                        }
                    }
                }
            }
            for (int node = 1; node < cachedTree.nodeCount; node++) {
                if (cachedTree.nodeType[node] == JsSyntaxTree.N_PROPERTY) {
                    String key = cachedTree.nodeName[node];
                    if (key != null && key.length() > 1 && seen.add(key)) {
                        CompletionItem ci = new CompletionItem(key, key, "Object key", CompletionItem.Type.VALUE, 0);
                        ci.setReplaceLength(word.length());
                        items.add(ci);
                    }
                }
            }
        }

        if (items.isEmpty()) return null; // Not enough context to suggest
        return fuzzyFilter(items, word);
    }

    private static boolean isInsideObjectLiteral(String text, int pos) {
        if (text == null || pos <= 0 || pos > text.length()) return false;
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        int limit = Math.max(0, pos - 4000);

        for (int i = pos - 1; i >= limit; i--) {
            char c = text.charAt(i);

            // Skip strings backwards
            if (c == '"' || c == '\'' || c == '`') {
                char quote = c;
                i--;
                while (i >= limit) {
                    if (text.charAt(i) == quote) {
                        int slashes = 0;
                        for (int j = i - 1; j >= limit && text.charAt(j) == '\\'; j--) {
                            slashes++;
                        }
                        if ((slashes & 1) == 0) {
                            break;
                        }
                    }
                    i--;
                }
                continue;
            }

            // Skip block comment backwards
            if (c == '/' && i > limit && text.charAt(i - 1) == '*') {
                i -= 2;
                while (i > limit && !(text.charAt(i) == '*' && text.charAt(i - 1) == '/')) {
                    i--;
                }
                if (i > limit) i--;
                continue;
            }

            // Check delimiters
            if (c == ')') {
                parenDepth++;
            } else if (c == '(') {
                if (parenDepth > 0) {
                    parenDepth--;
                } else {
                    // Innermost unclosed delimiter is '(', meaning cursor is in function arguments or parentheses
                    return false;
                }
            } else if (c == ']') {
                bracketDepth++;
            } else if (c == '[') {
                if (bracketDepth > 0) {
                    bracketDepth--;
                } else {
                    // Innermost unclosed delimiter is '[', meaning cursor is in an array literal or indexer
                    return false;
                }
            } else if (c == '}') {
                braceDepth++;
            } else if (c == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                } else {
                    // Innermost unclosed delimiter is '{'. Check whether this brace opens an object literal or a statement block
                    int j = i - 1;
                    while (j >= limit && Character.isWhitespace(text.charAt(j))) j--;
                    if (j < 0) return true;
                    char beforeBrace = text.charAt(j);
                    // Preceding ')' means if(...){, for(...){, while(...){, function(...){, catch(...){ - NOT object literal
                    if (beforeBrace == ')' || beforeBrace == '>' || beforeBrace == ';') {
                        return false;
                    }
                    int wEnd = j + 1;
                    int wStart = j;
                    while (wStart >= limit && Character.isJavaIdentifierPart(text.charAt(wStart))) wStart--;
                    String kwBefore = text.substring(wStart + 1, wEnd);
                    if ("else".equals(kwBefore) || "try".equals(kwBefore) || "catch".equals(kwBefore)
                            || "finally".equals(kwBefore) || "do".equals(kwBefore) || "switch".equals(kwBefore)
                            || "class".equals(kwBefore) || "interface".equals(kwBefore) || "enum".equals(kwBefore)
                            || "function".equals(kwBefore) || "static".equals(kwBefore)) {
                        return false;
                    }
                    return true;
                }
            } else if (c == ';') {
                if (braceDepth == 0 && parenDepth == 0 && bracketDepth == 0) {
                    return false;
                }
            }
        }
        return false;
    }

    private boolean isInsideTemplateExpression(String text, int cursorPos) {
        if (text == null || cursorPos <= 0) return false;
        int braceDepth = 0;
        int limit = Math.max(0, cursorPos - 4000);
        for (int i = cursorPos - 1; i >= limit; i--) {
            char c = text.charAt(i);
            if (c == '}') {
                braceDepth++;
            } else if (c == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                } else if (i > 0 && text.charAt(i - 1) == '$') {
                    return true;
                }
            } else if (c == '`') {
                int slashes = 0;
                for (int j = i - 1; j >= 0 && text.charAt(j) == '\\'; j--) slashes++;
                if (slashes % 2 == 0 && braceDepth == 0) {
                    return false;
                }
            }
        }
        return false;
    }

    /**
     * Finds the position of the opening { for the object literal we're currently in.
     */
    private int findMatchingBrace(String text, int cursorPos) {
        int depth = 0;
        com.cocode.vcode.ide.core.diagnostic.util.TokenStream tokens = getCurrentAnalysis().getTokens();
        for (int i = cursorPos - 1; i >= 0; i--) {
            if (tokens != null && i < tokens.length) {
                byte t = tokens.types[i];
                if (t == com.cocode.vcode.ide.core.diagnostic.util.TokenStream.TK_STRING ||
                        t == com.cocode.vcode.ide.core.diagnostic.util.TokenStream.TK_COMMENT ||
                        t == com.cocode.vcode.ide.core.diagnostic.util.TokenStream.TK_TEMPLATE) {
                    int tokStart = tokens.tokenStart[i];
                    if (tokStart >= 0 && tokStart <= i) {
                        i = tokStart;
                        continue;
                    }
                }
            }
            char c = text.charAt(i);
            if (c == '}') depth++;
            else if (c == '{') {
                if (depth == 0) return i;
                depth--;
            }
        }
        return -1;
    }

    // Import / require path completion
    protected List<CompletionItem> getImportExportSuggestions(String fullText, int cursorPos, String word) {
        if (fullText == null || cursorPos <= 0 || cursorPos > fullText.length()) return null;

        // Check if preceding is `as ` (alias)
        int beforeWord = cursorPos - word.length() - 1;
        while (beforeWord >= 0 && Character.isWhitespace(fullText.charAt(beforeWord))) beforeWord--;
        if (beforeWord >= 1 && fullText.charAt(beforeWord) == 's' && fullText.charAt(beforeWord - 1) == 'a') {
            int beforeAs = beforeWord - 2;
            if (beforeAs < 0 || Character.isWhitespace(fullText.charAt(beforeAs))) {
                return new ArrayList<>(); // user is typing alias
            }
        }

        // Lexical scan backwards to find if we are inside `import { ... }`
        int braceOpen = -1;
        int depth = 0;
        for (int i = cursorPos - 1; i >= 0; i--) {
            char c = fullText.charAt(i);
            if (c == '}') {
                depth++;
            } else if (c == '{') {
                if (depth > 0) {
                    depth--;
                } else {
                    braceOpen = i;
                    break;
                }
            }
        }
        if (braceOpen < 0) return null;

        // Check if preceding non-whitespace before `{` is `import` (or `import type`)
        int p = braceOpen - 1;
        while (p >= 0 && Character.isWhitespace(fullText.charAt(p))) p--;
        if (p < 0) return null;
        int wordEnd = p + 1;
        while (p >= 0 && Character.isLetterOrDigit(fullText.charAt(p))) p--;
        String kw = fullText.substring(p + 1, wordEnd);
        if ("type".equals(kw)) {
            while (p >= 0 && Character.isWhitespace(fullText.charAt(p))) p--;
            if (p >= 0) {
                int wordEnd2 = p + 1;
                while (p >= 0 && Character.isLetterOrDigit(fullText.charAt(p))) p--;
                kw = fullText.substring(p + 1, wordEnd2);
            }
        }
        if (!"import".equals(kw)) return null;

        // We are inside `import { ... }`!
        // Scan forward to see if there is `} from 'path'`
        int braceClose = -1;
        depth = 0;
        for (int i = cursorPos; i < fullText.length(); i++) {
            char c = fullText.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                if (depth > 0) {
                    depth--;
                } else {
                    braceClose = i;
                    break;
                }
            }
        }

        String modulePath = null;
        if (braceClose != -1) {
            int q = braceClose + 1;
            while (q < fullText.length() && Character.isWhitespace(fullText.charAt(q))) q++;
            if (q + 4 <= fullText.length() && fullText.startsWith("from", q)) {
                q += 4;
                while (q < fullText.length() && Character.isWhitespace(fullText.charAt(q))) q++;
                if (q < fullText.length() && (fullText.charAt(q) == '\'' || fullText.charAt(q) == '"')) {
                    char quote = fullText.charAt(q);
                    int endQuote = fullText.indexOf(quote, q + 1);
                    if (endQuote != -1) {
                        modulePath = fullText.substring(q + 1, endQuote);
                    }
                }
            }
        }

        List<CompletionItem> exports;
        if (modulePath != null && !modulePath.isEmpty()) {
            exports = getExportsFromPath(modulePath);
        } else {
            exports = getExportsProjectWide(word);
        }
        if (exports == null || exports.isEmpty()) return new ArrayList<>();

        // Collect names already imported inside this import { ... } block
        int scanEnd = braceClose != -1 ? braceClose : cursorPos;
        String insideBlock = fullText.substring(braceOpen + 1, scanEnd);
        Set<String> used = new HashSet<>();
        for (String part : insideBlock.split(",")) {
            String clean = part.trim();
            if (clean.contains(" as ")) clean = clean.split("\\s+as\\s+")[0].trim();
            if (word != null && !word.isEmpty() && clean.equals(word)) continue;
            if (!clean.isEmpty()) used.add(clean);
        }

        List<CompletionItem> filtered = new ArrayList<>();
        int exportReplaceLen = word != null ? word.length() : 0;
        for (CompletionItem e : exports) {
            if (!used.contains(e.getEffectiveInsertText()) && !used.contains(e.getLabel())) {
                CompletionItem copy = new CompletionItem(e.getLabel(), e.getLabel(), e.getDetail(), e.getType(), 0, e.getSourceUri());
                copy.setReplaceLength(exportReplaceLen);
                filtered.add(copy);
            }
        }
        return fuzzyFilter(filtered, word);
    }

    /**
     * Resolve {@code path} against {@code currentFile} and return the
     * exports from the target file's parse result. {@code null} if
     * the path cannot be resolved or the target file is not yet
     * parsed.
     */
    private List<CompletionItem> getExportsFromPath(String path) {
        if (currentFile == null || path == null) return null;

        LspLocation loc = ModuleResolver.resolveModulePath(
                currentFile.getAbsolutePath(), path);
        if (loc != null && loc.uri != null) {
            java.io.File targetFile = new java.io.File(loc.uri);
            if (targetFile.exists()) {
                File root = ProjectRepository.findProjectRoot(targetFile);
                if (root == null && WorkspaceIndexService.getInstance().getProjectRoot() != null) {
                    root = new File(WorkspaceIndexService.getInstance().getProjectRoot());
                }
                if (root != null) {
                    String relPath = SegmentedSymbolStore.getRelativePath(root, targetFile).replace('\\', '/');
                    WorkspaceIndexService indexService = WorkspaceIndexService.getInstance();
                    List<IndexSymbolEntry> jsExports = indexService.queryPrefix("js:exp:" + relPath + "#", 100);
                    List<IndexSymbolEntry> tsTypes = indexService.queryPrefix("ts:typ:" + relPath + "#", 100);
                    if ((jsExports != null && !jsExports.isEmpty()) || (tsTypes != null && !tsTypes.isEmpty())) {
                        List<CompletionItem> items = new ArrayList<>();
                        Set<String> seen = new HashSet<>();
                        if (jsExports != null) {
                            for (IndexSymbolEntry entry : jsExports) {
                                String name = entry.getName();
                                if (name != null && !name.isEmpty() && seen.add(name)) {
                                    CompletionItem expItem = new CompletionItem(name, name, "Export", CompletionItem.Type.FUNCTION, 0, loc.uri);
                                    if (entry.getDocSummary() != null && !entry.getDocSummary().isEmpty()) {
                                        expItem.setDocumentation(entry.getDocSummary());
                                    }
                                    items.add(expItem);
                                }
                            }
                        }
                        if (tsTypes != null) {
                            for (IndexSymbolEntry entry : tsTypes) {
                                String name = entry.getName();
                                if (name != null && !name.isEmpty() && seen.add(name)) {
                                    CompletionItem typItem = new CompletionItem(name, name, "Type", CompletionItem.Type.KEYWORD, 0, loc.uri);
                                    if (entry.getDocSummary() != null && !entry.getDocSummary().isEmpty()) {
                                        typItem.setDocumentation(entry.getDocSummary());
                                    }
                                    items.add(typItem);
                                }
                            }
                        }
                        return items;
                    }
                }
            }
        }

        List<CompletionItem> depExports = ProjectSymbolIndex.getInstance().getExportsForPath(currentFile, path);
        if (depExports != null && !depExports.isEmpty()) {
            return cleanImportSpecifierItems(depExports);
        }
        List<CompletionItem> depMembers = ProjectSymbolIndex.getInstance().getDependencyMembers(currentFile, path);
        if (depMembers != null && !depMembers.isEmpty()) {
            return cleanImportSpecifierItems(depMembers);
        }
        if (loc == null || loc.uri == null) return null;
        java.io.File targetFile = new java.io.File(loc.uri);
        if (!targetFile.exists()) return null;

        com.cocode.vcode.ide.core.language.js.ParseResult parseResult =
                com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().getParseResult(loc.uri);
        if (parseResult == null) {
            try {
                String content = com.cocode.vcode.ide.utils.FileUtils.readFile(targetFile);
                if (content != null) {
                    com.cocode.vcode.ide.core.diagnostic.util.TokenStream tokens = com.cocode.vcode.ide.core.language.js.JsLexer.tokenize(content);
                    com.cocode.vcode.ide.core.language.js.JsSyntaxTree tree = com.cocode.vcode.ide.core.language.js.JsParser.parseTopLevel(content, tokens);
                    parseResult = new com.cocode.vcode.ide.core.language.js.ParseResult(targetFile, content, tokens, tree, null, com.cocode.vcode.ide.core.language.js.ParseResult.MODE_FULL);
                    com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().updateParseResult(loc.uri, parseResult);
                }
            } catch (Exception ignored) {
            }
        }
        if (parseResult == null || parseResult.tree == null) return null;

        List<CompletionItem> exports = new ArrayList<>();
        com.cocode.vcode.ide.core.language.js.JsExportTable exportTable =
                com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().getExportTable(loc.uri);
        if (exportTable == null && parseResult.tree != null) {
            exportTable = com.cocode.vcode.ide.core.language.js.JsExportTable.build(parseResult.tree, loc.uri);
        }
        if (exportTable != null && exportTable.count > 0) {
            for (int i = 0; i < exportTable.count; i++) {
                String name = exportTable.exportName[i];
                if (name != null && !name.isEmpty()) {
                    exports.add(new CompletionItem(name, name, "Export", CompletionItem.Type.VALUE, 0, loc.uri));
                }
            }
            return exports;
        }

        com.cocode.vcode.ide.core.language.js.JsSyntaxTree tree = parseResult.tree;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == com.cocode.vcode.ide.core.language.js.JsSyntaxTree.N_EXPORT) {
                for (int child = tree.nodeChild[i], childLoop = 0; child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount; child = tree.nodeSibling[child]) {
                    int cType = tree.nodeType[child];
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty()) {
                        CompletionItem.Type type = (cType == com.cocode.vcode.ide.core.language.js.JsSyntaxTree.N_FUNC_DECL
                                || cType == com.cocode.vcode.ide.core.language.js.JsSyntaxTree.N_ARROW_FUNC)
                                ? CompletionItem.Type.FUNCTION
                                : (cType == com.cocode.vcode.ide.core.language.js.JsSyntaxTree.N_CLASS_DECL ? CompletionItem.Type.KEYWORD : CompletionItem.Type.VALUE);
                        exports.add(new CompletionItem(name, name, "Export", type, 0, loc.uri));
                    }
                }
            }
        }
        return exports;
    }

    private List<CompletionItem> cleanImportSpecifierItems(List<CompletionItem> items) {
        if (items == null || items.isEmpty()) return items;
        List<CompletionItem> cleaned = new ArrayList<>(items.size());
        for (CompletionItem it : items) {
            String label = it.getLabel();
            if (label != null && label.endsWith("()")) {
                label = label.substring(0, label.length() - 2);
            }
            cleaned.add(new CompletionItem(label, label, it.getDetail(), it.getType(), it.getCursorOffset(), it.getSourceUri()));
        }
        return cleaned;
    }

    /**
     * fallback: query the project-wide export table for exports
     * matching {@code word}. Returns an empty list if the table is
     * empty or {@code word} is empty. Each suggestion carries the
     * source URI of the file that declared the export, so the
     * import-statement auto-insert can compute the relative
     * path correctly.
     */
    private List<CompletionItem> getExportsProjectWide(String word) {
        if (word == null) word = "";
        List<CompletionItem> out = new ArrayList<>();
        java.util.List<com.cocode.vcode.ide.core.lsp.ProjectIndex.ExportRef> refs =
                com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().getExportsByPrefix(word);
        if (refs != null) {
            for (com.cocode.vcode.ide.core.lsp.ProjectIndex.ExportRef ref : refs) {
                if (currentFile != null && ref.sourceUri != null
                        && ref.sourceUri.equals(currentFile.getAbsolutePath())) {
                    continue;
                }
                out.add(new CompletionItem(ref.name, ref.name, "Export",
                        CompletionItem.Type.VALUE, 0, ref.sourceUri));
            }
        }
        Map<String, List<CompletionItem>> depExports = ProjectSymbolIndex.getInstance().getDependencyExports();
        for (Map.Entry<String, List<CompletionItem>> entry : depExports.entrySet()) {
            for (CompletionItem item : entry.getValue()) {
                if (word.isEmpty() || item.getLabel().toLowerCase().startsWith(word.toLowerCase())) {
                    out.add(new CompletionItem(item));
                }
            }
        }
        return out;
    }

    // Dot-member completion

    private static final String[] BUILTIN_NODE_MODULES = {
            "assert", "assert/strict", "async_hooks", "buffer", "child_process", "cluster",
            "console", "constants", "crypto", "dgram", "diagnostics_channel", "dns",
            "dns/promises", "domain", "events", "fs", "fs/promises", "http", "http2",
            "https", "inspector", "inspector/promises", "module", "net", "os", "path",
            "path/posix", "path/win32", "perf_hooks", "process", "punycode", "querystring",
            "readline", "readline/promises", "repl", "stream", "stream/consumers",
            "stream/promises", "stream/web", "string_decoder", "timers", "timers/promises",
            "tls", "trace_events", "tty", "url", "util", "util/types", "v8", "vm",
            "wasi", "worker_threads", "zlib"
    };

    /**
     * Builds completions for bare npm package imports, installed node_modules, and Node.js built-ins.
     */
    protected List<CompletionItem> buildBareImportSuggestions(String typedPath) {
        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String lowerTyped = typedPath != null ? typedPath.toLowerCase() : "";

        File projectRoot = currentFile != null ? ProjectRepository.findProjectRoot(currentFile) : null;
        if (projectRoot == null && workspaceRoot != null) {
            projectRoot = workspaceRoot;
        }
        File nodeModulesDir = projectRoot != null ? new File(projectRoot, "node_modules") : null;

        int lastSlash = typedPath != null ? typedPath.lastIndexOf('/') : -1;
        if (lastSlash != -1) {
            String pkgPrefix = typedPath.substring(0, lastSlash);
            String subFilter = typedPath.substring(lastSlash + 1).toLowerCase();

            // Node.js built-ins with subpaths (e.g. fs/promises, path/posix)
            for (String mod : BUILTIN_NODE_MODULES) {
                if (mod.startsWith(pkgPrefix + "/")) {
                    String subName = mod.substring(pkgPrefix.length() + 1);
                    if (subFilter.isEmpty() || subName.toLowerCase().startsWith(subFilter)) {
                        if (seen.add(subName)) {
                            CompletionItem ci = new CompletionItem(subName, subName, "Node.js Built-in", CompletionItem.Type.BUILTIN, 0);
                            ci.setReplaceLength(subFilter.length());
                            items.add(ci);
                        }
                    }
                }
            }

            // Installed node_modules package subpaths
            if (nodeModulesDir != null && nodeModulesDir.isDirectory()) {
                File targetDir = new File(nodeModulesDir, pkgPrefix);
                if (targetDir.isDirectory()) {
                    List<File> subFiles = DefaultVirtualFileSystem.getInstance().listCachedFiles(targetDir);
                    if (subFiles != null) {
                        for (File f : subFiles) {
                            String name = f.getName();
                            if (name.startsWith(".") || "node_modules".equals(name)) continue;
                            if (!subFilter.isEmpty() && !name.toLowerCase().startsWith(subFilter)) continue;
                            if (f.isDirectory()) {
                                if (seen.add(name + "/")) {
                                    CompletionItem ci = new CompletionItem(name + "/", name + "/", "Directory", CompletionItem.Type.FOLDER, 0);
                                    ci.setReplaceLength(subFilter.length());
                                    items.add(ci);
                                }
                            } else if (isJsLike(name)) {
                                String cleanName = name;
                                if (cleanName.endsWith(".js") || cleanName.endsWith(".ts")) {
                                    cleanName = cleanName.substring(0, cleanName.lastIndexOf('.'));
                                }
                                if (seen.add(cleanName)) {
                                    CompletionItem ci = new CompletionItem(cleanName, cleanName, "Module", CompletionItem.Type.FILE, 0);
                                    ci.setReplaceLength(subFilter.length());
                                    items.add(ci);
                                }
                            }
                        }
                    }
                }
            }

            java.util.Collections.sort(items, (a, b) -> a.getLabel().compareToIgnoreCase(b.getLabel()));
            return items.size() > MAX_SUGGESTIONS ? items.subList(0, MAX_SUGGESTIONS) : items;
        }

        // Top-level packages from PackageManifestCache
        if (projectRoot != null) {
            Set<String> pkgs = com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache.getInstance().getInstalledPackages(projectRoot);
            for (String pkgName : pkgs) {
                if (pkgName == null || pkgName.isEmpty()) continue;
                if (lowerTyped.isEmpty() || pkgName.toLowerCase().startsWith(lowerTyped)) {
                    if (seen.add(pkgName)) {
                        String ver = com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache.getInstance().getPackageVersion(projectRoot, pkgName);
                        String detail = (ver != null && !ver.isEmpty()) ? "npm: " + ver : "npm package";
                        CompletionItem ci = new CompletionItem(pkgName, pkgName, detail, CompletionItem.Type.BUILTIN, 0);
                        ci.setReplaceLength(typedPath != null ? typedPath.length() : 0);
                        items.add(ci);
                    }
                }
            }
        }

        // Node.js built-ins
        for (String mod : BUILTIN_NODE_MODULES) {
            if (mod.indexOf('/') == -1 || (!lowerTyped.isEmpty() && mod.toLowerCase().startsWith(lowerTyped))) {
                if (lowerTyped.isEmpty() || mod.toLowerCase().startsWith(lowerTyped)) {
                    if (seen.add(mod)) {
                        CompletionItem ci = new CompletionItem(mod, mod, "Node.js Built-in", CompletionItem.Type.BUILTIN, 0);
                        ci.setReplaceLength(typedPath != null ? typedPath.length() : 0);
                        items.add(ci);
                    }
                }
            }
        }

        java.util.Collections.sort(items, (a, b) -> a.getLabel().compareToIgnoreCase(b.getLabel()));
        return items.size() > MAX_SUGGESTIONS ? items.subList(0, MAX_SUGGESTIONS) : items;
    }

    /**
     * Returns file completions when cursor is inside an import/require path string.
     */
    protected List<CompletionItem> buildCatalogPathCompletions(String typedPath) {
        if (currentFile == null) return null;
        WorkspaceIndexService indexService = WorkspaceIndexService.getInstance();
        IndexCatalog catalog = indexService.getCatalog();
        if (catalog == null) return null;
        Set<String> trackedFiles = catalog.getTrackedFiles();
        if (trackedFiles == null || trackedFiles.isEmpty()) return null;

        File root = ProjectRepository.findProjectRoot(currentFile);
        if (root == null && indexService.getProjectRoot() != null) {
            root = new File(indexService.getProjectRoot());
        }
        if (root == null) return null;

        File baseDir = currentFile.getParentFile();
        if (baseDir == null) return null;

        String query = typedPath != null ? typedPath.trim().replace('\\', '/') : "";
        List<CompletionItem> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (String trackedRel : trackedFiles) {
            if (trackedRel == null || trackedRel.isEmpty()) continue;
            String lower = trackedRel.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".js") && !lower.endsWith(".ts") && !lower.endsWith(".mjs")
                    && !lower.endsWith(".json") && !lower.endsWith(".css")) {
                continue;
            }

            File targetFile = new File(root, trackedRel);
            if (targetFile.equals(currentFile)) continue;

            String rel = PathAutoCompleteEngine.getRelativePath(baseDir, targetFile);
            if (rel == null || rel.isEmpty()) continue;
            rel = rel.replace('\\', '/');
            if (!rel.startsWith("./") && !rel.startsWith("../")) {
                rel = "./" + rel;
            }

            if (!query.isEmpty()) {
                if (!rel.startsWith(query) && !rel.toLowerCase(Locale.ROOT).startsWith(query.toLowerCase(Locale.ROOT))) {
                    continue;
                }
            }

            if (seen.add(rel)) {
                CompletionItem item = new CompletionItem(rel, rel, "Module", CompletionItem.Type.FILE, 0);
                item.setReplaceLength(query.length());
                results.add(item);
            }
        }

        if (results.isEmpty()) return null;
        Collections.sort(results, (a, b) -> {
            int lenCmp = Integer.compare(a.getLabel().length(), b.getLabel().length());
            if (lenCmp != 0) return lenCmp;
            return a.getLabel().compareToIgnoreCase(b.getLabel());
        });
        return results;
    }

    protected List<CompletionItem> buildFileCompletions(String typedPath) {
        PathAutoCompleteEngine engine = getPathEngine();
        return engine.getSuggestionsForPath(typedPath, (f, isDirectory) -> isDirectory || isImportableFile(f.getName()) || (typedPath != null && typedPath.isEmpty()));
    }

    private boolean isImportableFile(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".jsx")
                || lower.endsWith(".tsx") || lower.endsWith(".json") || lower.endsWith(".mjs")
                || lower.endsWith(".cjs") || lower.endsWith(".vue") || lower.endsWith(".css")
                || lower.endsWith(".scss") || lower.endsWith(".less") || lower.endsWith(".png")
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".svg")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".ico")
                || lower.endsWith(".avif") || lower.endsWith(".wasm") || lower.endsWith(".woff")
                || lower.endsWith(".woff2") || lower.endsWith(".ttf");
    }

    private boolean isJsLike(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".jsx")
                || lower.endsWith(".tsx") || lower.endsWith(".json") || lower.endsWith(".mjs");
    }

    /**
     * Computes member completions for the object/expression before the dot.
     *
     * <p>Insert text is ONLY the method name (e.g. "floor(|)"), never "Math.floor(|)".
     * The namespace is already in the document — we insert only AFTER the dot.
     */
    private List<CompletionItem> getMemberCompletions(String text, int dotPos, String word) {
        return getMemberCompletions(text, dotPos, word, null);
    }

    private static List<String> parseChainFromReceiver(String receiver) {
        if (receiver == null || receiver.isEmpty()) return Collections.emptyList();
        List<String> chain = new ArrayList<>();
        String[] parts = receiver.split("\\.");
        for (String p : parts) {
            String trimmed = p.trim();
            if (!trimmed.isEmpty()) {
                chain.add(trimmed);
            }
        }
        return chain;
    }

    private String toWorkspaceRelPath(String uriOrPath) {
        if (uriOrPath == null) return null;
        WorkspaceIndexService wis = WorkspaceIndexService.getInstance();
        String root = wis.getProjectRoot();
        if (root == null && currentFile != null) {
            File r = ProjectRepository.findProjectRoot(currentFile);
            if (r != null) root = r.getAbsolutePath();
        }
        if (root == null) return null;
        String normalizedRoot = root.replace('\\', '/');
        if (!normalizedRoot.endsWith("/")) normalizedRoot += "/";
        String normalizedPath = uriOrPath.replace('\\', '/');
        if (normalizedPath.startsWith("file://")) normalizedPath = normalizedPath.substring(7);
        if (normalizedPath.startsWith(normalizedRoot)) {
            return normalizedPath.substring(normalizedRoot.length());
        }
        return normalizedPath;
    }

    private String findModulePathInText(String text, String token) {
        if (text == null || token == null || token.isEmpty()) return null;
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("import\\s+.*?\\b" + java.util.regex.Pattern.quote(token) + "\\b.*?from\\s*['\"]([^'\"]+)['\"]");
        java.util.regex.Matcher m = p.matcher(text);
        if (m.find()) {
            return m.group(1);
        }
        java.util.regex.Pattern pReq = java.util.regex.Pattern.compile("(?:const|let|var)\\s+.*?\\b" + java.util.regex.Pattern.quote(token) + "\\b.*?=\\s*require\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)");
        java.util.regex.Matcher mReq = pReq.matcher(text);
        if (mReq.find()) {
            return mReq.group(1);
        }
        return null;
    }

    private String inferCallbackParamType(String paramName, int dotPos, String text) {
        if (paramName == null || paramName.isEmpty()) return null;

        JsDocumentAnalysis analysis = getCurrentAnalysis();
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        Map<String, String> varTypeMap = analysis.getVarTypeMap();

        if (cachedScopeTree != null && cachedTree != null) {
            int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] sym = cachedScopeTree.lookupSymbol(paramName, scopeId, dotPos, cachedTree);
            if (sym != null) {
                int declNodeId = sym[1];
                if (declNodeId > 0 && declNodeId < cachedTree.nodeCount) {
                    if (cachedTree.nodeType[declNodeId] != JsSyntaxTree.N_PARAM) {
                        return null; // Not a parameter declaration; do not infer as callback parameter
                    }
                    String ann = cachedTree.nodeTypeAnn[declNodeId];
                    if (ann != null && !ann.isEmpty()) {
                        return ann;
                    }
                    int parentFunc = cachedTree.nodeParent[declNodeId];
                    if (parentFunc > 0 && parentFunc < cachedTree.nodeCount) {
                        int anc = cachedTree.nodeParent[parentFunc];
                        while (anc > 0 && anc < cachedTree.nodeCount) {
                            if (cachedTree.nodeType[anc] == JsSyntaxTree.N_CALL_EXPR) {
                                String callName = cachedTree.nodeName[anc];
                                if (callName != null) {
                                    if (callName.endsWith("addEventListener") || callName.endsWith("addListener") || callName.equals("on")) {
                                        return "@DOM_EVENT";
                                    }
                                    if (callName.endsWith(".then")) {
                                        String targetCallee = callName.substring(0, callName.length() - 5).trim();
                                        if ("fetch".equals(targetCallee) || targetCallee.endsWith(".fetch")) {
                                            return "@RESPONSE";
                                        }
                                        String resolvedPromise = resolveCallReturnType(targetCallee, dotPos, text, cachedTree, cachedScopeTree, varTypeMap);
                                        if (resolvedPromise != null) {
                                            return unwrapPromiseInternalType(resolvedPromise);
                                        }
                                    }
                                    if (callName.contains(".")) {
                                        int lastDot = callName.lastIndexOf('.');
                                        String mName = callName.substring(lastDot + 1);
                                        if ("map".equals(mName) || "forEach".equals(mName) || "filter".equals(mName) || "find".equals(mName)) {
                                            String rec = callName.substring(0, lastDot);
                                            int firstChild = cachedTree.nodeChild[parentFunc];
                                            if (firstChild == declNodeId) {
                                                return "@ELEMENT_OF:" + rec;
                                            } else {
                                                return "@NUMBER";
                                            }
                                        }
                                    }
                                }
                                break;
                            }
                            anc = cachedTree.nodeParent[anc];
                        }
                    }
                }
            }
        }

        // Avoid treating declared variables as callback parameters
        if (varTypeMap.containsKey(paramName)) {
            return null;
        }

        if (text != null && dotPos > 0) {
            int searchLimit = Math.max(0, dotPos - 1000);
            String snippet = text.substring(searchLimit, dotPos);

            int evIdx = snippet.lastIndexOf("addEventListener");
            if (evIdx != -1 && isCursorInsideCallback(snippet, evIdx)) {
                String afterEv = snippet.substring(evIdx);
                int pOpen = afterEv.indexOf('(');
                if (pOpen != -1) {
                    int cbOpen = afterEv.indexOf('(', pOpen + 1);
                    int cbClose = cbOpen != -1 ? afterEv.indexOf(')', cbOpen) : -1;
                    boolean matches = false;
                    if (cbOpen != -1 && cbClose != -1) {
                        String pName = afterEv.substring(cbOpen + 1, cbClose).trim();
                        matches = pName.equals(paramName);
                    } else if (afterEv.contains("=>")) {
                        int commaIdx = afterEv.indexOf(',', pOpen + 1);
                        if (commaIdx != -1) {
                            int arrowIdx = afterEv.indexOf("=>", commaIdx + 1);
                            if (arrowIdx != -1) {
                                String arg = afterEv.substring(commaIdx + 1, arrowIdx).trim();
                                matches = arg.equals(paramName);
                            }
                        }
                    }
                    if (matches) {
                        return "@DOM_EVENT";
                    }
                }
            }

            int thenIdx = snippet.lastIndexOf(".then");
            if (thenIdx != -1 && isCursorInsideCallback(snippet, thenIdx)) {
                String afterThen = snippet.substring(thenIdx);
                int pOpen = afterThen.indexOf('(');
                if (pOpen != -1) {
                    int cbOpen = afterThen.indexOf('(', pOpen + 1);
                    int cbClose = cbOpen != -1 ? afterThen.indexOf(')', cbOpen) : -1;
                    boolean matches = false;
                    if (cbOpen != -1 && cbClose != -1) {
                        String pName = afterThen.substring(cbOpen + 1, cbClose).trim();
                        matches = pName.equals(paramName);
                    } else if (afterThen.contains("=>")) {
                        int fnStart = pOpen + 1;
                        int arrowIdx = afterThen.indexOf("=>", fnStart);
                        if (arrowIdx != -1) {
                            String arg = afterThen.substring(fnStart, arrowIdx).trim();
                            matches = arg.equals(paramName);
                        }
                    }
                    if (matches) {
                        int fetchIdx = snippet.lastIndexOf("fetch");
                        boolean isFetchCall = fetchIdx != -1 && fetchIdx < thenIdx
                                && (fetchIdx == 0 || !isWordChar(snippet.charAt(fetchIdx - 1)))
                                && snippet.substring(fetchIdx).startsWith("fetch(");
                        if (isFetchCall) {
                            return "@RESPONSE";
                        }
                        String beforeThen = snippet.substring(0, thenIdx).trim();
                        if (beforeThen.endsWith(")")) {
                            int openP = findMatchingOpenParen(beforeThen, beforeThen.length() - 1);
                            if (openP > 0) {
                                int cStart = openP - 1;
                                while (cStart >= 0 && (isWordChar(beforeThen.charAt(cStart)) || beforeThen.charAt(cStart) == '.')) {
                                    cStart--;
                                }
                                String callee = beforeThen.substring(cStart + 1, openP).trim();
                                if (!callee.isEmpty()) {
                                    String resolvedPromise = resolveCallReturnType(callee, dotPos, text, cachedTree, cachedScopeTree, varTypeMap);
                                    if (resolvedPromise != null) {
                                        return unwrapPromiseInternalType(resolvedPromise);
                                    }
                                }
                            }
                        }
                    }
                }
            }

            int mapIdx = Math.max(snippet.lastIndexOf(".map"), Math.max(snippet.lastIndexOf(".forEach"), snippet.lastIndexOf(".filter")));
            if (mapIdx != -1 && isCursorInsideCallback(snippet, mapIdx)) {
                String afterMap = snippet.substring(mapIdx);
                int pOpen = afterMap.indexOf('(');
                if (pOpen != -1) {
                    int cbOpen = afterMap.indexOf('(', pOpen + 1);
                    int cbClose = cbOpen != -1 ? afterMap.indexOf(')', cbOpen) : -1;
                    if (cbOpen != -1 && cbClose != -1) {
                        String paramList = afterMap.substring(cbOpen + 1, cbClose);
                        String[] parts = paramList.split(",");
                        if (parts.length > 1 && parts[1].trim().equals(paramName)) {
                            return "@NUMBER";
                        }
                        if (parts.length > 0 && parts[0].trim().equals(paramName)) {
                            int recEnd = mapIdx;
                            int recStart = recEnd - 1;
                            while (recStart >= 0 && (Character.isLetterOrDigit(snippet.charAt(recStart)) || snippet.charAt(recStart) == '_' || snippet.charAt(recStart) == '$')) {
                                recStart--;
                            }
                            if (recStart < recEnd - 1) {
                                String rec = snippet.substring(recStart + 1, recEnd).trim();
                                return "@ELEMENT_OF:" + rec;
                            }
                        }
                    } else if (afterMap.contains("=>")) {
                        int fnStart = pOpen + 1;
                        int arrowIdx = afterMap.indexOf("=>", fnStart);
                        if (arrowIdx != -1) {
                            String arg = afterMap.substring(fnStart, arrowIdx).trim();
                            if (arg.equals(paramName)) {
                                int recEnd = mapIdx;
                                int recStart = recEnd - 1;
                                while (recStart >= 0 && (Character.isLetterOrDigit(snippet.charAt(recStart)) || snippet.charAt(recStart) == '_' || snippet.charAt(recStart) == '$')) {
                                    recStart--;
                                }
                                if (recStart < recEnd - 1) {
                                    String rec = snippet.substring(recStart + 1, recEnd).trim();
                                    return "@ELEMENT_OF:" + rec;
                                }
                            }
                        }
                    }
                }
            }
        }

        return null;
    }

    private boolean isCursorInsideCallback(String snippet, int startIdx) {
        int parenCount = 0;
        int braceCount = 0;
        boolean hasBraces = false;
        for (int i = startIdx; i < snippet.length(); i++) {
            char c = snippet.charAt(i);
            if (c == '(') {
                parenCount++;
            } else if (c == ')') {
                parenCount--;
                if (parenCount <= 0 && !hasBraces) {
                    return false;
                }
            } else if (c == '{') {
                braceCount++;
                hasBraces = true;
            } else if (c == '}') {
                braceCount--;
                if (hasBraces && braceCount <= 0) {
                    return false;
                }
            }
        }
        if (hasBraces) {
            return braceCount > 0;
        }
        return parenCount > 0;
    }

    private static int findMatchingOpenParen(String s, int closeIdx) {
        if (s == null || closeIdx < 0 || closeIdx >= s.length() || s.charAt(closeIdx) != ')') {
            return -1;
        }
        int depth = 0;
        for (int i = closeIdx; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == ')') depth++;
            else if (c == '(') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    @Nullable
    private String findReturnTypeForDeclNode(@NonNull JsSyntaxTree tree, @Nullable String currentBufferText, int funcNodeId) {
        if (funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return null;
        String directAnn = tree.nodeTypeAnn[funcNodeId];
        String retType = null;
        if (directAnn != null && !directAnn.isEmpty()) {
            retType = directAnn;
        } else {
            int retObj = findReturnObjectLiteralNode(tree, funcNodeId);
            if (retObj > 0) {
                retType = "@INLINE_SHAPE_NODE:" + retObj;
            } else {
                String[] retShape = findReturnShapeDFS(tree, funcNodeId);
                if (retShape != null && retShape.length > 0) {
                    retType = "@INLINE_SHAPE:" + String.join(",", retShape);
                } else {
                    String docRet = resolveJsDocReturnType(tree, currentBufferText, funcNodeId);
                    if (docRet != null) {
                        retType = docRet;
                    } else {
                        String bodyRet = inferFunctionReturnTypeFromBody(tree, currentBufferText, funcNodeId);
                        if (bodyRet != null) {
                            retType = bodyRet;
                        }
                    }
                }
            }
        }
        return wrapAsyncReturnTypeIfNeeded(tree, funcNodeId, retType);
    }

    @Nullable
    private String wrapAsyncReturnTypeIfNeeded(@NonNull JsSyntaxTree tree, int funcNodeId, @Nullable String retType) {
        if (funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return retType;
        boolean isAsync = (tree.nodeExtra[funcNodeId] & JsSyntaxTree.FLAG_ASYNC) != 0;
        if (!isAsync) return retType;
        if (retType == null || retType.isEmpty()) return "@PROMISE";
        if (retType.startsWith("@PROMISE")) return retType;
        String norm = normalizeTypeScriptType(retType);
        if (norm != null && norm.startsWith("@PROMISE")) return norm;
        if (retType.startsWith("@INLINE_SHAPE_NODE:")) {
            try {
                int shapeNodeId = Integer.parseInt(retType.substring(19));
                String[] shape = tree.shapeTable != null ? tree.shapeTable.get(shapeNodeId) : null;
                if (shape != null && shape.length > 0) {
                    return "@PROMISE_INLINE_SHAPE:" + String.join(",", shape);
                }
            } catch (NumberFormatException ignored) {}
            return "@PROMISE_INLINE_SHAPE_NODE:" + retType.substring(19);
        }
        if (retType.startsWith("@INLINE_SHAPE:")) {
            return "@PROMISE_INLINE_SHAPE:" + retType.substring(14);
        }
        return "@PROMISE_OF_TS:" + retType;
    }

    @Nullable
    private String unwrapPromiseInternalType(@Nullable String internalType) {
        if (internalType == null) return null;
        if (internalType.startsWith("@PROMISE<") && internalType.endsWith(">")) {
            return internalType.substring(9, internalType.length() - 1);
        }
        if (internalType.startsWith("@PROMISE_OF_TS:")) {
            return normalizeTypeScriptType(internalType.substring(15));
        }
        if (internalType.startsWith("@PROMISE_INLINE_SHAPE:")) {
            return "@INLINE_SHAPE:" + internalType.substring(22);
        }
        if (internalType.startsWith("@PROMISE_INLINE_SHAPE_NODE:")) {
            return "@INLINE_SHAPE_NODE:" + internalType.substring(27);
        }
        if ("@PROMISE".equals(internalType)) {
            return "@ANY";
        }
        return normalizeTypeScriptType(internalType);
    }

    @Nullable
    private String resolveCallReturnType(String callExpr, int dotPos, String text,
                                         @Nullable JsSyntaxTree cachedTree, @Nullable ScopeTree cachedScopeTree,
                                         @NonNull Map<String, String> varTypeMap) {
        if (callExpr == null || callExpr.isEmpty()) return null;
        if ("fetch".equals(callExpr)) {
            return "@PROMISE<@RESPONSE>";
        }
        if ("getComputedStyle".equals(callExpr) || "window.getComputedStyle".equals(callExpr)) {
            return "@CSS_STYLE_DECL";
        }
        if (JsStandardLibrary.PROMISE_FUNCTIONS.contains(callExpr)) {
            return "@PROMISE";
        }
        if (cachedTree != null && cachedScopeTree != null && !callExpr.contains(".")) {
            int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] sym = cachedScopeTree.lookupSymbol(callExpr, scopeId, dotPos, cachedTree);
            if (sym != null && sym[1] > 0 && sym[1] < cachedTree.nodeCount) {
                int declId = sym[1];
                String ann = cachedTree.nodeTypeAnn[declId];
                if (ann != null && (ann.startsWith("@IMPORT:") || ann.startsWith("@REQUIRE:") || ann.startsWith("@REQUIRE_PROP:"))) {
                    ResolvedSymbol imp = resolveImport(ann);
                    if (imp != null && imp.tree != null && imp.nodeId > 0) {
                        return findReturnTypeForDeclNode(imp.tree, null, imp.nodeId);
                    }
                }
                String declRet = findReturnTypeForDeclNode(cachedTree, text, declId);
                if (declRet != null) {
                    return declRet;
                }
            }
        }
        return varTypeMap.get(callExpr);
    }

    private List<CompletionItem> resolveCrossFileImportMembers(String baseToken, boolean baseIsMethod, String word, String text, int dotPos) {
        if (baseToken == null || baseToken.isEmpty() || currentFile == null) return Collections.emptyList();

        String importModulePath = null;
        String importedName = baseToken;

        JsDocumentAnalysis analysis = getCurrentAnalysis();
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();

        if (cachedTree != null && cachedScopeTree != null) {
            int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] sym = cachedScopeTree.lookupSymbol(baseToken, scopeId, dotPos, cachedTree);
            if (sym != null) {
                int declNodeId = sym[1];
                String ann = cachedTree.nodeTypeAnn[declNodeId];
                if (ann != null) {
                    if (ann.startsWith("@IMPORT:")) {
                        int colon = ann.indexOf(':', 8);
                        if (colon != -1) {
                            importModulePath = ann.substring(8, colon);
                            importedName = ann.substring(colon + 1);
                        }
                    } else if (ann.startsWith("@REQUIRE_PROP:")) {
                        int colon = ann.indexOf(':', 14);
                        if (colon != -1) {
                            importModulePath = ann.substring(14, colon);
                            importedName = ann.substring(colon + 1);
                        }
                    } else if (ann.startsWith("@REQUIRE:")) {
                        importModulePath = ann.substring(9);
                    }
                }
            }
        }

        if (importModulePath == null) {
            importModulePath = findModulePathInText(text, baseToken);
        }

        if (importModulePath == null || importModulePath.isEmpty()) return Collections.emptyList();

        LspLocation loc = ModuleResolver.resolveModulePath(currentFile.getAbsolutePath(), importModulePath);
        if (loc == null || loc.uri == null) return Collections.emptyList();

        String targetPath = loc.uri;
        String relPath = toWorkspaceRelPath(targetPath);
        if (relPath == null) return Collections.emptyList();

        WorkspaceIndexService indexService = WorkspaceIndexService.getInstance();
        if (indexService == null) return Collections.emptyList();

        if (targetPath.toLowerCase(Locale.ROOT).endsWith(".json")) {
            List<IndexSymbolEntry> jsonEntries = indexService.queryPrefix(SymbolKey.PREFIX_JSON_KEY + relPath + "#", 100);
            if (!jsonEntries.isEmpty()) {
                List<CompletionItem> items = new ArrayList<>();
                int rLen = word != null ? word.length() : 0;
                for (IndexSymbolEntry entry : jsonEntries) {
                    String key = entry.getName();
                    if (!key.isEmpty()) {
                        CompletionItem ci = new CompletionItem(key, key, "JSON Property", CompletionItem.Type.VALUE, 0);
                        ci.setProximityBoost(140);
                        ci.setReplaceLength(rLen);
                        items.add(ci);
                    }
                }
                return fuzzyFilter(items, word);
            }
        }

        if (baseIsMethod) {
            List<IndexSymbolEntry> exportEntries = indexService.queryPrefix(SymbolKey.jsExport(relPath, importedName), 10);
            for (IndexSymbolEntry entry : exportEntries) {
                String shape = IndexSymbolEntry.extractReturnShape(entry.getDetail());
                if (shape != null && shape.startsWith("@SHAPE:")) {
                    String shapeRef = shape.substring(7);
                    int hash = shapeRef.indexOf('#');
                    if (hash != -1) {
                        String shapeRel = shapeRef.substring(0, hash);
                        String shapeOwner = shapeRef.substring(hash + 1);
                        List<IndexSymbolEntry> memEntries = indexService.queryPrefix(SymbolKey.jsMemberPrefix(shapeRel, shapeOwner), 100);
                        if (!memEntries.isEmpty()) {
                            List<CompletionItem> items = new ArrayList<>();
                            int rLen = word != null ? word.length() : 0;
                            for (IndexSymbolEntry mem : memEntries) {
                                boolean isFn = (mem.getFlags() & IndexSymbolEntry.FLAG_ASYNC) != 0 || mem.getKind() == IndexSymbolEntry.KIND_JS_CLASS_MEMBER;
                                String insert = isFn ? mem.getName() + "(|)" : mem.getName();
                                CompletionItem.Type type = isFn ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                                CompletionItem ci = new CompletionItem(mem.getName(), insert, mem.getDetail(), type, 0);
                                if (mem.getDocSummary() != null && !mem.getDocSummary().isEmpty()) {
                                    ci.setDocumentation(mem.getDocSummary());
                                }
                                ci.setProximityBoost(140);
                                ci.setReplaceLength(rLen);
                                items.add(ci);
                            }
                            return fuzzyFilter(items, word);
                        }
                    }
                }
            }
        } else {
            List<IndexSymbolEntry> memEntries = indexService.queryPrefix(SymbolKey.jsMemberPrefix(relPath, importedName), 100);
            if (!memEntries.isEmpty()) {
                List<CompletionItem> items = new ArrayList<>();
                int rLen = word != null ? word.length() : 0;
                for (IndexSymbolEntry mem : memEntries) {
                    boolean isFn = (mem.getFlags() & IndexSymbolEntry.FLAG_ASYNC) != 0;
                    String insert = isFn ? mem.getName() + "(|)" : mem.getName();
                    CompletionItem.Type type = isFn ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    CompletionItem ci = new CompletionItem(mem.getName(), insert, mem.getDetail(), type, 0);
                    if (mem.getDocSummary() != null && !mem.getDocSummary().isEmpty()) {
                        ci.setDocumentation(mem.getDocSummary());
                    }
                    ci.setProximityBoost(140);
                    ci.setReplaceLength(rLen);
                    items.add(ci);
                }
                return fuzzyFilter(items, word);
            }

            List<IndexSymbolEntry> clsEntries = indexService.queryPrefix(SymbolKey.jsClassPrefix(importedName), 100);
            if (!clsEntries.isEmpty()) {
                List<CompletionItem> items = new ArrayList<>();
                int rLen = word != null ? word.length() : 0;
                for (IndexSymbolEntry mem : clsEntries) {
                    boolean isStatic = (mem.getFlags() & IndexSymbolEntry.FLAG_STATIC) != 0;
                    if (!isStatic) {
                        boolean isFn = (mem.getFlags() & IndexSymbolEntry.FLAG_ASYNC) != 0 || mem.getKind() == IndexSymbolEntry.KIND_JS_CLASS_MEMBER;
                        String insert = isFn ? mem.getName() + "(|)" : mem.getName();
                        CompletionItem.Type type = isFn ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                        CompletionItem ci = new CompletionItem(mem.getName(), insert, mem.getDetail(), type, 0);
                        if (mem.getDocSummary() != null && !mem.getDocSummary().isEmpty()) {
                            ci.setDocumentation(mem.getDocSummary());
                        }
                        ci.setProximityBoost(140);
                        ci.setReplaceLength(rLen);
                        items.add(ci);
                    }
                }
                if (!items.isEmpty()) return fuzzyFilter(items, word);
            }
        }

        return Collections.emptyList();
    }

    private List<CompletionItem> resolveDynamicUsageMembers(String text, int dotPos, String baseToken, String word) {
        if (baseToken == null || baseToken.isEmpty() || text == null) return Collections.emptyList();
        if (baseToken.startsWith("@") || baseToken.startsWith("!") || baseToken.contains("(")) return Collections.emptyList();

        Map<String, Boolean> propMap = new LinkedHashMap<>();
        java.util.regex.Pattern p = java.util.regex.Pattern.compile("\\b" + java.util.regex.Pattern.quote(baseToken) + "\\s*\\??\\.\\s*([a-zA-Z_$][a-zA-Z0-9_$]*)(\\s*\\()?");
        java.util.regex.Matcher m = p.matcher(text);
        while (m.find()) {
            int matchDot = m.start();
            if (Math.abs(matchDot - dotPos) <= baseToken.length() + 3) continue;
            String prop = m.group(1);
            boolean isCall = m.group(2) != null;
            if (prop != null && !prop.isEmpty()) {
                if (!propMap.containsKey(prop) || isCall) {
                    propMap.put(prop, isCall);
                }
            }
        }

        if (propMap.isEmpty()) return Collections.emptyList();
        List<CompletionItem> items = new ArrayList<>(propMap.size());
        int rLen = word != null ? word.length() : 0;
        for (Map.Entry<String, Boolean> e : propMap.entrySet()) {
            String prop = e.getKey();
            boolean isFn = e.getValue();
            String insert = isFn ? prop + "(|)" : prop;
            CompletionItem.Type type = isFn ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
            CompletionItem ci = new CompletionItem(prop, insert, "Dynamic Property", type, 0);
            ci.setProximityBoost(140);
            ci.setReplaceLength(rLen);
            items.add(ci);
        }
        return fuzzyFilter(items, word);
    }

    private List<CompletionItem> getMemberCompletions(String text, int dotPos, String word, @Nullable String receiverExpression) {
        JsDocumentAnalysis analysis = getCurrentAnalysis();
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        ConcurrentHashMap<String, String> varTypeMap = analysis.getVarTypeMapInternal();
        ConcurrentHashMap<String, List<String>> bufferObjectShapes = analysis.getBufferObjectShapesInternal();

        List<String> chain = extractChainBeforeDot(text, dotPos);
        if (receiverExpression != null && !receiverExpression.trim().isEmpty()) {
            String trimmedReceiver = receiverExpression.trim();
            List<String> receiverChain = extractChainBeforeDot(trimmedReceiver + ".", trimmedReceiver.length());
            if (!receiverChain.isEmpty() && (chain.isEmpty() || receiverChain.size() > chain.size())) {
                chain = receiverChain;
            }
        }
        if (chain.isEmpty()) return new ArrayList<>();

        boolean isChained = chain.size() > 1;
        String rawObjectToken = chain.get(chain.size() - 1);
        boolean objectIsMethod = rawObjectToken.endsWith("()");
        String objectToken = objectIsMethod ? rawObjectToken.substring(0, rawObjectToken.length() - 2) : rawObjectToken;

        String rawBaseToken = chain.get(0);
        boolean baseIsMethod = rawBaseToken.endsWith("()");
        String baseToken = baseIsMethod ? rawBaseToken.substring(0, rawBaseToken.length() - 2) : rawBaseToken;

        // When chain length > 1 (e.g. a.b.c.), skip single-token scope lookup to prevent
        // local variables from shadowing member properties.
        if (!isChained) {
            // this. → current class member completions
            if (objectToken.equals("this")) {
                List<CompletionItem> thisMembers = getCurrentClassMembers(dotPos);
                if (!thisMembers.isEmpty()) return fuzzyFilter(thisMembers, word);
            }

            // super. → superclass member completions
            if (objectToken.equals("super")) {
                List<CompletionItem> superMembers = getSuperClassMembers(dotPos);
                if (!superMembers.isEmpty()) return fuzzyFilter(superMembers, word);
            }

            // ShapeTable lookup
            if (cachedTree != null && cachedScopeTree != null) {
                int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                int[] resolved = cachedScopeTree.lookupSymbol(objectToken, currentScope, dotPos, cachedTree);
                if (resolved != null) {
                    int declNodeId = resolved[1];
                    if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_CLASS_DECL) {
                        String className = cachedTree.nodeName[declNodeId];
                        if (className == null || className.isEmpty()) className = objectToken;
                        boolean insideClass = isCursorInsideClass(dotPos, declNodeId);
                        List<CompletionItem> classMembers = buildClassMemberItems(cachedTree, declNodeId, className, true, insideClass);
                        return fuzzyFilter(classMembers, word);
                    } else if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_ENUM) {
                        List<CompletionItem> enumMembers = getEnumMembers(cachedTree, declNodeId, word);
                        if (!enumMembers.isEmpty()) return fuzzyFilter(enumMembers, word);
                    } else if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_INTERFACE) {
                        List<CompletionItem> ifaceMembers = getInterfaceMembers(cachedTree, declNodeId, word);
                        if (!ifaceMembers.isEmpty()) return fuzzyFilter(ifaceMembers, word);
                    }
                    String[] shape = cachedTree.shapeTable.get(declNodeId);
                    if (shape == null) {
                        int parentId = cachedTree.nodeParent[declNodeId];
                        if (parentId > 0 && "{destructure}".equals(cachedTree.nodeName[parentId])) {
                            resolveDestructuredType(cachedTree, cachedScopeTree, declNodeId, dotPos, 0);
                            shape = cachedTree.shapeTable.get(declNodeId);
                        }
                    }
                    if (shape == null) {
                        String vType = varTypeMap.get(objectToken);
                        if (vType != null && vType.startsWith("@INLINE_SHAPE_NODE:")) {
                            try {
                                int tNode = Integer.parseInt(vType.substring(19));
                                shape = cachedTree.shapeTable.get(tNode);
                            } catch (NumberFormatException ignored) {}
                        }
                    }
                    if (shape != null) {
                        List<CompletionItem> shapeMembers = new ArrayList<>();
                        for (String key : shape) {
                            CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
                            ci.setProximityBoost(140);
                            shapeMembers.add(ci);
                        }
                        if (!shapeMembers.isEmpty()) return fuzzyFilter(shapeMembers, word);
                    }
                }
            }

            if (cachedTree != null) {
                String vType = varTypeMap.get(objectToken);
                if (vType != null && vType.startsWith("@INLINE_SHAPE_NODE:")) {
                    try {
                        int tNode = Integer.parseInt(vType.substring(19));
                        String[] s = cachedTree.shapeTable.get(tNode);
                        if (s != null && s.length > 0) {
                            List<CompletionItem> shapeMembers = new ArrayList<>();
                            for (String key : s) {
                                CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
                                ci.setProximityBoost(140);
                                shapeMembers.add(ci);
                            }
                            return fuzzyFilter(shapeMembers, word);
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }

            List<String> bufferShape = bufferObjectShapes.get(objectToken);
            if (bufferShape != null && !bufferShape.isEmpty()) {
                List<CompletionItem> shapeMembers = new ArrayList<>();
                for (String key : bufferShape) {
                    CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
                    ci.setProximityBoost(140);
                    shapeMembers.add(ci);
                }
                return fuzzyFilter(shapeMembers, word);
            }

            if (!objectIsMethod) {
                Matcher objLitMatcher = Pattern.compile(
                        "(?:const|let|var)\\s+" + Pattern.quote(objectToken) + "\\s*=\\s*\\{",
                        Pattern.MULTILINE
                ).matcher(text);
                if (objLitMatcher.find()) {
                    int braceStart = objLitMatcher.end() - 1;
                    int braceEnd = findClosingBrace(text, braceStart);
                    if (braceEnd > braceStart) {
                        List<String> keys = extractObjectLiteralKeys(text.substring(braceStart + 1, braceEnd));
                        if (!keys.isEmpty()) {
                            bufferObjectShapes.put(objectToken, keys);
                            List<CompletionItem> shapeMembers = new ArrayList<>();
                            for (String key : keys) {
                                CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
                                ci.setProximityBoost(140);
                                shapeMembers.add(ci);
                            }
                            return fuzzyFilter(shapeMembers, word);
                        }
                    }
                }
            }

            // a. Check known static namespaces unless shadowed by a local/file declaration
            boolean shadowedInScope = false;
            if (varTypeMap.containsKey(objectToken)) {
                shadowedInScope = true;
            } else if (cachedTree != null && cachedScopeTree != null) {
                int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                if (cachedScopeTree.lookupSymbol(objectToken, currentScope, dotPos, cachedTree) != null) {
                    shadowedInScope = true;
                }
            }
            if (!shadowedInScope) {
                for (String[] pair : JsStandardLibrary.DOT_METHODS) {
                    if (pair[0].equals(objectToken) || ("window".equalsIgnoreCase(objectToken) && "window".equalsIgnoreCase(pair[0]))) {
                        return buildMemberList(pair[0], pair[1].split(","), word, CompletionItem.Type.BUILTIN);
                    }
                }
            }

            // b. Functions that always return Promise (e.g. fetch(), axios())
            if (objectIsMethod && JsStandardLibrary.PROMISE_FUNCTIONS.contains(objectToken)) {
                return buildMemberList("Promise", JsStandardLibrary.PROTOTYPE_METHODS.get("promise"), word, CompletionItem.Type.FUNCTION);
            }

            // Direct npm dependency package member completions (e.g. `lodash.` or `axios.`)
            if (!objectIsMethod) {
                List<CompletionItem> depExports = ProjectSymbolIndex.getInstance().getExportsForPath(currentFile, objectToken);
                if (depExports != null && !depExports.isEmpty()) {
                    int rLen = word != null ? word.length() : 0;
                    List<CompletionItem> res = new ArrayList<>(depExports.size());
                    for (CompletionItem ci : depExports) {
                        CompletionItem copy = new CompletionItem(ci);
                        copy.setReplaceLength(rLen);
                        res.add(copy);
                    }
                    return fuzzyFilter(res, word);
                }
                List<CompletionItem> depMembers = ProjectSymbolIndex.getInstance().getDependencyMembers(currentFile, objectToken);
                if (depMembers != null && !depMembers.isEmpty()) {
                    int rLen = word != null ? word.length() : 0;
                    List<CompletionItem> res = new ArrayList<>(depMembers.size());
                    for (CompletionItem ci : depMembers) {
                        CompletionItem copy = new CompletionItem(ci);
                        copy.setReplaceLength(rLen);
                        res.add(copy);
                    }
                    return fuzzyFilter(res, word);
                }
            }

            // c. Fluent chain return type — only for invoked calls (e.g. "filter()" or "text()")
            if (objectIsMethod) {
                String chainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(objectToken);
                if (chainType != null) {
                    String[] methods = JsStandardLibrary.PROTOTYPE_METHODS.get(chainType);
                    if (methods != null) {
                        return buildMemberList(chainType, methods, word, CompletionItem.Type.FUNCTION);
                    }
                }
            }
        }

        // d. User-variable type inference and chain resolution
        if (chain.size() > 0) {
            JsSyntaxTree activeTree = cachedTree;
            int activeNodeId = 0;
            boolean isNamespace = false;
            String inferredType = null;
            String baseImportAnn = null;

            if ("this".equals(baseToken)) {
                int containerNode = resolveEnclosingThisContainer(cachedTree, cachedScopeTree, dotPos);
                if (containerNode > 0 && containerNode < cachedTree.nodeCount) {
                    if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_OBJECT_LITERAL) {
                        activeNodeId = containerNode;
                        inferredType = "@INLINE_SHAPE_NODE:" + containerNode;
                    } else if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_CLASS_DECL) {
                        activeNodeId = containerNode;
                        inferredType = cachedTree.nodeName[containerNode];
                        if (inferredType == null || inferredType.isEmpty()) inferredType = "this";
                    }
                }
            } else if ("super".equals(baseToken)) {
                if (cachedTree != null && cachedScopeTree != null) {
                    int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                    int nodeId = cachedScopeTree.scopeNode[scopeId];
                    int current = nodeId;
                    while (current > 0 && current < cachedTree.nodeCount) {
                        if (cachedTree.nodeType[current] == JsSyntaxTree.N_CLASS_DECL) {
                            String superName = cachedTree.nodeTypeAnn[current];
                            if (superName != null && !superName.isEmpty()) {
                                inferredType = superName;
                            }
                            break;
                        }
                        current = cachedTree.nodeParent[current];
                    }
                }
            } else if (baseToken.equals("@STRING_LITERAL") || baseToken.equals("@STRING")) {
                inferredType = "@STRING";
            } else if (baseToken.equals("@ARRAY_LITERAL") || baseToken.equals("@ARRAY")) {
                inferredType = "@ARRAY";
            } else if (baseToken.equals("@NUMBER_LITERAL") || baseToken.equals("@NUMBER")) {
                inferredType = "@NUMBER";
            } else if (baseToken.equals("@BOOLEAN")) {
                inferredType = "@BOOLEAN";
            } else if (baseToken.equals("@REGEXP")) {
                inferredType = "@REGEXP";
            } else if (baseToken.equals("@DATE")) {
                inferredType = "@DATE";
            } else if (baseToken.equals("@MAP")) {
                inferredType = "@MAP";
            } else if (baseToken.equals("@SET")) {
                inferredType = "@SET";
            } else if (baseToken.equals("@URL")) {
                inferredType = "@URL";
            } else if (baseToken.equals("@FORMDATA")) {
                inferredType = "@FORMDATA";
            } else if (baseToken.equals("@DOCUMENT")) {
                inferredType = "@DOCUMENT";
            } else if (baseToken.equals("@DOM_ELEMENT") || baseToken.startsWith("@DOM_ELEMENT:")) {
                inferredType = "@DOM_ELEMENT";
            } else if (baseToken.equals("@DOM_TOKEN_LIST")) {
                inferredType = "@DOM_TOKEN_LIST";
            } else if (baseToken.equals("@CSS_STYLE_DECL")) {
                inferredType = "@CSS_STYLE_DECL";
            } else if (baseToken.equals("@RESPONSE")) {
                inferredType = "@RESPONSE";
            } else if (baseToken.equals("@DOM_EVENT") || baseToken.startsWith("@DOM_EVENT:")) {
                inferredType = "@DOM_EVENT";
            } else if (baseToken.equals("@NODE_LIST")) {
                inferredType = "@NODE_LIST";
            } else if (baseToken.startsWith("@OBJECT_LITERAL:")) {
                inferredType = "@INLINE_SHAPE:" + baseToken.substring(16);
            } else if (baseToken.startsWith("@UNION_TYPES:")
                    || baseToken.startsWith("@INLINE_SHAPE:")
                    || baseToken.startsWith("@INLINE_SHAPE_NODE:")
                    || baseToken.startsWith("@INLINE_TS_OBJECT:")
                    || baseToken.equals("@ERROR")
                    || baseToken.equals("@OBJECT")
                    || baseToken.equals("@PROMISE")
                    || baseToken.startsWith("@PROMISE<")
                    || baseToken.equals("@NULL")
                    || baseToken.equals("@UNDEFINED")) {
                inferredType = baseToken;
            } else if ("document".equals(baseToken)) {
                inferredType = "@DOCUMENT";
            } else if ("window".equals(baseToken)) {
                inferredType = "@WINDOW";
            } else if ("fetch".equals(baseToken)) {
                inferredType = "@PROMISE<@RESPONSE>";
            } else {
                if (cachedTree != null && cachedScopeTree != null) {
                    int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                    int[] resolved = cachedScopeTree.lookupSymbol(baseToken, currentScope, dotPos, cachedTree);
                    if (resolved != null) {
                        int declNodeId = resolved[1];
                        activeNodeId = declNodeId;
                        if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_CLASS_DECL) {
                            inferredType = baseToken;
                        } else if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_PARAM) {
                            inferredType = inferCallbackParamType(baseToken, dotPos, text);
                            if (inferredType == null) {
                                String paramAnn = cachedTree.nodeTypeAnn[declNodeId];
                                if (paramAnn != null && !paramAnn.isEmpty()) {
                                    inferredType = paramAnn;
                                }
                            }
                        } else {
                            String typeAnn = cachedTree.nodeTypeAnn[declNodeId];
                            if (typeAnn != null && !typeAnn.isEmpty()) {
                                inferredType = typeAnn;
                            }
                        }
                    }
                }

                if (inferredType == null) {
                    inferredType = varTypeMap.get(baseToken);
                }

                if (inferredType == null) {
                    inferredType = inferCallbackParamType(baseToken, dotPos, text);
                }

                if (inferredType == null && isScopedHtmlId(baseToken)
                        && (cachedTree == null || cachedScopeTree == null
                        || cachedScopeTree.lookupSymbol(baseToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree) == null)) {
                    inferredType = "@DOM_ELEMENT";
                }

                if ((inferredType == null || "@ARRAY".equals(inferredType)) && cachedTree != null && cachedScopeTree != null) {
                    int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                    int[] resolved = cachedScopeTree.lookupSymbol(baseToken, currentScope, dotPos, cachedTree);
                    if (resolved != null && resolved[1] > 0 && resolved[1] < cachedTree.nodeCount
                            && cachedTree.nodeType[resolved[1]] == JsSyntaxTree.N_VAR_DECL) {
                        int declAfterName = Math.min(text.length(), cachedTree.nodeStart[resolved[1]] + baseToken.length());
                        inferVariableType(text, declAfterName, baseToken, text.length(), cachedTree, cachedScopeTree, varTypeMap);
                        String mapType = varTypeMap.get(baseToken);
                        if (mapType != null) {
                            inferredType = mapType;
                        }
                    }
                }
                if (inferredType != null && (inferredType.startsWith("@ELEMENT_OF:") || inferredType.startsWith("@AWAIT_ELEMENT_OF:"))) {
                    inferredType = resolveElementType(text, inferredType, dotPos);
                }
                if (inferredType == null) {
                    if (baseIsMethod && JsStandardLibrary.PROMISE_FUNCTIONS.contains(baseToken)) {
                        inferredType = "@PROMISE";
                    } else if (baseIsMethod && "getComputedStyle".equals(baseToken)) {
                        inferredType = "@CSS_STYLE_DECL";
                    } else if (baseIsMethod && JsStandardLibrary.CHAIN_RETURN_TYPES.containsKey(baseToken)) {
                        String baseChainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(baseToken);
                        if (baseChainType != null) inferredType = "@" + baseChainType.toUpperCase();
                    } else if (!baseIsMethod) {
                        ProjectSymbolIndex symIdx = ProjectSymbolIndex.getInstance();
                        if (symIdx.getDependencyMembers().containsKey(baseToken) || symIdx.getDependencyExports().containsKey(baseToken)) {
                            inferredType = "module:" + baseToken;
                        }
                    }
                }

                String importAnn = (inferredType != null && (inferredType.startsWith("@IMPORT:") || inferredType.startsWith("@REQUIRE:") || inferredType.startsWith("@REQUIRE_PROP:")))
                        ? inferredType : null;
                if (importAnn != null) {
                    baseImportAnn = importAnn;
                }

                boolean isGenericObjectType = inferredType == null
                        || "@OBJECT".equals(inferredType)
                        || "object".equalsIgnoreCase(inferredType)
                        || "@ANY".equals(inferredType)
                        || "any".equalsIgnoreCase(inferredType);

                if (importAnn == null && cachedTree != null && cachedScopeTree != null && isGenericObjectType) {
                    int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                    int[] resolved = cachedScopeTree.lookupSymbol(baseToken, currentScope, dotPos, cachedTree);
                    if (resolved != null) {
                        int declNodeId = resolved[1];
                        String typeAnn = cachedTree.nodeTypeAnn[declNodeId];

                        if (typeAnn != null && (typeAnn.startsWith("@IMPORT:") || typeAnn.startsWith("@REQUIRE:") || typeAnn.startsWith("@REQUIRE_PROP:"))) {
                            importAnn = typeAnn;
                            baseImportAnn = typeAnn;
                        } else {
                            activeNodeId = declNodeId;
                            if (cachedTree.shapeTable.containsKey(declNodeId)) {
                                inferredType = "@INLINE_SHAPE_NODE:" + declNodeId;
                            } else if (isGenericObjectType) {
                                int objLit = findChildObjectLiteral(cachedTree, declNodeId);
                                if (objLit > 0) {
                                    activeNodeId = objLit;
                                    inferredType = "@INLINE_SHAPE_NODE:" + objLit;
                                } else if (cachedTree.nodeTypeAnn[declNodeId] != null) {
                                    inferredType = cachedTree.nodeTypeAnn[declNodeId];
                                }
                            }
                            if (inferredType != null && (inferredType.startsWith("@ELEMENT_OF:") || inferredType.startsWith("@AWAIT_ELEMENT_OF:"))) {
                                inferredType = resolveElementType(text, inferredType, dotPos);
                            }
                            if (inferredType == null || inferredType.startsWith("@DESTRUCTURE_PROP:")) {
                                int parentId = cachedTree.nodeParent[declNodeId];
                                if (parentId != 0 && "{destructure}".equals(cachedTree.nodeName[parentId])) {
                                    inferredType = resolveDestructuredType(cachedTree, cachedScopeTree, declNodeId, dotPos, 0);
                                    if (inferredType != null && inferredType.startsWith("@INLINE_SHAPE_NODE:")) {
                                        try {
                                            activeNodeId = Integer.parseInt(inferredType.substring(19));
                                        } catch (NumberFormatException ignored) {}
                                    }
                                }
                            }

                            if (inferredType == null) {
                                String[] shape = cachedTree.shapeTable.get(declNodeId);
                                if (shape != null) {
                                    inferredType = "@INLINE_SHAPE_NODE:" + declNodeId;
                                }
                            }

                            if ("@PROMISE".equals(inferredType)) {
                                int type = cachedTree.nodeType[declNodeId];
                                if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC || type == JsSyntaxTree.N_METHOD) {
                                    String[] shape = findReturnShapeDFS(declNodeId);
                                    if (shape != null) {
                                        inferredType = "@PROMISE_INLINE_SHAPE:" + String.join(",", shape);
                                    }
                                }
                            }
                        }
                    }
                }

                if (importAnn != null) {
                    ResolvedSymbol res = resolveImport(importAnn);
                    if (res != null) {
                        activeTree = res.tree;
                        activeNodeId = res.nodeId;
                        isNamespace = res.isNamespace;
                        inferredType = res.typeAnn;
                        if (!isNamespace && activeTree != null && activeNodeId > 0) {
                            if (activeTree.nodeType[activeNodeId] == JsSyntaxTree.N_CLASS_DECL
                                    || activeTree.nodeType[activeNodeId] == JsSyntaxTree.N_INTERFACE) {
                                String declName = activeTree.nodeName[activeNodeId];
                                if (declName != null && !declName.isEmpty()) {
                                    inferredType = declName;
                                }
                            } else if (activeTree.shapeTable.containsKey(activeNodeId)) {
                                inferredType = "@INLINE_SHAPE_NODE:" + activeNodeId;
                            } else {
                                int objLit = findChildObjectLiteral(activeTree, activeNodeId);
                                if (objLit > 0) {
                                    activeNodeId = objLit;
                                    inferredType = "@INLINE_SHAPE_NODE:" + activeNodeId;
                                } else if (inferredType == null) {
                                    inferredType = activeTree.nodeTypeAnn[activeNodeId];
                                }
                            }
                        }
                    } else {
                        String depPkg = null;
                        if (importAnn.startsWith("@IMPORT:")) {
                            int colon = importAnn.indexOf(':', 8);
                            if (colon != -1) depPkg = importAnn.substring(8, colon);
                        } else if (importAnn.startsWith("@REQUIRE:")) {
                            depPkg = importAnn.substring(9);
                        } else if (importAnn.startsWith("@REQUIRE_PROP:")) {
                            int colon = importAnn.indexOf(':', 14);
                            if (colon != -1) depPkg = importAnn.substring(14, colon);
                        }
                        if (depPkg != null) {
                            inferredType = "module:" + depPkg;
                        }
                    }
                }

                if (baseIsMethod && activeTree != null && activeNodeId > 0) {
                    String retType = findReturnTypeForDeclNode(activeTree, activeTree == cachedTree ? text : null, activeNodeId);
                    if (retType != null && !retType.isEmpty()) {
                        inferredType = retType;
                        if (retType.startsWith("@INLINE_SHAPE_NODE:")) {
                            try {
                                activeNodeId = Integer.parseInt(retType.substring(19));
                            } catch (NumberFormatException ignored) {}
                        }
                    }
                }

                if (cachedTree != null && !baseIsMethod) {
                    String narrowed = findNarrowedTypeForSymbol(cachedTree, text, baseToken, dotPos);
                    if (narrowed != null) {
                        inferredType = narrowed;
                    }
                }

                inferredType = normalizeTypeScriptType(inferredType);

                // Resolve imported type aliases/interfaces/classes referenced by name (e.g. `const spec: OrderSpec`, `new InvoiceBuilder()`)
                if (inferredType != null && !inferredType.startsWith("@") && !inferredType.startsWith("module:")
                        && activeTree == cachedTree && cachedTree != null && cachedScopeTree != null) {
                    int[] typeSym = cachedScopeTree.lookupSymbol(inferredType, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree);
                    if (typeSym != null && typeSym[1] > 0 && typeSym[1] < cachedTree.nodeCount) {
                        String symAnn = cachedTree.nodeTypeAnn[typeSym[1]];
                        if (symAnn != null && (symAnn.startsWith("@IMPORT:") || symAnn.startsWith("@REQUIRE:") || symAnn.startsWith("@REQUIRE_PROP:"))) {
                            ResolvedSymbol impType = resolveImport(symAnn);
                            if (impType != null && impType.tree != null) {
                                activeTree = impType.tree;
                                activeNodeId = impType.nodeId;
                            }
                        }
                    }
                }
            }

            // resolve the chain
            for (int k = 1; k < chain.size(); k++) {
                String member = chain.get(k);

                if (inferredType != null && inferredType.startsWith("@UNION_TYPES:")) {
                    inferredType = resolveUnionStepType(inferredType, member, activeTree, dotPos);
                    continue;
                }

                if (member.equals("!AWAIT")) {
                    inferredType = unwrapPromiseInternalType(inferredType);
                    continue;
                }

                if (member.startsWith("!THEN:")) {
                    String args = member.substring(6);
                    if (inferredType != null && inferredType.startsWith("@PROMISE_INLINE_SHAPE:")) {
                        if (isArrowIdentity(args)) {
                            // identity
                        } else if (args.contains("=>")) {
                            String afterArrow = args.substring(args.indexOf("=>") + 2).trim();
                            if (afterArrow.startsWith("(") && afterArrow.endsWith(")"))
                                afterArrow = afterArrow.substring(1, afterArrow.length() - 1).trim();
                            if (afterArrow.startsWith("{")) {
                                List<String> keys = extractObjectKeys(afterArrow, true);
                                inferredType = "@PROMISE_INLINE_SHAPE:" + String.join(",", keys);
                            } else inferredType = "@PROMISE";
                        } else inferredType = "@PROMISE";
                    } else if (inferredType != null && inferredType.startsWith("@PROMISE_OF_TS:")) {
                        // Preserves promise wrapper type
                    } else inferredType = "@PROMISE";
                    continue;
                }

                boolean isMethod = member.endsWith("()");
                String memberName = isMethod ? member.substring(0, member.length() - 2) : member;

                // Document methods and root element properties
                if ("@DOCUMENT".equals(inferredType) || "document".equals(inferredType) || (inferredType == null && "document".equals(baseToken))) {
                    if (memberName.equals("getElementById") || memberName.equals("querySelector") || memberName.equals("createElement")
                            || memberName.equals("closest") || memberName.equals("parentElement")
                            || memberName.equals("body") || memberName.equals("documentElement")
                            || memberName.equals("head") || memberName.equals("activeElement")) {
                        inferredType = "@DOM_ELEMENT";
                        continue;
                    }
                    if (memberName.equals("querySelectorAll") || memberName.equals("getElementsByClassName") || memberName.equals("getElementsByTagName")) {
                        inferredType = "@NODE_LIST";
                        continue;
                    }
                }

                if ("@WINDOW".equals(inferredType) || "window".equals(baseToken)) {
                    if (memberName.equals("getComputedStyle")) {
                        inferredType = "@CSS_STYLE_DECL";
                        continue;
                    }
                    if (memberName.equals("document")) {
                        inferredType = "@DOCUMENT";
                        continue;
                    }
                }

                // DOM element member chaining
                if ("@DOM_ELEMENT".equals(inferredType) || (inferredType != null && inferredType.startsWith("@DOM_ELEMENT:"))) {
                    if (memberName.equals("classList")) {
                        inferredType = "@DOM_TOKEN_LIST";
                        continue;
                    }
                    if (memberName.equals("style")) {
                        inferredType = "@CSS_STYLE_DECL";
                        continue;
                    }
                    if (memberName.equals("dataset")) {
                        inferredType = "@DOM_DATASET";
                        continue;
                    }
                    if (memberName.equals("closest") || memberName.equals("parentElement") || memberName.equals("firstElementChild")
                            || memberName.equals("lastElementChild") || memberName.equals("nextElementSibling") || memberName.equals("previousElementSibling")
                            || memberName.equals("querySelector") || memberName.equals("cloneNode")) {
                        inferredType = "@DOM_ELEMENT";
                        continue;
                    }
                    if (memberName.equals("querySelectorAll") || memberName.equals("children") || memberName.equals("childNodes")) {
                        inferredType = "@NODE_LIST";
                        continue;
                    }
                    if (memberName.equals("getAttribute") || memberName.equals("innerHTML") || memberName.equals("outerHTML")
                            || memberName.equals("textContent") || memberName.equals("innerText") || memberName.equals("id")
                            || memberName.equals("className") || memberName.equals("tagName") || memberName.equals("value")) {
                        inferredType = "@STRING";
                        continue;
                    }
                    if (memberName.equals("offsetWidth") || memberName.equals("offsetHeight") || memberName.equals("clientWidth")
                            || memberName.equals("clientHeight") || memberName.equals("scrollWidth") || memberName.equals("scrollHeight")) {
                        inferredType = "@NUMBER";
                        continue;
                    }
                    if (memberName.equals("hasAttribute") || memberName.equals("contains") || memberName.equals("matches")
                            || memberName.equals("checked") || memberName.equals("disabled") || memberName.equals("hidden")) {
                        inferredType = "@BOOLEAN";
                        continue;
                    }
                }

                // DOM Token list member chaining
                if ("@DOM_TOKEN_LIST".equals(inferredType) || "@CLASSLIST".equals(inferredType)) {
                    if (memberName.equals("value")) {
                        inferredType = "@STRING";
                        continue;
                    }
                    if (memberName.equals("length")) {
                        inferredType = "@NUMBER";
                        continue;
                    }
                    if (memberName.equals("contains") || memberName.equals("supports")) {
                        inferredType = "@BOOLEAN";
                        continue;
                    }
                }

                // DOM Event member chaining (e.g. ev.target.style.)
                if ("@DOM_EVENT".equals(inferredType) || (inferredType != null && inferredType.startsWith("@DOM_EVENT:"))) {
                    if ("target".equals(memberName) || "currentTarget".equals(memberName)
                            || "srcElement".equals(memberName) || "relatedTarget".equals(memberName)) {
                        inferredType = "@DOM_ELEMENT";
                        continue;
                    }
                    if ("type".equals(memberName)) {
                        inferredType = "@STRING";
                        continue;
                    }
                    if ("timeStamp".equals(memberName) || "clientX".equals(memberName) || "clientY".equals(memberName)
                            || "pageX".equals(memberName) || "pageY".equals(memberName) || "keyCode".equals(memberName)) {
                        inferredType = "@NUMBER";
                        continue;
                    }
                    if ("bubbles".equals(memberName) || "cancelable".equals(memberName) || "defaultPrevented".equals(memberName)) {
                        inferredType = "@BOOLEAN";
                        continue;
                    }
                }

                // CSS style declaration
                if ("@CSS_STYLE_DECL".equals(inferredType)) {
                    if (memberName.equals("length")) {
                        inferredType = "@NUMBER";
                        continue;
                    }
                    if (!memberName.equals("setProperty") && !memberName.equals("removeProperty") && !memberName.equals("item")) {
                        inferredType = "@STRING";
                        continue;
                    }
                }

                // Response member chaining
                if ("@RESPONSE".equals(inferredType) || "response".equalsIgnoreCase(inferredType)) {
                    if (memberName.equals("json")) {
                        inferredType = "@JSON_DATA";
                        continue;
                    }
                    if (memberName.equals("text")) {
                        inferredType = "@STRING";
                        continue;
                    }
                    if (memberName.equals("blob")) {
                        inferredType = "@BLOB";
                        continue;
                    }
                    if (memberName.equals("formData")) {
                        inferredType = "@FORMDATA";
                        continue;
                    }
                    if (memberName.equals("headers")) {
                        inferredType = "@HEADERS";
                        continue;
                    }
                    if (memberName.equals("status")) {
                        inferredType = "@NUMBER";
                        continue;
                    }
                    if (memberName.equals("ok") || memberName.equals("redirected")) {
                        inferredType = "@BOOLEAN";
                        continue;
                    }
                }

                // NodeList member chaining
                if ("@NODE_LIST".equals(inferredType) || "nodelist".equalsIgnoreCase(inferredType)) {
                    if (memberName.startsWith("[") || memberName.equals("item")) {
                        inferredType = "@DOM_ELEMENT";
                        continue;
                    }
                    if (memberName.equals("length")) {
                        inferredType = "@NUMBER";
                        continue;
                    }
                }

                if (memberName.startsWith("[")) {
                    if (inferredType != null && inferredType.startsWith("@ARRAY_OF_TS:")) {
                        inferredType = normalizeTypeScriptType(inferredType.substring(13));
                        continue;
                    }
                    if (inferredType != null && inferredType.startsWith("@ARRAY_OF_INLINE_SHAPE:")) {
                        inferredType = "@INLINE_SHAPE:" + inferredType.substring(23);
                        continue;
                    }
                    if (inferredType != null && inferredType.equals("@ARRAY_OF_NUMBER")) {
                        inferredType = "@NUMBER";
                        continue;
                    }
                    if (inferredType != null && inferredType.equals("@ARRAY_OF_STRING")) {
                        inferredType = "@STRING";
                        continue;
                    }
                    if (inferredType != null && inferredType.equals("@ARRAY_OF_BOOLEAN")) {
                        inferredType = "@BOOLEAN";
                        continue;
                    }
                    if (inferredType != null && inferredType.equals("@ARRAY")) {
                        inferredType = "@ANY";
                        continue;
                    }
                    if (inferredType != null && inferredType.startsWith("@TUPLE_OF_TS:")) {
                        String tupleData = inferredType.substring(13);
                        String idxStr = memberName.substring(1, memberName.length() - (memberName.endsWith("]") ? 1 : 0)).trim();
                        List<String> elems = splitTopLevelCommas(tupleData);
                        try {
                            int idx = Integer.parseInt(idxStr);
                            if (idx >= 0 && idx < elems.size()) {
                                inferredType = normalizeTypeScriptType(elems.get(idx).trim());
                            } else {
                                inferredType = "@ANY";
                            }
                        } catch (NumberFormatException e) {
                            inferredType = !elems.isEmpty() ? normalizeTypeScriptType(elems.get(0).trim()) : "@ANY";
                        }
                        continue;
                    }
                    if (activeTree != null && activeNodeId > 0) {
                        int childObj = findChildObjectLiteral(activeTree, activeNodeId);
                        if (childObj > 0) {
                            String rawKey = memberName.substring(1, memberName.length() - (memberName.endsWith("]") ? 1 : 0)).trim();
                            String staticKey = null;
                            if ((rawKey.startsWith("'") && rawKey.endsWith("'")) || (rawKey.startsWith("\"") && rawKey.endsWith("\""))) {
                                staticKey = rawKey.substring(1, rawKey.length() - 1).trim();
                            }
                            if (staticKey != null) {
                                int propNode = findPropertyNodeId(activeTree, childObj, staticKey);
                                if (propNode > 0) {
                                    int nestedObj = findChildObjectLiteral(activeTree, propNode);
                                    if (nestedObj > 0) {
                                        activeNodeId = nestedObj;
                                        inferredType = "@INLINE_SHAPE_NODE:" + nestedObj;
                                    } else if (activeTree.nodeTypeAnn[propNode] != null) {
                                        inferredType = activeTree.nodeTypeAnn[propNode];
                                    } else {
                                        inferredType = "@ANY";
                                    }
                                    continue;
                                }
                            } else {
                                int idxSig = findPropertyNodeId(activeTree, childObj, "{index_signature}");
                                if (idxSig > 0 && activeTree.nodeTypeAnn[idxSig] != null) {
                                    inferredType = normalizeTypeScriptType(activeTree.nodeTypeAnn[idxSig]);
                                    continue;
                                }
                                Set<String> propTypes = new LinkedHashSet<>();
                                int pChild = activeTree.nodeChild[childObj];
                                int pLoop = 0;
                                while (pChild > 0 && pChild < activeTree.nodeCount && ++pLoop <= activeTree.nodeCount) {
                                    if (activeTree.nodeType[pChild] == JsSyntaxTree.N_PROPERTY || activeTree.nodeType[pChild] == JsSyntaxTree.N_METHOD) {
                                        String pAnn = activeTree.nodeTypeAnn[pChild];
                                        if (pAnn != null && !pAnn.isEmpty()) {
                                            propTypes.add(pAnn);
                                        } else {
                                            int nestedObj = findChildObjectLiteral(activeTree, pChild);
                                            if (nestedObj > 0) {
                                                propTypes.add("@INLINE_SHAPE_NODE:" + nestedObj);
                                            }
                                        }
                                    }
                                    pChild = activeTree.nodeSibling[pChild];
                                }
                                if (propTypes.size() == 1) {
                                    inferredType = propTypes.iterator().next();
                                    continue;
                                } else if (propTypes.size() > 1) {
                                    inferredType = "@UNION_TYPES:" + String.join(",", propTypes);
                                    continue;
                                }
                            }
                        }
                    }
                    inferredType = "@ANY";
                    continue;
                }

            if (isNamespace && activeTree != null) {
                    int expNode = findExportInTree(activeTree, memberName);
                    if (expNode > 0) {
                        activeNodeId = expNode;
                        isNamespace = false;
                        if (isMethod) {
                            int retObj = findReturnObjectLiteralNode(activeTree, expNode);
                            if (retObj > 0) {
                                activeNodeId = retObj;
                                inferredType = "@INLINE_SHAPE_NODE:" + retObj;
                            } else {
                                String[] retShape = findReturnShapeDFS(activeTree, expNode);
                                if (retShape != null)
                                    inferredType = "@INLINE_SHAPE:" + String.join(",", retShape);
                                else inferredType = "@ANY";
                            }
                        } else {
                            if (activeTree.nodeTypeAnn[expNode] != null && activeTree.nodeTypeAnn[expNode].startsWith("@ARRAY")) {
                                inferredType = activeTree.nodeTypeAnn[expNode];
                            } else if (activeTree.shapeTable.containsKey(expNode)) {
                                inferredType = "@INLINE_SHAPE_NODE:" + expNode;
                            } else {
                                int objLit = findChildObjectLiteral(activeTree, expNode);
                                if (objLit > 0) {
                                    activeNodeId = objLit;
                                    inferredType = "@INLINE_SHAPE_NODE:" + activeNodeId;
                                } else if (activeTree.nodeTypeAnn[expNode] != null) {
                                    inferredType = activeTree.nodeTypeAnn[expNode];
                                } else {
                                    inferredType = "@ANY";
                                }
                            }
                        }
                    } else {
                        inferredType = "@ANY";
                    }
                    continue;
                }

                if (inferredType != null && inferredType.startsWith("@INLINE_SHAPE_NODE:") && activeTree != null) {
                    int nodeId = inferredType.startsWith("@INLINE_SHAPE_NODE:")
                            ? Integer.parseInt(inferredType.substring(19))
                            : (activeNodeId > 0 ? activeNodeId : 0);
                    int nestedNodeId = findPropertyNodeId(activeTree, nodeId, memberName);
                    if (nestedNodeId != 0) {
                        activeNodeId = nestedNodeId;
                        if (isMethod) {
                            int retObj = findReturnObjectLiteralNode(activeTree, nestedNodeId);
                            if (retObj > 0) {
                                activeNodeId = retObj;
                                inferredType = "@INLINE_SHAPE_NODE:" + retObj;
                            } else {
                                String[] retShape = findReturnShapeDFS(activeTree, nestedNodeId);
                                if (retShape != null) {
                                    inferredType = "@INLINE_SHAPE:" + String.join(",", retShape);
                                } else {
                                    String bodyRet = inferFunctionReturnTypeFromBody(activeTree, activeTree == cachedTree ? text : null, nestedNodeId);
                                    inferredType = (bodyRet != null) ? bodyRet : "@ANY";
                                }
                            }
                        } else {
                            if (activeTree.nodeTypeAnn[nestedNodeId] != null && activeTree.nodeTypeAnn[nestedNodeId].startsWith("@ARRAY")) {
                                inferredType = activeTree.nodeTypeAnn[nestedNodeId];
                            } else {
                                int childObj = findChildObjectLiteral(activeTree, nestedNodeId);
                                if (childObj != 0) {
                                    activeNodeId = childObj;
                                    inferredType = "@INLINE_SHAPE_NODE:" + childObj;
                                } else if (activeTree.shapeTable.containsKey(nestedNodeId)) {
                                    inferredType = "@INLINE_SHAPE_NODE:" + nestedNodeId;
                                } else if (activeTree.nodeTypeAnn[nestedNodeId] != null) {
                                    inferredType = activeTree.nodeTypeAnn[nestedNodeId];
                                } else {
                                    inferredType = "@ANY";
                                }
                            }
                        }
                    } else {
                        inferredType = "@ANY";
                    }
                    continue;
                }

                if (inferredType != null && inferredType.startsWith("@INLINE_TS_OBJECT:")) {
                    Map<String, String> propMap = extractObjectTypePropertyMap(inferredType.substring(18));
                    String memberType = propMap.get(memberName);
                    if (memberType != null) {
                        inferredType = normalizeTypeScriptType(memberType);
                    } else {
                        inferredType = "@ANY";
                    }
                    continue;
                }

                if (inferredType != null && (inferredType.startsWith("@ARRAY_OF_TS:") || inferredType.startsWith("@TUPLE_OF_TS:"))) {
                    String elemType = inferredType.startsWith("@ARRAY_OF_TS:") ? inferredType.substring(13) : inferredType.substring(13);
                    if (memberName.equals("find") || memberName.equals("pop") || memberName.equals("shift") || memberName.equals("at")) {
                        inferredType = normalizeTypeScriptType(elemType);
                    } else if (memberName.equals("filter") || memberName.equals("slice") || memberName.equals("concat") || memberName.equals("toReversed") || memberName.equals("toSorted")) {
                        // Preserves array wrapper type
                    } else {
                        String nextType = getBuiltinType("@ARRAY", memberName);
                        inferredType = nextType != null ? nextType : "@ANY";
                    }
                    continue;
                }

                if (inferredType != null && !inferredType.startsWith("@") && activeTree != null) {
                    String memberType = resolveMemberTypeFromAst(activeTree, inferredType, memberName);
                    if (memberType != null) {
                        inferredType = normalizeTypeScriptType(memberType);
                        continue;
                    }
                }

                if (inferredType != null && (inferredType.startsWith("@") || inferredType.equals("string") || inferredType.equals("array") || inferredType.equals("number") || inferredType.equals("boolean"))) {
                    String lookupType = inferredType.startsWith("@") ? inferredType : "@" + inferredType.toUpperCase();
                    String elementType = null;
                    if (inferredType.startsWith("@ARRAY_OF_INLINE_SHAPE:")) {
                        lookupType = "@ARRAY";
                        elementType = "@INLINE_SHAPE:" + inferredType.substring(23);
                    } else if (inferredType.equals("@ARRAY_OF_NUMBER")) {
                        lookupType = "@ARRAY";
                        elementType = "@NUMBER";
                    } else if (inferredType.equals("@ARRAY_OF_STRING")) {
                        lookupType = "@ARRAY";
                        elementType = "@STRING";
                    } else if (inferredType.equals("@ARRAY_OF_BOOLEAN")) {
                        lookupType = "@ARRAY";
                        elementType = "@BOOLEAN";
                    } else if (inferredType.equals("@ARRAY_OF_PROMISE")) {
                        lookupType = "@ARRAY";
                        elementType = "@PROMISE";
                    } else if (inferredType.startsWith("@ARRAY_OF_PROMISE_OF:")) {
                        lookupType = "@ARRAY";
                        elementType = inferredType.substring(21);
                    }
                    String nextType = getBuiltinType(lookupType, memberName);
                    if (nextType != null) {
                        if (nextType.equals("@ANY") && elementType != null && (memberName.equals("find") || memberName.equals("pop") || memberName.equals("shift") || memberName.equals("at"))) {
                            inferredType = elementType;
                        } else if (nextType.equals("@ARRAY") && elementType != null && (memberName.equals("map") || memberName.equals("filter") || memberName.equals("slice") || memberName.equals("concat") || memberName.equals("toReversed") || memberName.equals("toSorted"))) {
                            inferredType = inferredType.startsWith("@ARRAY_OF_") ? inferredType : "@ARRAY";
                        } else {
                            inferredType = nextType;
                        }
                    } else if (isMethod && JsStandardLibrary.CHAIN_RETURN_TYPES.containsKey(memberName)) {
                        String chainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(memberName);
                        if (chainType != null) {
                            inferredType = "@" + chainType.toUpperCase();
                        } else {
                            inferredType = "@ANY";
                        }
                    } else {
                        inferredType = "@ANY";
                    }
                } else if (isMethod && JsStandardLibrary.CHAIN_RETURN_TYPES.containsKey(memberName)) {
                    String chainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(memberName);
                    if (chainType != null) {
                        inferredType = "@" + chainType.toUpperCase();
                    } else {
                        inferredType = "@ANY";
                    }
                } else {
                    inferredType = "@ANY";
                }

                if ("@ANY".equals(inferredType) && !isMethod && cachedScopeTree != null && cachedTree != null) {
                    if (isPrecededByNewlineAfterDot(text, dotPos, memberName)) {
                        int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                        int[] sym = cachedScopeTree.lookupSymbol(memberName, currentScope, dotPos, cachedTree);
                        if (sym != null && sym[1] > 0 && sym[1] < cachedTree.nodeCount) {
                            String symType = cachedTree.nodeTypeAnn[sym[1]];
                            if (symType != null && !symType.isEmpty()) {
                                inferredType = symType;
                                activeNodeId = sym[1];
                                if (inferredType.startsWith("@ELEMENT_OF:") || inferredType.startsWith("@AWAIT_ELEMENT_OF:")) {
                                    inferredType = resolveElementType(text, inferredType, dotPos);
                                }
                            }
                        }
                    }
                }
            }

            if (isNamespace && activeTree != null) {
                List<CompletionItem> items = getMembersForNamespace(activeTree, word);
                if (!items.isEmpty()) return fuzzyFilter(items, word);
                if (baseImportAnn != null) {
                    String modPath = null;
                    if (baseImportAnn.startsWith("@REQUIRE:")) {
                        modPath = baseImportAnn.substring(9);
                    } else if (baseImportAnn.startsWith("@IMPORT:")) {
                        int colon = baseImportAnn.indexOf(':', 8);
                        if (colon != -1) modPath = baseImportAnn.substring(8, colon);
                    }
                    if (modPath != null && !modPath.isEmpty()) {
                        List<CompletionItem> modExports = ProjectSymbolIndex.getInstance().getExportsForPath(currentFile, modPath);
                        if (modExports != null && !modExports.isEmpty()) {
                            return fuzzyFilter(modExports, word);
                        }
                    }
                }
            }

            if (inferredType != null) {
                List<CompletionItem> typeItems = getTypeMembers(activeTree, inferredType, word);
                if (!typeItems.isEmpty()) {
                    // Return the full merged union surface when no filter prefix is typed yet
                    // so members from secondary branches are not dropped before typing begins.
                    if (inferredType.startsWith("@UNION_TYPES:") && (word == null || word.isEmpty())) {
                        return typeItems;
                    }
                    return fuzzyFilter(typeItems, word);
                }
            }

            if (inferredType != null && (inferredType.startsWith("@") || inferredType.equals("string") || inferredType.equals("array") || inferredType.equals("number") || inferredType.equals("boolean") || inferredType.equals("promise") || inferredType.startsWith("module:"))) {
                if (inferredType.startsWith("module:")) {
                    String modName = inferredType.substring(7);
                    List<CompletionItem> depExports = ProjectSymbolIndex.getInstance().getExportsForPath(currentFile, modName);
                    if (depExports != null && !depExports.isEmpty()) {
                        return fuzzyFilter(depExports, word);
                    }
                    List<CompletionItem> depMembers = ProjectSymbolIndex.getInstance().getDependencyMembers(currentFile, modName);
                    if (depMembers != null && !depMembers.isEmpty()) {
                        return fuzzyFilter(depMembers, word);
                    }
                } else if (inferredType.startsWith("@PROMISE") || inferredType.equals("promise")) {
                    String[] methods = JsStandardLibrary.PROTOTYPE_METHODS.get("promise");
                    if (methods != null)
                        return buildMemberList("Promise", methods, word, CompletionItem.Type.FUNCTION);
                } else if (inferredType.startsWith("@INLINE_SHAPE:")) {
                    String[] keys = inferredType.substring(14).split(",");
                    List<CompletionItem> shapeMembers = new ArrayList<>();
                    for (String key : keys) {
                        if (!key.isEmpty()) {
                            CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
                            ci.setReplaceLength(word.length());
                            shapeMembers.add(ci);
                        }
                    }
                    if (!shapeMembers.isEmpty()) return fuzzyFilter(shapeMembers, word);
                } else if (inferredType.startsWith("@INLINE_SHAPE_NODE:") && activeTree != null) {
                    int targetNode = activeNodeId > 0 ? activeNodeId : Integer.parseInt(inferredType.substring(19));
                    List<CompletionItem> shapeMembers = getMembersForNode(activeTree, targetNode, word);
                    if (!shapeMembers.isEmpty()) return fuzzyFilter(shapeMembers, word);
                } else {
                    String typeName = (inferredType.startsWith("@ARRAY_OF_") || inferredType.startsWith("@TUPLE_OF_")) ? "array" : (inferredType.startsWith("@") ? inferredType.substring(1).toLowerCase() : inferredType.toLowerCase());
                    String[] methods = JsStandardLibrary.PROTOTYPE_METHODS.get(typeName);
                    if (methods != null) {
                        return buildMemberList(typeName, methods, word, CompletionItem.Type.FUNCTION);
                    }
                    if (methods == null && ("any".equals(typeName) || "unknown".equals(typeName) || "undefined".equals(typeName)
                            || "null".equals(typeName) || "never".equals(typeName) || "void".equals(typeName) || "object".equals(typeName))) {
                        String initType = null;
                        if (activeNodeId == 0 && cachedTree != null) {
                            for (int i = 1; i < cachedTree.nodeCount; i++) {
                                if (baseToken.equals(cachedTree.nodeName[i]) &&
                                        (cachedTree.nodeType[i] == JsSyntaxTree.N_VAR_DECL || cachedTree.nodeType[i] == JsSyntaxTree.N_PARAM)) {
                                    activeNodeId = i;
                                    break;
                                }
                            }
                        }
                        if (activeNodeId > 0 && activeNodeId < cachedTree.nodeCount) {
                            int declPos = cachedTree.nodeEnd[activeNodeId];
                            if (declPos > 0 && declPos <= text.length()) {
                                int eqIdx = text.indexOf('=', cachedTree.nodeStart[activeNodeId]);
                                if (eqIdx > 0 && eqIdx < declPos) {
                                    String rhs = text.substring(eqIdx + 1, declPos).trim();
                                    initType = JsTypeInference.inferFromText(rhs, cachedTree, cachedScopeTree, varTypeMap);
                                }
                            }
                        }
                        if (initType != null) {
                            String normType = initType.startsWith("@") ? initType.substring(1).toLowerCase() : initType.toLowerCase();
                            if (normType.startsWith("array_of_") || normType.startsWith("tuple_of_")) normType = "array";
                            String[] specificMethods = JsStandardLibrary.PROTOTYPE_METHODS.get(normType);
                            if (specificMethods != null) {
                                return buildMemberList(normType, specificMethods, word, CompletionItem.Type.FUNCTION);
                            }
                        }
                    }
                }
            } else if (inferredType != null) {
                if (inferredType.startsWith("module:")) {
                    String path = inferredType.substring(7);
                    List<CompletionItem> exports = ProjectSymbolIndex.getInstance().getExportsForPath(currentFile, path);
                    List<CompletionItem> members = ProjectSymbolIndex.getInstance().getDependencyMembers().get(path);
                    Map<String, CompletionItem> merged = new LinkedHashMap<>();
                    int rLen = word != null ? word.length() : 0;
                    if (exports != null) {
                        for (CompletionItem ci : exports) {
                            String key = getBaseMemberName(ci.getLabel());
                            if (!key.isEmpty()) {
                                CompletionItem copy = new CompletionItem(ci);
                                copy.setReplaceLength(rLen);
                                merged.put(key, copy);
                            }
                        }
                    }
                    if (members != null) {
                        for (CompletionItem ci : members) {
                            String key = getBaseMemberName(ci.getLabel());
                            if (!key.isEmpty() && !merged.containsKey(key)) {
                                CompletionItem copy = new CompletionItem(ci);
                                copy.setReplaceLength(rLen);
                                merged.put(key, copy);
                            }
                        }
                    }
                    if (!merged.isEmpty()) return fuzzyFilter(new ArrayList<>(merged.values()), word);
                }

                // Check if it's a class name — return class members
                List<CompletionItem> classMembers = ProjectSymbolIndex.getInstance().getClassMembers(inferredType);
                List<CompletionItem> localMembers = getLocalClassMembers(inferredType);
                if (!classMembers.isEmpty() || !localMembers.isEmpty()) {
                    Map<String, CompletionItem> merged = new LinkedHashMap<>();
                    for (CompletionItem item : localMembers) {
                        String key = getBaseMemberName(item.getLabel());
                        if (!key.isEmpty()) {
                            merged.put(key, item);
                        }
                    }
                    for (CompletionItem item : classMembers) {
                        String key = getBaseMemberName(item.getLabel());
                        if (!key.isEmpty() && !merged.containsKey(key)) {
                            merged.put(key, item);
                        }
                    }
                    List<CompletionItem> result = new ArrayList<>(merged.values());
                    return fuzzyFilter(result, word);
                }

                // Check if it's an interface in activeTree
                if (activeTree != null) {
                    for (int i = 1; i < activeTree.nodeCount; i++) {
                        int id = activeTree.nodesByOffset != null && i < activeTree.nodesByOffset.length ? activeTree.nodesByOffset[i] : i;
                        if (activeTree.nodeType[id] == JsSyntaxTree.N_INTERFACE && inferredType.equals(activeTree.nodeName[id])) {
                            List<CompletionItem> ifaceMembers = new ArrayList<>();
                            int childId = activeTree.nodeChild[id];
                            int childLoop = 0;
                            while (childId > 0 && childId < activeTree.nodeCount && ++childLoop <= activeTree.nodeCount) {
                                if (activeTree.nodeType[childId] == JsSyntaxTree.N_PROPERTY || activeTree.nodeType[childId] == JsSyntaxTree.N_METHOD) {
                                    String mem = activeTree.nodeName[childId];
                                    if (mem != null) {
                                        CompletionItem ci = new CompletionItem(mem, mem, "Interface Member", CompletionItem.Type.VALUE, 0);
                                        ci.setReplaceLength(word.length());
                                        ifaceMembers.add(ci);
                                    }
                                }
                                childId = activeTree.nodeSibling[childId];
                            }
                            if (!ifaceMembers.isEmpty()) return fuzzyFilter(ifaceMembers, word);
                        }
                    }
                }
            }
        }

        // Direct npm dependency package member completions (e.g. `lodash.` or `axios.`)
        List<CompletionItem> depExports = ProjectSymbolIndex.getInstance().getExportsForPath(currentFile, objectToken);
        if (depExports != null && !depExports.isEmpty()) {
            return fuzzyFilter(depExports, word);
        }
        List<CompletionItem> depMembers = ProjectSymbolIndex.getInstance().getDependencyMembers().get(objectToken);
        if (depMembers != null && !depMembers.isEmpty()) {
            return fuzzyFilter(depMembers, word);
        }

        // Layer 3: Cross-file imported symbols via WorkspaceIndexService binary index
        List<CompletionItem> layer3 = resolveCrossFileImportMembers(baseToken, baseIsMethod, word, text, dotPos);
        if (layer3 != null && !layer3.isEmpty()) {
            return layer3;
        }

        // Layer 4: Same-file dynamic usage member completions
        List<CompletionItem> layer4 = resolveDynamicUsageMembers(text, dotPos, baseToken, word);
        if (layer4 != null && !layer4.isEmpty()) {
            return layer4;
        }

        // Layer 5: Clean fallback (strictly empty list, zero keywords/globals)
        return new ArrayList<>();
    }

    /**
     * Builds a member completion list.
     * InsertText is ONLY the member name (never "namespace.member") so the cursor-already-past-dot
     * insertion in {@code CodeEditText.insertCompletion} puts the right text after the dot.
     */
    private List<CompletionItem> buildMemberList(String ns, String[] methods, String word, CompletionItem.Type defaultType) {
        if (methods == null) return new ArrayList<>();
        List<CompletionItem> items = new ArrayList<>();
        for (String m : methods) {
            m = m.trim();
            if (m.isEmpty()) continue;
            boolean isProp = KNOWN_PROPERTY_NAMES.contains(m);
            boolean isConstant = isProp || m.equals(m.toUpperCase()) || m.equals("length") || m.equals("size")
                    || Character.isUpperCase(m.charAt(0));

            JsStandardLibrary.SignatureInfo sig = JsStandardLibrary.getBuiltinSignature(ns != null ? ns + "." + m : m, ns);
            if (sig == null) {
                sig = JsStandardLibrary.getBuiltinSignature(m, ns);
            }

            String insert;
            CompletionItem.Type type;
            String detail;
            String doc = "";

            if (isConstant) {
                insert = m;
                type = CompletionItem.Type.VALUE;
                detail = ns + (isProp ? " property" : " member");
            } else if (sig != null && sig.getSnippetTemplate() != null && !sig.getSnippetTemplate().isEmpty()) {
                insert = sig.getSnippetTemplate();
                type = CompletionItem.Type.SNIPPET;
                detail = sig.detail != null ? sig.detail : (ns + " member");
                doc = sig.doc;
            } else {
                insert = m + "()";
                type = CompletionItem.Type.SNIPPET;
                detail = (sig != null && sig.detail != null) ? sig.detail : (ns + " member");
                if (sig != null) doc = sig.doc;
            }

            CompletionItem ci = new CompletionItem(m, insert, detail, type, 0);
            if (type == CompletionItem.Type.SNIPPET || com.cocode.vcode.ide.core.snippet.TextMateSnippetParser.containsSnippetSyntax(insert)) {
                ci.setSnippet(true);
                ci.setInsertTextFormat(com.cocode.vcode.ide.core.lsp.model.InsertTextFormat.SNIPPET);
            }
            String richDoc = com.cocode.vcode.ide.core.language.js.JsDocumentationProvider.resolveMemberDoc(ns, m, "javascript");
            if (richDoc != null && !richDoc.isEmpty()) {
                doc = richDoc;
            }
            if (doc != null && !doc.isEmpty()) {
                ci.setDocumentation(doc);
                com.cocode.vcode.ide.core.completion.staticdata.StreamingCompletionReader.registerDocumentation("js_member", m, doc);
            }
            if ("length".equals(m) || "size".equals(m)) {
                ci.setProximityBoost(160);
            } else {
                ci.setProximityBoost(140);
            }
            ci.setReplaceLength(word != null ? word.length() : 0);
            items.add(ci);
        }
        if (ns != null && (ns.equalsIgnoreCase("array") || ns.equalsIgnoreCase("string"))) {
            boolean hasLength = false;
            for (CompletionItem ci : items) {
                if ("length".equals(ci.getLabel())) {
                    hasLength = true;
                    break;
                }
            }
            if (!hasLength) {
                CompletionItem len = new CompletionItem("length", "length", ns + " property", CompletionItem.Type.VALUE, 0);
                len.setProximityBoost(160);
                len.setReplaceLength(word != null ? word.length() : 0);
                items.add(0, len);
            }
        } else if (ns != null && (ns.equalsIgnoreCase("map") || ns.equalsIgnoreCase("set"))) {
            boolean hasSize = false;
            for (CompletionItem ci : items) {
                if ("size".equals(ci.getLabel())) {
                    hasSize = true;
                    break;
                }
            }
            if (!hasSize) {
                CompletionItem size = new CompletionItem("size", "size", ns + " property", CompletionItem.Type.VALUE, 0);
                size.setProximityBoost(160);
                size.setReplaceLength(word != null ? word.length() : 0);
                items.add(0, size);
            }
        }
        if (word == null || word.isEmpty()) {
            return items;
        }
        List<CompletionItem> filtered = fuzzyFilter(items, word);
        for (CompletionItem ci : filtered) ci.setReplaceLength(word.length());
        return filtered;
    }

    /**
     * Scans backward from offset {@code i}, skipping whitespace, block comments,
     * and single-line comments. Operates with zero allocations.
     */
    public static int skipWhitespaceAndCommentsBack(String text, int i) {
        if (text == null) return -1;
        while (i >= 0) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i--;
                continue;
            }
            // Block comment: /* ... */
            if (c == '/' && i > 0 && text.charAt(i - 1) == '*') {
                i -= 2;
                while (i > 0 && !(text.charAt(i) == '*' && text.charAt(i - 1) == '/')) {
                    i--;
                }
                if (i > 0) {
                    i -= 2;
                } else {
                    return -1;
                }
                continue;
            }
            // Line comment: // ...
            int lineStart = text.lastIndexOf('\n', i) + 1;
            int commentIdx = findLineCommentOnLine(text, lineStart, i);
            if (commentIdx != -1 && commentIdx <= i) {
                i = commentIdx - 1;
                continue;
            }
            break;
        }
        return i;
    }

    public static int findLineCommentOnLine(String text, int lineStart, int maxPos) {
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        for (int k = lineStart; k <= maxPos; k++) {
            char c = text.charAt(k);
            if (c == '\\' && (inSingle || inDouble)) {
                k++;
                continue;
            }
            if (c == '\'' && !inDouble && !inBacktick) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && !inBacktick) {
                inDouble = !inDouble;
            } else if (c == '`' && !inSingle && !inDouble) {
                inBacktick = !inBacktick;
            } else if (!inSingle && !inDouble && !inBacktick) {
                if (c == '/' && k + 1 <= maxPos && text.charAt(k + 1) == '/') {
                    return k;
                }
            }
        }
        return -1;
    }

    private static int skipQuotedBackward(String text, int quotePos) {
        char quote = text.charAt(quotePos);
        int i = quotePos - 1;
        while (i >= 0) {
            if (text.charAt(i) == quote) {
                int escCount = 0;
                int e = i - 1;
                while (e >= 0 && text.charAt(e) == '\\') {
                    escCount++;
                    e--;
                }
                if (escCount % 2 == 0) {
                    return i - 1;
                }
            }
            i--;
        }
        return -1;
    }

    private static boolean endsWithAwaitKeyword(String text, int idx) {
        if (idx < 4 || text == null || idx >= text.length()) return false;
        return text.charAt(idx) == 't'
                && text.charAt(idx - 1) == 'i'
                && text.charAt(idx - 2) == 'a'
                && text.charAt(idx - 3) == 'w'
                && text.charAt(idx - 4) == 'a'
                && (idx == 4 || !(Character.isLetterOrDigit(text.charAt(idx - 5)) || text.charAt(idx - 5) == '_' || text.charAt(idx - 5) == '$'));
    }

    private static boolean isPrefixKeywordBeforeParen(String word) {
        return "await".equals(word) || "return".equals(word) || "typeof".equals(word)
                || "void".equals(word) || "delete".equals(word) || "yield".equals(word)
                || "throw".equals(word) || "new".equals(word) || "if".equals(word)
                || "while".equals(word) || "for".equals(word) || "switch".equals(word)
                || "catch".equals(word);
    }

    private List<String> extractChainBeforeDot(String text, int dotPos) {
        JsDocumentAnalysis analysis = getCurrentAnalysis();
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        Map<String, String> varTypeMap = analysis.getVarTypeMap();

        List<String> chain = new ArrayList<>();
        int i = dotPos - 1;
        while (i >= 0) {
            i = skipWhitespaceAndCommentsBack(text, i);
            if (i >= 0 && text.charAt(i) == '?') {
                i = skipWhitespaceAndCommentsBack(text, i - 1);
            }
            if (i < 0) break;

            char c = text.charAt(i);

            // String literal: "...", '...', `...`
            if (c == '"' || c == '\'' || c == '`') {
                i = skipQuotedBackward(text, i);
                chain.add(0, "@STRING_LITERAL");
                break;
            }

            // Regex literal: /pattern/ or /pattern/flags
            if (c == '/' || isRegexWithFlagsAt(text, i)) {
                int slashEnd = i;
                if (c != '/') {
                    while (slashEnd >= 0 && isWordChar(text.charAt(slashEnd))) {
                        slashEnd--;
                    }
                }
                if (slashEnd > 0 && text.charAt(slashEnd) == '/') {
                    int openSlash = findRegexOpenSlash(text, slashEnd);
                    if (openSlash >= 0) {
                        chain.add(0, "@REGEXP");
                        break;
                    }
                }
            }

            // Object literal: { a: 1, ... }
            if (c == '}') {
                int depth = 0;
                int endBrace = i;
                while (i >= 0) {
                    char ch = text.charAt(i);
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        i = skipQuotedBackward(text, i);
                        continue;
                    }
                    if (ch == '}') depth++;
                    else if (ch == '{') {
                        depth--;
                        if (depth == 0) {
                            String inner = text.substring(i + 1, endBrace).trim();
                            List<String> keys = extractObjectKeys(inner, false);
                            chain.add(0, "@OBJECT_LITERAL:" + String.join(",", keys));
                            i--;
                            break;
                        }
                    }
                    i--;
                }
                break;
            }

            // Array literal: [1, 2, ...] or bracket index access: arr[0]
            if (c == ']') {
                int depth = 0;
                int endBracket = i;
                while (i >= 0) {
                    char ch = text.charAt(i);
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        i = skipQuotedBackward(text, i);
                        continue;
                    }
                    if (ch == ']') depth++;
                    else if (ch == '[') {
                        depth--;
                        if (depth == 0) {
                            int openPos = i;
                            i--;
                            i = skipWhitespaceAndCommentsBack(text, i);
                            if (i >= 0 && (isWordChar(text.charAt(i)) || text.charAt(i) == ')' || text.charAt(i) == ']')) {
                                String inner = text.substring(openPos + 1, endBracket).trim();
                                chain.add(0, "[" + inner + "]");
                            } else {
                                chain.add(0, "@ARRAY_LITERAL");
                                break;
                            }
                            break;
                        }
                    }
                    i--;
                }
                if (!chain.isEmpty() && "@ARRAY_LITERAL".equals(chain.get(0))) {
                    break;
                }
                if (i < 0) break;
                continue;
            }

            // Number literal: e.g. 123. or 123..
            if (c >= '0' && c <= '9') {
                int end = i + 1;
                while (i >= 0 && ((text.charAt(i) >= '0' && text.charAt(i) <= '9') || text.charAt(i) == '.')) {
                    i--;
                }
                if (i >= 0 && isWordChar(text.charAt(i)) && !(text.charAt(i) >= '0' && text.charAt(i) <= '9')) {
                    i = end - 1; // rewind to let identifier branch handle it
                } else {
                    chain.add(0, "@NUMBER_LITERAL");
                    break;
                }
            }

            // Parenthesized expression or method call
            boolean isMethodCall = false;
            int parenStart = -1, parenEnd = -1;
            if (text.charAt(i) == ')') {
                parenEnd = i;
                int depth = 0;
                while (i >= 0) {
                    char ch = text.charAt(i);
                    if (ch == '"' || ch == '\'' || ch == '`') {
                        i = skipQuotedBackward(text, i);
                        continue;
                    }
                    if (ch == ')') depth++;
                    else if (ch == '(') {
                        depth--;
                        if (depth == 0) {
                            i--;
                            break;
                        }
                    }
                    i--;
                }
                parenStart = i + 1;
                int beforeParen = skipWhitespaceAndCommentsBack(text, i);

                boolean parenIsGrouping = true;
                if (beforeParen >= 0 && isWordChar(text.charAt(beforeParen))) {
                    int wEnd = beforeParen + 1;
                    int wStart = beforeParen;
                    while (wStart >= 0 && isWordChar(text.charAt(wStart))) wStart--;
                    String wordBeforeParen = text.substring(wStart + 1, wEnd);
                    if (!isPrefixKeywordBeforeParen(wordBeforeParen)) {
                        isMethodCall = true;
                        parenIsGrouping = false;
                        i = beforeParen;
                    }
                }

                if (parenIsGrouping) {
                    i = parenStart - 1;
                    String inner = text.substring(parenStart + 1, parenEnd).trim();
                    boolean hasInnerAwait = false;
                    if (inner.startsWith("await ")) {
                        hasInnerAwait = true;
                        inner = inner.substring(6).trim();
                    }
                    if (hasInnerAwait) {
                        List<String> innerChain = extractChainBeforeDot(inner + ".", inner.length());
                        if (!innerChain.isEmpty()) {
                            innerChain.add("!AWAIT");
                            chain.addAll(0, innerChain);
                        } else {
                            chain.add(0, "@EXPR");
                        }
                    } else {
                        List<String> innerChain = extractChainBeforeDot(inner + ".", inner.length());
                        if (!innerChain.isEmpty() && isSimpleChain(inner)) {
                            chain.addAll(0, innerChain);
                        } else {
                            String evaluatedType = JsTypeInference.inferFromText(inner, cachedTree, cachedScopeTree, varTypeMap);
                            if (evaluatedType != null) {
                                if ("@NUMBER".equals(evaluatedType)) {
                                    chain.add(0, "@NUMBER_LITERAL");
                                } else if ("@OBJECT".equals(evaluatedType) && inner.startsWith("{") && inner.endsWith("}")) {
                                    List<String> keys = extractObjectKeys(inner.substring(1, inner.length() - 1), false);
                                    chain.add(0, !keys.isEmpty() ? "@OBJECT_LITERAL:" + String.join(",", keys) : "@OBJECT");
                                } else {
                                    chain.add(0, evaluatedType);
                                }
                            } else if (!innerChain.isEmpty()) {
                                chain.addAll(0, innerChain);
                            } else {
                                chain.add(0, "@EXPR");
                            }
                        }
                    }
                    break;
                }
            }

            if (!isWordChar(text.charAt(i))) break;
            int end = i + 1;
            while (i >= 0 && isWordChar(text.charAt(i))) i--;

            String identifier = text.substring(i + 1, end);
            int prevIdx = skipWhitespaceAndCommentsBack(text, i);
            boolean isNew = false;
            if (prevIdx >= 2 && text.charAt(prevIdx) == 'w' && text.charAt(prevIdx - 1) == 'e' && text.charAt(prevIdx - 2) == 'n'
                    && (prevIdx == 2 || !isWordChar(text.charAt(prevIdx - 3)))) {
                isNew = true;
                i = prevIdx - 3;
            }

            if (isNew) {
                switch (identifier) {
                    case "Map": chain.add(0, "@MAP"); break;
                    case "Set": chain.add(0, "@SET"); break;
                    case "Date": chain.add(0, "@DATE"); break;
                    case "RegExp": chain.add(0, "@REGEXP"); break;
                    case "Promise": chain.add(0, "@PROMISE"); break;
                    case "URL": chain.add(0, "@URL"); break;
                    case "URLSearchParams": chain.add(0, "@URLSEARCHPARAMS"); break;
                    case "FormData": chain.add(0, "@FORMDATA"); break;
                    case "Array": chain.add(0, "@ARRAY"); break;
                    case "String": chain.add(0, "@STRING"); break;
                    case "Number": chain.add(0, "@NUMBER"); break;
                    case "Boolean": chain.add(0, "@BOOLEAN"); break;
                    default: chain.add(0, identifier); break;
                }
                break;
            } else if (isMethodCall && identifier.equals("then")) {
                String args = text.substring(parenStart + 1, parenEnd).trim();
                chain.add(0, "!THEN:" + args);
            } else {
                chain.add(0, isMethodCall ? identifier + "()" : identifier);
            }

            i = skipWhitespaceAndCommentsBack(text, i);
            if (i >= 0 && text.charAt(i) == '.') {
                i--;
                i = skipWhitespaceAndCommentsBack(text, i);
                if (i >= 0 && text.charAt(i) == '?') {
                    i = skipWhitespaceAndCommentsBack(text, i - 1);
                }
            } else {
                break;
            }
        }

        if (!chain.isEmpty() && i >= 0) {
            int kwIdx = skipWhitespaceAndCommentsBack(text, i);
            if (endsWithAwaitKeyword(text, kwIdx)) {
                chain.add("!AWAIT");
            }
        }
        return chain;
    }

    private boolean isSimpleChain(String str) {
        if (str == null || str.isEmpty()) return false;
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            if (!isWordChar(c) && c != '.') return false;
        }
        return true;
    }

    private String[] findReturnShapeDFS(JsSyntaxTree tree, int nodeId) {
        return findReturnShapeDFS(tree, nodeId, 0);
    }

    private String[] findReturnShapeDFS(JsSyntaxTree tree, int nodeId, int depth) {
        if (tree == null || nodeId <= 0 || nodeId >= tree.nodeCount || depth > 50) return null;
        int child = tree.nodeChild[nodeId];
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                String[] shape = tree.shapeTable.get(child);
                if (shape != null) return shape;
            }
            if (tree.nodeType[child] != JsSyntaxTree.N_FUNC_DECL &&
                    tree.nodeType[child] != JsSyntaxTree.N_ARROW_FUNC &&
                    tree.nodeType[child] != JsSyntaxTree.N_METHOD) {
                String[] found = findReturnShapeDFS(tree, child, depth + 1);
                if (found != null) return found;
            }
            child = tree.nodeSibling[child];
        }
        return null;
    }

    private String[] findReturnShapeDFS(int nodeId) {
        return findReturnShapeDFS(getCurrentAnalysis().getSyntaxTree(), nodeId);
    }

    private int findReturnObjectLiteralNode(JsSyntaxTree tree, int nodeId) {
        return findReturnObjectLiteralNode(tree, nodeId, 0);
    }

    private int findReturnObjectLiteralNode(JsSyntaxTree tree, int nodeId, int depth) {
        if (tree == null || nodeId <= 0 || nodeId >= tree.nodeCount || depth > 50) return 0;
        int child = tree.nodeChild[nodeId];
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                return child;
            }
            if (tree.nodeType[child] != JsSyntaxTree.N_FUNC_DECL &&
                    tree.nodeType[child] != JsSyntaxTree.N_ARROW_FUNC &&
                    tree.nodeType[child] != JsSyntaxTree.N_METHOD) {
                int found = findReturnObjectLiteralNode(tree, child, depth + 1);
                if (found > 0) return found;
            }
            child = tree.nodeSibling[child];
        }
        return 0;
    }

    private String getShapeOfProperty(JsSyntaxTree tree, int objNodeId, String propName) {
        if (tree == null || objNodeId <= 0 || objNodeId >= tree.nodeCount || propName == null)
            return null;
        int child = tree.nodeChild[objNodeId];
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                int propChild = tree.nodeChild[child];
                int propLoop = 0;
                while (propChild > 0 && propChild < tree.nodeCount && ++propLoop <= tree.nodeCount) {
                    if ((tree.nodeType[propChild] == JsSyntaxTree.N_PROPERTY || tree.nodeType[propChild] == JsSyntaxTree.N_STATEMENT)
                            && propName.equals(tree.nodeName[propChild])) {
                        String[] keys = tree.shapeTable.get(propChild);
                        if (keys != null && keys.length > 0) {
                            return "@INLINE_SHAPE:" + String.join(",", keys);
                        }
                    }
                    propChild = tree.nodeSibling[propChild];
                }
            }
            child = tree.nodeSibling[child];
        }
        return null;
    }

    private String getShapeOfProperty(int objNodeId, String propName) {
        return getShapeOfProperty(getCurrentAnalysis().getSyntaxTree(), objNodeId, propName);
    }

    private int findPropertyNodeId(JsSyntaxTree tree, int parentNodeId, String propName) {
        if (tree == null || parentNodeId <= 0 || parentNodeId >= tree.nodeCount || propName == null)
            return 0;
        int target = parentNodeId;
        if (tree.nodeType[target] != JsSyntaxTree.N_OBJECT_LITERAL) {
            int child = tree.nodeChild[target];
            int childLoop = 0;
            while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
                if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                    target = child;
                    break;
                }
                child = tree.nodeSibling[child];
            }
        }

        if (target <= 0 || target >= tree.nodeCount) return 0;
        int propChild = tree.nodeChild[target];
        int propLoop = 0;
        while (propChild > 0 && propChild < tree.nodeCount && ++propLoop <= tree.nodeCount) {
            int cType = tree.nodeType[propChild];
            if ((cType == JsSyntaxTree.N_PROPERTY ||
                    cType == JsSyntaxTree.N_METHOD ||
                    cType == JsSyntaxTree.N_GETTER ||
                    cType == JsSyntaxTree.N_SETTER ||
                    cType == JsSyntaxTree.N_STATEMENT)
                    && propName.equals(tree.nodeName[propChild])) {
                return propChild;
            }
            propChild = tree.nodeSibling[propChild];
        }
        return 0;
    }

    private int findPropertyNodeId(int parentNodeId, String propName) {
        return findPropertyNodeId(getCurrentAnalysis().getSyntaxTree(), parentNodeId, propName);
    }

    private int findChildObjectLiteral(JsSyntaxTree tree, int nodeId) {
        if (tree == null || nodeId <= 0 || nodeId >= tree.nodeCount) return 0;
        if (tree.nodeType[nodeId] == JsSyntaxTree.N_OBJECT_LITERAL) return nodeId;
        int child = tree.nodeChild[nodeId];
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_OBJECT_LITERAL) {
                return child;
            }
            int grandChild = tree.nodeChild[child];
            int gcLoop = 0;
            while (grandChild > 0 && grandChild < tree.nodeCount && ++gcLoop <= tree.nodeCount) {
                if (tree.nodeType[grandChild] == JsSyntaxTree.N_OBJECT_LITERAL) {
                    return grandChild;
                }
                grandChild = tree.nodeSibling[grandChild];
            }
            child = tree.nodeSibling[child];
        }
        return 0;
    }

    /**
     * Resolves the type or inline shape of a destructured variable binding by tracing
     * its source property chain against the right-hand side expression.
     */
    private String resolveDestructuredType(JsSyntaxTree tree, ScopeTree scopeTree, int declNodeId, int dotPos, int depth) {
        if (tree == null || scopeTree == null || declNodeId <= 0 || declNodeId >= tree.nodeCount || depth > 8) {
            return null;
        }

        int parentId = tree.nodeParent[declNodeId];
        if (parentId <= 0 || parentId >= tree.nodeCount || !"{destructure}".equals(tree.nodeName[parentId])) {
            return null;
        }

        // Determine property path to extract from the RHS
        String typeAnn = tree.nodeTypeAnn[declNodeId];
        String propPath = null;
        if (typeAnn != null && typeAnn.startsWith("@DESTRUCTURE_PROP:")) {
            propPath = typeAnn.substring(18);
        } else {
            propPath = tree.nodeName[declNodeId];
        }
        if (propPath == null || propPath.isEmpty()) {
            return null;
        }

        // Locate RHS expression node under {destructure}
        int child = tree.nodeChild[parentId];
        int rhsNode = 0;
        int childLoop = 0;
        while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[child] != JsSyntaxTree.N_VAR_DECL && tree.nodeType[child] != JsSyntaxTree.N_PARAM) {
                rhsNode = child;
                break;
            }
            child = tree.nodeSibling[child];
        }
        if (rhsNode <= 0 || rhsNode >= tree.nodeCount) {
            return null;
        }

        // Resolve RHS type
        String rhsType = null;
        int rhsTypeNode = 0;

        if (tree.nodeType[rhsNode] == JsSyntaxTree.N_OBJECT_LITERAL) {
            rhsType = "@INLINE_SHAPE_NODE:" + rhsNode;
            rhsTypeNode = rhsNode;
        } else {
            String rhsExpr = tree.nodeName[rhsNode];
            if (rhsExpr != null && !rhsExpr.isEmpty()) {
                String[] segments = rhsExpr.split("\\.");
                if (segments.length > 0) {
                    String base = segments[0].trim();
                    int currentScope = scopeTree.findScopeAt(tree.nodeStart[rhsNode], tree);
                    int[] resolved = scopeTree.lookupSymbol(base, currentScope, tree.nodeStart[rhsNode], tree);
                    if (resolved != null && resolved[1] > 0 && resolved[1] < tree.nodeCount) {
                        int baseDeclId = resolved[1];
                        int baseParent = tree.nodeParent[baseDeclId];
                        if (baseParent > 0 && baseParent < tree.nodeCount && "{destructure}".equals(tree.nodeName[baseParent])) {
                            rhsType = resolveDestructuredType(tree, scopeTree, baseDeclId, dotPos, depth + 1);
                            if (rhsType != null && rhsType.startsWith("@INLINE_SHAPE_NODE:")) {
                                try {
                                    rhsTypeNode = Integer.parseInt(rhsType.substring(19));
                                } catch (NumberFormatException ignored) {}
                            }
                        } else if (tree.shapeTable.containsKey(baseDeclId)) {
                            rhsType = "@INLINE_SHAPE_NODE:" + baseDeclId;
                            rhsTypeNode = baseDeclId;
                        } else {
                            int objLit = findChildObjectLiteral(tree, baseDeclId);
                            if (objLit > 0) {
                                rhsType = "@INLINE_SHAPE_NODE:" + objLit;
                                rhsTypeNode = objLit;
                            } else {
                                rhsType = tree.nodeTypeAnn[baseDeclId];
                                rhsTypeNode = baseDeclId;
                            }
                        }
                    } else if (JsStandardLibrary.DOT_METHODS != null) {
                        for (String[] pair : JsStandardLibrary.DOT_METHODS) {
                            if (pair[0].equalsIgnoreCase(base)) {
                                rhsType = "@" + base.toUpperCase();
                                break;
                            }
                        }
                    }

                    // Step through remainder of the chain (e.g. .config.network)
                    for (int s = 1; s < segments.length && rhsType != null; s++) {
                        String member = segments[s].trim();
                        if (member.isEmpty()) continue;
                        boolean isMethod = member.endsWith("()");
                        String memberName = isMethod ? member.substring(0, member.length() - 2) : member;

                        if (rhsType.startsWith("@INLINE_SHAPE_NODE:")) {
                            int currNode = rhsTypeNode > 0 ? rhsTypeNode : Integer.parseInt(rhsType.substring(19));
                            int propNode = findPropertyNodeId(tree, currNode, memberName);
                            if (propNode > 0) {
                                int childObj = findChildObjectLiteral(tree, propNode);
                                if (childObj > 0) {
                                    rhsType = "@INLINE_SHAPE_NODE:" + childObj;
                                    rhsTypeNode = childObj;
                                } else if (tree.shapeTable.containsKey(propNode)) {
                                    rhsType = "@INLINE_SHAPE_NODE:" + propNode;
                                    rhsTypeNode = propNode;
                                } else if (tree.nodeTypeAnn[propNode] != null) {
                                    rhsType = tree.nodeTypeAnn[propNode];
                                    rhsTypeNode = propNode;
                                } else {
                                    rhsType = null;
                                }
                            } else {
                                rhsType = null;
                            }
                        } else if (rhsType.startsWith("@UNION_TYPES:")) {
                            rhsType = resolveUnionStepType(rhsType, member, tree, dotPos);
                            rhsTypeNode = 0;
                        } else if (!rhsType.startsWith("@")) {
                            String mType = resolveMemberTypeFromAst(tree, rhsType, memberName);
                            rhsType = (mType != null) ? normalizeTypeScriptType(mType) : null;
                            rhsTypeNode = 0;
                        } else {
                            String lookup = rhsType.startsWith("@") ? rhsType : "@" + rhsType.toUpperCase();
                            rhsType = getBuiltinType(lookup, memberName);
                            rhsTypeNode = 0;
                        }
                    }
                }
            }
        }

        if (rhsType == null) {
            return null;
        }

        // Now resolve propPath (which may be multi-segmented if nested, e.g. "network.retryPolicy")
        String[] propSegments = propPath.split("\\.");
        String currentResolvedType = rhsType;
        int currentNode = rhsTypeNode;

        for (String segment : propSegments) {
            String propName = segment.trim();
            if (propName.isEmpty() || currentResolvedType == null) continue;

            if (currentResolvedType.startsWith("@INLINE_SHAPE_NODE:")) {
                int currNode = currentNode > 0 ? currentNode : Integer.parseInt(currentResolvedType.substring(19));
                int propNode = findPropertyNodeId(tree, currNode, propName);
                if (propNode > 0) {
                    int childObj = findChildObjectLiteral(tree, propNode);
                    if (childObj > 0) {
                        currentResolvedType = "@INLINE_SHAPE_NODE:" + childObj;
                        currentNode = childObj;
                    } else if (tree.shapeTable.containsKey(propNode)) {
                        currentResolvedType = "@INLINE_SHAPE_NODE:" + propNode;
                        currentNode = propNode;
                    } else if (tree.nodeTypeAnn[propNode] != null) {
                        currentResolvedType = tree.nodeTypeAnn[propNode];
                        currentNode = propNode;
                    } else {
                        currentResolvedType = null;
                    }
                } else {
                    currentResolvedType = null;
                }
            } else if (currentResolvedType.startsWith("@UNION_TYPES:")) {
                currentResolvedType = resolveUnionStepType(currentResolvedType, propName, tree, dotPos);
                currentNode = 0;
            } else if (!currentResolvedType.startsWith("@")) {
                String mType = resolveMemberTypeFromAst(tree, currentResolvedType, propName);
                currentResolvedType = (mType != null) ? normalizeTypeScriptType(mType) : null;
                currentNode = 0;
            } else {
                String lookup = currentResolvedType.startsWith("@") ? currentResolvedType : "@" + currentResolvedType.toUpperCase();
                currentResolvedType = getBuiltinType(lookup, propName);
                currentNode = 0;
            }
        }

        if (currentResolvedType != null) {
            if (currentResolvedType.startsWith("@INLINE_SHAPE_NODE:")) {
                try {
                    int targetNode = Integer.parseInt(currentResolvedType.substring(19));
                    String[] shape = tree.shapeTable.get(targetNode);
                    if (shape == null) {
                        int childObj = findChildObjectLiteral(tree, targetNode);
                        if (childObj > 0) {
                            shape = tree.shapeTable.get(childObj);
                        }
                    }
                    if (shape != null) {
                        tree.shapeTable.put(declNodeId, shape);
                    }
                } catch (NumberFormatException ignored) {}
            }
            tree.nodeTypeAnn[declNodeId] = currentResolvedType;
        }

        return currentResolvedType;
    }

    private int findExportInTree(JsSyntaxTree tree, String exportName) {
        return JsExportTable.findExportNode(tree, exportName);
    }

    private ResolvedSymbol resolveImport(String typeAnn) {
        if (typeAnn == null || currentFile == null) return null;

        String modulePath = null;
        String exportName = null;
        boolean isNamespace = false;
        boolean isRequire = false;

        if (typeAnn.startsWith("@IMPORT:")) {
            int colon = typeAnn.indexOf(':', 8);
            if (colon != -1) {
                modulePath = typeAnn.substring(8, colon);
                exportName = typeAnn.substring(colon + 1);
                if ("*".equals(exportName)) {
                    isNamespace = true;
                }
            }
        } else if (typeAnn.startsWith("@REQUIRE_PROP:")) {
            int colon = typeAnn.indexOf(':', 14);
            if (colon != -1) {
                modulePath = typeAnn.substring(14, colon);
                exportName = typeAnn.substring(colon + 1);
            }
        } else if (typeAnn.startsWith("@REQUIRE:")) {
            modulePath = typeAnn.substring(9);
            isRequire = true;
        }

        if (modulePath == null || modulePath.isEmpty()) return null;

        LspLocation loc = ModuleResolver.resolveModulePath(
                currentFile.getAbsolutePath(), modulePath);
        if (loc == null || loc.uri == null) return null;

        File targetFile = new File(loc.uri);
        boolean isCached = ProjectIndex.getInstance().getParseResult(loc.uri) != null;
        if (!targetFile.exists() && !isCached) return null;

        if (targetFile.getName().toLowerCase().endsWith(".json")) {
            return resolveJsonFile(targetFile, exportName);
        }

        com.cocode.vcode.ide.core.language.js.ParseResult targetResult =
                com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().getOrParseJsFile(targetFile);
        if (targetResult == null || targetResult.tree == null) return null;

        JsSyntaxTree targetTree = targetResult.tree;

        if (isNamespace) {
            return new ResolvedSymbol(targetTree, 0, "@NAMESPACE", true);
        }

        if (isRequire) {
            int exportNode = findExportInTree(targetTree, "default");
            if (exportNode > 0) {
                return new ResolvedSymbol(targetTree, exportNode, targetTree.nodeTypeAnn[exportNode], false);
            }
            return new ResolvedSymbol(targetTree, 0, "@NAMESPACE", true);
        }

        int exportNode = findExportInTree(targetTree, exportName);
        if (exportNode > 0) {
            String ann = targetTree.nodeTypeAnn[exportNode];
            return new ResolvedSymbol(targetTree, exportNode, ann, false);
        }

        return null;
    }

    private ResolvedSymbol resolveJsonFile(File jsonFile, String exportName) {
        try {
            String content = com.cocode.vcode.ide.utils.FileUtils.readFile(jsonFile);
            if (content == null) return null;
            content = content.trim();
            if (content.startsWith("{")) {
                org.json.JSONObject obj = new org.json.JSONObject(content);
                java.util.Iterator<String> keys = obj.keys();
                List<String> keyList = new ArrayList<>();
                while (keys.hasNext()) keyList.add(keys.next());
                if (!keyList.isEmpty()) {
                    if (exportName != null && !exportName.equals("default") && !exportName.equals("*")) {
                        Object val = obj.opt(exportName);
                        if (val instanceof org.json.JSONObject) {
                            org.json.JSONObject subObj = (org.json.JSONObject) val;
                            java.util.Iterator<String> subKeys = subObj.keys();
                            List<String> subKeyList = new ArrayList<>();
                            while (subKeys.hasNext()) subKeyList.add(subKeys.next());
                            return new ResolvedSymbol(null, 0, "@INLINE_SHAPE:" + String.join(",", subKeyList), false);
                        } else if (val instanceof org.json.JSONArray) {
                            return new ResolvedSymbol(null, 0, "@ARRAY", false);
                        } else if (val instanceof String) {
                            return new ResolvedSymbol(null, 0, "@STRING", false);
                        } else if (val instanceof Number) {
                            return new ResolvedSymbol(null, 0, "@NUMBER", false);
                        } else if (val instanceof Boolean) {
                            return new ResolvedSymbol(null, 0, "@BOOLEAN", false);
                        }
                    }
                    return new ResolvedSymbol(null, 0, "@INLINE_SHAPE:" + String.join(",", keyList), false);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // Class member helpers

    private List<CompletionItem> getMembersForNode(JsSyntaxTree tree, int nodeId, String word) {
        if (tree == null || nodeId <= 0) return new ArrayList<>();
        if (tree.nodeType[nodeId] == JsSyntaxTree.N_CLASS_DECL) {
            String className = tree.nodeName[nodeId];
            if (className == null || className.isEmpty()) className = "Class";
            List<CompletionItem> classMembers = buildClassMemberItems(tree, nodeId, className);
            if (word != null && !word.isEmpty()) {
                for (CompletionItem ci : classMembers) ci.setReplaceLength(word.length());
            }
            return classMembers;
        }
        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        String[] shape = tree.shapeTable.get(nodeId);
        if (shape != null) {
            for (String key : shape) {
                if (key != null && !key.isEmpty() && seen.add(key)) {
                    CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
                    ci.setReplaceLength(word != null ? word.length() : 0);
                    items.add(ci);
                }
            }
        }

        int objLit = findChildObjectLiteral(tree, nodeId);
        if (objLit > 0) {
            String[] litShape = tree.shapeTable.get(objLit);
            if (litShape != null) {
                for (String key : litShape) {
                    if (key != null && !key.isEmpty() && seen.add(key)) {
                        CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
                        ci.setReplaceLength(word != null ? word.length() : 0);
                        items.add(ci);
                    }
                }
            }
            int pChild = tree.nodeChild[objLit];
            int pChildLoop = 0;
            while (pChild > 0 && pChild < tree.nodeCount && ++pChildLoop <= tree.nodeCount) {
                String propName = tree.nodeName[pChild];
                if (propName != null && !propName.isEmpty() && seen.add(propName)) {
                    int pType = tree.nodeType[pChild];
                    boolean isFunc = (pType == JsSyntaxTree.N_METHOD || pType == JsSyntaxTree.N_FUNC_DECL);
                    CompletionItem.Type cType = isFunc ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    String detail = isFunc ? "Method" : "Property";
                    String insert = isFunc ? propName + "(|)" : propName;
                    CompletionItem ci = new CompletionItem(propName, insert, detail, cType, 0);
                    ci.setReplaceLength(word != null ? word.length() : 0);
                    items.add(ci);
                }
                pChild = tree.nodeSibling[pChild];
            }
        } else if (tree.nodeType[nodeId] == JsSyntaxTree.N_CLASS_DECL) {
            int cChild = tree.nodeChild[nodeId];
            int cChildLoop = 0;
            while (cChild > 0 && cChild < tree.nodeCount && ++cChildLoop <= tree.nodeCount) {
                String mName = tree.nodeName[cChild];
                if (mName != null && !mName.isEmpty() && !"constructor".equals(mName) && seen.add(mName)) {
                    int cType = tree.nodeType[cChild];
                    boolean isFunc = (cType == JsSyntaxTree.N_METHOD);
                    CompletionItem.Type ciType = isFunc ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    String insert = isFunc ? mName + "(|)" : mName;
                    CompletionItem ci = new CompletionItem(mName, insert, "Method", ciType, 0);
                    ci.setReplaceLength(word != null ? word.length() : 0);
                    items.add(ci);
                }
                cChild = tree.nodeSibling[cChild];
            }
        }

        return items;
    }

    private List<CompletionItem> getMembersForNamespace(JsSyntaxTree tree, String word) {
        if (tree == null) return new ArrayList<>();
        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT) {
                int child = tree.nodeChild[i];
                int childLoop = 0;
                while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty() && seen.add(name)) {
                        int cType = tree.nodeType[child];
                        CompletionItem.Type type = (cType == JsSyntaxTree.N_FUNC_DECL || cType == JsSyntaxTree.N_ARROW_FUNC)
                                ? CompletionItem.Type.FUNCTION
                                : (cType == JsSyntaxTree.N_CLASS_DECL ? CompletionItem.Type.KEYWORD : CompletionItem.Type.VALUE);
                        CompletionItem ci = new CompletionItem(name, name, "Export", type, 0);
                        ci.setReplaceLength(word != null ? word.length() : 0);
                        items.add(ci);
                    }
                    child = tree.nodeSibling[child];
                }
            }
        }
        return items;
    }

    private String extractObjectBeforeDot(String text, int dotPos) {
        List<String> chain = extractChainBeforeDot(text, dotPos);
        if (chain.isEmpty()) return "";
        String last = chain.get(chain.size() - 1);
        if (last.endsWith("()")) last = last.substring(0, last.length() - 2);
        return last;
    }

    /**
     * Checks if the cursor offset is within the declaring class boundaries.
     */
    private boolean isCursorInsideClass(int dotPos, int classNodeId) {
        JsSyntaxTree cachedTree = getCurrentAnalysis().getSyntaxTree();
        if (cachedTree == null || classNodeId <= 0 || classNodeId >= cachedTree.nodeCount) return false;
        return dotPos >= cachedTree.nodeStart[classNodeId] && dotPos <= cachedTree.nodeEnd[classNodeId];
    }

    /**
     * Returns members for `this.` by inspecting the enclosing class body or object literal.
     */
    /**
     * Resolves the innermost enclosing object literal or class declaration for {@code this.}
     * at {@code dotPos}, falling back from scope lookup to offset containment when an
     * incomplete expression (such as trailing {@code this.}) breaks the enclosing method into an ERROR node.
     */
    private int resolveEnclosingThisContainer(@Nullable JsSyntaxTree tree, @Nullable ScopeTree scopeTree, int dotPos) {
        if (tree == null || tree.nodeCount <= 1) return 0;

        int startNode = 0;
        if (scopeTree != null) {
            int scopeId = scopeTree.findScopeAt(dotPos, tree);
            if (scopeId > 0 && scopeId < scopeTree.scopeCount) {
                startNode = scopeTree.scopeNode[scopeId];
            }
        }
        if (startNode <= 0 || startNode >= tree.nodeCount) {
            startNode = tree.findNodeAt(dotPos);
        }

        int current = startNode;
        int loopGuard = 0;
        while (current > 0 && current < tree.nodeCount && ++loopGuard <= tree.nodeCount) {
            int type = tree.nodeType[current];
            if (type == JsSyntaxTree.N_OBJECT_LITERAL || type == JsSyntaxTree.N_CLASS_DECL) {
                return current;
            }
            current = tree.nodeParent[current];
        }

        int bestNode = 0;
        int bestSpan = Integer.MAX_VALUE;
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type != JsSyntaxTree.N_OBJECT_LITERAL && type != JsSyntaxTree.N_CLASS_DECL) {
                continue;
            }
            int s = tree.nodeStart[i];
            int e = tree.nodeEnd[i];
            if (dotPos >= s && dotPos <= e && (e - s) < bestSpan) {
                bestSpan = e - s;
                bestNode = i;
            }
        }
        return bestNode;
    }

    private List<CompletionItem> getCurrentClassMembers(int dotPos) {
        JsDocumentAnalysis analysis = getCurrentAnalysis();
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        if (cachedTree == null || cachedScopeTree == null) return new ArrayList<>();

        int containerNode = resolveEnclosingThisContainer(cachedTree, cachedScopeTree, dotPos);
        if (containerNode <= 0 || containerNode >= cachedTree.nodeCount) {
            return new ArrayList<>();
        }

        int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
        int nodeId = (scopeId > 0 && scopeId < cachedScopeTree.scopeCount) ? cachedScopeTree.scopeNode[scopeId] : 0;
        if (nodeId <= 0) {
            nodeId = cachedTree.findNodeAt(dotPos);
        }
        boolean inStaticMethod = false;
        int current = nodeId;
        int guard = 0;
        while (current > 0 && current < cachedTree.nodeCount && current != containerNode && ++guard <= cachedTree.nodeCount) {
            if ((cachedTree.nodeType[current] == JsSyntaxTree.N_METHOD || cachedTree.nodeType[current] == JsSyntaxTree.N_PROPERTY)
                    && (cachedTree.nodeExtra[current] & JsSyntaxTree.FLAG_STATIC) != 0) {
                inStaticMethod = true;
            }
            current = cachedTree.nodeParent[current];
        }

        if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_OBJECT_LITERAL) {
            List<CompletionItem> items = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            String[] shape = cachedTree.shapeTable.get(containerNode);
            if (shape != null) {
                for (String key : shape) {
                    if (key != null && !key.isEmpty() && seen.add(key)) {
                        items.add(new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0));
                    }
                }
            }
            int child = cachedTree.nodeChild[containerNode];
            int childGuard = 0;
            while (child > 0 && child < cachedTree.nodeCount && ++childGuard <= cachedTree.nodeCount) {
                String propName = cachedTree.nodeName[child];
                if (propName != null && !propName.isEmpty() && seen.add(propName)) {
                    int pType = cachedTree.nodeType[child];
                    boolean isFunc = (pType == JsSyntaxTree.N_METHOD || pType == JsSyntaxTree.N_FUNC_DECL);
                    CompletionItem.Type ciType = isFunc ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    String insert = isFunc ? propName + "(|)" : propName;
                    items.add(new CompletionItem(propName, insert, isFunc ? "Method" : "Property", ciType, 0));
                }
                child = cachedTree.nodeSibling[child];
            }
            return items;
        }
        if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_CLASS_DECL) {
            String className = cachedTree.nodeName[containerNode];
            if (className == null || className.isEmpty()) className = "this";
            return buildClassMemberItems(cachedTree, containerNode, className, inStaticMethod, true);
        }
        return new ArrayList<>();
    }

    /**
     * Resolves inherited members for `super.` completion in derived classes.
     */
    private List<CompletionItem> getSuperClassMembers(int dotPos) {
        JsDocumentAnalysis analysis = getCurrentAnalysis();
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        if (cachedTree == null || cachedScopeTree == null) return new ArrayList<>();

        int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
        int nodeId = cachedScopeTree.scopeNode[scopeId];

        int current = nodeId;
        int classNodeId = -1;
        boolean inStaticMethod = false;
        while (current > 0 && current < cachedTree.nodeCount) {
            if ((cachedTree.nodeType[current] == JsSyntaxTree.N_METHOD || cachedTree.nodeType[current] == JsSyntaxTree.N_PROPERTY)
                    && (cachedTree.nodeExtra[current] & JsSyntaxTree.FLAG_STATIC) != 0) {
                inStaticMethod = true;
            }
            if (cachedTree.nodeType[current] == JsSyntaxTree.N_CLASS_DECL) {
                classNodeId = current;
                break;
            }
            current = cachedTree.nodeParent[current];
        }
        if (classNodeId <= 0) return new ArrayList<>();

        String superName = cachedTree.nodeTypeAnn[classNodeId];
        if (superName == null || superName.isEmpty()) return new ArrayList<>();

        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean foundLocal = false;
        for (int i = 1; i < cachedTree.nodeCount; i++) {
            if (cachedTree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && superName.equals(cachedTree.nodeName[i])) {
                collectClassMembers(cachedTree, i, superName, seen, items, 0, inStaticMethod, false);
                foundLocal = true;
                break;
            }
        }
        if (!foundLocal) {
            List<CompletionItem> externalMembers = ProjectSymbolIndex.getInstance().getClassMembers(superName);
            if (externalMembers != null && !externalMembers.isEmpty()) {
                for (CompletionItem m : externalMembers) {
                    String name = getBaseMemberName(m.getLabel());
                    if (!name.isEmpty() && !seen.contains(name) && !isIgnoredClassMember(name)) {
                        if (!name.startsWith("#")) {
                            boolean extIsStatic = m.getDetail() != null && m.getDetail().contains("static");
                            if (extIsStatic == inStaticMethod) {
                                seen.add(name);
                                items.add(new CompletionItem(name, m.getInsertText(), superName + " (inherited) " + (m.getDetail() != null ? m.getDetail() : "method"), m.getType(), 0));
                            }
                        }
                    }
                }
            }
        }
        return items;
    }

    /**
     * Resolves class members directly from the AST and shape table for a named class.
     */
    private List<CompletionItem> getLocalClassMembers(String className) {
        JsSyntaxTree cachedTree = getCurrentAnalysis().getSyntaxTree();
        if (cachedTree == null) return new ArrayList<>();
        for (int i = 1; i < cachedTree.nodeCount; i++) {
            if (cachedTree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && className.equals(cachedTree.nodeName[i])) {
                return buildClassMemberItems(cachedTree, i, className, false, false);
            }
        }
        return new ArrayList<>();
    }

    private List<CompletionItem> buildClassMemberItems(JsSyntaxTree tree, int classNodeId, String className,
                                                      boolean isStatic, boolean allowPrivate) {
        List<CompletionItem> items = new ArrayList<>();
        if (tree == null || classNodeId <= 0 || classNodeId >= tree.nodeCount) return items;

        Set<String> seen = new HashSet<>();
        Set<String> visitedClasses = new HashSet<>();
        collectClassMembers(tree, classNodeId, className, seen, visitedClasses, items, 0, isStatic, allowPrivate);
        return items;
    }

    private boolean isStaticMemberOfClass(JsSyntaxTree tree, int classNodeId, String name) {
        if (tree == null || classNodeId <= 0 || name == null) return false;
        int child = tree.nodeChild[classNodeId];
        int count = 0;
        while (child > 0 && child < tree.nodeCount && ++count <= tree.nodeCount) {
            if (name.equals(tree.nodeName[child])) {
                if ((tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) != 0) {
                    return true;
                }
            }
            child = tree.nodeSibling[child];
        }
        return false;
    }

    private boolean isPrecededByNewlineAfterDot(String text, int dotPos, String memberName) {
        if (text == null || memberName == null || dotPos <= 0 || dotPos > text.length()) return false;
        int memberEnd = dotPos - 1;
        while (memberEnd >= 0 && Character.isWhitespace(text.charAt(memberEnd))) {
            memberEnd--;
        }
        if (memberEnd < 0) return false;
        int memberStart = memberEnd + 1 - memberName.length();
        if (memberStart < 0 || !text.substring(memberStart, memberEnd + 1).equals(memberName)) {
            return false;
        }
        int p = memberStart - 1;
        boolean hasNewline = false;
        while (p >= 0) {
            char c = text.charAt(p);
            if (c == '\n' || c == '\r') {
                hasNewline = true;
            } else if (c == '.') {
                return hasNewline;
            } else if (!Character.isWhitespace(c)) {
                break;
            }
            p--;
        }
        return false;
    }

    private List<CompletionItem> buildClassMemberItems(JsSyntaxTree tree, int classNodeId, String className) {
        return buildClassMemberItems(tree, classNodeId, className, false, false);
    }

    private void collectClassMembers(JsSyntaxTree tree, int classNodeId, String targetClassName,
                                     Set<String> seen, List<CompletionItem> items, int depth,
                                     boolean isStatic, boolean allowPrivate) {
        collectClassMembers(tree, classNodeId, targetClassName, seen, new HashSet<>(), items, depth, isStatic, allowPrivate);
    }

    private void collectClassMembers(JsSyntaxTree tree, int classNodeId, String targetClassName,
                                     Set<String> seen, Set<String> visitedClasses, List<CompletionItem> items, int depth,
                                     boolean isStatic, boolean allowPrivate) {
        if (depth > 10 || classNodeId <= 0 || classNodeId >= tree.nodeCount) return;

        String currentClassName = tree.nodeName[classNodeId];
        if (currentClassName != null && !currentClassName.isEmpty()) {
            if (!visitedClasses.add(currentClassName)) {
                return; // Guard against recursive/cyclic class inheritance
            }
        }

        // 1. Direct methods and properties of this class
        int child = tree.nodeChild[classNodeId];
        int childCount = 0;
        while (child > 0 && child < tree.nodeCount && ++childCount <= tree.nodeCount) {
            int type = tree.nodeType[child];
            String name = tree.nodeName[child];
            if (name != null && !name.isEmpty() && !seen.contains(name) && !isIgnoredClassMember(name)) {
                boolean memberIsPrivate = name.startsWith("#");
                boolean memberIsStatic = (tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) != 0;

                if ((!memberIsPrivate || allowPrivate) && (memberIsStatic == isStatic)) {
                    if (type == JsSyntaxTree.N_METHOD) {
                        seen.add(name);
                        String detail = targetClassName + (memberIsStatic ? " static method" : " method");
                        CompletionItem ci = new CompletionItem(name, name + "()", detail, CompletionItem.Type.FUNCTION, name.length() + 1);
                        ci.setProximityBoost(140);
                        items.add(ci);
                    } else if (type == JsSyntaxTree.N_PROPERTY || type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER) {
                        seen.add(name);
                        String detail = targetClassName + (memberIsStatic ? " static property" : " property");
                        CompletionItem ci = new CompletionItem(name, name, detail, CompletionItem.Type.VALUE, 0);
                        ci.setProximityBoost(140);
                        items.add(ci);
                    }
                }
            }
            child = tree.nodeSibling[child];
        }

        // 2. Instance properties from shapeTable (constructor this.prop assignments) for this class
        if (!isStatic) {
            String[] shape = tree.shapeTable.get(classNodeId);
            if (shape != null) {
                for (String key : shape) {
                    if (key != null && !key.isEmpty() && !isIgnoredClassMember(key)) {
                        if (!key.startsWith("#") || allowPrivate) {
                            if (!isStaticMemberOfClass(tree, classNodeId, key) && seen.add(key)) {
                                CompletionItem ci = new CompletionItem(key, key, targetClassName + " property", CompletionItem.Type.VALUE, 0);
                                ci.setProximityBoost(140);
                                items.add(ci);
                            }
                        }
                    }
                }
            }
        }

        // 3. Parent heritage chain (extends): walk up superName
        String superName = tree.nodeTypeAnn[classNodeId];
        if (superName != null && !superName.isEmpty()) {
            boolean found = false;
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && superName.equals(tree.nodeName[i])) {
                    collectClassMembers(tree, i, targetClassName, seen, visitedClasses, items, depth + 1, isStatic, false);
                    found = true;
                    break;
                }
            }
            if (!found && depth <= 10) {
                List<CompletionItem> externalMembers = ProjectSymbolIndex.getInstance().getClassMembers(superName);
                if (externalMembers != null && !externalMembers.isEmpty()) {
                    for (CompletionItem m : externalMembers) {
                        String name = getBaseMemberName(m.getLabel());
                        if (!name.isEmpty() && !seen.contains(name) && !isIgnoredClassMember(name)) {
                            if (!name.startsWith("#")) {
                                boolean extIsStatic = m.getDetail() != null && m.getDetail().contains("static");
                                if (extIsStatic == isStatic) {
                                    seen.add(name);
                                    String detail = targetClassName + " (inherited) " + (m.getDetail() != null ? m.getDetail() : "member");
                                    items.add(new CompletionItem(name, m.getInsertText(), detail, m.getType(), 0));
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Document symbol indexing

    public static String resolveAnalysisCacheKey(String text, @Nullable CompletionRequestContext requestContext, @Nullable File currentFile) {
        int textLength = text != null ? text.length() : 0;
        int textHash = text != null ? (text.hashCode() ^ (textLength << 16)) : 0;
        if (requestContext != null && requestContext.getNormalizedUri() != null && !requestContext.getNormalizedUri().isEmpty()) {
            return requestContext.getNormalizedUri() + "#" + requestContext.getDocVersion() + "#"
                    + textLength + "#" + textHash
                    + (requestContext.isClassicScriptMode() ? ":classic" : ":mod");
        }
        String path = (requestContext != null && requestContext.getCurrentFile() != null)
                ? requestContext.getCurrentFile().getAbsolutePath()
                : (currentFile != null ? currentFile.getAbsolutePath() : "");
        return path + "#" + textLength + "#" + textHash;
    }

    public static void clearAnalysisCache() {
        ANALYSIS_CACHE.clear();
    }

    protected void ensureDocumentIndexed(String text) {
        ensureDocumentIndexed(text, null);
    }

    public JsDocumentAnalysis ensureDocumentIndexed(String text, @Nullable CompletionRequestContext requestContext) {
        String cacheKey = resolveAnalysisCacheKey(text, requestContext, currentFile);

        JsDocumentAnalysis cached = ANALYSIS_CACHE.get(cacheKey);
        if (cached != null && cached.matchesSource(text)) {
            boolean reqClassic = requestContext != null ? requestContext.isClassicScriptMode() : isClassicScriptMode();
            if (cached.isClassicScriptMode() == reqClassic) {
                lastAnalysis = cached;
                return cached;
            }
        }

        JsDocumentAnalysis analysis = buildDocumentAnalysis(text, requestContext);
        ANALYSIS_CACHE.put(cacheKey, analysis);
        lastAnalysis = analysis;
        return analysis;
    }

    /**
     * Traverses class declarations to extract constructor {@code this.<prop> = <rhs>} assignments,
     * class fields, and superclass {@code extends} clauses into the AST and shape table.
     *
     * Ensures instance properties and their inferred types (e.g. arrays for {@code this.items = []})
     * are properly attached as AST properties and isolated from static class members.
     */
    private void ensureClassDeclarationsIndexed(JsSyntaxTree tree, String text,
                                                @Nullable ConcurrentHashMap<String, String> varTypeMap) {
        if (tree == null || text == null || tree.nodeCount <= 1) return;

        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL) {
                indexSingleClassDeclaration(tree, i, text, varTypeMap);
            }
        }
    }

    private void indexSingleClassDeclaration(JsSyntaxTree tree, int classNodeId, String text,
                                            @Nullable ConcurrentHashMap<String, String> varTypeMap) {
        int classStart = tree.nodeStart[classNodeId];
        int classEnd = tree.nodeEnd[classNodeId];
        if (classStart < 0 || classStart >= text.length()) return;
        if (classEnd <= classStart || classEnd > text.length()) classEnd = text.length();

        String className = tree.nodeName[classNodeId];

        // 1. Resolve extends superclass if missing from nodeTypeAnn
        String superName = tree.nodeTypeAnn[classNodeId];
        if (superName == null || superName.isEmpty()) {
            int openBrace = findClassOpeningBrace(text, classStart, classEnd);
            if (openBrace > classStart) {
                String header = text.substring(classStart, openBrace);
                String parsedExtends = extractExtendsClause(header);
                if (parsedExtends != null && !parsedExtends.isEmpty()) {
                    tree.nodeTypeAnn[classNodeId] = parsedExtends;
                    superName = parsedExtends;
                }
            }
        }

        // 2. Identify existing child members and constructor node
        Set<String> existingMembers = new HashSet<>();
        int constructorNodeId = -1;
        int child = tree.nodeChild[classNodeId];
        int childGuard = 0;
        while (child > 0 && child < tree.nodeCount && ++childGuard <= tree.nodeCount) {
            String cName = tree.nodeName[child];
            if (cName != null && !cName.isEmpty()) {
                existingMembers.add(cName);
                if ("constructor".equals(cName)) {
                    constructorNodeId = child;
                }
            }
            // Check if member is marked static in text if not already flagged
            if ((tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) == 0 && cName != null && !cName.isEmpty()) {
                int cStart = tree.nodeStart[child];
                if (cStart > classStart && isPrecededByStaticKeyword(text, cStart)) {
                    tree.nodeExtra[child] |= JsSyntaxTree.FLAG_STATIC;
                }
            }
            child = tree.nodeSibling[child];
        }

        // 3. Scan constructor body for this.<prop> = <rhs> assignments
        int cBodyStart = -1;
        int cBodyEnd = -1;
        if (constructorNodeId > 0) {
            int cStart = tree.nodeStart[constructorNodeId];
            int cEnd = tree.nodeEnd[constructorNodeId];
            if (cStart >= 0 && cStart < text.length()) {
                if (cEnd <= cStart || cEnd > text.length()) cEnd = classEnd;
                int bOpen = text.indexOf('{', cStart);
                if (bOpen >= 0 && bOpen < cEnd) {
                    cBodyStart = bOpen + 1;
                    cBodyEnd = findMatchingBraceForward(text, bOpen, cEnd);
                }
            }
        } else {
            // Locate constructor in text if AST didn't capture a separate node
            int cPos = findConstructorInText(text, classStart, classEnd);
            if (cPos >= 0) {
                int bOpen = text.indexOf('{', cPos);
                if (bOpen >= 0 && bOpen < classEnd) {
                    cBodyStart = bOpen + 1;
                    cBodyEnd = findMatchingBraceForward(text, bOpen, classEnd);
                }
            }
        }

        List<String> constructorProps = new ArrayList<>();
        if (cBodyStart >= 0 && cBodyEnd > cBodyStart) {
            scanThisAssignments(tree, classNodeId, text, cBodyStart, cBodyEnd, existingMembers, constructorProps, varTypeMap);
        }

        // 4. Update shapeTable for this class to ensure all instance properties and methods are present
        List<String> shapeKeys = new ArrayList<>();
        String[] existingShape = tree.shapeTable.get(classNodeId);
        if (existingShape != null) {
            for (String k : existingShape) {
                if (k != null && !k.isEmpty() && !shapeKeys.contains(k) && !isIgnoredClassMember(k)) {
                    if (!isStaticMemberOfClass(tree, classNodeId, k)) {
                        shapeKeys.add(k);
                    }
                }
            }
        }

        child = tree.nodeChild[classNodeId];
        childGuard = 0;
        while (child > 0 && child < tree.nodeCount && ++childGuard <= tree.nodeCount) {
            int cType = tree.nodeType[child];
            if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_PROPERTY || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER) {
                boolean isStatic = (tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) != 0;
                if (!isStatic) {
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty() && !shapeKeys.contains(name) && !isIgnoredClassMember(name)) {
                        shapeKeys.add(name);
                    }
                }
            }
            child = tree.nodeSibling[child];
        }

        for (String cp : constructorProps) {
            if (!shapeKeys.contains(cp)) {
                shapeKeys.add(cp);
            }
        }

        if (!shapeKeys.isEmpty()) {
            tree.shapeTable.put(classNodeId, shapeKeys.toArray(new String[0]));
        }
    }

    private void scanThisAssignments(JsSyntaxTree tree, int classNodeId, String text,
                                     int start, int end, Set<String> existingMembers,
                                     List<String> constructorProps,
                                     @Nullable ConcurrentHashMap<String, String> varTypeMap) {
        String className = tree.nodeName[classNodeId];
        int i = start;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < end) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    int nl = text.indexOf('\n', i + 2);
                    i = nl == -1 ? end : nl + 1;
                    continue;
                } else if (next == '*') {
                    int cEnd = text.indexOf("*/", i + 2);
                    i = cEnd == -1 ? end : cEnd + 2;
                    continue;
                }
            } else if (c == '\'' || c == '"' || c == '`') {
                i = skipStringLiteral(text, i, end, c);
                continue;
            }

            if (c == 't' && i + 5 <= end && text.startsWith("this.", i)) {
                int propStart = i + 5;
                int propEnd = propStart;
                while (propEnd < end && isWordChar(text.charAt(propEnd))) {
                    propEnd++;
                }
                if (propEnd > propStart) {
                    String propName = text.substring(propStart, propEnd);
                    int eqPos = propEnd;
                    while (eqPos < end && Character.isWhitespace(text.charAt(eqPos))) {
                        eqPos++;
                    }
                    if (eqPos < end && text.charAt(eqPos) == '=') {
                        int rhsStart = eqPos + 1;
                        while (rhsStart < end && Character.isWhitespace(text.charAt(rhsStart))) {
                            rhsStart++;
                        }
                        int rhsEnd = rhsStart;
                        int parenDepth = 0;
                        int bracketDepth = 0;
                        int braceDepth = 0;
                        while (rhsEnd < end) {
                            char rc = text.charAt(rhsEnd);
                            if (rc == '(') parenDepth++;
                            else if (rc == ')') parenDepth--;
                            else if (rc == '[') bracketDepth++;
                            else if (rc == ']') bracketDepth--;
                            else if (rc == '{') braceDepth++;
                            else if (rc == '}') braceDepth--;
                            else if ((rc == ';' || rc == '\n') && parenDepth <= 0 && bracketDepth <= 0 && braceDepth <= 0) {
                                break;
                            }
                            rhsEnd++;
                        }
                        String rhs = text.substring(rhsStart, rhsEnd).trim();
                        String inferredType = inferClassFieldType(rhs);

                        if (!existingMembers.contains(propName)) {
                            existingMembers.add(propName);
                            constructorProps.add(propName);
                            tree.addNode(JsSyntaxTree.N_PROPERTY, propStart, propEnd, classNodeId, propName, inferredType, 0);
                        } else {
                            updateExistingMemberType(tree, classNodeId, propName, inferredType);
                        }

                        if (className != null && varTypeMap != null) {
                            varTypeMap.put(className + "." + propName, inferredType);
                        }
                        i = rhsEnd;
                        continue;
                    }
                }
            }
            i++;
        }
    }

    private static String inferClassFieldType(String rhs) {
        if (rhs == null || rhs.isEmpty()) return "any";
        if (rhs.startsWith("[") && rhs.endsWith("]")) return "@ARRAY";
        if (rhs.startsWith("{") && rhs.endsWith("}")) return "@OBJECT";
        if ((rhs.startsWith("\"") && rhs.endsWith("\"")) || (rhs.startsWith("'") && rhs.endsWith("'")) || (rhs.startsWith("`") && rhs.endsWith("`"))) {
            return "@STRING";
        }
        if (rhs.matches("^-?\\d+(\\.\\d+)?$")) return "@NUMBER";
        if (rhs.equals("true") || rhs.equals("false")) return "@BOOLEAN";
        if (rhs.startsWith("new ")) {
            String afterNew = rhs.substring(4).trim();
            int paren = afterNew.indexOf('(');
            String cls = paren != -1 ? afterNew.substring(0, paren).trim() : afterNew;
            if (!cls.isEmpty() && (Character.isJavaIdentifierPart(cls.charAt(0)) || cls.charAt(0) == '$')) return cls;
        }
        return "any";
    }

    private static int findClassOpeningBrace(String text, int start, int end) {
        int i = start;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < end) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    int nl = text.indexOf('\n', i + 2);
                    i = nl == -1 ? end : nl + 1;
                    continue;
                } else if (next == '*') {
                    int cEnd = text.indexOf("*/", i + 2);
                    i = cEnd == -1 ? end : cEnd + 2;
                    continue;
                }
            } else if (c == '{') {
                return i;
            }
            i++;
        }
        return -1;
    }

    private static String extractExtendsClause(String header) {
        if (header == null) return null;
        int extIdx = header.indexOf("extends");
        if (extIdx != -1) {
            int before = extIdx - 1;
            int after = extIdx + 7;
            boolean beforeWord = before >= 0 && Character.isJavaIdentifierPart(header.charAt(before));
            boolean afterWord = after < header.length() && Character.isJavaIdentifierPart(header.charAt(after));
            if (!beforeWord && !afterWord) {
                int idStart = after;
                while (idStart < header.length() && Character.isWhitespace(header.charAt(idStart))) idStart++;
                int idEnd = idStart;
                while (idEnd < header.length() && (Character.isJavaIdentifierPart(header.charAt(idEnd)) || header.charAt(idEnd) == '.')) {
                    idEnd++;
                }
                if (idEnd > idStart) {
                    return header.substring(idStart, idEnd).trim();
                }
            }
        }
        return null;
    }

    private static boolean isPrecededByStaticKeyword(String text, int pos) {
        if (text == null || pos <= 0 || pos > text.length()) return false;
        int p = pos - 1;
        while (p >= 0 && Character.isWhitespace(text.charAt(p))) p--;
        int wordEnd = p + 1;
        while (p >= 0 && Character.isJavaIdentifierPart(text.charAt(p))) p--;
        int wordStart = p + 1;
        if (wordEnd > wordStart && "static".equals(text.substring(wordStart, wordEnd))) {
            return true;
        }
        return false;
    }

    private static int findConstructorInText(String text, int start, int end) {
        int i = start;
        while (i < end) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < end) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    int nl = text.indexOf('\n', i + 2);
                    i = nl == -1 ? end : nl + 1;
                    continue;
                } else if (next == '*') {
                    int cEnd = text.indexOf("*/", i + 2);
                    i = cEnd == -1 ? end : cEnd + 2;
                    continue;
                }
            } else if (c == '\'' || c == '"' || c == '`') {
                i = skipStringLiteral(text, i, end, c);
                continue;
            } else if (c == 'c' && i + 11 <= end && text.startsWith("constructor", i)) {
                int before = i - 1;
                int after = i + 11;
                boolean bWord = before >= 0 && Character.isJavaIdentifierPart(text.charAt(before));
                boolean aWord = after < end && Character.isJavaIdentifierPart(text.charAt(after));
                if (!bWord && !aWord) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    private static int findMatchingBraceForward(String text, int openPos, int maxEnd) {
        int depth = 0;
        int i = openPos;
        while (i < maxEnd) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < maxEnd) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    int nl = text.indexOf('\n', i + 2);
                    i = nl == -1 ? maxEnd : nl + 1;
                    continue;
                } else if (next == '*') {
                    int cEnd = text.indexOf("*/", i + 2);
                    i = cEnd == -1 ? maxEnd : cEnd + 2;
                    continue;
                }
            } else if (c == '\'' || c == '"' || c == '`') {
                i = skipStringLiteral(text, i, maxEnd, c);
                continue;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) return i + 1;
            }
            i++;
        }
        return maxEnd;
    }

    private static int skipStringLiteral(String text, int start, int maxEnd, char quote) {
        int i = start + 1;
        while (i < maxEnd) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            i++;
        }
        return maxEnd;
    }

    private static void updateExistingMemberType(JsSyntaxTree tree, int classNodeId, String propName, String inferredType) {
        if (inferredType == null || "any".equals(inferredType)) return;
        int child = tree.nodeChild[classNodeId];
        int guard = 0;
        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
            if (propName.equals(tree.nodeName[child])) {
                String existing = tree.nodeTypeAnn[child];
                if (existing == null || existing.isEmpty() || "any".equals(existing)) {
                    tree.nodeTypeAnn[child] = inferredType;
                }
                break;
            }
            child = tree.nodeSibling[child];
        }
    }

    public JsDocumentAnalysis buildDocumentAnalysis(String text, @Nullable CompletionRequestContext requestContext) {
        int textLength = text.length();
        int textHash = text.hashCode() ^ (textLength << 16);

        ConcurrentHashMap<String, String> varTypeMap = new ConcurrentHashMap<>();
        ConcurrentHashMap<String, List<String>> bufferObjectShapes = new ConcurrentHashMap<>();
        Map<String, CompletionItem> bufferDeclarations = new LinkedHashMap<>();
        List<CompletionItem> genericSymbols = new ArrayList<>();

        scanBufferDeclarations(text, bufferDeclarations, bufferObjectShapes, varTypeMap);

        boolean parsedViaCst = false;
        JsSyntaxTree syntaxTree = null;
        com.cocode.vcode.ide.core.diagnostic.util.TokenStream tokens = null;
        ScopeTree scopeTree = null;
        final List<String> cstExtractedNames = new ArrayList<>();

        try (CstLease activeLease = acquireActiveCstLease(text, getLanguageId())) {
            if (activeLease != null && !activeLease.isClosed()
                    && activeLease.nativeTreePtr() != 0L && NativeTreeSitterBridge.isAvailable()) {
                JsSyntaxTree tree = activeLease.getJsSyntaxTree();
                if (tree != null && tree.nodeCount > 1) {
                    syntaxTree = tree;
                    scopeTree = ScopeTree.build(syntaxTree);
                    parsedViaCst = true;
                }
            }

            if (!parsedViaCst) {
                tokens = JsLexer.tokenize(text);
                syntaxTree = JsParser.parseFull(text, tokens);
                if (syntaxTree != null) {
                    syntaxTree.buildNodesByOffset();
                }
                scopeTree = ScopeTree.build(syntaxTree);
            }

            CstContextResolver.populateScopeAndTypesFromLease(
                    parsedViaCst ? activeLease : null,
                    text,
                    scopeTree,
                    varTypeMap,
                    syntaxTree
            );

            if (parsedViaCst && activeLease.nativeTreePtr() != 0L) {
                try {
                    NativeTreeSitterBridge.nativeExtractSymbols(activeLease.nativeTreePtr(), (descriptors, names) -> {
                        if (names != null) {
                            Collections.addAll(cstExtractedNames, names);
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        }

        Set<String> builtinNames = new HashSet<>();
        for (CompletionItem item : builtinItems) builtinNames.add(item.getLabel());

        if (syntaxTree != null) {
            ensureClassDeclarationsIndexed(syntaxTree, text, varTypeMap);
            for (int id = 1; id < syntaxTree.nodeCount; id++) {
                int type = syntaxTree.nodeType[id];
                String name = syntaxTree.nodeName[id];
                if (name == null || name.isEmpty() || builtinNames.contains(name)) continue;

                if (type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_PARAM) {
                    int parentId = syntaxTree.nodeParent[id];
                    if (parentId > 0 && parentId < syntaxTree.nodeCount && "{destructure}".equals(syntaxTree.nodeName[parentId])) {
                        String dType = resolveDestructuredType(syntaxTree, scopeTree, id, syntaxTree.nodeStart[id], 0);
                        if (dType != null) {
                            varTypeMap.put(name, dType);
                        }
                    } else if (syntaxTree.nodeTypeAnn[id] != null) {
                        String ann = syntaxTree.nodeTypeAnn[id];
                        if (ann.startsWith("@ELEMENT_OF:") || ann.startsWith("@AWAIT_ELEMENT_OF:")) {
                            ann = resolveElementType(text, ann, syntaxTree.nodeStart[id], syntaxTree, scopeTree, varTypeMap);
                        }
                        varTypeMap.put(name, ann);
                    } else {
                        String jsDocType = extractJsDocType(text, syntaxTree.nodeStart[id]);
                        if (jsDocType != null) {
                            varTypeMap.put(name, jsDocType.toLowerCase());
                        } else if (type == JsSyntaxTree.N_VAR_DECL) {
                            int declPos = syntaxTree.nodeStart[id] + (name != null ? name.length() : 0);
                            inferVariableType(text, declPos, name, text.length(), syntaxTree, scopeTree, varTypeMap);
                        }
                    }
                } else if (type == JsSyntaxTree.N_IMPORT) {
                    int child = syntaxTree.nodeChild[id];
                    int childLoop = 0;
                    while (child > 0 && child < syntaxTree.nodeCount && ++childLoop <= syntaxTree.nodeCount) {
                        String cName = syntaxTree.nodeName[child];
                        if (cName != null && !cName.isEmpty()) {
                            genericSymbols.add(new CompletionItem(cName, cName, "Module", CompletionItem.Type.KEYWORD, 0));
                        }
                        child = syntaxTree.nodeSibling[child];
                    }
                }
            }
        }

        List<int[]> classRanges = new ArrayList<>();
        Set<String> classMembers = new HashSet<>();
        if (syntaxTree != null) {
            for (int i = 1; i < syntaxTree.nodeCount; i++) {
                if (syntaxTree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL || syntaxTree.nodeType[i] == JsSyntaxTree.N_INTERFACE) {
                    classRanges.add(new int[]{syntaxTree.nodeStart[i], syntaxTree.nodeEnd[i]});
                }
            }
            if (syntaxTree.shapeTable != null) {
                for (String[] members : syntaxTree.shapeTable.values()) {
                    if (members != null) {
                        for (String m : members) {
                            if (m != null && !m.isEmpty()) classMembers.add(m);
                        }
                    }
                }
            }
        }

        if (!cstExtractedNames.isEmpty()) {
            for (String symName : cstExtractedNames) {
                if (symName != null && !symName.isEmpty()
                        && !builtinNames.contains(symName)
                        && !classMembers.contains(symName)
                        && (scopeTree == null || !scopeTree.symbols.containsKey(symName))) {
                    genericSymbols.add(new CompletionItem(symName, symName, "Identifier", CompletionItem.Type.VALUE, 0));
                }
            }
        }

        com.cocode.vcode.ide.core.diagnostic.util.TokenStream tokensToScan = tokens;
        if (tokensToScan == null) {
            try {
                tokensToScan = JsLexer.tokenize(text);
            } catch (Throwable ignored) {
            }
        }
        if (tokensToScan != null) {
            for (int t = 0; t < tokensToScan.length; t++) {
                if (tokensToScan.types[t] == com.cocode.vcode.ide.core.diagnostic.util.TokenStream.TK_IDENTIFIER) {
                    int start = tokensToScan.tokenStart[t];

                    // Skip property access and private member access (e.g. this.name, obj.foo, #bar)
                    int pre = start - 1;
                    while (pre >= 0 && Character.isWhitespace(text.charAt(pre))) pre--;
                    if (pre >= 0 && (text.charAt(pre) == '.' || text.charAt(pre) == '#')) {
                        continue;
                    }

                    // Skip tokens defined inside class/interface bodies so they do not leak into global scope
                    boolean insideClass = false;
                    for (int[] range : classRanges) {
                        if (start >= range[0] && start <= range[1]) {
                            insideClass = true;
                            break;
                        }
                    }
                    if (insideClass) continue;

                    int end = (t + 1 < tokensToScan.length) ? tokensToScan.tokenStart[t + 1] : text.length();
                    while (end > start && !isWordChar(text.charAt(end - 1))) end--;
                    if (end - start >= 1) {
                        String w = text.substring(start, end);
                        if (!builtinNames.contains(w)
                                && !classMembers.contains(w)
                                && (scopeTree == null || !scopeTree.symbols.containsKey(w))) {
                            genericSymbols.add(new CompletionItem(w, w, "Word", CompletionItem.Type.VALUE, 0));
                        }
                    }
                }
            }
        }

        boolean classicScriptMode = (requestContext != null)
                ? requestContext.isClassicScriptMode()
                : isClassicScriptMode();

        List<CompletionItem> scopedHtmlSymbols = (requestContext != null && requestContext.getScopedHtmlSymbols() != null)
                ? requestContext.getScopedHtmlSymbols()
                : getScopedHtmlSymbolsFallback();

        List<CompletionItem> scopedHtmlIds = (requestContext != null && requestContext.getScopedHtmlIds() != null)
                ? requestContext.getScopedHtmlIds()
                : getScopedHtmlIdsFallback();

        List<CompletionItem> scopedHtmlClasses = (requestContext != null && requestContext.getScopedHtmlClasses() != null)
                ? requestContext.getScopedHtmlClasses()
                : getScopedHtmlClassesFallback();

        return new JsDocumentAnalysis(
                scopeTree,
                varTypeMap,
                bufferObjectShapes,
                classicScriptMode,
                scopedHtmlSymbols,
                scopedHtmlIds,
                scopedHtmlClasses,
                syntaxTree,
                tokens,
                bufferDeclarations,
                genericSymbols,
                textHash,
                textLength
        );
    }

    private void scanBufferDeclarations(String text) {
        JsDocumentAnalysis a = getCurrentAnalysis();
        scanBufferDeclarations(text, a.getBufferDeclarations(), a.getBufferObjectShapesInternal(), a.getVarTypeMapInternal());
    }

    private void scanBufferDeclarations(String text,
                                        @NonNull Map<String, CompletionItem> bufferDeclarations,
                                        @NonNull ConcurrentHashMap<String, List<String>> bufferObjectShapes,
                                        @NonNull ConcurrentHashMap<String, String> varTypeMap) {
        if (text == null || text.isEmpty()) return;

        Matcher varMatcher = Pattern.compile(
                "\\b(?:const|let|var)\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)(?:\\s*:\\s*[^=;\\n]+)?(?:\\s*=\\s*([^;\\n]+))?",
                Pattern.MULTILINE
        ).matcher(text);

        while (varMatcher.find()) {
            String name = varMatcher.group(1);
            if (name == null || name.isEmpty() || ProjectSymbolIndex.isJsReservedWord(name)) continue;

            bufferDeclarations.put(name, new CompletionItem(name, name, "Variable", CompletionItem.Type.VALUE, 0));

            String rhs = varMatcher.group(2);
            if (rhs != null) {
                rhs = rhs.trim();
                if (rhs.startsWith("{")) {
                    int start = varMatcher.end(1);
                    int braceStart = text.indexOf('{', start);
                    if (braceStart != -1) {
                        int braceEnd = findClosingBrace(text, braceStart);
                        if (braceEnd > braceStart) {
                            String objBody = text.substring(braceStart + 1, braceEnd);
                            List<String> keys = extractObjectLiteralKeys(objBody);
                            if (!keys.isEmpty()) {
                                bufferObjectShapes.put(name, keys);
                            }
                        }
                    }
                } else if (rhs.startsWith("new ")) {
                    String afterNew = rhs.substring(4).trim();
                    Matcher classMatcher = Pattern.compile("^([a-zA-Z_$][a-zA-Z0-9_$]*)").matcher(afterNew);
                    if (classMatcher.find()) {
                        varTypeMap.put(name, classMatcher.group(1));
                    }
                }
            }
        }

        Matcher desMatcher = Pattern.compile(
                "\\b(?:const|let|var)\\s*\\{([^}]+)\\}\\s*=\\s*([^;\\n]+)",
                Pattern.MULTILINE
        ).matcher(text);
        while (desMatcher.find()) {
            String inner = desMatcher.group(1);
            String rhs = desMatcher.group(2);
            if (inner == null || inner.isEmpty()) continue;
            for (String part : inner.split(",")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) continue;
                int eq = trimmed.indexOf('=');
                if (eq != -1) trimmed = trimmed.substring(0, eq).trim();
                int colon = trimmed.indexOf(':');
                String propName = (colon != -1) ? trimmed.substring(0, colon).trim() : trimmed;
                String varName = (colon != -1) ? trimmed.substring(colon + 1).trim() : trimmed;
                if (!varName.isEmpty() && !ProjectSymbolIndex.isJsReservedWord(varName)) {
                    bufferDeclarations.put(varName, new CompletionItem(varName, varName, "Variable", CompletionItem.Type.VALUE, 0));
                    if (!varTypeMap.containsKey(varName)) {
                        varTypeMap.put(varName, "@DESTRUCTURE_PROP:" + propName);
                    }
                }
            }
        }

        Matcher fnMatcher = Pattern.compile("\\bfunction\\s*\\*?\\s*([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*\\(").matcher(text);
        while (fnMatcher.find()) {
            String name = fnMatcher.group(1);
            if (name != null && !name.isEmpty() && !ProjectSymbolIndex.isJsReservedWord(name)) {
                bufferDeclarations.put(name, new CompletionItem(name, name, "Function", CompletionItem.Type.FUNCTION, 0));
            }
        }

        Matcher classMatcher = Pattern.compile("\\bclass\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)").matcher(text);
        while (classMatcher.find()) {
            String name = classMatcher.group(1);
            if (name != null && !name.isEmpty() && !ProjectSymbolIndex.isJsReservedWord(name)) {
                bufferDeclarations.put(name, new CompletionItem(name, name, "Class", CompletionItem.Type.KEYWORD, 0));
            }
        }

        Matcher typeMatcher = Pattern.compile("\\b(?:interface|type|enum)\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)").matcher(text);
        while (typeMatcher.find()) {
            String name = typeMatcher.group(1);
            if (name != null && !name.isEmpty() && !ProjectSymbolIndex.isJsReservedWord(name)) {
                bufferDeclarations.put(name, new CompletionItem(name, name, "Type", CompletionItem.Type.VALUE, 0));
            }
        }
    }

    private int findClosingBrace(String text, int openBraceIdx) {
        int depth = 0;
        int len = text.length();
        boolean inStr = false;
        char strQuote = 0;
        for (int i = openBraceIdx; i < len; i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') {
                    i++;
                } else if (c == strQuote) {
                    inStr = false;
                }
                continue;
            }
            if (c == '"' || c == '\'' || c == '`') {
                inStr = true;
                strQuote = c;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private List<String> extractObjectLiteralKeys(String objBody) {
        List<String> keys = new ArrayList<>();
        if (objBody == null || objBody.isEmpty()) return keys;
        int len = objBody.length();
        int braceDepth = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        boolean inStr = false;
        char strQuote = 0;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        int i = 0;
        while (i < len) {
            char c = objBody.charAt(i);

            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                i++;
                continue;
            }
            if (inBlockComment) {
                if (c == '*' && i + 1 < len && objBody.charAt(i + 1) == '/') {
                    inBlockComment = false;
                    i += 2;
                    continue;
                }
                i++;
                continue;
            }
            if (inStr) {
                if (c == '\\') {
                    i += 2;
                    continue;
                }
                if (c == strQuote) {
                    inStr = false;
                }
                i++;
                continue;
            }

            if (c == '/' && i + 1 < len) {
                char next = objBody.charAt(i + 1);
                if (next == '/') {
                    inLineComment = true;
                    i += 2;
                    continue;
                } else if (next == '*') {
                    inBlockComment = true;
                    i += 2;
                    continue;
                }
            }

            if (c == '"' || c == '\'' || c == '`') {
                inStr = true;
                strQuote = c;
                i++;
                continue;
            }

            if (c == '{') {
                braceDepth++;
                i++;
                continue;
            } else if (c == '}') {
                if (braceDepth > 0) braceDepth--;
                i++;
                continue;
            } else if (c == '[') {
                bracketDepth++;
                i++;
                continue;
            } else if (c == ']') {
                if (bracketDepth > 0) bracketDepth--;
                i++;
                continue;
            } else if (c == '(') {
                parenDepth++;
                i++;
                continue;
            } else if (c == ')') {
                if (parenDepth > 0) parenDepth--;
                i++;
                continue;
            }

            // Only extract keys strictly at top level (depth 0 across all brackets/braces/parens)
            if (braceDepth == 0 && bracketDepth == 0 && parenDepth == 0) {
                if (Character.isJavaIdentifierStart(c)) {
                    int start = i;
                    while (i < len && Character.isJavaIdentifierPart(objBody.charAt(i))) {
                        i++;
                    }
                    String word = objBody.substring(start, i);
                    int peek = i;
                    while (peek < len && Character.isWhitespace(objBody.charAt(peek))) {
                        peek++;
                    }
                    if (peek < len) {
                        char pc = objBody.charAt(peek);
                        if (pc == ':' || pc == '(') {
                            if (!ProjectSymbolIndex.isJsReservedWord(word) && !keys.contains(word)) {
                                keys.add(word);
                            }
                        }
                    }
                    continue;
                }
            }

            i++;
        }
        return keys;
    }

    private String resolveElementType(String text, String typeAnn, int dotPos) {
        JsDocumentAnalysis a = getCurrentAnalysis();
        return resolveElementType(text, typeAnn, dotPos, a.getSyntaxTree(), a.getScopeTree(), a.getVarTypeMap());
    }

    private String resolveElementType(String text, String typeAnn, int dotPos,
                                      @Nullable JsSyntaxTree cachedTree, @Nullable ScopeTree cachedScopeTree, @NonNull Map<String, String> varTypeMap) {
        if (typeAnn == null) return null;
        boolean isAwait = typeAnn.startsWith("@AWAIT_ELEMENT_OF:");
        if (!isAwait && !typeAnn.startsWith("@ELEMENT_OF:")) {
            return typeAnn;
        }
        String iterName = isAwait ? typeAnn.substring(18) : typeAnn.substring(12);
        String iterType = null;
        int iterDeclId = 0;
        if (cachedTree != null && cachedScopeTree != null) {
            int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] resolved = cachedScopeTree.lookupSymbol(iterName, currentScope, dotPos, cachedTree);
            if (resolved != null) {
                iterDeclId = resolved[1];
                iterType = cachedTree.nodeTypeAnn[iterDeclId];
                if (iterType == null && cachedTree.shapeTable != null && cachedTree.shapeTable.containsKey(iterDeclId)) {
                    iterType = "@INLINE_SHAPE_NODE:" + iterDeclId;
                }
            }
        }
        if (iterType == null) {
            iterType = varTypeMap.get(iterName);
        }
        if (iterType == null) {
            return "@ANY";
        }
        iterType = normalizeTypeScriptType(iterType);

        String elemType = "@ANY";
        if (iterType.equals("@ARRAY_OF_STRING")) {
            elemType = "@STRING";
        } else if (iterType.equals("@ARRAY_OF_NUMBER")) {
            elemType = "@NUMBER";
        } else if (iterType.equals("@ARRAY_OF_BOOLEAN")) {
            elemType = "@BOOLEAN";
        } else if (iterType.startsWith("@ARRAY_OF_INLINE_SHAPE:")) {
            elemType = "@INLINE_SHAPE:" + iterType.substring(23);
        } else if (iterType.startsWith("@ARRAY_OF_TS:")) {
            String innerTs = iterType.substring(13).trim();
            elemType = normalizeTypeScriptType(innerTs);
        } else if (iterType.startsWith("@ARRAY_OF_PROMISE_OF:")) {
            String pVal = iterType.substring(21).trim();
            elemType = isAwait ? pVal : "@PROMISE";
        } else if (iterType.equals("@ARRAY_OF_PROMISE")) {
            elemType = isAwait ? "@ANY" : "@PROMISE";
        } else if (iterType.equals("@STRING") || iterType.equals("string")) {
            elemType = "@STRING";
        } else if (iterType.equals("@ARRAY") || iterType.equals("array")) {
            if (iterDeclId > 0 && cachedTree != null && text != null) {
                int start = cachedTree.nodeStart[iterDeclId];
                int end = cachedTree.nodeEnd[iterDeclId];
                if (start >= 0 && end <= text.length() && start < end) {
                    String declText = text.substring(start, end);
                    int bOpen = declText.indexOf('[');
                    if (bOpen != -1) {
                        String arrBody = declText.substring(bOpen + 1).trim();
                        if (arrBody.startsWith("'") || arrBody.startsWith("\"") || arrBody.startsWith("`")) {
                            elemType = "@STRING";
                        } else if (!arrBody.isEmpty() && Character.isDigit(arrBody.charAt(0))) {
                            elemType = "@NUMBER";
                        } else if (arrBody.startsWith("Promise.resolve")) {
                            if (isAwait) {
                                int pStart = arrBody.indexOf('(');
                                if (pStart != -1) {
                                    String arg = arrBody.substring(pStart + 1).trim();
                                    if (arg.startsWith("'") || arg.startsWith("\"") || arg.startsWith("`")) {
                                        elemType = "@STRING";
                                    } else if (!arg.isEmpty() && Character.isDigit(arg.charAt(0))) {
                                        elemType = "@NUMBER";
                                    }
                                }
                            } else {
                                elemType = "@PROMISE";
                            }
                        }
                    }
                }
            }
        }

        if (isAwait) {
            elemType = unwrapPromiseInternalType(elemType);
        }
        return elemType;
    }

    private String extractJsDocType(String text, int declStart) {
        int limit = Math.max(0, declStart - 2000);
        String window = text.substring(limit, declStart);
        int commentEndInWindow = window.lastIndexOf("*/");
        if (commentEndInWindow != -1) {
            int commentEnd = limit + commentEndInWindow;
            String between = text.substring(commentEnd + 2, declStart);
            if (between.trim().isEmpty()) {
                int commentStartInWindow = window.lastIndexOf("/**", commentEndInWindow);
                if (commentStartInWindow != -1) {
                    int commentStart = limit + commentStartInWindow;
                    String jsdoc = text.substring(commentStart, commentEnd);
                    Matcher m = PAT_JSDOC_TYPE.matcher(jsdoc);
                    if (m.find()) {
                        return m.group(1);
                    }
                }
            }
        }
        return null;
    }

    private void inferVariableType(String text, int afterDeclEnd, String varName, int scanLimit) {
        JsDocumentAnalysis a = getCurrentAnalysis();
        inferVariableType(text, afterDeclEnd, varName, scanLimit, a.getSyntaxTree(), a.getScopeTree(), a.getVarTypeMapInternal());
    }

    private void inferVariableType(String text, int afterDeclEnd, String varName, int scanLimit,
                                   @Nullable JsSyntaxTree cachedTree, @Nullable ScopeTree cachedScopeTree, @NonNull ConcurrentHashMap<String, String> varTypeMap) {
        if (afterDeclEnd >= scanLimit) return;
        int maxEnd = Math.min(afterDeclEnd + 500, scanLimit);
        int eqPos = findDeclarationInitializerEquals(text, afterDeclEnd, maxEnd);

        // Preserve explicit TypeScript annotations (`const pair: [string, number] = ...`)
        // before falling back to literal RHS heuristics.
        int colonScan = afterDeclEnd;
        while (colonScan < maxEnd && Character.isWhitespace(text.charAt(colonScan))) {
            colonScan++;
        }
        if (colonScan < maxEnd && text.charAt(colonScan) == ':') {
            int annEnd = (eqPos > colonScan) ? eqPos : maxEnd;
            if (eqPos == -1) {
                for (int k = colonScan + 1; k < maxEnd; k++) {
                    char ch = text.charAt(k);
                    if (ch == ';' || ch == '\n') {
                        annEnd = k;
                        break;
                    }
                }
            }
            String explicitAnn = text.substring(colonScan, annEnd).trim();
            String normExplicit = normalizeTypeScriptType(explicitAnn);
            if (normExplicit != null && !normExplicit.isEmpty()) {
                varTypeMap.put(varName, explicitAnn);
                return;
            }
        }

        if (eqPos == -1) {
            int p = afterDeclEnd;
            while (p < maxEnd && Character.isWhitespace(text.charAt(p))) p++;
            if (p + 2 < maxEnd && text.charAt(p) == 'o' && text.charAt(p + 1) == 'f'
                    && Character.isWhitespace(text.charAt(p + 2))) {
                p += 3;
                while (p < maxEnd && Character.isWhitespace(text.charAt(p))) p++;
                int iterStart = p;
                while (p < maxEnd && isWordChar(text.charAt(p))) p++;
                if (p > iterStart) {
                    varTypeMap.put(varName, "@ELEMENT_OF:" + text.substring(iterStart, p));
                }
            }
            return;
        }

        int exprStart = eqPos + 1;
        while (exprStart < maxEnd && Character.isWhitespace(text.charAt(exprStart))) {
            exprStart++;
        }
        if (exprStart >= maxEnd) return;

        String snippet = extractInitializerStatement(text, exprStart, maxEnd);
        if (snippet.isEmpty()) return;

        String inferred = JsTypeInference.inferFromText(snippet, cachedTree, cachedScopeTree, varTypeMap);
        if ((inferred == null || "@ANY".equals(inferred)) && snippet.startsWith("await ")) {
            String awaited = snippet.substring(6).trim();
            if (awaited.endsWith(")")) {
                int openP = findMatchingOpenParen(awaited, awaited.length() - 1);
                if (openP > 0) {
                    int cStart = openP - 1;
                    while (cStart >= 0 && (isWordChar(awaited.charAt(cStart)) || awaited.charAt(cStart) == '.')) {
                        cStart--;
                    }
                    String callee = awaited.substring(cStart + 1, openP).trim();
                    if (!callee.isEmpty()) {
                        String resolvedCall = resolveCallReturnType(callee, afterDeclEnd, text, cachedTree, cachedScopeTree, varTypeMap);
                        if (resolvedCall != null) {
                            inferred = unwrapPromiseInternalType(resolvedCall);
                        }
                    }
                }
            }
        }
        if (inferred != null) {
            if (inferred.startsWith("@ARRAY_OF_")
                    || inferred.startsWith("@TUPLE_OF_")
                    || inferred.startsWith("@UNION_TYPES:")
                    || inferred.startsWith("@PROMISE")
                    || inferred.startsWith("@REQUIRE:")
                    || inferred.startsWith("@REQUIRE_PROP:")
                    || inferred.startsWith("@IMPORT:")
                    || inferred.startsWith("@INLINE_")
                    || !inferred.startsWith("@")) {
                varTypeMap.put(varName, inferred);
            } else {
                String normalized = inferred.startsWith("@") ? inferred.substring(1).toLowerCase() : inferred;
                varTypeMap.put(varName, normalized);
            }
        } else if (snippet.startsWith("new ")) {
            String afterNew = snippet.substring(4).trim();
            int paren = afterNew.indexOf('(');
            String cls = paren != -1 ? afterNew.substring(0, paren).trim() : afterNew;
            if (!cls.isEmpty() && isWordChar(cls.charAt(0))) {
                varTypeMap.put(varName, cls);
            }
        } else if (snippet.contains("getContext('2d')") || snippet.contains("getContext(\"2d\")")) {
            varTypeMap.put(varName, "canvascontext");
        } else if (snippet.startsWith("document.querySelector") || snippet.startsWith("document.getElementById") || snippet.startsWith("document.createElement")) {
            varTypeMap.put(varName, "element");
        } else if (snippet.startsWith("document.querySelectorAll") || snippet.startsWith("document.getElementsBy")) {
            varTypeMap.put(varName, "nodelist");
        } else if (snippet.equals("document.body") || snippet.equals("document.documentElement")
                || snippet.equals("document.head") || snippet.equals("document.activeElement")) {
            varTypeMap.put(varName, "element");
        } else if (snippet.startsWith("getComputedStyle(") || snippet.startsWith("window.getComputedStyle(")) {
            varTypeMap.put(varName, "css_style_decl");
        }
    }

    /**
     * Locates the declaration's own assignment {@code =} before any statement boundary or
     * block body starts, skipping TypeScript type annotations after {@code :}.
     */
    private static int findDeclarationInitializerEquals(String text, int start, int maxEnd) {
        int angleDepth = 0;
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        boolean inTypeAnnotation = false;
        char inQuote = 0;

        for (int i = start; i < maxEnd; i++) {
            char c = text.charAt(i);
            if (inQuote != 0) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == inQuote) {
                    inQuote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                if (!inTypeAnnotation) {
                    return -1;
                }
                inQuote = c;
                continue;
            }

            if (inTypeAnnotation) {
                if (c == '<') angleDepth++;
                else if (c == '>' && angleDepth > 0) angleDepth--;
                else if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == ')' && parenDepth == 0 && braceDepth == 0 && bracketDepth == 0 && angleDepth == 0) {
                    return -1;
                } else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                else if (c == '{') braceDepth++;
                else if (c == '}' && braceDepth > 0) braceDepth--;
                else if (angleDepth == 0 && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                    if (c == '=') {
                        if (i + 1 < maxEnd && (text.charAt(i + 1) == '>' || text.charAt(i + 1) == '=')) {
                            i++;
                            continue;
                        }
                        return i;
                    }
                    if (c == ';' || c == '\n' || c == ',') {
                        return -1;
                    }
                }
                continue;
            }

            if (c == ':') {
                inTypeAnnotation = true;
                continue;
            }
            if (c == '=') {
                if (i + 1 < maxEnd && (text.charAt(i + 1) == '>' || text.charAt(i + 1) == '=')) {
                    return -1;
                }
                return i;
            }
            if (c == ';' || c == '\n' || c == ',' || c == ')' || c == '{' || c == '}') {
                return -1;
            }
        }
        return -1;
    }

    /**
     * Reads an initializer expression starting at {@code start}, allowing newlines inside
     * balanced braces, brackets, parentheses, and template strings.
     */
    private static String extractInitializerStatement(String text, int start, int maxEnd) {
        int braceDepth = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        char inQuote = 0;
        for (int i = start; i < maxEnd; i++) {
            char c = text.charAt(i);
            if (inQuote != 0) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == inQuote) {
                    inQuote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                inQuote = c;
            } else if (c == '{') {
                braceDepth++;
            } else if (c == '}' && braceDepth > 0) {
                braceDepth--;
            } else if (c == '[') {
                bracketDepth++;
            } else if (c == ']' && bracketDepth > 0) {
                bracketDepth--;
            } else if (c == '(') {
                parenDepth++;
            } else if (c == ')' && parenDepth > 0) {
                parenDepth--;
            } else if (braceDepth == 0 && bracketDepth == 0 && parenDepth == 0 && (c == ';' || c == '\n')) {
                return text.substring(start, i).trim();
            }
        }
        return text.substring(start, maxEnd).trim();
    }

    public JsSyntaxTree getCachedTree() {
        return getCurrentAnalysis().getSyntaxTree();
    }

    public ScopeTree getCachedScopeTree() {
        return getCurrentAnalysis().getScopeTree();
    }

    private int findTokenIndexAtOffset(com.cocode.vcode.ide.core.diagnostic.util.TokenStream tokens, int cursorPos) {
        if (tokens == null || tokens.length == 0) return -1;
        if (cursorPos < 0) return -1;
        if (cursorPos < tokens.length) return cursorPos;
        if (cursorPos - 1 >= 0 && cursorPos - 1 < tokens.length) return cursorPos - 1;
        return tokens.length - 1;
    }

    public static Map<String, String> extractObjectTypePropertyMap(String text) {
        Map<String, String> map = new LinkedHashMap<>();
        if (text == null) return map;
        String s = text.trim();
        if (s.startsWith("{") && s.endsWith("}")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.isEmpty()) return map;

        int n = s.length();
        int depthBrace = 0;
        int depthParen = 0;
        int depthBracket = 0;
        int depthAngle = 0;
        boolean inQuote = false;
        char quoteChar = 0;

        int memberStart = 0;

        for (int i = 0; i <= n; i++) {
            char c = i < n ? s.charAt(i) : ';';

            if (inQuote) {
                if (c == quoteChar && s.charAt(i - 1) != '\\') {
                    inQuote = false;
                }
                continue;
            }

            if (c == '\'' || c == '"' || c == '`') {
                inQuote = true;
                quoteChar = c;
                continue;
            }

            if (c == '{') depthBrace++;
            else if (c == '}' && depthBrace > 0) depthBrace--;
            else if (c == '(') depthParen++;
            else if (c == ')' && depthParen > 0) depthParen--;
            else if (c == '[') depthBracket++;
            else if (c == ']' && depthBracket > 0) depthBracket--;
            else if (c == '<') depthAngle++;
            else if (c == '>' && depthAngle > 0) depthAngle--;

            if ((c == ';' || c == ',' || c == '\n' || i == n) && depthBrace == 0 && depthParen == 0 && depthBracket == 0 && depthAngle == 0) {
                String member = s.substring(memberStart, i).trim();
                memberStart = i + 1;
                if (member.isEmpty()) continue;

                if (member.startsWith("readonly ")) {
                    member = member.substring(9).trim();
                }

                int parenIdx = member.indexOf('(');
                int colonIdx = member.indexOf(':');

                if (parenIdx >= 0 && (colonIdx < 0 || parenIdx < colonIdx)) {
                    String propName = member.substring(0, parenIdx).trim();
                    if (propName.endsWith("?")) propName = propName.substring(0, propName.length() - 1).trim();
                    if (!propName.isEmpty()) {
                        int closeParen = member.lastIndexOf(')');
                        String retType = "@FUNCTION";
                        if (closeParen >= 0 && closeParen < member.length()) {
                            int retColon = member.indexOf(':', closeParen);
                            if (retColon >= 0) {
                                retType = member.substring(retColon + 1).trim();
                            }
                        }
                        map.put(propName, retType);
                    }
                } else if (colonIdx >= 0) {
                    String propName = member.substring(0, colonIdx).trim();
                    if (propName.endsWith("?")) {
                        propName = propName.substring(0, propName.length() - 1).trim();
                    }
                    if ((propName.startsWith("'") && propName.endsWith("'")) ||
                            (propName.startsWith("\"") && propName.endsWith("\""))) {
                        propName = propName.substring(1, propName.length() - 1);
                    }
                    String propType = member.substring(colonIdx + 1).trim();
                    if (!propName.isEmpty()) {
                        map.put(propName, propType);
                    }
                }
            }
        }
        return map;
    }

    public static String normalizeTypeScriptType(String typeAnn) {
        if (typeAnn == null) return null;
        String t = typeAnn.trim();
        if (t.startsWith(":")) {
            t = t.substring(1).trim();
        }
        if (t.isEmpty()) return null;
        if (t.startsWith("@")) return t;

        while (t.startsWith("(") && t.endsWith(")")) {
            t = t.substring(1, t.length() - 1).trim();
        }

        if (t.contains("|")) {
            String[] parts = t.split("\\|");
            String nonNullPart = null;
            for (String p : parts) {
                String trimmed = p.trim();
                if (!trimmed.isEmpty() && !trimmed.equals("null") && !trimmed.equals("undefined") && !trimmed.equals("void")) {
                    nonNullPart = trimmed;
                    break;
                }
            }
            if (nonNullPart != null) {
                t = nonNullPart;
            }
        }

        while (t.startsWith("(") && t.endsWith(")")) {
            t = t.substring(1, t.length() - 1).trim();
        }

        t = t.replaceAll("\\[\\s*\\]", "[]");

        if (t.endsWith("[]")) {
            String element = t.substring(0, t.length() - 2).trim();
            return "@ARRAY_OF_TS:" + element;
        }

        if ((t.startsWith("Array<") || t.startsWith("ReadonlyArray<")) && t.endsWith(">")) {
            int start = t.indexOf('<');
            String element = t.substring(start + 1, t.length() - 1).trim();
            return "@ARRAY_OF_TS:" + element;
        }

        // Tuple type: [ string, number ]
        if (t.startsWith("[") && t.endsWith("]")) {
            String inner = t.substring(1, t.length() - 1).trim();
            if (inner.isEmpty()) {
                return "@ARRAY";
            }
            List<String> elems = splitTopLevelCommas(inner);
            if (elems.isEmpty()) {
                return "@ARRAY";
            }
            return "@TUPLE_OF_TS:" + String.join(",", elems);
        }

        if (t.startsWith("Promise<") && t.endsWith(">")) {
            String element = t.substring(8, t.length() - 1).trim();
            return "@PROMISE_OF_TS:" + element;
        }

        if (t.startsWith("{") && t.endsWith("}")) {
            return "@INLINE_TS_OBJECT:" + t;
        }

        if (t.equals("string")) return "@STRING";
        if (t.equals("number")) return "@NUMBER";
        if (t.equals("boolean")) return "@BOOLEAN";
        if (t.equals("any")) return "@ANY";
        if (t.equals("unknown")) return "@UNKNOWN";
        if (t.equals("never") || t.equals("void")) return "@ANY";
        if (t.equals("null")) return "@NULL";
        if (t.equals("undefined")) return "@UNDEFINED";

        if (t.equals("CSSStyleDeclaration")) {
            return "@CSS_STYLE_DECL";
        }
        if (t.endsWith("Element") || t.equals("Element") || t.equals("Node") || t.equals("Document")) {
            return "@DOM_ELEMENT:" + t;
        }

        if (t.endsWith("Event") || t.equals("Event")) {
            return "@DOM_EVENT:" + t;
        }

        if (t.equals("Response") || t.equals("Request") || t.equals("Headers") || t.equals("FormData") ||
                t.equals("URL") || t.equals("URLSearchParams") || t.equals("Map") || t.equals("Set") ||
                t.equals("Date") || t.equals("RegExp")) {
            return "@" + t.toUpperCase();
        }

        return t;
    }

    public static List<String> splitTopLevelCommas(String text) {
        List<String> list = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return list;

        int start = 0;
        int angleDepth = 0;
        int squareDepth = 0;
        int curlyDepth = 0;
        int parenDepth = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') angleDepth++;
            else if (c == '>') { if (angleDepth > 0) angleDepth--; }
            else if (c == '[') squareDepth++;
            else if (c == ']') { if (squareDepth > 0) squareDepth--; }
            else if (c == '{') curlyDepth++;
            else if (c == '}') { if (curlyDepth > 0) curlyDepth--; }
            else if (c == '(') parenDepth++;
            else if (c == ')') { if (parenDepth > 0) parenDepth--; }
            else if (c == ',' && angleDepth == 0 && squareDepth == 0 && curlyDepth == 0 && parenDepth == 0) {
                String part = text.substring(start, i).trim();
                if (!part.isEmpty()) list.add(part);
                start = i + 1;
            }
        }
        if (start < text.length()) {
            String part = text.substring(start).trim();
            if (!part.isEmpty()) list.add(part);
        }
        return list;
    }

    private String findNarrowedTypeForSymbol(JsSyntaxTree tree, String source, String symbol, int offset) {
        if (tree == null || source == null || symbol == null || offset <= 0 || offset > source.length()) return null;

        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_IF_STMT || type == JsSyntaxTree.N_WHILE_STMT) {
                int start = tree.nodeStart[i];
                int end = tree.nodeEnd[i];
                if (start < offset && (end <= 0 || offset <= end)) {
                    String narrowed = inspectConditionForTypeGuard(tree, source, i, symbol, offset);
                    if (narrowed != null) return narrowed;
                }
            }
        }
        return null;
    }

    private String inspectConditionForTypeGuard(JsSyntaxTree tree, String source, int ifNode, String symbol, int offset) {
        int ifStart = tree.nodeStart[ifNode];
        int openParen = source.indexOf('(', ifStart);
        if (openParen < 0 || openParen >= offset) return null;

        int closeParen = -1;
        int depth = 0;
        int maxScan = Math.min(source.length(), ifStart + 2000);
        for (int p = openParen; p < maxScan; p++) {
            char c = source.charAt(p);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) {
                    closeParen = p;
                    break;
                }
            }
        }
        if (closeParen < 0 || offset <= closeParen) return null;

        String cond = source.substring(openParen + 1, closeParen).trim();
        if (!cond.contains(symbol)) return null;

        boolean isElseBranch = false;
        int elseIdx = source.indexOf("else", closeParen);
        if (elseIdx > 0 && elseIdx < offset && (tree.nodeEnd[ifNode] <= 0 || elseIdx < tree.nodeEnd[ifNode])) {
            isElseBranch = true;
        }

        return evaluateTypeGuardCondition(cond, symbol, isElseBranch);
    }

    private String evaluateTypeGuardCondition(String cond, String symbol, boolean isElseBranch) {
        String typeofPattern = "typeof\\s+" + java.util.regex.Pattern.quote(symbol) + "\\s*(===?|!==?)\\s*['\"]([a-zA-Z]+)['\"]";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(typeofPattern).matcher(cond);
        if (m.find()) {
            String op = m.group(1);
            String type = m.group(2);
            boolean isEq = op.startsWith("==");
            if ((isEq && !isElseBranch) || (!isEq && isElseBranch)) {
                return mapTypeofResultToType(type);
            }
        }

        String reverseTypeof = "['\"]([a-zA-Z]+)['\"]\\s*(===?|!==?)\\s*typeof\\s+" + java.util.regex.Pattern.quote(symbol);
        java.util.regex.Matcher m2 = java.util.regex.Pattern.compile(reverseTypeof).matcher(cond);
        if (m2.find()) {
            String type = m2.group(1);
            String op = m2.group(2);
            boolean isEq = op.startsWith("==");
            if ((isEq && !isElseBranch) || (!isEq && isElseBranch)) {
                return mapTypeofResultToType(type);
            }
        }

        String instPattern = java.util.regex.Pattern.quote(symbol) + "\\s+instanceof\\s+([A-Za-z0-9_$]+)";
        java.util.regex.Matcher mInst = java.util.regex.Pattern.compile(instPattern).matcher(cond);
        if (mInst.find() && !isElseBranch) {
            return mInst.group(1);
        }

        String arrayPattern = "Array\\.isArray\\s*\\(\\s*" + java.util.regex.Pattern.quote(symbol) + "\\s*\\)";
        if (java.util.regex.Pattern.compile(arrayPattern).matcher(cond).find() && !isElseBranch) {
            return "@ARRAY";
        }

        return null;
    }

    private static String mapTypeofResultToType(String typeStr) {
        if ("string".equals(typeStr)) return "@STRING";
        if ("number".equals(typeStr)) return "@NUMBER";
        if ("boolean".equals(typeStr)) return "@BOOLEAN";
        if ("function".equals(typeStr)) return "@FUNCTION";
        if ("object".equals(typeStr)) return "@OBJECT";
        if ("undefined".equals(typeStr)) return "@UNDEFINED";
        if ("symbol".equals(typeStr)) return "@SYMBOL";
        if ("bigint".equals(typeStr)) return "@BIGINT";
        return "@ANY";
    }

    public List<CompletionItem> getEnumMembers(JsSyntaxTree tree, int enumNodeId, String word) {
        List<CompletionItem> members = new ArrayList<>();
        if (tree == null || enumNodeId <= 0) return members;
        int childId = tree.nodeChild[enumNodeId];
        int childLoop = 0;
        while (childId > 0 && childId < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[childId] == JsSyntaxTree.N_PROPERTY) {
                String mem = tree.nodeName[childId];
                if (mem != null && !mem.isEmpty()) {
                    CompletionItem ci = new CompletionItem(mem, mem, "Enum Member", CompletionItem.Type.VALUE, 0);
                    ci.setReplaceLength(word.length());
                    members.add(ci);
                }
            }
            childId = tree.nodeSibling[childId];
        }
        return members;
    }

    public List<CompletionItem> getInterfaceMembers(JsSyntaxTree tree, int ifaceNodeId, String word) {
        Map<String, CompletionItem> outMap = new LinkedHashMap<>();
        Set<Integer> visited = new HashSet<>();
        collectInterfaceMembers(tree, ifaceNodeId, outMap, visited, word);
        return new ArrayList<>(outMap.values());
    }

    private void collectInterfaceMembers(JsSyntaxTree tree, int ifaceNodeId, Map<String, CompletionItem> outMap, Set<Integer> visited, String word) {
        if (tree == null || ifaceNodeId <= 0 || !visited.add(ifaceNodeId)) return;
        int childId = tree.nodeChild[ifaceNodeId];
        int childLoop = 0;
        while (childId > 0 && childId < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[childId] == JsSyntaxTree.N_PROPERTY || tree.nodeType[childId] == JsSyntaxTree.N_METHOD) {
                String mem = tree.nodeName[childId];
                if (mem != null && !mem.isEmpty() && !outMap.containsKey(mem)) {
                    CompletionItem.Type type = tree.nodeType[childId] == JsSyntaxTree.N_METHOD ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    CompletionItem ci = new CompletionItem(mem, mem, "Interface Member", type, 0);
                    ci.setReplaceLength(word.length());
                    outMap.put(mem, ci);
                }
            }
            childId = tree.nodeSibling[childId];
        }
        String extendsName = tree.nodeTypeAnn[ifaceNodeId];
        if (extendsName != null && !extendsName.isEmpty()) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
                if ((tree.nodeType[id] == JsSyntaxTree.N_INTERFACE || tree.nodeType[id] == JsSyntaxTree.N_CLASS_DECL) &&
                        extendsName.equals(tree.nodeName[id])) {
                    collectInterfaceMembers(tree, id, outMap, visited, word);
                    break;
                }
            }
        }
    }

    private static List<String> splitUnionTypes(String payload) {
        List<String> branches = new ArrayList<>();
        if (payload == null || payload.isEmpty()) return branches;
        for (String raw : payload.split(",")) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            if (!trimmed.startsWith("@") && !branches.isEmpty()) {
                String last = branches.get(branches.size() - 1);
                if (last.startsWith("@INLINE_SHAPE:") || last.startsWith("@ARRAY_OF_INLINE_SHAPE:")
                        || last.startsWith("@PROMISE_INLINE_SHAPE:")) {
                    branches.set(branches.size() - 1, last + "," + trimmed);
                    continue;
                }
            }
            branches.add(trimmed);
        }
        return branches;
    }

    private String resolveUnionStepType(String unionType, String member, JsSyntaxTree activeTree, int dotPos) {
        List<String> branches = splitUnionTypes(unionType.substring(13));
        Set<String> resolved = new LinkedHashSet<>();
        boolean isMethod = member.endsWith("()");
        String memberName = isMethod ? member.substring(0, member.length() - 2) : member;

        for (String branch : branches) {
            if ("!AWAIT".equals(member)) {
                if (branch.startsWith("@PROMISE<") && branch.endsWith(">")) {
                    resolved.add(branch.substring(9, branch.length() - 1));
                } else if (branch.startsWith("@PROMISE_OF_TS:")) {
                    resolved.add(normalizeTypeScriptType(branch.substring(15)));
                } else if (branch.startsWith("@PROMISE_INLINE_SHAPE:")) {
                    resolved.add("@INLINE_SHAPE:" + branch.substring(22));
                }
                continue;
            }
            if (memberName.startsWith("[")) {
                if (branch.startsWith("@ARRAY_OF_TS:")) {
                    resolved.add(normalizeTypeScriptType(branch.substring(13)));
                } else if (branch.startsWith("@ARRAY_OF_INLINE_SHAPE:")) {
                    resolved.add("@INLINE_SHAPE:" + branch.substring(23));
                } else if ("@ARRAY_OF_NUMBER".equals(branch)) {
                    resolved.add("@NUMBER");
                } else if ("@ARRAY_OF_STRING".equals(branch)) {
                    resolved.add("@STRING");
                } else if ("@ARRAY_OF_BOOLEAN".equals(branch)) {
                    resolved.add("@BOOLEAN");
                } else if ("@NODE_LIST".equals(branch) || "nodelist".equalsIgnoreCase(branch)) {
                    resolved.add("@DOM_ELEMENT");
                }
                continue;
            }
            if (branch.startsWith("@INLINE_SHAPE_NODE:") && activeTree != null) {
                try {
                    int nodeId = Integer.parseInt(branch.substring(19));
                    int nested = findPropertyNodeId(activeTree, nodeId, memberName);
                    if (nested > 0) {
                        int childObj = findChildObjectLiteral(activeTree, nested);
                        if (childObj > 0) {
                            resolved.add("@INLINE_SHAPE_NODE:" + childObj);
                        } else if (activeTree.shapeTable.containsKey(nested)) {
                            resolved.add("@INLINE_SHAPE_NODE:" + nested);
                        } else if (activeTree.nodeTypeAnn[nested] != null) {
                            resolved.add(activeTree.nodeTypeAnn[nested]);
                        }
                    }
                } catch (NumberFormatException ignored) {
                }
                continue;
            }
            if (!branch.startsWith("@") && activeTree != null) {
                String memberType = resolveMemberTypeFromAst(activeTree, branch, memberName);
                if (memberType != null) {
                    resolved.add(normalizeTypeScriptType(memberType));
                }
                continue;
            }
            String lookupType = branch.startsWith("@") ? branch : "@" + branch.toUpperCase();
            if (lookupType.startsWith("@ARRAY_OF_") || lookupType.startsWith("@TUPLE_OF_")) {
                lookupType = "@ARRAY";
            } else if (lookupType.startsWith("@DOM_ELEMENT:")) {
                lookupType = "@DOM_ELEMENT";
            }
            String next = getBuiltinType(lookupType, memberName);
            if (next != null && !"@ANY".equals(next)) {
                resolved.add(next);
            }
        }
        if (resolved.size() == 1) {
            return resolved.iterator().next();
        }
        if (resolved.size() > 1) {
            return "@UNION_TYPES:" + String.join(",", resolved);
        }
        return "@ANY";
    }

    public List<CompletionItem> getTypeMembers(JsSyntaxTree tree, String typeName, String word) {
        if (typeName == null || typeName.isEmpty()) return Collections.emptyList();

        if (typeName.startsWith("@UNION_TYPES:")) {
            List<String> unionBranches = splitUnionTypes(typeName.substring(13));
            List<List<CompletionItem>> branchLists = new ArrayList<>();
            int maxLen = 0;
            for (String uType : unionBranches) {
                List<CompletionItem> subItems = getTypeMembers(tree, uType, word);
                if (subItems != null && !subItems.isEmpty()) {
                    branchLists.add(subItems);
                    if (subItems.size() > maxLen) {
                        maxLen = subItems.size();
                    }
                }
            }
            Map<String, CompletionItem> merged = new LinkedHashMap<>();
            // Interleave union branches round-robin so every constituent type keeps top-ranked entries.
            for (int idx = 0; idx < maxLen; idx++) {
                for (List<CompletionItem> list : branchLists) {
                    if (idx < list.size()) {
                        CompletionItem ci = list.get(idx);
                        String baseName = getBaseMemberName(ci.getLabel());
                        if (!baseName.isEmpty() && !merged.containsKey(baseName)) {
                            merged.put(baseName, ci);
                        }
                    }
                }
            }
            return merged.isEmpty() ? Collections.emptyList() : new ArrayList<>(merged.values());
        }

        if (typeName.startsWith("@INLINE_SHAPE:")) {
            String[] keys = typeName.substring(14).split(",");
            List<CompletionItem> shapeMembers = new ArrayList<>();
            int rLen = word != null ? word.length() : 0;
            for (String key : keys) {
                String trimmed = key.trim();
                if (!trimmed.isEmpty()) {
                    CompletionItem ci = new CompletionItem(trimmed, trimmed, "Property", CompletionItem.Type.VALUE, 0);
                    ci.setProximityBoost(140);
                    ci.setReplaceLength(rLen);
                    shapeMembers.add(ci);
                }
            }
            return shapeMembers;
        }

        if (typeName.startsWith("@INLINE_SHAPE_NODE:") && tree != null) {
            try {
                int targetNode = Integer.parseInt(typeName.substring(19));
                return getMembersForNode(tree, targetNode, word);
            } catch (NumberFormatException ignored) {
                return Collections.emptyList();
            }
        }

        if (typeName.startsWith("@INLINE_TS_OBJECT:")) {
            Map<String, String> propMap = extractObjectTypePropertyMap(typeName.substring(18));
            List<CompletionItem> items = new ArrayList<>();
            for (Map.Entry<String, String> entry : propMap.entrySet()) {
                String name = entry.getKey();
                String propType = entry.getValue();
                CompletionItem.Type type = propType.equals("@FUNCTION") ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                CompletionItem ci = new CompletionItem(name, name, propType, type, 0);
                ci.setProximityBoost(140);
                ci.setReplaceLength(word.length());
                items.add(ci);
            }
            return items;
        }

        if (typeName.equals("@CSS_STYLE_DECL") || typeName.equals("@STYLE") || "style".equalsIgnoreCase(typeName) || "css_style_decl".equalsIgnoreCase(typeName)) {
            return fuzzyFilter(getCssStyleItems(), word);
        }

        if (typeName.equals("@DOM_TOKEN_LIST") || typeName.equals("@CLASSLIST") || "classlist".equalsIgnoreCase(typeName) || "dom_token_list".equalsIgnoreCase(typeName)) {
            String[] clMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("classlist");
            return buildMemberList("DOMTokenList", clMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@DOM_ELEMENT") || typeName.startsWith("@DOM_ELEMENT:") || "element".equalsIgnoreCase(typeName) || "dom_element".equalsIgnoreCase(typeName)) {
            String[] elemMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("element");
            if (elemMethods != null) {
                return buildMemberList("Element", elemMethods, word, CompletionItem.Type.FUNCTION);
            }
        }

        if (typeName.equals("@RESPONSE") || "response".equalsIgnoreCase(typeName)) {
            String[] resMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("response");
            return buildMemberList("Response", resMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@DOM_EVENT") || typeName.startsWith("@DOM_EVENT:") || "event".equalsIgnoreCase(typeName) || "dom_event".equalsIgnoreCase(typeName)) {
            return buildEventMembers(typeName, word);
        }

        if (typeName.equals("@NODE_LIST") || "nodelist".equalsIgnoreCase(typeName) || "node_list".equalsIgnoreCase(typeName)) {
            String[] nlMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("nodelist");
            return buildMemberList("NodeList", nlMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@URL") || "url".equalsIgnoreCase(typeName)) {
            String[] urlProps = {"href", "origin", "protocol", "host", "hostname", "port", "pathname", "search", "searchParams", "hash", "toJSON", "toString"};
            return buildMemberList("URL", urlProps, word, CompletionItem.Type.VALUE);
        }

        if (typeName.equals("@FORMDATA") || "formdata".equalsIgnoreCase(typeName)) {
            String[] fdMethods = {"append", "delete", "get", "getAll", "has", "set", "forEach", "entries", "keys", "values"};
            return buildMemberList("FormData", fdMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@MAP") || "map".equalsIgnoreCase(typeName)) {
            String[] mapMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("map");
            return buildMemberList("Map", mapMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@SET") || "set".equalsIgnoreCase(typeName)) {
            String[] setMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("set");
            return buildMemberList("Set", setMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@DATE") || "date".equalsIgnoreCase(typeName)) {
            String[] dateMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("date");
            return buildMemberList("Date", dateMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@REGEXP") || "regexp".equalsIgnoreCase(typeName)) {
            String[] regMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("regexp");
            return buildMemberList("RegExp", regMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@PROMISE") || "promise".equalsIgnoreCase(typeName)) {
            String[] promMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("promise");
            return buildMemberList("Promise", promMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@ERROR") || "error".equalsIgnoreCase(typeName)) {
            String[] errProps = JsStandardLibrary.PROTOTYPE_METHODS.get("error");
            if (errProps == null || errProps.length == 0) {
                errProps = new String[]{"message", "name", "stack", "cause", "toString"};
            }
            return buildMemberList("Error", errProps, word, CompletionItem.Type.VALUE);
        }

        if (typeName.equals("@ARRAY") || "array".equalsIgnoreCase(typeName)
                || typeName.startsWith("@ARRAY_OF_") || typeName.startsWith("@TUPLE_OF_")) {
            String[] arrMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("array");
            return buildMemberList("Array", arrMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@STRING") || "string".equalsIgnoreCase(typeName)) {
            String[] strMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("string");
            return buildMemberList("String", strMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@NUMBER") || "number".equalsIgnoreCase(typeName)) {
            String[] numMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("number");
            return buildMemberList("Number", numMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.equals("@BOOLEAN") || "boolean".equalsIgnoreCase(typeName)) {
            String[] boolMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("boolean");
            return buildMemberList("Boolean", boolMethods, word, CompletionItem.Type.FUNCTION);
        }

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
                if (typeName.equals(tree.nodeName[id])) {
                    if (tree.nodeType[id] == JsSyntaxTree.N_INTERFACE) {
                        return getInterfaceMembers(tree, id, word);
                    } else if (tree.nodeType[id] == JsSyntaxTree.N_ENUM) {
                        return getEnumMembers(tree, id, word);
                    } else if (tree.nodeType[id] == JsSyntaxTree.N_TYPE_ALIAS) {
                        String aliasAnn = tree.nodeTypeAnn[id];
                        if (aliasAnn != null) {
                            return getTypeMembers(tree, normalizeTypeScriptType(aliasAnn), word);
                        }
                    } else if (tree.nodeType[id] == JsSyntaxTree.N_CLASS_DECL) {
                        return buildClassMemberItems(tree, id, typeName, false, false);
                    }
                }
            }
        }

        List<CompletionItem> classMembers = ProjectSymbolIndex.getInstance().getClassMembers(typeName);
        if (!classMembers.isEmpty()) {
            List<CompletionItem> filtered = new ArrayList<>();
            for (CompletionItem ci : classMembers) {
                String name = getBaseMemberName(ci.getLabel());
                if (!name.isEmpty() && !name.startsWith("#") && !isIgnoredClassMember(name)) {
                    boolean isStatic = ci.getDetail() != null && ci.getDetail().contains("static");
                    if (!isStatic) {
                        filtered.add(ci);
                    }
                }
            }
            return filtered;
        }

        return Collections.emptyList();
    }

    private String resolveMemberTypeFromAst(JsSyntaxTree tree, String typeName, String memberName) {
        return resolveMemberTypeFromAst(tree, typeName, memberName, new HashSet<>(), 0);
    }

    private String resolveMemberTypeFromAst(JsSyntaxTree tree, String typeName, String memberName, Set<String> visited, int depth) {
        if (typeName == null || memberName == null || depth > 10 || !visited.add(typeName)) return null;

        JsSyntaxTree searchTree = tree;
        int foundOwnerId = findTypeDeclarationNode(searchTree, typeName);
        if (foundOwnerId <= 0 && !typeName.isEmpty()) {
            // Look up cross-file class/interface AST in the workspace index when not present in current buffer
            ProjectIndex pIdx = ProjectIndex.getInstance();
            if (pIdx != null) {
                List<com.cocode.vcode.ide.core.lsp.model.LspLocation> defs = pIdx.findDefinitions(typeName);
                if (defs != null) {
                    for (com.cocode.vcode.ide.core.lsp.model.LspLocation loc : defs) {
                        if (loc == null || loc.uri == null) continue;
                        ParseResult pr = pIdx.getOrParseJsFile(new File(loc.uri));
                        if (pr != null && pr.tree != null) {
                            int candId = findTypeDeclarationNode(pr.tree, typeName);
                            if (candId > 0) {
                                searchTree = pr.tree;
                                foundOwnerId = candId;
                                break;
                            }
                        }
                    }
                }
            }
        }

        if (searchTree != null && foundOwnerId > 0) {
            if (searchTree.nodeType[foundOwnerId] == JsSyntaxTree.N_INTERFACE
                    || searchTree.nodeType[foundOwnerId] == JsSyntaxTree.N_CLASS_DECL) {
                int childId = searchTree.nodeChild[foundOwnerId];
                int childLoop = 0;
                while (childId > 0 && childId < searchTree.nodeCount && ++childLoop <= searchTree.nodeCount) {
                    if (memberName.equals(searchTree.nodeName[childId])) {
                        int childObj = findChildObjectLiteral(searchTree, childId);
                        if (childObj > 0) {
                            return "@INLINE_SHAPE_NODE:" + childObj;
                        }
                        if (searchTree.shapeTable.containsKey(childId)) {
                            return "@INLINE_SHAPE_NODE:" + childId;
                        }
                        String directAnn = searchTree.nodeTypeAnn[childId];
                        if (directAnn != null && !directAnn.isEmpty()) {
                            return directAnn;
                        }
                        int cType = searchTree.nodeType[childId];
                        if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_FUNC_DECL) {
                            String inferredRet = inferClassMethodReturnType(searchTree, foundOwnerId, typeName, childId);
                            if (inferredRet != null) {
                                return inferredRet;
                            }
                        }
                    }
                    childId = searchTree.nodeSibling[childId];
                }
                String extendsName = searchTree.nodeTypeAnn[foundOwnerId];
                if (extendsName != null && !extendsName.isEmpty()) {
                    String parentResolved = resolveMemberTypeFromAst(searchTree, extendsName, memberName, visited, depth + 1);
                    if (parentResolved != null) return parentResolved;
                }
            } else if (searchTree.nodeType[foundOwnerId] == JsSyntaxTree.N_TYPE_ALIAS) {
                String aliasAnn = searchTree.nodeTypeAnn[foundOwnerId];
                if (aliasAnn != null) {
                    Map<String, String> propMap = extractObjectTypePropertyMap(aliasAnn);
                    String propType = propMap.get(memberName);
                    if (propType != null) return propType;
                }
            }
        }

        List<CompletionItem> crossFileMembers = ProjectSymbolIndex.getInstance().getClassMembers(typeName);
        if (crossFileMembers != null && !crossFileMembers.isEmpty()) {
            for (CompletionItem ci : crossFileMembers) {
                String label = getBaseMemberName(ci.getLabel());
                if (memberName.equals(label)) {
                    String detail = ci.getDetail();
                    if (detail != null && !detail.isEmpty() && !"Method".equals(detail) && !"Property".equals(detail)) {
                        return detail;
                    }
                }
            }
        }
        return null;
    }

    private static int findTypeDeclarationNode(@Nullable JsSyntaxTree tree, @NonNull String typeName) {
        if (tree == null) return 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
            if (typeName.equals(tree.nodeName[id])) {
                int nt = tree.nodeType[id];
                if (nt == JsSyntaxTree.N_INTERFACE || nt == JsSyntaxTree.N_CLASS_DECL || nt == JsSyntaxTree.N_TYPE_ALIAS) {
                    return id;
                }
            }
        }
        return 0;
    }

    private String inferClassMethodReturnType(@NonNull JsSyntaxTree tree, int classId, @NonNull String className, int methodId) {
        String sourceText = findSourceTextForTree(tree);
        String bodyRet = inferFunctionReturnTypeFromBody(tree, sourceText, methodId);
        if ("this".equals(bodyRet)) {
            return className;
        }
        if (bodyRet != null && bodyRet.startsWith("this.")) {
            String fieldName = bodyRet.substring(5).trim();
            int fChild = tree.nodeChild[classId];
            int guard = 0;
            while (fChild > 0 && fChild < tree.nodeCount && ++guard <= tree.nodeCount) {
                if (fieldName.equals(tree.nodeName[fChild]) && tree.nodeTypeAnn[fChild] != null && !tree.nodeTypeAnn[fChild].isEmpty()) {
                    return tree.nodeTypeAnn[fChild];
                }
                fChild = tree.nodeSibling[fChild];
            }
            if (sourceText != null) {
                int cs = Math.max(0, tree.nodeStart[classId]);
                int ce = Math.min(sourceText.length(), tree.nodeEnd[classId]);
                if (cs < ce) {
                    String classSrc = sourceText.substring(cs, ce);
                    Matcher fm = Pattern.compile("this\\." + Pattern.quote(fieldName) + "\\s*=\\s*([^;\\n]+)").matcher(classSrc);
                    if (fm.find()) {
                        String rhs = fm.group(1).trim();
                        String fType = JsTypeInference.inferFromText(rhs, tree, null, null);
                        if (fType != null && !fType.isEmpty()) {
                            return fType;
                        }
                    }
                }
            }
        }
        return bodyRet;
    }

    @Nullable
    private String inferFunctionReturnTypeFromBody(@Nullable JsSyntaxTree tree, @Nullable String currentBufferText, int funcNodeId) {
        if (tree == null || funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return null;
        String sourceText = currentBufferText;
        if (sourceText == null) {
            sourceText = findSourceTextForTree(tree);
        }
        if (sourceText == null) return null;

        List<String> retTypes = new ArrayList<>();
        collectReturnExpressionTypes(tree, sourceText, funcNodeId, retTypes, 0);
        if (retTypes.size() == 1) {
            return retTypes.get(0);
        }
        if (!retTypes.isEmpty()) {
            return retTypes.get(0);
        }
        return null;
    }

    private void collectReturnExpressionTypes(@NonNull JsSyntaxTree tree, @NonNull String sourceText,
                                              int nodeId, @NonNull List<String> out, int depth) {
        if (depth > 25 || nodeId <= 0 || nodeId >= tree.nodeCount) return;
        int child = tree.nodeChild[nodeId];
        int guard = 0;
        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
            int t = tree.nodeType[child];
            if (t == JsSyntaxTree.N_STATEMENT) {
                int s = Math.max(0, tree.nodeStart[child]);
                int e = Math.min(sourceText.length(), tree.nodeEnd[child]);
                if (s < e) {
                    String stmt = sourceText.substring(s, e).trim();
                    if (stmt.startsWith("return")) {
                        String after = stmt.substring(6).trim();
                        if (after.endsWith(";")) {
                            after = after.substring(0, after.length() - 1).trim();
                        }
                        if (!after.isEmpty()) {
                            if ("this".equals(after) || after.startsWith("this.")) {
                                out.add(after);
                            } else {
                                String inferred = JsTypeInference.inferFromText(after, tree, null, null);
                                if (inferred != null && !inferred.isEmpty()) {
                                    out.add(inferred);
                                }
                            }
                        }
                    }
                }
            }
            if (t != JsSyntaxTree.N_FUNC_DECL && t != JsSyntaxTree.N_ARROW_FUNC && t != JsSyntaxTree.N_METHOD) {
                collectReturnExpressionTypes(tree, sourceText, child, out, depth + 1);
            }
            child = tree.nodeSibling[child];
        }
    }

    @Nullable
    private String resolveJsDocReturnType(@Nullable JsSyntaxTree tree, @Nullable String currentBufferText, int funcNodeId) {
        if (tree == null || funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return null;
        String sourceText = currentBufferText != null ? currentBufferText : findSourceTextForTree(tree);
        if (sourceText == null) return null;
        int declOffset = tree.nodeStart[funcNodeId];
        if (tree.nodeParent[funcNodeId] > 0 && tree.nodeType[tree.nodeParent[funcNodeId]] == JsSyntaxTree.N_EXPORT) {
            declOffset = tree.nodeStart[tree.nodeParent[funcNodeId]];
        }
        DocCommentParser.DocCommentInfo doc = DocCommentParser.extractDoc(sourceText, declOffset);
        if (doc != null && doc.returnType != null && !doc.returnType.trim().isEmpty()) {
            return doc.returnType.trim();
        }
        return null;
    }

    @Nullable
    private String findSourceTextForTree(@NonNull JsSyntaxTree tree) {
        if (currentFile != null) {
            ParseResult cur = ProjectIndex.getInstance().getParseResult(currentFile.getAbsolutePath());
            if (cur != null && cur.tree == tree && cur.source != null) {
                return cur.source;
            }
        }
        ProjectIndex pIdx = ProjectIndex.getInstance();
        if (pIdx != null) {
            for (String u : pIdx.getAllUris()) {
                ParseResult pr = pIdx.getParseResult(u);
                if (pr != null && pr.tree == tree && pr.source != null) {
                    return pr.source;
                }
            }
        }
        return null;
    }

    private boolean isRegexWithFlagsAt(String text, int endIdx) {
        if (endIdx < 2 || !isWordChar(text.charAt(endIdx))) return false;
        int p = endIdx;
        while (p >= 0 && isWordChar(text.charAt(p))) {
            char fc = text.charAt(p);
            if (fc != 'g' && fc != 'i' && fc != 'm' && fc != 's'
                    && fc != 'u' && fc != 'y' && fc != 'd' && fc != 'v') {
                return false;
            }
            p--;
        }
        return p >= 1 && text.charAt(p) == '/';
    }

    private static int findRegexOpenSlash(String text, int closeSlashIdx) {
        int p = closeSlashIdx - 1;
        while (p >= 0) {
            char ch = text.charAt(p);
            if (ch == '\n' || ch == '\r') return -1;
            if (ch == '/') {
                int bs = 0;
                for (int k = p - 1; k >= 0 && text.charAt(k) == '\\'; k--) bs++;
                if ((bs & 1) == 0) {
                    return p;
                }
            }
            p--;
        }
        return -1;
    }

    private static class ResolvedSymbol {
        final JsSyntaxTree tree;
        final int nodeId;
        final String typeAnn;
        final boolean isNamespace;

        ResolvedSymbol(JsSyntaxTree tree, int nodeId, String typeAnn, boolean isNamespace) {
            this.tree = tree;
            this.nodeId = nodeId;
            this.typeAnn = typeAnn;
            this.isNamespace = isNamespace;
        }
    }
}
