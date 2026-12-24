package com.cocode.vcode.ide.git.model;

/**
 * Immutable metadata for a local Git tag (lightweight or annotated).
 */
public final class TagItem {

    private final String name;
    private final String targetSha;
    private final boolean annotated;
    private final String message;
    private final String taggerName;
    private final long timestampMillis;

    public TagItem(String name,
                   String targetSha,
                   boolean annotated,
                   String message,
                   String taggerName,
                   long timestampMillis) {
        this.name = name != null ? name : "";
        this.targetSha = targetSha != null ? targetSha : "";
        this.annotated = annotated;
        this.message = message != null ? message : "";
        this.taggerName = taggerName != null ? taggerName : "";
        this.timestampMillis = timestampMillis;
    }

    public String getName() {
        return name;
    }

    public String getTargetSha() {
        return targetSha;
    }

    public boolean isAnnotated() {
        return annotated;
    }

    public String getMessage() {
        return message;
    }

    public String getTaggerName() {
        return taggerName;
    }

    public long getTimestampMillis() {
        return timestampMillis;
    }
}
