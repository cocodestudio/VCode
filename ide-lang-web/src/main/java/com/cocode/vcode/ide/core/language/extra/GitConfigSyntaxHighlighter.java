package com.cocode.vcode.ide.core.language.extra;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight O(line) syntax highlighter for {@code .gitconfig} INI-style files.
 */
public final class GitConfigSyntaxHighlighter extends SyntaxHighlighter {

    private final int colorProperty;
    private final int colorBoolean;

    public GitConfigSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        int prop = getColor(SyntaxColorPalette.COLOR_CSS_PROPERTY);
        this.colorProperty = prop != 0 ? prop : colorKeyword;
        int boolCol = getColor(SyntaxColorPalette.COLOR_JS_BOOLEAN);
        this.colorBoolean = boolCol != 0 ? boolCol : colorKeyword;
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        lastLineState = 0;

        int i = 0;
        while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;
        if (i >= len) return tokens;

        char first = lineStr.charAt(i);
        if (first == '#' || first == ';') {
            tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
            return tokens;
        }

        // [section] or [section "subsection"]
        if (first == '[') {
            int close = lineStr.indexOf(']', i + 1);
            int end = (close != -1) ? close + 1 : len;
            int quote = lineStr.indexOf('"', i + 1);
            if (quote != -1 && quote < end) {
                tokens.add(new HighlightToken(lineIndex, i, quote, colorKeyword, false));
                int closeQuote = lineStr.indexOf('"', quote + 1);
                if (closeQuote != -1 && closeQuote < end) {
                    tokens.add(new HighlightToken(lineIndex, quote, closeQuote + 1, colorString, false));
                    tokens.add(new HighlightToken(lineIndex, closeQuote + 1, end, colorKeyword, false));
                } else {
                    tokens.add(new HighlightToken(lineIndex, quote, end, colorString, false));
                }
            } else {
                tokens.add(new HighlightToken(lineIndex, i, end, colorKeyword, false));
            }
            i = end;
        } else {
            int eq = lineStr.indexOf('=', i);
            if (eq > i) {
                tokens.add(new HighlightToken(lineIndex, i, eq, colorProperty, false));
                tokens.add(new HighlightToken(lineIndex, eq, eq + 1, colorOperator, false));
                i = eq + 1;
            }
        }

        while (i < len) {
            char c = lineStr.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '#' || c == ';') {
                tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
                break;
            }
            if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < len) {
                    if (lineStr.charAt(j) == '\\') { j += 2; continue; }
                    if (lineStr.charAt(j) == c) { j++; break; }
                    j++;
                }
                tokens.add(new HighlightToken(lineIndex, i, Math.min(j, len), colorString, false));
                i = j;
                continue;
            }
            int j = i;
            while (j < len && !Character.isWhitespace(lineStr.charAt(j)) && lineStr.charAt(j) != '#' && lineStr.charAt(j) != ';') {
                j++;
            }
            if (j > i) {
                String word = lineStr.substring(i, j);
                if (isGitBool(word)) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorBoolean, false));
                } else if (isNumber(word)) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorNumber, false));
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorString, false));
                }
                i = j;
                continue;
            }
            i++;
        }

        return tokens;
    }

    private static boolean isGitBool(String w) {
        return "true".equalsIgnoreCase(w) || "false".equalsIgnoreCase(w)
                || "yes".equalsIgnoreCase(w) || "no".equalsIgnoreCase(w)
                || "on".equalsIgnoreCase(w) || "off".equalsIgnoreCase(w);
    }

    private static boolean isNumber(String w) {
        if (w.isEmpty()) return false;
        int start = (w.charAt(0) == '-') ? 1 : 0;
        if (start >= w.length()) return false;
        for (int i = start; i < w.length(); i++) {
            if (!Character.isDigit(w.charAt(i))) return false;
        }
        return true;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        return 0;
    }
}
