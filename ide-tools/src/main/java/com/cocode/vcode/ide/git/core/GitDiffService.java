package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.GitLineChange;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.diff.HistogramDiff;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.dircache.DirCacheIterator;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.AbstractTreeIterator;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Generates bounded unified diffs for working tree, staged index, commits, and ref comparisons.
 */
final class GitDiffService {

    static final int MAX_DIFF_BYTES = 1_048_576;
    static final int MAX_GUTTER_DIFF_BYTES = 512 * 1024;
    static final String DIFF_TRUNCATED_MARKER = "\n@@ Diff truncated (exceeds 1 MB) @@\n";
    static final String BINARY_DIFF_MARKER = "Binary files differ\n";
    private static final int BINARY_SNIFF_BYTES = 8192;
    private static final HistogramDiff HISTOGRAM_DIFF = new HistogramDiff();

    static class DiffTruncatedException extends IOException {
        DiffTruncatedException() {
            super("Diff output exceeded 1 MB limit");
        }
    }

    /**
     * Bounded stream that halts diff formatting once {@code maxBytes} is reached
     * so huge bundles or binary dumps cannot exhaust mobile heap.
     */
    static class BoundedDiffOutputStream extends OutputStream {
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
                throw new GitRepository.DiffTruncatedException();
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
                throw new GitRepository.DiffTruncatedException();
            }
            if (len <= remaining) {
                buffer.write(b, off, len);
            } else {
                buffer.write(b, off, remaining);
                truncated = true;
                throw new GitRepository.DiffTruncatedException();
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
            return truncated ? text + DIFF_TRUNCATED_MARKER : text;
        }
    }

    private final GitRepoHandle handle;

    GitDiffService(@NonNull GitRepoHandle handle) {
        this.handle = handle;
    }

    /**
     * Computes sorted 0-based line change ranges comparing {@code currentContent} against HEAD.
     * Reads HEAD blob bytes briefly under {@code repoLock.readLock()} and runs HistogramDiff off-lock.
     * Returns an empty list for unborn repos, untracked files, binary blobs, or buffers above 512 KB.
     */
    @NonNull
    List<GitLineChange> computeLineChanges(@Nullable String relPath, @Nullable String currentContent) {
        if (relPath == null || relPath.isEmpty() || currentContent == null
                || currentContent.length() > MAX_GUTTER_DIFF_BYTES) {
            return Collections.emptyList();
        }
        String normalizedPath = relPath.replace('\\', '/');
        byte[] headBytes;

        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return Collections.emptyList();
            }
            Repository repository = git.getRepository();
            ObjectId headId = repository.resolve(Constants.HEAD);
            if (headId == null) {
                return Collections.emptyList();
            }
            try (RevWalk revWalk = new RevWalk(repository)) {
                RevCommit headCommit = revWalk.parseCommit(headId);
                try (TreeWalk treeWalk = TreeWalk.forPath(repository, normalizedPath, headCommit.getTree())) {
                    if (treeWalk == null) {
                        // Untracked or newly added file not in HEAD — avoid painting the whole gutter green.
                        return Collections.emptyList();
                    }
                    ObjectLoader loader = repository.open(treeWalk.getObjectId(0));
                    if (loader.getSize() > MAX_GUTTER_DIFF_BYTES) {
                        return Collections.emptyList();
                    }
                    headBytes = loader.getBytes();
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        } finally {
            handle.releaseRead();
        }

        if (RawText.isBinary(headBytes)) {
            return Collections.emptyList();
        }
        byte[] currentBytes = currentContent.getBytes(StandardCharsets.UTF_8);
        if (RawText.isBinary(currentBytes)) {
            return Collections.emptyList();
        }

        RawText headText = new RawText(headBytes);
        RawText currentText = new RawText(currentBytes);
        EditList edits = HISTOGRAM_DIFF.diff(RawTextComparator.DEFAULT, headText, currentText);
        if (edits.isEmpty()) {
            return Collections.emptyList();
        }

        int maxLine = Math.max(0, currentText.size() - 1);
        List<GitLineChange> changes = new ArrayList<>(edits.size());
        for (Edit edit : edits) {
            Edit.Type editType = edit.getType();
            if (editType == Edit.Type.EMPTY) {
                continue;
            }
            if (editType == Edit.Type.DELETE) {
                int anchor = Math.max(0, Math.min(edit.getBeginB(), maxLine));
                changes.add(new GitLineChange(anchor, anchor, GitLineChange.Type.DELETED));
            } else if (editType == Edit.Type.INSERT) {
                int start = Math.max(0, edit.getBeginB());
                int end = Math.max(start, Math.min(edit.getEndB() - 1, maxLine));
                changes.add(new GitLineChange(start, end, GitLineChange.Type.ADDED));
            } else if (editType == Edit.Type.REPLACE) {
                int start = Math.max(0, edit.getBeginB());
                int end = Math.max(start, Math.min(edit.getEndB() - 1, maxLine));
                changes.add(new GitLineChange(start, end, GitLineChange.Type.MODIFIED));
            }
        }
        return changes;
    }

    String getFileDiff(String path, boolean staged) throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return "";
            }
            BoundedDiffOutputStream out = new BoundedDiffOutputStream(MAX_DIFF_BYTES);
            try (DiffFormatter formatter = new DiffFormatter(out)) {
                formatter.setRepository(git.getRepository());
                AbstractTreeIterator oldTree;
                AbstractTreeIterator newTree;
                if (staged) {
                    oldTree = getHeadTree(git.getRepository());
                    newTree = new DirCacheIterator(git.getRepository().readDirCache());
                } else {
                    oldTree = new DirCacheIterator(git.getRepository().readDirCache());
                    newTree = new FileTreeIterator(git.getRepository());
                }
                List<DiffEntry> entries = formatter.scan(oldTree, newTree);
                formatDiffEntriesSafely(formatter, entries, path, out);
            }
            String result = out.toDiffString();
            if (isBinaryDiffOutput(result) || isWorkingTreeFileBinary(git.getRepository().getWorkTree(), path)) {
                return BINARY_DIFF_MARKER;
            }
            return result;
        } finally {
            handle.releaseRead();
        }
    }

    String getCommitFileDiff(String commitSha, String path) throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return "";
            }
            BoundedDiffOutputStream out = new BoundedDiffOutputStream(MAX_DIFF_BYTES);
            Repository repository = git.getRepository();
            ObjectId commitId = repository.resolve(commitSha);
            try (RevWalk walk = new RevWalk(repository);
                 DiffFormatter df = new DiffFormatter(out)) {
                df.setRepository(repository);
                RevCommit commit = walk.parseCommit(commitId);
                RevCommit parent = commit.getParentCount() > 0
                        ? walk.parseCommit(commit.getParent(0).getId()) : null;

                List<DiffEntry> diffs;
                if (parent != null) {
                    diffs = df.scan(parent.getTree(), commit.getTree());
                } else {
                    diffs = df.scan(new EmptyTreeIterator(),
                            new CanonicalTreeParser(null, walk.getObjectReader(), commit.getTree()));
                }
                formatDiffEntriesSafely(df, diffs, path, out);
            }
            String result = out.toDiffString();
            return isBinaryDiffOutput(result) ? BINARY_DIFF_MARKER : result;
        } finally {
            handle.releaseRead();
        }
    }

    String getDiffBetweenRefsForFile(String oldRef, String newRef, String path) throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return "";
            }
            Repository repo = git.getRepository();
            ObjectId oldId = repo.resolve(oldRef + "^{tree}");
            ObjectId newId = repo.resolve(newRef + "^{tree}");
            if (oldId == null || newId == null) {
                return "";
            }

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
            String result = out.toDiffString();
            return isBinaryDiffOutput(result) ? BINARY_DIFF_MARKER : result;
        } finally {
            handle.releaseRead();
        }
    }

    String getStashDiff(int stashIndex) throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return "";
            }
            Repository repository = git.getRepository();
            ObjectId stashId = repository.resolve("stash@{" + stashIndex + "}");
            if (stashId == null) {
                throw new IllegalArgumentException("Stash entry not found: stash@{" + stashIndex + "}");
            }
            BoundedDiffOutputStream out = new BoundedDiffOutputStream(MAX_DIFF_BYTES);
            try (RevWalk walk = new RevWalk(repository);
                 DiffFormatter df = new DiffFormatter(out)) {
                df.setRepository(repository);
                RevCommit stashCommit = walk.parseCommit(stashId);
                RevCommit parent = stashCommit.getParentCount() > 0
                        ? walk.parseCommit(stashCommit.getParent(0).getId()) : null;
                List<DiffEntry> diffs;
                if (parent != null) {
                    diffs = df.scan(parent.getTree(), stashCommit.getTree());
                } else {
                    diffs = df.scan(new EmptyTreeIterator(),
                            new CanonicalTreeParser(null, walk.getObjectReader(), stashCommit.getTree()));
                }
                for (DiffEntry entry : diffs) {
                    try {
                        df.format(entry);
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
            String result = out.toDiffString();
            return isBinaryDiffOutput(result) ? BINARY_DIFF_MARKER : result;
        } finally {
            handle.releaseRead();
        }
    }

    static boolean isBinaryDiffOutput(@NonNull String diffText) {
        if (diffText.isEmpty()) {
            return false;
        }
        return diffText.startsWith(BINARY_DIFF_MARKER.trim())
                || diffText.contains("GIT binary patch")
                || (diffText.contains("Binary files ") && diffText.contains(" differ"))
                || diffText.indexOf('\0') >= 0;
    }

    private static boolean isWorkingTreeFileBinary(File workTree, String relPath) {
        if (workTree == null || relPath == null || relPath.isEmpty()) {
            return false;
        }
        File file = new File(workTree, relPath);
        if (!file.exists() || !file.isFile()) {
            return false;
        }
        byte[] buf = new byte[BINARY_SNIFF_BYTES];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read = fis.read(buf);
            for (int i = 0; i < read; i++) {
                if (buf[i] == 0) {
                    return true;
                }
            }
        } catch (IOException ignored) {
        }
        return false;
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

    private static AbstractTreeIterator getHeadTree(@NonNull Repository repository) throws Exception {
        ObjectId head = repository.resolve("HEAD^{tree}");
        if (head == null) {
            return new CanonicalTreeParser();
        }
        CanonicalTreeParser treeParser = new CanonicalTreeParser();
        try (ObjectReader reader = repository.newObjectReader()) {
            treeParser.reset(reader, head);
        }
        return treeParser;
    }
}
