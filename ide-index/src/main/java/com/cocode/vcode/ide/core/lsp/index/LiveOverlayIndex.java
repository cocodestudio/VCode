package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreePort;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.IVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Authoritative in-memory overlay for open editor buffers, live unsaved extraction results,
 * bounded LRU JS parse results, and cross-file selector/export/global lookup caches.
 */
final class LiveOverlayIndex {

    private static final int MAX_CACHED_AST_COUNT = 8;

    final ConcurrentHashMap<String, TextSnapshot> documents = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, List<SymbolEntry>> fileSymbols = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, FileSymbolRecord> persistentRecords = new ConcurrentHashMap<>();
    final InvertedSymbolIndex invertedIndex = new InvertedSymbolIndex();

    final Map<String, IndexedParseState> parseResults = Collections.synchronizedMap(
            new LinkedHashMap<String, IndexedParseState>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, IndexedParseState> eldest) {
                    return size() > MAX_CACHED_AST_COUNT;
                }
            });
    final ConcurrentHashMap<String, ExportTableSnapshot> exportTables = new ConcurrentHashMap<>();

    final ConcurrentHashMap<String, List<CompletionItem>> classMembers = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Map<String, List<CompletionItem>>> fileClassMembers = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Set<String>> fileCssClasses = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Set<String>> fileCssIds = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Set<String>> fileHtmlClasses = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Set<String>> fileHtmlIds = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Map<String, String>> fileCssVariables = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Map<String, CompletionItem>> fileJsSymbols = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, List<IndexSymbolEntry>> fileJsGlobals = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, List<IndexSymbolEntry>> fileLiveIndexEntries = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, Integer> docExtractedHashes = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, List<CompletionItem>> jsFileExports = new ConcurrentHashMap<>();

    volatile List<CompletionItem> cssClassItems = Collections.emptyList();
    volatile List<CompletionItem> cssIdItems = Collections.emptyList();
    volatile List<CompletionItem> htmlIdItems = Collections.emptyList();
    volatile List<CompletionItem> htmlClassItems = Collections.emptyList();
    volatile List<CompletionItem> cssVariableItems = Collections.emptyList();

    /**
     * Re-extracts open buffers whose text hash went stale since the last query.
     * Always invoked before acquiring {@code indexLock.readLock()} to preserve lock ordering.
     */
    void refreshOpenDocumentsIfNeeded(@Nullable String projectRoot) {
        if (documents.isEmpty()) return;
        String canonRoot = normalizeCanonicalRoot(projectRoot);
        Set<String> visitedInPass = new HashSet<>();
        boolean selectorChanged = false;

        for (TextSnapshot doc : new ArrayList<>(documents.values())) {
            if (doc == null) continue;
            String uri = doc.getUri();
            String docText = doc.getText();
            String cleanPath = stripFileScheme(uri);
            if (!belongsToProject(cleanPath, projectRoot, canonRoot)) continue;

            File file = new File(cleanPath);
            String pathKey = canonicalizeFilePath(file);
            if (pathKey == null || !visitedInPass.add(pathKey)) continue;

            int contentHash = docText.hashCode();
            Integer prevHash = docExtractedHashes.get(pathKey);
            if (prevHash != null && prevHash == contentHash) continue;
            docExtractedHashes.put(pathKey, contentHash);

            String relPath = (projectRoot != null && !projectRoot.isEmpty())
                    ? SegmentedSymbolStore.getRelativePath(new File(projectRoot), file).replace('\\', '/')
                    : file.getName();
            ExtractedFileSymbols extracted = extractWithSharedCst(uri, relPath, doc);
            if (applyOverlayMapsWithoutLock(doc, file, cleanPath, pathKey, canonicalize(uri), extracted)) {
                selectorChanged = true;
            }
        }
        if (selectorChanged) {
            rebuildInMemorySelectorLists();
        }
    }

    @NonNull
    ExtractedFileSymbols extractWithSharedCst(@NonNull String docUri,
                                              @NonNull String relPath,
                                              @NonNull TextSnapshot doc) {
        String lang = doc.getLanguageId();
        boolean cstCapable = "javascript".equals(lang) || "typescript".equals(lang) || "html".equals(lang);
        try (CstLease sharedLease = (TreeSitterNativePort.Global.get().isAvailable() && cstCapable)
                ? SyntaxTreePort.Global.get().acquireOrParse(docUri, doc, null)
                : null) {
            return LanguageHub.getInstance().extractIndexSymbols(
                    VfsUri.fromPath(docUri), relPath, doc, sharedLease);
        } catch (Throwable ignored) {
            return LanguageHub.getInstance().extractIndexSymbols(
                    VfsUri.fromPath(docUri), relPath, doc, null);
        }
    }

    /**
     * Atomically swaps symbol and selector maps for a live file; must be called under {@code indexLock.writeLock()}.
     */
    void applyExtractedUnderWriteLock(@NonNull TextSnapshot doc,
                                      @NonNull File file,
                                      @Nullable String projectRoot,
                                      @Nullable SegmentedSymbolStore store,
                                      @NonNull ExtractedFileSymbols extracted) {
        String docUri = doc.getUri();
        String canon = canonicalize(docUri);
        String cleanPath = stripFileScheme(docUri);
        String pathKey = canonicalizeFilePath(file);

        List<SymbolEntry> extractedSymbols = new ArrayList<>(extracted.getSymbolEntries());
        List<IndexSymbolEntry> entries = extracted.getEntries();
        if (!entries.isEmpty()) {
            Set<String> existingNames = new HashSet<>();
            for (SymbolEntry se : extractedSymbols) {
                if (se.name != null) existingNames.add(se.name);
            }
            for (IndexSymbolEntry ie : entries) {
                if (ie != null && ie.getName() != null && existingNames.add(ie.getName())) {
                    extractedSymbols.add(toSymbolEntry(docUri, ie));
                }
            }
        }

        putForAllPathKeys(fileSymbols, extractedSymbols, docUri, canon, pathKey);
        invertedIndex.indexFile(docUri, extractedSymbols);
        if (canon != null && !canon.equals(docUri)) invertedIndex.indexFile(canon, extractedSymbols);
        if (pathKey != null && !pathKey.equals(docUri) && !pathKey.equals(canon)) {
            invertedIndex.indexFile(pathKey, extractedSymbols);
        }

        if (file.exists()) {
            int segId = 0;
            if (store != null && projectRoot != null) {
                String rel = SegmentedSymbolStore.getRelativePath(new File(projectRoot), file);
                IndexCatalog.FileFingerprint fp = store.getCatalog().getFingerprint(rel);
                if (fp != null) segId = fp.segmentId;
            }
            persistentRecords.put(docUri, new FileSymbolRecord(file.lastModified(), file.length(), extractedSymbols, segId));
        }

        if (applyOverlayMapsWithoutLock(doc, file, cleanPath, pathKey, canon, extracted)) {
            rebuildInMemorySelectorLists();
        }
        int hash = doc.getText().hashCode();
        putForAllPathKeys(docExtractedHashes, hash, docUri, canon, pathKey);
    }

    boolean applyOverlayMapsWithoutLock(@NonNull TextSnapshot doc,
                                        @NonNull File file,
                                        @NonNull String cleanPath,
                                        @Nullable String pathKey,
                                        @Nullable String canon,
                                        @NonNull ExtractedFileSymbols extracted) {
        String docUri = doc.getUri();
        if (!extracted.getJsSymbols().isEmpty() || "javascript".equals(doc.getLanguageId()) || "typescript".equals(doc.getLanguageId())) {
            putForAllPathKeys(fileJsSymbols, new LinkedHashMap<>(extracted.getJsSymbols()), docUri, canon, cleanPath, pathKey);
        }
        if (!extracted.getExports().isEmpty() || "javascript".equals(doc.getLanguageId()) || "typescript".equals(doc.getLanguageId())) {
            putForAllPathKeys(jsFileExports, new ArrayList<>(extracted.getExports()), docUri, canon, cleanPath, pathKey);
        }
        if (!extracted.getJsGlobals().isEmpty() || "javascript".equals(doc.getLanguageId()) || "typescript".equals(doc.getLanguageId()) || "html".equals(doc.getLanguageId())) {
            putForAllPathKeys(fileJsGlobals, extracted.getJsGlobals(), docUri, canon, cleanPath, pathKey);
        }
        if (!extracted.getClassMembers().isEmpty() && pathKey != null) {
            fileClassMembers.put(pathKey, extracted.getClassMembers());
            classMembers.putAll(extracted.getClassMembers());
        }
        if (extracted.getExportTable() != null) {
            if (canon != null) exportTables.put(canon, extracted.getExportTable());
            exportTables.put(docUri, extracted.getExportTable());
        }
        if (extracted.getParseResult() != null) {
            if (canon != null) parseResults.put(canon, extracted.getParseResult());
            parseResults.put(docUri, extracted.getParseResult());
        }
        putForAllPathKeys(fileLiveIndexEntries, extracted.getEntries(), docUri, canon, cleanPath, pathKey);

        boolean selectorsUpdated = false;
        String lower = file.getName().toLowerCase(Locale.US);
        boolean isHtml = lower.endsWith(".html") || lower.endsWith(".htm") || "html".equals(doc.getLanguageId());
        boolean isCss = lower.endsWith(".css") || lower.endsWith(".scss") || "css".equals(doc.getLanguageId()) || "scss".equals(doc.getLanguageId());

        if (pathKey != null && (isHtml || !extracted.getHtmlClasses().isEmpty() || !extracted.getHtmlIds().isEmpty())) {
            fileHtmlClasses.put(pathKey, new HashSet<>(extracted.getHtmlClasses()));
            fileHtmlIds.put(pathKey, new HashSet<>(extracted.getHtmlIds()));
            selectorsUpdated = true;
        }
        if (pathKey != null && (isCss || isHtml || !extracted.getCssClasses().isEmpty() || !extracted.getCssIds().isEmpty() || !extracted.getCssVariables().isEmpty())) {
            fileCssClasses.put(pathKey, new HashSet<>(extracted.getCssClasses()));
            fileCssIds.put(pathKey, new HashSet<>(extracted.getCssIds()));
            fileCssVariables.put(pathKey, new HashMap<>(extracted.getCssVariables()));
            selectorsUpdated = true;
        }
        return selectorsUpdated;
    }

    void mergeIntoPrefixResults(@NonNull Map<String, IndexSymbolEntry> merged,
                                @NonNull String keyPrefix,
                                @NonNull String effectivePrefix,
                                int maxLimit,
                                @Nullable String root,
                                @Nullable String canonRoot) {
        if (merged.size() >= maxLimit) return;

        boolean isCssClassQuery = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS)
                || keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED);
        boolean isJsExportQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)
                || keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED);
        boolean isJsGlobalQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_GLOBAL);
        boolean isJsSymQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_SYMBOL);
        boolean wantsHtmlIds = keyPrefix.startsWith(SymbolKey.PREFIX_HTML_ID);
        boolean wantsCssIds = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_ID);
        boolean wantsCssVars = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_VARIABLE);

        mergeLiveIndexEntries(merged, keyPrefix, effectivePrefix, maxLimit, root, canonRoot);

        if (wantsHtmlIds) {
            mergeLiveStringSet(merged, fileHtmlIds, fileLiveIndexEntries, SymbolKey.PREFIX_HTML_ID, effectivePrefix,
                    IndexSymbolEntry.KIND_HTML_ID, "HTML ID", maxLimit, root, canonRoot);
        } else if (isCssClassQuery) {
            mergeLiveStringSet(merged, fileCssClasses, fileLiveIndexEntries, SymbolKey.PREFIX_CSS_CLASS, effectivePrefix,
                    IndexSymbolEntry.KIND_CSS_CLASS, "CSS Class", maxLimit, root, canonRoot);
            mergeLiveStringSet(merged, fileHtmlClasses, fileLiveIndexEntries, SymbolKey.PREFIX_CSS_CLASS, effectivePrefix,
                    IndexSymbolEntry.KIND_CSS_CLASS, "HTML Class", maxLimit, root, canonRoot);
        } else if (wantsCssIds) {
            mergeLiveStringSet(merged, fileCssIds, fileLiveIndexEntries, SymbolKey.PREFIX_CSS_ID, effectivePrefix,
                    IndexSymbolEntry.KIND_CSS_ID, "CSS ID", maxLimit, root, canonRoot);
        } else if (wantsCssVars) {
            for (Map.Entry<String, Map<String, String>> fileEntry : fileCssVariables.entrySet()) {
                if (merged.size() >= maxLimit) break;
                if (!belongsToProject(fileEntry.getKey(), root, canonRoot)) continue;
                Map<String, String> vars = fileEntry.getValue();
                if (vars == null) continue;
                for (Map.Entry<String, String> v : vars.entrySet()) {
                    if (merged.size() >= maxLimit) break;
                    String key = SymbolKey.cssVar(v.getKey());
                    if (key.startsWith(effectivePrefix)) {
                        String detail = (v.getValue() != null && !v.getValue().isEmpty()) ? v.getValue() : "CSS Variable";
                        merged.putIfAbsent(key, new IndexSymbolEntry(
                                key, v.getKey(), IndexSymbolEntry.KIND_CSS_VARIABLE,
                                IndexSymbolEntry.FLAG_NONE, 0, 1, detail));
                    }
                }
            }
        } else if (isJsGlobalQuery) {
            mergeJsGlobalsForQuery(merged, keyPrefix, maxLimit, root, canonRoot);
        } else if (isJsSymQuery) {
            mergeJsSymForQuery(merged, keyPrefix, maxLimit, root, canonRoot);
        } else if (isJsExportQuery) {
            mergeJsExportsForQuery(merged, keyPrefix, maxLimit, root, canonRoot);
        }
    }

    private void mergeJsGlobalsForQuery(Map<String, IndexSymbolEntry> merged, String keyPrefix,
                                        int maxLimit, @Nullable String root, @Nullable String canonRoot) {
        String afterGlb = keyPrefix.substring(SymbolKey.PREFIX_JS_GLOBAL.length());
        int hashIdx = afterGlb.indexOf('#');
        String targetRel = hashIdx >= 0 ? afterGlb.substring(0, hashIdx) : null;
        String symPrefix = hashIdx >= 0 ? afterGlb.substring(hashIdx + 1).toLowerCase(Locale.ROOT) : "";
        String relPrefix = hashIdx >= 0 ? null : afterGlb;

        for (Map.Entry<String, List<IndexSymbolEntry>> fileEntry : fileJsGlobals.entrySet()) {
            if (merged.size() >= maxLimit) break;
            String filePath = fileEntry.getKey();
            if (!belongsToProject(filePath, root, canonRoot)) continue;
            List<IndexSymbolEntry> globals = fileEntry.getValue();
            if (globals == null) continue;
            String relOverride = (root != null && !root.isEmpty())
                    ? SegmentedSymbolStore.getRelativePath(new File(root), new File(filePath)).replace('\\', '/') : "";
            if (targetRel != null && !relOverride.equals(targetRel)) continue;
            if (relPrefix != null && !relPrefix.isEmpty() && !relOverride.startsWith(relPrefix)) continue;

            for (IndexSymbolEntry entry : globals) {
                if (merged.size() >= maxLimit) break;
                if (!symPrefix.isEmpty() && !entry.getName().toLowerCase(Locale.ROOT).startsWith(symPrefix)) continue;
                String key = !relOverride.isEmpty() ? SymbolKey.jsGlobal(relOverride, entry.getName()) : entry.getKey();
                merged.putIfAbsent(key, key.equals(entry.getKey()) ? entry : new IndexSymbolEntry(
                        key, entry.getName(), entry.getKind(), entry.getFlags(),
                        entry.getFileId(), entry.getLine(), entry.getDetail(), entry.getDocSummary()));
            }
        }
    }

    private void mergeJsSymForQuery(Map<String, IndexSymbolEntry> merged, String keyPrefix,
                                    int maxLimit, @Nullable String root, @Nullable String canonRoot) {
        String afterSym = keyPrefix.substring(SymbolKey.PREFIX_JS_SYMBOL.length());
        int hashIdx = afterSym.indexOf('#');
        String symFilter = (hashIdx >= 0 ? afterSym.substring(0, hashIdx) : afterSym).toLowerCase(Locale.ROOT);
        String pathPrefix = hashIdx >= 0 ? afterSym.substring(hashIdx + 1) : "";

        for (Map.Entry<String, List<CompletionItem>> fileEntry : jsFileExports.entrySet()) {
            if (merged.size() >= maxLimit) break;
            String filePath = fileEntry.getKey();
            if (!belongsToProject(filePath, root, canonRoot)) continue;
            List<CompletionItem> exports = fileEntry.getValue();
            if (exports == null) continue;
            String relOverride = relForPath(filePath, root);
            if (!pathPrefix.isEmpty() && !relOverride.startsWith(pathPrefix)) continue;

            for (CompletionItem item : exports) {
                if (merged.size() >= maxLimit) break;
                String name = item.getEffectiveInsertText();
                if (name == null || name.isEmpty()) continue;
                String lowerName = name.toLowerCase(Locale.ROOT);
                if (hashIdx >= 0 ? !lowerName.equals(symFilter) : (!symFilter.isEmpty() && !lowerName.startsWith(symFilter))) continue;
                String key = SymbolKey.jsSymbolGlobalLookup(name, relOverride);
                merged.putIfAbsent(key, new IndexSymbolEntry(
                        key, name, IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED,
                        0, 1, item.getDetail()));
            }
        }

        for (Map.Entry<String, List<IndexSymbolEntry>> fileEntry : fileJsGlobals.entrySet()) {
            if (merged.size() >= maxLimit) break;
            String filePath = fileEntry.getKey();
            if (!belongsToProject(filePath, root, canonRoot)) continue;
            List<IndexSymbolEntry> globals = fileEntry.getValue();
            if (globals == null) continue;
            String relOverride = relForPath(filePath, root);
            if (!pathPrefix.isEmpty() && !relOverride.startsWith(pathPrefix)) continue;

            for (IndexSymbolEntry entry : globals) {
                if (merged.size() >= maxLimit) break;
                String lowerName = entry.getName().toLowerCase(Locale.ROOT);
                if (hashIdx >= 0 ? !lowerName.equals(symFilter) : (!symFilter.isEmpty() && !lowerName.startsWith(symFilter))) continue;
                String key = SymbolKey.jsSymbolGlobalLookup(entry.getName(), relOverride);
                merged.putIfAbsent(key, new IndexSymbolEntry(
                        key, entry.getName(), entry.getKind(), entry.getFlags(),
                        entry.getFileId(), entry.getLine(), entry.getDetail(), entry.getDocSummary()));
            }
        }
    }

    private void mergeJsExportsForQuery(Map<String, IndexSymbolEntry> merged, String keyPrefix,
                                        int maxLimit, @Nullable String root, @Nullable String canonRoot) {
        boolean scopedPrefix = keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED);
        String afterPrefix = scopedPrefix
                ? keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT_SCOPED.length())
                : keyPrefix.substring(SymbolKey.PREFIX_JS_EXPORT.length());
        int hashIdx = afterPrefix.indexOf('#');

        for (Map.Entry<String, List<CompletionItem>> fileEntry : jsFileExports.entrySet()) {
            if (merged.size() >= maxLimit) break;
            String filePath = fileEntry.getKey();
            if (!belongsToProject(filePath, root, canonRoot)) continue;
            List<CompletionItem> exports = fileEntry.getValue();
            if (exports == null) continue;
            String relOverride = relForPath(filePath, root);

            if (!scopedPrefix) {
                if (hashIdx >= 0 && !relOverride.equals(afterPrefix.substring(0, hashIdx))) continue;
                if (hashIdx < 0 && !afterPrefix.isEmpty() && !relOverride.startsWith(afterPrefix)) continue;
            } else if (hashIdx >= 0) {
                String pathPrefix = afterPrefix.substring(hashIdx + 1);
                if (!pathPrefix.isEmpty() && !relOverride.startsWith(pathPrefix)) continue;
            }

            for (CompletionItem item : exports) {
                if (merged.size() >= maxLimit) break;
                String name = item.getEffectiveInsertText();
                if (name == null || name.isEmpty()) continue;
                String lowerName = name.toLowerCase(Locale.ROOT);
                if (!scopedPrefix) {
                    if (hashIdx >= 0) {
                        String symPrefix = afterPrefix.substring(hashIdx + 1).toLowerCase(Locale.ROOT);
                        if (!symPrefix.isEmpty() && !lowerName.startsWith(symPrefix)) continue;
                    }
                } else if (hashIdx >= 0) {
                    if (!lowerName.equals(afterPrefix.substring(0, hashIdx).toLowerCase(Locale.ROOT))) continue;
                } else if (!afterPrefix.isEmpty() && !lowerName.startsWith(afterPrefix.toLowerCase(Locale.ROOT))) {
                    continue;
                }

                String key = scopedPrefix ? SymbolKey.jsExportScoped(name, relOverride) : SymbolKey.jsExport(relOverride, name);
                merged.putIfAbsent(key, new IndexSymbolEntry(
                        key, name, IndexSymbolEntry.KIND_JS_EXPORT, IndexSymbolEntry.FLAG_EXPORTED,
                        0, 1, item.getDetail()));
            }
        }
    }

    private void mergeLiveIndexEntries(Map<String, IndexSymbolEntry> merged, String keyPrefix,
                                       String effectivePrefix, int maxLimit, @Nullable String root, @Nullable String canonRoot) {
        if (merged.size() >= maxLimit || fileLiveIndexEntries.isEmpty()) return;
        boolean wantsHtmlIds = keyPrefix.startsWith(SymbolKey.PREFIX_HTML_ID);
        boolean isCssClassQuery = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS)
                || keyPrefix.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED);
        boolean wantsCssIds = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_ID);
        boolean wantsCssVars = keyPrefix.startsWith(SymbolKey.PREFIX_CSS_VARIABLE);
        boolean isJsGlobalQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_GLOBAL);
        boolean isJsSymQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_SYMBOL);
        boolean isJsExportQuery = keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)
                || keyPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED);

        Set<String> visitedFiles = new HashSet<>();
        for (Map.Entry<String, List<IndexSymbolEntry>> fileEntry : fileLiveIndexEntries.entrySet()) {
            if (merged.size() >= maxLimit) break;
            String fileKey = fileEntry.getKey();
            if (!belongsToProject(fileKey, root, canonRoot)) continue;
            String canon = canonicalizeFilePath(new File(stripFileScheme(fileKey)));
            if (canon != null && !visitedFiles.add(canon)) continue;
            List<IndexSymbolEntry> entries = fileEntry.getValue();
            if (entries == null || entries.isEmpty()) continue;

            for (IndexSymbolEntry entry : entries) {
                if (merged.size() >= maxLimit) break;
                if (entry == null || entry.getKey() == null) continue;
                String key = entry.getKey();
                if (wantsHtmlIds) {
                    if (entry.getKind() == IndexSymbolEntry.KIND_HTML_ID || key.startsWith(SymbolKey.PREFIX_HTML_ID)) {
                        String filter = keyPrefix.length() > SymbolKey.PREFIX_HTML_ID.length()
                                ? keyPrefix.substring(SymbolKey.PREFIX_HTML_ID.length()).toLowerCase(Locale.ROOT) : "";
                        if (filter.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(filter)) {
                            merged.putIfAbsent(key, entry);
                        }
                    }
                } else if (isCssClassQuery) {
                    if (entry.getKind() == IndexSymbolEntry.KIND_CSS_CLASS
                            || key.startsWith(SymbolKey.PREFIX_CSS_CLASS)
                            || key.startsWith(SymbolKey.PREFIX_CSS_CLASS_SCOPED)) {
                        String filter = effectivePrefix.length() > SymbolKey.PREFIX_CSS_CLASS.length()
                                ? effectivePrefix.substring(SymbolKey.PREFIX_CSS_CLASS.length()).toLowerCase(Locale.ROOT) : "";
                        if (filter.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(filter)) {
                            merged.putIfAbsent(key, entry);
                            merged.putIfAbsent(SymbolKey.cssClass(entry.getName()), entry);
                            merged.putIfAbsent(SymbolKey.PREFIX_CSS_CLASS_SCOPED + entry.getName().toLowerCase(Locale.ROOT), entry);
                        }
                    }
                } else if (wantsCssIds) {
                    if (entry.getKind() == IndexSymbolEntry.KIND_CSS_ID || key.startsWith(SymbolKey.PREFIX_CSS_ID)) {
                        String filter = keyPrefix.length() > SymbolKey.PREFIX_CSS_ID.length()
                                ? keyPrefix.substring(SymbolKey.PREFIX_CSS_ID.length()).toLowerCase(Locale.ROOT) : "";
                        if (filter.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(filter)) {
                            merged.putIfAbsent(key, entry);
                        }
                    }
                } else if (wantsCssVars) {
                    if ((entry.getKind() == IndexSymbolEntry.KIND_CSS_VARIABLE || key.startsWith(SymbolKey.PREFIX_CSS_VARIABLE))
                            && key.startsWith(effectivePrefix)) {
                        merged.putIfAbsent(key, entry);
                    }
                } else if (isJsGlobalQuery || isJsSymQuery || isJsExportQuery) {
                    if (matchesBroadenedQueryFilter(keyPrefix, entry)) {
                        merged.putIfAbsent(key, entry);
                    }
                } else if (key.startsWith(keyPrefix)) {
                    merged.putIfAbsent(key, entry);
                }
            }
        }
    }

    private static void mergeLiveStringSet(Map<String, IndexSymbolEntry> merged, Map<String, Set<String>> perFileMap,
                                           Map<String, List<IndexSymbolEntry>> liveEntriesByFile,
                                           String keyPrefix, String effectivePrefix, byte kind, String detail,
                                           int maxLimit, @Nullable String root, @Nullable String canonRoot) {
        if (merged.size() >= maxLimit || perFileMap.isEmpty()) return;
        String filter = effectivePrefix.substring(keyPrefix.length());
        for (Map.Entry<String, Set<String>> entry : perFileMap.entrySet()) {
            if (merged.size() >= maxLimit) break;
            if (liveEntriesByFile.containsKey(entry.getKey())) continue;
            if (!belongsToProject(entry.getKey(), root, canonRoot)) continue;
            Set<String> names = entry.getValue();
            if (names == null || names.isEmpty()) continue;
            for (String name : names) {
                if (merged.size() >= maxLimit) break;
                if (name == null || name.isEmpty()) continue;
                if (!filter.isEmpty() && !name.startsWith(filter)) continue;
                String fullKey = keyPrefix + name;
                merged.putIfAbsent(fullKey, new IndexSymbolEntry(
                        fullKey, name, kind, IndexSymbolEntry.FLAG_NONE, 0, 1, detail));
            }
        }
    }

    static boolean matchesBroadenedQueryFilter(@NonNull String requestedPrefix, @NonNull IndexSymbolEntry entry) {
        String key = entry.getKey();
        if (key == null) return false;
        if (requestedPrefix.startsWith(SymbolKey.PREFIX_JS_GLOBAL)) {
            if (entry.getKind() != IndexSymbolEntry.KIND_JS_GLOBAL) return false;
            return matchPathAndSymFilter(key, entry, requestedPrefix, SymbolKey.PREFIX_JS_GLOBAL);
        }
        if (requestedPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT)) {
            if (entry.getKind() != IndexSymbolEntry.KIND_JS_EXPORT) return false;
            return matchPathAndSymFilter(key, entry, requestedPrefix, SymbolKey.PREFIX_JS_EXPORT);
        }
        if (requestedPrefix.startsWith(SymbolKey.PREFIX_JS_EXPORT_SCOPED)) {
            if (entry.getKind() != IndexSymbolEntry.KIND_JS_EXPORT) return false;
            if (key.startsWith(requestedPrefix)) return true;
            String afterScoped = requestedPrefix.substring(SymbolKey.PREFIX_JS_EXPORT_SCOPED.length());
            if (afterScoped.isEmpty()) return true;
            int hashIdx = afterScoped.indexOf('#');
            String lowerName = entry.getName().toLowerCase(Locale.ROOT);
            if (hashIdx >= 0) {
                return lowerName.equals(afterScoped.substring(0, hashIdx).toLowerCase(Locale.ROOT))
                        && SymbolKey.extractPath(key).startsWith(afterScoped.substring(hashIdx + 1));
            }
            return lowerName.startsWith(afterScoped.toLowerCase(Locale.ROOT));
        }
        return true;
    }

    private static boolean matchPathAndSymFilter(String key, IndexSymbolEntry entry, String requestedPrefix, String prefixConst) {
        if (key.startsWith(requestedPrefix)) return true;
        String after = requestedPrefix.substring(prefixConst.length());
        if (after.isEmpty()) return true;
        String entryPath = SymbolKey.extractPath(key);
        int hashIdx = after.indexOf('#');
        if (hashIdx >= 0) {
            String targetRel = after.substring(0, hashIdx);
            String symPrefix = after.substring(hashIdx + 1).toLowerCase(Locale.ROOT);
            return targetRel.equals(entryPath)
                    && (symPrefix.isEmpty() || entry.getName().toLowerCase(Locale.ROOT).startsWith(symPrefix));
        }
        return entryPath.startsWith(after);
    }

    boolean hasLiveModifiedDocument(@Nullable File file) {
        if (file == null) return false;
        TextSnapshot doc = documents.get(file.getAbsolutePath());
        if (doc == null) {
            String canon = canonicalizeFilePath(file);
            if (canon != null) doc = documents.get(canon);
        }
        return doc != null && doc.getVersion() > 0;
    }

    void rebuildInMemorySelectorLists() {
        this.cssClassItems = buildItemListFromSets(fileCssClasses, "css.class", CompletionItem.Type.CSS_VALUE);
        this.cssIdItems = buildItemListFromSets(fileCssIds, "css.id", CompletionItem.Type.CSS_VALUE);
        this.htmlIdItems = buildItemListFromSets(fileHtmlIds, "html.id", CompletionItem.Type.VALUE);
        this.htmlClassItems = buildItemListFromSets(fileHtmlClasses, "html.class", CompletionItem.Type.VALUE);

        Map<String, String> allCssVars = new LinkedHashMap<>();
        for (Map<String, String> map : fileCssVariables.values()) {
            if (map != null) allCssVars.putAll(map);
        }
        List<CompletionItem> newVars = new ArrayList<>(allCssVars.size());
        for (Map.Entry<String, String> v : allCssVars.entrySet()) {
            String val = v.getValue();
            CompletionItem varItem = new CompletionItem(v.getKey(), v.getKey(),
                    (val != null && !val.isEmpty()) ? val : "var", CompletionItem.Type.CSS_PROPERTY, 0);
            if (val != null && !val.isEmpty()) {
                Integer parsed = com.cocode.vcode.ide.utils.ColorParser.parse(val);
                if (parsed != null) {
                    varItem.setCustomColor(parsed);
                }
                CompletionPresentationNormalizer.applyOrigin(varItem, null, val);
            } else {
                CompletionPresentationNormalizer.applyKind(varItem, "css.customProperty");
            }
            newVars.add(varItem);
        }
        this.cssVariableItems = Collections.unmodifiableList(newVars);
    }

    private static List<CompletionItem> buildItemListFromSets(Map<String, Set<String>> source,
                                                            String kindKey,
                                                            CompletionItem.Type type) {
        Set<String> all = new LinkedHashSet<>();
        for (Set<String> set : source.values()) {
            if (set != null) all.addAll(set);
        }
        List<CompletionItem> items = new ArrayList<>(all.size());
        for (String name : all) {
            items.add(CompletionPresentationNormalizer.applyKind(
                    new CompletionItem(name, name, "", type, 0), kindKey));
        }
        return Collections.unmodifiableList(items);
    }

    void rebuildClassMembersAggregate() {
        classMembers.clear();
        for (Map<String, List<CompletionItem>> fc : fileClassMembers.values()) {
            if (fc != null) classMembers.putAll(fc);
        }
    }

    void applySegmentLoadedData(@NonNull List<String> trackedFiles,
                                @NonNull Map<String, List<CompletionItem>> exportsMap,
                                @NonNull Map<String, List<CompletionItem>> classMembersMap,
                                @NonNull Set<String> cssClasses,
                                @NonNull Set<String> cssIds,
                                @NonNull Set<String> htmlIds,
                                @NonNull Set<String> htmlClasses,
                                @NonNull List<IndexSymbolEntry> allSegmentEntries,
                                @Nullable String projectRoot,
                                @NonNull IndexCatalog catalog) {
        this.cssClassItems = buildItems(cssClasses, "css.class", CompletionItem.Type.CSS_VALUE);
        this.cssIdItems = buildItems(cssIds, "css.id", CompletionItem.Type.CSS_VALUE);
        this.htmlIdItems = buildItems(htmlIds, "html.id", CompletionItem.Type.VALUE);
        this.htmlClassItems = buildItems(htmlClasses, "html.class", CompletionItem.Type.VALUE);

        jsFileExports.clear();
        jsFileExports.putAll(exportsMap);
        classMembers.clear();
        classMembers.putAll(classMembersMap);

        if (projectRoot != null) {
            for (String rel : trackedFiles) {
                File f = new File(projectRoot, rel);
                if (catalog.getFingerprint(rel) == null) catalog.getOrAssignFileId(rel);
                invertedIndex.getOrCreateFileId(f.getAbsolutePath());
            }
            for (IndexSymbolEntry e : allSegmentEntries) {
                invertedIndex.indexSymbol(e.getName(), e.getFileId(), (e.getLine() << 16), e.getKind());
            }
        }
    }

    private static List<CompletionItem> buildItems(Set<String> names, String kindKey, CompletionItem.Type type) {
        List<CompletionItem> list = new ArrayList<>(names.size());
        for (String n : names) {
            list.add(CompletionPresentationNormalizer.applyKind(new CompletionItem(n, n, "", type, 0), kindKey));
        }
        return Collections.unmodifiableList(list);
    }

    void markDocumentHashesStale(@Nullable String uri, @Nullable String canon) {
        String clean = stripFileScheme(uri);
        String fileCanon = (clean != null && !clean.isEmpty()) ? canonicalizeFilePath(new File(clean)) : null;
        if (uri != null) docExtractedHashes.remove(uri);
        if (canon != null) docExtractedHashes.remove(canon);
        if (clean != null) docExtractedHashes.remove(clean);
        if (fileCanon != null) docExtractedHashes.remove(fileCanon);
    }

    /**
     * Clears extracted symbol/selector/export caches for {@code absPath} while keeping any live open
     * editor buffer in {@code documents} intact so subsequent queries re-extract from the buffer.
     */
    void invalidateDerivedCachesForPath(@NonNull String uri, @NonNull String cleanUri, @NonNull String absPath,
                                        @Nullable String canonPath, @Nullable String canonUri) {
        invertedIndex.removeFile(uri);
        invertedIndex.removeFile(cleanUri);
        invertedIndex.removeFile(absPath);
        if (canonPath != null) invertedIndex.removeFile(canonPath);
        if (canonUri != null) invertedIndex.removeFile(canonUri);

        removeAllKeys(fileSymbols, uri, cleanUri, absPath, canonPath, canonUri);
        removeAllKeys(persistentRecords, uri, cleanUri, absPath, canonPath, canonUri);
        removeAllKeys(parseResults, absPath, canonPath, canonUri);
        removeAllKeys(exportTables, absPath, canonPath, canonUri);

        removeAllKeys(jsFileExports, absPath, canonPath);
        removeAllKeys(fileClassMembers, absPath, canonPath);
        removeAllKeys(fileCssClasses, absPath, canonPath);
        removeAllKeys(fileCssIds, absPath, canonPath);
        removeAllKeys(fileHtmlClasses, absPath, canonPath);
        removeAllKeys(fileHtmlIds, absPath, canonPath);
        removeAllKeys(fileCssVariables, absPath, canonPath);
        removeAllKeys(fileJsSymbols, absPath, canonPath);
        removeAllKeys(fileJsGlobals, absPath, canonPath);
        removeAllKeys(fileLiveIndexEntries, absPath, canonPath);
        removeAllKeys(docExtractedHashes, absPath, canonPath);

        rebuildClassMembersAggregate();
        rebuildInMemorySelectorLists();
    }

    void removeFileKeys(@NonNull String uri, @NonNull String cleanUri, @NonNull String absPath,
                        @Nullable String canonPath, @Nullable String canonUri) {
        removeAllKeys(documents, uri, cleanUri, absPath, canonPath, canonUri);
        invalidateDerivedCachesForPath(uri, cleanUri, absPath, canonPath, canonUri);
    }

    void removeDirectoryKeys(@NonNull String dirPath, @Nullable String dirCanon, @NonNull String dirUriPrefix) {
        invertedIndex.removeDirectory(dirPath);
        if (dirCanon != null && !dirCanon.equals(dirPath)) {
            invertedIndex.removeDirectory(dirCanon);
        }
        purgeMapDirectoryEntries(documents, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileSymbols, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(persistentRecords, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(parseResults, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(exportTables, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileClassMembers, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileCssClasses, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileCssIds, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileHtmlClasses, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileHtmlIds, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileCssVariables, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileJsSymbols, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileJsGlobals, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(fileLiveIndexEntries, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(docExtractedHashes, dirPath, dirCanon, dirUriPrefix);
        purgeMapDirectoryEntries(jsFileExports, dirPath, dirCanon, dirUriPrefix);
    }

    void clearInMemoryMaps() {
        classMembers.clear();
        fileClassMembers.clear();
        fileCssClasses.clear();
        fileCssIds.clear();
        fileHtmlClasses.clear();
        fileHtmlIds.clear();
        fileCssVariables.clear();
        fileJsSymbols.clear();
        fileJsGlobals.clear();
        fileLiveIndexEntries.clear();
        docExtractedHashes.clear();
        cssClassItems = Collections.emptyList();
        cssIdItems = Collections.emptyList();
        htmlIdItems = Collections.emptyList();
        htmlClassItems = Collections.emptyList();
        cssVariableItems = Collections.emptyList();
        jsFileExports.clear();
    }

    void clearAll() {
        documents.clear();
        fileSymbols.clear();
        parseResults.clear();
        exportTables.clear();
        persistentRecords.clear();
        invertedIndex.clear();
        clearInMemoryMaps();
    }

    @Nullable
    String readFileText(@Nullable File file) {
        if (file == null) return null;
        String queryPath = canonicalizeFilePath(file);
        TextSnapshot doc = queryPath != null ? documents.get(queryPath) : null;
        if (doc == null) doc = documents.get(file.getAbsolutePath());
        if (doc != null) return doc.getText();

        IVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        VirtualFile vf = vfs.findFile(file.getAbsolutePath());
        if (vf != null) {
            CharSequence text = vfs.readText(vf);
            if (text != null && text.length() > 0) return text.toString();
        }
        try {
            if (file.length() > 1024 * 1024) return "";
            return PlatformFileOps.readFile(file);
        } catch (Exception e) {
            return null;
        }
    }

    static SymbolEntry toSymbolEntry(@NonNull String docUri, @NonNull IndexSymbolEntry ie) {
        int line = Math.max(0, ie.getLine() - 1);
        LspPosition pos = new LspPosition(line, 0);
        LspRange range = new LspRange(pos, new LspPosition(line, ie.getName().length()));
        int symKind = SymbolEntry.KIND_VARIABLE;
        if (ie.getKind() == IndexSymbolEntry.KIND_HTML_ID) symKind = SymbolEntry.KIND_HTML_ID;
        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_CLASS) symKind = SymbolEntry.KIND_CSS_CLASS;
        else if (ie.getKind() == IndexSymbolEntry.KIND_CSS_ID) symKind = SymbolEntry.KIND_CSS_ID;
        else if (ie.getKind() == IndexSymbolEntry.KIND_JS_EXPORT) symKind = SymbolEntry.KIND_FUNCTION;
        return new SymbolEntry(ie.getName(), docUri, range, symKind, ie.getDetail());
    }

    void remapOnPathRenamed(@NonNull String oldAbs, @NonNull String newAbs,
                            @NonNull String oldCanon, @NonNull String newCanon,
                            @Nullable String projectRoot,
                            @NonNull DocumentStore docStore) {
        LiveOverlayPathHelper.remapOnPathRenamed(this, oldAbs, newAbs, oldCanon, newCanon, projectRoot, docStore);
    }

    static <V> void remapEntries(Map<String, V> map, String oldAbs, String newAbs, String oldCanon, String newCanon) {
        LiveOverlayPathHelper.remapEntries(map, oldAbs, newAbs, oldCanon, newCanon);
    }

    @Nullable
    static String remapKey(@Nullable String key, String oldAbs, String newAbs, String oldCanon, String newCanon) {
        return LiveOverlayPathHelper.remapKey(key, oldAbs, newAbs, oldCanon, newCanon);
    }

    private static void removeAllKeys(Map<String, ?> map, String... keys) {
        LiveOverlayPathHelper.removeAllKeys(map, keys);
    }

    static <V> void putForAllPathKeys(Map<String, V> map, V value, String... keys) {
        LiveOverlayPathHelper.putForAllPathKeys(map, value, keys);
    }

    static <V> void purgeMapDirectoryEntries(Map<String, V> map, String dirPath, @Nullable String dirCanon, @Nullable String dirUriPrefix) {
        LiveOverlayPathHelper.purgeMapDirectoryEntries(map, dirPath, dirCanon, dirUriPrefix);
    }

    static String relForPath(@NonNull String filePath, @Nullable String root) {
        return LiveOverlayPathHelper.relForPath(filePath, root);
    }

    @Nullable
    static String canonicalize(@Nullable String uri) {
        return LiveOverlayPathHelper.canonicalize(uri);
    }

    @Nullable
    static String canonicalizeFilePath(@Nullable File file) {
        return LiveOverlayPathHelper.canonicalizeFilePath(file);
    }

    @Nullable
    static String normalizeCanonicalRoot(@Nullable String root) {
        return LiveOverlayPathHelper.normalizeCanonicalRoot(root);
    }

    static String stripFileScheme(@Nullable String uri) {
        return LiveOverlayPathHelper.stripFileScheme(uri);
    }

    static boolean belongsToProject(@Nullable String pathKey, @Nullable String root, @Nullable String canonRoot) {
        return LiveOverlayPathHelper.belongsToProject(pathKey, root, canonRoot);
    }
}
