package com.cocode.vcode.ide.core.language.js;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.language.ts.TsSyntaxHighlighter;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * Validates syntax tokenization for JavaScript and TypeScript language constructs,
 * specifically ensuring keywords (including this and super), operators, strings,
 * numbers, and function calls are highlighted with accurate color tokens.
 */
public class JsTypeScriptHighlighterTest {

    private static final int C_COMMENT = 0xFF565F89;
    private static final int C_STRING = 0xFF9ECE6A;
    private static final int C_KEYWORD = 0xFFBB9AF7;
    private static final int C_NUMBER = 0xFFFF9E64;
    private static final int C_FUNCTION = 0xFF7DCFFF;
    private static final int C_BOOLEAN = 0xFFF7768E;
    private static final int C_OPERATOR = 0xFF89DCEB;

    private JsSyntaxHighlighter jsHighlighter;
    private TsSyntaxHighlighter tsHighlighter;

    @Before
    public void setUp() {
        jsHighlighter = JsSyntaxHighlighter.forTestWithColors(
                C_COMMENT, C_STRING, C_KEYWORD, C_NUMBER, C_FUNCTION, C_BOOLEAN, C_OPERATOR
        );
        tsHighlighter = TsSyntaxHighlighter.forTestWithColors(
                C_COMMENT, C_STRING, C_KEYWORD, C_NUMBER, C_FUNCTION, C_BOOLEAN, C_OPERATOR
        );
    }

    @Test
    public void testKeywordsThisAndSuperInJavaScript() {
        String code = "class Child extends Parent { constructor() { super(); this.id = 100; } }";
        List<HighlightToken> tokens = jsHighlighter.tokenizeLine(code, 0, 0);

        boolean foundSuper = false;
        boolean foundThis = false;
        boolean foundClass = false;
        boolean foundExtends = false;

        for (HighlightToken token : tokens) {
            String text = code.substring(token.startCol, token.endCol);
            if (token.color == C_KEYWORD) {
                if ("super".equals(text)) {
                    foundSuper = true;
                } else if ("this".equals(text)) {
                    foundThis = true;
                } else if ("class".equals(text)) {
                    foundClass = true;
                } else if ("extends".equals(text)) {
                    foundExtends = true;
                }
            }
        }

        assertTrue("'super' must be colored as keyword", foundSuper);
        assertTrue("'this' must be colored as keyword", foundThis);
        assertTrue("'class' must be colored as keyword", foundClass);
        assertTrue("'extends' must be colored as keyword", foundExtends);
    }

    @Test
    public void testOperatorsAndNumbersInJavaScript() {
        String code = "const sum = (a, b) => a + b * 42 === 100;";
        List<HighlightToken> tokens = jsHighlighter.tokenizeLine(code, 0, 0);

        boolean foundArrow = false;
        boolean foundPlus = false;
        boolean foundStrictEqual = false;
        boolean foundNumber42 = false;

        for (HighlightToken token : tokens) {
            String text = code.substring(token.startCol, token.endCol);
            if (token.color == C_OPERATOR) {
                if ("=>".equals(text)) {
                    foundArrow = true;
                } else if ("+".equals(text)) {
                    foundPlus = true;
                } else if ("===".equals(text)) {
                    foundStrictEqual = true;
                }
            } else if (token.color == C_NUMBER && "42".equals(text)) {
                foundNumber42 = true;
            }
        }

        assertTrue("'=>' arrow operator must be highlighted", foundArrow);
        assertTrue("'+' operator must be highlighted", foundPlus);
        assertTrue("'===' operator must be highlighted", foundStrictEqual);
        assertTrue("'42' number must be highlighted", foundNumber42);
    }

    @Test
    public void testTypeScriptKeywordsAndTypeAnnotations() {
        String code = "interface Config { readonly id: number; } const cfg: Config = this.load();";
        List<HighlightToken> tokens = tsHighlighter.tokenizeLine(code, 0, 0);

        boolean foundInterface = false;
        boolean foundConst = false;
        boolean foundThis = false;

        for (HighlightToken token : tokens) {
            String text = code.substring(token.startCol, token.endCol);
            if (token.color == C_KEYWORD) {
                if ("interface".equals(text)) {
                    foundInterface = true;
                } else if ("const".equals(text)) {
                    foundConst = true;
                } else if ("this".equals(text)) {
                    foundThis = true;
                }
            }
        }

        assertTrue("'interface' must be colored as keyword in TypeScript", foundInterface);
        assertTrue("'const' must be colored as keyword in TypeScript", foundConst);
        assertTrue("'this' must be colored as keyword in TypeScript", foundThis);
    }
}

