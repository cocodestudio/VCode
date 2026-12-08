package com.cocode.vcode.ide.core.language.json;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Syntax highlighter for JSON files.
 */
public class JsonSyntaxHighlighter extends SyntaxHighlighter {

    private final int colorKey;
    private final int colorStringValue;
    private final int colorNumberValue;
    private final int colorBoolean;
    private final int colorNull;
    private final int colorBracket;
    private final int colorColon;
    private final int colorComma;

    public JsonSyntaxHighlighter() {
        this(SyntaxColorPalette.Global.get());
    }

    public JsonSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        colorKey = getColor(SyntaxColorPalette.COLOR_JSON_KEY);
        colorStringValue = getColor(SyntaxColorPalette.COLOR_JSON_STRING);
        colorNumberValue = getColor(SyntaxColorPalette.COLOR_JSON_NUMBER);
        colorBoolean = getColor(SyntaxColorPalette.COLOR_JSON_BOOLEAN);
        colorNull = getColor(SyntaxColorPalette.COLOR_JSON_NULL);
        colorBracket = getColor(SyntaxColorPalette.COLOR_JSON_BRACKET);
        colorColon = getColor(SyntaxColorPalette.COLOR_JSON_COLON);
        colorComma = getColor(SyntaxColorPalette.COLOR_JSON_COMMA);
    }

    JsonSyntaxHighlighter(Void unusedForTest) {
        super((Void) null);
        this.colorKey = 0;
        this.colorStringValue = 0;
        this.colorNumberValue = 0;
        this.colorBoolean = 0;
        this.colorNull = 0;
        this.colorBracket = 0;
        this.colorColon = 0;
        this.colorComma = 0;
    }

    JsonSyntaxHighlighter(int key, int string, int number, int booleanCol, int nullCol, int bracket, int colon, int comma) {
        super(0, string, 0, number, 0);
        this.colorKey = key;
        this.colorStringValue = string;
        this.colorNumberValue = number;
        this.colorBoolean = booleanCol;
        this.colorNull = nullCol;
        this.colorBracket = bracket;
        this.colorColon = colon;
        this.colorComma = comma;
    }

    public static JsonSyntaxHighlighter forTest() {
        return new JsonSyntaxHighlighter((Void) null);
    }

    public static JsonSyntaxHighlighter forTestWithColors(int key, int string, int number, int booleanCol, int nullCol, int bracket, int colon, int comma) {
        return new JsonSyntaxHighlighter(key, string, number, booleanCol, nullCol, bracket, colon, comma);
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        List<HighlightToken> tokens = new ArrayList<>();
        int len = lineStr.length();
        int state = startState;
        int i = 0;

        while (i < len) {
            char c = lineStr.charAt(i);

            if (state == 2) { // Inside JSONC multiline block comment
                int commentEnd = lineStr.indexOf("*/", i);
                if (commentEnd != -1) {
                    tokens.add(new HighlightToken(lineIndex, i, commentEnd + 2, colorComment, false));
                    i = commentEnd + 2;
                    state = 0;
                } else {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
                    i = len;
                }
                continue;
            }

            if (state == 1) { // Inside multiline string
                int j = i;
                while (j < len) {
                    if (lineStr.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (lineStr.charAt(j) == '"') {
                        j++;
                        break;
                    }
                    j++;
                }

                int color = colorStringValue;
                if (j < len || (j == len && lineStr.charAt(len - 1) == '"' && (len < 2 || lineStr.charAt(len - 2) != '\\'))) {
                    state = 0;
                    // peek ahead for colon to see if it's a key
                    int k = j;
                    while (k < len && Character.isWhitespace(lineStr.charAt(k))) {
                        k++;
                    }
                    if (k < len && lineStr.charAt(k) == ':') {
                        color = colorKey;
                    }
                }

                tokens.add(new HighlightToken(lineIndex, i, Math.min(j, len), color, false));
                i = j;
                continue;
            }

            if (c == '/' && i + 1 < len) {
                char next = lineStr.charAt(i + 1);
                if (next == '/') {
                    tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
                    i = len;
                    continue;
                } else if (next == '*') {
                    int commentEnd = lineStr.indexOf("*/", i + 2);
                    if (commentEnd != -1) {
                        tokens.add(new HighlightToken(lineIndex, i, commentEnd + 2, colorComment, false));
                        i = commentEnd + 2;
                    } else {
                        tokens.add(new HighlightToken(lineIndex, i, len, colorComment, false));
                        state = 2;
                        i = len;
                    }
                    continue;
                }
            }

            if (c == '"') {
                int j = i + 1;
                while (j < len) {
                    if (lineStr.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (lineStr.charAt(j) == '"') {
                        j++;
                        break;
                    }
                    j++;
                }

                int color = colorStringValue;
                if (j < len || (j == len && lineStr.charAt(len - 1) == '"' && (len < 2 || lineStr.charAt(len - 2) != '\\'))) {
                    state = 0;
                    // peek ahead for colon
                    int k = j;
                    while (k < len && Character.isWhitespace(lineStr.charAt(k))) {
                        k++;
                    }
                    if (k < len && lineStr.charAt(k) == ':') {
                        color = colorKey;
                    }
                } else {
                    state = 1;
                }

                tokens.add(new HighlightToken(lineIndex, i, Math.min(j, len), color, false));
                i = j;
                continue;
            }

            if (c == '{' || c == '}' || c == '[' || c == ']') {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorBracket, false));
                i++;
                continue;
            }

            if (c == ':') {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorColon, false));
                i++;
                continue;
            }

            if (c == ',') {
                tokens.add(new HighlightToken(lineIndex, i, i + 1, colorComma, false));
                i++;
                continue;
            }

            if (c == '-' || c == '+' || Character.isDigit(c)) {
                int j = i + 1;
                while (j < len && (Character.isDigit(lineStr.charAt(j)) || lineStr.charAt(j) == '.' || lineStr.charAt(j) == 'e' || lineStr.charAt(j) == 'E' || lineStr.charAt(j) == '+' || lineStr.charAt(j) == '-')) {
                    j++;
                }
                tokens.add(new HighlightToken(lineIndex, i, j, colorNumberValue, false));
                i = j;
                continue;
            }

            if (Character.isLetter(c)) {
                int j = i;
                while (j < len && Character.isLetter(lineStr.charAt(j))) {
                    j++;
                }
                int wlen = j - i;
                if (wlen == 4) {
                    if (match(lineStr, i, j, "true")) {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorBoolean, HighlightToken.TYPE_BOOLEAN, false, false, 0, null));
                    } else if (match(lineStr, i, j, "null")) {
                        tokens.add(new HighlightToken(lineIndex, i, j, colorNull, HighlightToken.TYPE_KEYWORD, false, false, 0, null));
                    }
                } else if (wlen == 5 && match(lineStr, i, j, "false")) {
                    tokens.add(new HighlightToken(lineIndex, i, j, colorBoolean, HighlightToken.TYPE_BOOLEAN, false, false, 0, null));
                }
                i = j;
                continue;
            }

            i++;
        }

        lastLineState = state;
        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        int len = line.length();
        int state = startState;
        int i = 0;

        while (i < len) {
            char c = line.charAt(i);

            if (state == 2) { // Inside JSONC multiline block comment
                int commentEnd = -1;
                for (int k = i; k < len - 1; k++) {
                    if (line.charAt(k) == '*' && line.charAt(k + 1) == '/') {
                        commentEnd = k;
                        break;
                    }
                }
                if (commentEnd != -1) {
                    i = commentEnd + 2;
                    state = 0;
                } else {
                    i = len;
                }
                continue;
            }

            if (state == 1) { // Inside multiline string
                int j = i;
                while (j < len) {
                    if (line.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (line.charAt(j) == '"') {
                        j++;
                        break;
                    }
                    j++;
                }

                if (j < len || (j == len && line.charAt(len - 1) == '"' && (len < 2 || line.charAt(len - 2) != '\\'))) {
                    state = 0;
                }
                i = j;
                continue;
            }

            if (c == '/' && i + 1 < len) {
                char next = line.charAt(i + 1);
                if (next == '/') {
                    i = len;
                    continue;
                } else if (next == '*') {
                    int commentEnd = -1;
                    for (int k = i + 2; k < len - 1; k++) {
                        if (line.charAt(k) == '*' && line.charAt(k + 1) == '/') {
                            commentEnd = k;
                            break;
                        }
                    }
                    if (commentEnd != -1) {
                        i = commentEnd + 2;
                    } else {
                        state = 2;
                        i = len;
                    }
                    continue;
                }
            }

            if (c == '"') {
                int j = i + 1;
                while (j < len) {
                    if (line.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (line.charAt(j) == '"') {
                        j++;
                        break;
                    }
                    j++;
                }

                if (j < len || (j == len && line.charAt(len - 1) == '"' && (len < 2 || line.charAt(len - 2) != '\\'))) {
                    state = 0;
                } else {
                    state = 1;
                }

                i = j;
                continue;
            }

            i++;
        }

        return state;
    }
}
