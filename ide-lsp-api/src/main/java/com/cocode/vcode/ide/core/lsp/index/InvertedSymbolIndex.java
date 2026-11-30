package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Compact in-memory inverted symbol index.
 * <p>
 * Maps 32-bit symbol name hashes to primitive postings arrays:
 * {@code symbolNameHash -> int[] { fileId, offset, kind, ... }}.
 * <p>
 * Designed for instant multi-file symbol lookups (< 1 ms latency) with an ultra-low
 * memory footprint (< 1.5 MB for 50,000 symbol occurrences across 500 files).
 */
public class InvertedSymbolIndex {

    /**
     * An immutable representation of a symbol occurrence in the project index.
     */
    public static final class Location {
        public final int fileId;
        public final int offset;
        public final int kind;
        public final String uri;

        public Location(int fileId, int offset, int kind, @Nullable String uri) {
            this.fileId = fileId;
            this.offset = offset;
            this.kind = kind;
            this.uri = uri != null ? uri : "";
        }

        public int getFileId() {
            return fileId;
        }

        public int getOffset() {
            return offset;
        }

        public int getKind() {
            return kind;
        }

        @NonNull
        public String getUri() {
            return uri;
        }

        @NonNull
        public LspLocation toLspLocation(int line, int col, int length) {
            return new LspLocation(uri, line, col, line, col + length);
        }

