package com.cocode.vcode.ide.core.language.extra;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight O(line) syntax highlighter for YAML documents (.yaml, .yml).
 */
public final class YamlSyntaxHighlighter extends SyntaxHighlighter {

    private final int colorProperty;
    private final int colorBoolean;
    private final int colorAnchor;

    public YamlSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        int prop = getColor(SyntaxColorPalette.COLOR_CSS_PROPERTY);
        this.colorProperty = prop != 0 ? prop : colorKeyword;
        int boolCol = getColor(SyntaxColorPalette.COLOR_JS_BOOLEAN);
        this.colorBoolean = boolCol != 0 ? boolCol : colorKeyword;
        int fnCol = getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
        this.colorAnchor = fnCol != 0 ? fnCol : colorKeyword;
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        int blockIndent = (startState > 0) ? (startState & 0xFF) : -1;

        int indent = 0;
        while (indent < len && (lineStr.charAt(indent) == ' ' || lineStr.charAt(indent) == '\t')) indent++;

        if (blockIndent >= 0) {
            if (indent >= len || indent > blockIndent) {
                if (indent < len) {
                    tokens.add(new HighlightToken(lineIndex, indent, len, colorString, false));
                }
                lastLineState = startState;
                return tokens;
            }
            blockIndent = -1;
        }

        if (indent >= len) {
            lastLineState = 0;
            return tokens;
        }

        String trimmed = lineStr.substring(indent).trim();
        if ("---".equals(trimmed) || "...".equals(trimmed)) {
            tokens.add(new HighlightToken(lineIndex, indent, indent + 3, colorOperator, false));
            lastLineState = 0;
            return tokens;
        }

        if (lineStr.charAt(indent) == '#') {
            tokens.add(new HighlightToken(lineIndex, indent, len, colorComment, false));
            lastLineState = 0;
            return tokens;
        }

        int i = indent;
        // List item marker '-'
        if (lineStr.charAt(i) == '-' && (i + 1 >= len || Character.isWhitespace(lineStr.charAt(i + 1)))) {
            tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
            i++;
            while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;
        }

        // Check for mapping key: (not inside quotes, followed by ':' and whitespace or EOL)
        int colonIdx = findMappingColon(lineStr, i, len);
        if (colonIdx != -1) {
            tokens.add(new HighlightToken(lineIndex, i, colonIdx, colorProperty, false));
            tokens.add(new HighlightToken(lineIndex, colonIdx, colonIdx + 1, colorOperator, false));
            i = colonIdx + 1;
        }

        // Scan value / inline tokens
        int nextState = 0;
        while (i < len) {
            char c = lineStr.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '#' && (i == 0 || Character.isWhitespace(lineStr.charAt(i - 1)))) {
                tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
                break;
            }
            if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < len) {
                    if (c == '"' && lineStr.charAt(j) == '\\') { j += 2; continue; }
                    if (lineStr.charAt(j) == c) { j++; break; }
                    j++;
                }
                tokens.add(new HighlightToken(lineIndex, i, Math.min(j, len), colorString, false));
                i = j;
                continue;
            }
            if ((c == '|' || c == '>') && isBlockScalarHeader(lineStr, i + 1, len)) {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
                nextState = (indent & 0xFF) | 0x100;
                i++;
                continue;
            }
            if (c == '&' || c == '*') {
                int j = i + 1;
                while (j < len && !Character.isWhitespace(lineStr.charAt(j)) && lineStr.charAt(j) != ',' && lineStr.charAt(j) != ']') j++;
                tokens.add(new HighlightToken(lineIndex, i, j, colorAnchor, false));
                i = j;
                continue;
            }
            if (c == '[' || c == ']' || c == '{' || c == '}' || c == ',') {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
                i++;
                continue;
            }
            if (c == '~' && (i + 1 >= len || Character.isWhitespace(lineStr.charAt(i + 1)))) {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorKeyword, false));
                i++;
                continue;
            }
            // Word / number / scalar
            int j = i;
            while (j < len && !Character.isWhitespace(lineStr.charAt(j)) && lineStr.charAt(j) != ',' && lineStr.charAt(j) != ']' && lineStr.charAt(j) != '}') {
                j++;
            }
            if (j > i) {
                String word = lineStr.substring(i, j);
                if (isYamlBoolean(word)) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorBoolean, false));
                } else if ("null".equalsIgnoreCase(word)) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorKeyword, false));
                } else if (isYamlNumber(word)) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorNumber, false));
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorString, false));
                }
                i = j;
                continue;
            }
            i++;
        }

        lastLineState = nextState;
        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        String s = line.toLineString();
        int len = s.length();
        int blockIndent = (startState > 0) ? (startState & 0xFF) : -1;
        int indent = 0;
        while (indent < len && (s.charAt(indent) == ' ' || s.charAt(indent) == '\t')) indent++;
        if (blockIndent >= 0 && (indent >= len || indent > blockIndent)) {
            return startState;
        }
        int colonIdx = findMappingColon(s, indent, len);
        if (colonIdx != -1) {
            int i = colonIdx + 1;
            while (i < len && Character.isWhitespace(s.charAt(i))) i++;
            if (i < len && (s.charAt(i) == '|' || s.charAt(i) == '>') && isBlockScalarHeader(s, i + 1, len)) {
                return (indent & 0xFF) | 0x100;
            }
        }
        return 0;
    }

    private static int findMappingColon(String s, int start, int len) {
        if (start >= len || s.charAt(start) == '"' || s.charAt(start) == '\'' || s.charAt(start) == '[' || s.charAt(start) == '{') {
            return -1;
        }
        for (int i = start; i < len; i++) {
            char c = s.charAt(i);
            if (c == '#' && (i == 0 || Character.isWhitespace(s.charAt(i - 1)))) return -1;
            if (c == ':' && (i + 1 >= len || Character.isWhitespace(s.charAt(i + 1)))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isBlockScalarHeader(String s, int from, int len) {
        for (int i = from; i < len; i++) {
            char c = s.charAt(i);
            if (c == '#') return true;
            if (!Character.isWhitespace(c) && c != '-' && c != '+' && !Character.isDigit(c)) return false;
        }
        return true;
    }

    private static boolean isYamlBoolean(String w) {
        return "true".equalsIgnoreCase(w) || "false".equalsIgnoreCase(w)
                || "yes".equalsIgnoreCase(w) || "no".equalsIgnoreCase(w)
                || "on".equalsIgnoreCase(w) || "off".equalsIgnoreCase(w);
    }

    private static boolean isYamlNumber(String w) {
        if (w.isEmpty()) return false;
        int start = (w.charAt(0) == '-' || w.charAt(0) == '+') ? 1 : 0;
        if (start >= w.length()) return false;
        if (!Character.isDigit(w.charAt(start))) return false;
        for (int i = start; i < w.length(); i++) {
            char c = w.charAt(i);
            if (!Character.isDigit(c) && c != '.' && c != '_' && c != 'e' && c != 'E' && c != '+' && c != '-' && c != 'x' && c != 'X') {
                return false;
            }
        }
        return true;
    }
}
