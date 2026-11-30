package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticLane;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticRuleRegistry;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates fast syntactic and slow semantic diagnostic passes with lane isolation,
 * token-guarded commits, and active diagnostic caching per canonical URI.
 */
public final class DiagnosticsCoordinator {

    private final Scheduler scheduler;
    private final LanguageHub languageHub;
    private final DocumentSyncCoordinator documentSync;
    private final Map<String, List<Diagnostic>> activeDiagnostics = new ConcurrentHashMap<>();

    public DiagnosticsCoordinator(@NonNull Scheduler scheduler,
                                  @NonNull LanguageHub languageHub,
                                  @NonNull DocumentSyncCoordinator documentSync) {
        this.scheduler = scheduler;
        this.languageHub = languageHub;
        this.documentSync = documentSync;
    }

    public void shutdown() {
        activeDiagnostics.clear();
        DiagnosticEngine.clearAllLaneCaches();
    }

    public void onDocumentClosed(@NonNull String uri) {
        DiagnosticEngine.clearLaneCache(uri);
        String key = DocumentStore.canonicalize(uri);
        if (key != null) {
            activeDiagnostics.remove(key);
        }
    }

    public void setActiveDiagnostics(@NonNull String uri, @Nullable List<Diagnostic> diagnostics) {
        String key = DocumentStore.canonicalize(uri);
        if (key == null) {
            return;
        }
        if (diagnostics == null || diagnostics.isEmpty()) {
            activeDiagnostics.remove(key);
        } else {
            activeDiagnostics.put(key, Collections.unmodifiableList(new ArrayList<>(diagnostics)));
        }
    }

    @NonNull
    public List<Diagnostic> getActiveDiagnostics(@NonNull String uri) {
        String key = DocumentStore.canonicalize(uri);
        if (key == null) {
            return Collections.emptyList();
        }
        List<Diagnostic> list = activeDiagnostics.get(key);
        return list != null ? list : Collections.emptyList();
    }

