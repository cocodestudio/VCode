package com.cocode.vcode.ide.ui.sheets.git;

import android.view.View;

import androidx.fragment.app.FragmentActivity;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.views.CodeEditText;

import org.eclipse.jgit.api.Git;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests conflict resolution strategies (Accept Ours, Accept Theirs, Accept Both, and Abort Merge)
 * in GitConflictBottomSheet, verifying disk writes, staging, immediate DocumentStore snapshot updates,
 * and live CodeEditText buffer refreshes that strip conflict markers from the open editor.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class GitConflictBottomSheetTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private CodeEditText activeEditor;

    @Before
    public void setUp() {
        closeAllOpenDocuments();
        WorkspaceIndex.getInstance().clear();
        WorkspaceIndexService.getInstance().clear();
        RuntimeEnvironment.getApplication().setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight);
        DefaultVirtualFileSystem.getInstance().setSafContentPort(
                new com.cocode.vcode.ide.platform.AndroidSafContentPort(RuntimeEnvironment.getApplication()));
    }

    @After
    public void tearDown() {
        if (activeEditor != null) {
            activeEditor.unregisterActiveEditor();
            activeEditor = null;
        }
        closeAllOpenDocuments();
        WorkspaceIndex.getInstance().clear();
        WorkspaceIndexService.getInstance().clear();
    }

    @Test
    public void acceptOurs_viaBottomSheetClick_writesDiskAndRefreshesOpenEditorImmediately() throws Exception {
        ConflictFixture fixture = createConflictedRepository("conflict-ours-ui");
        openConflictInEditor(fixture.conflictFile);

        assertTrue(activeEditor.getTextAsString().contains("<<<<<<<"));
        AtomicBoolean externalReloadFired = new AtomicBoolean(false);
        activeEditor.setOnExternalReloadListener(content -> externalReloadFired.set(true));

        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).setup().get();
        activity.setTheme(R.style.Theme_VCode);
        AtomicBoolean callbackInvoked = new AtomicBoolean(false);

        GitConflictBottomSheet.show(
                activity.getSupportFragmentManager(),
                fixture.repository,
                fixture.conflictingFiles,
                () -> callbackInvoked.set(true)
        );
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        GitConflictBottomSheet sheet = (GitConflictBottomSheet)
                activity.getSupportFragmentManager().findFragmentByTag("GitConflictBottomSheet");
        assertNotNull("GitConflictBottomSheet must be attached", sheet);
        View sheetView = sheet.requireView();
        View acceptOursOption = sheetView.findViewById(R.id.option_accept_ours);
        assertNotNull(acceptOursOption);
        acceptOursOption.performClick();

        pumpTasksUntil(callbackInvoked);

        String diskText = FileUtils.readFile(fixture.conflictFile);
        assertEquals(fixture.oursContent, diskText);
        assertFalse(diskText.contains("<<<<<<<"));

        TextSnapshot snapshot = DocumentStore.getInstance().getSnapshot(fixture.conflictFile.getAbsolutePath());
        assertNotNull(snapshot);
        assertEquals(fixture.oursContent, snapshot.getText().toString());
        assertEquals(fixture.oursContent, activeEditor.getTextAsString());
        assertFalse("Conflict markers must vanish from CodeEditText immediately",
                activeEditor.getTextAsString().contains("<<<<<<<"));
        assertTrue(externalReloadFired.get());
        assertNoUnmergedConflicts(fixture.repoDir);
    }

    @Test
    public void acceptTheirs_viaBottomSheetClick_overwritesWithRemoteAndSyncsOpenBuffers() throws Exception {
        ConflictFixture fixture = createConflictedRepository("conflict-theirs-ui");
        openConflictInEditor(fixture.conflictFile);

        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).setup().get();
        activity.setTheme(R.style.Theme_VCode);
        AtomicBoolean callbackInvoked = new AtomicBoolean(false);

        GitConflictBottomSheet.show(
                activity.getSupportFragmentManager(),
                fixture.repository,
                fixture.conflictingFiles,
                () -> callbackInvoked.set(true)
        );
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        GitConflictBottomSheet sheet = (GitConflictBottomSheet)
                activity.getSupportFragmentManager().findFragmentByTag("GitConflictBottomSheet");
        assertNotNull(sheet);
        sheet.requireView().findViewById(R.id.option_accept_theirs).performClick();

        pumpTasksUntil(callbackInvoked);

        assertEquals(fixture.theirsContent, FileUtils.readFile(fixture.conflictFile));
        assertEquals(fixture.theirsContent,
                DocumentStore.getInstance().getSnapshot(fixture.conflictFile.getAbsolutePath()).getText().toString());
        assertEquals(fixture.theirsContent, activeEditor.getTextAsString());
        assertFalse(activeEditor.getTextAsString().contains("<<<<<<<"));
        assertFalse(activeEditor.getTextAsString().contains(">>>>>>>"));
        assertNoUnmergedConflicts(fixture.repoDir);
    }

    @Test
    public void acceptBoth_viaBottomSheetClick_keepsBothSidesAndClearsAllConflictMarkers() throws Exception {
        ConflictFixture fixture = createConflictedRepository("conflict-both-ui");
        openConflictInEditor(fixture.conflictFile);

        FragmentActivity activity = Robolectric.buildActivity(FragmentActivity.class).setup().get();
        activity.setTheme(R.style.Theme_VCode);
        AtomicBoolean callbackInvoked = new AtomicBoolean(false);

        GitConflictBottomSheet.show(
                activity.getSupportFragmentManager(),
                fixture.repository,
                fixture.conflictingFiles,
                () -> callbackInvoked.set(true)
        );
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();

        GitConflictBottomSheet sheet = (GitConflictBottomSheet)
                activity.getSupportFragmentManager().findFragmentByTag("GitConflictBottomSheet");
        assertNotNull(sheet);
        sheet.requireView().findViewById(R.id.option_accept_both).performClick();

        pumpTasksUntil(callbackInvoked);

        String diskText = FileUtils.readFile(fixture.conflictFile);
        assertTrue("Accept Both must keep local changes", diskText.contains("oursFeature"));
        assertTrue("Accept Both must keep remote changes", diskText.contains("theirsFeature"));
        assertFalse("Accept Both must strip <<<<<<< markers", diskText.contains("<<<<<<<"));
        assertFalse("Accept Both must strip ======= markers", diskText.contains("======="));
        assertFalse("Accept Both must strip >>>>>>> markers", diskText.contains(">>>>>>>"));

        assertEquals(diskText,
                DocumentStore.getInstance().getSnapshot(fixture.conflictFile.getAbsolutePath()).getText().toString());
        assertEquals(diskText, activeEditor.getTextAsString());
        assertNoUnmergedConflicts(fixture.repoDir);
    }

    @Test
    public void resolveConflictMarkers_handlesStandardAndDiff3BlocksAcrossStrategies() {
        String diff3Conflict = ""
                + "const header = true;\n"
                + "<<<<<<< HEAD\n"
                + "const localVal = 1;\n"
                + "||||||| merged common ancestors\n"
                + "const baseVal = 0;\n"
                + "=======\n"
                + "const remoteVal = 2;\n"
                + ">>>>>>> origin/main\n"
                + "const footer = true;";

        assertEquals("const header = true;\nconst localVal = 1;\nconst footer = true;",
                GitRepository.resolveConflictMarkers(diff3Conflict, GitRepository.ConflictStrategy.OURS));
        assertEquals("const header = true;\nconst remoteVal = 2;\nconst footer = true;",
                GitRepository.resolveConflictMarkers(diff3Conflict, GitRepository.ConflictStrategy.THEIRS));
        assertEquals("const header = true;\nconst localVal = 1;\nconst remoteVal = 2;\nconst footer = true;",
                GitRepository.resolveConflictMarkers(diff3Conflict, GitRepository.ConflictStrategy.BOTH));
    }

    @Test
    public void abortMergeSync_restoresRepositoryAndRefreshesOpenEditorOnMergeAndStashPopConflicts() throws Exception {
        ConflictFixture fixture = createConflictedRepository("abort-merge-sync");
        openConflictInEditor(fixture.conflictFile);
        assertTrue(activeEditor.getTextAsString().contains("<<<<<<<"));

        GitConflictBottomSheet.abortMergeSync(fixture.repository, fixture.conflictingFiles);
        pumpSimple();

        assertEquals(fixture.oursContent, FileUtils.readFile(fixture.conflictFile));
        assertEquals(fixture.oursContent,
                DocumentStore.getInstance().getSnapshot(fixture.conflictFile.getAbsolutePath()).getText().toString());
        assertEquals(fixture.oursContent, activeEditor.getTextAsString());
        assertNoUnmergedConflicts(fixture.repoDir);

        // Also confirm aborting a stash-pop conflict (which has no ORIG_HEAD) falls back to HEAD.
        File stashRepoDir = tempFolder.newFolder("abort-stash-conflict");
        File stashApp = new File(stashRepoDir, "app.js");
        try (Git git = Git.init().setDirectory(stashRepoDir).setInitialBranch("main").call()) {
            FileUtils.writeFile(stashApp, "const version = 'base';");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Base").setAuthor("Dev", "dev@example.com").call();

            FileUtils.writeFile(stashApp, "const version = 'stashed';");
            git.stashCreate().call();

            FileUtils.writeFile(stashApp, "const version = 'committed';");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Committed change").setAuthor("Dev", "dev@example.com").call();
        }

        GitRepository stashRepo = new GitRepository();
        stashRepo.openRepository(stashRepoDir);
        boolean threw = false;
        try {
            stashRepo.stashPop(0);
        } catch (GitRepository.GitConflictException expected) {
            threw = true;
        }
        assertTrue("Stash pop conflict expected", threw);
        DocumentStore.getInstance().openDocument(
                stashApp.getAbsolutePath(), "javascript", 1, FileUtils.readFile(stashApp));
        activeEditor.setCurrentFile(stashApp);
        setEditorTextBlocking(activeEditor, FileUtils.readFile(stashApp));

        GitConflictBottomSheet.abortMergeSync(stashRepo, Collections.singletonList("app.js"));
        pumpSimple();

        assertEquals("const version = 'committed';", FileUtils.readFile(stashApp));
        assertEquals("const version = 'committed';", activeEditor.getTextAsString());
        assertNoUnmergedConflicts(stashRepoDir);
    }

    private ConflictFixture createConflictedRepository(String folderName) throws Exception {
        File repoDir = tempFolder.newFolder(folderName);
        File appJs = new File(repoDir, "app.js");
        String oursContent = "function oursFeature() { return 'ours'; }";
        String theirsContent = "function theirsFeature() { return 'theirs'; }";

        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            FileUtils.writeFile(appJs, "function sharedBase() { return 'base'; }");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Common ancestor").setAuthor("Dev", "dev@example.com").call();

            git.checkout().setCreateBranch(true).setName("feature").call();
            FileUtils.writeFile(appJs, theirsContent);
            git.add().addFilepattern("app.js").call();
            git.commit().setMessage("Theirs commit").setAuthor("Dev", "dev@example.com").call();

            git.checkout().setName("main").call();
            FileUtils.writeFile(appJs, oursContent);
            git.add().addFilepattern("app.js").call();
            git.commit().setMessage("Ours commit").setAuthor("Dev", "dev@example.com").call();
        }

        GitRepository repo = new GitRepository();
        repo.openRepository(repoDir);
        List<String> conflicts = Collections.emptyList();
        try {
            repo.mergeBranch("feature", "Dev", "dev@example.com");
        } catch (GitRepository.GitConflictException expected) {
            conflicts = expected.getConflictingFiles();
        }
        assertFalse("Test setup must produce a merge conflict", conflicts.isEmpty());
        return new ConflictFixture(repoDir, appJs, repo, conflicts, oursContent, theirsContent);
    }

    private void openConflictInEditor(File file) throws Exception {
        String conflictedDisk = FileUtils.readFile(file);
        DocumentStore.getInstance().openDocument(file.getAbsolutePath(), "javascript", 1, conflictedDisk);
        activeEditor = new CodeEditText(RuntimeEnvironment.getApplication());
        activeEditor.setCurrentFile(file);
        setEditorTextBlocking(activeEditor, conflictedDisk);
    }

    private static void setEditorTextBlocking(CodeEditText editor, String text) throws InterruptedException {
        editor.setText(text);
        for (int i = 0; i < 60; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            if (!editor.isSettingText() && text.equals(editor.getTextAsString())) {
                break;
            }
            Thread.sleep(15);
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
    }

    private static void assertNoUnmergedConflicts(File repoDir) throws Exception {
        try (Git git = Git.open(repoDir)) {
            assertTrue("Repository index must contain zero unresolved conflicts",
                    git.status().call().getConflicting().isEmpty());
        }
    }

    private static void pumpTasksUntil(AtomicBoolean flag) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            if (flag.get() && !WorkspaceIndexService.getInstance().isIndexing()) {
                break;
            }
            Thread.sleep(20);
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
        assertTrue("Expected conflict resolution callback to complete", flag.get());
    }

    private static void pumpSimple() throws InterruptedException {
        for (int i = 0; i < 60; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            if (!WorkspaceIndexService.getInstance().isIndexing() && i > 10) {
                break;
            }
            Thread.sleep(20);
        }
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
    }

    private static void closeAllOpenDocuments() {
        DocumentStore store = DocumentStore.getInstance();
        for (String path : store.getOpenDocumentPaths()) {
            store.closeDocument(path);
        }
    }

    private static final class ConflictFixture {
        final File repoDir;
        final File conflictFile;
        final GitRepository repository;
        final List<String> conflictingFiles;
        final String oursContent;
        final String theirsContent;

        ConflictFixture(File repoDir,
                        File conflictFile,
                        GitRepository repository,
                        List<String> conflictingFiles,
                        String oursContent,
                        String theirsContent) {
            this.repoDir = repoDir;
            this.conflictFile = conflictFile;
            this.repository = repository;
            this.conflictingFiles = conflictingFiles;
            this.oursContent = oursContent;
            this.theirsContent = theirsContent;
        }
    }
}
