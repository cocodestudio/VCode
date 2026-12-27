package com.cocode.vcode.ide.core.platform;

import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure-Java filesystem helpers shared across core, index, LSP, Git, and data layers
 * without pulling Android SDK classes into JVM-only modules.
 */
public final class PlatformFileOps {

    public static final String VCODE_DIR = ".vcode";
    public static final String META_DIR = "meta";
    public static final String PROJECT_FILE = "project.json";
    public static final String LEGACY_META_FILE = "project_meta.json";

    public interface CopyProgressListener {
        void onProgress(@NonNull File file, long bytesRead);
    }

    private PlatformFileOps() {
    }

    @NonNull
    public static String readFile(@NonNull File file) throws IOException {
        if (file == null || !file.exists()) {
            throw new IOException("File not found: " + file);
        }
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

    public static boolean isSameFile(@Nullable File f1, @Nullable File f2) {
        if (f1 == null || f2 == null) {
            return false;
        }
        if (f1.equals(f2)) {
            return true;
        }
        try {
            return f1.getCanonicalPath().equals(f2.getCanonicalPath());
        } catch (Exception e) {
            return f1.getAbsolutePath().equals(f2.getAbsolutePath());
        }
    }

    public static void writeFile(@NonNull File targetFile, @Nullable String content) throws IOException {
        if (targetFile == null) {
            throw new IOException("File is null");
        }
        File absFile = targetFile.getAbsoluteFile();
        File parent = absFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
            throw new IOException("Failed to create parent directory: " + parent);
        }

        File tempFile = new File(parent, absFile.getName() + "." + System.nanoTime() + ".tmp");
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

    public static void atomicWriteUriOrFile(@Nullable VfsUri uri,
                                            @Nullable File localFile,
                                            @Nullable String rawPath,
                                            @Nullable String content) throws IOException {
        String scheme = uri != null ? uri.getScheme() : null;
        if ("content".equalsIgnoreCase(scheme) || (scheme == null && UriNormalizer.isContentUri(rawPath))) {
            VfsUri targetUri = uri != null ? uri : VfsUri.parse(rawPath);
            SafContentPort safPort = SafContentPort.Global.get();
            if (safPort != null) {
                safPort.writeUtf8(targetUri, content != null ? content : "");
                return;
            }
            throw new IOException("SAF content port unavailable");
        }
        if (scheme != null && !"file".equalsIgnoreCase(scheme)) {
            throw new IOException("Unsupported URI scheme for atomicWrite: " + scheme);
        }
        File target = localFile;
        if (target == null) {
            String raw = uri != null ? uri.toString() : rawPath;
            String normalized = UriNormalizer.normalize(raw);
            if (normalized != null && !normalized.isEmpty()) {
                target = new File(normalized);
            }
        }
        if (target == null) {
            throw new IOException("Unable to resolve local file path for: " + rawPath);
        }
        writeFile(target, content);
    }

    @NonNull
    public static String getExtension(@Nullable String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    @NonNull
    public static String getRelativePath(@Nullable File base, @Nullable File file) {
        if (file == null) {
            return "";
        }
        if (base == null) {
            return file.getName();
        }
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

    private static boolean isValidSingleSegment(@Nullable String segment) {
        if (segment == null || segment.isEmpty() || segment.trim().isEmpty()) {
            return false;
        }
        if (segment.charAt(0) <= ' ' || segment.charAt(segment.length() - 1) <= ' ') {
            return false;
        }
        if (".".equals(segment) || "..".equals(segment) || segment.endsWith(".")) {
            return false;
        }
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c < 0x20 || c == '\0' || c == '/' || c == '\\') {
                return false;
            }
        }
        return true;
    }

    private static File resolveValidatedRelativeTarget(@Nullable File dir, @Nullable String name) throws IOException {
        if (dir == null || name == null || name.isEmpty() || name.trim().isEmpty()) {
            throw new IOException("Invalid directory or path name");
        }
        if (name.charAt(0) <= ' ' || name.charAt(name.length() - 1) <= ' ') {
            throw new IOException("Path cannot start or end with whitespace");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == '\0' || c == '\\') {
                throw new IOException("Path contains invalid characters");
            }
        }
        if (name.startsWith("/") || name.endsWith("/") || name.contains("//")) {
            throw new IOException("Invalid relative path: " + name);
        }
        for (String segment : name.split("/", -1)) {
            if (!isValidSingleSegment(segment)) {
                throw new IOException("Invalid path segment: " + segment);
            }
        }
        String parentCanonical = dir.getCanonicalPath();
        File target = new File(dir, name);
        String targetCanonical = target.getCanonicalPath();
        String prefix = parentCanonical.endsWith(File.separator)
                ? parentCanonical
                : parentCanonical + File.separator;
        if (!targetCanonical.startsWith(prefix)) {
            throw new IOException("Path escapes parent directory: " + name);
        }
        return target;
    }

