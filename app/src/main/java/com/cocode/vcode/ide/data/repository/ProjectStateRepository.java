package com.cocode.vcode.ide.data.repository;

import android.os.Looper;
import android.util.Log;

import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.model.Result;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Repository for saving and loading project session states (open tabs, cursor offsets, scroll positions, preview modes).
 * Stores session data in .vcode/state/session.json for VCode projects or in app-private storage for external directories.
 */
public class ProjectStateRepository {

    private static final String TAG = "ProjectStateRepo";
    private static final String SESSION_FILE = "session.json";
    private static final AtomicInteger PERSIST_THREAD_SEQ = new AtomicInteger(1);
    private static final ExecutorService PERSIST_EXECUTOR = createPersistExecutor();

    private static ExecutorService createPersistExecutor() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                1,
                1,
                5L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "vcode-persist-" + PERSIST_THREAD_SEQ.getAndIncrement());
                    t.setDaemon(false);
                    return t;
                }
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    /**
     * Runs a persistence task on the dedicated single-threaded FIFO queue so sequential
     * writes to the same file or {@code session.json} never race out of order.
     */
    public static void runOnPersistExecutor(Runnable task) {
        if (task != null) {
            PERSIST_EXECUTOR.execute(task);
        }
    }

    @VisibleForTesting
    public static boolean awaitPendingWritesForTest(long timeoutMs) {
        CountDownLatch latch = new CountDownLatch(1);
        PERSIST_EXECUTOR.execute(latch::countDown);
        try {
            return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Builds a detached copy of {@link ProjectState} so background serialization cannot hit
     * {@link java.util.ConcurrentModificationException} while the UI thread mutates live state.
     */
    public static ProjectState snapshotState(ProjectState source) {
        if (source == null) {
            return null;
        }
        ProjectState copy = new ProjectState(source.getProjectId());
        copy.setActiveTabIndex(source.getActiveTabIndex());
        copy.setOpenFilePaths(source.getOpenFilePaths());
        copy.setCursorPositions(source.getCursorPositions());
        copy.setSelectionEndPositions(source.getSelectionEndPositions());
        copy.setScrollXPositions(source.getScrollXPositions());
        copy.setScrollPositions(source.getScrollPositions());
        Map<String, Boolean> previews = source.getPreviewStates();
        if (previews != null) {
            for (Map.Entry<String, Boolean> entry : previews.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.setPreviewStateFor(entry.getKey(), entry.getValue());
                }
            }
        }
        Map<String, String> virtuals = source.getVirtualFiles();
        if (virtuals != null) {
            for (Map.Entry<String, String> entry : virtuals.entrySet()) {
                if (entry.getKey() != null) {
                    copy.setVirtualFile(entry.getKey(), entry.getValue());
                }
            }
        }
        return copy;
    }

    private static boolean isMainThread() {
        try {
            Looper mainLooper = Looper.getMainLooper();
            return mainLooper != null && Looper.myLooper() == mainLooper;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private final Object stateWriteLock = new Object();
    public static final String VIRTUAL_DIR = "virtual";
    public static final String API_TESTER_VIRTUAL_NAME = "vcode_api_tester.api";
    public static final String TERMINAL_VIRTUAL_NAME = "vcode_terminal.term";

    public static final String API_TESTER_FILE_NAME = "api_tester.json";
    public static final String TERMINAL_FILE_NAME = "terminal.json";

    public ProjectStateRepository() {
    }

    /**
     * Determines where dedicated virtual files should be persisted.
     * <p>
     * For VCode-owned projects the virtual files are stored in .vcode/virtual/.
     * <p>
     * For external directories or files opened via intent, the virtual files are stored
     * in app-private internal storage keyed by a hash of the directory path.
     */
    public static File getVirtualStorageDir(File projectDir, boolean isFromIntent) {
        File filesDir = StoragePaths.Global.get().filesDir();
        String absPath = projectDir.getAbsolutePath().replace('\\', '/');
        String lowerAbsPath = absPath.toLowerCase(java.util.Locale.US);
        String templatesLower = com.cocode.vcode.ide.core.template.FileTemplateManager.TEMPLATES_DIR_NAME.toLowerCase(java.util.Locale.US);

        if (projectDir.getName().equalsIgnoreCase(com.cocode.vcode.ide.core.template.FileTemplateManager.TEMPLATES_DIR_NAME)
                || projectDir.getName().equalsIgnoreCase("templates")
                || lowerAbsPath.contains("/" + templatesLower + "/")
                || lowerAbsPath.endsWith("/" + templatesLower)) {
            if (filesDir != null) {
                File bucket = new File(filesDir, "templates_virtual");
                if (!bucket.exists()) {
                    bucket.mkdirs();
                }
                return bucket;
            }
        }

        if (isFromIntent) {
            String safeKey = Integer.toHexString(absPath.hashCode());
            if (filesDir != null) {
                File bucket = new File(filesDir, "intent_virtual/" + safeKey);
                if (!bucket.exists()) {
                    bucket.mkdirs();
                }
                return bucket;
            }
            File fallback = new File(System.getProperty("java.io.tmpdir"), "vcode_intent_virtual/" + safeKey);
            if (!fallback.exists()) {
                fallback.mkdirs();
            }
            return fallback;
        }

        if (absPath.contains("/VCodeProjects/") || absPath.contains("/VCodeProjects")) {
            File virtualDir = new File(new File(projectDir, ".vcode"), VIRTUAL_DIR);
            if (!virtualDir.exists()) {
                virtualDir.mkdirs();
            }
            return virtualDir;
        }

        if (filesDir != null) {
            String safeKey = Integer.toHexString(absPath.hashCode());
            File bucket = new File(filesDir, "external_virtual/" + safeKey);
            if (!bucket.exists()) {
                bucket.mkdirs();
            }
            return bucket;
        }

        File virtualDir = new File(new File(projectDir, ".vcode"), VIRTUAL_DIR);
        if (!virtualDir.exists()) {
            virtualDir.mkdirs();
        }
        return virtualDir;
    }

    public static File getVirtualStorageDir(File projectDir) {
        return getVirtualStorageDir(projectDir, false);
    }

    /**
     * Converts a virtual file relative tab path to a dedicated filename inside .vcode/virtual/.
     */
    public static String toVirtualFileName(String relativePath) {
        if (relativePath == null || relativePath.isEmpty()) {
            return "unknown.json";
        }
        if (API_TESTER_VIRTUAL_NAME.equals(relativePath)) {
            return API_TESTER_FILE_NAME;
        }
        if (TERMINAL_VIRTUAL_NAME.equals(relativePath)) {
            return TERMINAL_FILE_NAME;
        }
        String name = relativePath.replace('\\', '/');
        int lastSlash = name.lastIndexOf('/');
        if (lastSlash >= 0) {
            name = name.substring(lastSlash + 1);
        }
        if (name.startsWith("vcode_")) {
            name = name.substring("vcode_".length());
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        return name + ".json";
    }

    /**
     * Converts a filename in .vcode/virtual/ back to the corresponding relative tab path.
     */
    public static String toRelativePath(String fileName) {
        if (fileName == null || fileName.isEmpty()) {
            return "unknown";
        }
        if (API_TESTER_FILE_NAME.equals(fileName)) {
            return API_TESTER_VIRTUAL_NAME;
        }
        if (TERMINAL_FILE_NAME.equals(fileName)) {
            return TERMINAL_VIRTUAL_NAME;
        }
        String base = fileName;
        if (base.endsWith(".json")) {
            base = base.substring(0, base.length() - ".json".length());
        }
        if (base.startsWith("terminal_")) {
            return "vcode_" + base + ".term";
        }
        if (base.startsWith("api_tester_")) {
            return "vcode_" + base + ".api";
        }
        return "vcode_" + base + ".virtual";
    }

    private static String formatContentForVirtualFile(String content) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        String trimmed = content.trim();
        if (trimmed.startsWith("{")) {
            try {
                return new JSONObject(trimmed).toString(2);
            } catch (Exception ignored) {
            }
        } else if (trimmed.startsWith("[")) {
            try {
                return new JSONArray(trimmed).toString(2);
            } catch (Exception ignored) {
            }
        }
        return content;
    }

    /**
     * Determines where session data should be persisted.
     * <p>
     * For VCode-owned projects (inside VCodeProjects/) the session file is stored in .vcode/state/.
     * <p>
     * For external directories (Downloads, Documents, etc.) or files opened via intent, the session
     * is stored in app-private internal storage keyed by a hash of the directory path.
     */
    public static File getSessionStorageDir(File projectDir, boolean isFromIntent) {
        File filesDir = StoragePaths.Global.get().filesDir();
        String absPath = projectDir.getAbsolutePath().replace('\\', '/');
        String lowerAbsPath = absPath.toLowerCase(java.util.Locale.US);
        String templatesLower = com.cocode.vcode.ide.core.template.FileTemplateManager.TEMPLATES_DIR_NAME.toLowerCase(java.util.Locale.US);

        if (projectDir.getName().equalsIgnoreCase(com.cocode.vcode.ide.core.template.FileTemplateManager.TEMPLATES_DIR_NAME)
                || projectDir.getName().equalsIgnoreCase("templates")
                || lowerAbsPath.contains("/" + templatesLower + "/")
                || lowerAbsPath.endsWith("/" + templatesLower)) {
            if (filesDir != null) {
                File bucket = new File(filesDir, "templates_session");
                if (!bucket.exists()) {
                    bucket.mkdirs();
                }
                return bucket;
            }
        }

        if (isFromIntent) {
            String safeKey = Integer.toHexString(absPath.hashCode());
            if (filesDir != null) {
                File bucket = new File(filesDir, "intent_sessions/" + safeKey);
                if (!bucket.exists()) {
                    bucket.mkdirs();
                }
                return bucket;
            }
            File fallback = new File(System.getProperty("java.io.tmpdir"), "vcode_intent_sessions/" + safeKey);
            if (!fallback.exists()) {
                fallback.mkdirs();
            }
            return fallback;
        }

        if (absPath.contains("/VCodeProjects/") || absPath.contains("/VCodeProjects")) {
            File stateDir = new File(new File(projectDir, ".vcode"), "state");
            if (!stateDir.exists()) {
                stateDir.mkdirs();
            }
            return stateDir;
        }

        if (filesDir != null) {
            String safeKey = Integer.toHexString(absPath.hashCode());
            File bucket = new File(filesDir, "external_sessions/" + safeKey);
            if (!bucket.exists()) {
                bucket.mkdirs();
            }
            return bucket;
        }

        File stateDir = new File(new File(projectDir, ".vcode"), "state");
        if (!stateDir.exists()) {
            stateDir.mkdirs();
        }
        return stateDir;
    }

    public static File getSessionStorageDir(File projectDir) {
        return getSessionStorageDir(projectDir, false);
    }

    /**
     * Asynchronously saves the project session state to disk.
     */
    public void saveState(File projectDir, ProjectState state, boolean isFromIntent) {
        MutableLiveData<Result<Boolean>> liveData = new MutableLiveData<>();
        if (projectDir == null || state == null) {
            liveData.setValue(Result.error("Invalid project directory or state"));
            return;
        }
        final ProjectState snapshot = snapshotState(state);
        runOnPersistExecutor(() -> {
            synchronized (stateWriteLock) {
                try {
                    writeStateToDisk(projectDir, snapshot, isFromIntent);
                    ExecutorProvider.getInstance().runOnMain(() -> liveData.setValue(Result.success(true)));
                } catch (Exception e) {
                    ExecutorProvider.getInstance()
                            .runOnMain(() -> liveData.setValue(Result.error("Failed to save state: " + e.getMessage())));
                }
            }
        });
    }

    public void saveState(File projectDir, ProjectState state) {
        saveState(projectDir, state, false);
    }

    /**
     * Synchronously saves the project session state on background threads.
     * If accidentally called on the Android Main Thread, delegates asynchronously to
     * {@link #saveState(File, ProjectState, boolean)} so fsync and lock contention never block UI.
     */
    public void saveStateSync(File projectDir, ProjectState state, boolean isFromIntent) {
        if (projectDir == null || state == null)
            return;
        if (isMainThread()) {
            Log.w(TAG, "saveStateSync invoked on main thread; delegating to async persistence queue");
            saveState(projectDir, state, isFromIntent);
            return;
        }
        writeStateSnapshotNow(projectDir, snapshotState(state), isFromIntent);
    }

    /**
     * Writes an already-detached {@link ProjectState} snapshot immediately on the calling
     * background thread under {@link #stateWriteLock}.
     */
    public void writeStateSnapshotNow(File projectDir, ProjectState snapshot, boolean isFromIntent) {
        if (projectDir == null || snapshot == null) {
            return;
        }
        synchronized (stateWriteLock) {
            try {
                writeStateToDisk(projectDir, snapshot, isFromIntent);
            } catch (Exception ignored) {
            }
        }
    }

    public void saveStateSync(File projectDir, ProjectState state) {
        saveStateSync(projectDir, state, false);
    }

    /**
     * Synchronously loads the project session state from disk. Returns a new empty state on failure.
     */
    public ProjectState loadStateSync(File projectDir, String projectId, boolean isFromIntent) {
        if (projectDir == null)
            return new ProjectState(projectId);
        try {
            return readStateFromDisk(projectDir, projectId, isFromIntent);
        } catch (Exception e) {
            return new ProjectState(projectId);
        }
    }

    public ProjectState loadStateSync(File projectDir, String projectId) {
        return loadStateSync(projectDir, projectId, false);
    }

    private File getSessionFile(File projectDir, boolean isFromIntent) {
        return new File(getSessionStorageDir(projectDir, isFromIntent), SESSION_FILE);
    }

    /**
     * Packages structural configuration properties into a streamlined string payload for disk updates.
     */
    private void writeStateToDisk(File projectDir, ProjectState state, boolean isFromIntent) throws Exception {
        if (!isFromIntent && !projectDir.exists())
            projectDir.mkdirs();

        JSONObject root = new JSONObject();
        root.put("projectId", state.getProjectId() != null ? state.getProjectId() : "");
        root.put("activeTabIndex", state.getActiveTabIndex());

        // Open file paths
        JSONArray pathsArray = new JSONArray();
        List<String> paths = state.getOpenFilePaths();
        if (paths != null) {
            for (String p : paths) {
                if (p != null)
                    pathsArray.put(p);
            }
        }
        root.put("openFilePaths", pathsArray);


        // Scroll positions
        JSONObject scrolls = new JSONObject();
        Map<String, Integer> scrollMap = state.getScrollPositions();
        if (scrollMap != null) {
            for (Map.Entry<String, Integer> entry : scrollMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    scrolls.put(entry.getKey(), entry.getValue());
                }
            }
        }
        root.put("scrollPositions", scrolls);

        // Horizontal scroll positions
        JSONObject scrollXs = new JSONObject();
        Map<String, Integer> scrollXMap = state.getScrollXPositions();
        if (scrollXMap != null) {
            for (Map.Entry<String, Integer> entry : scrollXMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    scrollXs.put(entry.getKey(), entry.getValue());
                }
            }
        }
        root.put("scrollXPositions", scrollXs);

        // Cursor positions
        JSONObject cursors = new JSONObject();
        Map<String, Integer> cursorMap = state.getCursorPositions();
        if (cursorMap != null) {
            for (Map.Entry<String, Integer> entry : cursorMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    cursors.put(entry.getKey(), entry.getValue());
                }
            }
        }
        root.put("cursorPositions", cursors);

        // Optional selection end positions
        JSONObject selectionEnds = new JSONObject();
        Map<String, Integer> selectionEndMap = state.getSelectionEndPositions();
        if (selectionEndMap != null) {
            for (Map.Entry<String, Integer> entry : selectionEndMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && entry.getValue() >= 0) {
                    selectionEnds.put(entry.getKey(), entry.getValue());
                }
            }
        }
        root.put("selectionEndPositions", selectionEnds);

        // Preview toggle states
        JSONObject previews = new JSONObject();
        Map<String, Boolean> previewMap = state.getPreviewStates();
        if (previewMap != null) {
            for (Map.Entry<String, Boolean> entry : previewMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    previews.put(entry.getKey(), entry.getValue());
                }
            }
        }
        root.put("previewStates", previews);

        File sessionFile = getSessionFile(projectDir, isFromIntent);
        FileUtils.writeFile(sessionFile, root.toString(2));

        // Save dedicated virtual files in .vcode/virtual/
        writeVirtualFilesToDisk(projectDir, state, isFromIntent);
    }

    private void writeVirtualFilesToDisk(File projectDir, ProjectState state, boolean isFromIntent) {
        Map<String, String> virtualMap = state.getVirtualFiles();
        if (virtualMap == null || virtualMap.isEmpty()) {
            return;
        }

        File virtualDir = getVirtualStorageDir(projectDir, isFromIntent);
        if (!virtualDir.exists()) {
            virtualDir.mkdirs();
        }

        for (Map.Entry<String, String> entry : virtualMap.entrySet()) {
            String relativePath = entry.getKey();
            String content = entry.getValue();
            if (relativePath == null) continue;

            String fileName = toVirtualFileName(relativePath);
            File targetFile = new File(virtualDir, fileName);

            String formattedContent = formatContentForVirtualFile(content);
            try {
                FileUtils.writeFile(targetFile, formattedContent);
            } catch (Exception ignored) {
            }
        }
    }

    private ProjectState readStateFromDisk(File projectDir, String projectId, boolean isFromIntent) throws Exception {
        File sessionFile = getSessionFile(projectDir, isFromIntent);
        if (!sessionFile.exists()) {
            return new ProjectState(projectId);
        }

        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(sessionFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }

        String raw = sb.toString().trim();
        if (raw.isEmpty())
            return new ProjectState(projectId);

        JSONObject root = new JSONObject(raw);

        ProjectState state = new ProjectState();
        state.setProjectId(root.optString("projectId", projectId != null ? projectId : ""));
        state.setActiveTabIndex(root.optInt("activeTabIndex", 0));

        // Restore tab layouts
        JSONArray pathsArray = root.optJSONArray("openFilePaths");
        List<String> paths = new ArrayList<>();
        if (pathsArray != null) {
            for (int i = 0; i < pathsArray.length(); i++) {
                String p = pathsArray.optString(i, null);
                if (p != null && !p.isEmpty())
                    paths.add(p);
            }
        }
        state.setOpenFilePaths(paths);


        // Restore viewport rows
        JSONObject scrolls = root.optJSONObject("scrollPositions");
        Map<String, Integer> scrollMap = new HashMap<>();
        if (scrolls != null) {
            Iterator<String> keys = scrolls.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                scrollMap.put(key, scrolls.optInt(key, 0));
            }
        }
        state.setScrollPositions(scrollMap);

        // Restore horizontal scroll offsets
        JSONObject scrollXs = root.optJSONObject("scrollXPositions");
        Map<String, Integer> scrollXMap = new HashMap<>();
        if (scrollXs != null) {
            Iterator<String> keys = scrollXs.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                scrollXMap.put(key, scrollXs.optInt(key, 0));
            }
        }
        state.setScrollXPositions(scrollXMap);

        // Restore cursor offsets
        JSONObject cursors = root.optJSONObject("cursorPositions");
        Map<String, Integer> cursorMap = new HashMap<>();
        if (cursors != null) {
            Iterator<String> keys = cursors.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                cursorMap.put(key, cursors.optInt(key, 0));
            }
        }
        state.setCursorPositions(cursorMap);

        // Restore optional selection end offsets
        JSONObject selectionEnds = root.optJSONObject("selectionEndPositions");
        Map<String, Integer> selectionEndMap = new HashMap<>();
        if (selectionEnds != null) {
            Iterator<String> keys = selectionEnds.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                int end = selectionEnds.optInt(key, -1);
                if (end >= 0) {
                    selectionEndMap.put(key, end);
                }
            }
        }
        state.setSelectionEndPositions(selectionEndMap);

        // Restore preview states
        if (root.has("previewStates")) {
            JSONObject previews = root.getJSONObject("previewStates");
            Iterator<String> keys = previews.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                state.setPreviewStateFor(k, previews.getBoolean(k));
            }
        }

        // Restore dedicated virtual files from virtual/ directory
        File virtualDir = getVirtualStorageDir(projectDir, isFromIntent);
        if (virtualDir.exists() && virtualDir.isDirectory()) {
            File[] vFiles = virtualDir.listFiles((dir, name) -> name != null && name.endsWith(".json"));
            if (vFiles != null) {
                for (File vf : vFiles) {
                    try {
                        String relPath = toRelativePath(vf.getName());
                        String content = com.cocode.vcode.ide.utils.FileUtils.readFile(vf);
                        state.setVirtualFile(relPath, content);
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        // Backward compatibility: If legacy session.json contained virtualFiles, import any entries
        // that were not already loaded from the dedicated virtual/ directory.
        if (root.has("virtualFiles")) {
            JSONObject virtuals = root.getJSONObject("virtualFiles");
            Iterator<String> keys = virtuals.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!state.getVirtualFiles().containsKey(k)) {
                    state.setVirtualFile(k, virtuals.getString(k));
                }
            }
        }

        return state;
    }
}