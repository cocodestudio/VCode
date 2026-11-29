package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreeManager;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates document lifecycle synchronization (`didOpen`, `didChange`, `didSave`, `didClose`),
 * single-parse {@link CstLease} acquisition, and versioned {@link ParseResult} caching.
 */
public final class DocumentSyncCoordinator {

    private final DocumentStore documentStore;
    private final Scheduler scheduler;
    private final LanguageHub languageHub;
    private final SyntaxTreeManager syntaxTreeManager;
    private final ConcurrentHashMap<String, LanguageServiceFacade.VersionedParseResult> astCache =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, DocumentStore.EditDiff> lastEditDiffs =
            new ConcurrentHashMap<>();

    public DocumentSyncCoordinator(@NonNull DocumentStore documentStore,
                                   @NonNull Scheduler scheduler,
                                   @NonNull LanguageHub languageHub,
                                   @NonNull SyntaxTreeManager syntaxTreeManager) {
        this.documentStore = documentStore;
        this.scheduler = scheduler;
        this.languageHub = languageHub;
        this.syntaxTreeManager = syntaxTreeManager;
    }

    public void shutdown() {
        documentStore.clear();
        for (LanguageServiceFacade.VersionedParseResult vpr : astCache.values()) {
            if (vpr.parseResult != null) {
                try {
                    vpr.parseResult.close();
                } catch (Throwable ignored) {
                }
            }
        }
        astCache.clear();
        lastEditDiffs.clear();
        syntaxTreeManager.shutdown();
    }

