package com.cocode.vcode.ide.core.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * High-performance, thread-safe in-memory document store.
 * Manages active document text buffers, executes incremental string range splices
 * in sub-millisecond time, maintains line offset caches, and delivers immutable snapshots.
 */
public final class DocumentStore {

    private static volatile DocumentStore sInstance;

    private final ConcurrentHashMap<String, DocumentEntry> documents = new ConcurrentHashMap<>();
    private final List<DocumentListener> listeners = new CopyOnWriteArrayList<>();

    private DocumentStore() {
    }

    @NonNull
    public static DocumentStore getInstance() {
        if (sInstance == null) {
            synchronized (DocumentStore.class) {
                if (sInstance == null) {
                    sInstance = new DocumentStore();
                }
            }
        }
        return sInstance;
    }

    /**
     * Canonicalizes a file URI into a standard absolute file path identifier.
     */
    @Nullable
    public static String canonicalize(@Nullable String uri) {
        if (uri == null) return null;
        String clean = uri;
        if (clean.startsWith("file://")) {
            clean = clean.substring(7);
        } else if (clean.startsWith("file:/")) {
            clean = clean.substring(6);
        }
        if (clean.startsWith("/") && clean.length() > 2 && clean.charAt(2) == ':') {
            clean = clean.substring(1);
        }
        try {
            return new File(clean).getAbsolutePath();
        } catch (Exception e) {
            return clean;
        }
    }

    /**
     * Opens or registers a document buffer in the store.
     *
     * @param uri         document URI or path
     * @param languageId  language identifier (e.g. "javascript", "html")
     * @param version     initial version counter
     * @param initialText initial content
     * @return immutable snapshot of the newly opened document
     */
    @NonNull
    public TextSnapshot openDocument(@NonNull String uri,
                                     @Nullable String languageId,
                                     int version,
                                     @Nullable CharSequence initialText) {
        String canonicalUri = canonicalize(uri);
        if (canonicalUri == null) {
            throw new IllegalArgumentException("uri must not be null");
        }

        DocumentEntry entry = new DocumentEntry(canonicalUri, languageId, version, initialText);
        documents.put(canonicalUri, entry);

        TextSnapshot snapshot = entry.getSnapshot();
        notifyDocumentOpened(snapshot);
        return snapshot;
    }

    /**
     * Applies an edit to the specified document buffer, updating the internal text buffer,
     * recalculating line boundary offsets, and returning a structured diff.
     *
     * @param uri         document URI
     * @param version     monotonically increasing document revision
     * @param range       target coordinate range to replace, or null for a full document replace
     * @param rangeLength optional character length of the replaced range
     * @param newText     replacement text
     * @return structured edit diff describing the mutated offset range
     */
    @NonNull
    public EditDiff applyChange(@NonNull String uri,
                                int version,
                                @Nullable LspRange range,
                                int rangeLength,
                                @Nullable String newText) {
        String canonicalUri = canonicalize(uri);
        if (canonicalUri == null) {
            throw new IllegalArgumentException("uri must not be null");
        }

        DocumentEntry entry = documents.get(canonicalUri);
        if (entry == null) {
            // Lazy initialization if document was not explicitly opened beforehand
            entry = new DocumentEntry(canonicalUri, "plaintext", version, "");
            documents.put(canonicalUri, entry);
        }

        EditDiff diff;
        synchronized (entry) {
            diff = entry.applyChange(version, range, rangeLength, newText);
        }

        if (!listeners.isEmpty()) {
            TextSnapshot snapshot = entry.getSnapshot();
            notifyDocumentChanged(snapshot, diff);
        }
        return diff;
    }

    /**
     * Closes and removes the document buffer from the store.
     *
     * @param uri document URI
     * @return true if the document was active and removed, false otherwise
     */
    public boolean closeDocument(@Nullable String uri) {
        String canonicalUri = canonicalize(uri);
        if (canonicalUri == null) return false;

        DocumentEntry removed = documents.remove(canonicalUri);
        if (removed != null) {
            notifyDocumentClosed(canonicalUri);
            return true;
        }
        return false;
    }

