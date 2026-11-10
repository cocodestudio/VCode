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
}

