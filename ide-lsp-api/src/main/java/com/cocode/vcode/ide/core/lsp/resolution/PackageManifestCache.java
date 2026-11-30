package com.cocode.vcode.ide.core.lsp.resolution;

import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONObject;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * High-performance, LRU-backed cache for installed npm package manifests and lockfile data.
 * Adheres strictly to the project rule of never walking or crawling {@code node_modules/}.
 * Instead, parses top-level dependency trees from {@code package-lock.json} and {@code package.json},
 * loading individual package manifests lazily on first access.
 */
public final class PackageManifestCache {

    private static final int MAX_MANIFEST_CACHE_SIZE = 256;
    private static volatile PackageManifestCache sInstance;

    // LRU memory cache for package manifests, keyed by canonical package directory path
    private final Map<String, PackageManifest> manifestLru =
            Collections.synchronizedMap(new LinkedHashMap<String, PackageManifest>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, PackageManifest> eldest) {
                    return size() > MAX_MANIFEST_CACHE_SIZE;
                }
            });

    // Project root -> Map<PackageName, VersionString> parsed from package-lock.json and package.json
    private final ConcurrentHashMap<String, Map<String, String>> projectPackageVersions = new ConcurrentHashMap<>();

    // Project root -> Set of top-level package names
    private final ConcurrentHashMap<String, Set<String>> projectTopLevelPackages = new ConcurrentHashMap<>();

    // Incremented on every cache invalidation so dependents like ImportMapResolver know when to purge in-memory caches
    private final AtomicLong generation = new AtomicLong(1);
    private static final List<Consumer<File>> INVALIDATION_LISTENERS = new CopyOnWriteArrayList<>();

    public static void addInvalidationListener(@NonNull Consumer<File> listener) {
        if (!INVALIDATION_LISTENERS.contains(listener)) {
            INVALIDATION_LISTENERS.add(listener);
        }
    }

    public static void removeInvalidationListener(@Nullable Consumer<File> listener) {
        if (listener != null) {
            INVALIDATION_LISTENERS.remove(listener);
        }
    }

    public PackageManifestCache() {
    }

    @NonNull
    public static PackageManifestCache getInstance() {
        if (sInstance == null) {
            synchronized (PackageManifestCache.class) {
                if (sInstance == null) {
                    sInstance = new PackageManifestCache();
                }
            }
        }
        return sInstance;
    }

    public static void installInstance(@NonNull PackageManifestCache custom) {
        sInstance = Objects.requireNonNull(custom, "custom");
    }

    public static void resetForTest() {
        sInstance = null;
    }

    /**
     * Resolves the manifest for a given package directory. Reuses cached entries
     * from the LRU cache when available.
     *
     * @param packageDir the directory containing package.json (e.g. node_modules/axios)
     * @return the parsed PackageManifest, or null if package.json does not exist or is invalid
     */
    @Nullable
    public PackageManifest getManifest(@Nullable File packageDir) {
        if (packageDir == null || !packageDir.exists() || !packageDir.isDirectory()) {
            return null;
        }

        String key = getCanonicalPath(packageDir);
        PackageManifest cached = manifestLru.get(key);
        if (cached != null) {
            return cached;
        }

        File pkgJson = new File(packageDir, "package.json");
        if (!pkgJson.exists() || !pkgJson.isFile()) {
            return null;
        }

        try {
            String content = PlatformFileOps.readFile(pkgJson);
            if (content == null || content.trim().isEmpty()) {
                return null;
            }

            JSONObject json = new JSONObject(content);
            String name = json.optString("name", packageDir.getName());
            String version = json.optString("version", "");
            String main = json.has("main") ? json.optString("main", null) : null;
            String module = json.has("module") ? json.optString("module", null) : null;

            String types = null;
            if (json.has("types")) {
                types = json.optString("types", null);
            } else if (json.has("typings")) {
                types = json.optString("typings", null);
            }

            JSONObject exportsObj = null;
            String exportsStr = null;
            if (json.has("exports")) {
                Object exp = json.get("exports");
                if (exp instanceof JSONObject) {
                    exportsObj = (JSONObject) exp;
                } else if (exp instanceof String) {
                    exportsStr = (String) exp;
                }
            }

            PackageManifest manifest = new PackageManifest(name, version, main, module, types, exportsObj, exportsStr, packageDir);
            manifestLru.put(key, manifest);
            return manifest;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Resolves a package by name from the given project root's node_modules directory.
     *
     * @param projectRoot workspace project root
     * @param packageName installed npm package name (e.g. "lodash", "@angular/core")
     * @return the parsed PackageManifest, or null if not installed
     */
    @Nullable
    public PackageManifest resolvePackage(@NonNull File projectRoot, @NonNull String packageName) {
        File pkgDir = new File(projectRoot, "node_modules/" + packageName);
        if (!pkgDir.exists() || !pkgDir.isDirectory()) {
            return null;
        }
        return getManifest(pkgDir);
    }

    /**
     * Retrieves all installed package names for the workspace from package.json and package-lock.json.
     * Caches the result in memory for instant bare import completion.
     */
    @NonNull
    public Set<String> getInstalledPackages(@NonNull File projectRoot) {
        String key = getCanonicalPath(projectRoot);
        Set<String> cached = projectTopLevelPackages.get(key);
        if (cached != null) {
            return cached;
        }

        loadProjectManifests(projectRoot);
        Set<String> loaded = projectTopLevelPackages.get(key);
        return loaded != null ? Collections.unmodifiableSet(loaded) : Collections.emptySet();
    }

    /**
     * Retrieves the installed version string for a package from the lockfile metadata.
     */
    @Nullable
    public String getPackageVersion(@NonNull File projectRoot, @NonNull String packageName) {
        String key = getCanonicalPath(projectRoot);
        Map<String, String> versions = projectPackageVersions.get(key);
        if (versions == null) {
            loadProjectManifests(projectRoot);
            versions = projectPackageVersions.get(key);
        }
        return versions != null ? versions.get(packageName) : null;
    }

    /**
     * Pre-warms package metadata from package.json and package-lock.json without touching node_modules.
     */
    public synchronized void loadProjectManifests(@NonNull File projectRoot) {
        String key = getCanonicalPath(projectRoot);
        Set<String> packageNames = new HashSet<>();
        Map<String, String> versions = new HashMap<>();

        // 1. Parse top-level dependencies from package.json
        File pkgJsonFile = new File(projectRoot, "package.json");
        if (pkgJsonFile.exists() && pkgJsonFile.isFile()) {
            try {
                String pkgText = PlatformFileOps.readFile(pkgJsonFile);
                if (!pkgText.trim().isEmpty()) {
                    JSONObject pkgObj = new JSONObject(pkgText);
                    readDependencySection(pkgObj.optJSONObject("dependencies"), packageNames, versions, true);
                    readDependencySection(pkgObj.optJSONObject("devDependencies"), packageNames, versions, false);
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Parse package-lock.json for precise installed versions
        File lockFile = new File(projectRoot, "package-lock.json");
        if (lockFile.exists() && lockFile.isFile()) {
            parseLockFile(lockFile, packageNames, versions);
        }

        projectTopLevelPackages.put(key, packageNames);
        projectPackageVersions.put(key, versions);
    }

    private static void readDependencySection(@Nullable JSONObject section,
                                              @NonNull Set<String> outNames,
                                              @NonNull Map<String, String> outVersions,
                                              boolean overwrite) {
        if (section == null) {
            return;
        }
        Iterator<String> keys = section.keys();
        while (keys.hasNext()) {
            String dep = keys.next();
            String ver = section.optString(dep, "");
            outNames.add(dep);
            if (overwrite || !outVersions.containsKey(dep)) {
                outVersions.put(dep, ver);
            }
        }
    }

    private void parseLockFile(@NonNull File lockFile, @NonNull Set<String> outPackages, @NonNull Map<String, String> outVersions) {
        try {
            String content = PlatformFileOps.readFile(lockFile);
            if (content == null || content.trim().isEmpty()) return;

            JSONObject root = new JSONObject(content);

            // npm v7+ (lockfileVersion 2 & 3) uses "packages"
            if (root.has("packages")) {
                JSONObject packages = root.optJSONObject("packages");
                if (packages != null) {
                    Iterator<String> keys = packages.keys();
                    while (keys.hasNext()) {
                        String pkgPath = keys.next();
                        if (pkgPath.startsWith("node_modules/")) {
                            String pkgName = pkgPath.substring("node_modules/".length());
                            // Ignore nested node_modules e.g. "node_modules/foo/node_modules/bar"
                            if (!pkgName.contains("node_modules/")) {
                                outPackages.add(pkgName);
                                JSONObject entry = packages.optJSONObject(pkgPath);
                                if (entry != null && entry.has("version")) {
                                    outVersions.put(pkgName, entry.optString("version", ""));
                                }
                            }
                        }
                    }
                }
            }

            // npm v6 and backward compatibility uses "dependencies"
            if (root.has("dependencies")) {
                JSONObject dependencies = root.optJSONObject("dependencies");
                if (dependencies != null) {
                    Iterator<String> keys = dependencies.keys();
                    while (keys.hasNext()) {
                        String pkgName = keys.next();
                        outPackages.add(pkgName);
                        JSONObject entry = dependencies.optJSONObject(pkgName);
                        if (entry != null && entry.has("version")) {
                            outVersions.put(pkgName, entry.optString("version", ""));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Returns the monotonically increasing cache generation counter.
     */
    public long getGeneration() {
        return generation.get();
    }

    /**
     * Clears all cached package manifests and lockfile indexes.
     * Invoked automatically on package install, update, or workspace reset events.
     */
    public synchronized void invalidate() {
        manifestLru.clear();
        projectPackageVersions.clear();
        projectTopLevelPackages.clear();
        generation.incrementAndGet();
        notifyInvalidationListeners(null);
    }

    public synchronized void clear() {
        invalidate();
    }

    public synchronized int size() {
        return manifestLru.size();
    }

    /**
     * Invalidates caches specifically for the given project root.
     */
    public synchronized void invalidateProject(@Nullable File projectRoot) {
        if (projectRoot == null) {
            invalidate();
            return;
        }
        String key = getCanonicalPath(projectRoot);
        projectPackageVersions.remove(key);
        projectTopLevelPackages.remove(key);
        generation.incrementAndGet();
        notifyInvalidationListeners(projectRoot);
    }

    private static void notifyInvalidationListeners(@Nullable File projectRoot) {
        for (Consumer<File> listener : INVALIDATION_LISTENERS) {
            try {
                listener.accept(projectRoot);
            } catch (Throwable ignored) {
            }
        }
    }

    @NonNull
    private static String getCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception e) {
            return file.getAbsolutePath();
        }
    }
}
