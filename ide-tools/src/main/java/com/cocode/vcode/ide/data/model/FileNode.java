package com.cocode.vcode.ide.data.model;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Node in the project file tree with filesystem metadata cached at construction time
 * so RecyclerView binding and diffing never trigger stat() calls on the UI thread.
 */
public class FileNode {

    private final int depth;
    private File file;
    private boolean directory;
    private String name;
    private String displayName;
    private String absolutePath;
    private String relativePath;
    private long lastModified;
    private boolean readable;
    private List<File> compactChain;
    private List<FileNode> children;
    private boolean isExpanded;
    private boolean childrenLoaded;

    public FileNode(@Nullable File file, int depth) {
        this(
                file,
                depth,
                file != null && file.isDirectory(),
                "",
                file != null ? file.lastModified() : 0L,
                file == null || file.canRead()
        );
    }

    public FileNode(@Nullable File file,
                    int depth,
                    boolean directory,
                    @Nullable String relativePath,
                    long lastModified,
                    boolean readable) {
        this.file = file;
        this.depth = depth;
        this.directory = directory;
        this.name = file != null ? file.getName() : "";
        this.displayName = this.name;
        this.absolutePath = file != null ? file.getAbsolutePath() : "";
        this.relativePath = normalizeRelativePath(relativePath);
        this.lastModified = lastModified;
        this.readable = readable;
        this.compactChain = file != null ? Collections.singletonList(file) : Collections.emptyList();
        this.isExpanded = false;
        this.childrenLoaded = false;
        this.children = directory ? new ArrayList<>() : null;
    }

    private static String normalizeRelativePath(@Nullable String rel) {
        if (rel == null || rel.isEmpty()) {
            return "";
        }
        String normalized = rel.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public boolean isDirectory() {
        return directory;
    }

    @NonNull
    public String getName() {
        return name;
    }

    @NonNull
    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(@Nullable String displayName) {
        this.displayName = (displayName != null && !displayName.isEmpty()) ? displayName : this.name;
    }

    @NonNull
    public String getAbsolutePath() {
        return absolutePath;
    }

    @NonNull
    public String getRelativePath() {
        return relativePath;
    }

    public void setRelativePath(@Nullable String relativePath) {
        this.relativePath = normalizeRelativePath(relativePath);
    }

    public long getLastModified() {
        return lastModified;
    }

    public boolean isReadable() {
        return readable;
    }

    public void setReadable(boolean readable) {
        this.readable = readable;
    }

    @NonNull
    public List<File> getCompactChain() {
        return compactChain;
    }

    public void setCompactChain(@Nullable List<File> compactChain) {
        if (compactChain == null || compactChain.isEmpty()) {
            this.compactChain = this.file != null
                    ? Collections.singletonList(this.file)
                    : Collections.emptyList();
        } else {
            this.compactChain = Collections.unmodifiableList(new ArrayList<>(compactChain));
        }
    }

    public FileType getFileType() {
        if (directory) return FileType.TEXT;
        return FileType.fromExtension(PlatformFileOps.getExtension(name));
    }

    public File getFile() {
        return file;
    }

    public void setFile(File file) {
        this.file = file;
        this.name = file != null ? file.getName() : "";
        this.displayName = this.name;
        this.absolutePath = file != null ? file.getAbsolutePath() : "";
        this.directory = file != null && file.isDirectory();
        this.lastModified = file != null ? file.lastModified() : 0L;
        this.readable = file == null || file.canRead();
        this.compactChain = file != null ? Collections.singletonList(file) : Collections.emptyList();
        if (this.directory && this.children == null) {
            this.children = new ArrayList<>();
        } else if (!this.directory) {
            this.children = null;
        }
    }

    public List<FileNode> getChildren() {
        return children;
    }

    public void setChildren(List<FileNode> c) {
        this.children = c;
    }

    public boolean isExpanded() {
        return isExpanded;
    }

    public void setExpanded(boolean expanded) {
        this.isExpanded = expanded;
    }

    public boolean isChildrenLoaded() {
        return childrenLoaded;
    }

    public void setChildrenLoaded(boolean childrenLoaded) {
        this.childrenLoaded = childrenLoaded;
    }

    public int getDepth() {
        return depth;
    }
}