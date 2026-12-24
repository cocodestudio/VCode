package com.cocode.vcode.ide.git.model;

/**
 * Snapshot of the repository's current operational state, detached HEAD status, and index.lock presence.
 */
public final class RepoStateInfo {

    public enum RepoState {
        SAFE,
        MERGING,
        REBASING,
        CHERRY_PICKING,
        REVERTING,
        BISECTING
    }

    public static final RepoStateInfo SAFE = new RepoStateInfo(RepoState.SAFE, false, "", false, 0L);

    private final RepoState state;
    private final boolean detachedHead;
    private final String headShortSha;
    private final boolean hasIndexLock;
    private final long indexLockAgeMs;

    public RepoStateInfo(RepoState state,
                         boolean detachedHead,
                         String headShortSha,
                         boolean hasIndexLock,
                         long indexLockAgeMs) {
        this.state = state != null ? state : RepoState.SAFE;
        this.detachedHead = detachedHead;
        this.headShortSha = headShortSha != null ? headShortSha : "";
        this.hasIndexLock = hasIndexLock;
        this.indexLockAgeMs = Math.max(0L, indexLockAgeMs);
    }

    public RepoState getState() {
        return state;
    }

    public boolean isDetachedHead() {
        return detachedHead;
    }

    public String getHeadShortSha() {
        return headShortSha;
    }

    public boolean hasIndexLock() {
        return hasIndexLock;
    }

    public long getIndexLockAgeMs() {
        return indexLockAgeMs;
    }

    public boolean needsBanner() {
        return state != RepoState.SAFE || detachedHead || hasIndexLock;
    }
}
