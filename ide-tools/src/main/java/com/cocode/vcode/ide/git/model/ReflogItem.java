package com.cocode.vcode.ide.git.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;

/**
 * Immutable representation of a HEAD reflog entry.
 */
public final class ReflogItem {
    private final int index;
    private final String oldSha;
    private final String newSha;
    private final String shortSha;
    private final String message;
    private final String authorName;
    private final long timestampMillis;

    public ReflogItem(int index,
                      @NonNull String oldSha,
                      @NonNull String newSha,
                      @NonNull String shortSha,
                      @NonNull String message,
                      @NonNull String authorName,
                      long timestampMillis) {
        this.index = index;
        this.oldSha = oldSha;
        this.newSha = newSha;
        this.shortSha = shortSha;
        this.message = message;
        this.authorName = authorName;
        this.timestampMillis = timestampMillis;
    }

    public int getIndex() { return index; }
    @NonNull public String getOldSha() { return oldSha; }
    @NonNull public String getNewSha() { return newSha; }
    @NonNull public String getShortSha() { return shortSha; }
    @NonNull public String getMessage() { return message; }
    @NonNull public String getAuthorName() { return authorName; }
    public long getTimestampMillis() { return timestampMillis; }
}
