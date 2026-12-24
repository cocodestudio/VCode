package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.DiffHunk;

import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.diff.HistogramDiff;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEditor;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Provides lossless hunk-level stage, unstage, and discard operations using JGit
 * {@link HistogramDiff}, {@link ObjectInserter}, and {@link DirCacheEditor}.
 */
final class GitHunkService {

    private static final int CONTEXT_LINES = 3;
    private static final HistogramDiff HISTOGRAM_DIFF = new HistogramDiff();
    private static final byte[] EMPTY_BYTES = new byte[0];

    private final GitRepoHandle handle;

    GitHunkService(@NonNull GitRepoHandle handle) {
        this.handle = handle;
    }

    @NonNull
    List<DiffHunk> listHunks(@NonNull String relPath, boolean staged) throws Exception {
        String normalizedPath = normalizeRelPath(relPath);
        handle.acquireRead();
        try {
            handle.checkClosed();
            Repository repo = handle.getGit().getRepository();
            byte[] baseBytes;
            byte[] targetBytes;
            if (staged) {
                baseBytes = readHeadBlobBytes(repo, normalizedPath);
                targetBytes = readIndexBlobBytes(repo, normalizedPath);
            } else {
                baseBytes = readIndexBlobBytes(repo, normalizedPath);
                targetBytes = readWorkingTreeBytes(repo, normalizedPath);
            }
            if (RawText.isBinary(baseBytes) || RawText.isBinary(targetBytes)) {
                return Collections.emptyList();
            }
            return computeHunks(new RawText(baseBytes), new RawText(targetBytes));
        } finally {
            handle.releaseRead();
        }
    }

    void stageHunk(@NonNull String relPath, int hunkIndex) throws Exception {
        String normalizedPath = normalizeRelPath(relPath);
        handle.acquireWrite();
        try {
            handle.checkClosed();
            Repository repo = handle.getGit().getRepository();
            byte[] indexBytes = readIndexBlobBytes(repo, normalizedPath);
            byte[] workTreeBytes = readWorkingTreeBytes(repo, normalizedPath);
            assertTextFile(indexBytes, workTreeBytes);

            RawText base = new RawText(indexBytes);
            RawText target = new RawText(workTreeBytes);
            List<DiffHunk> hunks = computeHunks(base, target);
            DiffHunk hunk = requireHunk(hunks, hunkIndex);
            byte[] patched = applySingleHunkForward(base, target, hunk);

            FileMode mode = resolveExistingIndexMode(repo, normalizedPath, repo.getWorkTree());
            updateIndexBlob(repo, normalizedPath, patched, mode, false);
        } finally {
            handle.releaseWrite();
        }
    }

    void unstageHunk(@NonNull String relPath, int hunkIndex) throws Exception {
        String normalizedPath = normalizeRelPath(relPath);
        handle.acquireWrite();
        try {
            handle.checkClosed();
            Repository repo = handle.getGit().getRepository();
            boolean existsInHead = hasHeadBlob(repo, normalizedPath);
            byte[] headBytes = existsInHead ? readHeadBlobBytes(repo, normalizedPath) : EMPTY_BYTES;
            byte[] indexBytes = readIndexBlobBytes(repo, normalizedPath);
            assertTextFile(headBytes, indexBytes);

            RawText head = new RawText(headBytes);
            RawText index = new RawText(indexBytes);
            List<DiffHunk> hunks = computeHunks(head, index);
            DiffHunk hunk = requireHunk(hunks, hunkIndex);
            byte[] reverted = revertSingleHunk(head, index, hunk);

            FileMode mode = resolveExistingIndexMode(repo, normalizedPath, repo.getWorkTree());
            boolean deleteIfEmpty = !existsInHead && reverted.length == 0;
            updateIndexBlob(repo, normalizedPath, reverted, mode, deleteIfEmpty);
        } finally {
            handle.releaseWrite();
        }
    }

