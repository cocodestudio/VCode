package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.ExportTableSnapshot;
import com.cocode.vcode.ide.core.lsp.index.FileExports;
import com.cocode.vcode.ide.core.lsp.index.FileImports;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable per-file symbol bundle produced by {@link SymbolIndexExtractor}.
 * Shared between live open-buffer swaps and on-disk segment persistence so both
 * index paths stay identical without double parsing.
 */
public final class ExtractedFileSymbols {

    public static final ExtractedFileSymbols EMPTY = new Builder().build();

    private final List<IndexSymbolEntry> entries;
    private final List<SymbolEntry> symbolEntries;
    @Nullable
    private final ExportTableSnapshot exportTable;
    @Nullable
    private final IndexedParseState parseResult;
    private final List<CompletionItem> exports;
    private final List<IndexSymbolEntry> jsGlobals;
    private final Map<String, CompletionItem> jsSymbols;
    private final Map<String, List<CompletionItem>> classMembers;
    private final Set<String> htmlIds;
    private final Set<String> htmlClasses;
    private final Set<String> cssClasses;
    private final Set<String> cssIds;
    private final Map<String, String> cssVariables;
    @Nullable
    private final FileExports crossFileExports;
    @Nullable
    private final FileImports crossFileImports;

    private ExtractedFileSymbols(Builder builder) {
        this.entries = freezeList(builder.entries);
        this.symbolEntries = freezeList(builder.symbolEntries);
        this.exportTable = builder.exportTable;
        this.parseResult = builder.parseResult;
        this.exports = freezeList(builder.exports);
        this.jsGlobals = freezeList(builder.jsGlobals);
        this.jsSymbols = freezeMap(builder.jsSymbols);
        this.classMembers = freezeClassMembers(builder.classMembers);
        this.htmlIds = freezeSet(builder.htmlIds);
        this.htmlClasses = freezeSet(builder.htmlClasses);
        this.cssClasses = freezeSet(builder.cssClasses);
        this.cssIds = freezeSet(builder.cssIds);
        this.cssVariables = freezeMap(builder.cssVariables);
        this.crossFileExports = builder.crossFileExports;
        this.crossFileImports = builder.crossFileImports;
    }

    @NonNull
    public List<IndexSymbolEntry> getEntries() {
        return entries;
    }

    @NonNull
    public List<IndexSymbolEntry> entriesWithFileId(int fileId) {
        if (entries.isEmpty() || fileId <= 0) {
            return entries;
        }
        List<IndexSymbolEntry> rebound = new ArrayList<>(entries.size());
        for (IndexSymbolEntry e : entries) {
            if (e == null) continue;
            if (e.getFileId() == fileId) {
                rebound.add(e);
            } else {
                rebound.add(new IndexSymbolEntry(
                        e.getKey(), e.getName(), e.getKind(), e.getFlags(),
                        fileId, e.getLine(), e.getDetail(), e.getDocSummary()));
            }
        }
        return Collections.unmodifiableList(rebound);
    }

    @NonNull
    public List<SymbolEntry> getSymbolEntries() {
        return symbolEntries;
    }

    @Nullable
    public ExportTableSnapshot getExportTable() {
        return exportTable;
    }

    @Nullable
    public IndexedParseState getParseResult() {
        return parseResult;
    }

    @NonNull
    public List<CompletionItem> getExports() {
        return exports;
    }

    @NonNull
    public List<IndexSymbolEntry> getJsGlobals() {
        return jsGlobals;
    }

    @NonNull
    public Map<String, CompletionItem> getJsSymbols() {
        return jsSymbols;
    }

    @NonNull
    public Map<String, List<CompletionItem>> getClassMembers() {
        return classMembers;
    }

    @NonNull
    public Set<String> getHtmlIds() {
        return htmlIds;
    }

    @NonNull
    public Set<String> getHtmlClasses() {
        return htmlClasses;
    }

    @NonNull
    public Set<String> getCssClasses() {
        return cssClasses;
    }

    @NonNull
    public Set<String> getCssIds() {
        return cssIds;
    }

    @NonNull
    public Map<String, String> getCssVariables() {
        return cssVariables;
    }

    @Nullable
    public FileExports getCrossFileExports() {
        return crossFileExports;
    }

