package com.cocode.vcode.ide.core.editor.search;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.index.InvertedSymbolIndex;
import com.cocode.vcode.ide.core.model.SearchResult;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.IVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Text search and replace engine supporting case-sensitivity, regex, whole-word matching,
 * and high-speed inverted symbol index routing for workspace-wide queries.
 */
public class SearchEngine {

    /**
     * Grouping of search results found within a single file.
     */
    public static final class WorkspaceMatch {
        public final File file;
        public final String uri;
        public final List<SearchResult> matches;

        public WorkspaceMatch(@NonNull File file, @NonNull String uri, @NonNull List<SearchResult> matches) {
            this.file = file;
            this.uri = uri;
            this.matches = matches;
        }

        @NonNull
        public File getFile() {
            return file;
        }

        @NonNull
        public String getUri() {
            return uri;
        }

        @NonNull
        public List<SearchResult> getMatches() {
            return matches;
        }
    }

    /**
     * Finds all matches for the given query in the text content.
     *
     * @param query         the search string or regex pattern
     * @param text          the target document text
     * @param caseSensitive true for case-sensitive matching
     * @param regex         true if query is a regular expression
     * @param wholeWord     true to match whole words only
     * @return a list of {@link SearchResult} matches
     */
    public List<SearchResult> find(String query, String text,
                                   boolean caseSensitive, boolean regex, boolean wholeWord) {
        List<SearchResult> results = new ArrayList<>();
        if (query == null || query.isEmpty() || text == null || text.isEmpty()) return results;

        Pattern pattern = buildPattern(query, caseSensitive, regex, wholeWord);
        if (pattern == null)
            return results;

        List<Integer> lineStarts = new ArrayList<>();
        lineStarts.add(0);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') lineStarts.add(i + 1);
        }

