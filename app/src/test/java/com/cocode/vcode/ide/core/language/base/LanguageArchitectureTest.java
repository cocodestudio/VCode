package com.cocode.vcode.ide.core.language.base;

import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.css.CssParser;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.json.JsonParser;
import com.cocode.vcode.ide.core.language.md.MdParser;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.middleware.LspMiddleware;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.utils.CodeFormatter;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/**
 * Unit tests verifying modular language architecture:
 * 1. Pluggable LanguagePlugin SPI and LanguageHub
 * 2. Neutral DomNode and DomFile tree representations
 * 3. Unified ServerCapabilities and middleware registration in LanguageHub
 * 4. CodeFormatter delegation through LanguageHub
 */
public class LanguageArchitectureTest {

    @Test
    public void testLanguageHubStandardPlugins() {
        LanguageHub hub = LanguageHub.getInstance();
        assertNotNull(hub);

        // Verify lookup by FileType
        assertNotNull("HTML plugin registered", hub.getPluginForFileType(FileType.HTML));
        assertNotNull("CSS plugin registered", hub.getPluginForFileType(FileType.CSS));
        assertNotNull("JS plugin registered", hub.getPluginForFileType(FileType.JAVASCRIPT));
        assertNotNull("TS plugin registered", hub.getPluginForFileType(FileType.TYPESCRIPT));
        assertNotNull("JSON plugin registered", hub.getPluginForFileType(FileType.JSON));
        assertNotNull("Markdown plugin registered", hub.getPluginForFileType(FileType.MARKDOWN));
        assertFalse("SVG has no LSP server", hub.hasLspServer("svg"));

        // Verify lookup by extension
        assertEquals(FileType.HTML, hub.getPluginForExtension("html").getDescriptor().getFileType());
        assertEquals(FileType.CSS, hub.getPluginForExtension("css").getDescriptor().getFileType());
        assertEquals(FileType.JAVASCRIPT, hub.getPluginForExtension("js").getDescriptor().getFileType());
        assertEquals(FileType.JAVASCRIPT, hub.getPluginForExtension("mjs").getDescriptor().getFileType());
        assertEquals(FileType.TYPESCRIPT, hub.getPluginForExtension("ts").getDescriptor().getFileType());
        assertEquals(FileType.JSON, hub.getPluginForExtension("json").getDescriptor().getFileType());
        assertEquals(FileType.MARKDOWN, hub.getPluginForExtension("md").getDescriptor().getFileType());
        LanguageDescriptor svgDesc = hub.getDescriptorForExtension("svg");
        assertNotNull("SVG language descriptor registered", svgDesc);
        assertEquals("SVG", svgDesc.getDisplayName());

        // Verify lookup by languageId
        assertEquals(FileType.HTML, hub.getPlugin("html").getDescriptor().getFileType());
        assertEquals(FileType.JAVASCRIPT, hub.getPlugin("javascript").getDescriptor().getFileType());
        assertEquals(FileType.TYPESCRIPT, hub.getPlugin("typescript").getDescriptor().getFileType());
        assertEquals(FileType.CSS, hub.getPlugin("css").getDescriptor().getFileType());
        assertEquals(FileType.JSON, hub.getPlugin("json").getDescriptor().getFileType());
        assertEquals(FileType.MARKDOWN, hub.getPlugin("markdown").getDescriptor().getFileType());
    }

    @Test
    public void testHtmlDomNodeParsing() {
        LanguagePlugin htmlPlugin = LanguageHub.getInstance().getPluginForFileType(FileType.HTML);
        assertNotNull(htmlPlugin);

        String html = "<div class=\"container\"><p>Hello World</p></div>";
        DomNode root = htmlPlugin.parseToDom(html);
        assertNotNull(root);
        assertTrue(root instanceof DomFile);
        DomFile domFile = (DomFile) root;
        assertEquals(FileType.HTML, domFile.getFileType());
        assertTrue(domFile.getNodeCount() > 1);

        List<? extends DomNode> children = root.getChildren();
        assertFalse("Root should have children", children.isEmpty());
        DomNode divNode = children.get(0);
        assertEquals("div", divNode.getName());

        int pOffset = html.indexOf("<p>");
        DomNode deepest = root.findDeepestNodeAt(pOffset + 1);
        assertNotNull(deepest);
        assertEquals("p", deepest.getName());
    }

    @Test
    public void testJsDomNodeParsing() {
        LanguagePlugin jsPlugin = LanguageHub.getInstance().getPluginForFileType(FileType.JAVASCRIPT);
        assertNotNull(jsPlugin);

        String js = "function calculateTotal(price, tax) { return price + tax; }";
        DomNode root = jsPlugin.parseToDom(js);
        assertNotNull(root);
        assertTrue(root instanceof DomFile);
        DomFile domFile = (DomFile) root;
        assertEquals(FileType.JAVASCRIPT, domFile.getFileType());

        List<? extends DomNode> children = root.getChildren();
        assertFalse("Root should have children", children.isEmpty());
        DomNode funcNode = children.get(0);
        assertEquals("calculateTotal", funcNode.getName());

        int returnOffset = js.indexOf("return");
        DomNode deepest = root.findDeepestNodeAt(returnOffset);
        assertNotNull(deepest);
    }

