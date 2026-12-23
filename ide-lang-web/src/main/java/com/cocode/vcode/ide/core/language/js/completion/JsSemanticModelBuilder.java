package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.LinkedScriptSource;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds and caches immutable {@link JsDocumentAnalysis} snapshots from native Tree-sitter CST
 * leases or the incremental JS parser, including class field/constructor scanning and buffer fallback.
 */
public final class JsSemanticModelBuilder {

    static final int MAX_ANALYSIS_CACHE_ENTRIES = 16;
    static final long MAX_ANALYSIS_CACHE_BYTES = 16L * 1024L * 1024L;
    static final int MAX_CACHEABLE_SOURCE_CHARS = 512 * 1024;
    private static final long BASE_ANALYSIS_OVERHEAD_BYTES = 4096L;

    private static final Object CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, JsDocumentAnalysis> ANALYSIS_CACHE =
            new LinkedHashMap<>(MAX_ANALYSIS_CACHE_ENTRIES, 0.75f, true);
    private static long currentCacheBytes = 0L;

    static long estimateAnalysisBytes(@Nullable JsDocumentAnalysis analysis) {
        if (analysis == null) {
            return 0L;
        }
        long bytes = BASE_ANALYSIS_OVERHEAD_BYTES;
        String src = analysis.getSourceText();
        if (src != null) {
            bytes += src.length() * 2L;
        }
        JsSyntaxTree tree = analysis.getSyntaxTree();
        if (tree != null) {
            bytes += tree.nodeCount * 64L;
        }
        TokenStream ts = analysis.getTokens();
        if (ts != null) {
            bytes += ts.length * 24L;
        }
        return bytes;
    }

    private static JsDocumentAnalysis getCachedAnalysis(String key) {
        synchronized (CACHE_LOCK) {
            return ANALYSIS_CACHE.get(key);
        }
    }

    private static void putCachedAnalysis(String key, JsDocumentAnalysis analysis) {
        if (key == null || analysis == null) {
            return;
        }
        String src = analysis.getSourceText();
        if (src != null && src.length() > MAX_CACHEABLE_SOURCE_CHARS) {
            return;
        }
        long addedBytes = estimateAnalysisBytes(analysis);
        if (addedBytes > MAX_ANALYSIS_CACHE_BYTES) {
            return;
        }
        synchronized (CACHE_LOCK) {
            JsDocumentAnalysis previous = ANALYSIS_CACHE.put(key, analysis);
            if (previous != null) {
                currentCacheBytes -= estimateAnalysisBytes(previous);
            }
            currentCacheBytes += addedBytes;
            Iterator<Map.Entry<String, JsDocumentAnalysis>> it = ANALYSIS_CACHE.entrySet().iterator();
            while (it.hasNext()
                    && (ANALYSIS_CACHE.size() > MAX_ANALYSIS_CACHE_ENTRIES
                    || currentCacheBytes > MAX_ANALYSIS_CACHE_BYTES)) {
                Map.Entry<String, JsDocumentAnalysis> eldest = it.next();
                currentCacheBytes -= estimateAnalysisBytes(eldest.getValue());
                it.remove();
            }
            if (currentCacheBytes < 0L || ANALYSIS_CACHE.isEmpty()) {
                currentCacheBytes = 0L;
            }
        }
    }

    static int getAnalysisCacheSizeForTest() {
        synchronized (CACHE_LOCK) {
            return ANALYSIS_CACHE.size();
        }
    }

    static long getAnalysisCacheBytesForTest() {
        synchronized (CACHE_LOCK) {
            return currentCacheBytes;
        }
    }

    static void clearAnalysisCacheForTest() {
        clearAnalysisCache();
    }

    static void putAnalysisForTest(String key, JsDocumentAnalysis analysis) {
        putCachedAnalysis(key, analysis);
    }

