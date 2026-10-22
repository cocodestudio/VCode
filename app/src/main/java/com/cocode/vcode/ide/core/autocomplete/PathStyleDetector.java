package com.cocode.vcode.ide.core.autocomplete;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects project path formatting conventions across HTML, CSS, and JS/TS files.
 * Determines whether inserted file paths should use relative notation with leading
 * {@code ./}, bare relative notation, or root-relative {@code /} paths.
 *
 * <p>Enforces project-wide consistency and adheres to ECMAScript/TypeScript module
 * import rules (including explicit file extensions and Node16/NodeNext .ts -> .js mapping).
 */
public final class PathStyleDetector {

    public enum PathStyle {
        /** Relative path with leading dot-slash: {@code ./components/Button.js} */
        RELATIVE_DOT_SLASH,
        /** Bare relative path without dot-slash: {@code components/Button.js} */
        RELATIVE_BARE,
        /** Root-relative path from project root: {@code /components/Button.js} */
        ROOT_RELATIVE
    }

    private static final Map<String, PathStyle> PROJECT_STYLE_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> TS_NODE_NEXT_CACHE = new ConcurrentHashMap<>();

    private static final Pattern IMPORT_OR_SRC_PATTERN = Pattern.compile(
            "(?:from\\s+['\"]|import\\s+['\"]|src=['\"]|href=['\"]|url\\(['\"]?)([^'\")\\s]+)['\"]?"
    );

    private PathStyleDetector() {
    }

    /**
     * Detects path style for the given file within its project root.
     * Caches detection results per project root and refreshes as needed.
     */
    @NonNull
    public static PathStyle detectStyle(@Nullable File projectRoot, @Nullable File currentFile) {
        String cacheKey = projectRoot != null ? projectRoot.getAbsolutePath() : (currentFile != null ? currentFile.getParent() : "");
        if (cacheKey != null && !cacheKey.isEmpty()) {
            PathStyle cached = PROJECT_STYLE_CACHE.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }

        // 1. Analyze active file first to never mix styles within the same file
        if (currentFile != null && currentFile.exists() && currentFile.isFile()) {
            PathStyle style = inspectFileForStyle(currentFile);
            if (style != null) {
                if (cacheKey != null && !cacheKey.isEmpty()) {
                    PROJECT_STYLE_CACHE.put(cacheKey, style);
                }
                return style;
            }
        }

        // 2. Sample sibling files in project root if active file has no evidence
        if (projectRoot != null && projectRoot.exists() && projectRoot.isDirectory()) {
            PathStyle sampledStyle = sampleProjectFiles(projectRoot, 0, 10);
            if (sampledStyle != null) {
                PROJECT_STYLE_CACHE.put(cacheKey, sampledStyle);
                return sampledStyle;
            }
        }

        // 3. Fallback default: relative with leading dot-slash
        PathStyle fallback = PathStyle.RELATIVE_DOT_SLASH;
        if (cacheKey != null && !cacheKey.isEmpty()) {
            PROJECT_STYLE_CACHE.put(cacheKey, fallback);
        }
        return fallback;
    }

    /**
     * Formats an inserted path from a source file to a target file according to detected style
     * and language rules (e.g. mandatory extensions in JS/TS).
     */
    @NonNull
    public static String formatPath(@NonNull File fromFile,
                                    @NonNull File targetFile,
                                    @Nullable File projectRoot,
                                    @NonNull PathStyle style,
                                    boolean isJsTsImport) {
        File fromDir = fromFile.isDirectory() ? fromFile : fromFile.getParentFile();
        if (fromDir == null) {
            fromDir = new File(".");
        }

        File resolvedTarget = targetFile;
        // Directory imports in JS/TS resolve to an explicit index.js
        if (isJsTsImport && resolvedTarget.isDirectory()) {
            File indexJs = new File(resolvedTarget, "index.js");
            File indexTs = new File(resolvedTarget, "index.ts");
            if (indexTs.exists()) {
                resolvedTarget = indexTs;
            } else {
                resolvedTarget = indexJs;
            }
        }

        String targetName = resolvedTarget.getName();
        if (isJsTsImport) {
            boolean nodeNext = shouldImportTsAsJs(projectRoot);
            if (nodeNext && (targetName.endsWith(".ts") && !targetName.endsWith(".d.ts"))) {
                String base = targetName.substring(0, targetName.length() - 3);
                resolvedTarget = new File(resolvedTarget.getParentFile(), base + ".js");
            } else if (nodeNext && targetName.endsWith(".tsx")) {
                String base = targetName.substring(0, targetName.length() - 4);
                resolvedTarget = new File(resolvedTarget.getParentFile(), base + ".js");
            }
        }

        if (style == PathStyle.ROOT_RELATIVE && projectRoot != null) {
            String rel = computeRelativePath(projectRoot, resolvedTarget);
            return rel.startsWith("/") ? rel : "/" + rel;
        }

        String rel = computeRelativePath(fromDir, resolvedTarget);
        if (rel.startsWith("..")) {
            return rel;
        }

        if (style == PathStyle.RELATIVE_BARE) {
            return rel;
        } else {
            return rel.startsWith("./") ? rel : "./" + rel;
        }
    }

