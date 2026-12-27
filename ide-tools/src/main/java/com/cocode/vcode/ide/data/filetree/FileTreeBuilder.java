package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.core.platform.PlatformFileOps;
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
import java.util.Set;

/**
 * Pure-JVM file tree builder with symlink cycle protection, cached node metadata,
 * configurable sorting, unreadable-directory tracking, and optional Compact Folders collapsing.
 */
public final class FileTreeBuilder {

    private static final Set<String> HIDDEN_IDE_DIRS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            ".git", ".nomedia", ".vcode"
    )));

    private static final Set<String> HEAVY_PRUNED_DIRS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "node_modules", "build", "dist", ".gradle", "__pycache__", ".next", ".nuxt", "target", "vendor"
    )));

    private FileTreeBuilder() {
    }

    @NonNull
    public static List<FileNode> buildTree(@Nullable File root,
                                           @Nullable Set<String> expandedPaths,
                                           @Nullable FileTreeOptions options) {
        if (root == null) {
            return Collections.emptyList();
        }
        FileTreeOptions effectiveOptions = options != null ? options : FileTreeOptions.DEFAULT;
        boolean rootReadable = root.canRead();
        FileNode rootNode = new FileNode(root, 0, root.isDirectory(), "", root.lastModified(), rootReadable);
        rootNode.setExpanded(true);

        Set<String> ancestorCanonicals = new HashSet<>();
        ancestorCanonicals.add(safeCanonicalPath(root));
        List<FileNode> children = buildLevel(root, root, 1, expandedPaths, effectiveOptions, ancestorCanonicals);
        rootNode.setChildren(children);
        rootNode.setChildrenLoaded(true);

        List<FileNode> tree = new ArrayList<>(1);
        tree.add(rootNode);
        return tree;
    }

    @NonNull
    public static List<FileNode> buildDirectoryChildren(@Nullable File root,
                                                        @Nullable File dir,
                                                        int depth,
                                                        @Nullable FileTreeOptions options) {
        if (dir == null) {
            return Collections.emptyList();
        }
        FileTreeOptions effectiveOptions = options != null ? options : FileTreeOptions.DEFAULT;
        File effectiveRoot = root != null ? root : dir;
        Set<String> ancestorCanonicals = new HashSet<>();
        ancestorCanonicals.add(safeCanonicalPath(dir));
        return buildLevel(effectiveRoot, dir, depth, null, effectiveOptions, ancestorCanonicals);
    }

    private static List<FileNode> buildLevel(@NonNull File root,
                                             @NonNull File dir,
                                             int depth,
                                             @Nullable Set<String> expandedPaths,
                                             @NonNull FileTreeOptions options,
                                             @NonNull Set<String> ancestorCanonicals) {
        if (!dir.isDirectory()) {
            return Collections.emptyList();
        }
        File[] entries = dir.listFiles();
        if (entries == null) {
            return Collections.emptyList();
        }

        List<FileMeta> filtered = new ArrayList<>(Math.min(entries.length, options.getMaxChildrenPerDir()));
        for (File entry : entries) {
            String name = entry.getName();
            if (HIDDEN_IDE_DIRS.contains(name)) {
                continue;
            }
            if (!options.isShowHiddenFiles() && name.startsWith(".")) {
                continue;
            }
            boolean isDir = entry.isDirectory();
            long lastMod = entry.lastModified();
            boolean readable = entry.canRead();
            filtered.add(new FileMeta(entry, name, isDir, lastMod, readable));
        }

        filtered.sort((a, b) -> compareEntries(a, b, options));

        int limit = Math.min(filtered.size(), options.getMaxChildrenPerDir());
        List<FileNode> nodes = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            FileMeta meta = filtered.get(i);
            File entry = meta.file;
            String relPath = computeRelativePath(root, entry);
            FileNode node = new FileNode(entry, depth, meta.directory, relPath, meta.lastModified, meta.readable);

            if (meta.directory) {
                boolean isSymlink = isSymbolicLink(entry);
                String entryCanonical = safeCanonicalPath(entry);
                boolean createsCycle = ancestorCanonicals.contains(entryCanonical);

                if (options.isCompactFolders()
                        && !isSymlink
                        && !createsCycle
                        && !HEAVY_PRUNED_DIRS.contains(meta.name)) {
                    node = compactChain(root, node, expandedPaths, options, ancestorCanonicals);
                }

                File leafDir = node.getFile();
                String leafCanonical = safeCanonicalPath(leafDir);
                boolean leafCreatesCycle = ancestorCanonicals.contains(leafCanonical);
                boolean isExpanded = expandedPaths != null
                        && (expandedPaths.contains(leafDir.getAbsolutePath())
                        || isAnyCompactEntryExpanded(node, expandedPaths))
                        && !HEAVY_PRUNED_DIRS.contains(leafDir.getName());

                if (isExpanded && !leafCreatesCycle) {
                    if (leafDir.listFiles() == null) {
                        node.setReadable(false);
                        node.setChildren(Collections.emptyList());
                        node.setChildrenLoaded(true);
                    } else {
                        Set<String> nextAncestors = new HashSet<>(ancestorCanonicals);
                        nextAncestors.add(leafCanonical);
                        node.setExpanded(true);
                        node.setChildren(buildLevel(root, leafDir, depth + 1, expandedPaths, options, nextAncestors));
                        node.setChildrenLoaded(true);
                    }
                } else {
                    if (leafCreatesCycle) {
                        node.setChildren(Collections.emptyList());
                        node.setChildrenLoaded(true);
                    } else {
                        node.setChildrenLoaded(false);
                    }
                }
            }
            nodes.add(node);
        }
        return nodes;
    }

    /**
     * Collapses single-child directory chains (e.g. {@code src -> main -> java}) into one node
     * pointing to the deepest directory, stopping at branches, files, symlinks, cycles, or heavy dirs.
     */
    @NonNull
    private static FileNode compactChain(@NonNull File root,
                                         @NonNull FileNode startNode,
                                         @Nullable Set<String> expandedPaths,
                                         @NonNull FileTreeOptions options,
                                         @NonNull Set<String> ancestorCanonicals) {
        List<File> chain = new ArrayList<>();
        StringBuilder display = new StringBuilder(startNode.getName());
        File current = startNode.getFile();
        chain.add(current);

        Set<String> seenInChain = new HashSet<>(ancestorCanonicals);
        seenInChain.add(safeCanonicalPath(current));

        while (true) {
            // Stop compacting if the user explicitly collapsed an intermediate folder while expandedPaths tracks leaf.
            File[] rawChildren = current.listFiles();
            if (rawChildren == null) {
                startNode.setReadable(false);
                break;
            }
            File singleDirChild = null;
            int visibleCount = 0;
            for (File child : rawChildren) {
                String childName = child.getName();
                if (HIDDEN_IDE_DIRS.contains(childName)) {
                    continue;
                }
                if (!options.isShowHiddenFiles() && childName.startsWith(".")) {
                    continue;
                }
                visibleCount++;
                if (visibleCount > 1) {
                    break;
                }
                singleDirChild = child;
            }
            if (visibleCount != 1 || singleDirChild == null || !singleDirChild.isDirectory()) {
                break;
            }
            if (HEAVY_PRUNED_DIRS.contains(singleDirChild.getName()) || isSymbolicLink(singleDirChild)) {
                break;
            }
            String childCanonical = safeCanonicalPath(singleDirChild);
            if (seenInChain.contains(childCanonical)) {
                break;
            }
            seenInChain.add(childCanonical);
            current = singleDirChild;
            chain.add(current);
            display.append('/').append(current.getName());
        }

        if (chain.size() == 1) {
            return startNode;
        }
        String relPath = computeRelativePath(root, current);
        FileNode compacted = new FileNode(
                current,
                startNode.getDepth(),
                true,
                relPath,
                current.lastModified(),
                current.canRead()
        );
        compacted.setDisplayName(display.toString());
        compacted.setCompactChain(chain);
        return compacted;
    }

    private static boolean isAnyCompactEntryExpanded(@NonNull FileNode node, @NonNull Set<String> expandedPaths) {
        for (File entry : node.getCompactChain()) {
            if (expandedPaths.contains(entry.getAbsolutePath())) {
                return true;
            }
        }
        return false;
    }

    private static int compareEntries(@NonNull FileMeta a, @NonNull FileMeta b, @NonNull FileTreeOptions options) {
        if (options.isFoldersFirst()) {
            if (a.directory && !b.directory) return -1;
            if (!a.directory && b.directory) return 1;
        }
        switch (options.getSortMode()) {
            case NAME_DESC:
                return b.name.compareToIgnoreCase(a.name);
            case TYPE_ASC:
                String extA = a.directory ? "" : PlatformFileOps.getExtension(a.name);
                String extB = b.directory ? "" : PlatformFileOps.getExtension(b.name);
                int extCmp = extA.compareToIgnoreCase(extB);
                return extCmp != 0 ? extCmp : a.name.compareToIgnoreCase(b.name);
            case MODIFIED_DESC:
                int modCmp = Long.compare(b.lastModified, a.lastModified);
                return modCmp != 0 ? modCmp : a.name.compareToIgnoreCase(b.name);
            case NAME_ASC:
            default:
                return a.name.compareToIgnoreCase(b.name);
        }
    }

    @NonNull
    public static String computeRelativePath(@Nullable File root, @Nullable File file) {
        if (root == null || file == null) {
            return "";
        }
        String rootAbs = root.getAbsolutePath().replace('\\', '/');
        String fileAbs = file.getAbsolutePath().replace('\\', '/');
        if (fileAbs.equals(rootAbs)) {
            return "";
        }
        String prefix = rootAbs.endsWith("/") ? rootAbs : rootAbs + "/";
        if (fileAbs.startsWith(prefix)) {
            return fileAbs.substring(prefix.length());
        }
        return file.getName();
    }

    /**
     * Exposed so callers and tests can verify cycle-guard behavior deterministically
     * even on OS environments without symlink creation privileges.
     */
    public static boolean wouldCreateCycle(@NonNull Set<String> ancestorCanonicals, @NonNull File candidate) {
        return ancestorCanonicals.contains(safeCanonicalPath(candidate));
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

    private static final class FileMeta {
        final File file;
        final String name;
        final boolean directory;
        final long lastModified;
        final boolean readable;

        FileMeta(File file, String name, boolean directory, long lastModified, boolean readable) {
            this.file = file;
            this.name = name;
            this.directory = directory;
            this.lastModified = lastModified;
            this.readable = readable;
        }
    }
}
