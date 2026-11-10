package com.cocode.vcode.ide.core.lsp;

import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Facade over {@link DocumentStore} providing {@link LspDocument} views and O(1)
 * position ↔ flat offset mapping without duplicating document text buffers.
 */
public final class LspDocumentManager {

    private static volatile LspDocumentManager sInstance;

    private static final class SnapshotView {
        final TextSnapshot snapshot;
        final LspDocument document;

        SnapshotView(TextSnapshot snapshot, LspDocument document) {
            this.snapshot = snapshot;
            this.document = document;
        }
    }

    // Lightweight view cache mapping canonical URIs to the LspDocument bound to the latest TextSnapshot.
    private final ConcurrentHashMap<String, SnapshotView> viewCache = new ConcurrentHashMap<>();

    private LspDocumentManager() {
    }

    public static LspDocumentManager getInstance() {
        if (sInstance == null) {
            synchronized (LspDocumentManager.class) {
                if (sInstance == null) {
                    sInstance = new LspDocumentManager();
                }
            }
        }
        return sInstance;
    }

    @Nullable
    public static String canonicalize(@Nullable String uri) {
        return UriNormalizer.normalize(uri);
    }

    /**
     * Registers an opened document snapshot in {@link DocumentStore}.
     */
    public LspDocument openDocument(TextDocumentItem item) {
        if (item == null) return null;
        return openDocument(item.uri, item.text, item.languageId, item.version);
    }

    /**
     * Registers an opened document snapshot in {@link DocumentStore} and caches its view.
     */
    public LspDocument openDocument(String uri, String text, String languageId, int version) {
        String normalizedUri = UriNormalizer.normalize(uri);
        if (normalizedUri == null) return null;
        TextSnapshot snapshot = DocumentStore.getInstance().openDocument(normalizedUri, languageId, version, text);
        LspDocument doc = snapshot.toLspDocument();
        viewCache.put(normalizedUri, new SnapshotView(snapshot, doc));
        return doc;
    }

    /**
     * Updates an active document in {@link DocumentStore} with new full text and version.
     */
    public LspDocument updateDocument(String uri, String newText, int newVersion) {
        String normalizedUri = UriNormalizer.normalize(uri);
        if (normalizedUri == null) return null;
        DocumentStore store = DocumentStore.getInstance();
        TextSnapshot existing = store.getSnapshot(normalizedUri);
        if (existing != null && existing.getVersion() > newVersion) {
            return getDocument(normalizedUri);
        }
        if (existing == null) {
            TextSnapshot opened = store.openDocument(normalizedUri, "plaintext", newVersion, newText);
            LspDocument doc = opened.toLspDocument();
            viewCache.put(normalizedUri, new SnapshotView(opened, doc));
            return doc;
        }
        store.applyChange(normalizedUri, newVersion, null, 0, newText);
        return getDocument(normalizedUri);
    }

    /**
     * Updates an active document in {@link DocumentStore} from LSP change events.
     */
    public LspDocument updateDocument(VersionedTextDocumentIdentifier docId, List<TextDocumentContentChangeEvent> changes, String fullText) {
        if (docId == null) return null;
        String normalizedUri = UriNormalizer.normalize(docId.uri);
        if (normalizedUri == null) return null;
        if (fullText != null) {
            return updateDocument(normalizedUri, fullText, docId.version);
        }
        DocumentStore store = DocumentStore.getInstance();
        if (changes != null && !changes.isEmpty()) {
            for (TextDocumentContentChangeEvent change : changes) {
                if (change == null) continue;
                store.applyChange(normalizedUri, docId.version, change.range, change.rangeLength, change.text);
            }
            return getDocument(normalizedUri);
        }
        return updateDocument(normalizedUri, "", docId.version);
    }

    /**
     * Closes an active document.
     */
    public LspDocument closeDocument(TextDocumentIdentifier docId) {
        if (docId == null) return null;
        return closeDocument(docId.uri);
    }

    /**
     * Closes an active document in {@link DocumentStore} and evicts its cached view.
     */
    public LspDocument closeDocument(String uri) {
        String normalizedUri = UriNormalizer.normalize(uri);
        if (normalizedUri == null) return null;
        LspDocument previous = getDocument(normalizedUri);
        viewCache.remove(normalizedUri);
        DocumentStore.getInstance().closeDocument(normalizedUri);
        return previous;
    }

    /**
     * Retrieves the {@link LspDocument} view bound to the current {@link TextSnapshot}
     * in {@link DocumentStore}, rebuilding the view only when the snapshot revision changes.
     */
    public LspDocument getDocument(String uri) {
        String normalizedUri = UriNormalizer.normalize(uri);
        if (normalizedUri == null) return null;
        TextSnapshot snapshot = DocumentStore.getInstance().getSnapshot(normalizedUri);
        if (snapshot == null) {
            viewCache.remove(normalizedUri);
            return null;
        }
        SnapshotView cached = viewCache.get(normalizedUri);
        if (cached != null && cached.snapshot == snapshot) {
            return cached.document;
        }
        LspDocument doc = snapshot.toLspDocument();
        viewCache.put(normalizedUri, new SnapshotView(snapshot, doc));
        return doc;
    }

    /**
     * Returns true if the document is currently tracked as active in {@link DocumentStore}.
     */
    public boolean isDocumentOpen(String uri) {
        String normalizedUri = UriNormalizer.normalize(uri);
        return normalizedUri != null && DocumentStore.getInstance().isDocumentOpen(normalizedUri);
    }

    /**
     * Returns the OffsetIndexCache for the active document, or null if not open.
     */
    public OffsetIndexCache getOffsetIndexCache(String uri) {
        LspDocument doc = getDocument(uri);
        return (doc != null) ? doc.getOffsetIndexCache() : null;
    }

    /**
     * Converts coordinate to flat offset in O(1) for an active document.
     */
    public int toOffset(String uri, LspPosition pos) {
        LspDocument doc = getDocument(uri);
        return (doc != null) ? doc.toOffset(pos) : -1;
    }

    /**
     * Converts flat offset to coordinate in O(log N) for an active document.
     */
    public com.cocode.vcode.ide.core.lsp.LspPosition toPosition(String uri, int offset) {
        LspDocument doc = getDocument(uri);
        return (doc != null) ? doc.toPosition(offset) : new com.cocode.vcode.ide.core.lsp.LspPosition(0, 0);
    }

    /**
     * Returns an unmodifiable collection of all active open documents backed by {@link DocumentStore}.
     */
    public Collection<LspDocument> getOpenDocuments() {
        Collection<String> openUris = DocumentStore.getInstance().getOpenUris();
        if (openUris.isEmpty()) {
            return Collections.emptyList();
        }
        List<LspDocument> docs = new ArrayList<>(openUris.size());
        for (String uri : openUris) {
            LspDocument doc = getDocument(uri);
            if (doc != null) {
                docs.add(doc);
            }
        }
        return Collections.unmodifiableList(docs);
    }

    /**
     * Clears all open document state.
     */
    public void clear() {
        viewCache.clear();
        DocumentStore.getInstance().clear();
    }
}
