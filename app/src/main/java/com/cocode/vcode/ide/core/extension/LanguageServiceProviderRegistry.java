package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.provider.DocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.FoldingRangeProvider;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry holding language intelligence capability providers (completion, diagnostics,
 * hover, definition, code actions, and document sync) keyed by LSP language identifier.
 */
public final class LanguageServiceProviderRegistry {

    @FunctionalInterface
    public interface CompletionProvider {
        @NonNull
        List<CompletionItem> provideCompletion(@NonNull TextSnapshot snapshot,
                                               @NonNull LspPosition position,
                                               @Nullable CancellationToken token);
    }

    @FunctionalInterface
    public interface DiagnosticProvider {
        @NonNull
        List<Diagnostic> provideDiagnostics(@NonNull TextSnapshot snapshot,
                                            @Nullable CancellationToken token);
    }

    @FunctionalInterface
    public interface HoverProvider {
        @Nullable
        HoverInfo provideHover(@NonNull TextSnapshot snapshot,
                               @NonNull LspPosition position,
                               @Nullable CancellationToken token);
    }

    @FunctionalInterface
    public interface DefinitionProvider {
        @Nullable
        LspLocation provideDefinition(@NonNull TextSnapshot snapshot,
                                      @NonNull LspPosition position,
                                      @Nullable CancellationToken token);
    }

    @FunctionalInterface
    public interface CodeActionProvider {
        @NonNull
        List<CodeAction> provideCodeActions(@NonNull TextSnapshot snapshot,
                                            @NonNull LspRange range,
                                            @NonNull List<Diagnostic> diagnostics,
                                            @Nullable CancellationToken token);
    }

    @FunctionalInterface
    public interface ReferencesProvider {
        @NonNull
        List<LspLocation> provideReferences(@NonNull TextSnapshot snapshot,
                                            @NonNull LspPosition position,
                                            @Nullable CancellationToken token);
    }

    @FunctionalInterface
    public interface SignatureHelpProvider {
        @Nullable
        com.cocode.vcode.ide.core.lsp.LspSignatureHelp provideSignatureHelp(@NonNull TextSnapshot snapshot,
                                                                          @NonNull LspPosition position,
                                                                          @Nullable CancellationToken token);
    }

    @FunctionalInterface
    public interface RenameProvider {
        @NonNull
        List<LspLocation> provideRename(@NonNull TextSnapshot snapshot,
                                        @NonNull LspPosition position,
                                        @Nullable CancellationToken token);
    }

    public interface DocumentSyncProvider {
        default void didOpen(@NonNull TextSnapshot snapshot) {}
        default void didChange(@NonNull TextSnapshot snapshot, @NonNull DocumentStore.EditDiff editDiff) {}
        default void didSave(@NonNull TextSnapshot snapshot) {}
        default void didClose(@NonNull String uri) {}
    }

    @FunctionalInterface
    public interface ParserProvider {
        @NonNull
        com.cocode.vcode.ide.core.language.SyntaxParser createParser();
    }

    private final Map<String, CompletionProvider> completionProviders = new ConcurrentHashMap<>();
    private final Map<String, DiagnosticProvider> diagnosticProviders = new ConcurrentHashMap<>();
    private final Map<String, HoverProvider> hoverProviders = new ConcurrentHashMap<>();
    private final Map<String, DefinitionProvider> definitionProviders = new ConcurrentHashMap<>();
    private final Map<String, CodeActionProvider> codeActionProviders = new ConcurrentHashMap<>();
    private final Map<String, ReferencesProvider> referencesProviders = new ConcurrentHashMap<>();
    private final Map<String, SignatureHelpProvider> signatureHelpProviders = new ConcurrentHashMap<>();
    private final Map<String, RenameProvider> renameProviders = new ConcurrentHashMap<>();
    private final Map<String, DocumentSyncProvider> syncProviders = new ConcurrentHashMap<>();
    private final Map<String, ParserProvider> parserProviders = new ConcurrentHashMap<>();
    private final Map<String, DocumentSymbolProvider> documentSymbolProviders = new ConcurrentHashMap<>();
    private final Map<String, FoldingRangeProvider> foldingRangeProviders = new ConcurrentHashMap<>();

