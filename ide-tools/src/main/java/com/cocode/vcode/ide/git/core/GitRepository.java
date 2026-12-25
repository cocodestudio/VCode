package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.BlameResult;
import com.cocode.vcode.ide.git.model.BranchItem;
import com.cocode.vcode.ide.git.model.CommitInfo;
import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.ConflictBlock;
import com.cocode.vcode.ide.git.model.ConflictReplacement;
import com.cocode.vcode.ide.git.model.DiffHunk;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.git.model.GitLineChange;
import com.cocode.vcode.ide.git.model.ReflogItem;
import com.cocode.vcode.ide.git.model.RemoteItem;
import com.cocode.vcode.ide.git.model.RepoStateInfo;
import com.cocode.vcode.ide.git.model.TagItem;

import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.revwalk.RevCommit;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Facade for JGit repository operations, delegating to focused Git services
 * under {@link GitRepoHandle} read/write lock discipline.
 */
public class GitRepository {
    public static final int MAX_DIFF_BYTES = GitDiffService.MAX_DIFF_BYTES;
    public static final String DIFF_TRUNCATED_MARKER = GitDiffService.DIFF_TRUNCATED_MARKER;

    static final class DiffTruncatedException extends GitDiffService.DiffTruncatedException {}
    static final class BoundedDiffOutputStream extends GitDiffService.BoundedDiffOutputStream {
        BoundedDiffOutputStream(int maxBytes) { super(maxBytes); }
    }

    private final GitRepoHandle handle = new GitRepoHandle();
    private final GitStatusService statusService = new GitStatusService(handle);
    private final GitCommitHistoryService commitService = new GitCommitHistoryService(handle);
    private final GitBranchMergeService branchService = new GitBranchMergeService(handle, commitService);
    private final GitDiffService diffService = new GitDiffService(handle);
    private final GitConflictService conflictService = new GitConflictService(handle, statusService);
    private final GitTagService tagService = new GitTagService(handle);
    private final GitRemoteService remoteService = new GitRemoteService(handle, commitService);
    private final GitRebaseCherryPickService rebaseService = new GitRebaseCherryPickService(handle, commitService);
    private final GitHunkService hunkService = new GitHunkService(handle);
    private final GitBlameAndReflogService blameReflogService = new GitBlameAndReflogService(handle);

    public enum ConflictStrategy { OURS, THEIRS, BOTH }
    public enum MergeMode { DEFAULT, NO_FF, SQUASH }

    public interface CloneProgressCallback {
        void onProgress(String task, int done, int total);
        void onUpdate(int completed);
        void onTaskDone();
    }

    public static final class FileDelta {
        private final List<File> dirtyFiles;
        private final List<File> deletedFiles;

        public FileDelta(@NonNull List<File> dirtyFiles, @NonNull List<File> deletedFiles) {
            this.dirtyFiles = Collections.unmodifiableList(new ArrayList<>(dirtyFiles));
            this.deletedFiles = Collections.unmodifiableList(new ArrayList<>(deletedFiles));
        }

        @NonNull public List<File> getDirtyFiles() { return dirtyFiles; }
        @NonNull public List<File> getDeletedFiles() { return deletedFiles; }
    }

    public static class BranchComparison {
        private final int aheadCount;
        private final int behindCount;
        private final String localBranch;
        private final String remoteRef;
        private final boolean hasRemoteRef;

        public BranchComparison(int aheadCount, int behindCount, String localBranch, String remoteRef, boolean hasRemoteRef) {
            this.aheadCount = aheadCount;
            this.behindCount = behindCount;
            this.localBranch = localBranch;
            this.remoteRef = remoteRef;
            this.hasRemoteRef = hasRemoteRef;
        }

        public int getAheadCount() { return aheadCount; }
        public int getBehindCount() { return behindCount; }
        public String getLocalBranch() { return localBranch; }
        public String getRemoteRef() { return remoteRef; }
        public boolean hasRemoteRef() { return hasRemoteRef; }
        public boolean isUpToDate() { return aheadCount == 0 && behindCount == 0; }
    }

    public static class GitConflictException extends Exception {
        private final List<String> conflictingFiles;
        public GitConflictException(String message, List<String> conflictingFiles) {
            super(message);
            this.conflictingFiles = conflictingFiles;
        }
        public List<String> getConflictingFiles() { return conflictingFiles; }
    }