    @Nullable
    public FileImports getCrossFileImports() {
        return crossFileImports;
    }

    private static <T> List<T> freezeList(List<T> src) {
        if (src == null || src.isEmpty()) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(src));
    }

    private static <T> Set<T> freezeSet(Set<T> src) {
        if (src == null || src.isEmpty()) return Collections.emptySet();
        return Collections.unmodifiableSet(new HashSet<>(src));
    }

    private static <K, V> Map<K, V> freezeMap(Map<K, V> src) {
        if (src == null || src.isEmpty()) return Collections.emptyMap();
        return Collections.unmodifiableMap(new LinkedHashMap<>(src));
    }

    private static Map<String, List<CompletionItem>> freezeClassMembers(Map<String, List<CompletionItem>> src) {
        if (src == null || src.isEmpty()) return Collections.emptyMap();
        Map<String, List<CompletionItem>> copy = new HashMap<>(src.size());
        for (Map.Entry<String, List<CompletionItem>> e : src.entrySet()) {
            copy.put(e.getKey(), freezeList(e.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    public static final class Builder {
        private List<IndexSymbolEntry> entries = Collections.emptyList();
        private List<SymbolEntry> symbolEntries = Collections.emptyList();
        @Nullable
        private ExportTableSnapshot exportTable;
        @Nullable
        private IndexedParseState parseResult;
        private List<CompletionItem> exports = Collections.emptyList();
        private List<IndexSymbolEntry> jsGlobals = Collections.emptyList();
        private Map<String, CompletionItem> jsSymbols = Collections.emptyMap();
        private Map<String, List<CompletionItem>> classMembers = Collections.emptyMap();
        private Set<String> htmlIds = Collections.emptySet();
        private Set<String> htmlClasses = Collections.emptySet();
        private Set<String> cssClasses = Collections.emptySet();
        private Set<String> cssIds = Collections.emptySet();
        private Map<String, String> cssVariables = Collections.emptyMap();
        @Nullable
        private FileExports crossFileExports;
        @Nullable
        private FileImports crossFileImports;

        public Builder entries(@NonNull List<IndexSymbolEntry> entries) {
            this.entries = entries;
            return this;
        }

        public Builder symbolEntries(@NonNull List<SymbolEntry> symbolEntries) {
            this.symbolEntries = symbolEntries;
            return this;
        }

        public Builder exportTable(@Nullable ExportTableSnapshot exportTable) {
            this.exportTable = exportTable;
            return this;
        }

        public Builder parseResult(@Nullable IndexedParseState parseResult) {
            this.parseResult = parseResult;
            return this;
        }

        public Builder exports(@NonNull List<CompletionItem> exports) {
            this.exports = exports;
            return this;
        }

        public Builder jsGlobals(@NonNull List<IndexSymbolEntry> jsGlobals) {
            this.jsGlobals = jsGlobals;
            return this;
        }

        public Builder jsSymbols(@NonNull Map<String, CompletionItem> jsSymbols) {
            this.jsSymbols = jsSymbols;
            return this;
        }

        public Builder classMembers(@NonNull Map<String, List<CompletionItem>> classMembers) {
            this.classMembers = classMembers;
            return this;
        }

        public Builder htmlIds(@NonNull Set<String> htmlIds) {
            this.htmlIds = htmlIds;
            return this;
        }

        public Builder htmlClasses(@NonNull Set<String> htmlClasses) {
            this.htmlClasses = htmlClasses;
            return this;
        }

        public Builder cssClasses(@NonNull Set<String> cssClasses) {
            this.cssClasses = cssClasses;
            return this;
        }

        public Builder cssIds(@NonNull Set<String> cssIds) {
            this.cssIds = cssIds;
            return this;
        }

        public Builder cssVariables(@NonNull Map<String, String> cssVariables) {
            this.cssVariables = cssVariables;
            return this;
        }

        public Builder crossFileExports(@Nullable FileExports crossFileExports) {
            this.crossFileExports = crossFileExports;
            return this;
        }

        public Builder crossFileImports(@Nullable FileImports crossFileImports) {
            this.crossFileImports = crossFileImports;
            return this;
        }

        @NonNull
        public ExtractedFileSymbols build() {
            return new ExtractedFileSymbols(this);
        }
    }
}
