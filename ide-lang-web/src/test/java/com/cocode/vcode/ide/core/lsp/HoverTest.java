package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.lsp.servers.CssLspServer;
import com.cocode.vcode.ide.core.lsp.servers.HtmlLspServer;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.lsp.servers.JsonLspServer;
import com.cocode.vcode.ide.core.lsp.servers.MarkdownLspServer;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.service.TextSnapshot;

public class HoverTest {

    @Test
    public void testHtmlTagHover() {
        HtmlLspServer server = new HtmlLspServer();
        String text = "<div class=\"main\">Hello</div>";
        TextSnapshot doc = new TextSnapshot("/index.html", 1, "html", text);
        LspPosition pos = new LspPosition(0, 2); // on "div"

        Hover info = server.hover(doc, pos);
        assertNotNull(info);
        assertTrue(info.getMarkdownContent().contains("### `<div>`"));
        assertTrue(info.getMarkdownContent().contains("no special meaning") || info.getMarkdownContent().contains("represents its children"));
        assertTrue(info.getMarkdownContent().contains("developer.mozilla.org"));
    }

    @Test
    public void testHtmlAttributeHover() {
        HtmlLspServer server = new HtmlLspServer();
        String text = "<input type=\"checkbox\" id=\"agree\" class=\"form-check\">";
        TextSnapshot doc = new TextSnapshot("/index.html", 1, "html", text);

        // Hover on "type" attribute name (col 7)
        LspPosition posType = new LspPosition(0, 8);
        Hover infoType = server.hover(doc, posType);
        assertNotNull(infoType);
        assertTrue(infoType.getMarkdownContent().contains("### `type`"));
        assertTrue(infoType.getMarkdownContent().contains("input control behavior"));

        // Hover on "id" global attribute (col 24)
        LspPosition posId = new LspPosition(0, 24);
        Hover infoId = server.hover(doc, posId);
        assertNotNull(infoId);
        assertTrue(infoId.getMarkdownContent().contains("### `id`"));
        assertTrue(infoId.getMarkdownContent().contains("unique"));
        assertTrue(infoId.getMarkdownContent().contains("identifier"));
    }

    @Test
    public void testHtmlAttributeValueHover() {
        HtmlLspServer server = new HtmlLspServer();
        String text = "<input type=\"checkbox\">";
        TextSnapshot doc = new TextSnapshot("/index.html", 1, "html", text);

        // Hover inside "checkbox" (col 15)
        LspPosition posVal = new LspPosition(0, 15);
        Hover infoVal = server.hover(doc, posVal);
        assertNotNull(infoVal);
        assertTrue(infoVal.getMarkdownContent().contains("checkbox"));
        assertTrue(infoVal.getMarkdownContent().contains("check box"));
    }

    @Test
    public void testHtmlAriaAndEventHover() {
        HtmlLspServer server = new HtmlLspServer();
        String text = "<button onclick=\"handleClick()\" aria-label=\"Submit form\">Click</button>";
        TextSnapshot doc = new TextSnapshot("/index.html", 1, "html", text);

        // Hover on onclick
        LspPosition posEvt = new LspPosition(0, 10);
        Hover infoEvt = server.hover(doc, posEvt);
        assertNotNull(infoEvt);
        assertTrue(infoEvt.getMarkdownContent().contains("### `onclick`"));

        // Hover on aria-label
        LspPosition posAria = new LspPosition(0, 35);
        Hover infoAria = server.hover(doc, posAria);
        assertNotNull(infoAria);
        assertTrue(infoAria.getMarkdownContent().contains("### `aria-label`"));
        assertTrue(infoAria.getMarkdownContent().contains("labels the current element"));
    }

    @Test
    public void testCssPropertyHover() {
        CssLspServer server = new CssLspServer();
        String text = "body { display: flex; color: red; }";
        TextSnapshot doc = new TextSnapshot("/style.css", 1, "css", text);

        // Hover on display
        LspPosition posDisp = new LspPosition(0, 9);
        Hover infoDisp = server.hover(doc, posDisp);
        assertNotNull(infoDisp);
        assertTrue(infoDisp.getMarkdownContent().contains("### `display`"));
        assertTrue(infoDisp.getMarkdownContent().contains("block or inline"));
        assertTrue(infoDisp.getMarkdownContent().contains("developer.mozilla.org"));

        // Hover on color
        LspPosition posColor = new LspPosition(0, 24);
        Hover infoColor = server.hover(doc, posColor);
        assertNotNull(infoColor);
        assertTrue(infoColor.getMarkdownContent().contains("### `color`"));
    }

