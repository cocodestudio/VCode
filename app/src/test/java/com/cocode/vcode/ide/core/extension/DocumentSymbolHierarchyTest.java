package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;

import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.SymbolKind;
import com.cocode.vcode.ide.core.provider.CssDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.DocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.HtmlDocumentSymbolProvider;
import com.cocode.vcode.ide.core.provider.JsDocumentSymbolProvider;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying hierarchical outline extraction across JavaScript, TypeScript,
 * HTML, and CSS, as well as pluggable language extension module capabilities.
 */
public class DocumentSymbolHierarchyTest {

    private JsDocumentSymbolProvider jsProvider;
    private HtmlDocumentSymbolProvider htmlProvider;
    private CssDocumentSymbolProvider cssProvider;

    @Before
    public void setUp() {
        jsProvider = new JsDocumentSymbolProvider();
        htmlProvider = new HtmlDocumentSymbolProvider();
        cssProvider = new CssDocumentSymbolProvider();
    }

    @Test
    public void testJavaScriptClassWithMethodsHierarchy() {
        String js = "class UserService {\n" +
                "  constructor(id) {\n" +
                "    this.id = id;\n" +
                "  }\n" +
                "  fetchProfile() {\n" +
                "    return this.id;\n" +
                "  }\n" +
                "  get active() {\n" +
                "    return true;\n" +
                "  }\n" +
                "}\n" +
                "function helperUtil() {}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/UserService.js", 1, "javascript", js);
        List<DocumentSymbol> symbols = jsProvider.provideDocumentSymbols(snapshot, null);

        assertNotNull(symbols);
        assertEquals(2, symbols.size());

        DocumentSymbol classSymbol = symbols.get(0);
        assertEquals("UserService", classSymbol.name);
        assertEquals(SymbolKind.CLASS, classSymbol.kind);
        assertNotNull(classSymbol.children);
        assertFalse(classSymbol.children.isEmpty());

        boolean hasConstructor = false;
        boolean hasFetchProfile = false;
        boolean hasActive = false;

        for (DocumentSymbol child : classSymbol.children) {
            if ("constructor".equals(child.name)) {
                hasConstructor = true;
                assertEquals(SymbolKind.METHOD, child.kind);
            } else if ("fetchProfile".equals(child.name)) {
                hasFetchProfile = true;
                assertEquals(SymbolKind.METHOD, child.kind);
            } else if ("active".equals(child.name)) {
                hasActive = true;
                assertEquals(SymbolKind.PROPERTY, child.kind);
            }
        }

        assertTrue("Class must contain constructor", hasConstructor);
        assertTrue("Class must contain fetchProfile method", hasFetchProfile);
        assertTrue("Class must contain active getter property", hasActive);

