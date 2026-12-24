package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.GitFileItem;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Deterministic pure-JVM unit tests covering core Git engine bug, concurrency, and pagination fixes.
 */
public class GitCoreFixesTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private GitRepository gitRepository;

    @Before
    public void setUp() {
        gitRepository = new GitRepository();
    }

    @After
    public void tearDown() {
        if (gitRepository != null && !gitRepository.isClosed()) {
            gitRepository.close();
        }
    }

    @Test
    public void getUnstagedFilesIncludesConflictingFilesWithoutDuplication() throws Exception {
        File repoDir = tempFolder.newFolder("conflict-repo");
        gitRepository.openRepository(repoDir);

        File f = new File(repoDir, "shared.txt");
        writeText(f, "base line\n");
        gitRepository.stageFile("shared.txt");
        gitRepository.commit("base commit", "Dev", "dev@example.com");

        gitRepository.createBranch("feature", "main");
        gitRepository.checkoutBranch("feature");
        writeText(f, "feature line\n");
        gitRepository.stageFile("shared.txt");
        gitRepository.commit("feature commit", "Dev", "dev@example.com");

        gitRepository.checkoutBranch("main");
        writeText(f, "main line\n");
        gitRepository.stageFile("shared.txt");
        gitRepository.commit("main commit", "Dev", "dev@example.com");

        try {
            gitRepository.mergeBranch("feature", "Dev", "dev@example.com");
            fail("Expected GitConflictException");
        } catch (GitRepository.GitConflictException expected) {
            assertTrue(expected.getConflictingFiles().contains("shared.txt"));
        }

        List<GitFileItem> unstaged = gitRepository.getUnstagedFiles();
        int matchCount = 0;
        String foundStatus = null;
        for (GitFileItem item : unstaged) {
            if ("shared.txt".equals(item.getPath())) {
                matchCount++;
                foundStatus = item.getStatus();
            }
        }
        assertEquals("Conflicting file must appear exactly once", 1, matchCount);
        assertEquals("Conflicting file status must be 'U'", "U", foundStatus);
    }

    @Test
    public void discardFileDeletesUntrackedFileAndRejectsPathTraversal() throws Exception {
        File repoDir = tempFolder.newFolder("discard-untracked-repo");
        File outsideFile = tempFolder.newFile("outside-secret.txt");
        writeText(outsideFile, "keep me");

        gitRepository.openRepository(repoDir);
        File untracked = new File(repoDir, "temp.txt");
        writeText(untracked, "scratch");
        assertTrue(untracked.exists());

        gitRepository.discardFile("temp.txt");
        assertFalse("Untracked file must be deleted on discard", untracked.exists());

        try {
            gitRepository.discardFile("../" + outsideFile.getName());
            // Path traversal is blocked by canonical-path check when JGit treats it as untracked,
            // or rejected safely by JGit checkout if not in untracked set; outside file must survive.
        } catch (SecurityException | IllegalStateException expected) {
            // Expected rejection
        } catch (Exception ignored) {
            // JGit checkout rejects path outside repo
        }
        assertTrue("File outside repo must never be deleted", outsideFile.exists());
    }

    @Test
    public void stageFilesStagesOnlyRequestedSubset() throws Exception {
        File repoDir = tempFolder.newFolder("stage-subset-repo");
        gitRepository.openRepository(repoDir);

        writeText(new File(repoDir, "a.txt"), "a");
        writeText(new File(repoDir, "b.txt"), "b");
        writeText(new File(repoDir, "c.txt"), "c");

        gitRepository.stageFiles(Arrays.asList("a.txt", "c.txt"));

        Set<String> stagedPaths = new HashSet<>();
        for (GitFileItem item : gitRepository.getStagedFiles()) {
            stagedPaths.add(item.getPath());
        }
        assertEquals(2, stagedPaths.size());
        assertTrue(stagedPaths.contains("a.txt"));
        assertTrue(stagedPaths.contains("c.txt"));
        assertFalse(stagedPaths.contains("b.txt"));
    }

    @Test
    public void amendCommitAppliesExplicitAuthorIdentity() throws Exception {
        File repoDir = tempFolder.newFolder("amend-author-repo");
        gitRepository.openRepository(repoDir);

        writeText(new File(repoDir, "note.txt"), "v1");
        gitRepository.stageFile("note.txt");
        gitRepository.commit("initial", "First Author", "first@example.com");

        gitRepository.amendCommit("amended message", "Second Author", "second@example.com");

        try (Git git = Git.open(repoDir)) {
            RevCommit head = git.log().setMaxCount(1).call().iterator().next();
            assertEquals("amended message", head.getFullMessage());
            assertEquals("Second Author", head.getAuthorIdent().getName());
            assertEquals("second@example.com", head.getAuthorIdent().getEmailAddress());
            assertEquals("Second Author", head.getCommitterIdent().getName());
            assertEquals("second@example.com", head.getCommitterIdent().getEmailAddress());
        }
    }

    @Test
    public void getCommitHistoryPagePaginatesWithoutLoadingFullHistory() throws Exception {
        File repoDir = tempFolder.newFolder("pagination-repo");
        gitRepository.openRepository(repoDir);

        File f = new File(repoDir, "counter.txt");
        try (Git git = Git.open(repoDir)) {
            for (int i = 1; i <= 120; i++) {
                writeText(f, "v" + i + "\n");
                git.add().addFilepattern("counter.txt").call();
                git.commit()
                        .setAuthor("Tester", "tester@example.com")
                        .setMessage("commit " + i)
                        .call();
            }
        }

        GitRepository.CommitPage page1 = gitRepository.getCommitHistoryPage(50, 0);
        GitRepository.CommitPage page2 = gitRepository.getCommitHistoryPage(50, 50);
        GitRepository.CommitPage page3 = gitRepository.getCommitHistoryPage(50, 100);

        assertEquals(50, page1.getCommits().size());
        assertTrue(page1.hasMore());
        assertEquals("commit 120", page1.getCommits().get(0).getMessage());
        assertEquals("commit 71", page1.getCommits().get(49).getMessage());

        assertEquals(50, page2.getCommits().size());
        assertTrue(page2.hasMore());
        assertEquals("commit 70", page2.getCommits().get(0).getMessage());
        assertEquals("commit 21", page2.getCommits().get(49).getMessage());

        assertEquals(20, page3.getCommits().size());
        assertFalse(page3.hasMore());
        assertEquals("commit 20", page3.getCommits().get(0).getMessage());
        assertEquals("commit 1", page3.getCommits().get(19).getMessage());

        Set<String> allShas = new HashSet<>();
        for (CommitItem c : page1.getCommits()) assertTrue(allShas.add(c.getSha()));
        for (CommitItem c : page2.getCommits()) assertTrue(allShas.add(c.getSha()));
        for (CommitItem c : page3.getCommits()) assertTrue(allShas.add(c.getSha()));
        assertEquals(120, allShas.size());
    }

    @Test
    public void deleteBranchSafeRejectsUnmergedBranchAndForceDeletesIt() throws Exception {
        File repoDir = tempFolder.newFolder("safe-delete-repo");
        gitRepository.openRepository(repoDir);

        File f = new File(repoDir, "app.txt");
        writeText(f, "base");
        gitRepository.stageFile("app.txt");
        gitRepository.commit("base", "Dev", "dev@example.com");

        gitRepository.createBranch("unmerged", "main");
        gitRepository.checkoutBranch("unmerged");
        writeText(f, "unmerged change");
        gitRepository.stageFile("app.txt");
        gitRepository.commit("unmerged commit", "Dev", "dev@example.com");

        gitRepository.checkoutBranch("main");

        try {
            gitRepository.deleteBranch("unmerged", false);
            fail("Expected GitBranchNotMergedException");
        } catch (GitRepository.GitBranchNotMergedException expected) {
            assertEquals("unmerged", expected.getBranchName());
        }

        gitRepository.deleteBranch("unmerged", true);
        try (Repository repo = Git.open(repoDir).getRepository()) {
            assertEquals(null, repo.findRef("refs/heads/unmerged"));
        }
    }

    @Test
    public void cloneRepoRespectsCancelFlagAndCleansUpTargetDir() throws Exception {
        File bareDir = tempFolder.newFolder("bare-source.git");
        try (Git bare = Git.init().setBare(true).setDirectory(bareDir).setInitialBranch("main").call()) {
            assertTrue(bare.getRepository().isBare());
        }

        File targetDir = new File(tempFolder.getRoot(), "cancelled-clone");
        AtomicBoolean cancelled = new AtomicBoolean(true);

        GitOperationResult result = GitRepository.cloneRepo(
                tempFolder.getRoot(),
                bareDir.toURI().toString(),
                targetDir,
                null,
                null,
                null,
                cancelled::get
        );

        assertTrue("Expected cancelled result", result.isCancelled());
        assertFalse("Target dir should not remain after cancellation", targetDir.exists());
    }

    @Test
    public void initDefaultsToMainBranch() throws Exception {
        File repoDir = tempFolder.newFolder("init-main-repo");
        gitRepository.setRepoDir(repoDir);
        GitOperationResult result = gitRepository.init();
        assertTrue(result.isSuccess());
        assertEquals("main", gitRepository.getCurrentBranchName());
    }

    @Test
    public void getFileDiff_detectsBinaryFileWithNulBytes() throws Exception {
        File repoDir = tempFolder.newFolder("binary-diff-repo");
        gitRepository.openRepository(repoDir);

        File bin = new File(repoDir, "image.bin");
        byte[] payload = new byte[] { 0x00, 0x01, 0x02, 0x03, 0x00, 0x7F };
        try (FileOutputStream fos = new FileOutputStream(bin)) {
            fos.write(payload);
        }
        gitRepository.stageFile("image.bin");
        gitRepository.commit("add binary", "Dev", "dev@example.com");

        try (FileOutputStream fos = new FileOutputStream(bin)) {
            fos.write(new byte[] { 0x00, 0x04, 0x05, 0x00 });
        }
        String diff = gitRepository.getFileDiff("image.bin", false);
        assertEquals(GitDiffService.BINARY_DIFF_MARKER, diff);
    }

    private static void writeText(File file, String text) throws Exception {
        try (FileWriter fw = new FileWriter(file)) {
            fw.write(text);
        }
    }
}