    /**
     * Checks if the project configures TypeScript Node16/NodeNext module resolution,
     * which requires importing .ts source files using .js extensions.
     */
    public static boolean shouldImportTsAsJs(@Nullable File projectRoot) {
        if (projectRoot == null) return false;
        String key = projectRoot.getAbsolutePath();
        Boolean cached = TS_NODE_NEXT_CACHE.get(key);
        if (cached != null) return cached;

        boolean result = false;
        File tsconfig = new File(projectRoot, "tsconfig.json");
        if (!tsconfig.exists()) {
            tsconfig = new File(projectRoot, "jsconfig.json");
        }
        if (tsconfig.exists() && tsconfig.isFile()) {
            try (BufferedReader r = new BufferedReader(new FileReader(tsconfig))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String lower = line.toLowerCase();
                    if (lower.contains("\"moduleresolution\"") || lower.contains("\"module\"")) {
                        if (lower.contains("nodenext") || lower.contains("node16")) {
                            result = true;
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        TS_NODE_NEXT_CACHE.put(key, result);
        return result;
    }

    public static void invalidateCache(@Nullable File projectRoot) {
        if (projectRoot != null) {
            PROJECT_STYLE_CACHE.remove(projectRoot.getAbsolutePath());
            TS_NODE_NEXT_CACHE.remove(projectRoot.getAbsolutePath());
        }
    }

    public static void clearCacheForTest() {
        PROJECT_STYLE_CACHE.clear();
        TS_NODE_NEXT_CACHE.clear();
    }

    // --- Internal Helpers ---

    @Nullable
    private static PathStyle inspectFileForStyle(File file) {
        try (BufferedReader r = new BufferedReader(new FileReader(file))) {
            String line;
            int dotSlashCount = 0;
            int rootCount = 0;
            int bareCount = 0;
            int linesRead = 0;

            while ((line = r.readLine()) != null && linesRead++ < 150) {
                Matcher m = IMPORT_OR_SRC_PATTERN.matcher(line);
                while (m.find()) {
                    String path = m.group(1);
                    if (path == null || path.isEmpty()) continue;
                    if (path.startsWith("http://") || path.startsWith("https://") || path.startsWith("//")) continue;

                    if (path.startsWith("./") || path.startsWith("../")) {
                        dotSlashCount++;
                    } else if (path.startsWith("/")) {
                        rootCount++;
                    } else if (!path.startsWith("@") && !path.contains(":")) {
                        bareCount++;
                    }
                }
            }

            if (rootCount > dotSlashCount && rootCount > bareCount) {
                return PathStyle.ROOT_RELATIVE;
            } else if (dotSlashCount > 0) {
                return PathStyle.RELATIVE_DOT_SLASH;
            } else if (bareCount > 0) {
                return PathStyle.RELATIVE_BARE;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @Nullable
    private static PathStyle sampleProjectFiles(File dir, int depth, int maxFiles) {
        if (depth > 2) return null;
        File[] files = dir.listFiles();
        if (files == null) return null;

        int examined = 0;
        for (File f : files) {
            if (examined >= maxFiles) break;
            if (f.isFile()) {
                String name = f.getName().toLowerCase();
                if (name.endsWith(".html") || name.endsWith(".js") || name.endsWith(".ts") || name.endsWith(".css")) {
                    PathStyle s = inspectFileForStyle(f);
                    if (s != null) return s;
                    examined++;
                }
            } else if (f.isDirectory() && !f.getName().startsWith(".") && !f.getName().equals("node_modules")) {
                PathStyle sub = sampleProjectFiles(f, depth + 1, maxFiles - examined);
                if (sub != null) return sub;
            }
        }
        return null;
    }

    @NonNull
    private static String computeRelativePath(@NonNull File baseDir, @NonNull File targetFile) {
        try {
            String basePath = baseDir.getCanonicalPath().replace('\\', '/');
            String targetPath = targetFile.getCanonicalPath().replace('\\', '/');

            if (basePath.equals(targetPath)) {
                return ".";
            }

            String[] baseParts = basePath.split("/");
            String[] targetParts = targetPath.split("/");

            int common = 0;
            while (common < baseParts.length && common < targetParts.length
                    && baseParts[common].equalsIgnoreCase(targetParts[common])) {
                common++;
            }

            StringBuilder sb = new StringBuilder();
            for (int i = common; i < baseParts.length; i++) {
                if (sb.length() > 0) sb.append('/');
                sb.append("..");
            }

            for (int i = common; i < targetParts.length; i++) {
                if (sb.length() > 0) sb.append('/');
                sb.append(targetParts[i]);
            }

            return sb.toString();
        } catch (Exception e) {
            return targetFile.getName();
        }
    }
}
