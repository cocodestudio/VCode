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

    @Test
    public void testCompletionLinkedScriptInsideInlineScript() {
        File htmlFile = new File("src/test_project/linked_test_index.html").getAbsoluteFile();
        File linkedJsFile = new File("src/test_project/linked_helper.js").getAbsoluteFile();

        ProjectIndex.getInstance().updateDocument(new TextSnapshot(
                linkedJsFile.getAbsolutePath(), 1, "javascript",
                "function linkedCompute(x) { return x * 2; }\nconst linkedSettings = { retryLimit: 4 };\n"));
        ProjectSymbolIndex.getInstance().invalidateFile(linkedJsFile.getAbsolutePath());

        String html = "<!DOCTYPE html>\n<html><head>\n  <script src=\"linked_helper.js\"></script>\n</head><body>\n  <script>\n    linkedCom\n  </script>\n</body></html>\n";
        TextSnapshot doc = new TextSnapshot(htmlFile.getAbsolutePath(), 1, "html", html);
        int jsCursor = html.indexOf("linkedCom") + "linkedCom".length();
        LspPosition pos = doc.toPosition(jsCursor);

        List<CompletionItem> items = server.completion(doc, pos);
        boolean foundLinkedCompute = false;
        for (CompletionItem item : items) {
            if ("linkedCompute".equals(item.label)) {
                foundLinkedCompute = true;
                break;
            }
        }
        assertTrue("Linked <script src> symbol 'linkedCompute' MUST appear inside inline <script> via HtmlLspServer",
                foundLinkedCompute);
    }

    @Test
    public void testCompletionMultiScriptSharedAndModuleIsolation() {
        File htmlFile = new File("src/test_project/multi_script_index.html").getAbsoluteFile();
        String html = "<!DOCTYPE html>\n<html><body>\n"
                + "  <script>\n"
                + "    const sharedHostObj = { hostPort: 8080, hostName: 'vcode' };\n"
                + "    function sharedBanner(msg) { return msg; }\n"
                + "  </script>\n"
                + "  <script type=\"module\">\n"
                + "    const moduleOnlySecret = { secretToken: 'xyz' };\n"
                + "  </script>\n"
                + "  <script>\n"
                + "    sharedHostObj.\n"
                + "  </script>\n"
                + "</body></html>\n";
        TextSnapshot doc = new TextSnapshot(htmlFile.getAbsolutePath(), 1, "html", html);
        int dotCursor = html.indexOf("sharedHostObj.") + "sharedHostObj.".length();
        List<CompletionItem> dotItems = server.completion(doc, doc.toPosition(dotCursor));
        boolean foundHostPort = false;
        boolean foundHostName = false;
        for (CompletionItem ci : dotItems) {
            if ("hostPort".equals(ci.label)) foundHostPort = true;
            if ("hostName".equals(ci.label)) foundHostName = true;
        }
        assertTrue("Second classic <script> must resolve sharedHostObj.hostPort, got " + dotItems, foundHostPort);
        assertTrue("Second classic <script> must resolve sharedHostObj.hostName", foundHostName);

        String leakHtml = html.replace("sharedHostObj.", "moduleOnlySec");
        TextSnapshot leakDoc = new TextSnapshot(htmlFile.getAbsolutePath(), 2, "html", leakHtml);
        int leakCursor = leakHtml.lastIndexOf("moduleOnlySec") + "moduleOnlySec".length();
        List<CompletionItem> leakItems = server.completion(leakDoc, leakDoc.toPosition(leakCursor));
        for (CompletionItem ci : leakItems) {
            assertFalse("moduleOnlySecret from <script type='module'> must NOT leak into classic <script>; detail="
                            + ci.getDetail() + ", items=" + leakItems,
                    "moduleOnlySecret".equals(ci.label));
        }
    }
}
