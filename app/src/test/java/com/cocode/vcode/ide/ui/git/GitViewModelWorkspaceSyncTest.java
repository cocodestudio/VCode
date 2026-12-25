package com.cocode.vcode.ide.ui.git;

import android.content.Context;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.views.CodeEditText;

import org.eclipse.jgit.api.Git;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Integration tests covering GitViewModel post-mutation synchronization after checkout, pull,
 * stashPop, and reset across DocumentStore snapshots, DefaultVirtualFileSystem disk reads,
 * active CodeEditText views, and WorkspaceIndexService delta indexing.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class GitViewModelWorkspaceSyncTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private GitViewModel gitViewModel;
    private CodeEditText activeEditor;

    @Before
    public void setUp() {
        closeAllOpenDocuments();
        WorkspaceIndex.getInstance().clear();
        WorkspaceIndexService.getInstance().clear();
        Context context = RuntimeEnvironment.getApplication();
        context.setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);
        DefaultVirtualFileSystem.getInstance().setSafContentPort(
                new com.cocode.vcode.ide.platform.AndroidSafContentPort(context));
        gitViewModel = new GitViewModel(RuntimeEnvironment.getApplication());
    }

    @After
    public void tearDown() {
        drainIoAndIndexExecutors();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        if (activeEditor != null) {
            activeEditor.unregisterActiveEditor();
            activeEditor = null;
        }
        closeAllOpenDocuments();
        WorkspaceIndex.getInstance().clear();
        WorkspaceIndexService.getInstance().clear();
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
    }

    @Test
    public void documentStore_getOpenDocumentPaths_reflectsOpenAndClosedDocuments() throws Exception {
        File dir = tempFolder.newFolder("open-paths-repo");
        File a = new File(dir, "a.js");
        File b = new File(dir, "b.js");
        FileUtils.writeFile(a, "const a = 1;");
        FileUtils.writeFile(b, "const b = 2;");

        DocumentStore store = DocumentStore.getInstance();
        store.openDocument(a.getAbsolutePath(), "javascript", 1, "const a = 1;");
        store.openDocument(b.getAbsolutePath(), "javascript", 1, "const b = 2;");

        Collection<String> openPaths = store.getOpenDocumentPaths();
        assertEquals(2, openPaths.size());
        assertTrue(openPaths.contains(UriNormalizer.normalize(a.getAbsolutePath())));
        assertTrue(openPaths.contains(UriNormalizer.normalize(b.getAbsolutePath())));

        store.closeDocument(a.getAbsolutePath());
        openPaths = store.getOpenDocumentPaths();
        assertEquals(1, openPaths.size());
        assertFalse(openPaths.contains(UriNormalizer.normalize(a.getAbsolutePath())));
    }

    @Test
    public void checkoutBranch_reloadsOpenBuffersRefreshesActiveEditorAndDeltaIndexes() throws Exception {
        File repoDir = tempFolder.newFolder("checkout-sync-repo");
        File appJs = new File(repoDir, "app.js");
        File obsoleteJs = new File(repoDir, "obsolete.js");

        String mainContent = "function mainOnlySymbol() { return 'main'; }";
        String obsoleteContent = "function removedOnFeature() { return 0; }";
        String featureContent = "function featureBranchSymbol() { return 'feature'; }";
        String newFeatureHelper = "function freshFeatureHelper() { return 42; }";

        FileUtils.writeFile(appJs, mainContent);
        FileUtils.writeFile(obsoleteJs, obsoleteContent);

        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial main commit").setAuthor("Dev", "dev@example.com").call();

            git.checkout().setCreateBranch(true).setName("feature").call();
            FileUtils.writeFile(appJs, featureContent);
            File helperJs = new File(repoDir, "helper.js");
            FileUtils.writeFile(helperJs, newFeatureHelper);
            git.rm().addFilepattern("obsolete.js").call();
            git.add().addFilepattern("app.js").addFilepattern("helper.js").call();
            git.commit().setMessage("Feature changes").setAuthor("Dev", "dev@example.com").call();

            git.checkout().setName("main").call();
        }

        indexProjectBlocking(repoDir);
        assertTrue(hasProjectSymbol("mainOnlySymbol"));
        assertTrue(hasProjectSymbol("removedOnFeature"));

        openBufferAndAttachEditor(appJs, mainContent);
        DocumentStore.getInstance().openDocument(obsoleteJs.getAbsolutePath(), "javascript", 1, obsoleteContent);

        gitViewModel.initRepo(repoDir, "main");
        pumpGitAndIndexTasks();

        gitViewModel.checkoutBranch("feature");
        pumpGitAndIndexTasks();

        TextSnapshot updatedSnapshot = DocumentStore.getInstance().getSnapshot(appJs.getAbsolutePath());
        assertNotNull("DocumentStore snapshot for open file must still exist", updatedSnapshot);
        assertEquals(featureContent, updatedSnapshot.getText().toString());
        assertFalse("File deleted on target branch must be closed from DocumentStore",
                DocumentStore.getInstance().isDocumentOpen(obsoleteJs.getAbsolutePath()));
        assertEquals("Live CodeEditText view must refresh to target branch text",
                featureContent, activeEditor.getTextAsString());

        assertTrue("Modified branch file must be delta-indexed", hasProjectSymbol("featureBranchSymbol"));
        assertTrue("Newly checked-out file must be delta-indexed", hasProjectSymbol("freshFeatureHelper"));
        assertFalse("Old branch symbol must be evicted from index", hasProjectSymbol("mainOnlySymbol"));
        assertFalse("Deleted branch file symbol must be evicted from index", hasProjectSymbol("removedOnFeature"));
    }

    @Test
    public void pull_updatesOpenBuffersActiveEditorAndClosedFileDeltaIndexFromRemote() throws Exception {
        File remoteBareDir = tempFolder.newFolder("remote-origin.git");
        Git.init().setDirectory(remoteBareDir).setBare(true).call().close();

        File seedDir = tempFolder.newFolder("seed-clone");
        String initialApp = "function localBeforePull() { return 1; }";
        String initialClosedLib = "function oldLibHelper() { return 'old'; }";
        String pulledApp = "function remotePulledSymbol() { return 2; }";
        String pulledClosedLib = "function newRemoteLibHelper() { return 'new'; }";

        try (Git seed = Git.cloneRepository()
                .setURI(remoteBareDir.toURI().toString())
                .setDirectory(seedDir)
                .call()) {
            FileUtils.writeFile(new File(seedDir, "app.js"), initialApp);
            FileUtils.writeFile(new File(seedDir, "lib.js"), initialClosedLib);
            seed.add().addFilepattern(".").call();
            seed.commit().setMessage("Base commit").setAuthor("Dev", "dev@example.com").call();
            seed.branchRename().setNewName("main").call();
            seed.push().setRemote("origin").add("main").call();
        }

        File localRepoDir = tempFolder.newFolder("local-clone");
        Git.cloneRepository()
                .setURI(remoteBareDir.toURI().toString())
                .setDirectory(localRepoDir)
                .setBranch("main")
                .call()
                .close();

        File peerDir = tempFolder.newFolder("peer-clone");
        try (Git peer = Git.cloneRepository()
                .setURI(remoteBareDir.toURI().toString())
                .setDirectory(peerDir)
                .setBranch("main")
                .call()) {
            FileUtils.writeFile(new File(peerDir, "app.js"), pulledApp);
            FileUtils.writeFile(new File(peerDir, "lib.js"), pulledClosedLib);
            peer.add().addFilepattern(".").call();
            peer.commit().setMessage("Upstream update").setAuthor("Peer", "peer@example.com").call();
            peer.push().setRemote("origin").add("main").call();
        }

        indexProjectBlocking(localRepoDir);
        assertTrue(hasProjectSymbol("localBeforePull"));
        assertTrue(hasProjectSymbol("oldLibHelper"));

        File localAppJs = new File(localRepoDir, "app.js");
        openBufferAndAttachEditor(localAppJs, initialApp);

        gitViewModel.initRepo(localRepoDir, "main");
        pumpGitAndIndexTasks();

        gitViewModel.pull(remoteBareDir.toURI().toString(), "", "main");
        pumpGitAndIndexTasks();

        TextSnapshot snapshot = DocumentStore.getInstance().getSnapshot(localAppJs.getAbsolutePath());
        assertNotNull(snapshot);
        assertEquals(pulledApp, snapshot.getText().toString());
        assertEquals(pulledApp, activeEditor.getTextAsString());

        assertTrue("Open pulled file symbols must be delta-indexed", hasProjectSymbol("remotePulledSymbol"));
        assertTrue("Closed pulled file symbols must also be delta-indexed", hasProjectSymbol("newRemoteLibHelper"));
        assertFalse("Superseded local symbol must be evicted", hasProjectSymbol("localBeforePull"));
        assertFalse("Superseded closed lib symbol must be evicted", hasProjectSymbol("oldLibHelper"));
    }

    @Test
    public void stashPop_reloadsOpenBufferRefreshesActiveEditorAndDeltaIndexes() throws Exception {
        File repoDir = tempFolder.newFolder("stash-pop-sync-repo");
        File appJs = new File(repoDir, "app.js");
        String baseText = "function stashBaselineFn() { return 0; }";
        String stashedText = "function stashedFeatureFn() { return 99; }";

        FileUtils.writeFile(appJs, baseText);
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Baseline").setAuthor("Dev", "dev@example.com").call();

            FileUtils.writeFile(appJs, stashedText);
            git.stashCreate().setWorkingDirectoryMessage("WIP stashed feature").call();
        }

        indexProjectBlocking(repoDir);
        assertTrue(hasProjectSymbol("stashBaselineFn"));

        openBufferAndAttachEditor(appJs, baseText);

        gitViewModel.initRepo(repoDir, "main");
        pumpGitAndIndexTasks();

        gitViewModel.stashPop(0);
        pumpGitAndIndexTasks();

        TextSnapshot snapshot = DocumentStore.getInstance().getSnapshot(appJs.getAbsolutePath());
        assertNotNull(snapshot);
        assertEquals(stashedText, snapshot.getText().toString());
        assertEquals(stashedText, activeEditor.getTextAsString());
        assertTrue("Popped stash changes must be dropped from stash list",
                gitViewModel.getStashes().getValue() == null || gitViewModel.getStashes().getValue().isEmpty());
        assertTrue("Popped stash symbol must be delta-indexed", hasProjectSymbol("stashedFeatureFn"));
        assertFalse("Superseded baseline symbol must be evicted", hasProjectSymbol("stashBaselineFn"));
    }

    @Test
    public void reset_hardReset_reloadsBufferFromVfsRefreshesEditorAndDeltaIndexes() throws Exception {
        File repoDir = tempFolder.newFolder("reset-sync-repo");
        File appJs = new File(repoDir, "app.js");
        String commitOneText = "function resetTargetV1() { return 1; }";
        String commitTwoText = "function abandonedV2Symbol() { return 2; }";

        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            FileUtils.writeFile(appJs, commitOneText);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Commit v1").setAuthor("Dev", "dev@example.com").call();

            FileUtils.writeFile(appJs, commitTwoText);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Commit v2").setAuthor("Dev", "dev@example.com").call();
        }

        indexProjectBlocking(repoDir);
        assertTrue(hasProjectSymbol("abandonedV2Symbol"));

        openBufferAndAttachEditor(appJs, commitTwoText);

        gitViewModel.initRepo(repoDir, "main");
        pumpGitAndIndexTasks();

        gitViewModel.hardReset("HEAD~1");
        pumpGitAndIndexTasks();

        TextSnapshot snapshot = DocumentStore.getInstance().getSnapshot(appJs.getAbsolutePath());
        assertNotNull(snapshot);
        assertEquals(commitOneText, snapshot.getText().toString());
        assertEquals(commitOneText, activeEditor.getTextAsString());
        assertTrue("Target commit symbol must be delta-indexed after reset", hasProjectSymbol("resetTargetV1"));
        assertFalse("Removed commit symbol must be evicted after reset", hasProjectSymbol("abandonedV2Symbol"));
    }

    @Test
    public void checkoutBranch_deletedOpenFile_clearsDiagnosticEngineAndLeavesDocumentClosed() throws Exception {
        File repoDir = tempFolder.newFolder("deleted-file-sync-repo");
        File keepJs = new File(repoDir, "keep.js");
        File deletedOnBranchJs = new File(repoDir, "to_delete.js");

        String keepContent = "function keepMe() { return true; }";
        String deleteContent = "function willBeDeleted() { return false; }";

        FileUtils.writeFile(keepJs, keepContent);
        FileUtils.writeFile(deletedOnBranchJs, deleteContent);

        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial commit on main").setAuthor("Dev", "dev@example.com").call();

            git.checkout().setCreateBranch(true).setName("feature-branch").call();
            git.rm().addFilepattern("to_delete.js").call();
            git.commit().setMessage("Delete file on feature branch").setAuthor("Dev", "dev@example.com").call();

            git.checkout().setName("main").call();
        }

        // Open to_delete.js in DocumentStore and populate DiagnosticEngine
        DocumentStore.getInstance().openDocument(deletedOnBranchJs.getAbsolutePath(), "javascript", 1, deleteContent);
        String normUri = UriNormalizer.normalize(deletedOnBranchJs.getAbsolutePath());
        Problem problem = new Problem(deletedOnBranchJs, 1, 1, 5, "Sample error", Problem.Severity.ERROR);
        DiagnosticEngine.updateFastLane(normUri, Collections.singletonList(problem));
        assertFalse("DiagnosticEngine must have cached problem initially",
                DiagnosticEngine.getMergedProblems(normUri).isEmpty());
        assertTrue("Document must initially be open in DocumentStore",
                DocumentStore.getInstance().isDocumentOpen(deletedOnBranchJs.getAbsolutePath()));

        gitViewModel.initRepo(repoDir, "main");
        pumpGitAndIndexTasks();

        // Switch to branch where file was deleted
        gitViewModel.checkoutBranch("feature-branch");
        pumpGitAndIndexTasks();

        assertFalse("File must no longer exist on disk",
                deletedOnBranchJs.exists());
        assertFalse("File deleted on branch must be closed in DocumentStore without ghost resurrection",
                DocumentStore.getInstance().isDocumentOpen(deletedOnBranchJs.getAbsolutePath()));
        assertNull("Snapshot for deleted file must be null",
                DocumentStore.getInstance().getSnapshot(deletedOnBranchJs.getAbsolutePath()));
        assertTrue("DiagnosticEngine lane cache must be cleared for deleted file",
                DiagnosticEngine.getMergedProblems(normUri).isEmpty());
    }

    @Test
    public void discardFile_onlyReloadsTargetFileAndPreservesUnrelatedDirtyFileAndUndo() throws Exception {
        File repoDir = tempFolder.newFolder("discard-scoped-repo");
        File fileA = new File(repoDir, "fileA.js");
        File fileB = new File(repoDir, "fileB.js");

        String initialA = "const a = 1;";
        String initialB = "const b = 2;";
        String modifiedA = "const a = 999;";
        String unsavedEditsB = "const b = 2;\nconst addedUnsaved = true;";

        FileUtils.writeFile(fileA, initialA);
        FileUtils.writeFile(fileB, initialB);

        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial commit").setAuthor("Dev", "dev@example.com").call();
        }

        // Modify fileA on disk (unstaged in git)
        FileUtils.writeFile(fileA, modifiedA);

        // Open fileB in activeEditor and apply unsaved user edits into editor buffer
        openBufferAndAttachEditor(fileB, initialB);
        activeEditor.setCursorPosition(0, initialB.length(), false);
        activeEditor.insertText("\nconst addedUnsaved = true;");
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertTrue("activeEditor must have undo history after text edit", activeEditor.canUndo());
        assertEquals(unsavedEditsB, activeEditor.getTextAsString());

        // Also update DocumentStore for fileB to simulate unsaved dirty document
        DocumentStore.getInstance().applyChange(fileB.getAbsolutePath(), 2, null, 0, unsavedEditsB);

        gitViewModel.initRepo(repoDir, "main");
        pumpGitAndIndexTasks();

        // Discard fileA only
        gitViewModel.discardFile(fileA.getAbsolutePath());
        pumpGitAndIndexTasks();

        // Verify fileA was discarded on disk
        String diskA = DefaultVirtualFileSystem.getInstance().readTextFromDisk(fileA.getAbsolutePath()).toString();
        assertEquals("fileA must be reverted to committed baseline", initialA, diskA);

        // Verify fileB was untouched: active editor text, undo stack, and DocumentStore snapshot preserved
        assertEquals("Unrelated open editor for fileB must retain unsaved text",
                unsavedEditsB, activeEditor.getTextAsString());
        assertTrue("Unrelated open editor undo stack must remain intact", activeEditor.canUndo());

        TextSnapshot snapshotB = DocumentStore.getInstance().getSnapshot(fileB.getAbsolutePath());
        assertNotNull("fileB snapshot must exist", snapshotB);
        assertEquals("fileB DocumentStore text must retain unsaved dirty edits",
                unsavedEditsB, snapshotB.getText().toString());
    }

    private void openBufferAndAttachEditor(File file, String initialText) {
        DocumentStore.getInstance().openDocument(file.getAbsolutePath(), "javascript", 1, initialText);
        activeEditor = new CodeEditText(RuntimeEnvironment.getApplication());
        activeEditor.setCurrentFile(file);
        activeEditor.setText(initialText);
        for (int i = 0; i < 60; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            if (!activeEditor.isSettingText() && initialText.equals(activeEditor.getTextAsString())) {
                break;
            }
            try {
                Thread.sleep(15);
            } catch (InterruptedException ignored) {
            }
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
    }

    private void indexProjectBlocking(File repoDir) {
        final boolean[] done = {false};
        WorkspaceIndexService.getInstance().indexProject(repoDir, () -> done[0] = true);
        for (int i = 0; i < 80 && !done[0]; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            try {
                Thread.sleep(20);
            } catch (InterruptedException ignored) {
            }
        }
        pumpGitAndIndexTasks();
    }

    private void drainIoAndIndexExecutors() {
        CountDownLatch ioLatch = new CountDownLatch(1);
        ExecutorProvider.getInstance().runOnIo(ioLatch::countDown);
        try {
            ioLatch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        CountDownLatch indexLatch = new CountDownLatch(1);
        IdeScheduler.getInstance().runOnIndex(indexLatch::countDown);
        try {
            indexLatch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private void pumpGitAndIndexTasks() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            if (!gitViewModel.hasActiveOperations()
                    && !WorkspaceIndexService.getInstance().isIndexing()) {
                CountDownLatch indexLatch = new CountDownLatch(1);
                IdeScheduler.getInstance().runOnIndex(indexLatch::countDown);
                try {
                    indexLatch.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
                if (!gitViewModel.hasActiveOperations()
                        && !WorkspaceIndexService.getInstance().isIndexing()) {
                    return;
                }
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
        }
        throw new AssertionError("Timed out waiting for GitViewModel and WorkspaceIndex to become idle");
    }

    private static boolean hasProjectSymbol(String name) {
        List<SymbolEntry> matches = WorkspaceIndex.getInstance().findSymbolsByPrefix(name);
        for (SymbolEntry entry : matches) {
            if (name.equals(entry.name)) {
                return true;
            }
        }
        return false;
    }

    private static void closeAllOpenDocuments() {
        DocumentStore store = DocumentStore.getInstance();
        for (String path : store.getOpenDocumentPaths()) {
            store.closeDocument(path);
        }
    }
}
