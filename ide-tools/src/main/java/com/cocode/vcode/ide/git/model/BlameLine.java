package com.cocode.vcode.ide.git.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Attribution entry for a single line produced by Git blame.
 */
public final class BlameLine {
    private final int lineNumber;
    private final String commitSha;
    private final String shortSha;
    private final String authorName;
    private final long timestampMillis;
    private final String lineContent;

    public BlameLine(int lineNumber,
                     @NonNull String commitSha,
                     @NonNull String shortSha,
                     @NonNull String authorName,
                     long timestampMillis,
                     @NonNull String lineContent) {
        this.lineNumber = lineNumber;
        this.commitSha = commitSha;
        this.shortSha = shortSha;
        this.authorName = authorName;
        this.timestampMillis = timestampMillis;
        this.lineContent = lineContent;
    }

    public int getLineNumber() { return lineNumber; }
    @NonNull public String getCommitSha() { return commitSha; }
    @NonNull public String getShortSha() { return shortSha; }
    @NonNull public String getAuthorName() { return authorName; }
    public long getTimestampMillis() { return timestampMillis; }
    @NonNull public String getLineContent() { return lineContent; }
}
