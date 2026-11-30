package com.cocode.vcode.ide.utils;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves and caches browser {@code <script type="importmap">} mappings from
 * {@code node_modules/}, keying invalidation by {@link PackageManifestCache} generation
 * and manifest timestamps/document versions.
 */
public final class ImportMapResolver {

    private static final Map<String, CachedImportMap> sImportMapCache = new ConcurrentHashMap<>();

    static {
        PackageManifestCache.addInvalidationListener(ImportMapResolver::invalidateImportMapCache);
    }

    private ImportMapResolver() {
    }

    private static final class CachedImportMap {
        final long manifestCacheGeneration;
        final long packageJsonTimestamp;
        final long packageJsonLength;
        final int packageJsonDocVersion;
        final long lockFileTimestamp;
        final long lockFileLength;
        final int lockFileDocVersion;
        final Map<String, String> mappings;
        final String json;

        CachedImportMap(long manifestCacheGeneration,
                        long packageJsonTimestamp,
                        long packageJsonLength,
                        int packageJsonDocVersion,
                        long lockFileTimestamp,
                        long lockFileLength,
                        int lockFileDocVersion,
                        @NonNull Map<String, String> mappings,
                        @NonNull String json) {
            this.manifestCacheGeneration = manifestCacheGeneration;
            this.packageJsonTimestamp = packageJsonTimestamp;
            this.packageJsonLength = packageJsonLength;
            this.packageJsonDocVersion = packageJsonDocVersion;
            this.lockFileTimestamp = lockFileTimestamp;
            this.lockFileLength = lockFileLength;
            this.lockFileDocVersion = lockFileDocVersion;
            this.mappings = mappings;
            this.json = json;
        }

        boolean isValid(@NonNull File projectRoot) {
            if (this.manifestCacheGeneration != PackageManifestCache.getInstance().getGeneration()) {
                return false;
            }
            File pkgJson = new File(projectRoot, "package.json");
            long pkgMod = pkgJson.exists() ? pkgJson.lastModified() : -1L;
            long pkgLen = pkgJson.exists() ? pkgJson.length() : -1L;
            int pkgVer = getDocumentStoreVersion(pkgJson);
            if (this.packageJsonTimestamp != pkgMod
                    || this.packageJsonLength != pkgLen
                    || this.packageJsonDocVersion != pkgVer) {
                return false;
            }

            File lockFile = new File(projectRoot, "package-lock.json");
            long lockMod = lockFile.exists() ? lockFile.lastModified() : -1L;
            long lockLen = lockFile.exists() ? lockFile.length() : -1L;
            int lockVer = getDocumentStoreVersion(lockFile);
            return this.lockFileTimestamp == lockMod
                    && this.lockFileLength == lockLen
                    && this.lockFileDocVersion == lockVer;
        }
    }

    public static void invalidateImportMapCache(@Nullable File projectRoot) {
        if (projectRoot == null) {
            sImportMapCache.clear();
        } else {
            sImportMapCache.remove(getCanonicalPath(projectRoot));
        }
    }

    public static void clearImportMapCache() {
        sImportMapCache.clear();
    }

    @NonNull
    public static String buildImportMapJson(@Nullable File projectRoot) {
        if (projectRoot == null) {
            return "{\"imports\":{}}";
        }
        String key = getCanonicalPath(projectRoot);
        CachedImportMap cached = sImportMapCache.get(key);
        if (cached != null && cached.isValid(projectRoot)) {
            return cached.json;
        }

        Map<String, String> imports = doScanNodeModulesImportMap(projectRoot);
        String json = formatImportMapJson(imports);

        long gen = PackageManifestCache.getInstance().getGeneration();
        File pkgJson = new File(projectRoot, "package.json");
        long pkgMod = pkgJson.exists() ? pkgJson.lastModified() : -1L;
        long pkgLen = pkgJson.exists() ? pkgJson.length() : -1L;
        int pkgVer = getDocumentStoreVersion(pkgJson);

        File lockFile = new File(projectRoot, "package-lock.json");
        long lockMod = lockFile.exists() ? lockFile.lastModified() : -1L;
        long lockLen = lockFile.exists() ? lockFile.length() : -1L;
        int lockVer = getDocumentStoreVersion(lockFile);

        sImportMapCache.put(key, new CachedImportMap(
                gen, pkgMod, pkgLen, pkgVer, lockMod, lockLen, lockVer, imports, json));
        return json;
    }