    void discardHunk(@NonNull String relPath, int hunkIndex) throws Exception {
        String normalizedPath = normalizeRelPath(relPath);
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Repository repo = handle.getGit().getRepository();
                byte[] indexBytes = readIndexBlobBytes(repo, normalizedPath);
                byte[] workTreeBytes = readWorkingTreeBytes(repo, normalizedPath);
                assertTextFile(indexBytes, workTreeBytes);

                RawText index = new RawText(indexBytes);
                RawText working = new RawText(workTreeBytes);
                List<DiffHunk> hunks = computeHunks(index, working);
                DiffHunk hunk = requireHunk(hunks, hunkIndex);
                byte[] reverted = revertSingleHunk(index, working, hunk);

                File targetFile = resolveSafeWorkTreeFile(repo.getWorkTree(), normalizedPath);
                writeFileAtomically(targetFile, reverted);
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    static List<DiffHunk> computeHunks(@NonNull RawText base, @NonNull RawText target) {
        EditList edits = HISTOGRAM_DIFF.diff(RawTextComparator.DEFAULT, base, target);
        if (edits.isEmpty()) {
            return Collections.emptyList();
        }

        List<DiffHunk> hunks = new ArrayList<>();
        int i = 0;
        int hunkIndex = 0;
        while (i < edits.size()) {
            Edit first = edits.get(i);
            int beginA = first.getBeginA();
            int endA = first.getEndA();
            int beginB = first.getBeginB();
            int endB = first.getEndB();

            // Group edits separated by at most 2 * CONTEXT_LINES unchanged lines, matching unified diff.
            while (i + 1 < edits.size()) {
                Edit next = edits.get(i + 1);
                if (next.getBeginA() - endA <= CONTEXT_LINES * 2) {
                    endA = next.getEndA();
                    endB = next.getEndB();
                    i++;
                } else {
                    break;
                }
            }

            int ctxBeginA = Math.max(0, beginA - CONTEXT_LINES);
            int ctxEndA = Math.min(base.size(), endA + CONTEXT_LINES);
            int ctxBeginB = Math.max(0, beginB - CONTEXT_LINES);
            int ctxEndB = Math.min(target.size(), endB + CONTEXT_LINES);

            int oldCount = ctxEndA - ctxBeginA;
            int newCount = ctxEndB - ctxBeginB;
            int oldStart = oldCount == 0 ? ctxBeginA : ctxBeginA + 1;
            int newStart = newCount == 0 ? ctxBeginB : ctxBeginB + 1;
            String header = "@@ -" + oldStart + "," + oldCount + " +" + newStart + "," + newCount + " @@";

            hunks.add(new DiffHunk(hunkIndex++, oldStart, oldCount, newStart, newCount,
                    beginA, endA, beginB, endB, header));
            i++;
        }
        return hunks;
    }

    /**
     * Applies only {@code hunk}'s target range onto {@code base}, keeping exact raw bytes
     * (including CRLF/LF line endings) of every untouched line in {@code base}.
     */
    static byte[] applySingleHunkForward(@NonNull RawText base,
                                         @NonNull RawText target,
                                         @NonNull DiffHunk hunk) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(base.getRawContent().length + 64);
        writeRawLines(out, base, 0, hunk.getBeginA());
        writeRawLines(out, target, hunk.getBeginB(), hunk.getEndB());
        writeRawLines(out, base, hunk.getEndA(), base.size());
        return out.toByteArray();
    }

