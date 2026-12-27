package com.cocode.vcode.ide.data.watcher;

import android.os.Build;
import android.os.FileObserver;

import com.cocode.vcode.ide.core.events.Disposable;
import com.cocode.vcode.ide.core.platform.FileWatcherPort;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.lsp.index.IndexCatalog;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Monitors the project root directory and subdirectories for filesystem changes
 * (file creation, deletion, modification, and renames) using native {@link FileObserver}.
 * Batches and debounces events before notifying listeners to avoid UI thrashing.
 */
public class ProjectFileWatcher {

    public enum ChangeType {
        CREATED,
        MODIFIED,
        DELETED
    }

    public static final class FileChangeEvent {
        private final File file;
        private final ChangeType type;

        public FileChangeEvent(@NonNull File file, @NonNull ChangeType type) {
            this.file = file;
            this.type = type;
        }

        @NonNull
        public File getFile() {
            return file;
        }

        @NonNull
        public ChangeType getType() {
            return type;
        }
    }

    public interface Callback {
        void onFileSystemChanged();

        default void onFileSystemChanged(List<FileChangeEvent> events) {
            onFileSystemChanged();
        }

        /**
         * Fired when top-level {@code .git} metadata (HEAD, index, merge/rebase markers, or refs/heads)
         * changes outside the watcher's pause window, e.g. after a terminal {@code git} command.
         */
        default void onGitMetadataChanged() {
        }
    }

    private static final int WATCH_MASK = FileObserver.CREATE | FileObserver.DELETE
            | FileObserver.DELETE_SELF | FileObserver.MOVED_FROM | FileObserver.MOVED_TO
            | FileObserver.CLOSE_WRITE | FileObserver.MODIFY;

