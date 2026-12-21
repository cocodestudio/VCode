package com.cocode.vcode.ide.core.autocomplete.types;

import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemLabelDetails;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Targeted Entry-Point Type Resolution Engine for npm libraries.
 *
 * <p>Instead of scanning 50,000 files in {@code node_modules}, reads only the declared
 * {@code "types"} / {@code "typings"} entry point from the package manifest (e.g. {@code index.d.ts}),
 * extracts member and export declarations, and registers them directly into {@link WorkspaceIndex}.
 *
 * <p>Caches resolved symbols in app-private workspace storage for fast cold-start
 * autocomplete without polluting the project root.
 */
public final class TypeDefinitionIndexer {

    private static final String CACHE_VERSION_KEY = "__formatVersion";
    private static final int CACHE_FORMAT_VERSION = 2;
    private static final int MAX_DTS_DEPTH = 4;
    private static final int MAX_DTS_FILES = 150;

    // Patterns for extracting TypeScript declarations from .d.ts files
    private static final Pattern PAT_EXPORT_FUNC = Pattern.compile(
            "(?:export\\s+)?(?:declare\\s+)?function\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*(?:<[^>]*>)?\\s*\\("
    );

    private static final Pattern PAT_EXPORT_CLASS = Pattern.compile(
            "export\\s+(?:declare\\s+)?(?:abstract\\s+)?class\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)"
    );

    private static final Pattern PAT_EXPORT_VAR = Pattern.compile(
            "(?:export\\s+)?(?:declare\\s+)?(?:const|let|var)\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)"
    );

    private static final Pattern PAT_INTERFACE_OR_CLASS = Pattern.compile(
            "(?:export\\s+)?(?:declare\\s+)?(?:abstract\\s+)?(?:interface|class|namespace)\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)"
    );

    private static final Pattern PAT_MEMBER_METHOD = Pattern.compile(
            "^\\s*(?:(?:public|private|protected|static|readonly|abstract)\\s+)*([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*\\??\\s*(?:<.*?>)?\\s*\\("
    );

    private static final Pattern PAT_EXPORT_DEFAULT = Pattern.compile(
            "export\\s+default\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)"
    );

    private static final Pattern PAT_MEMBER_PROP = Pattern.compile(
            "^\\s*(?:(?:public|private|protected|static|readonly)\\s+)*([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*\\??\\s*:\\s*([^;,\n]+)"
    );

    private static final Pattern PAT_REFERENCE_PATH = Pattern.compile(
            "///\\s*<reference\\s+path=[\"']([^\"']+)[\"']"
    );

    private static final Pattern PAT_EXPORT_FROM = Pattern.compile(
            "(?:export|import)\\s+(?:type\\s+)?(?:\\*(?:\\s+as\\s+[a-zA-Z_$][a-zA-Z0-9_$]*)?|\\{[^}]*\\}|[a-zA-Z_$][a-zA-Z0-9_$]*(?:\\s*,\\s*(?:\\{[^}]*\\}|\\*\\s+as\\s+[a-zA-Z_$][a-zA-Z0-9_$]*))?)\\s+from\\s+[\"']([^\"']+)[\"']"
    );

    private static final Pattern PAT_SIDE_EFFECT_IMPORT = Pattern.compile(
            "(?:^|\\n)\\s*import\\s+[\"'](\\.[^\"']+)[\"']"
    );

    private static final Pattern PAT_JS_PROP_ASSIGN = Pattern.compile(
            "(?:\\b(?:exports|[a-zA-Z0-9_$]+)\\.)([a-zA-Z_$][a-zA-Z0-9_$]*)\\s*="
    );

    private static final Pattern PAT_JS_ES_EXPORT = Pattern.compile(
            "export\\s+(?:function|const|let|var|class)\\s+([a-zA-Z_$][a-zA-Z0-9_$]*)"
    );

    private static final Set<String> sIndexedPackages =
            Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private static final class DtsQueueEntry {
        final File file;
        final int depth;

        DtsQueueEntry(@NonNull File file, int depth) {
            this.file = file;
            this.depth = depth;
        }
    }

    private TypeDefinitionIndexer() {
    }

    /**
     * Clears all cached in-memory dependency indexing records.
     */
    public static void clearIndexedPackages() {
        sIndexedPackages.clear();
    }

    /**
     * Evicts the cached indexing marker for a single package so a fresh install or upgrade re-indexes.
     */
    public static void invalidatePackage(@NonNull File projectRoot, @NonNull String packageName) {
        if (packageName == null || packageName.isEmpty()) return;
        sIndexedPackages.remove(projectRoot.getAbsolutePath() + ":" + packageName);
    }

