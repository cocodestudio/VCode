package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.language.base.DomNode;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * Unified Service Provider Interface (SPI) for a programming or markup language in VCode.
 * Each plugin owns its declarative {@link LanguageDescriptor} along with optional factories
 * for LSP servers, parsers, highlighters, formatters, and feature providers.
 */
public interface LanguagePlugin {

    @NonNull
    LanguageDescriptor getDescriptor();

    @NonNull
    default String getLanguageId() {
        return getDescriptor().getId();
    }

    @Nullable
    default LspServer createLspServer() {
        return null;
    }

    @NonNull
    default ServerCapabilities getServerCapabilities() {
        return ServerCapabilities.NONE;
    }

    @NonNull
    default SyntaxParser createParser() {
        return LanguageHub.getInstance().createDefaultSyntaxParser(getLanguageId(), getDescriptor().hasTreeSitterGrammar());
    }

    @Nullable
    default SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
        return null;
    }

    @Nullable
    default SyntaxHighlighter createHighlighter() {
        return createHighlighter(SyntaxColorPalette.Global.get());
    }

    /**
     * Wraps a Java fallback highlighter with Tree-sitter when native parsing is available.
     */
    @NonNull
    default SyntaxHighlighter wrapWithTreeSitter(@Nullable SyntaxColorPalette palette,
                                                   @NonNull SyntaxHighlighter fallback) {
        if (getDescriptor().hasTreeSitterGrammar()) {
            return LanguageHub.getInstance().wrapHighlighterWithTreeSitter(palette, getLanguageId(), fallback);
        }
        return fallback;
    }

    @Nullable
    default BaseFormatter createFormatter() {
        return null;
    }

    @Nullable
    default AutoCompleteEngine createAutoCompleteEngine() {
        return null;
    }

    @Nullable
    default DomNode parseToDom(@Nullable CharSequence text) {
        return null;
    }

    /**
     * Parses a document into an {@link IndexedParseState} for the diagnostic rule engine,
     * reusing a pre-parsed syntax tree when supplied.
     */
    @Nullable
    default IndexedParseState parseForDiagnostics(@Nullable File file,
                                                    @NonNull String text,
                                                    @Nullable Object existingTree) {
        return null;
    }

    default boolean shouldDisplaySignatureHelp(@Nullable String text,
                                               int openParen,
                                               int cursorOffset,
                                               boolean isTextChange,
                                               boolean isAlreadyVisible) {
        return true;
    }

    /**
     * Resolves an unclosed markup tag name immediately preceding {@code >} when auto-close is supported,
     * returning {@code null} for void tags or non-markup languages.
     */
    @Nullable
    default String resolveAutoCloseTagName(@NonNull String fullText, int cursorBeforeGt) {
        return null;
    }

    /**
     * Extracts indexable top-level symbols from a document snapshot.
     */
    @NonNull
    default List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        return Collections.emptyList();
    }

    /**
     * Returns the unified workspace symbol extractor for this language, if supported.
     */
    @Nullable
    default SymbolIndexExtractor indexExtractor() {
        return null;
    }

    @Nullable
    default CompletionProvider createCompletionProvider() {
        return null;
    }

    @Nullable
    default DiagnosticProvider createDiagnosticProvider() {
        return null;
    }

    @Nullable
    default HoverProvider createHoverProvider() {
        return null;
    }

    @Nullable
    default DefinitionProvider createDefinitionProvider() {
        return null;
    }

    @Nullable
    default CodeActionProvider createCodeActionProvider() {
        return null;
    }

    @Nullable
    default ReferencesProvider createReferencesProvider() {
        return null;
    }

    @Nullable
    default SignatureHelpProvider createSignatureHelpProvider() {
        return null;
    }

    @Nullable
    default RenameProvider createRenameProvider() {
        return null;
    }

    @Nullable
    default DocumentSymbolProvider createDocumentSymbolProvider() {
        return null;
    }

    @Nullable
    default FoldingRangeProvider createFoldingRangeProvider() {
        return null;
    }

    @Nullable
    default DocumentSyncProvider createDocumentSyncProvider() {
        return null;
    }

    // -------------------------------------------------------------------------
    // Canonical LSP 3.17 Feature Provider Interfaces
    // -------------------------------------------------------------------------

    @FunctionalInterface
    interface CompletionProvider {
        @NonNull
        List<CompletionItem> provideCompletions(@NonNull TextSnapshot snapshot,
                                                @NonNull LspPosition position,
                                                @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface DiagnosticProvider {
        @NonNull
        List<Diagnostic> provideDiagnostics(@NonNull TextSnapshot snapshot,
                                            @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface HoverProvider {
        @Nullable
        Hover provideHover(@NonNull TextSnapshot snapshot,
                           @NonNull LspPosition position,
                           @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface DefinitionProvider {
        @NonNull
        List<LspLocation> provideDefinition(@NonNull TextSnapshot snapshot,
                                            @NonNull LspPosition position,
                                            @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface CodeActionProvider {
        @NonNull
        List<CodeAction> provideCodeActions(@NonNull TextSnapshot snapshot,
                                            @NonNull LspRange range,
                                            @NonNull List<Diagnostic> diagnostics,
                                            @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface ReferencesProvider {
        @NonNull
        List<LspLocation> provideReferences(@NonNull TextSnapshot snapshot,
                                            @NonNull LspPosition position,
                                            @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface SignatureHelpProvider {
        @Nullable
        SignatureHelp provideSignatureHelp(@NonNull TextSnapshot snapshot,
                                           @NonNull LspPosition position,
                                           @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface RenameProvider {
        @NonNull
        List<LspLocation> provideRename(@NonNull TextSnapshot snapshot,
                                        @NonNull LspPosition position,
                                        @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface ParserProvider {
        @NonNull
        SyntaxParser createParser();
    }

    @FunctionalInterface
    interface DocumentSymbolProvider {
        @NonNull
        List<DocumentSymbol> provideDocumentSymbols(@NonNull TextSnapshot snapshot,
                                                    @Nullable CancellationToken token);
    }

    @FunctionalInterface
    interface FoldingRangeProvider {
        @NonNull
        List<FoldingRange> provideFoldingRanges(@NonNull TextSnapshot snapshot,
                                                @Nullable CancellationToken token);
    }

    interface DocumentSyncProvider {
        void didOpen(@NonNull TextSnapshot snapshot);

        void didChange(@NonNull TextSnapshot snapshot, @NonNull DocumentStore.EditDiff editDiff);

        void didSave(@NonNull TextSnapshot snapshot);

        void didClose(@NonNull String uri);
    }
}
