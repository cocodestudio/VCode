package com.cocode.vcode.ide.ui.editor.helper;

import android.util.Log;

import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.utils.ExecutorProvider;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Helper for managing Git operations and status indicators within the editor activity.
 */
public class EditorGitHelper {

    private static final AtomicBoolean STATUS_IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicBoolean STATUS_PENDING_RERUN = new AtomicBoolean(false);
    private static final AtomicLong STATUS_REQUEST_SEQ = new AtomicLong(0L);

    public static void refreshGitStatuses(File projectRoot, MutableLiveData<Map<String, FileStatus.Type>> gitStatusesLiveData) {
        if (projectRoot == null) return;

        final long seq = STATUS_REQUEST_SEQ.incrementAndGet();
        File gitDir = new File(projectRoot, ".git");
        if (!gitDir.exists()) {
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (STATUS_REQUEST_SEQ.get() == seq) {
                    gitStatusesLiveData.setValue(new HashMap<>());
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

                    ExecutorProvider.getInstance().runOnMain(() -> {
                        if (STATUS_REQUEST_SEQ.get() == seq) {
                            gitStatusesLiveData.setValue(freshMap);
                        }
                    });
                }
            } catch (Exception e) {
                Log.e("VCode", "Error in refreshGitStatuses", e);
            } finally {
                STATUS_IN_FLIGHT.set(false);
                if (STATUS_PENDING_RERUN.getAndSet(false)) {
                    refreshGitStatuses(projectRoot, gitStatusesLiveData);
                }
            }
        });
    }

    private static void putAllWithAncestors(Map<String, FileStatus.Type> map,
                                            Iterable<String> paths,
                                            FileStatus.Type status) {
        if (paths == null) return;
        for (String path : paths) {
            if (path == null || path.isEmpty() || path.startsWith("node_modules/") || path.startsWith(".vcode/")) continue;
            map.put(path, status);
            // Propagate status up to ancestor directory paths so collapsed folders reflect dirty state.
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
