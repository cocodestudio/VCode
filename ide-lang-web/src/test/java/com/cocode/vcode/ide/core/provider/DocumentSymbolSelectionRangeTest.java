package com.cocode.vcode.ide.core.provider;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SymbolKind;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Test;

import java.util.List;

/**
 * Pure-JVM tests verifying {@code range} and {@code selectionRange} invariants across
 * all 5 {@link DocumentSymbolProvider} implementations in {@code :ide-lang-web}.
 */
public class DocumentSymbolSelectionRangeTest {

    private static void assertValidSymbolTree(TextSnapshot snapshot, List<DocumentSymbol> symbols) {
        assertNotNull("Symbol list must not be null", symbols);
        for (DocumentSymbol sym : symbols) {
            assertNotNull("DocumentSymbol must not be null", sym);
            assertNotNull("Symbol name must not be null", sym.name);
            assertFalse("Symbol name must not be empty", sym.name.trim().isEmpty());
            assertNotNull("range must not be null for " + sym.name, sym.range);
            assertNotNull("selectionRange must not be null for " + sym.name, sym.selectionRange);

            int rangeStart = snapshot.toOffset(sym.range.start);
            int rangeEnd = snapshot.toOffset(sym.range.end);
            int selStart = snapshot.toOffset(sym.selectionRange.start);
            int selEnd = snapshot.toOffset(sym.selectionRange.end);

            assertTrue("range.start <= selectionRange.start for " + sym.name, rangeStart <= selStart);
            assertTrue("selectionRange.start <= selectionRange.end for " + sym.name, selStart <= selEnd);
            assertTrue("selectionRange.end <= range.end for " + sym.name, selEnd <= rangeEnd);

            if (sym.children != null && !sym.children.isEmpty()) {
                assertValidSymbolTree(snapshot, sym.children);
            }
        }
    }

    private static DocumentSymbol findSymbolByName(List<DocumentSymbol> symbols, String name) {
        for (DocumentSymbol sym : symbols) {
            if (name.equals(sym.name)) {
                return sym;
            }
            if (sym.children != null) {
                DocumentSymbol nested = findSymbolByName(sym.children, name);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static String sliceRange(TextSnapshot snapshot, LspRange range) {
        int start = snapshot.toOffset(range.start);
        int end = snapshot.toOffset(range.end);
        return snapshot.getText().substring(start, end);
    }

    @Test
    public void testJsNestedClassMethodAndCommentedExportFunctionSelectionRange() {
        String code = "// Leading documentation comment\n"
                + "export async function fetchUsers() {\n"
                + "  const helper = () => 42;\n"
                + "  return helper();\n"
                + "}\n\n"
                + "class UserService {\n"
                + "  loadProfile() {\n"
                + "    function innerCheck() {\n"
                + "      return true;\n"
                + "    }\n"
                + "    return innerCheck();\n"
                + "  }\n"
                + "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/users.js", 1, "javascript", code);
        JsDocumentSymbolProvider provider = new JsDocumentSymbolProvider();
        List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, null);

        assertValidSymbolTree(snapshot, symbols);
        assertFalse("Expected JS symbols", symbols.isEmpty());

        DocumentSymbol fetchUsers = findSymbolByName(symbols, "fetchUsers");
        assertNotNull("fetchUsers should be extracted", fetchUsers);
        assertEquals("fetchUsers", sliceRange(snapshot, fetchUsers.selectionRange));

        DocumentSymbol userService = findSymbolByName(symbols, "UserService");
        assertNotNull("UserService class should be extracted", userService);
        assertEquals(SymbolKind.CLASS, userService.kind);
        assertEquals("UserService", sliceRange(snapshot, userService.selectionRange));

        DocumentSymbol loadProfile = findSymbolByName(userService.children, "loadProfile");
        assertNotNull("loadProfile method should be nested under UserService", loadProfile);
        assertEquals("loadProfile", sliceRange(snapshot, loadProfile.selectionRange));
    }

    @Test
    public void testJsArrowFunctionAndMalformedInputHandledGracefully() {
        String code = "const buildApp = (cfg) => { return cfg; };\nlet count = 0;\n";
        TextSnapshot snapshot = new TextSnapshot("file:///src/app.js", 1, "javascript", code);
        JsDocumentSymbolProvider provider = new JsDocumentSymbolProvider();
        List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, null);

        assertValidSymbolTree(snapshot, symbols);
        DocumentSymbol buildApp = findSymbolByName(symbols, "buildApp");
        assertNotNull(buildApp);
        assertEquals("buildApp", sliceRange(snapshot, buildApp.selectionRange));

        TextSnapshot empty = new TextSnapshot("file:///src/empty.js", 1, "javascript", "");
        assertTrue(provider.provideDocumentSymbols(empty, null).isEmpty());

        TextSnapshot malformed = new TextSnapshot("file:///src/broken.js", 1, "javascript", "function broken( { const x = ;");
        List<DocumentSymbol> brokenSymbols = provider.provideDocumentSymbols(malformed, null);
        assertValidSymbolTree(malformed, brokenSymbols);
    }

