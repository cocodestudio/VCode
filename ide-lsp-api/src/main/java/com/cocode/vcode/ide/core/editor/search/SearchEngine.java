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

/**
 * Workspace-capable text search and replace engine extending {@link TextSearchEngine}
 * with inverted symbol index routing and virtual filesystem scanning.
 */
public class SearchEngine extends TextSearchEngine {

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
}