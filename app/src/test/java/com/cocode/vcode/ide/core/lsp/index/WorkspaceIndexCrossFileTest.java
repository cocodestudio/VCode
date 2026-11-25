package com.cocode.vcode.ide.core.lsp.index;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.css.CssAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.html.HtmlAutoCompleteEngine;
import com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.utils.FileUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * End-to-end unit tests verifying cross-file live buffer and on-disk selector indexing
 * between HTML, CSS, and JavaScript files in a workspace.
 */
@RunWith(RobolectricTestRunner.class)
public class WorkspaceIndexCrossFileTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectDir;
    private WorkspaceIndexService indexService;
    private CssAutoCompleteEngine cssEngine;
    private JsAutoCompleteEngine jsEngine;
    private HtmlAutoCompleteEngine htmlEngine;

    @Before
    public void setUp() throws Exception {
        projectDir = tempFolder.newFolder("CrossFileWorkspace");
        indexService = WorkspaceIndexService.getInstance();
        indexService.clear();
        indexService.setProjectRoot(projectDir.getAbsolutePath());

        cssEngine = new CssAutoCompleteEngine(null);
        jsEngine = new JsAutoCompleteEngine(null);
        htmlEngine = new HtmlAutoCompleteEngine(null);
    }

    @After
    public void tearDown() {
        if (indexService != null) {
            indexService.clear();
        }
    }

    private void drainExecutorAndLooper() {
        for (int i = 0; i < 20; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            try {
                Thread.sleep(20);
            } catch (InterruptedException ignored) {
            }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        }
    }

    @Test
    public void testLiveHtmlBufferSurfacesSelectorsInCssAndJs() throws IOException {
        File htmlFile = new File(projectDir, "index.html");
        FileUtils.writeFile(htmlFile, "<!DOCTYPE html><html><body></body></html>");
        indexService.indexFile(htmlFile);

        // Edit index.html with live unsaved buffer containing id and class
        String liveHtml = "<!DOCTYPE html><html><body>\n"
                + "  <section id=\"checkout-summary\" class=\"summary-panel\"></section>\n"
                + "</body></html>";
        TextSnapshot htmlDoc = new TextSnapshot(htmlFile.getAbsolutePath(), 1, "html", liveHtml);
        indexService.updateDocument(htmlDoc);

        // Allow live-buffer debounce (150ms) and background CPU worker to swap symbols
        drainExecutorAndLooper();

        // 1. Direct prefix query on WorkspaceIndexService
        List<IndexSymbolEntry> idEntries = indexService.queryPrefix("html:id:checkout-summary");
        assertNotNull("ID entry query should return list", idEntries);
        assertFalse("Live ID 'checkout-summary' must be present in indexService", idEntries.isEmpty());
        assertEquals("checkout-summary", idEntries.get(0).getName());

        List<IndexSymbolEntry> classEntries = indexService.queryPrefix("css:class:summary-panel");
        assertNotNull("Class entry query should return list", classEntries);
        assertFalse("Live class 'summary-panel' must be present in indexService", classEntries.isEmpty());
        assertEquals("summary-panel", classEntries.get(0).getName());

        // 2. CSS AutoComplete: typing ".sum" should surface ".summary-panel"
        String cssCode = ".sum";
        List<CompletionItem> cssSuggestions = cssEngine.getSuggestions(cssCode, cssCode.length());
        assertNotNull("CSS suggestions should not be null", cssSuggestions);
        boolean foundCssClass = false;
        for (CompletionItem ci : cssSuggestions) {
            if (".summary-panel".equals(ci.getLabel()) || "summary-panel".equals(ci.getLabel())) {
                foundCssClass = true;
                break;
            }
        }
        assertTrue("CSS suggestions must surface live HTML class '.summary-panel'", foundCssClass);

        // 3. JS AutoComplete: document.getElementById("check") should surface "checkout-summary"
        String jsCode = "document.getElementById(\"check";
        List<CompletionItem> jsSuggestions = jsEngine.getSuggestions(jsCode, jsCode.length());
        assertNotNull("JS suggestions should not be null", jsSuggestions);
        boolean foundDomId = false;
        for (CompletionItem ci : jsSuggestions) {
            if ("checkout-summary".equals(ci.getLabel())) {
                foundDomId = true;
                break;
            }
        }
        assertTrue("JS suggestions must surface live HTML ID 'checkout-summary'", foundDomId);
    }

    @Test
    public void testLiveElementDeletionRemovesSelectorsCleanly() throws IOException {
        File htmlFile = new File(projectDir, "index.html");
        String initialHtml = "<section id=\"checkout-summary\" class=\"summary-panel\"></section>";
        FileUtils.writeFile(htmlFile, initialHtml);
        indexService.indexFile(htmlFile);

        TextSnapshot initialDoc = new TextSnapshot(htmlFile.getAbsolutePath(), 1, "html", initialHtml);
        indexService.updateDocument(initialDoc);
        drainExecutorAndLooper();

        // Verify initial presence
        assertFalse("Initial ID must exist", indexService.queryPrefix("html:id:checkout-summary").isEmpty());
        assertFalse("Initial class must exist", indexService.queryPrefix("css:class:summary-panel").isEmpty());

        // Now delete the element in the live buffer
        String updatedHtml = "<section></section>";
        TextSnapshot updatedDoc = new TextSnapshot(htmlFile.getAbsolutePath(), 2, "html", updatedHtml);
        indexService.updateDocument(updatedDoc);
        drainExecutorAndLooper();

        // Verify clean removal without ghost entries
        List<IndexSymbolEntry> idEntries = indexService.queryPrefix("html:id:checkout-summary");
        assertTrue("Deleted ID must not remain in index", idEntries.isEmpty());

        List<IndexSymbolEntry> classEntries = indexService.queryPrefix("css:class:summary-panel");
        assertTrue("Deleted class must not remain in index", classEntries.isEmpty());

        // In CSS completion, typing ".sum" should not suggest ".summary-panel"
        String cssCode = ".sum";
        List<CompletionItem> cssSuggestions = cssEngine.getSuggestions(cssCode, cssCode.length());
        boolean foundGhostClass = false;
        for (CompletionItem ci : cssSuggestions) {
            if (".summary-panel".equals(ci.getLabel()) || "summary-panel".equals(ci.getLabel())) {
                foundGhostClass = true;
                break;
            }
        }
        assertFalse("CSS suggestions must not include deleted class ghost", foundGhostClass);
    }

    @Test
    public void testPathRenamingRewritesIndexSymbolKeySuffix() throws IOException {
        File oldHtml = new File(projectDir, "index.html");
        String content = "<div id=\"hero-banner\" class=\"hero-section\"></div>";
        FileUtils.writeFile(oldHtml, content);
        indexService.indexFile(oldHtml);

        TextSnapshot doc = new TextSnapshot(oldHtml.getAbsolutePath(), 1, "html", content);
        indexService.updateDocument(doc);
        drainExecutorAndLooper();

        // Rename file
        File newHtml = new File(projectDir, "pages" + File.separator + "landing.html");
        File parentDir = newHtml.getParentFile();
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs();
        }
        FileUtils.writeFile(newHtml, content);

        indexService.onPathRenamed(oldHtml.getAbsolutePath(), newHtml.getAbsolutePath());

        // Prefix query should still find the ID and class
        List<IndexSymbolEntry> idEntries = indexService.queryPrefix("html:id:hero-banner");
        assertFalse("ID must still be queryable after rename", idEntries.isEmpty());
        String key = idEntries.get(0).getKey();
        assertTrue("Index key suffix must reflect the new path", key.contains("landing.html"));
        assertFalse("Old path must no longer appear in key", key.contains("#index.html"));
    }
}
