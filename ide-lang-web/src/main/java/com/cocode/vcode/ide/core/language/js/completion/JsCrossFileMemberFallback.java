package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves cross-file imported module members from {@link WorkspaceIndex}
 * and same-file dynamic property-usage patterns when static type inference yields {@code @ANY}.
 */
public final class JsCrossFileMemberFallback {

    private JsCrossFileMemberFallback() {
    }

    public static List<CompletionItem> resolveCrossFileImportMembers(
            String baseToken,
            boolean baseIsMethod,
            String word,
            String text,
            int dotPos,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        if (baseToken == null || baseToken.isEmpty() || currentFile == null) return Collections.emptyList();

        String importModulePath = null;
        String importedName = baseToken;
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();

        if (cachedTree != null && cachedScopeTree != null) {
            int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] sym = cachedScopeTree.lookupSymbol(baseToken, scopeId, dotPos, cachedTree);
            if (sym != null) {
                String ann = cachedTree.nodeTypeAnn[sym[1]];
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

        if (importModulePath == null) importModulePath = findModulePathInText(text, baseToken);
        if (importModulePath == null || importModulePath.isEmpty()) return Collections.emptyList();

        LspLocation loc = ModuleResolver.resolveModulePath(currentFile.getAbsolutePath(), importModulePath);
        if (loc == null || loc.uri == null) return Collections.emptyList();

        String relPath = toWorkspaceRelPath(loc.uri, currentFile);
        if (relPath == null) return Collections.emptyList();

        WorkspaceIndex indexService = WorkspaceIndex.getInstance();
        if (indexService == null) return Collections.emptyList();

        int rLen = word != null ? word.length() : 0;
        if (loc.uri.toLowerCase(Locale.ROOT).endsWith(".json")) {
            List<IndexSymbolEntry> jsonEntries = indexService.queryPrefix(SymbolKey.PREFIX_JSON_KEY + relPath + "#", 100);
            if (!jsonEntries.isEmpty()) {
                List<CompletionItem> items = new ArrayList<>();
                for (IndexSymbolEntry entry : jsonEntries) {
                    if (!entry.getName().isEmpty()) {
                        CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                                new CompletionItem(entry.getName(), entry.getName(), "", CompletionItem.Type.VALUE, 0), "json.key");
                        ci.setProximityBoost(140);
                        ci.setReplaceLength(rLen);
                        items.add(ci);
                    }
                }
                return CompletionRanker.filterAndRank(items, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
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
                        List<IndexSymbolEntry> memEntries = indexService.queryPrefix(
                                SymbolKey.jsMemberPrefix(shapeRef.substring(0, hash), shapeRef.substring(hash + 1)), 100);
                        if (!memEntries.isEmpty()) {
                            return CompletionRanker.filterAndRank(buildIndexMemberItems(memEntries, rLen, false), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                        }
                    }
                }
            }
        } else {
            List<IndexSymbolEntry> memEntries = indexService.queryPrefix(SymbolKey.jsMemberPrefix(relPath, importedName), 100);
            if (!memEntries.isEmpty()) {
                return CompletionRanker.filterAndRank(buildIndexMemberItems(memEntries, rLen, false), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            }
            List<IndexSymbolEntry> clsEntries = indexService.queryPrefix(SymbolKey.jsClassPrefix(importedName), 100);
            if (!clsEntries.isEmpty()) {
                List<CompletionItem> items = buildIndexMemberItems(clsEntries, rLen, true);
                if (!items.isEmpty()) return CompletionRanker.filterAndRank(items, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            }
        }
        return Collections.emptyList();
    }

    private static List<CompletionItem> buildIndexMemberItems(List<IndexSymbolEntry> entries, int rLen, boolean excludeStatic) {
        List<CompletionItem> items = new ArrayList<>();
        for (IndexSymbolEntry mem : entries) {
            boolean isStatic = (mem.getFlags() & IndexSymbolEntry.FLAG_STATIC) != 0;
            if (excludeStatic && isStatic) continue;
            boolean isFn = (mem.getFlags() & IndexSymbolEntry.FLAG_ASYNC) != 0
                    || mem.getKind() == IndexSymbolEntry.KIND_JS_CLASS_MEMBER
                    || (mem.getDetail() != null && (mem.getDetail().contains("method") || mem.getDetail().startsWith("(")));
            CompletionItem ci = new CompletionItem(
                    mem.getName(),
                    isFn ? mem.getName() + "(|)" : mem.getName(),
                    "",
                    isFn ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE,
                    0);
            ci.setStaticMember(isStatic);
            String sig = IndexSymbolEntry.extractSignature(mem.getDetail());
            String inline = isFn ? (sig.startsWith("(") ? CompletionPresentationNormalizer.extractInlineParams(sig, mem.getName()) : "()") : null;
            CompletionPresentationNormalizer.applyInlineAndKind(ci, inline, isFn ? "js.method" : "js.property");
            if (mem.getDocSummary() != null && !mem.getDocSummary().isEmpty()) ci.setDocumentation(mem.getDocSummary());
            ci.setProximityBoost(140);
            ci.setReplaceLength(rLen);
            items.add(ci);
        }
        return items;
    }

    public static List<CompletionItem> resolveDynamicUsageMembers(String text, int dotPos, String baseToken, String word) {
        if (baseToken == null || baseToken.isEmpty() || text == null) return Collections.emptyList();
        if (baseToken.startsWith("@") || baseToken.startsWith("!") || baseToken.contains("(")) return Collections.emptyList();

        // Build dot-chain-aware pattern so chained receivers like obj.name.lang match
        // usages of the full chain rather than looping back to top-level obj.name.
        String[] parts = baseToken.split("\\.");
        StringBuilder regex = new StringBuilder("\\b");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty()) return Collections.emptyList();
            if (i > 0) regex.append("\\s*\\??\\.\\s*");
            regex.append(Pattern.quote(part));
        }
        regex.append("\\s*\\??\\.\\s*([a-zA-Z_$][a-zA-Z0-9_$]*)(\\s*\\()?");

        Map<String, Boolean> propMap = new LinkedHashMap<>();
        Matcher m = Pattern.compile(regex.toString()).matcher(text);
        while (m.find()) {
            if (m.end() >= dotPos && m.start() <= dotPos) continue;
            if (Math.abs(m.start() - dotPos) <= baseToken.length() + 3) continue;
            String prop = m.group(1);
            boolean isCall = m.group(2) != null;
            if (prop != null && !prop.isEmpty() && (!propMap.containsKey(prop) || isCall)) {
                propMap.put(prop, isCall);
            }
        }
        if (propMap.isEmpty()) return Collections.emptyList();

        List<CompletionItem> items = new ArrayList<>(propMap.size());
        int rLen = word != null ? word.length() : 0;
        for (Map.Entry<String, Boolean> e : propMap.entrySet()) {
            boolean isFn = e.getValue();
            CompletionItem ci = new CompletionItem(
                    e.getKey(),
                    isFn ? e.getKey() + "(|)" : e.getKey(),
                    "",
                    isFn ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE,
                    0);
            CompletionPresentationNormalizer.applyInlineAndKind(ci, isFn ? "()" : null, isFn ? "js.method" : "js.property");
            ci.setProximityBoost(140);
            ci.setReplaceLength(rLen);
            items.add(ci);
        }
        return CompletionRanker.filterAndRank(items, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
    }

    @Nullable
    private static String toWorkspaceRelPath(String uriOrPath, @Nullable File currentFile) {
        if (uriOrPath == null) return null;
        String root = WorkspaceIndex.getInstance().getProjectRoot();
        if (root == null && currentFile != null) {
            File r = PlatformFileOps.findProjectRoot(currentFile);
            if (r != null) root = r.getAbsolutePath();
        }
        if (root == null) return null;
        String normalizedRoot = root.replace('\\', '/');
        if (!normalizedRoot.endsWith("/")) normalizedRoot += "/";
        String normalizedPath = uriOrPath.replace('\\', '/');
        if (normalizedPath.startsWith("file://")) normalizedPath = normalizedPath.substring(7);
        return normalizedPath.startsWith(normalizedRoot) ? normalizedPath.substring(normalizedRoot.length()) : normalizedPath;
    }

    @Nullable
    private static String findModulePathInText(String text, String token) {
        if (text == null || token == null || token.isEmpty()) return null;
        Matcher m = Pattern.compile("import\\s+.*?\\b" + Pattern.quote(token) + "\\b.*?from\\s*['\"]([^'\"]+)['\"]").matcher(text);
        if (m.find()) return m.group(1);
        Matcher mReq = Pattern.compile("(?:const|let|var)\\s+.*?\\b" + Pattern.quote(token) + "\\b.*?=\\s*require\\s*\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)").matcher(text);
        return mReq.find() ? mReq.group(1) : null;
    }
}
