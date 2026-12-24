package com.cocode.vcode.ide.ui.git;

import android.app.Application;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;

import com.cocode.vcode.ide.git.core.GitCredentialStore;
import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.GitFileItem;
import com.cocode.vcode.ide.git.service.GitCloneService;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileWriter;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Verifies app-layer fixes for GitCloneService security and GitViewModel behavior.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class GitViewModelAndCloneServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void gitCloneService_hasNoPlaintextTokenIntentExtra() {
        for (Field field : GitCloneService.class.getDeclaredFields()) {
            assertFalse(
                    "GitCloneService must not expose EXTRA_GIT_TOKEN",
                    "EXTRA_GIT_TOKEN".equals(field.getName())
            );
        }
    }

    @Test
    public void gitViewModel_paginatesCommitsAndStagesSubsetAndForwardsAmendAuthor() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        GitCredentialStore store = new GitCredentialStore();
        store.saveLocalAuthor(app, "Jane Dev", "jane@example.com");

        File repoDir = tempFolder.newFolder("vm-git-fixes-repo");
        try (Git git = Git.init().setDirectory(repoDir).setInitialBranch("main").call()) {
            File f = new File(repoDir, "file.txt");
            for (int i = 1; i <= 55; i++) {
                writeText(f, "line " + i + "\n");
                git.add().addFilepattern("file.txt").call();
                git.commit()
                        .setAuthor("Jane Dev", "jane@example.com")
                        .setMessage("commit " + i)
                        .call();
            }
        }

        GitViewModel vm = new GitViewModel(app);
        vm.initRepo(repoDir, "main");
        List<CommitItem> firstPage = awaitValue(
                vm.getCommitHistory(),
                list -> list != null && list.size() == 50
        );

        assertEquals(50, firstPage.size());
        assertEquals(Boolean.TRUE, vm.getHasMoreCommits().getValue());

        vm.loadMoreCommits();
        List<CommitItem> all = awaitValue(
                vm.getCommitHistory(),
                list -> list != null && list.size() == 55
        );

        assertEquals(55, all.size());
        assertEquals(Boolean.FALSE, vm.getHasMoreCommits().getValue());
        assertEquals("commit 55", all.get(0).getMessage());
        assertEquals("commit 1", all.get(54).getMessage());

        writeText(new File(repoDir, "only-this.txt"), "staged");
        writeText(new File(repoDir, "skip-this.txt"), "unstaged");
        vm.stageFiles(Collections.singletonList("only-this.txt"));
        List<GitFileItem> staged = awaitValue(
                vm.getStagedFiles(),
                list -> list != null && list.size() == 1
        );
        assertEquals("only-this.txt", staged.get(0).getPath());

        vm.amendCommit("amended with author");
        awaitValue(
                vm.getCommitHistory(),
                list -> list != null && !list.isEmpty() && "amended with author".equals(list.get(0).getMessage())
        );

        try (Git git = Git.open(repoDir)) {
            RevCommit head = git.log().setMaxCount(1).call().iterator().next();
            assertEquals("Jane Dev", head.getAuthorIdent().getName());
            assertEquals("jane@example.com", head.getAuthorIdent().getEmailAddress());
        }
    }

    private static <T> T awaitValue(LiveData<T> liveData, Predicate<T> predicate) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        @SuppressWarnings("unchecked")
        T[] holder = (T[]) new Object[1];
        Observer<T> observer = value -> {
            if (predicate.test(value)) {
                holder[0] = value;
                latch.countDown();
            }
        };
        liveData.observeForever(observer);
        try {
            long deadline = System.currentTimeMillis() + 10_000L;
            while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
                ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
                latch.await(25L, TimeUnit.MILLISECONDS);
            }
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            assertTrue("LiveData condition was not satisfied before timeout", latch.getCount() == 0);
            return holder[0];
        } finally {
            liveData.removeObserver(observer);
        }
    }

    private static void writeText(File file, String text) throws Exception {
        try (FileWriter fw = new FileWriter(file)) {
            fw.write(text);
        }
    }
}
