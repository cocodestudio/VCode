package com.cocode.vcode.ide.core.vfs;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.VCodeApplication;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.utils.FileUtils;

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
 * Canonicalizes every path and URI lookup through {@link UriNormalizer#normalize(String)},
 * serves live dirty buffers from {@link DocumentStore}, supports SAF {@code content://} URIs,
 * and keeps directory caches coherent across file mutations.
 */
public class DefaultVirtualFileSystem implements IVirtualFileSystem {

    private static final int MAX_CACHE_ENTRIES = 10_000;
    private static volatile DefaultVirtualFileSystem sInstance;

    private final Map<String, List<VirtualFile>> directoryCache = new ConcurrentHashMap<>();
    private final Map<String, List<VirtualFile>> allDirectoryCache = new ConcurrentHashMap<>();
    private volatile Context appContext;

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

    /**
     * Binds an application-scoped {@link Context} for SAF {@code content://} operations
     * when callers interact with VFS before or outside {@link VCodeApplication}.
     */
    public void setApplicationContext(@Nullable Context context) {
        if (context == null) {
            this.appContext = null;
            return;
        }
        Context application = context.getApplicationContext();
        this.appContext = application != null ? application : context;
    }

    @Nullable
    private Context getSafeApplicationContext() {
        Context ctx = appContext;
        if (ctx != null) {
            return ctx;
        }
        try {
            return VCodeApplication.getInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static String normalizeKey(@Nullable String pathOrUri) {
        return UriNormalizer.normalize(pathOrUri);
    }

    @Nullable
    private static String normalizeKey(@Nullable VirtualFile file) {
        if (file == null) {
            return null;
        }
        String rawPath = file.getPath();
        if (UriNormalizer.isContentUri(rawPath)) {
            return UriNormalizer.normalize(rawPath);
        }
        Uri uri = file.getUri();
        if (uri != null) {
            try {
                String uriStr = uri.toString();
                if (UriNormalizer.isContentUri(uriStr)) {
                    return UriNormalizer.normalize(uriStr);
                }
                if (rawPath == null || rawPath.isEmpty()) {
                    return UriNormalizer.normalize(uriStr);
                }
            } catch (Throwable ignored) {
            }
        }
        return UriNormalizer.normalize(rawPath);
    }

    private static boolean isContentTarget(@Nullable VirtualFile file, @Nullable String normalizedKey) {
        if (UriNormalizer.isContentUri(normalizedKey)) {
            return true;
        }
        if (file != null && file.getUri() != null) {
            try {
                return "content".equalsIgnoreCase(file.getUri().getScheme());
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    @Nullable
    private static Uri resolveContentUri(@Nullable VirtualFile file, @Nullable String normalizedKey) {
        if (file != null && file.getUri() != null) {
            return file.getUri();
        }
        if (UriNormalizer.isContentUri(normalizedKey)) {
            try {
                return Uri.parse(normalizedKey);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    @Nullable
    private static File resolveLocalFile(@Nullable VirtualFile file, @Nullable String normalizedKey) {
        if (normalizedKey != null && !normalizedKey.isEmpty() && !UriNormalizer.isContentUri(normalizedKey)) {
            return new File(normalizedKey);
        }
        return file != null ? file.toJavaFile() : null;
    }

    @Nullable
    private static String resolveParentKey(@Nullable String normalizedKey, @Nullable VirtualFile file) {
        if (normalizedKey == null || normalizedKey.isEmpty() || UriNormalizer.isContentUri(normalizedKey)) {
            return null;
        }
        File parent = new File(normalizedKey).getParentFile();
        if (parent == null && file != null) {
            File javaFile = file.toJavaFile();
            if (javaFile != null) {
                parent = javaFile.getParentFile();
            }
        }
        return parent != null ? UriNormalizer.normalize(parent.getPath()) : null;
    }

    @Nullable
    @Override
    public VirtualFile findFile(@Nullable String path) {
        if (path == null || path.isEmpty()) return null;
        String normalized = normalizeKey(path);
        if (normalized == null || normalized.isEmpty()) return null;

        if (UriNormalizer.isContentUri(normalized)) {
            Uri uri = null;
            try {
                uri = Uri.parse(normalized);
            } catch (Throwable ignored) {
            }
            if (uri != null) {
                return findFileByUri(uri);
            }
            return VirtualFile.fromUriString(normalized, null, false, 0L, System.currentTimeMillis());
        }

        return VirtualFile.fromFile(new File(normalized));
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
            Context ctx = getSafeApplicationContext();
            String displayName = null;
            long size = 0L;
            boolean isDirectory = false;
            long mtime = System.currentTimeMillis();

            if (ctx != null) {
                ContentResolver resolver = ctx.getContentResolver();
                try (Cursor cursor = resolver != null ? resolver.query(uri, null, null, null, null) : null) {
                    if (cursor != null && cursor.moveToFirst()) {
                        int nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (nameIdx != -1 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx);
                        }
                        int sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE);
                        if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx);
                        }
                        int mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                        if (mimeIdx != -1 && !cursor.isNull(mimeIdx)) {
                            isDirectory = DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(mimeIdx));
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return VirtualFile.fromUri(uri, displayName, isDirectory, size, mtime);
        }

        String normalized = normalizeKey(uri.toString());
        if (normalized != null && !normalized.isEmpty() && !UriNormalizer.isContentUri(normalized)) {
            return VirtualFile.fromFile(new File(normalized));
        }

        String path = null;
        try {
            path = uri.getPath();
        } catch (Throwable ignored) {
        }
        if (path != null) {
            String pathNormalized = normalizeKey(path);
            return VirtualFile.fromFile(new File(pathNormalized != null ? pathNormalized : path));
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
        String normalized = normalizeKey(uriString);
        if (normalized == null || normalized.isEmpty()) return null;

        if (UriNormalizer.isContentUri(normalized)) {
            Uri uri = null;
            try {
                uri = Uri.parse(normalized);
            } catch (Throwable ignored) {
            }
            if (uri != null) {
                return findFileByUri(uri);
            }
            return VirtualFile.fromUriString(normalized, null, false, 0L, System.currentTimeMillis());
        }
        return findFile(normalized);
    }

    @NonNull
    @Override
    public List<VirtualFile> listFiles(@Nullable VirtualFile dir) {
        return listFiles(dir, false);
    }

    @NonNull
    @Override
    public List<VirtualFile> listFiles(@Nullable VirtualFile dir, boolean includeHidden) {
        if (dir == null) return Collections.emptyList();

        String dirKey = normalizeKey(dir);
        if (dirKey == null || dirKey.isEmpty()) return Collections.emptyList();

        File javaDir = resolveLocalFile(dir, dirKey);
        if (!dir.isDirectory() && (javaDir == null || !javaDir.isDirectory())) {
            return Collections.emptyList();
        }

        Map<String, List<VirtualFile>> targetCache = includeHidden ? allDirectoryCache : directoryCache;
        List<VirtualFile> cached = targetCache.get(dirKey);
        if (cached != null) {
            return cached;
        }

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
                    targetCache.put(dirKey, safeList);
                }
                return safeList;
            }
        }
        return Collections.emptyList();
    }

    @NonNull
    @Override
    public List<VirtualFile> list(@Nullable VirtualFile dir) {
        return listFiles(dir, false);
    }

    @NonNull
    @Override
    public List<VirtualFile> list(@Nullable VirtualFile dir, boolean includeHidden) {
        return listFiles(dir, includeHidden);
    }

    @NonNull
    @Override
    public List<VirtualFile> list(@Nullable String dirPathOrUri) {
        String normalized = normalizeKey(dirPathOrUri);
        if (normalized == null || normalized.isEmpty()) {
            return Collections.emptyList();
        }
        return listFiles(findFile(normalized), false);
    }

    @Nullable
    private TextSnapshot getActiveBufferSnapshot(@NonNull VirtualFile file, @Nullable String normalizedKey) {
        DocumentStore docStore = DocumentStore.getInstance();
        if (normalizedKey != null && docStore.isDocumentOpen(normalizedKey)) {
            return docStore.getSnapshot(normalizedKey);
        }
        String rawPath = file.getPath();
        String fallbackKey = rawPath != null ? UriNormalizer.normalize(rawPath) : null;
        if (fallbackKey != null && !fallbackKey.equals(normalizedKey) && docStore.isDocumentOpen(fallbackKey)) {
            return docStore.getSnapshot(fallbackKey);
        }
        Uri uri = file.getUri();
        if (uri != null) {
            String uriKey = UriNormalizer.normalize(uri.toString());
            if (uriKey != null && !uriKey.equals(normalizedKey) && docStore.isDocumentOpen(uriKey)) {
                return docStore.getSnapshot(uriKey);
            }
        }
        return null;
    }

    @NonNull
    @Override
    public CharSequence readText(@NonNull VirtualFile file) {
        if (file == null) return "";
        String key = normalizeKey(file);

        // 1. Check MemoryBufferOverlay: return live buffer if file is active in DocumentStore
        TextSnapshot snapshot = getActiveBufferSnapshot(file, key);
        if (snapshot != null) {
            return snapshot.getText();
        }

        return readPhysicalText(file, key);
    }

    @NonNull
    @Override
    public CharSequence readText(@Nullable String pathOrUri) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty()) return "";
        VirtualFile vf = findFile(normalized);
        return vf != null ? readText(vf) : "";
    }

    /**
     * Reads the current persisted content directly from disk or SAF storage,
     * bypassing any in-memory {@link DocumentStore} overlay snapshot.
     */
    @NonNull
    public CharSequence readTextFromDisk(@NonNull VirtualFile file) {
        if (file == null) return "";
        String key = normalizeKey(file);
        return readPhysicalText(file, key);
    }

    /**
     * Reads the current persisted content directly from disk or SAF storage for a path or URI,
     * bypassing any stale in-memory {@link DocumentStore} buffer overlay.
     */
    @NonNull
    public CharSequence readTextFromDisk(@Nullable String pathOrUri) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty()) return "";
        VirtualFile vf = findFile(normalized);
        return vf != null ? readPhysicalText(vf, normalized) : "";
    }

    @NonNull
    private CharSequence readPhysicalText(@NonNull VirtualFile file, @Nullable String key) {
        // Read SAF content URI if applicable
        if (isContentTarget(file, key)) {
            Uri uri = resolveContentUri(file, key);
            Context ctx = getSafeApplicationContext();
            if (ctx != null && uri != null) {
                try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                    if (in == null) return "";
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line).append('\n');
                        }
                        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
                            sb.deleteCharAt(sb.length() - 1);
                        }
                        return sb;
                    }
                } catch (Throwable ignored) {
                }
            }
            return "";
        }

        // Read physical filesystem file from canonical path
        File diskFile = resolveLocalFile(file, key);
        if (diskFile != null && diskFile.exists() && diskFile.isFile()) {
            try {
                return FileUtils.readFile(diskFile);
            } catch (IOException e) {
                return "";
            }
        }

        return "";
    }

    @NonNull
    @Override
    public byte[] readBytes(@NonNull VirtualFile file) {
        if (file == null) return new byte[0];
        String key = normalizeKey(file);

        TextSnapshot snapshot = getActiveBufferSnapshot(file, key);
        if (snapshot != null) {
            return snapshot.getText().toString().getBytes(StandardCharsets.UTF_8);
        }

        if (isContentTarget(file, key)) {
            Uri uri = resolveContentUri(file, key);
            Context ctx = getSafeApplicationContext();
            if (ctx != null && uri != null) {
                try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    if (in == null) return new byte[0];
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                } catch (Throwable ignored) {
                }
            }
            return new byte[0];
        }

        File diskFile = resolveLocalFile(file, key);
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

        return new byte[0];
    }

    @Override
    public boolean writeText(@NonNull VirtualFile file, @Nullable String content) {
        if (file == null) return false;
        String key = normalizeKey(file);
        if (key == null || key.isEmpty()) return false;

        VirtualFile target;
        if (isContentTarget(file, key)) {
            target = file;
        } else {
            target = VirtualFile.fromFile(new File(key));
        }

        try {
            FileUtils.atomicWrite(getSafeApplicationContext(), target, content != null ? content : "");
            invalidateDirectoryKey(resolveParentKey(key, target));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public boolean writeText(@Nullable String pathOrUri, @Nullable String content) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty()) return false;
        VirtualFile target = findFile(normalized);
        return target != null && writeText(target, content);
    }

    @Override
    public boolean exists(@Nullable VirtualFile file) {
        if (file == null) return false;
        String key = normalizeKey(file);
        if (key == null || key.isEmpty()) return false;

        if (getActiveBufferSnapshot(file, key) != null) return true;

        return existsPhysically(file, key);
    }

    @Override
    public boolean exists(@Nullable String pathOrUri) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty()) return false;
        return exists(findFile(normalized));
    }

    /**
     * Checks whether the file or URI physically exists on disk or SAF storage,
     * ignoring active in-memory {@link DocumentStore} overlays.
     */
    public boolean existsOnDisk(@Nullable VirtualFile file) {
        if (file == null) return false;
        String key = normalizeKey(file);
        if (key == null || key.isEmpty()) return false;
        return existsPhysically(file, key);
    }

    /**
     * Checks whether the path or URI physically exists on disk or SAF storage,
     * ignoring active in-memory {@link DocumentStore} overlays.
     */
    public boolean existsOnDisk(@Nullable String pathOrUri) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty()) return false;
        return existsOnDisk(findFile(normalized));
    }

    private boolean existsPhysically(@NonNull VirtualFile file, @Nullable String key) {
        if (isContentTarget(file, key)) {
            Uri uri = resolveContentUri(file, key);
            Context ctx = getSafeApplicationContext();
            if (ctx != null && uri != null) {
                ContentResolver resolver = ctx.getContentResolver();
                if (resolver != null) {
                    try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
                        if (cursor != null && cursor.moveToFirst()) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                    try (AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r")) {
                        if (afd != null) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return false;
        }

        File diskFile = resolveLocalFile(file, key);
        return diskFile != null && diskFile.exists();
    }

    @Override
    public boolean delete(@Nullable VirtualFile file) {
        if (file == null) return false;
        String key = normalizeKey(file);
        if (key == null || key.isEmpty()) return false;

        String parentPath = resolveParentKey(key, file);
        File target = resolveLocalFile(file, key);
        boolean wasDirectory = file.isDirectory() || (target != null && target.isDirectory());
        boolean deleted = false;

        if (isContentTarget(file, key)) {
            Uri uri = resolveContentUri(file, key);
            Context ctx = getSafeApplicationContext();
            if (ctx != null && uri != null) {
                ContentResolver resolver = ctx.getContentResolver();
                if (resolver != null) {
                    try {
                        if (DocumentsContract.isDocumentUri(ctx, uri)) {
                            deleted = DocumentsContract.deleteDocument(resolver, uri);
                        } else {
                            deleted = resolver.delete(uri, null, null) > 0;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } else {
            if (target != null) {
                deleted = FileUtils.deleteRecursive(target);
            }
        }

        if (deleted) {
            invalidateDirectoryKey(parentPath);
            invalidateSubtreeKeys(key);
            DocumentStore.getInstance().closeOpenDocumentsUnderPath(key);
            DiagnosticEngine.clearLaneCache(key);
            File deletedFile = target != null ? target : new File(key);
            if (wasDirectory) {
                WorkspaceIndexService.getInstance().onDirectoryDeleted(deletedFile);
            }
            WorkspaceIndexService.getInstance().removeFileFromIndex(deletedFile);
        }
        return deleted;
    }

    @Override
    public boolean delete(@Nullable String pathOrUri) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty()) return false;
        return delete(findFile(normalized));
    }

    @Override
    public boolean deleteFile(@Nullable VirtualFile file) {
        return delete(file);
    }

    @Override
    public boolean deleteFile(@Nullable String pathOrUri) {
        return delete(pathOrUri);
    }

    @Nullable
    @Override
    public VirtualFile createFile(@Nullable VirtualFile parentDir,
                                  @NonNull String name,
                                  @Nullable String content) {
        if (parentDir == null || name == null || name.trim().isEmpty()) {
            return null;
        }
        String parentPath = normalizeKey(parentDir);
        if (parentPath == null || parentPath.isEmpty()) {
            return null;
        }

        if (isContentTarget(parentDir, parentPath)) {
            Uri parentUri = resolveContentUri(parentDir, parentPath);
            Context ctx = getSafeApplicationContext();
            if (ctx != null && parentUri != null && ctx.getContentResolver() != null) {
                try {
                    Uri createdUri = DocumentsContract.createDocument(
                            ctx.getContentResolver(), parentUri, "application/octet-stream", name);
                    if (createdUri != null) {
                        VirtualFile createdVf = findFileByUri(createdUri);
                        if (createdVf != null && content != null && !content.isEmpty()) {
                            FileUtils.atomicWrite(ctx, createdVf, content);
                        }
                        invalidateDirectoryKey(parentPath);
                        return createdVf;
                    }
                } catch (Throwable ignored) {
                }
            }
            return null;
        }

        File parent = new File(parentPath);
        try {
            File newFile = FileUtils.createFile(parent, name);
            VirtualFile createdVf = VirtualFile.fromFile(newFile);
            if (content != null && !content.isEmpty()) {
                try {
                    FileUtils.atomicWrite(getSafeApplicationContext(), createdVf, content);
                } catch (IOException writeErr) {
                    FileUtils.deleteRecursive(newFile);
                    return null;
                }
                createdVf = VirtualFile.fromFile(newFile);
            }

            invalidateDirectoryKey(parentPath);
            String actualParentPath = resolveParentKey(normalizeKey(createdVf), createdVf);
            if (actualParentPath != null && !actualParentPath.equals(parentPath)) {
                invalidateDirectoryKey(actualParentPath);
            }
            return createdVf;
        } catch (IOException e) {
            return null;
        }
    }

    @Nullable
    @Override
    public VirtualFile createFile(@Nullable String pathOrUri) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty() || UriNormalizer.isContentUri(normalized)) {
            return null;
        }
        File target = new File(normalized);
        File parent = target.getParentFile();
        if (parent == null) {
            return null;
        }
        return createFile(VirtualFile.fromFile(parent), target.getName(), null);
    }

    @Override
    public boolean mkdir(@Nullable VirtualFile dir) {
        if (dir == null) return false;
        String dirPath = normalizeKey(dir);
        if (dirPath == null || dirPath.isEmpty()) return false;
        return mkdir(dirPath);
    }

    @Override
    public boolean mkdir(@Nullable String pathOrUri) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty() || UriNormalizer.isContentUri(normalized)) {
            return false;
        }
        File target = new File(normalized);
        if (target.exists()) {
            return false;
        }

        // Capture missing ancestors so nested mkdirs() invalidates every cached directory level created.
        List<String> parentsToInvalidate = new ArrayList<>();
        File cursor = target.getParentFile();
        while (cursor != null) {
            String cursorKey = UriNormalizer.normalize(cursor.getPath());
            if (cursorKey != null) {
                parentsToInvalidate.add(cursorKey);
            }
            if (cursor.exists()) {
                break;
            }
            cursor = cursor.getParentFile();
        }

        boolean created = target.mkdirs();
        if (created) {
            String parentPath = resolveParentKey(normalized, null);
            invalidateDirectoryKey(parentPath);
            for (String key : parentsToInvalidate) {
                invalidateDirectoryKey(key);
            }
            invalidateDirectoryKey(normalized);
        }
        return created;
    }

    @Nullable
    @Override
    public VirtualFile mkdir(@Nullable VirtualFile parentDir, @NonNull String name) {
        if (parentDir == null || name == null || name.trim().isEmpty()) {
            return null;
        }
        String parentPath = normalizeKey(parentDir);
        if (parentPath == null || parentPath.isEmpty()) {
            return null;
        }

        if (isContentTarget(parentDir, parentPath)) {
            Uri parentUri = resolveContentUri(parentDir, parentPath);
            Context ctx = getSafeApplicationContext();
            if (ctx != null && parentUri != null && ctx.getContentResolver() != null) {
                try {
                    Uri createdUri = DocumentsContract.createDocument(
                            ctx.getContentResolver(), parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name);
                    invalidateDirectoryKey(parentPath);
                    return createdUri != null ? findFileByUri(createdUri) : null;
                } catch (Throwable ignored) {
                }
            }
            return null;
        }

        String childPath = UriNormalizer.normalize(new File(parentPath, name).getPath());
        if (childPath == null || !mkdir(childPath)) {
            return null;
        }
        return VirtualFile.fromFile(new File(childPath));
    }

    @Nullable
    @Override
    public VirtualFile rename(@Nullable VirtualFile file, @NonNull String newNameOrPath) {
        if (file == null || newNameOrPath == null || newNameOrPath.trim().isEmpty()) {
            return null;
        }
        String srcPath = normalizeKey(file);
        if (srcPath == null || srcPath.isEmpty()) {
            return null;
        }

        if (isContentTarget(file, srcPath)) {
            Uri uri = resolveContentUri(file, srcPath);
            Context ctx = getSafeApplicationContext();
            if (ctx != null && uri != null && ctx.getContentResolver() != null
                    && newNameOrPath.indexOf('/') < 0 && newNameOrPath.indexOf('\\') < 0) {
                try {
                    Uri renamedUri = DocumentsContract.renameDocument(
                            ctx.getContentResolver(), uri, newNameOrPath);
                    if (renamedUri != null) {
                        String renamedPath = UriNormalizer.normalize(renamedUri.toString());
                        if (renamedPath != null) {
                            DocumentStore.getInstance().renameOpenDocuments(srcPath, renamedPath);
                            WorkspaceIndexService.getInstance().onPathRenamed(srcPath, renamedPath);
                        }
                        return findFileByUri(renamedUri);
                    }
                } catch (Throwable ignored) {
                }
            }
            return null;
        }

        File src = resolveLocalFile(file, srcPath);
        if (src == null || !src.exists()) {
            return null;
        }

        File dst;
        boolean looksLikePath = newNameOrPath.indexOf('/') >= 0
                || newNameOrPath.indexOf('\\') >= 0
                || newNameOrPath.regionMatches(true, 0, "file:", 0, 5);
        if (looksLikePath) {
            if (UriNormalizer.isContentUri(newNameOrPath)) {
                return null;
            }
            String normalizedTarget = normalizeKey(newNameOrPath);
            if (normalizedTarget == null || normalizedTarget.isEmpty()) {
                return null;
            }
            dst = new File(normalizedTarget);
        } else {
            File parent = src.getParentFile();
            if (parent == null) {
                return null;
            }
            dst = new File(parent, newNameOrPath);
        }

        boolean sameParentCaseChange = src.getParentFile() != null
                && src.getParentFile().equals(dst.getParentFile())
                && src.getName().equalsIgnoreCase(dst.getName())
                && !src.getName().equals(dst.getName());
        if (dst.exists() && !sameParentCaseChange) {
            return null;
        }

        String srcParentPath = resolveParentKey(srcPath, file);
        if (!src.renameTo(dst)) {
            return null;
        }

        String dstPath = UriNormalizer.normalize(dst.getPath());
        String dstParentPath = resolveParentKey(dstPath, null);
        invalidateDirectoryKey(srcParentPath);
        if (dstParentPath != null && !dstParentPath.equals(srcParentPath)) {
            invalidateDirectoryKey(dstParentPath);
        }
        invalidateSubtreeKeys(srcPath);
        if (dstPath != null) {
            invalidateSubtreeKeys(dstPath);
        }

        if (dstPath != null) {
            DocumentStore.getInstance().renameOpenDocuments(srcPath, dstPath);
            WorkspaceIndexService.getInstance().onPathRenamed(srcPath, dstPath);
        }

        return VirtualFile.fromFile(dst);
    }

    @Nullable
    @Override
    public VirtualFile rename(@Nullable VirtualFile src, @Nullable VirtualFile dst) {
        if (src == null || dst == null) {
            return null;
        }
        return rename(src, dst.getPath());
    }

    @Nullable
    @Override
    public VirtualFile rename(@Nullable String pathOrUri, @NonNull String newNameOrPath) {
        String normalized = normalizeKey(pathOrUri);
        if (normalized == null || normalized.isEmpty()) {
            return null;
        }
        VirtualFile vf = findFile(normalized);
        return vf != null ? rename(vf, newNameOrPath) : null;
    }

    @Override
    public long getModificationTime(@NonNull VirtualFile file) {
        if (file == null) return 0L;
        String key = normalizeKey(file);
        TextSnapshot snapshot = getActiveBufferSnapshot(file, key);
        if (snapshot != null) {
            return Math.max(file.lastModified(), snapshot.getVersion() * 1000L);
        }
        File diskFile = resolveLocalFile(file, key);
        return diskFile != null ? diskFile.lastModified() : file.lastModified();
    }

    @Override
    public long getSize(@NonNull VirtualFile file) {
        if (file == null) return 0L;
        String key = normalizeKey(file);
        TextSnapshot snapshot = getActiveBufferSnapshot(file, key);
        if (snapshot != null) {
            return snapshot.getText().length();
        }
        File diskFile = resolveLocalFile(file, key);
        return diskFile != null ? diskFile.length() : file.length();
    }

    @Override
    public void invalidate(@Nullable VirtualFile file) {
        if (file == null) return;
        String key = normalizeKey(file);
        invalidateDirectoryKey(resolveParentKey(key, file));
        if (file.isDirectory() && key != null) {
            invalidateSubtreeKeys(key);
        }
    }

    @Override
    public void invalidateDirectory(@Nullable VirtualFile dir) {
        if (dir != null) {
            invalidateDirectoryKey(normalizeKey(dir));
        }
    }

    private void invalidateDirectoryKey(@Nullable String parentPath) {
        if (parentPath == null || parentPath.isEmpty()) return;
        directoryCache.remove(parentPath);
        allDirectoryCache.remove(parentPath);
    }

    private void invalidateSubtreeKeys(@Nullable String dirPath) {
        if (dirPath == null || dirPath.isEmpty()) return;
        invalidateDirectoryKey(dirPath);
        String slashPrefix = dirPath + "/";
        String sepPrefix = dirPath + File.separator;
        evictPrefixedKeys(directoryCache, slashPrefix, sepPrefix);
        evictPrefixedKeys(allDirectoryCache, slashPrefix, sepPrefix);
    }

    private static void evictPrefixedKeys(Map<String, List<VirtualFile>> cache,
                                          String slashPrefix,
                                          String sepPrefix) {
        for (String cachedKey : cache.keySet()) {
            if (cachedKey.startsWith(slashPrefix) || cachedKey.startsWith(sepPrefix)) {
                cache.remove(cachedKey);
            }
        }
    }

    @NonNull
    public List<File> listCachedFiles(@Nullable File dir) {
        return listCachedFiles(dir, false);
    }

    @NonNull
    public List<File> listCachedFiles(@Nullable File dir, boolean includeHidden) {
        if (dir == null) return Collections.emptyList();
        VirtualFile normalizedDir = findFile(dir.getPath());
        if (normalizedDir == null || !normalizedDir.isDirectory()) return Collections.emptyList();
        List<VirtualFile> vFiles = listFiles(normalizedDir, includeHidden);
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
            invalidateDirectoryKey(normalizeKey(dir.getPath()));
        }
    }

    public void invalidateDirectory(@Nullable String dirPathOrUri) {
        if (dirPathOrUri != null) {
            invalidateDirectoryKey(normalizeKey(dirPathOrUri));
        }
    }

    /**
     * Evicts cached directory entries for {@code dir} and all descendants under it.
     */
    public void invalidateSubtree(@Nullable File dir) {
        if (dir != null) {
            invalidateSubtreeKeys(normalizeKey(dir.getPath()));
        }
    }

    @Override
    public void clearCache() {
        directoryCache.clear();
        allDirectoryCache.clear();
    }
}