    public static class GitCheckoutConflictException extends Exception {
        private final List<String> conflictingFiles;
        public GitCheckoutConflictException(String message, List<String> conflictingFiles) {
            super(message);
            this.conflictingFiles = conflictingFiles != null ? conflictingFiles : new ArrayList<>();
        }
        public List<String> getConflictingFiles() { return conflictingFiles; }
    }

    public static final class CommitPage {
        private final List<CommitItem> commits;
        private final boolean hasMore;

        public CommitPage(@NonNull List<CommitItem> commits, boolean hasMore) {
            this.commits = Collections.unmodifiableList(new ArrayList<>(commits));
            this.hasMore = hasMore;
        }

        @NonNull public List<CommitItem> getCommits() { return commits; }
        public boolean hasMore() { return hasMore; }
    }

    public static class GitBranchNotMergedException extends Exception {
        private final String branchName;

        public GitBranchNotMergedException(@NonNull String branchName) {
            super("Branch '" + branchName + "' is not fully merged.");
            this.branchName = branchName;
        }

        @NonNull public String getBranchName() { return branchName; }
    }

    public static class GitPreCommitVetoException extends Exception {
        public GitPreCommitVetoException(String message) { super(message); }
    }

    public static GitOperationResult cloneRepo(File filesDir, String url, File targetDir,
                                               String username, String token, CloneProgressCallback callback) {
        return GitBranchMergeService.cloneRepo(filesDir, url, targetDir, username, token, callback, null);
    }

    public static GitOperationResult cloneRepo(File filesDir, String url, File targetDir,
                                               String username, String token, CloneProgressCallback callback,
                                               @Nullable BooleanSupplier isCancelled) {
        return GitBranchMergeService.cloneRepo(filesDir, url, targetDir, username, token, callback, isCancelled);
    }

    public static GitOperationResult cloneRepo(String url, File targetDir, String username, String token,
                                               CloneProgressCallback callback) {
        return GitBranchMergeService.cloneRepo(StoragePaths.Global.get().filesDir(), url, targetDir, username, token, callback, null);
    }

    public boolean isClosed() { return handle.isClosed(); }
    public void addEventListener(@NonNull GitEventListener listener) { handle.addEventListener(listener); }
    public void removeEventListener(@NonNull GitEventListener listener) { handle.removeEventListener(listener); }
    public List<GitEventListener> getEventListeners() { return handle.getEventListeners(); }
    public void setConfiguredDefaultBranch(String branchName) { handle.setConfiguredDefaultBranch(branchName); }
    public void openRepository(File projectDir) throws Exception { handle.openRepository(projectDir); }
    public File getRepoDir() { return handle.getRepoDir(); }
    public void setRepoDir(File repoDir) { handle.setRepoDir(repoDir); }
    public boolean isGitRepo() { return handle.isGitRepo(); }
    public GitOperationResult init() { return handle.init(GitRepoHandle.DEFAULT_BRANCH); }
    public GitOperationResult init(String defaultBranch) { return handle.init(defaultBranch); }
    public GitOperationResult open() { return handle.open(); }
    public void close() { handle.close(); }

    public List<GitFileItem> getStagedFiles() throws Exception { return statusService.getStagedFiles(); }
    public List<GitFileItem> getUnstagedFiles() throws Exception { return statusService.getUnstagedFiles(); }
    @Nullable public Status getStatus() throws Exception { return statusService.getStatus(); }
    public void stageFile(String path) throws Exception { statusService.stageFile(path); }
    public void stageFiles(@NonNull List<String> paths) throws Exception { statusService.stageFiles(paths); }
    public void unstageFile(String path) throws Exception { statusService.unstageFile(path); }
    public void stageAll() throws Exception { statusService.stageAll(); }
    public void unstageAll() throws Exception { statusService.unstageAll(); }
    public void discardFile(String path) throws Exception { statusService.discardFile(path); }
    public void discardAll() throws Exception { statusService.discardAll(); }
    public void addToGitIgnore(@NonNull String relPath) throws Exception { statusService.addToGitIgnore(relPath); }
    @NonNull public Set<String> getIgnoredPaths() { return statusService.getIgnoredPaths(); }
    public boolean isPathTracked(@NonNull String relPath) { return statusService.isPathTracked(relPath); }
    @Nullable public ObjectId getHeadObjectId() { return commitService.getHeadObjectId(); }
    @NonNull public Set<String> getWorkingTreeChangedPaths() { return statusService.getWorkingTreeChangedPaths(); }

