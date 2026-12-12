package com.cocode.vcode.ide.data.repository;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.template.FileTemplateManager;
import com.cocode.vcode.ide.utils.ExecutorProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe in-memory and disk-backed metadata cache for the Projects screen.
 * Stores per-project file counts, top file extensions, and daily Git commit counts,
 * invalidated by directory/meta timestamps and Git ref/log stamps.
 */
public final class ProjectMetadataCache {

    private static final String CACHE_FILE_NAME = "vcode_project_metadata_cache.json";
    private static final int MAX_EXTENSION_SCAN_DEPTH = 5;
    private static final int MAX_CACHED_EXTENSIONS = 24;

    private static volatile ProjectMetadataCache instance;

    public static final class Entry {
        public final String projectPath;
        public final long dirLastModified;
        public final long metaLastModified;
        public final int fileCount;
        public final List<String> topExtensions;
        public final String gitHeadStamp;
        public final String commitsTodayDateKey;
        public final int commitsTodayCount;

        public Entry(@NonNull String projectPath,
                     long dirLastModified,
                     long metaLastModified,
                     int fileCount,
                     @Nullable List<String> topExtensions,
                     @Nullable String gitHeadStamp,
                     @Nullable String commitsTodayDateKey,
                     int commitsTodayCount) {
            this.projectPath = projectPath;
            this.dirLastModified = dirLastModified;
            this.metaLastModified = metaLastModified;
            this.fileCount = fileCount;
            this.topExtensions = topExtensions != null
                    ? Collections.unmodifiableList(new ArrayList<>(topExtensions))
                    : Collections.emptyList();
            this.gitHeadStamp = gitHeadStamp != null ? gitHeadStamp : "";
            this.commitsTodayDateKey = commitsTodayDateKey != null ? commitsTodayDateKey : "";
            this.commitsTodayCount = commitsTodayCount;
        }
    }

    public static final class ScanStats {
        public final int fileCount;
        public final List<String> topExtensions;

        public ScanStats(int fileCount, @NonNull List<String> topExtensions) {
            this.fileCount = fileCount;
            this.topExtensions = topExtensions;
        }
    }

    private final File cacheFile;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private final Object ioLock = new Object();
    private volatile boolean loaded = false;
    private volatile boolean dirty = false;

    private ProjectMetadataCache(@NonNull Context context) {
        Context app = context.getApplicationContext();
        File cacheDir = (app != null ? app : context).getCacheDir();
        this.cacheFile = new File(cacheDir != null ? cacheDir : new File(System.getProperty("java.io.tmpdir", ".")), CACHE_FILE_NAME);
    }

    @NonNull
    public static ProjectMetadataCache getInstance(@NonNull Context context) {
        ProjectMetadataCache current = instance;
        if (current == null) {
            synchronized (ProjectMetadataCache.class) {
                current = instance;
                if (current == null) {
                    current = new ProjectMetadataCache(context);
                    instance = current;
                }
            }
        }
        return current;
    }