    public void didOpen(@NonNull String uri,
                        @Nullable String languageId,
                        int version,
                        @Nullable CharSequence text) {
        TextSnapshot snapshot = documentStore.openDocument(uri, languageId, version, text);
        String openCanon = DocumentStore.canonicalize(uri);
        if (openCanon != null) {
            lastEditDiffs.remove(openCanon);
        }

        scheduler.runOnCpu(() -> {
            try {
                try (CstLease ignored = syntaxTreeManager.onDocumentOpened(snapshot.getUri(), snapshot)) {
                    // Warms the single authoritative CST once on document open
                }
                LanguagePlugin.DocumentSyncProvider sync =
                        languageHub.getDocumentSyncProvider(snapshot.getLanguageId());
                if (sync != null) {
                    sync.didOpen(snapshot);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public void didChange(@NonNull String uri,
                          int version,
                          @Nullable LspRange range,
                          int rangeLength,
                          @Nullable String newText) {
        DocumentStore.EditDiff diff = documentStore.applyChange(uri, version, range, rangeLength, newText);
        String canonical = DocumentStore.canonicalize(uri);
        if (canonical != null) {
            if (range == null) {
                lastEditDiffs.remove(canonical);
            } else if (lastEditDiffs.putIfAbsent(canonical, diff) != null) {
                lastEditDiffs.remove(canonical);
            }
        }
        TextSnapshot snapshot = documentStore.getSnapshot(uri);
        if (snapshot == null) {
            return;
        }

        scheduler.runOnCpu(() -> {
            try {
                LanguagePlugin.DocumentSyncProvider sync =
                        languageHub.getDocumentSyncProvider(snapshot.getLanguageId());
                if (sync != null) {
                    sync.didChange(snapshot, diff);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public void didChange(@NonNull String uri,
                          @Nullable String languageId,
                          int version,
                          @NonNull Content.ContentSnapshot snapshot) {
        String normalizedUri = normalizeUri(uri);
        TextSnapshot existing = documentStore.getSnapshot(normalizedUri);
        String lang = (languageId != null && !languageId.isEmpty())
                ? languageId
                : (existing != null ? existing.getLanguageId() : resolveLanguageId(normalizedUri));

        if (existing == null || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(lang))) {
            documentStore.openDocument(normalizedUri, lang, version, snapshot);
        } else {
            documentStore.applyChange(normalizedUri, version, snapshot);
        }

        scheduleFullSnapshotRefresh(normalizedUri);
    }

    public void didChange(@NonNull String uri,
                          @Nullable String text,
                          int version) {
        String normalizedUri = normalizeUri(uri);
        TextSnapshot existing = documentStore.getSnapshot(normalizedUri);
        String lang = (existing != null) ? existing.getLanguageId() : resolveLanguageId(normalizedUri);

        if (existing == null || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(lang))) {
            documentStore.openDocument(normalizedUri, lang, version, text != null ? text : "");
        } else {
            documentStore.applyChange(normalizedUri, version, null, 0, text != null ? text : "");
        }

        scheduleFullSnapshotRefresh(normalizedUri);
    }

    private void scheduleFullSnapshotRefresh(@NonNull String normalizedUri) {
        String canonicalKey = DocumentStore.canonicalize(normalizedUri);
        if (canonicalKey != null) {
            lastEditDiffs.remove(canonicalKey);
        }
        scheduler.runOnCpu(() -> {
            try {
                TextSnapshot currentSnapshot = documentStore.getSnapshot(normalizedUri);
                if (currentSnapshot != null) {
                    currentSnapshot.getText();
                    try (CstLease ignored = syntaxTreeManager.onDocumentChanged(
                            normalizedUri, currentSnapshot, (DocumentStore.EditDiff) null)) {
                        // Full snapshot replacement reparses the document once
                    }
                    WorkspaceIndexService.getInstance().updateDocument(currentSnapshot);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public void didClose(@NonNull String uri) {
        documentStore.closeDocument(uri);
        String key = DocumentStore.canonicalize(uri);
        if (key != null) {
            lastEditDiffs.remove(key);
            invalidateAstCacheEntry(key);
        }
        syntaxTreeManager.onDocumentClosed(uri);
        WorkspaceIndexService.getInstance().closeDocument(uri);
        scheduler.runOnCpu(() -> {
            try {
                String langId = resolveLanguageId(uri);
                LanguagePlugin.DocumentSyncProvider sync =
                        languageHub.getDocumentSyncProvider(langId);
                if (sync != null) {
                    sync.didClose(uri);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public void didSave(@NonNull String uri, @Nullable String languageId) {
        String langId = (languageId != null && !languageId.isEmpty()) ? languageId : resolveLanguageId(uri);
        WorkspaceIndexService.getInstance().onFileSaved(uri);
        scheduler.runOnCpu(() -> {
            try {
                TextSnapshot snapshot = resolveSnapshot(uri);
                LanguagePlugin.DocumentSyncProvider sync =
                        languageHub.getDocumentSyncProvider(langId);
                if (sync != null && snapshot != null) {
                    sync.didSave(snapshot);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    @Nullable
    public CstLease acquireCstLease(@NonNull String uri,
                                    @NonNull TextSnapshot snapshot,
                                    @Nullable CancellationToken token) {
        String canonicalUri = canonicalOrRaw(uri);
        DocumentStore.EditDiff diff = lastEditDiffs.remove(canonicalUri);
        return syntaxTreeManager.acquireOrParse(canonicalUri, snapshot, diff, token);
    }

    @Nullable
    public CstLease acquireLatestCstLease(@Nullable String uri) {
        if (uri == null || uri.isEmpty()) {
            return null;
        }
        return syntaxTreeManager.acquireLatest(canonicalOrRaw(uri));
    }

    @Nullable
    public ParseResult getOrComputeParseResult(@NonNull String uri,
                                               @NonNull TextSnapshot snapshot,
                                               @Nullable CancellationToken token) {
        String canonicalUri = canonicalOrRaw(uri);

        LanguageServiceFacade.VersionedParseResult cached = astCache.get(canonicalUri);
        if (cached != null && cached.matchesSnapshot(snapshot)
                && (cached.handleId == 0L || syntaxTreeManager.isHandleActive(canonicalUri, cached.handleId))) {
            return cached.parseResult;
        }

        try (CstLease lease = acquireCstLease(canonicalUri, snapshot, token)) {
            if (lease == null) {
                LanguageServiceFacade.VersionedParseResult fallback = astCache.get(canonicalUri);
                return (fallback != null && !fallback.parseResult.isClosed()
                        && (fallback.handleId == 0L || syntaxTreeManager.isHandleActive(canonicalUri, fallback.handleId)))
                        ? fallback.parseResult : null;
            }

            LanguageServiceFacade.VersionedParseResult again = astCache.get(canonicalUri);
            if (again != null && again.handleId == lease.handleId() && !again.parseResult.isClosed()) {
                return again.parseResult;
            }

            String snapshotText = snapshot.getText();
            ParseResult wrapper = new ParseResult(
                    lease.getJsSyntaxTree(),
                    lease.nativeTreePtr(),
                    lease.isIncremental(),
                    null);
            LanguageServiceFacade.VersionedParseResult newEntry = new LanguageServiceFacade.VersionedParseResult(
                    snapshot.getVersion(), wrapper, System.currentTimeMillis(),
                    snapshotText.length(), snapshotText.hashCode(), lease.handleId());
            LanguageServiceFacade.VersionedParseResult prev = astCache.put(canonicalUri, newEntry);
            if (prev != null && prev.parseResult != wrapper) {
                try {
                    prev.parseResult.close();
                } catch (Throwable ignored) {
                }
            }
            return wrapper;
        }
    }

    @Nullable
    public ParseResult getCachedParseResult(@Nullable String uri) {
        String canonicalUri = DocumentStore.canonicalize(uri);
        if (canonicalUri == null) {
            return null;
        }
        LanguageServiceFacade.VersionedParseResult cached = astCache.get(canonicalUri);
        if (cached != null && !cached.parseResult.isClosed()
                && (cached.handleId == 0L || syntaxTreeManager.isHandleActive(canonicalUri, cached.handleId))) {
            return cached.parseResult;
        }
        try (CstLease lease = syntaxTreeManager.acquireLatest(canonicalUri)) {
            if (lease != null && !lease.isClosed()) {
                String text = lease.snapshot().getText();
                ParseResult wrapper = new ParseResult(
                        lease.getJsSyntaxTree(),
                        lease.nativeTreePtr(),
                        lease.isIncremental(),
                        null);
                astCache.put(canonicalUri, new LanguageServiceFacade.VersionedParseResult(
                        (int) lease.documentVersion(), wrapper, System.currentTimeMillis(),
                        text.length(), text.hashCode(), lease.handleId()));
                return wrapper;
            }
        }
        return null;
    }

    @Nullable
    public TextSnapshot resolveSnapshot(@NonNull String uri) {
        String canonicalUri = DocumentStore.canonicalize(uri);
        if (canonicalUri == null || canonicalUri.isEmpty()) {
            return null;
        }
        TextSnapshot snapshot = documentStore.getSnapshot(canonicalUri);
        if (snapshot == null) {
            try {
                DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
                VirtualFile vFile = vfs.findFile(canonicalUri);
                if (vFile == null) {
                    vFile = VirtualFile.fromPath(canonicalUri);
                }
                if (vFile != null && vfs.exists(vFile)) {
                    CharSequence text = vfs.readText(vFile);
                    String nameForType = !vFile.getName().isEmpty()
                            ? vFile.getName()
                            : new File(canonicalUri).getName();
                    FileType ft = FileType.fromFileName(nameForType);
                    String langId = ft != null ? ft.getLspLanguageId() : "plaintext";
                    // Use version 0 so disk fallbacks never shadow unsaved edits tracked at version >= 1.
                    snapshot = documentStore.openDocument(canonicalUri, langId, 0, text);
                }
            } catch (Throwable ignored) {
            }
        }
        return snapshot;
    }

    private void invalidateAstCacheEntry(@NonNull String canonicalKey) {
        LanguageServiceFacade.VersionedParseResult removed = astCache.remove(canonicalKey);
        if (removed != null && removed.parseResult != null) {
            try {
                removed.parseResult.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private String resolveLanguageId(@NonNull String uri) {
        return languageHub.resolveLanguageId(uri);
    }

    @NonNull
    private static String normalizeUri(@NonNull String uri) {
        String normalizedUri = UriNormalizer.normalize(uri);
        return normalizedUri != null ? normalizedUri : uri;
    }

    @NonNull
    private static String canonicalOrRaw(@NonNull String uri) {
        String canonical = DocumentStore.canonicalize(uri);
        return canonical != null ? canonical : uri;
    }
}
