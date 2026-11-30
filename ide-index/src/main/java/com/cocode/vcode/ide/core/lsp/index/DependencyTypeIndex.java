package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.SymbolScope;
import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages dependency exports/members (depth-4 {@code .d.ts} &amp; JS fallback resolution via
 * {@link TypeDefinitionIndexer}), {@link SymbolScope}-partitioned symbols, and cold-start
 * {@code .vcode/cache/deps_symbols.idx} loading alongside {@link PackageManifestCache}.
 */
public final class DependencyTypeIndex {

    private final ConcurrentHashMap<String, List<CompletionItem>> dependencyExports = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<CompletionItem>> dependencyMembers = new ConcurrentHashMap<>();
    private final Map<SymbolScope, Map<String, List<CompletionItem>>> scopedSymbols = new ConcurrentHashMap<>();

    public DependencyTypeIndex() {
        for (SymbolScope scope : SymbolScope.values()) {
            scopedSymbols.put(scope, new ConcurrentHashMap<>());
        }
    }

    public void registerDependencySymbols(@Nullable String packageName,
                                          @Nullable List<CompletionItem> members,
                                          @Nullable List<CompletionItem> exports,
                                          @NonNull Map<String, List<CompletionItem>> sharedClassMembers) {
        if (packageName == null || packageName.isEmpty()) return;
        if (members != null && !members.isEmpty()) {
            sharedClassMembers.put(packageName, new ArrayList<>(members));
            dependencyMembers.put(packageName, new ArrayList<>(members));
            if ("lodash".equals(packageName)) {
                sharedClassMembers.put("_", new ArrayList<>(members));
            }
        }
        if (exports != null && !exports.isEmpty()) {
            dependencyExports.put(packageName, new ArrayList<>(exports));
        }
    }

    public void unregisterDependencySymbols(@Nullable String packageName,
                                            @NonNull Map<String, List<CompletionItem>> sharedClassMembers) {
        if (packageName == null || packageName.isEmpty()) return;
        sharedClassMembers.remove(packageName);
        dependencyMembers.remove(packageName);
        dependencyExports.remove(packageName);
        if ("lodash".equals(packageName)) {
            sharedClassMembers.remove("_");
        }
    }

    public boolean hasPackageLoaded(@NonNull String packageName) {
        return dependencyMembers.containsKey(packageName) || dependencyExports.containsKey(packageName);
    }

    public void ensureDependencyLoaded(@Nullable File projectRoot, @Nullable String packageName) {
        if (packageName == null || packageName.isEmpty() || hasPackageLoaded(packageName)) {
            return;
        }
        if (projectRoot != null) {
            TypeDefinitionIndexer.indexDependency(projectRoot, packageName);
        }
    }

    public void warmCachedDependencies(@NonNull File rootDir) {
        boolean cached = TypeDefinitionIndexer.loadCachedDependencySymbols(rootDir);
        if (!cached) {
            TypeDefinitionIndexer.indexAllDependencies(rootDir);
        }
    }

    @NonNull
    public Map<String, List<CompletionItem>> getDependencyExportsSnapshot() {
        return new HashMap<>(dependencyExports);
    }

    @NonNull
    public Map<String, List<CompletionItem>> getDependencyMembersSnapshot() {
        return new HashMap<>(dependencyMembers);
    }

    @NonNull
    public List<CompletionItem> getPackageMembers(@Nullable String packageName) {
        if (packageName == null) return Collections.emptyList();
        List<CompletionItem> members = dependencyMembers.get(packageName);
        return members != null ? new ArrayList<>(members) : Collections.emptyList();
    }

    @NonNull
    public List<CompletionItem> getPackageExportsOrMembers(@Nullable String packageName) {
        if (packageName == null) return Collections.emptyList();
        List<CompletionItem> exp = dependencyExports.get(packageName);
        if (exp != null && !exp.isEmpty()) {
            return new ArrayList<>(exp);
        }
        List<CompletionItem> mem = dependencyMembers.get(packageName);
        return mem != null && !mem.isEmpty() ? new ArrayList<>(mem) : Collections.emptyList();
    }

    public void invalidateScope(@Nullable SymbolScope scope) {
        if (scope == null) return;
        Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
        if (map != null) {
            map.clear();
        }
        if (scope == SymbolScope.LIBRARIES) {
            dependencyExports.clear();
            dependencyMembers.clear();
        }
    }

    public void putScopedSymbols(@Nullable SymbolScope scope,
                                 @Nullable String key,
                                 @Nullable List<CompletionItem> items) {
        if (scope == null || key == null || items == null) return;
        Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
        if (map != null) {
            map.put(key, new ArrayList<>(items));
        }
    }

    @NonNull
    public List<CompletionItem> getScopedSymbols(@Nullable SymbolScope scope, @Nullable String key) {
        if (scope == null || key == null) return Collections.emptyList();
        Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
        if (map != null) {
            List<CompletionItem> items = map.get(key);
            if (items != null) return Collections.unmodifiableList(items);
        }
        return Collections.emptyList();
    }

    @NonNull
    public List<CompletionItem> getAllScopedSymbols(@Nullable SymbolScope scope) {
        if (scope == null) return Collections.emptyList();
        Map<String, List<CompletionItem>> map = scopedSymbols.get(scope);
        if (map == null || map.isEmpty()) return Collections.emptyList();
        List<CompletionItem> result = new ArrayList<>();
        for (List<CompletionItem> list : map.values()) {
            if (list != null) result.addAll(list);
        }
        return result;
    }

    public void purgePathKeys(@NonNull String absPath,
                              @Nullable String canonPath,
                              @NonNull String uri,
                              @Nullable String canonUri) {
        for (Map<String, List<CompletionItem>> map : scopedSymbols.values()) {
            if (map != null) {
                map.remove(absPath);
                if (canonPath != null) map.remove(canonPath);
                map.remove(uri);
                if (canonUri != null) map.remove(canonUri);
            }
        }
    }

    @NonNull
    public Collection<Map<String, List<CompletionItem>>> getAllScopeMaps() {
        return scopedSymbols.values();
    }

    public void clearAll() {
        for (Map<String, List<CompletionItem>> map : scopedSymbols.values()) {
            map.clear();
        }
        dependencyExports.clear();
        dependencyMembers.clear();
    }
}