    public static String resolveAnalysisCacheKey(
            String text,
            @Nullable CompletionRequestContext requestContext,
            @Nullable File currentFile) {
        int textLength = text != null ? text.length() : 0;
        int textHash = text != null ? (text.hashCode() ^ (textLength << 16)) : 0;
        int linkedFp = requestContext != null ? requestContext.getLinkedScriptsFingerprint() : 0;
        String linkedSuffix = linkedFp != 0 ? ("#ls:" + linkedFp) : "";
        if (requestContext != null && requestContext.getNormalizedUri() != null && !requestContext.getNormalizedUri().isEmpty()) {
            return requestContext.getNormalizedUri() + "#" + requestContext.getDocVersion() + "#"
                    + textLength + "#" + textHash
                    + (requestContext.isClassicScriptMode() ? ":classic" : ":mod")
                    + linkedSuffix;
        }
        String path = (requestContext != null && requestContext.getCurrentFile() != null)
                ? requestContext.getCurrentFile().getAbsolutePath()
                : (currentFile != null ? currentFile.getAbsolutePath() : "");
        return path + "#" + textLength + "#" + textHash + linkedSuffix;
    }

    public static void clearAnalysisCache() {
        synchronized (CACHE_LOCK) {
            ANALYSIS_CACHE.clear();
            currentCacheBytes = 0L;
        }
    }

    @NonNull
    public JsDocumentAnalysis ensureDocumentIndexed(
            String text,
            @Nullable CompletionRequestContext requestContext,
            @Nullable File currentFile,
            boolean fallbackClassicMode,
            @Nullable List<CompletionItem> fallbackHtmlSymbols,
            @Nullable List<CompletionItem> fallbackHtmlIds,
            @Nullable List<CompletionItem> fallbackHtmlClasses,
            @NonNull List<CompletionItem> builtinItems,
            @NonNull Function<String, CstLease> cstLeaseAcquirer) {
        String cacheKey = resolveAnalysisCacheKey(text, requestContext, currentFile);
        boolean reqClassic = requestContext != null ? requestContext.isClassicScriptMode() : fallbackClassicMode;
        int reqLinkedFp = requestContext != null ? requestContext.getLinkedScriptsFingerprint() : 0;

        JsDocumentAnalysis cached = getCachedAnalysis(cacheKey);
        if (cached != null && cached.matchesSource(text)
                && cached.isClassicScriptMode() == reqClassic
                && cached.getLinkedScriptsFingerprint() == reqLinkedFp) {
            return cached;
        }

        JsDocumentAnalysis analysis = buildDocumentAnalysis(
                text, requestContext, currentFile, fallbackClassicMode,
                fallbackHtmlSymbols, fallbackHtmlIds, fallbackHtmlClasses, builtinItems, cstLeaseAcquirer)
                .freeze();
        putCachedAnalysis(cacheKey, analysis);
        return analysis;
    }