    @Test
    public void testCssPseudoClassHover() {
        CssLspServer server = new CssLspServer();
        String text = "button:hover { opacity: 0.8; }";
        TextSnapshot doc = new TextSnapshot("/style.css", 1, "css", text);
        LspPosition pos = new LspPosition(0, 9); // on :hover

        Hover info = server.hover(doc, pos);
        assertNotNull(info);
        assertTrue(info.getMarkdownContent().contains("### `:hover`"));
        assertTrue(info.getMarkdownContent().contains("pointing device"));
        assertTrue(info.getMarkdownContent().contains("developer.mozilla.org"));
    }

    @Test
    public void testCssPseudoElementHover() {
        CssLspServer server = new CssLspServer();
        String text = "p::before { content: '>'; }";
        TextSnapshot doc = new TextSnapshot("/style.css", 1, "css", text);
        LspPosition pos = new LspPosition(0, 5); // on ::before

        Hover info = server.hover(doc, pos);
        assertNotNull(info);
        assertTrue(info.getMarkdownContent().contains("### `::before`"));
        assertTrue(info.getMarkdownContent().contains("cosmetic content"));
    }

    @Test
    public void testCssAtRuleHover() {
        CssLspServer server = new CssLspServer();
        String text = "@media (max-width: 768px) { body { font-size: 14px; } }";
        TextSnapshot doc = new TextSnapshot("/style.css", 1, "css", text);
        LspPosition pos = new LspPosition(0, 3); // on @media

        Hover info = server.hover(doc, pos);
        assertNotNull(info);
        assertTrue(info.getMarkdownContent().contains("### `@media`"));
        assertTrue(info.getMarkdownContent().contains("media queries"));
    }

    @Test
    public void testCssFunctionHover() {
        CssLspServer server = new CssLspServer();
        String text = "div { width: calc(100% - 20px); }";
        TextSnapshot doc = new TextSnapshot("/style.css", 1, "css", text);
        LspPosition pos = new LspPosition(0, 15); // on calc

        Hover info = server.hover(doc, pos);
        assertNotNull(info);
        assertTrue(info.getMarkdownContent().contains("### `calc()`"));
        assertTrue(info.getMarkdownContent().contains("calculations"));
    }

    @Test
    public void testJsKeywordHover() {
        JsLspServer server = new JsLspServer();
        String text = "async function calculate() { return 42; }";
        TextSnapshot doc = new TextSnapshot("/script.js", 1, "javascript", text);

        // Hover on async
        LspPosition posAsync = new LspPosition(0, 2);
        Hover infoAsync = server.hover(doc, posAsync);
        assertNotNull(infoAsync);
        assertTrue(infoAsync.getMarkdownContent().contains("async"));
        assertTrue(infoAsync.getMarkdownContent().contains("Promise"));

        // Hover on function
        LspPosition posFn = new LspPosition(0, 8);
        Hover infoFn = server.hover(doc, posFn);
        assertNotNull(infoFn);
        assertTrue(infoFn.getMarkdownContent().contains("function"));
    }

    @Test
    public void testJsBuiltinMethodHover() {
        JsLspServer server = new JsLspServer();
        String text = "document.getElementById('test');\nconsole.log('hello');";
        TextSnapshot doc = new TextSnapshot("/script.js", 1, "javascript", text);

        // Hover on getElementById (line 0, col 12)
        LspPosition posId = new LspPosition(0, 12);
        Hover infoId = server.hover(doc, posId);
        assertNotNull(infoId);
        assertTrue(infoId.getMarkdownContent().contains("getElementById"));
        assertTrue(infoId.getMarkdownContent().contains("Parameters"));
        assertTrue(infoId.getMarkdownContent().contains("developer.mozilla.org"));

        // Hover on console.log (line 1, col 10)
        LspPosition posLog = new LspPosition(1, 10);
        Hover infoLog = server.hover(doc, posLog);
        assertNotNull(infoLog);
        assertTrue(infoLog.getMarkdownContent().contains("Console.log"));
        assertTrue(infoLog.getMarkdownContent().contains("Outputs a message to the console"));
    }

