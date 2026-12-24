package com.cocode.vcode.ide.git.model;

/**
 * Immutable 0-based inclusive line range representing a working-buffer change relative to HEAD.
 * For {@link Type#DELETED}, {@code startLine == endLine} marks the anchor line where lines were removed.
 */
public final class GitLineChange {

    public enum Type {
        ADDED,
        MODIFIED,
        DELETED
    }

    private final int startLine;
    private final int endLine;
    private final Type type;

    public GitLineChange(int startLine, int endLine, Type type) {
        this.startLine = startLine;
        this.endLine = endLine;
        this.type = type;
    }

    public int getStartLine() {
        return startLine;
    }

    public int getEndLine() {
        return endLine;
    }

    public Type getType() {
        return type;
    }
}
