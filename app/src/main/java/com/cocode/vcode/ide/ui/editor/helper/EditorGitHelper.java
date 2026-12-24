package com.cocode.vcode.ide.ui.editor.helper;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.utils.ExecutorProvider;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.lib.BranchTrackingStatus;
import org.eclipse.jgit.lib.Repository;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Helper for computing Git file statuses, ignored paths, and compact branch summary off the main thread.
 */
public class EditorGitHelper {

    public static final class GitRepoSummary {
        public final boolean isGitRepo;
        @NonNull
        public final String branchName;
        public final int aheadCount;
        public final int behindCount;
        public final boolean hasConflicts;

        public GitRepoSummary(boolean isGitRepo,
                              @NonNull String branchName,
                              int aheadCount,
                              int behindCount,
                              boolean hasConflicts) {
            this.isGitRepo = isGitRepo;
            this.branchName = branchName;
            this.aheadCount = aheadCount;
            this.behindCount = behindCount;
            this.hasConflicts = hasConflicts;
        }

        public static final GitRepoSummary NONE = new GitRepoSummary(false, "", 0, 0, false);
    }

    private static final AtomicBoolean STATUS_IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicBoolean STATUS_PENDING_RERUN = new AtomicBoolean(false);
    private static final AtomicLong STATUS_REQUEST_SEQ = new AtomicLong(0L);

    public static void refreshGitStatuses(File projectRoot,
                                          MutableLiveData<Map<String, FileStatus.Type>> gitStatusesLiveData) {
        refreshGitStatuses(projectRoot, gitStatusesLiveData, null, null);
    }

    public static void refreshGitStatuses(@Nullable File projectRoot,
                                          @NonNull MutableLiveData<Map<String, FileStatus.Type>> gitStatusesLiveData,
                                          @Nullable MutableLiveData<Set<String>> ignoredPathsLiveData,
                                          @Nullable MutableLiveData<GitRepoSummary> repoSummaryLiveData) {
        if (projectRoot == null) return;

        final long seq = STATUS_REQUEST_SEQ.incrementAndGet();
        File gitDir = new File(projectRoot, ".git");
        if (!gitDir.exists()) {
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (STATUS_REQUEST_SEQ.get() == seq) {
                    gitStatusesLiveData.setValue(new HashMap<>());
                    if (ignoredPathsLiveData != null) {
                        ignoredPathsLiveData.setValue(Collections.emptySet());
                    }
                    if (repoSummaryLiveData != null) {
                        repoSummaryLiveData.setValue(GitRepoSummary.NONE);
                    }
                }
            });
            return;
        }

        if (!STATUS_IN_FLIGHT.compareAndSet(false, true)) {
            STATUS_PENDING_RERUN.set(true);
            return;
        }

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                try (Git git = Git.open(projectRoot)) {
                    Status workspaceStatus = git.status().call();
                    Map<String, FileStatus.Type> freshMap = new HashMap<>();

                    putAllWithAncestors(freshMap, workspaceStatus.getAdded(), FileStatus.Type.STAGED_ADDED);
                    putAllWithAncestors(freshMap, workspaceStatus.getChanged(), FileStatus.Type.STAGED_MODIFIED);
                    putAllWithAncestors(freshMap, workspaceStatus.getRemoved(), FileStatus.Type.STAGED_DELETED);
                    putAllWithAncestors(freshMap, workspaceStatus.getModified(), FileStatus.Type.UNSTAGED_MODIFIED);
                    putAllWithAncestors(freshMap, workspaceStatus.getMissing(), FileStatus.Type.UNSTAGED_DELETED);
                    putAllWithAncestors(freshMap, workspaceStatus.getUntracked(), FileStatus.Type.UNTRACKED);
                    putAllWithAncestors(freshMap, workspaceStatus.getConflicting(), FileStatus.Type.CONFLICTED);

                    Set<String> ignored = new LinkedHashSet<>(workspaceStatus.getIgnoredNotInIndex());

                    GitRepoSummary summary = GitRepoSummary.NONE;
                    if (repoSummaryLiveData != null) {
                        Repository repo = git.getRepository();
                        String branch = "";
                        int ahead = 0;
                        int behind = 0;
                        try {
                            branch = repo.getBranch();
                            BranchTrackingStatus tracking = BranchTrackingStatus.of(repo, branch);
                            if (tracking != null) {
                                ahead = tracking.getAheadCount();
                                behind = tracking.getBehindCount();
                            }
                        } catch (Exception ignoredEx) {
                        }
                        boolean hasConflicts = !workspaceStatus.getConflicting().isEmpty();
                        summary = new GitRepoSummary(true, branch != null ? branch : "", ahead, behind, hasConflicts);
                    }

                    final GitRepoSummary finalSummary = summary;
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        if (STATUS_REQUEST_SEQ.get() == seq) {
                            gitStatusesLiveData.setValue(freshMap);
                            if (ignoredPathsLiveData != null) {
                                ignoredPathsLiveData.setValue(ignored);
                            }
                            if (repoSummaryLiveData != null) {
                                repoSummaryLiveData.setValue(finalSummary);
                            }
                        }
                    });
                }
            } catch (Exception e) {
                Log.e("VCode", "Error in refreshGitStatuses", e);
            } finally {
                STATUS_IN_FLIGHT.set(false);
                if (STATUS_PENDING_RERUN.getAndSet(false)) {
                    refreshGitStatuses(projectRoot, gitStatusesLiveData, ignoredPathsLiveData, repoSummaryLiveData);
                }
            }
        });
    }

    private static void putAllWithAncestors(Map<String, FileStatus.Type> map,
                                            Iterable<String> paths,
                                            FileStatus.Type status) {
        if (paths == null) return;
        for (String path : paths) {
            if (path == null || path.isEmpty() || path.startsWith("node_modules/") || path.startsWith(".vcode/")) {
                continue;
            }
            map.put(path, status);
            int slash = path.lastIndexOf('/');
            while (slash > 0) {
                String dirPath = path.substring(0, slash);
                FileStatus.Type existing = map.get(dirPath);
                if (existing == null || statusPriority(status) > statusPriority(existing)) {
                    map.put(dirPath, status);
                }
                slash = dirPath.lastIndexOf('/');
            }
        }
    }

    private static int statusPriority(FileStatus.Type type) {
        switch (type) {
            case CONFLICTED: return 6;
            case UNSTAGED_MODIFIED: return 5;
            case UNSTAGED_DELETED: return 4;
            case STAGED_MODIFIED: return 3;
            case STAGED_ADDED: return 2;
            case STAGED_DELETED: return 2;
            case UNTRACKED: return 1;
            default: return 0;
        }
    }
}
