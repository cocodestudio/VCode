package com.cocode.vcode.ide.data.repository;

import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.ui.editor.TabSessionCoordinator;
import com.cocode.vcode.ide.utils.FileUtils;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies that {@link ProjectStateRepository#saveStateSync} and
 * {@link TabSessionCoordinator#onStopSync} offload persistence to the serialized background
 * queue without losing dirty-file or session state data.
 */
@RunWith(RobolectricTestRunner.class)
public class ProjectStatePersistenceGuardTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectDir;
    private ProjectStateRepository stateRepo;

    @Before
    public void setUp() throws Exception {
        File projectsRoot = tempFolder.newFolder("VCodeProjects");
        projectDir = new File(projectsRoot, "GuardProject");
        assertTrue(projectDir.mkdirs());
        stateRepo = new ProjectStateRepository();
    }

    @Test
    public void snapshotStateDetachesMutableCollections() {
        ProjectState original = new ProjectState("p1");
        original.setOpenFilePaths(Collections.singletonList("a.js"));
        original.setCursorFor("a.js", 10);
        original.setScrollFor("a.js", 20);
        original.setPreviewStateFor("a.js", true);
        original.setVirtualFile("v.api", "{}");

        ProjectState snapshot = ProjectStateRepository.snapshotState(original);
        original.getOpenFilePaths().add("b.js");
        original.setCursorFor("a.js", 99);
        original.setVirtualFile("v.api", "{\"changed\":true}");

        assertEquals(1, snapshot.getOpenFilePaths().size());
        assertEquals(10, snapshot.getCursorFor("a.js"));
        assertEquals(20, snapshot.getScrollFor("a.js"));
        assertTrue(snapshot.getPreviewStateFor("a.js"));
        assertEquals("{}", snapshot.getVirtualFile("v.api"));
    }

    @Test
    public void onStopSyncPersistsDirtyFileOnBackgroundQueueWithoutLosingNewerEdits() throws Exception {
        File jsFile = new File(projectDir, "main.js");
        FileUtils.writeFile(jsFile, "const v = 1;\n");

        EditorFile ef = new EditorFile("id-main", jsFile, "const v = 2;\n", FileType.JAVASCRIPT);
        ef.setDirty(true);

        MutableLiveData<List<EditorFile>> openFiles = new MutableLiveData<>(new ArrayList<>(Collections.singletonList(ef)));
        AppSettings settings = new AppSettings();
        settings.autoSave = true;

        TabSessionCoordinator coordinator = new TabSessionCoordinator(
                RuntimeEnvironment.getApplication(),
                new FileRepository(),
                stateRepo,
                new ProjectRepository(RuntimeEnvironment.getApplication()),
                openFiles,
                new MutableLiveData<>(0),
                new MutableLiveData<>(),
                new MutableLiveData<>(),
                new MutableLiveData<>(false),
                new MutableLiveData<>(),
                new TabSessionCoordinator.Host() {
                    @Override public AppSettings getCurrentSettings() { return settings; }
                    @Override public void refreshGitStatuses() {}
                    @Override public void recalculateActiveDiagnostics(String filePath) {}
                    @Override public void flushSettingsSaves() {}
                }
        );

        coordinator.initProject(projectDir, "guard-proj", false, true, EditorFile.ExternalWriteMode.DIRECT_FILE);
        openFiles.setValue(new ArrayList<>(Collections.singletonList(ef)));
        coordinator.onStopSync();

        assertTrue("Pending background writes must complete promptly",
                ProjectStateRepository.awaitPendingWritesForTest(5_000));
        ShadowLooper.idleMainLooper();

        assertEquals("const v = 2;\n", FileUtils.readFileExact(jsFile));
        assertFalse("Unmodified dirty flag should be cleared after background save completes", ef.isDirty());
    }

    @Test
    public void saveStateSyncFromMainThreadCompletesViaAsyncQueue() {
        ProjectState state = new ProjectState("guard-main");
        state.setOpenFilePaths(Collections.singletonList("index.html"));
        state.setCursorFor("index.html", 42);

        stateRepo.saveStateSync(projectDir, state, false);
        assertTrue(ProjectStateRepository.awaitPendingWritesForTest(5_000));

        ProjectState loaded = stateRepo.loadStateSync(projectDir, "guard-main", false);
        assertEquals(Collections.singletonList("index.html"), loaded.getOpenFilePaths());
        assertEquals(42, loaded.getCursorFor("index.html"));
    }
}