    @Test
    public void testHtmlNestedElementsDetailAndVoidTags() {
        String html = "<section>\n"
                + "  <div id=\"main\" class=\"hero primary\">\n"
                + "    <img src=\"logo.png\" />\n"
                + "    <input type=\"text\">\n"
                + "    <button>Click</button>\n"
                + "  </div>\n"
                + "</section>\n";

        TextSnapshot snapshot = new TextSnapshot("file:///index.html", 1, "html", html);
        HtmlDocumentSymbolProvider provider = new HtmlDocumentSymbolProvider();
        List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, null);

        assertValidSymbolTree(snapshot, symbols);
        assertFalse(symbols.isEmpty());

        DocumentSymbol section = findSymbolByName(symbols, "section");
        assertNotNull(section);
        assertEquals("section", sliceRange(snapshot, section.selectionRange));

        DocumentSymbol div = findSymbolByName(section.children, "div");
        assertNotNull(div);
        assertEquals("#main", div.detail);
        assertEquals("div", sliceRange(snapshot, div.selectionRange));

        DocumentSymbol button = findSymbolByName(div.children, "button");
        assertNotNull(button);
        assertEquals("button", sliceRange(snapshot, button.selectionRange));

        TextSnapshot malformed = new TextSnapshot("file:///broken.html", 1, "html", "<div><span>unclosed");
        assertValidSymbolTree(malformed, provider.provideDocumentSymbols(malformed, null));
    }

    @Test
    public void testCssSelectorsAndMediaAtRules() {
        String css = ".card {\n"
                + "  padding: 12px;\n"
                + "}\n"
                + "#header {\n"
                + "  color: red;\n"
                + "}\n"
                + "@media (max-width: 600px) {\n"
                + "  .card {\n"
                + "    padding: 8px;\n"
                + "  }\n"
                + "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///styles.css", 1, "css", css);
        CssDocumentSymbolProvider provider = new CssDocumentSymbolProvider();
        List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, null);

        assertValidSymbolTree(snapshot, symbols);
        assertFalse(symbols.isEmpty());

        DocumentSymbol card = findSymbolByName(symbols, ".card");
        assertNotNull(".card selector should be extracted", card);
        assertEquals(".card", sliceRange(snapshot, card.selectionRange));

        DocumentSymbol header = findSymbolByName(symbols, "#header");
        assertNotNull("#header selector should be extracted", header);
        assertEquals("#header", sliceRange(snapshot, header.selectionRange));
    }

    @Test
    public void testJsonNestedObjectsAndKeys() {
        String json = "{\n"
                + "  \"compilerOptions\": {\n"
                + "    \"paths\": [\"@/*\"]\n"
                + "  }\n"
                + "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///tsconfig.json", 1, "json", json);
        JsonDocumentSymbolProvider provider = new JsonDocumentSymbolProvider();
        List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, null);

        assertValidSymbolTree(snapshot, symbols);
        DocumentSymbol compilerOptions = findSymbolByName(symbols, "compilerOptions");
        assertNotNull(compilerOptions);
        assertEquals("compilerOptions", sliceRange(snapshot, compilerOptions.selectionRange));

        DocumentSymbol paths = findSymbolByName(symbols, "paths");
        assertNotNull(paths);
        assertEquals("paths", sliceRange(snapshot, paths.selectionRange));
    }

    @Test
    public void testMarkdownHeadingsAndSelectionRange() {
        String md = "# Title\n\n"
                + "## Section\n\n"
                + "### Sub\n\n"
                + "## Next Section\n";

        TextSnapshot snapshot = new TextSnapshot("file:///README.md", 1, "markdown", md);
        MarkdownDocumentSymbolProvider provider = new MarkdownDocumentSymbolProvider();
        List<DocumentSymbol> symbols = provider.provideDocumentSymbols(snapshot, null);

        assertValidSymbolTree(snapshot, symbols);
        assertEquals(4, symbols.size());
        assertEquals("Title", symbols.get(0).name);
        assertEquals("Title", sliceRange(snapshot, symbols.get(0).selectionRange));
        assertEquals("Section", symbols.get(1).name);
        assertEquals("Section", sliceRange(snapshot, symbols.get(1).selectionRange));
        assertEquals("Sub", symbols.get(2).name);
        assertEquals("Next Section", symbols.get(3).name);
    }
}
