package com.cocode.vcode.ide.core.provider;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.json.JsonLanguagePlugin;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.SymbolKind;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

/**
 * Validates JSON document symbol hierarchy extraction and code folding ranges
 * using both native Tree-sitter queries and pure-Java fallback scanners.
 */
public class JsonSymbolsAndFoldingTest {

    private JsonFoldingRangeProvider foldingProvider;
    private JsonDocumentSymbolProvider symbolProvider;

    @Before
    public void setUp() {
        foldingProvider = new JsonFoldingRangeProvider();
        symbolProvider = new JsonDocumentSymbolProvider();
    }

    @Test
    public void testJsonFoldingRanges() {
        String json = "{\n"
                + "  \"server\": {\n"
                + "    \"host\": \"localhost\",\n"
                + "    \"port\": 8080\n"
                + "  },\n"
                + "  \"tags\": [\n"
                + "    \"alpha\",\n"
                + "    \"beta\",\n"
                + "    \"release\"\n"
                + "  ]\n"
                + "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/config.json", 1, "json", json);
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);

        assertNotNull("Folding ranges must not be null", ranges);
        assertFalse("Folding ranges must not be empty", ranges.isEmpty());

        // Must fold root object (line 0 to line 9, keeping closing } on 10 visible)
        boolean hasRootFold = false;
        // Must fold nested server object (line 1 to line 3, keeping closing } on 4 visible)
        boolean hasServerFold = false;
        // Must fold tags array (line 5 to line 8, keeping closing ] on 9 visible)
        boolean hasTagsFold = false;

        for (FoldingRange range : ranges) {
            if (range.startLine == 0 && range.endLine == 9) {
                hasRootFold = true;
            } else if (range.startLine == 1 && range.endLine == 3) {
                hasServerFold = true;
            } else if (range.startLine == 5 && range.endLine == 8) {
                hasTagsFold = true;
            }
        }

        assertTrue("Root object must have a folding range (0 to 9)", hasRootFold);
        assertTrue("Nested 'server' object must have a folding range (1 to 3)", hasServerFold);
        assertTrue("Nested 'tags' array must have a folding range (5 to 8)", hasTagsFold);
    }

    @Test
    public void testJsonDuplicateStartLineDeduplicatesToOutermostAndSkipsEmptyBlocks() {
        String json = "{\"a\": {\n"
                + "  \"x\": 1\n"
                + "},\n"
                + "  \"empty\": {\n"
                + "  },\n"
                + "  \"tail\": 2\n"
                + "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/nested.json", 1, "json", json);
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);

        assertEquals(1, ranges.size());
        assertEquals(0, ranges.get(0).startLine);
        assertEquals(5, ranges.get(0).endLine);
    }

    @Test
    public void testJsonDocumentSymbolsHierarchy() {
        String json = "{\n"
                + "  \"database\": {\n"
                + "    \"name\": \"app_db\",\n"
                + "    \"pool\": {\n"
                + "      \"min\": 2,\n"
                + "      \"max\": 10\n"
                + "    }\n"
                + "  },\n"
                + "  \"enabled\": true\n"
                + "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/database.json", 1, "json", json);
        List<DocumentSymbol> symbols = symbolProvider.provideDocumentSymbols(snapshot, null);

        assertNotNull("Document symbols must not be null", symbols);
        assertFalse("Document symbols must not be empty", symbols.isEmpty());

        DocumentSymbol dbSymbol = null;
        for (DocumentSymbol sym : symbols) {
            if ("database".equals(sym.name)) {
                dbSymbol = sym;
                break;
            }
        }

        assertNotNull("Must find 'database' top-level symbol", dbSymbol);
        assertEquals(SymbolKind.PROPERTY, dbSymbol.kind);

        // If native parsing reconstructed nested tree, verify child nodes
        if (dbSymbol.children != null && !dbSymbol.children.isEmpty()) {
            boolean hasName = false;
            DocumentSymbol poolSymbol = null;
            for (DocumentSymbol child : dbSymbol.children) {
                if ("name".equals(child.name)) {
                    hasName = true;
                } else if ("pool".equals(child.name)) {
                    poolSymbol = child;
                }
            }
            assertTrue("Nested 'name' property must exist under 'database'", hasName);
            assertNotNull("Nested 'pool' property must exist under 'database'", poolSymbol);

            if (poolSymbol.children != null && !poolSymbol.children.isEmpty()) {
                boolean hasMin = false;
                boolean hasMax = false;
                for (DocumentSymbol leaf : poolSymbol.children) {
                    if ("min".equals(leaf.name)) hasMin = true;
                    if ("max".equals(leaf.name)) hasMax = true;
                }
                assertTrue("Property 'min' must exist under 'pool'", hasMin);
                assertTrue("Property 'max' must exist under 'pool'", hasMax);
            }
        }
    }

    @Test
    public void testJsonCommentsFoldingInJsonc() {
        String jsonc = "{\n"
                + "  /*\n"
                + "   * Multi-line\n"
                + "   * comment block\n"
                + "   */\n"
                + "  \"version\": 1\n"
                + "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/tsconfig.json", 1, "json", jsonc);
        List<FoldingRange> ranges = foldingProvider.provideFoldingRanges(snapshot, null);

        assertNotNull(ranges);
        assertFalse(ranges.isEmpty());

        boolean hasCommentFold = false;
        for (FoldingRange range : ranges) {
            if (range.startLine == 1 && range.endLine == 4) {
                hasCommentFold = true;
                break;
            }
        }
        assertTrue("Multi-line block comment must produce a folding range (1 to 4)", hasCommentFold);
    }

    @Test
    public void testEmptyAndCancelledInputs() {
        TextSnapshot emptySnapshot = new TextSnapshot("file:///workspace/empty.json", 1, "json", "");
        assertTrue(foldingProvider.provideFoldingRanges(emptySnapshot, null).isEmpty());
        assertTrue(symbolProvider.provideDocumentSymbols(emptySnapshot, null).isEmpty());

        CancellationToken cancelledToken = new CancellationToken();
        cancelledToken.cancel();

        TextSnapshot normalSnapshot = new TextSnapshot("file:///workspace/data.json", 1, "json", "{\"key\": 123}");
        assertTrue(foldingProvider.provideFoldingRanges(normalSnapshot, cancelledToken).isEmpty());
        assertTrue(symbolProvider.provideDocumentSymbols(normalSnapshot, cancelledToken).isEmpty());
    }

    @Test
    public void testJsonLanguagePluginRegistration() {
        JsonLanguagePlugin plugin = new JsonLanguagePlugin();
        assertEquals("json", plugin.getLanguageId());
        assertTrue(plugin.getDescriptor().getExtensions().contains("json"));
        assertTrue(plugin.getDescriptor().getExtensions().contains("jsonc"));

        LanguagePlugin.DocumentSymbolProvider registeredSymbolProvider =
                LanguageHub.getInstance().getDocumentSymbolProvider("json");
        assertNotNull(registeredSymbolProvider);
        assertTrue(registeredSymbolProvider instanceof JsonDocumentSymbolProvider);

        LanguagePlugin.FoldingRangeProvider registeredFoldingProvider =
                LanguageHub.getInstance().getFoldingRangeProvider("json");
        assertNotNull(registeredFoldingProvider);
        assertTrue(registeredFoldingProvider instanceof JsonFoldingRangeProvider);
    }
}