    @Test
    public void testJsGlobalApiHover() {
        JsLspServer server = new JsLspServer();
        String text = "fetch('/api/data').then(res => res.json());";
        TextSnapshot doc = new TextSnapshot("/script.js", 1, "javascript", text);

        // Hover on fetch (line 0, col 2)
        LspPosition posFetch = new LspPosition(0, 2);
        Hover infoFetch = server.hover(doc, posFetch);
        assertNotNull(infoFetch);
        assertTrue(infoFetch.getMarkdownContent().contains("fetch"));
        assertTrue(infoFetch.getMarkdownContent().contains("Promise<Response>"));
    }

    @Test
    public void testUserWrittenFunctionHoverWithJsDoc() {
        JsLspServer server = new JsLspServer();
        String text = "/**\n"
                + " * Multiplies two numbers.\n"
                + " * @param x Factor 1\n"
                + " * @param y Factor 2\n"
                + " * @returns Product\n"
                + " */\n"
                + "function multiply(x, y) {\n"
                + "    return x * y;\n"
                + "}\n"
                + "multiply(2, 3);";
        TextSnapshot doc = new TextSnapshot("/script.js", 1, "javascript", text);
        LspPosition pos = new LspPosition(9, 2);

        Hover info = server.hover(doc, pos);
        assertNotNull(info);
        assertTrue(info.getMarkdownContent().contains("function multiply(x, y)"));
        assertTrue(info.getMarkdownContent().contains("Multiplies two numbers."));
        assertTrue(info.getMarkdownContent().contains("@param `x` — Factor 1"));
        assertTrue(info.getMarkdownContent().contains("@param `y` — Factor 2"));
        assertTrue(info.getMarkdownContent().contains("@returns — Product"));
    }

    @Test
    public void testJsonSchemaHover() {
        JsonLspServer server = new JsonLspServer();
        String text = "{\n  \"name\": \"vcode\",\n  \"version\": \"1.0.0\"\n}";
        TextSnapshot doc = new TextSnapshot("/package.json", 1, "json", text);

        // Hover on "name" (line 1, col 5)
        LspPosition pos = new LspPosition(1, 5);
        Hover info = server.hover(doc, pos);
        assertNotNull(info);
        assertTrue(info.getMarkdownContent().contains("### `name`"));
        assertTrue(info.getMarkdownContent().contains("name of the package"));
    }

    @Test
    public void testMarkdownHover() {
        MarkdownLspServer server = new MarkdownLspServer();
        String text = "# Main Title\n\nVisit [Google](https://google.com) today.";
        TextSnapshot doc = new TextSnapshot("/README.md", 1, "markdown", text);

        // Hover on heading (line 0, col 5)
        LspPosition posHeading = new LspPosition(0, 5);
        Hover infoHeading = server.hover(doc, posHeading);
        assertNotNull(infoHeading);
        assertTrue(infoHeading.getMarkdownContent().contains("Heading 1"));
        assertTrue(infoHeading.getMarkdownContent().contains("Main Title"));

        // Hover on link (line 2, col 12)
        LspPosition posLink = new LspPosition(2, 12);
        Hover infoLink = server.hover(doc, posLink);
        assertNotNull(infoLink);
        assertTrue(infoLink.getMarkdownContent().contains("Markdown Link"));
        assertTrue(infoLink.getMarkdownContent().contains("https://google.com"));
    }

    @Test
    public void testHoverOutsideSymbol() {
        JsLspServer server = new JsLspServer();
        String text = "     ";
        TextSnapshot doc = new TextSnapshot("/script.js", 1, "javascript", text);
        LspPosition pos = new LspPosition(0, 2);

        Hover info = server.hover(doc, pos);
        assertNull(info);
    }
}
