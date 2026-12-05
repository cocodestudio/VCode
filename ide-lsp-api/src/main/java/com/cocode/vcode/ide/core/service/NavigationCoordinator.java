package com.cocode.vcode.ide.core.service;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentFormattingParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentRangeFormattingParams;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.lsp.resolution.BundlerResolutionProfile;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.quickfix.QuickFixEngine;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates hover, signature help, go-to-definition, find references, rename,
 * document symbols, folding ranges, document formatting, and code actions via {@link LanguageHub}.
 */
public final class NavigationCoordinator {

    private final Scheduler scheduler;
    private final LanguageHub languageHub;
    private final IdeStringProvider stringProvider;
    private final DocumentSyncCoordinator documentSync;
    private final DiagnosticsCoordinator diagnosticsCoordinator;
    private final CrossLanguageNavigationHelper crossLanguage;
    private final Map<String, CancellationToken> activeFoldingTokens = new ConcurrentHashMap<>();

    public NavigationCoordinator(@NonNull DocumentStore documentStore,
                                 @NonNull Scheduler scheduler,
                                 @NonNull LanguageHub languageHub,
                                 @NonNull IdeStringProvider stringProvider,
                                 @NonNull DocumentSyncCoordinator documentSync,
                                 @NonNull DiagnosticsCoordinator diagnosticsCoordinator) {
        this.scheduler = scheduler;
        this.languageHub = languageHub;
        this.stringProvider = stringProvider;
        this.documentSync = documentSync;
        this.diagnosticsCoordinator = diagnosticsCoordinator;
        this.crossLanguage = new CrossLanguageNavigationHelper(documentStore, languageHub);
    }

    public CrossLanguageNavigationHelper getCrossLanguageHelper() {
        return crossLanguage;
    }

    public void requestHover(@NonNull String uri,
                             @NonNull LspPosition pos,
                             @Nullable CancellationToken token,
                             @NonNull Callback<Hover> cb) {
        scheduler.runOnCpu(() -> {
            TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
            if (snapshot == null) {
                deliverResult(cb, null);
                return;
            }
            requestHoverInternal(snapshot, pos, token, cb);
        });
    }

    public void requestHover(@NonNull TextSnapshot snapshot,
                             @NonNull LspPosition pos,
                             @Nullable CancellationToken token,
                             @NonNull Callback<Hover> cb) {
        scheduler.runOnCpu(() -> requestHoverInternal(snapshot, pos, token, cb));
    }

    private void requestHoverInternal(@NonNull TextSnapshot snapshot,
                                      @NonNull LspPosition pos,
                                      @Nullable CancellationToken token,
                                      @NonNull Callback<Hover> cb) {
        try {
            if (token != null && token.isCancelled()) {
                return;
            }
            String langId = snapshot.getLanguageId();
            if ("plaintext".equalsIgnoreCase(langId) && !snapshot.getUri().isEmpty()) {
                langId = languageHub.resolveLanguageId(snapshot.getUri());
            }

            LanguagePlugin.HoverProvider provider = languageHub.getHoverProvider(langId);
            if (provider != null) {
                Hover hover = provider.provideHover(snapshot, pos, token);
                if (token != null && token.isCancelled()) {
                    return;
                }
                deliverResult(cb, hover);
            } else {
                deliverResult(cb, null);
            }
        } catch (Throwable t) {
            deliverError(cb, t.getMessage());
        }
    }

    public void requestDefinition(@NonNull String uri,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<LspLocation> cb) {
        scheduler.runOnCpu(() -> {
            TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
            if (snapshot == null) {
                deliverResult(cb, null);
                return;
            }
            requestDefinitionInternal(snapshot, pos, token, cb);
        });
    }

    public void requestDefinition(@NonNull TextSnapshot snapshot,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<LspLocation> cb) {
        scheduler.runOnCpu(() -> requestDefinitionInternal(snapshot, pos, token, cb));
    }

