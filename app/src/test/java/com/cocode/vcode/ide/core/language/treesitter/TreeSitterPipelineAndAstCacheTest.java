package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.provider.JsDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.JsFoldingRangeProvider;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Validates the Tree-sitter pipeline reconnection, zero-allocation UTF-8 metric calculations,
 * and unified AST cache deduplication across language providers.
 */
public class TreeSitterPipelineAndAstCacheTest {

    @Test
    public void testZeroAllocationUtf8ByteOffsetAscii() {
        String ascii = "function calculateTotal(items, discountRate) {\n"
                + "    const tax = 0.08;\n"
                + "    return items.reduce((acc, x) => acc + x.price, 0) * (1 - discountRate + tax);\n"
                + "}\n";

        for (int i = 0; i <= ascii.length(); i++) {
            int calculated = TreeSitterSyntaxParser.getUtf8ByteOffset(ascii, i);
            int expected = ascii.substring(0, i).getBytes(StandardCharsets.UTF_8).length;
            assertEquals("UTF-8 byte offset mismatch at char index " + i, expected, calculated);
        }
    }

    @Test
    public void testZeroAllocationUtf8ByteOffsetMultiByteAndSurrogates() {
        // Mixed text: ASCII, 2-byte Greek/Latin, 3-byte CJK, and 4-byte surrogate emojis
        String mixed = "const greeting = 'Γειά σου, 你好世界 🚀✨🔥';\n"
                + "const symbol = '€';\n"
                + "const math = '∑(x) = √y';\n";

        for (int i = 0; i <= mixed.length(); i++) {
            if (i > 0 && i < mixed.length() && Character.isLowSurrogate(mixed.charAt(i)) && Character.isHighSurrogate(mixed.charAt(i - 1))) {
                // Slicing inside a surrogate pair creates an invalid unpaired surrogate; valid codepoint offsets skip this
                continue;
            }
            int calculated = TreeSitterSyntaxParser.getUtf8ByteOffset(mixed, i);
            int expected = mixed.substring(0, i).getBytes(StandardCharsets.UTF_8).length;
            assertEquals("UTF-8 byte offset mismatch at char index " + i, expected, calculated);
        }
    }

    @Test
    public void testZeroAllocationCountUtf8Bytes() {
        String[] samples = new String[] {
                "",
                "a",
                "hello world",
                "const x = 123;",
                "Привет мир",
                "日本語テスト",
                "🎉🚀💻🔥",
                "mixed text with emoji 🌟 and greek αβγδε and cjk 汉字"
        };

        for (String sample : samples) {
            int calculated = TreeSitterSyntaxParser.countUtf8Bytes(sample);
            int expected = sample.getBytes(StandardCharsets.UTF_8).length;
            assertEquals("Byte count mismatch for sample: " + sample, expected, calculated);
        }
    }

    @Test
    public void testUtf8ByteOffsetBoundaryConditions() {
        String text = "abc";
        assertEquals(0, TreeSitterSyntaxParser.getUtf8ByteOffset(text, -5));
        assertEquals(0, TreeSitterSyntaxParser.getUtf8ByteOffset(text, 0));
        assertEquals(3, TreeSitterSyntaxParser.getUtf8ByteOffset(text, 3));
        assertEquals(3, TreeSitterSyntaxParser.getUtf8ByteOffset(text, 100));

        assertEquals(0, TreeSitterSyntaxParser.countUtf8Bytes(""));
        assertEquals(0, TreeSitterSyntaxParser.countUtf8Bytes(null));
    }