        Matcher m = pattern.matcher(text);
        while (m.find()) {
            int start = m.start();
            int end = m.end();
            int[] lc = getLineCol(start, lineStarts);
            results.add(new SearchResult(start, end, lc[0], lc[1]));
        }
        return results;
    }

    public String replaceAll(String query, String text, String replaceText,
                             boolean caseSensitive, boolean regex, boolean wholeWord) {
        if (query == null || query.isEmpty() || text == null || text.isEmpty()) return text;

        Pattern pattern = buildPattern(query, caseSensitive, regex, wholeWord);
        if (pattern == null) return text;

        Matcher m = pattern.matcher(text);
        if (regex) {
            return m.replaceAll(replaceText);
        } else {
            return m.replaceAll(Matcher.quoteReplacement(replaceText));
        }
    }

    /**
     * Checks whether a query string resembles a symbol identifier (variable, function, class, CSS selector, etc.)
     * that can be indexed and looked up in {@link InvertedSymbolIndex}.
     */
    public static boolean isSymbolQuery(@Nullable String query) {
        if (query == null || query.isEmpty()) return false;
        int start = 0;
        char first = query.charAt(0);
        if (first == '#' || first == '.' || first == '@') {
            start = 1;
            if (query.length() == 1) return false;
        }
        for (int i = start; i < query.length(); i++) {
            char c = query.charAt(i);
            if (!Character.isJavaIdentifierPart(c) && c != '-') {
                return false;
            }
        }
        return true;
    }

    /**
     * Executes a project-wide search. Routes symbol queries through {@link InvertedSymbolIndex}
     * to eliminate unnecessary disk scans, and loads content through {@link IVirtualFileSystem}
     * to honor active in-memory edit buffers.
     */
    @NonNull
    public List<WorkspaceMatch> searchWorkspace(
            @NonNull File projectRoot,
            @NonNull String query,
            boolean caseSensitive,
            boolean regex,
            boolean wholeWord,
            @Nullable InvertedSymbolIndex invertedIndex,
            @Nullable IVirtualFileSystem vfs) {

        if (projectRoot == null || query == null || query.isEmpty()) {
            return Collections.emptyList();
        }

        IVirtualFileSystem activeVfs = (vfs != null) ? vfs : DefaultVirtualFileSystem.getInstance();

        // 1. Symbol Query Optimization: probe InvertedSymbolIndex first
        if (!regex && isSymbolQuery(query) && invertedIndex != null) {
            Set<String> candidatePaths = invertedIndex.findCandidateFiles(query);
            if (!candidatePaths.isEmpty()) {
                List<WorkspaceMatch> indexedResults = new ArrayList<>();
                for (String path : candidatePaths) {
                    VirtualFile vf = activeVfs.findFile(path);
                    if (vf == null || !activeVfs.exists(vf)) continue;
                    CharSequence text = activeVfs.readText(vf);
                    if (text.length() == 0) continue;
                    List<SearchResult> fileMatches = find(query, text.toString(), caseSensitive, regex, wholeWord);
                    if (!fileMatches.isEmpty()) {
                        File diskFile = vf.toJavaFile() != null ? vf.toJavaFile() : new File(path);
                        indexedResults.add(new WorkspaceMatch(diskFile, path, fileMatches));
                    }
                }
                if (!indexedResults.isEmpty()) {
                    return indexedResults;
                }
            }
        }

        // 2. Full disk scan fallback for non-symbol text or regex patterns
        List<WorkspaceMatch> allResults = new ArrayList<>();
        scanDirectory(projectRoot, query, caseSensitive, regex, wholeWord, activeVfs, allResults);
        return allResults;
    }

    private void scanDirectory(
            File dir,
            String query,
            boolean caseSensitive,
            boolean regex,
            boolean wholeWord,
            IVirtualFileSystem vfs,
            List<WorkspaceMatch> outResults) {

        VirtualFile virtualDir = vfs.findFile(dir.getAbsolutePath());
        List<VirtualFile> children = (virtualDir != null) ? vfs.listFiles(virtualDir) : Collections.emptyList();

        for (VirtualFile child : children) {
            String name = child.getName().toLowerCase(Locale.US);
            if (isIgnoredDirectory(name)) continue;

            if (child.isDirectory()) {
                File subDir = child.toJavaFile() != null ? child.toJavaFile() : new File(child.getPath());
                scanDirectory(subDir, query, caseSensitive, regex, wholeWord, vfs, outResults);
            } else {
                if (isIgnoredFile(name) || child.length() > 500 * 1024) {
                    continue;
                }
                CharSequence text = vfs.readText(child);
                if (text.length() == 0) continue;
                List<SearchResult> fileMatches = find(query, text.toString(), caseSensitive, regex, wholeWord);
                if (!fileMatches.isEmpty()) {
                    File diskFile = child.toJavaFile() != null ? child.toJavaFile() : new File(child.getPath());
                    outResults.add(new WorkspaceMatch(diskFile, child.getPath(), fileMatches));
                }
            }
        }
    }

    private boolean isIgnoredDirectory(String name) {
        return ".git".equals(name) || "node_modules".equals(name) || ".idea".equals(name)
                || ".vcode".equals(name) || "build".equals(name) || "target".equals(name)
                || "dist".equals(name) || "out".equals(name) || ".next".equals(name)
                || ".nuxt".equals(name) || "vendor".equals(name);
    }

    private boolean isIgnoredFile(String name) {
        return name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg")
                || name.endsWith(".gif") || name.endsWith(".webp") || name.endsWith(".ico")
                || name.endsWith(".pdf") || name.endsWith(".zip") || name.endsWith(".tar")
                || name.endsWith(".gz") || name.endsWith(".apk") || name.endsWith(".jar")
                || name.endsWith(".class") || name.endsWith(".dex") || name.endsWith(".mp3")
                || name.endsWith(".mp4") || name.endsWith(".wav") || name.endsWith(".ttf")
                || name.endsWith(".woff") || name.endsWith(".woff2");
    }

    private Pattern buildPattern(String query, boolean caseSensitive, boolean regex, boolean wholeWord) {
        try {
            String patternStr = regex ? query : Pattern.quote(query);

            if (wholeWord) patternStr = "\\b" + patternStr + "\\b";

            int flags = caseSensitive ? 0 : Pattern.CASE_INSENSITIVE;
            return Pattern.compile(patternStr, flags);
        } catch (PatternSyntaxException e) {
            return null;
        }
    }

    private int[] getLineCol(int absPos, List<Integer> lineStarts) {
        for (int i = lineStarts.size() - 1; i >= 0; i--) {
            if (lineStarts.get(i) <= absPos) {
                int line = i + 1;
                int col = absPos - lineStarts.get(i) + 1;
                return new int[]{line, col};
            }
        }
        return new int[]{1, absPos + 1};
    }
}