    private void requestDefinitionInternal(@NonNull TextSnapshot snapshot,
                                           @NonNull LspPosition pos,
                                           @Nullable CancellationToken token,
                                           @NonNull Callback<LspLocation> cb) {
        try {
            if (token != null && token.isCancelled()) {
                return;
            }
            LspLocation crossLoc = crossLanguage.resolveCrossLanguageDefinition(snapshot, pos, token);
            if (crossLoc != null) {
                deliverResult(cb, crossLoc);
                return;
            }
            LspLocation importLoc = resolveImportDefinition(snapshot, pos);
            if (importLoc != null) {
                deliverResult(cb, importLoc);
                return;
            }
            LanguagePlugin.DefinitionProvider provider =
                    languageHub.getDefinitionProvider(snapshot.getLanguageId());
            if (provider != null) {
                List<LspLocation> locs = provider.provideDefinition(snapshot, pos, token);
                if (token != null && token.isCancelled()) {
                    return;
                }
                deliverResult(cb, (locs != null && !locs.isEmpty()) ? locs.get(0) : null);
            } else {
                deliverResult(cb, null);
            }
        } catch (Throwable t) {
            deliverError(cb, t.getMessage());
        }
    }

    public void requestReferences(@NonNull String uri,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<LspLocation>> cb) {
        scheduler.runOnCpu(() -> {
            TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
            if (snapshot == null) {
                deliverResult(cb, Collections.emptyList());
                return;
            }
            requestReferencesInternal(snapshot, pos, token, cb);
        });
    }

    public void requestReferences(@NonNull TextSnapshot snapshot,
                                  @NonNull LspPosition pos,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<LspLocation>> cb) {
        scheduler.runOnCpu(() -> requestReferencesInternal(snapshot, pos, token, cb));
    }

    private void requestReferencesInternal(@NonNull TextSnapshot snapshot,
                                           @NonNull LspPosition pos,
                                           @Nullable CancellationToken token,
                                           @NonNull Callback<List<LspLocation>> cb) {
        try {
            if (token != null && token.isCancelled()) {
                return;
            }
            List<LspLocation> crossRefs = crossLanguage.resolveCrossLanguageReferences(snapshot, pos, token);
            if (crossRefs != null && !crossRefs.isEmpty()) {
                deliverResult(cb, crossRefs);
                return;
            }
            LanguagePlugin.ReferencesProvider provider =
                    languageHub.getReferencesProvider(snapshot.getLanguageId());
            if (provider != null) {
                List<LspLocation> refs = provider.provideReferences(snapshot, pos, token);
                if (token != null && token.isCancelled()) {
                    return;
                }
                deliverResult(cb, refs != null ? refs : Collections.emptyList());
            } else {
                deliverResult(cb, Collections.emptyList());
            }
        } catch (Throwable t) {
            deliverError(cb, t.getMessage());
        }
    }