    @NonNull
    public JsDocumentAnalysis buildDocumentAnalysis(
            String text,
            @Nullable CompletionRequestContext requestContext,
            @Nullable File currentFile,
            boolean fallbackClassicMode,
            @Nullable List<CompletionItem> fallbackHtmlSymbols,
            @Nullable List<CompletionItem> fallbackHtmlIds,
            @Nullable List<CompletionItem> fallbackHtmlClasses,
            @NonNull List<CompletionItem> builtinItems,
            @NonNull Function<String, CstLease> cstLeaseAcquirer) {
        int textLength = text.length();
        int textHash = text.hashCode() ^ (textLength << 16);

        ConcurrentHashMap<String, String> varTypeMap = new ConcurrentHashMap<>();
        ConcurrentHashMap<String, List<String>> bufferObjectShapes = new ConcurrentHashMap<>();
        Map<String, CompletionItem> bufferDeclarations = new LinkedHashMap<>();
        List<CompletionItem> genericSymbols = new ArrayList<>();

        scanBufferDeclarations(text, bufferDeclarations, bufferObjectShapes, varTypeMap);

        boolean parsedViaCst = false;
        JsSyntaxTree syntaxTree = null;
        TokenStream tokens = null;
        ScopeTree scopeTree = null;
        final List<String> cstExtractedNames = new ArrayList<>();

        try (CstLease activeLease = cstLeaseAcquirer.apply(text)) {
            if (activeLease != null && !activeLease.isClosed()
                    && activeLease.nativeTreePtr() != 0L && TreeSitterNativePort.Global.get().isAvailable()) {
                JsSyntaxTree tree = JsCstSupport.tree(activeLease);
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
                    TreeSitterNativePort.Global.get().extractSymbols(activeLease.nativeTreePtr(), (descriptors, names) -> {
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
                    String existingAnn = syntaxTree.nodeTypeAnn[id];
                    if (existingAnn != null && (existingAnn.startsWith("@ELEMENT_OF:")
                            || existingAnn.startsWith("@AWAIT_ELEMENT_OF:")
                            || existingAnn.startsWith("@TUPLE_ELEM:")
                            || existingAnn.startsWith("@PROP_OF:"))) {
                        varTypeMap.put(name, JsTypeResolver.resolveElementType(
                                text, existingAnn, syntaxTree.nodeStart[id], syntaxTree, scopeTree, varTypeMap));
                    } else if (parentId > 0 && parentId < syntaxTree.nodeCount && "{destructure}".equals(syntaxTree.nodeName[parentId])) {
                        String dType = JsTypeResolver.resolveDestructuredType(syntaxTree, scopeTree, id, syntaxTree.nodeStart[id], 0, currentFile);
                        if (dType != null) varTypeMap.put(name, dType);
                    } else if (existingAnn != null && !existingAnn.isEmpty()
                            && !"object".equalsIgnoreCase(existingAnn) && !"@OBJECT".equals(existingAnn)
                            && !"@SET".equals(existingAnn) && !"@MAP".equals(existingAnn) && !"@ARRAY".equals(existingAnn)) {
                        varTypeMap.put(name, existingAnn);
                    } else {
                        if (existingAnn != null && ("@SET".equals(existingAnn) || "@MAP".equals(existingAnn) || "@ARRAY".equals(existingAnn))) {
                            varTypeMap.put(name, existingAnn);
                        }
                        String jsDocType = type == JsSyntaxTree.N_PARAM
                                ? JsTypeResolver.extractJsDocParamType(text, syntaxTree, id, name)
                                : JsTypeResolver.extractJsDocType(text, syntaxTree.nodeStart[id]);
                        if (jsDocType != null) {
                            varTypeMap.put(name, type == JsSyntaxTree.N_PARAM || jsDocType.startsWith("@") || jsDocType.indexOf('<') >= 0
                                    ? jsDocType : jsDocType.toLowerCase());
                        } else if (type == JsSyntaxTree.N_VAR_DECL) {
                            int nameIdx = text.indexOf(name, syntaxTree.nodeStart[id]);
                            int declPos = (nameIdx >= 0 ? nameIdx : syntaxTree.nodeStart[id]) + name.length();
                            JsTypeResolver.inferVariableType(text, declPos, name, text.length(), syntaxTree, scopeTree, varTypeMap, currentFile);
                        }
                    }
                } else if (type == JsSyntaxTree.N_IMPORT) {
                    int child = syntaxTree.nodeChild[id];
                    int childLoop = 0;
                    while (child > 0 && child < syntaxTree.nodeCount && ++childLoop <= syntaxTree.nodeCount) {
                        String cName = syntaxTree.nodeName[child];
                        if (cName != null && !cName.isEmpty()) {
                            CompletionItem impItem = new CompletionItem(cName, cName, "", CompletionItem.Type.KEYWORD, 0);
                            CompletionPresentationNormalizer.applyKind(impItem, "js.module");
                            genericSymbols.add(impItem);
                        }
                        child = syntaxTree.nodeSibling[child];
                    }
                }
            }
            collectDynamicPropertyAssignments(text, syntaxTree, scopeTree, varTypeMap);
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

        for (String symName : cstExtractedNames) {
            if (symName != null && !symName.isEmpty() && !builtinNames.contains(symName)
                    && !classMembers.contains(symName) && (scopeTree == null || !scopeTree.symbols.containsKey(symName))) {
                CompletionItem symItem = new CompletionItem(symName, symName, "", CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(symItem, "js.variable");
                genericSymbols.add(symItem);
            }
        }

        TokenStream tokensToScan = tokens;
        if (tokensToScan == null) {
            try {
                tokensToScan = JsLexer.tokenize(text);
            } catch (Throwable ignored) {
            }
        }
        if (tokensToScan != null) {
            for (int t = 0; t < tokensToScan.length; t++) {
                if (tokensToScan.types[t] == TokenStream.TK_IDENTIFIER) {
                    int start = tokensToScan.tokenStart[t];
                    int pre = start - 1;
                    while (pre >= 0 && Character.isWhitespace(text.charAt(pre))) pre--;
                    if (pre >= 0 && (text.charAt(pre) == '.' || text.charAt(pre) == '#')) continue;

                    boolean insideClass = false;
                    for (int[] range : classRanges) {
                        if (start >= range[0] && start <= range[1]) {
                            insideClass = true;
                            break;
                        }
                    }
                    if (insideClass) continue;

                    int end = (t + 1 < tokensToScan.length) ? tokensToScan.tokenStart[t + 1] : text.length();
                    while (end > start && !JsChainResolver.isWordChar(text.charAt(end - 1))) end--;
                    if (end - start >= 1) {
                        String w = text.substring(start, end);
                        if (!builtinNames.contains(w) && !classMembers.contains(w)
                                && (scopeTree == null || !scopeTree.symbols.containsKey(w))) {
                            CompletionItem wordItem = new CompletionItem(w, w, "", CompletionItem.Type.VALUE, 0);
                            CompletionPresentationNormalizer.applyKind(wordItem, "js.word");
                            genericSymbols.add(wordItem);
                        }
                    }
                }
            }
        }

        boolean classicScriptMode = (requestContext != null) ? requestContext.isClassicScriptMode() : fallbackClassicMode;
        List<CompletionItem> scopedHtmlSymbols = (requestContext != null && requestContext.getScopedHtmlSymbols() != null)
                ? requestContext.getScopedHtmlSymbols() : fallbackHtmlSymbols;
        List<CompletionItem> scopedHtmlIds = (requestContext != null && requestContext.getScopedHtmlIds() != null)
                ? requestContext.getScopedHtmlIds() : fallbackHtmlIds;
        List<CompletionItem> scopedHtmlClasses = (requestContext != null && requestContext.getScopedHtmlClasses() != null)
                ? requestContext.getScopedHtmlClasses() : fallbackHtmlClasses;

        List<LinkedScriptSource> linkedSources = (classicScriptMode && requestContext != null)
                ? requestContext.getLinkedScripts() : Collections.emptyList();
        int linkedFingerprint = (classicScriptMode && requestContext != null)
                ? requestContext.getLinkedScriptsFingerprint() : 0;
        List<JsDocumentAnalysis> linkedAnalyses = Collections.emptyList();
        if (!linkedSources.isEmpty()) {
            linkedAnalyses = new ArrayList<>(linkedSources.size());
            for (LinkedScriptSource src : linkedSources) {
                if (src == null || src.getContent().isEmpty()) continue;
                String linkedKey = src.getCanonicalPath() + "#linked#" + src.getContentHash() + ":classic";
                JsDocumentAnalysis linked = getCachedAnalysis(linkedKey);
                if (linked == null || !linked.matchesSource(src.getContent())) {
                    linked = buildDocumentAnalysis(
                            src.getContent(), null, src.getFile(), true,
                            Collections.emptyList(), scopedHtmlIds, scopedHtmlClasses,
                            builtinItems, unused -> null)
                            .freeze();
                    putCachedAnalysis(linkedKey, linked);
                }
                linkedAnalyses.add(linked);
            }
            // Merge linked classic scripts' types in document order without clobbering active buffer bindings.
            // Reverse order gives later scripts priority over earlier ones, matching classic browser semantics.
            for (int i = linkedAnalyses.size() - 1; i >= 0; i--) {
                JsDocumentAnalysis la = linkedAnalyses.get(i);
                for (Map.Entry<String, String> e : la.getVarTypeMap().entrySet()) {
                    varTypeMap.putIfAbsent(e.getKey(), e.getValue());
                }
            }
        }

        return new JsDocumentAnalysis(
                scopeTree, varTypeMap, bufferObjectShapes, classicScriptMode,
                scopedHtmlSymbols, scopedHtmlIds, scopedHtmlClasses,
                syntaxTree, tokens, bufferDeclarations, genericSymbols, textHash, textLength,
                linkedAnalyses, linkedFingerprint, text);
    }

    private void ensureClassDeclarationsIndexed(JsSyntaxTree tree, String text, @Nullable ConcurrentHashMap<String, String> varTypeMap) {
        if (tree == null || text == null || tree.nodeCount <= 1) return;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL) {
                indexSingleClassDeclaration(tree, i, text, varTypeMap);
            }
        }
    }

    private void indexSingleClassDeclaration(JsSyntaxTree tree, int classNodeId, String text, @Nullable ConcurrentHashMap<String, String> varTypeMap) {
        int classStart = tree.nodeStart[classNodeId];
        int classEnd = tree.nodeEnd[classNodeId];
        if (classStart < 0 || classStart >= text.length()) return;
        if (classEnd <= classStart || classEnd > text.length()) classEnd = text.length();

        String superName = tree.nodeTypeAnn[classNodeId];
        if (superName == null || superName.isEmpty()) {
            int openBrace = findClassOpeningBrace(text, classStart, classEnd);
            if (openBrace > classStart) {
                String parsedExtends = extractExtendsClause(text.substring(classStart, openBrace));
                if (parsedExtends != null && !parsedExtends.isEmpty()) {
                    tree.nodeTypeAnn[classNodeId] = parsedExtends;
                }
            }
        }

        Set<String> existingMembers = new HashSet<>();
        int constructorNodeId = -1;
        int child = tree.nodeChild[classNodeId];
        int childGuard = 0;
        while (child > 0 && child < tree.nodeCount && ++childGuard <= tree.nodeCount) {
            String cName = tree.nodeName[child];
            if (cName != null && !cName.isEmpty()) {
                existingMembers.add(cName);
                if ("constructor".equals(cName)) constructorNodeId = child;
            }
            if ((tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) == 0 && cName != null && !cName.isEmpty()) {
                int cStart = tree.nodeStart[child];
                if (cStart > classStart && isPrecededByStaticKeyword(text, cStart)) {
                    tree.nodeExtra[child] |= JsSyntaxTree.FLAG_STATIC;
                }
            }
            child = tree.nodeSibling[child];
        }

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

        List<String> shapeKeys = new ArrayList<>();
        String[] existingShape = tree.shapeTable.get(classNodeId);
        if (existingShape != null) {
            for (String k : existingShape) {
                if (k != null && !k.isEmpty() && !shapeKeys.contains(k)
                        && !JsBuiltinMemberCatalog.isIgnoredClassMember(k)
                        && !JsClassMemberResolver.isStaticMemberOfClass(tree, classNodeId, k)) {
                    shapeKeys.add(k);
                }
            }
        }

        child = tree.nodeChild[classNodeId];
        childGuard = 0;
        while (child > 0 && child < tree.nodeCount && ++childGuard <= tree.nodeCount) {
            int cType = tree.nodeType[child];
            if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_PROPERTY
                    || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER) {
                if ((tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) == 0) {
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty() && !shapeKeys.contains(name)
                            && !JsBuiltinMemberCatalog.isIgnoredClassMember(name)) {
                        shapeKeys.add(name);
                    }
                }
            }
            child = tree.nodeSibling[child];
        }

