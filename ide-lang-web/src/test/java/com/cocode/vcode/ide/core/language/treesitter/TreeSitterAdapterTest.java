package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;

import org.junit.Test;

/**
 * Validates the in-memory tree adapter translating Tree-sitter AST nodes
 * into {@link JsSyntaxTree} flat parallel arrays and ensures 100% compatibility
 * with downstream {@link ScopeTree} construction.
 */
public class TreeSitterAdapterTest {

    @Test
    public void testEs2024FeaturesAndParallelArrayHierarchy() {
        // Source containing ES2024 optional chaining (?.) and nullish coalescing (??)
        String source = "function resolveConfig(options) {\n" +
                "    const timeout = options?.network?.timeout ?? 5000;\n" +
                "    const retries = options?.network?.retries ?? 3;\n" +
                "    return { timeout, retries };\n" +
                "}";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("javascript");
        try (ParseResult result = parser.parse(TextSource.from(source), null)) {
            assertNotNull("ParseResult must not be null", result);
            JsSyntaxTree tree = result.getSyntaxTree(JsSyntaxTree.class);
            assertNotNull("JsSyntaxTree must not be null", tree);
            assertTrue("Tree must contain populated nodes", tree.nodeCount > 1);

            // Verify parallel arrays bounds integrity
            for (int i = 1; i < tree.nodeCount; i++) {
                assertTrue("nodeStart must be >= 0", tree.nodeStart[i] >= 0);
                assertTrue("nodeEnd must be >= nodeStart", tree.nodeEnd[i] >= tree.nodeStart[i]);
                assertTrue("nodeParent must be < current node ID", tree.nodeParent[i] < i);
            }

            // Verify ScopeTree compatibility
            ScopeTree scopeTree = ScopeTree.build(tree);
            assertNotNull("ScopeTree must construct cleanly", scopeTree);
            assertTrue("ScopeTree must register function resolveConfig",
                    scopeTree.symbols.containsKey("resolveConfig"));
            assertTrue("ScopeTree must register const timeout",
                    scopeTree.symbols.containsKey("timeout"));
            assertTrue("ScopeTree must register const retries",
                    scopeTree.symbols.containsKey("retries"));
        } finally {
            parser.close();
        }
    }

    @Test
    public void testAdaptedTreeParallelArrayIntegrity() {
        // Construct an adapted syntax tree simulating Tree-sitter adapter node output
        JsSyntaxTree tree = new JsSyntaxTree(64);

        int fnId = tree.addNode(JsSyntaxTree.N_FUNC_DECL, 0, 120, 0, "fetchData");
        int blockId = tree.addNode(JsSyntaxTree.N_BLOCK, 25, 118, fnId, null);
        int var1 = tree.addNode(JsSyntaxTree.N_VAR_DECL, 30, 70, blockId, "url", "string", JsSyntaxTree.FLAG_CONST);
        int var2 = tree.addNode(JsSyntaxTree.N_VAR_DECL, 75, 110, blockId, "cached", "boolean", JsSyntaxTree.FLAG_LET);

        assertEquals(JsSyntaxTree.N_FUNC_DECL, tree.nodeType[fnId]);
        assertEquals("fetchData", tree.nodeName[fnId]);
        assertEquals(0, tree.nodeParent[fnId]);

        assertEquals(JsSyntaxTree.N_BLOCK, tree.nodeType[blockId]);
        assertEquals(fnId, tree.nodeParent[blockId]);
        assertEquals(blockId, tree.nodeChild[fnId]);

        assertEquals(JsSyntaxTree.N_VAR_DECL, tree.nodeType[var1]);
        assertEquals("url", tree.nodeName[var1]);
        assertEquals("string", tree.nodeTypeAnn[var1]);
        assertEquals(JsSyntaxTree.FLAG_CONST, tree.nodeExtra[var1]);

        assertEquals(JsSyntaxTree.N_VAR_DECL, tree.nodeType[var2]);
        assertEquals("cached", tree.nodeName[var2]);
        assertEquals("boolean", tree.nodeTypeAnn[var2]);
        assertEquals(JsSyntaxTree.FLAG_LET, tree.nodeExtra[var2]);

        assertEquals(var2, tree.nodeSibling[var1]);

        // Build scopes and verify resolution
        ScopeTree scopeTree = ScopeTree.build(tree);
        assertNotNull(scopeTree);
        assertTrue(scopeTree.symbols.containsKey("fetchData"));
        assertTrue(scopeTree.symbols.containsKey("url"));
        assertTrue(scopeTree.symbols.containsKey("cached"));
    }

    @Test
    public void testAdapterBug002Bug003Bug004Bug009Invariants() {
        String source =
                "class BaseWidget {\n" +
                "  constructor(label) { this.label = label; }\n" +
                "  static create(label) { return new BaseWidget(label); }\n" +
                "}\n" +
                "class Button extends BaseWidget {\n" +
                "  enabled = true;\n" +
                "  click() { return this.label; }\n" +
                "}\n" +
                "const config = { theme: 'dark', size: 12, nested: { gap: 4 } };\n" +
                "const { theme, size } = config;\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("javascript");
        try (ParseResult result = parser.parse(TextSource.from(source), null)) {
            assertNotNull(result);
            JsSyntaxTree tree = result.getSyntaxTree(JsSyntaxTree.class);
            assertNotNull(tree);
            assertTrue(tree.nodeCount > 1);

            // BUG-009: object literal keys populate shapeTable for dot completion (keyed by nodeId)
            int configNodeId = -1;
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == JsSyntaxTree.N_VAR_DECL && "config".equals(tree.nodeName[i])) {
                    configNodeId = i;
                    break;
                }
            }
            assertTrue("config var decl must exist in AST", configNodeId > 0);
            String[] configProps = tree.shapeTable.get(configNodeId);
            assertNotNull("shapeTable must record object literal config nodeId", configProps);
            boolean hasTheme = false;
            boolean hasSize = false;
            for (String p : configProps) {
                if ("theme".equals(p)) hasTheme = true;
                if ("size".equals(p)) hasSize = true;
            }
            assertTrue("config shapeTable must contain theme and size", hasTheme && hasSize);

            // BUG-002 / BUG-003: class inheritance + constructor + static methods
            ScopeTree scopes = ScopeTree.build(tree);
            assertNotNull(scopes);
            assertTrue(scopes.symbols.containsKey("BaseWidget"));
            assertTrue(scopes.symbols.containsKey("Button"));

            // BUG-004: destructured bindings register @DESTRUCTURE_PROP:<path> for property inference
            boolean foundDestructuredTheme = false;
            boolean foundDestructuredSize = false;
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == JsSyntaxTree.N_VAR_DECL && tree.nodeTypeAnn[i] != null
                        && tree.nodeTypeAnn[i].startsWith("@DESTRUCTURE_PROP:")) {
                    if ("theme".equals(tree.nodeName[i])) foundDestructuredTheme = true;
                    if ("size".equals(tree.nodeName[i])) foundDestructuredSize = true;
                }
            }
            assertTrue("Destructured vars must retain @DESTRUCTURE_PROP annotations",
                    foundDestructuredTheme && foundDestructuredSize);
        } finally {
            parser.close();
        }
    }
}
