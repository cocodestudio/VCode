package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Provides JS/TS import specifier, bare package, Node.js built-in module,
 * and relative module-path completions.
 */
public final class JsImportCompletionProvider {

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
     * Resolves named import completions inside {@code import { ... }} or {@code import type { ... }}.
     */
    @Nullable
    public List<CompletionItem> getImportExportSuggestions(
            String fullText,
            int cursorPos,
            String word,
            @Nullable File currentFile) {
        if (fullText == null || cursorPos <= 0 || cursorPos > fullText.length()) return null;

        String safeWord = word != null ? word : "";
        int beforeWord = cursorPos - safeWord.length() - 1;
        while (beforeWord >= 0 && Character.isWhitespace(fullText.charAt(beforeWord))) beforeWord--;
        if (beforeWord >= 1 && fullText.charAt(beforeWord) == 's' && fullText.charAt(beforeWord - 1) == 'a') {
            int beforeAs = beforeWord - 2;
            if (beforeAs < 0 || Character.isWhitespace(fullText.charAt(beforeAs))) {
                return new ArrayList<>();
            }
        }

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

        List<CompletionItem> exports = (modulePath != null && !modulePath.isEmpty())
                ? getExportsFromPath(modulePath, currentFile)
                : getExportsProjectWide(safeWord, currentFile);
        if (exports == null || exports.isEmpty()) return new ArrayList<>();

        int scanEnd = braceClose != -1 ? braceClose : cursorPos;
        String insideBlock = fullText.substring(braceOpen + 1, scanEnd);
        Set<String> used = new HashSet<>();
        for (String part : insideBlock.split(",")) {
            String clean = part.trim();
            if (clean.contains(" as ")) clean = clean.split("\\s+as\\s+")[0].trim();
            if (!safeWord.isEmpty() && clean.equals(safeWord)) continue;
            if (!clean.isEmpty()) used.add(clean);
        }

        List<CompletionItem> filtered = new ArrayList<>();
        int exportReplaceLen = safeWord.length();
        for (CompletionItem e : exports) {
            if (!used.contains(e.getEffectiveInsertText()) && !used.contains(e.getLabel())) {
                CompletionItem copy = new CompletionItem(e.getLabel(), e.getLabel(), e.getDetail(), e.getType(), 0, e.getSourceUri());
                if (e.labelDetails != null) {
                    copy.setLabelDetails(e.labelDetails);
                }
                if (e.getDocumentation() != null) {
                    copy.setDocumentation(e.getDocumentation());
                }
                copy.setReplaceLength(exportReplaceLen);
                filtered.add(copy);
            }
        }
        return CompletionRanker.filterAndRank(filtered, safeWord, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
    }

    @Nullable
    private List<CompletionItem> getExportsFromPath(String path, @Nullable File currentFile) {
        if (currentFile == null || path == null) return null;

        LspLocation loc = ModuleResolver.resolveModulePath(currentFile.getAbsolutePath(), path);
        if (loc != null && loc.uri != null) {
            File targetFile = new File(loc.uri);
            if (targetFile.exists()) {
                File root = PlatformFileOps.findProjectRoot(targetFile);
                if (root == null && WorkspaceIndex.getInstance().getProjectRoot() != null) {
                    root = new File(WorkspaceIndex.getInstance().getProjectRoot());
                }
                if (root != null) {
                    String relPath = SegmentedSymbolStore.getRelativePath(root, targetFile).replace('\\', '/');
                    WorkspaceIndex indexService = WorkspaceIndex.getInstance();
                    List<IndexSymbolEntry> jsExports = indexService.queryPrefix("js:exp:" + relPath + "#", 100);
                    List<IndexSymbolEntry> tsTypes = indexService.queryPrefix("ts:typ:" + relPath + "#", 100);
                    if ((jsExports != null && !jsExports.isEmpty()) || (tsTypes != null && !tsTypes.isEmpty())) {
                        List<CompletionItem> items = new ArrayList<>();
                        Set<String> seen = new HashSet<>();
                        if (jsExports != null) {
                            for (IndexSymbolEntry entry : jsExports) {
                                String name = entry.getName();
                                if (name != null && !name.isEmpty() && seen.add(name)) {
                                    CompletionItem expItem = new CompletionItem(name, name, "", CompletionItem.Type.FUNCTION, 0, loc.uri);
                                    CompletionPresentationNormalizer.applyPathOrigin(expItem, null, relPath);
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
                                    CompletionItem typItem = new CompletionItem(name, name, "", CompletionItem.Type.KEYWORD, 0, loc.uri);
                                    CompletionPresentationNormalizer.applyPathOrigin(typItem, null, relPath);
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

        List<CompletionItem> depExports = WorkspaceIndex.getInstance().getExportsForPath(currentFile, path);
        if (depExports != null && !depExports.isEmpty()) {
            return cleanImportSpecifierItems(depExports);
        }
        List<CompletionItem> depMembers = WorkspaceIndex.getInstance().getDependencyMembers(currentFile, path);
        if (depMembers != null && !depMembers.isEmpty()) {
            return cleanImportSpecifierItems(depMembers);
        }
        if (loc == null || loc.uri == null) return null;
        File targetFile = new File(loc.uri);
        if (!targetFile.exists()) return null;

        ParseResult parseResult = JsCstSupport.getParseResult(WorkspaceIndex.getInstance(), loc.uri);
        if (parseResult == null) {
            try {
                String content = PlatformFileOps.readFile(targetFile);
                if (content != null) {
                    TokenStream tokens = JsLexer.tokenize(content);
                    JsSyntaxTree tree = JsParser.parseTopLevel(content, tokens);
                    parseResult = new ParseResult(targetFile, content, tokens, tree, null, ParseResult.MODE_FULL);
                    WorkspaceIndex.getInstance().updateParseResult(loc.uri, parseResult);
                }
            } catch (Exception ignored) {
            }
        }
        if (parseResult == null || parseResult.tree == null) return null;

        List<CompletionItem> exports = new ArrayList<>();
        JsExportTable exportTable = JsCstSupport.exportTable(JsCstSupport.exportTable(WorkspaceIndex.getInstance().getExportTable(loc.uri)));
        if (exportTable == null) {
            exportTable = JsExportTable.build(parseResult.tree, loc.uri);
        }
        if (exportTable != null && exportTable.count > 0) {
            for (int i = 0; i < exportTable.count; i++) {
                String name = exportTable.exportName[i];
                if (name != null && !name.isEmpty()) {
                    exports.add(CompletionPresentationNormalizer.applyKind(
                            new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0, loc.uri), "js.export"));
                }
            }
            return exports;
        }

        JsSyntaxTree tree = parseResult.tree;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT) {
                for (int child = tree.nodeChild[i], childLoop = 0; child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount; child = tree.nodeSibling[child]) {
                    int cType = tree.nodeType[child];
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty()) {
                        CompletionItem.Type type = (cType == JsSyntaxTree.N_FUNC_DECL || cType == JsSyntaxTree.N_ARROW_FUNC)
                                ? CompletionItem.Type.FUNCTION
                                : (cType == JsSyntaxTree.N_CLASS_DECL ? CompletionItem.Type.KEYWORD : CompletionItem.Type.VALUE);
                        exports.add(CompletionPresentationNormalizer.applyKind(
                                new CompletionItem(name, name, "", type, 0, loc.uri), "js.export"));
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
            CompletionItem copy = new CompletionItem(label, label, it.getDetail(), it.getType(), it.getCursorOffset(), it.getSourceUri());
            if (it.labelDetails != null) {
                copy.setLabelDetails(it.labelDetails);
            }
            if (it.getDocumentation() != null) {
                copy.setDocumentation(it.getDocumentation());
            }
            cleaned.add(copy);
        }
        return cleaned;
    }

    private List<CompletionItem> getExportsProjectWide(String word, @Nullable File currentFile) {
        String safeWord = word != null ? word : "";
        List<CompletionItem> out = new ArrayList<>();
        List<WorkspaceIndex.ExportRef> refs = WorkspaceIndex.getInstance().getExportsByPrefix(safeWord);
        if (refs != null) {
            for (WorkspaceIndex.ExportRef ref : refs) {
                if (currentFile != null && ref.sourceUri != null
                        && ref.sourceUri.equals(currentFile.getAbsolutePath())) {
                    continue;
                }
                CompletionItem item = new CompletionItem(ref.name, ref.name, "", CompletionItem.Type.VALUE, 0, ref.sourceUri);
                if (ref.sourceUri != null && !ref.sourceUri.isEmpty()) {
                    CompletionPresentationNormalizer.applyPathOrigin(item, null, new File(ref.sourceUri).getName());
                } else {
                    CompletionPresentationNormalizer.applyKind(item, "js.export");
                }
                out.add(item);
            }
        }
        Map<String, List<CompletionItem>> depExports = WorkspaceIndex.getInstance().getDependencyExports();
        for (List<CompletionItem> list : depExports.values()) {
            for (CompletionItem item : list) {
                if (safeWord.isEmpty() || item.getLabel().toLowerCase(Locale.ROOT).startsWith(safeWord.toLowerCase(Locale.ROOT))) {
                    out.add(new CompletionItem(item));
                }
            }
        }
        return out;
    }

    /**
     * Builds bare npm package imports, installed {@code node_modules} subpaths, and Node.js built-ins.
     */
    public List<CompletionItem> buildBareImportSuggestions(
            String typedPath,
            @Nullable File currentFile,
            @Nullable File workspaceRoot) {
        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String lowerTyped = typedPath != null ? typedPath.toLowerCase(Locale.ROOT) : "";

        File projectRoot = currentFile != null ? PlatformFileOps.findProjectRoot(currentFile) : null;
        if (projectRoot == null && workspaceRoot != null) {
            projectRoot = workspaceRoot;
        }
        File nodeModulesDir = projectRoot != null ? new File(projectRoot, "node_modules") : null;

        int lastSlash = typedPath != null ? typedPath.lastIndexOf('/') : -1;
        if (lastSlash != -1) {
            String pkgPrefix = typedPath.substring(0, lastSlash);
            String subFilter = typedPath.substring(lastSlash + 1).toLowerCase(Locale.ROOT);

            for (String mod : BUILTIN_NODE_MODULES) {
                if (mod.startsWith(pkgPrefix + "/")) {
                    String subName = mod.substring(pkgPrefix.length() + 1);
                    if ((subFilter.isEmpty() || subName.toLowerCase(Locale.ROOT).startsWith(subFilter)) && seen.add(subName)) {
                        CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                                new CompletionItem(subName, subName, "", CompletionItem.Type.BUILTIN, 0), "node.builtin");
                        ci.setReplaceLength(subFilter.length());
                        items.add(ci);
                    }
                }
            }

            if (nodeModulesDir != null && nodeModulesDir.isDirectory()) {
                File targetDir = new File(nodeModulesDir, pkgPrefix);
                if (targetDir.isDirectory()) {
                    List<File> subFiles = DefaultVirtualFileSystem.getInstance().listCachedFiles(targetDir);
                    if (subFiles != null) {
                        for (File f : subFiles) {
                            String name = f.getName();
                            if (name.startsWith(".") || "node_modules".equals(name)) continue;
                            if (!subFilter.isEmpty() && !name.toLowerCase(Locale.ROOT).startsWith(subFilter)) continue;
                            if (f.isDirectory()) {
                                if (seen.add(name + "/")) {
                                    CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                                            new CompletionItem(name + "/", name + "/", "", CompletionItem.Type.FOLDER, 0), "path.folder");
                                    ci.setReplaceLength(subFilter.length());
                                    items.add(ci);
                                }
                            } else if (isJsLike(name)) {
                                String cleanName = name;
                                if (cleanName.endsWith(".js") || cleanName.endsWith(".ts")) {
                                    cleanName = cleanName.substring(0, cleanName.lastIndexOf('.'));
                                }
                                if (seen.add(cleanName)) {
                                    CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                                            new CompletionItem(cleanName, cleanName, "", CompletionItem.Type.FILE, 0), "js.module");
                                    ci.setReplaceLength(subFilter.length());
                                    items.add(ci);
                                }
                            }
                        }
                    }
                }
            }

            Collections.sort(items, (a, b) -> a.getLabel().compareToIgnoreCase(b.getLabel()));
            return items.size() > CompletionRanker.DEFAULT_MAX_SUGGESTIONS
                    ? items.subList(0, CompletionRanker.DEFAULT_MAX_SUGGESTIONS) : items;
        }

        if (projectRoot != null) {
            Set<String> pkgs = PackageManifestCache.getInstance().getInstalledPackages(projectRoot);
            for (String pkgName : pkgs) {
                if (pkgName == null || pkgName.isEmpty()) continue;
                if ((lowerTyped.isEmpty() || pkgName.toLowerCase(Locale.ROOT).startsWith(lowerTyped)) && seen.add(pkgName)) {
                    String ver = PackageManifestCache.getInstance().getPackageVersion(projectRoot, pkgName);
                    CompletionItem ci = new CompletionItem(pkgName, pkgName, "", CompletionItem.Type.BUILTIN, 0);
                    CompletionPresentationNormalizer.applyInlineAndKind(
                            ci, (ver != null && !ver.isEmpty()) ? ver : null, "npm.package");
                    ci.setReplaceLength(typedPath != null ? typedPath.length() : 0);
                    items.add(ci);
                }
            }
        }

        for (String mod : BUILTIN_NODE_MODULES) {
            if ((mod.indexOf('/') == -1 || (!lowerTyped.isEmpty() && mod.toLowerCase(Locale.ROOT).startsWith(lowerTyped)))
                    && (lowerTyped.isEmpty() || mod.toLowerCase(Locale.ROOT).startsWith(lowerTyped))
                    && seen.add(mod)) {
                CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                        new CompletionItem(mod, mod, "", CompletionItem.Type.BUILTIN, 0), "node.builtin");
                ci.setReplaceLength(typedPath != null ? typedPath.length() : 0);
                items.add(ci);
            }
        }

        Collections.sort(items, (a, b) -> a.getLabel().compareToIgnoreCase(b.getLabel()));
        return items.size() > CompletionRanker.DEFAULT_MAX_SUGGESTIONS
                ? items.subList(0, CompletionRanker.DEFAULT_MAX_SUGGESTIONS) : items;
    }

    @Nullable
    public List<CompletionItem> buildCatalogPathCompletions(String typedPath, @Nullable File currentFile) {
        if (currentFile == null) return null;
        WorkspaceIndex indexService = WorkspaceIndex.getInstance();
        Set<String> trackedFiles = indexService.getTrackedFiles();
        if (trackedFiles.isEmpty()) return null;

        File root = PlatformFileOps.findProjectRoot(currentFile);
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

            String rel = relativizePath(baseDir, targetFile);
            if (rel == null || rel.isEmpty()) continue;
            rel = rel.replace('\\', '/');
            if (!rel.startsWith("./") && !rel.startsWith("../")) {
                rel = "./" + rel;
            }

            if (!query.isEmpty() && !rel.startsWith(query)
                    && !rel.toLowerCase(Locale.ROOT).startsWith(query.toLowerCase(Locale.ROOT))) {
                continue;
            }

            if (seen.add(rel)) {
                CompletionItem item = CompletionPresentationNormalizer.applyKind(
                        new CompletionItem(rel, rel, "", CompletionItem.Type.FILE, 0), "js.module");
                item.setReplaceLength(query.length());
                results.add(item);
            }
        }

        if (results.isEmpty()) return null;
        Collections.sort(results, (a, b) -> {
            int lenCmp = Integer.compare(a.getLabel().length(), b.getLabel().length());
            return lenCmp != 0 ? lenCmp : a.getLabel().compareToIgnoreCase(b.getLabel());
        });
        return results;
    }

    public static boolean isImportableFile(String name) {
        if (name == null) return false;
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

    private static boolean isJsLike(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".jsx")
                || lower.endsWith(".tsx") || lower.endsWith(".json") || lower.endsWith(".mjs");
    }

    @Nullable
    private static String relativizePath(File baseDir, File targetFile) {
        try {
            Path basePath = baseDir.getCanonicalFile().toPath();
            Path targetPath = targetFile.getCanonicalFile().toPath();
            return basePath.relativize(targetPath).toString();
        } catch (Exception ignored) {
            return null;
        }
    }
}