    /**
     * Reverts only {@code hunk} in {@code target} back to its original lines from {@code base},
     * leaving every other line in {@code target} untouched byte-for-byte.
     */
    static byte[] revertSingleHunk(@NonNull RawText base,
                                   @NonNull RawText target,
                                   @NonNull DiffHunk hunk) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(target.getRawContent().length + 64);
        writeRawLines(out, target, 0, hunk.getBeginB());
        writeRawLines(out, base, hunk.getBeginA(), hunk.getEndA());
        writeRawLines(out, target, hunk.getEndB(), target.size());
        return out.toByteArray();
    }

    private static void writeRawLines(ByteArrayOutputStream out, RawText text, int fromLine, int toLine) throws IOException {
        int clampedFrom = Math.max(0, fromLine);
        int clampedTo = Math.min(text.size(), toLine);
        byte[] raw = text.getRawContent();
        for (int line = clampedFrom; line < clampedTo; line++) {
            text.writeLine(out, line);
            // Copy exact line delimiter (\r\n or \n) from the raw buffer when present.
            ByteArrayOutputStream lineLenProbe = new ByteArrayOutputStream();
            text.writeLine(lineLenProbe, line);
            if (!text.isMissingNewlineAtEnd() || line < text.size() - 1) {
                boolean hasCr = lineLenProbe.size() > 0 && lineLenProbe.toByteArray()[lineLenProbe.size() - 1] == '\r';
                if (!hasCr && hasCrLfAtLineEnd(raw, line)) {
                    out.write('\r');
                }
                out.write('\n');
            }
        }
    }

    private static boolean hasCrLfAtLineEnd(byte[] raw, int targetLine) {
        int currentLine = 0;
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == '\n') {
                if (currentLine == targetLine) {
                    return i > 0 && raw[i - 1] == '\r';
                }
                currentLine++;
            }
        }
        return false;
    }

    private static void assertTextFile(byte[] baseBytes, byte[] targetBytes) {
        if (RawText.isBinary(baseBytes) || RawText.isBinary(targetBytes)) {
            throw new IllegalStateException("Binary files do not support hunk operations");
        }
    }

    private static DiffHunk requireHunk(List<DiffHunk> hunks, int hunkIndex) {
        if (hunkIndex < 0 || hunkIndex >= hunks.size()) {
            throw new IllegalArgumentException("Hunk index out of range: " + hunkIndex + " (count=" + hunks.size() + ")");
        }
        return hunks.get(hunkIndex);
    }

    private static void updateIndexBlob(Repository repo,
                                        String relPath,
                                        byte[] newBytes,
                                        FileMode mode,
                                        boolean deleteEntry) throws IOException {
        ObjectId newBlobId = null;
        if (!deleteEntry) {
            try (ObjectInserter inserter = repo.newObjectInserter()) {
                newBlobId = inserter.insert(Constants.OBJ_BLOB, newBytes);
                inserter.flush();
            }
        }
        DirCache dirCache = repo.lockDirCache();
        try {
            DirCacheEditor editor = dirCache.editor();
            if (deleteEntry) {
                editor.add(new DirCacheEditor.DeletePath(relPath));
            } else {
                final ObjectId blobId = newBlobId;
                editor.add(new DirCacheEditor.PathEdit(relPath) {
                    @Override
                    public void apply(DirCacheEntry ent) {
                        ent.setFileMode(mode);
                        ent.setObjectId(blobId);
                        ent.setLength(newBytes.length);
                    }
                });
            }
            editor.commit();
        } finally {
            dirCache.unlock();
        }
    }

    private static FileMode resolveExistingIndexMode(Repository repo, String relPath, @Nullable File workTree) throws IOException {
        DirCache cache = repo.readDirCache();
        DirCacheEntry entry = cache.getEntry(relPath);
        if (entry != null) {
            return entry.getFileMode();
        }
        if (workTree != null) {
            File f = new File(workTree, relPath);
            if (f.exists() && f.canExecute()) {
                return FileMode.EXECUTABLE_FILE;
            }
        }
        return FileMode.REGULAR_FILE;
    }

    private static boolean hasHeadBlob(Repository repo, String relPath) throws IOException {
        ObjectId headId = repo.resolve(Constants.HEAD);
        if (headId == null) return false;
        try (RevWalk rw = new RevWalk(repo)) {
            RevCommit commit = rw.parseCommit(headId);
            try (TreeWalk tw = TreeWalk.forPath(repo, relPath, commit.getTree())) {
                return tw != null;
            }
        }
    }

    private static byte[] readHeadBlobBytes(Repository repo, String relPath) throws IOException {
        ObjectId headId = repo.resolve(Constants.HEAD);
        if (headId == null) return EMPTY_BYTES;
        try (RevWalk rw = new RevWalk(repo)) {
            RevCommit commit = rw.parseCommit(headId);
            try (TreeWalk tw = TreeWalk.forPath(repo, relPath, commit.getTree())) {
                if (tw == null) return EMPTY_BYTES;
                ObjectLoader loader = repo.open(tw.getObjectId(0));
                return loader.getBytes();
            }
        }
    }

    private static byte[] readIndexBlobBytes(Repository repo, String relPath) throws IOException {
        DirCache cache = repo.readDirCache();
        DirCacheEntry entry = cache.getEntry(relPath);
        if (entry == null) return EMPTY_BYTES;
        ObjectLoader loader = repo.open(entry.getObjectId());
        return loader.getBytes();
    }

    private static byte[] readWorkingTreeBytes(Repository repo, String relPath) throws IOException {
        File file = resolveSafeWorkTreeFile(repo.getWorkTree(), relPath);
        if (!file.exists() || !file.isFile()) return EMPTY_BYTES;
        return Files.readAllBytes(file.toPath());
    }

    private static File resolveSafeWorkTreeFile(File workTree, String relPath) throws IOException {
        File target = new File(workTree, relPath);
        String rootCanonical = workTree.getCanonicalPath();
        String targetCanonical = target.getCanonicalPath();
        if (!targetCanonical.equals(rootCanonical) && !targetCanonical.startsWith(rootCanonical + File.separator)) {
            throw new SecurityException("Path traversal rejected: " + relPath);
        }
        return target;
    }

    private static void writeFileAtomically(File target, byte[] bytes) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File temp = File.createTempFile(".vcode_hunk_", ".tmp", parent);
        try (FileOutputStream fos = new FileOutputStream(temp)) {
            fos.write(bytes);
        }
        if (!temp.renameTo(target)) {
            try (FileOutputStream fos = new FileOutputStream(target)) {
                fos.write(bytes);
            } finally {
                temp.delete();
            }
        }
    }

    private static String normalizeRelPath(String relPath) {
        return relPath.replace('\\', '/').replaceFirst("^\\./", "").replaceFirst("^/", "");
    }
}