        @NonNull
        public LspLocation toLspLocation() {
            // Unpack line and column if offset was packed as (line << 16 | col)
            int line = offset >>> 16;
            int col = offset & 0xFFFF;
            if (line == 0 && offset > 0 && col == offset) {
                // Offset was passed as a flat character offset rather than packed line/col
                line = 0;
                col = offset;
            }
            return new LspLocation(uri, new LspRange(new LspPosition(line, col), new LspPosition(line, col)));
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Location)) return false;
            Location location = (Location) o;
            return fileId == location.fileId &&
                    offset == location.offset &&
                    kind == location.kind &&
                    Objects.equals(uri, location.uri);
        }

        @Override
        public int hashCode() {
            return Objects.hash(fileId, offset, kind, uri);
        }

        @NonNull
        @Override
        public String toString() {
            return "Location{fileId=" + fileId + ", uri='" + uri + "', offset=" + offset + ", kind=" + kind + "}";
        }
    }

    private static final int INITIAL_CAPACITY = 1024;
    private static final float LOAD_FACTOR = 0.70f;

    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final ReentrantReadWriteLock.ReadLock readLock = rwLock.readLock();
    private final ReentrantReadWriteLock.WriteLock writeLock = rwLock.writeLock();

    // Primitive open-addressing table for postings: symbolNameHash -> int[] { fileId, offset, kind, ... }
    private int[] tableKeys = new int[INITIAL_CAPACITY];
    private int[][] tableValues = new int[INITIAL_CAPACITY][];
    private boolean[] tableOccupied = new boolean[INITIAL_CAPACITY];
    private int tableSize = 0;
    private int totalOccurrences = 0;

    // Reverse mapping: fileId -> int[] of symbolNameHashes indexed for that file
    private final Map<Integer, int[]> fileToHashes = new ConcurrentHashMap<>();

    // Bi-directional mapping: fileId <-> filePath
    private final Map<Integer, String> idToPath = new ConcurrentHashMap<>();
    private final Map<String, Integer> pathToId = new ConcurrentHashMap<>();
    private final AtomicInteger nextFileId = new AtomicInteger(1);

    public InvertedSymbolIndex() {
    }

    // -------------------------------------------------------------------------
    // File ID Management
    // -------------------------------------------------------------------------

    public int getOrCreateFileId(@NonNull String path) {
        Integer existing = pathToId.get(path);
        if (existing != null) {
            return existing;
        }
        int newId = nextFileId.getAndIncrement();
        Integer prev = pathToId.putIfAbsent(path, newId);
        if (prev != null) {
            return prev;
        }
        idToPath.put(newId, path);
        return newId;
    }

    public int getFileId(@Nullable String path) {
        if (path == null) return -1;
        Integer id = pathToId.get(path);
        return id != null ? id : -1;
    }

    @Nullable
    public String getFilePath(int fileId) {
        return idToPath.get(fileId);
    }

    // -------------------------------------------------------------------------
    // Indexing APIs
    // -------------------------------------------------------------------------

    public void indexSymbol(@NonNull String name, int fileId, int offset, int kind) {
        int hash = name.hashCode();
        indexSymbolHash(hash, fileId, offset, kind);
    }

    public void indexSymbolHash(int hash, int fileId, int offset, int kind) {
        writeLock.lock();
        try {
            int slot = findSlotForInsert(hash);
            int[] current = tableValues[slot];
            if (current == null) {
                tableKeys[slot] = hash;
                tableValues[slot] = new int[]{fileId, offset, kind};
                tableOccupied[slot] = true;
                tableSize++;
                totalOccurrences++;
            } else {
                int oldLen = current.length;
                int[] expanded = Arrays.copyOf(current, oldLen + 3);
                expanded[oldLen] = fileId;
                expanded[oldLen + 1] = offset;
                expanded[oldLen + 2] = kind;
                tableValues[slot] = expanded;
                totalOccurrences++;
            }

            // Record hash for file cleanup
            recordFileHash(fileId, hash);

            if (tableSize >= tableKeys.length * LOAD_FACTOR) {
                rehash(tableKeys.length * 2);
            }
        } finally {
            writeLock.unlock();
        }
    }

    public void indexFile(@NonNull String path, @Nullable List<SymbolEntry> symbols) {
        int fileId = getOrCreateFileId(path);
        indexFile(fileId, path, symbols);
    }

    public void indexFile(int fileId, @NonNull String path, @Nullable List<SymbolEntry> symbols) {
        // Remove old occurrences for this file first
        removeFile(fileId);

        idToPath.put(fileId, path);
        pathToId.put(path, fileId);

        if (symbols == null || symbols.isEmpty()) {
            return;
        }

        for (SymbolEntry s : symbols) {
            if (s == null || s.name == null) continue;
            int offset = 0;
            if (s.range != null && s.range.start != null) {
                offset = (s.range.start.line << 16) | (s.range.start.character & 0xFFFF);
            }
            indexSymbol(s.name, fileId, offset, s.kind);
        }
    }

    public void indexFileEntries(int fileId, @NonNull String path, @Nullable List<IndexSymbolEntry> entries) {
        removeFile(fileId);

        idToPath.put(fileId, path);
        pathToId.put(path, fileId);

        if (entries == null || entries.isEmpty()) {
            return;
        }

        for (IndexSymbolEntry entry : entries) {
            if (entry == null || entry.getName() == null) continue;
            int offset = (entry.getLine() << 16);
            indexSymbol(entry.getName(), fileId, offset, entry.getKind());
        }
    }

    // -------------------------------------------------------------------------
    // Removal & Invalidation
    // -------------------------------------------------------------------------

    public void removeFile(@Nullable String path) {
        if (path == null) return;
        writeLock.lock();
        try {
            Integer fileId = pathToId.remove(path);
            if (fileId != null) {
                idToPath.remove(fileId);
                removeFileLocked(fileId);
            }
        } finally {
            writeLock.unlock();
        }
    }

    public void removeFile(int fileId) {
        writeLock.lock();
        try {
            String path = idToPath.remove(fileId);
            if (path != null) {
                pathToId.remove(path);
            }
            removeFileLocked(fileId);
        } finally {
            writeLock.unlock();
        }
    }

    public void removeDirectory(@Nullable String dirPath) {
        if (dirPath == null) return;
        writeLock.lock();
        try {
            String normDir = dirPath.replace('\\', '/');
            if (!normDir.endsWith("/")) normDir += "/";
            List<String> pathsToRemove = new ArrayList<>();
            for (String p : pathToId.keySet()) {
                String normP = p.replace('\\', '/');
                if (normP.startsWith(normDir) || normP.equals(normDir.substring(0, normDir.length() - 1))) {
                    pathsToRemove.add(p);
                }
            }
            for (String p : pathsToRemove) {
                Integer fileId = pathToId.remove(p);
                if (fileId != null) {
                    idToPath.remove(fileId);
                    removeFileLocked(fileId);
                }
            }
        } finally {
            writeLock.unlock();
        }
    }

    private void removeFileLocked(int fileId) {
        int[] hashes = fileToHashes.remove(fileId);
        if (hashes == null) return;

        for (int hash : hashes) {
            int slot = findSlot(hash);
            if (slot >= 0 && tableOccupied[slot]) {
                int[] arr = tableValues[slot];
                if (arr == null) continue;

                // Count occurrences belonging to other files
                int retainCount = 0;
                for (int i = 0; i < arr.length; i += 3) {
                    if (arr[i] != fileId) {
                        retainCount++;
                    }
                }

                int removed = (arr.length / 3) - retainCount;
                totalOccurrences -= removed;

                if (retainCount == 0) {
                    // All occurrences belonged to this file; delete entry
                    tableOccupied[slot] = false;
                    tableValues[slot] = null;
                    tableSize--;
                    // Clean up probe sequence collision chain
                    cleanupTombstone(slot);
                } else if (retainCount < arr.length / 3) {
                    int[] newArr = new int[retainCount * 3];
                    int dest = 0;
                    for (int i = 0; i < arr.length; i += 3) {
                        if (arr[i] != fileId) {
                            newArr[dest++] = arr[i];
                            newArr[dest++] = arr[i + 1];
                            newArr[dest++] = arr[i + 2];
                        }
                    }
                    tableValues[slot] = newArr;
                }
            }
        }
    }

    public void clear() {
        writeLock.lock();
        try {
            tableKeys = new int[INITIAL_CAPACITY];
            tableValues = new int[INITIAL_CAPACITY][];
            tableOccupied = new boolean[INITIAL_CAPACITY];
            tableSize = 0;
            totalOccurrences = 0;
            fileToHashes.clear();
            idToPath.clear();
            pathToId.clear();
            nextFileId.set(1);
        } finally {
            writeLock.unlock();
        }
    }

    // -------------------------------------------------------------------------
    // Query APIs
    // -------------------------------------------------------------------------

    @NonNull
    public List<Location> findOccurrences(@Nullable String symbolName) {
        if (symbolName == null || symbolName.isEmpty()) {
            return Collections.emptyList();
        }
        return findOccurrencesByHash(symbolName.hashCode());
    }

    @NonNull
    public List<Location> findOccurrencesByHash(int symbolNameHash) {
        readLock.lock();
        try {
            int slot = findSlot(symbolNameHash);
            if (slot < 0 || !tableOccupied[slot]) {
                return Collections.emptyList();
            }
            int[] raw = tableValues[slot];
            if (raw == null || raw.length == 0) {
                return Collections.emptyList();
            }

            int count = raw.length / 3;
            List<Location> results = new ArrayList<>(count);
            for (int i = 0; i < raw.length; i += 3) {
                int fid = raw[i];
                int offset = raw[i + 1];
                int kind = raw[i + 2];
                String path = idToPath.get(fid);
                results.add(new Location(fid, offset, kind, path));
            }
            return results;
        } finally {
            readLock.unlock();
        }
    }

    @NonNull
    public Set<Integer> findCandidateFileIds(@Nullable String symbolName) {
        if (symbolName == null || symbolName.isEmpty()) {
            return Collections.emptySet();
        }
        readLock.lock();
        try {
            int slot = findSlot(symbolName.hashCode());
            if (slot < 0 || !tableOccupied[slot]) {
                return Collections.emptySet();
            }
            int[] raw = tableValues[slot];
            if (raw == null || raw.length == 0) {
                return Collections.emptySet();
            }
            Set<Integer> ids = new HashSet<>();
            for (int i = 0; i < raw.length; i += 3) {
                ids.add(raw[i]);
            }
            return ids;
        } finally {
            readLock.unlock();
        }
    }

    @NonNull
    public Set<String> findCandidateFiles(@Nullable String symbolName) {
        Set<Integer> fileIds = findCandidateFileIds(symbolName);
        if (fileIds.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> paths = new HashSet<>(fileIds.size());
        for (int fid : fileIds) {
            String p = idToPath.get(fid);
            if (p != null) {
                paths.add(p);
            }
        }
        return paths;
    }

    // -------------------------------------------------------------------------
    // Diagnostics & Memory Footprint
    // -------------------------------------------------------------------------

    public int getIndexedSymbolCount() {
        readLock.lock();
        try {
            return tableSize;
        } finally {
            readLock.unlock();
        }
    }

    public int getTotalOccurrences() {
        readLock.lock();
        try {
            return totalOccurrences;
        } finally {
            readLock.unlock();
        }
    }

    public int getIndexedFileCount() {
        return idToPath.size();
    }

    /**
     * Estimates total heap memory consumed in bytes by this inverted index.
     */
    public long estimateMemoryBytes() {
        readLock.lock();
        try {
            long bytes = 0;
            // Primary open-addressing table
            bytes += (long) tableKeys.length * 4;           // int[] keys
            bytes += (long) tableValues.length * 4;         // Object[] references
            bytes += (long) tableOccupied.length;          // boolean[] flags
            for (int[] arr : tableValues) {
                if (arr != null) {
                    bytes += 16 + ((long) arr.length * 4); // Array header + primitive payload
                }
            }

            // Reverse file-to-hashes tracking
            for (int[] hashes : fileToHashes.values()) {
                if (hashes != null) {
                    bytes += 32 + 16 + ((long) hashes.length * 4); // Map node + array
                }
            }

            // Path mappings
            for (String p : idToPath.values()) {
                if (p != null) {
                    bytes += 64 + ((long) p.length() * 2); // Map node + String
                }
            }

            return bytes;
        } finally {
            readLock.unlock();
        }
    }

    // -------------------------------------------------------------------------
    // Internal Primitive Hash Table Helpers
    // -------------------------------------------------------------------------

    private static int spread(int h) {
        h ^= (h >>> 16);
        h *= 0x85ebca6b;
        h ^= (h >>> 13);
        h *= 0xc2b2ae35;
        h ^= (h >>> 16);
        return h;
    }

    private int findSlot(int hash) {
        int mask = tableKeys.length - 1;
        int slot = spread(hash) & mask;
        while (tableOccupied[slot]) {
            if (tableKeys[slot] == hash) {
                return slot;
            }
            slot = (slot + 1) & mask;
        }
        return -1;
    }

    private int findSlotForInsert(int hash) {
        int mask = tableKeys.length - 1;
        int slot = spread(hash) & mask;
        while (tableOccupied[slot]) {
            if (tableKeys[slot] == hash) {
                return slot;
            }
            slot = (slot + 1) & mask;
        }
        return slot;
    }

    private void rehash(int newCapacity) {
        int[] oldKeys = tableKeys;
        int[][] oldValues = tableValues;
        boolean[] oldOccupied = tableOccupied;

        tableKeys = new int[newCapacity];
        tableValues = new int[newCapacity][];
        tableOccupied = new boolean[newCapacity];
        tableSize = 0;

        int mask = newCapacity - 1;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldOccupied[i] && oldValues[i] != null) {
                int hash = oldKeys[i];
                int slot = spread(hash) & mask;
                while (tableOccupied[slot]) {
                    slot = (slot + 1) & mask;
                }
                tableKeys[slot] = hash;
                tableValues[slot] = oldValues[i];
                tableOccupied[slot] = true;
                tableSize++;
            }
        }
    }

    private void cleanupTombstone(int emptySlot) {
        int mask = tableKeys.length - 1;
        int current = (emptySlot + 1) & mask;
        while (tableOccupied[current]) {
            int key = tableKeys[current];
            int naturalSlot = spread(key) & mask;
            // Check if current slot's entry was displaced past emptySlot
            boolean shouldMove = (current > emptySlot)
                    ? (naturalSlot <= emptySlot || naturalSlot > current)
                    : (naturalSlot <= emptySlot && naturalSlot > current);
            if (shouldMove) {
                tableKeys[emptySlot] = key;
                tableValues[emptySlot] = tableValues[current];
                tableOccupied[emptySlot] = true;

                tableOccupied[current] = false;
                tableValues[current] = null;
                emptySlot = current;
            }
            current = (current + 1) & mask;
        }
    }

    private void recordFileHash(int fileId, int hash) {
        fileToHashes.compute(fileId, (id, existing) -> {
            if (existing == null) {
                return new int[]{hash};
            }
            for (int h : existing) {
                if (h == hash) return existing;
            }
            int[] expanded = Arrays.copyOf(existing, existing.length + 1);
            expanded[existing.length] = hash;
            return expanded;
        });
    }
}
