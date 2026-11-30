package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Collections;
import java.util.List;

/**
 * Coordinates asynchronous completion requests on the compute lane with cooperative cancellation
 * and main-thread callback dispatch.
 */
public final class CompletionCoordinator {

    private final Scheduler scheduler;
    private final LanguageHub languageHub;
    private final DocumentSyncCoordinator documentSync;

    public CompletionCoordinator(@NonNull Scheduler scheduler,
                                 @NonNull LanguageHub languageHub,
                                 @NonNull DocumentSyncCoordinator documentSync) {
        this.scheduler = scheduler;
        this.languageHub = languageHub;
        this.documentSync = documentSync;
    }

    public void requestCompletion(@NonNull String uri,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<CompletionItem>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    scheduler.runOnMain(() -> cb.onResult(Collections.emptyList()));
                    return;
                }
                final int requestVersion = snapshot.getVersion();

                LanguagePlugin.CompletionProvider provider = resolveCompletionProvider(snapshot, uri);
                if (provider != null) {
                    List<CompletionItem> items = provider.provideCompletions(snapshot, pos, token);
                    if (token != null && token.isCancelled()) {
                        return;
                    }
                    TextSnapshot afterCompute = documentSync.resolveSnapshot(uri);
                    if (afterCompute != null && afterCompute.getVersion() != requestVersion) {
                        return;
                    }
                    List<CompletionItem> finalItems = items != null ? items : Collections.emptyList();
                    scheduler.runOnMain(() -> {
                        if (token != null && token.isCancelled()) {
                            return;
                        }
                        TextSnapshot latest = documentSync.resolveSnapshot(uri);
                        if (latest != null && latest.getVersion() != requestVersion) {
                            return;
                        }
                        cb.onResult(finalItems);
                    });
                } else {
                    scheduler.runOnMain(() -> {
                        TextSnapshot latest = documentSync.resolveSnapshot(uri);
                        if (latest != null && latest.getVersion() != requestVersion) {
                            return;
                        }
                        cb.onResult(Collections.emptyList());
                    });
                }
            } catch (Throwable t) {
                String msg = t.getMessage();
                scheduler.runOnMain(() -> cb.onError(msg));
            }
        });
    }

    @Nullable
    private LanguagePlugin.CompletionProvider resolveCompletionProvider(@NonNull TextSnapshot snapshot,
                                                                        @NonNull String uri) {
        LanguagePlugin.CompletionProvider provider =
                languageHub.getCompletionProvider(snapshot.getLanguageId());
        if (provider == null) {
            LanguagePlugin plugin = languageHub.getPluginForUri(uri);
            if (plugin != null) {
                provider = languageHub.getCompletionProvider(plugin.getLanguageId());
            }
        }
        return provider;
    }
}
