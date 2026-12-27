package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure-JVM calculator for file and bounded directory properties.
 * Skips symlinks and tracks canonical paths so recursive scans never loop.
 */
public final class FilePropertiesCalculator {

    public static final int MAX_STATS_ENTRIES = 10_000;
    public static final long MAX_LINE_COUNT_BYTES = 5L * 1024L * 1024L;
    private static final int BINARY_PROBE_BYTES = 8 * 1024;

    public static final class FilePropertiesSummary {
        private final String name;
        private final String relativePath;
        private final String absolutePath;
        private final boolean directory;
        private final long sizeBytes;
        private final int lineCount;
        private final int childFileCount;
        private final int childDirCount;
        private final boolean scanTruncated;
        private final long lastModifiedMillis;
        private final boolean readable;
        private final boolean writable;
        private final boolean executable;

        public FilePropertiesSummary(String name,
                                     String relativePath,
                                     String absolutePath,
                                     boolean directory,
                                     long sizeBytes,
                                     int lineCount,
                                     int childFileCount,
                                     int childDirCount,
                                     boolean scanTruncated,
                                     long lastModifiedMillis,
                                     boolean readable,
                                     boolean writable,
                                     boolean executable) {
            this.name = name;
            this.relativePath = relativePath;
            this.absolutePath = absolutePath;
            this.directory = directory;
            this.sizeBytes = sizeBytes;
            this.lineCount = lineCount;
            this.childFileCount = childFileCount;
            this.childDirCount = childDirCount;
            this.scanTruncated = scanTruncated;
            this.lastModifiedMillis = lastModifiedMillis;
            this.readable = readable;
            this.writable = writable;
            this.executable = executable;
        }

        public String getName() {
            return name;
        }

        public String getRelativePath() {
            return relativePath;
        }

        public String getAbsolutePath() {
            return absolutePath;
        }

        public boolean isDirectory() {
            return directory;
        }

        public long getSizeBytes() {
            return sizeBytes;
        }

        public int getLineCount() {
            return lineCount;
        }

        public int getChildFileCount() {
            return childFileCount;
        }

        public int getChildDirCount() {
            return childDirCount;
        }

        public boolean isScanTruncated() {
            return scanTruncated;
        }

        public long getLastModifiedMillis() {
            return lastModifiedMillis;
        }

        public boolean isReadable() {
            return readable;
        }

        public boolean isWritable() {
            return writable;
        }

        public boolean isExecutable() {
            return executable;
        }

        @NonNull
        public String getPermissionsString() {
            return (readable ? "r" : "-") + (writable ? "w" : "-") + (executable ? "x" : "-");
        }
    }

    private FilePropertiesCalculator() {
    }

    @NonNull
    public static FilePropertiesSummary calculate(@Nullable File projectRoot, @NonNull File target) {
        String relPath = FileTreeBuilder.computeRelativePath(projectRoot, target);
        boolean isDir = target.isDirectory();
        long sizeBytes = 0L;
        int lineCount = -1;
        int childFiles = 0;
        int childDirs = 0;
        boolean truncated = false;

        if (isDir) {
            StatsAccumulator acc = new StatsAccumulator(MAX_STATS_ENTRIES);
            Set<String> visitedCanonicals = new HashSet<>();
            scanDirectory(target, visitedCanonicals, acc, true);
            sizeBytes = acc.totalBytes;
            childFiles = acc.fileCount;
            childDirs = acc.dirCount;
            truncated = acc.truncated;
        } else if (target.isFile()) {
            sizeBytes = target.length();
            if (sizeBytes <= MAX_LINE_COUNT_BYTES) {
                lineCount = countTextLines(target);
            }
        }

        return new FilePropertiesSummary(
                target.getName(),
                relPath,
                target.getAbsolutePath(),
                isDir,
                sizeBytes,
                lineCount,
                childFiles,
                childDirs,
                truncated,
                target.lastModified(),
                target.canRead(),
                target.canWrite(),
                target.canExecute()
        );
    }

    private static void scanDirectory(@NonNull File dir,
                                      @NonNull Set<String> visitedCanonicals,
                                      @NonNull StatsAccumulator acc,
                                      boolean isStartRoot) {
        if (acc.truncated) return;
        if (!isStartRoot && isSymbolicLink(dir)) return;
        String canonical = safeCanonicalPath(dir);
        if (!visitedCanonicals.add(canonical)) return;

        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (!acc.tryConsumeEntry()) {
                return;
            }
            if (isSymbolicLink(child)) {
                continue;
            }
            if (child.isDirectory()) {
                acc.dirCount++;
                scanDirectory(child, visitedCanonicals, acc, false);
            } else if (child.isFile()) {
                acc.fileCount++;
                acc.totalBytes += child.length();
            }
        }
    }

    private static int countTextLines(@NonNull File file) {
        byte[] buffer = new byte[BINARY_PROBE_BYTES];
        boolean firstChunk = true;
        int lines = 0;
        long totalRead = 0L;
        int lastByte = -1;
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (firstChunk) {
                    for (int i = 0; i < read; i++) {
                        if (buffer[i] == 0) {
                            return -1;
                        }
                    }
                    firstChunk = false;
                }
                for (int i = 0; i < read; i++) {
                    if (buffer[i] == '\n') {
                        lines++;
                    }
                }
                totalRead += read;
                if (read > 0) {
                    lastByte = buffer[read - 1];
                }
            }
        } catch (IOException ignored) {
            return -1;
        }
        if (totalRead == 0L) {
            return 0;
        }
        if (lastByte != '\n') {
            lines++;
        }
        return lines;
    }

    private static boolean isSymbolicLink(@NonNull File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (Throwable ignored) {
            return false;
        }
    }

    @NonNull
    private static String safeCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException ignored) {
            return file.getAbsolutePath();
        }
    }

    private static final class StatsAccumulator {
        private final int maxEntries;
        private int seen;
        long totalBytes;
        int fileCount;
        int dirCount;
        boolean truncated;

        StatsAccumulator(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        boolean tryConsumeEntry() {
            if (seen >= maxEntries) {
                truncated = true;
                return false;
            }
            seen++;
            return true;
        }
    }
}
