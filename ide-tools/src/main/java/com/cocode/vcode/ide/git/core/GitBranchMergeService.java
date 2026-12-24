package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.BranchItem;
import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.utils.DateUtils;

import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.CreateBranchCommand;
import org.eclipse.jgit.api.FetchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ListBranchCommand;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.StashCreateCommand;
import org.eclipse.jgit.api.errors.CanceledException;
import org.eclipse.jgit.api.errors.CheckoutConflictException;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.NotMergedException;
import org.eclipse.jgit.api.errors.StashApplyFailureException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.lib.BranchTrackingStatus;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.FetchResult;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.TrackingRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Coordinates branches, checkouts, merges, reverts, resets, stashes, and remote sync.
 */
final class GitBranchMergeService {

    private final GitRepoHandle handle;
    private final GitCommitHistoryService commitHistory;

    GitBranchMergeService(@NonNull GitRepoHandle handle, @NonNull GitCommitHistoryService commitHistory) {
        this.handle = handle;
        this.commitHistory = commitHistory;
    }

    List<BranchItem> getBranches(boolean remote) throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) return new ArrayList<>();
            ListBranchCommand command = git.branchList();
            if (remote) {
                command.setListMode(ListBranchCommand.ListMode.REMOTE);
            }
            List<Ref> refs = command.call();
            List<BranchItem> items = new ArrayList<>();
            String currentBranch = git.getRepository().getFullBranch();
            for (Ref ref : refs) {
                String shortName = Repository.shortenRefName(ref.getName());
                if (remote && (shortName.endsWith("/HEAD") || ref.getName().endsWith("/HEAD"))) {
                    continue;
                }
                boolean active = ref.getName().equals(currentBranch);
                items.add(new BranchItem(
                        shortName,
                        active,
                        ref.getName().startsWith("refs/remotes/"),
                        ref.getObjectId() != null ? ref.getObjectId().abbreviate(7).name() : ""
                ));
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    void checkoutBranch(String name) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                handle.getGit().checkout().setName(name).call();
            } finally {
                handle.releaseWrite();
            }
            handle.notifyPostCheckout(name);
        } catch (CheckoutConflictException e) {
            throw toCheckoutConflict(e);
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void checkoutRemoteBranchAsLocal(String remoteName) throws Exception {
        String localName = remoteName.contains("/")
                ? remoteName.substring(remoteName.indexOf('/') + 1)
                : remoteName;
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Git git = handle.getGit();
                Ref existingLocal = git.getRepository().findRef("refs/heads/" + localName);
                if (existingLocal != null) {
                    git.checkout().setName(localName).call();
                } else {
                    git.checkout()
                            .setCreateBranch(true)
                            .setName(localName)
                            .setStartPoint(remoteName)
                            .setUpstreamMode(CreateBranchCommand.SetupUpstreamMode.TRACK)
                            .call();
                }
            } finally {
                handle.releaseWrite();
            }
            handle.notifyPostCheckout(localName);
        } catch (CheckoutConflictException e) {
            throw toCheckoutConflict(e);
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void createBranch(String name, String from) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().branchCreate().setName(name).setStartPoint(from).call();
        } finally {
            handle.releaseWrite();
        }
    }

    void deleteBranch(String name, boolean force) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().branchDelete().setBranchNames(name).setForce(force).call();
        } catch (NotMergedException e) {
            throw new GitRepository.GitBranchNotMergedException(name);
        } finally {
            handle.releaseWrite();
        }
    }

    void renameBranch(String oldName, String newName) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().branchRename().setOldName(oldName).setNewName(newName).call();
        } finally {
            handle.releaseWrite();
        }
    }

    void revertCommit(String commitSha, String authorName, String authorEmail) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            RevCommit result;
            Git git;
            handle.acquireWrite();
            try {
                handle.checkClosed();
                git = handle.getGit();
                ObjectId commitId = git.getRepository().resolve(commitSha);
                if (commitId == null) throw new IllegalArgumentException("Commit SHA not found");
                commitHistory.ensureUserConfig(authorName, authorEmail);
                result = git.revert().include(commitId).call();
            } finally {
                handle.releaseWrite();
            }
            if (result == null) {
                List<String> conflicts = new ArrayList<>(git.status().call().getConflicting());
                if (!conflicts.isEmpty()) {
                    throw new GitRepository.GitConflictException("Revert conflicts detected", conflicts);
                }
                throw new Exception("Revert failed. The commit may already have been reverted.");
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void mergeBranch(String branchName, @Nullable String authorName, @Nullable String authorEmail) throws Exception {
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
                if (branchId == null) throw new IllegalArgumentException("Branch reference not found");
                result = git.merge().include(branchId).call();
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

    String push(String remoteUrl, String pat, String branch) throws Exception {
        Repository repo;
        handle.acquireRead();
        try {
            handle.checkClosed();
            repo = handle.getGit().getRepository();
        } finally {
            handle.releaseRead();
        }

        Iterable<PushResult> results;
        handle.acquireNetwork();
        try {
            if (handle.isClosed()) {
                throw new IllegalStateException("Git repository is closed");
            }
            try (Git networkGit = new Git(repo)) {
                PushCommand pushCommand = networkGit.push().setRemote("origin").add(branch);
                if (remoteUrl != null && remoteUrl.startsWith("http")) {
                    pushCommand.setCredentialsProvider(
                            new UsernamePasswordCredentialsProvider(pat != null ? pat : "token", pat != null ? pat : ""));
                } else {
                    pushCommand.setTransportConfigCallback(
                            SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
                }
                results = pushCommand.call();
            }
        } finally {
            handle.releaseNetwork();
        }

        for (PushResult result : results) {
            for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                validateRemoteRefUpdate(update, branch);
            }
        }

        handle.acquireWrite();
        try {
            if (!handle.isClosed()) {
                StoredConfig config = repo.getConfig();
                String trackingRemote = config.getString("branch", branch, "remote");
                if (trackingRemote == null || trackingRemote.isEmpty()) {
                    config.setString("branch", branch, "remote", "origin");
                    config.setString("branch", branch, "merge", "refs/heads/" + branch);
                    config.save();
                }
            }
        } catch (Exception ignored) {
        } finally {
            handle.releaseWrite();
        }
        return "Push completed successfully.";
    }

    String pull(String remoteUrl, String pat, String branch,
                @Nullable String authorName, @Nullable String authorEmail) throws Exception {
        Repository repo;
        handle.acquireWrite();
        try {
            handle.checkClosed();
            if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                commitHistory.ensureUserConfig(authorName, authorEmail);
            }
            commitHistory.ensureOriginConfigured(remoteUrl);
            repo = handle.getGit().getRepository();
        } finally {
            handle.releaseWrite();
        }

        handle.notifyPrePull();
        FetchResult fetchResult;
        handle.acquireNetwork();
        try {
            if (handle.isClosed()) {
                throw new IllegalStateException("Git repository is closed");
            }
            try (Git networkGit = new Git(repo)) {
                FetchCommand fetchCommand = networkGit.fetch()
                        .setRemote("origin")
                        .setRemoveDeletedRefs(true)
                        .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/origin/*"));
                if (remoteUrl != null && remoteUrl.startsWith("http")) {
                    fetchCommand.setCredentialsProvider(
                            new UsernamePasswordCredentialsProvider(pat != null ? pat : "token", pat != null ? pat : ""));
                } else {
                    fetchCommand.setTransportConfigCallback(
                            SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
                }
                fetchResult = fetchCommand.call();
            }
        } catch (Exception e) {
            handle.notifyPostPull(false, Collections.emptyList());
            throw e;
        } finally {
            handle.releaseNetwork();
        }

        File workTree = handle.resolveWorkTree();
        MergeResult mergeResult;
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Git git = handle.getGit();
                ObjectId remoteBranchId = repo.resolve("refs/remotes/origin/" + branch);
                if (remoteBranchId == null) {
                    handle.notifyPostPull(false, Collections.emptyList());
                    throw new Exception("Remote branch 'origin/" + branch + "' was not found.");
                }
                mergeResult = git.merge().include(remoteBranchId).call();
            } catch (CheckoutConflictException e) {
                handle.notifyPostPull(false, Collections.emptyList());
                throw toCheckoutConflict(e);
            } finally {
                handle.releaseWrite();
            }

            if (mergeResult != null && !mergeResult.getMergeStatus().isSuccessful()) {
                handle.notifyPostPull(false, Collections.emptyList());
                if (mergeResult.getMergeStatus() == MergeResult.MergeStatus.CONFLICTING) {
                    Set<String> conflicts = mergeResult.getConflicts() != null
                            ? mergeResult.getConflicts().keySet() : new HashSet<>();
                    throw new GitRepository.GitConflictException("Merge conflicts detected", new ArrayList<>(conflicts));
                }
                if (mergeResult.getMergeStatus() == MergeResult.MergeStatus.CHECKOUT_CONFLICT) {
                    List<String> conflicts = mergeResult.getCheckoutConflicts() != null
                            ? mergeResult.getCheckoutConflicts() : new ArrayList<>();
                    throw new GitRepository.GitCheckoutConflictException(
                            "Checkout conflict with files: " + String.join(", ", conflicts), conflicts);
                }
                throw new Exception("Pull failed: " + mergeResult.getMergeStatus());
            }

            handle.notifyPostPull(true, new ArrayList<>());
            if (fetchResult != null && !fetchResult.getTrackingRefUpdates().isEmpty()) {
                return "Pulled successfully. " + fetchResult.getTrackingRefUpdates().size() + " ref(s) updated.";
            }
            return "Already up to date.";
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    String fetch(String remoteUrl, String pat) throws Exception {
        Repository repo;
        handle.acquireWrite();
        try {
            handle.checkClosed();
            commitHistory.ensureOriginConfigured(remoteUrl);
            repo = handle.getGit().getRepository();
        } finally {
            handle.releaseWrite();
        }

        FetchResult result;
        handle.acquireNetwork();
        try {
            if (handle.isClosed()) {
                throw new IllegalStateException("Git repository is closed");
            }
            try (Git networkGit = new Git(repo)) {
                FetchCommand fetchCommand = networkGit.fetch()
                        .setRemote("origin")
                        .setRemoveDeletedRefs(true)
                        .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/origin/*"));

                if (remoteUrl != null && remoteUrl.startsWith("http")) {
                    fetchCommand.setCredentialsProvider(
                            new UsernamePasswordCredentialsProvider(pat != null ? pat : "token", pat != null ? pat : ""));
                } else {
                    fetchCommand.setTransportConfigCallback(
                            SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
                }
                result = fetchCommand.call();
            }
        } finally {
            handle.releaseNetwork();
        }

        Collection<TrackingRefUpdate> updates = result.getTrackingRefUpdates();
        if (updates == null || updates.isEmpty()) {
            return "Already up to date. No new changes on remote.";
        }
        StringBuilder sb = new StringBuilder();
        for (TrackingRefUpdate u : updates) {
            String branch = Repository.shortenRefName(u.getLocalName());
            String type = getTrackingUpdateType(u);
            if (sb.length() > 0) sb.append("\n");
            sb.append("  ").append(branch).append(" (").append(type).append(")");
        }
        return "Fetched " + updates.size() + " ref(s):\n" + sb;
    }

    GitRepository.BranchComparison getBranchComparison(String localBranch, String remoteBranch) {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return new GitRepository.BranchComparison(0, 0, localBranch, remoteBranch, false);
            }
            Repository repo = git.getRepository();
            try {
                String resolvedLocal = localBranch != null && !localBranch.isEmpty()
                        ? localBranch : commitHistory.getCurrentBranchName();
                String resolvedRemote = remoteBranch != null && !remoteBranch.isEmpty()
                        ? remoteBranch : "origin/" + resolvedLocal;

                BranchTrackingStatus status = BranchTrackingStatus.of(repo, resolvedLocal);
                if (status != null) {
                    return new GitRepository.BranchComparison(
                            status.getAheadCount(), status.getBehindCount(),
                            resolvedLocal, status.getRemoteTrackingBranch(), true);
                }

                ObjectId localId = repo.resolve("refs/heads/" + resolvedLocal);
                ObjectId remoteId = resolveRemoteRefId(repo, resolvedRemote);
                if (remoteId == null) {
                    return new GitRepository.BranchComparison(0, 0, resolvedLocal, resolvedRemote, false);
                }
                if (localId == null) {
                    return new GitRepository.BranchComparison(
                            0, countCommits(repo, remoteId, null), resolvedLocal, resolvedRemote, true);
                }
                int behind = countCommits(repo, remoteId, localId);
                int ahead = countCommits(repo, localId, remoteId);
                return new GitRepository.BranchComparison(ahead, behind, resolvedLocal, resolvedRemote, true);
            } catch (Exception e) {
                IdeLogger.Global.e("VCode", "Error comparing branches: " + localBranch + " vs " + remoteBranch, e);
                return new GitRepository.BranchComparison(0, 0, localBranch, remoteBranch, false);
            }
        } finally {
            handle.releaseRead();
        }
    }

    List<CommitItem> getIncomingCommits(String localBranch, String remoteBranch) throws Exception {
        handle.acquireRead();
        try {
            List<CommitItem> items = new ArrayList<>();
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) return items;
            Repository repo = git.getRepository();

            String resolvedLocal = localBranch != null && !localBranch.isEmpty()
                    ? localBranch : commitHistory.getCurrentBranchName();
            String resolvedRemote = remoteBranch != null && !remoteBranch.isEmpty()
                    ? remoteBranch : "origin/" + resolvedLocal;

            ObjectId localId = repo.resolve("refs/heads/" + resolvedLocal);
            ObjectId remoteId = resolveRemoteRefId(repo, resolvedRemote);
            if (remoteId == null) return items;

            try (RevWalk walk = new RevWalk(repo)) {
                walk.markStart(walk.parseCommit(remoteId));
                if (localId != null) {
                    walk.markUninteresting(walk.parseCommit(localId));
                }
                for (RevCommit commit : walk) {
                    items.add(new CommitItem(
                            commit.getName(),
                            commit.abbreviate(7).name(),
                            commit.getFullMessage(),
                            commit.getAuthorIdent().getName(),
                            DateUtils.formatDate(commit.getAuthorIdent().getWhen())
                    ));
                }
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    List<CommitItem> getBranchCommits(String refName, int limit) throws Exception {
        handle.acquireRead();
        try {
            List<CommitItem> items = new ArrayList<>();
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) return items;
            Repository repo = git.getRepository();
            ObjectId refId = resolveRemoteRefId(repo, refName);
            if (refId == null) return items;

            try (RevWalk walk = new RevWalk(repo)) {
                walk.markStart(walk.parseCommit(refId));
                int count = 0;
                for (RevCommit commit : walk) {
                    items.add(new CommitItem(
                            commit.getName(),
                            commit.abbreviate(7).name(),
                            commit.getFullMessage(),
                            commit.getAuthorIdent().getName(),
                            DateUtils.formatDate(commit.getAuthorIdent().getWhen())
                    ));
                    count++;
                    if (limit > 0 && count >= limit) break;
                }
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    List<GitFileItem> getChangedFilesBetweenRefs(String oldRef, String newRef) throws Exception {
        handle.acquireRead();
        try {
            List<GitFileItem> items = new ArrayList<>();
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) return items;
            Repository repo = git.getRepository();

            ObjectId oldId = repo.resolve(oldRef + "^{tree}");
            ObjectId newId = repo.resolve(newRef + "^{tree}");
            if (oldId == null || newId == null) return items;

            try (ObjectReader reader = repo.newObjectReader();
                 ByteArrayOutputStream baos = new ByteArrayOutputStream();
                 DiffFormatter df = new DiffFormatter(baos)) {
                df.setRepository(repo);
                CanonicalTreeParser oldTree = new CanonicalTreeParser();
                oldTree.reset(reader, oldId);
                CanonicalTreeParser newTree = new CanonicalTreeParser();
                newTree.reset(reader, newId);

                for (DiffEntry diff : df.scan(oldTree, newTree)) {
                    String path = diff.getChangeType() == DiffEntry.ChangeType.DELETE
                            ? diff.getOldPath() : diff.getNewPath();
                    String status = "M";
                    if (diff.getChangeType() == DiffEntry.ChangeType.ADD) status = "A";
                    else if (diff.getChangeType() == DiffEntry.ChangeType.DELETE) status = "D";
                    items.add(new GitFileItem(path, new File(path).getName(), status, false));
                }
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    void stashCreate(@Nullable String message) throws Exception {
        stashCreate(message, false);
    }

    void stashCreate(@Nullable String message, boolean includeUntracked) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                StashCreateCommand cmd = handle.getGit().stashCreate()
                        .setIncludeUntracked(includeUntracked);
                if (message != null && !message.trim().isEmpty()) {
                    cmd.setWorkingDirectoryMessage(message.trim());
                }
                cmd.call();
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void clearStashes() throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().stashDrop().setAll(true).call();
        } finally {
            handle.releaseWrite();
        }
    }

    void createBranchFromStash(int stashId, @NonNull String branchName) throws Exception {
        String cleanBranch = branchName.trim();
        if (cleanBranch.isEmpty() || !Repository.isValidRefName("refs/heads/" + cleanBranch)) {
            throw new IllegalArgumentException("Invalid branch name: " + branchName);
        }
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Git git = handle.getGit();
                Repository repo = git.getRepository();
                ObjectId parentId = repo.resolve("stash@{" + stashId + "}^1");
                if (parentId == null) {
                    throw new IllegalArgumentException("Stash entry not found: stash@{" + stashId + "}");
                }
                git.checkout()
                        .setCreateBranch(true)
                        .setName(cleanBranch)
                        .setStartPoint(parentId.getName())
                        .call();
                applyStashOrThrowConflict(stashId, "Conflicts detected while applying stash to branch '" + cleanBranch + "'");
            } catch (CheckoutConflictException e) {
                throw toCheckoutConflict(e);
            } finally {
                handle.releaseWrite();
            }
            handle.notifyPostCheckout(cleanBranch);
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void stashApply(int stashId) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                applyStashOrThrowConflict(stashId, "Stash apply conflicts detected");
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void stashPop(int stashId) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                applyStashOrThrowConflict(stashId, "Stash pop conflicts detected");
                handle.getGit().stashDrop().setStashRef(stashId).call();
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void stashDrop(int stashId) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().stashDrop().setStashRef(stashId).call();
        } finally {
            handle.releaseWrite();
        }
    }

    Collection<RevCommit> stashList() throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) return Collections.emptyList();
            return git.stashList().call();
        } finally {
            handle.releaseRead();
        }
    }

    void reset(ResetCommand.ResetType mode, String commitRef) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                handle.getGit().reset().setMode(mode).setRef(commitRef).call();
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    private void applyStashOrThrowConflict(int stashId, @NonNull String conflictMessage) throws Exception {
        Git git = handle.getGit();
        try {
            git.stashApply().setStashRef("stash@{" + stashId + "}").call();
        } catch (StashApplyFailureException e) {
            List<String> conflicts = new ArrayList<>(git.status().call().getConflicting());
            if (!conflicts.isEmpty()) {
                throw new GitRepository.GitConflictException(conflictMessage, conflicts);
            }
            throw e;
        }
        List<String> conflicts = new ArrayList<>(git.status().call().getConflicting());
        if (!conflicts.isEmpty()) {
            throw new GitRepository.GitConflictException(conflictMessage, conflicts);
        }
    }

    private static GitRepository.GitCheckoutConflictException toCheckoutConflict(CheckoutConflictException e) {
        List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
        String detail = conflicts.isEmpty() ? e.getMessage() : String.join(", ", conflicts);
        return new GitRepository.GitCheckoutConflictException("Checkout conflict with files: " + detail, conflicts);
    }

    private static void validateRemoteRefUpdate(RemoteRefUpdate update, String branch) throws Exception {
        RemoteRefUpdate.Status status = update.getStatus();
        if (status == RemoteRefUpdate.Status.OK || status == RemoteRefUpdate.Status.UP_TO_DATE) {
            return;
        }
        if (status == RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD) {
            throw new Exception(
                    "Push rejected: remote has changes your local branch doesn't have.\n" +
                            "Pull first to integrate remote changes, then push again.\n" +
                            "(Hint: Go to the Remote tab → Pull → then try Push again)");
        }
        if (status == RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED) {
            throw new Exception(
                    "Push rejected: the remote ref changed while preparing the push.\nPull first, then try again.");
        }
        if (status == RemoteRefUpdate.Status.REJECTED_OTHER_REASON) {
            throw new Exception("Push rejected by remote: "
                    + (update.getMessage() != null ? update.getMessage() : "unknown reason"));
        }
        if (status == RemoteRefUpdate.Status.NON_EXISTING) {
            throw new Exception("Push failed: branch '" + branch + "' does not exist on remote.\n" +
                    "Use 'Push' on an existing branch or create it on GitHub first.");
        }
        if (status != null && status.name().startsWith("REJECTED")) {
            throw new Exception("Push rejected (" + status.name().toLowerCase().replace('_', ' ') + "): "
                    + (update.getMessage() != null ? update.getMessage() : "see remote logs"));
        }
    }

    @NonNull
    private static String getTrackingUpdateType(TrackingRefUpdate u) {
        RefUpdate.Result r = u.getResult();
        if (r == RefUpdate.Result.NEW) return "new branch";
        if (r == RefUpdate.Result.FAST_FORWARD) return "updated";
        if (r == RefUpdate.Result.FORCED) return "forced";
        if (r != null && r.name().contains("DELETE")) return "pruned";
        if (r == RefUpdate.Result.NO_CHANGE) return "up to date";
        return r != null ? r.name().toLowerCase().replace('_', ' ') : "updated";
    }

    @Nullable
    private static ObjectId resolveRemoteRefId(Repository repo, String remoteName) throws Exception {
        ObjectId id = repo.resolve(remoteName.startsWith("refs/") ? remoteName : "refs/remotes/" + remoteName);
        return id != null ? id : repo.resolve(remoteName);
    }

    private static int countCommits(Repository repo, ObjectId start, @Nullable ObjectId uninteresting) {
        int count = 0;
        try (RevWalk walk = new RevWalk(repo)) {
            walk.markStart(walk.parseCommit(start));
            if (uninteresting != null) {
                walk.markUninteresting(walk.parseCommit(uninteresting));
            }
            for (RevCommit ignored : walk) {
                count++;
            }
        } catch (Exception ignored) {
        }
        return count;
    }

    static GitOperationResult cloneRepo(@Nullable File filesDir, String url, File targetDir,
                                        String username, String token,
                                        @Nullable GitRepository.CloneProgressCallback callback,
                                        @Nullable BooleanSupplier isCancelled) {
        BooleanSupplier cancelCheck = isCancelled != null ? isCancelled : () -> false;
        if (cancelCheck.getAsBoolean()) {
            deleteQuietly(targetDir);
            return GitOperationResult.cancelled("Clone cancelled");
        }
        try {
            CloneCommand clone = Git.cloneRepository().setURI(url).setDirectory(targetDir);
            if (url.startsWith("http")) {
                String authUser = (username != null && !username.trim().isEmpty())
                        ? username.trim()
                        : (token != null ? token : "token");
                clone.setCredentialsProvider(
                        new UsernamePasswordCredentialsProvider(authUser, token != null ? token : ""));
            } else {
                File keyRoot = filesDir != null ? filesDir : StoragePaths.Global.get().filesDir();
                clone.setTransportConfigCallback(SshKeyManager.getTransportConfigCallback(keyRoot));
            }
            clone.setProgressMonitor(new ProgressMonitor() {
                private int totalWork;
                private int completedWork;
                private String currentTask;
                private long lastUpdateTime;

                @Override public void start(int totalTasks) {}

                @Override
                public void beginTask(String title, int total) {
                    this.currentTask = title;
                    this.totalWork = total;
                    this.completedWork = 0;
                    this.lastUpdateTime = System.currentTimeMillis();
                    if (callback != null) callback.onProgress(title, 0, total);
                }

                @Override
                public void update(int completed) {
                    this.completedWork += completed;
                    if (callback != null) {
                        long now = System.currentTimeMillis();
                        if (now - lastUpdateTime > 200 || completedWork == totalWork) {
                            callback.onProgress(currentTask, completedWork, totalWork);
                            callback.onUpdate(completedWork);
                            lastUpdateTime = now;
                        }
                    }
                }

                @Override
                public void endTask() {
                    if (callback != null) callback.onTaskDone();
                }

                @Override public boolean isCancelled() { return cancelCheck.getAsBoolean(); }

                @Override public void showDuration(boolean enabled) {}
            });
            try (Git result = clone.call()) {
                if (cancelCheck.getAsBoolean()) {
                    deleteQuietly(targetDir);
                    return GitOperationResult.cancelled("Clone cancelled");
                }
                return GitOperationResult.success("Repository cloned successfully");
            }
        } catch (CanceledException e) {
            deleteQuietly(targetDir);
            return GitOperationResult.cancelled("Clone cancelled");
        } catch (GitAPIException e) {
            if (cancelCheck.getAsBoolean()) {
                deleteQuietly(targetDir);
                return GitOperationResult.cancelled("Clone cancelled");
            }
            return GitOperationResult.error("Clone failed: " + e.getMessage());
        }
    }

    private static void deleteQuietly(@Nullable File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteQuietly(child);
                }
            }
        }
        target.delete();
    }
}