        for (String cp : constructorProps) {
            if (!shapeKeys.contains(cp)) shapeKeys.add(cp);
        }
        if (!shapeKeys.isEmpty()) {
            tree.shapeTable.put(classNodeId, shapeKeys.toArray(new String[0]));
        }
    }

    private void scanThisAssignments(
            JsSyntaxTree tree,
            int classNodeId,
            String text,
            int start,
            int end,
            Set<String> existingMembers,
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
                while (propEnd < end && JsChainResolver.isWordChar(text.charAt(propEnd))) propEnd++;
                if (propEnd > propStart) {
                    String propName = text.substring(propStart, propEnd);
                    int eqPos = propEnd;
                    while (eqPos < end && Character.isWhitespace(text.charAt(eqPos))) eqPos++;
                    if (eqPos < end && text.charAt(eqPos) == '=') {
                        int rhsStart = eqPos + 1;
                        while (rhsStart < end && Character.isWhitespace(text.charAt(rhsStart))) rhsStart++;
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
                            else if ((rc == ';' || rc == '\n') && parenDepth <= 0 && bracketDepth <= 0 && braceDepth <= 0) break;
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
        if ("true".equals(rhs) || "false".equals(rhs)) return "@BOOLEAN";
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

    @Nullable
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
                if (idEnd > idStart) return header.substring(idStart, idEnd).trim();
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
        return wordEnd > wordStart && "static".equals(text.substring(wordStart, wordEnd));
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
                if (!bWord && !aWord) return i;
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
            if (c == quote) return i + 1;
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

    public static void scanBufferDeclarations(
            String text,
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
            if (name == null || name.isEmpty() || SymbolSyntaxUtils.isJsReservedWord(name)) continue;
            CompletionItem vItem = new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0);
            CompletionPresentationNormalizer.applyKind(vItem, "js.variable");
            bufferDeclarations.put(name, vItem);

            String rhs = varMatcher.group(2);
            if (rhs != null) {
                rhs = rhs.trim();
                if (rhs.startsWith("{")) {
                    int braceStart = text.indexOf('{', varMatcher.end(1));
                    if (braceStart != -1) {
                        int braceEnd = findClosingBrace(text, braceStart);
                        if (braceEnd > braceStart) {
                            List<String> keys = extractObjectLiteralKeys(text.substring(braceStart + 1, braceEnd));
                            if (!keys.isEmpty()) bufferObjectShapes.put(name, keys);
                        }
                    }
                } else if (rhs.startsWith("new ")) {
                    Matcher cm = Pattern.compile("^([a-zA-Z_$][a-zA-Z0-9_$]*)").matcher(rhs.substring(4).trim());
                    if (cm.find()) varTypeMap.put(name, cm.group(1));
                }
            }
        }

        Matcher desMatcher = Pattern.compile(
                "\\b(?:const|let|var)\\s*\\{([^}]+)\\}\\s*=\\s*([^;\\n]+)", Pattern.MULTILINE
        ).matcher(text);
        while (desMatcher.find()) {
            String inner = desMatcher.group(1);
            if (inner == null || inner.isEmpty()) continue;
            for (String part : inner.split(",")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) continue;
                int eq = trimmed.indexOf('=');
                if (eq != -1) trimmed = trimmed.substring(0, eq).trim();
                int colon = trimmed.indexOf(':');
                String propName = (colon != -1) ? trimmed.substring(0, colon).trim() : trimmed;
                String varName = (colon != -1) ? trimmed.substring(colon + 1).trim() : trimmed;
                if (!varName.isEmpty() && !SymbolSyntaxUtils.isJsReservedWord(varName)) {
                    CompletionItem dItem = new CompletionItem(varName, varName, "", CompletionItem.Type.VALUE, 0);
                    CompletionPresentationNormalizer.applyKind(dItem, "js.variable");
                    bufferDeclarations.put(varName, dItem);
                    varTypeMap.putIfAbsent(varName, "@DESTRUCTURE_PROP:" + propName);
                }
            }
        }

        Matcher fnMatcher = Pattern.compile("\\bfunction\\s*\\*?\\s*([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*\\(").matcher(text);
        while (fnMatcher.find()) {
            String name = fnMatcher.group(1);
            if (name != null && !name.isEmpty() && !SymbolSyntaxUtils.isJsReservedWord(name)) {
                CompletionItem fItem = new CompletionItem(name, name, "", CompletionItem.Type.FUNCTION, 0);
                CompletionPresentationNormalizer.applyKind(fItem, "js.function");
                bufferDeclarations.put(name, fItem);
            }
        }

        Matcher classMatcher = Pattern.compile("\\bclass\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)").matcher(text);
        while (classMatcher.find()) {
            String name = classMatcher.group(1);
            if (name != null && !name.isEmpty() && !SymbolSyntaxUtils.isJsReservedWord(name)) {
                CompletionItem cItem = new CompletionItem(name, name, "", CompletionItem.Type.KEYWORD, 0);
                CompletionPresentationNormalizer.applyKind(cItem, "js.class");
                bufferDeclarations.put(name, cItem);
            }
        }

        Matcher typeMatcher = Pattern.compile("\\b(?:interface|type|enum)\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)").matcher(text);
        while (typeMatcher.find()) {
            String name = typeMatcher.group(1);
            if (name != null && !name.isEmpty() && !SymbolSyntaxUtils.isJsReservedWord(name)) {
                CompletionItem tItem = new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0);
                CompletionPresentationNormalizer.applyKind(tItem, "js.type");
                bufferDeclarations.put(name, tItem);
            }
        }
    }

    public static int findClosingBrace(String text, int openBraceIdx) {
        int depth = 0;
        int len = text.length();
        boolean inStr = false;
        char strQuote = 0;
        for (int i = openBraceIdx; i < len; i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == strQuote) inStr = false;
                continue;
            }
            if (c == '"' || c == '\'' || c == '`') {
                inStr = true;
                strQuote = c;
            } else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    public static List<String> extractObjectLiteralKeys(String objBody) {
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
        boolean expectingKey = true;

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
                if (c == '\\' && i + 1 < len) {
                    i += 2;
                    continue;
                }
                if (c == strQuote) inStr = false;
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
                if (braceDepth == 0 && bracketDepth == 0 && parenDepth == 0 && expectingKey && c != '`') {
                    int endQ = i + 1;
                    while (endQ < len && objBody.charAt(endQ) != c) {
                        if (objBody.charAt(endQ) == '\\' && endQ + 1 < len) endQ++;
                        endQ++;
                    }
                    int peek = endQ + 1;
                    while (peek < len && Character.isWhitespace(objBody.charAt(peek))) peek++;
                    if (peek < len && (objBody.charAt(peek) == ':' || objBody.charAt(peek) == '(') && endQ > i + 1) {
                        String keyName = objBody.substring(i + 1, endQ);
                        if (!keys.contains(keyName)) keys.add(keyName);
                        expectingKey = false;
                    }
                    i = Math.min(len, endQ + 1);
                    continue;
                }
                inStr = true;
                strQuote = c;
                expectingKey = false;
                i++;
                continue;
            }
            if (c == '{') {
                braceDepth++;
                expectingKey = false;
                i++;
                continue;
            } else if (c == '}') {
                if (braceDepth > 0) braceDepth--;
                i++;
                continue;
            } else if (c == '[') {
                bracketDepth++;
                expectingKey = false;
                i++;
                continue;
            } else if (c == ']') {
                if (bracketDepth > 0) bracketDepth--;
                i++;
                continue;
            } else if (c == '(') {
                parenDepth++;
                expectingKey = false;
                i++;
                continue;
            } else if (c == ')') {
                if (parenDepth > 0) parenDepth--;
                i++;
                continue;
            }
            if (braceDepth == 0 && bracketDepth == 0 && parenDepth == 0) {
                if (c == ',') {
                    expectingKey = true;
                    i++;
                    continue;
                }
                if (c == ':' || c == '=' || c == '.') {
                    expectingKey = false;
                    i++;
                    continue;
                }
                if (expectingKey && Character.isJavaIdentifierStart(c)) {
                    int start = i;
                    while (i < len && Character.isJavaIdentifierPart(objBody.charAt(i))) i++;
                    String word = objBody.substring(start, i);
                    int peek = i;
                    while (peek < len && Character.isWhitespace(objBody.charAt(peek))) peek++;
                    if (("get".equals(word) || "set".equals(word) || "async".equals(word) || "function".equals(word))
                            && peek < len) {
                        char pc = objBody.charAt(peek);
                        if (Character.isJavaIdentifierStart(pc) || pc == '"' || pc == '\'' || pc == '[' || pc == '*') {
                            continue;
                        }
                    }
                    boolean isKeyEnd = peek >= len
                            || objBody.charAt(peek) == ':'
                            || objBody.charAt(peek) == '('
                            || objBody.charAt(peek) == ',';
                    if (isKeyEnd && !SymbolSyntaxUtils.isJsReservedWord(word) && !keys.contains(word)) {
                        keys.add(word);
                    }
                    expectingKey = false;
                    continue;
                }
            }
            i++;
        }
        return keys;
    }

    private static void collectDynamicPropertyAssignments(
            @NonNull String text,
            @NonNull JsSyntaxTree syntaxTree,
            @NonNull ScopeTree scopeTree,
            @NonNull ConcurrentHashMap<String, String> varTypeMap) {
        Matcher m = Pattern.compile("(?<![.\\w$])([A-Za-z_$][A-Za-z0-9_$]*)\\.([A-Za-z_$][A-Za-z0-9_$]*)\\s*=\\s*([^=;\n][^;\n]*)").matcher(text);
        while (m.find()) {
            String obj = m.group(1);
            String prop = m.group(2);
            String rhs = m.group(3).trim();
            if ("this".equals(obj) || "prototype".equals(prop) || "exports".equals(obj) || "module".equals(obj)) {
                continue;
            }
            if (rhs.isEmpty() || rhs.startsWith(">")) continue;
            int eqIdx = text.indexOf('=', m.start());
            if (eqIdx > 0 && (text.charAt(eqIdx - 1) == '!' || text.charAt(eqIdx - 1) == '<' || text.charAt(eqIdx - 1) == '>')) {
                continue;
            }
            String inferred = JsTypeInference.inferFromText(rhs, syntaxTree, scopeTree, varTypeMap);
            if (inferred != null && !inferred.isEmpty()) {
                varTypeMap.put("@DYN_PROP:" + obj + "." + prop, inferred);
            } else {
                varTypeMap.putIfAbsent("@DYN_PROP:" + obj + "." + prop, "@ANY");
            }
        }
    }
}
