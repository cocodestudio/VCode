package com.cocode.vcode.ide.core.language.json;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * Validates syntax tokenization for JSON document structures, including object keys,
 * string values, numbers, booleans, null literals, brackets, and separators.
 */
public class JsonSyntaxHighlighterTest {

    private static final int C_KEY = 0xFF7DCFFF;
    private static final int C_STRING = 0xFF9ECE6A;
    private static final int C_NUMBER = 0xFFFF9E64;
    private static final int C_BOOLEAN = 0xFFF7768E;
    private static final int C_NULL = 0xFFBB9AF7;
    private static final int C_BRACKET = 0xFF000CBF;
    private static final int C_COLON = 0xFF7B82A0;
    private static final int C_COMMA = 0xFF7B82A0;

    private JsonSyntaxHighlighter highlighter;

    @Before
    public void setUp() {
        highlighter = JsonSyntaxHighlighter.forTestWithColors(
                C_KEY, C_STRING, C_NUMBER, C_BOOLEAN, C_NULL, C_BRACKET, C_COLON, C_COMMA
        );
    }

    @Test
    public void testKeysStringsAndNumbers() {
        String line = "  \"name\": \"vcode-ide\", \"version\": 6, \"ratio\": 3.14,";
        List<HighlightToken> tokens = highlighter.tokenizeLine(line, 0, 0);

        boolean foundNameKey = false;
        boolean foundStringVal = false;
        boolean foundIntVal = false;
        boolean foundFloatVal = false;

        for (HighlightToken token : tokens) {
            String text = line.substring(token.startCol, token.endCol);
            if (token.color == C_KEY && "\"name\"".equals(text)) {
                foundNameKey = true;
            } else if (token.color == C_STRING && "\"vcode-ide\"".equals(text)) {
                foundStringVal = true;
            } else if (token.color == C_NUMBER && "6".equals(text)) {
                foundIntVal = true;
            } else if (token.color == C_NUMBER && "3.14".equals(text)) {
                foundFloatVal = true;
            }
        }

        assertTrue("JSON key '\"name\"' must carry key color", foundNameKey);
        assertTrue("JSON string value '\"vcode-ide\"' must carry string color", foundStringVal);
        assertTrue("JSON integer value '6' must carry number color", foundIntVal);
        assertTrue("JSON float value '3.14' must carry number color", foundFloatVal);
    }

    @Test
    public void testBooleansAndNullLiterals() {
        String line = "  \"enabled\": true, \"debug\": false, \"payload\": null";
        List<HighlightToken> tokens = highlighter.tokenizeLine(line, 0, 0);

        boolean foundTrue = false;
        boolean foundFalse = false;
        boolean foundNull = false;

        for (HighlightToken token : tokens) {
            String text = line.substring(token.startCol, token.endCol);
            if (token.color == C_BOOLEAN) {
                if ("true".equals(text)) {
                    foundTrue = true;
                } else if ("false".equals(text)) {
                    foundFalse = true;
                }
            } else if (token.color == C_NULL && "null".equals(text)) {
                foundNull = true;
            }
        }

        assertTrue("'true' literal must be highlighted as boolean", foundTrue);
        assertTrue("'false' literal must be highlighted as boolean", foundFalse);
        assertTrue("'null' literal must be highlighted as null", foundNull);
    }

    @Test
    public void testBracketsAndStructuralDelimiters() {
        String line = "{ \"items\": [ 1, 2, 3 ] }";
        List<HighlightToken> tokens = highlighter.tokenizeLine(line, 0, 0);

        boolean foundOpenBrace = false;
        boolean foundOpenBracket = false;
        boolean foundCloseBracket = false;
        boolean foundCloseBrace = false;

        for (HighlightToken token : tokens) {
            String text = line.substring(token.startCol, token.endCol);
            if (token.color == C_BRACKET) {
                if ("{".equals(text)) foundOpenBrace = true;
                else if ("[".equals(text)) foundOpenBracket = true;
                else if ("]".equals(text)) foundCloseBracket = true;
                else if ("}".equals(text)) foundCloseBrace = true;
            }
        }

        assertTrue("Opening brace '{' must be highlighted", foundOpenBrace);
        assertTrue("Opening bracket '[' must be highlighted", foundOpenBracket);
        assertTrue("Closing bracket ']' must be highlighted", foundCloseBracket);
        assertTrue("Closing brace '}' must be highlighted", foundCloseBrace);
    }
}

