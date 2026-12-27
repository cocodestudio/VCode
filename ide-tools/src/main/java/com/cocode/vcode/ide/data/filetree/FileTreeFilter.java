package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.data.model.FileNode;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-JVM filtering and reveal-path resolution helpers for the file tree drawer.
 */
public final class FileTreeFilter {

    public static final int MAX_FILTER_SCAN_NODES = 4_000;

    private static final Set<String> HIDDEN_IDE_DIRS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            ".git", ".nomedia", ".vcode"
    )));

    private static final Set<String> HEAVY_PRUNED_DIRS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "node_modules", "build", "dist", ".gradle", "__pycache__", ".next", ".nuxt", "target", "vendor"
    )));

    public static final class FilterResult {
        @Nullable
        private final FileNode filteredRoot;
        private final int matchCount;
        @NonNull
        private final Set<String> matchedAbsolutePaths;
        private final boolean truncated;

        public FilterResult(@Nullable FileNode filteredRoot,
                            int matchCount,
                            @NonNull Set<String> matchedAbsolutePaths,
                            boolean truncated) {
            this.filteredRoot = filteredRoot;
            this.matchCount = matchCount;
            this.matchedAbsolutePaths = Collections.unmodifiableSet(matchedAbsolutePaths);
            this.truncated = truncated;
        }

        @Nullable
        public FileNode getFilteredRoot() {
            return filteredRoot;
        }

        public int getMatchCount() {
            return matchCount;
        }

        @NonNull
        public Set<String> getMatchedAbsolutePaths() {
            return matchedAbsolutePaths;
        }

        public boolean isTruncated() {
            return truncated;
        }
    }

    private FileTreeFilter() {
    }

    /**
     * Produces a pruned tree containing matching nodes and their auto-expanded ancestors.
     * Unexpanded non-heavy directories are scanned lazily up to {@link #MAX_FILTER_SCAN_NODES}
     * so matches inside collapsed folders remain discoverable.
     */
    @NonNull
    public static FilterResult filterTree(@Nullable FileNode root,
                                          @Nullable String query,
                                          @Nullable FileTreeOptions options) {
        if (root == null) {
            return new FilterResult(null, 0, Collections.emptySet(), false);
        }
        String trimmedQuery = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        if (trimmedQuery.isEmpty()) {
            return new FilterResult(root, 0, Collections.emptySet(), false);
        }
        FileTreeOptions effectiveOptions = options != null ? options : FileTreeOptions.DEFAULT;
        File projectRootFile = root.getFile();
        ScanBudget budget = new ScanBudget(MAX_FILTER_SCAN_NODES);
        Set<String> matchedPaths = new HashSet<>();
        Set<String> ancestorCanonicals = new HashSet<>();
        if (projectRootFile != null) {
            ancestorCanonicals.add(safeCanonicalPath(projectRootFile));
        }

        FileNode prunedRoot = filterNode(
                projectRootFile,
                root,
                trimmedQuery,
                effectiveOptions,
                ancestorCanonicals,
                matchedPaths,
                budget,
                true
        );

        if (prunedRoot == null) {
            FileNode emptyRoot = copyNodeShallow(root, Collections.emptyList(), true, true);
            return new FilterResult(emptyRoot, 0, Collections.emptySet(), budget.truncated);
        }
        return new FilterResult(prunedRoot, matchedPaths.size(), matchedPaths, budget.truncated);
    }

    @Nullable
    private static FileNode filterNode(@Nullable File projectRoot,
                                       @NonNull FileNode node,
                                       @NonNull String lowerQuery,
                                       @NonNull FileTreeOptions options,
                                       @NonNull Set<String> ancestorCanonicals,
                                       @NonNull Set<String> matchedPaths,
                                       @NonNull ScanBudget budget,
                                       boolean isRoot) {
        if (!budget.tryConsume()) {
            return null;
        }
        boolean selfMatches = !isRoot && (
                node.getDisplayName().toLowerCase(Locale.ROOT).contains(lowerQuery)
                        || node.getName().toLowerCase(Locale.ROOT).contains(lowerQuery)
                        || node.getRelativePath().toLowerCase(Locale.ROOT).contains(lowerQuery)
        );
        if (selfMatches) {
            matchedPaths.add(node.getAbsolutePath());
        }

        if (!node.isDirectory()) {
            return selfMatches ? copyNodeShallow(node, null, false, false) : null;
        }

        List<FileNode> childrenSource = node.getChildren();
        File dirFile = node.getFile();
        boolean shouldScanDisk = (childrenSource == null || (!node.isChildrenLoaded() && childrenSource.isEmpty()))
                && dirFile != null
                && !HEAVY_PRUNED_DIRS.contains(node.getName())
                && !isSymbolicLink(dirFile);

        if (shouldScanDisk && !budget.truncated) {
            childrenSource = loadChildrenForFilter(projectRoot, dirFile, node.getDepth() + 1, options, ancestorCanonicals);
        }

        List<FileNode> matchedChildren = new ArrayList<>();
        if (childrenSource != null) {
            for (FileNode child : childrenSource) {
                if (budget.truncated) {
                    break;
                }
                if (child.isDirectory()) {
                    File childFile = child.getFile();
                    if (childFile != null) {
                        String canon = safeCanonicalPath(childFile);
                        if (ancestorCanonicals.contains(canon)) {
                            continue;
                        }
                        Set<String> nextAncestors = new HashSet<>(ancestorCanonicals);
                        nextAncestors.add(canon);
                        FileNode filteredChild = filterNode(
                                projectRoot, child, lowerQuery, options, nextAncestors, matchedPaths, budget, false);
                        if (filteredChild != null) {
                            matchedChildren.add(filteredChild);
                        }
                    }
                } else {
                    FileNode filteredChild = filterNode(
                            projectRoot, child, lowerQuery, options, ancestorCanonicals, matchedPaths, budget, false);
                    if (filteredChild != null) {
                        matchedChildren.add(filteredChild);
                    }
                }
            }
        }

        if (selfMatches || !matchedChildren.isEmpty() || isRoot) {
            boolean expand = isRoot || !matchedChildren.isEmpty();
            return copyNodeShallow(node, matchedChildren, expand, true);
        }
        return null;
    }

    @NonNull
    private static List<FileNode> loadChildrenForFilter(@Nullable File projectRoot,
                                                        @NonNull File dir,
                                                        int depth,
                                                        @NonNull FileTreeOptions options,
                                                        @NonNull Set<String> ancestorCanonicals) {
        if (!dir.isDirectory()) {
            return Collections.emptyList();
        }
        File[] entries = dir.listFiles();
        if (entries == null) {
            return Collections.emptyList();
        }
        List<FileNode> out = new ArrayList<>();
        for (File entry : entries) {
            String name = entry.getName();
            if (HIDDEN_IDE_DIRS.contains(name)) {
                continue;
            }
            if (!options.isShowHiddenFiles() && name.startsWith(".")) {
                continue;
            }
            boolean isDir = entry.isDirectory();
            if (isDir && isSymbolicLink(entry)) {
                continue;
            }
            String rel = FileTreeBuilder.computeRelativePath(projectRoot, entry);
            FileNode child = new FileNode(entry, depth, isDir, rel, entry.lastModified(), entry.canRead());
            if (isDir && HEAVY_PRUNED_DIRS.contains(name)) {
                child.setChildrenLoaded(true);
                child.setChildren(Collections.emptyList());
            } else if (isDir && ancestorCanonicals.contains(safeCanonicalPath(entry))) {
                continue;
            }
            out.add(child);
        }
        return out;
    }

    @NonNull
    private static FileNode copyNodeShallow(@NonNull FileNode src,
                                            @Nullable List<FileNode> children,
                                            boolean expanded,
                                            boolean childrenLoaded) {
        FileNode copy = new FileNode(
                src.getFile(),
                src.getDepth(),
                src.isDirectory(),
                src.getRelativePath(),
                src.getLastModified(),
                src.isReadable()
        );
        copy.setDisplayName(src.getDisplayName());
        copy.setCompactChain(src.getCompactChain());
        copy.setChildren(children);
        copy.setExpanded(expanded);
        copy.setChildrenLoaded(childrenLoaded);
        return copy;
    }

    /**
     * Returns ordered ancestor directory paths from {@code rootDir} (exclusive) down to
     * {@code targetFile}'s parent directory (inclusive), or an empty list if outside {@code rootDir}.
     */
    @NonNull
    public static List<String> collectAncestorPathsForReveal(@Nullable File rootDir, @Nullable File targetFile) {
        if (rootDir == null || targetFile == null) {
            return Collections.emptyList();
        }
        String rootCanonical = stripTrailingSeparator(safeCanonicalPath(rootDir));
        File parent = targetFile.getParentFile();
        if (parent == null) {
            return Collections.emptyList();
        }
        String parentCanonical = stripTrailingSeparator(safeCanonicalPath(parent));
        if (parentCanonical.equals(rootCanonical)) {
            return Collections.emptyList();
        }
        String prefix = rootCanonical + File.separator;
        if (!parentCanonical.startsWith(prefix)) {
            return Collections.emptyList();
        }

        List<String> reversed = new ArrayList<>();
        File current = parent;
        while (current != null) {
            String curCanon = stripTrailingSeparator(safeCanonicalPath(current));
            if (curCanon.equals(rootCanonical)) {
                break;
            }
            if (!curCanon.startsWith(prefix)) {
                return Collections.emptyList();
            }
            reversed.add(current.getAbsolutePath());
            current = current.getParentFile();
        }
        Collections.reverse(reversed);
        return reversed;
    }

    private static boolean isSymbolicLink(@NonNull File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (Throwable ignored) {
            return false;
        }
    }

    @NonNull
    private static String safeCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException ignored) {
            return file.getAbsolutePath();
        }
    }

    @NonNull
    private static String stripTrailingSeparator(@NonNull String path) {
        if (path.length() > 1 && path.endsWith(File.separator)) {
            return path.substring(0, path.length() - 1);
        }
        return path;
    }

    private static final class ScanBudget {
        private final int maxNodes;
        private int consumed;
        boolean truncated;

        ScanBudget(int maxNodes) {
            this.maxNodes = maxNodes;
        }

        boolean tryConsume() {
            if (consumed >= maxNodes) {
                truncated = true;
                return false;
            }
            consumed++;
            return true;
        }
    }
}
