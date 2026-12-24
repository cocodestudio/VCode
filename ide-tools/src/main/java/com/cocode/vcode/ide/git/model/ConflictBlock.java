package com.cocode.vcode.ide.git.model;

/**
 * Immutable 0-based line coordinates for a single merge conflict block in a text buffer.
 * {@code baseLine} is {@code -1} for standard 2-way markers and {@code >= 0} for diff3 blocks.
 */
public final class ConflictBlock {

    private final int index;
    private final int startLine;
    private final int baseLine;
    private final int separatorLine;
    private final int endLine;
    private final String currentLabel;
    private final String incomingLabel;

    public ConflictBlock(int index,
                         int startLine,
                         int baseLine,
                         int separatorLine,
                         int endLine,
                         String currentLabel,
                         String incomingLabel) {
        this.index = index;
        this.startLine = startLine;
        this.baseLine = baseLine;
        this.separatorLine = separatorLine;
        this.endLine = endLine;
        this.currentLabel = currentLabel != null ? currentLabel : "";
        this.incomingLabel = incomingLabel != null ? incomingLabel : "";
    }

    public int getIndex() {
        return index;
    }

    public int getStartLine() {
        return startLine;
    }

    public int getBaseLine() {
        return baseLine;
    }

    public int getSeparatorLine() {
        return separatorLine;
    }

    public int getEndLine() {
        return endLine;
    }

    public String getCurrentLabel() {
        return currentLabel;
    }

    public String getIncomingLabel() {
        return incomingLabel;
    }
}
