package com.cocode.vcode.ide.utils;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.platform.SafContentPort;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.data.filetree.FilePathValidator;
import com.cocode.vcode.ide.data.filetree.FileTreeBuilder;
import com.cocode.vcode.ide.data.filetree.FileTreeOptions;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.platform.AndroidUriBridge;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Utility methods for file and directory operations, tree building, URI resolution, and storage management.
 */
public class FileUtils {

    private static final String PROJECTS_DIR_NAME = "VCodeProjects";

    private FileUtils() {
    }

    /**
     * Reads the content of a file as a UTF-8 string.
     */
    public static String readFile(File file) throws IOException {
        if (file == null || !file.exists()) throw new IOException("File not found: " + file);
        long length = file.length();
        int initialCapacity = (length > 0 && length <= (16 * 1024 * 1024)) ? (int) length : 16;
        StringBuilder sb = new StringBuilder(initialCapacity);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
            sb.deleteCharAt(sb.length() - 1);
        }
        return sb.toString();
    }

    /**
     * Reads UTF-8 text from disk with LF normalization while preserving any trailing newline.
     */
    public static String readFileExact(File file) throws IOException {
        if (file == null || !file.exists()) throw new IOException("File not found: " + file);
        long length = file.length();
        int initialCapacity = (length > 0 && length <= (16 * 1024 * 1024)) ? (int) length : 16;
        StringBuilder sb = new StringBuilder(initialCapacity);
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            char[] buf = new char[4096];
            int n;
            boolean pendingCr = false;
            while ((n = reader.read(buf)) != -1) {
                for (int i = 0; i < n; i++) {
                    char c = buf[i];
                    if (pendingCr) {
                        if (c == '\n') {
                            sb.append('\n');
                            pendingCr = false;
                            continue;
                        }
                        sb.append('\n');
                        pendingCr = false;
                    }
                    if (c == '\r') {
                        pendingCr = true;
                    } else {
                        sb.append(c);
                    }
                }
            }
            if (pendingCr) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * Returns true when {@code inMemoryContent} still matches what is on disk.
     *
     * <p>{@link #readFile(File)} strips a single trailing newline while {@link #writeFile(File, String)}
     * writes the buffer verbatim; checking {@link #readFileExact(File)} on mismatch avoids
     * spurious external-reload events right after an auto-save of a trailing-newline buffer.
     */
    public static boolean matchesDiskContent(File file, String readFileContent, String inMemoryContent)
            throws IOException {
        if (readFileContent != null && readFileContent.equals(inMemoryContent)) {
            return true;
        }
        return readFileExact(file).equals(inMemoryContent);
    }

    /**
     * Determines whether two File objects point to the same physical file on disk,
     * comparing canonical paths when possible and falling back to absolute paths.
     */
    public static boolean isSameFile(File f1, File f2) {
        if (f1 == null || f2 == null) return false;
        if (f1.equals(f2)) return true;
        try {
            return f1.getCanonicalPath().equals(f2.getCanonicalPath());
        } catch (Exception e) {
            return f1.getAbsolutePath().equals(f2.getAbsolutePath());
        }
    }

    /**
     * Writes text content to a file with UTF-8 encoding.
     * Writes to a temporary sibling file first, fsyncs, and atomically renames to destination.
     */
    public static void writeFile(File targetFile, String content) throws IOException {
        if (targetFile == null) throw new IOException("File is null");
        File absFile = targetFile.getAbsoluteFile();
        File parent = absFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw new IOException("Failed to create parent directory: " + parent);
        }

        File tempFile = new File(parent,
                absFile.getName() + "." + System.nanoTime() + ".tmp");
        try {
            try (FileOutputStream fos = new FileOutputStream(tempFile);
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(fos, StandardCharsets.UTF_8))) {
                writer.write(content == null ? "" : content);
                writer.flush();
                fos.getFD().sync();
            }

            try {
                try {
                    Files.move(tempFile.toPath(), absFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tempFile.toPath(), absFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                throw new IOException("Failed to commit atomic write for " + absFile, e);
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete();
            }
        }
    }

    /**
     * Atomically persists UTF-8 text to a {@link VirtualFile}.
     * <ul>
     *   <li>{@code content://} SAF URIs stream through {@link ContentResolver#openOutputStream(Uri, String)}
     *   with {@code "wt"} truncation mode, flush, and safe stream closure.</li>
     *   <li>{@code file://} URIs and standard POSIX paths run through the temp-file, fsync, and rename sequence.</li>
     * </ul>
     */
    public static void atomicWrite(@Nullable Context context,
                                   @NonNull VirtualFile file,
                                   @Nullable String content) throws IOException {
        if (file == null) {
            throw new IOException("VirtualFile is null");
        }

        VfsUri uri = file.getUri();
        String scheme = uri != null ? uri.getScheme() : null;

        if ("content".equalsIgnoreCase(scheme)
                || (scheme == null && UriNormalizer.isContentUri(file.getPath()))) {
            VfsUri targetUri = uri != null ? uri : VfsUri.parse(file.getPath());
            if (context != null) {
                writeToUri(context, targetUri, content);
                return;
            }
            SafContentPort safPort = SafContentPort.Global.get();
            if (safPort != null) {
                safPort.writeUtf8(targetUri, content != null ? content : "");
                return;
            }
            throw new IOException("Context is null");
        }

        if (scheme != null && !"file".equalsIgnoreCase(scheme)) {
            throw new IOException("Unsupported URI scheme for atomicWrite: " + scheme);
        }

        File targetFile = file.toJavaFile();
        if (targetFile == null) {
            String raw = uri != null ? uri.toString() : file.getPath();
            String normalized = UriNormalizer.normalize(raw);
            if (normalized != null && !normalized.isEmpty()) {
                targetFile = new File(normalized);
            }
        }
        if (targetFile == null) {
            throw new IOException("Unable to resolve local file path for: " + file.getPath());
        }
        writeFile(targetFile, content);
    }

    /**
     * Returns the lowercase file extension of the given file name, or an empty string if none.
     */
    public static String getExtension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "";
        return fileName.substring(dot + 1).toLowerCase();
    }

    /**
     * Computes the normalized relative path of a file with respect to a base directory.
     * Always uses forward slashes '/' and strips leading slashes for cross-platform
     * compatibility and consistency with Git and session storage.
     */
    public static String getRelativePath(File base, File file) {
        if (file == null) return "";
        if (base == null) return file.getName();
        try {
            String basePath = base.getCanonicalPath();
            String filePath = file.getCanonicalPath();
            if (filePath.startsWith(basePath)) {
                String rel = filePath.substring(basePath.length()).replace('\\', '/');
                while (rel.startsWith("/")) {
                    rel = rel.substring(1);
                }
                return rel;
            }
        } catch (Exception ignored) {
        }
        try {
            String basePath = base.getAbsolutePath();
            String filePath = file.getAbsolutePath();
            if (filePath.startsWith(basePath)) {
                String rel = filePath.substring(basePath.length()).replace('\\', '/');
                while (rel.startsWith("/")) {
                    rel = rel.substring(1);
                }
                return rel;
            }
        } catch (Exception ignored) {
        }
        return file.getName();
    }

    /**
     * Creates a new empty file in the specified directory.
     */
    public static File createFile(File dir, String name) throws IOException {
        if (dir == null || name == null || name.isEmpty())
            throw new IOException("Invalid directory or file name");
        if (!dir.exists()) dir.mkdirs();
        File file = new File(dir, name);
        if (file.exists()) throw new IOException("File already exists: " + name);
        if (!file.createNewFile()) throw new IOException("Could not create file: " + name);
        return file;
    }

    /**
     * Creates a new folder in the specified directory.
     */
    public static void createFolder(File dir, String name) throws IOException {
        if (dir == null || name == null || name.isEmpty())
            throw new IOException("Invalid directory or folder name");
        File folder = new File(dir, name);
        if (folder.exists()) throw new IOException("Folder already exists: " + name);
        if (!folder.mkdirs()) throw new IOException("Could not create folder: " + name);
    }

    /**
     * Recursively deletes a file or directory and all its contents.
     */
    public static boolean deleteRecursive(File file) {
        if (file == null || !file.exists()) return false;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        if (file.delete()) {
            return true;
        }
        // Retry deletion after releasing lingering file handles on Windows
        System.gc();
        try {
            Thread.sleep(20);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        return file.delete();
    }

    /**
     * Copies a file to a destination with optional cancellation and progress reporting.
     */
    public static boolean copyFile(File src, File dst, java.util.concurrent.atomic.AtomicBoolean isCancelled, ProgressListener listener) {
        if (src == null || !src.exists() || dst == null) return false;
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (isCancelled != null && isCancelled.get()) {
                    return false;
                }
                out.write(buffer, 0, read);
                if (listener != null) listener.onProgress(src, read);
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean copyFile(File src, File dst) {
        return copyFile(src, dst, null, null);
    }

    /**
     * Recursively copies a directory to a destination with self-containment, symlink-cycle,
     * cancellation, and progress reporting guards.
     */
    public static boolean copyDirectory(File src, File dst, AtomicBoolean isCancelled, ProgressListener listener) {
        if (src == null || !src.isDirectory() || dst == null) return false;
        if (FilePathValidator.isSameOrDescendant(src, dst)) {
            return false;
        }
        return copyDirectoryInternal(src, dst, isCancelled, listener, new HashSet<>());
    }

    private static boolean copyDirectoryInternal(File src,
                                                 File dst,
                                                 AtomicBoolean isCancelled,
                                                 ProgressListener listener,
                                                 Set<String> visitedCanonicals) {
        if (src == null || !src.isDirectory() || dst == null) return false;
        if (isCancelled != null && isCancelled.get()) return false;
        try {
            if (Files.isSymbolicLink(src.toPath())) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        String srcCanonical;
        try {
            srcCanonical = src.getCanonicalPath();
        } catch (IOException ignored) {
            srcCanonical = src.getAbsolutePath();
        }
        if (!visitedCanonicals.add(srcCanonical)) {
            return true;
        }
        try {
            if (!dst.exists() && !dst.mkdirs()) return false;
            File[] children = src.listFiles();
            if (children == null) return true;
            for (File child : children) {
                if (isCancelled != null && isCancelled.get()) return false;
                try {
                    if (Files.isSymbolicLink(child.toPath())) {
                        continue;
                    }
                } catch (Throwable ignored) {
                }
                File dstChild = new File(dst, child.getName());
                if (child.isDirectory()) {
                    if (!copyDirectoryInternal(child, dstChild, isCancelled, listener, visitedCanonicals)) return false;
                } else {
                    if (!copyFile(child, dstChild, isCancelled, listener)) return false;
                }
            }
            return true;
        } finally {
            visitedCanonicals.remove(srcCanonical);
        }
    }

    public static boolean copyDirectory(File src, File dst) {
        return copyDirectory(src, dst, null, null);
    }

    /**
     * Renames a file or directory after validating the single target filename.
     */
    public static void renameFile(File file, String newName) throws IOException {
        if (file == null || !file.exists()) throw new IOException("File not found");
        FilePathValidator.ValidationResult validation = FilePathValidator.validateSingleName(newName);
        if (!validation.isValid()) {
            throw new IOException(validation.getErrorReason() != null ? validation.getErrorReason() : "Invalid name");
        }
        File renamed = new File(file.getParentFile(), newName);
        if (renamed.exists())
            throw new IOException("A file named '" + newName + "' already exists");
        if (!file.renameTo(renamed)) throw new IOException("Could not rename file");
    }

    /**
     * Returns the workspace root directory for VCode projects on external storage, creating .nomedia if needed.
     */
    public static File getProjectsDir(Context ctx) {
        File root = Environment.getExternalStorageDirectory();
        File dir = new File(root, PROJECTS_DIR_NAME);

        if (!dir.exists()) {
            dir.mkdirs();
        }

        // Exclude workspace directory from Android media indexing
        File nomedia = new File(dir, ".nomedia");
        if (!nomedia.exists()) {
            try {
                nomedia.createNewFile();
            } catch (IOException ignored) {
            }
        }

        return dir;
    }

    private static final Set<String> HIDDEN_TREE_DIRS = new HashSet<>(Arrays.asList(
            ".git", ".nomedia", ".vcode"
    ));

    public static boolean isHiddenTreeEntry(@Nullable String name) {
        return name == null || HIDDEN_TREE_DIRS.contains(name);
    }

    private static final Set<String> HEAVY_PRUNED_DIRS = new HashSet<>(Arrays.asList(
            "node_modules", "build", "dist", ".gradle", "__pycache__", ".next", ".nuxt", "target", "vendor"
    ));

    /**
     * Builds a depth-1 {@link FileNode} tree for the project root without recursing into collapsed folders.
     */
    public static List<FileNode> buildFileTree(File root) {
        return buildFileTree(root, Collections.emptySet());
    }

    /**
     * Builds a {@link FileNode} tree scanning the project root and any currently expanded directories.
     */
    public static List<FileNode> buildFileTree(File root, @Nullable Set<String> expandedPaths) {
        return buildFileTree(root, expandedPaths, FileTreeOptions.DEFAULT);
    }

    /**
     * Builds a {@link FileNode} tree honoring the provided {@link FileTreeOptions}.
     */
    public static List<FileNode> buildFileTree(File root,
                                               @Nullable Set<String> expandedPaths,
                                               @Nullable FileTreeOptions options) {
        return FileTreeBuilder.buildTree(root, expandedPaths, options != null ? options : FileTreeOptions.DEFAULT);
    }

    /**
     * Lazily loads direct depth-1 child nodes for a specific directory.
     */
    public static List<FileNode> buildDirectoryChildren(File dir, int depth) {
        return buildDirectoryChildren(dir, dir, depth, FileTreeOptions.DEFAULT);
    }

    /**
     * Lazily loads direct depth-1 child nodes with relative paths computed against {@code root}.
     */
    public static List<FileNode> buildDirectoryChildren(@Nullable File root, File dir, int depth) {
        return buildDirectoryChildren(root, dir, depth, FileTreeOptions.DEFAULT);
    }

    /**
     * Lazily loads direct depth-1 child nodes with relative paths and custom {@link FileTreeOptions}.
     */
    public static List<FileNode> buildDirectoryChildren(@Nullable File root,
                                                        File dir,
                                                        int depth,
                                                        @Nullable FileTreeOptions options) {
        return FileTreeBuilder.buildDirectoryChildren(root, dir, depth, options != null ? options : FileTreeOptions.DEFAULT);
    }

    /**
     * Formats a file size in bytes to a human-readable string (B, KB, MB).
     */
    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format(Locale.getDefault(), "%.1f KB", bytes / 1024f);
        return String.format(Locale.getDefault(), "%.1f MB", bytes / (1024f * 1024f));
    }

    /**
     * Recursively counts the total number of files in a directory, ignoring hidden IDE directories.
     */
    public static int countFilesInDir(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;

        int count = 0;
        for (File f : files) {
            String name = f.getName();

            if (name.equals(".git") || name.equals(".gitignore") || name.equals(".nomedia") || name.equals(".vcode")
                    || name.equals("node_modules") || name.equals("build") || name.equals("dist")
                    || name.equals("out") || name.equals("vendor") || name.equals(".next") || name.equals(".nuxt")) {
                continue;
            }

            if (f.isFile()) {
                count++;
            } else if (f.isDirectory()) {
                count += countFilesInDir(f);
            }
        }
        return count;
    }

    /**
     * Returns whether the app currently has write access to shared external storage ({@code VCodeProjects}).
     */
    public static boolean hasExternalStorageWriteAccess(@NonNull Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Returns the root VCodeProjects directory on external storage.
     */
    public static File getProjectsDirectory() {
        return new File(Environment.getExternalStorageDirectory(), PROJECTS_DIR_NAME);
    }

    /**
     * Given a file, determines the best project root for the VCode editor.
     * - If the file lives inside VCodeProjects/, returns the appropriate top-level project folder.
     * - Otherwise returns the file's parent directory.
     */
    public static File resolveProjectRoot(File file) {
        File projectsDir = getProjectsDirectory();
        String filePath = file.getAbsolutePath();
        String pdPath = projectsDir.getAbsolutePath();

        if (filePath.startsWith(pdPath + File.separator)) {
            // Walk up until the immediate child of VCodeProjects is found
            File candidate = file.getParentFile();
            while (candidate != null) {
                File parent = candidate.getParentFile();
                if (parent != null && parent.getAbsolutePath().equals(pdPath)) {
                    return candidate;
                }
                candidate = parent;
            }
        }

        // Check if an ancestor directory contains project metadata, package.json, or .git
        File discovered = com.cocode.vcode.ide.data.repository.ProjectRepository.findProjectRoot(file);
        if (discovered != null) {
            return discovered;
        }

        // Fallback: use the file's parent directory as a standalone project root
        File parent = file.getParentFile();
        return (parent != null && parent.exists()) ? parent : file;
    }

    /**
     * Resolves an Android URI (file:// or content://) to a java.io.File.
     * <p>
     * Strategy for content:// URIs:
     * 1. Try to resolve the real on-disk path (via _data column or DocumentsContract).
     * This handles local file managers (Files by Google, Solid Explorer, etc.) which
     * always send content:// URIs even for plain local files.
     * 2. Only if no real path exists (true cloud providers: Drive, WhatsApp, Gmail, etc.)
     * copy the stream into the app's cache directory.
     * <p>
     * Returns null if the URI cannot be resolved.
     */
    public static File resolveUri(Context context, VfsUri vfsUri) {
        if (vfsUri == null) return null;
        String scheme = vfsUri.getScheme();

        if ("file".equalsIgnoreCase(scheme)) {
            String path = vfsUri.getPath();
            return path != null ? new File(path) : null;
        }

        if ("content".equalsIgnoreCase(scheme)) {
            android.net.Uri uri = AndroidUriBridge.toAndroidUri(vfsUri);
            if (uri == null) return null;
            // Attempt direct file path resolution for local storage providers
            File realFile = resolveContentUriToRealFile(context, uri);
            if (realFile != null && realFile.exists()) {
                return realFile;
            }

            // Fallback for sandboxed or cloud storage providers: stream content into application cache
            return copyUriToCache(context, uri);
        }

        return null;
    }

    /**
     * Attempts to resolve a content:// URI to a real file-system path without copying.
     * Returns null when the URI belongs to a cloud or sandboxed provider.
     */
    private static File resolveContentUriToRealFile(Context context, android.net.Uri uri) {
        // Method A: _data column (works for many MediaStore and legacy content providers)
        try (android.database.Cursor cursor = context.getContentResolver().query(
                uri, new String[]{"_data"}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex("_data");
                if (idx >= 0) {
                    String path = cursor.getString(idx);
                    if (path != null && !path.isEmpty()) {
                        File f = new File(path);
                        if (f.exists()) return f;
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // Method B: DocumentsContract — handles Storage Access Framework URIs
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.KITKAT) {
            try {
                if (android.provider.DocumentsContract.isDocumentUri(context, uri)) {
                    String authority = uri.getAuthority();

                    // Primary external storage (e.g. /sdcard/...)
                    if ("com.android.externalstorage.documents".equals(authority)) {
                        String docId = android.provider.DocumentsContract.getDocumentId(uri);
                        String[] parts = docId.split(":", 2);
                        if (parts.length == 2 && "primary".equalsIgnoreCase(parts[0])) {
                            File f = new File(Environment.getExternalStorageDirectory(), parts[1]);
                            if (f.exists()) return f;
                        }
                    }

                    // Downloads provider
                    if ("com.android.providers.downloads.documents".equals(authority)) {
                        String id = android.provider.DocumentsContract.getDocumentId(uri);
                        if (id != null && id.startsWith("raw:")) {
                            File f = new File(id.substring(4));
                            if (f.exists()) return f;
                        }
                        if (id != null) {
                            try {
                                android.net.Uri dlUri = android.content.ContentUris.withAppendedId(
                                        android.net.Uri.parse("content://downloads/public_downloads"),
                                        Long.parseLong(id));
                                try (android.database.Cursor c = context.getContentResolver().query(
                                        dlUri, new String[]{"_data"}, null, null, null)) {
                                    if (c != null && c.moveToFirst()) {
                                        int idx = c.getColumnIndex("_data");
                                        if (idx >= 0) {
                                            String path = c.getString(idx);
                                            if (path != null && !path.isEmpty()) {
                                                File f = new File(path);
                                                if (f.exists()) return f;
                                            }
                                        }
                                    }
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }

                    // Media (image/video/audio) provider
                    if ("com.android.providers.media.documents".equals(authority)) {
                        String docId = android.provider.DocumentsContract.getDocumentId(uri);
                        String[] parts = docId.split(":", 2);
                        if (parts.length == 2) {
                            android.net.Uri mediaUri;
                            switch (parts[0]) {
                                case "image":
                                    mediaUri = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                                    break;
                                case "video":
                                    mediaUri = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                                    break;
                                case "audio":
                                    mediaUri = android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                                    break;
                                default:
                                    mediaUri = null;
                            }
                            if (mediaUri != null) {
                                try (android.database.Cursor c = context.getContentResolver().query(
                                        mediaUri, new String[]{"_data"}, "_id=?", new String[]{parts[1]}, null)) {
                                    if (c != null && c.moveToFirst()) {
                                        int idx = c.getColumnIndex("_data");
                                        if (idx >= 0) {
                                            String path = c.getString(idx);
                                            if (path != null && !path.isEmpty()) {
                                                File f = new File(path);
                                                if (f.exists()) return f;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        return null; // Could not resolve — caller will copy to cache
    }

    /**
     * Copies a content:// stream into the app's cache directory.
     * Used only for true cloud / sandboxed providers where a real path cannot be obtained.
     * Infers the file extension from the MIME type when the display name has none
     * (common for WhatsApp, Gmail attachments, etc.).
     */
    public static final String OPEN_CACHE_DIR_NAME = "vcode_open";
    public static final long DEFAULT_OPEN_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L;

    /**
     * Computes a deterministic 12-hex-char SHA-256 hash for a URI string so copied cache
     * entries never collide when two external URIs share the same display name.
     */
    public static String hashUriShort(@NonNull String uriString) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(uriString.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (int i = 0; i < 6; i++) {
                int b = hash[i] & 0xFF;
                if (b < 0x10) hex.append('0');
                hex.append(Integer.toHexString(b));
            }
            return hex.toString();
        } catch (Exception e) {
            return String.format(Locale.US, "%012x", uriString.hashCode() & 0xFFFFFFFFFFFFL);
        }
    }

    /**
     * Sweeps orphaned {@code <cacheDir>/vcode_open/<hash>/} directories older than {@code maxAgeMs}.
     */
    public static void cleanupStaleOpenCache(@Nullable Context context) {
        cleanupStaleOpenCache(context, DEFAULT_OPEN_CACHE_MAX_AGE_MS);
    }

    public static void cleanupStaleOpenCache(@Nullable Context context, long maxAgeMs) {
        if (context == null) return;
        File cacheDir = context.getCacheDir();
        if (cacheDir == null) return;
        File cacheRoot = new File(cacheDir, OPEN_CACHE_DIR_NAME);
        if (!cacheRoot.isDirectory()) return;
        File[] sessionDirs = cacheRoot.listFiles();
        if (sessionDirs == null) return;
        long cutoff = System.currentTimeMillis() - Math.max(0L, maxAgeMs);
        for (File dir : sessionDirs) {
            if (dir != null && dir.lastModified() < cutoff) {
                deleteRecursive(dir);
            }
        }
    }

    /**
     * Deletes the per-session cache directory holding {@code file}, guarded so it can only
     * delete directories strictly inside {@code <cacheDir>/vcode_open/}.
     */
    public static boolean deleteOpenCacheSessionDir(@Nullable Context context, @Nullable File file) {
        if (context == null || file == null) return false;
        File cacheDir = context.getCacheDir();
        if (cacheDir == null) return false;
        try {
            File cacheRoot = new File(cacheDir, OPEN_CACHE_DIR_NAME).getCanonicalFile();
            String rootPrefix = cacheRoot.getPath().endsWith(File.separator)
                    ? cacheRoot.getPath() : cacheRoot.getPath() + File.separator;
            File sessionDir = file.isDirectory() ? file.getCanonicalFile() : file.getParentFile();
            if (sessionDir == null) return false;
            File canonicalSession = sessionDir.getCanonicalFile();
            if (!canonicalSession.getPath().startsWith(rootPrefix)) {
                return false;
            }
            return deleteRecursive(canonicalSession);
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean isInsideOpenCache(@Nullable Context context, @Nullable File file) {
        if (context == null || file == null) return false;
        File cacheDir = context.getCacheDir();
        if (cacheDir == null) return false;
        try {
            String rootPath = new File(cacheDir, OPEN_CACHE_DIR_NAME).getCanonicalPath();
            String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
            return file.getCanonicalPath().startsWith(prefix);
        } catch (IOException e) {
            return file.getAbsolutePath().startsWith(
                    new File(cacheDir, OPEN_CACHE_DIR_NAME).getAbsolutePath() + File.separator);
        }
    }

    private static File copyUriToCache(Context context, android.net.Uri uri) {
        // Get the display name from the provider
        String fileName = null;
        try (android.database.Cursor cursor = context.getContentResolver().query(
                uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                fileName = cursor.getString(0);
            }
        } catch (Exception ignored) {
        }

        if (fileName == null || fileName.isEmpty()) {
            fileName = "vcode_tmp_" + System.currentTimeMillis();
        }

        // If the display name has no extension, infer it from the MIME type.
        // WhatsApp, Gmail, and many other apps omit extensions from display names.
        if (!fileName.contains(".")) {
            String mimeType = context.getContentResolver().getType(uri);
            if (mimeType != null) {
                String ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
                if (ext != null && !ext.isEmpty()) {
                    fileName = fileName + "." + ext;
                }
            }
        }

        // Sanitize: keep letters, digits, dots, hyphens, and underscores
        fileName = fileName.replaceAll("[^a-zA-Z0-9._\\-]", "_");

        File cacheRoot = new File(context.getCacheDir(), OPEN_CACHE_DIR_NAME);
        File cacheDir = new File(cacheRoot, hashUriShort(uri.toString()));
        if (!cacheDir.exists()) cacheDir.mkdirs();
        File dest = new File(cacheDir, fileName);

        try (InputStream in = context.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(dest)) {
            if (in == null) return null;
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return dest;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Writes UTF-8 content back to a content:// URI via ContentResolver using {@code "wt"} mode.
     * Used to save edits back to files opened from SAF and external document providers.
     */
    public static void writeToUri(Context context, VfsUri uri, String content) throws IOException {
        if (context == null) throw new IOException("Context is null");
        if (uri == null) throw new IOException("URI is null");
        ContentResolver resolver = context.getContentResolver();
        if (resolver == null) throw new IOException("ContentResolver is unavailable");

        android.net.Uri androidUri = AndroidUriBridge.toAndroidUri(uri);
        if (androidUri == null) throw new IOException("URI is null");

        byte[] bytes = content != null ? content.getBytes(StandardCharsets.UTF_8) : new byte[0];
        try (OutputStream out = resolver.openOutputStream(androidUri, "wt")) {
            if (out == null) throw new IOException("Cannot open output stream for URI: " + uri);
            out.write(bytes);
            out.flush();
        } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
            throw new IOException("Failed to write output stream for URI: " + uri, e);
        }
    }

    /**
     * Resolves a File from a URI string or filesystem path.
     * Supports file:///, file://, file:/, raw file paths, and URL-decoded strings.
     * Normalizes Windows paths when a leading slash precedes a drive letter (e.g. /C:/... -> C:\...).
     * Returns null for {@code content://} URIs since SAF URIs do not guarantee a direct POSIX path.
     */
    public static File fileFromUri(String uri) {
        if (uri == null || uri.trim().isEmpty()) return null;
        String path = uri.trim();
        if (UriNormalizer.isContentUri(path)) {
            return null;
        }
        try {
            path = URLDecoder.decode(path, StandardCharsets.UTF_8.name());
        } catch (Exception ignored) {
        }
        if (path.startsWith("file:///")) {
            path = path.substring(7);
        } else if (path.startsWith("file://")) {
            path = path.substring(7);
        } else if (path.startsWith("file:/")) {
            path = path.substring(5);
        }
        // Normalize Windows paths if a leading slash precedes a drive letter (e.g. /C:/... -> C:\...)
        if (path.length() >= 3 && path.charAt(0) == '/' && Character.isLetter(path.charAt(1)) && path.charAt(2) == ':') {
            path = path.substring(1);
        }
        return new File(path);
    }

    public static File uriToFile(String uri) {
        return fileFromUri(uri);
    }

    public interface ProgressListener {
        void onProgress(File file, long bytesRead);
    }
}