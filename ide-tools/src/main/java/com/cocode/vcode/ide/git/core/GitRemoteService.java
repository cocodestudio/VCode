package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.RemoteItem;

import org.eclipse.jgit.api.FetchCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.RebaseCommand;
import org.eclipse.jgit.api.RebaseResult;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.TransportCommand;
import org.eclipse.jgit.api.errors.CheckoutConflictException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.FetchResult;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefLeaseSpec;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteConfig;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.TrackingRefUpdate;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Handles multi-remote CRUD, off-lock fetchAll/push/pull/sync, --force-with-lease,
 * pull --rebase, and pull --autostash.
 */
final class GitRemoteService {

    private final GitRepoHandle handle;
    private final GitCommitHistoryService commitHistory;

    GitRemoteService(@NonNull GitRepoHandle handle, @NonNull GitCommitHistoryService commitHistory) {
        this.handle = handle;
        this.commitHistory = commitHistory;
    }

    @NonNull
    List<RemoteItem> listRemotes() throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return Collections.emptyList();
            }
            List<RemoteConfig> configs = git.remoteList().call();
            List<RemoteItem> items = new ArrayList<>(configs.size());
            for (RemoteConfig rc : configs) {
                String fetchUrl = rc.getURIs().isEmpty() ? "" : rc.getURIs().get(0).toString();
                String pushUrl = rc.getPushURIs().isEmpty() ? fetchUrl : rc.getPushURIs().get(0).toString();
                items.add(new RemoteItem(rc.getName(), fetchUrl, pushUrl));
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    void addRemote(@NonNull String name, @NonNull String url) throws Exception {
        String cleanName = name.trim();
        String cleanUrl = url.trim();
        validateRemoteName(cleanName);
        if (cleanUrl.isEmpty()) {
            throw new IllegalArgumentException("Remote URL must not be empty");
        }
        handle.acquireWrite();
        try {
            handle.checkClosed();
            StoredConfig config = handle.getGit().getRepository().getConfig();
            if (config.getString("remote", cleanName, "url") != null) {
                throw new IllegalArgumentException("Remote '" + cleanName + "' already exists.");
            }
            handle.getGit().remoteAdd()
                    .setName(cleanName)
                    .setUri(new URIish(cleanUrl))
                    .call();
            config = handle.getGit().getRepository().getConfig();
            if (config.getString("remote", cleanName, "fetch") == null) {
                config.setString("remote", cleanName, "fetch", "+refs/heads/*:refs/remotes/" + cleanName + "/*");
                config.save();
            }
        } finally {
            handle.releaseWrite();
        }
    }

    void setRemoteUrl(@NonNull String name, @NonNull String url) throws Exception {
        String cleanName = name.trim();
        String cleanUrl = url.trim();
        validateRemoteName(cleanName);
        if (cleanUrl.isEmpty()) {
            throw new IllegalArgumentException("Remote URL must not be empty");
        }
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().remoteSetUrl()
                    .setRemoteName(cleanName)
                    .setRemoteUri(new URIish(cleanUrl))
                    .call();
        } finally {
            handle.releaseWrite();
        }
    }

    void renameRemote(@NonNull String oldName, @NonNull String newName) throws Exception {
        String cleanOld = oldName.trim();
        String cleanNew = newName.trim();
        validateRemoteName(cleanOld);
        validateRemoteName(cleanNew);
        if (cleanOld.equals(cleanNew)) return;
        handle.acquireWrite();
        try {
            handle.checkClosed();
            StoredConfig config = handle.getGit().getRepository().getConfig();
            if (config.getString("remote", cleanOld, "url") == null) {
                throw new IllegalArgumentException("Remote '" + cleanOld + "' does not exist.");
            }
            if (config.getString("remote", cleanNew, "url") != null) {
                throw new IllegalArgumentException("Remote '" + cleanNew + "' already exists.");
            }
            String url = config.getString("remote", cleanOld, "url");
            String pushUrl = config.getString("remote", cleanOld, "pushurl");
            config.unsetSection("remote", cleanOld);
            config.setString("remote", cleanNew, "url", url);
            config.setString("remote", cleanNew, "fetch", "+refs/heads/*:refs/remotes/" + cleanNew + "/*");
            if (pushUrl != null && !pushUrl.isEmpty()) {
                config.setString("remote", cleanNew, "pushurl", pushUrl);
            }
            for (String branch : config.getSubsections("branch")) {
                if (cleanOld.equals(config.getString("branch", branch, "remote"))) {
                    config.setString("branch", branch, "remote", cleanNew);
                }
            }
            config.save();
        } finally {
            handle.releaseWrite();
        }
    }

    void removeRemote(@NonNull String name) throws Exception {
        String cleanName = name.trim();
        validateRemoteName(cleanName);
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().remoteRemove().setRemoteName(cleanName).call();
        } finally {
            handle.releaseWrite();
        }
    }

    String fetchAll(@Nullable String pat, @Nullable String username) throws Exception {
        List<RemoteItem> remotes = listRemotes();
        if (remotes.isEmpty()) {
            return "No remotes configured.";
        }
        int totalUpdates = 0;
        StringBuilder summary = new StringBuilder();
        for (RemoteItem remote : remotes) {
            FetchResult res = fetchRemoteInternal(remote.getName(), remote.getFetchUrl(), pat, username);
            Collection<TrackingRefUpdate> updates = res.getTrackingRefUpdates();
            int count = updates != null ? updates.size() : 0;
            totalUpdates += count;
            if (summary.length() > 0) summary.append("\n");
            summary.append(remote.getName()).append(": ").append(count == 0 ? "up to date" : count + " ref(s) updated");
        }
        return totalUpdates == 0
                ? "All remotes are up to date."
                : "Fetched " + totalUpdates + " ref(s) across " + remotes.size() + " remote(s):\n" + summary;
    }

    String fetch(@NonNull String remoteName, @Nullable String pat, @Nullable String username) throws Exception {
        String remote = remoteName.trim().isEmpty() ? "origin" : remoteName.trim();
        String url;
        handle.acquireRead();
        try {
            handle.checkClosed();
            url = handle.getGit().getRepository().getConfig().getString("remote", remote, "url");
        } finally {
            handle.releaseRead();
        }
        FetchResult res = fetchRemoteInternal(remote, url, pat, username);
        Collection<TrackingRefUpdate> updates = res.getTrackingRefUpdates();
        if (updates == null || updates.isEmpty()) {
            return "Already up to date on " + remote + ".";
        }
        return "Fetched " + updates.size() + " ref(s) from " + remote + ".";
    }

    String push(@NonNull String remoteName,
                @Nullable String pat,
                @Nullable String username,
                @Nullable String branch,
                boolean forceWithLease) throws Exception {
        String remote = remoteName.trim().isEmpty() ? "origin" : remoteName.trim();
        Repository repo;
        String remoteUrl;
        String targetBranch;
        String expectedRemoteSha = "";

        handle.acquireRead();
        try {
            handle.checkClosed();
            repo = handle.getGit().getRepository();
            remoteUrl = repo.getConfig().getString("remote", remote, "url");
            targetBranch = (branch != null && !branch.trim().isEmpty()) ? branch.trim() : repo.getBranch();
            if (forceWithLease) {
                ObjectId trackingId = repo.resolve("refs/remotes/" + remote + "/" + targetBranch);
                expectedRemoteSha = trackingId != null ? trackingId.getName() : "";
            }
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
                PushCommand cmd = networkGit.push().setRemote(remote);
                if (forceWithLease) {
                    cmd.setRefSpecs(new RefSpec("refs/heads/" + targetBranch + ":refs/heads/" + targetBranch));
                    cmd.setRefLeaseSpecs(new RefLeaseSpec("refs/heads/" + targetBranch, expectedRemoteSha));
                    cmd.setForce(true);
                } else {
                    cmd.add(targetBranch);
                }
                applyAuth(cmd, remoteUrl, pat, username);
                results = cmd.call();
            }
        } finally {
            handle.releaseNetwork();
        }

        for (PushResult result : results) {
            for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                RemoteRefUpdate.Status status = update.getStatus();
                if (status != RemoteRefUpdate.Status.OK && status != RemoteRefUpdate.Status.UP_TO_DATE) {
                    if (status == RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD
                            || status == RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED) {
                        throw new Exception(forceWithLease
                                ? "Force push rejected: remote branch moved since your last fetch. Fetch and review changes first."
                                : "Push rejected: remote has changes your local branch doesn't have. Pull first.");
                    }
                    throw new Exception("Push rejected (" + status.name().toLowerCase().replace('_', ' ') + "): "
                            + (update.getMessage() != null ? update.getMessage() : "unknown reason"));
                }
            }
        }

        handle.acquireWrite();
        try {
            if (!handle.isClosed()) {
                StoredConfig config = repo.getConfig();
                if (config.getString("branch", targetBranch, "remote") == null) {
                    config.setString("branch", targetBranch, "remote", remote);
                    config.setString("branch", targetBranch, "merge", "refs/heads/" + targetBranch);
                    config.save();
                }
            }
        } catch (Exception ignored) {
        } finally {
            handle.releaseWrite();
        }
        return forceWithLease ? "Force push (with lease) completed." : "Push completed successfully.";
    }

    String pull(@NonNull String remoteName,
                @Nullable String pat,
                @Nullable String username,
                @Nullable String branch,
                @Nullable String authorName,
                @Nullable String authorEmail,
                boolean rebase,
                boolean autostash) throws Exception {
        String remote = remoteName.trim().isEmpty() ? "origin" : remoteName.trim();
        Repository repo;
        String remoteUrl;
        String targetBranch;

        handle.acquireWrite();
        try {
            handle.checkClosed();
            if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                commitHistory.ensureUserConfig(authorName, authorEmail);
            }
            repo = handle.getGit().getRepository();
            remoteUrl = repo.getConfig().getString("remote", remote, "url");
            targetBranch = (branch != null && !branch.trim().isEmpty()) ? branch.trim() : repo.getBranch();
        } finally {
            handle.releaseWrite();
        }

        handle.notifyPrePull();
        FetchResult fetchResult;
        try {
            fetchResult = fetchRemoteInternal(remote, remoteUrl, pat, username);
        } catch (Exception e) {
            handle.notifyPostPull(false, Collections.emptyList());
            throw e;
        }

        File workTree = handle.resolveWorkTree();
        RevCommit autoStashed = null;
        boolean pullSucceeded = false;
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Git git = handle.getGit();
                ObjectId remoteBranchId = repo.resolve("refs/remotes/" + remote + "/" + targetBranch);
                if (remoteBranchId == null) {
                    throw new Exception("Remote branch '" + remote + "/" + targetBranch + "' was not found.");
                }

                if (autostash) {
                    Status st = git.status().call();
                    if (!st.getModified().isEmpty() || !st.getChanged().isEmpty()
                            || !st.getAdded().isEmpty() || !st.getRemoved().isEmpty() || !st.getMissing().isEmpty()) {
                        autoStashed = git.stashCreate().setWorkingDirectoryMessage("autostash before pull").call();
                    }
                }

                if (rebase) {
                    RebaseResult rebaseResult = git.rebase()
                            .setUpstream("refs/remotes/" + remote + "/" + targetBranch)
                            .call();
                    if (rebaseResult.getStatus() == RebaseResult.Status.STOPPED
                            || rebaseResult.getStatus() == RebaseResult.Status.CONFLICTS) {
                        List<String> conflicts = new ArrayList<>(git.status().call().getConflicting());
                        throw new GitRepository.GitConflictException("Rebase conflicts detected", conflicts);
                    }
                    if (!rebaseResult.getStatus().isSuccessful()) {
                        throw new Exception("Pull (rebase) failed: " + rebaseResult.getStatus());
                    }
                } else {
                    MergeResult mergeResult = git.merge().include(remoteBranchId).call();
                    if (mergeResult != null && !mergeResult.getMergeStatus().isSuccessful()) {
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
                }

                if (autoStashed != null) {
                    git.stashApply().setStashRef(autoStashed.getName()).call();
                    List<String> stashConflicts = new ArrayList<>(git.status().call().getConflicting());
                    if (!stashConflicts.isEmpty()) {
                        throw new GitRepository.GitConflictException(
                                "Autostash apply conflicts detected (stash preserved)", stashConflicts);
                    }
                    git.stashDrop().setStashRef(0).call();
                }
                pullSucceeded = true;
            } catch (CheckoutConflictException e) {
                List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
                throw new GitRepository.GitCheckoutConflictException(
                        "Checkout conflict with files: " + String.join(", ", conflicts), conflicts);
            } finally {
                handle.releaseWrite();
            }

            handle.notifyPostPull(true, new ArrayList<>());
            if (fetchResult != null && !fetchResult.getTrackingRefUpdates().isEmpty()) {
                return "Pulled successfully from " + remote + ".";
            }
            return "Already up to date.";
        } finally {
            if (!pullSucceeded) {
                handle.notifyPostPull(false, Collections.emptyList());
            }
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    String sync(@NonNull String remoteName,
                @Nullable String pat,
                @Nullable String username,
                @Nullable String branch,
                @Nullable String authorName,
                @Nullable String authorEmail,
                boolean rebase,
                boolean autostash) throws Exception {
        String pullSummary = pull(remoteName, pat, username, branch, authorName, authorEmail, rebase, autostash);
        String pushSummary = push(remoteName, pat, username, branch, false);
        return pullSummary + " " + pushSummary;
    }

    /**
     * Fetches {@code refs/pull/<prNumber>/head} off {@code repoLock} under {@code networkLock}
     * and checks out the resulting local branch under {@code repoLock.writeLock()}.
     */
    @NonNull
    String checkoutPullRequest(@NonNull String remoteName,
                               int prNumber,
                               @Nullable String localBranchName,
                               @Nullable String pat,
                               @Nullable String username) throws Exception {
        if (prNumber <= 0) {
            throw new IllegalArgumentException("Pull request number must be positive: " + prNumber);
        }
        String remote = remoteName.trim().isEmpty() ? "origin" : remoteName.trim();
        String branch = (localBranchName != null && !localBranchName.trim().isEmpty())
                ? localBranchName.trim()
                : "pr-" + prNumber;
        if (!Repository.isValidRefName("refs/heads/" + branch)) {
            throw new IllegalArgumentException("Invalid local branch name: " + branch);
        }

        Repository repo;
        String remoteUrl;
        handle.acquireRead();
        try {
            handle.checkClosed();
            repo = handle.getGit().getRepository();
            remoteUrl = repo.getConfig().getString("remote", remote, "url");
        } finally {
            handle.releaseRead();
        }

        handle.acquireNetwork();
        try {
            if (handle.isClosed()) {
                throw new IllegalStateException("Git repository is closed");
            }
            try (Git networkGit = new Git(repo)) {
                FetchCommand cmd = networkGit.fetch()
                        .setRemote(remote)
                        .setRefSpecs(new RefSpec("+refs/pull/" + prNumber + "/head:refs/heads/" + branch));
                applyAuth(cmd, remoteUrl, pat, username);
                cmd.call();
            }
        } finally {
            handle.releaseNetwork();
        }

        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                handle.getGit().checkout().setName(branch).call();
            } catch (CheckoutConflictException e) {
                List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
                throw new GitRepository.GitCheckoutConflictException(
                        "Checkout conflict with files: " + String.join(", ", conflicts), conflicts);
            } finally {
                handle.releaseWrite();
            }
            handle.notifyPostCheckout(branch);
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
        return branch;
    }

    private FetchResult fetchRemoteInternal(@NonNull String remoteName,
                                            @Nullable String remoteUrl,
                                            @Nullable String pat,
                                            @Nullable String username) throws Exception {
        Repository repo;
        handle.acquireRead();
        try {
            handle.checkClosed();
            repo = handle.getGit().getRepository();
        } finally {
            handle.releaseRead();
        }

        handle.acquireNetwork();
        try {
            if (handle.isClosed()) {
                throw new IllegalStateException("Git repository is closed");
            }
            try (Git networkGit = new Git(repo)) {
                FetchCommand cmd = networkGit.fetch()
                        .setRemote(remoteName)
                        .setRemoveDeletedRefs(true)
                        .setRefSpecs(new RefSpec("+refs/heads/*:refs/remotes/" + remoteName + "/*"));
                applyAuth(cmd, remoteUrl, pat, username);
                return cmd.call();
            }
        } finally {
            handle.releaseNetwork();
        }
    }

    private static void validateRemoteName(@NonNull String name) {
        if (name.isEmpty() || name.contains(" ") || name.contains("/") || name.contains("..")) {
            throw new IllegalArgumentException("Invalid remote name: " + name);
        }
    }

    private static void applyAuth(TransportCommand<?, ?> cmd,
                                  @Nullable String remoteUrl,
                                  @Nullable String pat,
                                  @Nullable String username) {
        if (remoteUrl != null && remoteUrl.startsWith("http")) {
            String user = (username != null && !username.trim().isEmpty())
                    ? username.trim()
                    : (pat != null && !pat.isEmpty() ? pat : "token");
            cmd.setCredentialsProvider(new UsernamePasswordCredentialsProvider(user, pat != null ? pat : ""));
        } else {
            cmd.setTransportConfigCallback(
                    SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
        }
    }
}
