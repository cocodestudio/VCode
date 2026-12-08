package com.cocode.vcode.ide.core.language.extra;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight O(line) syntax highlighter for CSV files (.csv), alternating subtle column
 * colors across comma-delimited fields while respecting RFC 4180 quoted values.
 */
public final class CsvSyntaxHighlighter extends SyntaxHighlighter {

    private final int[] columnColors;

    public CsvSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        int c0 = getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
        int c1 = getColor(SyntaxColorPalette.COLOR_JS_STRING);
        int c2 = getColor(SyntaxColorPalette.COLOR_JS_NUMBER);
        int c3 = getColor(SyntaxColorPalette.COLOR_JS_KEYWORD);
        int c4 = getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
        this.columnColors = new int[]{
                c0 != 0 ? c0 : colorKeyword,
                c1 != 0 ? c1 : colorString,
                c2 != 0 ? c2 : colorNumber,
                c3 != 0 ? c3 : colorKeyword,
                c4 != 0 ? c4 : colorString
        };
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        boolean inQuotes = (startState & 1) != 0;
        int colIdx = (startState >>> 1) & 0xFF;

        int fieldStart = 0;
        int i = 0;
        while (i < len) {
            char c = lineStr.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < len && lineStr.charAt(i + 1) == '"') {
                        i += 2;
                        continue;
                    }
                    inQuotes = false;
                }
                i++;
            } else {
                if (c == '"') {
                    inQuotes = true;
                    i++;
                } else if (c == ',') {
                    if (i > fieldStart) {
                        tokens.add(new HighlightToken(lineIndex, fieldStart, i, columnColors[colIdx % columnColors.length], false));
                    }
                    tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
                    colIdx++;
                    fieldStart = i + 1;
                    i++;
                } else {
                    i++;
                }
            }
        }

        if (len > fieldStart) {
            tokens.add(new HighlightToken(lineIndex, fieldStart, len, columnColors[colIdx % columnColors.length], false));
        }

        lastLineState = inQuotes ? (((colIdx & 0xFF) << 1) | 1) : 0;
        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        String s = line.toLineString();
        int len = s.length();
        boolean inQuotes = (startState & 1) != 0;
        int colIdx = (startState >>> 1) & 0xFF;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < len && s.charAt(i + 1) == '"') i++;
                    else inQuotes = false;
                }
            } else {
                if (c == '"') inQuotes = true;
                else if (c == ',') colIdx++;
            }
        }
        return inQuotes ? (((colIdx & 0xFF) << 1) | 1) : 0;
    }
}