    @NonNull
    public FileDelta collectChangedFilesSince(@Nullable ObjectId oldHeadId,
                                              @Nullable Collection<String> preDirtyPaths,
                                              @Nullable Collection<String> explicitRelPaths) {
        return statusService.collectChangedFilesSince(oldHeadId, preDirtyPaths, explicitRelPaths);
    }

    public String getFileDiff(String path) throws Exception { return diffService.getFileDiff(path, false); }
    public String getFileDiff(String path, boolean staged) throws Exception { return diffService.getFileDiff(path, staged); }
    public List<GitFileItem> getFilesInCommit(String commitSha) throws Exception { return commitService.getFilesInCommit(commitSha); }
    public String getCommitFileDiff(String commitSha, String path) throws Exception { return diffService.getCommitFileDiff(commitSha, path); }
    public String getDiffBetweenRefsForFile(String oldRef, String newRef, String path) throws Exception { return diffService.getDiffBetweenRefsForFile(oldRef, newRef, path); }
    public String getStashDiff(int stashIndex) throws Exception { return diffService.getStashDiff(stashIndex); }
    @NonNull public List<GitLineChange> computeLineChanges(@Nullable String relPath, @Nullable String currentContent) { return diffService.computeLineChanges(relPath, currentContent); }

    public void commit(String message) throws Exception { commitService.commit(message, null, null); }
    public void commit(String message, String authorName, String authorEmail) throws Exception { commitService.commit(message, authorName, authorEmail); }
    public void amendCommit(String message) throws Exception { commitService.amendCommit(message, null, null); }
    public void amendCommit(String message, String authorName, String authorEmail) throws Exception { commitService.amendCommit(message, authorName, authorEmail); }
    public List<CommitItem> getCommitHistory() throws Exception { return commitService.getCommitHistory(0); }
    public List<CommitItem> getCommitHistory(int limit) throws Exception { return commitService.getCommitHistory(limit); }
    @NonNull public CommitPage getCommitHistoryPage(int limit, int skip) throws Exception { return commitService.getCommitHistoryPage(limit, skip); }
    @NonNull public CommitPage getFileHistoryPage(@NonNull String relPath, int limit, int skip) throws Exception { return commitService.getFileHistoryPage(relPath, limit, skip); }
    @NonNull public List<DiffHunk> listHunks(@NonNull String relPath, boolean staged) throws Exception { return hunkService.listHunks(relPath, staged); }
    public void stageHunk(@NonNull String relPath, int hunkIndex) throws Exception { hunkService.stageHunk(relPath, hunkIndex); }
    public void unstageHunk(@NonNull String relPath, int hunkIndex) throws Exception { hunkService.unstageHunk(relPath, hunkIndex); }
    public void discardHunk(@NonNull String relPath, int hunkIndex) throws Exception { hunkService.discardHunk(relPath, hunkIndex); }
    @NonNull public BlameResult getFileBlame(@NonNull String relPath) throws Exception { return blameReflogService.getFileBlame(relPath); }
    @NonNull public List<ReflogItem> getReflog(int limit) throws Exception { return blameReflogService.getReflog(limit); }
    public List<CommitInfo> getCommitLog(int maxCount, int skip) { return commitService.getCommitLog(maxCount, skip); }
    public String getCurrentBranchName() { return commitService.getCurrentBranchName(); }
    public String getRemoteUrl() { return commitService.getRemoteUrl(); }
    public void setRemoteUrl(String url) throws Exception { commitService.setRemoteUrl(url); }
    public void ensureUserConfig(String name, String email) throws Exception { commitService.ensureUserConfig(name, email); }

