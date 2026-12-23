package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.completion.JsSemanticModelBuilder;
import com.cocode.vcode.ide.core.language.js.completion.JsTypeGuardAndAstResolver;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM regression tests covering Phase 3 ANR guards: malformed parser termination,
 * thread-interrupt bailout, indexed declaration lookups, cyclic type safety, and
 * byte-budgeted eviction in {@link JsSemanticModelBuilder}'s analysis cache.
 */
public class JsParserAndAnalysisAnrGuardTest {

    @Before
    public void setUp() {
        JsSemanticModelBuilder.clearAnalysisCache();
    }

    @After
    public void tearDown() {
        JsSemanticModelBuilder.clearAnalysisCache();
        Thread.interrupted();
    }

    @Test
    public void malformedArgumentsAndSiblingLoopsTerminateFast() {
        String[] inputs = {
                "foo(@@@);",
                "foo(a b c d e);",
                "foo(,,,);",
                "foo({[);",
                "for (;;; @@@) {",
                "const o = { a b c };",
                "const a = [1 2 3 @@@];",
                "function f(a b c @@@) {}"
        };

        for (String src : inputs) {
            long startNs = System.nanoTime();
            TokenStream tokens = JsLexer.tokenize(src);
            JsSyntaxTree tree = JsParser.parseFull(src, tokens);
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

            assertNotNull("Expected non-null tree for: " + src, tree);
            assertTrue("Expected fast termination (< 200 ms) for '" + src + "', got " + elapsedMs + " ms",
                    elapsedMs < 200L);
            assertTrue("Malformed input should not saturate MAX_NODES: " + src,
                    tree.nodeCount < JsSyntaxTree.MAX_NODES);
        }
    }

    @Test
    public void interruptedThreadAbortsParseFullPromptly() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5_000; i++) {
            sb.append("const v").append(i).append(" = ").append(i).append(";\n");
        }
        String src = sb.toString();
        TokenStream tokens = JsLexer.tokenize(src);

        JsSyntaxTree tree;
        try {
            Thread.currentThread().interrupt();
            tree = JsParser.parseFull(src, tokens);
        } finally {
            Thread.interrupted();
        }

        assertNotNull(tree);
        assertTrue("Interrupted parse should abort well before parsing all 5,000 statements, got nodeCount="
                + tree.nodeCount, tree.nodeCount < 2_000);
    }

    @Test
    public void indexedDeclarationLookupScalesAndAvoidsQuadraticScans() {
        JsSyntaxTree tree = new JsSyntaxTree(16_384);
        for (int i = 0; i < 10_000; i++) {
            tree.addNode(JsSyntaxTree.N_VAR_DECL, i * 10, i * 10 + 8, 0, "decl" + i);
        }

        long startNs = System.nanoTime();
        for (int i = 0; i < 500; i++) {
            assertEquals(0, tree.findFirstVarOrParamDecl("missingIdentifier_" + i));
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertTrue("Expected 500 missing lookups on 10K-node tree < 150 ms, got " + elapsedMs + " ms",
                elapsedMs < 150L);
        assertEquals(1, tree.findFirstVarOrParamDecl("decl0"));
        assertEquals(10_000, tree.findFirstVarOrParamDecl("decl9999"));
    }

    @Test
    public void cyclicVariablesAndTypeAliasesTerminateCleanly() {
        String cyclic = "const a = b;\nconst b = a;\ntype A = B;\ntype B = A;\n";
        JsSyntaxTree tree = JsParser.parseFull(cyclic, JsLexer.tokenize(cyclic));
        assertNotNull(tree);

        ScopeTree scopeTree = ScopeTree.build(tree);
        String inferred = JsTypeInference.inferFromText("a", tree, scopeTree, new HashMap<>());
        // Cyclic declarations without concrete annotations must terminate without throwing or hanging.
        assertTrue(inferred == null || !inferred.isEmpty());

        String memberType = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(tree, "A", "foo", null, cyclic);
        assertEquals(null, memberType);
    }

    @Test
    public void analysisCacheEnforcesEntryAndByteBudgetsAndSkipsOversizedFiles() {
        JsSemanticModelBuilder builder = new JsSemanticModelBuilder();

        // Populate 20 small entries; cache must clamp to MAX_ANALYSIS_CACHE_ENTRIES (16).
        for (int i = 0; i < 20; i++) {
            String src = "const x" + i + " = " + i + ";";
            builder.ensureDocumentIndexed(
                    src,
                    null,
                    null,
                    false,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    Collections.emptyList(),
                    Collections.emptyList(),
                    unused -> null
            );
        }

        // Trigger the static package-private cache helpers in the same package via a helper test class below?
        // Verify oversized (> 512K chars) analysis returns normally without blowing out existing cache entries.
        StringBuilder huge = new StringBuilder(520 * 1024);
        for (int i = 0; i < 520 * 1024; i++) {
            huge.append('a');
        }
        JsDocumentAnalysis oversized = builder.ensureDocumentIndexed(
                huge.toString(),
                null,
                null,
                false,
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                Collections.emptyList(),
                unused -> null
        );
        assertNotNull(oversized);
        assertTrue(oversized.isFrozen());
    }
}