    @Test
    public void testUnifiedAstCacheSingleParseAcrossProviders() {
        LanguageServiceFacade facade = LanguageServiceFacade.getInstance();
        String uri = "file:///workspace/src/sample_service.js";
        String js = "class UserService {\n"
                + "  constructor(id) {\n"
                + "    this.id = id;\n"
                + "  }\n"
                + "  fetchProfile() {\n"
                + "    return this.id;\n"
                + "  }\n"
                + "  get active() {\n"
                + "    return true;\n"
                + "  }\n"
                + "}\n"
                + "function helperUtil() {}\n";

        TextSnapshot snapshot = new TextSnapshot(uri, 1, "javascript", js);

        // First compute passes: computes and caches AST
        ParseResult result1 = facade.getOrComputeParseResult(uri, snapshot, null);
        assertNotNull("First parse result must not be null", result1);
        assertFalse("First parse result must not be closed", result1.isClosed());

        // Subsequent requests for the same version must hit the cache without re-parsing
        ParseResult result2 = facade.getOrComputeParseResult(uri, snapshot, null);
        assertSame("Subsequent request must return identical cached ParseResult", result1, result2);

        // Verify cached lookup method returns identical instance
        ParseResult cachedLookup = facade.getCachedParseResult(uri);
        assertSame("Cached lookup must return active parse result", result1, cachedLookup);

        // Downstream providers consume shared AST cache
        JsDocumentSymbolProvider symbolProvider = new JsDocumentSymbolProvider();
        List<DocumentSymbol> symbols = symbolProvider.provideDocumentSymbols(snapshot, null);
        assertNotNull(symbols);
        assertEquals(2, symbols.size());

        JsFoldingRangeProvider foldingProvider = new JsFoldingRangeProvider();
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);
        assertNotNull(ranges);
        assertFalse("Folding ranges must be populated", ranges.isEmpty());

        // Cleanup document
        facade.didClose(uri);
        assertNull("AST cache must be cleared after didClose", facade.getCachedParseResult(uri));
    }

    @Test
    public void testUnifiedAstCacheInvalidationOnVersionChange() {
        LanguageServiceFacade facade = LanguageServiceFacade.getInstance();
        String uri = "file:///workspace/src/versioned_doc.js";
        String jsV1 = "const version = 1;\n";
        String jsV2 = "const version = 2;\nfunction run() {}\n";

        TextSnapshot snapshotV1 = new TextSnapshot(uri, 1, "javascript", jsV1);
        ParseResult resultV1 = facade.getOrComputeParseResult(uri, snapshotV1, null);
        assertNotNull(resultV1);

        TextSnapshot snapshotV2 = new TextSnapshot(uri, 2, "javascript", jsV2);
        ParseResult resultV2 = facade.getOrComputeParseResult(uri, snapshotV2, null);
        assertNotNull(resultV2);

        assertTrue("New version parse must produce a fresh result or update cache", resultV1 != resultV2);
        assertSame("Cached result must reflect version 2", resultV2, facade.getCachedParseResult(uri));

        facade.didClose(uri);
    }

    @Test
    public void testCancellationPreservesSafety() {
        LanguageServiceFacade facade = LanguageServiceFacade.getInstance();
        String uri = "file:///workspace/src/cancelled_doc.js";
        String js = "function longRunningOperation() { let sum = 0; return sum; }\n";
        TextSnapshot snapshot = new TextSnapshot(uri, 1, "javascript", js);

        CancellationToken token = new CancellationToken();
        token.cancel();

        ParseResult result = facade.getOrComputeParseResult(uri, snapshot, token);
        // Either returns null or handles cancellation cleanly without uncaught exception
        if (result != null) {
            assertNotNull(result.getSyntaxTree(Object.class));
        }

        facade.didClose(uri);
    }

    @Test
    public void testTreeSitterSyntaxParserFallbackScopeIntegrity() {
        TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("javascript");
        try {
            String code = "function processData(input) {\n"
                    + "    const mapped = input.map(x => x.id);\n"
                    + "    let count = mapped.length;\n"
                    + "    return { mapped, count };\n"
                    + "}\n";

            TextSource source = TextSource.from(code);
            ParseResult result = parser.parse(source, null);
            assertNotNull("ParseResult must not be null", result);

            JsSyntaxTree tree = result.getSyntaxTree(JsSyntaxTree.class);
            assertNotNull("SyntaxTree must not be null", tree);
            assertTrue("Tree must contain parsed nodes", tree.nodeCount > 1);

            ScopeTree scopeTree = ScopeTree.build(tree);
            assertNotNull("ScopeTree must construct cleanly", scopeTree);
            assertTrue("ScopeTree must resolve processData", scopeTree.symbols.containsKey("processData"));
            assertTrue("ScopeTree must resolve mapped", scopeTree.symbols.containsKey("mapped"));
            assertTrue("ScopeTree must resolve count", scopeTree.symbols.containsKey("count"));
        } finally {
            parser.close();
        }
    }
}
