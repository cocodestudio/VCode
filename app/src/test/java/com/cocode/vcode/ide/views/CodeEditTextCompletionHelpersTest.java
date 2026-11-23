package com.cocode.vcode.ide.views;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies pure completion helper predicates on {@link CodeEditText} without Android view inflation.
 */
public class CodeEditTextCompletionHelpersTest {

    @Test
    public void testCompletionTerminators_matchExpectedDelimitersOnly() {
        assertTrue(CodeEditText.isCompletionTerminator(';'));
        assertTrue(CodeEditText.isCompletionTerminator('\n'));
        assertTrue(CodeEditText.isCompletionTerminator('\r'));
        assertTrue(CodeEditText.isCompletionTerminator(' '));
        assertTrue(CodeEditText.isCompletionTerminator('\t'));
        assertTrue(CodeEditText.isCompletionTerminator(')'));
        assertTrue(CodeEditText.isCompletionTerminator(']'));
        assertTrue(CodeEditText.isCompletionTerminator('}'));

        assertFalse(CodeEditText.isCompletionTerminator('.'));
        assertFalse(CodeEditText.isCompletionTerminator('$'));
        assertFalse(CodeEditText.isCompletionTerminator('a'));
        assertFalse(CodeEditText.isCompletionTerminator('"'));
        assertFalse(CodeEditText.isCompletionTerminator('{'));

        assertFalse(CodeEditText.endsWithCompletionTerminator(null));
        assertFalse(CodeEditText.endsWithCompletionTerminator(""));
        assertTrue(CodeEditText.endsWithCompletionTerminator("foo;"));
        assertTrue(CodeEditText.endsWithCompletionTerminator("bar)"));
        assertFalse(CodeEditText.endsWithCompletionTerminator("obj."));
    }

    @Test
    public void testHasTextMateSnippetSyntax_distinguishesIdentifiersFromPlaceholders() {
        // Identifier dollars must stay literal completions rather than TextMate snippets
        assertFalse(CodeEditText.hasTextMateSnippetSyntax("$el"));
        assertFalse(CodeEditText.hasTextMateSnippetSyntax("jquery$"));
        assertFalse(CodeEditText.hasTextMateSnippetSyntax("foo$bar"));
        assertFalse(CodeEditText.hasTextMateSnippetSyntax("$"));
        assertFalse(CodeEditText.hasTextMateSnippetSyntax("\\$1"));
        assertFalse(CodeEditText.hasTextMateSnippetSyntax(null));

        // Actual TextMate tabstops, choices, and built-in variables trigger snippet expansion
        assertTrue(CodeEditText.hasTextMateSnippetSyntax("fn($1)$0"));
        assertTrue(CodeEditText.hasTextMateSnippetSyntax("fn(${1:arg})"));
        assertTrue(CodeEditText.hasTextMateSnippetSyntax("${1|one,two|}"));
        assertTrue(CodeEditText.hasTextMateSnippetSyntax("// $TM_FILENAME"));
        assertTrue(CodeEditText.hasTextMateSnippetSyntax("const id = '$UUID';"));
        assertTrue(CodeEditText.hasTextMateSnippetSyntax("\\\\$1"));
    }

    @Test
    public void testIsPrefixContinuationChar_supportsDigitsAndLanguageSpecificDelimiters() {
        // Universal alphanumeric, underscore, dollar
        assertTrue(CodeEditText.isPrefixContinuationChar('h', "html"));
        assertTrue(CodeEditText.isPrefixContinuationChar('2', "html"));
        assertTrue(CodeEditText.isPrefixContinuationChar('a', "javascript"));
        assertTrue(CodeEditText.isPrefixContinuationChar('9', "javascript"));
        assertTrue(CodeEditText.isPrefixContinuationChar('_', "javascript"));
        assertTrue(CodeEditText.isPrefixContinuationChar('$', "javascript"));

        // HTML & XML allow hyphens and colons (e.g. data-id, v-model, xlink:href)
        assertTrue(CodeEditText.isPrefixContinuationChar('-', "html"));
        assertTrue(CodeEditText.isPrefixContinuationChar(':', "html"));
        assertTrue(CodeEditText.isPrefixContinuationChar('-', "xml"));
        assertTrue(CodeEditText.isPrefixContinuationChar(':', "xml"));

        // CSS & SCSS allow hyphens (e.g. --var-name, max-width)
        assertTrue(CodeEditText.isPrefixContinuationChar('-', "css"));
        assertTrue(CodeEditText.isPrefixContinuationChar('-', "scss"));

        // Delimiters that must never continue a prefix
        assertFalse(CodeEditText.isPrefixContinuationChar(';', "html"));
        assertFalse(CodeEditText.isPrefixContinuationChar(' ', "html"));
        assertFalse(CodeEditText.isPrefixContinuationChar('\t', "html"));
        assertFalse(CodeEditText.isPrefixContinuationChar('\n', "html"));
        assertFalse(CodeEditText.isPrefixContinuationChar('(', "javascript"));
        assertFalse(CodeEditText.isPrefixContinuationChar(')', "javascript"));
        assertFalse(CodeEditText.isPrefixContinuationChar('{', "javascript"));
        assertFalse(CodeEditText.isPrefixContinuationChar('}', "javascript"));
    }
}

