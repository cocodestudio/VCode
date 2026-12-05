package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.diagnostic.ProblemCode;
import com.cocode.vcode.ide.core.diagnostic.analyzers.SyntaxMessageFormatter;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Extracts high-precision syntax errors and missing token diagnostics directly from
 * native Tree-Sitter Concrete Syntax Trees (CST).
 *
 * <p>Unlike heuristic regex scanning or brittle hand-rolled parsers, Tree-Sitter's error
 * recovery pinpoints exact error nodes ((ERROR) and MISSING tokens) without emitting
 * false positives on modern syntax constructs or generic expressions.
 */
public final class TreeSitterDiagnosticProvider {

    private static final String SOURCE_TREESITTER = "treesitter";
    private static final String CODE_SYNTAX_ERROR = "SYNTAX_ERROR";
    private static final String CODE_SYNTAX_MISSING = "SYNTAX_MISSING";

    private TreeSitterDiagnosticProvider() {
    }

    /**
     * Extracts LSP {@link Diagnostic} items from a reference-counted {@link CstLease}.
     */
    @NonNull
    public static List<Diagnostic> getDiagnostics(@Nullable CstLease lease,
                                                  @Nullable String sourceText) {
        return getDiagnostics(lease, sourceText, null);
    }

    /**
     * Extracts LSP {@link Diagnostic} items from a reference-counted {@link CstLease} with language context.
     */
    @NonNull
    public static List<Diagnostic> getDiagnostics(@Nullable CstLease lease,
                                                  @Nullable String sourceText,
                                                  @Nullable String langId) {
        if (lease == null || lease.isClosed()) {
            return Collections.emptyList();
        }
        return getDiagnostics(lease.nativeTreePtr(), sourceText, langId);
    }

    /**
     * Extracts LSP {@link Diagnostic} items from a {@link ParseResult}.
     */
    @NonNull
    public static List<Diagnostic> getDiagnostics(@Nullable ParseResult parseResult,
                                                 @Nullable String sourceText) {
        return getDiagnostics(parseResult, sourceText, null);
    }

    /**
     * Extracts LSP {@link Diagnostic} items from a {@link ParseResult} with language context.
     */
    @NonNull
    public static List<Diagnostic> getDiagnostics(@Nullable ParseResult parseResult,
                                                 @Nullable String sourceText,
                                                 @Nullable String langId) {
        if (parseResult == null || parseResult.isClosed()) {
            return Collections.emptyList();
        }
        return getDiagnostics(parseResult.getNativeTreeHandle(), sourceText, langId);
    }

    /**
     * Extracts LSP {@link Diagnostic} items from a native tree pointer.
     */
    @NonNull
    public static List<Diagnostic> getDiagnostics(long nativeTreeHandle,
                                                 @Nullable String sourceText) {
        return getDiagnostics(nativeTreeHandle, sourceText, null);
    }

    /**
     * Extracts LSP {@link Diagnostic} items from a native tree pointer with language context.
     */
    @NonNull
    public static List<Diagnostic> getDiagnostics(long nativeTreeHandle,
                                                 @Nullable String sourceText,
                                                 @Nullable String langId) {
        if (nativeTreeHandle == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return Collections.emptyList();
        }

        int[] raw;
        try {
            raw = TreeSitterNativePort.Global.get().getSyntaxErrors(nativeTreeHandle);
        } catch (Throwable t) {
            return Collections.emptyList();
        }

        if (raw == null || raw.length == 0) {
            return Collections.emptyList();
        }

        int stride = (raw.length % 5 == 0) ? 5 : 4;
        int errorCount = raw.length / stride;
        List<Diagnostic> diagnostics = new ArrayList<>(errorCount);

        for (int i = 0; i + stride <= raw.length; i += stride) {
            int startRow = raw[i];
            int startCol = raw[i + 1];
            int endRow = raw[i + 2];
            int endCol = raw[i + 3];
            boolean isMissing = (stride >= 5 && raw[i + 4] == 1);

            // Ensure zero-width missing tokens have a visible single-character range
            if (startRow == endRow && startCol == endCol) {
                endCol = startCol + 1;
            }

            String message = SyntaxMessageFormatter.format(
                    langId, sourceText, startRow, startCol, endRow, endCol, isMissing);

            LspPosition start = new LspPosition(startRow, startCol);
            LspPosition end = new LspPosition(endRow, endCol);
            LspRange range = new LspRange(start, end);

            diagnostics.add(new Diagnostic(
                    range,
                    DiagnosticSeverity.ERROR,
                    isMissing ? CODE_SYNTAX_MISSING : CODE_SYNTAX_ERROR,
                    SOURCE_TREESITTER,
                    message
            ));
        }

        return diagnostics;
    }