    /**
     * Returns an immutable snapshot of the current document buffer.
     * Consecutive calls without intervening edits return the exact same cached instance.
     *
     * @param uri document URI
     * @return immutable snapshot, or null if the document is not active
     */
    @Nullable
    public TextSnapshot getSnapshot(@Nullable String uri) {
        String canonicalUri = canonicalize(uri);
        if (canonicalUri == null) return null;

        DocumentEntry entry = documents.get(canonicalUri);
        if (entry == null) return null;

        synchronized (entry) {
            return entry.getSnapshot();
        }
    }

    /**
     * Checks if the document is currently tracked as active.
     */
    public boolean isDocumentOpen(@Nullable String uri) {
        String canonicalUri = canonicalize(uri);
        return canonicalUri != null && documents.containsKey(canonicalUri);
    }

    /**
     * Returns the current version counter of the document, or -1 if not tracked.
     */
    public int getDocumentVersion(@Nullable String uri) {
        String canonicalUri = canonicalize(uri);
        if (canonicalUri == null) return -1;
        DocumentEntry entry = documents.get(canonicalUri);
        return entry != null ? entry.getVersion() : -1;
    }

    /**
     * Returns the language identifier of the document, or "plaintext" if unknown.
     */
    @NonNull
    public String getLanguageId(@Nullable String uri) {
        String canonicalUri = canonicalize(uri);
        if (canonicalUri == null) return "plaintext";
        DocumentEntry entry = documents.get(canonicalUri);
        return entry != null ? entry.getLanguageId() : "plaintext";
    }

    /**
     * Returns an unmodifiable collection of all canonical active document URIs.
     */
    @NonNull
    public Collection<String> getOpenUris() {
        return Collections.unmodifiableCollection(documents.keySet());
    }

    /**
     * Clears all open document buffers and caches.
     */
    public void clear() {
        documents.clear();
    }

    public void addListener(@NonNull DocumentListener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull DocumentListener listener) {
        listeners.remove(listener);
    }

    private void notifyDocumentOpened(@NonNull TextSnapshot snapshot) {
        for (DocumentListener l : listeners) {
            try {
                l.onDocumentOpened(snapshot);
            } catch (Throwable ignored) {
            }
        }
    }

    private void notifyDocumentChanged(@NonNull TextSnapshot snapshot, @NonNull EditDiff diff) {
        for (DocumentListener l : listeners) {
            try {
                l.onDocumentChanged(snapshot, diff);
            } catch (Throwable ignored) {
            }
        }
    }

