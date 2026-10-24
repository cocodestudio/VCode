package com.cocode.vcode.ide.core.vfs;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.VCodeApplication;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default implementation of {@link IVirtualFileSystem}.
 * Routes file reads through active {@link DocumentStore} memory buffers when available,
 * supports Android Storage Access Framework content URIs, and maintains an in-memory directory cache.
 */
public class DefaultVirtualFileSystem implements IVirtualFileSystem {

    private static final int MAX_CACHE_ENTRIES = 10_000;
    private static volatile DefaultVirtualFileSystem sInstance;

    private final Map<String, List<VirtualFile>> directoryCache = new ConcurrentHashMap<>();
    private final Map<String, List<VirtualFile>> allDirectoryCache = new ConcurrentHashMap<>();

    private DefaultVirtualFileSystem() {
    }

    @NonNull
    public static DefaultVirtualFileSystem getInstance() {
        if (sInstance == null) {
            synchronized (DefaultVirtualFileSystem.class) {
                if (sInstance == null) {
                    sInstance = new DefaultVirtualFileSystem();
                }
            }
        }
        return sInstance;
    }

    @Nullable
    @Override
    public VirtualFile findFile(@Nullable String path) {
        if (path == null || path.isEmpty()) return null;
        if (path.startsWith("content://")) {
            Uri uri = null;
            try {
                uri = Uri.parse(path);
            } catch (Throwable ignored) {
            }
            if (uri != null) {
                return findFileByUri(uri);
            }
            return VirtualFile.fromUriString(path, null, false, 0L, System.currentTimeMillis());
        }
        String cleanPath = path.startsWith("file://") ? path.substring(7) : path;
        File file = new File(cleanPath);
        return VirtualFile.fromFile(file);
    }

    @Nullable
    @Override
    public VirtualFile findFileByUri(@Nullable Uri uri) {
        if (uri == null) return null;
        String scheme = null;
        try {
            scheme = uri.getScheme();
        } catch (Throwable ignored) {
        }
        if ("content".equalsIgnoreCase(scheme)) {
            Context ctx = null;
            try {
                ctx = VCodeApplication.getInstance();
            } catch (Throwable ignored) {
            }
            String displayName = null;
            long size = 0L;
            long mtime = System.currentTimeMillis();

            if (ctx != null) {
                ContentResolver resolver = ctx.getContentResolver();
                try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (nameIdx != -1) {
                            displayName = cursor.getString(nameIdx);
                        }
                        int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                        if (sizeIdx != -1) {
                            size = cursor.getLong(sizeIdx);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return VirtualFile.fromUri(uri, displayName, false, size, mtime);
        }

        String path = null;
        try {
            path = uri.getPath();
        } catch (Throwable ignored) {
        }
        if (path != null) {
            return VirtualFile.fromFile(new File(path));
        }
        String seg = null;
        try {
            seg = uri.getLastPathSegment();
        } catch (Throwable ignored) {
        }
        return VirtualFile.fromUri(uri, seg, false, 0L, 0L);
    }

    @Nullable
    @Override
    public VirtualFile findFileByUri(@Nullable String uriString) {
        if (uriString == null || uriString.isEmpty()) return null;
        Uri uri = null;
        try {
            uri = Uri.parse(uriString);
        } catch (Throwable ignored) {
        }
        if (uri != null) {
            return findFileByUri(uri);
        }
        if (uriString.startsWith("content://")) {
            return VirtualFile.fromUriString(uriString, null, false, 0L, System.currentTimeMillis());
        }
        return findFile(uriString);
    }

    @NonNull
    @Override
    public List<VirtualFile> listFiles(@Nullable VirtualFile dir) {
        return listFiles(dir, false);
    }

    @NonNull
    @Override
    public List<VirtualFile> listFiles(@Nullable VirtualFile dir, boolean includeHidden) {
        if (dir == null || !dir.isDirectory()) return Collections.emptyList();

        Map<String, List<VirtualFile>> targetCache = includeHidden ? allDirectoryCache : directoryCache;
        List<VirtualFile> cached = targetCache.get(dir.getPath());
        if (cached != null) {
            return cached;
        }

        File javaDir = dir.toJavaFile();
        if (javaDir != null && javaDir.exists() && javaDir.isDirectory()) {
            File[] diskFiles = javaDir.listFiles();
            if (diskFiles != null) {
                List<VirtualFile> list = new ArrayList<>(diskFiles.length);
                for (File f : diskFiles) {
                    String name = f.getName();
                    if (!includeHidden && name.startsWith(".")) {
                        continue;
                    }
                    if (includeHidden && (name.equals(".") || name.equals("..") || name.equalsIgnoreCase(".git"))) {
                        continue;
                    }
                    list.add(VirtualFile.fromFile(f));
                }
                List<VirtualFile> safeList = Collections.unmodifiableList(list);
                if (targetCache.size() < MAX_CACHE_ENTRIES) {
                    targetCache.put(dir.getPath(), safeList);
                }
                return safeList;
            }
        }
        return Collections.emptyList();
    }

    private TextSnapshot getActiveBufferSnapshot(@NonNull VirtualFile file) {
        DocumentStore docStore = DocumentStore.getInstance();
        String path = file.getPath();
        if (docStore.isDocumentOpen(path)) {
            return docStore.getSnapshot(path);
        }
        Uri uri = file.getUri();
        if (uri != null && docStore.isDocumentOpen(uri.toString())) {
            return docStore.getSnapshot(uri.toString());
        }
        if (path.startsWith("file://")) {
            String sub = path.substring(7);
            if (docStore.isDocumentOpen(sub)) {
                return docStore.getSnapshot(sub);
            }
        } else {
            String norm = path.replace('\\', '/');
            String fileUri1 = "file://" + (norm.startsWith("/") ? "" : "/") + norm;
            if (docStore.isDocumentOpen(fileUri1)) {
                return docStore.getSnapshot(fileUri1);
            }
            String fileUri2 = "file://" + path;
            if (docStore.isDocumentOpen(fileUri2)) {
                return docStore.getSnapshot(fileUri2);
            }
        }
        return null;
    }

    @NonNull
    @Override
    public CharSequence readText(@NonNull VirtualFile file) {
        // 1. Check MemoryBufferOverlay: return live buffer if file is active in DocumentStore
        TextSnapshot snapshot = getActiveBufferSnapshot(file);
        if (snapshot != null) {
            return snapshot.getText();
        }

        // 2. Read physical filesystem file
        File diskFile = file.toJavaFile();
        if (diskFile != null && diskFile.exists() && diskFile.isFile()) {
            try {
                long len = diskFile.length();
                int capacity = (len > 0 && len <= 16 * 1024 * 1024) ? (int) len : 16;
                StringBuilder sb = new StringBuilder(capacity);
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(diskFile), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
                    sb.deleteCharAt(sb.length() - 1);
                }
                return sb;
            } catch (IOException e) {
                return "";
            }
        }

        // 3. Read SAF content URI if applicable
        Uri uri = file.getUri();
        if (uri != null && "content".equalsIgnoreCase(uri.getScheme())) {
            Context ctx = null;
            try {
                ctx = VCodeApplication.getInstance();
            } catch (Throwable ignored) {
            }
            if (ctx != null) {
                try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                     BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                    if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
                        sb.deleteCharAt(sb.length() - 1);
                    }
                    return sb;
                } catch (Throwable ignored) {
                }
            }
        }

