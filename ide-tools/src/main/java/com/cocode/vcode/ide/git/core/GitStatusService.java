package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.GitFileItem;

import org.eclipse.jgit.api.AddCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.RmCommand;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.util.io.DisabledOutputStream;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Manages working-tree status queries, index staging/unstaging, file discards,
 * and pre/post-mutation {@link GitRepository.FileDelta} tracking.
 */
final class GitStatusService {

    private final GitRepoHandle handle;

    GitStatusService(@NonNull GitRepoHandle handle) {
        this.handle = handle;
    }

    List<GitFileItem> getStagedFiles() throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) return new ArrayList<>();
            Status status = git.status().call();
            List<GitFileItem> items = new ArrayList<>();
            addFiles(items, status.getAdded(), "A", true);
            addFiles(items, status.getChanged(), "M", true);
            addFiles(items, status.getRemoved(), "D", true);
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    List<GitFileItem> getUnstagedFiles() throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) return new ArrayList<>();
            Status status = git.status().call();
            List<GitFileItem> items = new ArrayList<>();
            Set<String> conflicting = status.getConflicting();
            addFiles(items, conflicting, "U", false);
            addFilesExcluding(items, status.getModified(), conflicting, "M", false);
            addFiles(items, status.getUntracked(), "?", false);
            addFilesExcluding(items, status.getMissing(), conflicting, "D", false);
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    @Nullable
    Status getStatus() throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) return null;
            return git.status().call();
        } finally {
            handle.releaseRead();
        }
    }

    @NonNull
    Set<String> getIgnoredPaths() {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) {
                return Collections.emptySet();
            }
            Status status = git.status().call();
            return new LinkedHashSet<>(status.getIgnoredNotInIndex());
        } catch (Exception ignored) {
            return Collections.emptySet();
        } finally {
            handle.releaseRead();
        }
    }

    /**
     * Returns true when [relPath] is tracked directly in the Git index or is a directory
     * containing at least one tracked entry. Safe to call for clean unmodified files.
     */
    boolean isPathTracked(@NonNull String relPath) {
        String normalized = relPath.replace('\\', '/').trim();
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty()) {
            return false;
        }
        String dirPrefix = normalized + "/";

        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) {
                return false;
            }
            Repository repository = git.getRepository();
            DirCache cache = repository.readDirCache();
            if (cache.findEntry(normalized) >= 0) {
                return true;
            }
            int count = cache.getEntryCount();
            for (int i = 0; i < count; i++) {
                if (cache.getEntry(i).getPathString().startsWith(dirPrefix)) {
                    return true;
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        } finally {
            handle.releaseRead();
        }
    }

    void addToGitIgnore(@NonNull String relPath) throws Exception {
        String normalized = relPath.replace('\\', '/').trim();
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Path must not be empty");
        }
        if (normalized.equals("..") || normalized.startsWith("../")
                || normalized.contains("/../") || normalized.endsWith("/..")) {
            throw new SecurityException("Path traversal is not allowed in .gitignore: " + relPath);
        }

        handle.acquireWrite();
        try {
            handle.checkClosed();
            File workTree = handle.resolveWorkTree();
            if (workTree == null) {
                throw new IllegalStateException("Repository work tree is unavailable");
            }
            File gitIgnoreFile = new File(workTree, ".gitignore");
            List<String> lines = new ArrayList<>();
            boolean endsWithNewline = true;
            if (gitIgnoreFile.exists()) {
                byte[] bytes = new byte[(int) gitIgnoreFile.length()];
                int readTotal = 0;
                try (FileInputStream fis = new FileInputStream(gitIgnoreFile)) {
                    while (readTotal < bytes.length) {
                        int read = fis.read(bytes, readTotal, bytes.length - readTotal);
                        if (read < 0) break;
                        readTotal += read;
                    }
                }
                String existing = new String(bytes, 0, readTotal, StandardCharsets.UTF_8);
                endsWithNewline = existing.isEmpty() || existing.endsWith("\n");
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(gitIgnoreFile), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        lines.add(line);
                        if (line.trim().equals(normalized)) {
                            return;
                        }
                    }
                }
            }
            try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(gitIgnoreFile, true), StandardCharsets.UTF_8))) {
                if (!endsWithNewline) {
                    writer.newLine();
                }
                writer.write(normalized);
                writer.newLine();
            }
        } finally {
            handle.releaseWrite();
        }
    }

    void stageFile(String path) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            Git git = handle.getGit();
            File workTree = git.getRepository().getWorkTree();
            String relPath = toRelativePath(workTree, path);
            File file = new File(workTree, relPath);
            if (!file.exists()) {
                git.rm().addFilepattern(relPath).call();
            } else {
                git.add().addFilepattern(relPath).call();
            }
        } finally {
            handle.releaseWrite();
        }
    }

    void stageFiles(@NonNull List<String> paths) throws Exception {
        if (paths.isEmpty()) return;
        handle.acquireWrite();
        try {
            handle.checkClosed();
            Git git = handle.getGit();
            File workTree = git.getRepository().getWorkTree();
            List<String> toAdd = new ArrayList<>();
            List<String> toRemove = new ArrayList<>();
            for (String path : paths) {
                if (path == null || path.trim().isEmpty()) continue;
                String relPath = toRelativePath(workTree, path);
                File file = new File(workTree, relPath);
                if (file.exists()) {
                    toAdd.add(relPath);
                } else {
                    toRemove.add(relPath);
                }
            }
            if (!toAdd.isEmpty()) {
                AddCommand addCmd = git.add();
                for (String relPath : toAdd) {
                    addCmd.addFilepattern(relPath);
                }
                addCmd.call();
            }
            if (!toRemove.isEmpty()) {
                RmCommand rmCmd = git.rm();
                for (String relPath : toRemove) {
                    rmCmd.addFilepattern(relPath);
                }
                rmCmd.call();
            }
        } finally {
            handle.releaseWrite();
        }
    }

    void unstageFile(String path) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            Git git = handle.getGit();
            File workTree = git.getRepository().getWorkTree();
            String relPath = toRelativePath(workTree, path);
            git.reset().addPath(relPath).call();
        } finally {
            handle.releaseWrite();
        }
    }

    void stageAll() throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            Git git = handle.getGit();
            git.add().addFilepattern(".").call();
            git.add().setUpdate(true).addFilepattern(".").call();
        } finally {
            handle.releaseWrite();
        }
    }

    void unstageAll() throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().reset().call();
        } finally {
            handle.releaseWrite();
        }
    }

    void discardFile(String path) throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Git git = handle.getGit();
                String relPath = toRelativePath(workTree, path);
                Status status = git.status().call();
                if (status.getUntracked().contains(relPath)) {
                    deleteUntrackedPathSafely(workTree, relPath);
                } else {
                    git.checkout().addPath(relPath).call();
                }
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void discardAll() throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                handle.getGit().checkout().setAllPaths(true).call();
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    @NonNull
    Set<String> getWorkingTreeChangedPaths() {
        handle.acquireRead();
        try {
            Set<String> paths = new LinkedHashSet<>();
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) return paths;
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
            handle.releaseRead();
        }
    }

    @NonNull
    GitRepository.FileDelta collectChangedFilesSince(@Nullable ObjectId oldHeadId,
                                                     @Nullable Collection<String> preDirtyPaths,
                                                     @Nullable Collection<String> explicitRelPaths) {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return new GitRepository.FileDelta(Collections.emptyList(), Collections.emptyList());
            }
            Repository repository = git.getRepository();
            File workTree = handle.getRepoDir() != null ? handle.getRepoDir() : repository.getWorkTree();
            if (workTree == null) {
                return new GitRepository.FileDelta(Collections.emptyList(), Collections.emptyList());
            }

            Set<String> affectedRelPaths = new LinkedHashSet<>();
            addTrackedRelativePaths(affectedRelPaths, preDirtyPaths);
            addTrackedRelativePaths(affectedRelPaths, explicitRelPaths);
            affectedRelPaths.addAll(getWorkingTreeChangedPaths());

            ObjectId newHeadId = null;
            try {
                newHeadId = repository.resolve(Constants.HEAD);
            } catch (Exception ignored) {
            }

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
            return new GitRepository.FileDelta(dirtyFiles, deletedFiles);
        } finally {
            handle.releaseRead();
        }
    }

    @NonNull
    static String toRelativePath(@Nullable File root, @NonNull String path) {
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

    private static void addFiles(List<GitFileItem> list, Set<String> paths, String status, boolean staged) {
        addFilesExcluding(list, paths, Collections.emptySet(), status, staged);
    }

    private static void addFilesExcluding(List<GitFileItem> list,
                                          Set<String> paths,
                                          Set<String> excluded,
                                          String status,
                                          boolean staged) {
        for (String path : paths) {
            if (excluded.contains(path) || path.startsWith(".vcode/") || path.startsWith("node_modules/")) {
                continue;
            }
            list.add(new GitFileItem(path, new File(path).getName(), status, staged));
        }
    }

    private static void deleteUntrackedPathSafely(@Nullable File workTree, @NonNull String relPath) throws Exception {
        if (workTree == null) {
            throw new IllegalStateException("Repository work tree is unavailable");
        }
        String rootCanon = workTree.getCanonicalPath();
        String rootPrefix = rootCanon.endsWith(File.separator) ? rootCanon : rootCanon + File.separator;
        File target = new File(workTree, relPath);
        String targetCanon = target.getCanonicalPath();
        if (!targetCanon.startsWith(rootPrefix)) {
            throw new SecurityException("Refusing to delete path outside repository root: " + relPath);
        }
        if (target.exists() && !deleteRecursively(target)) {
            throw new IllegalStateException("Failed to remove untracked path: " + relPath);
        }
    }

    private static boolean deleteRecursively(@NonNull File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!deleteRecursively(child)) {
                        return false;
                    }
                }
            }
        }
        return file.delete();
    }

    private static AbstractTreeIterator buildCommitTreeIterator(@NonNull Repository repository,
                                                                @NonNull ObjectReader reader,
                                                                @Nullable ObjectId commitId) throws Exception {
        if (commitId == null) {
            return new EmptyTreeIterator();
        }
        try (RevWalk walk = new RevWalk(repository)) {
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
}
