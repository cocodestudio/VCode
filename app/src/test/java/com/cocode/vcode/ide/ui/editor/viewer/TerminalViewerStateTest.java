package com.cocode.vcode.ide.ui.editor.viewer;

import android.content.Context;
import android.widget.FrameLayout;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.terminal.TerminalEmulator;
import com.cocode.vcode.ide.core.terminal.TerminalSession;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;

import org.json.JSONArray;
import org.json.JSONObject;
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
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.data.repository.SettingsRepository;

/**
 * Validates terminal virtual state serialization, deserialization,
 * and property mutation decoupled from monitor locking to ensure
 * Android 16 ART verifier compliance.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30)
public class TerminalViewerStateTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context context;
    private File projectRoot;
    private File subDir;
    private TestEditorViewModel viewModel;
    private TerminalViewer viewer;

    private static class TestEditorViewModel extends EditorViewModel {
        private final File projectRoot;
        boolean dirtyNotified = false;
        boolean autoSaveTriggered = false;

        public TestEditorViewModel(Context context, File projectRoot) {
            super(context, new FileRepository(), new ProjectStateRepository(),
                    new SettingsRepository(context), new ProjectRepository(context));
            this.projectRoot = projectRoot;
        }

        @Override
        public File getProjectRoot() {
            return projectRoot;
        }

        @Override
        public void notifyFileDirtyStatusChanged() {
            dirtyNotified = true;
        }

        @Override
        public void triggerAutoSave() {
            autoSaveTriggered = true;
        }
    }

    @Before
    public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        context.setTheme(com.cocode.vcode.ide.R.style.Theme_VCode);
        projectRoot = tempFolder.newFolder("TerminalWorkspace");
        subDir = new File(projectRoot, "src/main");
        assertTrue(subDir.mkdirs());

        viewModel = new TestEditorViewModel(context, projectRoot);

        viewer = new TerminalViewer();
        FrameLayout parent = new FrameLayout(context);
        viewer.getView(context, parent);
    }

    @After
    public void tearDown() {
        if (viewer != null) {
            viewer.destroy();
        }
    }

    private TerminalSession getViewerSession(TerminalViewer viewer) throws Exception {
        Field field = TerminalViewer.class.getDeclaredField("session");
        field.setAccessible(true);
        return (TerminalSession) field.get(viewer);
    }

    @Test
    public void testLoadStateFromVirtualFileRestoresSessionState() throws Exception {
        JSONObject state = new JSONObject();
        JSONArray histArray = new JSONArray();
        histArray.put("git status");
        histArray.put("ls -la");
        histArray.put("npm run build");
        state.put("history", histArray);
        state.put("cwd", "src/main");
        state.put("buffer", "build complete\n$ ");

        File virtualFile = new File(projectRoot, "terminal.terminal");
        EditorFile editorFile = new EditorFile("term_1", virtualFile, state.toString(), FileType.TERMINAL);

        viewer.bindFile(editorFile, viewModel);
        TerminalSession session = getViewerSession(viewer);

        assertNotNull("Session should be initialized after bindFile", session);

        List<String> history = session.getHistory();
        assertEquals(3, history.size());
        assertEquals("git status", history.get(0));
        assertEquals("ls -la", history.get(1));
        assertEquals("npm run build", history.get(2));

        assertEquals(subDir.getAbsolutePath(), session.getCurrentDir().getAbsolutePath());
    }

    @Test
    public void testLoadStateWithMalformedOrEmptyJsonDoesNotThrow() throws Exception {
        File virtualFile = new File(projectRoot, "terminal.terminal");
        EditorFile editorFile = new EditorFile("term_2", virtualFile, "{bad json content", FileType.TERMINAL);

        viewer.bindFile(editorFile, viewModel);
        TerminalSession session = getViewerSession(viewer);
        assertNotNull(session);

        Method loadMethod = TerminalViewer.class.getDeclaredMethod("loadStateFromVirtualFile", String.class);
        loadMethod.setAccessible(true);

        loadMethod.invoke(viewer, (String) null);
        loadMethod.invoke(viewer, "");
        loadMethod.invoke(viewer, "   ");
        loadMethod.invoke(viewer, "{}");
        loadMethod.invoke(viewer, "{\"cwd\":\"nonexistent/dir/path\"}");
        loadMethod.invoke(viewer, "{\"history\":[\"valid_command\"]}");

        List<String> history = session.getHistory();
        assertEquals(1, history.size());
        assertEquals("valid_command", history.get(0));
    }

    @Test
    public void testSaveStateToVirtualFileSerializesSessionCleanly() throws Exception {
        File virtualFile = new File(projectRoot, "terminal.terminal");
        EditorFile editorFile = new EditorFile("term_3", virtualFile, "", FileType.TERMINAL);

        viewer.bindFile(editorFile, viewModel);
        TerminalSession session = getViewerSession(viewer);
        assertNotNull(session);

        session.setHistory(Arrays.asList("echo 1", "echo 2"));
        session.setCurrentDir(subDir);
        session.getEmulator().appendOutput("output line\n");

        viewer.flushContentToViewModel();

        String serialized = editorFile.getContent();
        assertNotNull(serialized);
        assertFalse(serialized.isEmpty());

        JSONObject parsed = new JSONObject(serialized);
        assertTrue(parsed.has("history"));
        JSONArray historyArray = parsed.getJSONArray("history");
        assertEquals(2, historyArray.length());
        assertEquals("echo 1", historyArray.getString(0));
        assertEquals("echo 2", historyArray.getString(1));

        assertTrue(parsed.has("cwd"));
        assertEquals("src/main", parsed.getString("cwd").replace('\\', '/'));

        assertTrue(parsed.has("buffer"));
        assertTrue(parsed.getString("buffer").contains("output line"));

        assertTrue(editorFile.isDirty());
        assertTrue("ViewModel dirty status must be notified", viewModel.dirtyNotified);
        assertTrue("ViewModel auto save must be triggered", viewModel.autoSaveTriggered);
    }

    @Test
    public void testCleanTrailingPromptLogic() throws Exception {
        Method cleanMethod = TerminalViewer.class.getDeclaredMethod("cleanTrailingPrompt", String.class);
        cleanMethod.setAccessible(true);

        String result1 = (String) cleanMethod.invoke(viewer, "Line 1\nLine 2\nuser@host:~$ ");
        assertEquals("Line 1\nLine 2", result1);

        String result2 = (String) cleanMethod.invoke(viewer, "user@host:~# ");
        assertEquals("", result2);

        String result3 = (String) cleanMethod.invoke(viewer, "Standard output line");
        assertEquals("Standard output line", result3);
    }

    @Test
    public void testTerminalSessionAndEmulatorSettersConcurrency() throws Exception {
        TerminalSession session = new TerminalSession(context, projectRoot);
        TerminalEmulator emulator = session.getEmulator();

        int threadCount = 8;
        int iterations = 200;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch latch = new CountDownLatch(threadCount);
        AtomicBoolean errorDetected = new AtomicBoolean(false);

        for (int i = 0; i < threadCount; i++) {
            final int threadIndex = i;
            executor.submit(() -> {
                try {
                    for (int j = 0; j < iterations; j++) {
                        List<String> cmds = new ArrayList<>();
                        cmds.add("cmd_" + threadIndex + "_" + j);
                        session.setHistory(cmds);
                        session.setCurrentDir(threadIndex % 2 == 0 ? subDir : projectRoot);
                        session.setInitialBuffer("buf_" + j);
                        session.setWindowSize(80 + (j % 20), 24 + (j % 10));
                        session.setCtrlActive(j % 2 == 0);
                        session.setAltActive(j % 2 != 0);

                        boolean ctrl = session.isCtrlActive();
                        boolean alt = session.isAltActive();

                        emulator.setColumns(80 + (j % 20));
                        emulator.setRows(24 + (j % 10));
                        emulator.setDarkTheme(j % 2 == 0);
                        emulator.setCprListener(response -> {});

                        int cols = emulator.getColumns();
                        int rows = emulator.getRows();
                        if (cols <= 0 || rows <= 0) {
                            errorDetected.set(true);
                        }
                    }
                } catch (Throwable t) {
                    errorDetected.set(true);
                } finally {
                    latch.countDown();
                }
            });
        }

        boolean finished = latch.await(10, TimeUnit.SECONDS);
        executor.shutdown();
        assertTrue("All concurrent operations should complete in time", finished);
        assertFalse("No concurrency or monitor errors should occur", errorDetected.get());
    }
}