        return "";
    }

    @NonNull
    @Override
    public byte[] readBytes(@NonNull VirtualFile file) {
        TextSnapshot snapshot = getActiveBufferSnapshot(file);
        if (snapshot != null) {
            return snapshot.getText().toString().getBytes(StandardCharsets.UTF_8);
        }

        File diskFile = file.toJavaFile();
        if (diskFile != null && diskFile.exists() && diskFile.isFile()) {
            try (InputStream in = new FileInputStream(diskFile);
                 ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(diskFile.length(), 1024 * 1024))) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            } catch (IOException e) {
                return new byte[0];
            }
        }

        Uri uri = file.getUri();
        if (uri != null && "content".equalsIgnoreCase(uri.getScheme())) {
            Context ctx = null;
            try {
                ctx = VCodeApplication.getInstance();
            } catch (Throwable ignored) {
            }
            if (ctx != null) {
                try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                } catch (Throwable ignored) {
                }
            }
        }

        return new byte[0];
    }

    @Override
    public boolean exists(@Nullable VirtualFile file) {
        if (file == null) return false;
        if (getActiveBufferSnapshot(file) != null) return true;
        File diskFile = file.toJavaFile();
        return diskFile != null && diskFile.exists();
    }

    @Override
    public long getModificationTime(@NonNull VirtualFile file) {
        TextSnapshot snapshot = getActiveBufferSnapshot(file);
        if (snapshot != null) {
            return Math.max(file.lastModified(), snapshot.getVersion() * 1000L);
        }
        File diskFile = file.toJavaFile();
        return diskFile != null ? diskFile.lastModified() : file.lastModified();
    }

    @Override
    public long getSize(@NonNull VirtualFile file) {
        TextSnapshot snapshot = getActiveBufferSnapshot(file);
        if (snapshot != null) {
            return snapshot.getText().length();
        }
        File diskFile = file.toJavaFile();
        return diskFile != null ? diskFile.length() : file.length();
    }

    @Override
    public void invalidate(@Nullable VirtualFile file) {
        if (file == null) return;
        VirtualFile parent = file.getParent();
        if (parent != null) {
            invalidateDirectory(parent);
        }
    }

    @Override
    public void invalidateDirectory(@Nullable VirtualFile dir) {
        if (dir != null) {
            directoryCache.remove(dir.getPath());
            allDirectoryCache.remove(dir.getPath());
        }
    }

    @NonNull
    public List<File> listCachedFiles(@Nullable File dir) {
        return listCachedFiles(dir, false);
    }

    @NonNull
    public List<File> listCachedFiles(@Nullable File dir, boolean includeHidden) {
        if (dir == null || !dir.isDirectory()) return Collections.emptyList();
        List<VirtualFile> vFiles = listFiles(VirtualFile.fromFile(dir), includeHidden);
        List<File> files = new ArrayList<>(vFiles.size());
        for (VirtualFile vf : vFiles) {
            File jf = vf.toJavaFile();
            if (jf != null) {
                files.add(jf);
            }
        }
        return files;
    }

    public void invalidateDirectory(@Nullable File dir) {
        if (dir != null) {
            invalidateDirectory(VirtualFile.fromFile(dir));
        }
    }

    @Override
    public void clearCache() {
        directoryCache.clear();
        allDirectoryCache.clear();
    }
}
