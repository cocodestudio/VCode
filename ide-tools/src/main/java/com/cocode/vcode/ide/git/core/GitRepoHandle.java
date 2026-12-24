package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.events.GitEvent;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.events.ProjectEvent;
import com.cocode.vcode.ide.core.platform.FileWatcherPort;
import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.data.npm.sync.PackageJsonSync;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.InitCommand;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Owns JGit handle lifecycle, read/write lock ordering, file-watcher suppression,
 * and post-lock listener dispatch for a single repository instance.
 */
final class GitRepoHandle {

    static final String DEFAULT_BRANCH = "main";
    private static final String DEFAULT_GITIGNORE =
            "node_modules/\n.DS_Store\n*.log\ndist/\nbuild/\n.env\n.env.local\n*.class\n*.jar\n.vcode/";

    private final ReentrantReadWriteLock repoLock = new ReentrantReadWriteLock();
    private final ReentrantLock networkLock = new ReentrantLock();
    private final List<GitEventListener> eventListeners = new CopyOnWriteArrayList<>();

    private Git git;
    private String configuredDefaultBranch = DEFAULT_BRANCH;
    private File repoDir;
    private volatile boolean closed = false;

    void acquireRead() {
        repoLock.readLock().lock();
    }

    void releaseRead() {
        repoLock.readLock().unlock();
    }

    void acquireWrite() {
        repoLock.writeLock().lock();
    }

    void releaseWrite() {
        repoLock.writeLock().unlock();
    }

    void acquireNetwork() {
        networkLock.lock();
    }

    void releaseNetwork() {
        networkLock.unlock();
    }

    @Nullable
    Git getGit() {
        return git;
    }

    @Nullable
    File getRepoDir() {
        return repoDir;
    }

    void setRepoDir(@Nullable File repoDir) {
        this.repoDir = repoDir;
    }

    @NonNull
    String getConfiguredDefaultBranch() {
        return configuredDefaultBranch;
    }

    void setConfiguredDefaultBranch(@Nullable String branchName) {
        if (branchName != null && !branchName.trim().isEmpty()) {
            this.configuredDefaultBranch = branchName.trim();
        }
    }

    boolean isClosed() {
        return closed;
    }

    void checkClosed() {
        if (closed || git == null || git.getRepository() == null) {
            throw new IllegalStateException("Git repository is closed");
        }
    }

    @Nullable
    File resolveWorkTree() {
        if (repoDir != null) {
            return repoDir;
        }
        return git != null && git.getRepository() != null ? git.getRepository().getWorkTree() : null;
    }

    void pauseWatcher(@Nullable File workTree) {
        FileWatcherPort.Global.get().pauseWatchingForRoot(workTree);
    }

    void resumeWatcherSuppressingFlush(@Nullable File workTree) {
        FileWatcherPort.Global.get().resumeWatchingForRoot(workTree, true);
    }

