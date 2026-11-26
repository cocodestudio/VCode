package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.git.model.BranchItem;
import com.cocode.vcode.ide.git.model.CommitInfo;
import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.utils.DateUtils;
import com.cocode.vcode.ide.utils.FileUtils;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.ListBranchCommand;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.StashApplyFailureException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.dircache.DirCacheIterator;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.transport.TrackingRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.util.io.DisabledOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Wrapper for JGit operations, providing staging, commit, branch management,
 * diff generation, remote push/pull/fetch, stash, and conflict resolution.
 */
public class GitRepository {
    public static final int MAX_DIFF_BYTES = 1_048_576;
    public static final String DIFF_TRUNCATED_MARKER = "\n@@ Diff truncated (exceeds 1 MB) @@\n";

    static final class DiffTruncatedException extends IOException {
        DiffTruncatedException() {
            super("Diff output exceeded 1 MB limit");
        }
    }

    /**
     * Bounded output stream that caps formatted diff output at {@code maxBytes} to prevent
     * out-of-memory errors on massive files or minified bundles.
     */
    static final class BoundedDiffOutputStream extends OutputStream {
        private final ByteArrayOutputStream buffer;
        private final int maxBytes;
        private boolean truncated = false;

        BoundedDiffOutputStream(int maxBytes) {
            this.maxBytes = maxBytes;
            this.buffer = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        }

        @Override
        public void write(int b) throws IOException {
            if (truncated) {
                return;
            }
            if (buffer.size() < maxBytes) {
                buffer.write(b);
            } else {
                truncated = true;
                throw new DiffTruncatedException();
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (truncated) {
                return;
            }
            if (b == null) {
                throw new NullPointerException();
            }
            if (off < 0 || len < 0 || off + len > b.length) {
                throw new IndexOutOfBoundsException();
            }
            int remaining = maxBytes - buffer.size();
            if (remaining <= 0) {
                truncated = true;
                throw new DiffTruncatedException();
            }
            if (len <= remaining) {
                buffer.write(b, off, len);
            } else {
                buffer.write(b, off, remaining);
                truncated = true;
                throw new DiffTruncatedException();
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        boolean isTruncated() {
            return truncated;
        }

        int getByteCount() {
            return buffer.size();
        }

        String toDiffString() {
            String text = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            if (truncated) {
                return text + DIFF_TRUNCATED_MARKER;
            }
            return text;
        }
    }

    private static void formatDiffEntriesSafely(@NonNull DiffFormatter formatter,
                                                @NonNull List<DiffEntry> diffs,
                                                @NonNull String path,
                                                @NonNull BoundedDiffOutputStream out) throws IOException {
        for (DiffEntry entry : diffs) {
            if (path.equals(entry.getNewPath()) || path.equals(entry.getOldPath())) {
                try {
                    formatter.format(entry);
                } catch (IOException e) {
                    if (out.isTruncated()) {
                        break;
                    }
                    throw e;
                }
                if (out.isTruncated()) {
                    break;
                }
            }
        }
    }

    // Default exclusion patterns written to .gitignore on fresh repository initialization
    private static final String DEFAULT_GITIGNORE =
            "node_modules/\n.DS_Store\n*.log\ndist/\nbuild/\n.env\n.env.local\n*.class\n*.jar\n.vcode/";
    private Git git;
    private String configuredDefaultBranch = "main";
    private File repoDir;
    private final List<GitEventListener> eventListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.concurrent.locks.ReentrantReadWriteLock repoLock =
            new java.util.concurrent.locks.ReentrantReadWriteLock();
    private volatile boolean closed = false;

    private void checkClosed() {
        if (closed || git == null || git.getRepository() == null) {
            throw new IllegalStateException("Git repository is closed");
        }
    }

    public boolean isClosed() {
        return closed;
    }

    public void addEventListener(@NonNull GitEventListener listener) {
        if (!eventListeners.contains(listener)) {
            eventListeners.add(listener);
        }
    }

    public void removeEventListener(@NonNull GitEventListener listener) {
        eventListeners.remove(listener);
    }

    public List<GitEventListener> getEventListeners() {
        return java.util.Collections.unmodifiableList(eventListeners);
    }

    private void notifyPreCommit(String message) throws Exception {
        File root = repoDir != null ? repoDir : (git != null ? git.getRepository().getWorkTree() : null);
        if (root == null) return;
        String commitMsg = message != null ? message : "";
        for (GitEventListener l : eventListeners) {
            try {
                if (!l.shouldAllowCommit(root, commitMsg)) {
                    throw new GitPreCommitVetoException("Commit rejected by pre-commit listener: " + l.getClass().getSimpleName());
                }
            } catch (GitPreCommitVetoException e) {
                throw e;
            } catch (Exception e) {
                throw new GitPreCommitVetoException("Pre-commit check failed in " + l.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        for (GitEventListener l : eventListeners) {
            try { l.onPreCommit(root, commitMsg); } catch (Exception ignored) {}
        }
        com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                new com.cocode.vcode.ide.core.events.GitEvent.GitPreCommitEvent(root, commitMsg));
    }

    private void notifyPostCommit(String commitId, String message) {
        File root = repoDir != null ? repoDir : (git != null ? git.getRepository().getWorkTree() : null);
        if (root == null) return;
        for (GitEventListener l : eventListeners) {
            try { l.onPostCommit(root, commitId != null ? commitId : "", message != null ? message : ""); } catch (Exception ignored) {}
        }
        com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                new com.cocode.vcode.ide.core.events.GitEvent.GitPostCommitEvent(root, commitId != null ? commitId : "", message != null ? message : ""));
    }

    private void notifyPrePull() {
        File root = repoDir != null ? repoDir : (git != null ? git.getRepository().getWorkTree() : null);
        if (root == null) return;
        for (GitEventListener l : eventListeners) {
            try { l.onPrePull(root); } catch (Exception ignored) {}
        }
        com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                new com.cocode.vcode.ide.core.events.GitEvent.GitPrePullEvent(root));
    }

    private void notifyPostPull(boolean successful, List<String> updatedFiles) {
        File root = repoDir != null ? repoDir : (git != null ? git.getRepository().getWorkTree() : null);
        if (root == null) return;
        List<String> files = updatedFiles != null ? updatedFiles : java.util.Collections.emptyList();
        for (GitEventListener l : eventListeners) {
            try { l.onPostPull(root, successful, files); } catch (Exception ignored) {}
        }
        com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                new com.cocode.vcode.ide.core.events.GitEvent.GitPostPullEvent(root, successful, files));
        if (successful && new File(root, com.cocode.vcode.ide.data.npm.sync.PackageJsonSync.PACKAGE_JSON).exists()) {
            com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                    new com.cocode.vcode.ide.core.events.ProjectEvent.DependencyChangedEvent(
                            root, "package.json", com.cocode.vcode.ide.core.events.ProjectEvent.DependencyChangedEvent.Action.UPDATED));
        }
    }

