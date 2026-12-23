package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.autocomplete.AutoImportHelper;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.completion.staticdata.JsStaticCompletionDispatcher;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionItem;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.js.CompletionRequestContext;
import com.cocode.vcode.ide.core.language.js.DocCommentParser;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterCursor;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Provides lexical scope, JS/TS keyword & snippet, DOM event/selector/ID/class,
 * object-literal key, classic-script global, and workspace auto-import completions.
 */
public final class JsScopeCompletionProvider {

    public List<CompletionItem> getEventNameSuggestions(String typedWord) {
        List<CompletionItem> eventItems = new ArrayList<>();
        int repLen = typedWord != null ? typedWord.length() : 0;
        for (String ev : JsStandardLibrary.EVENT_NAMES) {
            CompletionItem ci = new CompletionItem(ev, ev, "", CompletionItem.Type.VALUE, 0);
            CompletionPresentationNormalizer.applyOrigin(ci, null, "DOM");
            ci.setReplaceLength(repLen);
            eventItems.add(ci);
        }
        return CompletionRanker.filterAndRank(eventItems, typedWord, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
    }

    public List<CompletionItem> getDomIdSuggestions(@NonNull JsDocumentAnalysis analysis, @Nullable List<CompletionItem> fallbackIds, String typedWord) {
        List<CompletionItem> ids = collectDomIdCandidates(analysis, fallbackIds);
        List<CompletionItem> filtered = CompletionRanker.filterAndRank(ids, typedWord, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        List<CompletionItem> out = new ArrayList<>(filtered.size());
        int repLen = typedWord != null ? typedWord.length() : 0;
        for (CompletionItem ci : filtered) {
            String label = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
            String insert = ci.getEffectiveInsertText().startsWith("#") ? ci.getEffectiveInsertText().substring(1) : ci.getEffectiveInsertText();
            CompletionItem copy = new CompletionItem(label, insert, "", ci.getType(), ci.getCursorOffset());
            String origin = resolveCompactSelectorOrigin(ci, "html.id");
            CompletionPresentationNormalizer.applyOrigin(copy, null, origin);
            copy.setReplaceLength(repLen);
            out.add(copy);
        }
        return out;
    }

    public List<CompletionItem> getDomClassSuggestions(@NonNull JsDocumentAnalysis analysis, @Nullable List<CompletionItem> fallbackClasses, String typedWord) {
        List<CompletionItem> classes = collectDomClassCandidates(analysis, fallbackClasses);
        List<CompletionItem> filtered = CompletionRanker.filterAndRank(classes, typedWord, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        List<CompletionItem> out = new ArrayList<>(filtered.size());
        int repLen = typedWord != null ? typedWord.length() : 0;
        for (CompletionItem ci : filtered) {
            String label = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
            String insert = ci.getEffectiveInsertText().startsWith(".") ? ci.getEffectiveInsertText().substring(1) : ci.getEffectiveInsertText();
            CompletionItem copy = new CompletionItem(label, insert, "", ci.getType(), ci.getCursorOffset());
            String origin = resolveCompactSelectorOrigin(ci, "css.class");
            CompletionPresentationNormalizer.applyOrigin(copy, null, origin);
            copy.setReplaceLength(repLen);
            out.add(copy);
        }
        return out;
    }

    public List<CompletionItem> getDomSelectorSuggestions(
            @NonNull JsDocumentAnalysis analysis,
            @Nullable List<CompletionItem> fallbackIds,
            @Nullable List<CompletionItem> fallbackClasses,
            String typedWord) {
        String safeWord = typedWord != null ? typedWord : "";
        String token = safeWord.substring(findSelectorTokenStart(safeWord));
        List<CompletionItem> candidates = getSelectorCandidateItems(token, analysis, fallbackIds, fallbackClasses);
        List<CompletionItem> filtered = CompletionRanker.filterAndRank(candidates, token, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        List<CompletionItem> out = new ArrayList<>(filtered.size());
        for (CompletionItem ci : filtered) {
            CompletionItem copy = new CompletionItem(ci);
            copy.setReplaceLength(token.length());
            out.add(copy);
        }
        return out;
    }

    @Nullable
    public List<CompletionItem> getObjectLiteralSuggestions(
            String fullText,
            int cursorPos,
            String word,
            @NonNull JsDocumentAnalysis analysis) {
        if (isInsideTemplateExpression(fullText, cursorPos)) {
            return null;
        }
        String safeWord = word != null ? word : "";
        int i = cursorPos - safeWord.length() - 1;
        while (i >= 0 && Character.isWhitespace(fullText.charAt(i))) i--;
        if (i < 0) return null;

        char preceding = fullText.charAt(i);
        if (preceding != '{' && preceding != ',') return null;
        if (!isInsideObjectLiteral(fullText, cursorPos - safeWord.length())) {
            return null;
        }

        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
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
                if (dType == JsSyntaxTree.N_CLASS_DECL || dType == JsSyntaxTree.N_INTERFACE
                        || dType == JsSyntaxTree.N_SWITCH_STMT || dType == JsSyntaxTree.N_ENUM
                        || dType == JsSyntaxTree.N_CASE_CLAUSE || dType == JsSyntaxTree.N_BLOCK) {
                    return null;
                }
            }
        }

        if (preceding == '{') {
            int j = i - 1;
            while (j >= 0 && Character.isWhitespace(fullText.charAt(j))) j--;
            if (j >= 0) {
                char beforeBrace = fullText.charAt(j);
                if (beforeBrace == ')' || beforeBrace == '>' || beforeBrace == '$' || beforeBrace == ']') {
                    return null;
                }
                int wEnd = j + 1;
                int wStart = j;
                while (wStart >= 0 && Character.isLetterOrDigit(fullText.charAt(wStart))) wStart--;
                String kwBefore = fullText.substring(wStart + 1, wEnd);
                if (isBlockIntroducerKeyword(kwBefore)) {
                    return null;
                }
            }
        }

        Set<String> usedKeys = new HashSet<>();
        int braceStart = findMatchingBrace(fullText, cursorPos, analysis.getTokens());
        if (braceStart >= 0) {
            String objContent = fullText.substring(braceStart + 1, cursorPos);
            for (String part : objContent.split(",")) {
                int colon = part.indexOf(':');
                String k = colon != -1 ? part.substring(0, colon).trim() : part.trim();
                if (!k.isEmpty()) usedKeys.add(k);
            }
        }

        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>(usedKeys);
        if (cachedTree != null) {
            for (String[] shape : cachedTree.shapeTable.values()) {
                if (shape != null) {
                    for (String key : shape) {
                        if (key != null && key.length() > 1 && seen.add(key)) {
                            CompletionItem ci = new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0);
                            CompletionPresentationNormalizer.applyKind(ci, "js.property");
                            ci.setReplaceLength(safeWord.length());
                            items.add(ci);
                        }
                    }
                }
            }
            for (int node = 1; node < cachedTree.nodeCount; node++) {
                if (cachedTree.nodeType[node] == JsSyntaxTree.N_PROPERTY) {
                    String key = cachedTree.nodeName[node];
                    if (key != null && key.length() > 1 && seen.add(key)) {
                        CompletionItem ci = new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(ci, "js.property");
                        ci.setReplaceLength(safeWord.length());
                        items.add(ci);
                    }
                }
            }
        }

        if (items.isEmpty()) return null;
        return CompletionRanker.filterAndRank(items, safeWord, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
    }

    public List<CompletionItem> getScopeAndGlobalSuggestions(
            String fullText,
            int cursorPos,
            String word,
            String langId,
            @Nullable File currentFile,
            @Nullable CompletionRequestContext requestContext,
            @NonNull JsDocumentAnalysis analysis,
            @NonNull List<CompletionItem> builtinItems) {
        List<CompletionItem> staticItems = JsStaticCompletionDispatcher.buildCompletions();
        List<CompletionItem> baseKeywords = !builtinItems.isEmpty()
                ? builtinItems
                : (staticItems != null && !staticItems.isEmpty() ? staticItems : Collections.emptyList());
        List<CompletionItem> filteredKeywords = JsStaticCompletionDispatcher.filterStructural(baseKeywords, fullText, cursorPos);

        List<CompletionItem> all = new ArrayList<>();
        Set<String> added = new HashSet<>();
        for (CompletionItem item : filteredKeywords) {
            if (item.getProximityBoost() > -1000) {
                item.setProximityBoost(item.getType() == CompletionItem.Type.SNIPPET ? 40 : 70);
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
                if (resolved == null) continue;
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
                    if (!shadowedStatic && !JsBuiltinMemberCatalog.isContextualIdentifierName(name)) {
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
                CompletionItem item = new CompletionItem(name, name, "", mapKindToCompletionType(kind), 0);
                boolean isLocal = scopeId == currentScope && currentScope > 0;
                String inlineType = null;
                if (nodeId > 0 && nodeId < cachedTree.nodeCount) {
                    String typeAnn = cachedTree.nodeTypeAnn[nodeId];
                    if (typeAnn != null && !typeAnn.isEmpty() && !typeAnn.startsWith("@")) {
                        inlineType = ": " + typeAnn;
                    }
                }
                CompletionPresentationNormalizer.applyInlineAndKind(item, inlineType, getKindKeyForNode(kind, isLocal));

                if (nodeId > 0 && nodeId < cachedTree.nodeCount && fullText != null) {
                    int declOffset = cachedTree.nodeStart[nodeId];
                    if (cachedTree.nodeParent[nodeId] > 0 && cachedTree.nodeType[cachedTree.nodeParent[nodeId]] == JsSyntaxTree.N_EXPORT) {
                        declOffset = cachedTree.nodeStart[cachedTree.nodeParent[nodeId]];
                    }
                    DocCommentParser.DocCommentInfo docInfo = null;
                    if (currentFile != null && TreeSitterNativePort.Global.get().isAvailable()) {
                        try (CstLease lease = LanguageServiceFacade.getInstance().acquireLatestCstLease(currentFile.getAbsolutePath())) {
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
                    item.setProximityBoost(140);
                } else if (scopeId > 0) {
                    item.setProximityBoost(130);
                } else {
                    item.setProximityBoost(120);
                }
                all.add(item);
            }
        }

        for (CompletionItem item : cachedGenericSymbols) {
            if (added.add(item.getLabel())) {
                item.setProximityBoost("word".equalsIgnoreCase(item.getDetail()) ? 10 : 120);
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
                item.setProximityBoost(135);
                all.add(item);
            }
        }

        if (scopedHtmlSymbols != null) {
            for (CompletionItem item : scopedHtmlSymbols) {
                if (added.add(item.getLabel())) {
                    item.setProximityBoost(100);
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
                    CompletionItem copy = new CompletionItem(item.getLabel(), item.getEffectiveInsertText(), "", CompletionItem.Type.VALUE, 0);
                    String origin = resolveCompactSelectorOrigin(item, "html.id");
                    CompletionPresentationNormalizer.applyOrigin(copy, null, origin);
                    copy.setProximityBoost(95);
                    all.add(copy);
                }
            }
        }

        WorkspaceIndex indexService = WorkspaceIndex.getInstance();
        boolean isClassicScript = analysis.isClassicScriptMode() || indexService.isClassicScriptFile(currentFile);
        boolean isExplicitModule = !isClassicScript && indexService.isExplicitModuleScriptFile(currentFile);

        String currentRelPath = null;
        String projectRootStr = null;
        if (!isHtmlContext && (scopedHtmlSymbols == null || !isClassicScript)) {
            projectRootStr = indexService.getProjectRoot();
            if (currentFile != null) {
                File root = PlatformFileOps.findProjectRoot(currentFile);
                if (root == null && projectRootStr != null && !projectRootStr.isEmpty()) {
                    root = new File(projectRootStr);
                }
                if (root != null) {
                    currentRelPath = normalizeRelPath(SegmentedSymbolStore.getRelativePath(root, currentFile));
                    projectRootStr = root.getAbsolutePath();
                }
            }
        }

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
                        if (isSameAsCurrentFile(normRelPath, currentRelPath, projectRootStr, currentFile)) {
                            continue;
                        }
                        if (projectRootStr != null && indexService.isExplicitModuleScriptFile(new File(projectRootStr, normRelPath))) {
                            continue;
                        }
                    }

                    if (!added.add(symName)) continue;
                    CompletionItem globalItem = entry.toCompletionItem(null);
                    if (!normRelPath.isEmpty()) {
                        String origin = new File(normRelPath).getName();
                        String inlineSig = globalItem.getLabelDetails() != null ? globalItem.getLabelDetails().detail : null;
                        CompletionPresentationNormalizer.applyOrigin(globalItem, inlineSig, origin);
                    }
                    globalItem.setAutoImportPath(null);
                    globalItem.setProximityBoost(100);
                    all.add(globalItem);
                }
            }
        }

        if (!isClassicScript && word != null && word.length() >= 2) {
            String lowerWord = word.toLowerCase(Locale.ROOT);
            List<IndexSymbolEntry> symEntries = new ArrayList<>();
            List<IndexSymbolEntry> expEntries = indexService.queryPrefix(SymbolKey.PREFIX_JS_EXPORT_SCOPED + lowerWord, 20);
            if (expEntries != null && !expEntries.isEmpty()) symEntries.addAll(expEntries);
            List<IndexSymbolEntry> symList = indexService.queryPrefix(SymbolKey.PREFIX_JS_SYMBOL + lowerWord, 20);
            if (symList != null && !symList.isEmpty()) symEntries.addAll(symList);

            if (!symEntries.isEmpty()) {
                Set<String> seenAutoImport = new HashSet<>();
                for (IndexSymbolEntry entry : symEntries) {
                    if (entry.getKind() != IndexSymbolEntry.KIND_JS_EXPORT
                            && (entry.getFlags() & IndexSymbolEntry.FLAG_EXPORTED) == 0) {
                        continue;
                    }
                    String symName = entry.getName();
                    if (symName == null || symName.isEmpty() || added.contains(symName)) continue;

                    String symKey = entry.getKey();
                    String relPath = SymbolKey.extractPath(symKey);
                    if (relPath == null || relPath.isEmpty()) {
                        int hash = symKey != null ? symKey.indexOf('#') : -1;
                        if (hash >= 0 && hash + 1 < symKey.length()) {
                            relPath = symKey.substring(hash + 1);
                        }
                    }

                    String normRelPath = normalizeRelPath(relPath);
                    if (normRelPath.isEmpty() || isSameAsCurrentFile(normRelPath, currentRelPath, projectRootStr, currentFile)) {
                        continue;
                    }
                    if (!seenAutoImport.add(symName.toLowerCase(Locale.ROOT) + "#" + normRelPath.toLowerCase(Locale.ROOT))) {
                        continue;
                    }

                    String importSpecifier = AutoImportHelper.computeRelativeImportSpecifier(currentFile, normRelPath, projectRootStr);
                    CompletionItem autoItem = new CompletionItem(symName, symName, "", CompletionItem.Type.FUNCTION, 0);
                    String inlineSig = IndexSymbolEntry.extractSignature(entry.getDetail());
                    if (inlineSig != null && !inlineSig.startsWith("(")) {
                        inlineSig = CompletionPresentationNormalizer.extractInlineParams(inlineSig, symName);
                    }
                    CompletionPresentationNormalizer.applyAutoImport(autoItem, inlineSig, normRelPath);
                    autoItem.setAutoImportPath(importSpecifier);
                    autoItem.setProximityBoost(40);
                    if (entry.getDocSummary() != null && !entry.getDocSummary().isEmpty()) {
                        autoItem.setDocumentation(entry.getDocSummary());
                    }
                    all.add(autoItem);
                }
            }
        }

        List<CompletionItem> res = CompletionRanker.filterAndRank(all, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        List<CompletionItem> out = new ArrayList<>(res.size());
        int replaceLen = word != null ? word.length() : 0;
        for (CompletionItem ci : res) {
            CompletionItem copy = new CompletionItem(ci);
            copy.setReplaceLength(replaceLen);
            out.add(copy);
        }
        return out;
    }

    private List<CompletionItem> collectDomIdCandidates(@NonNull JsDocumentAnalysis analysis, @Nullable List<CompletionItem> fallbackIds) {
        List<CompletionItem> scoped = analysis.getScopedHtmlIds();
        if (scoped != null && !scoped.isEmpty()) return scoped;
        if (fallbackIds != null && !fallbackIds.isEmpty()) return fallbackIds;

        Map<String, CompletionItem> byCleanName = new LinkedHashMap<>();
        List<IndexSymbolEntry> liveIds = WorkspaceIndex.getInstance().queryPrefix("html:id:");
        if (liveIds != null) {
            for (IndexSymbolEntry entry : liveIds) {
                if (entry == null) continue;
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                String clean = name.startsWith("#") ? name.substring(1) : name;
                if (!clean.isEmpty()) byCleanName.putIfAbsent(clean, entry.toCompletionItem(null));
            }
        }
        for (CompletionItem ci : WorkspaceIndex.getInstance().getHtmlIdItems()) {
            String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) byCleanName.putIfAbsent(clean, ci);
        }
        for (CompletionItem ci : WorkspaceIndex.getInstance().getCssIdItems()) {
            String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) byCleanName.putIfAbsent(clean, ci);
        }
        return new ArrayList<>(byCleanName.values());
    }

