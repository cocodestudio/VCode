package com.cocode.vcode.ide.core.editor.text;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * The authoritative text model for the VCode code editor.
 *
 * <p>This is a <strong>line-based</strong> representation: text is stored as an ordered list of
 * {@link ContentLine} objects rather than as one giant {@code char[]} or {@code Spannable}.
 * Editing a single line on a 50,000-line file only touches that one line's data — no full-document
 * array shift is required.
 *
 * <p><strong>Key design properties:</strong>
 * <ul>
 *   <li><b>Cumulative length index</b> — a {@code long[]} of running character totals (including
 *       the newline terminator for each line) lets {@link #flatOffset(ContentPosition)} and
 *       {@link #positionAt(int)} run in O(log n) (binary search) rather than O(n) document scan.
 *       The index is rebuilt incrementally from the edit point, not from scratch.</li>
 *   <li><b>Atomic version counter</b> — every mutation bumps {@link #getVersion()}, giving
 *       background threads a cheap "has anything changed since I last checked" mechanism.</li>
 *   <li><b>Read-write lock</b> — the main thread holds the write lock during mutations.
 *       Background analysers take the read lock only long enough to copy the specific line range
 *       they need, then release — they never hold a reference into internal arrays across a
 *       thread-hop.</li>
 *   <li><b>Listener notification</b> — {@link ContentChangeListener}s are notified synchronously
 *       on the mutating thread (always the main thread). Listeners must not perform I/O inline.</li>
 * </ul>
 *
 * <p>This class replaces the standalone {@code OffsetIndexCache} utility and the bolt-on span
 * approach of the prior {@code AppCompatEditText}-based architecture. It is the single source of
 * truth for all text content in the editor.
 *
 * <p><b>Thread safety:</b> All public mutation methods acquire the write lock internally.
 * All public query methods that read multiple lines acquire the read lock internally.
 * Single-line atomic reads ({@link #lineLength}, {@link #charAt}) are lock-free when called
 * from the main thread since no concurrent writer can exist at that point.
 */
public final class Content implements CharSequence {

    // Internal state

    /**
     * The ordered line store. Element {@code i} is the {@code ContentLine} for line {@code i}.
     */
    private final ArrayList<ContentLine> lines = new ArrayList<>();
    /**
     * Incremented on every mutation. Background threads compare against this to detect staleness.
     */
    private final AtomicLong version = new AtomicLong(0L);
    /**
     * Guards all structural mutations and multi-line reads.
     */
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    /**
     * Registered change listeners. {@link CopyOnWriteArrayList} allows listeners to remove
     * themselves inside a callback without a {@link java.util.ConcurrentModificationException}.
     */
    private final CopyOnWriteArrayList<ContentChangeListener> listeners = new CopyOnWriteArrayList<>();
    /**
     * Binary Indexed Tree (Fenwick Tree) storing line lengths including the newline character.
     * bit[i] represents a segment sum of line lengths.
     * 1-indexed for Fenwick operations, but size is up to lines.size().
     */
    private long[] bit;
    /**
     * Parallel Binary Indexed Tree (Fenwick Tree) storing UTF-8 byte lengths of lines,
     * including the 1-byte newline character.
     */
    private int[] utf8Bit;
    private int bitCapacity = 0;
    private volatile int cachedMaxLineLength = -1;

    /**
     * Modification count tracking text mutations for zero-allocation full-text snapshot caching.
     */
    private volatile int modCount = 0;
    private volatile String cachedFullText = null;
    private volatile int cachedTextModCount = -1;
    @Nullable
    private volatile TextTransaction lastTransaction = null;
    @NonNull
    private volatile LineEnding detectedLineEnding = LineEnding.LF;

    /**
     * Per-thread line cursor cache turning sequential {@link #charAt(int)} scans
     * (such as {@link java.util.regex.Pattern#matcher(CharSequence)}) from O(log N) into O(1).
     */
    private final ThreadLocal<CursorCache> cursorCache = new ThreadLocal<CursorCache>() {
        @Override
        protected CursorCache initialValue() {
            return new CursorCache();
        }
    };

    private static final class CursorCache {
        long cachedVersion = -1L;
        int cachedTotalLength = 0;
        int cachedLineIdx = 0;
        int lineStartOffset = 0;
        int lineEndOffset = -1;
        final ContentPosition tempPos = new ContentPosition(0, 0);
    }

    /**
     * Lightweight zero-copy {@link CharSequence} view over a flat slice of {@link Content}.
     */
    private static final class ContentSubSequence implements CharSequence {
        private final Content content;
        private final int start;
        private final int length;

        ContentSubSequence(Content content, int start, int length) {
            this.content = content;
            this.start = start;
            this.length = length;
        }

        @Override
        public int length() {
            return length;
        }

        @Override
        public char charAt(int index) {
            if (index < 0 || index >= length) {
                throw new IndexOutOfBoundsException("Index: " + index + ", length: " + length);
            }
            return content.charAt(start + index);
        }

        @NonNull
        @Override
        public CharSequence subSequence(int subStart, int subEnd) {
            if (subStart < 0 || subEnd < subStart || subEnd > length) {
                throw new IndexOutOfBoundsException(
                        "start: " + subStart + ", end: " + subEnd + ", length: " + length);
            }
            if (subStart == subEnd) {
                return "";
            }
            return new ContentSubSequence(content, start + subStart, subEnd - subStart);
        }

        @NonNull
        @Override
        public String toString() {
            if (length <= 0) {
                return "";
            }
            content.acquireReadLock();
            try {
                int total = (int) (content.bitQuery(content.lines.size()) - 1);
                int sliceStart = Math.max(0, start);
                int sliceEnd = Math.min(total, start + length);
                if (sliceStart >= sliceEnd) {
                    return "";
                }
                return content.getSubstringLocked(sliceStart, sliceEnd);
            } finally {
                content.releaseReadLock();
            }
        }
    }

    // Construction

    public Content() {
        lines.add(new ContentLine());
        rebuildBit();
        cachedMaxLineLength = 0;
    }

    /**
     * Creates a {@code Content} document pre-populated with the given text.
     */
    public Content(String text) {
        loadText(text);
    }

    // Listener management

    /**
     * Off-thread-safe: builds a complete replacement line/index structure without touching
     * this instance's live state. Safe to call from a background thread.
     */
    public static LoadedLines prepareLoad(String text) {
        LineEnding lineEnding = LineEnding.detect(text);
        String normalized = LineEnding.normalizeToLf(text);
        ArrayList<ContentLine> newLines = new ArrayList<>();
        if (normalized.isEmpty()) {
            newLines.add(new ContentLine());
        } else {
            int start = 0;
            for (int i = 0; i < normalized.length(); i++) {
                if (normalized.charAt(i) == '\n') {
                    newLines.add(new ContentLine(normalized.substring(start, i)));
                    start = i + 1;
                }
            }
            newLines.add(new ContentLine(normalized.substring(start)));
        }

        int n = newLines.size();
        int capacity = Math.max(n + 1, 64);
        long[] newBit = new long[capacity];
        int[] newUtf8Bit = new int[capacity];
        int longest = 0;
        for (int i = 0; i < n; i++) {
            ContentLine cl = newLines.get(i);
            int len = cl.length();
            if (len > longest) longest = len;
            newBit[i + 1] += len + 1;
            newUtf8Bit[i + 1] += cl.getUtf8ByteLength() + 1;
            int j = (i + 1) + ((i + 1) & -(i + 1));
            if (j <= n) {
                newBit[j] += newBit[i + 1];
                newUtf8Bit[j] += newUtf8Bit[i + 1];
            }
        }
        return new LoadedLines(newLines, newBit, newUtf8Bit, capacity, longest, lineEnding);
    }

    private static int indexOfNewline(CharSequence s, int fromIndex) {
        for (int i = fromIndex; i < s.length(); i++) {
            if (s.charAt(i) == '\n') return i;
        }
        return -1;
    }


    private static char[] toCharArray(CharSequence s) {
        char[] arr = new char[s.length()];
        for (int i = 0; i < arr.length; i++) arr[i] = s.charAt(i);
        return arr;
    }

    public void addChangeListener(ContentChangeListener listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeChangeListener(ContentChangeListener listener) {
        listeners.remove(listener);
    }

    /**
     * Inserts {@code text} at position {@code (line, column)}.
     *
     * <p>If {@code text} contains newline characters, lines will be split accordingly.
     * The cumulative index is updated incrementally from {@code line} onwards.
     *
     * @param line   Zero-indexed line index; must be in {@code [0, lineCount())}.
     * @param column Zero-indexed column; must be in {@code [0, lineLength(line)]}.
     * @param text   Text to insert. May contain {@code '\n'}. Must not be {@code null}.
     */
    public void insert(int line, int column, CharSequence text) {
        insert(line, column, text, EditOrigin.PROGRAMMATIC, null, null);
    }

    public void insert(int line, int column, CharSequence text, @NonNull EditOrigin origin) {
        insert(line, column, text, origin, null, null);
    }

    /**
     * Inserts {@code text} at {@code (line, column)} tagged with an explicit {@link EditOrigin}
     * and optional pre/post cursor positions for {@link TextTransaction} consumers.
     */
    public void insert(int line, int column, CharSequence text,
                       @NonNull EditOrigin origin,
                       @Nullable ContentPosition beforeCursor,
                       @Nullable ContentPosition afterCursor) {
        if (text == null || text.length() == 0) return;
        CharSequence normalizedText = LineEnding.normalizeToLf(text);
        if (normalizedText.length() == 0) return;
        EditOrigin safeOrigin = origin != null ? origin : EditOrigin.PROGRAMMATIC;
        boolean hasListeners = !listeners.isEmpty();
        int startByte = 0, newEndByte = 0, safeLine = 0, safeCol = 0, startColByte = 0;
        long baseVer = 0L, newVer = 0L;
        lock.writeLock().lock();
        try {
            int oldTotalBytes = 0;
            safeLine = lines.isEmpty() ? 0 : Math.max(0, Math.min(line, lines.size() - 1));
            ContentLine target = lines.isEmpty() ? null : lines.get(safeLine);
            safeCol = target != null ? Math.max(0, Math.min(column, target.length())) : 0;
            if (hasListeners) {
                startColByte = target != null ? target.getUtf8ByteOffset(safeCol) : 0;
                startByte = lines.isEmpty() ? 0 : queryUtf8PrefixSum(safeLine - 1) + startColByte;
                oldTotalBytes = lines.isEmpty() ? 0 : queryUtf8PrefixSum(lines.size() - 1) - 1;
            }
            insertInternal(line, column, normalizedText);
            modCount++;
            cachedFullText = null;
            baseVer = version.get();
            // Bump version inside the write lock so readers holding readLock cannot pair
            // mutated lines with the previous version and reuse a stale CursorCache.
            newVer = version.incrementAndGet();
            if (hasListeners) {
                int newTotalBytes = queryUtf8PrefixSum(lines.size() - 1) - 1;
                newEndByte = startByte + (newTotalBytes - oldTotalBytes);
            }
        } finally {
            lock.writeLock().unlock();
        }
        String insertedStr = normalizedText.toString();
        ContentPosition charEnd = UndoStack.advancePosition(safeLine, safeCol, insertedStr);
        Utf8EditRecord utf8Record = null;
        if (hasListeners) {
            long rc = computeUtf8RowColDelta(safeLine, startColByte, normalizedText);
            int newEndRow = (int) (rc >>> 32);
            int newEndColByte = (int) (rc & 0xFFFFFFFFL);
            utf8Record = new Utf8EditRecord(baseVer, newVer, startByte, startByte, newEndByte,
                    safeLine, startColByte, safeLine, startColByte, newEndRow, newEndColByte);
        }
        ContentPosition resolvedBefore = beforeCursor != null ? beforeCursor : new ContentPosition(safeLine, safeCol);
        ContentPosition resolvedAfter = afterCursor != null ? afterCursor : charEnd;
        TextTransaction tx = new TextTransaction(
                baseVer, newVer, safeOrigin,
                safeLine, safeCol, safeLine, safeCol, charEnd.line, charEnd.column,
                insertedStr, "", utf8Record, resolvedBefore, resolvedAfter);
        this.lastTransaction = tx;
        if (hasListeners) {
            notifyUtf8Edit(baseVer, newVer, startByte, startByte, newEndByte,
                    safeLine, startColByte, safeLine, startColByte,
                    utf8Record.newEndRow, utf8Record.newEndColByte);
            notifyInsert(line, column, normalizedText);
            notifyTransaction(tx);
        }
    }

    /**
     * Deletes the text in {@code [startLine, startColumn) .. [endLine, endColumn)}.
     *
     * <p>If {@code startLine == endLine}, only characters in {@code [startColumn, endColumn)}
     * on that line are removed. If the range spans multiple lines, those lines are merged.
     */
    public void delete(int startLine, int startColumn, int endLine, int endColumn) {
        delete(startLine, startColumn, endLine, endColumn, EditOrigin.PROGRAMMATIC, null, null);
    }

    public void delete(int startLine, int startColumn, int endLine, int endColumn, @NonNull EditOrigin origin) {
        delete(startLine, startColumn, endLine, endColumn, origin, null, null);
    }

    public void delete(int startLine, int startColumn, int endLine, int endColumn,
                       @NonNull EditOrigin origin,
                       @Nullable ContentPosition beforeCursor,
                       @Nullable ContentPosition afterCursor) {
        if (startLine == endLine && startColumn == endColumn) return;
        EditOrigin safeOrigin = origin != null ? origin : EditOrigin.PROGRAMMATIC;
        int deletedLength;
        boolean hasListeners = !listeners.isEmpty();
        int sLine = 0, sCol = 0, sColByte = 0, startByte = 0, eLine = 0, eCol = 0, eColByte = 0, oldEndByte = 0, newEndByte = 0;
        long baseVer = 0L, newVer = 0L;
        String deletedText = "";
        lock.writeLock().lock();
        try {
            int oldTotalBytes = 0;
            if (!lines.isEmpty()) {
                sLine = Math.max(0, Math.min(startLine, lines.size() - 1));
                eLine = Math.max(0, Math.min(endLine, lines.size() - 1));
                sCol = startColumn;
                eCol = endColumn;
                if (sLine > eLine || (sLine == eLine && sCol > eCol)) {
                    int tl = sLine; sLine = eLine; eLine = tl;
                    int tc = sCol; sCol = eCol; eCol = tc;
                }
                ContentLine firstCl = lines.get(sLine);
                ContentLine lastCl = lines.get(eLine);
                sCol = Math.max(0, Math.min(sCol, firstCl.length()));
                eCol = Math.max(0, Math.min(eCol, lastCl.length()));
                if (hasListeners) {
                    sColByte = firstCl.getUtf8ByteOffset(sCol);
                    startByte = queryUtf8PrefixSum(sLine - 1) + sColByte;
                    eColByte = lastCl.getUtf8ByteOffset(eCol);
                    oldEndByte = queryUtf8PrefixSum(eLine - 1) + eColByte;
                    oldTotalBytes = queryUtf8PrefixSum(lines.size() - 1) - 1;
                    int sOff = (int) bitQuery(sLine) + sCol;
                    int eOff = (int) bitQuery(eLine) + eCol;
                    if (eOff > sOff) {
                        deletedText = getSubstringLocked(sOff, eOff);
                    }
                }
            }
            int startOffset = (int) bitQuery(startLine) + startColumn;
            int endOffset = (int) bitQuery(endLine) + endColumn;
            deletedLength = endOffset - startOffset;
            deleteInternal(startLine, startColumn, endLine, endColumn);
            modCount++;
            cachedFullText = null;
            baseVer = version.get();
            newVer = version.incrementAndGet();
            if (hasListeners) {
                int newTotalBytes = queryUtf8PrefixSum(lines.size() - 1) - 1;
                newEndByte = oldEndByte + (newTotalBytes - oldTotalBytes);
                if (startByte > newEndByte) {
                    startByte = Math.max(0, newEndByte);
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
        Utf8EditRecord utf8Record = null;
        if (hasListeners) {
            int clampedNewColByte = Math.min(sColByte, Math.max(0, newEndByte - startByte + sColByte));
            utf8Record = new Utf8EditRecord(baseVer, newVer, startByte, oldEndByte, newEndByte,
                    sLine, sColByte, eLine, eColByte, sLine, clampedNewColByte);
        }
        ContentPosition resolvedBefore = beforeCursor != null ? beforeCursor : new ContentPosition(eLine, eCol);
        ContentPosition resolvedAfter = afterCursor != null ? afterCursor : new ContentPosition(sLine, sCol);
        TextTransaction tx = new TextTransaction(
                baseVer, newVer, safeOrigin,
                sLine, sCol, eLine, eCol, sLine, sCol,
                "", deletedText, utf8Record, resolvedBefore, resolvedAfter);
        this.lastTransaction = tx;
        if (hasListeners) {
            notifyUtf8Edit(baseVer, newVer, startByte, oldEndByte, newEndByte,
                    sLine, sColByte, eLine, eColByte, sLine, utf8Record.newEndColByte);
            notifyDelete(startLine, startColumn, endLine, endColumn, deletedLength);
            notifyTransaction(tx);
        }
    }

    /**
     * Replaces the text in {@code [startLine, startColumn) .. [endLine, endColumn)} with
     * {@code newText}. Equivalent to {@code delete(...)} followed by {@code insert(...)}.
     */
    public void replace(int startLine, int startColumn, int endLine, int endColumn,
                        CharSequence newText) {
        replace(startLine, startColumn, endLine, endColumn, newText, EditOrigin.PROGRAMMATIC, null, null);
    }

    public void replace(int startLine, int startColumn, int endLine, int endColumn,
                        CharSequence newText, @NonNull EditOrigin origin) {
        replace(startLine, startColumn, endLine, endColumn, newText, origin, null, null);
    }

    public void replace(int startLine, int startColumn, int endLine, int endColumn,
                        CharSequence newText,
                        @NonNull EditOrigin origin,
                        @Nullable ContentPosition beforeCursor,
                        @Nullable ContentPosition afterCursor) {
        int deletedLength;
        CharSequence safeNewText = LineEnding.normalizeToLf(newText);
        EditOrigin safeOrigin = origin != null ? origin : EditOrigin.PROGRAMMATIC;
        boolean hasListeners = !listeners.isEmpty();
        int sLine = 0, sCol = 0, sColByte = 0, startByte = 0, eLine = 0, eCol = 0, eColByte = 0, oldEndByte = 0, newEndByte = 0;
        long baseVer = 0L, newVer = 0L;
        String deletedText = "";
        lock.writeLock().lock();
        try {
            int oldTotalBytes = 0;
            if (!lines.isEmpty()) {
                sLine = Math.max(0, Math.min(startLine, lines.size() - 1));
                eLine = Math.max(0, Math.min(endLine, lines.size() - 1));
                sCol = startColumn;
                eCol = endColumn;
                if (sLine > eLine || (sLine == eLine && sCol > eCol)) {
                    int tl = sLine; sLine = eLine; eLine = tl;
                    int tc = sCol; sCol = eCol; eCol = tc;
                }
                ContentLine firstCl = lines.get(sLine);
                ContentLine lastCl = lines.get(eLine);
                sCol = Math.max(0, Math.min(sCol, firstCl.length()));
                eCol = Math.max(0, Math.min(eCol, lastCl.length()));
                if (hasListeners) {
                    sColByte = firstCl.getUtf8ByteOffset(sCol);
                    startByte = queryUtf8PrefixSum(sLine - 1) + sColByte;
                    eColByte = lastCl.getUtf8ByteOffset(eCol);
                    oldEndByte = queryUtf8PrefixSum(eLine - 1) + eColByte;
                    oldTotalBytes = queryUtf8PrefixSum(lines.size() - 1) - 1;
                    int sOff = (int) bitQuery(sLine) + sCol;
                    int eOff = (int) bitQuery(eLine) + eCol;
                    if (eOff > sOff) {
                        deletedText = getSubstringLocked(sOff, eOff);
                    }
                }
            }
            int startOffset = (int) bitQuery(startLine) + startColumn;
            int endOffset = (int) bitQuery(endLine) + endColumn;
            deletedLength = endOffset - startOffset;
            deleteInternal(startLine, startColumn, endLine, endColumn);
            insertInternal(startLine, startColumn, safeNewText);
            modCount++;
            cachedFullText = null;
            baseVer = version.get();
            newVer = version.incrementAndGet();
            if (hasListeners) {
                int newTotalBytes = queryUtf8PrefixSum(lines.size() - 1) - 1;
                newEndByte = oldEndByte + (newTotalBytes - oldTotalBytes);
                if (startByte > newEndByte) {
                    startByte = Math.max(0, newEndByte);
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
        String insertedStr = safeNewText.toString();
        ContentPosition newEndPos = UndoStack.advancePosition(sLine, sCol, insertedStr);
        Utf8EditRecord utf8Record = null;
        if (hasListeners) {
            long rc = computeUtf8RowColDelta(sLine, sColByte, safeNewText);
            int newEndRow = (int) (rc >>> 32);
            int newEndColByte = (int) (rc & 0xFFFFFFFFL);
            utf8Record = new Utf8EditRecord(baseVer, newVer, startByte, oldEndByte, newEndByte,
                    sLine, sColByte, eLine, eColByte, newEndRow, newEndColByte);
        }
        ContentPosition resolvedBefore = beforeCursor != null ? beforeCursor : new ContentPosition(eLine, eCol);
        ContentPosition resolvedAfter = afterCursor != null ? afterCursor : newEndPos;
        TextTransaction tx = new TextTransaction(
                baseVer, newVer, safeOrigin,
                sLine, sCol, eLine, eCol, newEndPos.line, newEndPos.column,
                insertedStr, deletedText, utf8Record, resolvedBefore, resolvedAfter);
        this.lastTransaction = tx;
        if (hasListeners) {
            notifyUtf8Edit(baseVer, newVer, startByte, oldEndByte, newEndByte,
                    sLine, sColByte, eLine, eColByte,
                    utf8Record.newEndRow, utf8Record.newEndColByte);
            // Notify listeners of the atomic replacement once both delete and insert have settled
            notifyReplace(startLine, startColumn, endLine, endColumn, Math.max(0, deletedLength), safeNewText);
            notifyTransaction(tx);
        }
    }

    /**
     * Replaces the entire document content with {@code text} without notifying listeners per-edit.
     * Used when loading a new file. Resets the version counter.
     */
    public void loadText(String text) {
        LineEnding lineEnding = LineEnding.detect(text);
        String normalized = LineEnding.normalizeToLf(text);
        lock.writeLock().lock();
        try {
            lines.clear();
            if (normalized.isEmpty()) {
                lines.add(new ContentLine());
            } else {
                // Split on '\n', keeping each segment as a ContentLine
                int start = 0;
                for (int i = 0; i < normalized.length(); i++) {
                    if (normalized.charAt(i) == '\n') {
                        lines.add(new ContentLine(normalized.substring(start, i)));
                        start = i + 1;
                    }
                }
                // Last line (no trailing newline)
                lines.add(new ContentLine(normalized.substring(start)));
            }
            detectedLineEnding = lineEnding;
            rebuildBit();
            modCount++;
            cachedFullText = null;
            version.incrementAndGet();
        } finally {
            lock.writeLock().unlock();
        }
    }


    /**
     * Applies a {@link LoadedLines} built via {@link #prepareLoad}, in place, preserving this
     * Content instance's identity (and therefore any listeners already registered on it).
     */
    public void applyLoaded(LoadedLines loaded) {
        lock.writeLock().lock();
        try {
            lines.clear();
            lines.addAll(loaded.lines);
            bit = loaded.bit;
            utf8Bit = loaded.utf8Bit;
            bitCapacity = loaded.bitCapacity;
            cachedMaxLineLength = loaded.longestLineLength;
            detectedLineEnding = loaded.lineEnding != null ? loaded.lineEnding : LineEnding.LF;
            modCount++;
            cachedFullText = null;
            version.incrementAndGet();
        } finally {
            lock.writeLock().unlock();
        }
    }

    @NonNull
    public LineEnding getLineEnding() {
        return detectedLineEnding;
    }

    public void setLineEnding(@Nullable LineEnding lineEnding) {
        this.detectedLineEnding = lineEnding != null ? lineEnding : LineEnding.LF;
    }

    /**
     * Returns the total number of lines (always at least 1).
     */
    public int lineCount() {
        return lines.size();
    }

    /**
     * Returns the length of the specified line in characters (excluding the newline terminator).
     * Must be called with the read lock held if on a background thread.
     */
    public int lineLength(int line) {
        return lines.get(line).length();
    }

    /**
     * Alias for {@link #lineLength(int)}.
     */
    public int getLineLength(int line) {
        return lineLength(line);
    }

    /**
     * Returns the character at {@code (line, column)}.
     * Must be called with the read lock held if on a background thread.
     */
    public char charAt(int line, int column) {
        return lines.get(line).charAt(column);
    }

    /**
     * Copies the characters of the specified line into {@code dest}.
     * {@code dest} must have capacity at least {@code lineLength(line)}.
     *
     * @return the number of characters copied.
     */

    public int getLineChars(int line, int start, int end, char[] dest) {
        lock.readLock().lock();
        try {
            ContentLine cl = lines.get(line);
            int len = cl.length();
            int actualStart = Math.max(0, Math.min(len, start));
            int actualEnd = Math.max(0, Math.min(len, end));
            int count = actualEnd - actualStart;
            if (count > 0 && dest.length >= count) {
                cl.getChars(actualStart, actualEnd, dest, 0);
            }
            return count;
        } finally {
            lock.readLock().unlock();
        }
    }

    public int getLineChars(int line, char[] dest) {
        lock.readLock().lock();
        try {
            ContentLine cl = lines.get(line);
            int len = cl.length();
            if (dest.length >= len) {
                cl.getChars(0, len, dest, 0);
                return len;
            }
            return 0;
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Returns the {@link ContentLine} for the given line index.
     *
     * <p><strong>Warning:</strong> the returned object is a live reference into the internal
     * line store. The caller must not retain this reference across a thread-hop or beyond the
     * enclosing read-lock section. Background threads should use {@link #getLineCopy(int)}
     * instead.
     */
    public ContentLine getLine(int line) {
        return lines.get(line);
    }

    /**
     * Returns an independent {@link String} copy of the specified line.
     * Safe to use on background threads without holding the read lock after this call returns
     * (the returned {@code String} is immutable).
     */
    public String getLineCopy(int line) {
        lock.readLock().lock();
        try {
            return lines.get(line).toLineString();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Converts a {@link ContentPosition} to a flat (absolute) character offset within the
     * entire document, counting newlines as single characters.
     *
     * <p>O(1) via the cumulative length index.
     */
    public int flatOffset(ContentPosition pos) {
        return flatOffset(pos.line, pos.column);
    }

    /**
     * Converts raw {@code (line, column)} coordinates to a flat character offset without allocating
     * a {@link ContentPosition}.
     */
    public int flatOffset(int line, int col) {
        lock.readLock().lock();
        try {
            int lineIdx = Math.max(0, Math.min(line, lines.size() - 1));
            int safeCol = Math.max(0, Math.min(col, lines.get(lineIdx).length()));
            return (int) bitQuery(lineIdx) + safeCol;
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Converts a flat character offset into a {@link ContentPosition}.
     *
     * <p>O(log n) via binary search on the cumulative length array.
     *
     * @param offset Flat offset in {@code [0, totalLength()]}.
     */
    /**
     * Resolves the flat character offset into line and column coordinates, storing the result in
     * the provided {@link ContentPosition} without heap allocations.
     *
     * <p>Runs in O(log n) time via binary search on the Fenwick tree.
     *
     * @param offset Flat character offset in {@code [0, totalLength()]}.
     * @param outPos Target position holder to mutate in place.
     */
    public void positionAt(int offset, @NonNull ContentPosition outPos) {
        lock.readLock().lock();
        try {
            positionAtLocked(offset, outPos);
        } finally {
            lock.readLock().unlock();
        }
    }

    private void positionAtLocked(int offset, @NonNull ContentPosition outPos) {
        if (offset <= 0) {
            if (outPos != ContentPosition.ZERO) {
                outPos.set(0, 0);
            }
            return;
        }
        int lineCount = lines.size();
        long total = bitQuery(lineCount) - 1;
        if (offset >= total) {
            int lastLine = lineCount - 1;
            outPos.set(lastLine, lines.get(lastLine).length());
            return;
        }

        int index = 0;
        long currentSum = 0;
        int highestOneBit = Integer.highestOneBit(lineCount);

        for (int i = highestOneBit; i > 0; i >>= 1) {
            int next = index + i;
            if (next <= lineCount && currentSum + bit[next] <= offset) {
                index = next;
                currentSum += bit[index];
            }
        }

        int line = index;
        int col = offset - (int) currentSum;
        if (line >= lineCount) {
            line = lineCount - 1;
            col = lines.get(line).length();
        } else {
            col = Math.min(col, lines.get(line).length());
        }
        outPos.set(line, col);
    }

    public ContentPosition positionAt(int offset) {
        if (offset <= 0) return ContentPosition.ZERO;
        ContentPosition pos = new ContentPosition(0, 0);
        positionAt(offset, pos);
        return pos;
    }

    public ContentPosition getPositionFromOffset(int offset) {
        return positionAt(offset);
    }

    public void getPositionFromOffset(int offset, @NonNull ContentPosition outPos) {
        positionAt(offset, outPos);
    }

    @Override
    public int length() {
        return totalLength();
    }

    @Override
    public char charAt(int index) {
        lock.readLock().lock();
        try {
            CursorCache cache = cursorCache.get();
            long currentVersion = version.get();
            int lineCount = lines.size();

            if (cache.cachedVersion == currentVersion) {
                int total = cache.cachedTotalLength;
                if (index < 0 || index >= total) {
                    throw new IndexOutOfBoundsException("Index: " + index + ", length: " + total);
                }
                if (index >= cache.lineStartOffset && index <= cache.lineEndOffset) {
                    ContentLine line = lines.get(cache.cachedLineIdx);
                    int col = index - cache.lineStartOffset;
                    return col < line.length() ? line.charAt(col) : '\n';
                }
                int nextLineIdx = cache.cachedLineIdx + 1;
                if (nextLineIdx < lineCount) {
                    int nextStart = cache.lineEndOffset + 1;
                    ContentLine nextLine = lines.get(nextLineIdx);
                    int nextEnd = nextStart + nextLine.length();
                    if (index >= nextStart && index <= nextEnd) {
                        cache.cachedLineIdx = nextLineIdx;
                        cache.lineStartOffset = nextStart;
                        cache.lineEndOffset = nextEnd;
                        int col = index - nextStart;
                        return col < nextLine.length() ? nextLine.charAt(col) : '\n';
                    }
                }
                if (index < cache.lineStartOffset && cache.cachedLineIdx > 0) {
                    int prevIdx = cache.cachedLineIdx - 1;
                    ContentLine prevLine = lines.get(prevIdx);
                    int prevLen = prevLine.length();
                    int prevStart = cache.lineStartOffset - (prevLen + 1);
                    int prevEnd = cache.lineStartOffset - 1;
                    if (index >= prevStart && index <= prevEnd) {
                        cache.cachedLineIdx = prevIdx;
                        cache.lineStartOffset = prevStart;
                        cache.lineEndOffset = prevEnd;
                        return (index == prevEnd) ? '\n' : prevLine.charAt(index - prevStart);
                    }
                }
            } else {
                int total = (int) (bitQuery(lineCount) - 1);
                cache.cachedVersion = currentVersion;
                cache.cachedTotalLength = total;
                cache.lineEndOffset = -1;
                if (index < 0 || index >= total) {
                    throw new IndexOutOfBoundsException("Index: " + index + ", length: " + total);
                }
            }

            positionAtLocked(index, cache.tempPos);
            int lineIdx = cache.tempPos.line;
            int col = cache.tempPos.column;
            ContentLine line = lines.get(lineIdx);
            cache.cachedLineIdx = lineIdx;
            cache.lineStartOffset = index - col;
            cache.lineEndOffset = cache.lineStartOffset + line.length();
            return col < line.length() ? line.charAt(col) : '\n';
        } finally {
            lock.readLock().unlock();
        }
    }

    @NonNull
    @Override
    public CharSequence subSequence(int start, int end) {
        int total = totalLength();
        if (start < 0 || end < start || end > total) {
            throw new IndexOutOfBoundsException("start: " + start + ", end: " + end + ", length: " + total);
        }
        if (start == end) {
            return "";
        }
        return new ContentSubSequence(this, start, end - start);
    }

    @NonNull
    @Override
    public String toString() {
        return getText();
    }

    /**
     * Returns the full document text serialized with this document's detected {@link LineEnding}.
     */
    @NonNull
    public String toFullTextWithLineEnding() {
        return toString(detectedLineEnding);
    }

    /**
     * Returns the full document text joining lines with the requested {@link LineEnding}.
     */
    @NonNull
    public String toString(@Nullable LineEnding lineEnding) {
        LineEnding effective = lineEnding != null ? lineEnding : LineEnding.LF;
        if (effective == LineEnding.LF) {
            return getText();
        }
        String sep = effective.getSequence();
        lock.readLock().lock();
        try {
            int n = lines.size();
            int total = (int) (bitQuery(n) - 1);
            int extra = Math.max(0, n - 1) * (sep.length() - 1);
            StringBuilder sb = new StringBuilder(Math.max(0, total + extra));
            for (int i = 0; i < n; i++) {
                lines.get(i).appendTo(sb);
                if (i < n - 1) {
                    sb.append(sep);
                }
            }
            return sb.toString();
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Captures a consistent, immutable line-array snapshot of this document under the read lock
     * without concatenating all lines into a full-document {@link String} on the calling thread.
     */
    @NonNull
    public ContentSnapshot snapshot() {
        lock.readLock().lock();
        try {
            int n = lines.size();
            String[] lineTexts = new String[n];
            int[] lineStarts = new int[n];
            int offset = 0;
            for (int i = 0; i < n; i++) {
                lineStarts[i] = offset;
                String s = lines.get(i).toLineString();
                lineTexts[i] = s;
                offset += s.length() + (i < n - 1 ? 1 : 0);
            }
            String existingFull = (cachedTextModCount == modCount) ? cachedFullText : null;
            return new ContentSnapshot(lineTexts, lineStarts, offset, version.get(), existingFull);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Converts a (line, column) coordinate into an absolute UTF-8 byte offset across the document,
     * accounting for incremental UTF-8 byte lengths and 1-byte newline delimiters.
     *
     * @param line 0-indexed line number
     * @param col 0-indexed UTF-16 column offset
     * @return absolute UTF-8 byte offset in the document
     */
    public int getUtf8ByteOffset(int line, int col) {
        lock.readLock().lock();
        try {
            if (lines.isEmpty()) return 0;
            int clampedLine = Math.max(0, Math.min(line, lines.size() - 1));
            ContentLine cl = lines.get(clampedLine);
            int clampedCol = Math.max(0, Math.min(col, cl.length()));
            return queryUtf8PrefixSum(clampedLine - 1) + cl.getUtf8ByteOffset(clampedCol);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Returns the total character count of the document, counting every newline as 1 character.
     * This is the flat offset of the position just past the last character.
     */
    public int totalLength() {
        lock.readLock().lock();
        try {
            return (int) (bitQuery(lines.size()) - 1);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Materialises the entire document as a {@link String}.
     *
     * <p>Avoid calling this in hot paths (per-keystroke) — it allocates a full copy of the
     * document. Prefer line-by-line reads via {@link #getLineCopy(int)} or {@link #getLineChars}.
     * This method is intentionally only called for file-save operations and full-document
     * search operations, neither of which is per-keystroke.
     */
    private String buildFullText() {
        int total = (int) (bitQuery(lines.size()) - 1);
        StringBuilder sb = new StringBuilder(Math.max(0, total));
        for (int i = 0; i < lines.size(); i++) {
            ContentLine cl = lines.get(i);
            cl.appendTo(sb);
            if (i < lines.size() - 1) sb.append('\n');
        }
        return sb.toString();
    }

    /**
     * Materialises the entire document as a {@link String}.
     *
     * <p>Caches the resulting string by {@code modCount}, guaranteeing zero allocations
     * for repeated calls when the document has not mutated.
     */
    public String getText() {
        lock.readLock().lock();
        try {
            if (cachedTextModCount == modCount && cachedFullText != null) {
                return cachedFullText;
            }
            cachedFullText = buildFullText();
            cachedTextModCount = modCount;
            return cachedFullText;
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Returns the modification count, incremented on every structural edit.
     */
    public int getModCount() {
        return modCount;
    }

    /**
     * Efficiently extracts a sub-region of the document without materializing the whole text.
     * Used heavily by the IME InputConnection to retrieve text context.
     */
    public String getSubstring(int startFlat, int endFlat) {
        if (startFlat >= endFlat) return "";
        lock.readLock().lock();
        try {
            int total = (int) (bitQuery(lines.size()) - 1);
            if (startFlat < 0) startFlat = 0;
            if (endFlat > total) endFlat = total;
            if (startFlat >= endFlat) return "";
            return getSubstringLocked(startFlat, endFlat);
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Caller must hold {@link #lock}'s read lock with clamped {@code 0 <= startFlat < endFlat <= total}. */
    private String getSubstringLocked(int startFlat, int endFlat) {
        ContentPosition startPos = new ContentPosition(0, 0);
        ContentPosition endPos = new ContentPosition(0, 0);
        positionAtLocked(startFlat, startPos);
        positionAtLocked(endFlat, endPos);

        int len = endFlat - startFlat;
        StringBuilder sb = new StringBuilder(len);

        if (startPos.line == endPos.line) {
            ContentLine cl = lines.get(startPos.line);
            cl.appendTo(sb, startPos.column, endPos.column);
        } else {
            ContentLine cl = lines.get(startPos.line);
            cl.appendTo(sb, startPos.column, cl.length());
            sb.append('\n');
            for (int i = startPos.line + 1; i < endPos.line; i++) {
                ContentLine line = lines.get(i);
                line.appendTo(sb);
                sb.append('\n');
            }
            ContentLine endCl = lines.get(endPos.line);
            if (endPos.column > 0) {
                endCl.appendTo(sb, 0, endPos.column);
            }
        }
        return sb.toString();
    }

    /**
     * Returns the longest line length (in characters) across the entire document.
     * Used by the renderer to compute the horizontal scroll extent.
     *
     * <p>This is computed lazily on demand; the result is O(n) in the number of lines.
     * The renderer caches this and invalidates it via the {@link ContentChangeListener}.
     */
    public int longestLineLength() {
        int cached = cachedMaxLineLength;
        if (cached >= 0) return cached;
        lock.readLock().lock();
        try {
            int max = 0;
            for (int i = 0; i < lines.size(); i++) {
                int len = lines.get(i).length();
                if (len > max) max = len;
            }
            cachedMaxLineLength = max;
            return max;
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Returns the current version stamp. Incremented on every mutation.
     * Background threads compare against this to detect staleness without acquiring any lock.
     */
    public long getVersion() {
        return version.get();
    }

    /**
     * Acquires the read lock. Background threads must call this before accessing internal state
     * and must call {@link #releaseReadLock()} in a {@code finally} block immediately after
     * copying the data they need. <em>Never</em> hold the read lock across a thread-hop.
     */
    public void acquireReadLock() {
        lock.readLock().lock();
    }


    /**
     * Releases a previously acquired read lock.
     */
    public void releaseReadLock() {
        lock.readLock().unlock();
    }

    private void insertInternal(int line, int column, CharSequence text) {
        if (lines.isEmpty()) {
            lines.add(new ContentLine());
        }
        line = Math.max(0, Math.min(line, lines.size() - 1));
        ContentLine targetLine = lines.get(line);
        column = Math.max(0, Math.min(column, targetLine.length()));

        // Find the first '\n' in the inserted text
        int firstNewline = indexOfNewline(text, 0);

        if (firstNewline < 0) {
            // No newline — simple single-line insert
            int oldUtf8Len = targetLine.getUtf8ByteLength();
            char[] src = toCharArray(text);
            targetLine.insert(column, src, 0, src.length);
            bitAdd(line, src.length);
            int utf8Delta = targetLine.getUtf8ByteLength() - oldUtf8Len;
            utf8BitAdd(line, utf8Delta);
            if (cachedMaxLineLength >= 0) {
                cachedMaxLineLength = Math.max(cachedMaxLineLength, targetLine.length());
            }
        } else {
            // There is at least one newline — we need to split the current line and insert new lines
            ContentLine currentLine = targetLine;

            // Capture the tail of the current line (what comes after `column`)
            int tailLen = currentLine.length() - column;
            char[] tail = new char[tailLen];
            if (tailLen > 0) currentLine.getChars(column, column + tailLen, tail, 0);

            // Truncate current line to `column`
            currentLine.delete(column, currentLine.length());
            currentLine.tokenizerEndState = 0;
            currentLine.bracketEndDepth = 0;
            currentLine.markTokensDirty();

            // Insert the part of text before the first '\n' into the current line
            char[] firstPart = toCharArray(text.subSequence(0, firstNewline));
            currentLine.insert(column, firstPart, 0, firstPart.length);

            // Process each subsequent segment between newlines
            int insertPos = line + 1;
            int segStart = firstNewline + 1;
            int nextNewline;
            while ((nextNewline = indexOfNewline(text, segStart)) >= 0) {
                ContentLine newLine = new ContentLine(text.subSequence(segStart, nextNewline));
                lines.add(insertPos, newLine);
                insertPos++;
                segStart = nextNewline + 1;
            }

            // Last segment + the original tail
            ContentLine lastNew = new ContentLine(text.subSequence(segStart, text.length()));
            if (tailLen > 0) lastNew.appendFrom(new ContentLine(tail, 0, tailLen), 0);
            lines.add(insertPos, lastNew);

            rebuildBit();
            cachedMaxLineLength = -1;
        }
    }

    private void deleteInternal(int startLine, int startColumn, int endLine, int endColumn) {
        if (lines.isEmpty()) return;
        startLine = Math.max(0, Math.min(startLine, lines.size() - 1));
        endLine = Math.max(0, Math.min(endLine, lines.size() - 1));
        if (startLine > endLine || (startLine == endLine && startColumn > endColumn)) {
            int tL = startLine; startLine = endLine; endLine = tL;
            int tC = startColumn; startColumn = endColumn; endColumn = tC;
        }

        ContentLine first = lines.get(startLine);
        ContentLine last = lines.get(endLine);
        startColumn = Math.max(0, Math.min(startColumn, first.length()));
        endColumn = Math.max(0, Math.min(endColumn, last.length()));

        if (startLine == endLine) {
            int oldLen = first.length();
            int oldUtf8Len = first.getUtf8ByteLength();
            first.delete(startColumn, endColumn);
            bitAdd(startLine, -(endColumn - startColumn));
            int utf8Delta = first.getUtf8ByteLength() - oldUtf8Len;
            utf8BitAdd(startLine, utf8Delta);
            if (cachedMaxLineLength >= 0 && oldLen >= cachedMaxLineLength) {
                cachedMaxLineLength = -1;
            }
        } else {
            // Merge startLine and endLine: keep [0, startColumn) from startLine and
            // [endColumn, ...) from endLine.

            // Truncate first line
            first.delete(startColumn, first.length());
            first.tokenizerEndState = 0;
            first.bracketEndDepth = 0;
            first.markTokensDirty();

            // Append the tail of endLine to first
            if (endColumn < last.length()) {
                first.appendFrom(last, endColumn);
            }

            // Remove all intermediate lines and the end line
            lines.subList(startLine + 1, endLine + 1).clear();
            rebuildBit();
            cachedMaxLineLength = -1;
        }
    }

    private void bitAdd(int index, long delta) {
        for (int i = index + 1; i < bit.length; i += i & -i) {
            bit[i] += delta;
        }
    }

    private void utf8BitAdd(int index, int delta) {
        if (delta == 0 || utf8Bit == null) return;
        for (int i = index + 1; i < utf8Bit.length; i += i & -i) {
            utf8Bit[i] += delta;
        }
    }

    public int queryUtf8PrefixSum(int lineIndex) {
        if (lineIndex < 0 || utf8Bit == null) return 0;
        int count = Math.min(lineIndex + 1, lines.size());
        int sum = 0;
        for (int i = count; i > 0; i -= i & -i) {
            sum += utf8Bit[i];
        }
        return sum;
    }

    private long bitQuery(int count) {
        long sum = 0;
        for (int i = count; i > 0; i -= i & -i) {
            sum += bit[i];
        }
        return sum;
    }

    private void rebuildBit() {
        int n = lines.size();
        if (bit == null || bitCapacity < n + 1) {
            bitCapacity = Math.max(n + 1, (bit == null ? 64 : bit.length) * 2);
            bit = new long[bitCapacity];
            utf8Bit = new int[bitCapacity];
        } else {
            java.util.Arrays.fill(bit, 0, n + 1, 0L);
            java.util.Arrays.fill(utf8Bit, 0, n + 1, 0);
        }
        for (int i = 0; i < n; i++) {
            ContentLine cl = lines.get(i);
            bit[i + 1] += cl.length() + 1;
            utf8Bit[i + 1] += cl.getUtf8ByteLength() + 1;
            int j = (i + 1) + ((i + 1) & -(i + 1));
            if (j <= n) {
                bit[j] += bit[i + 1];
                utf8Bit[j] += utf8Bit[i + 1];
            }
        }
    }

    private static int computeUtf8ByteCount(CharSequence s) {
        if (s == null) return 0;
        int len = s.length();
        int bytes = 0;
        for (int i = 0; i < len; i++) {
            bytes += ContentLine.utf8BytesAt(s, i, len);
        }
        return bytes;
    }

    private static long computeUtf8RowColDelta(int startRow, int startColByte, CharSequence s) {
        int row = startRow;
        int colByte = startColByte;
        if (s != null) {
            int len = s.length();
            for (int i = 0; i < len; i++) {
                char c = s.charAt(i);
                if (c == '\n') {
                    row++;
                    colByte = 0;
                } else {
                    colByte += ContentLine.utf8BytesAt(s, i, len);
                }
            }
        }
        return (((long) row) << 32) | (colByte & 0xFFFFFFFFL);
    }

    @Nullable
    public TextTransaction getLastTransaction() {
        return lastTransaction;
    }

    private void notifyTransaction(@NonNull TextTransaction transaction) {
        for (ContentChangeListener l : listeners) {
            l.onTransaction(transaction);
        }
    }

    private void notifyInsert(int line, int col, CharSequence text) {
        for (ContentChangeListener l : listeners) l.onInsert(line, col, text);
    }

    private void notifyDelete(int startLine, int startCol, int endLine, int endCol, int deletedLength) {
        for (ContentChangeListener l : listeners) l.onDelete(startLine, startCol, endLine, endCol, deletedLength);
    }

    private void notifyReplace(int startLine, int startCol, int endLine, int endCol,
                               int deletedLength, CharSequence inserted) {
        for (ContentChangeListener l : listeners) {
            l.onReplace(startLine, startCol, endLine, endCol, deletedLength, inserted);
        }
    }

    private void notifyUtf8Edit(long fromVersion, long toVersion,
                                int startByte, int oldEndByte, int newEndByte,
                                int startRow, int startColByte,
                                int oldEndRow, int oldEndColByte,
                                int newEndRow, int newEndColByte) {
        for (ContentChangeListener l : listeners) {
            l.onUtf8Edit(fromVersion, toVersion, startByte, oldEndByte, newEndByte,
                    startRow, startColByte, oldEndRow, oldEndColByte, newEndRow, newEndColByte);
        }
    }

    public static final class LoadedLines {
        public final int longestLineLength;
        @NonNull
        public final LineEnding lineEnding;
        private final ArrayList<ContentLine> lines;
        private final long[] bit;
        private final int[] utf8Bit;
        private final int bitCapacity;

        private LoadedLines(ArrayList<ContentLine> lines,
                            long[] bit,
                            int[] utf8Bit,
                            int bitCapacity,
                            int longestLineLength,
                            @NonNull LineEnding lineEnding) {
            this.lines = lines;
            this.bit = bit;
            this.utf8Bit = utf8Bit;
            this.bitCapacity = bitCapacity;
            this.longestLineLength = longestLineLength;
            this.lineEnding = lineEnding;
        }
    }

    /**
     * Immutable point-in-time snapshot of {@link Content} suitable for passing to background
     * workers without blocking or allocating a full-document {@link String} on the UI thread.
     */
    public static final class ContentSnapshot implements CharSequence {
        private final String[] lineTexts;
        private final int[] lineStarts;
        private final int totalLength;
        private final long version;
        private volatile String materializedText;

        private ContentSnapshot(String[] lineTexts,
                                int[] lineStarts,
                                int totalLength,
                                long version,
                                @Nullable String existingFullText) {
            this.lineTexts = lineTexts;
            this.lineStarts = lineStarts;
            this.totalLength = Math.max(0, totalLength);
            this.version = version;
            this.materializedText = existingFullText;
        }

        public long getVersion() {
            return version;
        }

        public int lineCount() {
            return lineTexts.length;
        }

        @NonNull
        public String getLine(int line) {
            if (line < 0 || line >= lineTexts.length) return "";
            return lineTexts[line];
        }

        public int lineLength(int line) {
            return (line >= 0 && line < lineTexts.length) ? lineTexts[line].length() : 0;
        }

        public int flatOffset(int line, int col) {
            if (lineTexts.length == 0) return 0;
            int clampedLine = Math.max(0, Math.min(line, lineTexts.length - 1));
            int clampedCol = Math.max(0, Math.min(col, lineTexts[clampedLine].length()));
            return lineStarts[clampedLine] + clampedCol;
        }

        @NonNull
        public ContentPosition positionAt(int offset) {
            if (offset <= 0 || lineTexts.length == 0) return ContentPosition.ZERO;
            if (offset >= totalLength) {
                int last = lineTexts.length - 1;
                return new ContentPosition(last, lineTexts[last].length());
            }
            int idx = Arrays.binarySearch(lineStarts, offset);
            int line = (idx >= 0) ? idx : Math.max(0, -idx - 2);
            int col = Math.min(offset - lineStarts[line], lineTexts[line].length());
            return new ContentPosition(line, col);
        }

        @NonNull
        public com.cocode.vcode.ide.core.lsp.OffsetIndexCache toOffsetIndexCache() {
            return new com.cocode.vcode.ide.core.lsp.OffsetIndexCache(lineStarts, totalLength);
        }

        /**
         * Joins the snapshotted lines into a contiguous String on first demand.
         * Intended to run on background threads rather than the UI thread.
         */
        @NonNull
        public String toText() {
            String cached = materializedText;
            if (cached != null) return cached;
            StringBuilder sb = new StringBuilder(totalLength);
            for (int i = 0; i < lineTexts.length; i++) {
                sb.append(lineTexts[i]);
                if (i < lineTexts.length - 1) sb.append('\n');
            }
            String built = sb.toString();
            materializedText = built;
            return built;
        }

        @Override
        public int length() {
            return totalLength;
        }

        @Override
        public char charAt(int index) {
            if (index < 0 || index >= totalLength) {
                throw new IndexOutOfBoundsException("Index: " + index + ", length: " + totalLength);
            }
            String cached = materializedText;
            if (cached != null) {
                return cached.charAt(index);
            }
            int idx = Arrays.binarySearch(lineStarts, index);
            int line = (idx >= 0) ? idx : Math.max(0, -idx - 2);
            int col = index - lineStarts[line];
            String lineStr = lineTexts[line];
            return (col < lineStr.length()) ? lineStr.charAt(col) : '\n';
        }

        @NonNull
        @Override
        public CharSequence subSequence(int start, int end) {
            if (start < 0 || end < start || end > totalLength) {
                throw new IndexOutOfBoundsException("start: " + start + ", end: " + end + ", length: " + totalLength);
            }
            if (start == end) return "";
            String cached = materializedText;
            if (cached != null) {
                return cached.substring(start, end);
            }
            ContentPosition startPos = positionAt(start);
            ContentPosition endPos = positionAt(end);
            if (startPos.line == endPos.line) {
                return lineTexts[startPos.line].substring(startPos.column, endPos.column);
            }
            StringBuilder sb = new StringBuilder(end - start);
            String first = lineTexts[startPos.line];
            sb.append(first, startPos.column, first.length()).append('\n');
            for (int i = startPos.line + 1; i < endPos.line; i++) {
                sb.append(lineTexts[i]).append('\n');
            }
            String last = lineTexts[endPos.line];
            sb.append(last, 0, Math.min(endPos.column, last.length()));
            return sb.toString();
        }

        @NonNull
        @Override
        public String toString() {
            return toText();
        }
    }
}