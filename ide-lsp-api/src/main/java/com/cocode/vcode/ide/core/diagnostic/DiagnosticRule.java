package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

/**
 * Pluggable diagnostic validation rule.
 * Inspects a parsed syntax tree and virtual file to report syntactic or semantic problems.
 */
public interface DiagnosticRule {

    /**
     * Unique identifier for this diagnostic rule.
     */
    @NonNull
    String getId();

    /**
     * Language identifier(s) this rule targets (e.g. "javascript", "typescript", "html", "css", "markdown").
     */
    @NonNull
    String[] getSupportedLanguages();

    /**
     * Diagnostic lane this rule runs in (FAST for syntax errors, SLOW for semantic checks).
     */
    @NonNull
    default DiagnosticLane getLane() {
        return DiagnosticLane.SLOW;
    }

    /**
     * Evaluates the rule against the provided parsed syntax tree.
     * Implementations must periodically check {@code token.isCancelled()} during iterative passes
     * to prevent background CPU churn when the user resumes typing.
     *
     * @param file  virtual file being checked
     * @param parse parsed AST and token stream representation
     * @param out   collector to report diagnostics or problems into
     * @param token cooperative cancellation token
     */
    void check(@NonNull VirtualFile file,
               @NonNull IndexedParseState parse,
               @NonNull DiagnosticCollector out,
               @Nullable CancellationToken token);
}
