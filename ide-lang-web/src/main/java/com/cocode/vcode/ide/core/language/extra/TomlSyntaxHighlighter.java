package com.cocode.vcode.ide.core.language.extra;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight O(line) syntax highlighter for TOML files (.toml).
 */
public final class TomlSyntaxHighlighter extends SyntaxHighlighter {

    private static final int STATE_NORMAL = 0;
    private static final int STATE_ML_BASIC = 1;
    private static final int STATE_ML_LITERAL = 2;

    private final int colorProperty;
    private final int colorBoolean;

    public TomlSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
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
        int state = startState;
        int i = 0;

        if (state == STATE_ML_BASIC || state == STATE_ML_LITERAL) {
            String delim = (state == STATE_ML_BASIC) ? "\"\"\"" : "'''";
            int end = lineStr.indexOf(delim);
            if (end != -1) {
                tokens.add(new HighlightToken(lineIndex, 0, end + 3, colorString, false));
                i = end + 3;
                state = STATE_NORMAL;
            } else {
                tokens.add(new HighlightToken(lineIndex, 0, len, colorString, false));
                lastLineState = state;
                return tokens;
            }
        }

        while (i < len && Character.isWhitespace(lineStr.charAt(i))) i++;

        // Table header: [table] or [[array.table]]
        if (i < len && lineStr.charAt(i) == '[') {
            int close = lineStr.lastIndexOf(']');
            if (close > i) {
                tokens.add(new HighlightToken(lineIndex, i, close + 1, colorKeyword, false));
                i = close + 1;
            }
        } else if (i < len && lineStr.charAt(i) != '#') {
            // Bare/quoted key before '='
            int eq = findTopLevelEquals(lineStr, i, len);
            if (eq != -1) {
                tokens.add(new HighlightToken(lineIndex, i, eq, colorProperty, false));
                tokens.add(new HighlightToken(lineIndex, eq, eq + 1, colorOperator, false));
                i = eq + 1;
            }
        }

        while (i < len) {
            char c = lineStr.charAt(i);
            if (c == '#') {
                tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
                break;
            }
            if (c == '"' && i + 2 < len && lineStr.charAt(i + 1) == '"' && lineStr.charAt(i + 2) == '"') {
                int end = lineStr.indexOf("\"\"\"", i + 3);
                if (end != -1) {
                    tokens.add(new HighlightToken(lineIndex, i, end + 3, colorString, false));
                    i = end + 3;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorString, false));
                    state = STATE_ML_BASIC;
                    break;
                }
                continue;
            }
            if (c == '\'' && i + 2 < len && lineStr.charAt(i + 1) == '\'' && lineStr.charAt(i + 2) == '\'') {
                int end = lineStr.indexOf("'''", i + 3);
                if (end != -1) {
                    tokens.add(new HighlightToken(lineIndex, i, end + 3, colorString, false));
                    i = end + 3;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorString, false));
                    state = STATE_ML_LITERAL;
                    break;
                }
                continue;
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
            if (Character.isDigit(c) || ((c == '+' || c == '-') && i + 1 < len && Character.isDigit(lineStr.charAt(i + 1)))) {
                int j = i + 1;
                while (j < len) {
                    char ch = lineStr.charAt(j);
                    if (Character.isLetterOrDigit(ch) || ch == '.' || ch == '_' || ch == '-' || ch == ':' || ch == '+' || ch == 'T' || ch == 'Z') {
                        j++;
                    } else {
                        break;
                    }
                }
                tokens.add(new HighlightToken(lineIndex, i, j, colorNumber, false));
                i = j;
                continue;
            }
            if (Character.isLetter(c)) {
                int j = i;
                while (j < len && (Character.isLetterOrDigit(lineStr.charAt(j)) || lineStr.charAt(j) == '_' || lineStr.charAt(j) == '-')) j++;
                String word = lineStr.substring(i, j);
                if ("true".equals(word) || "false".equals(word)) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorBoolean, false));
                }
                i = j;
                continue;
            }
            if (c == '[' || c == ']' || c == '{' || c == '}' || c == ',' || c == '=') {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorOperator, false));
            }
            i++;
        }

        lastLineState = state;
        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        String s = line.toLineString();
        int len = s.length();
        int state = startState;
        int i = 0;
        if (state == STATE_ML_BASIC || state == STATE_ML_LITERAL) {
            String delim = (state == STATE_ML_BASIC) ? "\"\"\"" : "'''";
            int end = s.indexOf(delim);
            if (end == -1) return state;
            i = end + 3;
            state = STATE_NORMAL;
        }
        while (i < len) {
            char c = s.charAt(i);
            if (c == '#') break;
            if (c == '"' && i + 2 < len && s.charAt(i + 1) == '"' && s.charAt(i + 2) == '"') {
                int end = s.indexOf("\"\"\"", i + 3);
                if (end == -1) return STATE_ML_BASIC;
                i = end + 3;
                continue;
            }
            if (c == '\'' && i + 2 < len && s.charAt(i + 1) == '\'' && s.charAt(i + 2) == '\'') {
                int end = s.indexOf("'''", i + 3);
                if (end == -1) return STATE_ML_LITERAL;
                i = end + 3;
                continue;
            }
            if (c == '"' || c == '\'') {
                i++;
                while (i < len) {
                    if (c == '"' && s.charAt(i) == '\\') { i += 2; continue; }
                    if (s.charAt(i) == c) { i++; break; }
                    i++;
                }
                continue;
            }
            i++;
        }
        return STATE_NORMAL;
    }

    private static int findTopLevelEquals(String s, int from, int len) {
        boolean inDouble = false;
        boolean inSingle = false;
        for (int i = from; i < len; i++) {
            char c = s.charAt(i);
            if (inDouble) {
                if (c == '\\') i++;
                else if (c == '"') inDouble = false;
            } else if (inSingle) {
                if (c == '\'') inSingle = false;
            } else if (c == '"') inDouble = true;
            else if (c == '\'') inSingle = true;
            else if (c == '#') return -1;
            else if (c == '=') return i;
        }
        return -1;
    }
}
