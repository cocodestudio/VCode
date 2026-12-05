package com.cocode.vcode.ide.core.lsp.bridge;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared coordinator contract exposing versioned document state, debounced job scheduling,
 * and snapshot helpers from {@link EditorIntelligenceController} to focused LSP sub-controllers.
 */
interface BridgeContext {

    boolean isAttached();

    @Nullable
    EditorHost getEditor();

    @Nullable
    File getCurrentFile();

    @Nullable
    FileType getFileType();

    boolean hasLspServer();

    @NonNull
    AtomicInteger getDocVersion();

    @NonNull
    DebouncedJob<String> getDebouncedJobs();

    @NonNull
    LspPosition getCursorPosition();

    int getCursorFlatOffset();

    boolean isLastActionTextChange();

    boolean isContentSyncPending();

    void clearContentSyncPendingFlag();

    void flushPendingChangesSync();

    @Nullable
    TextSnapshot buildSnapshotFromContent(
            @Nullable Content.ContentSnapshot snap,
            int capturedVersion,
            @Nullable String currentUri,
            @Nullable FileType effectiveType);

    void ensureDocumentOpen(@Nullable TextSnapshot doc);

    void streamDidOpen();
}
