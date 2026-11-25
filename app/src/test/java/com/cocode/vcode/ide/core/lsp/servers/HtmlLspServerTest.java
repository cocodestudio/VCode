package com.cocode.vcode.ide.core.lsp.servers;

import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;

import org.junit.Before;
import org.junit.Test;

import java.util.List;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.io.File;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.robolectric.RuntimeEnvironment;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class HtmlLspServerTest {

    private HtmlLspServer server;

    @Before
    public void setup() {
        server = new HtmlLspServer(RuntimeEnvironment.getApplication());
        server.initialize(ProjectIndex.getInstance());
    }

    @Test
    public void testDiagnostics() {
        TextSnapshot doc = new TextSnapshot("/test.html", 1, "html", "<div><span>unclosed</div>");
        List<Diagnostic> problems = server.diagnostics(doc);
        
        assertNotNull(problems);
        boolean foundUnclosed = false;
        for (Diagnostic d : problems) {
            if (d.message.toLowerCase().contains("unclosed") && d.severity == DiagnosticSeverity.ERROR) {
                foundUnclosed = true;
            }
        }
        assertTrue("Should detect unclosed tag from linter", foundUnclosed);
    }

    @Test
    public void testCompletionScopedCssInClassAttribute() {
        File htmlFile = new File("src/test_project/index.html").getAbsoluteFile();
        File cssFile = new File("src/test_project/styles.css").getAbsoluteFile();

        ProjectIndex.getInstance().updateDocument(new TextSnapshot(cssFile.getAbsolutePath(), 1, "css", ".container { display: flex; }\n#unlinked-id { color: red; }"));
        ProjectSymbolIndex.getInstance().invalidateFile(cssFile.getAbsolutePath());

        // HTML without linked CSS
        String html = "<!DOCTYPE html>\n<html><head></head><body><div class=\"\"></div></body></html>";
        TextSnapshot doc = new TextSnapshot(htmlFile.getAbsolutePath(), 1, "html", html);
        int classCursor = html.indexOf("class=\"\"") + 7;
        LspPosition pos = doc.toPosition(classCursor);

        List<CompletionItem> items = server.completion(doc, pos);
        for (CompletionItem item : items) {
            assertFalse("Unlinked CSS class 'container' must NOT appear in HTML class completion via LSP server",
                    "container".equals(item.label));
        }

        // HTML WITH linked CSS
        String htmlWithLink = "<!DOCTYPE html>\n<html><head><link rel=\"stylesheet\" href=\"styles.css\"></head><body><div class=\"\"></div></body></html>";
        TextSnapshot docWithLink = new TextSnapshot(htmlFile.getAbsolutePath(), 2, "html", htmlWithLink);
        int linkedClassCursor = htmlWithLink.indexOf("class=\"\"") + 7;
        LspPosition posWithLink = docWithLink.toPosition(linkedClassCursor);

        List<CompletionItem> itemsWithLink = server.completion(docWithLink, posWithLink);
        boolean foundContainer = false;
        for (CompletionItem item : itemsWithLink) {
            if ("container".equals(item.label)) {
                foundContainer = true;
                break;
            }
        }
        assertTrue("Linked CSS class 'container' MUST appear in HTML class completion via LSP server", foundContainer);
    }
}