    /**
     * Extracts legacy {@link Problem} items from a reference-counted {@link CstLease}.
     */
    @NonNull
    public static List<Problem> getProblems(@Nullable File file,
                                            @Nullable CstLease lease,
                                            @Nullable String sourceText) {
        if (lease == null || lease.isClosed()) {
            return Collections.emptyList();
        }
        return getProblems(file, lease.nativeTreePtr(), sourceText);
    }

    /**
     * Extracts legacy {@link Problem} items from a {@link ParseResult}.
     */
    @NonNull
    public static List<Problem> getProblems(@Nullable File file,
                                           @Nullable ParseResult parseResult,
                                           @Nullable String sourceText) {
        if (parseResult == null || parseResult.isClosed()) {
            return Collections.emptyList();
        }
        return getProblems(file, parseResult.getNativeTreeHandle(), sourceText);
    }

    /**
     * Extracts legacy {@link Problem} items from a native tree pointer.
     */
    @NonNull
    public static List<Problem> getProblems(@Nullable File file,
                                           long nativeTreeHandle,
                                           @Nullable String sourceText) {
        if (nativeTreeHandle == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return Collections.emptyList();
        }

        int[] raw;
        try {
            raw = TreeSitterNativePort.Global.get().getSyntaxErrors(nativeTreeHandle);
        } catch (Throwable t) {
            return Collections.emptyList();
        }

        if (raw == null || raw.length == 0) {
            return Collections.emptyList();
        }

        int stride = (raw.length % 5 == 0) ? 5 : 4;
        int errorCount = raw.length / stride;
        List<Problem> problems = new ArrayList<>(errorCount);

        for (int i = 0; i + stride <= raw.length; i += stride) {
            int startRow = raw[i];
            int startCol = raw[i + 1];
            int endRow = raw[i + 2];
            int endCol = raw[i + 3];
            boolean isMissing = (stride >= 5 && raw[i + 4] == 1);

            int line = Math.max(1, startRow + 1);
            int col = Math.max(1, startCol + 1);
            int len = (startRow == endRow) ? Math.max(1, endCol - startCol) : 1;

            String message = SyntaxMessageFormatter.format(
                    inferLangFromFile(file), sourceText, startRow, startCol, endRow, endCol, isMissing);

            problems.add(new Problem(
                    file,
                    line,
                    col,
                    len,
                    message,
                    Problem.Severity.ERROR,
                    ProblemCode.SYNTAX_ERROR
            ));
        }

        return problems;
    }

    /**
     * Convenient helper to get diagnostics for an active document snapshot via LanguageServiceFacade.
     */
    @NonNull
    public static List<Diagnostic> getDiagnosticsForSnapshot(@NonNull TextSnapshot snapshot,
                                                            @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return Collections.emptyList();
        }
        try (CstLease lease = LanguageServiceFacade.getInstance()
                .acquireCstLease(snapshot.getUri(), snapshot, token)) {
            return getDiagnostics(lease, snapshot.getText(), snapshot.getLanguageId());
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    @Nullable
    private static String inferLangFromFile(@Nullable File file) {
        if (file == null) return null;
        String name = file.getName().toLowerCase();
        if (name.endsWith(".ts") || name.endsWith(".tsx")) return "typescript";
        if (name.endsWith(".js") || name.endsWith(".jsx") || name.endsWith(".mjs") || name.endsWith(".cjs")) return "javascript";
        if (name.endsWith(".html") || name.endsWith(".htm")) return "html";
        if (name.endsWith(".css") || name.endsWith(".scss")) return "css";
        if (name.endsWith(".json")) return "json";
        if (name.endsWith(".md") || name.endsWith(".markdown")) return "markdown";
        return null;
    }

    @Nullable
    private static String extractSnippet(@NonNull String text, int row, int startCol, int endCol) {
        int currentRow = 0;
        int lineStart = 0;
        int len = text.length();

        for (int i = 0; i < len; i++) {
            if (currentRow == row) {
                lineStart = i;
                break;
            }
            if (text.charAt(i) == '\n') {
                currentRow++;
            }
        }
        if (currentRow != row) {
            return null;
        }

        int actualStart = lineStart + startCol;
        int actualEnd = lineStart + endCol;
        if (actualStart >= 0 && actualStart < len) {
            actualEnd = Math.min(len, Math.max(actualStart + 1, actualEnd));
            if (actualEnd - actualStart > 32) {
                actualEnd = actualStart + 32;
            }
            return text.substring(actualStart, actualEnd);
        }
        return null;
    }
}