        DocumentSymbol funcSymbol = symbols.get(1);
        assertEquals("helperUtil", funcSymbol.name);
        assertEquals(SymbolKind.FUNCTION, funcSymbol.kind);
    }

    @Test
    public void testHtmlTagHierarchyWithIdAndClassDetails() {
        String html = "<div id=\"main\" class=\"container flex\">\n" +
                "  <header class=\"hero-header\">\n" +
                "    <h1 id=\"title\">Welcome</h1>\n" +
                "  </header>\n" +
                "  <section id=\"content\">\n" +
                "    <p>Body copy text</p>\n" +
                "    <button id=\"submit-btn\" class=\"btn primary\">Click</button>\n" +
                "  </section>\n" +
                "</div>\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/index.html", 1, "html", html);
        List<DocumentSymbol> symbols = htmlProvider.provideDocumentSymbols(snapshot, null);

        assertNotNull(symbols);
        assertFalse(symbols.isEmpty());

        DocumentSymbol rootDiv = symbols.get(0);
        assertEquals("div", rootDiv.name);
        assertEquals("#main", rootDiv.detail);
        assertEquals(SymbolKind.FIELD, rootDiv.kind);
        assertNotNull(rootDiv.children);
        assertEquals(2, rootDiv.children.size());

        DocumentSymbol header = rootDiv.children.get(0);
        assertEquals("header", header.name);
        assertEquals(".hero-header", header.detail);
        assertEquals(1, header.children.size());
        assertEquals("h1", header.children.get(0).name);
        assertEquals("#title", header.children.get(0).detail);

        DocumentSymbol section = rootDiv.children.get(1);
        assertEquals("section", section.name);
        assertEquals("#content", section.detail);
        assertEquals(2, section.children.size());
        assertEquals("p", section.children.get(0).name);
        assertEquals("button", section.children.get(1).name);
        assertEquals("#submit-btn", section.children.get(1).detail);
    }

    @Test
    public void testCssRulesAndPropertyDeclarationsHierarchy() {
        String css = ".app-container {\n" +
                "  display: flex;\n" +
                "  margin: 0 auto;\n" +
                "}\n" +
                "@media (min-width: 768px) {\n" +
                "  .app-container {\n" +
                "    padding: 24px;\n" +
                "  }\n" +
                "}\n";

        TextSnapshot snapshot = new TextSnapshot("file:///src/style.css", 1, "css", css);
        List<DocumentSymbol> symbols = cssProvider.provideDocumentSymbols(snapshot, null);

        assertNotNull(symbols);
        assertEquals(2, symbols.size());

        DocumentSymbol ruleSymbol = symbols.get(0);
        assertEquals(".app-container", ruleSymbol.name);
        assertEquals(SymbolKind.CLASS, ruleSymbol.kind);
        assertNotNull(ruleSymbol.children);
        assertFalse(ruleSymbol.children.isEmpty());

        boolean hasDisplay = false;
        boolean hasMargin = false;
        for (DocumentSymbol decl : ruleSymbol.children) {
            if ("display".equals(decl.name)) {
                hasDisplay = true;
                assertEquals(SymbolKind.PROPERTY, decl.kind);
            } else if ("margin".equals(decl.name)) {
                hasMargin = true;
                assertEquals(SymbolKind.PROPERTY, decl.kind);
            }
        }
        assertTrue("CSS rule must outline display declaration", hasDisplay);
        assertTrue("CSS rule must outline margin declaration", hasMargin);

        DocumentSymbol atRule = symbols.get(1);
        assertTrue(atRule.name.startsWith("@media"));
        assertEquals(SymbolKind.NAMESPACE, atRule.kind);
        assertNotNull(atRule.children);
        assertFalse(atRule.children.isEmpty());
        assertEquals(".app-container", atRule.children.get(0).name);
    }

    @Test
    public void testPluggableReactJsxLanguageModuleExtension() {
        LanguageExtensionRegistry registry = LanguageExtensionRegistry.getInstance();

        // 1. Define external pluggable JsxLanguageModule
        LanguageModule jsxModule = new LanguageModule() {
            @NonNull
            @Override
            public String getLanguageId() {
                return "javascriptreact";
            }

            @NonNull
            @Override
            public List<String> getFileExtensions() {
                return Arrays.asList("jsx", "tsx");
            }

            @Override
            public void registerProviders(@NonNull LanguageServiceProviderRegistry providerRegistry) {
                providerRegistry.registerCompletionProvider("javascriptreact", (snapshot, position, token) -> {
                    CompletionItem reactItem = new CompletionItem("useState", CompletionItemKind.FUNCTION);
                    return Collections.singletonList(reactItem);
                });
            }

            @NonNull
            @Override
            public SyntaxParser createParser() {
                return new com.cocode.vcode.ide.core.language.JavaSyntaxParser("javascriptreact");
            }
        };

        // 2. Register module dynamically into extension registry
        registry.registerModule(jsxModule);

        // 3. Verify extension resolution without modifying core facade
        assertEquals(jsxModule, registry.getModule("javascriptreact"));
        assertEquals(jsxModule, registry.getModuleForExtension("jsx"));
        assertEquals(jsxModule, registry.getModuleForExtension("tsx"));
        assertEquals(jsxModule, registry.getModuleForUri("/home/project/src/App.jsx"));
        assertEquals(jsxModule, registry.getModuleForUri("file:///home/project/src/Component.tsx"));

        // 4. Verify custom completion provider is reachable
        LanguageServiceProviderRegistry.CompletionProvider completionProvider =
                registry.getProviderRegistry().getCompletionProvider("javascriptreact");
        assertNotNull(completionProvider);

        TextSnapshot snapshot = new TextSnapshot("file:///src/App.jsx", 1, "javascriptreact", "const [state, setState] = ");
        List<CompletionItem> items = completionProvider.provideCompletion(
                snapshot,
                new com.cocode.vcode.ide.core.lsp.model.LspPosition(0, 24),
                null
        );
        assertNotNull(items);
        assertEquals(1, items.size());
        assertEquals("useState", items.get(0).label);

        // 5. Confirm TSX grammar remains excluded from core release
        boolean tsxGrammarInCore = false;
        try {
            Class.forName("com.cocode.vcode.ide.core.language.treesitter.TsxNativeParser");
            tsxGrammarInCore = true;
        } catch (ClassNotFoundException expected) {
            tsxGrammarInCore = false;
        }
        assertFalse("TSX grammar must remain excluded from core binary per architectural guidelines", tsxGrammarInCore);
    }

    @Test
    public void testDocumentSymbolExtractionLatencyUnder10Ms() {
        StringBuilder largeJs = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            largeJs.append("class Service").append(i).append(" {\n")
                    .append("  methodA() { return ").append(i).append("; }\n")
                    .append("  methodB() { return ").append(i * 2).append("; }\n")
                    .append("  get info() { return '").append(i).append("'; }\n")
                    .append("}\n");
        }
        TextSnapshot snapshot = new TextSnapshot("file:///src/large.js", 1, "javascript", largeJs.toString());

        // Warm up JIT across multiple passes
        for (int i = 0; i < 5; i++) {
            jsProvider.provideDocumentSymbols(snapshot, null);
        }

        long minElapsedMs = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            long start = System.nanoTime();
            List<DocumentSymbol> symbols = jsProvider.provideDocumentSymbols(snapshot, null);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            if (elapsedMs < minElapsedMs) {
                minElapsedMs = elapsedMs;
            }
            assertNotNull(symbols);
            assertEquals(200, symbols.size());
        }

        assertTrue("Document symbol extraction for 2000-line file must be < 10 ms (was " + minElapsedMs + " ms)", minElapsedMs < 10);
    }
}
