package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.events.DocumentEvent;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.vfs.VfsLifecycleHooks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * High-performance, thread-safe in-memory document store.
 * Manages active document text buffers, executes incremental string range splices
 * in sub-millisecond time, maintains line offset caches, and delivers immutable snapshots.
 */
public final class DocumentStore {

    private static volatile DocumentStore sInstance;

    private final IdeEventBus eventBus;
    private final ConcurrentHashMap<String, DocumentEntry> documents = new ConcurrentHashMap<>();
    private final List<DocumentListener> listeners = new CopyOnWriteArrayList<>();

    public DocumentStore() {
        this(null);
    }

    public DocumentStore(@Nullable IdeEventBus eventBus) {
        this.eventBus = eventBus;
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

    public static void installInstance(@NonNull DocumentStore custom) {
        sInstance = Objects.requireNonNull(custom, "custom");
    }

    public static void resetForTest() {
        sInstance = null;
    }

    @NonNull
    private IdeEventBus activeEventBus() {
        return eventBus != null ? eventBus : IdeEventBus.getInstance();
    }

    /**
     * Canonicalizes a document URI or path into a normalized key ({@code content://} URIs stay
     * verbatim while {@code file:} URIs and filesystem paths resolve to canonical paths).
     */
    @Nullable
    public static String canonicalize(@Nullable String uri) {
        return UriNormalizer.normalize(uri);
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
        if (initialText instanceof Content.ContentSnapshot) {
            return openDocument(uri, languageId, version, (Content.ContentSnapshot) initialText);
        }
        String canonicalUri = UriNormalizer.normalize(uri);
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
     * Opens a document buffer only if {@code uri} is not already registered in the store,
     * ensuring disk fallback reads cannot clobber concurrent unsaved edits.
     */
    @NonNull
    public TextSnapshot openDocumentIfAbsent(@NonNull String uri,
                                             @Nullable String languageId,
                                             int version,
                                             @Nullable CharSequence initialText) {
        String canonicalUri = UriNormalizer.normalize(uri);
        if (canonicalUri == null) {
            throw new IllegalArgumentException("uri must not be null");
        }
        final boolean[] created = {false};
        DocumentEntry entry = documents.computeIfAbsent(canonicalUri, k -> {
            created[0] = true;
            return new DocumentEntry(canonicalUri, languageId, version, initialText);
        });
        TextSnapshot snapshot = entry.getSnapshot();
        if (created[0]) {
            notifyDocumentOpened(snapshot);
        }
        return snapshot;
    }

    /**
     * Opens or registers a document buffer in the store from a lazy snapshot without
     * flattening line arrays into a String on the calling thread.
     *
     * @param uri        document URI or path
     * @param languageId language identifier (e.g. "javascript", "html")
     * @param version    initial version counter
     * @param snapshot   lazy point-in-time content snapshot
     * @return immutable snapshot of the newly opened document
     */
    @NonNull
    public TextSnapshot openDocument(@NonNull String uri,
                                     @Nullable String languageId,
                                     int version,
                                     @NonNull Content.ContentSnapshot snapshot) {
        String canonicalUri = UriNormalizer.normalize(uri);
        if (canonicalUri == null) {
            throw new IllegalArgumentException("uri must not be null");
        }

        DocumentEntry entry = new DocumentEntry(canonicalUri, languageId, version, snapshot);
        documents.put(canonicalUri, entry);

        TextSnapshot snap = entry.getSnapshot();
        notifyDocumentOpened(snap);
        return snap;
    }

    /**
     * Applies a document replacement from a point-in-time {@link Content.ContentSnapshot},
     * deferring full-text String materialization until demanded on a background worker thread.
     *
     * @param uri      document URI
     * @param version  monotonically increasing document revision
     * @param snapshot lazy point-in-time buffer snapshot
     * @return structured edit diff describing the mutated offset range
     */
    @NonNull
    public EditDiff applyChange(@NonNull String uri,
                                int version,
                                @NonNull Content.ContentSnapshot snapshot) {
        String canonicalUri = UriNormalizer.normalize(uri);
        if (canonicalUri == null) {
            throw new IllegalArgumentException("uri must not be null");
        }

        DocumentEntry entry = documents.computeIfAbsent(canonicalUri,
                k -> new DocumentEntry(k, "plaintext", version, snapshot));

        EditDiff diff;
        synchronized (entry) {
            diff = entry.applyChange(version, snapshot);
        }

        if (!listeners.isEmpty()) {
            TextSnapshot textSnapshot = entry.getSnapshot();
            notifyDocumentChanged(textSnapshot, diff);
        }
        return diff;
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
        String canonicalUri = UriNormalizer.normalize(uri);
        if (canonicalUri == null) {
            throw new IllegalArgumentException("uri must not be null");
        }

        // Compute-if-absent keeps concurrent first-edits from overwriting one another's buffers.
        DocumentEntry entry = documents.computeIfAbsent(canonicalUri,
                k -> new DocumentEntry(k, "plaintext", version, ""));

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
        String canonicalUri = UriNormalizer.normalize(uri);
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
        String canonicalUri = UriNormalizer.normalize(uri);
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
        String canonicalUri = UriNormalizer.normalize(uri);
        return canonicalUri != null && documents.containsKey(canonicalUri);
    }

    /**
     * Returns the current version counter of the document, or -1 if not tracked.
     */
    public int getDocumentVersion(@Nullable String uri) {
        String canonicalUri = UriNormalizer.normalize(uri);
        if (canonicalUri == null) return -1;
        DocumentEntry entry = documents.get(canonicalUri);
        return entry != null ? entry.getVersion() : -1;
    }

    /**
     * Returns the language identifier of the document, or "plaintext" if unknown.
     */
    @NonNull
    public String getLanguageId(@Nullable String uri) {
        String canonicalUri = UriNormalizer.normalize(uri);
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
     * Returns a snapshot collection of all open document paths and URIs currently tracked in memory.
     */
    @NonNull
    public Collection<String> getOpenDocumentPaths() {
        return Collections.unmodifiableList(new ArrayList<>(documents.keySet()));
    }

    /**
     * Clears all open document buffers and caches.
     */
    public void clear() {
        documents.clear();
    }

    /**
     * Closes and removes any open document matching the given path or residing inside it
     * (for directory deletions), notifying listeners of closure.
     *
     * @param normalizedDeletedPath canonical path or URI that was deleted
     * @return list of canonical URIs that were closed
     */
    @NonNull
    public List<String> closeOpenDocumentsUnderPath(@Nullable String normalizedDeletedPath) {
        String canonical = UriNormalizer.normalize(normalizedDeletedPath);
        if (canonical == null) {
            return Collections.emptyList();
        }

        List<String> matchedUris = new ArrayList<>();
        for (String uri : documents.keySet()) {
            if (isSameOrChildPath(uri, canonical)) {
                matchedUris.add(uri);
            }
        }

        if (matchedUris.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> closed = new ArrayList<>();
        for (String uri : matchedUris) {
            DocumentEntry removed = documents.remove(uri);
            if (removed != null) {
                notifyDocumentClosed(uri);
                closed.add(uri);
            }
        }
        return closed;
    }

    /**
     * Migrates open document buffers from an old path or URI to a new one.
     * <p>
     * Supports both individual file renames and recursive directory renames, seamlessly
     * preserving all in-memory buffers, lazy snapshots, versions, and unsaved edits.
     *
     * @param oldPathOrUri previous canonical path or URI
     * @param newPathOrUri new canonical path or URI
     */
    public void renameOpenDocuments(@Nullable String oldPathOrUri, @Nullable String newPathOrUri) {
        String canonicalOld = UriNormalizer.normalize(oldPathOrUri);
        String canonicalNew = UriNormalizer.normalize(newPathOrUri);
        if (canonicalOld == null || canonicalNew == null || canonicalOld.equals(canonicalNew)) {
            return;
        }

        List<String> matchedUris = new ArrayList<>();
        for (String uri : documents.keySet()) {
            if (isSameOrChildPath(uri, canonicalOld)) {
                matchedUris.add(uri);
            }
        }

        if (matchedUris.isEmpty()) {
            return;
        }

        for (String oldUri : matchedUris) {
            DocumentEntry oldEntry = documents.remove(oldUri);
            if (oldEntry != null) {
                String newUri = computeRenamedUri(oldUri, canonicalOld, canonicalNew);
                DocumentEntry newEntry = oldEntry.copyWithNewUri(newUri);
                documents.put(newUri, newEntry);
                VfsLifecycleHooks.notifyClearDiagnosticCache(oldUri);
                notifyDocumentRenamed(oldUri, newEntry.getSnapshot());
            }
        }
    }

    public static boolean isSameOrChildPath(@NonNull String path, @NonNull String parent) {
        if (path.equals(parent)) {
            return true;
        }
        int parentLen = parent.length();
        if (parentLen == 0) return false;
        char lastChar = parent.charAt(parentLen - 1);
        if (lastChar == '/' || lastChar == '\\') {
            return path.startsWith(parent);
        }
        if (path.startsWith(parent) && path.length() > parentLen) {
            char nextChar = path.charAt(parentLen);
            return nextChar == '/' || nextChar == '\\';
        }
        return false;
    }

    private static String computeRenamedUri(@NonNull String uri,
                                            @NonNull String oldParent,
                                            @NonNull String newParent) {
        if (uri.equals(oldParent)) {
            return newParent;
        }
        int oldLen = oldParent.length();
        char lastChar = oldParent.charAt(oldLen - 1);
        String suffix = (lastChar == '/' || lastChar == '\\')
                ? uri.substring(oldLen)
                : uri.substring(oldLen + 1);
        char newLastChar = newParent.charAt(newParent.length() - 1);
        String combined;
        if (newLastChar == '/' || newLastChar == '\\') {
            combined = newParent + suffix;
        } else {
            char sep = (uri.indexOf('\\') >= 0 && uri.indexOf('/') < 0) ? '\\' : '/';
            combined = newParent + sep + suffix;
        }
        String normalized = UriNormalizer.normalize(combined);
        return normalized != null ? normalized : combined;
    }

    public void addListener(@NonNull DocumentListener listener) {
        listeners.add(listener);
    }

    public void removeListener(@NonNull DocumentListener listener) {
        listeners.remove(listener);
    }

    /**
     * Broadcasts an external reload event on {@link IdeEventBus} so active editor views
     * bound to the canonicalized path refresh in-place without direct view references.
     */
    public void notifyExternalReload(@Nullable String pathOrUri,
                                     @NonNull String newText,
                                     long version) {
        String canonicalUri = UriNormalizer.normalize(pathOrUri);
        if (canonicalUri == null || canonicalUri.isEmpty()) {
            return;
        }
        activeEventBus().publish(
                new DocumentEvent.DocumentExternalReloadEvent(canonicalUri, newText, version));
    }

    /**
     * Broadcasts an external delete event on {@link IdeEventBus} so active editor views
     * bound to the canonicalized path clear their buffers without resurrecting the file.
     */
    public void notifyExternalDelete(@Nullable String pathOrUri) {
        String canonicalUri = UriNormalizer.normalize(pathOrUri);
        if (canonicalUri == null || canonicalUri.isEmpty()) {
            return;
        }
        activeEventBus().publish(
                new DocumentEvent.DocumentExternalDeleteEvent(canonicalUri));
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

    private void notifyDocumentRenamed(@NonNull String oldUri, @NonNull TextSnapshot newSnapshot) {
        for (DocumentListener l : listeners) {
            try {
                l.onDocumentRenamed(oldUri, newSnapshot);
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
        private Content.ContentSnapshot pendingSnapshot;

        DocumentEntry(@NonNull String uri,
                      @Nullable String languageId,
                      int version,
                      @NonNull Content.ContentSnapshot snapshot) {
            this.uri = uri;
            this.languageId = (languageId != null && !languageId.isEmpty()) ? languageId : "plaintext";
            this.version = version;
            this.buffer = new StringBuilder(0);
            this.pendingSnapshot = snapshot;
            this.offsetIndexCache = snapshot.toOffsetIndexCache();
            this.cachedSnapshot = new TextSnapshot(uri, version, this.languageId, snapshot::toText, this.offsetIndexCache);
        }

        DocumentEntry(@NonNull String uri,
                      @Nullable String languageId,
                      int version,
                      @Nullable CharSequence initialText) {
            this.uri = uri;
            this.languageId = (languageId != null && !languageId.isEmpty()) ? languageId : "plaintext";
            this.version = version;
            if (initialText instanceof Content.ContentSnapshot) {
                Content.ContentSnapshot snapshot = (Content.ContentSnapshot) initialText;
                this.buffer = new StringBuilder(0);
                this.pendingSnapshot = snapshot;
                this.offsetIndexCache = snapshot.toOffsetIndexCache();
                this.cachedSnapshot = new TextSnapshot(uri, version, this.languageId, snapshot::toText, this.offsetIndexCache);
            } else {
                int initialCapacity = initialText != null ? Math.max(initialText.length() + 64, 128) : 128;
                this.buffer = new StringBuilder(initialCapacity);
                if (initialText != null) {
                    this.buffer.append(initialText);
                }
                this.offsetIndexCache = new OffsetIndexCache(this.buffer);
                this.cachedSnapshot = null;
                this.pendingSnapshot = null;
            }
        }

        synchronized int getVersion() {
            return version;
        }

        synchronized String getLanguageId() {
            return languageId;
        }

        @NonNull
        synchronized DocumentEntry copyWithNewUri(@NonNull String newUri) {
            DocumentEntry entry;
            if (pendingSnapshot != null) {
                entry = new DocumentEntry(newUri, languageId, version, pendingSnapshot);
            } else {
                entry = new DocumentEntry(newUri, languageId, version, buffer);
            }
            if (this.offsetIndexCache != null) {
                entry.offsetIndexCache = this.offsetIndexCache;
            }
            return entry;
        }

        @NonNull
        synchronized TextSnapshot getSnapshot() {
            if (cachedSnapshot != null && cachedSnapshot.getVersion() == version) {
                return cachedSnapshot;
            }
            if (pendingSnapshot != null) {
                cachedSnapshot = new TextSnapshot(uri, version, languageId, pendingSnapshot::toText, offsetIndexCache);
                return cachedSnapshot;
            }
            cachedSnapshot = new TextSnapshot(uri, version, languageId, () -> buffer.toString(), offsetIndexCache);
            return cachedSnapshot;
        }

        @NonNull
        synchronized EditDiff applyChange(int newVersion, @NonNull Content.ContentSnapshot snapshot) {
            int oldLength = (pendingSnapshot != null) ? pendingSnapshot.length() : buffer.length();
            int oldEndRow = offsetIndexCache != null ? offsetIndexCache.getLineCount() - 1 : 0;
            int oldEndCol = 0;
            if (offsetIndexCache != null && oldLength > 0) {
                LspPosition endPos = offsetIndexCache.toPosition(oldLength);
                oldEndRow = endPos.line;
                oldEndCol = endPos.character;
            }
            if (cachedSnapshot != null) {
                if (pendingSnapshot == null && buffer.length() > 0) {
                    cachedSnapshot.getText();
                }
                cachedSnapshot = null;
            }
            this.version = newVersion;
            this.pendingSnapshot = snapshot;
            this.offsetIndexCache = snapshot.toOffsetIndexCache();
            this.cachedSnapshot = new TextSnapshot(uri, newVersion, languageId, snapshot::toText, this.offsetIndexCache);
            buffer.setLength(0);

            return new EditDiff(0, oldLength, snapshot.length(), "",
                    0, 0, oldEndRow, oldEndCol, "");
        }

        @NonNull
        synchronized EditDiff applyChange(int newVersion,
                                           @Nullable LspRange range,
                                           int rangeLength,
                                           @Nullable String newText) {
            this.version = newVersion;
            if (cachedSnapshot != null) {
                if (pendingSnapshot == null && buffer.length() > 0) {
                    cachedSnapshot.getText();
                }
                cachedSnapshot = null;
            }
            String textToInsert = (newText != null) ? newText : "";

            if (range == null) {
                // Full buffer replacement
                int oldLength = (pendingSnapshot != null) ? pendingSnapshot.length() : buffer.length();
                int oldEndRow = offsetIndexCache != null ? offsetIndexCache.getLineCount() - 1 : 0;
                int oldEndCol = 0;
                if (offsetIndexCache != null && oldLength > 0) {
                    LspPosition endPos = offsetIndexCache.toPosition(oldLength);
                    oldEndRow = endPos.line;
                    oldEndCol = endPos.character;
                }
                String deletedText = (pendingSnapshot != null) ? "" : buffer.toString();
                pendingSnapshot = null;
                buffer.setLength(0);
                buffer.append(textToInsert);
                offsetIndexCache = new OffsetIndexCache(buffer);
                return new EditDiff(0, oldLength, textToInsert.length(), textToInsert,
                        0, 0, oldEndRow, oldEndCol, deletedText);
            }

            if (pendingSnapshot != null) {
                buffer.setLength(0);
                buffer.append(pendingSnapshot.toText());
                pendingSnapshot = null;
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
        default void onDocumentRenamed(@NonNull String oldUri, @NonNull TextSnapshot newSnapshot) {}
    }
}
