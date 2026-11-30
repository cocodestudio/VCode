package com.cocode.vcode.ide.core.event;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Decoupled event bus for notifying open editors and workspace components
 * about external file and repository modifications (e.g. Git pull, merge, revert,
 * checkout, reset, stash, or external file sync).
 */
public class WorkspaceEventManager {

    public interface WorkspaceChangeListener {
        void onWorkspaceFilesChanged(File projectRoot);
    }

    /**
     * Richer listener that receives force-reload canonical paths (including dirty tabs whose
     * on-disk content was replaced by conflict resolution or reset) and whether a targeted delta
     * index pass has already been scheduled.
     */
    public interface WorkspaceSyncListener {
        void onWorkspaceSynced(
                @Nullable File projectRoot,
                @NonNull Set<String> forceReloadCanonicalPaths,
                boolean alreadyDeltaIndexed
        );
    }

    private static volatile WorkspaceEventManager instance = new WorkspaceEventManager();

    private final List<WorkspaceChangeListener> listeners = new CopyOnWriteArrayList<>();
    private final List<WorkspaceSyncListener> syncListeners = new CopyOnWriteArrayList<>();

    public WorkspaceEventManager() {
    }

    public static WorkspaceEventManager getInstance() {
        WorkspaceEventManager current = instance;
        if (current == null) {
            synchronized (WorkspaceEventManager.class) {
                current = instance;
                if (current == null) {
                    current = new WorkspaceEventManager();
                    instance = current;
                }
            }
        }
        return current;
    }

    public static void installInstance(@NonNull WorkspaceEventManager custom) {
        instance = Objects.requireNonNull(custom, "custom");
    }

    public static void resetForTest() {
        instance = new WorkspaceEventManager();
    }

    public void addListener(WorkspaceChangeListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeListener(WorkspaceChangeListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    public void addSyncListener(WorkspaceSyncListener listener) {
        if (listener != null && !syncListeners.contains(listener)) {
            syncListeners.add(listener);
        }
    }

    public void removeSyncListener(WorkspaceSyncListener listener) {
        if (listener != null) {
            syncListeners.remove(listener);
        }
    }

    /**
     * Broadcasts a workspace file change event across the application.
     *
     * @param projectRoot The root directory of the affected workspace/repository.
     */
    public void notifyWorkspaceFilesChanged(File projectRoot) {
        notifyWorkspaceSync(projectRoot, Collections.emptySet(), false);
    }

    /**
     * Broadcasts a targeted workspace sync event after a Git or bulk disk mutation.
     *
     * @param projectRoot          The root directory of the affected workspace/repository.
     * @param forceReloadPaths     File paths whose open editor tabs should reload from disk even if dirty.
     * @param alreadyDeltaIndexed  True when targeted delta indexing has already been triggered for the change set.
     */
    public void notifyWorkspaceSync(@Nullable File projectRoot,
                                    @Nullable Collection<String> forceReloadPaths,
                                    boolean alreadyDeltaIndexed) {
        Set<String> canonicalPaths = normalizePathSet(forceReloadPaths);
        for (WorkspaceSyncListener syncListener : syncListeners) {
            try {
                syncListener.onWorkspaceSynced(projectRoot, canonicalPaths, alreadyDeltaIndexed);
            } catch (Throwable ignored) {
            }
        }
        for (WorkspaceChangeListener listener : listeners) {
            try {
                listener.onWorkspaceFilesChanged(projectRoot);
            } catch (Throwable ignored) {
            }
        }
    }

    @NonNull
    private static Set<String> normalizePathSet(@Nullable Collection<String> rawPaths) {
        if (rawPaths == null || rawPaths.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new HashSet<>();
        for (String raw : rawPaths) {
            if (raw == null || raw.isEmpty()) continue;
            result.add(raw);
            String normalized = UriNormalizer.normalize(raw);
            if (normalized != null && !normalized.isEmpty()) {
                result.add(normalized);
                if (!UriNormalizer.isContentUri(normalized)) {
                    File f = new File(normalized);
                    result.add(f.getAbsolutePath());
                    try {
                        result.add(f.getCanonicalPath());
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return Collections.unmodifiableSet(result);
    }
}
