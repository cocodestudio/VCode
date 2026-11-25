package com.cocode.vcode.ide.core.language.html;

import org.robolectric.RuntimeEnvironment;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.util.List;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying multi-tag HTML embedded projection and cross-tag scopes:
 * 1. Scope sharing across multiple disjoint <script> tags.
 * 2. Custom property (--*) visibility across multiple disjoint <style> tags.
 * 3. External linked scripts (<script src="...">) exposed to embedded <script> tags.
 * 4. External linked scripts exposed to inline event attributes (onclick="...").
 * 5. HTML element IDs suggested in inline event attributes and script blocks.
 * 6. HTML element ID DOM member chaining (btnSave.classList.*) in embedded <script>.
 * 7. External linked stylesheets (<link rel="stylesheet">) custom properties in embedded <style>.
 */
@RunWith(RobolectricTestRunner.class)
public class HtmlMultiTagEmbeddedScopeTest {

    private HtmlAutoCompleteEngine engine;
    private File mockHtmlFile;
    private File mockAppJsFile;
    private File mockStylesCssFile;

    @Before
    public void setup() {
        engine = new HtmlAutoCompleteEngine(RuntimeEnvironment.getApplication());
        try {
            mockHtmlFile = new File("src/test_project/index.html").getCanonicalFile();
            mockAppJsFile = new File("src/test_project/app.js").getCanonicalFile();
            mockStylesCssFile = new File("src/test_project/styles.css").getCanonicalFile();
        } catch (Exception e) {
            mockHtmlFile = new File("src/test_project/index.html").getAbsoluteFile();
            mockAppJsFile = new File("src/test_project/app.js").getAbsoluteFile();
            mockStylesCssFile = new File("src/test_project/styles.css").getAbsoluteFile();
        }

        engine.setCurrentFile(mockHtmlFile);

        // Register mock external script app.js
        String appJs = "function calculateTotal(price, tax) { return price + tax; }\n" +
                       "const APP_VERSION = '2.1.0';\n";
        ProjectIndex.getInstance().updateDocument(new TextSnapshot(mockAppJsFile.getAbsolutePath(), 1, "javascript", appJs));
        ProjectSymbolIndex.getInstance().invalidateFile(mockAppJsFile.getAbsolutePath());

        // Register mock external stylesheet styles.css
        String stylesCss = ":root {\n" +
                           "  --brand-color: #ff6600;\n" +
                           "  --nav-height: 48px;\n" +
                           "}\n";
        ProjectIndex.getInstance().updateDocument(new TextSnapshot(mockStylesCssFile.getAbsolutePath(), 1, "css", stylesCss));
        ProjectSymbolIndex.getInstance().invalidateFile(mockStylesCssFile.getAbsolutePath());
    }