    public List<BranchItem> getBranches() throws Exception { return branchService.getBranches(false); }
    public List<BranchItem> getBranches(boolean remote) throws Exception { return branchService.getBranches(remote); }
    public void checkoutBranch(String name) throws Exception { branchService.checkoutBranch(name); }
    public void checkoutRemoteBranchAsLocal(String remoteName) throws Exception { branchService.checkoutRemoteBranchAsLocal(remoteName); }
    public void createBranch(String name, String from) throws Exception { branchService.createBranch(name, from); }
    public void deleteBranch(String name) throws Exception { branchService.deleteBranch(name, false); }
    public void deleteBranch(String name, boolean force) throws Exception { branchService.deleteBranch(name, force); }
    public void revertCommit(String commitSha, String authorName, String authorEmail) throws Exception { branchService.revertCommit(commitSha, authorName, authorEmail); }
    public void mergeBranch(String branchName) throws Exception { branchService.mergeBranch(branchName, null, null); }
    public void mergeBranch(String branchName, String authorName, String authorEmail) throws Exception { branchService.mergeBranch(branchName, authorName, authorEmail); }
    public void mergeBranch(String branchName, @NonNull MergeMode mode, String authorName, String authorEmail) throws Exception { rebaseService.mergeBranch(branchName, mode, authorName, authorEmail); }
    public void cherryPick(@NonNull String commitSha, @Nullable String authorName, @Nullable String authorEmail) throws Exception { rebaseService.cherryPick(commitSha, authorName, authorEmail); }
    public void rebase(@NonNull String upstreamRef) throws Exception { rebaseService.rebase(upstreamRef); }
    public void rebaseContinue(@Nullable String authorName, @Nullable String authorEmail) throws Exception { rebaseService.rebaseContinue(authorName, authorEmail); }
    public void rebaseSkip() throws Exception { rebaseService.rebaseSkip(); }
    public void rebaseAbort() throws Exception { rebaseService.rebaseAbort(); }
    public void checkoutCommitDetached(@NonNull String commitSha) throws Exception { rebaseService.checkoutCommitDetached(commitSha); }
    @NonNull public RepoStateInfo getRepositoryStateSummary() { return rebaseService.getRepositoryStateSummary(); }
    public boolean removeStaleIndexLock() { return rebaseService.removeStaleIndexLock(); }

    public void renameBranch(String oldName, String newName) throws Exception { branchService.renameBranch(oldName, newName); }
    @NonNull public List<TagItem> listTags() throws Exception { return tagService.listTags(); }
    public void createTag(@NonNull String name, @Nullable String targetSha, boolean annotated, @Nullable String message, @Nullable String authorName, @Nullable String authorEmail) throws Exception { tagService.createTag(name, targetSha, annotated, message, authorName, authorEmail); }
    public void deleteTag(@NonNull String name) throws Exception { tagService.deleteTag(name); }
    public void checkoutTag(@NonNull String name) throws Exception { tagService.checkoutTag(name); }
    public String pushTags(@NonNull String remoteName, @Nullable String pat, @Nullable String username) throws Exception { return tagService.pushTags(remoteName, pat, username); }
    public String deleteRemoteTag(@NonNull String remoteName, @NonNull String tagName, @Nullable String pat, @Nullable String username) throws Exception { return tagService.deleteRemoteTag(remoteName, tagName, pat, username); }

    @NonNull public List<RemoteItem> listRemotes() throws Exception { return remoteService.listRemotes(); }
    public void addRemote(@NonNull String name, @NonNull String url) throws Exception { remoteService.addRemote(name, url); }
    public void setRemoteUrl(@NonNull String name, @NonNull String url) throws Exception { remoteService.setRemoteUrl(name, url); }
    public void renameRemote(@NonNull String oldName, @NonNull String newName) throws Exception { remoteService.renameRemote(oldName, newName); }
    public void removeRemote(@NonNull String name) throws Exception { remoteService.removeRemote(name); }
    public String fetchAll(@Nullable String pat, @Nullable String username) throws Exception { return remoteService.fetchAll(pat, username); }
    public String fetchFromRemote(@NonNull String remoteName, @Nullable String pat, @Nullable String username) throws Exception { return remoteService.fetch(remoteName, pat, username); }
    public String pushToRemote(@NonNull String remoteName, @Nullable String pat, @Nullable String username, @Nullable String branch, boolean forceWithLease) throws Exception { return remoteService.push(remoteName, pat, username, branch, forceWithLease); }
    public String pullFromRemote(@NonNull String remoteName, @Nullable String pat, @Nullable String username, @Nullable String branch, @Nullable String authorName, @Nullable String authorEmail, boolean rebase, boolean autostash) throws Exception { return remoteService.pull(remoteName, pat, username, branch, authorName, authorEmail, rebase, autostash); }
    public String syncWithRemote(@NonNull String remoteName, @Nullable String pat, @Nullable String username, @Nullable String branch, @Nullable String authorName, @Nullable String authorEmail, boolean rebase, boolean autostash) throws Exception { return remoteService.sync(remoteName, pat, username, branch, authorName, authorEmail, rebase, autostash); }
    @NonNull public String checkoutPullRequest(@NonNull String remoteName, int prNumber, @Nullable String localBranchName, @Nullable String pat, @Nullable String username) throws Exception { return remoteService.checkoutPullRequest(remoteName, prNumber, localBranchName, pat, username); }