    void openRepository(File projectDir) throws Exception {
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
                    try (FileWriter fw = new FileWriter(gitignore)) {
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

    boolean isGitRepo() {
        return repoDir != null && new File(repoDir, ".git").exists();
    }

    GitOperationResult init(String defaultBranch) {
        repoLock.writeLock().lock();
        try {
            InitCommand initCommand = Git.init().setDirectory(repoDir);
            if (defaultBranch != null && !defaultBranch.trim().isEmpty()) {
                initCommand.setInitialBranch(defaultBranch.trim());
            }
            git = initCommand.call();
            File gitignore = new File(repoDir, ".gitignore");
            if (!gitignore.exists()) {
                try (FileWriter fw = new FileWriter(gitignore)) {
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

    GitOperationResult open() {
        repoLock.writeLock().lock();
        try {
            git = Git.open(repoDir);
            closed = false;
            return GitOperationResult.success("Repository opened");
        } catch (IOException e) {
            return GitOperationResult.error("Not a git repository: " + e.getMessage());
        } finally {
            repoLock.writeLock().unlock();
        }
    }

    void close() {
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

    void addEventListener(@NonNull GitEventListener listener) {
        if (!eventListeners.contains(listener)) {
            eventListeners.add(listener);
        }
    }

    void removeEventListener(@NonNull GitEventListener listener) {
        eventListeners.remove(listener);
    }

    @NonNull
    List<GitEventListener> getEventListeners() {
        return Collections.unmodifiableList(eventListeners);
    }

    // All listener notifications must run strictly outside repoLock.writeLock() so
    // callbacks reading repository status never deadlock against the mutating thread.
    void notifyPreCommit(String message) throws Exception {
        ensureNoWriteLockHeld();
        File root = resolveWorkTree();
        if (root == null) return;
        String commitMsg = message != null ? message : "";
        for (GitEventListener l : eventListeners) {
            try {
                if (!l.shouldAllowCommit(root, commitMsg)) {
                    throw new GitRepository.GitPreCommitVetoException(
                            "Commit rejected by pre-commit listener: " + l.getClass().getSimpleName());
                }
            } catch (GitRepository.GitPreCommitVetoException e) {
                throw e;
            } catch (Exception e) {
                throw new GitRepository.GitPreCommitVetoException(
                        "Pre-commit check failed in " + l.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        for (GitEventListener l : eventListeners) {
            try {
                l.onPreCommit(root, commitMsg);
            } catch (Exception ignored) {
            }
        }
        IdeEventBus.getInstance().publish(new GitEvent.GitPreCommitEvent(root, commitMsg));
    }

    void notifyPostCommit(String commitId, String message) {
        ensureNoWriteLockHeld();
        File root = resolveWorkTree();
        if (root == null) return;
        String id = commitId != null ? commitId : "";
        String msg = message != null ? message : "";
        for (GitEventListener l : eventListeners) {
            try {
                l.onPostCommit(root, id, msg);
            } catch (Exception ignored) {
            }
        }
        IdeEventBus.getInstance().publish(new GitEvent.GitPostCommitEvent(root, id, msg));
    }

    void notifyPrePull() {
        ensureNoWriteLockHeld();
        File root = resolveWorkTree();
        if (root == null) return;
        for (GitEventListener l : eventListeners) {
            try {
                l.onPrePull(root);
            } catch (Exception ignored) {
            }
        }
        IdeEventBus.getInstance().publish(new GitEvent.GitPrePullEvent(root));
    }

    void notifyPostPull(boolean successful, List<String> updatedFiles) {
        ensureNoWriteLockHeld();
        File root = resolveWorkTree();
        if (root == null) return;
        List<String> files = updatedFiles != null ? updatedFiles : Collections.emptyList();
        for (GitEventListener l : eventListeners) {
            try {
                l.onPostPull(root, successful, files);
            } catch (Exception ignored) {
            }
        }
        IdeEventBus.getInstance().publish(new GitEvent.GitPostPullEvent(root, successful, files));
        if (successful && new File(root, PackageJsonSync.PACKAGE_JSON).exists()) {
            IdeEventBus.getInstance().publish(new ProjectEvent.DependencyChangedEvent(
                    root, PackageJsonSync.PACKAGE_JSON, ProjectEvent.DependencyChangedEvent.Action.UPDATED));
        }
    }

    void notifyPostCheckout(String branch) {
        ensureNoWriteLockHeld();
        File root = resolveWorkTree();
        if (root == null) return;
        String targetBranch = branch != null ? branch : "";
        for (GitEventListener l : eventListeners) {
            try {
                l.onPostCheckout(root, targetBranch);
            } catch (Exception ignored) {
            }
        }
        IdeEventBus.getInstance().publish(new GitEvent.GitPostCheckoutEvent(root, targetBranch));
        if (new File(root, PackageJsonSync.PACKAGE_JSON).exists()) {
            IdeEventBus.getInstance().publish(new ProjectEvent.DependencyChangedEvent(
                    root, PackageJsonSync.PACKAGE_JSON, ProjectEvent.DependencyChangedEvent.Action.UPDATED));
        }
    }

    private void ensureNoWriteLockHeld() {
        if (repoLock.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException("GitEventListener dispatch attempted while holding repoLock.writeLock()");
        }
    }

    private void ensureInternalFilesIgnored(File gitDir) {
        try {
            File infoDir = new File(gitDir, "info");
            if (!infoDir.exists()) {
                infoDir.mkdirs();
            }

            File excludeFile = new File(infoDir, "exclude");
            StringBuilder content = new StringBuilder();
            if (excludeFile.exists()) {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(excludeFile), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        content.append(line).append("\n");
                    }
                }
            }

            if (!content.toString().contains(".vcode/")) {
                content.append(".vcode/\n");
                try (BufferedWriter writer = new BufferedWriter(
                        new OutputStreamWriter(new FileOutputStream(excludeFile), StandardCharsets.UTF_8))) {
                    writer.write(content.toString());
                }
            }
        } catch (Exception e) {
            IdeLogger.Global.e("VCode", "Error in ensureInternalFilesIgnored", e);
        }
    }
}