    public void requestDiagnostics(@NonNull String uri,
                                   @Nullable CancellationToken token,
                                   @NonNull Callback<List<Diagnostic>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                IndexedParseState parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) {
                    return;
                }

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> fastProblems = collectFastProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) {
                    return;
                }

                List<Problem> slowProblems = collectSlowProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) {
                    return;
                }

                DiagnosticEngine.updateFastLane(uri, fastProblems, token);
                List<Problem> mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token);
                if (token != null && token.isCancelled()) {
                    return;
                }
                List<Diagnostic> mergedDiags = DiagnosticCollector.toDiagnostics(mergedProblems);
                setActiveDiagnostics(uri, mergedDiags);
                deliverResult(cb, mergedDiags);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    public void requestFastDiagnostics(@NonNull String uri,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<Diagnostic>> cb) {
        requestFastProblems(uri, token, new Callback<List<Problem>>() {
            @Override
            public void onResult(@Nullable List<Problem> result) {
                cb.onResult(DiagnosticCollector.toDiagnostics(result));
            }

            @Override
            public void onError(@Nullable String errorMessage) {
                cb.onError(errorMessage);
            }
        });
    }

    public void requestSlowDiagnostics(@NonNull String uri,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<Diagnostic>> cb) {
        requestSlowProblems(uri, token, new Callback<List<Problem>>() {
            @Override
            public void onResult(@Nullable List<Problem> result) {
                cb.onResult(DiagnosticCollector.toDiagnostics(result));
            }

            @Override
            public void onError(@Nullable String errorMessage) {
                cb.onError(errorMessage);
            }
        });
    }

    public void requestFastProblems(@NonNull String uri,
                                    @Nullable CancellationToken token,
                                    @NonNull Callback<List<Problem>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                IndexedParseState parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) {
                    return;
                }

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> fastProblems = collectFastProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) {
                    return;
                }

                List<Problem> mergedProblems = DiagnosticEngine.updateFastLane(uri, fastProblems, token);
                if (token != null && token.isCancelled()) {
                    return;
                }
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems));
                deliverResult(cb, mergedProblems);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    public void requestSlowProblems(@NonNull String uri,
                                    @Nullable CancellationToken token,
                                    @NonNull Callback<List<Problem>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                IndexedParseState parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) {
                    return;
                }

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> slowProblems = collectSlowProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) {
                    return;
                }

                List<Problem> mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token);
                if (token != null && token.isCancelled()) {
                    return;
                }
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems));
                deliverResult(cb, mergedProblems);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    public void requestProblems(@NonNull String uri,
                                @Nullable CancellationToken token,
                                @NonNull Callback<List<Problem>> cb) {
        scheduler.runOnDiagnostic(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }

                VirtualFile vFile = resolveVirtualFile(uri);
                IndexedParseState parse = parseForDiagnostics(uri, vFile, snapshot, token);
                if (parse == null || (token != null && token.isCancelled())) {
                    return;
                }

                File fallbackFile = resolveFallbackFile(uri, vFile);
                List<Problem> fastProblems = collectFastProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) {
                    return;
                }

                List<Problem> slowProblems = collectSlowProblems(snapshot, vFile, fallbackFile, parse, token);
                if (token != null && token.isCancelled()) {
                    return;
                }

                DiagnosticEngine.updateFastLane(uri, fastProblems, token);
                List<Problem> mergedProblems = DiagnosticEngine.updateSlowLane(uri, slowProblems, token);
                if (token != null && token.isCancelled()) {
                    return;
                }
                setActiveDiagnostics(uri, DiagnosticCollector.toDiagnostics(mergedProblems));
                deliverResult(cb, mergedProblems);
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    @NonNull
    public List<Diagnostic> enrichDiagnosticsWithActiveData(@NonNull String uri,
                                                            @NonNull List<Diagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return diagnostics != null ? diagnostics : Collections.emptyList();
        }
        List<Diagnostic> active = activeDiagnostics.get(DocumentStore.canonicalize(uri));
        if (active == null || active.isEmpty()) {
            return diagnostics;
        }
        List<Diagnostic> result = new ArrayList<>(diagnostics.size());
        for (Diagnostic d : diagnostics) {
            if (d == null) {
                continue;
            }
            if (d.data != null) {
                result.add(d);
                continue;
            }
            Diagnostic matched = null;
            for (Diagnostic act : active) {
                if (act == null || act.data == null) {
                    continue;
                }
                boolean codeMatch = (d.code != null && d.code.equals(act.code))
                        || (d.code == null && act.code == null);
                if (codeMatch) {
                    if (d.range != null && act.range != null) {
                        if (d.range.start != null && act.range.start != null
                                && d.range.start.line == act.range.start.line) {
                            matched = act;
                            break;
                        }
                    } else {
                        matched = act;
                        break;
                    }
                }
            }
            if (matched != null) {
                result.add(new Diagnostic(d.range, d.severity, d.code, d.source, d.message, d.tags, matched.data));
            } else {
                result.add(d);
            }
        }
        return result;
    }

    @NonNull
    private VirtualFile resolveVirtualFile(@NonNull String uri) {
        VirtualFile vFile = DefaultVirtualFileSystem.getInstance().findFile(uri);
        return vFile != null ? vFile : VirtualFile.fromPath(uri);
    }

    @NonNull
    private File resolveFallbackFile(@NonNull String uri, @NonNull VirtualFile vFile) {
        File javaFile = vFile.toJavaFile();
        if (javaFile != null) {
            return javaFile;
        }
        String normalized = DiagnosticCollector.normalizeUriKey(uri);
        return new File(normalized != null ? normalized : uri);
    }

    @Nullable
    private IndexedParseState parseForDiagnostics(@NonNull String uri,
                                                  @NonNull VirtualFile vFile,
                                                  @NonNull TextSnapshot snapshot,
                                                  @Nullable CancellationToken token) {
        Object existingTree = null;
        try (CstLease lease = documentSync.acquireCstLease(uri, snapshot, token)) {
            if (token != null && token.isCancelled()) {
                return null;
            }
            if (lease != null && !lease.isClosed()) {
                existingTree = lease.getSyntaxTreeAttachment();
            }
        }
        return DiagnosticRuleRegistry.getInstance().parseDocument(
                vFile, snapshot.getText(), snapshot.getLanguageId(), existingTree);
    }

    @NonNull
    private List<Problem> collectFastProblems(@NonNull TextSnapshot snapshot,
                                              @NonNull VirtualFile vFile,
                                              @NonNull File fallbackFile,
                                              @NonNull IndexedParseState parse,
                                              @Nullable CancellationToken token) {
        DiagnosticCollector collector = new DiagnosticCollector();
        DiagnosticRuleRegistry.getInstance().runRules(
                snapshot.getLanguageId(), DiagnosticLane.FAST, vFile, parse, collector, token);
        if (token != null && token.isCancelled()) {
            return Collections.emptyList();
        }
        List<Problem> fastProblems = new ArrayList<>(
                DiagnosticCollector.toProblems(collector.getDiagnostics(), fallbackFile));

        FileType resolvedType = resolveFileTypeForDiagnostics(snapshot.getLanguageId(), vFile);
        List<Problem> syntacticFallback = DiagnosticEngine.runSyntacticLint(fallbackFile, snapshot.getText(), resolvedType);
        if (!syntacticFallback.isEmpty()) {
            Set<Integer> coveredLines = new HashSet<>(fastProblems.size());
            for (Problem existing : fastProblems) {
                coveredLines.add(existing.getLine());
            }
            for (Problem p : syntacticFallback) {
                if (p != null && !coveredLines.contains(p.getLine())) {
                    fastProblems.add(p);
                }
            }
        }
        return fastProblems;
    }

    @NonNull
    private List<Problem> collectSlowProblems(@NonNull TextSnapshot snapshot,
                                              @NonNull VirtualFile vFile,
                                              @NonNull File fallbackFile,
                                              @NonNull IndexedParseState parse,
                                              @Nullable CancellationToken token) {
        DiagnosticCollector collector = new DiagnosticCollector();
        DiagnosticRuleRegistry.getInstance().runRules(
                snapshot.getLanguageId(), DiagnosticLane.SLOW, vFile, parse, collector, token);
        if (token != null && token.isCancelled()) {
            return Collections.emptyList();
        }

        LanguagePlugin.DiagnosticProvider diagProvider =
                languageHub.getDiagnosticProvider(snapshot.getLanguageId());
        if (diagProvider != null) {
            List<Diagnostic> serverDiags = diagProvider.provideDiagnostics(snapshot, token);
            if (serverDiags != null && !serverDiags.isEmpty()) {
                Set<Diagnostic> existing = new HashSet<>(collector.getDiagnostics());
                for (Diagnostic d : serverDiags) {
                    if (d != null && existing.add(d)) {
                        collector.report(d);
                    }
                }
            }
        }
        return DiagnosticCollector.toProblems(collector.getDiagnostics(), fallbackFile);
    }

    @NonNull
    private FileType resolveFileTypeForDiagnostics(@Nullable String languageId, @NonNull VirtualFile vFile) {
        FileType byName = FileType.fromFileName(vFile.getName());
        if (byName != FileType.TEXT) {
            return byName;
        }
        if (languageId == null) {
            return FileType.TEXT;
        }
        LanguageDescriptor descriptor = languageHub.getDescriptor(languageId);
        return descriptor != null ? descriptor.getFileType() : FileType.TEXT;
    }

    private <T> void deliverResult(@NonNull Callback<T> callback, @Nullable T result) {
        scheduler.runOnMain(() -> callback.onResult(result));
    }

    private <T> void deliverError(@NonNull Callback<T> callback, @Nullable String message) {
        scheduler.runOnMain(() -> callback.onError(message));
    }
}
