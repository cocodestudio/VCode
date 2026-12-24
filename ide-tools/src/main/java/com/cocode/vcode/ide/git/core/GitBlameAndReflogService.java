package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.git.model.BlameLine;
import com.cocode.vcode.ide.git.model.BlameResult;
import com.cocode.vcode.ide.git.model.ReflogItem;

import org.eclipse.jgit.api.BlameCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.ReflogEntry;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Provides bounded Git blame attribution and HEAD reflog inspection.
 */
final class GitBlameAndReflogService {

    static final long MAX_BLAME_BYTES = 1_048_576L;
    static final int MAX_BLAME_LINES = 20_000;

    private final GitRepoHandle handle;

    GitBlameAndReflogService(@NonNull GitRepoHandle handle) {
        this.handle = handle;
    }

    @NonNull
    BlameResult getFileBlame(@NonNull String relPath) throws Exception {
        String normalizedPath = relPath.replace('\\', '/').replaceFirst("^\\./", "").replaceFirst("^/", "");
        handle.acquireRead();
        try {
            handle.checkClosed();
            Git git = handle.getGit();
            Repository repo = git.getRepository();
            File workTree = repo.getWorkTree();
            File file = new File(workTree, normalizedPath);
            if (file.exists() && file.isFile()) {
                if (file.length() > MAX_BLAME_BYTES) {
                    return new BlameResult(Collections.emptyList(), true, false);
                }
                byte[] sample = readUpTo(file, 8192);
                if (RawText.isBinary(sample)) {
                    return new BlameResult(Collections.emptyList(), false, true);
                }
            }

            BlameCommand cmd = git.blame()
                    .setFilePath(normalizedPath)
                    .setFollowFileRenames(true);
            org.eclipse.jgit.blame.BlameResult result = cmd.call();
            if (result == null || result.getResultContents() == null) {
                return new BlameResult(Collections.emptyList(), false, false);
            }

            RawText contents = result.getResultContents();
            int totalLines = contents.size();
            boolean truncated = totalLines > MAX_BLAME_LINES;
            int lineCount = Math.min(totalLines, MAX_BLAME_LINES);

            List<BlameLine> lines = new ArrayList<>(lineCount);
            for (int i = 0; i < lineCount; i++) {
                RevCommit commit = result.getSourceCommit(i);
                String sha = commit != null ? commit.getName() : "";
                String shortSha = sha.length() >= 7 ? sha.substring(0, 7) : sha;
                PersonIdent author = result.getSourceAuthor(i);
                String authorName = author != null ? author.getName() : (commit == null ? "Not Committed Yet" : "");
                long ts = author != null && author.getWhen() != null ? author.getWhen().getTime() : 0L;
                String text = contents.getString(i);
                lines.add(new BlameLine(i + 1, sha, shortSha, authorName, ts, text));
            }
            return new BlameResult(lines, truncated, false);
        } finally {
            handle.releaseRead();
        }
    }

    @NonNull
    List<ReflogItem> getReflog(int limit) throws Exception {
        int safeLimit = Math.max(1, limit);
        handle.acquireRead();
        try {
            handle.checkClosed();
            Git git = handle.getGit();
            if (git == null || git.getRepository() == null) {
                return Collections.emptyList();
            }
            Collection<ReflogEntry> entries;
            try {
                entries = git.reflog().call();
            } catch (Exception ignored) {
                return Collections.emptyList();
            }
            if (entries == null || entries.isEmpty()) {
                return Collections.emptyList();
            }
            List<ReflogItem> items = new ArrayList<>(Math.min(entries.size(), safeLimit));
            int index = 0;
            for (ReflogEntry entry : entries) {
                if (items.size() >= safeLimit) break;
                ObjectId oldId = entry.getOldId();
                ObjectId newId = entry.getNewId();
                String oldSha = oldId != null ? oldId.getName() : "";
                String newSha = newId != null ? newId.getName() : "";
                String shortSha = newSha.length() >= 7 ? newSha.substring(0, 7) : newSha;
                PersonIdent who = entry.getWho();
                String authorName = who != null ? who.getName() : "";
                long ts = who != null && who.getWhen() != null ? who.getWhen().getTime() : 0L;
                String comment = entry.getComment() != null ? entry.getComment() : "";
                items.add(new ReflogItem(index++, oldSha, newSha, shortSha, comment, authorName, ts));
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    private static byte[] readUpTo(File file, int maxBytes) {
        byte[] buffer = new byte[maxBytes];
        try (FileInputStream fis = new FileInputStream(file)) {
            int read = fis.read(buffer);
            if (read <= 0) return new byte[0];
            if (read == maxBytes) return buffer;
            byte[] sample = new byte[read];
            System.arraycopy(buffer, 0, sample, 0, read);
            return sample;
        } catch (Exception ignored) {
            return new byte[0];
        }
    }
}
