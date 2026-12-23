package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;

import com.cocode.vcode.ide.core.autocomplete.PathStyleDetector;
import com.cocode.vcode.ide.core.completion.staticdata.JsSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsKeywords;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Slow-lane diagnostic rule detecting undeclared identifiers and variables in JS/TS source.
 * Seeds root scopes with standard browser/ES/module globals and checks
 * {@link WorkspaceIndexService} for cross-file globals before flagging an error.
 */
public class UndeclaredVariableRule implements DiagnosticRule {

    public static final String ID = "js-undeclared-variable";

    private static final int WORKSPACE_QUERY_LIMIT = 20;
    private static final Set<String> JS_KEYWORDS = JsKeywords.ALL_JS_TS_KEYWORDS;
    private static final Set<String> STANDARD_GLOBALS = Collections.unmodifiableSet(buildStandardGlobals());
    private static final Pattern PAT_IMPORT_DEFAULT = Pattern.compile("import\\s+([a-zA-Z0-9_$]+)\\s+from");
    private static final Pattern PAT_IMPORT_NAMESPACE = Pattern.compile("import\\s*\\*\\s*as\\s+([a-zA-Z0-9_$]+)\\s+from");
    private static final Pattern PAT_IMPORT_NAMED = Pattern.compile("import\\s*\\{([^}]+)\\}\\s*from");
    private static final Pattern PAT_REQUIRE_VAR = Pattern.compile("(?:const|let|var)\\s+([a-zA-Z0-9_$]+)\\s*=\\s*require\\s*\\(");
    private static final Pattern PAT_REQUIRE_DESTRUCTURE = Pattern.compile("(?:const|let|var)\\s*\\{([^}]+)\\}\\s*=\\s*require\\s*\\(");

    // Pre-seeded template of standard globals injected into file root scopes at rule init.
    private final ScopeTree rootScopeSeed;

    public UndeclaredVariableRule() {
        KnownElements.ensureLoaded();
        this.rootScopeSeed = new ScopeTree(Math.max(128, STANDARD_GLOBALS.size() * 2));
        injectStandardGlobalsIntoRootScope(this.rootScopeSeed);
    }

