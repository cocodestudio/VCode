package com.cocode.vcode.ide.core.navigation;

import com.cocode.vcode.ide.core.lsp.FeatureFlags;
import com.cocode.vcode.ide.core.lsp.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying cross-language navigation across HTML, CSS, and JavaScript.
 * Validates jumping from HTML class/id attributes to CSS selectors and JavaScript element lookups,
 * and unified cross-language symbol references.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class CrossLanguageNavigationTest {

    private LanguageServiceFacade facade;
    private DocumentStore documentStore;

    private static final String HTML_URI = "file:///workspace/index.html";
    private static final String CSS_URI = "file:///workspace/styles.css";
    private static final String JS_URI = "file:///workspace/app.js";

    @Before
    public void setUp() {
        documentStore = DocumentStore.getInstance();
        documentStore.clear();
        facade = LanguageServiceFacade.getInstance();
        assertTrue("NAVIGATION_OVERHAUL_ENABLED must be active for cross-language navigation",
                FeatureFlags.NAVIGATION_OVERHAUL_ENABLED);
    }

    private <T> T awaitAsync(AsyncCall<T> call) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<T> resultRef = new AtomicReference<>();
        call.execute(new Callback<T>() {
            @Override
            public void onResult(T result) {
                resultRef.set(result);
                latch.countDown();
            }

            @Override
            public void onError(String error) {
                latch.countDown();
            }
        });

        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline && latch.getCount() > 0) {
            ShadowLooper.idleMainLooper();
            if (latch.await(50, TimeUnit.MILLISECONDS)) {
                break;
            }
        }
        return resultRef.get();
    }

    private interface AsyncCall<T> {
        void execute(Callback<T> cb);
    }

    @Test
    public void testHtmlClassDefinition_resolvesToCssSelector() throws Exception {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<body>\n" +
                "  <button class=\"btn-primary\">Submit</button>\n" +
                "</body>\n" +
                "</html>";

        String css = "/* Global styles */\n" +
                ".btn-primary {\n" +
                "  background-color: #007bff;\n" +
                "  color: white;\n" +
                "}";

        documentStore.openDocument(HTML_URI, "html", 1, html);
        documentStore.openDocument(CSS_URI, "css", 1, css);

        // Position on 'btn-primary' inside class="btn-primary"
        int classOffset = html.indexOf("btn-primary");
        assertTrue(classOffset > 0);
        int line = 3;
        int col = html.substring(html.lastIndexOf('\n', classOffset) + 1, classOffset).length() + 2;

        LspLocation loc = awaitAsync(cb -> facade.requestDefinition(HTML_URI, new LspPosition(line, col), null, cb));

        assertNotNull("Definition location must not be null", loc);
        assertTrue("Definition URI must point to styles.css, got: " + loc.uri, loc.uri != null && loc.uri.endsWith("styles.css"));
        assertNotNull(loc.range);
        assertEquals(1, loc.range.start.line); // line 1 in CSS (.btn-primary)
    }

    @Test
    public void testHtmlIdDefinition_resolvesToJsGetElementById() throws Exception {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<body>\n" +
                "  <header id=\"main-header\">Site Header</header>\n" +
                "</body>\n" +
                "</html>";

        String js = "// Main controller\n" +
                "const header = document.getElementById(\"main-header\");\n" +
                "header.addEventListener('click', () => {});\n";

        documentStore.openDocument(HTML_URI, "html", 1, html);
        documentStore.openDocument(JS_URI, "javascript", 1, js);

        // Position on 'main-header' in HTML
        int idOffset = html.indexOf("main-header");
        assertTrue(idOffset > 0);
        int line = 3;
        int col = html.substring(html.lastIndexOf('\n', idOffset) + 1, idOffset).length() + 2;

        LspLocation loc = awaitAsync(cb -> facade.requestDefinition(HTML_URI, new LspPosition(line, col), null, cb));

        assertNotNull("Definition location must not be null", loc);
        assertTrue("Definition URI must point to app.js, got: " + loc.uri, loc.uri != null && loc.uri.endsWith("app.js"));
        assertNotNull(loc.range);
        assertEquals(1, loc.range.start.line); // line 1 in JS
    }

    @Test
    public void testCrossLanguageReferences_findsOccurrencesAcrossHtmlCssJs() throws Exception {
        String html = "<!DOCTYPE html>\n" +
                "<html>\n" +
                "<body>\n" +
                "  <aside id=\"sidebar\"></aside>\n" +
                "</body>\n" +
                "</html>";

        String css = "#sidebar {\n" +
                "  width: 250px;\n" +
                "}";

        String js = "const sidebar = document.getElementById(\"sidebar\");\n";

        documentStore.openDocument(HTML_URI, "html", 1, html);
        documentStore.openDocument(CSS_URI, "css", 1, css);
        documentStore.openDocument(JS_URI, "javascript", 1, js);

        int idOffset = html.indexOf("sidebar");
        int line = 3;
        int col = html.substring(html.lastIndexOf('\n', idOffset) + 1, idOffset).length() + 2;

        List<LspLocation> references = awaitAsync(cb -> facade.requestReferences(HTML_URI, new LspPosition(line, col), null, cb));

        assertNotNull("References list must not be null", references);
        assertTrue("References must find at least 3 occurrences across languages, found: " + references.size(),
                references.size() >= 3);

        boolean foundHtml = false;
        boolean foundCss = false;
        boolean foundJs = false;

        for (LspLocation ref : references) {
            if (ref != null && ref.uri != null) {
                if (ref.uri.endsWith("index.html")) foundHtml = true;
                if (ref.uri.endsWith("styles.css")) foundCss = true;
                if (ref.uri.endsWith("app.js")) foundJs = true;
            }
        }

        assertTrue("HTML reference must be found", foundHtml);
        assertTrue("CSS reference must be found", foundCss);
        assertTrue("JS reference must be found", foundJs);
    }
}