    private List<CompletionItem> collectDomClassCandidates(@NonNull JsDocumentAnalysis analysis, @Nullable List<CompletionItem> fallbackClasses) {
        List<CompletionItem> scoped = analysis.getScopedHtmlClasses();
        if (scoped != null && !scoped.isEmpty()) return scoped;
        if (fallbackClasses != null && !fallbackClasses.isEmpty()) return fallbackClasses;

        Map<String, CompletionItem> byCleanName = new LinkedHashMap<>();
        List<IndexSymbolEntry> liveClasses = WorkspaceIndex.getInstance().queryPrefix("css:class:");
        if (liveClasses != null) {
            for (IndexSymbolEntry entry : liveClasses) {
                if (entry == null) continue;
                String name = entry.getName();
                if (name == null || name.isEmpty()) continue;
                String clean = name.startsWith(".") ? name.substring(1) : name;
                if (!clean.isEmpty()) byCleanName.putIfAbsent(clean, entry.toCompletionItem(null));
            }
        }
        for (CompletionItem ci : WorkspaceIndex.getInstance().getCssClassItems()) {
            String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) byCleanName.putIfAbsent(clean, ci);
        }
        for (CompletionItem ci : WorkspaceIndex.getInstance().getHtmlClassItems()) {
            String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
            if (!clean.isEmpty()) byCleanName.putIfAbsent(clean, ci);
        }
        return new ArrayList<>(byCleanName.values());
    }

    @NonNull
    private List<CompletionItem> getSelectorCandidateItems(
            String typedQuery,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable List<CompletionItem> fallbackIds,
            @Nullable List<CompletionItem> fallbackClasses) {
        List<CompletionItem> results = new ArrayList<>();
        String query = typedQuery != null ? typedQuery : "";
        int repLen = query.length();

        if (query.startsWith("#")) {
            List<CompletionItem> ids = collectDomIdCandidates(analysis, fallbackIds);
            Set<String> seenIds = new HashSet<>();
            for (CompletionItem ci : ids) {
                String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
                if (clean.isEmpty() || !seenIds.add(clean)) continue;
                CompletionItem item = new CompletionItem("#" + clean, "#" + clean, "", ci.getType(), ci.getCursorOffset());
                CompletionPresentationNormalizer.applyOrigin(item, null, resolveCompactSelectorOrigin(ci, "html.id"));
                item.setReplaceLength(repLen);
                results.add(item);
            }
            return results;
        }

        if (query.startsWith(".")) {
            List<CompletionItem> classes = collectDomClassCandidates(analysis, fallbackClasses);
            Set<String> seenClasses = new HashSet<>();
            for (CompletionItem ci : classes) {
                String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
                if (clean.isEmpty() || !seenClasses.add(clean)) continue;
                CompletionItem item = new CompletionItem("." + clean, "." + clean, "", ci.getType(), ci.getCursorOffset());
                CompletionPresentationNormalizer.applyOrigin(item, null, resolveCompactSelectorOrigin(ci, "css.class"));
                item.setReplaceLength(repLen);
                results.add(item);
            }
            return results;
        }

        StaticCompletionItem[] tags = StaticCompletionLoader.getHtmlTags();
        if (tags != null) {
            for (StaticCompletionItem tag : tags) {
                CompletionItem tagItem = new CompletionItem(tag.label, tag.label, "", CompletionItem.Type.TAG, 0);
                CompletionPresentationNormalizer.applyKind(tagItem, "html.tag");
                tagItem.setReplaceLength(repLen);
                tagItem.setProximityBoost(60);
                results.add(tagItem);
            }
        }

        List<CompletionItem> ids = collectDomIdCandidates(analysis, fallbackIds);
        Set<String> seenIds = new HashSet<>();
        for (CompletionItem ci : ids) {
            String clean = ci.getLabel().startsWith("#") ? ci.getLabel().substring(1) : ci.getLabel();
            if (clean.isEmpty() || !seenIds.add(clean)) continue;
            CompletionItem item = new CompletionItem("#" + clean, "#" + clean, "", ci.getType(), ci.getCursorOffset());
            CompletionPresentationNormalizer.applyOrigin(item, null, resolveCompactSelectorOrigin(ci, "html.id"));
            item.setReplaceLength(repLen);
            item.setProximityBoost(70);
            results.add(item);
        }

        List<CompletionItem> classes = collectDomClassCandidates(analysis, fallbackClasses);
        Set<String> seenClasses = new HashSet<>();
        for (CompletionItem ci : classes) {
            String clean = ci.getLabel().startsWith(".") ? ci.getLabel().substring(1) : ci.getLabel();
            if (clean.isEmpty() || !seenClasses.add(clean)) continue;
            CompletionItem item = new CompletionItem("." + clean, "." + clean, "", ci.getType(), ci.getCursorOffset());
            CompletionPresentationNormalizer.applyOrigin(item, null, resolveCompactSelectorOrigin(ci, "css.class"));
            item.setReplaceLength(repLen);
            item.setProximityBoost(70);
            results.add(item);
        }
        return results;
    }

    private static int findSelectorTokenStart(String text) {
        if (text == null || text.isEmpty()) return 0;
        for (int i = text.length() - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t' || c == '>' || c == '+' || c == '~' || c == ',') return i + 1;
            if (c == '.' || c == '#') return i;
        }
        return 0;
    }

    private static boolean isInsideObjectLiteral(String text, int pos) {
        if (text == null || pos <= 0 || pos > text.length()) return false;
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        int limit = Math.max(0, pos - 4000);

        for (int i = pos - 1; i >= limit; i--) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'' || c == '`') {
                char quote = c;
                i--;
                while (i >= limit) {
                    if (text.charAt(i) == quote) {
                        int slashes = 0;
                        for (int j = i - 1; j >= limit && text.charAt(j) == '\\'; j--) slashes++;
                        if ((slashes & 1) == 0) break;
                    }
                    i--;
                }
                continue;
            }
            if (c == '/' && i > limit && text.charAt(i - 1) == '*') {
                i -= 2;
                while (i > limit && !(text.charAt(i) == '*' && text.charAt(i - 1) == '/')) i--;
                if (i > limit) i--;
                continue;
            }
            if (c == ')') parenDepth++;
            else if (c == '(') {
                if (parenDepth > 0) parenDepth--;
                else return false;
            } else if (c == ']') bracketDepth++;
            else if (c == '[') {
                if (bracketDepth > 0) bracketDepth--;
                else return false;
            } else if (c == '}') braceDepth++;
            else if (c == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                } else {
                    int j = i - 1;
                    while (j >= limit && Character.isWhitespace(text.charAt(j))) j--;
                    if (j < 0) return true;
                    char beforeBrace = text.charAt(j);
                    if (beforeBrace == ')' || beforeBrace == '>' || beforeBrace == ';') return false;
                    int wEnd = j + 1;
                    int wStart = j;
                    while (wStart >= limit && Character.isJavaIdentifierPart(text.charAt(wStart))) wStart--;
                    return !isBlockIntroducerKeyword(text.substring(wStart + 1, wEnd));
                }
            } else if (c == ';' && braceDepth == 0 && parenDepth == 0 && bracketDepth == 0) {
                return false;
            }
        }
        return false;
    }

    private static boolean isBlockIntroducerKeyword(String kwBefore) {
        return "else".equals(kwBefore) || "try".equals(kwBefore) || "catch".equals(kwBefore)
                || "finally".equals(kwBefore) || "do".equals(kwBefore) || "switch".equals(kwBefore)
                || "class".equals(kwBefore) || "interface".equals(kwBefore) || "enum".equals(kwBefore)
                || "function".equals(kwBefore) || "static".equals(kwBefore);
    }

    private static boolean isInsideTemplateExpression(String text, int cursorPos) {
        if (text == null || cursorPos <= 0) return false;
        int braceDepth = 0;
        int limit = Math.max(0, cursorPos - 4000);
        for (int i = cursorPos - 1; i >= limit; i--) {
            char c = text.charAt(i);
            if (c == '}') braceDepth++;
            else if (c == '{') {
                if (braceDepth > 0) braceDepth--;
                else if (i > 0 && text.charAt(i - 1) == '$') return true;
            } else if (c == '`') {
                int slashes = 0;
                for (int j = i - 1; j >= 0 && text.charAt(j) == '\\'; j--) slashes++;
                if (slashes % 2 == 0 && braceDepth == 0) return false;
            }
        }
        return false;
    }

    private static int findMatchingBrace(String text, int cursorPos, @Nullable TokenStream tokens) {
        int depth = 0;
        for (int i = cursorPos - 1; i >= 0; i--) {
            if (tokens != null && i < tokens.length) {
                byte t = tokens.types[i];
                if (t == TokenStream.TK_STRING || t == TokenStream.TK_COMMENT || t == TokenStream.TK_TEMPLATE) {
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

    private static String normalizeRelPath(@Nullable String path) {
        if (path == null || path.isEmpty()) return "";
        String norm = path.replace('\\', '/');
        while (norm.startsWith("./")) norm = norm.substring(2);
        while (norm.startsWith("/")) norm = norm.substring(1);
        return norm;
    }

    private static boolean isSameAsCurrentFile(
            String normRelPath,
            @Nullable String currentRelPath,
            @Nullable String projectRootStr,
            @Nullable File currentFile) {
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

    private static CompletionItem.Type mapKindToCompletionType(int kind) {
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

    private static String getKindKeyForNode(int kind, boolean isLocal) {
        switch (kind) {
            case JsSyntaxTree.N_CLASS_DECL:
                return "js.class";
            case JsSyntaxTree.N_FUNC_DECL:
            case JsSyntaxTree.N_ARROW_FUNC:
            case JsSyntaxTree.N_METHOD:
                return "js.function";
            case JsSyntaxTree.N_PARAM:
                return "js.param";
            default:
                return isLocal ? "js.local" : "js.variable";
        }
    }

    private static String resolveCompactSelectorOrigin(@NonNull CompletionItem ci, @NonNull String fallbackKindKey) {
        if (ci.getLabelDetails() != null && !ci.getLabelDetails().description.isEmpty()) {
            return ci.getLabelDetails().description;
        }
        String d = ci.getDetail();
        if (d != null && !d.isEmpty()
                && !"HTML ID".equals(d) && !"CSS Class".equals(d)
                && !"HTML Class".equals(d) && !"CSS ID".equals(d)
                && !d.startsWith("HTML Element")) {
            return d;
        }
        return CompletionPresentationNormalizer.formatKindLabel(fallbackKindKey);
    }
}