    private static Set<String> buildStandardGlobals() {
        Set<String> globals = new HashSet<>();
        JsSpecification spec = StaticCompletionLoader.getJsSpecification();
        if (spec != null) {
            globals.addAll(spec.globals);
            globals.addAll(spec.nodeGlobals);
            globals.addAll(spec.asyncApis);
        }
        Collections.addAll(globals,
                // Browser / DOM / Timers / Storage / Networking fallback & host types
                "window", "document", "console", "fetch", "localStorage", "sessionStorage",
                "setTimeout", "setInterval", "clearTimeout", "clearInterval",
                "requestAnimationFrame", "cancelAnimationFrame",
                "navigator", "location", "history", "screen", "performance", "crypto", "indexedDB",
                "alert", "confirm", "prompt", "matchMedia", "getComputedStyle",
                "addEventListener", "removeEventListener", "dispatchEvent", "getSelection",
                "URL", "URLSearchParams", "FormData", "Headers", "Request", "Response",
                "AbortController", "AbortSignal", "Blob", "File", "FileList", "FileReader",
                "TextEncoder", "TextDecoder", "XMLHttpRequest", "WebSocket", "EventSource",
                "Event", "CustomEvent", "MessageEvent", "ErrorEvent", "UIEvent", "MouseEvent",
                "KeyboardEvent", "FocusEvent", "InputEvent", "PointerEvent", "TouchEvent",
                "WheelEvent", "AnimationEvent", "TransitionEvent", "EventTarget",
                "Node", "Element", "HTMLElement", "HTMLInputElement", "HTMLButtonElement",
                "HTMLCanvasElement", "HTMLDivElement", "HTMLSpanElement", "HTMLAnchorElement",
                "HTMLImageElement", "HTMLFormElement", "SVGElement",
                "Document", "DocumentFragment", "Window", "DOMParser", "XMLSerializer",
                "DOMException", "Range", "Selection", "CSSStyleDeclaration", "Storage",
                "MutationObserver", "IntersectionObserver", "ResizeObserver", "PerformanceObserver",
                "ReadableStream", "WritableStream", "TransformStream",
                "Worker", "SharedWorker", "ServiceWorker", "MessageChannel", "MessagePort", "BroadcastChannel",
                "Notification", "Audio", "AudioContext", "SubtleCrypto",
                "CompressionStream", "DecompressionStream",
                "ByteLengthQueuingStrategy", "CountQueuingStrategy",
                "TextEncoderStream", "TextDecoderStream",

                // Standard ES built-in objects, constructors, collections & reflection
                "JSON", "Math", "Object", "Array", "String", "Number", "Boolean",
                "Promise", "RegExp", "Error", "Map", "Set", "WeakMap", "WeakSet",
                "Proxy", "Reflect", "Symbol", "BigInt",
                "Date", "Function", "Intl", "WebAssembly", "Atomics", "SharedArrayBuffer",
                "ArrayBuffer", "DataView", "Int8Array", "Uint8Array", "Uint8ClampedArray",
                "Int16Array", "Uint16Array", "Int32Array", "Uint32Array", "Float32Array",
                "Float64Array", "BigInt64Array", "BigUint64Array",
                "EvalError", "RangeError", "ReferenceError", "SyntaxError",
                "TypeError", "URIError", "AggregateError",
                "WeakRef", "FinalizationRegistry", "Generator", "Iterator",

                // Standard ES global values & functions
                "globalThis", "undefined", "null", "NaN", "Infinity", "arguments", "this", "super",
                "eval", "isNaN", "isFinite", "parseInt", "parseFloat",
                "encodeURI", "encodeURIComponent", "decodeURI", "decodeURIComponent",
                "escape", "unescape", "queueMicrotask", "structuredClone", "atob", "btoa",

                // Standard ES module / CommonJS / worker / Node globals
                "module", "exports", "require", "__dirname", "__filename",
                "global", "self", "importScripts", "process", "Buffer",
                "setImmediate", "clearImmediate", "define");
        return globals;
    }

    @NonNull
    public static Set<String> getStandardGlobals() {
        return STANDARD_GLOBALS;
    }

    @VisibleForTesting
    @NonNull
    public ScopeTree getRootScopeSeed() {
        return rootScopeSeed;
    }

    /**
     * Populates {@code scopeTree}'s root scope (scope 0) with standard JS/DOM/ES globals
     * whenever not explicitly shadowed by a top-level declaration in the file.
     */
    public static void injectStandardGlobalsIntoRootScope(@Nullable ScopeTree scopeTree) {
        if (scopeTree == null) return;
        for (String sym : STANDARD_GLOBALS) {
            if (scopeTree.symbols.get(sym) == null) {
                scopeTree.addSymbol(sym, 0, 0, JsSyntaxTree.N_VAR_DECL);
            }
        }
    }

