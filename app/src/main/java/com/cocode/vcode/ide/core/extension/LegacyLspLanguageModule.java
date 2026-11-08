package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.LspClientManager;
import com.cocode.vcode.ide.core.lsp.LspCompletionItem;
import com.cocode.vcode.ide.core.lsp.LspDocument;
import com.cocode.vcode.ide.core.lsp.LspLocation;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CodeActionContext;
import com.cocode.vcode.ide.core.lsp.model.CodeActionParams;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.CompletionParams;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.DocumentDiagnosticParams;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.MarkupContent;
import com.cocode.vcode.ide.core.lsp.model.MarkupKind;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Adapter module bridging existing {@link LspServer} implementations to the
 * modern {@link LanguageModule} interface and {@link LanguageServiceProviderRegistry}.
 */
public abstract class LegacyLspLanguageModule implements LanguageModule {

    private final String languageId;
    private final List<String> fileExtensions;

    protected LegacyLspLanguageModule(@NonNull String languageId, @NonNull List<String> fileExtensions) {
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.fileExtensions = Collections.unmodifiableList(new ArrayList<>(fileExtensions));
    }

    @NonNull
    @Override
    public String getLanguageId() {
        return languageId;
    }

    @NonNull
    @Override
    public List<String> getFileExtensions() {
        return fileExtensions;
    }

    @Nullable
    protected LspServer getServer() {
        return LspClientManager.getInstance().getServer(languageId);
    }

