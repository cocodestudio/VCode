package com.cocode.vcode.ide.git.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Represents a contiguous unified-diff hunk with 1-based display coordinates
 * and 0-based half-open line bounds used for lossless hunk patching.
 */
public final class DiffHunk {
    private final int index;
    private final int oldStart;
    private final int oldCount;
    private final int newStart;
    private final int newCount;
    private final int beginA;
    private final int endA;
    private final int beginB;
    private final int endB;
    private final String header;

    public DiffHunk(int index,
                    int oldStart,
                    int oldCount,
                    int newStart,
                    int newCount,
                    int beginA,
                    int endA,
                    int beginB,
                    int endB,
                    @NonNull String header) {
        this.index = index;
        this.oldStart = oldStart;
        this.oldCount = oldCount;
        this.newStart = newStart;
        this.newCount = newCount;
        this.beginA = beginA;
        this.endA = endA;
        this.beginB = beginB;
        this.endB = endB;
        this.header = header;
    }

    public int getIndex() { return index; }
    public int getOldStart() { return oldStart; }
    public int getOldCount() { return oldCount; }
    public int getNewStart() { return newStart; }
    public int getNewCount() { return newCount; }
    public int getBeginA() { return beginA; }
    public int getEndA() { return endA; }
    public int getBeginB() { return beginB; }
    public int getEndB() { return endB; }
    @NonNull public String getHeader() { return header; }
}