    /**
     * Resolves declaration entry points ({@code types}, {@code typings}, {@code exports}) or falls back
     * to extracting exported JS/MJS symbols for the given package, registering them into {@link WorkspaceIndex}.
     *
     * @param projectRoot the root directory of the workspace
     * @param packageName the name of the installed npm package
     * @return true if types or symbols were found and successfully indexed
     */
    public static boolean indexPackage(@NonNull File projectRoot, @NonNull String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        String indexKey = projectRoot.getAbsolutePath() + ":" + packageName;
        if (sIndexedPackages.contains(indexKey)) {
            return true;
        }

        List<File> dtsEntries = collectTypeEntryFiles(projectRoot, packageName);
        List<CompletionItem> members = new ArrayList<>();
        List<CompletionItem> exports = new ArrayList<>();

        if (!dtsEntries.isEmpty()) {
            parseDtsPackage(packageName, dtsEntries, members, exports);
        }

        // Fallback: when no .d.ts files exist or yield no declarations, extract from JS/MJS entry points
        if (members.isEmpty() && exports.isEmpty()) {
            parseJsPackage(projectRoot, packageName, members, exports);
        }

        if (members.isEmpty() && exports.isEmpty()) {
            return false;
        }

        sIndexedPackages.add(indexKey);

        // Register into WorkspaceIndex for instant IDE autocomplete
        WorkspaceIndex.getInstance().registerDependencySymbols(packageName, members, exports);

        // Update persistent on-disk dependency symbols cache
        saveDependencyToCache(projectRoot, packageName, members, exports);
        return true;
    }

    /**
     * Delegates to {@link #indexPackage(File, String)} for existing callers.
     */
    public static boolean indexDependency(@NonNull File projectRoot, @NonNull String packageName) {
        return indexPackage(projectRoot, packageName);
    }

    /**
     * Retained for lifecycle compatibility. Type definitions are loaded lazily on demand
     * when active imports reach them, avoiding expensive full-directory scans of node_modules.
     */
    public static void indexAllDependencies(@NonNull File projectRoot) {
        // Lazy type definition loading: avoid scanning node_modules/ upfront on project startup.
        // Type declarations are indexed lazily on demand when active imports reach them.
    }

    /**
     * Loads pre-indexed dependency symbols from app-private workspace cache on project open.
     */
    public static boolean loadCachedDependencySymbols(@NonNull File projectRoot) {
        File cacheFile = WorkspaceStoragePaths.depsSymbolsFile(projectRoot);
        if (!cacheFile.exists()) {
            return false;
        }

        String jsonStr;
        try {
            jsonStr = PlatformFileOps.readFile(cacheFile);
        } catch (Exception e) {
            return false;
        }
        if (jsonStr == null || jsonStr.trim().isEmpty()) {
            return false;
        }

        try {
            JSONObject root = new JSONObject(jsonStr);
            if (root.optInt(CACHE_VERSION_KEY, 1) != CACHE_FORMAT_VERSION) {
                // Reject pre-Phase-2 caches so npm/.d.ts packages re-index cleanly with labelDetails/docs.
                cacheFile.delete();
                return false;
            }
            Iterator<String> packages = root.keys();
            while (packages.hasNext()) {
                String pkgName = packages.next();
                if (CACHE_VERSION_KEY.equals(pkgName)) continue;
                JSONObject pkgObj = root.optJSONObject(pkgName);
                if (pkgObj == null) continue;

                List<CompletionItem> members = deserializeItems(pkgObj.optJSONArray("members"));
                List<CompletionItem> exports = deserializeItems(pkgObj.optJSONArray("exports"));

                WorkspaceIndex.getInstance().registerDependencySymbols(pkgName, members, exports);
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Resolves the primary .d.ts entry point for a package by reading its package.json manifest
     * ({@code types}, {@code typings}, {@code exports}) or falling back to {@code @types/<pkg>}.
     */
    @Nullable
    public static File resolveTypeDefinitionFile(@NonNull File projectRoot, @NonNull String packageName) {
        List<File> entries = collectTypeEntryFiles(projectRoot, packageName);
        return entries.isEmpty() ? null : entries.get(0);
    }

    @NonNull
    private static List<File> collectTypeEntryFiles(@NonNull File projectRoot, @NonNull String packageName) {
        List<File> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        File pkgDir = new File(projectRoot, "node_modules/" + packageName);
        if (pkgDir.exists() && pkgDir.isDirectory()) {
            collectPackageTypesFromDir(pkgDir, result, seen);
        }

        String atTypesName = packageName.startsWith("@") && packageName.contains("/")
                ? packageName.substring(1).replace("/", "__")
                : packageName;
        File atTypesDir = new File(projectRoot, "node_modules/@types/" + atTypesName);
        if (atTypesDir.exists() && atTypesDir.isDirectory()) {
            collectPackageTypesFromDir(atTypesDir, result, seen);
        }

        return result;
    }

    private static void collectPackageTypesFromDir(@NonNull File pkgDir,
                                                   @NonNull List<File> out,
                                                   @NonNull Set<String> seen) {
        List<String> relCandidates = new ArrayList<>();
        File pkgJson = new File(pkgDir, "package.json");
        if (pkgJson.exists() && pkgJson.isFile()) {
            try {
                String content = PlatformFileOps.readFile(pkgJson);
                if (content != null && !content.trim().isEmpty()) {
                    JSONObject json = new JSONObject(content);
                    addNonEmptyPath(json.optString("types", null), relCandidates);
                    addNonEmptyPath(json.optString("typings", null), relCandidates);

                    if (json.has("exports")) {
                        collectExportTypesPaths(json.opt("exports"), relCandidates);
                    }
                }
            } catch (Exception ignored) {
            }
        }

        for (String rel : relCandidates) {
            addResolvedDtsFile(pkgDir, rel, out, seen);
        }

        if (out.isEmpty()) {
            addResolvedDtsFile(pkgDir, "index.d.ts", out, seen);
            addResolvedDtsFile(pkgDir, "index.d.mts", out, seen);
            addResolvedDtsFile(pkgDir, "index.d.cts", out, seen);
        }
    }

    private static void addNonEmptyPath(@Nullable String raw, @NonNull List<String> out) {
        if (raw == null) return;
        String trimmed = raw.trim();
        if (!trimmed.isEmpty() && !trimmed.contains("*")) {
            out.add(trimmed);
        }
    }

    private static void collectExportTypesPaths(@Nullable Object exportsNode, @NonNull List<String> out) {
        if (exportsNode == null) return;

        if (exportsNode instanceof String) {
            String path = ((String) exportsNode).trim();
            if (isDtsPath(path)) {
                addNonEmptyPath(path, out);
            }
            return;
        }

        if (exportsNode instanceof JSONArray) {
            JSONArray arr = (JSONArray) exportsNode;
            for (int i = 0; i < arr.length(); i++) {
                collectExportTypesPaths(arr.opt(i), out);
            }
            return;
        }

        if (exportsNode instanceof JSONObject) {
            JSONObject obj = (JSONObject) exportsNode;

            // Prioritize root "." entry before subpath entries
            if (obj.has(".")) {
                collectTypesConditionValues(obj.opt("."), out);
            }

            // Handle top-level condition maps (e.g. { "types": "./index.d.ts", "import": ... })
            collectTypesConditionValues(obj, out);

            // Collect subpath "./..." entries that declare a "types" condition
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (key == null || ".".equals(key)) continue;
                if (key.startsWith("./")) {
                    collectTypesConditionValues(obj.opt(key), out);
                }
            }
        }
    }

    private static void collectTypesConditionValues(@Nullable Object node, @NonNull List<String> out) {
        if (node == null || node == JSONObject.NULL) return;

        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) {
                collectTypesConditionValues(arr.opt(i), out);
            }
            return;
        }

        if (!(node instanceof JSONObject)) {
            return;
        }

        JSONObject obj = (JSONObject) node;
        if (obj.has("types")) {
            extractTypeTargetPaths(obj.opt("types"), out);
        }

        // Nested conditions such as { "import": { "types": "./esm/index.d.mts" } }
        String[] nestedConditions = {"import", "require", "node", "browser", "default", "module"};
        for (String cond : nestedConditions) {
            if (obj.has(cond)) {
                collectTypesConditionValues(obj.opt(cond), out);
            }
        }
    }

