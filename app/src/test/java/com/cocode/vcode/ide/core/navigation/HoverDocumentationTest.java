package com.cocode.vcode.ide.core.navigation;

import com.cocode.vcode.ide.core.hover.CssHoverProvider;
import com.cocode.vcode.ide.core.hover.HtmlHoverProvider;
import com.cocode.vcode.ide.core.hover.JsonHoverProvider;
import com.cocode.vcode.ide.core.lsp.HoverInfo;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying rich hover documentation providers for HTML, CSS, and JSON documents.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class HoverDocumentationTest {

    private HtmlHoverProvider htmlHoverProvider;
    private CssHoverProvider cssHoverProvider;
    private JsonHoverProvider jsonHoverProvider;

    @Before
    public void setUp() {
        htmlHoverProvider = new HtmlHoverProvider();
        cssHoverProvider = new CssHoverProvider();
        jsonHoverProvider = new JsonHoverProvider();
        DocumentStore.getInstance().clear();
    }

    @Test
    public void testHtmlElementHover_returnsMarkdownDocumentation() {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<body>\n" +
                "  <button type=\"button\">Click Me</button>\n" +
                "</body>\n" +
                "</html>";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/test.html", 1, "html", html);
        int buttonOffset = html.indexOf("button");
        com.cocode.vcode.ide.core.lsp.model.LspPosition pos = snapshot.toPosition(buttonOffset + 2);

        HoverInfo hover = htmlHoverProvider.provideHover(snapshot, pos, null);

        assertNotNull("HTML button hover info must not be null", hover);
        assertNotNull(hover.getMarkdownContent());
        assertTrue("Markdown must contain HTML button documentation",
                hover.getMarkdownContent().contains("<button>") || hover.getMarkdownContent().contains("button"));
        assertTrue("Markdown must include MDN link or description",
                hover.getMarkdownContent().contains("MDN") || hover.getMarkdownContent().contains("clickable button"));
    }

    @Test
    public void testHtmlAttributeHover_returnsAttributeDocumentation() {
        String html = "<form action=\"/submit\" method=\"POST\">\n" +
                "  <input type=\"text\" name=\"user\" required>\n" +
                "</form>";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/form.html", 1, "html", html);
        int requiredOffset = html.indexOf("required");
        com.cocode.vcode.ide.core.lsp.model.LspPosition pos = snapshot.toPosition(requiredOffset + 2);

        HoverInfo hover = htmlHoverProvider.provideHover(snapshot, pos, null);

        assertNotNull("HTML attribute hover info must not be null", hover);
        assertNotNull(hover.getMarkdownContent());
        assertTrue("Markdown must describe required attribute",
                hover.getMarkdownContent().toLowerCase().contains("required"));
    }

    @Test
    public void testCssPropertyHover_returnsMdnDocumentation() {
        String css = ".container {\n" +
                "  display: flex;\n" +
                "  justify-content: center;\n" +
                "}";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/style.css", 1, "css", css);
        int flexOffset = css.indexOf("display");
        com.cocode.vcode.ide.core.lsp.model.LspPosition pos = snapshot.toPosition(flexOffset + 2);

        HoverInfo hover = cssHoverProvider.provideHover(snapshot, pos, null);

        assertNotNull("CSS display hover info must not be null", hover);
        assertNotNull(hover.getMarkdownContent());
        assertTrue("Markdown must describe display property",
                hover.getMarkdownContent().contains("display"));
        assertTrue("Markdown must link to MDN reference",
                hover.getMarkdownContent().contains("MDN") || hover.getMarkdownContent().contains("developer.mozilla.org"));
    }

    @Test
    public void testCssCustomPropertyHover_showsDeclaredValue() {
        String css = ":root {\n" +
                "  --primary-color: #3b82f6;\n" +
                "}\n" +
                ".btn {\n" +
                "  background-color: var(--primary-color);\n" +
                "}";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/vars.css", 1, "css", css);
        int varOffset = css.lastIndexOf("--primary-color");
        com.cocode.vcode.ide.core.lsp.model.LspPosition pos = snapshot.toPosition(varOffset + 4);

        HoverInfo hover = cssHoverProvider.provideHover(snapshot, pos, null);

        assertNotNull("CSS custom property hover must not be null", hover);
        assertNotNull(hover.getMarkdownContent());
        assertTrue("Hover must display the custom property name",
                hover.getMarkdownContent().contains("--primary-color"));
        assertTrue("Hover must show value #3b82f6",
                hover.getMarkdownContent().contains("#3b82f6"));
    }

    @Test
    public void testPackageJsonHover_returnsSchemaDescription() {
        String json = "{\n" +
                "  \"name\": \"vcode-extension\",\n" +
                "  \"dependencies\": {\n" +
                "    \"react\": \"^18.2.0\"\n" +
                "  }\n" +
                "}";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/package.json", 1, "json", json);
        int depOffset = json.indexOf("\"dependencies\"");
        com.cocode.vcode.ide.core.lsp.model.LspPosition pos = snapshot.toPosition(depOffset + 2);

        HoverInfo hover = jsonHoverProvider.provideHover(snapshot, pos, null);

        assertNotNull("package.json hover must not be null", hover);
        assertNotNull(hover.getMarkdownContent());
        assertTrue("Markdown must document dependencies field",
                hover.getMarkdownContent().toLowerCase().contains("dependencies") ||
                        hover.getMarkdownContent().toLowerCase().contains("packages"));
    }

    @Test
    public void testTsConfigJsonHover_returnsCompilerOptionsDescription() {
        String json = "{\n" +
                "  \"compilerOptions\": {\n" +
                "    \"target\": \"ES2022\"\n" +
                "  }\n" +
                "}";

        TextSnapshot snapshot = new TextSnapshot("file:///workspace/tsconfig.json", 1, "json", json);
        int targetOffset = json.indexOf("\"target\"");
        com.cocode.vcode.ide.core.lsp.model.LspPosition pos = snapshot.toPosition(targetOffset + 2);

        HoverInfo hover = jsonHoverProvider.provideHover(snapshot, pos, null);

        assertNotNull("tsconfig.json target hover must not be null", hover);
        assertNotNull(hover.getMarkdownContent());
        assertTrue("Markdown must document target option",
                hover.getMarkdownContent().toLowerCase().contains("target") ||
                        hover.getMarkdownContent().toLowerCase().contains("ecmascript"));
    }
}