    /**
     * Checks whether {@code id} is satisfied by the standard whitelist, known runtime globals,
     * dependencies, or a global/exported symbol declared in another file via {@link WorkspaceIndexService}.
     */
    public static boolean isKnownGlobalOrWorkspaceSymbol(@Nullable VirtualFile currentVFile,
                                                         @Nullable File currentFile,
                                                         @NonNull String id) {
        if (STANDARD_GLOBALS.contains(id)
                || KnownElements.JS_GLOBALS.contains(id)
                || KnownElements.NODE_GLOBALS.contains(id)
                || JS_KEYWORDS.contains(id)) {
            return true;
        }

        WorkspaceIndex symIndex = WorkspaceIndex.getInstance();
        if (symIndex.getDependencyExports().containsKey(id)
                || symIndex.getDependencyMembers().containsKey(id)) {
            return true;
        }

        try {
            WorkspaceIndex workspaceIndex = WorkspaceIndex.getInstance();
            if (workspaceIndex != null) {
                String currentRelPath = resolveCurrentRelativePath(
                        workspaceIndex.getProjectRoot(), currentVFile, currentFile);
                String lookupPrefix = SymbolKey.PREFIX_JS_SYMBOL + id.toLowerCase(Locale.ROOT) + "#";
                List<IndexSymbolEntry> entries = workspaceIndex.queryPrefix(lookupPrefix, WORKSPACE_QUERY_LIMIT);
                if (entries != null && !entries.isEmpty()) {
                    for (IndexSymbolEntry entry : entries) {
                        if (entry == null || !id.equals(entry.getName())) continue;
                        boolean isGlobalOrExport = entry.getKind() == IndexSymbolEntry.KIND_JS_GLOBAL
                                || entry.getKind() == IndexSymbolEntry.KIND_JS_EXPORT
                                || (entry.getFlags() & IndexSymbolEntry.FLAG_EXPORTED) != 0;
                        if (!isGlobalOrExport) continue;

                        String entryPath = SymbolKey.extractPath(entry.getKey());
                        if (currentRelPath != null && !currentRelPath.isEmpty() && currentRelPath.equals(entryPath)) {
                            continue;
                        }
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        return false;
    }

    @Nullable
    private static String resolveCurrentRelativePath(@Nullable String projectRoot,
                                                     @Nullable VirtualFile currentVFile,
                                                     @Nullable File currentFile) {
        File resolved = currentFile;
        if (resolved == null && currentVFile != null) {
            resolved = currentVFile.toJavaFile();
            if (resolved == null && currentVFile.getPath() != null) {
                String normalized = UriNormalizer.normalize(currentVFile.getPath());
                resolved = new File(!normalized.isEmpty() ? normalized : cleanUri(currentVFile.getPath()));
            }
        }
        if (resolved == null) return null;
        if (projectRoot != null && !projectRoot.isEmpty()) {
            return SegmentedSymbolStore.getRelativePath(new File(projectRoot), resolved).replace('\\', '/');
        }
        return resolved.getName();
    }

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"javascript", "typescript"};
    }

    @NonNull
    @Override
    public DiagnosticLane getLane() {
        return DiagnosticLane.SLOW;
    }

    @Override
    public void check(@NonNull VirtualFile file,
                      @NonNull IndexedParseState state,
                      @NonNull DiagnosticCollector out,
                      @Nullable CancellationToken token) {
        if (!(state instanceof ParseResult)) return;
        ParseResult parse = (ParseResult) state;
        String text = parse.source;
        if (text == null || text.trim().isEmpty() || parse.tree == null) return;

        KnownElements.ensureLoaded();

        TokenStream mask = parse.tokens != null ? parse.tokens : JsLexer.tokenize(text);
        JsSyntaxTree tree = parse.tree;
        if (tree.nodesByOffset == null) {
            tree.buildNodesByOffset();
        }
        ScopeTree scopeTree = parse.scopeTree != null ? parse.scopeTree : ScopeTree.build(tree);
        if (scopeTree != null) {
            // Seed standard globals after parsing so duplicate/const declaration checks remain unaffected.
            injectStandardGlobalsIntoRootScope(scopeTree);
        }

        Set<String> importedSymbols = collectImportedSymbols(text, tree);
        if (scopeTree != null && !importedSymbols.isEmpty()) {
            for (String sym : importedSymbols) {
                if (scopeTree.lookupSymbol(sym, 0) == null) {
                    scopeTree.addSymbol(sym, 0, 0, JsSyntaxTree.N_VAR_DECL);
                }
            }
        }

        // Collect import / export ranges to exclude bindings within clauses
        int ieCount = 0;
        int[] ieStart = new int[16];
        int[] ieEnd = new int[16];
        for (int i = 1; i < tree.nodeCount; i++) {
            boolean isClause = (tree.nodeType[i] == JsSyntaxTree.N_IMPORT);
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT) {
                int child = tree.nodeChild[i];
                if (child == 0 || tree.nodeType[child] == JsSyntaxTree.N_IDENTIFIER) {
                    if (!"default".equals(tree.nodeName[i])) {
                        isClause = true;
                    }
                }
            }
            if (isClause) {
                if (ieCount == ieStart.length) {
                    ieStart = java.util.Arrays.copyOf(ieStart, ieCount * 2);
                    ieEnd = java.util.Arrays.copyOf(ieEnd, ieCount * 2);
                }
                ieStart[ieCount] = tree.nodeStart[i];
                ieEnd[ieCount] = tree.nodeEnd[i];
                ieCount++;
            }
        }

        for (int t = 0; t < mask.length; t++) {
            if (token != null && token.isCancelled()) return;

            if (mask.types[t] != TokenStream.TK_IDENTIFIER) continue;
            int offset = mask.tokenStart[t];
            if (mask.isMasked(offset)) continue;

            int nextOffset = (t + 1 < mask.length) ? mask.tokenStart[t + 1] : text.length();
            int idEnd = offset;
            while (idEnd < nextOffset && (Character.isLetterOrDigit(text.charAt(idEnd)) || text.charAt(idEnd) == '_' || text.charAt(idEnd) == '$')) {
                idEnd++;
            }
            if (idEnd <= offset) continue;
            String id = text.substring(offset, idEnd);

            boolean isInsideImportExport = false;
            for (int k = 0; k < ieCount; k++) {
                if (offset >= ieStart[k] && offset < ieEnd[k]) {
                    isInsideImportExport = true;
                    break;
                }
            }
            if (isInsideImportExport) continue;

            t = idEnd - 1;

            if ("of".equals(id) || "from".equals(id) || "as".equals(id) || "target".equals(id) || "meta".equals(id)) {
                continue;
            }

            int preIndex = offset - 1;
            while (preIndex >= 0 && Character.isWhitespace(text.charAt(preIndex))) preIndex--;
            if (preIndex >= 0 && (text.charAt(preIndex) == '.' || text.charAt(preIndex) == '#')) continue;

            // Check preceding token for labels / typeof
            int prevTokenIdx = offset - 1;
            while (prevTokenIdx >= 0 && (mask.types[prevTokenIdx] == TokenStream.TK_WHITESPACE || mask.types[prevTokenIdx] == TokenStream.TK_COMMENT)) {
                prevTokenIdx--;
            }
            if (prevTokenIdx >= 0) {
                int checkTok = prevTokenIdx;
                if (mask.types[checkTok] == TokenStream.TK_PUNCT && text.charAt(mask.tokenStart[checkTok]) == '(') {
                    checkTok--;
                    while (checkTok >= 0 && (mask.types[checkTok] == TokenStream.TK_WHITESPACE || mask.types[checkTok] == TokenStream.TK_COMMENT)) {
                        checkTok--;
                    }
                }
                if (checkTok >= 0 && (mask.types[checkTok] == TokenStream.TK_KEYWORD || mask.types[checkTok] == TokenStream.TK_IDENTIFIER)) {
                    int kwStart = mask.tokenStart[checkTok];
                    int kwEnd = kwStart;
                    while (kwEnd < text.length() && (Character.isLetterOrDigit(text.charAt(kwEnd)) || text.charAt(kwEnd) == '$' || text.charAt(kwEnd) == '_')) kwEnd++;
                    String prevWord = text.substring(kwStart, kwEnd);
                    if ("break".equals(prevWord) || "continue".equals(prevWord) || "typeof".equals(prevWord)) {
                        continue;
                    }
                }
            }

            // Allow object keys in object literals: { key: value }
            int postIndex = idEnd;
            while (postIndex < text.length() && Character.isWhitespace(text.charAt(postIndex))) postIndex++;
            if (postIndex < text.length() && text.charAt(postIndex) == ':') {
                int preTok = offset - 1;
                while (preTok >= 0 && (mask.types[preTok] == TokenStream.TK_WHITESPACE || mask.types[preTok] == TokenStream.TK_COMMENT)) {
                    preTok--;
                }
                if (preTok >= 0 && mask.types[preTok] == TokenStream.TK_PUNCT) {
                    char prevChar = text.charAt(mask.tokenStart[preTok]);
                    if (prevChar == '{' || prevChar == ',') {
                        continue;
                    }
                }
            }

            // Verify AST identifier node
            boolean isAstIdentifier = false;
            boolean isAstDeclaration = false;
            if (tree.nodesByOffset != null) {
                int low = 1, high = tree.nodeCount - 1;
                while (low <= high) {
                    int mid = (low + high) >>> 1;
                    int nodeId = tree.nodesByOffset[mid];
                    if (tree.nodeStart[nodeId] < offset) {
                        low = mid + 1;
                    } else if (tree.nodeStart[nodeId] > offset) {
                        high = mid - 1;
                    } else {
                        int temp = mid;
                        while (temp >= 1 && tree.nodeStart[tree.nodesByOffset[temp]] == offset) {
                            int type = tree.nodeType[tree.nodesByOffset[temp]];
                            if (type == JsSyntaxTree.N_IDENTIFIER || type == JsSyntaxTree.N_CALL_EXPR || type == JsSyntaxTree.N_MEMBER_EXPR) {
                                isAstIdentifier = true;
                            } else if (tree.nodeName[tree.nodesByOffset[temp]] != null && (type == JsSyntaxTree.N_PARAM || type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_CLASS_DECL || type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_PROPERTY || type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER || type == JsSyntaxTree.N_IMPORT || type == JsSyntaxTree.N_ENUM || type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_TYPE_ALIAS)) {
                                isAstDeclaration = true;
                            }
                            temp--;
                        }
                        temp = mid + 1;
                        while (temp < tree.nodeCount && tree.nodeStart[tree.nodesByOffset[temp]] == offset) {
                            int type = tree.nodeType[tree.nodesByOffset[temp]];
                            if (type == JsSyntaxTree.N_IDENTIFIER || type == JsSyntaxTree.N_CALL_EXPR || type == JsSyntaxTree.N_MEMBER_EXPR) {
                                isAstIdentifier = true;
                            } else if (tree.nodeName[tree.nodesByOffset[temp]] != null && (type == JsSyntaxTree.N_PARAM || type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_CLASS_DECL || type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_PROPERTY || type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER || type == JsSyntaxTree.N_IMPORT || type == JsSyntaxTree.N_ENUM || type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_TYPE_ALIAS)) {
                                isAstDeclaration = true;
                            }
                            temp++;
                        }
                        break;
                    }
                }
            } else {
                isAstIdentifier = true;
            }

            if (isAstDeclaration) continue;
            if (!isAstIdentifier) continue;

            int scopeId = scopeTree.findScopeAt(offset, tree);
            int[] resolved = scopeTree.lookupSymbol(id, scopeId, offset, tree);

            if (resolved == null) {
                if (importedSymbols.contains(id)) continue;
                if (isKnownGlobalOrWorkspaceSymbol(file, null, id)) continue;

                // Check WorkspaceIndex for auto-import suggestion
                String suggestedModule = resolveSuggestedModule(file, id);
                Map<String, Object> data = null;
                if (suggestedModule != null) {
                    data = new HashMap<>();
                    data.put("missingSymbol", id);
                    data.put("suggestedModule", suggestedModule);
                }

                out.report(new Diagnostic(
                        SyntaxErrorRule.toRange(text, offset, offset + id.length()),
                        DiagnosticSeverity.ERROR,
                        "JS_UNDEFINED_VARIABLE",
                        "javascript",
                        "'" + id + "' is not defined",
                        null,
                        data
                ));
            }
        }
    }

    @Nullable
    private String resolveSuggestedModule(@NonNull VirtualFile currentFile, @NonNull String symbol) {
        try {
            WorkspaceIndex index = WorkspaceIndex.getInstance();
            if (index != null) {
                List<LspLocation> defs = index.findDefinitions(symbol);
                if (defs != null && !defs.isEmpty()) {
                    File fromFile = currentFile.toJavaFile();
                    if (fromFile == null) {
                        fromFile = new File(cleanUri(currentFile.getPath()));
                    }
                    File projectRoot = PlatformFileOps.resolveProjectRoot(fromFile);
                    for (LspLocation loc : defs) {
                        if (loc == null || loc.uri == null) continue;
                        if (!loc.uri.equals(currentFile.getPath())) {
                            File targetFile = new File(cleanUri(loc.uri));
                            if (targetFile.equals(fromFile)) continue;
                            return PathStyleDetector.formatPath(
                                    currentFile,
                                    targetFile,
                                    projectRoot,
                                    PathStyleDetector.detectStyle(projectRoot),
                                    true
                            );
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String cleanUri(String uri) {
        if (uri == null) return "";
        return uri.startsWith("file://") ? uri.substring(7) : uri;
    }

    private static Set<String> collectImportedSymbols(String text, JsSyntaxTree tree) {
        Set<String> imported = new HashSet<>();
        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == JsSyntaxTree.N_IMPORT) {
                    int child = tree.nodeChild[i];
                    while (child > 0 && child < tree.nodeCount) {
                        String name = tree.nodeName[child];
                        if (name != null && !name.isEmpty() && !"{destructure}".equals(name)) {
                            imported.add(name);
                        }
                        child = tree.nodeSibling[child];
                    }
                }
            }
        }
        if (text != null) {
            extractImportedSymbolsFromText(text, imported);
        }
        return imported;
    }

    private static void extractImportedSymbolsFromText(String text, Set<String> imported) {
        Matcher m = PAT_IMPORT_DEFAULT.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            if (name != null && !"type".equals(name)) {
                imported.add(name);
            }
        }
        m = PAT_IMPORT_NAMESPACE.matcher(text);
        while (m.find()) {
            imported.add(m.group(1));
        }
        m = PAT_IMPORT_NAMED.matcher(text);
        while (m.find()) {
            String clause = m.group(1);
            if (clause != null) {
                parseNamedClause(clause, imported);
            }
        }
        m = PAT_REQUIRE_VAR.matcher(text);
        while (m.find()) {
            imported.add(m.group(1));
        }
        m = PAT_REQUIRE_DESTRUCTURE.matcher(text);
        while (m.find()) {
            String clause = m.group(1);
            if (clause != null) {
                parseNamedClause(clause, imported);
            }
        }
    }

    private static void parseNamedClause(String clause, Set<String> imported) {
        String[] parts = clause.split(",");
        for (String p : parts) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("type ")) {
                trimmed = trimmed.substring(5).trim();
            }
            if (trimmed.contains(" as ")) {
                String[] asParts = trimmed.split("\\s+as\\s+");
                if (asParts.length > 1) {
                    imported.add(asParts[1].trim());
                    continue;
                }
            } else if (trimmed.contains(":")) {
                String[] colonParts = trimmed.split(":");
                if (colonParts.length > 1) {
                    imported.add(colonParts[1].trim());
                    continue;
                }
            }
            if (trimmed.contains("=")) {
                trimmed = trimmed.substring(0, trimmed.indexOf('=')).trim();
            }
            if (!trimmed.isEmpty()) {
                imported.add(trimmed);
            }
        }
    }
}