    @NonNull
    public static Map<String, String> scanNodeModulesImportMap(@Nullable File projectRoot) {
        if (projectRoot == null) {
            return Collections.emptyMap();
        }
        String key = getCanonicalPath(projectRoot);
        CachedImportMap cached = sImportMapCache.get(key);
        if (cached != null && cached.isValid(projectRoot)) {
            return cached.mappings;
        }
        buildImportMapJson(projectRoot);
        CachedImportMap updated = sImportMapCache.get(key);
        return updated != null ? updated.mappings : Collections.emptyMap();
    }

    @Nullable
    public static String resolvePackageEntryRelativePath(@NonNull File packageDir) {
        File pkgJsonFile = new File(packageDir, "package.json");
        String pkgJsonText = readPackageJsonText(pkgJsonFile);

        String manifestCandidate = null;
        if (pkgJsonText != null && !pkgJsonText.trim().isEmpty()) {
            try {
                JSONObject json = new JSONObject(pkgJsonText);
                manifestCandidate = optNonEmptyString(json, "module");
                if (manifestCandidate == null && !json.isNull("exports")) {
                    manifestCandidate = extractExportEntry(json.opt("exports"));
                }
                if (manifestCandidate == null && json.opt("browser") instanceof String) {
                    String browserEntry = ((String) json.opt("browser")).trim();
                    if (!browserEntry.isEmpty() && !isDeclarationFile(browserEntry)) {
                        manifestCandidate = browserEntry;
                    }
                }
                if (manifestCandidate == null) {
                    manifestCandidate = optNonEmptyString(json, "main");
                }
            } catch (Exception ignored) {
            }
        }

        if (manifestCandidate != null && !isDeclarationFile(manifestCandidate)) {
            String resolved = resolveManifestCandidate(packageDir, manifestCandidate);
            if (resolved != null) {
                return resolved;
            }
        }

        if (packageFileExists(packageDir, "index.mjs")) return "index.mjs";
        if (packageFileExists(packageDir, "index.js")) return "index.js";
        return null;
    }

    @Nullable
    static String readPackageJsonText(@NonNull File pkgJsonFile) {
        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        String key = UriNormalizer.normalize(pkgJsonFile.getAbsolutePath());
        if (key != null && DocumentStore.getInstance().isDocumentOpen(key)) {
            TextSnapshot snap = DocumentStore.getInstance().getSnapshot(key);
            if (snap != null) {
                return snap.getText();
            }
        }
        if (!pkgJsonFile.isFile()) {
            return null;
        }
        VirtualFile vf = vfs.findFile(pkgJsonFile.getAbsolutePath());
        if (vf != null && !vf.isDirectory() && vfs.exists(vf)) {
            return vfs.readText(vf).toString();
        }
        return null;
    }

