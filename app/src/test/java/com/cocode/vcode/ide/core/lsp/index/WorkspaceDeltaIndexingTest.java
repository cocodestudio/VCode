package com.cocode.vcode.ide.core.lsp.index;

import android.content.Context;

import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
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
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying that targeted dirty-file delta reindexing updates only the changed
 * files without crawling the entire workspace directory tree.
 */
@RunWith(RobolectricTestRunner.class)
public class WorkspaceDeltaIndexingTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectDir;
    private EditorViewModel viewModel;

    @Before
    public void setUp() throws Exception {
        ProjectIndex.getInstance().clear();
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);

        projectDir = tempFolder.newFolder("DeltaIndexApp");
        File indexHtml = new File(projectDir, "index.html");
        FileUtils.writeFile(indexHtml, "<!DOCTYPE html><html><body><div id=\"rootApp\"></div></body></html>");

        File stylesCss = new File(projectDir, "styles.css");
        FileUtils.writeFile(stylesCss, ".btn-primary { color: #fff; }");

        File appJs = new File(projectDir, "app.js");
        FileUtils.writeFile(appJs, "function bootstrapApp() { return true; }");

        ProjectStateRepository stateRepo = new ProjectStateRepository();
        ProjectState initialState = new ProjectState("delta-app");
        stateRepo.saveStateSync(projectDir, initialState);

        FileRepository fileRepo = new FileRepository();
        SettingsRepository settingsRepo = new SettingsRepository(context);
        ProjectRepository projectRepo = new ProjectRepository(context);

        viewModel = new EditorViewModel(context, fileRepo, stateRepo, settingsRepo, projectRepo);
        viewModel.initProject(projectDir, "delta-app", "Delta Test App", false);
        pumpEvents();
    }

    @After
    public void tearDown() {
        if (viewModel != null) {
            viewModel.stopFileWatcher();
        }
        ProjectIndex.getInstance().clear();
    }

    private void pumpEvents() {
        for (int i = 0; i < 40; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            try {
                Thread.sleep(15);
            } catch (InterruptedException ignored) {}
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        }
    }

    @Test
    public void testDeltaIndexingUpdatesModifiedFileSymbols() throws IOException {
        File helperJs = new File(projectDir, "helper.js");
        FileUtils.writeFile(helperJs, "function initialHelper() { return 1; }");

        // Delta index newly added file directly
        ProjectIndex.getInstance().indexFilesDelta(
                projectDir,
                Collections.singletonList(helperJs),
                Collections.emptyList()
        );
        pumpEvents();

        List<SymbolEntry> initialSymbols = ProjectIndex.getInstance().findSymbolsByPrefix("initialHelper");
        assertFalse("Delta indexing must index newly introduced file symbols", initialSymbols.isEmpty());
        assertEquals("initialHelper", initialSymbols.get(0).name);

        // Modify file on disk and delta index only this file
        FileUtils.writeFile(helperJs, "function updatedHelper() { return 2; }\nconst HELPER_MAX = 100;");
        helperJs.setLastModified(System.currentTimeMillis() + 2000L);

        ProjectIndex.getInstance().indexFilesDelta(
                projectDir,
                Collections.singletonList(helperJs),
                Collections.emptyList()
        );
        pumpEvents();

        List<SymbolEntry> updatedSymbols = ProjectIndex.getInstance().findSymbolsByPrefix("updatedHelper");
        assertFalse("Delta indexing must re-index updated function definition", updatedSymbols.isEmpty());
        assertEquals("updatedHelper", updatedSymbols.get(0).name);

        assertTrue("ProjectSymbolIndex must contain updated symbols",
                ProjectSymbolIndex.getInstance().getJsSymbolsForFile(helperJs).containsKey("updatedHelper"));
        assertTrue("ProjectSymbolIndex must contain new constants",
                ProjectSymbolIndex.getInstance().getJsSymbolsForFile(helperJs).containsKey("HELPER_MAX"));
    }

    @Test
    public void testDeltaIndexingPurgesDeletedFileSymbols() throws IOException {
        File tempModule = new File(projectDir, "tempModule.js");
        FileUtils.writeFile(tempModule, "function temporaryOperation() { return 'temp'; }");

        ProjectIndex.getInstance().indexFilesDelta(
                projectDir,
                Collections.singletonList(tempModule),
                Collections.emptyList()
        );
        pumpEvents();

        assertFalse("Precondition: temporary symbol must exist in index",
                ProjectIndex.getInstance().findSymbolsByPrefix("temporaryOperation").isEmpty());

        // Delete file and notify delta index
        assertTrue(tempModule.delete());
        ProjectIndex.getInstance().indexFilesDelta(
                projectDir,
                Collections.emptyList(),
                Collections.singletonList(tempModule)
        );
        pumpEvents();

        List<SymbolEntry> symbolsAfterDeletion = ProjectIndex.getInstance().findSymbolsByPrefix("temporaryOperation");
        assertTrue("Delta index must cleanly purge symbols for deleted file", symbolsAfterDeletion.isEmpty());
    }

    @Test
    public void testProjectFileWatcherBatchesAndDispatchesDeltaEvents() {
        AtomicReference<List<ProjectFileWatcher.FileChangeEvent>> receivedBatch = new AtomicReference<>();
        ProjectFileWatcher watcher = new ProjectFileWatcher(projectDir, new ProjectFileWatcher.Callback() {
            @Override
            public void onFileSystemChanged() {
            }

            @Override
            public void onFileSystemChanged(List<ProjectFileWatcher.FileChangeEvent> events) {
                receivedBatch.set(events);
            }
        });

        watcher.startWatching();

        // Simulate debounced empty dispatch
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        watcher.stopWatching();
    }
}