    private static void extractTypeTargetPaths(@Nullable Object targetNode, @NonNull List<String> out) {
        if (targetNode instanceof String) {
            addNonEmptyPath((String) targetNode, out);
        } else if (targetNode instanceof JSONArray) {
            JSONArray arr = (JSONArray) targetNode;
            for (int i = 0; i < arr.length(); i++) {
                extractTypeTargetPaths(arr.opt(i), out);
            }
        } else if (targetNode instanceof JSONObject) {
            JSONObject obj = (JSONObject) targetNode;
            String[] order = {"default", "import", "require", "node", "browser"};
            for (String key : order) {
                if (obj.has(key)) {
                    extractTypeTargetPaths(obj.opt(key), out);
                }
            }
            Iterator<String> remaining = obj.keys();
            while (remaining.hasNext()) {
                String k = remaining.next();
                extractTypeTargetPaths(obj.opt(k), out);
            }
        }
    }

    private static boolean isDtsPath(@Nullable String path) {
        if (path == null) return false;
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".d.ts") || lower.endsWith(".d.mts") || lower.endsWith(".d.cts");
    }

    private static void addResolvedDtsFile(@NonNull File baseDir,
                                           @NonNull String relPath,
                                           @NonNull List<File> out,
                                           @NonNull Set<String> seen) {
        File resolved = resolveDtsCandidateFile(baseDir, relPath);
        if (resolved == null) return;
        String key;
        try {
            key = resolved.getCanonicalPath();
        } catch (Exception e) {
            key = resolved.getAbsolutePath();
        }
        if (seen.add(key)) {
            out.add(resolved);
        }
    }

    @Nullable
    private static File resolveDtsCandidateFile(@NonNull File baseDir, @NonNull String relPath) {
        if (baseDir == null || relPath == null || relPath.trim().isEmpty()) {
            return null;
        }
        String clean = relPath.trim();
        File direct = new File(baseDir, clean);
        if (direct.exists() && direct.isFile()) {
            return direct;
        }
        if (!isDtsPath(clean)) {
            // Map ESM/CJS extensions referenced by NodeNext declarations (e.g. ./foo.js -> ./foo.d.ts)
            String stem = clean;
            if (clean.endsWith(".js") || clean.endsWith(".mjs") || clean.endsWith(".cjs")) {
                stem = clean.substring(0, clean.lastIndexOf('.'));
            }
            String[] exts = {".d.ts", ".d.mts", ".d.cts"};
            for (String ext : exts) {
                File candidate = new File(baseDir, stem + ext);
                if (candidate.exists() && candidate.isFile()) {
                    return candidate;
                }
            }
            File dirTarget = new File(baseDir, clean);
            if (dirTarget.exists() && dirTarget.isDirectory()) {
                for (String ext : exts) {
                    File indexCandidate = new File(dirTarget, "index" + ext);
                    if (indexCandidate.exists() && indexCandidate.isFile()) {
                        return indexCandidate;
                    }
                }
            }
        }
        return null;
    }

    private static void parseDtsPackage(@NonNull String packageName,
                                        @NonNull List<File> entryFiles,
                                        @NonNull List<CompletionItem> members,
                                        @NonNull List<CompletionItem> exports) {
        Set<String> seenMembers = new HashSet<>();
        Set<String> seenExports = new HashSet<>();
        Set<String> visitedPaths = new HashSet<>();
        Queue<DtsQueueEntry> toProcess = new ArrayDeque<>();
        for (File entry : entryFiles) {
            if (entry != null) {
                toProcess.add(new DtsQueueEntry(entry, 0));
            }
        }

        while (!toProcess.isEmpty() && visitedPaths.size() < MAX_DTS_FILES) {
            DtsQueueEntry currEntry = toProcess.poll();
            if (currEntry == null) continue;
            File curr = currEntry.file;

            String path;
            try {
                path = curr.getCanonicalPath();
            } catch (Exception e) {
                path = curr.getAbsolutePath();
            }
            if (!curr.exists() || !curr.isFile() || !visitedPaths.add(path)) {
                continue;
            }

            String content = readFileContent(curr);
            if (content == null || content.isEmpty()) {
                continue;
            }

            parseDtsContent(packageName, content, seenMembers, seenExports, members, exports);

            if (currEntry.depth >= MAX_DTS_DEPTH) {
                continue;
            }

            File parentDir = curr.getParentFile();
            if (parentDir == null) {
                continue;
            }
            int nextDepth = currEntry.depth + 1;

            // Follow /// <reference path="..." /> directives
            Matcher refMatcher = PAT_REFERENCE_PATH.matcher(content);
            while (refMatcher.find()) {
                String rel = refMatcher.group(1);
                File refFile = resolveDtsCandidateFile(parentDir, rel);
                if (refFile != null) {
                    toProcess.add(new DtsQueueEntry(refFile, nextDepth));
                }
            }

            // Follow export * from './...', export { ... } from './...', and relative import ... from './...'
            Matcher expFromMatcher = PAT_EXPORT_FROM.matcher(content);
            while (expFromMatcher.find()) {
                String rel = expFromMatcher.group(1);
                if (rel != null && rel.startsWith(".")) {
                    File expFile = resolveDtsCandidateFile(parentDir, rel);
                    if (expFile != null) {
                        toProcess.add(new DtsQueueEntry(expFile, nextDepth));
                    }
                }
            }

            Matcher sideEffectMatcher = PAT_SIDE_EFFECT_IMPORT.matcher(content);
            while (sideEffectMatcher.find()) {
                String rel = sideEffectMatcher.group(1);
                if (rel != null && rel.startsWith(".")) {
                    File impFile = resolveDtsCandidateFile(parentDir, rel);
                    if (impFile != null) {
                        toProcess.add(new DtsQueueEntry(impFile, nextDepth));
                    }
                }
            }
        }
    }

    private static void parseDtsContent(String packageName,
                                        String content,
                                        Set<String> seenMembers,
                                        Set<String> seenExports,
                                        List<CompletionItem> members,
                                        List<CompletionItem> exports) {
        String detail = packageName + " (npm)";

        // 1. Exported functions
        Matcher fnMatcher = PAT_EXPORT_FUNC.matcher(content);
        while (fnMatcher.find()) {
            String name = fnMatcher.group(1);
            if (SymbolSyntaxUtils.isValidJsIdentifier(name) && seenExports.add(name)) {
                String sig = extractMethodSignature(content.substring(fnMatcher.start()), name);
                CompletionItem item = buildNormalizedNpmItem(name, name + "(|)", CompletionItem.Type.FUNCTION,
                        sig != null ? CompletionPresentationNormalizer.extractInlineParams(sig, name) : "()",
                        packageName, sig);
                exports.add(item);
                if (seenMembers.add(name)) {
                    members.add(item);
                }
            }
        }

        // 1b. Exported classes
        Matcher classMatcher = PAT_EXPORT_CLASS.matcher(content);
        while (classMatcher.find()) {
            String name = classMatcher.group(1);
            if (SymbolSyntaxUtils.isValidJsIdentifier(name) && seenExports.add(name)) {
                CompletionItem item = buildNormalizedNpmItem(name, name, CompletionItem.Type.FUNCTION,
                        null, packageName, null);
                exports.add(item);
                if (seenMembers.add(name)) {
                    members.add(item);
                }
            }
        }

        // 2. Exported variables / constants
        Matcher varMatcher = PAT_EXPORT_VAR.matcher(content);
        while (varMatcher.find()) {
            String name = varMatcher.group(1);
            if (SymbolSyntaxUtils.isValidJsIdentifier(name) && seenExports.add(name)) {
                CompletionItem item = buildNormalizedNpmItem(name, name, CompletionItem.Type.VALUE,
                        null, packageName, null);
                exports.add(item);
                if (seenMembers.add(name)) {
                    members.add(item);
                }
            }
        }

        // 2b. Export default identifier
        Matcher defaultMatcher = PAT_EXPORT_DEFAULT.matcher(content);
        while (defaultMatcher.find()) {
            String name = defaultMatcher.group(1);
            if (SymbolSyntaxUtils.isValidJsIdentifier(name)
                    && !"function".equals(name) && !"class".equals(name)
                    && seenExports.add(name)) {
                CompletionItem item = buildNormalizedNpmItem(name, name, CompletionItem.Type.VALUE,
                        null, packageName, null);
                exports.add(item);
                if (seenMembers.add(name)) {
                    members.add(item);
                }
            }
        }

        // 3. Line-by-line inspection of interface/class member signatures
        String[] lines = content.split("\n");
        boolean insideBlock = false;
        int braceDepth = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")) {
                continue;
            }

            if (!insideBlock && PAT_INTERFACE_OR_CLASS.matcher(trimmed).find()) {
                insideBlock = true;
            }

            if (insideBlock) {
                for (int i = 0; i < trimmed.length(); i++) {
                    char c = trimmed.charAt(i);
                    if (c == '{') braceDepth++;
                    else if (c == '}') braceDepth--;
                }

                if (braceDepth <= 0) {
                    insideBlock = false;
                    braceDepth = 0;
                    continue;
                }

                // Check method pattern: calculate(...): ... or debounce<...>(...): ...
                Matcher methodMatcher = PAT_MEMBER_METHOD.matcher(trimmed);
                if (methodMatcher.find()) {
                    String memName = methodMatcher.group(1);
                    if (SymbolSyntaxUtils.isValidJsIdentifier(memName)
                            && !"constructor".equals(memName) && !"new".equals(memName)) {
                        String sig = extractMethodSignature(trimmed, memName);
                        String inline = sig != null
                                ? CompletionPresentationNormalizer.extractInlineParams(sig, memName)
                                : "()";
                        if (seenMembers.add(memName)) {
                            members.add(buildNormalizedNpmItem(memName, memName + "(|)",
                                    CompletionItem.Type.FUNCTION, inline, packageName, sig));
                        }
                        if (seenExports.add(memName)) {
                            exports.add(buildNormalizedNpmItem(memName, memName + "(|)",
                                    CompletionItem.Type.FUNCTION, inline, packageName, sig));
                        }
                    }
                    continue;
                }

                // Check property pattern: defaults?: ... or VERSION: string
                Matcher propMatcher = PAT_MEMBER_PROP.matcher(trimmed);
                if (propMatcher.find()) {
                    String memName = propMatcher.group(1);
                    if (SymbolSyntaxUtils.isValidJsIdentifier(memName)) {
                        String propType = propMatcher.group(2).trim();
                        if (propType.endsWith(";")) propType = propType.substring(0, propType.length() - 1).trim();
                        String inlineType = !propType.isEmpty() ? ": " + propType : null;
                        if (seenMembers.add(memName)) {
                            members.add(buildNormalizedNpmItem(memName, memName,
                                    CompletionItem.Type.VALUE, inlineType, packageName,
                                    !propType.isEmpty() ? propType : null));
                        }
                        if (seenExports.add(memName)) {
                            exports.add(buildNormalizedNpmItem(memName, memName,
                                    CompletionItem.Type.VALUE, inlineType, packageName,
                                    !propType.isEmpty() ? propType : null));
                        }
                    }
                }
            }
        }
    }

    private static void parseJsPackage(@NonNull File projectRoot,
                                       @NonNull String packageName,
                                       @NonNull List<CompletionItem> members,
                                       @NonNull List<CompletionItem> exports) {
        File pkgDir = new File(projectRoot, "node_modules/" + packageName);
        if (!pkgDir.exists() || !pkgDir.isDirectory()) {
            return;
        }

        Set<String> seenMembers = new HashSet<>();
        Set<String> seenExports = new HashSet<>();
        String detail = packageName + " (npm)";

        // 1. Extract exported functions and classes from the main .js/.mjs entry point via SymbolExtractor
        File mainJs = resolveJsMainFile(pkgDir, packageName);
        if (mainJs != null && mainJs.exists() && mainJs.isFile()) {
            String content = readFileContent(mainJs);
            if (content != null && !content.isEmpty()) {
                extractJsExportsWithSymbolExtractor(packageName, mainJs, content, seenMembers, seenExports, members, exports);
                parseJsContent(packageName, content, seenMembers, seenExports, members, exports);
            }
        }

        // 2. Scan individual JS/MJS helper files in package root (e.g. lodash/debounce.js, throttle.js)
        File[] files = pkgDir.listFiles();
        if (files != null) {
            for (File f : files) {
                String fileName = f.getName();
                int extLen = fileName.endsWith(".mjs") ? 4 : (fileName.endsWith(".js") ? 3 : 0);
                if (f.isFile() && extLen > 0) {
                    String baseName = fileName.substring(0, fileName.length() - extLen);
                    if (SymbolSyntaxUtils.isValidJsIdentifier(baseName)
                            && !"index".equals(baseName) && !"main".equals(baseName)
                            && !packageName.equalsIgnoreCase(baseName)) {
                        String fnSig = extractJsFileSignature(f);
                        if (seenExports.add(baseName)) {
                            String inline = fnSig != null
                                    ? CompletionPresentationNormalizer.extractInlineParams(fnSig, baseName)
                                    : "()";
                            CompletionItem item = buildNormalizedNpmItem(baseName, baseName + "(|)",
                                    CompletionItem.Type.FUNCTION, inline, packageName, fnSig);
                            exports.add(item);
                            if (seenMembers.add(baseName)) {
                                members.add(item);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void extractJsExportsWithSymbolExtractor(@NonNull String packageName,
                                                            @NonNull File entryFile,
                                                            @NonNull String content,
                                                            @NonNull Set<String> seenMembers,
                                                            @NonNull Set<String> seenExports,
                                                            @NonNull List<CompletionItem> members,
                                                            @NonNull List<CompletionItem> exports) {
        try {
            String detail = packageName + " (npm)";
            TextSnapshot snapshot = new TextSnapshot(entryFile.getAbsolutePath(), 1, "javascript", content);
            List<IndexSymbolEntry> exportedEntries = SymbolExtractor.extractIndexEntries(snapshot, entryFile.getName(), 0);
            List<SymbolEntry> astSymbols = SymbolExtractor.extractSymbols(snapshot);

            Map<String, SymbolEntry> symbolByName = new HashMap<>();
            for (SymbolEntry sym : astSymbols) {
                if (sym != null && sym.name != null && !symbolByName.containsKey(sym.name)) {
                    symbolByName.put(sym.name, sym);
                }
            }

            for (IndexSymbolEntry entry : exportedEntries) {
                if (entry == null || entry.getKind() != IndexSymbolEntry.KIND_JS_EXPORT) {
                    continue;
                }
                String name = entry.getName();
                if (!SymbolSyntaxUtils.isValidJsIdentifier(name)
                        || "function".equals(name)
                        || "class".equals(name)) {
                    continue;
                }
                SymbolEntry sym = symbolByName.get(name);
                if (sym == null) {
                    continue;
                }
                if (sym.kind != SymbolEntry.KIND_FUNCTION && sym.kind != SymbolEntry.KIND_CLASS) {
                    continue;
                }
                if (seenExports.add(name)) {
                    String sig = null;
                    String displaySig = IndexSymbolEntry.extractSignature(entry.getDetail());
                    if (sym.kind == SymbolEntry.KIND_FUNCTION && displaySig != null
                            && !displaySig.isEmpty()
                            && !"Export".equals(displaySig)
                            && !"Default Export".equals(displaySig)) {
                        sig = displaySig;
                    } else if (sym.detail != null && !sym.detail.isEmpty()) {
                        sig = "(" + sym.detail + ")";
                    }
                    String insertText = sym.kind == SymbolEntry.KIND_CLASS ? name : (name + "(|)");
                    String inline = sig != null
                            ? CompletionPresentationNormalizer.extractInlineParams(sig, name)
                            : (sym.kind == SymbolEntry.KIND_FUNCTION ? "()" : null);
                    CompletionItem item = buildNormalizedNpmItem(name, insertText, CompletionItem.Type.FUNCTION,
                            inline, packageName, sig);
                    exports.add(item);
                    if (seenMembers.add(name)) {
                        members.add(item);
                    }
                }
            }
        } catch (Exception ignored) {
            // Fall back cleanly to pattern matching when malformed JS prevents AST parsing.
        }
    }

    @Nullable
    private static File resolveJsMainFile(@NonNull File pkgDir, @NonNull String packageName) {
        File pkgJson = new File(pkgDir, "package.json");
        List<String> candidates = new ArrayList<>();
        if (pkgJson.exists()) {
            try {
                String content = PlatformFileOps.readFile(pkgJson);
                if (content != null) {
                    JSONObject json = new JSONObject(content);
                    if (json.has("exports")) {
                        collectJsExportEntries(json.opt("exports"), candidates);
                    }
                    addNonEmptyPath(json.optString("module", null), candidates);
                    addNonEmptyPath(json.optString("main", null), candidates);
                }
            } catch (Exception ignored) {
            }
        }

        for (String rel : candidates) {
            File candidate = resolveJsCandidateFile(pkgDir, rel);
            if (candidate != null) return candidate;
        }

        String[] defaults = {"index.mjs", "index.js", packageName + ".mjs", packageName + ".js"};
        for (String def : defaults) {
            File candidate = new File(pkgDir, def);
            if (candidate.exists() && candidate.isFile()) return candidate;
        }
        return null;
    }

    private static void collectJsExportEntries(@Nullable Object exportsNode, @NonNull List<String> out) {
        if (exportsNode instanceof String) {
            String path = ((String) exportsNode).trim();
            if (!path.isEmpty() && !path.contains("*")) {
                out.add(path);
            }
            return;
        }
        if (exportsNode instanceof JSONArray) {
            JSONArray arr = (JSONArray) exportsNode;
            for (int i = 0; i < arr.length(); i++) {
                collectJsExportEntries(arr.opt(i), out);
            }
            return;
        }
        if (exportsNode instanceof JSONObject) {
            JSONObject obj = (JSONObject) exportsNode;
            if (obj.has(".")) {
                collectJsExportEntries(obj.opt("."), out);
            }
            String[] conditions = {"import", "module", "default", "node", "require"};
            for (String cond : conditions) {
                if (obj.has(cond)) {
                    collectJsExportEntries(obj.opt(cond), out);
                }
            }
        }
    }

    @Nullable
    private static File resolveJsCandidateFile(@NonNull File pkgDir, @NonNull String relPath) {
        if (relPath == null || relPath.trim().isEmpty()) return null;
        String clean = relPath.trim();
        File direct = new File(pkgDir, clean);
        if (direct.exists() && direct.isFile()) return direct;
        String[] exts = {".mjs", ".js"};
        for (String ext : exts) {
            File withExt = new File(pkgDir, clean + ext);
            if (withExt.exists() && withExt.isFile()) return withExt;
        }
        if (direct.exists() && direct.isDirectory()) {
            for (String idx : new String[]{"index.mjs", "index.js"}) {
                File indexFile = new File(direct, idx);
                if (indexFile.exists() && indexFile.isFile()) return indexFile;
            }
        }
        return null;
    }

    private static void parseJsContent(String packageName,
                                       String content,
                                       Set<String> seenMembers,
                                       Set<String> seenExports,
                                       List<CompletionItem> members,
                                       List<CompletionItem> exports) {
        // Match member attachments: lodash.debounce = ... or exports.debounce = ... or _.debounce = ...
        Matcher propAssignMatcher = PAT_JS_PROP_ASSIGN.matcher(content);
        while (propAssignMatcher.find()) {
            String name = propAssignMatcher.group(1);
            if (SymbolSyntaxUtils.isValidJsIdentifier(name) && seenExports.add(name)) {
                CompletionItem item = buildNormalizedNpmItem(name, name + "(|)", CompletionItem.Type.FUNCTION,
                        "()", packageName, null);
                exports.add(item);
                if (seenMembers.add(name)) {
                    members.add(item);
                }
            }
        }

        // Match named exports: export function foo(...) or export const bar = ...
        Matcher esExportMatcher = PAT_JS_ES_EXPORT.matcher(content);
        while (esExportMatcher.find()) {
            String name = esExportMatcher.group(1);
            if (SymbolSyntaxUtils.isValidJsIdentifier(name) && seenExports.add(name)) {
                CompletionItem item = buildNormalizedNpmItem(name, name + "(|)", CompletionItem.Type.FUNCTION,
                        "()", packageName, null);
                exports.add(item);
                if (seenMembers.add(name)) {
                    members.add(item);
                }
            }
        }
    }

    private static CompletionItem buildNormalizedNpmItem(@NonNull String name,
                                                         @NonNull String insertText,
                                                         @NonNull CompletionItem.Type type,
                                                         @Nullable String inlineHint,
                                                         @Nullable String packageName,
                                                         @Nullable String fullSignature) {
        CompletionItem item = new CompletionItem(name, insertText, "", type, 0);
        if (packageName != null && !packageName.isEmpty()) {
            CompletionPresentationNormalizer.applyOrigin(item, inlineHint, packageName);
        } else {
            CompletionPresentationNormalizer.applyInlineAndKind(item, inlineHint, "npm.package");
        }
        if (fullSignature != null && !fullSignature.isEmpty()) {
            item.setDoc(fullSignature);
        }
        return item;
    }

    private static synchronized void saveDependencyToCache(@NonNull File projectRoot,
                                                           @NonNull String packageName,
                                                           @NonNull List<CompletionItem> members,
                                                           @NonNull List<CompletionItem> exports) {
        File cacheFile = WorkspaceStoragePaths.depsSymbolsFile(projectRoot);
        JSONObject root = new JSONObject();
        if (cacheFile.exists()) {
            try {
                String existing = PlatformFileOps.readFile(cacheFile);
                if (existing != null) {
                    JSONObject parsed = new JSONObject(existing);
                    if (parsed.optInt(CACHE_VERSION_KEY, 1) == CACHE_FORMAT_VERSION) {
                        root = parsed;
                    }
                }
            } catch (Exception ignored) {
            }
        }

        try {
            root.put(CACHE_VERSION_KEY, CACHE_FORMAT_VERSION);
            JSONObject pkgObj = new JSONObject();
            pkgObj.put("members", serializeItems(members));
            pkgObj.put("exports", serializeItems(exports));
            root.put(packageName, pkgObj);

            File parent = cacheFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            PlatformFileOps.writeFile(cacheFile, root.toString(2));
        } catch (Exception ignored) {
        }
    }

    private static JSONArray serializeItems(List<CompletionItem> items) {
        JSONArray arr = new JSONArray();
        if (items == null) return arr;
        for (CompletionItem item : items) {
            JSONObject obj = new JSONObject();
            try {
                obj.put("label", item.getLabel());
                obj.put("insertText", item.getInsertText());
                obj.put("detail", item.getDetail());
                obj.put("type", item.getType() != null ? item.getType().name() : "VALUE");
                CompletionItemLabelDetails ld = item.getLabelDetails();
                if (ld != null) {
                    if (ld.detail != null && !ld.detail.isEmpty()) obj.put("inlineDetail", ld.detail);
                    if (ld.description != null && !ld.description.isEmpty()) obj.put("description", ld.description);
                }
                if (item.getDocumentation() != null && !item.getDocumentation().isEmpty()) {
                    obj.put("doc", item.getDocumentation());
                }
                arr.put(obj);
            } catch (Exception ignored) {
            }
        }
        return arr;
    }

    private static List<CompletionItem> deserializeItems(JSONArray arr) {
        if (arr == null) return Collections.emptyList();
        List<CompletionItem> list = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String label = obj.optString("label", "");
            String insertText = obj.optString("insertText", label);
            String detail = obj.optString("detail", "");
            String typeStr = obj.optString("type", "VALUE");
            CompletionItem.Type type;
            try {
                type = CompletionItem.Type.valueOf(typeStr);
            } catch (Exception e) {
                type = CompletionItem.Type.VALUE;
            }
            if (!label.isEmpty()) {
                CompletionItem item = new CompletionItem(label, insertText, detail, type, 0);
                String inlineDetail = obj.optString("inlineDetail", "");
                String desc = obj.optString("description", detail);
                CompletionPresentationNormalizer.applyOrigin(item,
                        inlineDetail.isEmpty() ? null : inlineDetail,
                        desc.isEmpty() ? null : desc);
                String doc = obj.optString("doc", "");
                if (!doc.isEmpty()) {
                    item.setDoc(doc);
                }
                list.add(item);
            }
        }
        return list;
    }

    @Nullable
    private static String readFileContent(File file) {
        if (!file.exists() || file.length() > 1024 * 1024) return null; // Cap at 1MB
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                sb.append(buffer, 0, read);
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    public static String extractMethodSignature(String line, String name) {
        if (line == null || name == null) return null;
        int nameIdx = line.indexOf(name);
        if (nameIdx == -1) return null;
        int openParen = line.indexOf('(', nameIdx + name.length());
        if (openParen == -1) return null;
        int closeParen = findMatchingParen(line, openParen);
        if (closeParen == -1) return null;
        String params = line.substring(openParen, closeParen + 1).trim();
        String retType = "";
        int colon = line.indexOf(':', closeParen);
        if (colon != -1) {
            int end = line.indexOf(';', colon);
            if (end == -1) end = line.indexOf('{', colon);
            if (end == -1) end = line.length();
            retType = ": " + line.substring(colon + 1, end).trim();
        }
        return params + retType;
    }

    private static int findMatchingParen(String s, int openIdx) {
        int depth = 0;
        boolean inStr = false;
        char quote = 0;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == quote && s.charAt(i - 1) != '\\') inStr = false;
            } else if (c == '\'' || c == '"' || c == '`') {
                inStr = true;
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    @Nullable
    private static String extractJsFileSignature(File file) {
        if (!file.exists() || !file.isFile()) return null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            char[] buffer = new char[2048];
            int read = reader.read(buffer);
            if (read <= 0) return null;
            String snippet = new String(buffer, 0, read);
            Pattern fnPat = Pattern.compile("function\\s*(?:[a-zA-Z0-9_$]+)?\\s*\\(([^)]*)\\)");
            Matcher m = fnPat.matcher(snippet);
            if (m.find()) {
                String params = m.group(1).trim();
                return "(" + params + ")";
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
