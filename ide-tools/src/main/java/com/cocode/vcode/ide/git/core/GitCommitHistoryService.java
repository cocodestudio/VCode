package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.CommitInfo;
import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.utils.DateUtils;

import org.eclipse.jgit.api.CommitCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.LogCommand;
import org.eclipse.jgit.api.errors.NoHeadException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;
import org.eclipse.jgit.treewalk.EmptyTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Handles commit creation, commit log/history queries, config metadata, and ref head lookups.
 */
final class GitCommitHistoryService {

    private final GitRepoHandle handle;

    GitCommitHistoryService(@NonNull GitRepoHandle handle) {
        this.handle = handle;
    }

    void commit(String message, @Nullable String authorName, @Nullable String authorEmail) throws Exception {
        handle.notifyPreCommit(message);
        RevCommit rev;
        handle.acquireWrite();
        try {
            handle.checkClosed();
            CommitCommand cmd = handle.getGit().commit().setMessage(message);
            if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                cmd.setAuthor(authorName, authorEmail);
                cmd.setCommitter(authorName, authorEmail);
            }
            rev = cmd.call();
        } finally {
            handle.releaseWrite();
        }
        handle.notifyPostCommit(rev != null ? rev.getName() : "", message);
    }

    void amendCommit(String message, @Nullable String authorName, @Nullable String authorEmail) throws Exception {
        handle.notifyPreCommit(message);
        RevCommit rev;
        handle.acquireWrite();
        try {
            handle.checkClosed();
            CommitCommand cmd = handle.getGit().commit().setAmend(true).setMessage(message);
            if (authorName != null && !authorName.isEmpty() && authorEmail != null && !authorEmail.isEmpty()) {
                cmd.setAuthor(authorName, authorEmail);
                cmd.setCommitter(authorName, authorEmail);
            }
            rev = cmd.call();
        } finally {
            handle.releaseWrite();
        }
        handle.notifyPostCommit(rev != null ? rev.getName() : "", message);
    }

    List<CommitItem> getCommitHistory(int limit) throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) return new ArrayList<>();
            List<CommitItem> items = new ArrayList<>();
            try {
                LogCommand logCmd = git.log();
                if (limit > 0) {
                    logCmd.setMaxCount(limit);
                }
                for (RevCommit commit : logCmd.call()) {
                    items.add(toCommitItem(commit));
                }
            } catch (NoHeadException e) {
                // Freshly initialized repositories have 0 commits.
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    @NonNull
    GitRepository.CommitPage getCommitHistoryPage(int limit, int skip) throws Exception {
        int safeLimit = Math.max(1, limit);
        int safeSkip = Math.max(0, skip);
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) {
                return new GitRepository.CommitPage(new ArrayList<>(), false);
            }
            List<CommitItem> items = new ArrayList<>(safeLimit);
            boolean hasMore = false;
            try {
                // Fetch one extra commit to detect pagination accurately without running a second log walk.
                LogCommand logCmd = git.log().setSkip(safeSkip).setMaxCount(safeLimit + 1);
                for (RevCommit commit : logCmd.call()) {
                    if (items.size() == safeLimit) {
                        hasMore = true;
                        break;
                    }
                    items.add(toCommitItem(commit));
                }
            } catch (NoHeadException e) {
                // Freshly initialized repositories have 0 commits.
            }
            return new GitRepository.CommitPage(items, hasMore);
        } finally {
            handle.releaseRead();
        }
    }

    @NonNull
    GitRepository.CommitPage getFileHistoryPage(@NonNull String relPath, int limit, int skip) throws Exception {
        String normalizedPath = relPath.replace('\\', '/').replaceFirst("^\\./", "").replaceFirst("^/", "");
        int safeLimit = Math.max(1, limit);
        int safeSkip = Math.max(0, skip);
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) {
                return new GitRepository.CommitPage(new ArrayList<>(), false);
            }
            List<CommitItem> items = new ArrayList<>(safeLimit);
            boolean hasMore = false;
            try {
                LogCommand logCmd = git.log().addPath(normalizedPath).setSkip(safeSkip).setMaxCount(safeLimit + 1);
                for (RevCommit commit : logCmd.call()) {
                    if (items.size() == safeLimit) {
                        hasMore = true;
                        break;
                    }
                    items.add(toCommitItem(commit));
                }
            } catch (NoHeadException e) {
                // Freshly initialized repositories have 0 commits.
            }
            return new GitRepository.CommitPage(items, hasMore);
        } finally {
            handle.releaseRead();
        }
    }

    private static CommitItem toCommitItem(RevCommit commit) {
        List<String> parents = new ArrayList<>(commit.getParentCount());
        for (int i = 0; i < commit.getParentCount(); i++) {
            parents.add(commit.getParent(i).getName());
        }
        return new CommitItem(
                commit.getName(),
                commit.abbreviate(7).name(),
                commit.getFullMessage(),
                commit.getAuthorIdent().getName(),
                DateUtils.formatDate(commit.getAuthorIdent().getWhen()),
                parents
        );
    }

    List<GitFileItem> getFilesInCommit(String commitSha) throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) return new ArrayList<>();
            List<GitFileItem> items = new ArrayList<>();
            Repository repository = git.getRepository();
            ObjectId commitId = repository.resolve(commitSha);

            try (RevWalk walk = new RevWalk(repository)) {
                RevCommit commit = walk.parseCommit(commitId);
                RevCommit parent = commit.getParentCount() > 0 ? walk.parseCommit(commit.getParent(0).getId()) : null;

                try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
                     DiffFormatter df = new DiffFormatter(baos)) {
                    df.setRepository(repository);
                    List<DiffEntry> diffs;
                    if (parent != null) {
                        diffs = df.scan(parent.getTree(), commit.getTree());
                    } else {
                        diffs = df.scan(new EmptyTreeIterator(),
                                new CanonicalTreeParser(null, walk.getObjectReader(), commit.getTree()));
                    }
                    for (DiffEntry diff : diffs) {
                        String path = diff.getChangeType() == DiffEntry.ChangeType.DELETE
                                ? diff.getOldPath() : diff.getNewPath();
                        String status = "M";
                        if (diff.getChangeType() == DiffEntry.ChangeType.ADD) status = "A";
                        else if (diff.getChangeType() == DiffEntry.ChangeType.DELETE) status = "D";
                        items.add(new GitFileItem(path, new File(path).getName(), status, false));
                    }
                }
            }
            return items;
        } finally {
            handle.releaseRead();
        }
    }

    List<CommitInfo> getCommitLog(int maxCount, int skip) {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null) return new ArrayList<>();
            List<CommitInfo> logs = new ArrayList<>();
            try {
                Iterable<RevCommit> commits = git.log().setMaxCount(maxCount).setSkip(skip).call();
                Repository repo = git.getRepository();
                try (RevWalk rw = new RevWalk(repo)) {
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
                        info.setChangedFiles(getChangedFilesInCommit(repo, commit, rw));
                        logs.add(info);
                    }
                }
            } catch (NoHeadException ignored) {
                // Fresh repositories without commits have no HEAD yet; treat as empty history.
            } catch (Exception e) {
                IdeLogger.Global.e("VCode", "Error getting commit log", e);
            }
            return logs;
        } finally {
            handle.releaseRead();
        }
    }

    private List<FileStatus> getChangedFilesInCommit(Repository repo, RevCommit commit, RevWalk rw) {
        List<FileStatus> changedFiles = new ArrayList<>();
        try {
            if (commit.getParentCount() == 0) {
                try (TreeWalk tw = new TreeWalk(repo)) {
                    tw.addTree(commit.getTree());
                    tw.setRecursive(true);
                    while (tw.next()) {
                        changedFiles.add(new FileStatus(tw.getPathString(), FileStatus.Type.STAGED_ADDED));
                    }
                }
            } else {
                RevCommit parent = rw.parseCommit(commit.getParent(0).getId());
                try (DiffFormatter df = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                    df.setRepository(repo);
                    df.setDiffComparator(RawTextComparator.DEFAULT);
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

    @Nullable
    ObjectId getHeadObjectId() {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) return null;
            return git.getRepository().resolve(Constants.HEAD);
        } catch (Exception ignored) {
            return null;
        } finally {
            handle.releaseRead();
        }
    }

    String getCurrentBranchName() {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (!handle.isClosed() && git != null && git.getRepository() != null) {
                return git.getRepository().getBranch();
            }
        } catch (Exception ignored) {
        } finally {
            handle.releaseRead();
        }
        return handle.getConfiguredDefaultBranch();
    }

    String getRemoteUrl() {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (!handle.isClosed() && git != null && git.getRepository() != null) {
                return git.getRepository().getConfig().getString("remote", "origin", "url");
            }
        } catch (Exception ignored) {
        } finally {
            handle.releaseRead();
        }
        return "";
    }

    void setRemoteUrl(String url) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            StoredConfig config = handle.getGit().getRepository().getConfig();
            if (url == null || url.trim().isEmpty()) {
                config.unset("remote", "origin", "url");
                config.unset("remote", "origin", "fetch");
            } else {
                config.setString("remote", "origin", "url", url.trim());
                config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*");
            }
            config.save();
        } finally {
            handle.releaseWrite();
        }
    }

    void ensureUserConfig(String name, String email) throws Exception {
        handle.acquireWrite();
        try {
            Git git = handle.getGit();
            if (!handle.isClosed() && git != null && git.getRepository() != null
                    && name != null && !name.trim().isEmpty()
                    && email != null && !email.trim().isEmpty()) {
                StoredConfig config = git.getRepository().getConfig();
                boolean changed = false;
                if (!name.trim().equals(config.getString("user", null, "name"))) {
                    config.setString("user", null, "name", name.trim());
                    changed = true;
                }
                if (!email.trim().equals(config.getString("user", null, "email"))) {
                    config.setString("user", null, "email", email.trim());
                    changed = true;
                }
                if (changed) {
                    config.save();
                }
            }
        } finally {
            handle.releaseWrite();
        }
    }

    void ensureOriginConfigured(String remoteUrl) throws Exception {
        Git git = handle.getGit();
        if (remoteUrl == null || remoteUrl.trim().isEmpty() || git == null || git.getRepository() == null) {
            return;
        }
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
}