    private static final Set<String> IGNORED_DIR_NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            ".git", ".vcode", "node_modules", "build", ".gradle", "dist", ".idea", ".vscode", ".android"
    )));

    private static final Set<ProjectFileWatcher> ACTIVE_WATCHERS = ConcurrentHashMap.newKeySet();
    private static final Map<ProjectFileWatcher, Integer> COORDINATOR_PAUSE_COUNTS = new ConcurrentHashMap<>();
    private static final Map<String, Long> HEADLESS_PAUSE_TIMESTAMPS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> HEADLESS_PAUSE_COUNTS = new ConcurrentHashMap<>();
    private static final ProjectFileWatcher INSTANCE = new ProjectFileWatcher();

    private static final int MAX_WATCHED_DIRS = 200;
    private static final long DEBOUNCE_DELAY_MS = 250L;
    private static final long GIT_DEBOUNCE_DELAY_MS = 300L;
    private static final String DEBOUNCE_JOB_KEY = "fs-batch";
    private static final String GIT_DEBOUNCE_JOB_KEY = "git-meta";
    private static final Set<String> GIT_METADATA_NAMES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "HEAD", "index", "MERGE_HEAD", "REBASE_HEAD", "CHERRY_PICK_HEAD"
    )));

    private final File projectRoot;
    private final Callback callback;
    private final DebouncedJob<String> debouncedEvents;
    private final Map<String, FileObserver> activeObservers = new ConcurrentHashMap<>();
    private final List<FileObserver> gitMetaObservers = new CopyOnWriteArrayList<>();
    private final Map<String, FileChangeEvent> pendingChanges = new ConcurrentHashMap<>();
    private final Set<File> pausedDirtyFiles = ConcurrentHashMap.newKeySet();
    private final Set<File> pausedDeletedFiles = ConcurrentHashMap.newKeySet();
    private final Set<File> pausedNewDirs = ConcurrentHashMap.newKeySet();
    private final Runnable debounceRunnable;
    private volatile boolean isWatching = false;
    private volatile boolean isPaused = false;
    private int pauseDepth = 0;
    private volatile long pausedAtTimestampMs = 0L;

    private ProjectFileWatcher() {
        this.projectRoot = null;
        this.callback = null;
        this.debouncedEvents = null;
        this.debounceRunnable = null;
    }

    /**
     * Returns the shared watcher coordinator used by bulk workspace operations (such as
     * npm package extraction) to pause and resume event delivery across all active watchers.
     */
    @NonNull
    public static ProjectFileWatcher getInstance() {
        return INSTANCE;
    }

    public ProjectFileWatcher(@NonNull File projectRoot, @NonNull Callback callback) {
        this.projectRoot = projectRoot;
        this.callback = callback;
        this.debouncedEvents = new DebouncedJob<>(IdeScheduler.Lane.UI);
        this.debounceRunnable = () -> {
            if (isWatching && !isPaused) {
                List<FileChangeEvent> batch = new ArrayList<>(pendingChanges.values());
                pendingChanges.clear();
                callback.onFileSystemChanged(batch);
            }
        };
    }

    public static boolean isIgnoredDirectoryName(@Nullable String name) {
        return name != null && IGNORED_DIR_NAMES.contains(name);
    }

    public static boolean containsIgnoredDirectory(@Nullable File target, @Nullable File root) {
        if (target == null) return false;
        String rootPath = null;
        if (root != null) {
            try {
                rootPath = root.getCanonicalPath();
            } catch (Exception ignored) {
                rootPath = root.getAbsolutePath();
            }
        }
        File current = target;
        while (current != null) {
            if (rootPath != null) {
                String curPath;
                try {
                    curPath = current.getCanonicalPath();
                } catch (Exception ignored) {
                    curPath = current.getAbsolutePath();
                }
                if (curPath.equals(rootPath)) {
                    break;
                }
            }
            if (IGNORED_DIR_NAMES.contains(current.getName())) {
                return true;
            }
            current = current.getParentFile();
        }
        return false;
    }

    /**
     * Suspends file system event delivery and per-file index updates during bulk disk operations
     * such as {@code git checkout} or {@code npm install}.
     */
    public synchronized void pauseWatching() {
        pauseDepth++;
        if (this == INSTANCE) {
            isPaused = true;
            if (pauseDepth == 1) {
                pausedAtTimestampMs = System.currentTimeMillis();
            }
            for (ProjectFileWatcher watcher : ACTIVE_WATCHERS) {
                watcher.pauseWatching();
                COORDINATOR_PAUSE_COUNTS.merge(watcher, 1, Integer::sum);
            }
            return;
        }
        if (pauseDepth > 1 && isPaused) return;
        isPaused = true;
        pausedAtTimestampMs = System.currentTimeMillis();
        if (debouncedEvents != null) {
            debouncedEvents.cancel(DEBOUNCE_JOB_KEY);
        }
        pendingChanges.clear();
        pausedDirtyFiles.clear();
        pausedDeletedFiles.clear();
        pausedNewDirs.clear();
    }

    /**
     * Resumes file system watching after a bulk operation and triggers a single deterministic
     * {@link WorkspaceIndexService#indexFilesDelta(File, java.util.Collection, java.util.Collection)}
     * for all files modified, created, or deleted while paused.
     */
    public synchronized void resumeWatching() {
        resumeWatching(false);
    }

    /**
     * Resumes file system watching after a bulk operation and triggers delta synchronization,
     * optionally suppressing the bulk index sweep when an authoritative sync helper (e.g. Git)
     * already handles targeted delta indexing.
     */
    public synchronized void resumeWatching(boolean suppressDeltaFlush) {
        if (!isPaused && pauseDepth <= 0) return;
        if (pauseDepth > 0) {
            pauseDepth--;
        }
        if (this == INSTANCE) {
            for (Map.Entry<ProjectFileWatcher, Integer> entry : COORDINATOR_PAUSE_COUNTS.entrySet()) {
                ProjectFileWatcher watcher = entry.getKey();
                Integer count = entry.getValue();
                if (count != null && count > 0) {
                    if (count == 1) {
                        COORDINATOR_PAUSE_COUNTS.remove(watcher, 1);
                    } else {
                        COORDINATOR_PAUSE_COUNTS.put(watcher, count - 1);
                    }
                    watcher.resumeWatching(suppressDeltaFlush);
                }
            }
            if (pauseDepth == 0) {
                isPaused = false;
                pausedAtTimestampMs = 0L;
                COORDINATOR_PAUSE_COUNTS.clear();
            }
            return;
        }
        if (pauseDepth > 0) return;
        long sinceMs = pausedAtTimestampMs;
        isPaused = false;
        pausedAtTimestampMs = 0L;

        if (suppressDeltaFlush) {
            pausedDirtyFiles.clear();
            pausedDeletedFiles.clear();
            List<File> newDirs = new ArrayList<>(pausedNewDirs);
            pausedNewDirs.clear();
            if (isWatching && !newDirs.isEmpty()) {
                IdeScheduler.getInstance().runOnIo(() -> {
                    for (File dir : newDirs) {
                        if (isWatching && dir.exists() && dir.isDirectory() && !containsIgnoredDirectory(dir, projectRoot)) {
                            registerObserversRecursive(dir, 0);
                        }
                    }
                });
            }
            return;
        }

        Map<String, File> dirtyByPath = new LinkedHashMap<>();
        Map<String, File> deletedByPath = new LinkedHashMap<>();

        for (File f : pausedDirtyFiles) {
            if (f != null && f.exists() && !containsIgnoredDirectory(f, projectRoot)) {
                dirtyByPath.put(f.getAbsolutePath(), f);
            }
        }
        for (File f : pausedDeletedFiles) {
            if (f != null && !f.exists() && !containsIgnoredDirectory(f, projectRoot)) {
                deletedByPath.put(f.getAbsolutePath(), f);
            }
        }
        List<File> newDirs = new ArrayList<>(pausedNewDirs);
        pausedDirtyFiles.clear();
        pausedDeletedFiles.clear();
        pausedNewDirs.clear();

        if (isWatching && !newDirs.isEmpty()) {
            IdeScheduler.getInstance().runOnIo(() -> {
                for (File dir : newDirs) {
                    if (isWatching && dir.exists() && dir.isDirectory() && !containsIgnoredDirectory(dir, projectRoot)) {
                        registerObserversRecursive(dir, 0);
                    }
                }
            });
        }

        // Collect any files modified on disk during the paused window or removed from catalog
        collectBulkDeltaChanges(projectRoot, sinceMs, dirtyByPath, deletedByPath);

        List<File> dirtyList = new ArrayList<>(dirtyByPath.values());
        List<File> deletedList = new ArrayList<>(deletedByPath.values());

        if (!dirtyList.isEmpty() || !deletedList.isEmpty()) {
            WorkspaceIndexService.getInstance().indexFilesDelta(projectRoot, dirtyList, deletedList);
            if (callback != null) {
                List<FileChangeEvent> batch = new ArrayList<>(dirtyList.size() + deletedList.size());
                for (File d : dirtyList) {
                    batch.add(new FileChangeEvent(d, ChangeType.MODIFIED));
                }
                for (File del : deletedList) {
                    batch.add(new FileChangeEvent(del, ChangeType.DELETED));
                }
                IdeScheduler.getInstance().runOnUi(() -> callback.onFileSystemChanged(batch));
            }
        }
    }

    public boolean isPaused() {
        return isPaused;
    }

    /**
     * Pauses all active {@link ProjectFileWatcher} instances watching {@code root}.
     */
    public static void pauseWatchingForRoot(@Nullable File root) {
        if (root == null) return;
        String targetCanon = canonicalPath(root);
        boolean matched = false;
        for (ProjectFileWatcher watcher : ACTIVE_WATCHERS) {
            if (sameRoot(watcher.projectRoot, targetCanon)) {
                watcher.pauseWatching();
                matched = true;
            }
        }
        if (!matched) {
            HEADLESS_PAUSE_TIMESTAMPS.putIfAbsent(targetCanon, System.currentTimeMillis());
            HEADLESS_PAUSE_COUNTS.merge(targetCanon, 1, Integer::sum);
        }
    }

    /**
     * Resumes all active {@link ProjectFileWatcher} instances watching {@code root} and triggers
     * a single deterministic {@code indexFilesDelta}.
     */
    public static void resumeWatchingForRoot(@Nullable File root) {
        resumeWatchingForRoot(root, false);
    }

    /**
     * Resumes all active {@link ProjectFileWatcher} instances watching {@code root},
     * optionally suppressing the post-sync delta sweep when an authoritative sync engine
     * (e.g. GitWorkspaceSyncHelper) handles delta indexing directly.
     */
    public static void resumeWatchingForRoot(@Nullable File root, boolean suppressDeltaFlush) {
        if (root == null) return;
        String targetCanon = canonicalPath(root);
        boolean matched = false;
        for (ProjectFileWatcher watcher : ACTIVE_WATCHERS) {
            if (sameRoot(watcher.projectRoot, targetCanon)) {
                watcher.resumeWatching(suppressDeltaFlush);
                matched = true;
            }
        }
        Integer remaining = HEADLESS_PAUSE_COUNTS.computeIfPresent(targetCanon, (k, v) -> v > 1 ? v - 1 : null);
        if (!matched && remaining == null) {
            Long headlessSince = HEADLESS_PAUSE_TIMESTAMPS.remove(targetCanon);
            if (headlessSince != null && !suppressDeltaFlush) {
                Map<String, File> dirtyByPath = new LinkedHashMap<>();
                Map<String, File> deletedByPath = new LinkedHashMap<>();
                collectBulkDeltaChanges(root, headlessSince, dirtyByPath, deletedByPath);
                if (!dirtyByPath.isEmpty() || !deletedByPath.isEmpty()) {
                    WorkspaceIndexService.getInstance().indexFilesDelta(
                            root, new ArrayList<>(dirtyByPath.values()), new ArrayList<>(deletedByPath.values()));
                }
            }
        } else if (matched && remaining == null) {
            HEADLESS_PAUSE_TIMESTAMPS.remove(targetCanon);
        }
    }

    private static void collectBulkDeltaChanges(File root, long sinceMs,
                                                Map<String, File> dirtyByPath,
                                                Map<String, File> deletedByPath) {
        if (root == null || !root.exists() || !root.isDirectory()) return;
        long thresholdMs = sinceMs > 0 ? sinceMs - 1000L : 0L;
        scanModifiedFilesRecursive(root, root, thresholdMs, dirtyByPath, 0, new HashSet<>());

        IndexCatalog catalog = WorkspaceIndexService.getInstance().getCatalog();
        if (catalog != null) {
            for (String rel : new ArrayList<>(catalog.getTrackedFiles())) {
                File f = new File(root, rel);
                if (!f.exists() && !containsIgnoredDirectory(f, root)) {
                    deletedByPath.putIfAbsent(f.getAbsolutePath(), f);
                }
            }
        }
    }

    private static void scanModifiedFilesRecursive(File root, File dir, long thresholdMs,
                                                   Map<String, File> dirtyByPath, int depth,
                                                   Set<String> visitedCanonicals) {
        if (dir == null || !dir.exists() || !dir.isDirectory() || depth > 8) return;
        if (!dir.equals(root) && IGNORED_DIR_NAMES.contains(dir.getName())) return;
        if (isSymbolicLink(dir)) return;
        String dirCanonical = canonicalPath(dir);
        if (!visitedCanonicals.add(dirCanonical)) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (isSymbolicLink(child)) continue;
            if (child.isDirectory()) {
                if (!IGNORED_DIR_NAMES.contains(child.getName())) {
                    scanModifiedFilesRecursive(root, child, thresholdMs, dirtyByPath, depth + 1, visitedCanonicals);
                }
            } else if (child.isFile()) {
                if (child.lastModified() >= thresholdMs) {
                    dirtyByPath.putIfAbsent(child.getAbsolutePath(), child);
                }
            }
        }
    }

    private static boolean isSymbolicLink(File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String canonicalPath(File f) {
        try {
            return f.getCanonicalPath();
        } catch (Exception ignored) {
            return f.getAbsolutePath();
        }
    }

    private static boolean sameRoot(File a, String bCanon) {
        if (a == null || bCanon == null) return false;
        return canonicalPath(a).equals(bCanon);
    }

    @NonNull
    public static FileWatcherPort asPort() {
        return new FileWatcherPort() {
            @Override
            public void pauseWatching() {
                getInstance().pauseWatching();
            }

            @Override
            public void resumeWatching() {
                getInstance().resumeWatching();
            }

            @Override
            public void pauseWatchingForRoot(@Nullable File projectRoot) {
                ProjectFileWatcher.pauseWatchingForRoot(projectRoot);
            }

            @Override
            public void resumeWatchingForRoot(@Nullable File projectRoot, boolean suppressDeltaFlush) {
                ProjectFileWatcher.resumeWatchingForRoot(projectRoot, suppressDeltaFlush);
            }

            @NonNull
            @Override
            public Disposable watchFile(@NonNull File targetFile, @NonNull Runnable onChanged) {
                FileObserver observer = createSingleFileObserver(targetFile, onChanged);
                observer.startWatching();
                return observer::stopWatching;
            }
        };
    }

    @SuppressWarnings("deprecation")
    private static FileObserver createSingleFileObserver(@NonNull File targetFile, @NonNull Runnable onChanged) {
        int mask = FileObserver.CLOSE_WRITE | FileObserver.MODIFY | FileObserver.MOVED_TO | FileObserver.CREATE;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return new FileObserver(targetFile, mask) {
                @Override
                public void onEvent(int event, @Nullable String path) {
                    onChanged.run();
                }
            };
        }
        return new FileObserver(targetFile.getAbsolutePath(), mask) {
            @Override
            public void onEvent(int event, @Nullable String path) {
                onChanged.run();
            }
        };
    }

    public void startWatching() {
        if (this == INSTANCE) return;
        synchronized (INSTANCE) {
            synchronized (this) {
                if (isWatching) return;
                isWatching = true;
                ACTIVE_WATCHERS.add(this);
                if (INSTANCE.pauseDepth > 0) {
                    for (int i = 0; i < INSTANCE.pauseDepth; i++) {
                        pauseWatching();
                    }
                    COORDINATOR_PAUSE_COUNTS.merge(this, INSTANCE.pauseDepth, Integer::sum);
                }
            }
        }
        IdeScheduler.getInstance().runOnIo(() -> {
            if (isWatching) {
                registerObserversRecursive(projectRoot, 0);
                registerGitMetadataObservers();
            }
        });
    }

    private void registerGitMetadataObservers() {
        if (!isWatching || projectRoot == null) return;
        File gitDir = new File(projectRoot, ".git");
        if (!gitDir.exists() || !gitDir.isDirectory()) return;

        startGitMetaObserver(gitDir, false);
        File refsHeads = new File(gitDir, "refs/heads");
        if (refsHeads.exists() && refsHeads.isDirectory()) {
            startGitMetaObserver(refsHeads, true);
        }
    }

    @SuppressWarnings("deprecation")
    private void startGitMetaObserver(@NonNull File dir, boolean anyChild) {
        int mask = FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE | FileObserver.MODIFY;
        FileObserver observer = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                ? new FileObserver(dir, mask) {
                    @Override
                    public void onEvent(int event, @Nullable String path) {
                        handleGitMetaEvent(path, anyChild);
                    }
                }
                : new FileObserver(dir.getAbsolutePath(), mask) {
                    @Override
                    public void onEvent(int event, @Nullable String path) {
                        handleGitMetaEvent(path, anyChild);
                    }
                };
        try {
            observer.startWatching();
            gitMetaObservers.add(observer);
        } catch (Exception ignored) {
        }
    }

    private void handleGitMetaEvent(@Nullable String path, boolean anyChild) {
        if (!isWatching || isPaused || debouncedEvents == null || callback == null) return;
        if (!anyChild && (path == null || !GIT_METADATA_NAMES.contains(path))) {
            return;
        }
        debouncedEvents.schedule(GIT_DEBOUNCE_JOB_KEY, GIT_DEBOUNCE_DELAY_MS, () -> {
            if (isWatching && !isPaused) {
                callback.onGitMetadataChanged();
            }
        });
    }

    public synchronized void stopWatching() {
        if (this == INSTANCE) return;
        isWatching = false;
        isPaused = false;
        pauseDepth = 0;
        pausedAtTimestampMs = 0L;
        ACTIVE_WATCHERS.remove(this);
        COORDINATOR_PAUSE_COUNTS.remove(this);
        if (debouncedEvents != null) {
            debouncedEvents.cancel(DEBOUNCE_JOB_KEY);
            debouncedEvents.cancel(GIT_DEBOUNCE_JOB_KEY);
        }
        pendingChanges.clear();
        pausedDirtyFiles.clear();
        pausedDeletedFiles.clear();
        pausedNewDirs.clear();
        for (FileObserver observer : gitMetaObservers) {
            try {
                observer.stopWatching();
            } catch (Exception ignored) {
            }
        }
        gitMetaObservers.clear();
        for (FileObserver observer : activeObservers.values()) {
            try {
                observer.stopWatching();
            } catch (Exception ignored) {
            }
        }
        activeObservers.clear();
    }

    public boolean isWatching() {
        return isWatching;
    }

    private void registerObserversRecursive(File dir, int depth) {
        registerObserversRecursive(dir, depth, new HashSet<>());
    }

    private void registerObserversRecursive(File dir, int depth, Set<String> visitedCanonicals) {
        if (!isWatching || dir == null || !dir.exists() || !dir.isDirectory()) return;
        if (depth > 6 || activeObservers.size() >= MAX_WATCHED_DIRS) return;
        if (IGNORED_DIR_NAMES.contains(dir.getName())) return;
        if (isSymbolicLink(dir)) return;
        String dirCanonical = canonicalPath(dir);
        if (!visitedCanonicals.add(dirCanonical)) return;

        registerSingleDirectory(dir);

        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (isSymbolicLink(child)) continue;
                if (child.isDirectory() && !IGNORED_DIR_NAMES.contains(child.getName())) {
                    registerObserversRecursive(child, depth + 1, visitedCanonicals);
                }
            }
        }
    }

    private void registerSingleDirectory(File dir) {
        if (dir == null || IGNORED_DIR_NAMES.contains(dir.getName()) || containsIgnoredDirectory(dir, projectRoot)) {
            return;
        }
        String path = dir.getAbsolutePath();
        if (activeObservers.containsKey(path)) return;

        FileObserver observer = createObserver(dir, path);
        if (observer != null) {
            try {
                observer.startWatching();
                activeObservers.put(path, observer);
            } catch (Exception ignored) {
            }
        }
    }

    private FileObserver createObserver(File dir, String dirPath) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return new FileObserver(dir, WATCH_MASK) {
                @Override
                public void onEvent(int event, @Nullable String path) {
                    handleEvent(event, path, dirPath);
                }
            };
        } else {
            return new PreQFileObserver(dirPath, WATCH_MASK);
        }
    }

    @SuppressWarnings("deprecation")
    private class PreQFileObserver extends FileObserver {
        private final String observedDirPath;

        public PreQFileObserver(String path, int mask) {
            super(path, mask);
            this.observedDirPath = path;
        }

        @Override
        public void onEvent(int event, @Nullable String path) {
            handleEvent(event, path, observedDirPath);
        }
    }

    private void handleEvent(int event, @Nullable String path, String dirPath) {
        if (!isWatching) return;
        if ((event & WATCH_MASK) == 0) return;

        // Skip ignored directories based on dirPath
        if (dirPath != null) {
            for (String ignored : IGNORED_DIR_NAMES) {
                if (dirPath.endsWith(File.separator + ignored)
                        || dirPath.contains(File.separator + ignored + File.separator)
                        || dirPath.endsWith("/" + ignored)
                        || dirPath.contains("/" + ignored + "/")) {
                    return;
                }
            }
        }

        // Skip ignored directories or hidden temp files
        if (path != null) {
            for (String ignored : IGNORED_DIR_NAMES) {
                if (path.equals(ignored) || path.startsWith(ignored + File.separator) || path.startsWith(ignored + "/")) {
                    return;
                }
            }
            if (path.endsWith(".swp") || path.endsWith(".tmp") || path.startsWith(".~")) {
                return;
            }
        }

        // Handle directory deletion
        if ((event & FileObserver.DELETE_SELF) != 0) {
            FileObserver obs = activeObservers.remove(dirPath);
            if (obs != null) {
                try {
                    obs.stopWatching();
                } catch (Exception ignored) {
                }
            }
            if (dirPath != null) {
                File dirFile = new File(dirPath);
                if (isPaused) {
                    pausedDeletedFiles.add(dirFile);
                    return;
                }
                pendingChanges.put(dirFile.getAbsolutePath(), new FileChangeEvent(dirFile, ChangeType.DELETED));
                IdeScheduler.getInstance().runOnIo(() -> {
                    WorkspaceIndexService.getInstance().onDirectoryDeleted(dirFile);
                });
            }
        }

        // Handle file or subdirectory deletion / moved from
        if ((event & (FileObserver.DELETE | FileObserver.MOVED_FROM)) != 0 && path != null && dirPath != null) {
            File target = new File(dirPath, path);
            if (containsIgnoredDirectory(target, projectRoot)) return;
            String targetPath = target.getAbsolutePath();
            FileObserver obs = activeObservers.remove(targetPath);
            if (obs != null) {
                try {
                    obs.stopWatching();
                } catch (Exception ignored) {
                }
            }
            if (isPaused) {
                pausedDeletedFiles.add(target);
                return;
            }
            pendingChanges.put(targetPath, new FileChangeEvent(target, ChangeType.DELETED));
            IdeScheduler.getInstance().runOnIo(() -> {
                WorkspaceIndexService.getInstance().removeFileFromIndex(target);
            });
        }

        // Handle newly created file or subdirectory
        if ((event & (FileObserver.CREATE | FileObserver.MOVED_TO)) != 0 && path != null && dirPath != null) {
            File child = new File(dirPath, path);
            if (containsIgnoredDirectory(child, projectRoot)) return;
            if (child.isDirectory()) {
                if (!IGNORED_DIR_NAMES.contains(child.getName())) {
                    if (isPaused) {
                        pausedNewDirs.add(child);
                        return;
                    }
                    pendingChanges.put(child.getAbsolutePath(), new FileChangeEvent(child, ChangeType.CREATED));
                    IdeScheduler.getInstance().runOnIo(() -> registerObserversRecursive(child, 0));
                }
            } else {
                if (isPaused) {
                    pausedDirtyFiles.add(child);
                    return;
                }
                pendingChanges.put(child.getAbsolutePath(), new FileChangeEvent(child, ChangeType.CREATED));
            }
        }

        // Handle file modifications / close write
        if ((event & (FileObserver.CLOSE_WRITE | FileObserver.MODIFY)) != 0 && path != null && dirPath != null) {
            File target = new File(dirPath, path);
            if (containsIgnoredDirectory(target, projectRoot)) return;
            if (!target.isDirectory()) {
                if (isPaused) {
                    pausedDirtyFiles.add(target);
                    return;
                }
                FileChangeEvent existing = pendingChanges.get(target.getAbsolutePath());
                if (existing == null || existing.type != ChangeType.CREATED) {
                    pendingChanges.put(target.getAbsolutePath(), new FileChangeEvent(target, ChangeType.MODIFIED));
                }
            }
        }

        if (isPaused) return;

        // Schedule debounced notification on main thread
        if (debouncedEvents != null && debounceRunnable != null) {
            debouncedEvents.schedule(DEBOUNCE_JOB_KEY, DEBOUNCE_DELAY_MS, debounceRunnable);
        }
    }
}