    public String push(String remoteUrl, String pat, String branch) throws Exception { return branchService.push(remoteUrl, pat, branch); }
    public String pull(String remoteUrl, String pat, String branch) throws Exception { return branchService.pull(remoteUrl, pat, branch, null, null); }
    public String pull(String remoteUrl, String pat, String branch, String authorName, String authorEmail) throws Exception { return branchService.pull(remoteUrl, pat, branch, authorName, authorEmail); }
    public String fetch(String remoteUrl, String pat) throws Exception { return branchService.fetch(remoteUrl, pat); }
    public BranchComparison getBranchComparison(String localBranch, String remoteBranch) { return branchService.getBranchComparison(localBranch, remoteBranch); }
    public List<CommitItem> getIncomingCommits(String localBranch, String remoteBranch) throws Exception { return branchService.getIncomingCommits(localBranch, remoteBranch); }
    public List<CommitItem> getBranchCommits(String refName, int limit) throws Exception { return branchService.getBranchCommits(refName, limit); }
    public List<GitFileItem> getChangedFilesBetweenRefs(String oldRef, String newRef) throws Exception { return branchService.getChangedFilesBetweenRefs(oldRef, newRef); }
    public void stashCreate() throws Exception { branchService.stashCreate(null, false); }
    public void stashCreate(String message) throws Exception { branchService.stashCreate(message, false); }
    public void stashCreate(String message, boolean includeUntracked) throws Exception { branchService.stashCreate(message, includeUntracked); }
    public void stashApply(int stashId) throws Exception { branchService.stashApply(stashId); }
    public void stashPop(int stashId) throws Exception { branchService.stashPop(stashId); }
    public void stashDrop(int stashId) throws Exception { branchService.stashDrop(stashId); }
    public void clearStashes() throws Exception { branchService.clearStashes(); }
    public void createBranchFromStash(int stashId, @NonNull String branchName) throws Exception { branchService.createBranchFromStash(stashId, branchName); }
    public Collection<RevCommit> stashList() throws Exception { return branchService.stashList(); }
    public void softReset(String commitRef) throws Exception { branchService.reset(ResetCommand.ResetType.SOFT, commitRef); }
    public void mixedReset(String commitRef) throws Exception { branchService.reset(ResetCommand.ResetType.MIXED, commitRef); }
    public void hardReset(String commitRef) throws Exception { branchService.reset(ResetCommand.ResetType.HARD, commitRef); }

    public void checkoutConflictFile(String path, boolean ours) throws Exception { conflictService.checkoutConflictFile(path, ours); }
    @NonNull public String resolveConflictFile(@NonNull String path, @NonNull ConflictStrategy strategy) throws Exception { return conflictService.resolveConflictFile(path, strategy); }
    @NonNull public static String resolveConflictMarkers(@NonNull String content, @NonNull ConflictStrategy strategy) { return GitConflictService.resolveConflictMarkers(content, strategy); }
    @NonNull public static List<ConflictBlock> findConflictBlocks(@Nullable String content) { return GitConflictService.findConflictBlocks(content); }
    @NonNull public static String resolveSingleConflictBlock(@NonNull String content, int blockIndex, @NonNull ConflictStrategy strategy) { return GitConflictService.resolveSingleConflictBlock(content, blockIndex, strategy); }
    @NonNull public static ConflictReplacement resolveConflictBlockReplacement(@NonNull String content, @NonNull ConflictBlock block, @NonNull ConflictStrategy strategy) { return GitConflictService.resolveConflictBlockReplacement(content, block, strategy); }
    public void abortConflictState() throws Exception { conflictService.abortConflictState(); }
}
