package com.cocode.vcode.ide.core.diagnostic;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.Problem;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Thread-safe accumulator for diagnostics and editor problems produced by {@link DiagnosticRule} passes.
 * Unifies LSP 3.17 {@link Diagnostic} models and editor {@link Problem} representations with zero data loss.
 */
public final class DiagnosticCollector {

    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<Problem> problems = new ArrayList<>();

    public synchronized void report(@NonNull Diagnostic diagnostic) {
        if (diagnostic != null) {
            diagnostics.add(diagnostic);
        }
    }

    public synchronized void report(@NonNull Problem problem) {
        if (problem != null) {
            problems.add(problem);
            // Also maintain corresponding Diagnostic representation for LSP callers
            int line0 = Math.max(0, problem.getLine() - 1);
            int col0 = Math.max(0, problem.getColumn() - 1);
            int len = Math.max(1, problem.getLength());
            LspRange range = new LspRange(
                    new LspPosition(line0, col0),
                    new LspPosition(line0, col0 + len)
            );
            DiagnosticSeverity sev = mapProblemSeverity(problem.getSeverity());
            String codeStr = problem.getCode() != null ? problem.getCode() : "";
            diagnostics.add(new Diagnostic(range, sev, codeStr, "diagnostic", problem.getMessage()));
        }
    }

    public synchronized void reportAll(@NonNull List<Diagnostic> items) {
        if (items != null) {
            diagnostics.addAll(items);
        }
    }

    @NonNull
    public synchronized List<Diagnostic> getDiagnostics() {
        return Collections.unmodifiableList(new ArrayList<>(diagnostics));
    }

    @NonNull
    public synchronized List<Problem> getProblems(@Nullable File fallbackFile) {
        if (!problems.isEmpty()) {
            return Collections.unmodifiableList(new ArrayList<>(problems));
        }
        // Synthesize Problem list from reported Diagnostics if rules reported Diagnostics directly
        List<Problem> result = new ArrayList<>(diagnostics.size());
        for (Diagnostic d : diagnostics) {
            int line = (d.range != null && d.range.start != null) ? d.range.start.line + 1 : 1;
            int col = (d.range != null && d.range.start != null) ? d.range.start.character + 1 : 1;
            int len = 1;
            if (d.range != null && d.range.start != null && d.range.end != null) {
                len = Math.max(1, d.range.end.character - d.range.start.character);
            }
            Problem.Severity sev = Problem.Severity.WARNING;
            if (d.severity == DiagnosticSeverity.ERROR) {
                sev = Problem.Severity.ERROR;
            } else if (d.severity == DiagnosticSeverity.INFORMATION) {
                sev = Problem.Severity.INFO;
            }
            result.add(new Problem(fallbackFile, line, col, len, d.message, sev, d.code));
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized int size() {
        return diagnostics.size();
    }

    public synchronized boolean isEmpty() {
        return diagnostics.isEmpty() && problems.isEmpty();
    }

    public synchronized void clear() {
        diagnostics.clear();
        problems.clear();
    }

    private static DiagnosticSeverity mapProblemSeverity(@Nullable Problem.Severity severity) {
        if (severity == null) return DiagnosticSeverity.INFORMATION;
        switch (severity) {
            case ERROR: return DiagnosticSeverity.ERROR;
            case WARNING: return DiagnosticSeverity.WARNING;
            case INFO: return DiagnosticSeverity.INFORMATION;
            default: return DiagnosticSeverity.INFORMATION;
        }
    }
}
