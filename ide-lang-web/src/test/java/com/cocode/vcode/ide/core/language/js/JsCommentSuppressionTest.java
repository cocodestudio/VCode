package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying single-line and multi-line comment autocomplete suppression in JavaScript.
 * Ensures dot completion and identifier popups never leak into comments, while preserving completions
 * inside template expression interpolations and URL strings.
 */
public class JsCommentSuppressionTest {

    @Test
    public void testSingleLineCommentSuppressesCompletions() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);

        String codeDot = "// Math.";
        List<CompletionItem> dotItems = engine.getSuggestions(codeDot, codeDot.length());
        assertNotNull(dotItems);
        assertTrue("Completions after dot in single-line comment must be empty", dotItems.isEmpty());

        String codeIdent = "// Math.r";
        List<CompletionItem> identItems = engine.getSuggestions(codeIdent, codeIdent.length());
        assertNotNull(identItems);
        assertTrue("Completions inside single-line comment must be suppressed", identItems.isEmpty());
    }

    @Test
    public void testBlockCommentSuppressesCompletions() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);

        String blockCode = "/* Math. */";
        int cursor = blockCode.indexOf('.') + 1;
        List<CompletionItem> items = engine.getSuggestions(blockCode, cursor);
        assertNotNull(items);
        assertTrue("Completions inside block comment must be empty", items.isEmpty());
    }

    @Test
    public void testTrailingCommentOnCodeLineSuppressesCompletions() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);

        String trailingCode = "const active = 1; // Math.r";
        List<CompletionItem> items = engine.getSuggestions(trailingCode, trailingCode.length());
        assertNotNull(items);
        assertTrue("Completions in trailing comment must be suppressed", items.isEmpty());
    }

    @Test
    public void testUrlStringLiteralNotTreatedAsComment() {
        String code = "const url = 'https://example.com/api';\nurl.";
        int cursor = code.length();

        JsContextScanner.JsContext ctx = JsContextScanner.scan(code, cursor, false);
        assertEquals(JsContextScanner.ContextType.DOT_MEMBER, ctx.type);
        assertEquals("url", ctx.receiverExpression);
        assertFalse("Code line following string with slashes must not be in comment", ctx.isInsideComment);
    }

    @Test
    public void testTemplateInterpolationAllowsCompletions() {
        JsAutoCompleteEngine engine = new JsAutoCompleteEngine(null);

        String tpl = "const msg = `https://${Math.r";
        int cursor = tpl.length();

        JsContextScanner.JsContext ctx = JsContextScanner.scan(tpl, cursor, false);
        assertEquals(JsContextScanner.ContextType.DOT_MEMBER, ctx.type);
        assertEquals("Math", ctx.receiverExpression);
        assertEquals("r", ctx.word);
        assertTrue("Template expression flag must be active", ctx.isInsideTemplateExpr);
        assertFalse("Must not be marked as comment", ctx.isInsideComment);

        List<CompletionItem> items = engine.getSuggestions(tpl, cursor);
        assertNotNull(items);
        assertFalse("Template interpolation ${Math.r} must provide Math completions", items.isEmpty());

        boolean hasRound = false;
        for (CompletionItem item : items) {
            if ("round".equals(item.getLabel())) {
                hasRound = true;
                break;
            }
        }
        assertTrue("Math.round must be suggested inside template expression", hasRound);
    }
}
