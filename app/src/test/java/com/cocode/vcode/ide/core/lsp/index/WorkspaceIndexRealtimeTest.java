package com.cocode.vcode.ide.core.lsp.index;

import android.content.Context;

import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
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
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying real-time editor keystroke indexing, immediate file creation indexing,
 * incremental paste indexing, and external file event reconciliation.
 */
@RunWith(RobolectricTestRunner.class)
public class WorkspaceIndexRealtimeTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectDir;
    private EditorViewModel viewModel;

    @Before
    public void setUp() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);

        projectDir = tempFolder.newFolder("RealtimeTestApp");
        File indexHtml = new File(projectDir, "index.html");
        FileUtils.writeFile(indexHtml, "<!DOCTYPE html><html><body><h1>Realtime</h1></body></html>");

        ProjectStateRepository stateRepo = new ProjectStateRepository();
        ProjectState initialState = new ProjectState("realtime-app");
        stateRepo.saveStateSync(projectDir, initialState);
        ProjectStateRepository.awaitPendingWritesForTest(5_000);

        FileRepository fileRepo = new FileRepository();
        SettingsRepository settingsRepo = new SettingsRepository(context);
        ProjectRepository projectRepo = new ProjectRepository(context);

        viewModel = new EditorViewModel(context, fileRepo, stateRepo, settingsRepo, projectRepo);
        viewModel.initProject(projectDir, "realtime-app", "Realtime Test App", false);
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
        for (int i = 0; i < 40; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            try {
                Thread.sleep(15);
            } catch (InterruptedException ignored) {}
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        }
    }

    @Test
    public void testEditorKeystrokeUpdatesInMemoryIndexImmediately() throws IOException {
        File scriptFile = new File(projectDir, "live.js");
        FileUtils.writeFile(scriptFile, "function initialCode() {}");

        // 1. Initial document state
        TextSnapshot initialDoc = new TextSnapshot(scriptFile.getAbsolutePath(), 1, "javascript", "function initialCode() {}");
        WorkspaceIndexService.getInstance().updateDocument(initialDoc);

        TextSnapshot retrieved = WorkspaceIndexService.getInstance().getDocument(scriptFile.getAbsolutePath());
        assertNotNull("WorkspaceIndexService must hold live document", retrieved);
        assertEquals("function initialCode() {}", retrieved.getText());

        // 2. Simulate user keystrokes typing a new function
        String liveKeystrokeText = "function liveTypingFunc(event) { return event.type; }\nconst API_URL = '/api';";
        TextSnapshot updatedDoc = new TextSnapshot(scriptFile.getAbsolutePath(), 2, "javascript", liveKeystrokeText);
        WorkspaceIndexService.getInstance().updateDocument(updatedDoc);

        TextSnapshot liveRetrieved = WorkspaceIndexService.getInstance().getDocument(scriptFile.getAbsolutePath());
        assertNotNull(liveRetrieved);
        assertEquals("In-memory document must reflect keystrokes immediately without disk save",
                liveKeystrokeText, liveRetrieved.getText());

        // 3. Verify ProjectIndex reflects live document text
        TextSnapshot projectDoc = WorkspaceIndex.getInstance().getDocument(scriptFile.getAbsolutePath());
        assertNotNull(projectDoc);
        assertTrue(projectDoc.getText().contains("liveTypingFunc"));
    }

    @Test
    public void testNewFileCreationIndexedImmediately() {
        String fileName = "analytics.js";
        String content = "function trackEvent(name) { return name; }\nfunction processEvent(event) { return true; }\nconst EVENT_CLICK = 'click';";

        viewModel.createFile(projectDir, fileName, content);
        pumpEvents();

        File createdFile = new File(projectDir, fileName);
        assertTrue(createdFile.exists());

        // Verify WorkspaceIndexService holds the live document snapshot
        TextSnapshot doc = WorkspaceIndexService.getInstance().getDocument(createdFile.getAbsolutePath());
        assertNotNull("WorkspaceIndexService must hold live TextSnapshot for newly created file", doc);
        assertEquals(content, doc.getText());

        // Verify declared symbols are immediately queryable
        List<SymbolEntry> funcSymbols = WorkspaceIndex.getInstance().findSymbolsByPrefix("trackEvent");
        assertFalse("Created file symbols must be discoverable immediately", funcSymbols.isEmpty());
        assertEquals("trackEvent", funcSymbols.get(0).name);

        List<SymbolEntry> func2Symbols = WorkspaceIndex.getInstance().findSymbolsByPrefix("processEvent");
        assertFalse("Second declared function must be discoverable immediately", func2Symbols.isEmpty());
        assertEquals("processEvent", func2Symbols.get(0).name);

        assertTrue("ProjectSymbolIndex must contain trackEvent",
                WorkspaceIndex.getInstance().getJsSymbolsForFile(createdFile).containsKey("trackEvent"));
        assertTrue("ProjectSymbolIndex must contain EVENT_CLICK",
                WorkspaceIndex.getInstance().getJsSymbolsForFile(createdFile).containsKey("EVENT_CLICK"));
    }

    @Test
    public void testFilePastedIndexedIncrementally() throws IOException {
        File subDir = new File(projectDir, "components");
        assertTrue(subDir.mkdirs());

        File buttonJs = new File(subDir, "button.js");
        FileUtils.writeFile(buttonJs, "function renderButton() { return '<button>Submit</button>'; }");

        // Trigger incremental index scan
        WorkspaceIndex.getInstance().indexProjectIncremental(projectDir);
        pumpEvents();

        List<SymbolEntry> symbols = WorkspaceIndex.getInstance().findSymbolsByPrefix("renderButton");
        assertFalse("Incrementally indexed pasted file symbols must be discoverable", symbols.isEmpty());
        assertEquals("renderButton", symbols.get(0).name);
    }

    @Test
    public void testFileWatcherReconcilesExternalFileChanges() throws IOException {
        File configFile = new File(projectDir, "config.js");
        FileUtils.writeFile(configFile, "function loadConfigV1() {}");

        viewModel.onFileSystemChanged();
        pumpEvents();

        assertFalse("External file must be indexed by file watcher event",
                WorkspaceIndex.getInstance().findSymbolsByPrefix("loadConfigV1").isEmpty());

        // External modification
        FileUtils.writeFile(configFile, "function loadConfigV2() {}");
        configFile.setLastModified(System.currentTimeMillis() + 2000L);

        viewModel.onFileSystemChanged();
        pumpEvents();

        List<SymbolEntry> v2Symbols = WorkspaceIndex.getInstance().findSymbolsByPrefix("loadConfigV2");
        assertFalse("Modified file must have updated symbols after file watcher event", v2Symbols.isEmpty());
        assertEquals("loadConfigV2", v2Symbols.get(0).name);
    }

    @Test
    public void testIncrementalIndexingDoesNotTriggerProgressListeners() {
        java.util.concurrent.atomic.AtomicBoolean progressTriggered = new java.util.concurrent.atomic.AtomicBoolean(false);
        IndexingProgressListener listener = new IndexingProgressListener() {
            @Override
            public void onIndexingStarted(int totalFiles) {
                progressTriggered.set(true);
            }

            @Override
            public void onIndexingProgress(int processed, int total, String currentFile) {
                progressTriggered.set(true);
            }

            @Override
            public void onIndexingCompleted(int totalSymbols, long durationMs) {
                progressTriggered.set(true);
            }

            @Override
            public void onIndexingError(Throwable error) {
                progressTriggered.set(true);
            }
        };

        WorkspaceIndexService.getInstance().addProgressListener(listener);
        try {
            WorkspaceIndexService.getInstance().indexProjectIncremental(projectDir);
            pumpEvents();
            assertFalse("Incremental indexing during code edits must remain silent and never trigger progress listeners",
                    progressTriggered.get());
        } finally {
            WorkspaceIndexService.getInstance().removeProgressListener(listener);
        }
    }

    @Test
    public void testKeystrokesPreserveSymbolsUntilDebounceAndDoNotFlushSegmentsUntilSave() throws Exception {
        File liveFile = new File(projectDir, "debounce_live.js");
        String v1 = "export function stableAlpha() { return 1; }";
        FileUtils.writeFile(liveFile, v1);

        // Save/index initial version so baseline segment is on disk
        WorkspaceIndexService.getInstance().updateDocument(new TextSnapshot(liveFile.getAbsolutePath(), 1, "javascript", v1));
        WorkspaceIndexService.getInstance().onFileSaved(liveFile.getAbsolutePath());
        pumpEvents();

        assertTrue("Baseline symbol must be present before edits",
                WorkspaceIndexService.getInstance().getJsSymbolsForFile(liveFile).containsKey("stableAlpha"));

        File cacheDir = WorkspaceStoragePaths.symbolStoreDir(projectDir);
        File[] segmentsBeforeEdit = cacheDir.listFiles((dir, name) -> name.startsWith("seg_") && name.endsWith(".bin"));
        int segCountBefore = segmentsBeforeEdit != null ? segmentsBeforeEdit.length : 0;

        // Simulate keystroke edit: symbols must NOT disappear synchronously before the 150ms debounce runs
        String v2 = "export function stableAlpha() { return 1; }\nexport function typedBeta() { return 2; }";
        WorkspaceIndexService.getInstance().updateDocument(new TextSnapshot(liveFile.getAbsolutePath(), 2, "javascript", v2));

        // Immediately at t=0ms, previous symbol must still be intact (no disappearing symbol flash)
        assertTrue("Previous symbol must not be wiped synchronously on keystroke",
                WorkspaceIndexService.getInstance().getJsSymbolsForFile(liveFile).containsKey("stableAlpha"));
        assertFalse("Inverted index must retain previous symbol synchronously until background swap",
                WorkspaceIndex.getInstance().findSymbolsByPrefix("stableAlpha").isEmpty());

        // Wait > 150ms for debounced CPU symbol extraction and atomic swap
        Thread.sleep(240);
        pumpEvents();

        assertTrue("Previous symbol must remain after atomic swap",
                WorkspaceIndexService.getInstance().getJsSymbolsForFile(liveFile).containsKey("stableAlpha"));
        assertTrue("Newly typed symbol must be available in memory after 150ms debounce",
                WorkspaceIndexService.getInstance().getJsSymbolsForFile(liveFile).containsKey("typedBeta"));

        // Verify no new .bin segment was flushed to disk during unsaved keystroke edits
        File[] segmentsAfterEdit = cacheDir.listFiles((dir, name) -> name.startsWith("seg_") && name.endsWith(".bin"));
        int segCountAfterEdit = segmentsAfterEdit != null ? segmentsAfterEdit.length : 0;
        assertEquals("Keystroke edits must not flush new .bin segments to disk before file save",
                segCountBefore, segCountAfterEdit);

        // Now save the file to disk and verify onFileSaved flushes the updated segment
        FileUtils.writeFile(liveFile, v2);
        liveFile.setLastModified(System.currentTimeMillis() + 2000L);
        WorkspaceIndexService.getInstance().onFileSaved(liveFile.getAbsolutePath());
        pumpEvents();

        List<SymbolEntry> persisted = WorkspaceIndex.getInstance().findSymbolsByPrefix("typedBeta");
        assertFalse("Saved file symbols must be persisted and queryable after onFileSaved", persisted.isEmpty());
    }
}