    private boolean containsLabel(List<CompletionItem> items, String label) {
        if (items == null) return false;
        for (CompletionItem item : items) {
            if (label.equals(item.getLabel())) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void testMultipleScriptTagsScopeSharing() {
        String html = "<!DOCTYPE html>\n" +
                      "<html>\n" +
                      "<head>\n" +
                      "  <script>\n" +
                      "    const serverConfig = { port: 8080, host: 'localhost' };\n" +
                      "  </script>\n" +
                      "</head>\n" +
                      "<body>\n" +
                      "  <script>\n" +
                      "    serverConfig.\n" +
                      "  </script>\n" +
                      "</body>\n" +
                      "</html>";

        int cursor = html.indexOf("serverConfig.") + "serverConfig.".length();
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertTrue("Port property declared in script 1 should be suggested in script 2", containsLabel(items, "port"));
        assertTrue("Host property declared in script 1 should be suggested in script 2", containsLabel(items, "host"));
    }

    @Test
    public void testMultipleStyleTagsCustomPropertySharing() {
        String html = "<!DOCTYPE html>\n" +
                      "<html>\n" +
                      "<head>\n" +
                      "  <style>\n" +
                      "    :root {\n" +
                      "      --theme-color: #3b82f6;\n" +
                      "      --header-height: 60px;\n" +
                      "    }\n" +
                      "  </style>\n" +
                      "  <style>\n" +
                      "    .card {\n" +
                      "      color: var(--\n" +
                      "    }\n" +
                      "  </style>\n" +
                      "</head>\n" +
                      "<body></body>\n" +
                      "</html>";

        int cursor = html.indexOf("var(--") + "var(--".length();
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertTrue("Custom property --theme-color declared in style 1 should be suggested in style 2",
                containsLabel(items, "--theme-color"));
        assertTrue("Custom property --header-height declared in style 1 should be suggested in style 2",
                containsLabel(items, "--header-height"));
    }

    @Test
    public void testExternalScriptInEmbeddedScript() {
        String html = "<!DOCTYPE html>\n" +
                      "<html>\n" +
                      "<head>\n" +
                      "  <script src=\"app.js\"></script>\n" +
                      "</head>\n" +
                      "<body>\n" +
                      "  <script>\n" +
                      "    calc\n" +
                      "  </script>\n" +
                      "</body>\n" +
                      "</html>";

        int cursor = html.indexOf("calc") + "calc".length();
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertTrue("Function calculateTotal from linked app.js should be suggested inside script",
                containsLabel(items, "calculateTotal"));
    }

    @Test
    public void testExternalScriptInOnclick() {
        String html = "<!DOCTYPE html>\n" +
                      "<html>\n" +
                      "<head>\n" +
                      "  <script src=\"app.js\"></script>\n" +
                      "</head>\n" +
                      "<body>\n" +
                      "  <button onclick=\"calc\"></button>\n" +
                      "</body>\n" +
                      "</html>";

        int cursor = html.indexOf("onclick=\"calc") + "onclick=\"calc".length();
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertTrue("Function calculateTotal from linked app.js should be suggested inside onclick",
                containsLabel(items, "calculateTotal"));
    }

    @Test
    public void testHtmlElementIdInOnclick() {
        String html = "<!DOCTYPE html>\n" +
                      "<html>\n" +
                      "<body>\n" +
                      "  <button id=\"btnSave\" onclick=\"btn\"></button>\n" +
                      "</body>\n" +
                      "</html>";

        int cursor = html.indexOf("onclick=\"btn") + "onclick=\"btn".length();
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertTrue("HTML element ID btnSave should be suggested inside onclick",
                containsLabel(items, "btnSave"));
    }

    @Test
    public void testHtmlElementIdChainingInScript() {
        String html = "<!DOCTYPE html>\n" +
                      "<html>\n" +
                      "<body>\n" +
                      "  <button id=\"btnSave\"></button>\n" +
                      "  <script>\n" +
                      "    btnSave.classList.\n" +
                      "  </script>\n" +
                      "</body>\n" +
                      "</html>";

        int cursor = html.indexOf("btnSave.classList.") + "btnSave.classList.".length();
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertTrue("btnSave.classList should offer 'add'", containsLabel(items, "add"));
        assertTrue("btnSave.classList should offer 'remove'", containsLabel(items, "remove"));
        assertTrue("btnSave.classList should offer 'toggle'", containsLabel(items, "toggle"));
    }

    @Test
    public void testExternalStylesheetCustomPropertyInEmbeddedStyle() {
        String html = "<!DOCTYPE html>\n" +
                      "<html>\n" +
                      "<head>\n" +
                      "  <link rel=\"stylesheet\" href=\"styles.css\">\n" +
                      "  <style>\n" +
                      "    .nav {\n" +
                      "      background: var(--\n" +
                      "    }\n" +
                      "  </style>\n" +
                      "</head>\n" +
                      "<body></body>\n" +
                      "</html>";

        int cursor = html.indexOf("var(--") + "var(--".length();
        List<CompletionItem> items = engine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertTrue("Custom property --brand-color from linked styles.css should be suggested in embedded style",
                containsLabel(items, "--brand-color"));
        assertTrue("Custom property --nav-height from linked styles.css should be suggested in embedded style",
                containsLabel(items, "--nav-height"));
    }
}
