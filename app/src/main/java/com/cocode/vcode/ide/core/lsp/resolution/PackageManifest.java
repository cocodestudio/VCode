package com.cocode.vcode.ide.core.lsp.resolution;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.json.JSONObject;

import java.io.File;

/**
 * Compact, immutable representation of an installed package manifest.
 * Encapsulates entry point fields (exports, module, main, types) extracted from package.json
 * without keeping raw ASTs or unnecessary metadata in memory.
 */
public final class PackageManifest {

    private final String name;
    private final String version;
    private final String main;
    private final String module;
    private final String types;
    private final JSONObject exportsObject;
    private final String exportsString;
    private final File packageDir;

    public PackageManifest(@NonNull String name,
                           @Nullable String version,
                           @Nullable String main,
                           @Nullable String module,
                           @Nullable String types,
                           @Nullable JSONObject exportsObject,
                           @Nullable String exportsString,
                           @NonNull File packageDir) {
        this.name = name;
        this.version = version != null ? version : "";
        this.main = main;
        this.module = module;
        this.types = types;
        this.exportsObject = exportsObject;
        this.exportsString = exportsString;
        this.packageDir = packageDir;
    }

    @NonNull
    public String getName() {
        return name;
    }

    @NonNull
    public String getVersion() {
        return version;
    }

    @Nullable
    public String getMain() {
        return main;
    }

    @Nullable
    public String getModule() {
        return module;
    }

    @Nullable
    public String getTypes() {
        return types;
    }

    @NonNull
    public File getPackageDir() {
        return packageDir;
    }

    /**
     * Resolves the target entry relative path within this package for a requested subpath.
     * Evaluates package.json "exports" conditional mapping, then falls back to "module",
     * "main", "types", or "index.js".
     *
     * @param subpath subpath relative to package root (e.g. "", ".", "lib/helpers")
     * @return the resolved file path relative to packageDir, or null if unresolved
     */
    @Nullable
    public String resolveEntryPath(@Nullable String subpath) {
        boolean isRoot = subpath == null || subpath.isEmpty() || ".".equals(subpath);

        // 1. Resolve through exports field
        if (exportsString != null && isRoot) {
            return cleanRelative(exportsString);
        }

        if (exportsObject != null) {
            String exportMatch = resolveExportsMapping(exportsObject, isRoot ? "." : subpath);
            if (exportMatch != null) {
                return cleanRelative(exportMatch);
            }
        }

        // 2. Fallbacks for root package entry
        if (isRoot) {
            if (module != null && !module.isEmpty()) {
                return cleanRelative(module);
            }
            if (main != null && !main.isEmpty()) {
                return cleanRelative(main);
            }
            if (types != null && !types.isEmpty()) {
                return cleanRelative(types);
            }
            return "index.js";
        }

        // 3. Fallback for subpaths without matching exports
        return cleanRelative(subpath);
    }

    @Nullable
    private String resolveExportsMapping(@NonNull JSONObject exports, @NonNull String targetKey) {
        String directKey = targetKey.startsWith("./") ? targetKey : ("./" + targetKey);

        // Check if exports is a conditional map at top level (e.g. {"import": "...", "require": "..."})
        if (".".equals(targetKey)) {
            if (exports.has("import") || exports.has("module") || exports.has("default") || exports.has("require")) {
                return extractCondition(exports);
            }
        }

        // Direct subpath lookup in exports map
        if (exports.has(directKey)) {
            Object val = exports.opt(directKey);
            if (val instanceof String) {
                return (String) val;
            } else if (val instanceof JSONObject) {
                return extractCondition((JSONObject) val);
            }
        }

        if (".".equals(targetKey) && exports.has(".")) {
            Object val = exports.opt(".");
            if (val instanceof String) {
                return (String) val;
            } else if (val instanceof JSONObject) {
                return extractCondition((JSONObject) val);
            }
        }

        // Check wildcard mappings (e.g. "./*": "./dist/*" or "./*.js": "./dist/*.js")
        java.util.Iterator<String> keys = exports.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key.contains("*")) {
                String prefix = key.substring(0, key.indexOf('*'));
                String suffix = key.substring(key.indexOf('*') + 1);
                if (directKey.startsWith(prefix) && directKey.endsWith(suffix)) {
                    String sub = directKey.substring(prefix.length(), directKey.length() - suffix.length());
                    Object targetPattern = exports.opt(key);
                    String patternStr = targetPattern instanceof String ? (String) targetPattern
                            : (targetPattern instanceof JSONObject ? extractCondition((JSONObject) targetPattern) : null);
                    if (patternStr != null && patternStr.contains("*")) {
                        return patternStr.replace("*", sub);
                    }
                }
            }
        }

        return null;
    }

    @Nullable
    private static String extractCondition(@NonNull JSONObject conditionObj) {
        // Preferred modern module bundler priority: import -> module -> types -> default -> require
        String[] priorities = new String[]{"import", "module", "types", "default", "require"};
        for (String cond : priorities) {
            if (conditionObj.has(cond)) {
                Object v = conditionObj.opt(cond);
                if (v instanceof String) {
                    return (String) v;
                } else if (v instanceof JSONObject) {
                    String nested = extractCondition((JSONObject) v);
                    if (nested != null) return nested;
                }
            }
        }
        return null;
    }

    private static String cleanRelative(String path) {
        if (path == null) return null;
        String s = path.trim();
        while (s.startsWith("./") || s.startsWith(".\\")) {
            s = s.substring(2);
        }
        return s;
    }
}
