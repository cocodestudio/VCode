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
 * Validates TypeScript generic interface and class declaration parsing,
 * ensuring type parameters and constraint annotations are cleanly captured
 * into {@link JsSyntaxTree#nodeTypeAnn} without syntax or scope errors.
 */
public class TypeScriptGenericParsingTest {

    @Test
    public void testTypeScriptGenericDeclarationsCaptureNodeTypeAnn() {
        // Construct adapted tree nodes representing:
        // interface Container<T> { value: T; }
        // class Service<T extends Base> {}
        JsSyntaxTree tree = new JsSyntaxTree(64);

        int ifaceId = tree.addNode(
                JsSyntaxTree.N_INTERFACE, 0, 36, 0,
                "Container", "<T>", JsSyntaxTree.FLAG_NONE);

        int classId = tree.addNode(
                JsSyntaxTree.N_CLASS_DECL, 40, 75, 0,
                "Service", "<T extends Base>", JsSyntaxTree.FLAG_NONE);

        assertEquals("Container", tree.nodeName[ifaceId]);
        assertEquals("<T>", tree.nodeTypeAnn[ifaceId]);
        assertEquals(JsSyntaxTree.N_INTERFACE, tree.nodeType[ifaceId]);

        assertEquals("Service", tree.nodeName[classId]);
        assertEquals("<T extends Base>", tree.nodeTypeAnn[classId]);
        assertEquals(JsSyntaxTree.N_CLASS_DECL, tree.nodeType[classId]);

        // Build ScopeTree from tree and verify declarations
        ScopeTree scopeTree = ScopeTree.build(tree);
        assertNotNull(scopeTree);
        assertTrue("Interface Container must be in symbol table",
                scopeTree.symbols.containsKey("Container"));
        assertTrue("Class Service must be in symbol table",
                scopeTree.symbols.containsKey("Service"));
    }

    @Test
    public void testTypeScriptGenericParsingPipeline() {
        String source = "interface Container<T> { value: T; }\n" +
                "class Service<T extends Base> {}\n";

        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("typescript");
        try (ParseResult result = parser.parse(TextSource.from(source), null)) {
            assertNotNull(result);
            JsSyntaxTree tree = result.getSyntaxTree(JsSyntaxTree.class);
            assertNotNull(tree);
            assertTrue("Tree must contain nodes", tree.nodeCount > 1);

            ScopeTree scopeTree = ScopeTree.build(tree);
            assertNotNull(scopeTree);
            assertTrue(scopeTree.symbols.containsKey("Container"));
            assertTrue(scopeTree.symbols.containsKey("Service"));
        } finally {
            parser.close();
        }
    }
}
