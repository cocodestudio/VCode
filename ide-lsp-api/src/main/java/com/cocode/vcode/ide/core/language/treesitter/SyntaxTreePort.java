package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.Utf8EditRecord;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;

/**
 * Pure-Java contract for per-document Tree-sitter CST lifecycle and {@link CstLease} acquisition,
 * implemented by {@code SyntaxTreeManager} in the native Tree-sitter module.
 */
public interface SyntaxTreePort {

    @Nullable
    CstLease onDocumentOpened(@NonNull String uri, @NonNull TextSnapshot snapshot);

    @Nullable
    CstLease onDocumentChanged(@NonNull String uri,
                               @NonNull TextSnapshot snapshot,
                               @Nullable DocumentStore.EditDiff diff,
                               @Nullable CancellationToken token);

    @Nullable
    default CstLease onDocumentChanged(@NonNull String uri,
                                       @NonNull TextSnapshot snapshot,
                                       @Nullable DocumentStore.EditDiff diff) {
        return onDocumentChanged(uri, snapshot, diff, null);
    }

    @Nullable
    CstLease onDocumentChanged(@NonNull String uri,
                               @NonNull TextSnapshot snapshot,
                               @Nullable List<Utf8EditRecord> edits,
                               @Nullable CancellationToken token);

    boolean isHandleActive(@NonNull String uri, long handleId);

    @Nullable
    CstLease acquireOrParse(@NonNull String uri,
                            @NonNull TextSnapshot snapshot,
                            @Nullable DocumentStore.EditDiff pendingDiff,
                            @Nullable CancellationToken token);

    @Nullable
    CstLease acquireOrParse(@NonNull String uri,
                            @NonNull TextSnapshot snapshot,
                            @Nullable CancellationToken token);

    @Nullable
    CstLease acquireForContent(@NonNull String uri,
                               @NonNull String languageId,
                               @NonNull Content content,
                               @Nullable List<Utf8EditRecord> edits);

    @Nullable
    CstLease acquireLatest(@NonNull String uri);

    void onDocumentClosed(@Nullable String uri);

    void shutdown();

    SyntaxTreePort NO_OP = new SyntaxTreePort() {
        @Nullable @Override public CstLease onDocumentOpened(@NonNull String uri, @NonNull TextSnapshot snapshot) { return null; }
        @Nullable @Override public CstLease onDocumentChanged(@NonNull String uri, @NonNull TextSnapshot snapshot, @Nullable DocumentStore.EditDiff diff, @Nullable CancellationToken token) { return null; }
        @Nullable @Override public CstLease onDocumentChanged(@NonNull String uri, @NonNull TextSnapshot snapshot, @Nullable List<Utf8EditRecord> edits, @Nullable CancellationToken token) { return null; }
        @Override public boolean isHandleActive(@NonNull String uri, long handleId) { return false; }
        @Nullable @Override public CstLease acquireOrParse(@NonNull String uri, @NonNull TextSnapshot snapshot, @Nullable DocumentStore.EditDiff pendingDiff, @Nullable CancellationToken token) { return null; }
        @Nullable @Override public CstLease acquireOrParse(@NonNull String uri, @NonNull TextSnapshot snapshot, @Nullable CancellationToken token) { return null; }
        @Nullable @Override public CstLease acquireForContent(@NonNull String uri, @NonNull String languageId, @NonNull Content content, @Nullable List<Utf8EditRecord> edits) { return null; }
        @Nullable @Override public CstLease acquireLatest(@NonNull String uri) { return null; }
        @Override public void onDocumentClosed(@Nullable String uri) {}
        @Override public void shutdown() {}
    };

    final class Global {
        private static volatile SyntaxTreePort instance;

        private Global() {
        }

        public static void set(@Nullable SyntaxTreePort port) {
            instance = port;
        }

        @NonNull
        public static SyntaxTreePort get() {
            SyntaxTreePort current = instance;
            if (current == null) {
                synchronized (Global.class) {
                    current = instance;
                    if (current == null) {
                        current = loadFromServiceLoader();
                        instance = current;
                    }
                }
            }
            return current;
        }

        @NonNull
        private static SyntaxTreePort loadFromServiceLoader() {
            try {
                java.util.ServiceLoader<SyntaxTreePort> loader =
                        java.util.ServiceLoader.load(SyntaxTreePort.class, SyntaxTreePort.class.getClassLoader());
                for (SyntaxTreePort candidate : loader) {
                    if (candidate != null) {
                        return candidate;
                    }
                }
            } catch (Throwable ignored) {
            }
            return NO_OP;
        }
    }
}
