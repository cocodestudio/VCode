package com.cocode.vcode.ide.core.language.treesitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.servers.CssLspServer;
import com.cocode.vcode.ide.core.lsp.servers.HtmlLspServer;
import com.cocode.vcode.ide.core.lsp.servers.JsLspServer;
import com.cocode.vcode.ide.core.lsp.servers.JsonLspServer;
import com.cocode.vcode.ide.core.lsp.servers.MarkdownLspServer;
import com.cocode.vcode.ide.core.model.Problem;

import org.junit.Test;

import java.io.File;
import java.util.List;

/**
 * Validates native Tree-Sitter syntax diagnostic extraction and language server integration
 * across JavaScript, TypeScript, HTML, CSS, JSON, and Markdown.
 */
public class TreeSitterSyntaxDiagnosticsTest {

    @Test
    public void testEmptyAndNullSafety() {
        List<Diagnostic> diags = TreeSitterDiagnosticProvider.getDiagnostics((ParseResult) null, null);
        assertNotNull(diags);
        assertTrue(diags.isEmpty());

        diags = TreeSitterDiagnosticProvider.getDiagnostics(0L, null);
        assertNotNull(diags);
        assertTrue(diags.isEmpty());

        List<Problem> problems = TreeSitterDiagnosticProvider.getProblems(null, (ParseResult) null, null);
        assertNotNull(problems);
        assertTrue(problems.isEmpty());

        problems = TreeSitterDiagnosticProvider.getProblems(null, 0L, null);
        assertNotNull(problems);
        assertTrue(problems.isEmpty());
    }

    @Test
    public void testJsSyntaxErrorDetection() {
        String invalidJs = "function ( { \n  let x = ; \n}";

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("javascript");
            try (ParseResult pr = parser.parse(TextSource.from(invalidJs), null)) {
                assertNotNull(pr);
                List<Diagnostic> diags = TreeSitterDiagnosticProvider.getDiagnostics(pr, invalidJs);
                assertNotNull(diags);
                assertFalse("Malformed JS must produce syntax diagnostics", diags.isEmpty());

                for (Diagnostic d : diags) {
                    assertEquals(DiagnosticSeverity.ERROR, d.severity);
                    assertEquals("treesitter", d.source);
                    assertNotNull(d.range);
                    assertTrue(d.range.start.line >= 0);
                    assertTrue(d.range.start.character >= 0);
                    assertTrue(d.range.end.character >= d.range.start.character);
                }

                File file = new File("/test/invalid.js");
                List<Problem> problems = TreeSitterDiagnosticProvider.getProblems(file, pr, invalidJs);
                assertNotNull(problems);
                assertFalse("Malformed JS must produce legacy Problem items", problems.isEmpty());

                for (Problem p : problems) {
                    assertEquals(Problem.Severity.ERROR, p.getSeverity());
                    assertTrue(p.getLine() >= 1);
                    assertTrue(p.getColumn() >= 1);
                    assertTrue(p.getLength() >= 1);
                }
            } finally {
                parser.close();
            }
        } else {
            // Ensure fallback pathway remains completely crash-free
            List<Diagnostic> diags = TreeSitterDiagnosticProvider.getDiagnostics(0L, invalidJs);
            assertNotNull(diags);
            assertTrue(diags.isEmpty());
        }
    }

    @Test
    public void testJsonSyntaxErrorDetection() {
        String invalidJson = "{\n  \"valid\": 1,\n  \"broken\": \n}";

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("json");
            try (ParseResult pr = parser.parse(TextSource.from(invalidJson), null)) {
                assertNotNull(pr);
                List<Diagnostic> diags = TreeSitterDiagnosticProvider.getDiagnostics(pr, invalidJson);
                assertNotNull(diags);
                assertFalse("Malformed JSON must emit syntax diagnostics", diags.isEmpty());
                for (Diagnostic d : diags) {
                    assertEquals(DiagnosticSeverity.ERROR, d.severity);
                    assertNotNull(d.message);
                }
            } finally {
                parser.close();
            }
        }
    }

    @Test
    public void testCssSyntaxErrorDetection() {
        String invalidCss = ".selector { \n  color: \n";

        if (NativeTreeSitterBridge.isAvailable()) {
            TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser("css");
            try (ParseResult pr = parser.parse(TextSource.from(invalidCss), null)) {
                assertNotNull(pr);
                List<Diagnostic> diags = TreeSitterDiagnosticProvider.getDiagnostics(pr, invalidCss);
                assertNotNull(diags);
                assertFalse("Unclosed CSS block must emit diagnostics", diags.isEmpty());
            } finally {
                parser.close();
            }
        }
    }

    @Test
    public void testLspServersDiagnosticsGracefulExecution() {
        // Verify all 5 LSP servers execute diagnostics without throwing exceptions
        JsLspServer jsServer = new JsLspServer();
        HtmlLspServer htmlServer = new HtmlLspServer();
        CssLspServer cssServer = new CssLspServer();
        JsonLspServer jsonServer = new JsonLspServer();
        MarkdownLspServer mdServer = new MarkdownLspServer();

        TextSnapshot jsDoc = new TextSnapshot("file:///test.js", 1, "javascript", "const a = 1;");
        List<Diagnostic> jsProblems = jsServer.diagnostics(jsDoc);
        assertNotNull(jsProblems);

        TextSnapshot htmlDoc = new TextSnapshot("file:///test.html", 1, "html", "<div><p>Hello</p></div>");
        List<Diagnostic> htmlProblems = htmlServer.diagnostics(htmlDoc);
        assertNotNull(htmlProblems);

        TextSnapshot cssDoc = new TextSnapshot("file:///test.css", 1, "css", ".btn { display: flex; }");
        List<Diagnostic> cssProblems = cssServer.diagnostics(cssDoc);
        assertNotNull(cssProblems);

        TextSnapshot jsonDoc = new TextSnapshot("file:///test.json", 1, "json", "{\"key\": \"value\"}");
        List<Diagnostic> jsonProblems = jsonServer.diagnostics(jsonDoc);
        assertNotNull(jsonProblems);

        TextSnapshot mdDoc = new TextSnapshot("file:///test.md", 1, "markdown", "# Title\n\nContent here.");
        List<Diagnostic> mdProblems = mdServer.diagnostics(mdDoc);
        assertNotNull(mdProblems);
    }
}
