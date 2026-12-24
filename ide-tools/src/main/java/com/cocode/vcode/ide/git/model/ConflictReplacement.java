package com.cocode.vcode.ide.git.model;

/**
 * Exact character-offset edit describing how to resolve a single conflict block in place
 * so editors can apply it as a normal undoable replacement.
 */
public final class ConflictReplacement {

    private final int startOffset;
    private final int endOffset;
    private final String replacementText;

    public ConflictReplacement(int startOffset, int endOffset, String replacementText) {
        this.startOffset = startOffset;
        this.endOffset = endOffset;
        this.replacementText = replacementText != null ? replacementText : "";
    }

    public int getStartOffset() {
        return startOffset;
    }

    public int getEndOffset() {
        return endOffset;
    }

    public String getReplacementText() {
        return replacementText;
    }
}
