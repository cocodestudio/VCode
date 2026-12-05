package com.cocode.vcode.ide.core.lsp.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.quickfix.QuickFix;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Canonical LSP 3.17 diagnostic model with zero-copy conversion support to and from {@link Problem}.
 */
public final class Diagnostic {

    public final LspRange range;
    public final DiagnosticSeverity severity;
    public final String code;
    public final String source;
    public final String message;
    public final List<DiagnosticTag> tags;
    public final Object data;
    public final List<QuickFix> customQuickFixes;

    public Diagnostic(LspRange range,
                      DiagnosticSeverity severity,
                      String code,
                      String source,
                      String message,
                      List<DiagnosticTag> tags,
                      Object data) {
        this(range, severity, code, source, message, tags, data, null);
    }

    public Diagnostic(LspRange range,
                      DiagnosticSeverity severity,
                      String code,
                      String source,
                      String message,
                      List<DiagnosticTag> tags,
                      Object data,
                      List<QuickFix> customQuickFixes) {
        this.range = range;
        this.severity = severity != null ? severity : DiagnosticSeverity.ERROR;
        this.code = code != null ? code : "";
        this.source = source != null ? source : "";
        this.message = message != null ? message : "";
        this.tags = tags != null ? Collections.unmodifiableList(new ArrayList<>(tags)) : Collections.emptyList();
        this.data = data;
        this.customQuickFixes = customQuickFixes != null
                ? Collections.unmodifiableList(new ArrayList<>(customQuickFixes))
                : Collections.emptyList();
    }

    public Diagnostic(LspRange range, DiagnosticSeverity severity, String code, String source, String message) {
        this(range, severity, code, source, message, null, null, null);
    }

    public Diagnostic(LspRange range, DiagnosticSeverity severity, String message) {
        this(range, severity, null, null, message, null, null, null);
    }

    /**
     * Converts this LSP diagnostic to the UI {@link Problem} model using 1-based line and column
     * coordinates.
     */
    @NonNull
    public Problem toProblem(@Nullable File file, @Nullable OffsetIndexCache cache) {
        int line = 1;
        int column = 1;
        int length = 1;
        if (range != null && range.start != null) {
            line = Math.max(1, range.start.line + 1);
            column = Math.max(1, range.start.character + 1);
            if (range.end != null) {
                if (cache != null) {
                    int startOff = cache.toOffset(range.start);
                    int endOff = cache.toOffset(range.end);
                    if (startOff >= 0 && endOff >= startOff) {
                        length = Math.max(1, endOff - startOff);
                    }
                } else if (range.end.line == range.start.line) {
                    length = Math.max(1, range.end.character - range.start.character);
                }
            }
        }
        String problemCode = code.isEmpty() ? null : code;
        String problemSource = source.isEmpty() ? null : source;
        boolean isUnnecessary = tags.contains(DiagnosticTag.UNNECESSARY);
        boolean isDeprecated = tags.contains(DiagnosticTag.DEPRECATED);
        Problem problem = new Problem(
                file,
                line,
                column,
                length,
                message,
                toProblemSeverity(severity),
                problemCode,
                problemSource,
                data,
                isUnnecessary,
                isDeprecated
        );
        if (!customQuickFixes.isEmpty()) {
            problem.setCustomQuickFixes(new ArrayList<>(customQuickFixes));
        }
        return problem;
    }

    @NonNull
    public Problem toProblem(@Nullable File file) {
        return toProblem(file, null);
    }

    /**
     * Converts a legacy UI {@link Problem} back into a canonical {@link Diagnostic}.
     */
    @NonNull
    public static Diagnostic fromProblem(@NonNull Problem problem, @Nullable OffsetIndexCache cache) {
        int zeroLine = Math.max(0, problem.getLine() - 1);
        int zeroCol = Math.max(0, problem.getColumn() - 1);
        int span = Math.max(1, problem.getLength());
        LspPosition start = new LspPosition(zeroLine, zeroCol);
        LspPosition end;
        if (cache != null) {
            int startOff = cache.toOffset(start);
            end = startOff >= 0 ? cache.toPosition(startOff + span) : new LspPosition(zeroLine, zeroCol + span);
        } else {
            end = new LspPosition(zeroLine, zeroCol + span);
        }
        List<DiagnosticTag> tags = null;
        if (problem.isUnnecessary() || problem.isDeprecated()) {
            tags = new ArrayList<>(2);
            if (problem.isUnnecessary()) tags.add(DiagnosticTag.UNNECESSARY);
            if (problem.isDeprecated()) tags.add(DiagnosticTag.DEPRECATED);
        }
        return new Diagnostic(
                new LspRange(start, end),
                fromProblemSeverity(problem.getSeverity()),
                problem.getCode(),
                problem.getSource(),
                problem.getMessage(),
                tags,
                problem.getData(),
                problem.getCustomQuickFixes()
        );
    }

    @NonNull
    public static Diagnostic fromProblem(@NonNull Problem problem) {
        return fromProblem(problem, null);
    }

    @NonNull
    public static Problem.Severity toProblemSeverity(@Nullable DiagnosticSeverity severity) {
        if (severity == null) return Problem.Severity.ERROR;
        switch (severity) {
            case ERROR:
                return Problem.Severity.ERROR;
            case WARNING:
                return Problem.Severity.WARNING;
            case INFORMATION:
            case HINT:
            default:
                return Problem.Severity.INFO;
        }
    }

    @NonNull
    public static DiagnosticSeverity fromProblemSeverity(@Nullable Problem.Severity severity) {
        if (severity == null) return DiagnosticSeverity.ERROR;
        switch (severity) {
            case ERROR:
                return DiagnosticSeverity.ERROR;
            case WARNING:
                return DiagnosticSeverity.WARNING;
            case INFO:
            default:
                return DiagnosticSeverity.INFORMATION;
        }
    }

    @NonNull
    @Override
    public String toString() {
        return "Diagnostic{" + severity + " at " + range + " [" + source + ":" + code + "]: " + message + "}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Diagnostic)) return false;
        Diagnostic that = (Diagnostic) o;
        return Objects.equals(range, that.range) &&
                severity == that.severity &&
                Objects.equals(code, that.code) &&
                Objects.equals(source, that.source) &&
                Objects.equals(message, that.message) &&
                Objects.equals(tags, that.tags);
    }

    @Override
    public int hashCode() {
        return Objects.hash(range, severity, code, source, message, tags);
    }
}
