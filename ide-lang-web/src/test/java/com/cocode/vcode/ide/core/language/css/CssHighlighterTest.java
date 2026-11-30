package com.cocode.vcode.ide.core.language.css;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * Validates syntax tokenization for CSS selectors, properties, plain keyword values,
 * dimension units, brackets, and at-rules.
 */
public class CssHighlighterTest {

    private static final int C_COMMENT = 0xFF565F89;
    private static final int C_SELECTOR = 0xFFF7768E;
    private static final int C_PROPERTY = 0xFF7AA2F7;
    private static final int C_VALUE = 0xFFBB9AF7;
    private static final int C_AT_RULE = 0xFFFF9E64;
    private static final int C_BRACKET = 0xFF89DCEB;

    private CssSyntaxHighlighter highlighter;

    @Before
    public void setUp() {
        highlighter = CssSyntaxHighlighter.forTestWithColors(
                C_COMMENT, C_SELECTOR, C_PROPERTY, C_VALUE, C_AT_RULE, C_BRACKET
        );
    }

    @Test
    public void testPropertyNamesAndKeywordValues() {
        // Test standard CSS declaration inside a rule
        String line = "  display: flex; position: absolute; margin: 0 auto;";
        int insideRuleState = 1 << 5; // bracketDepth = 1
        List<HighlightToken> tokens = highlighter.tokenizeLine(line, 0, insideRuleState);

        boolean foundDisplay = false;
        boolean foundFlex = false;
        boolean foundPosition = false;
        boolean foundAbsolute = false;

        for (HighlightToken token : tokens) {
            String text = line.substring(token.startCol, token.endCol);
            if (token.color == C_PROPERTY) {
                if ("display".equals(text)) {
                    foundDisplay = true;
                } else if ("position".equals(text)) {
                    foundPosition = true;
                }
            } else if (token.color == C_VALUE) {
                if ("flex".equals(text)) {
                    foundFlex = true;
                } else if ("absolute".equals(text)) {
                    foundAbsolute = true;
                }
            }
        }

        assertTrue("'display' property must be highlighted", foundDisplay);
        assertTrue("'flex' plain value must be highlighted", foundFlex);
        assertTrue("'position' property must be highlighted", foundPosition);
        assertTrue("'absolute' plain value must be highlighted", foundAbsolute);
    }

    @Test
    public void testDimensionUnitsAndNumbers() {
        String line = "  width: 100px; font-size: 1.5rem; line-height: 120%;";
        int insideRuleState = 1 << 5;
        List<HighlightToken> tokens = highlighter.tokenizeLine(line, 0, insideRuleState);

        boolean found100px = false;
        boolean found15rem = false;
        boolean found120pct = false;

        for (HighlightToken token : tokens) {
            String text = line.substring(token.startCol, token.endCol);
            if (token.color == C_VALUE) {
                if (text.contains("100") || text.contains("px")) {
                    found100px = true;
                }
                if (text.contains("1.5") || text.contains("rem")) {
                    found15rem = true;
                }
                if (text.contains("120") || text.contains("%")) {
                    found120pct = true;
                }
            }
        }

        assertTrue("100px value must be highlighted", found100px);
        assertTrue("1.5rem value must be highlighted", found15rem);
        assertTrue("120% value must be highlighted", found120pct);
    }

    @Test
    public void testSelectorsAndAtRules() {
        String line1 = "@media screen and (min-width: 600px) {";
        List<HighlightToken> tokens1 = highlighter.tokenizeLine(line1, 0, 0);

        boolean foundAtRule = false;
        for (HighlightToken token : tokens1) {
            String text = line1.substring(token.startCol, token.endCol);
            if ("@media".equals(text) && token.color == C_AT_RULE) {
                foundAtRule = true;
            }
        }
        assertTrue("@media at-rule must carry at-rule color", foundAtRule);

        int state = highlighter.getLastLineState();
        String line2 = "  .header:hover { color: #fff; }";
        List<HighlightToken> tokens2 = highlighter.tokenizeLine(line2, 1, state);

        boolean foundSelector = false;
        for (HighlightToken token : tokens2) {
            String text = line2.substring(token.startCol, token.endCol);
            if (token.color == C_SELECTOR && text.contains(".header")) {
                foundSelector = true;
            }
        }
        assertTrue(".header selector must carry selector color", foundSelector);
    }
}

