package com.cocode.vcode.ide.core.language.extra;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight O(line) syntax highlighter for {@code .env} and {@code .local} files.
 */
public final class EnvSyntaxHighlighter extends SyntaxHighlighter {

    private final int colorProperty;
    private final int colorVar;

    public EnvSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        int prop = getColor(SyntaxColorPalette.COLOR_CSS_PROPERTY);
        this.colorProperty = prop != 0 ? prop : colorKeyword;
        int fn = getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
        this.colorVar = fn != 0 ? fn : colorKeyword;
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        lastLineState = 0;

        int i = 0;
        while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;
        if (i >= len) return tokens;

        if (lineStr.charAt(i) == '#') {
            tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
            return tokens;
        }

        if (lineStr.regionMatches(i, "export", 0, 6)
                && i + 6 < len && Character.isWhitespace(lineStr.charAt(i + 6))) {
            tokens.add(new HighlightToken(lineIndex, i, i + 6, colorKeyword, false));
            i += 6;
            while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;
        }

        int eq = lineStr.indexOf('=', i);
        if (eq > i) {
            tokens.add(new HighlightToken(lineIndex, i, eq, colorProperty, false));
            tokens.add(new HighlightToken(lineIndex, eq, eq + 1, colorOperator, false));
            i = eq + 1;
        } else {
            return tokens;
        }

        while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;
        if (i >= len) return tokens;

        char first = lineStr.charAt(i);
        if (first == '\'' || first == '"') {
            boolean allowInterp = (first == '"');
            int j = i + 1;
            while (j < len) {
                char c = lineStr.charAt(j);
                if (allowInterp && c == '\\') { j += 2; continue; }
                if (c == first) { j++; break; }
                j++;
            }
            int end = Math.min(j, len);
            if (allowInterp) {
                emitStringWithVars(tokens, lineStr, lineIndex, i, end);
            } else {
                tokens.add(new HighlightToken(lineIndex, i, end, colorString, false));
            }
            if (end < len) {
                int hash = findTrailingComment(lineStr, end, len);
                if (hash != -1) {
                    tokens.add(new HighlightToken(lineIndex, hash, len, colorComment, false));
                }
            }
        } else {
            int hash = findTrailingComment(lineStr, i, len);
            int valEnd = (hash != -1) ? hash : len;
            emitStringWithVars(tokens, lineStr, lineIndex, i, valEnd);
            if (hash != -1) {
                tokens.add(new HighlightToken(lineIndex, hash, len, colorComment, false));
            }
        }

        return tokens;
    }

    private void emitStringWithVars(List<HighlightToken> tokens, String s, int lineIndex, int start, int end) {
        int cursor = start;
        int i = start;
        while (i < end) {
            if (s.charAt(i) == '$' && i + 1 < end) {
                char next = s.charAt(i + 1);
                if (next == '{') {
                    int close = s.indexOf('}', i + 2);
                    if (close != -1 && close < end) {
                        if (i > cursor) tokens.add(new HighlightToken(lineIndex, cursor, i, colorString, false));
                        tokens.add(new HighlightToken(lineIndex, i, close + 1, colorVar, false));
                        cursor = close + 1;
                        i = close + 1;
                        continue;
                    }
                } else if (Character.isLetter(next) || next == '_') {
                    int j = i + 1;
                    while (j < end && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '_')) j++;
                    if (i > cursor) tokens.add(new HighlightToken(lineIndex, cursor, i, colorString, false));
                    tokens.add(new HighlightToken(lineIndex, i, j, colorVar, false));
                    cursor = j;
                    i = j;
                    continue;
                }
            }
            i++;
        }
        if (cursor < end) {
            tokens.add(new HighlightToken(lineIndex, cursor, end, colorString, false));
        }
    }

    private static int findTrailingComment(String s, int from, int len) {
        for (int i = from; i < len; i++) {
            if (s.charAt(i) == '#' && (i == 0 || Character.isWhitespace(s.charAt(i - 1)))) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        return 0;
    }
}
