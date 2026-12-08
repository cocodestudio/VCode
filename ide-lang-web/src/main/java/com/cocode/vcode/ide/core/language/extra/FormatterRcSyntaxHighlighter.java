package com.cocode.vcode.ide.core.language.extra;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxHighlighter;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.List;

/**
 * Hybrid JSON/YAML syntax highlighter for {@code .formatterrc} configuration files.
 * Auto-detects JSON vs. YAML per line/state so both formats highlight immediately even in new empty files.
 */
public final class FormatterRcSyntaxHighlighter extends SyntaxHighlighter {

    private static final int MODE_YAML = 0;
    private static final int MODE_JSON = 1;

    private final JsonSyntaxHighlighter jsonHighlighter;
    private final YamlSyntaxHighlighter yamlHighlighter;

    public FormatterRcSyntaxHighlighter(@Nullable SyntaxColorPalette palette) {
        super(palette);
        this.jsonHighlighter = new JsonSyntaxHighlighter(palette);
        this.yamlHighlighter = new YamlSyntaxHighlighter(palette);
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        int outer = startState & 0x1;
        int inner = startState >>> 1;
        boolean useJson = (outer == MODE_JSON) || looksLikeJsonLine(lineStr);
        if (useJson) {
            List<HighlightToken> tokens = jsonHighlighter.tokenizeLine(lineStr, lineIndex, inner);
            lastLineState = (jsonHighlighter.getLastLineState() << 1) | MODE_JSON;
            return tokens;
        }
        List<HighlightToken> tokens = yamlHighlighter.tokenizeLine(lineStr, lineIndex, inner);
        lastLineState = (yamlHighlighter.getLastLineState() << 1) | MODE_YAML;
        return tokens;
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        int outer = startState & 0x1;
        int inner = startState >>> 1;
        boolean useJson = (outer == MODE_JSON) || looksLikeJsonLine(line.toLineString());
        if (useJson) {
            return (jsonHighlighter.computeEndState(line, inner) << 1) | MODE_JSON;
        }
        return (yamlHighlighter.computeEndState(line, inner) << 1) | MODE_YAML;
    }

    private static boolean looksLikeJsonLine(String s) {
        int len = s.length();
        int i = 0;
        while (i < len && Character.isWhitespace(s.charAt(i))) i++;
        if (i >= len) return false;
        char c = s.charAt(i);
        if (c == '{' || c == '}' || c == '[' || c == ']' || c == '"') return true;
        return c == '/' && i + 1 < len && (s.charAt(i + 1) == '/' || s.charAt(i + 1) == '*');
    }
}
