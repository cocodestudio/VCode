package com.cocode.vcode.ide.core.lsp.bridge;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class JsDocTriggerGuardTest {

    @Test
    public void callArgumentAndFunctionHeaderGuardsAreBypassedInsideJsDoc() {
        String callArgDoc = "fn(/** @par */)";
        int callArgCursor = callArgDoc.indexOf("@par") + 4;
        assertTrue(CompletionTriggerController.isInsideCallArguments(callArgDoc, callArgCursor));
        assertTrue(CompletionTriggerController.isInsideJsDocComment(callArgDoc, callArgCursor));

        String fnTypeDoc = "/** @type {function()} */";
        int fnTypeCursor = fnTypeDoc.indexOf("function(") + "function(".length();
        assertTrue(CompletionTriggerController.isInsideCallArguments(fnTypeDoc, fnTypeCursor));
        assertTrue(CompletionTriggerController.isInsideJsDocComment(fnTypeDoc, fnTypeCursor));

        String autoClosedStub = "/***/\nfunction demo(a) {}";
        assertTrue(CompletionTriggerController.isInsideJsDocComment(autoClosedStub, 3));
    }

    @Test
    public void nonDocCommentsAndCodeOutsideJsDocAreNotClassifiedAsJsDoc() {
        String plainBlock = "fn(/* @par */)";
        int plainCursor = plainBlock.indexOf("@par") + 4;
        assertFalse(CompletionTriggerController.isInsideJsDocComment(plainBlock, plainCursor));

        String emptyComment = "/**/\nconst x = 1;";
        assertFalse(CompletionTriggerController.isInsideJsDocComment(emptyComment, 2));

        String afterDoc = "/** @param {string} x */\nconst y = x;";
        assertFalse(CompletionTriggerController.isInsideJsDocComment(afterDoc, afterDoc.length()));
    }
}
