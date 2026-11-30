package com.cocode.vcode.ide.core.lsp.middleware;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.List;

/**
 * Interceptor pipeline for LSP requests and responses, allowing framework extensions,
 * caching layers, or analytics to enrich language server results without altering server code.
 */
public interface LspMiddleware {

    default List<CompletionItem> onCompletion(TextSnapshot doc, LspPosition pos, List<CompletionItem> items) {
        return items;
    }

    default List<Diagnostic> onDiagnostics(TextSnapshot doc, List<Diagnostic> diagnostics) {
        return diagnostics;
    }

    default SignatureHelp onSignatureHelp(TextSnapshot doc, LspPosition pos, SignatureHelp help) {
        return help;
    }

    default Hover onHover(TextSnapshot doc, LspPosition pos, Hover hover) {
        return hover;
    }
}
