package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight line-based syntax highlighter for {@code .gitignore} and {@code .gitattributes} files.
 */
public final class GitPatternSyntaxHighlighter extends SyntaxHighlighter {

    private final boolean isAttributes;
    private final int colorAttribute;

    public GitPatternSyntaxHighlighter(@Nullable SyntaxColorPalette palette, boolean isAttributes) {
        super(palette);
        this.isAttributes = isAttributes;
        int attrCol = getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
        this.colorAttribute = attrCol != 0 ? attrCol : colorKeyword;
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        lastLineState = 0;
        if (len == 0) return tokens;

        int i = 0;
        while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;
        if (i >= len) return tokens;

        if (lineStr.charAt(i) == '#') {
            tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
            return tokens;
        }

        if (lineStr.charAt(i) == '!') {
            tokens.add(new HighlightToken(lineIndex, i, i + 1, colorKeyword, false));
            i++;
        }

        int patternEnd = len;
        if (isAttributes) {
            int sp = i;
            while (sp < len && !Character.isWhitespace(lineStr.charAt(sp))) {
                if (lineStr.charAt(sp) == '\\' && sp + 1 < len) sp += 2;
                else sp++;
            }
            patternEnd = sp;
        }

        // Highlight glob wildcards and directory separators inside the pattern
        for (int k = i; k < patternEnd; k++) {
            char c = lineStr.charAt(k);
            if (c == '\\' && k + 1 < patternEnd) {
                k++;
                continue;
            }
            if (c == '*' || c == '?' || c == '/' || c == '[' || c == ']') {
                tokens.add(new HighlightToken(lineIndex, k, k + 1, colorOperator, false));
            }
        }

        // Highlight gitattributes key=value / -attr tokens
        if (isAttributes && patternEnd < len) {
            int j = patternEnd;
            while (j < len) {
                char c = lineStr.charAt(j);
                if (Character.isWhitespace(c)) {
                    j++;
                    continue;
                }
                if (c == '-' || c == '!') {
                    tokens.add(new HighlightToken(lineIndex, j, j + 1, colorKeyword, false));
                    j++;
                    continue;
                }
                int eq = -1;
                int end = j;
                while (end < len && !Character.isWhitespace(lineStr.charAt(end))) {
                    if (lineStr.charAt(end) == '=' && eq == -1) eq = end;
                    end++;
                }
                if (eq != -1) {
                    tokens.add(new HighlightToken(lineIndex, j, eq, colorAttribute, false));
                    tokens.add(new HighlightToken(lineIndex, eq, eq + 1, colorOperator, false));
                    if (eq + 1 < end) {
                        tokens.add(new HighlightToken(lineIndex, eq + 1, end, colorString, false));
                    }
                } else if (end > j) {
                    tokens.add(new HighlightToken(lineIndex, j, end, colorAttribute, false));
                }
                j = end;
            }
        }

        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        return 0;
    }
}
