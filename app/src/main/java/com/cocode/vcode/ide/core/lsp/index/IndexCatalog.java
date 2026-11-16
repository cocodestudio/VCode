package com.cocode.vcode.ide.core.lsp.index;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Registry of workspace file fingerprints and segment mappings.
 * <p>
 * Stored at {@code .vcode/cache/symbols/catalog.bin}.
 * Enables instant detection of dirty vs clean files via fast timestamp and length checks.
 */
public class IndexCatalog {

    public static final int MAGIC = 0x56434458; // 'VCDX'
    public static final int VERSION = 5;

    public static final class FileFingerprint {
        public final int fileId;
        public final long lastModified;
        public final long fileLength;
        public final int segmentId;

        public FileFingerprint(int fileId, long lastModified, long fileLength, int segmentId) {
            this.fileId = fileId;
            this.lastModified = lastModified;
            this.fileLength = fileLength;
            this.segmentId = segmentId;
        }
    }

    private final Map<String, FileFingerprint> fileToFingerprint = new HashMap<>();
    private final Map<Integer, String> idToPath = new HashMap<>();
    private final Map<String, Integer> pathToId = new HashMap<>();
    private final Map<Integer, Integer> segmentRefCounts = new HashMap<>();
    private int nextFileId = 1;
    private int nextSegmentId = 1;

    public synchronized boolean isFileUpToDate(File file, String relativePath) {
        if (file == null || !file.exists() || relativePath == null) return false;
        FileFingerprint fp = fileToFingerprint.get(relativePath);
        if (fp == null) return false;
        long lastMod = file.lastModified();
        long len = file.length();
        return fp.fileLength == len && (fp.lastModified == lastMod || Math.abs(fp.lastModified - lastMod) <= 1000);
    }

    public synchronized int getOrAssignFileId(String relativePath) {
        if (relativePath == null) return 0;
        FileFingerprint fp = fileToFingerprint.get(relativePath);
        if (fp != null) {
            return fp.fileId;
        }
        String norm = relativePath.replace('\\', '/');
        Integer existing = pathToId.get(relativePath);
        if (existing == null) {
            existing = pathToId.get(norm);
        }
        if (existing != null) {
            return existing;
        }
        int id = nextFileId++;
        idToPath.put(id, relativePath);
        pathToId.put(relativePath, id);
        pathToId.put(norm, id);
        return id;
    }

    public synchronized String getPathForFileId(int fileId) {
        return idToPath.get(fileId);
    }

    public synchronized int recordFile(String relativePath, File file, int segmentId) {
        if (relativePath == null || file == null) return -1;
        String norm = relativePath.replace('\\', '/');
        FileFingerprint prev = fileToFingerprint.get(relativePath);
        if (prev == null) {
            prev = fileToFingerprint.get(norm);
        }
        int prevSegmentId = prev != null ? prev.segmentId : -1;
        if (prevSegmentId > 0 && prevSegmentId != segmentId) {
            decrementSegmentRef(prevSegmentId);
        }
        if (segmentId > 0 && prevSegmentId != segmentId) {
            incrementSegmentRef(segmentId);
        }
        if (!norm.equals(relativePath)) {
            fileToFingerprint.remove(norm);
        }
        int fileId = getOrAssignFileId(relativePath);
        FileFingerprint fp = new FileFingerprint(fileId, file.lastModified(), file.length(), segmentId);
        fileToFingerprint.put(relativePath, fp);
        idToPath.put(fileId, relativePath);
        pathToId.put(relativePath, fileId);
        pathToId.put(norm, fileId);
        return prevSegmentId;
    }

    public synchronized int removeFile(String relativePath) {
        if (relativePath == null) return -1;
        String norm = relativePath.replace('\\', '/');
        FileFingerprint fp = fileToFingerprint.remove(relativePath);
        if (fp == null) {
            fp = fileToFingerprint.remove(norm);
        } else if (!norm.equals(relativePath)) {
            fileToFingerprint.remove(norm);
        }
        int prevSegmentId = -1;
        if (fp != null) {
            prevSegmentId = fp.segmentId;
            decrementSegmentRef(prevSegmentId);
            idToPath.remove(fp.fileId);
        }
        Integer id1 = pathToId.remove(relativePath);
        if (id1 != null) {
            idToPath.remove(id1);
        }
        Integer id2 = pathToId.remove(norm);
        if (id2 != null) {
            idToPath.remove(id2);
        }
        idToPath.entrySet().removeIf(e -> {
            String p = e.getValue();
            return p != null && (p.equals(relativePath) || p.replace('\\', '/').equals(norm) || p.equalsIgnoreCase(relativePath));
        });
        return prevSegmentId;
    }

    public synchronized Set<Integer> removeDirectory(String relativePrefix) {
        if (relativePrefix == null) return Collections.emptySet();
        String prefix = relativePrefix.replace('\\', '/');
        if (!prefix.endsWith("/")) prefix += "/";
        List<String> toRemove = new ArrayList<>();
        for (String path : fileToFingerprint.keySet()) {
            String normPath = path.replace('\\', '/');
            if (normPath.startsWith(prefix) || normPath.equalsIgnoreCase(relativePrefix.replace('\\', '/'))) {
                toRemove.add(path);
            }
        }
        Set<Integer> affectedSegments = new HashSet<>();
        for (String path : toRemove) {
            int segId = removeFile(path);
            if (segId > 0) {
                affectedSegments.add(segId);
            }
        }
        return affectedSegments;
    }