    @NonNull
    public static File createFile(@Nullable File dir, @Nullable String name) throws IOException {
        File file = resolveValidatedRelativeTarget(dir, name);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create parent directories for: " + name);
        }
        if (file.exists()) {
            throw new IOException("File already exists: " + name);
        }
        if (!file.createNewFile()) {
            throw new IOException("Could not create file: " + name);
        }
        return file;
    }

    public static void createFolder(@Nullable File dir, @Nullable String name) throws IOException {
        File folder = resolveValidatedRelativeTarget(dir, name);
        if (folder.exists()) {
            throw new IOException("Folder already exists: " + name);
        }
        if (!folder.mkdirs()) {
            throw new IOException("Could not create folder: " + name);
        }
    }

    public static boolean deleteRecursive(@Nullable File file) {
        if (file == null || !file.exists()) {
            return false;
        }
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
        // Retry deletion briefly in case a memory-mapped or stream handle on Windows is still settling.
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

    public static boolean copyFile(@Nullable File src, @Nullable File dst,
                                   @Nullable AtomicBoolean isCancelled,
                                   @Nullable CopyProgressListener listener) {
        if (src == null || !src.exists() || dst == null) {
            return false;
        }
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (isCancelled != null && isCancelled.get()) {
                    return false;
                }
                out.write(buffer, 0, read);
                if (listener != null) {
                    listener.onProgress(src, read);
                }
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean copyFile(@Nullable File src, @Nullable File dst) {
        return copyFile(src, dst, null, null);
    }

    public static boolean copyDirectory(@Nullable File src, @Nullable File dst,
                                        @Nullable AtomicBoolean isCancelled,
                                        @Nullable CopyProgressListener listener) {
        if (src == null || !src.isDirectory() || dst == null) {
            return false;
        }
        if (isCancelled != null && isCancelled.get()) {
            return false;
        }
        if (!dst.exists()) {
            dst.mkdirs();
        }
        File[] children = src.listFiles();
        if (children == null) {
            return true;
        }
        for (File child : children) {
            if (isCancelled != null && isCancelled.get()) {
                return false;
            }
            File dstChild = new File(dst, child.getName());
            if (child.isDirectory()) {
                if (!copyDirectory(child, dstChild, isCancelled, listener)) {
                    return false;
                }
            } else {
                if (!copyFile(child, dstChild, isCancelled, listener)) {
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean copyDirectory(@Nullable File src, @Nullable File dst) {
        return copyDirectory(src, dst, null, null);
    }

    @NonNull
    public static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    public static int countFilesInDir(@Nullable File dir) {
        if (dir == null || !dir.isDirectory()) {
            return 0;
        }
        int count = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName();
                if (name.startsWith(".") || "node_modules".equals(name)) {
                    continue;
                }
                if (f.isDirectory()) {
                    count += countFilesInDir(f);
                } else {
                    count++;
                }
            }
        }
        return count;
    }

    @Nullable
    public static File fileFromUri(@Nullable String uri) {
        if (uri == null || uri.trim().isEmpty()) {
            return null;
        }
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
        if (path.length() >= 3 && path.charAt(0) == '/' && Character.isLetter(path.charAt(1)) && path.charAt(2) == ':') {
            path = path.substring(1);
        }
        return new File(path);
    }

    @Nullable
    public static File uriToFile(@Nullable String uri) {
        return fileFromUri(uri);
    }

    @NonNull
    public static File getProjectsDirectory() {
        File dir = StoragePaths.Global.get().projectsDir();
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    @NonNull
    public static String getProjectName(@Nullable File projectDirOrFile) {
        if (projectDirOrFile == null) {
            return "";
        }
        if (projectDirOrFile.isDirectory() && "templates".equalsIgnoreCase(projectDirOrFile.getName())) {
            return "templates";
        }
        File root = findProjectRoot(projectDirOrFile);
        if (root == null) {
            root = resolveProjectRoot(projectDirOrFile);
        }
        File target = root != null
                ? root
                : (projectDirOrFile.isDirectory() ? projectDirOrFile : projectDirOrFile.getParentFile());
        if (target != null) {
            if ("templates".equalsIgnoreCase(target.getName())) {
                return "templates";
            }
            File jsonFile = new File(new File(new File(target, VCODE_DIR), META_DIR), PROJECT_FILE);
            if (!jsonFile.exists()) {
                jsonFile = new File(target, LEGACY_META_FILE);
            }
            if (jsonFile.exists() && jsonFile.isFile()) {
                try {
                    String content = readFile(jsonFile);
                    org.json.JSONObject obj = new org.json.JSONObject(content);
                    String explicitName = obj.optString("name", "").trim();
                    if (explicitName.isEmpty()) {
                        explicitName = obj.optString("projectName", "").trim();
                    }
                    if (!explicitName.isEmpty()) {
                        return explicitName;
                    }
                } catch (Exception ignored) {
                }
            }
            return target.getName();
        }
        return projectDirOrFile.getName();
    }

    @Nullable
    public static File findProjectRoot(@Nullable File file) {
        if (file == null) {
            return null;
        }
        File current = file.isDirectory() ? file : file.getParentFile();
        while (current != null) {
            File vcodeMeta = new File(new File(new File(current, VCODE_DIR), META_DIR), PROJECT_FILE);
            if (vcodeMeta.exists() || new File(current, LEGACY_META_FILE).exists()) {
                return current;
            }
            if (new File(current, "package.json").exists() || new File(current, ".git").exists()) {
                return current;
            }
            current = current.getParentFile();
        }
        return null;
    }

    @Nullable
    public static File resolveProjectRoot(@Nullable File file) {
        if (file == null) {
            return null;
        }
        File projectsDir = StoragePaths.Global.get().projectsDir();
        String filePath = file.getAbsolutePath();
        String pdPath = projectsDir.getAbsolutePath();
        if (filePath.startsWith(pdPath + File.separator)) {
            File candidate = file.getParentFile();
            while (candidate != null) {
                File parent = candidate.getParentFile();
                if (parent != null && parent.getAbsolutePath().equals(pdPath)) {
                    return candidate;
                }
                candidate = parent;
            }
        }
        File discovered = findProjectRoot(file);
        if (discovered != null) {
            return discovered;
        }
        File parent = file.getParentFile();
        return (parent != null && parent.exists()) ? parent : file;
    }
}
