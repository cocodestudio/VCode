package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying left-to-right chained member receiver resolution.
 * Ensures properties in dot access chains (a.b.c.) are evaluated against preceding
 * member types rather than shadowed by identically named local variables in scope.
 */
public class ChainedMemberResolutionTest extends BaseJsAstTest {

    @Test
    public void testChainedPropertiesNotShadowedByLocalVariable() {
        String code = "const a = {\n"
                + "    b: {\n"
                + "        c: {\n"
                + "            targetProp: 123,\n"
                + "            customAction: function() {}\n"
                + "        }\n"
                + "    }\n"
                + "};\n"
                + "const c = 'shadowed local string';\n"
                + "a.b.c.";

        List<CompletionItem> items = getCompletions(code, code.length());

        boolean hasTargetProp = false;
        boolean hasCustomAction = false;
        boolean hasStringMethod = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("targetProp".equals(label)) {
                hasTargetProp = true;
            } else if ("customAction".equals(label)) {
                hasCustomAction = true;
            } else if ("toUpperCase".equals(label) || "charAt".equals(label) || "slice".equals(label)) {
                hasStringMethod = true;
            }
        }

        assertTrue("Expected 'targetProp' property from a.b.c object", hasTargetProp);
        assertTrue("Expected 'customAction' method from a.b.c object", hasCustomAction);
        assertFalse("String prototype methods must not appear on a.b.c object", hasStringMethod);
    }

    @Test
    public void testDeepFiveSegmentDotChainResolution() {
        String code = "const a = {\n"
                + "    b: {\n"
                + "        c: {\n"
                + "            d: {\n"
                + "                e: {\n"
                + "                    leafProperty: 42\n"
                + "                }\n"
                + "            }\n"
                + "        }\n"
                + "    }\n"
                + "};\n"
                + "const e = 999;\n"
                + "a.b.c.d.e.";

        long start = System.nanoTime();
        List<CompletionItem> items = getCompletions(code, code.length());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        boolean hasLeafProperty = false;
        boolean hasNumberMethod = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("leafProperty".equals(label)) {
                hasLeafProperty = true;
            } else if ("toFixed".equals(label) || "toPrecision".equals(label)) {
                hasNumberMethod = true;
            }
        }

        assertTrue("Expected 'leafProperty' on deep chain", hasLeafProperty);
        assertFalse("Number prototype methods from local variable 'e' must not bleed into 'a.b.c.d.e'", hasNumberMethod);
        assertTrue("Chain resolution latency should be fast (< 500ms under full test runner load)", elapsedMs < 500);
    }

    @Test
    public void testChainedClassInstancePropertiesWithShadowedLocal() {
        String code = "class InnerNode {\n"
                + "    value = 100;\n"
                + "    inspect() {}\n"
                + "}\n"
                + "class MiddleNode {\n"
                + "    node = new InnerNode();\n"
                + "}\n"
                + "const root = {\n"
                + "    middle: new MiddleNode()\n"
                + "};\n"
                + "const node = 'conflicting string';\n"
                + "root.middle.node.";

        List<CompletionItem> items = getCompletions(code, code.length());

        boolean hasValue = false;
        boolean hasInspect = false;
        boolean hasStringMethod = false;

        for (CompletionItem item : items) {
            String label = item.getLabel();
            if ("value".equals(label)) {
                hasValue = true;
            } else if ("inspect".equals(label)) {
                hasInspect = true;
            } else if ("toLowerCase".equals(label) || "indexOf".equals(label)) {
                hasStringMethod = true;
            }
        }

        assertTrue("Expected 'value' property on InnerNode", hasValue);
        assertTrue("Expected 'inspect' method on InnerNode", hasInspect);
        assertFalse("String prototype methods must not appear on InnerNode instance", hasStringMethod);
    }
}