    private void notifyPostCheckout(String branch) {
        File root = repoDir != null ? repoDir : (git != null ? git.getRepository().getWorkTree() : null);
        if (root == null) return;
        for (GitEventListener l : eventListeners) {
            try { l.onPostCheckout(root, branch != null ? branch : ""); } catch (Exception ignored) {}
        }
        com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                new com.cocode.vcode.ide.core.events.GitEvent.GitPostCheckoutEvent(root, branch != null ? branch : ""));
        if (new File(root, com.cocode.vcode.ide.data.npm.sync.PackageJsonSync.PACKAGE_JSON).exists()) {
            com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                    new com.cocode.vcode.ide.core.events.ProjectEvent.DependencyChangedEvent(
                            root, "package.json", com.cocode.vcode.ide.core.events.ProjectEvent.DependencyChangedEvent.Action.UPDATED));
        }
    }

    public static GitOperationResult cloneRepo(android.content.Context context, String url, File targetDir,
                                               String username, String token,
                                               CloneProgressCallback callback) {
        try {
            org.eclipse.jgit.api.CloneCommand clone = Git.cloneRepository()
                    .setURI(url)
                    .setDirectory(targetDir);

            if (url.startsWith("http")) {
                clone.setCredentialsProvider(
                        new org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider(
                                token != null ? token : "token",
                                token != null ? token : ""));
            } else {
                clone.setTransportConfigCallback(SshKeyManager.getTransportConfigCallback(context));
            }

            clone.setProgressMonitor(new org.eclipse.jgit.lib.ProgressMonitor() {
                private int totalWork;
                private int completedWork;
                private String currentTask;
                private long lastUpdateTime;

                @Override
                public void start(int totalTasks) {
                }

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

                @Override
                public boolean isCancelled() {
                    return false;
                }

                @Override
                public void showDuration(boolean enabled) {
                }
            });
            Git result = clone.call();
            result.close();
            return GitOperationResult.success("Repository cloned successfully");
        } catch (org.eclipse.jgit.api.errors.GitAPIException e) {
            return GitOperationResult.error("Clone failed: " + e.getMessage());
        }
    }

    /**
     * Configures the initial tracking branch naming preference used during fresh repository setups.
     */
    public void setConfiguredDefaultBranch(String branchName) {
        if (branchName != null && !branchName.trim().isEmpty()) {
            this.configuredDefaultBranch = branchName.trim();
        }
    }

    public void openRepository(File projectDir) throws Exception {
        repoLock.writeLock().lock();
        try {
            this.repoDir = projectDir;
            File gitDir = new File(projectDir, ".git");
            if (gitDir.exists()) {
                git = Git.open(projectDir);
            } else {
                git = Git.init()
                        .setDirectory(projectDir)
                        .setInitialBranch(configuredDefaultBranch)
                        .call();
                File gitignore = new File(projectDir, ".gitignore");
                if (!gitignore.exists()) {
                    try (java.io.FileWriter fw = new java.io.FileWriter(gitignore)) {
                        fw.write(DEFAULT_GITIGNORE);
                    }
                }
            }
            ensureInternalFilesIgnored(gitDir);
            closed = false;
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    public File getRepoDir() {
        return repoDir;
    }

    public void setRepoDir(File repoDir) {
        this.repoDir = repoDir;
    }

    /**
     * Automatically reviews and updates the hidden .git/info/exclude configuration sheet.
     * Prevents internal, non-source application tracking data (such as session maps or
     * metadata descriptors) from polluting user version logs without littering the .gitignore file.
     */
    private void ensureInternalFilesIgnored(File gitDir) {
        try {
            File infoDir = new File(gitDir, "info");
            if (!infoDir.exists()) {
                infoDir.mkdirs();
            }

            File excludeFile = new File(infoDir, "exclude");
            StringBuilder content = new StringBuilder();

            if (excludeFile.exists()) {
                try (java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(excludeFile), java.nio.charset.StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        content.append(line).append("\n");
                    }
                }
            }

            boolean modified = false;
            String[] internalFiles = {".vcode/"};
            for (String file : internalFiles) {
                if (!content.toString().contains(file)) {
                    content.append(file).append("\n");
                    modified = true;
                }
            }

            if (modified) {
                try (java.io.BufferedWriter writer = new java.io.BufferedWriter(
                        new java.io.OutputStreamWriter(new java.io.FileOutputStream(excludeFile), java.nio.charset.StandardCharsets.UTF_8))) {
                    writer.write(content.toString());
                }
            }
        } catch (Exception e) {
            IdeLogger.Global.e("VCode", "Error in ensureInternalFilesIgnored", e);
        }
    }

    /**
     * Inspects index cache trees to gather all components successfully added to the staged index.
     */
    public List<GitFileItem> getStagedFiles() throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null) return new ArrayList<>();
            Status status = git.status().call();
            List<GitFileItem> items = new ArrayList<>();
            addFiles(items, status.getAdded(), "A", true);
            addFiles(items, status.getChanged(), "M", true);
            addFiles(items, status.getRemoved(), "D", true);
            return items;
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Scans the working area to locate un-indexed alterations, modifications, untracked components, or deletions.
     */
    public List<GitFileItem> getUnstagedFiles() throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null) return new ArrayList<>();
            Status status = git.status().call();
            List<GitFileItem> items = new ArrayList<>();
            addFiles(items, status.getModified(), "M", false);
            addFiles(items, status.getUntracked(), "?", false);
            addFiles(items, status.getMissing(), "D", false);
            return items;
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Returns the raw JGit {@link Status} for the repository, or null if repository is closed or uninitialized.
     */
    @Nullable
    public Status getStatus() throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null) return null;
            return git.status().call();
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Helper utility populating item arrays, applying filters to keep workspace structure
     * text documents out of change visibility matrices.
     */
    private void addFiles(List<GitFileItem> list, Set<String> paths, String status, boolean staged) {
        for (String path : paths) {
            String fileName = new File(path).getName();
            if (path.startsWith(".vcode/") || path.startsWith("node_modules/")) {
                continue;
            }
            list.add(new GitFileItem(path, fileName, status, staged));
        }
    }

    /**
     * Stages an individual file target into the index. If the file has been deleted locally,
     * dispatches removal tracking directives instead.
     */
    public void stageFile(String path) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            File workTree = git.getRepository().getWorkTree();
            String relPath = toRelativePath(workTree, path);
            File file = new File(workTree, relPath);
            if (!file.exists()) {
                git.rm().addFilepattern(relPath).call();
            } else {
                git.add().addFilepattern(relPath).call();
            }
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Removes an individual target file from the staged index area without altering its contents on disk.
     */
    public void unstageFile(String path) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            File workTree = git.getRepository().getWorkTree();
            String relPath = toRelativePath(workTree, path);
            git.reset().addPath(relPath).call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Aggregates all modified and untracked changes across the current working tree directory
     * directly into the staged index layer.
     */
    public void stageAll() throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            git.add().addFilepattern(".").call();
            git.add().setUpdate(true).addFilepattern(".").call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Wipes structural staging properties globally across the workspace, resetting the index tier entirely.
     */
    public void unstageAll() throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            git.reset().call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Generates a line-by-line unified syntax patch text representation for a target file.
     */
    public String getFileDiff(String path) throws Exception {
        return getFileDiff(path, false);
    }

    /**
     * Generates a line-by-line unified syntax patch text representation for a target file.
     * Evaluates boundaries depending on whether the asset lives inside staging or working sectors.
     */
    public String getFileDiff(String path, boolean staged) throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) return "";
            BoundedDiffOutputStream out = new BoundedDiffOutputStream(MAX_DIFF_BYTES);
            try (DiffFormatter formatter = new DiffFormatter(out)) {
                formatter.setRepository(git.getRepository());

                AbstractTreeIterator oldTree;
                AbstractTreeIterator newTree;

                if (staged) {
                    oldTree = getHeadTree();
                    newTree = new DirCacheIterator(git.getRepository().readDirCache());
                } else {
                    oldTree = new DirCacheIterator(git.getRepository().readDirCache());
                    newTree = new FileTreeIterator(git.getRepository());
                }

                List<DiffEntry> entries = formatter.scan(oldTree, newTree);
                formatDiffEntriesSafely(formatter, entries, path, out);
            }
            return out.toDiffString();
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Walks the tree nodes linked against a specific commit identifier hash to reconstruct its file delta status list.
     */
    public List<GitFileItem> getFilesInCommit(String commitSha) throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) return new ArrayList<>();
            List<GitFileItem> items = new ArrayList<>();
            Repository repository = git.getRepository();
            ObjectId commitId = repository.resolve(commitSha);

            try (org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(repository)) {
                RevCommit commit = walk.parseCommit(commitId);
                RevCommit parent = commit.getParentCount() > 0 ? walk.parseCommit(commit.getParent(0).getId()) : null;

                try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
                     DiffFormatter df = new DiffFormatter(baos)) {
                    df.setRepository(repository);
                    List<DiffEntry> diffs;

                    if (parent != null) {
                        diffs = df.scan(parent.getTree(), commit.getTree());
                    } else {
                        EmptyTreeIterator emptyTree = new EmptyTreeIterator();
                        diffs = df.scan(emptyTree, new CanonicalTreeParser(null, walk.getObjectReader(), commit.getTree()));
                    }

                    for (DiffEntry diff : diffs) {
                        String path = diff.getChangeType() == DiffEntry.ChangeType.DELETE ? diff.getOldPath() : diff.getNewPath();
                        String name = new File(path).getName();

                        String status = "M";
                        if (diff.getChangeType() == DiffEntry.ChangeType.ADD) status = "A";
                        else if (diff.getChangeType() == DiffEntry.ChangeType.DELETE) status = "D";

                        items.add(new GitFileItem(path, name, status, false));
                    }
                }
            }
            return items;
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Extracts unified string patches representing modifications applied across a single file asset within an archived commit.
     */
    public String getCommitFileDiff(String commitSha, String path) throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) return "";
            BoundedDiffOutputStream out = new BoundedDiffOutputStream(MAX_DIFF_BYTES);
            Repository repository = git.getRepository();
            ObjectId commitId = repository.resolve(commitSha);

            try (org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(repository);
                 DiffFormatter df = new DiffFormatter(out)) {
                df.setRepository(repository);
                RevCommit commit = walk.parseCommit(commitId);
                RevCommit parent = commit.getParentCount() > 0 ? walk.parseCommit(commit.getParent(0).getId()) : null;

                List<DiffEntry> diffs;
                if (parent != null) {
                    diffs = df.scan(parent.getTree(), commit.getTree());
                } else {
                    EmptyTreeIterator emptyTree = new EmptyTreeIterator();
                    diffs = df.scan(emptyTree, new CanonicalTreeParser(null, walk.getObjectReader(), commit.getTree()));
                }

                formatDiffEntriesSafely(df, diffs, path, out);
            }
            return out.toDiffString();
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Binds a standard text message row to create a commit transaction using global profile markers.
     */
    public void commit(String message) throws Exception {
        commit(message, null, null);
    }

    /**
     * Overloaded commit processor explicitly anchoring custom profile identity strings to authored changes fields.
     */
    public void commit(String message, String authorName, String authorEmail) throws Exception {
        notifyPreCommit(message);
        RevCommit rev;
        repoLock.writeLock().lock();
        try {
            checkClosed();
            org.eclipse.jgit.api.CommitCommand cmd = git.commit().setMessage(message);
            if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                cmd.setAuthor(authorName, authorEmail);
                cmd.setCommitter(authorName, authorEmail);
            }
            rev = cmd.call();
        } finally {
            repoLock.writeLock().unlock();
        }
        notifyPostCommit(rev != null ? rev.getName() : "", message);
    }

    /**
     * Combines currently staged updates directly into the previous commit tip block, modifying its message field.
     */
    public void amendCommit(String message) throws Exception {
        amendCommit(message, null, null);
    }

    /**
     * Overloaded amend commit processor updating author details and message.
     */
    public void amendCommit(String message, String authorName, String authorEmail) throws Exception {
        notifyPreCommit(message);
        RevCommit rev;
        repoLock.writeLock().lock();
        try {
            checkClosed();
            org.eclipse.jgit.api.CommitCommand cmd = git.commit().setAmend(true).setMessage(message);
            if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                cmd.setAuthor(authorName, authorEmail);
                cmd.setCommitter(authorName, authorEmail);
            }
            rev = cmd.call();
        } finally {
            repoLock.writeLock().unlock();
        }
        notifyPostCommit(rev != null ? rev.getName() : "", message);
    }

    /**
     * Traverses head references to compile chronological logs histories list sheets.
     * Gracefully exits with blank results vectors if the repository is completely fresh and uncommitted.
     */
    public List<CommitItem> getCommitHistory() throws Exception {
        return getCommitHistory(0);
    }

    /**
     * Traverses head references with an optional limit.
     */
    public List<CommitItem> getCommitHistory(int limit) throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null) return new ArrayList<>();
            List<CommitItem> items = new ArrayList<>();
            try {
                org.eclipse.jgit.api.LogCommand logCmd = git.log();
                if (limit > 0) {
                    logCmd.setMaxCount(limit);
                }
                Iterable<RevCommit> commits = logCmd.call();
                for (RevCommit commit : commits) {
                    items.add(new CommitItem(
                            commit.getName(),
                            commit.abbreviate(7).name(),
                            commit.getFullMessage(),
                            commit.getAuthorIdent().getName(),
                            DateUtils.formatDate(commit.getAuthorIdent().getWhen())
                    ));
                }
            } catch (org.eclipse.jgit.api.errors.NoHeadException e) {
                // Freshly initialized repositories have 0 commits.
            }
            return items;
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Resolves the string identifier name describing the currently checked out branch head context.
     */
    public String getCurrentBranchName() {
        repoLock.readLock().lock();
        try {
            if (!closed && git != null && git.getRepository() != null) {
                return git.getRepository().getBranch();
            }
        } catch (Exception ignored) {
        } finally {
            repoLock.readLock().unlock();
        }
        return configuredDefaultBranch;
    }

    /**
     * Pulls the string remote access web location parameter linked behind default 'origin' profiles trackers.
     */
    public String getRemoteUrl() {
        repoLock.readLock().lock();
        try {
            if (!closed && git != null && git.getRepository() != null) {
                return git.getRepository().getConfig().getString("remote", "origin", "url");
            }
        } catch (Exception ignored) {
        } finally {
            repoLock.readLock().unlock();
        }
        return "";
    }

    /**
     * Commits configuration alterations directly to the underlying system config properties.
     * Wipes remote references cleanly if passed a null or blank string input payload.
     */
    public void setRemoteUrl(String url) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            StoredConfig config = git.getRepository().getConfig();
            if (url == null || url.trim().isEmpty()) {
                config.unset("remote", "origin", "url");
                config.unset("remote", "origin", "fetch");
            } else {
                config.setString("remote", "origin", "url", url.trim());
                config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*");
            }
            config.save();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Ensures that git user name and email are configured in the repository's configuration.
     * This prevents JGit from defaulting to system 'root' and 'root@localhost' during merges, commits, or pulls.
     */
    public void ensureUserConfig(String name, String email) throws Exception {
        repoLock.writeLock().lock();
        try {
            if (!closed && git != null && git.getRepository() != null && name != null && !name.trim().isEmpty() && email != null && !email.trim().isEmpty()) {
                StoredConfig config = git.getRepository().getConfig();
                boolean changed = false;
                String currentName = config.getString("user", null, "name");
                if (!name.trim().equals(currentName)) {
                    config.setString("user", null, "name", name.trim());
                    changed = true;
                }
                String currentEmail = config.getString("user", null, "email");
                if (!email.trim().equals(currentEmail)) {
                    config.setString("user", null, "email", email.trim());
                    changed = true;
                }
                if (changed) {
                    config.save();
                }
            }
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Evaluates references maps definitions parameters to fetch lists cataloging working branches nodes.
     */
    public List<BranchItem> getBranches() throws Exception {
        return getBranches(false);
    }

    /**
     * Evaluates references maps definitions parameters to fetch lists cataloging working branches nodes.
     *
     * @param remote True if the command layout loop should scan external remote tracking streams exclusively.
     */
    public List<BranchItem> getBranches(boolean remote) throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) return new ArrayList<>();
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
            repoLock.readLock().unlock();
        }
    }

    /**
     * Shifts active branch context scopes maps to match chosen local destination names markers.
     */
    public void checkoutBranch(String name) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                git.checkout().setName(name).call();
            } finally {
                repoLock.writeLock().unlock();
            }
            notifyPostCheckout(name);
        } catch (org.eclipse.jgit.api.errors.CheckoutConflictException e) {
            List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
            throw new GitCheckoutConflictException("Checkout conflict with files: " + (conflicts.isEmpty() ? e.getMessage() : String.join(", ", conflicts)), conflicts);
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Creates a local tracking branch from a remote tracking ref, or checks it out if it already exists.
     * e.g. remoteName = "origin/feature-x" creates or switches to local "feature-x" tracking origin/feature-x
     */
    public void checkoutRemoteBranchAsLocal(String remoteName) throws Exception {
        String localName = remoteName.contains("/")
                ? remoteName.substring(remoteName.indexOf('/') + 1)
                : remoteName;

        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                Ref existingLocal = git.getRepository().findRef("refs/heads/" + localName);
                if (existingLocal != null) {
                    git.checkout().setName(localName).call();
                } else {
                    git.checkout()
                            .setCreateBranch(true)
                            .setName(localName)
                            .setStartPoint(remoteName)
                            .setUpstreamMode(org.eclipse.jgit.api.CreateBranchCommand.SetupUpstreamMode.TRACK)
                            .call();
                }
            } finally {
                repoLock.writeLock().unlock();
            }
            notifyPostCheckout(localName);
        } catch (org.eclipse.jgit.api.errors.CheckoutConflictException e) {
            List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
            throw new GitCheckoutConflictException("Checkout conflict with files: " + (conflicts.isEmpty() ? e.getMessage() : String.join(", ", conflicts)), conflicts);
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Forks a brand new branch pointer pointing from an explicit historical start reference location.
     */
    public void createBranch(String name, String from) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            git.branchCreate().setName(name).setStartPoint(from).call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Forces the permanent destruction of chosen branch entries pointers out of local references sets arrays.
     */
    public void deleteBranch(String name) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            git.branchDelete().setBranchNames(name).setForce(true).call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Generates a structural rollback inversion commit designed to cleanly undo previous commit modifications changes vectors.
     */
    public void revertCommit(String commitSha, String authorName, String authorEmail) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            RevCommit result;
            repoLock.writeLock().lock();
            try {
                checkClosed();
                ObjectId commitId = git.getRepository().resolve(commitSha);
                if (commitId == null) throw new IllegalArgumentException("Commit SHA not found");

                ensureUserConfig(authorName, authorEmail);
                org.eclipse.jgit.api.RevertCommand revert = git.revert().include(commitId);
                result = revert.call();
            } finally {
                repoLock.writeLock().unlock();
            }
            if (result == null) {
                java.util.List<String> conflicts = new java.util.ArrayList<>(git.status().call().getConflicting());
                if (!conflicts.isEmpty()) {
                    throw new GitConflictException("Revert conflicts detected", conflicts);
                }
                throw new Exception("Revert failed. The commit may already have been reverted.");
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Merges structural modifications streams running out from separate branches sources into the active workspace focus track.
     */
    public void mergeBranch(String branchName) throws Exception {
        mergeBranch(branchName, null, null);
    }

    /**
     * Merges structural modifications streams running out from separate branches sources into the active workspace focus track.
     * Synchronizes author details to ensure the merge commit uses proper attribution instead of 'root'.
     */
    public void mergeBranch(String branchName, String authorName, String authorEmail) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            org.eclipse.jgit.api.MergeResult result;
            repoLock.writeLock().lock();
            try {
                checkClosed();
                if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                    ensureUserConfig(authorName, authorEmail);
                }
                ObjectId branchId = git.getRepository().resolve(branchName);
                if (branchId == null) throw new IllegalArgumentException("Branch reference not found");
                result = git.merge().include(branchId).call();
            } catch (org.eclipse.jgit.api.errors.CheckoutConflictException e) {
                List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
                throw new GitCheckoutConflictException("Checkout conflict with files: " + (conflicts.isEmpty() ? e.getMessage() : String.join(", ", conflicts)), conflicts);
            } finally {
                repoLock.writeLock().unlock();
            }
            if (result != null) {
                if (result.getMergeStatus() == org.eclipse.jgit.api.MergeResult.MergeStatus.CONFLICTING) {
                    java.util.Set<String> conflicts = result.getConflicts() != null
                            ? result.getConflicts().keySet() : new java.util.HashSet<>();
                    throw new GitConflictException("Merge conflicts detected", new java.util.ArrayList<>(conflicts));
                }
                if (result.getMergeStatus() == org.eclipse.jgit.api.MergeResult.MergeStatus.CHECKOUT_CONFLICT) {
                    List<String> conflicts = result.getCheckoutConflicts() != null ? result.getCheckoutConflicts() : new ArrayList<>();
                    throw new GitCheckoutConflictException("Checkout conflict with files: " + String.join(", ", conflicts), conflicts);
                }
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Modifies name references records tags assigned across existing local branches targets.
     */
    public void renameBranch(String oldName, String newName) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            git.branchRename().setOldName(oldName).setNewName(newName).call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Dispatches localized branch modification revisions forward to external hosting platforms channels repositories.
     */
    public String push(String remoteUrl, String pat, String branch) throws Exception {
        repoLock.readLock().lock();
        try {
            checkClosed();
            org.eclipse.jgit.api.PushCommand pushCommand = git.push()
                    .setRemote("origin")
                    .add(branch);

            if (remoteUrl != null && remoteUrl.startsWith("http")) {
                pushCommand.setCredentialsProvider(new UsernamePasswordCredentialsProvider(pat != null ? pat : "token", pat != null ? pat : ""));
            } else {
                pushCommand.setTransportConfigCallback(SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
            }

            Iterable<org.eclipse.jgit.transport.PushResult> results = pushCommand.call();

            // JGit returns results without throwing even on rejection — inspect each ref update
            for (org.eclipse.jgit.transport.PushResult result : results) {
                for (org.eclipse.jgit.transport.RemoteRefUpdate update : result.getRemoteUpdates()) {
                    org.eclipse.jgit.transport.RemoteRefUpdate.Status status = update.getStatus();
                    if (status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.OK
                            || status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.UP_TO_DATE) {
                        // success — continue
                    } else if (status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD) {
                        throw new Exception(
                                "Push rejected: remote has changes your local branch doesn't have.\n" +
                                        "Pull first to integrate remote changes, then push again.\n" +
                                        "(Hint: Go to the Remote tab → Pull → then try Push again)");
                    } else if (status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED) {
                        throw new Exception(
                                "Push rejected: the remote ref changed while preparing the push.\n" +
                                        "Pull first, then try again.");
                    } else if (status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.REJECTED_OTHER_REASON) {
                        String reason = update.getMessage() != null ? update.getMessage() : "unknown reason";
                        throw new Exception("Push rejected by remote: " + reason);
                    } else if (status == org.eclipse.jgit.transport.RemoteRefUpdate.Status.NON_EXISTING) {
                        throw new Exception("Push failed: branch '" + branch + "' does not exist on remote.\n" +
                                "Use 'Push' on an existing branch or create it on GitHub first.");
                    } else if (status != null && status.name().startsWith("REJECTED")) {
                        throw new Exception("Push rejected (" + status.name().toLowerCase().replace('_', ' ') + "): "
                                + (update.getMessage() != null ? update.getMessage() : "see remote logs"));
                    }
                }
            }

            // Set upstream tracking config if not already set
            try {
                StoredConfig config = git.getRepository().getConfig();
                String trackingRemote = config.getString("branch", branch, "remote");
                if (trackingRemote == null || trackingRemote.isEmpty()) {
                    config.setString("branch", branch, "remote", "origin");
                    config.setString("branch", branch, "merge", "refs/heads/" + branch);
                    config.save();
                }
            } catch (Exception ignored) {
            }

            return "Push completed successfully.";
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Pulls and returns a human-readable summary. Throws GitConflictException on conflicts.
     */
    public String pull(String remoteUrl, String pat, String branch) throws Exception {
        return pull(remoteUrl, pat, branch, null, null);
    }

    /**
     * Pulls and returns a human-readable summary with author attribution configured.
     */
    public String pull(String remoteUrl, String pat, String branch, String authorName, String authorEmail) throws Exception {
        if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
            ensureUserConfig(authorName, authorEmail);
        }
        ensureOriginConfigured(remoteUrl);

        org.eclipse.jgit.api.PullCommand pullCommand = git.pull()
                .setRemote("origin")
                .setRemoteBranchName(branch);

        if (remoteUrl != null && remoteUrl.startsWith("http")) {
            pullCommand.setCredentialsProvider(new UsernamePasswordCredentialsProvider(pat != null ? pat : "token", pat != null ? pat : ""));
        } else {
            pullCommand.setTransportConfigCallback(SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
        }

        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        org.eclipse.jgit.api.PullResult result;
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            try {
                notifyPrePull();
                repoLock.writeLock().lock();
                try {
                    checkClosed();
                    result = pullCommand.call();
                } finally {
                    repoLock.writeLock().unlock();
                }
            } catch (org.eclipse.jgit.api.errors.CheckoutConflictException e) {
                notifyPostPull(false, java.util.Collections.emptyList());
                List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
                throw new GitCheckoutConflictException("Checkout conflict with files: " + (conflicts.isEmpty() ? e.getMessage() : String.join(", ", conflicts)), conflicts);
            } catch (Exception e) {
                notifyPostPull(false, java.util.Collections.emptyList());
                throw e;
            }

            if (!result.isSuccessful()) {
                notifyPostPull(false, java.util.Collections.emptyList());
                // Check merge conflicts
                org.eclipse.jgit.api.MergeResult merge = result.getMergeResult();
                if (merge != null) {
                    if (merge.getMergeStatus() == org.eclipse.jgit.api.MergeResult.MergeStatus.CONFLICTING) {
                        java.util.Set<String> conflicts = merge.getConflicts() != null
                                ? merge.getConflicts().keySet() : new java.util.HashSet<>();
                        throw new GitConflictException("Merge conflicts detected", new java.util.ArrayList<>(conflicts));
                    }
                    if (merge.getMergeStatus() == org.eclipse.jgit.api.MergeResult.MergeStatus.CHECKOUT_CONFLICT) {
                        List<String> conflicts = merge.getCheckoutConflicts() != null ? merge.getCheckoutConflicts() : new ArrayList<>();
                        throw new GitCheckoutConflictException("Checkout conflict with files: " + String.join(", ", conflicts), conflicts);
                    }
                    throw new Exception("Pull failed: " + merge.getMergeStatus().toString());
                }
                // Check rebase conflicts
                org.eclipse.jgit.api.RebaseResult rebase = result.getRebaseResult();
                if (rebase != null) {
                    if (rebase.getStatus() == org.eclipse.jgit.api.RebaseResult.Status.STOPPED
                            || rebase.getStatus() == org.eclipse.jgit.api.RebaseResult.Status.CONFLICTS) {
                        // Get conflicting files from repo status
                        Status status = git.status().call();
                        java.util.List<String> conflicts = new java.util.ArrayList<>(status.getConflicting());
                        throw new GitConflictException("Rebase conflicts detected", conflicts);
                    }
                    throw new Exception("Pull (rebase) failed: " + rebase.getStatus().toString());
                }
                throw new Exception("Pull failed — unknown reason.");
            }

            List<String> updatedFiles = new ArrayList<>();
            notifyPostPull(true, updatedFiles);

            // Build success summary from fetch result
            org.eclipse.jgit.transport.FetchResult fetchResult = result.getFetchResult();
            if (fetchResult != null && !fetchResult.getTrackingRefUpdates().isEmpty()) {
                return "Pulled successfully. " + fetchResult.getTrackingRefUpdates().size() + " ref(s) updated.";
            }
            return "Already up to date.";
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Strategy for resolving merge or rebase conflicts on a working tree file.
     */
    public enum ConflictStrategy {
        OURS,
        THEIRS,
        BOTH
    }

    /**
     * Checkout a specific version of a conflicting file (ours=true → keep local, ours=false → use theirs).
     */
    public void checkoutConflictFile(String path, boolean ours) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            git.checkout()
                    .setStage(ours ? org.eclipse.jgit.api.CheckoutCommand.Stage.OURS
                            : org.eclipse.jgit.api.CheckoutCommand.Stage.THEIRS)
                    .addPath(path)
                    .call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    /**
     * Resolves a conflicting file using the chosen strategy, writes the resolved text to disk,
     * stages the file into the index, and returns the resolved text (or empty string if deleted).
     */
    @NonNull
    public String resolveConflictFile(@NonNull String path, @NonNull ConflictStrategy strategy) throws Exception {
        if (git == null || git.getRepository() == null) {
            throw new IllegalStateException("Git repository is not open");
        }
        String normalizedPath = path.replace('\\', '/');
        Repository repository = git.getRepository();
        File workTree = repoDir != null ? repoDir : repository.getWorkTree();
        File target = new File(workTree, normalizedPath);

        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                DirCacheEntry oursEntry = null;
                DirCacheEntry theirsEntry = null;
                boolean hasUnmergedStages = false;

                DirCache dirCache = repository.readDirCache();
                for (int i = 0; i < dirCache.getEntryCount(); i++) {
                    DirCacheEntry entry = dirCache.getEntry(i);
                    if (!normalizedPath.equals(entry.getPathString())) continue;
                    int stage = entry.getStage();
                    if (stage > 0) {
                        hasUnmergedStages = true;
                        if (stage == DirCacheEntry.STAGE_2) {
                            oursEntry = entry;
                        } else if (stage == DirCacheEntry.STAGE_3) {
                            theirsEntry = entry;
                        }
                    }
                }

                if (strategy == ConflictStrategy.BOTH) {
                    String resolved;
                    if (target.exists() && target.isFile()) {
                        String rawDisk = readRawUtf8(target);
                        if (containsConflictMarkers(rawDisk)) {
                            resolved = resolveConflictMarkers(rawDisk, ConflictStrategy.BOTH);
                        } else if (hasUnmergedStages) {
                            resolved = combineStageBlobs(repository, oursEntry, theirsEntry);
                        } else {
                            resolved = rawDisk;
                        }
                    } else if (hasUnmergedStages) {
                        resolved = combineStageBlobs(repository, oursEntry, theirsEntry);
                    } else {
                        resolved = "";
                    }
                    FileUtils.writeFile(target, resolved);
                    stageFile(normalizedPath);
                    return target.exists() ? FileUtils.readFile(target) : "";
                }

                if (hasUnmergedStages) {
                    DirCacheEntry chosen = strategy == ConflictStrategy.OURS ? oursEntry : theirsEntry;
                    if (chosen != null) {
                        checkoutConflictFile(normalizedPath, strategy == ConflictStrategy.OURS);
                        stageFile(normalizedPath);
                        return target.exists() ? FileUtils.readFile(target) : "";
                    }
                    // Chosen side deleted the file in a modify/delete conflict.
                    if (target.exists() && !target.delete()) {
                        throw new IllegalStateException("Failed to remove deleted conflict file: " + normalizedPath);
                    }
                    git.rm().addFilepattern(normalizedPath).call();
                    return "";
                }

                if (target.exists() && target.isFile()) {
                    String rawDisk = readRawUtf8(target);
                    String resolved = resolveConflictMarkers(rawDisk, strategy);
                    FileUtils.writeFile(target, resolved);
                    stageFile(normalizedPath);
                    return FileUtils.readFile(target);
                }

                stageFile(normalizedPath);
                return "";
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Resolves inline Git conflict markers ({@code <<<<<<<}, {@code |||||||}, {@code =======},
     * {@code >>>>>>>}) for the requested {@link ConflictStrategy}.
     */
    @NonNull
    public static String resolveConflictMarkers(@NonNull String content, @NonNull ConflictStrategy strategy) {
        if (content.isEmpty()) return "";

        String lineEnding = content.contains("\r\n") ? "\r\n" : "\n";
        boolean hadTrailingNewline = content.endsWith("\n");
        String[] lines = content.split("\\r?\\n", -1);
        int limit = lines.length;
        if (hadTrailingNewline && limit > 0 && lines[limit - 1].isEmpty()) {
            limit--;
        }

        List<String> output = new ArrayList<>(limit);
        List<String> oursLines = new ArrayList<>();
        List<String> theirsLines = new ArrayList<>();

        final int stateNormal = 0;
        final int stateOurs = 1;
        final int stateBase = 2;
        final int stateTheirs = 3;
        int state = stateNormal;
        List<String> rawBlockLines = new ArrayList<>();

        for (int i = 0; i < limit; i++) {
            String line = lines[i];
            if (state == stateNormal) {
                if (line.startsWith("<<<<<<<")) {
                    state = stateOurs;
                    oursLines.clear();
                    theirsLines.clear();
                    rawBlockLines.clear();
                    rawBlockLines.add(line);
                } else {
                    output.add(line);
                }
            } else if (state == stateOurs) {
                rawBlockLines.add(line);
                if (line.startsWith("|||||||")) {
                    state = stateBase;
                } else if ("=======".equals(line) || line.startsWith("======= ")) {
                    state = stateTheirs;
                } else {
                    oursLines.add(line);
                }
            } else if (state == stateBase) {
                rawBlockLines.add(line);
                if ("=======".equals(line) || line.startsWith("======= ")) {
                    state = stateTheirs;
                }
            } else {
                rawBlockLines.add(line);
                if (line.startsWith(">>>>>>>")) {
                    if (strategy == ConflictStrategy.OURS) {
                        output.addAll(oursLines);
                    } else if (strategy == ConflictStrategy.THEIRS) {
                        output.addAll(theirsLines);
                    } else {
                        output.addAll(oursLines);
                        output.addAll(theirsLines);
                    }
                    state = stateNormal;
                    rawBlockLines.clear();
                } else {
                    theirsLines.add(line);
                }
            }
        }

        // Preserve unterminated partial marker blocks rather than dropping user text silently.
        if (state != stateNormal && !rawBlockLines.isEmpty()) {
            output.addAll(rawBlockLines);
        }

        if (output.isEmpty()) {
            return "";
        }
        String joined = String.join(lineEnding, output);
        return hadTrailingNewline ? joined + lineEnding : joined;
    }

    private static boolean containsConflictMarkers(@NonNull String text) {
        return text.contains("<<<<<<<") && text.contains("=======") && text.contains(">>>>>>>");
    }

    @NonNull
    private static String combineStageBlobs(@NonNull Repository repository,
                                            @Nullable DirCacheEntry oursEntry,
                                            @Nullable DirCacheEntry theirsEntry) throws Exception {
        String oursText = oursEntry != null ? readStageBlobText(repository, oursEntry) : "";
        String theirsText = theirsEntry != null ? readStageBlobText(repository, theirsEntry) : "";
        if (oursText.isEmpty()) return theirsText;
        if (theirsText.isEmpty()) return oursText;
        if (oursText.endsWith("\n")) {
            return oursText + theirsText;
        }
        return oursText + "\n" + theirsText;
    }

    @NonNull
    private static String readStageBlobText(@NonNull Repository repository,
                                            @NonNull DirCacheEntry entry) throws Exception {
        ObjectLoader loader = repository.open(entry.getObjectId());
        return new String(loader.getBytes(), StandardCharsets.UTF_8);
    }

    @NonNull
    private static String readRawUtf8(@NonNull File file) throws Exception {
        byte[] buffer = new byte[(int) file.length()];
        int offset = 0;
        try (FileInputStream fis = new FileInputStream(file)) {
            while (offset < buffer.length) {
                int read = fis.read(buffer, offset, buffer.length - offset);
                if (read == -1) break;
                offset += read;
            }
        }
        return new String(buffer, 0, offset, StandardCharsets.UTF_8);
    }

    /**
     * Returns a human-readable summary of what was fetched, with prune enabled.
     */
    public String fetch(String remoteUrl, String pat) throws Exception {
        ensureOriginConfigured(remoteUrl);

        org.eclipse.jgit.api.FetchCommand fetchCommand = git.fetch()
                .setRemote("origin")
                .setRemoveDeletedRefs(true)
                .setRefSpecs(new org.eclipse.jgit.transport.RefSpec("+refs/heads/*:refs/remotes/origin/*"));

        if (remoteUrl != null && remoteUrl.startsWith("http")) {
            fetchCommand.setCredentialsProvider(new UsernamePasswordCredentialsProvider(pat != null ? pat : "token", pat != null ? pat : ""));
        } else {
            fetchCommand.setTransportConfigCallback(SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
        }

        org.eclipse.jgit.transport.FetchResult result = fetchCommand.call();

        // Build a summary of updated tracking refs
        java.util.Collection<org.eclipse.jgit.transport.TrackingRefUpdate> updates = result.getTrackingRefUpdates();
        if (updates == null || updates.isEmpty()) {
            return "Already up to date. No new changes on remote.";
        }
        StringBuilder sb = new StringBuilder();
        for (org.eclipse.jgit.transport.TrackingRefUpdate u : updates) {
            String branch = org.eclipse.jgit.lib.Repository.shortenRefName(u.getLocalName());
            String type = getType(u);
            if (sb.length() > 0) sb.append("\n");
            sb.append("  ").append(branch).append(" (").append(type).append(")");
        }
        return "Fetched " + updates.size() + " ref(s):\n" + sb;
    }

    @NonNull
    private String getType(TrackingRefUpdate u) {
        String type;
        org.eclipse.jgit.lib.RefUpdate.Result r = u.getResult();
        if (r == org.eclipse.jgit.lib.RefUpdate.Result.NEW) type = "new branch";
        else if (r == org.eclipse.jgit.lib.RefUpdate.Result.FAST_FORWARD) type = "updated";
        else if (r == org.eclipse.jgit.lib.RefUpdate.Result.FORCED) type = "forced";
        else if (r != null && r.name().contains("DELETE")) type = "pruned";
        else if (r == org.eclipse.jgit.lib.RefUpdate.Result.NO_CHANGE) type = "up to date";
        else type = r != null ? r.name().toLowerCase().replace('_', ' ') : "updated";
        return type;
    }

    /**
     * Ensures the 'origin' remote in .git/config points to the given URL and has standard fetch refspec.
     */
    private void ensureOriginConfigured(String remoteUrl) throws Exception {
        if (remoteUrl == null || remoteUrl.trim().isEmpty() || git == null || git.getRepository() == null) return;
        StoredConfig config = git.getRepository().getConfig();
        String current = config.getString("remote", "origin", "url");
        boolean modified = false;
        if (!remoteUrl.trim().equals(current)) {
            config.setString("remote", "origin", "url", remoteUrl.trim());
            modified = true;
        }
        String fetchSpec = config.getString("remote", "origin", "fetch");
        if (fetchSpec == null || !fetchSpec.contains("refs/remotes/origin/*")) {
            config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*");
            modified = true;
        }
        if (modified) {
            config.save();
        }
    }

    /**
     * Model capturing ahead/behind comparison between a local branch and its remote tracking branch.
     */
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

        public int getAheadCount() {
            return aheadCount;
        }

        public int getBehindCount() {
            return behindCount;
        }

        public String getLocalBranch() {
            return localBranch;
        }

        public String getRemoteRef() {
            return remoteRef;
        }

        public boolean hasRemoteRef() {
            return hasRemoteRef;
        }

        public boolean isUpToDate() {
            return aheadCount == 0 && behindCount == 0;
        }
    }

    /**
     * Compares local branch against remote tracking branch to determine ahead/behind commit counts.
     */
    public BranchComparison getBranchComparison(String localBranch, String remoteBranch) {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) {
                return new BranchComparison(0, 0, localBranch, remoteBranch, false);
            }
            Repository repo = git.getRepository();
            try {
                String resolvedLocal = localBranch != null && !localBranch.isEmpty() ? localBranch : getCurrentBranchName();
                String resolvedRemote = remoteBranch != null && !remoteBranch.isEmpty() ? remoteBranch : "origin/" + resolvedLocal;

                // Check upstream tracking status first
                org.eclipse.jgit.lib.BranchTrackingStatus status = org.eclipse.jgit.lib.BranchTrackingStatus.of(repo, resolvedLocal);
                if (status != null) {
                    return new BranchComparison(
                            status.getAheadCount(),
                            status.getBehindCount(),
                            resolvedLocal,
                            status.getRemoteTrackingBranch(),
                            true
                    );
                }

                // Fallback to RevWalk comparison
                ObjectId localId = repo.resolve("refs/heads/" + resolvedLocal);
                ObjectId remoteId = repo.resolve(resolvedRemote.startsWith("refs/") ? resolvedRemote : "refs/remotes/" + resolvedRemote);
                if (remoteId == null) {
                    remoteId = repo.resolve(resolvedRemote);
                }

                if (remoteId == null) {
                    return new BranchComparison(0, 0, resolvedLocal, resolvedRemote, false);
                }
                if (localId == null) {
                    int behind = countCommits(repo, remoteId, null);
                    return new BranchComparison(0, behind, resolvedLocal, resolvedRemote, true);
                }

                int behind = countCommits(repo, remoteId, localId);
                int ahead = countCommits(repo, localId, remoteId);
                return new BranchComparison(ahead, behind, resolvedLocal, resolvedRemote, true);
            } catch (Exception e) {
                IdeLogger.Global.e("VCode", "Error comparing branches: " + localBranch + " vs " + remoteBranch, e);
                return new BranchComparison(0, 0, localBranch, remoteBranch, false);
            }
        } finally {
            repoLock.readLock().unlock();
        }
    }

    private int countCommits(Repository repo, ObjectId start, ObjectId uninteresting) {
        int count = 0;
        try (org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(repo)) {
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

    /**
     * Returns the list of incoming commits on remoteBranch that are not present in localBranch.
     */
    public List<CommitItem> getIncomingCommits(String localBranch, String remoteBranch) throws Exception {
        repoLock.readLock().lock();
        try {
            List<CommitItem> items = new ArrayList<>();
            if (closed || git == null || git.getRepository() == null) return items;
            Repository repo = git.getRepository();

            String resolvedLocal = localBranch != null && !localBranch.isEmpty() ? localBranch : getCurrentBranchName();
            String resolvedRemote = remoteBranch != null && !remoteBranch.isEmpty() ? remoteBranch : "origin/" + resolvedLocal;

            ObjectId localId = repo.resolve("refs/heads/" + resolvedLocal);
            ObjectId remoteId = repo.resolve(resolvedRemote.startsWith("refs/") ? resolvedRemote : "refs/remotes/" + resolvedRemote);
            if (remoteId == null) {
                remoteId = repo.resolve(resolvedRemote);
            }
            if (remoteId == null) return items;

            try (org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(repo)) {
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
            repoLock.readLock().unlock();
        }
    }

    /**
     * Retrieves commit history for an arbitrary branch or ref (e.g. remote-tracking branch).
     */
    public List<CommitItem> getBranchCommits(String refName, int limit) throws Exception {
        repoLock.readLock().lock();
        try {
            List<CommitItem> items = new ArrayList<>();
            if (closed || git == null || git.getRepository() == null) return items;
            Repository repo = git.getRepository();

            ObjectId refId = repo.resolve(refName.startsWith("refs/") ? refName : "refs/remotes/" + refName);
            if (refId == null) {
                refId = repo.resolve(refName);
            }
            if (refId == null) return items;

            try (org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(repo)) {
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
            repoLock.readLock().unlock();
        }
    }

    /**
     * Resolves the list of changed files between two references (e.g. HEAD vs refs/remotes/origin/main).
     */
    public List<GitFileItem> getChangedFilesBetweenRefs(String oldRef, String newRef) throws Exception {
        repoLock.readLock().lock();
        try {
            List<GitFileItem> items = new ArrayList<>();
            if (closed || git == null || git.getRepository() == null) return items;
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

                List<DiffEntry> diffs = df.scan(oldTree, newTree);
                for (DiffEntry diff : diffs) {
                    String path = diff.getChangeType() == DiffEntry.ChangeType.DELETE ? diff.getOldPath() : diff.getNewPath();
                    String name = new File(path).getName();
                    String status = "M";
                    if (diff.getChangeType() == DiffEntry.ChangeType.ADD) status = "A";
                    else if (diff.getChangeType() == DiffEntry.ChangeType.DELETE) status = "D";
                    items.add(new GitFileItem(path, name, status, false));
                }
            }
            return items;
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Formats unified diff syntax between two references for a single file.
     */
    public String getDiffBetweenRefsForFile(String oldRef, String newRef, String path) throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) return "";
            Repository repo = git.getRepository();

            ObjectId oldId = repo.resolve(oldRef + "^{tree}");
            ObjectId newId = repo.resolve(newRef + "^{tree}");
            if (oldId == null || newId == null) return "";

            BoundedDiffOutputStream out = new BoundedDiffOutputStream(MAX_DIFF_BYTES);
            try (ObjectReader reader = repo.newObjectReader();
                 DiffFormatter df = new DiffFormatter(out)) {
                df.setRepository(repo);
                CanonicalTreeParser oldTree = new CanonicalTreeParser();
                oldTree.reset(reader, oldId);
                CanonicalTreeParser newTree = new CanonicalTreeParser();
                newTree.reset(reader, newId);

                List<DiffEntry> diffs = df.scan(oldTree, newTree);
                formatDiffEntriesSafely(df, diffs, path, out);
            }
            return out.toDiffString();
        } finally {
            repoLock.readLock().unlock();
        }
    }

    public void stashCreate() throws Exception {
        stashCreate(null);
    }

    public void stashCreate(String message) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                org.eclipse.jgit.api.StashCreateCommand cmd = git.stashCreate();
                if (message != null && !message.trim().isEmpty()) {
                    cmd.setWorkingDirectoryMessage(message.trim());
                }
                cmd.call();
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    public void stashApply(int stashId) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                applyStashOrThrowConflict(stashId, "Stash apply conflicts detected");
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Applies the requested stash entry and drops it only if no conflicts remain.
     */
    public void stashPop(int stashId) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                applyStashOrThrowConflict(stashId, "Stash pop conflicts detected");
                git.stashDrop().setStashRef(stashId).call();
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    private void applyStashOrThrowConflict(int stashId, @NonNull String conflictMessage) throws Exception {
        try {
            git.stashApply().setStashRef("stash@{" + stashId + "}").call();
        } catch (StashApplyFailureException e) {
            // JGit signals stash-apply conflicts by throwing StashApplyFailureException after
            // writing conflict markers into the working tree; surface them via GitConflictException.
            List<String> conflicts = new ArrayList<>(git.status().call().getConflicting());
            if (!conflicts.isEmpty()) {
                throw new GitConflictException(conflictMessage, conflicts);
            }
            throw e;
        }
        List<String> conflicts = new ArrayList<>(git.status().call().getConflicting());
        if (!conflicts.isEmpty()) {
            throw new GitConflictException(conflictMessage, conflicts);
        }
    }

    public void stashDrop(int stashId) throws Exception {
        repoLock.writeLock().lock();
        try {
            checkClosed();
            git.stashDrop().setStashRef(stashId).call();
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    public java.util.Collection<org.eclipse.jgit.revwalk.RevCommit> stashList() throws Exception {
        repoLock.readLock().lock();
        try {
            if (closed || git == null) return Collections.emptyList();
            return git.stashList().call();
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Executes soft rollback reset sequences, moving reference tips while keeping staging indexes completely unharmed.
     */
    public void softReset(String commitRef) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                git.reset().setMode(ResetCommand.ResetType.SOFT).setRef(commitRef).call();
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Executes mixed rollback reset sequences, moving reference tips, clearing index items, while preserving local disk text fields lines.
     */
    public void mixedReset(String commitRef) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                git.reset().setMode(ResetCommand.ResetType.MIXED).setRef(commitRef).call();
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Executes hard destructive reset sequences, rolling branch states back while fully wiping all unstaged local file amendments completely.
     */
    public void hardReset(String commitRef) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                git.reset().setMode(ResetCommand.ResetType.HARD).setRef(commitRef).call();
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Aborts an active conflict state (merge, rebase, revert, or conflicted stash pop) and
     * restores the working tree to its pre-operation commit.
     */
    public void abortConflictState() throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                org.eclipse.jgit.lib.RepositoryState state = git.getRepository().getRepositoryState();
                if (state.isRebasing()) {
                    git.rebase().setOperation(org.eclipse.jgit.api.RebaseCommand.Operation.ABORT).call();
                    return;
                }
                // Merge, revert, cherry-pick, and conflicted stash apply/pop leave HEAD at the
                // pre-operation commit while staging conflict entries. Resetting to HEAD (rather than
                // ORIG_HEAD, which may lag behind from an earlier reset or stash) restores the
                // working tree and index without discarding commits made since ORIG_HEAD was written.
                if (git.getRepository().resolve(Constants.HEAD) != null) {
                    git.reset().setMode(ResetCommand.ResetType.HARD).setRef(Constants.HEAD).call();
                }
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Compiles a structural canonical parser mapping against the absolute top peak snapshot state node vector.
     */
    private AbstractTreeIterator getHeadTree() throws Exception {
        ObjectId head = git.getRepository().resolve("HEAD^{tree}");
        if (head == null) return new CanonicalTreeParser();
        CanonicalTreeParser treeParser = new CanonicalTreeParser();
        try (ObjectReader reader = git.getRepository().newObjectReader()) {
            treeParser.reset(reader, head);
        }
        return treeParser;
    }

    /**
     * Restores a single working-tree file to its index/HEAD state, discarding local edits.
     */
    public void discardFile(String path) throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                String relPath = toRelativePath(workTree, path);
                git.checkout().addPath(relPath).call();
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    @NonNull
    private static String toRelativePath(@Nullable File root, @NonNull String path) {
        if (root == null || path.isEmpty()) return path.replace('\\', '/');
        File f = new File(path);
        if (f.isAbsolute()) {
            try {
                String rootPath = root.getCanonicalPath();
                String filePath = f.getCanonicalPath();
                if (filePath.startsWith(rootPath)) {
                    String rel = filePath.substring(rootPath.length());
                    if (rel.startsWith(File.separator) || rel.startsWith("/")) {
                        rel = rel.substring(1);
                    }
                    return rel.replace('\\', '/');
                }
            } catch (Exception ignored) {
            }
        }
        return path.replace('\\', '/');
    }

    /**
     * Discards ALL unstaged changes in the working tree, restoring all files to index state.
     */
    public void discardAll() throws Exception {
        File workTree = repoDir != null ? repoDir : (git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null);
        ProjectFileWatcher.pauseWatchingForRoot(workTree);
        try {
            repoLock.writeLock().lock();
            try {
                checkClosed();
                git.checkout().setAllPaths(true).call();
            } finally {
                repoLock.writeLock().unlock();
            }
        } finally {
            ProjectFileWatcher.resumeWatchingForRoot(workTree, true);
        }
    }

    /**
     * Resolves the current HEAD object id for pre/post mutation diff tracking, or null on an unborn branch.
     */
    @Nullable
    public ObjectId getHeadObjectId() {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) return null;
            return git.getRepository().resolve(Constants.HEAD);
        } catch (Exception ignored) {
            return null;
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Collects working-tree and staged relative paths currently differing from HEAD.
     */
    @NonNull
    public Set<String> getWorkingTreeChangedPaths() {
        repoLock.readLock().lock();
        try {
            Set<String> paths = new LinkedHashSet<>();
            if (closed || git == null) return paths;
            Status status = git.status().call();
            addTrackedRelativePaths(paths, status.getModified());
            addTrackedRelativePaths(paths, status.getAdded());
            addTrackedRelativePaths(paths, status.getChanged());
            addTrackedRelativePaths(paths, status.getRemoved());
            addTrackedRelativePaths(paths, status.getMissing());
            addTrackedRelativePaths(paths, status.getConflicting());
            addTrackedRelativePaths(paths, status.getUntracked());
            return paths;
        } catch (Exception ignored) {
            return new LinkedHashSet<>();
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /**
     * Computes modified/added/reverted and deleted workspace files across a Git mutation
     * by combining HEAD tree changes with pre- and post-mutation working tree paths.
     */
    @NonNull
    public FileDelta collectChangedFilesSince(@Nullable ObjectId oldHeadId,
                                              @Nullable Collection<String> preDirtyPaths,
                                              @Nullable Collection<String> explicitRelPaths) {
        repoLock.readLock().lock();
        try {
            if (closed || git == null || git.getRepository() == null) {
                return new FileDelta(Collections.emptyList(), Collections.emptyList());
            }
            Repository repository = git.getRepository();
            File workTree = repoDir != null ? repoDir : repository.getWorkTree();
            if (workTree == null) {
                return new FileDelta(Collections.emptyList(), Collections.emptyList());
            }

            Set<String> affectedRelPaths = new LinkedHashSet<>();
            addTrackedRelativePaths(affectedRelPaths, preDirtyPaths);
            addTrackedRelativePaths(affectedRelPaths, explicitRelPaths);
            affectedRelPaths.addAll(getWorkingTreeChangedPaths());

            ObjectId newHeadId = getHeadObjectId();
            if ((oldHeadId != null || newHeadId != null) && (oldHeadId == null || !oldHeadId.equals(newHeadId))) {
                try (ObjectReader reader = repository.newObjectReader();
                     DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                    df.setRepository(repository);
                    AbstractTreeIterator oldTree = buildCommitTreeIterator(repository, reader, oldHeadId);
                    AbstractTreeIterator newTree = buildCommitTreeIterator(repository, reader, newHeadId);
                    List<DiffEntry> diffs = df.scan(oldTree, newTree);
                    for (DiffEntry entry : diffs) {
                        String oldPath = entry.getOldPath();
                        String newPath = entry.getNewPath();
                        if (oldPath != null && !DiffEntry.DEV_NULL.equals(oldPath)) {
                            addSingleRelativePath(affectedRelPaths, oldPath);
                        }
                        if (newPath != null && !DiffEntry.DEV_NULL.equals(newPath)) {
                            addSingleRelativePath(affectedRelPaths, newPath);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            List<File> dirtyFiles = new ArrayList<>();
            List<File> deletedFiles = new ArrayList<>();
            Set<String> seenKeys = new LinkedHashSet<>();

            for (String relPath : affectedRelPaths) {
                File target = new File(workTree, relPath);
                String dedupeKey = canonicalPathOrAbsolute(target);
                if (!seenKeys.add(dedupeKey)) continue;

                if (target.exists() && target.isFile()) {
                    dirtyFiles.add(target);
                } else if (!target.exists()) {
                    deletedFiles.add(target);
                }
            }
            return new FileDelta(dirtyFiles, deletedFiles);
        } finally {
            repoLock.readLock().unlock();
        }
    }

    private static AbstractTreeIterator buildCommitTreeIterator(@NonNull Repository repository,
                                                                @NonNull ObjectReader reader,
                                                                @Nullable ObjectId commitId) throws Exception {
        if (commitId == null) {
            return new EmptyTreeIterator();
        }
        try (org.eclipse.jgit.revwalk.RevWalk walk = new org.eclipse.jgit.revwalk.RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(commitId);
            CanonicalTreeParser parser = new CanonicalTreeParser();
            parser.reset(reader, commit.getTree().getId());
            return parser;
        }
    }

    private static void addTrackedRelativePaths(@NonNull Set<String> target, @Nullable Collection<String> paths) {
        if (paths == null || paths.isEmpty()) return;
        for (String p : paths) {
            addSingleRelativePath(target, p);
        }
    }

    private static void addSingleRelativePath(@NonNull Set<String> target, @Nullable String relPath) {
        if (relPath == null || relPath.isEmpty()) return;
        String clean = relPath.replace('\\', '/');
        if (clean.startsWith(".git/") || clean.startsWith(".vcode/") || clean.startsWith("node_modules/")) {
            return;
        }
        target.add(clean);
    }

    @NonNull
    private static String canonicalPathOrAbsolute(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }

    /**
     * Captures workspace files created, modified, or deleted across a repository operation.
     */
    public static final class FileDelta {
        private final List<File> dirtyFiles;
        private final List<File> deletedFiles;

        public FileDelta(@NonNull List<File> dirtyFiles, @NonNull List<File> deletedFiles) {
            this.dirtyFiles = Collections.unmodifiableList(new ArrayList<>(dirtyFiles));
            this.deletedFiles = Collections.unmodifiableList(new ArrayList<>(deletedFiles));
        }

        @NonNull
        public List<File> getDirtyFiles() {
            return dirtyFiles;
        }

        @NonNull
        public List<File> getDeletedFiles() {
            return deletedFiles;
        }
    }

    public boolean isGitRepo() {
        return repoDir != null && new File(repoDir, ".git").exists();
    }

    public GitOperationResult init() {
        return init("master");
    }

    public GitOperationResult init(String defaultBranch) {
        repoLock.writeLock().lock();
        try {
            org.eclipse.jgit.api.InitCommand initCommand = Git.init().setDirectory(repoDir);
            if (defaultBranch != null && !defaultBranch.trim().isEmpty()) {
                initCommand.setInitialBranch(defaultBranch.trim());
            }
            git = initCommand.call();
            File gitignore = new File(repoDir, ".gitignore");
            if (!gitignore.exists()) {
                try (java.io.FileWriter fw = new java.io.FileWriter(gitignore)) {
                    fw.write(DEFAULT_GITIGNORE);
                }
            }
            closed = false;
            return GitOperationResult.success("Repository initialized");
        } catch (Exception e) {
            return GitOperationResult.error("Init failed: " + e.getMessage());
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    public GitOperationResult open() {
        repoLock.writeLock().lock();
        try {
            git = Git.open(repoDir);
            closed = false;
            return GitOperationResult.success("Repository opened");
        } catch (java.io.IOException e) {
            return GitOperationResult.error("Not a git repository: " + e.getMessage());
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    public void close() {
        repoLock.writeLock().lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            if (git != null) {
                git.close();
                git = null;
            }
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    public List<CommitInfo> getCommitLog(int maxCount, int skip) {
        repoLock.readLock().lock();
        try {
            if (closed || git == null) return new ArrayList<>();
            List<CommitInfo> logs = new ArrayList<>();
            try {
                Iterable<RevCommit> commits = git.log().setMaxCount(maxCount).setSkip(skip).call();

                try (org.eclipse.jgit.revwalk.RevWalk rw = new org.eclipse.jgit.revwalk.RevWalk(git.getRepository())) {
                    for (RevCommit commit : commits) {
                        String[] parents = new String[commit.getParentCount()];
                        for (int i = 0; i < commit.getParentCount(); i++) {
                            parents[i] = commit.getParent(i).getName();
                        }

                        CommitInfo info = new CommitInfo(
                                commit.getName(),
                                commit.getName().substring(0, 7),
                                commit.getFullMessage(),
                                commit.getShortMessage(),
                                commit.getAuthorIdent().getName(),
                                commit.getAuthorIdent().getEmailAddress(),
                                commit.getAuthorIdent().getWhen(),
                                parents
                        );

                        info.setChangedFiles(getChangedFilesInCommit(commit, rw));
                        logs.add(info);
                    }
                }
            } catch (Exception e) {
                IdeLogger.Global.e("VCode", "Error getting commit log", e);
            }
            return logs;
        } finally {
            repoLock.readLock().unlock();
        }
    }

    private List<FileStatus> getChangedFilesInCommit(RevCommit commit, org.eclipse.jgit.revwalk.RevWalk rw) {
        List<FileStatus> changedFiles = new ArrayList<>();
        try {
            Repository repo = git.getRepository();

            if (commit.getParentCount() == 0) {
                try (org.eclipse.jgit.treewalk.TreeWalk tw = new org.eclipse.jgit.treewalk.TreeWalk(repo)) {
                    tw.addTree(commit.getTree());
                    tw.setRecursive(true);
                    while (tw.next()) {
                        changedFiles.add(new FileStatus(tw.getPathString(), FileStatus.Type.STAGED_ADDED));
                    }
                }
            } else {
                RevCommit parent = rw.parseCommit(commit.getParent(0).getId());

                try (DiffFormatter df = new DiffFormatter(org.eclipse.jgit.util.io.DisabledOutputStream.INSTANCE)) {
                    df.setRepository(repo);
                    df.setDiffComparator(org.eclipse.jgit.diff.RawTextComparator.DEFAULT);
                    df.setDetectRenames(true);

                    List<DiffEntry> diffs = df.scan(parent.getTree(), commit.getTree());
                    for (DiffEntry diff : diffs) {
                        FileStatus.Type type = FileStatus.Type.STAGED_MODIFIED;
                        String path = diff.getNewPath();

                        switch (diff.getChangeType()) {
                            case ADD:
                                type = FileStatus.Type.STAGED_ADDED;
                                break;
                            case DELETE:
                                type = FileStatus.Type.STAGED_DELETED;
                                path = diff.getOldPath();
                                break;
                            case RENAME:
                            case COPY:
                            case MODIFY:
                                break;
                        }
                        changedFiles.add(new FileStatus(path, type));
                    }
                }
            }
        } catch (Exception e) {
            IdeLogger.Global.e("VCode", "Error getting changed files", e);
        }
        return changedFiles;
    }

    public interface CloneProgressCallback {
        void onProgress(String task, int done, int total);

        void onUpdate(int completed);

        void onTaskDone();
    }

    /**
     * Thrown when a pull results in unresolved merge conflicts.
     */
    public static class GitConflictException extends Exception {
        private final List<String> conflictingFiles;

        public GitConflictException(String message, List<String> conflictingFiles) {
            super(message);
            this.conflictingFiles = conflictingFiles;
        }

        public List<String> getConflictingFiles() {
            return conflictingFiles;
        }
    }

    /**
     * Thrown when a pull or merge cannot proceed because local uncommitted changes would be overwritten.
     */
    public static class GitCheckoutConflictException extends Exception {
        private final List<String> conflictingFiles;

        public GitCheckoutConflictException(String message, List<String> conflictingFiles) {
            super(message);
            this.conflictingFiles = conflictingFiles != null ? conflictingFiles : new ArrayList<>();
        }

        public List<String> getConflictingFiles() {
            return conflictingFiles;
        }
    }

    /**
     * Thrown when a pre-commit lifecycle listener vetos the commit operation.
     */
    public static class GitPreCommitVetoException extends Exception {
        public GitPreCommitVetoException(String message) {
            super(message);
        }
    }
}