package com.cocode.vcode.ide.ui.editor;

import android.content.Context;

import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.utils.FileUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.IOException;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying that file creation, paste/import operations, and ProjectFileWatcher
 * events reliably notify and update the workspace symbol index.
 */
@RunWith(RobolectricTestRunner.class)
public class FileWatcherAndFileOpsIndexingTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectDir;
    private EditorViewModel viewModel;

    @Before
    public void setUp() throws Exception {
        WorkspaceIndex.getInstance().clear();
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);

        projectDir = tempFolder.newFolder("TestApp");
        File indexHtml = new File(projectDir, "index.html");
        FileUtils.writeFile(indexHtml, "<html><body><h1>Hello</h1></body></html>");

        ProjectStateRepository stateRepo = new ProjectStateRepository();
        ProjectState initialState = new ProjectState("test-app");
        stateRepo.saveStateSync(projectDir, initialState);
        ProjectStateRepository.awaitPendingWritesForTest(5_000);

        FileRepository fileRepo = new FileRepository();
        SettingsRepository settingsRepo = new SettingsRepository(context);
        ProjectRepository projectRepo = new ProjectRepository(context);

        viewModel = new EditorViewModel(context, fileRepo, stateRepo, settingsRepo, projectRepo);
        viewModel.initProject(projectDir, "test-app", "Test App", false);
        pumpEvents();
    }

    @After
    public void tearDown() {
        if (viewModel != null) {
            viewModel.stopFileWatcher();
        }
        WorkspaceIndex.getInstance().clear();
    }

    private void pumpEvents() {
        for (int i = 0; i < 60; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            try {
                Thread.sleep(20);
            } catch (InterruptedException ignored) {}
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            if (i > 10 && !WorkspaceIndexService.getInstance().isIndexing()) {
                break;
            }
        }
    }

    @Test
    public void testCreateFileUpdatesWorkspaceIndexAndProjectSymbolIndex() {
        String fileName = "utils.js";
        String content = "function calculateTotal(items) { return items.length; }\nconst TAX_RATE = 0.05;";

        viewModel.createFile(projectDir, fileName, content);
        File createdFile = new File(projectDir, fileName);
        for (int i = 0; i < 60 && !createdFile.exists(); i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            try {
                Thread.sleep(25);
            } catch (InterruptedException ignored) {}
        }
        pumpEvents();

        assertTrue("Created file must exist on disk", createdFile.exists());

        // Verify WorkspaceIndexService in-memory document snapshot was updated
        TextSnapshot doc = WorkspaceIndexService.getInstance().getDocument(createdFile.getAbsolutePath());
        assertNotNull("WorkspaceIndexService must hold live TextSnapshot for newly created file", doc);
        assertEquals(content, doc.getText());

        // Verify ProjectSymbolIndex has parsed JS symbols
        assertTrue("ProjectSymbolIndex must contain symbols for newly created file",
                WorkspaceIndex.getInstance().getJsSymbolsForFile(createdFile).containsKey("calculateTotal"));

        // Verify ProjectIndex has indexed symbols
        List<SymbolEntry> symbols = WorkspaceIndex.getInstance().findSymbolsByPrefix("calculateTotal");
        assertFalse("ProjectIndex must find symbol created via createFile", symbols.isEmpty());
        assertEquals("calculateTotal", symbols.get(0).name);
    }

    @Test
    public void testOnFileSystemChangedTriggersIncrementalIndexing() throws IOException {
        // Create file externally on disk
        File extFile = new File(projectDir, "externalService.js");
        FileUtils.writeFile(extFile, "function fetchExternalData() { return true; }");

        // Notify file system changed (simulating file watcher event)
        viewModel.onFileSystemChanged();
        pumpEvents();

        List<SymbolEntry> symbols = WorkspaceIndex.getInstance().findSymbolsByPrefix("fetchExternalData");
        assertFalse("Incremental indexing triggered by onFileSystemChanged must index external file",
                symbols.isEmpty());
        assertEquals("fetchExternalData", symbols.get(0).name);
    }

    @Test
    public void testExternalFileModificationReconciledOnFileSystemChanged() throws IOException {
        File serviceFile = new File(projectDir, "service.js");
        FileUtils.writeFile(serviceFile, "function executeServiceV1() {}");

        viewModel.onFileSystemChanged();
        pumpEvents();

        assertFalse(WorkspaceIndex.getInstance().findSymbolsByPrefix("executeServiceV1").isEmpty());

        // Modify file on disk
        FileUtils.writeFile(serviceFile, "function executeServiceV2() {}");
        serviceFile.setLastModified(System.currentTimeMillis() + 2000L);

        viewModel.onFileSystemChanged();
        pumpEvents();

        List<SymbolEntry> v2Symbols = WorkspaceIndex.getInstance().findSymbolsByPrefix("executeServiceV2");
        assertFalse("Incremental indexing must re-index modified file symbols on file system change",
                v2Symbols.isEmpty());
        assertEquals("executeServiceV2", v2Symbols.get(0).name);
    }
}
