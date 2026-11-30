package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.model.Problem;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying code-keyed quick fixes in {@link LanguageServiceFacade}
 * generated directly from {@link Diagnostic#code} and {@link Diagnostic#data} payloads.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class CodeKeyedQuickFixTest {

    private LanguageServiceFacade facade;
    private DocumentStore documentStore;
    private Scheduler scheduler;

    private static final String JS_URI = "file:///workspace/src/app.js";
    private static final String CSS_URI = "file:///workspace/src/styles.css";
    private static final String HTML_URI = "file:///workspace/src/index.html";
    private static final String MD_URI = "file:///workspace/src/README.md";

    @Before
    public void setUp() {
        scheduler = Scheduler.getInstance();
        scheduler.cancelAll();
        documentStore = DocumentStore.getInstance();
        documentStore.clear();
        facade = LanguageServiceFacade.getInstance();
    }

    @After
    public void tearDown() {
        if (scheduler != null) {
            scheduler.cancelAll();
        }
    }

    @Test
    public void testUndeclaredVariableProducesAutoImportQuickFix() {
        String text = "console.log(formatDate(new Date()));\n";
        TextSnapshot snapshot = new TextSnapshot(JS_URI, 1, "javascript", text, null);

        Map<String, Object> data = new HashMap<>();
        data.put("missingSymbol", "formatDate");
        data.put("suggestedModule", "./utils.js");

        LspRange errorRange = new LspRange(new LspPosition(0, 12), new LspPosition(0, 22));
        Diagnostic diag = new Diagnostic(
                errorRange,
                DiagnosticSeverity.ERROR,
                "JS_UNDEFINED_VARIABLE",
                "javascript",
                "Cannot find name 'formatDate'.",
                null,
                data
        );

        List<CodeAction> actions = facade.generateCodeKeyedQuickFixes(JS_URI, snapshot, Collections.singletonList(diag));
        assertNotNull(actions);
        assertEquals(1, actions.size());

        CodeAction action = actions.get(0);
        assertEquals("Add import { formatDate } from './utils.js'", action.title);
        assertEquals(CodeActionKind.QUICKFIX, action.kind);
        assertTrue(action.isPreferred);

        WorkspaceEdit wsEdit = action.edit;
        assertNotNull(wsEdit);
        List<TextEdit> edits = wsEdit.changes.get(JS_URI);
        assertNotNull(edits);
        assertEquals(1, edits.size());

        TextEdit insertEdit = edits.get(0);
        assertEquals("import { formatDate } from './utils.js';\n", insertEdit.newText);
        assertEquals(0, insertEdit.range.start.line);
        assertEquals(0, insertEdit.range.start.character);
    }

    @Test
    public void testCssUnknownPropertyProducesReplacementQuickFix() {
        String text = "body {\n  colour: red;\n}\n";
        TextSnapshot snapshot = new TextSnapshot(CSS_URI, 1, "css", text, null);

        Map<String, Object> data = new HashMap<>();
        data.put("property", "colour");
        data.put("suggestedProperty", "color");

        LspRange errorRange = new LspRange(new LspPosition(1, 2), new LspPosition(1, 8));
        Diagnostic diag = new Diagnostic(
                errorRange,
                DiagnosticSeverity.WARNING,
                "CSS_UNKNOWN_PROPERTY",
                "css",
                "Unknown CSS property 'colour'",
                null,
                data
        );

        List<CodeAction> actions = facade.generateCodeKeyedQuickFixes(CSS_URI, snapshot, Collections.singletonList(diag));
        assertNotNull(actions);
        assertEquals(1, actions.size());

        CodeAction action = actions.get(0);
        assertEquals("Change to 'color'", action.title);
        assertEquals(CodeActionKind.QUICKFIX, action.kind);

        WorkspaceEdit wsEdit = action.edit;
        assertNotNull(wsEdit);
        List<TextEdit> edits = wsEdit.changes.get(CSS_URI);
        assertNotNull(edits);
        assertEquals(1, edits.size());

        TextEdit replaceEdit = edits.get(0);
        assertEquals("color", replaceEdit.newText);
        assertEquals(errorRange, replaceEdit.range);
    }

    @Test
    public void testHtmlUnclosedTagProducesInsertClosingTagQuickFix() {
        String text = "<div>\n  <p>Hello world</p>";
        TextSnapshot snapshot = new TextSnapshot(HTML_URI, 1, "html", text, null);

        Map<String, Object> data = new HashMap<>();
        data.put("tag", "div");
        data.put("unclosed", true);

        Diagnostic diag = new Diagnostic(
                new LspRange(new LspPosition(0, 0), new LspPosition(0, 5)),
                DiagnosticSeverity.ERROR,
                "HTML_UNCLOSED_TAG",
                "html",
                "Unclosed tag '<div>'",
                null,
                data
        );

        List<CodeAction> actions = facade.generateCodeKeyedQuickFixes(HTML_URI, snapshot, Collections.singletonList(diag));
        assertNotNull(actions);
        assertEquals(1, actions.size());

        CodeAction action = actions.get(0);
        assertEquals("Insert closing tag </div>", action.title);
        assertEquals(CodeActionKind.QUICKFIX, action.kind);

        WorkspaceEdit wsEdit = action.edit;
        assertNotNull(wsEdit);
        List<TextEdit> edits = wsEdit.changes.get(HTML_URI);
        assertNotNull(edits);
        assertEquals(1, edits.size());

        TextEdit insertClosing = edits.get(0);
        assertEquals("</div>\n", insertClosing.newText);
    }

    @Test
    public void testMarkdownBrokenLinkProducesCreateFileQuickFix() {
        String text = "# Readme\n\n[Guide](./docs/guide.md)\n";
        TextSnapshot snapshot = new TextSnapshot(MD_URI, 1, "markdown", text, null);

        Map<String, Object> data = new HashMap<>();
        data.put("targetPath", "./docs/guide.md");
        data.put("missingFile", true);

        Diagnostic diag = new Diagnostic(
                new LspRange(new LspPosition(2, 0), new LspPosition(2, 24)),
                DiagnosticSeverity.WARNING,
                "MD_BROKEN_LINK",
                "markdown",
                "Broken link: target file './docs/guide.md' does not exist",
                null,
                data
        );

        List<CodeAction> actions = facade.generateCodeKeyedQuickFixes(MD_URI, snapshot, Collections.singletonList(diag));
        assertNotNull(actions);
        assertEquals(1, actions.size());

        CodeAction action = actions.get(0);
        assertEquals("Create missing file './docs/guide.md'", action.title);
        assertEquals(CodeActionKind.QUICKFIX, action.kind);

        WorkspaceEdit wsEdit = action.edit;
        assertNotNull(wsEdit);
        assertFalse("WorkspaceEdit must contain the target file URI", wsEdit.changes.isEmpty());

        Map.Entry<String, List<TextEdit>> entry = wsEdit.changes.entrySet().iterator().next();
        assertTrue("Target URI must point to guide.md", entry.getKey().contains("guide.md"));
        assertEquals(1, entry.getValue().size());
        assertEquals("# guide.md\n\n", entry.getValue().get(0).newText);
    }

    @Test
    public void testDuplicateKeyProducesRemovalQuickFix() {
        String text = "const obj = {\n  foo: 1,\n  foo: 2\n};\n";
        TextSnapshot snapshot = new TextSnapshot(JS_URI, 1, "javascript", text, null);

        Map<String, Object> data = new HashMap<>();
        data.put("key", "foo");

        LspRange errorRange = new LspRange(new LspPosition(2, 2), new LspPosition(2, 8));
        Diagnostic diag = new Diagnostic(
                errorRange,
                DiagnosticSeverity.ERROR,
                "JS_DUPLICATE_KEY",
                "javascript",
                "Duplicate key 'foo'",
                null,
                data
        );

        List<CodeAction> actions = facade.generateCodeKeyedQuickFixes(JS_URI, snapshot, Collections.singletonList(diag));
        assertNotNull(actions);
        assertEquals(1, actions.size());

        CodeAction action = actions.get(0);
        assertEquals("Remove duplicate key 'foo'", action.title);
        assertEquals(CodeActionKind.QUICKFIX, action.kind);
    }

    @Test
    public void testAsyncRequestCodeActionPipeline() throws InterruptedException {
        String text = "console.log(formatDate(new Date()));\n";
        facade.didOpen(JS_URI, "javascript", 1, text);

        Map<String, Object> data = new HashMap<>();
        data.put("missingSymbol", "formatDate");
        data.put("suggestedModule", "./utils.js");

        LspRange errorRange = new LspRange(new LspPosition(0, 12), new LspPosition(0, 22));
        Diagnostic diag = new Diagnostic(
                errorRange,
                DiagnosticSeverity.ERROR,
                "JS_UNDEFINED_VARIABLE",
                "javascript",
                "Cannot find name 'formatDate'.",
                null,
                data
        );

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<List<CodeAction>> receivedActions = new AtomicReference<>();

        facade.requestCodeAction(JS_URI, errorRange, Collections.singletonList(diag), new Callback<List<CodeAction>>() {
            @Override
            public void onResult(List<CodeAction> result) {
                receivedActions.set(result);
                latch.countDown();
            }
        });

        long deadline = System.currentTimeMillis() + 3000;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            ShadowLooper.idleMainLooper();
        }
        assertTrue("Callback must be invoked within timeout", latch.await(100, TimeUnit.MILLISECONDS));

        List<CodeAction> actions = receivedActions.get();
        assertNotNull(actions);
        assertFalse(actions.isEmpty());
        assertEquals("Add import { formatDate } from './utils.js'", actions.get(0).title);
    }

    @Test
    public void testLspEditorBridgeResolvesCodeActionsWithDiagnosticDataPayload() {
        String text = "console.log(formatDate(new Date()));\n";
        facade.didOpen(JS_URI, "javascript", 1, text);

        Map<String, Object> data = new HashMap<>();
        data.put("missingSymbol", "formatDate");
        data.put("suggestedModule", "./utils.js");

        File jsFile = new File("/workspace/src/app.js");
        Problem problem = new Problem(
                jsFile,
                1,
                13,
                10,
                "Cannot find name 'formatDate'.",
                Problem.Severity.ERROR,
                "JS_UNDEFINED_VARIABLE",
                data
        );

        List<CodeAction> actions = LspEditorBridge.getCodeActionsForProblem(problem, null);
        assertNotNull("Actions must not be null", actions);
        assertEquals(1, actions.size());

        CodeAction action = actions.get(0);
        assertEquals("Add import { formatDate } from './utils.js'", action.title);
        assertEquals(CodeActionKind.QUICKFIX, action.kind);
        assertTrue(action.isPreferred);
        assertNotNull("WorkspaceEdit must not be null", action.edit);

        // Also test activeDiagnostics fallback enrichment when problem.data is null
        Problem problemWithoutData = new Problem(
                jsFile,
                1,
                13,
                10,
                "Cannot find name 'formatDate'.",
                Problem.Severity.ERROR,
                "JS_UNDEFINED_VARIABLE"
        );
        Diagnostic activeDiag = new Diagnostic(
                new LspRange(new LspPosition(0, 12), new LspPosition(0, 22)),
                DiagnosticSeverity.ERROR,
                "JS_UNDEFINED_VARIABLE",
                "javascript",
                "Cannot find name 'formatDate'.",
                null,
                data
        );
        facade.setActiveDiagnostics(JS_URI, Collections.singletonList(activeDiag));

        List<CodeAction> enrichedActions = LspEditorBridge.getCodeActionsForProblem(problemWithoutData, null);
        assertNotNull("Enriched actions must not be null", enrichedActions);
        assertEquals(1, enrichedActions.size());
        assertEquals("Add import { formatDate } from './utils.js'", enrichedActions.get(0).title);
    }
}
