package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.RepoStateInfo;

import org.eclipse.jgit.api.CherryPickResult;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.RebaseCommand;
import org.eclipse.jgit.api.RebaseResult;
import org.eclipse.jgit.api.errors.CheckoutConflictException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Handles merge modes (default / --no-ff / --squash), cherry-pick, rebase lifecycle,
 * detached HEAD checkout, repository state inspection, and stale index.lock recovery.
 */
final class GitRebaseCherryPickService {

    private static final Pattern HEX_40 = Pattern.compile("^[0-9a-fA-F]{40}$");

    private final GitRepoHandle handle;
    private final GitCommitHistoryService commitHistory;

    GitRebaseCherryPickService(@NonNull GitRepoHandle handle, @NonNull GitCommitHistoryService commitHistory) {
        this.handle = handle;
        this.commitHistory = commitHistory;
    }

    void mergeBranch(@NonNull String branchName,
                     @NonNull GitRepository.MergeMode mode,
                     @Nullable String authorName,
                     @Nullable String authorEmail) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            MergeResult result;
            handle.acquireWrite();
            try {
                handle.checkClosed();
                if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                    commitHistory.ensureUserConfig(authorName, authorEmail);
                }
                Git git = handle.getGit();
                ObjectId branchId = git.getRepository().resolve(branchName);
                if (branchId == null) {
                    throw new IllegalArgumentException("Branch reference not found: " + branchName);
                }
                MergeCommand cmd = git.merge().include(branchId);
                if (mode == GitRepository.MergeMode.NO_FF) {
                    cmd.setFastForward(MergeCommand.FastForwardMode.NO_FF);
                } else if (mode == GitRepository.MergeMode.SQUASH) {
                    cmd.setSquash(true).setCommit(false);
                }
                result = cmd.call();
            } catch (CheckoutConflictException e) {
                throw toCheckoutConflict(e);
            } finally {
                handle.releaseWrite();
            }
            if (result != null) {
                if (result.getMergeStatus() == MergeResult.MergeStatus.CONFLICTING) {
                    Set<String> conflicts = result.getConflicts() != null
                            ? result.getConflicts().keySet() : new HashSet<>();
                    throw new GitRepository.GitConflictException("Merge conflicts detected", new ArrayList<>(conflicts));
                }
                if (result.getMergeStatus() == MergeResult.MergeStatus.CHECKOUT_CONFLICT) {
                    List<String> conflicts = result.getCheckoutConflicts() != null
                            ? result.getCheckoutConflicts() : new ArrayList<>();
                    throw new GitRepository.GitCheckoutConflictException(
                            "Checkout conflict with files: " + String.join(", ", conflicts), conflicts);
                }
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void cherryPick(@NonNull String commitSha,
                    @Nullable String authorName,
                    @Nullable String authorEmail) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            CherryPickResult result;
            List<String> conflicts = new ArrayList<>();
            handle.acquireWrite();
            try {
                handle.checkClosed();
                if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                    commitHistory.ensureUserConfig(authorName, authorEmail);
                }
                Git git = handle.getGit();
                ObjectId commitId = git.getRepository().resolve(commitSha.trim());
                if (commitId == null) {
                    throw new IllegalArgumentException("Commit SHA not found: " + commitSha);
                }
                result = git.cherryPick().include(commitId).call();
                if (result.getStatus() == CherryPickResult.CherryPickStatus.CONFLICTING) {
                    conflicts.addAll(git.status().call().getConflicting());
                }
            } finally {
                handle.releaseWrite();
            }
            if (result.getStatus() == CherryPickResult.CherryPickStatus.CONFLICTING) {
                throw new GitRepository.GitConflictException("Cherry-pick conflicts detected", conflicts);
            }
            if (result.getStatus() != CherryPickResult.CherryPickStatus.OK) {
                throw new Exception("Cherry-pick failed: " + result.getStatus());
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void rebase(@NonNull String upstreamRef) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            RebaseResult result;
            List<String> conflicts = new ArrayList<>();
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Git git = handle.getGit();
                result = git.rebase().setUpstream(upstreamRef.trim()).call();
                if (result.getStatus() == RebaseResult.Status.STOPPED
                        || result.getStatus() == RebaseResult.Status.CONFLICTS) {
                    conflicts.addAll(git.status().call().getConflicting());
                }
            } finally {
                handle.releaseWrite();
            }
            if (result.getStatus() == RebaseResult.Status.STOPPED
                    || result.getStatus() == RebaseResult.Status.CONFLICTS) {
                throw new GitRepository.GitConflictException("Rebase conflicts detected", conflicts);
            }
            if (!result.getStatus().isSuccessful()) {
                throw new Exception("Rebase failed: " + result.getStatus());
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void rebaseContinue(@Nullable String authorName, @Nullable String authorEmail) throws Exception {
        runRebaseOperation(RebaseCommand.Operation.CONTINUE, authorName, authorEmail);
    }

    void rebaseSkip() throws Exception {
        runRebaseOperation(RebaseCommand.Operation.SKIP, null, null);
    }

    void rebaseAbort() throws Exception {
        runRebaseOperation(RebaseCommand.Operation.ABORT, null, null);
    }

    private void runRebaseOperation(@NonNull RebaseCommand.Operation op,
                                    @Nullable String authorName,
                                    @Nullable String authorEmail) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            RebaseResult result;
            List<String> conflicts = new ArrayList<>();
            handle.acquireWrite();
            try {
                handle.checkClosed();
                if (op == RebaseCommand.Operation.CONTINUE
                        && authorName != null && !authorName.isEmpty()
                        && authorEmail != null && !authorEmail.isEmpty()) {
                    commitHistory.ensureUserConfig(authorName, authorEmail);
                }
                Git git = handle.getGit();
                result = git.rebase().setOperation(op).call();
                if (result.getStatus() == RebaseResult.Status.STOPPED
                        || result.getStatus() == RebaseResult.Status.CONFLICTS) {
                    conflicts.addAll(git.status().call().getConflicting());
                }
            } finally {
                handle.releaseWrite();
            }
            if (op != RebaseCommand.Operation.ABORT) {
                if (result.getStatus() == RebaseResult.Status.STOPPED
                        || result.getStatus() == RebaseResult.Status.CONFLICTS) {
                    throw new GitRepository.GitConflictException("Rebase conflicts detected", conflicts);
                }
                if (!result.getStatus().isSuccessful() && result.getStatus() != RebaseResult.Status.NOTHING_TO_COMMIT) {
                    throw new Exception("Rebase " + op.name().toLowerCase() + " failed: " + result.getStatus());
                }
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void checkoutCommitDetached(@NonNull String commitSha) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                handle.getGit().checkout().setName(commitSha.trim()).call();
            } finally {
                handle.releaseWrite();
            }
            handle.notifyPostCheckout(commitSha.trim());
        } catch (CheckoutConflictException e) {
            throw toCheckoutConflict(e);
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    @NonNull
    RepoStateInfo getRepositoryStateSummary() {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return RepoStateInfo.SAFE;
            }
            Repository repo = git.getRepository();
            RepositoryState rs = repo.getRepositoryState();
            RepoStateInfo.RepoState state = mapRepoState(rs);

            boolean detached = false;
            String shortSha = "";
            try {
                String fullBranch = repo.getFullBranch();
                if (fullBranch != null && HEX_40.matcher(fullBranch).matches()) {
                    detached = true;
                    shortSha = fullBranch.substring(0, 7);
                }
            } catch (Exception ignored) {
            }

            File gitDir = repo.getDirectory();
            File indexLock = gitDir != null ? new File(gitDir, "index.lock") : null;
            boolean hasLock = indexLock != null && indexLock.exists();
            long lockAgeMs = hasLock ? Math.max(0L, System.currentTimeMillis() - indexLock.lastModified()) : 0L;
            return new RepoStateInfo(state, detached, shortSha, hasLock, lockAgeMs);
        } finally {
            handle.releaseRead();
        }
    }

    boolean removeStaleIndexLock() {
        handle.acquireWrite();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return false;
            }
            File gitDir = git.getRepository().getDirectory();
            if (gitDir == null) return false;
            File indexLock = new File(gitDir, "index.lock");
            return indexLock.exists() && indexLock.delete();
        } finally {
            handle.releaseWrite();
        }
    }

    private static RepoStateInfo.RepoState mapRepoState(RepositoryState rs) {
        if (rs == null) return RepoStateInfo.RepoState.SAFE;
        if (rs.isRebasing()) return RepoStateInfo.RepoState.REBASING;
        switch (rs) {
            case MERGING:
            case MERGING_RESOLVED:
                return RepoStateInfo.RepoState.MERGING;
            case CHERRY_PICKING:
            case CHERRY_PICKING_RESOLVED:
                return RepoStateInfo.RepoState.CHERRY_PICKING;
            case REVERTING:
            case REVERTING_RESOLVED:
                return RepoStateInfo.RepoState.REVERTING;
            case BISECTING:
                return RepoStateInfo.RepoState.BISECTING;
            default:
                return RepoStateInfo.RepoState.SAFE;
        }
    }

    private static GitRepository.GitCheckoutConflictException toCheckoutConflict(CheckoutConflictException e) {
        List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
        String detail = conflicts.isEmpty() ? e.getMessage() : String.join(", ", conflicts);
        return new GitRepository.GitCheckoutConflictException("Checkout conflict with files: " + detail, conflicts);
    }
}
