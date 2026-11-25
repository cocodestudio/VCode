package com.cocode.vcode.ide.data.watcher;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowLooper;

import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.utils.FileUtils;

import org.junit.After;

import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class ProjectFileWatcherTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;

    @Before
    public void setUp() throws Exception {
        WorkspaceIndexService.getInstance().clear();
        projectRoot = tempFolder.newFolder("TestWorkspace");
        new File(projectRoot, "src").mkdirs();
        new File(projectRoot, ".git").mkdirs();
        new File(projectRoot, ".vcode").mkdirs();
    }

    @After
    public void tearDown() {
        WorkspaceIndexService.getInstance().clear();
    }

    @Test
    public void testWatcherStartsAndStops() {
        AtomicInteger eventCount = new AtomicInteger(0);
        ProjectFileWatcher watcher = new ProjectFileWatcher(projectRoot, eventCount::incrementAndGet);

        assertFalse(watcher.isWatching());
        watcher.startWatching();
        assertTrue(watcher.isWatching());

        watcher.stopWatching();
        assertFalse(watcher.isWatching());
    }

    @Test
    public void testWatcherDebounceExecution() {
        AtomicInteger eventCount = new AtomicInteger(0);
        ProjectFileWatcher watcher = new ProjectFileWatcher(projectRoot, eventCount::incrementAndGet);

        watcher.startWatching();

        // Simulate looper idle
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(0, eventCount.get());

        watcher.stopWatching();
    }

    @Test
    public void testIgnoredDirectoriesAndPauseResumeDeltaDispatch() throws Exception {
        // Strictly ignored directory names: .git, node_modules, .vcode, .gradle, build, dist
        assertTrue(ProjectFileWatcher.isIgnoredDirectoryName(".git"));
        assertTrue(ProjectFileWatcher.isIgnoredDirectoryName("node_modules"));
        assertTrue(ProjectFileWatcher.isIgnoredDirectoryName(".vcode"));
        assertTrue(ProjectFileWatcher.isIgnoredDirectoryName(".gradle"));
        assertTrue(ProjectFileWatcher.isIgnoredDirectoryName("build"));
        assertTrue(ProjectFileWatcher.isIgnoredDirectoryName("dist"));
        assertFalse(ProjectFileWatcher.isIgnoredDirectoryName("src"));

        assertTrue(ProjectFileWatcher.containsIgnoredDirectory(new File(projectRoot, "node_modules/pkg/index.js"), projectRoot));
        assertTrue(ProjectFileWatcher.containsIgnoredDirectory(new File(projectRoot, "build/outputs/app.js"), projectRoot));
        assertTrue(ProjectFileWatcher.containsIgnoredDirectory(new File(projectRoot, "dist/bundle.js"), projectRoot));
        assertFalse(ProjectFileWatcher.containsIgnoredDirectory(new File(projectRoot, "src/index.js"), projectRoot));

        // Verify pauseWatching() and resumeWatching() trigger a single deterministic delta index
        File srcFile = new File(projectRoot, "src/bulk.js");
        File ignoredDistFile = new File(projectRoot, "dist/ignored.js");
        new File(projectRoot, "dist").mkdirs();

        AtomicReference<List<ProjectFileWatcher.FileChangeEvent>> dispatchedEvents = new AtomicReference<>();
        ProjectFileWatcher watcher = new ProjectFileWatcher(projectRoot, new ProjectFileWatcher.Callback() {
            @Override
            public void onFileSystemChanged() {}

            @Override
            public void onFileSystemChanged(List<ProjectFileWatcher.FileChangeEvent> events) {
                dispatchedEvents.set(events);
            }
        });

        watcher.startWatching();
        assertFalse(watcher.isPaused());

        watcher.pauseWatching();
        assertTrue(watcher.isPaused());

        // Write files during paused bulk operation
        FileUtils.writeFile(srcFile, "export function bulkCheckedOutFn() {}");
        srcFile.setLastModified(System.currentTimeMillis() + 2000L);
        FileUtils.writeFile(ignoredDistFile, "export function shouldBeIgnored() {}");
        ignoredDistFile.setLastModified(System.currentTimeMillis() + 2000L);

        // No events should be dispatched while paused
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertEquals(null, dispatchedEvents.get());

        // Resume triggers single deterministic delta update for non-ignored files
        watcher.resumeWatching();
        assertFalse(watcher.isPaused());
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline
                && !hasExport(WorkspaceIndexService.getInstance().getJsFileExports(srcFile.getAbsolutePath()), "bulkCheckedOutFn")) {
            Thread.sleep(20);
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        }

        assertTrue("Delta index on resume must index src/bulk.js",
                hasExport(WorkspaceIndexService.getInstance().getJsFileExports(srcFile.getAbsolutePath()), "bulkCheckedOutFn"));
        assertFalse("Ignored dist/ directory must not be indexed",
                hasExport(WorkspaceIndexService.getInstance().getJsFileExports(ignoredDistFile.getAbsolutePath()), "shouldBeIgnored"));

        watcher.stopWatching();
    }

    private static boolean hasExport(List<CompletionItem> items, String symbolName) {
        if (items == null) return false;
        for (CompletionItem item : items) {
            if (symbolName.equals(item.getLabel()) || symbolName.equals(item.getEffectiveInsertText())) {
                return true;
            }
        }
        return false;
    }
}