    @Test
    public void testCssDomNodeParsing() {
        LanguagePlugin cssPlugin = LanguageHub.getInstance().getPluginForFileType(FileType.CSS);
        assertNotNull(cssPlugin);

        String css = ".card { margin: 16px; color: #333; }";
        DomNode root = cssPlugin.parseToDom(css);
        assertNotNull(root);
        assertTrue(root instanceof DomFile);

        List<? extends DomNode> rules = root.getChildren();
        assertFalse("CSS should have rules", rules.isEmpty());
        DomNode rule = rules.get(0);
        assertNotNull(rule);
    }

    @Test
    public void testJsonDomNodeParsing() {
        LanguagePlugin jsonPlugin = LanguageHub.getInstance().getPluginForFileType(FileType.JSON);
        assertNotNull(jsonPlugin);

        String json = "{\n  \"appName\": \"VCode\",\n  \"version\": 1\n}";
        DomNode root = jsonPlugin.parseToDom(json);
        assertNotNull(root);
        assertTrue(root instanceof DomFile);
    }

    @Test
    public void testLspServerRegistryAndCapabilities() {
        LanguageHub hub = LanguageHub.getInstance();
        assertNotNull(hub);

        assertTrue(hub.hasLspServer("html"));
        assertTrue(hub.hasLspServer("css"));
        assertTrue(hub.hasLspServer("scss"));
        assertTrue(hub.hasLspServer("javascript"));
        assertTrue(hub.hasLspServer("typescript"));
        assertTrue(hub.hasLspServer("json"));
        assertTrue(hub.hasLspServer("markdown"));
        assertFalse(hub.hasLspServer("plaintext"));
        assertFalse(hub.hasLspServer("unsupported"));

        ServerCapabilities jsCaps = hub.getServerCapabilities("javascript");
        assertNotNull(jsCaps);
        assertTrue(jsCaps.hasCompletion());
        assertTrue(jsCaps.hasHover());
        assertTrue(jsCaps.hasDefinition());
        assertTrue(jsCaps.hasReferences());
        assertTrue(jsCaps.hasRename());
        assertTrue(jsCaps.hasFormatting());
        assertTrue(jsCaps.hasSignatureHelp());

        ServerCapabilities jsonCaps = hub.getServerCapabilities("json");
        assertTrue(jsonCaps.hasCompletion());
        assertTrue(jsonCaps.hasFormatting());
        assertTrue(jsonCaps.hasHover());
    }

    @Test
    public void testLspMiddlewareRegistration() {
        LanguageHub hub = LanguageHub.getInstance();
        int initialCount = hub.getMiddlewares().size();

        LspMiddleware testMiddleware = new LspMiddleware() {};
        hub.addMiddleware(testMiddleware);

        assertEquals(initialCount + 1, hub.getMiddlewares().size());
        assertTrue(hub.getMiddlewares().contains(testMiddleware));
        hub.removeMiddleware(testMiddleware);
    }

    @Test
    public void testCodeFormatterDelegation() {
        assertTrue(CodeFormatter.isFormatSupported(FileType.HTML));
        assertTrue(CodeFormatter.isFormatSupported(FileType.CSS));
        assertTrue(CodeFormatter.isFormatSupported(FileType.JAVASCRIPT));
        assertTrue(CodeFormatter.isFormatSupported(FileType.TYPESCRIPT));
        assertTrue(CodeFormatter.isFormatSupported(FileType.JSON));
    }

    @Test
    public void testSyntaxTreeToDomFileAdapters() {
        DomFile htmlDom = HtmlParser.parse("<div><span>Test</span></div>").htmlTree.toDomFile();
        assertNotNull(htmlDom);
        assertEquals(FileType.HTML, htmlDom.getFileType());
        assertTrue(htmlDom.getNodeCount() > 0);

        String js = "function hello() { return 1; }";
        DomFile jsDom = JsParser.parseFull(js, JsLexer.tokenize(js)).toDomFile();
        assertNotNull(jsDom);
        assertEquals(FileType.JAVASCRIPT, jsDom.getFileType());
        assertTrue(jsDom.getNodeCount() > 0);

        String css = ".btn { color: red; }";
        DomFile cssDom = CssParser.parse(com.cocode.vcode.ide.core.language.css.CssLexer.tokenize(css), css).toDomFile();
        assertNotNull(cssDom);
        assertEquals(FileType.CSS, cssDom.getFileType());
        assertTrue(cssDom.getNodeCount() > 0);

        String json = "{\"name\": \"VCode\"}";
        DomFile jsonDom = JsonParser.parse(com.cocode.vcode.ide.core.language.json.JsonLexer.tokenize(json), json).toDomFile();
        assertNotNull(jsonDom);
        assertEquals(FileType.JSON, jsonDom.getFileType());
        assertTrue(jsonDom.getNodeCount() > 0);

        String md = "# Header\nContent";
        DomFile mdDom = MdParser.parseBlocks(com.cocode.vcode.ide.core.language.md.MdLexer.lex(md), md).toDomFile();
        assertNotNull(mdDom);
        assertEquals(FileType.MARKDOWN, mdDom.getFileType());
        assertTrue(mdDom.getNodeCount() > 0);
    }
}
