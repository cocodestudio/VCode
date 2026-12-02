package com.cocode.vcode.ide.core.language.base;

import com.cocode.vcode.ide.core.formatting.EndOfLine;
import com.cocode.vcode.ide.core.formatting.EolNormalizer;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.FormatterResult;
import com.cocode.vcode.ide.core.formatting.PragmaUtils;
import com.cocode.vcode.ide.core.formatting.SkipReason;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.nio.charset.StandardCharsets;

/**
 * Shared architectural foundation for source code formatters.
 * Provides central access to core configuration states like user indentation preferences
 * and reusable helper utilities to build indentation spacing layout strings.
 */
public abstract class BaseFormatter {

    public static final int MAX_FORMAT_FILE_BYTES = 1_048_576;

    protected String indentUnit = "  "; // 2 spaces
    private final String[] indentCache = new String[50];

    protected BaseFormatter() {
        buildIndentCache();
    }

    private void buildIndentCache() {
        indentCache[0] = "";
        for (int i = 1; i < 50; i++) {
            indentCache[i] = indentCache[i - 1] + indentUnit;
        }
    }

    public void setIndentUnit(String indent) {
        this.indentUnit = (indent != null && !indent.isEmpty()) ? indent : "  ";
        buildIndentCache();
    }

    /**
     * Abstract contract to format source string code into a structured, uniform style.
     *
     * @param code The raw, unformatted source text sequence.
     * @return The formatted source code string.
     */
    public abstract String format(String code);

    /**
     * Formats source code with full [FormatterOptions], cursor-offset tracking, and cooperative cancellation.
     * Legacy subclasses that only implement {@link #format(String)} automatically inherit size guards,
     * pragma handling, EOL normalization, and indentation unit propagation.
     */
    @NonNull
    public FormatterResult format(@NonNull String code,
                                  @NonNull FormatterOptions options,
                                  int cursorOffset,
                                  @Nullable CancellationToken token) {
        if (token != null && token.isCancelled()) {
            return FormatterResult.unchanged(code, cursorOffset, SkipReason.CANCELLED);
        }
        if (code.getBytes(StandardCharsets.UTF_8).length > MAX_FORMAT_FILE_BYTES) {
            return FormatterResult.unchanged(code, cursorOffset, SkipReason.TOO_LARGE);
        }
        if (options.getRequirePragma() && !PragmaUtils.hasPragma(code)) {
            return FormatterResult.unchanged(code, cursorOffset, SkipReason.NO_PRAGMA);
        }

        setIndentUnit(options.indentString(1));
        EndOfLine targetEol = EolNormalizer.resolveEol(options.getEndOfLine(), code);
        String lfInput = EolNormalizer.normalizeToLf(code);
        String formattedLf = format(lfInput);
        if (formattedLf == null) {
            return FormatterResult.unchanged(code, cursorOffset, null);
        }
        if (options.getInsertPragma()) {
            formattedLf = PragmaUtils.insertPragma(formattedLf, options.getParser());
        }
        String finalText = EolNormalizer.applyEol(formattedLf, targetEol);
        int clampedCursor = Math.max(0, Math.min(cursorOffset, finalText.length()));
        return FormatterResult.formatted(finalText, clampedCursor, code);
    }

    @NonNull
    public FormatterResult format(@NonNull String code, @NonNull FormatterOptions options) {
        return format(code, options, 0, null);
    }

    /**
     * Builds an indentation block sequence corresponding directly to the nested bracket hierarchy depth.
     *
     * @param level The current structural nesting depth level.
     * @return A consolidated spacer sequence string matching the requested indentation weight.
     */
    protected String getIndentString(int level) {
        if (level <= 0) return "";
        if (level < indentCache.length) return indentCache[level];

        StringBuilder sb = new StringBuilder(indentCache[indentCache.length - 1]);
        for (int i = indentCache.length; i < level; i++) {
            sb.append(indentUnit);
        }
        return sb.toString();
    }
}