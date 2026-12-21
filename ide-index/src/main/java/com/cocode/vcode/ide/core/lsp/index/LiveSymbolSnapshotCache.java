package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Versioned binary snapshot of per-file {@link SymbolEntry} lists stored in app-private
 * workspace cache storage so repeat project opens hydrate the in-memory index
 * without re-reading or re-parsing unchanged source files.
 */
final class LiveSymbolSnapshotCache {

    private static final int MAGIC = 0x56434C53; // "VCLS"
    private static final int VERSION = 1;

    private LiveSymbolSnapshotCache() {
    }

    static boolean tryHydrate(@NonNull File rootDir,
                              @NonNull List<File> candidateFiles,
                              @NonNull LiveOverlayIndex live) {
        if (candidateFiles.isEmpty()) return true;
        File cacheFile = WorkspaceStoragePaths.liveSymbolsFile(rootDir);
        if (!cacheFile.isFile()) return false;

        Map<String, CachedFileRecord> records;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(cacheFile), 32 * 1024))) {
            int magic = in.readInt();
            int version = in.readInt();
            if (magic != MAGIC || version != VERSION) {
                return false;
            }
            int fileCount = in.readInt();
            if (fileCount < 0 || fileCount > 200_000) return false;
            records = new HashMap<>(fileCount * 2);
            for (int i = 0; i < fileCount; i++) {
                String relPath = in.readUTF();
                long lastMod = in.readLong();
                long length = in.readLong();

                int symCount = in.readInt();
                List<SymbolEntry> symbols = new ArrayList<>(Math.max(0, symCount));
                for (int s = 0; s < symCount; s++) {
                    String name = in.readUTF();
                    String uri = in.readUTF();
                    int sLine = in.readInt();
                    int sChar = in.readInt();
                    int eLine = in.readInt();
                    int eChar = in.readInt();
                    int kind = in.readInt();
                    String detail = in.readUTF();
                    LspRange range = new LspRange(new LspPosition(sLine, sChar), new LspPosition(eLine, eChar));
                    symbols.add(new SymbolEntry(name, uri, range, kind, detail));
                }

                records.put(relPath, new CachedFileRecord(lastMod, length, symbols));
            }
        } catch (Throwable ignored) {
            return false;
        }

        boolean allMatched = true;
        for (File file : candidateFiles) {
            if (file == null || !file.isFile()) continue;
            if (live.hasLiveModifiedDocument(file)) continue;
            String absPath = file.getAbsolutePath();
            if (live.fileSymbols.containsKey(absPath)) continue;

            String relPath = SegmentedSymbolStore.getRelativePath(rootDir, file).replace('\\', '/');
            CachedFileRecord rec = records.get(relPath);
            if (rec == null || rec.lastModified != file.lastModified() || rec.length != file.length()) {
                allMatched = false;
                continue;
            }

            List<SymbolEntry> immutableSymbols = Collections.unmodifiableList(rec.symbols);
            live.fileSymbols.put(absPath, immutableSymbols);
            live.invertedIndex.indexFile(absPath, immutableSymbols);
            String canon = LiveOverlayIndex.canonicalizeFilePath(file);
            if (canon != null && !canon.equals(absPath)) {
                live.fileSymbols.putIfAbsent(canon, immutableSymbols);
                live.invertedIndex.indexFile(canon, immutableSymbols);
            }
        }
        return allMatched;
    }

    static void save(@NonNull File rootDir,
                     @NonNull List<File> candidateFiles,
                     @NonNull LiveOverlayIndex live) {
        File cacheFile = WorkspaceStoragePaths.liveSymbolsFile(rootDir);
        File cacheDir = cacheFile.getParentFile();
        if (cacheDir == null || (!cacheDir.exists() && !cacheDir.mkdirs())) return;
        File tmpFile = new File(cacheDir, cacheFile.getName() + "." + Thread.currentThread().getId() + ".tmp");

        try {
            List<File> toWrite = new ArrayList<>(candidateFiles.size());
            for (File f : candidateFiles) {
                if (f != null && f.isFile() && !live.hasLiveModifiedDocument(f)
                        && live.fileSymbols.containsKey(f.getAbsolutePath())) {
                    toWrite.add(f);
                }
            }

            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmpFile), 32 * 1024))) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeInt(toWrite.size());
                for (File f : toWrite) {
                    String absPath = f.getAbsolutePath();
                    String relPath = SegmentedSymbolStore.getRelativePath(rootDir, f).replace('\\', '/');
                    out.writeUTF(relPath);
                    out.writeLong(f.lastModified());
                    out.writeLong(f.length());

                    List<SymbolEntry> symbols = live.fileSymbols.get(absPath);
                    if (symbols == null) symbols = Collections.emptyList();
                    out.writeInt(symbols.size());
                    for (SymbolEntry sym : symbols) {
                        out.writeUTF(sym.name != null ? sym.name : "");
                        out.writeUTF(sym.uri != null ? sym.uri : absPath);
                        LspPosition start = sym.range != null && sym.range.start != null ? sym.range.start : new LspPosition(0, 0);
                        LspPosition end = sym.range != null && sym.range.end != null ? sym.range.end : start;
                        out.writeInt(start.line);
                        out.writeInt(start.character);
                        out.writeInt(end.line);
                        out.writeInt(end.character);
                        out.writeInt(sym.kind);
                        out.writeUTF(sym.detail != null ? sym.detail : "");
                    }
                }
            }

            try {
                Files.move(tmpFile.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ignored) {
                if (!tmpFile.renameTo(cacheFile)) {
                    Files.move(tmpFile.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (Throwable ignored) {
            tmpFile.delete();
        }
    }

    private static final class CachedFileRecord {
        final long lastModified;
        final long length;
        final List<SymbolEntry> symbols;

        CachedFileRecord(long lastModified, long length, List<SymbolEntry> symbols) {
            this.lastModified = lastModified;
            this.length = length;
            this.symbols = symbols;
        }
    }
}
