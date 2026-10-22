package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.FeatureFlags;

import org.junit.Test;

/**
 * Validates syntax parsing behavior when the Tree-sitter feature flag is disabled,
 * ensuring seamless fallback to pure-Java parser engines.
 */
public class TreeSitterFallbackTest {

    @Test
    public void testJavaSyntaxParserFallbackWhenFlagDisabled() {
        boolean originalFlag = FeatureFlags.TREE_SITTER_PARSER_ENABLED;
        try {
            FeatureFlags.TREE_SITTER_PARSER_ENABLED = false;

            SyntaxParser parser = new JavaSyntaxParser("javascript");
            assertEquals("javascript", parser.getLanguageId());

            String sourceCode = "function calculateTotal(items) {\n" +
                    "    const tax = 0.08;\n" +
                    "    let sum = 0;\n" +
                    "    for (let i = 0; i < items.length; i++) {\n" +
                    "        sum += items[i].price;\n" +
                    "    }\n" +
                    "    return sum * (1 + tax);\n" +
                    "}";

            TextSource textSource = TextSource.from(sourceCode);
            try (ParseResult result = parser.parse(textSource, null)) {
                assertNotNull("ParseResult must not be null", result);
                JsSyntaxTree tree = result.getSyntaxTree();
                assertNotNull("JsSyntaxTree must not be null", tree);
                assertTrue("AST must have parsed nodes", tree.nodeCount > 1);

                ScopeTree scopeTree = ScopeTree.build(tree);
                assertNotNull("ScopeTree must build cleanly from fallback tree", scopeTree);
                assertTrue("Symbol table must capture function declaration", scopeTree.symbols.containsKey("calculateTotal"));
            }
        } finally {
            FeatureFlags.TREE_SITTER_PARSER_ENABLED = originalFlag;
        }
    }

    @Test
    public void testTypeScriptFallbackCleanParse() {
        SyntaxParser parser = new JavaSyntaxParser("typescript");
        assertEquals("typescript", parser.getLanguageId());

        String sourceCode = "interface User {\n" +
                "    id: number;\n" +
                "    name: string;\n" +
                "}\n" +
                "const admin: User = { id: 1, name: 'Root' };";

        TextSource textSource = TextSource.from(sourceCode);
        try (ParseResult result = parser.parse(textSource, null)) {
            assertNotNull(result);
            JsSyntaxTree tree = result.getSyntaxTree();
            assertNotNull(tree);
            assertTrue("Tree must contain nodes", tree.nodeCount > 1);

            ScopeTree scopeTree = ScopeTree.build(tree);
            assertNotNull(scopeTree);
            assertTrue("ScopeTree must contain admin symbol", scopeTree.symbols.containsKey("admin"));
        }
    }
}
