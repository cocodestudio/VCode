package com.cocode.vcode.ide.core.autocomplete;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Unified autocomplete provider for cross-language filesystem paths and unquoted .gitignore rules.
 * Handles directory traversals (./, ../, nested subdirectories, and workspace-relative roots),
 * trailing slash appending for continuous navigation, and in-memory VFS querying.
 */
public class PathAutoCompleteEngine extends AutoCompleteEngine {

    public interface PathFilter {
        boolean isAllowed(File file, boolean isDirectory);

        default int getPriority(File file, boolean isDirectory) {
            return isDirectory ? 10 : 0;
        }
    }

    public static final Set<String> PURE_IMAGE_EXTS = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "svg", "webp", "gif", "ico", "avif", "bmp"
    ));
    public static final Set<String> AUDIO_EXTS = new HashSet<>(Arrays.asList(
            "mp3", "wav", "ogg", "m4a", "flac", "aac", "opus", "weba"
    ));
    public static final Set<String> VIDEO_EXTS = new HashSet<>(Arrays.asList(
            "mp4", "webm", "ogg", "mov", "mkv", "m4v"
    ));
    public static final Set<String> TRACK_EXTS = new HashSet<>(Arrays.asList(
            "vtt", "srt"
    ));
    public static final Set<String> IMAGE_MEDIA_EXTS = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "svg", "webp", "gif", "ico", "avif", "bmp", "mp4", "mp3", "wav", "webm", "ogg"
    ));
    public static final Set<String> STYLESHEET_EXTS = new HashSet<>(Arrays.asList(
            "css", "scss", "less", "ico", "png"
    ));
    public static final Set<String> SCRIPT_EXTS = new HashSet<>(Arrays.asList(
            "js", "ts", "jsx", "tsx", "mjs", "cjs", "json", "vue"
    ));
    public static final Set<String> CSS_URL_EXTS = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "svg", "webp", "gif", "woff", "woff2", "ttf", "otf", "eot", "css", "scss"
    ));
    public static final Set<String> CSS_IMPORT_EXTS = new HashSet<>(Arrays.asList(
            "css", "scss"
    ));
    public static final Set<String> MARKDOWN_DOC_EXTS = new HashSet<>(Arrays.asList(
            "md", "markdown", "png", "jpg", "jpeg", "svg", "webp", "gif", "ico", "avif", "pdf"
    ));
    public static final Set<String> HYPERLINK_EXTS = new HashSet<>(Arrays.asList(
            "html", "htm", "md"
    ));
    public static final Set<String> WEB_ASSET_EXTS = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "svg", "webp", "gif", "ico", "avif", "bmp",
            "css", "scss", "less", "woff", "woff2", "ttf", "otf", "eot",
            "mp3", "wav", "ogg", "mp4", "webm", "json", "wasm"
    ));

    private File workspaceRoot;

    public PathAutoCompleteEngine() {
        super();
    }

    /**
     * Kept for source compatibility while the platform layer has no Android Context dependency.
     */
    public PathAutoCompleteEngine(Object ignoredContext) {
        this();
    }

    @Override
    protected String getLanguageId() {
        return "plaintext";
    }

    @Override
    public String getTriggerCharacters() {
        return "/\\.\"'(=";
    }

    @Override
    public void setCurrentFile(File file) {
        super.setCurrentFile(file);
        if (workspaceRoot != null && !isWithinDirectory(file, workspaceRoot)) {
            this.workspaceRoot = null;
        }
    }

    public File getCurrentFile() {
        return currentFile;
    }

    public void setWorkspaceRoot(File root) {
        this.workspaceRoot = root;
    }

    public File getWorkspaceRoot() {
        if (workspaceRoot != null && workspaceRoot.exists()) return workspaceRoot;
        if (currentFile != null) {
            try {
                File root = PlatformFileOps.resolveProjectRoot(currentFile);
                if (root != null) {
                    workspaceRoot = root;
                    return root;
                }
            } catch (Throwable ignored) {
            }
            return currentFile.getParentFile();
        }
        return null;
    }

    public boolean isGitIgnoreFile() {
        if (currentFile == null) return false;
        String name = currentFile.getName().toLowerCase(Locale.ROOT);
        return name.equals(".gitignore") || name.endsWith(".gitignore");
    }

    @Override
    public List<CompletionItem> getSuggestions(String fullText, int cursorPos) {
        if (currentFile == null || fullText == null || cursorPos < 0 || cursorPos > fullText.length()) {
            return Collections.emptyList();
        }

        if (isGitIgnoreFile()) {
            return getGitIgnoreSuggestions(fullText, cursorPos);
        }

        PathContext ctx = extractPathContext(fullText, cursorPos);
        if (ctx == null) {
            return Collections.emptyList();
        }

        PathFilter filter = resolveFilterForContext(ctx);
        return getSuggestionsForPath(ctx.path, filter);
    }

    public List<CompletionItem> getSuggestionsForPath(String typedPath) {
        return getSuggestionsForPath(typedPath, null);
    }

    /**
     * Resolves path suggestions for an explicitly extracted path string.
     */
    public List<CompletionItem> getSuggestionsForPath(String typedPath, PathFilter filter) {
        if (currentFile == null) return Collections.emptyList();

        File projectRoot = getWorkspaceRoot();
        File fileParent = currentFile.getParentFile();
        File baseDir = fileParent != null ? fileParent : projectRoot;
        if (baseDir == null || !baseDir.exists()) return Collections.emptyList();

        String path = (typedPath != null) ? typedPath.replace('\\', '/') : "";

        // Strip enclosing quotes if accidentally passed by caller
        if ((path.startsWith("\"") && path.endsWith("\"")) || (path.startsWith("'") && path.endsWith("'"))) {
            if (path.length() >= 2) path = path.substring(1, path.length() - 1);
        } else if (path.startsWith("\"") || path.startsWith("'")) {
            path = path.substring(1);
        }

        boolean isSingleDot = ".".equals(path);
        File searchDir;
        String filterPrefix;
        int itemReplaceLength;
        int lastSlash = path.lastIndexOf('/');

        if (isSingleDot) {
            // Typing '.' lists folder contents without filtering out non-dot files, replacing the dot on selection
            searchDir = baseDir;
            filterPrefix = "";
            itemReplaceLength = 1;
        } else if (path.startsWith("/")) {
            searchDir = (projectRoot != null) ? projectRoot : baseDir;
            if (lastSlash > 0) {
                String dirPart = path.substring(1, lastSlash);
                filterPrefix = path.substring(lastSlash + 1);
                searchDir = resolvePathSegments(searchDir, dirPart, projectRoot);
            } else {
                filterPrefix = path.substring(1);
            }
            itemReplaceLength = filterPrefix.length();
        } else if (lastSlash != -1) {
            String dirPart = path.substring(0, lastSlash);
            filterPrefix = path.substring(lastSlash + 1);
            searchDir = resolvePathSegments(baseDir, dirPart, projectRoot);
            if ((searchDir == null || !searchDir.exists()) && projectRoot != null && !isSameCanonical(baseDir, projectRoot)) {
                searchDir = resolvePathSegments(projectRoot, dirPart, projectRoot);
            }
            itemReplaceLength = filterPrefix.length();
        } else {
            filterPrefix = path;
            searchDir = baseDir;
            itemReplaceLength = filterPrefix.length();
        }

        boolean isDotPrefix = ".".equals(filterPrefix);
        if (isDotPrefix) {
            filterPrefix = "";
            itemReplaceLength = 1;
        }

        if (searchDir == null || !searchDir.exists() || !searchDir.isDirectory()
                || (projectRoot != null && !isWithinDirectory(searchDir, projectRoot))) {
            return Collections.emptyList();
        }

        boolean isGitIgnore = isGitIgnoreFile();
        boolean includeHidden = isGitIgnore || isSingleDot || isDotPrefix || (filterPrefix != null && filterPrefix.startsWith("."));
        List<File> files = listDirectoryEntries(searchDir, includeHidden, true);

        if (files.isEmpty()) {
            if (lastSlash == -1 && !filterPrefix.isEmpty() && projectRoot != null) {
                return searchProjectFilesRecursively(projectRoot, baseDir, filterPrefix, filter);
            }
            return Collections.emptyList();
        }

        String lowerPrefix = filterPrefix.toLowerCase(Locale.ROOT);
        List<CompletionItem> candidates = new ArrayList<>();

        for (File f : files) {
            String name = f.getName();
            if (name.equals(".") || name.equals("..")) continue;
            if (isInternalDirectory(name)) continue;
            if (!includeHidden && name.startsWith(".")) continue;

            if (!f.isDirectory() && currentFile != null && f.getAbsolutePath().equals(currentFile.getAbsolutePath())) {
                continue;
            }

            boolean isDir = f.isDirectory();
            if (filter != null && !filter.isAllowed(f, isDir)) {
                continue;
            }

            String lowerName = name.toLowerCase(Locale.ROOT);
            if (!lowerPrefix.isEmpty() && !lowerName.startsWith(lowerPrefix)) {
                continue;
            }

            if (isDir) {
                String completionText = name + "/";
                CompletionItem item = new CompletionItem(
                        completionText,
                        completionText,
                        "",
                        CompletionItem.Type.FOLDER,
                        0
                );
                CompletionPresentationNormalizer.applyKind(item, "path.folder");
                item.setReplaceLength(itemReplaceLength);
                item.setSortScore(1500); // Prioritize folders above plain files
                item.setCommitTriggerReRequest(true);
                candidates.add(item);
            } else {
                String completionText = name;
                String detail = getFileSizeHint(f);
                int priority = filter != null ? filter.getPriority(f, false) : 0;
                CompletionItem item = new CompletionItem(
                        completionText,
                        completionText,
                        detail,
                        CompletionItem.Type.FILE,
                        0
                );
                if (detail != null && !detail.isEmpty()) {
                    CompletionPresentationNormalizer.applyOrigin(item, null, detail);
                } else {
                    CompletionPresentationNormalizer.applyKind(item, "path.file");
                }
                item.setReplaceLength(itemReplaceLength);
                item.setSortScore(priority * 100);
                candidates.add(item);
            }
        }

        // Tier 2: Fuzzy fallback if strict prefix returned no items
        if (candidates.isEmpty() && !lowerPrefix.isEmpty()) {
            for (File f : files) {
                String name = f.getName();
                if (name.equals(".") || name.equals("..")) continue;
                if (isInternalDirectory(name)) continue;
                if (!includeHidden && name.startsWith(".")) continue;

                if (!f.isDirectory() && currentFile != null && f.getAbsolutePath().equals(currentFile.getAbsolutePath())) {
                    continue;
                }
                boolean isDir = f.isDirectory();
                if (filter != null && !filter.isAllowed(f, isDir)) continue;

                int score = computeFuzzyScore(name, lowerPrefix);
                if (score > 0) {
                    if (isDir) {
                        String completionText = name + "/";
                        CompletionItem item = new CompletionItem(
                                completionText,
                                completionText,
                                "",
                                CompletionItem.Type.FOLDER,
                                0
                        );
                        CompletionPresentationNormalizer.applyKind(item, "path.folder");
                        item.setReplaceLength(itemReplaceLength);
                        item.setSortScore(score + 1500);
                        item.setCommitTriggerReRequest(true);
                        candidates.add(item);
                    } else {
                        String completionText = name;
                        String detail = getFileSizeHint(f);
                        CompletionItem item = new CompletionItem(
                                completionText,
                                completionText,
                                detail,
                                CompletionItem.Type.FILE,
                                0
                        );
                        if (detail != null && !detail.isEmpty()) {
                            CompletionPresentationNormalizer.applyOrigin(item, null, detail);
                        } else {
                            CompletionPresentationNormalizer.applyKind(item, "path.file");
                        }
                        item.setReplaceLength(itemReplaceLength);
                        item.setSortScore(score);
                        candidates.add(item);
                    }
                }
            }
        }

        // If still empty and no slash was typed, try recursive search across workspace
        if (candidates.isEmpty() && lastSlash == -1 && !filterPrefix.isEmpty() && projectRoot != null) {
            return searchProjectFilesRecursively(projectRoot, baseDir, filterPrefix, filter);
        }

        Collections.sort(candidates, (a, b) -> {
            boolean aDir = a.getType() == CompletionItem.Type.FOLDER;
            boolean bDir = b.getType() == CompletionItem.Type.FOLDER;
            if (aDir != bDir) return aDir ? -1 : 1;
            if (a.getSortScore() != b.getSortScore()) {
                return Integer.compare(b.getSortScore(), a.getSortScore());
            }
            return a.getLabel().compareToIgnoreCase(b.getLabel());
        });

        return candidates.size() > 50 ? candidates.subList(0, 50) : candidates;
    }

    private List<CompletionItem> getGitIgnoreSuggestions(String fullText, int cursorPos) {
        if (fullText == null || cursorPos < 0 || cursorPos > fullText.length()) {
            return Collections.emptyList();
        }

        int lineStart = (cursorPos == 0) ? 0 : fullText.lastIndexOf('\n', cursorPos - 1);
        lineStart = (lineStart == -1) ? 0 : lineStart + 1;
        String lineBefore = fullText.substring(lineStart, cursorPos);
        String trimmed = lineBefore.trim();

        if (trimmed.startsWith("#")) {
            return Collections.emptyList();
        }

        int p = 0;
        while (p < lineBefore.length() && Character.isWhitespace(lineBefore.charAt(p))) {
            p++;
        }
        if (p < lineBefore.length() && lineBefore.charAt(p) == '!') {
            p++;
        }
        String typedPath = lineBefore.substring(p);

        return getSuggestionsForPath(typedPath, null);
    }

    private File resolvePathSegments(File startDir, String dirPart, File boundaryRoot) {
        if (startDir == null) return null;
        if (boundaryRoot != null && !isWithinDirectory(startDir, boundaryRoot)) return null;
        if (dirPart == null || dirPart.isEmpty()) return startDir;
        File current = startDir;
        String[] segments = dirPart.split("/");
        for (String seg : segments) {
            if (seg.isEmpty() || seg.equals(".")) {
                continue;
            }
            if (seg.equals("..")) {
                // Prevent walking above boundaryRoot
                if (boundaryRoot != null && isSameOrAncestor(boundaryRoot, current)) {
                    if (isSameCanonical(boundaryRoot, current)) {
                        return null; // Already at project boundary; cannot traverse to parent
                    }
                }
                File parent = current.getParentFile();
                if (parent == null) {
                    return null;
                }
                current = parent;
            } else {
                current = new File(current, seg);
            }
        }
        if (boundaryRoot != null && !isWithinDirectory(current, boundaryRoot)) {
            return null;
        }
        return current;
    }

    public static boolean isWithinDirectory(File file, File root) {
        if (file == null || root == null) return false;
        try {
            File canonFile = file.getCanonicalFile();
            File canonRoot = root.getCanonicalFile();
            if (canonFile.equals(canonRoot)) return true;
            File p = canonFile.getParentFile();
            while (p != null) {
                if (p.equals(canonRoot)) return true;
                p = p.getParentFile();
            }
            return false;
        } catch (Exception e) {
            String filePath = file.getAbsolutePath().replace('\\', '/').toLowerCase(Locale.ROOT);
            String rootPath = root.getAbsolutePath().replace('\\', '/').toLowerCase(Locale.ROOT);
            if (!rootPath.endsWith("/")) rootPath += "/";
            return filePath.equals(rootPath.substring(0, rootPath.length() - 1)) || filePath.startsWith(rootPath);
        }
    }

    private static boolean isSameCanonical(File a, File b) {
        if (a == null || b == null) return false;
        try {
            return a.getCanonicalFile().equals(b.getCanonicalFile());
        } catch (Exception e) {
            return a.getAbsolutePath().equalsIgnoreCase(b.getAbsolutePath());
        }
    }

    private static boolean isSameOrAncestor(File ancestor, File child) {
        return isWithinDirectory(child, ancestor);
    }

    /**
     * Reads live disk entries when available so externally created files/folders (terminal, git, ADB)
     * surface immediately without waiting on VFS directory cache invalidation.
     */
    private static List<File> listDirectoryEntries(File dir, boolean includeHidden, boolean invalidateVfsCache) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) {
            return Collections.emptyList();
        }
        File[] disk = dir.listFiles();
        if (disk != null) {
            if (invalidateVfsCache) {
                DefaultVirtualFileSystem.getInstance().invalidateDirectory(dir);
            }
            List<File> fresh = new ArrayList<>(disk.length);
            for (File f : disk) {
                String name = f.getName();
                if (!".".equals(name) && !"..".equals(name) && !isInternalDirectory(name)) {
                    fresh.add(f);
                }
            }
            return fresh;
        }
        List<File> cached = DefaultVirtualFileSystem.getInstance().listCachedFiles(dir, includeHidden);
        return cached != null ? cached : Collections.emptyList();
    }

    private static boolean isInternalDirectory(String name) {
        if (name == null || name.isEmpty()) return true;
        return name.equalsIgnoreCase(".git")
                || name.equalsIgnoreCase(".nomedia");
    }

    private List<CompletionItem> searchProjectFilesRecursively(File projectRoot, File baseDir, String prefix, PathFilter filter) {
        List<File> matched = new ArrayList<>();
        collectMatchesRecursively(projectRoot, prefix.toLowerCase(Locale.ROOT), matched, 30, filter);

        List<CompletionItem> items = new ArrayList<>();
        for (File f : matched) {
            if (currentFile != null && f.getAbsolutePath().equals(currentFile.getAbsolutePath())) {
                continue;
            }
            String relPath = getRelativePath(baseDir, f);
            boolean isDir = f.isDirectory();
            String label = f.getName() + (isDir ? "/" : "");
            String insertText = isDir && !relPath.endsWith("/") ? relPath + "/" : relPath;
            String parentDir = CompletionPresentationNormalizer.compactParentDir(relPath);
            CompletionItem ci = new CompletionItem(
                    label,
                    insertText,
                    parentDir,
                    isDir ? CompletionItem.Type.FOLDER : CompletionItem.Type.FILE,
                    0
            );
            if (!parentDir.isEmpty()) {
                CompletionPresentationNormalizer.applyOrigin(ci, null, parentDir);
            } else if (!isDir) {
                String sizeHint = getFileSizeHint(f);
                if (sizeHint != null && !sizeHint.isEmpty()) {
                    CompletionPresentationNormalizer.applyOrigin(ci, null, sizeHint);
                } else {
                    CompletionPresentationNormalizer.applyKind(ci, "path.file");
                }
            } else {
                CompletionPresentationNormalizer.applyKind(ci, "path.folder");
            }
            ci.setReplaceLength(prefix.length());
            ci.setSortScore(isDir ? 1500 : 0);
            if (isDir) {
                ci.setCommitTriggerReRequest(true);
            }
            items.add(ci);
        }

        Collections.sort(items, (a, b) -> {
            boolean aDir = a.getType() == CompletionItem.Type.FOLDER;
            boolean bDir = b.getType() == CompletionItem.Type.FOLDER;
            if (aDir != bDir) return aDir ? -1 : 1;
            if (a.getSortScore() != b.getSortScore()) {
                return Integer.compare(b.getSortScore(), a.getSortScore());
            }
            return a.getLabel().compareToIgnoreCase(b.getLabel());
        });

        return items;
    }

    private void collectMatchesRecursively(File dir, String query, List<File> results, int limit, PathFilter filter) {
        if (dir == null || results.size() >= limit) return;
        boolean isQueryDot = query.startsWith(".");
        List<File> files = listDirectoryEntries(dir, isQueryDot, false);
        if (files.isEmpty()) return;

        for (File f : files) {
            String name = f.getName();
            if (name.equals(".") || name.equals("..")) continue;
            if (isInternalDirectory(name)) continue;
            if (name.startsWith(".") && !isQueryDot) continue;
            boolean isDir = f.isDirectory();
            if (filter != null && !filter.isAllowed(f, isDir)) continue;

            if (name.toLowerCase(Locale.ROOT).startsWith(query)) {
                results.add(f);
                if (results.size() >= limit) return;
            }

            if (isDir) {
                collectMatchesRecursively(f, query, results, limit, filter);
            }
        }
    }

    public static String getRelativePath(File baseDir, File target) {
        if (baseDir == null || target == null) return target != null ? target.getName() : "";
        String basePathStr = baseDir.getAbsolutePath().replace('\\', '/');
        String targetPathStr = target.getAbsolutePath().replace('\\', '/');

        String[] basePath = basePathStr.split("/");
        String[] targetPath = targetPathStr.split("/");

        int common = 0;
        while (common < basePath.length && common < targetPath.length
                && basePath[common].equals(targetPath[common])) {
            common++;
        }

        StringBuilder rel = new StringBuilder();
        for (int i = common; i < basePath.length; i++) {
            rel.append("../");
        }
        for (int i = common; i < targetPath.length; i++) {
            rel.append(targetPath[i]);
            if (i < targetPath.length - 1) {
                rel.append("/");
            }
        }
        if (target.isDirectory() && rel.length() > 0 && rel.charAt(rel.length() - 1) != '/') {
            rel.append("/");
        }
        return rel.length() == 0 ? "./" : rel.toString();
    }

    private static class PathContext {
        final String path;
        final char delimiter;
        final String precedingToken;
        final String precedingTagText;

        PathContext(String path, char delimiter, String precedingToken, String precedingTagText) {
            this.path = path;
            this.delimiter = delimiter;
            this.precedingToken = precedingToken;
            this.precedingTagText = precedingTagText;
        }
    }

    private PathContext extractPathContext(String text, int pos) {
        if (text == null || pos < 0 || pos > text.length()) return null;

        int start = pos;
        char delim = 0;

        while (start > 0) {
            char c = text.charAt(start - 1);
            if (c == '"' || c == '\'' || c == '`' || c == '(' || c == '=') {
                delim = c;
                break;
            }
            if (c == '\n' || c == '\r' || c == ';' || c == '{' || c == '}') {
                break;
            }
            start--;
        }

        if (delim == 0) {
            return null; // Not inside quotes, parens, or assignment
        }

        String path = text.substring(start, pos);

        // Find token before the delimiter (e.g. "src", "href", "url", "@import", "from")
        int tokenEnd = start - 1;
        while (tokenEnd > 0 && Character.isWhitespace(text.charAt(tokenEnd - 1))) {
            tokenEnd--;
        }
        // If the character immediately preceding the quote (after skipping whitespace) is '(', '=', or ':',
        // skip that punctuation mark and any additional preceding whitespace before reading tokenStart.
        if (tokenEnd > 0) {
            char p = text.charAt(tokenEnd - 1);
            if (p == '(' || p == '=' || p == ':') {
                tokenEnd--;
                while (tokenEnd > 0 && Character.isWhitespace(text.charAt(tokenEnd - 1))) {
                    tokenEnd--;
                }
            }
        }
        if (tokenEnd > 0 && (text.charAt(tokenEnd - 1) == '"' || text.charAt(tokenEnd - 1) == '\'')) {
            tokenEnd--;
        }
        int tokenStart = tokenEnd;
        while (tokenStart > 0) {
            char c = text.charAt(tokenStart - 1);
            if (Character.isLetterOrDigit(c) || c == '@' || c == '_' || c == '-') {
                tokenStart--;
            } else {
                break;
            }
        }
        String token = (tokenStart < tokenEnd) ? text.substring(tokenStart, tokenEnd).toLowerCase(Locale.ROOT) : "";

        int lt = text.lastIndexOf('<', Math.max(0, start - 1));
        int gt = text.lastIndexOf('>', Math.max(0, start - 1));
        String precedingTagText = (lt >= 0 && lt > gt) ? text.substring(lt, start) : "";
        return new PathContext(path, delim, token, precedingTagText);
    }

    private PathFilter resolveFilterForContext(PathContext ctx) {
        String token = ctx.precedingToken;
        String fileName = currentFile != null ? currentFile.getName().toLowerCase(Locale.ROOT) : "";

        if (token.equals("url")) {
            return (f, isDir) -> isDir || isExtensionIn(f, CSS_URL_EXTS);
        }
        if (token.equals("@import")) {
            return (f, isDir) -> isDir || isExtensionIn(f, CSS_IMPORT_EXTS);
        }
        if (token.equals("src") || token.equals("poster")) {
            String precedingTag = extractPrecedingTagName(ctx.precedingTagText);
            if ("img".equals(precedingTag) || "poster".equals(token)) {
                return (f, isDir) -> isDir || isExtensionIn(f, PURE_IMAGE_EXTS);
            }
            if ("audio".equals(precedingTag)) {
                return (f, isDir) -> isDir || isExtensionIn(f, AUDIO_EXTS);
            }
            if ("video".equals(precedingTag)) {
                return (f, isDir) -> isDir || isExtensionIn(f, VIDEO_EXTS);
            }
            return (f, isDir) -> isDir || isExtensionIn(f, IMAGE_MEDIA_EXTS) || isExtensionIn(f, SCRIPT_EXTS) || isExtensionIn(f, HYPERLINK_EXTS);
        }
        if (token.equals("href")) {
            return (f, isDir) -> true;
        }
        if (token.equals("from") || token.equals("require") || token.equals("import")) {
            return (f, isDir) -> isDir || isExtensionIn(f, SCRIPT_EXTS) || isExtensionIn(f, WEB_ASSET_EXTS);
        }
        if (token.equals("main") || token.equals("module") || token.equals("types") || token.equals("typings")) {
            return (f, isDir) -> isDir || isExtensionIn(f, SCRIPT_EXTS);
        }
        if (fileName.endsWith(".css") || fileName.endsWith(".scss")) {
            return (f, isDir) -> isDir || isExtensionIn(f, CSS_IMPORT_EXTS);
        }
        if (fileName.endsWith(".md") || fileName.endsWith(".markdown")) {
            return (f, isDir) -> true;
        }
        if (fileName.endsWith(".js") || fileName.endsWith(".ts") || fileName.endsWith(".jsx") || fileName.endsWith(".tsx")) {
            return (f, isDir) -> isDir || isExtensionIn(f, SCRIPT_EXTS) || isExtensionIn(f, WEB_ASSET_EXTS);
        }

        return null;
    }

    private static String extractPrecedingTagName(String tagSnippet) {
        if (tagSnippet == null || tagSnippet.isEmpty()) return "";
        int lt = tagSnippet.lastIndexOf('<');
        if (lt < 0 || lt + 1 >= tagSnippet.length()) return "";
        int s = lt + 1;
        int e = s;
        while (e < tagSnippet.length() && (Character.isLetterOrDigit(tagSnippet.charAt(e)) || tagSnippet.charAt(e) == '-')) {
            e++;
        }
        return tagSnippet.substring(s, e).toLowerCase(Locale.ROOT);
    }

    public static boolean isExtensionIn(File f, Set<String> extSet) {
        String name = f.getName().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        String ext = name.substring(dot + 1);
        return extSet.contains(ext);
    }

    private String getFileSizeHint(File f) {
        long size = f.length();
        if (size < 1024) return size + " B";
        if (size < 1024 * 1024) return (size / 1024) + " KB";
        return (size / (1024 * 1024)) + " MB";
    }
}