    public void requestSignatureHelp(@NonNull String uri,
                                     @NonNull LspPosition pos,
                                     @Nullable CancellationToken token,
                                     @NonNull Callback<SignatureHelp> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, null);
                    return;
                }
                String langId = snapshot.getLanguageId();
                if ("html".equalsIgnoreCase(langId) || uri.endsWith(".html") || uri.endsWith(".htm")) {
                    List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                            HtmlEmbeddedProjector.findEmbeddedRegions(snapshot.getText());
                    int offset = snapshot.toOffset(pos);
                    HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
                    if (reg != null && reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                        TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                        if (vJs != null) {
                            LanguagePlugin.SignatureHelpProvider jsSig = languageHub.getSignatureHelpProvider("javascript");
                            deliverResult(cb, jsSig != null ? jsSig.provideSignatureHelp(vJs, pos, token) : null);
                            return;
                        }
                    }
                }

                LanguagePlugin.SignatureHelpProvider provider =
                        languageHub.getSignatureHelpProvider(snapshot.getLanguageId());
                if (provider != null) {
                    SignatureHelp help = provider.provideSignatureHelp(snapshot, pos, token);
                    if (token != null && token.isCancelled()) {
                        return;
                    }
                    deliverResult(cb, help);
                } else {
                    deliverResult(cb, null);
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    public void requestRename(@NonNull String uri,
                              @NonNull LspPosition pos,
                              @Nullable CancellationToken token,
                              @NonNull Callback<List<LspLocation>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }
                String langId = snapshot.getLanguageId();
                if ("html".equalsIgnoreCase(langId) || uri.endsWith(".html") || uri.endsWith(".htm")) {
                    List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                            HtmlEmbeddedProjector.findEmbeddedRegions(snapshot.getText());
                    int offset = snapshot.toOffset(pos);
                    HtmlEmbeddedProjector.EmbeddedRegion reg = HtmlEmbeddedProjector.getRegionAt(regions, offset);
                    if (reg != null && reg.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                        TextSnapshot vJs = HtmlEmbeddedProjector.createVirtualJsSnapshot(snapshot, regions);
                        if (vJs != null) {
                            LanguagePlugin.RenameProvider jsRename = languageHub.getRenameProvider("javascript");
                            List<LspLocation> renames = jsRename != null ? jsRename.provideRename(vJs, pos, token) : Collections.emptyList();
                            deliverResult(cb, renames != null ? renames : Collections.emptyList());
                            return;
                        }
                    }
                    List<LspLocation> crossRefs = crossLanguage.resolveCrossLanguageReferences(snapshot, pos, token);
                    if (crossRefs != null && !crossRefs.isEmpty()) {
                        deliverResult(cb, crossRefs);
                        return;
                    }
                } else if ("css".equalsIgnoreCase(langId) || uri.endsWith(".css")) {
                    List<LspLocation> crossRefs = crossLanguage.resolveCrossLanguageReferences(snapshot, pos, token);
                    if (crossRefs != null && !crossRefs.isEmpty()) {
                        deliverResult(cb, crossRefs);
                        return;
                    }
                }

                LanguagePlugin.RenameProvider provider =
                        languageHub.getRenameProvider(snapshot.getLanguageId());
                if (provider != null) {
                    List<LspLocation> locs = provider.provideRename(snapshot, pos, token);
                    if (token != null && token.isCancelled()) {
                        return;
                    }
                    deliverResult(cb, locs != null ? locs : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    @Nullable
    public LspLocation resolveImportDefinition(@NonNull TextSnapshot snapshot, @NonNull LspPosition pos) {
        String lang = snapshot.getLanguageId();
        boolean isJsOrTs = "javascript".equalsIgnoreCase(lang) || "typescript".equalsIgnoreCase(lang)
                || "javascriptreact".equalsIgnoreCase(lang) || "typescriptreact".equalsIgnoreCase(lang)
                || snapshot.getUri().endsWith(".js") || snapshot.getUri().endsWith(".ts")
                || snapshot.getUri().endsWith(".jsx") || snapshot.getUri().endsWith(".tsx")
                || snapshot.getUri().endsWith(".mjs") || snapshot.getUri().endsWith(".cjs");
        if (!isJsOrTs || pos.line < 0 || pos.line >= snapshot.getLineCount()) {
            return null;
        }

        String line = snapshot.getLine(pos.line);
        String specifier = findImportSpecifierOnLine(line, pos.character);
        if (specifier == null || specifier.trim().isEmpty()) {
            return null;
        }

        VirtualFile fromVf = DefaultVirtualFileSystem.getInstance().findFile(snapshot.getUri());
        if (fromVf == null) {
            fromVf = VirtualFile.fromPath(snapshot.getUri());
        }

        BundlerResolutionProfile profile = BundlerResolutionProfile.getInstance();
        boolean isTs = lang.toLowerCase(Locale.ROOT).contains("typescript")
                || snapshot.getUri().endsWith(".ts")
                || snapshot.getUri().endsWith(".tsx");

        VirtualFile target = isTs
                ? firstNonNull(profile.resolveTypeDefinition(fromVf, specifier), profile.resolveImport(fromVf, specifier))
                : firstNonNull(profile.resolveImport(fromVf, specifier), profile.resolveTypeDefinition(fromVf, specifier));

        if (target != null && target.exists()) {
            File jf = target.toJavaFile();
            String targetUri = jf != null ? jf.getAbsolutePath() : target.getPath();
            return new LspLocation(targetUri, new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)));
        }
        return null;
    }

    @NonNull
    public List<CodeAction> requestCodeActionSync(@NonNull String uri,
                                                  @NonNull LspRange range,
                                                  @NonNull List<Diagnostic> diagnostics,
                                                  long timeoutMs) {
        TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
        if (snapshot == null) {
            return Collections.emptyList();
        }
        List<Diagnostic> enrichedDiagnostics =
                diagnosticsCoordinator.enrichDiagnosticsWithActiveData(uri, diagnostics);
        List<CodeAction> actions = new ArrayList<>(
                QuickFixEngine.provideQuickFixes(snapshot, range, enrichedDiagnostics, stringProvider, null));

        if (actions.isEmpty()) {
            LanguagePlugin.CodeActionProvider provider =
                    languageHub.getCodeActionProvider(snapshot.getLanguageId());
            if (provider != null) {
                try {
                    List<CodeAction> providerActions = provider.provideCodeActions(snapshot, range, enrichedDiagnostics, null);
                    if (providerActions != null && !providerActions.isEmpty()) {
                        actions.addAll(providerActions);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (actions.isEmpty()) {
            actions.addAll(generateCodeKeyedQuickFixes(uri, snapshot, enrichedDiagnostics));
        }
        return QuickFixEngine.deduplicateActions(actions);
    }

    public void requestCodeAction(@NonNull String uri,
                                  @NonNull LspRange range,
                                  @NonNull List<Diagnostic> diagnostics,
                                  @NonNull Callback<List<CodeAction>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                deliverResult(cb, requestCodeActionSync(uri, range, diagnostics, 150));
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    @NonNull
    public List<CodeAction> generateCodeKeyedQuickFixes(@NonNull String uri,
                                                         @NonNull TextSnapshot snapshot,
                                                         @NonNull List<Diagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return Collections.emptyList();
        }
        String langId = snapshot.getLanguageId() != null ? snapshot.getLanguageId() : "";
        if (!QuickFixEngine.getProvidersForLanguage(langId).isEmpty()) {
            return QuickFixEngine.provideQuickFixes(snapshot, null, diagnostics, stringProvider, null);
        }
        return QuickFixEngine.deduplicateActions(generateStandaloneDataQuickFixes(uri, snapshot, diagnostics));
    }

    /**
     * Fallback for pure-API unit tests (e.g. {@code :ide-treesitter}) where {@code :ide-lang-web}
     * quick-fix providers are not registered on the classpath.
     */
    @NonNull
    private List<CodeAction> generateStandaloneDataQuickFixes(@NonNull String uri,
                                                               @NonNull TextSnapshot snapshot,
                                                               @NonNull List<Diagnostic> diagnostics) {
        List<CodeAction> out = new ArrayList<>();
        for (Diagnostic diag : diagnostics) {
            if (diag == null || diag.code == null || !(diag.data instanceof Map)) {
                continue;
            }
            Map<?, ?> data = (Map<?, ?>) diag.data;
            switch (diag.code) {
                case "JS_UNDEFINED_VARIABLE":
                case "JS_UNDECLARED_VAR": {
                    Object symObj = data.get("missingSymbol");
                    if (!(symObj instanceof String)) {
                        symObj = data.get("symbol");
                    }
                    Object modObj = data.get("suggestedModule");
                    String sym = symObj instanceof String ? (String) symObj : null;
                    String mod = modObj instanceof String ? (String) modObj : null;
                    if (sym != null && !sym.isEmpty() && mod != null && !mod.isEmpty()) {
                        String title = stringProvider.format(
                                IdeStringProvider.KEY_QUICK_FIX_ADD_IMPORT,
                                "Add import { %1$s } from '%2$s'",
                                sym, mod);
                        TextEdit edit = new TextEdit(
                                new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)),
                                "import { " + sym + " } from '" + mod + "';\n");
                        out.add(new CodeAction(
                                title,
                                CodeActionKind.QUICKFIX,
                                Collections.singletonList(diag),
                                true,
                                new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit))),
                                null,
                                null));
                    }
                    break;
                }
                case "CSS_UNKNOWN_PROPERTY": {
                    Object propObj = data.get("suggestedProperty");
                    String prop = propObj instanceof String ? (String) propObj : null;
                    if (prop != null && !prop.isEmpty() && diag.range != null) {
                        String title = stringProvider.format(
                                IdeStringProvider.KEY_QUICK_FIX_CHANGE_PROPERTY,
                                "Change to '%1$s'",
                                prop);
                        TextEdit edit = new TextEdit(diag.range, prop);
                        out.add(new CodeAction(
                                title,
                                CodeActionKind.QUICKFIX,
                                Collections.singletonList(diag),
                                true,
                                new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit))),
                                null,
                                null));
                    }
                    break;
                }
                case "HTML_UNCLOSED_TAG": {
                    Object tagObj = data.get("tag");
                    if (!(tagObj instanceof String)) {
                        tagObj = data.get("tagName");
                    }
                    Object posObj = data.get("insertPosition");
                    String tag = tagObj instanceof String ? (String) tagObj : null;
                    if (tag != null && !tag.isEmpty()) {
                        LspPosition pos;
                        if (posObj instanceof LspPosition) {
                            pos = (LspPosition) posObj;
                        } else {
                            String text = snapshot.getText();
                            int lineCount = 0;
                            int lastLineLen = 0;
                            for (int i = 0; i < text.length(); i++) {
                                if (text.charAt(i) == '\n') {
                                    lineCount++;
                                    lastLineLen = 0;
                                } else {
                                    lastLineLen++;
                                }
                            }
                            pos = new LspPosition(lineCount, lastLineLen);
                        }
                        String title = stringProvider.format(
                                IdeStringProvider.KEY_QUICK_FIX_INSERT_CLOSING_TAG,
                                "Insert closing tag </%1$s>",
                                tag);
                        TextEdit edit = new TextEdit(new LspRange(pos, pos), "</" + tag + ">\n");
                        out.add(new CodeAction(
                                title,
                                CodeActionKind.QUICKFIX,
                                Collections.singletonList(diag),
                                true,
                                new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit))),
                                null,
                                null));
                    }
                    break;
                }
                case "MD_BROKEN_LINK": {
                    Object rawObj = data.get("targetPath");
                    if (!(rawObj instanceof String)) {
                        rawObj = data.get("rawPath");
                    }
                    Object targetObj = data.get("targetUri");
                    if (!(targetObj instanceof String)) {
                        targetObj = data.get("resolvedTargetUri");
                    }
                    String raw = rawObj instanceof String ? (String) rawObj : null;
                    String targetUri = targetObj instanceof String ? (String) targetObj : null;
                    if (raw != null && !raw.isEmpty() && (targetUri == null || targetUri.isEmpty())) {
                        int slash = uri.lastIndexOf('/');
                        String baseDir = slash >= 0 ? uri.substring(0, slash + 1) : "";
                        String cleanRaw = raw.startsWith("./") ? raw.substring(2) : raw;
                        targetUri = baseDir + cleanRaw;
                    }
                    if (raw != null && !raw.isEmpty() && targetUri != null && !targetUri.isEmpty()) {
                        String title = stringProvider.format(
                                "quick_fix_create_missing_file",
                                "Create missing file '%1$s'",
                                raw);
                        String fileName = new File(raw).getName();
                        String stub = "# " + fileName + "\n\n";
                        TextEdit edit = new TextEdit(
                                new LspRange(new LspPosition(0, 0), new LspPosition(0, 0)),
                                stub);
                        out.add(new CodeAction(
                                title,
                                CodeActionKind.QUICKFIX,
                                Collections.singletonList(diag),
                                true,
                                new WorkspaceEdit(Collections.singletonMap(targetUri, Collections.singletonList(edit))),
                                null,
                                null));
                    }
                    break;
                }
                case "JS_DUPLICATE_KEY":
                case "JSON_DUPLICATE_KEY": {
                    Object keyObj = data.get("key");
                    Object rangeObj = data.get("lineRange");
                    String key = keyObj instanceof String ? (String) keyObj : null;
                    LspRange delRange = rangeObj instanceof LspRange ? (LspRange) rangeObj : diag.range;
                    if (key != null && !key.isEmpty() && delRange != null) {
                        String title = stringProvider.format(
                                IdeStringProvider.KEY_QUICK_FIX_REMOVE_DUPLICATE_KEY,
                                "Remove duplicate key '%1$s'",
                                key);
                        TextEdit edit = new TextEdit(delRange, "");
                        out.add(new CodeAction(
                                title,
                                CodeActionKind.QUICKFIX,
                                Collections.singletonList(diag),
                                true,
                                new WorkspaceEdit(Collections.singletonMap(uri, Collections.singletonList(edit))),
                                null,
                                null));
                    }
                    break;
                }
                default:
                    break;
            }
        }
        return out;
    }

    public void requestDocumentSymbols(@NonNull String uri,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<DocumentSymbol>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }
                LanguagePlugin.DocumentSymbolProvider provider =
                        languageHub.getDocumentSymbolProvider(snapshot.getLanguageId());
                if (provider == null) {
                    LanguagePlugin plugin = languageHub.getPluginForUri(uri);
                    if (plugin != null) {
                        provider = languageHub.getDocumentSymbolProvider(plugin.getLanguageId());
                    }
                }
                if (provider != null) {
                    List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, token);
                    if (token != null && token.isCancelled()) {
                        return;
                    }
                    deliverResult(cb, symbols != null ? symbols : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    public void requestFoldingRanges(@NonNull String uri,
                                     @Nullable CancellationToken token,
                                     @NonNull Callback<List<FoldingRange>> cb) {
        if (token != null && token.isCancelled()) {
            return;
        }
        String normUri = UriNormalizer.normalize(uri);
        final String key = normUri != null ? normUri : uri;
        final CancellationToken effectiveToken = new CancellationToken();
        final Runnable parentCancelListener = token != null ? effectiveToken::cancel : null;
        if (token != null) {
            token.onCancelled(parentCancelListener);
        }
        CancellationToken previous = activeFoldingTokens.put(key, effectiveToken);
        if (previous != null) {
            previous.cancel();
        }

        scheduler.runOnCpu(() -> {
            try {
                if (effectiveToken.isCancelled()) {
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (effectiveToken.isCancelled()) {
                    return;
                }
                if (snapshot == null) {
                    deliverFoldingResult(cb, Collections.emptyList(), effectiveToken);
                    return;
                }
                LanguagePlugin.FoldingRangeProvider provider =
                        languageHub.getFoldingRangeProvider(snapshot.getLanguageId());
                if (provider == null) {
                    LanguagePlugin plugin = languageHub.getPluginForUri(uri);
                    if (plugin != null) {
                        provider = languageHub.getFoldingRangeProvider(plugin.getLanguageId());
                    }
                }
                if (provider != null) {
                    List<FoldingRange> ranges = provider.provideFoldingRanges(snapshot, effectiveToken);
                    if (effectiveToken.isCancelled()) {
                        return;
                    }
                    deliverFoldingResult(cb, ranges != null ? ranges : Collections.emptyList(), effectiveToken);
                } else {
                    deliverFoldingResult(cb, Collections.emptyList(), effectiveToken);
                }
            } catch (Throwable t) {
                if (!effectiveToken.isCancelled()) {
                    deliverError(cb, t.getMessage());
                }
            } finally {
                activeFoldingTokens.remove(key, effectiveToken);
                if (token != null && parentCancelListener != null) {
                    token.removeListener(parentCancelListener);
                }
            }
        });
    }

    private void deliverFoldingResult(@NonNull Callback<List<FoldingRange>> callback,
                                      @NonNull List<FoldingRange> result,
                                      @NonNull CancellationToken token) {
        scheduler.runOnMain(() -> {
            if (!token.isCancelled()) {
                callback.onResult(result);
            }
        });
    }

    public void requestFormatting(@NonNull String uri,
                                  @NonNull FormattingOptions options,
                                  @NonNull Callback<List<TextEdit>> cb) {
        requestFormatting(uri, options, null, cb);
    }

    public void requestFormatting(@NonNull String uri,
                                  @NonNull FormattingOptions options,
                                  @Nullable CancellationToken token,
                                  @NonNull Callback<List<TextEdit>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }
                String langId = snapshot.getLanguageId();
                if ("plaintext".equalsIgnoreCase(langId)) {
                    langId = languageHub.resolveLanguageId(uri);
                }
                LspServer server = languageHub.getOrStartServer(langId);
                if (server != null && server.isReady()) {
                    List<TextEdit> edits = server.formatting(
                            new DocumentFormattingParams(new TextDocumentIdentifier(snapshot.getUri()), options),
                            token);
                    deliverResult(cb, edits != null ? edits : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    public void requestRangeFormatting(@NonNull String uri,
                                       @NonNull LspRange range,
                                       @NonNull FormattingOptions options,
                                       @Nullable CancellationToken token,
                                       @NonNull Callback<List<TextEdit>> cb) {
        scheduler.runOnCpu(() -> {
            try {
                if (token != null && token.isCancelled()) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }
                TextSnapshot snapshot = documentSync.resolveSnapshot(uri);
                if (snapshot == null) {
                    deliverResult(cb, Collections.emptyList());
                    return;
                }
                String langId = snapshot.getLanguageId();
                if ("plaintext".equalsIgnoreCase(langId)) {
                    langId = languageHub.resolveLanguageId(uri);
                }
                LspServer server = languageHub.getOrStartServer(langId);
                if (server != null && server.isReady()) {
                    List<TextEdit> edits = server.rangeFormatting(
                            new DocumentRangeFormattingParams(
                                    new TextDocumentIdentifier(snapshot.getUri()), range, options),
                            token);
                    deliverResult(cb, edits != null ? edits : Collections.emptyList());
                } else {
                    deliverResult(cb, Collections.emptyList());
                }
            } catch (Throwable t) {
                deliverError(cb, t.getMessage());
            }
        });
    }

    @Nullable
    public static String findImportSpecifierOnLine(@NonNull String line, int col) {
        if (line == null) {
            return null;
        }
        String trimmed = line.trim();
        boolean hasFrom = line.contains("from ") || line.contains("from\t");
        boolean isImportExport = trimmed.startsWith("import") || trimmed.startsWith("export")
                || line.contains("import ") || line.contains("export ")
                || line.contains("require(") || line.contains("import(");
        if (!hasFrom && !isImportExport) {
            return null;
        }

        List<int[]> quotedRanges = new ArrayList<>();
        int firstQuote = -1;
        char quoteChar = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                if (firstQuote == -1) {
                    firstQuote = i;
                    quoteChar = c;
                } else if (c == quoteChar) {
                    quotedRanges.add(new int[]{firstQuote, i});
                    firstQuote = -1;
                    quoteChar = 0;
                }
            }
        }
        if (quotedRanges.isEmpty()) {
            return null;
        }

        int fromIdx = -1;
        int idx1 = line.indexOf("from ");
        int idx2 = line.indexOf("from\t");
        if (idx1 != -1 && idx2 != -1) {
            fromIdx = Math.min(idx1, idx2);
        } else if (idx1 != -1) {
            fromIdx = idx1;
        } else {
            fromIdx = idx2;
        }

        if (fromIdx != -1) {
            for (int[] r : quotedRanges) {
                if (r[0] > fromIdx) {
                    int startQuote = r[0];
                    int endQuote = r[1];
                    int endThreshold = Math.min(line.length(), endQuote + 2);
                    if (col >= fromIdx && col <= endThreshold) {
                        return line.substring(startQuote + 1, endQuote);
                    }
                    if (col >= startQuote && col <= endQuote + 1) {
                        return line.substring(startQuote + 1, endQuote);
                    }
                    return null;
                }
            }
        }

        for (int[] r : quotedRanges) {
            int startQuote = r[0];
            int endQuote = r[1];
            if (col >= startQuote && col <= endQuote + 1) {
                return line.substring(startQuote + 1, endQuote);
            }
            if (line.contains("require(") || line.contains("import(")) {
                int callIdx = line.indexOf("require(");
                if (callIdx == -1) {
                    callIdx = line.indexOf("import(");
                }
                if (callIdx != -1 && col >= callIdx && col <= endQuote + 1) {
                    return line.substring(startQuote + 1, endQuote);
                }
            }
            if (trimmed.startsWith("import ") && !line.contains("{")) {
                int impIdx = line.indexOf("import");
                if (col >= impIdx && col <= endQuote + 1) {
                    return line.substring(startQuote + 1, endQuote);
                }
            }
        }
        return null;
    }

    private static String resolveRelativeTargetUri(String baseUri, String relativePath) {
        String cleanBase = baseUri.startsWith("file://") ? baseUri.substring(7) : baseUri;
        File parent = new File(cleanBase).getParentFile();
        return (parent != null ? new File(parent, relativePath) : new File(relativePath)).toURI().toString();
    }

    @Nullable
    private static VirtualFile firstNonNull(@Nullable VirtualFile primary, @Nullable VirtualFile secondary) {
        return primary != null ? primary : secondary;
    }

    private <T> void deliverResult(@NonNull Callback<T> callback, @Nullable T result) {
        scheduler.runOnMain(() -> callback.onResult(result));
    }

    private <T> void deliverError(@NonNull Callback<T> callback, @Nullable String message) {
        scheduler.runOnMain(() -> callback.onError(message));
    }
}