    @Override
    public void registerProviders(@NonNull LanguageServiceProviderRegistry registry) {
        // Completion Provider
        registry.registerCompletionProvider(languageId, (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getServer();
            if (server == null || !server.isReady()) return Collections.emptyList();

            com.cocode.vcode.ide.core.lsp.LspDocument existingDoc = com.cocode.vcode.ide.core.lsp.LspDocumentManager.getInstance().getDocument(snapshot.getUri());
            if (existingDoc == null || snapshot.getVersion() >= existingDoc.version) {
                com.cocode.vcode.ide.core.lsp.LspDocumentManager.getInstance().updateDocument(snapshot.getUri(), snapshot.getText().toString(), snapshot.getVersion());
            }
            CompletionParams params = new CompletionParams(
                    new TextDocumentIdentifier(snapshot.getUri()),
                    position
            );
            List<CompletionItem> modelItems = server.completion(params, token);
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (modelItems != null && !modelItems.isEmpty()) {
                return modelItems;
            }

            // Fallback to legacy completion
            LspDocument doc = snapshot.toLspDocument();
            com.cocode.vcode.ide.core.lsp.LspPosition pos =
                    new com.cocode.vcode.ide.core.lsp.LspPosition(position.line, position.character);
            List<LspCompletionItem> legacyItems = server.completion(doc, pos);
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (legacyItems == null || legacyItems.isEmpty()) return Collections.emptyList();

            List<CompletionItem> converted = new ArrayList<>(legacyItems.size());
            for (LspCompletionItem item : legacyItems) {
                if (item == null) continue;
                MarkupContent docContent = (item.documentation != null && !item.documentation.isEmpty())
                        ? new MarkupContent(MarkupKind.PLAIN_TEXT, item.documentation)
                        : null;
                String insert = (item.insertText != null && !item.insertText.isEmpty()) ? item.insertText : item.label;
                converted.add(new CompletionItem(
                        item.label,
                        insert,
                        CompletionItemKind.fromValue(item.kind),
                        item.detail,
                        docContent
                ));
            }
            return converted;
        });

        // Diagnostic Provider
        registry.registerDiagnosticProvider(languageId, (snapshot, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getServer();
            if (server == null || !server.isReady()) return Collections.emptyList();

            DocumentDiagnosticParams params = new DocumentDiagnosticParams(
                    new TextDocumentIdentifier(snapshot.getUri())
            );
            List<Diagnostic> diags = server.diagnostics(params, token);
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (diags != null && !diags.isEmpty()) {
                return diags;
            }

            // Fallback to legacy problems
            LspDocument doc = snapshot.toLspDocument();
            List<Problem> problems = server.diagnostics(doc);
            if (token != null && token.isCancelled()) return Collections.emptyList();
            if (problems == null || problems.isEmpty()) return Collections.emptyList();

            List<Diagnostic> converted = new ArrayList<>(problems.size());
            for (Problem p : problems) {
                if (p == null) continue;
                int startLine = Math.max(0, p.getLine() - 1);
                int startCol = Math.max(0, p.getColumn() - 1);
                int endCol = startCol + Math.max(1, p.getLength());
                LspPosition start = new LspPosition(startLine, startCol);
                LspPosition end = new LspPosition(startLine, endCol);

                DiagnosticSeverity sev = DiagnosticSeverity.WARNING;
                if (p.getSeverity() == Problem.Severity.ERROR) {
                    sev = DiagnosticSeverity.ERROR;
                } else if (p.getSeverity() == Problem.Severity.INFO) {
                    sev = DiagnosticSeverity.INFORMATION;
                }

                converted.add(new Diagnostic(
                        new LspRange(start, end),
                        sev,
                        p.getCode() != null ? p.getCode() : languageId,
                        languageId,
                        p.getMessage()
                ));
            }
            return converted;
        });

        // Hover Provider
        registry.registerHoverProvider(languageId, (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return null;
            LspServer server = getServer();
            if (server == null || !server.isReady()) return null;

            LspDocument doc = snapshot.toLspDocument();
            com.cocode.vcode.ide.core.lsp.LspPosition pos =
                    new com.cocode.vcode.ide.core.lsp.LspPosition(position.line, position.character);
            return server.hover(doc, pos);
        });

        // Definition Provider
        registry.registerDefinitionProvider(languageId, (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return null;
            LspServer server = getServer();
            if (server == null || !server.isReady()) return null;

            LspDocument doc = snapshot.toLspDocument();
            com.cocode.vcode.ide.core.lsp.LspPosition pos =
                    new com.cocode.vcode.ide.core.lsp.LspPosition(position.line, position.character);
            return server.definition(doc, pos);
        });

        // Code Action Provider
        registry.registerCodeActionProvider(languageId, (snapshot, range, diagnostics, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getServer();
            if (server == null || !server.isReady()) return Collections.emptyList();

            CodeActionParams params = new CodeActionParams(
                    new TextDocumentIdentifier(snapshot.getUri()),
                    range,
                    new CodeActionContext(diagnostics)
            );
            List<CodeAction> actions = server.codeAction(params, token);
            return actions != null ? actions : Collections.emptyList();
        });

        // References Provider
        registry.registerReferencesProvider(languageId, (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getServer();
            if (server == null || !server.isReady()) return Collections.emptyList();

            LspDocument doc = snapshot.toLspDocument();
            com.cocode.vcode.ide.core.lsp.LspPosition pos =
                    new com.cocode.vcode.ide.core.lsp.LspPosition(position.line, position.character);
            List<LspLocation> refs = server.references(doc, pos);
            return refs != null ? refs : Collections.emptyList();
        });

        // Signature Help Provider
        registry.registerSignatureHelpProvider(languageId, (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return null;
            LspServer server = getServer();
            if (server == null || !server.isReady()) return null;

            LspDocument doc = snapshot.toLspDocument();
            com.cocode.vcode.ide.core.lsp.LspPosition pos =
                    new com.cocode.vcode.ide.core.lsp.LspPosition(position.line, position.character);
            return server.signatureHelp(doc, pos);
        });

        // Rename Provider
        registry.registerRenameProvider(languageId, (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getServer();
            if (server == null || !server.isReady()) return Collections.emptyList();

            LspDocument doc = snapshot.toLspDocument();
            com.cocode.vcode.ide.core.lsp.LspPosition pos =
                    new com.cocode.vcode.ide.core.lsp.LspPosition(position.line, position.character);
            List<LspLocation> renames = server.rename(doc, pos);
            return renames != null ? renames : Collections.emptyList();
        });

        // Document Sync Provider
        registry.registerDocumentSyncProvider(languageId, new LanguageServiceProviderRegistry.DocumentSyncProvider() {
            @Override
            public void didOpen(@NonNull TextSnapshot snapshot) {
                LspServer server = getServer();
                if (server != null && server.isReady()) {
                    server.didOpen(new TextDocumentItem(
                            snapshot.getUri(),
                            snapshot.getLanguageId(),
                            snapshot.getVersion(),
                            snapshot.getText()
                    ));
                }
            }

            @Override
            public void didChange(@NonNull TextSnapshot snapshot, @NonNull DocumentStore.EditDiff editDiff) {
                LspServer server = getServer();
                if (server != null && server.isReady()) {
                    VersionedTextDocumentIdentifier docId =
                            new VersionedTextDocumentIdentifier(snapshot.getUri(), snapshot.getVersion());
                    List<TextDocumentContentChangeEvent> changes = Collections.singletonList(
                            new TextDocumentContentChangeEvent(snapshot.getText())
                    );
                    server.didChange(docId, changes);
                }
            }

            @Override
            public void didSave(@NonNull TextSnapshot snapshot) {
                LspServer server = getServer();
                if (server != null && server.isReady()) {
                    server.didSave(new TextDocumentIdentifier(snapshot.getUri()));
                }
            }

            @Override
            public void didClose(@NonNull String uri) {
                LspServer server = getServer();
                if (server != null && server.isReady()) {
                    server.didClose(new TextDocumentIdentifier(uri));
                }
            }
        });

        // Parser Provider
        registry.registerParserProvider(languageId, this::createParser);
    }
}
