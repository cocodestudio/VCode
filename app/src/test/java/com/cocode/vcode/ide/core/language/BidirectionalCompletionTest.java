package com.cocode.vcode.ide.core.language;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import com.cocode.vcode.ide.core.language.css.CssAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.html.HtmlAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class BidirectionalCompletionTest {

    private HtmlAutoCompleteEngine htmlEngine;
    private CssAutoCompleteEngine cssEngine;
    private JsAutoCompleteEngine jsEngine;

    @Before
    public void setup() {
        htmlEngine = new HtmlAutoCompleteEngine(RuntimeEnvironment.getApplication());
        cssEngine = new CssAutoCompleteEngine(RuntimeEnvironment.getApplication());
        jsEngine = new JsAutoCompleteEngine(RuntimeEnvironment.getApplication());

        WorkspaceIndexService.getInstance().clearInMemorySymbols();

        // Register dummy files in the workspace index to verify cross-language completions
        Set<String> cssClasses = new HashSet<>();
        cssClasses.add("btn");
        cssClasses.add("card");
        cssClasses.add("container");
        cssClasses.add("hero-banner");

        Set<String> cssIds = new HashSet<>();
        cssIds.add("app-root");
        cssIds.add("main-header");

        Set<String> htmlClasses = new HashSet<>();
        htmlClasses.add("badge");
        htmlClasses.add("navbar-brand");

        Set<String> htmlIds = new HashSet<>();
        htmlIds.add("submit-btn");
        htmlIds.add("nav-toggle");

        Map<String, String> cssVars = new HashMap<>();
        cssVars.put("--primary-theme", "#007bff");
        cssVars.put("--spacing-base", "16px");

        WorkspaceIndexService.getInstance().setFileSelectorsForTest(
                "/workspace/styles.css",
                cssClasses,
                cssIds,
                Collections.emptySet(),
                Collections.emptySet(),
                cssVars
        );

        WorkspaceIndexService.getInstance().setFileSelectorsForTest(
                "/workspace/index.html",
                Collections.emptySet(),
                Collections.emptySet(),
                htmlClasses,
                htmlIds,
                Collections.emptyMap()
        );
    }

    @After
    public void tearDown() {
        WorkspaceIndexService.getInstance().clearInMemorySymbols();
    }

    @Test
    public void testHtmlMultiClassCompletionNoDuplicates() {
        // Typing class="btn card c|"
        String html = "<!DOCTYPE html><html><body><div class=\"btn card c\"></div></body></html>";
        int cursor = html.indexOf("class=\"btn card c\"") + "class=\"btn card c".length();

        List<CompletionItem> items = htmlEngine.getSuggestions(html, cursor);
        assertNotNull(items);
        assertFalse(items.isEmpty());

        // 'btn' and 'card' must be excluded to prevent duplication
        for (CompletionItem ci : items) {
            assertFalse("Already present token 'btn' must not be suggested", "btn".equalsIgnoreCase(ci.getLabel()));
            assertFalse("Already present token 'card' must not be suggested", "card".equalsIgnoreCase(ci.getLabel()));
        }

        // 'container' should be suggested with replaceLength matching active prefix "c" (length 1)
        CompletionItem containerItem = null;
        for (CompletionItem ci : items) {
            if ("container".equalsIgnoreCase(ci.getLabel())) {
                containerItem = ci;
                break;
            }
        }
        assertNotNull("Expected 'container' class suggestion", containerItem);
        assertEquals("replaceLength must equal active token length", 1, containerItem.getReplaceLength());
    }

    @Test
    public void testCssSelectorSuggestsHtmlClassesAndIds() {
        // In CSS selector context, typing '.' suggests HTML classes from workspace index
        String cssDot = ".nav";
        List<CompletionItem> dotItems = cssEngine.getSuggestions(cssDot, cssDot.length());
        assertNotNull(dotItems);
        boolean foundHtmlClass = false;
        for (CompletionItem ci : dotItems) {
            if (ci.getLabel().contains("navbar-brand")) {
                foundHtmlClass = true;
                break;
            }
        }
        assertTrue("CSS engine must suggest workspace HTML classes on '.' selector", foundHtmlClass);

        // In CSS selector context, typing '#' suggests HTML IDs from workspace index
        String cssHash = "#sub";
        List<CompletionItem> hashItems = cssEngine.getSuggestions(cssHash, cssHash.length());
        assertNotNull(hashItems);
        boolean foundHtmlId = false;
        for (CompletionItem ci : hashItems) {
            if (ci.getLabel().contains("submit-btn")) {
                foundHtmlId = true;
                break;
            }
        }
        assertTrue("CSS engine must suggest workspace HTML IDs on '#' selector", foundHtmlId);
    }

    @Test
    public void testCssVariableCompletionInVar() {
        // In CSS property value, typing var(--| should suggest CSS custom properties with preview detail
        String cssVar = ".card { color: var(--pri";
        List<CompletionItem> varItems = cssEngine.getSuggestions(cssVar, cssVar.length());
        assertNotNull(varItems);

        CompletionItem themeItem = null;
        for (CompletionItem ci : varItems) {
            if ("--primary-theme".equals(ci.getLabel())) {
                themeItem = ci;
                break;
            }
        }
        assertNotNull("Expected '--primary-theme' custom property inside var()", themeItem);
        assertNotNull("Custom property detail should contain preview value", themeItem.getDetail());
        assertTrue("Detail should include '#007bff'", themeItem.getDetail().contains("#007bff"));
    }

    @Test
    public void testJsGetElementByIdBareId() {
        // document.getElementById("sub|") should suggest 'submit-btn' without '#' prefix
        String js = "document.getElementById(\"sub\");";
        int cursor = js.indexOf("\"sub\"") + "\"sub".length();

        List<CompletionItem> items = jsEngine.getSuggestions(js, cursor);
        assertNotNull(items);

        CompletionItem idItem = null;
        for (CompletionItem ci : items) {
            if ("submit-btn".equals(ci.getLabel())) {
                idItem = ci;
                break;
            }
        }
        assertNotNull("Expected bare id 'submit-btn' in getElementById", idItem);
        assertFalse("getElementById label must not start with '#'", idItem.getLabel().startsWith("#"));
        assertFalse("getElementById insertText must not start with '#'", idItem.getEffectiveInsertText().startsWith("#"));
        assertEquals("replaceLength must match typed query length", 3, idItem.getReplaceLength());
    }

    @Test
    public void testJsClassListAddBareClass() {
        // element.classList.add("con|") should suggest 'container' without '.' prefix
        String js = "element.classList.add(\"con\");";
        int cursor = js.indexOf("\"con\"") + "\"con".length();

        List<CompletionItem> items = jsEngine.getSuggestions(js, cursor);
        assertNotNull(items);

        CompletionItem classItem = null;
        for (CompletionItem ci : items) {
            if ("container".equals(ci.getLabel())) {
                classItem = ci;
                break;
            }
        }
        assertNotNull("Expected bare class 'container' in classList.add", classItem);
        assertFalse("classList label must not start with '.'", classItem.getLabel().startsWith("."));
        assertFalse("classList insertText must not start with '.'", classItem.getEffectiveInsertText().startsWith("."));
        assertEquals("replaceLength must match typed query length", 3, classItem.getReplaceLength());
    }

    @Test
    public void testJsClassListReplaceBareClass() {
        // classList.replace("old", "con|")
        String js = "element.classList.replace(\"old\", \"con\");";
        int cursor = js.indexOf("\"con\"") + "\"con".length();

        List<CompletionItem> items = jsEngine.getSuggestions(js, cursor);
        assertNotNull(items);

        boolean found = false;
        for (CompletionItem ci : items) {
            if ("container".equals(ci.getLabel())) {
                found = true;
                assertFalse("classList.replace label must not start with '.'", ci.getLabel().startsWith("."));
                assertEquals(3, ci.getReplaceLength());
                break;
            }
        }
        assertTrue("Expected 'container' in classList.replace second argument", found);
    }

    @Test
    public void testJsQuerySelectorHashAndDot() {
        // document.querySelector("#sub|") -> suggests '#submit-btn' with '#'
        String jsHash = "document.querySelector(\"#sub\");";
        int cursorHash = jsHash.indexOf("\"#sub\"") + "\"#sub".length();
        List<CompletionItem> hashItems = jsEngine.getSuggestions(jsHash, cursorHash);
        assertNotNull(hashItems);
        boolean foundHashId = false;
        for (CompletionItem ci : hashItems) {
            if ("#submit-btn".equals(ci.getLabel())) {
                foundHashId = true;
                assertEquals(4, ci.getReplaceLength());
            }
            assertFalse("Query starting with '#' must only return IDs", ci.getLabel().startsWith("."));
        }
        assertTrue("Expected '#submit-btn' in querySelector('#sub')", foundHashId);

        // document.querySelector(".con|") -> suggests '.container' with '.'
        String jsDot = "document.querySelector(\".con\");";
        int cursorDot = jsDot.indexOf("\".con\"") + "\".con".length();
        List<CompletionItem> dotItems = jsEngine.getSuggestions(jsDot, cursorDot);
        assertNotNull(dotItems);
        boolean foundDotClass = false;
        for (CompletionItem ci : dotItems) {
            if (".container".equals(ci.getLabel())) {
                foundDotClass = true;
                assertEquals(4, ci.getReplaceLength());
            }
            assertFalse("Query starting with '.' must only return classes", ci.getLabel().startsWith("#"));
        }
        assertTrue("Expected '.container' in querySelector('.con')", foundDotClass);

        // document.querySelector("but|") -> suggests 'button' tag
        String jsTag = "document.querySelector(\"but\");";
        int cursorTag = jsTag.indexOf("\"but\"") + "\"but".length();
        List<CompletionItem> tagItems = jsEngine.getSuggestions(jsTag, cursorTag);
        assertNotNull(tagItems);
        boolean foundButtonTag = false;
        for (CompletionItem ci : tagItems) {
            if ("button".equals(ci.getLabel())) {
                foundButtonTag = true;
                assertEquals(3, ci.getReplaceLength());
                break;
            }
        }
        assertTrue("Expected 'button' tag in querySelector('but')", foundButtonTag);
    }

    @Test
    public void testJsQuerySelectorCompoundSelector() {
        // Compound selector: document.querySelector("div > .con|")
        String js = "document.querySelector(\"div > .con\");";
        int cursor = js.indexOf("\".con\"") != -1 ? (js.indexOf("\".con\"") + "\".con".length()) : (js.indexOf(".con") + 4);

        List<CompletionItem> items = jsEngine.getSuggestions(js, cursor);
        assertNotNull(items);

        boolean found = false;
        for (CompletionItem ci : items) {
            if (".container".equals(ci.getLabel())) {
                found = true;
                // Active token is '.con' (length 4)
                assertEquals(4, ci.getReplaceLength());
                break;
            }
        }
        assertTrue("Expected '.container' with correct replaceLength in compound selector", found);
    }

    @Test
    public void testDomQueriesReadLiveUnsavedWorkspaceIdsAndClasses() {
        WorkspaceIndexService index = WorkspaceIndexService.getInstance();
        try {
            index.updateDocumentSnapshot(
                    "/workspace/live_page.html",
                    "<main id=\"live-hero-banner\" class=\"live-grid-shell\"></main>",
                    "html"
            );
            index.updateDocumentSnapshot(
                    "/workspace/live_theme.css",
                    ".live-flex-card { display: flex; } #live-css-panel { color: red; }",
                    "css"
            );

            // queryPrefix returns normalized live entries directly
            assertFalse("queryPrefix('html:id:') must include live HTML IDs",
                    index.queryPrefix("html:id:live-hero").isEmpty());
            assertFalse("queryPrefix('css:class:') must normalize and include live CSS classes",
                    index.queryPrefix("css:class:live-flex").isEmpty());

            // 1. document.getElementById('|')
            String getByIdCode = "document.getElementById('live-hero')";
            int getByIdCursor = getByIdCode.indexOf("live-hero") + "live-hero".length();
            List<CompletionItem> byIdItems = jsEngine.getSuggestions(getByIdCode, getByIdCursor);
            assertTrue("getElementById must include live unsaved HTML id",
                    containsLabel(byIdItems, "live-hero-banner"));

            // 2. document.querySelector('|') with #id and .class
            String qsIdCode = "document.querySelector('#live-hero')";
            int qsIdCursor = qsIdCode.indexOf("#live-hero") + "#live-hero".length();
            assertTrue("querySelector('#...') must include live HTML id",
                    containsLabel(jsEngine.getSuggestions(qsIdCode, qsIdCursor), "#live-hero-banner"));

            String qsClassCode = "document.querySelector('.live-flex')";
            int qsClassCursor = qsClassCode.indexOf(".live-flex") + ".live-flex".length();
            assertTrue("querySelector('. ...') must include live CSS class",
                    containsLabel(jsEngine.getSuggestions(qsClassCode, qsClassCursor), ".live-flex-card"));

            // 3. document.querySelectorAll('|') with compound class & HTML class
            String qsaCode = "document.querySelectorAll('main > .live-grid')";
            int qsaCursor = qsaCode.indexOf(".live-grid") + ".live-grid".length();
            assertTrue("querySelectorAll('. ...') must include live HTML class",
                    containsLabel(jsEngine.getSuggestions(qsaCode, qsaCursor), ".live-grid-shell"));
        } finally {
            index.removeDocument("/workspace/live_page.html");
            index.removeDocument("/workspace/live_theme.css");
        }
    }

    private static boolean containsLabel(List<CompletionItem> items, String target) {
        if (items == null) return false;
        for (CompletionItem ci : items) {
            if (target.equals(ci.getLabel())) {
                return true;
            }
        }
        return false;
    }
}