    public synchronized int getSegmentRefCount(int segmentId) {
        return segmentRefCounts.getOrDefault(segmentId, 0);
    }

    public synchronized void removeSegment(int segmentId) {
        if (segmentId <= 0) return;
        segmentRefCounts.remove(segmentId);
        List<String> stalePaths = new ArrayList<>();
        for (Map.Entry<String, FileFingerprint> entry : fileToFingerprint.entrySet()) {
            FileFingerprint fp = entry.getValue();
            if (fp != null && fp.segmentId == segmentId) {
                stalePaths.add(entry.getKey());
            }
        }
        for (String path : stalePaths) {
            removeFile(path);
        }
    }

    private void incrementSegmentRef(int segmentId) {
        if (segmentId <= 0) return;
        segmentRefCounts.put(segmentId, segmentRefCounts.getOrDefault(segmentId, 0) + 1);
    }

    private void decrementSegmentRef(int segmentId) {
        if (segmentId <= 0) return;
        Integer current = segmentRefCounts.get(segmentId);
        if (current == null) return;
        if (current <= 1) {
            segmentRefCounts.remove(segmentId);
        } else {
            segmentRefCounts.put(segmentId, current - 1);
        }
    }

    public synchronized Set<String> getTrackedFiles() {
        return Collections.unmodifiableSet(fileToFingerprint.keySet());
    }

    public synchronized Set<Integer> getTrackedSegmentIds() {
        return new HashSet<>(segmentRefCounts.keySet());
    }

    public synchronized FileFingerprint getFingerprint(String relativePath) {
        return fileToFingerprint.get(relativePath);
    }

    public synchronized int getSegmentId(String relativePath) {
        if (relativePath == null) return -1;
        FileFingerprint fp = fileToFingerprint.get(relativePath);
        if (fp == null) {
            fp = fileToFingerprint.get(relativePath.replace('\\', '/'));
        }
        return fp != null ? fp.segmentId : -1;
    }

    public synchronized int getSegmentIdForFileId(int fileId) {
        if (fileId <= 0) return -1;
        String path = idToPath.get(fileId);
        if (path == null) return -1;
        return getSegmentId(path);
    }

    public synchronized int allocateNextSegmentId() {
        return nextSegmentId++;
    }

    public synchronized void clear() {
        fileToFingerprint.clear();
        idToPath.clear();
        pathToId.clear();
        segmentRefCounts.clear();
        nextFileId = 1;
        nextSegmentId = 1;
    }

    public synchronized void save(File catalogFile) throws IOException {
        if (catalogFile == null) return;
        File parent = catalogFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        File tempFile = new File(parent != null ? parent : catalogFile.getAbsoluteFile().getParentFile(),
                catalogFile.getName() + "." + System.currentTimeMillis() + ".tmp");

        try {
            try (FileOutputStream fos = new FileOutputStream(tempFile);
                 BufferedOutputStream bos = new BufferedOutputStream(fos);
                 DataOutputStream dos = new DataOutputStream(bos)) {

                dos.writeInt(MAGIC);
                dos.writeInt(VERSION);
                dos.writeInt(fileToFingerprint.size());
                dos.writeInt(nextFileId);
                dos.writeInt(nextSegmentId);

                for (Map.Entry<String, FileFingerprint> entry : fileToFingerprint.entrySet()) {
                    dos.writeUTF(entry.getKey());
                    FileFingerprint fp = entry.getValue();
                    dos.writeInt(fp.fileId);
                    dos.writeLong(fp.lastModified);
                    dos.writeLong(fp.fileLength);
                    dos.writeInt(fp.segmentId);
                }

                dos.flush();
                fos.getFD().sync();
            }

            if (!tempFile.renameTo(catalogFile)) {
                if (catalogFile.exists() && catalogFile.delete()) {
                    tempFile.renameTo(catalogFile);
                }
            }
        } finally {
            if (tempFile.exists()) {
                tempFile.delete();
            }
        }
    }

    public static IndexCatalog load(File catalogFile) {
        IndexCatalog catalog = new IndexCatalog();
        if (catalogFile == null || !catalogFile.exists() || catalogFile.length() < 20) {
            return catalog;
        }

        try (FileInputStream fis = new FileInputStream(catalogFile);
             BufferedInputStream bis = new BufferedInputStream(fis);
             DataInputStream dis = new DataInputStream(bis)) {

            int magic = dis.readInt();
            int version = dis.readInt();
            if (magic != MAGIC || version != VERSION) {
                return catalog;
            }

            int count = dis.readInt();
            catalog.nextFileId = dis.readInt();
            catalog.nextSegmentId = dis.readInt();

            for (int i = 0; i < count; i++) {
                String path = dis.readUTF();
                int fileId = dis.readInt();
                long mtime = dis.readLong();
                long length = dis.readLong();
                int segId = dis.readInt();
                FileFingerprint fp = new FileFingerprint(fileId, mtime, length, segId);
                catalog.fileToFingerprint.put(path, fp);
                if (segId > 0) {
                    catalog.incrementSegmentRef(segId);
                }
                catalog.idToPath.put(fileId, path);
                catalog.pathToId.put(path, fileId);
                catalog.pathToId.put(path.replace('\\', '/'), fileId);
            }
        } catch (Exception ignored) {
            catalog.clear();
        }
        return catalog;
    }
}