    private static String normalize(@Nullable String languageId) {
        return (languageId != null) ? languageId.toLowerCase(Locale.ROOT).trim() : "plaintext";
    }

    public void registerCompletionProvider(@NonNull String languageId, @NonNull CompletionProvider provider) {
        completionProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public CompletionProvider getCompletionProvider(@Nullable String languageId) {
        return completionProviders.get(normalize(languageId));
    }

    public void registerDiagnosticProvider(@NonNull String languageId, @NonNull DiagnosticProvider provider) {
        diagnosticProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public DiagnosticProvider getDiagnosticProvider(@Nullable String languageId) {
        return diagnosticProviders.get(normalize(languageId));
    }

    public void registerHoverProvider(@NonNull String languageId, @NonNull HoverProvider provider) {
        hoverProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public HoverProvider getHoverProvider(@Nullable String languageId) {
        return hoverProviders.get(normalize(languageId));
    }

    public void registerDefinitionProvider(@NonNull String languageId, @NonNull DefinitionProvider provider) {
        definitionProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public DefinitionProvider getDefinitionProvider(@Nullable String languageId) {
        return definitionProviders.get(normalize(languageId));
    }

    public void registerCodeActionProvider(@NonNull String languageId, @NonNull CodeActionProvider provider) {
        codeActionProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public CodeActionProvider getCodeActionProvider(@Nullable String languageId) {
        return codeActionProviders.get(normalize(languageId));
    }

    public void registerReferencesProvider(@NonNull String languageId, @NonNull ReferencesProvider provider) {
        referencesProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public ReferencesProvider getReferencesProvider(@Nullable String languageId) {
        return referencesProviders.get(normalize(languageId));
    }

    public void registerSignatureHelpProvider(@NonNull String languageId, @NonNull SignatureHelpProvider provider) {
        signatureHelpProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public SignatureHelpProvider getSignatureHelpProvider(@Nullable String languageId) {
        return signatureHelpProviders.get(normalize(languageId));
    }

    public void registerRenameProvider(@NonNull String languageId, @NonNull RenameProvider provider) {
        renameProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public RenameProvider getRenameProvider(@Nullable String languageId) {
        return renameProviders.get(normalize(languageId));
    }

    public void registerDocumentSyncProvider(@NonNull String languageId, @NonNull DocumentSyncProvider provider) {
        syncProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public DocumentSyncProvider getDocumentSyncProvider(@Nullable String languageId) {
        return syncProviders.get(normalize(languageId));
    }

    public void registerParserProvider(@NonNull String languageId, @NonNull ParserProvider provider) {
        parserProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public ParserProvider getParserProvider(@Nullable String languageId) {
        return parserProviders.get(normalize(languageId));
    }

    public void registerDocumentSymbolProvider(@NonNull String languageId, @NonNull DocumentSymbolProvider provider) {
        documentSymbolProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public DocumentSymbolProvider getDocumentSymbolProvider(@Nullable String languageId) {
        return documentSymbolProviders.get(normalize(languageId));
    }

    public void registerFoldingRangeProvider(@NonNull String languageId, @NonNull FoldingRangeProvider provider) {
        foldingRangeProviders.put(normalize(languageId), provider);
    }

    @Nullable
    public FoldingRangeProvider getFoldingRangeProvider(@Nullable String languageId) {
        return foldingRangeProviders.get(normalize(languageId));
    }

    public void clear() {
        completionProviders.clear();
        diagnosticProviders.clear();
        hoverProviders.clear();
        definitionProviders.clear();
        codeActionProviders.clear();
        referencesProviders.clear();
        signatureHelpProviders.clear();
        renameProviders.clear();
        syncProviders.clear();
        parserProviders.clear();
        documentSymbolProviders.clear();
        foldingRangeProviders.clear();
    }
}