    public void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (ioLock) {
            if (loaded) {
                return;
            }
            loadFromDiskLocked();
            loaded = true;
        }
    }

    @Nullable
    public Entry get(@Nullable String projectPath) {
        if (projectPath == null || projectPath.isEmpty()) {
            return null;
        }
        ensureLoaded();
        return entries.get(projectPath);
    }

    public void put(@NonNull Entry entry) {
        ensureLoaded();
        entries.put(entry.projectPath, entry);
        dirty = true;
    }

    public void invalidate(@Nullable String projectPath) {
        if (projectPath == null || projectPath.isEmpty()) {
            return;
        }
        ensureLoaded();
        if (entries.remove(projectPath) != null) {
            dirty = true;
        }
    }

    public void invalidateAll() {
        ensureLoaded();
        if (!entries.isEmpty()) {
            entries.clear();
            dirty = true;
        }
    }

    public void persistIfDirtyAsync() {
        if (!dirty) {
            return;
        }
        ExecutorProvider.getInstance().runOnIo(this::persistSync);
    }

    public void persistSync() {
        if (!dirty) {
            return;
        }
        synchronized (ioLock) {
            if (!dirty) {
                return;
            }
            try {
                JSONObject root = new JSONObject();
                JSONObject items = new JSONObject();
                for (Map.Entry<String, Entry> e : entries.entrySet()) {
                    Entry val = e.getValue();
                    JSONObject obj = new JSONObject();
                    obj.put("dirLastModified", val.dirLastModified);
                    obj.put("metaLastModified", val.metaLastModified);
                    obj.put("fileCount", val.fileCount);
                    JSONArray exts = new JSONArray();
                    for (String ext : val.topExtensions) {
                        exts.put(ext);
                    }
                    obj.put("topExtensions", exts);
                    obj.put("gitHeadStamp", val.gitHeadStamp);
                    obj.put("commitsTodayDateKey", val.commitsTodayDateKey);
                    obj.put("commitsTodayCount", val.commitsTodayCount);
                    items.put(e.getKey(), obj);
                }
                root.put("version", 1);
                root.put("entries", items);

                File parent = cacheFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                try (OutputStreamWriter writer = new OutputStreamWriter(
                        new FileOutputStream(cacheFile, false), StandardCharsets.UTF_8)) {
                    writer.write(root.toString());
                }
                dirty = false;
            } catch (Exception ignored) {
            }
        }
    }

    private void loadFromDiskLocked() {
        if (!cacheFile.isFile() || cacheFile.length() <= 0L) {
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(cacheFile), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }
            JSONObject root = new JSONObject(sb.toString());
            if (root.optInt("version", 0) != 1) {
                return;
            }
            JSONObject items = root.optJSONObject("entries");
            if (items == null) {
                return;
            }
            JSONArray keys = items.names();
            if (keys == null) {
                return;
            }
            for (int i = 0; i < keys.length(); i++) {
                String path = keys.optString(i, "");
                if (path.isEmpty()) continue;
                JSONObject obj = items.optJSONObject(path);
                if (obj == null) continue;
                JSONArray extArr = obj.optJSONArray("topExtensions");
                List<String> exts = new ArrayList<>();
                if (extArr != null) {
                    for (int j = 0; j < extArr.length(); j++) {
                        String ext = extArr.optString(j, "");
                        if (!ext.isEmpty()) {
                            exts.add(ext);
                        }
                    }
                }
                entries.put(path, new Entry(
                        path,
                        obj.optLong("dirLastModified", 0L),
                        obj.optLong("metaLastModified", 0L),
                        obj.optInt("fileCount", 0),
                        exts,
                        obj.optString("gitHeadStamp", ""),
                        obj.optString("commitsTodayDateKey", ""),
                        obj.optInt("commitsTodayCount", -1)
                ));
            }
        } catch (Exception ignored) {
            entries.clear();
        }
    }

    /**
     * Performs a single-pass recursive scan to compute both total file count and unique extensions.
     */
    @NonNull
    public static ScanStats scanProjectStats(@Nullable File projectDir) {
        if (projectDir == null || !projectDir.isDirectory()) {
            return new ScanStats(0, Collections.emptyList());
        }
        Set<String> extensions = new LinkedHashSet<>();
        int count = scanRecursive(projectDir, extensions, 0);
        return new ScanStats(count, new ArrayList<>(extensions));
    }

    private static int scanRecursive(@NonNull File dir, @NonNull Set<String> exts, int depth) {
        File[] files = dir.listFiles();
        if (files == null) {
            return 0;
        }
        int count = 0;
        for (File f : files) {
            String name = f.getName();
            if (isIgnoredEntry(name)) {
                continue;
            }
            if (f.isDirectory()) {
                count += scanRecursive(f, exts, depth + 1);
            } else if (f.isFile()) {
                count++;
                if (depth <= MAX_EXTENSION_SCAN_DEPTH && exts.size() < MAX_CACHED_EXTENSIONS) {
                    int dot = name.lastIndexOf('.');
                    if (dot > 0 && dot < name.length() - 1) {
                        exts.add(name.substring(dot + 1).toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
        return count;
    }

    private static boolean isIgnoredEntry(@NonNull String name) {
        return name.equals(".git")
                || name.equals(".gitignore")
                || name.equals(".nomedia")
                || name.equals(".vcode")
                || name.equals(".idea")
                || name.equals("node_modules")
                || name.equals("build")
                || name.equals("dist")
                || name.equals("out")
                || name.equals("vendor")
                || name.equals(".next")
                || name.equals(".nuxt")
                || name.equalsIgnoreCase(FileTemplateManager.TEMPLATES_DIR_NAME);
    }

    /**
     * Builds a lightweight timestamp/length fingerprint of a Git repository's HEAD, active branch
     * ref, and reflog without opening JGit. Returns empty string if {@code .git} does not exist.
     */
    @NonNull
    public static String computeGitHeadStamp(@Nullable File projectDir) {
        if (projectDir == null) {
            return "";
        }
        File gitDir = new File(projectDir, ".git");
        if (!gitDir.isDirectory()) {
            return "";
        }
        File headFile = new File(gitDir, "HEAD");
        File logsHead = new File(gitDir, "logs/HEAD");
        StringBuilder stamp = new StringBuilder();
        appendFileStamp(stamp, headFile);
        appendFileStamp(stamp, logsHead);

        if (headFile.isFile() && headFile.length() > 0 && headFile.length() <= 256) {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(new FileInputStream(headFile), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                if (line != null && line.startsWith("ref:")) {
                    String refRel = line.substring(4).trim();
                    if (!refRel.isEmpty()) {
                        appendFileStamp(stamp, new File(gitDir, refRel));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return stamp.toString();
    }

    private static void appendFileStamp(@NonNull StringBuilder sb, @NonNull File f) {
        if (sb.length() > 0) {
            sb.append('|');
        }
        if (f.isFile()) {
            sb.append(f.lastModified()).append(':').append(f.length());
        } else {
            sb.append('0');
        }
    }

    @NonNull
    public static String todayDateKey() {
        Calendar cal = Calendar.getInstance();
        return String.format(Locale.US, "%04d-%02d-%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH));
    }
}
