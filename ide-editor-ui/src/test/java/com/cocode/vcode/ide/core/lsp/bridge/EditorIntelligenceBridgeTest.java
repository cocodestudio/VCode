package com.cocode.vcode.ide.core.lsp.bridge;

import android.content.Context;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.views.CodeEditText;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests exercising {@link EditorIntelligenceController}, {@link CompletionTriggerController},
 * {@link DiagnosticLaneCoordinator}, and {@link HoverAndSignatureController}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class EditorIntelligenceBridgeTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private EditorIntelligenceController controller;
    private CodeEditText editor;
    private File jsFile;

    @Before
    public void setUp() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);
        editor = new CodeEditText(context);
        editor.setFileType(FileType.JAVASCRIPT);
        jsFile = tempFolder.newFile("app.js");
        controller = new EditorIntelligenceController();
        controller.attach(editor);
        controller.setFile(jsFile);
    }

    @After
    public void tearDown() {
        DiagnosticEngine.clearLaneCache(jsFile.getAbsolutePath());
        controller.reset();
    }

    @Test
    public void testAttachDetachAndSnapshotCaching() {
        editor.setText("const x = 1;\n");
        TextSnapshot snap1 = controller.buildSnapshot();
        TextSnapshot snap2 = controller.buildSnapshot();
        assertNotNull(snap1);
        assertSame(snap1, snap2);
        assertEquals(jsFile.getAbsolutePath(), snap1.getUri());
        assertTrue(controller.isAttached());

        controller.detach();
        assertFalse(controller.isAttached());
        assertEquals(jsFile, controller.getCurrentFile());
    }

    @Test
    public void testDiagnosticShiftOnTwoPhaseReplace() {
        Problem err = new Problem(jsFile, 2, 1, 5, "err", Problem.Severity.ERROR, "E1");
        DiagnosticEngine.updateFastLane(
                jsFile.getAbsolutePath(),
                Collections.singletonList(err));

        controller.getDiagnosticCoordinator().shiftOnReplace(0, 0, 0, 1, "a\nb\n");
        assertEquals(1, DiagnosticEngine.getMergedProblems(jsFile.getAbsolutePath()).size());
        assertEquals(4, DiagnosticEngine.getMergedProblems(jsFile.getAbsolutePath()).get(0).getLine());
    }

    @Test
    public void testHoverAndSignatureProjectsHtmlEmbeddedRegions() {
        String html = "<script>\nconst n = 1;\n</script>";
        TextSnapshot htmlDoc = new TextSnapshot("index.html", 1, "html", html);
        TextSnapshot projected = controller.getHoverAndSignatureController()
                .resolveProjectedDocument(htmlDoc, new LspPosition(1, 6));
        assertNotEquals("html", projected.getLanguageId());
        assertTrue(projected.getText().contains("const n = 1;"));
    }

    @Test
    public void testCompletionTriggerHelpersAndArgumentContext() {
        assertTrue(CompletionTriggerController.isTriggerSequence('.', 'a'));
        assertTrue(CompletionTriggerController.isTriggerSequence('{', '$'));
        assertTrue(CompletionTriggerController.isInsideCallArguments("foo(bar, ", 9));
        assertTrue(CompletionTriggerController.isInsideFunctionDefinition("function foo(a", 14));
        assertFalse(CompletionTriggerController.isInsideFunctionDefinition("foo(a", 5));
    }

    @Test
    public void testSuppressiveEditOriginsNeverScheduleCompletions() {
        EditOrigin[] suppressive = {
                EditOrigin.EXTERNAL_RELOAD,
                EditOrigin.EXTERNAL_DELETE,
                EditOrigin.UNDO_REDO,
                EditOrigin.FORMAT
        };
        assertFalse(CompletionTriggerController.shouldSuppressCompletion(EditOrigin.USER_TYPING));
        assertFalse(CompletionTriggerController.shouldSuppressCompletion(EditOrigin.COMPLETION));

        editor.getContent().loadText("const v = 1;");
        controller.clearContentSyncPending();
        DebouncedJob<String> jobs = controller.getDebouncedJobs();
        CompletionTriggerController completions = controller.getCompletionController();

        for (EditOrigin origin : suppressive) {
            assertTrue("Expected suppression for " + origin,
                    CompletionTriggerController.shouldSuppressCompletion(origin));

            jobs.schedule(CompletionTriggerController.JOB_COMPLETION, 5000L, () -> {});
            assertTrue(jobs.hasPending(CompletionTriggerController.JOB_COMPLETION));
            completions.handleContentMutationCompletion(editor, origin);
            assertFalse("Pending completion should be cancelled for " + origin,
                    jobs.hasPending(CompletionTriggerController.JOB_COMPLETION));

            editor.getContent().replace(0, 0, 0, 0, " ", origin);
            assertFalse("Content mutation with " + origin + " must not schedule completion",
                    jobs.hasPending(CompletionTriggerController.JOB_COMPLETION));
        }

        editor.getContent().insert(0, 0, "x", EditOrigin.USER_TYPING);
        assertTrue("USER_TYPING mutation should schedule completion",
                jobs.hasPending(CompletionTriggerController.JOB_COMPLETION));
    }
}