    private void notifyDocumentClosed(@NonNull String uri) {
        for (DocumentListener l : listeners) {
            try {
                l.onDocumentClosed(uri);
            } catch (Throwable ignored) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // Inner Document Buffer Representation
    // -------------------------------------------------------------------------

    private static final class DocumentEntry {
        private final String uri;
        private final String languageId;
        private int version;
        private final StringBuilder buffer;
        private OffsetIndexCache offsetIndexCache;
        private TextSnapshot cachedSnapshot;

        DocumentEntry(@NonNull String uri,
                      @Nullable String languageId,
                      int version,
                      @Nullable CharSequence initialText) {
            this.uri = uri;
            this.languageId = (languageId != null && !languageId.isEmpty()) ? languageId : "plaintext";
            this.version = version;
            int initialCapacity = initialText != null ? Math.max(initialText.length() + 64, 128) : 128;
            this.buffer = new StringBuilder(initialCapacity);
            if (initialText != null) {
                this.buffer.append(initialText);
            }
            this.offsetIndexCache = new OffsetIndexCache(this.buffer);
            this.cachedSnapshot = null;
        }

        synchronized int getVersion() {
            return version;
        }

        synchronized String getLanguageId() {
            return languageId;
        }

        @NonNull
        synchronized TextSnapshot getSnapshot() {
            if (cachedSnapshot != null && cachedSnapshot.getVersion() == version) {
                return cachedSnapshot;
            }
            cachedSnapshot = new TextSnapshot(uri, version, languageId, () -> buffer.toString(), offsetIndexCache);
            return cachedSnapshot;
        }

        @NonNull
        synchronized EditDiff applyChange(int newVersion,
                                           @Nullable LspRange range,
                                           int rangeLength,
                                           @Nullable String newText) {
            this.version = newVersion;
            if (cachedSnapshot != null) {
                cachedSnapshot.getText();
                cachedSnapshot = null;
            }
            String textToInsert = (newText != null) ? newText : "";

            if (range == null) {
                // Full buffer replacement
                int oldLength = buffer.length();
                int oldEndRow = offsetIndexCache != null ? offsetIndexCache.getLineCount() - 1 : 0;
                int oldEndCol = 0;
                if (offsetIndexCache != null && oldLength > 0) {
                    LspPosition endPos = offsetIndexCache.toPosition(oldLength);
                    oldEndRow = endPos.line;
                    oldEndCol = endPos.character;
                }
                String deletedText = buffer.toString();
                buffer.setLength(0);
                buffer.append(textToInsert);
                offsetIndexCache = new OffsetIndexCache(buffer);
                return new EditDiff(0, oldLength, textToInsert.length(), textToInsert,
                        0, 0, oldEndRow, oldEndCol, deletedText);
            }

            int startOffset = offsetIndexCache.toOffset(range.start);
            int endOffset = offsetIndexCache.toOffset(range.end);

            if (startOffset < 0) startOffset = 0;
            if (startOffset > buffer.length()) startOffset = buffer.length();

            if (endOffset < startOffset) {
                if (rangeLength > 0) {
                    endOffset = Math.min(startOffset + rangeLength, buffer.length());
                } else {
                    endOffset = startOffset;
                }
            } else if (endOffset > buffer.length()) {
                endOffset = buffer.length();
            }

            int oldLength = endOffset - startOffset;
            String deletedText = (oldLength > 0) ? buffer.substring(startOffset, endOffset) : "";
            buffer.replace(startOffset, endOffset, textToInsert);

            // Recompute zero-copy line offset index across the updated buffer
            offsetIndexCache = offsetIndexCache.update(startOffset, oldLength, textToInsert.length(), textToInsert);

            return new EditDiff(startOffset, oldLength, textToInsert.length(), textToInsert,
                    range.start.line, range.start.character, range.end.line, range.end.character, deletedText);
        }
    }

    /**
     * Structured diff describing an incremental text change.
     */
    public static final class EditDiff {
        public final int startOffset;
        public final int oldLength;
        public final int newLength;
        public final String text;
        public final int startLine;
        public final int startCol;
        public final int oldEndLine;
        public final int oldEndCol;
        public final String deletedText;

        public EditDiff(int startOffset, int oldLength, int newLength, @NonNull String text) {
            this(startOffset, oldLength, newLength, text, 0, 0, 0, 0, "");
        }

        public EditDiff(int startOffset, int oldLength, int newLength, @NonNull String text,
                        int startLine, int startCol, int oldEndLine, int oldEndCol, @NonNull String deletedText) {
            this.startOffset = startOffset;
            this.oldLength = oldLength;
            this.newLength = newLength;
            this.text = text != null ? text : "";
            this.startLine = startLine;
            this.startCol = startCol;
            this.oldEndLine = oldEndLine;
            this.oldEndCol = oldEndCol;
            this.deletedText = deletedText != null ? deletedText : "";
        }

        @NonNull
        @Override
        public String toString() {
            return "EditDiff{" +
                    "startOffset=" + startOffset +
                    ", oldLength=" + oldLength +
                    ", newLength=" + newLength +
                    ", text='" + text + '\'' +
                    ", startLine=" + startLine +
                    ", startCol=" + startCol +
                    ", oldEndLine=" + oldEndLine +
                    ", oldEndCol=" + oldEndCol +
                    '}';
        }
    }

    /**
     * Listener interface for document store mutation events.
     */
    public interface DocumentListener {
        default void onDocumentOpened(@NonNull TextSnapshot snapshot) {}
        default void onDocumentChanged(@NonNull TextSnapshot snapshot, @NonNull EditDiff diff) {}
        default void onDocumentClosed(@NonNull String uri) {}
    }
}
