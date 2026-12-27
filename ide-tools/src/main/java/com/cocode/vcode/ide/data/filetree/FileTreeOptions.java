package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Immutable configuration for building file tree snapshots.
 */
public final class FileTreeOptions {

    public static final int DEFAULT_MAX_CHILDREN_PER_DIR = 2_000;

    public static final FileTreeOptions DEFAULT = new FileTreeOptions(
            FileTreeSortMode.NAME_ASC,
            true,
            true,
            false,
            DEFAULT_MAX_CHILDREN_PER_DIR
    );

    private final FileTreeSortMode sortMode;
    private final boolean foldersFirst;
    private final boolean showHiddenFiles;
    private final boolean compactFolders;
    private final int maxChildrenPerDir;

    public FileTreeOptions(@NonNull FileTreeSortMode sortMode,
                           boolean foldersFirst,
                           boolean showHiddenFiles,
                           boolean compactFolders,
                           int maxChildrenPerDir) {
        this.sortMode = sortMode;
        this.foldersFirst = foldersFirst;
        this.showHiddenFiles = showHiddenFiles;
        this.compactFolders = compactFolders;
        this.maxChildrenPerDir = maxChildrenPerDir > 0 ? maxChildrenPerDir : DEFAULT_MAX_CHILDREN_PER_DIR;
    }

    @NonNull
    public FileTreeSortMode getSortMode() {
        return sortMode;
    }

    public boolean isFoldersFirst() {
        return foldersFirst;
    }

    public boolean isShowHiddenFiles() {
        return showHiddenFiles;
    }

    public boolean isCompactFolders() {
        return compactFolders;
    }

    public int getMaxChildrenPerDir() {
        return maxChildrenPerDir;
    }
}