    @NonNull
    static String getCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception e) {
            return file.getAbsolutePath();
        }
    }

    private static int getDocumentStoreVersion(@NonNull File file) {
        String key = UriNormalizer.normalize(file.getAbsolutePath());
        if (key != null && DocumentStore.getInstance().isDocumentOpen(key)) {
            TextSnapshot snap = DocumentStore.getInstance().getSnapshot(key);
            if (snap != null) {
                return snap.getVersion();
            }
        }
        return -1;
    }

    @NonNull
    private static Map<String, String> doScanNodeModulesImportMap(@NonNull File projectRoot) {
        File nodeModulesDir = new File(projectRoot, "node_modules");
        if (!nodeModulesDir.isDirectory()) {
            return Collections.emptyMap();
        }

        File[] topEntries = nodeModulesDir.listFiles();
        if (topEntries == null || topEntries.length == 0) {
            return Collections.emptyMap();
        }
        Arrays.sort(topEntries, Comparator.comparing(File::getName));

        Map<String, String> importMap = new LinkedHashMap<>();
        for (File entry : topEntries) {
            if (!entry.isDirectory()) continue;
            String name = entry.getName();
            if (name.startsWith(".")) continue;

            if (name.startsWith("@")) {
                File[] scopedEntries = entry.listFiles();
                if (scopedEntries == null) continue;
                Arrays.sort(scopedEntries, Comparator.comparing(File::getName));
                for (File scopedPkg : scopedEntries) {
                    if (!scopedPkg.isDirectory() || scopedPkg.getName().startsWith(".")) continue;
                    addPackageMapping(importMap, name + "/" + scopedPkg.getName(), scopedPkg);
                }
            } else {
                addPackageMapping(importMap, name, entry);
            }
        }
        return Collections.unmodifiableMap(importMap);
    }

    private static void addPackageMapping(@NonNull Map<String, String> importMap,
                                          @NonNull String packageName,
                                          @NonNull File packageDir) {
        String entryRelPath = resolvePackageEntryRelativePath(packageDir);
        if (entryRelPath != null && !entryRelPath.isEmpty()) {
            importMap.put(packageName, "/node_modules/" + packageName + "/" + entryRelPath);
        }
        addSubpathExportsMappings(importMap, packageName, packageDir);
        if (!importMap.containsKey(packageName + "/")) {
            importMap.put(packageName + "/", "/node_modules/" + packageName + "/");
        }
    }

    private static void addSubpathExportsMappings(@NonNull Map<String, String> importMap,
                                                 @NonNull String packageName,
                                                 @NonNull File packageDir) {
        String pkgJsonText = readPackageJsonText(new File(packageDir, "package.json"));
        if (pkgJsonText == null || pkgJsonText.trim().isEmpty()) {
            return;
        }
        try {
            JSONObject json = new JSONObject(pkgJsonText);
            if (!json.has("exports") || json.isNull("exports")) return;
            Object exportsObj = json.get("exports");
            if (!(exportsObj instanceof JSONObject)) return;
            JSONObject expMap = (JSONObject) exportsObj;
            Iterator<String> keys = expMap.keys();
            while (keys.hasNext()) {
                String subKey = keys.next();
                if (subKey == null || ".".equals(subKey) || !subKey.startsWith("./")) continue;
                String subpathName = subKey.substring(2);
                String targetCandidate = extractExportEntry(expMap.opt(subKey));
                if (targetCandidate == null || isDeclarationFile(targetCandidate)) continue;
                String normalizedTarget = normalizeRelativeWithinPackage(targetCandidate);
                if (normalizedTarget == null || normalizedTarget.isEmpty()) continue;

                if (subKey.endsWith("/*") && normalizedTarget.endsWith("/*")) {
                    // WHATWG import maps match trailing slashes as prefixes rather than '*' wildcards.
                    String keySub = subpathName.substring(0, subpathName.length() - 1);
                    String targetDir = normalizedTarget.substring(0, normalizedTarget.length() - 1);
                    if (!targetDir.endsWith("/")) {
                        targetDir += "/";
                    }
                    importMap.put(packageName + "/" + keySub, "/node_modules/" + packageName + "/" + targetDir);
                } else if (!subKey.contains("*") && !normalizedTarget.contains("*")) {
                    importMap.put(packageName + "/" + subpathName, "/node_modules/" + packageName + "/" + normalizedTarget);
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Nullable
    private static String optNonEmptyString(@NonNull JSONObject obj, @NonNull String key) {
        if (!obj.has(key) || obj.isNull(key)) return null;
        Object raw = obj.opt(key);
        if (!(raw instanceof String)) return null;
        String trimmed = ((String) raw).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Nullable
    private static String extractExportEntry(@Nullable Object value) {
        if (value == null || value == JSONObject.NULL) return null;
        if (value instanceof String) {
            String s = ((String) value).trim();
            return (s.isEmpty() || isDeclarationFile(s)) ? null : s;
        }
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            if (obj.has(".")) return extractExportEntry(obj.opt("."));
            String[] conditionPriority = {"browser", "import", "module", "default"};
            for (String condition : conditionPriority) {
                if (obj.has(condition) && !obj.isNull(condition)) {
                    String resolved = extractExportEntry(obj.opt(condition));
                    if (resolved != null) return resolved;
                }
            }
        }
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            for (int i = 0; i < arr.length(); i++) {
                String resolved = extractExportEntry(arr.opt(i));
                if (resolved != null) return resolved;
            }
        }
        return null;
    }

    @Nullable
    private static String resolveManifestCandidate(@NonNull File packageDir, @NonNull String rawCandidate) {
        String normalized = normalizeRelativeWithinPackage(rawCandidate);
        if (normalized == null || isDeclarationFile(normalized)) return null;
        if (!normalized.isEmpty()) {
            if (packageFileExists(packageDir, normalized)) return normalized;
            File target = new File(packageDir, normalized);
            if (target.isDirectory()) {
                if (packageFileExists(packageDir, normalized + "/index.mjs")) return normalized + "/index.mjs";
                if (packageFileExists(packageDir, normalized + "/index.js")) return normalized + "/index.js";
            } else {
                if (packageFileExists(packageDir, normalized + ".mjs")) return normalized + ".mjs";
                if (packageFileExists(packageDir, normalized + ".js")) return normalized + ".js";
                if (packageFileExists(packageDir, normalized + "/index.mjs")) return normalized + "/index.mjs";
                if (packageFileExists(packageDir, normalized + "/index.js")) return normalized + "/index.js";
            }
            String lower = normalized.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) {
                return normalized;
            }
        }
        return null;
    }

    private static boolean packageFileExists(@NonNull File packageDir, @NonNull String relPath) {
        File f = new File(packageDir, relPath);
        if (f.isFile()) return true;
        String key = UriNormalizer.normalize(f.getAbsolutePath());
        return key != null && DocumentStore.getInstance().isDocumentOpen(key);
    }

    @Nullable
    private static String normalizeRelativeWithinPackage(@NonNull String rawPath) {
        String cleaned = rawPath.replace('\\', '/').trim();
        while (cleaned.startsWith("./")) cleaned = cleaned.substring(2);
        while (cleaned.startsWith("/")) cleaned = cleaned.substring(1);
        String[] parts = cleaned.split("/");
        List<String> stack = new ArrayList<>(parts.length);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (stack.isEmpty()) return null;
                stack.remove(stack.size() - 1);
            } else {
                stack.add(part);
            }
        }
        if (stack.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stack.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(stack.get(i));
        }
        return sb.toString();
    }

    private static boolean isDeclarationFile(@NonNull String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".d.ts") || lower.endsWith(".d.mts") || lower.endsWith(".d.cts");
    }

    @NonNull
    private static String formatImportMapJson(@NonNull Map<String, String> imports) {
        if (imports.isEmpty()) return "{\"imports\":{}}";
        StringBuilder sb = new StringBuilder("{\n  \"imports\": {\n");
        int idx = 0;
        int total = imports.size();
        for (Map.Entry<String, String> entry : imports.entrySet()) {
            sb.append("    ");
            appendJsonString(sb, entry.getKey());
            sb.append(": ");
            appendJsonString(sb, entry.getValue());
            if (++idx < total) sb.append(',');
            sb.append('\n');
        }
        sb.append("  }\n}");
        return sb.toString();
    }

    private static void appendJsonString(@NonNull StringBuilder sb, @NonNull String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '<': sb.append("\\u003c"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                    break;
            }
        }
        sb.append('"');
    }
}
