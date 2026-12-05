package com.cocode.vcode.ide.git.core;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.cocode.vcode.ide.git.model.GitFileItem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class GitRepositoryTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private GitRepository gitRepository;

    @Before
    public void setUp() {
        gitRepository = new GitRepository();
    }

    @After
    public void tearDown() {
    }

    @Test
    public void testInitRepository() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File gitDir = new File(repoDir, ".git");
        assertTrue(".git directory should exist after init", gitDir.exists());
        assertTrue(".git should be a directory", gitDir.isDirectory());
    }

    @Test
    public void testGetUnstagedFiles() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-unstaged");
        gitRepository.openRepository(repoDir);

        // Create a new file
        File newFile = new File(repoDir, "test.txt");
        try (FileWriter fw = new FileWriter(newFile)) {
            fw.write("hello");
        }

        List<GitFileItem> unstaged = gitRepository.getUnstagedFiles();
        assertTrue("There should be at least 1 unstaged file", unstaged.size() >= 1);
        
        boolean foundTestTxt = false;
        for(GitFileItem item : unstaged) {
            if(item.getFileName().equals("test.txt")) {
                foundTestTxt = true;
                assertEquals("?", item.getStatus()); // Untracked
                break;
            }
        }
        assertTrue("test.txt should be unstaged", foundTestTxt);
    }

    @Test
    public void testStageAndUnstageFile() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-staged");
        gitRepository.openRepository(repoDir);
        
        // Initial commit to ensure HEAD exists for reset
        File initFile = new File(repoDir, "init.txt");
        try (FileWriter fw = new FileWriter(initFile)) {
            fw.write("init");
        }
        gitRepository.stageFile("init.txt");
        try {
            org.eclipse.jgit.api.Git.open(repoDir).commit().setMessage("Init").call();
        } catch (Exception e) {}

        File newFile = new File(repoDir, "stage.txt");
        try (FileWriter fw = new FileWriter(newFile)) {
            fw.write("hello");
        }

        gitRepository.stageFile("stage.txt");

        List<GitFileItem> staged = gitRepository.getStagedFiles();
        assertEquals("There should be 1 staged file", 1, staged.size());
        assertEquals("stage.txt", staged.get(0).getFileName());
        
        List<GitFileItem> unstaged = gitRepository.getUnstagedFiles();
        boolean stageIsUnstaged = false;
        for(GitFileItem item : unstaged) {
            if(item.getFileName().equals("stage.txt")) stageIsUnstaged = true;
        }
        assertTrue("stage.txt should not be in unstaged files", !stageIsUnstaged);

        gitRepository.unstageFile("stage.txt");
        
        staged = gitRepository.getStagedFiles();
        boolean stageStaged = false;
        for(GitFileItem item : staged) {
            if(item.getFileName().equals("stage.txt")) stageStaged = true;
        }
        assertTrue("stage.txt should not be staged", !stageStaged);
        
        unstaged = gitRepository.getUnstagedFiles();
        boolean stageUnstaged = false;
        for(GitFileItem item : unstaged) {
            if(item.getFileName().equals("stage.txt")) stageUnstaged = true;
        }
        assertTrue("stage.txt should be unstaged after unstage", stageUnstaged);
    }

    @Test
    public void testBranchComparisonAndDiff() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-diff");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "file1.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("hello master\n");
        }
        gitRepository.stageFile("file1.txt");
        org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(repoDir);
        git.commit().setMessage("Initial master commit").call();

        // Create feature branch
        gitRepository.createBranch("feature", "master");
        gitRepository.checkoutBranch("feature");

        File f2 = new File(repoDir, "file2.txt");
        try (FileWriter fw = new FileWriter(f2)) {
            fw.write("hello feature\nline 2\n");
        }
        gitRepository.stageFile("file2.txt");
        git.commit().setMessage("Feature commit 1").call();

        // Switch back to master
        gitRepository.checkoutBranch("master");

        // Test Branch Comparison
        GitRepository.BranchComparison comparison = gitRepository.getBranchComparison("master", "feature");
        assertEquals("Master should be 1 commit behind feature", 1, comparison.getBehindCount());
        assertEquals("Master should be 0 commits ahead of feature", 0, comparison.getAheadCount());

        // Test Incoming Commits
        List<com.cocode.vcode.ide.git.model.CommitItem> incoming = gitRepository.getIncomingCommits("master", "feature");
        assertEquals("Should have 1 incoming commit", 1, incoming.size());
        assertEquals("Feature commit 1", incoming.get(0).getMessage());

        // Test Changed Files between refs
        List<GitFileItem> changedFiles = gitRepository.getChangedFilesBetweenRefs("master", "feature");
        assertEquals("Should have 1 changed file", 1, changedFiles.size());
        assertEquals("file2.txt", changedFiles.get(0).getFileName());

        // Test Diff between refs for file
        String diffText = gitRepository.getDiffBetweenRefsForFile("master", "feature", "file2.txt");
        assertTrue("Diff text should not be null or empty", diffText != null && !diffText.isEmpty());
        assertTrue("Diff should contain additions for file2", diffText.contains("+hello feature"));
    }

    @Test
    public void testCheckoutConflictDetection() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-checkout-conflict");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "conflict.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("original version\n");
        }
        gitRepository.stageFile("conflict.txt");
        org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(repoDir);
        git.commit().setMessage("Initial commit").call();

        // Create feature branch and modify conflict.txt
        gitRepository.createBranch("feature", "master");
        gitRepository.checkoutBranch("feature");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("feature version\n");
        }
        gitRepository.stageFile("conflict.txt");
        git.commit().setMessage("Feature commit").call();

        // Checkout master
        gitRepository.checkoutBranch("master");

        // Now make an UNCOMMITTED local change to conflict.txt in master
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("local uncommitted change\n");
        }

        // Attempt to checkout feature -> should throw GitCheckoutConflictException!
        boolean caughtCheckoutConflict = false;
        try {
            gitRepository.checkoutBranch("feature");
        } catch (GitRepository.GitCheckoutConflictException e) {
            caughtCheckoutConflict = true;
            assertTrue("Conflicting files list should contain conflict.txt", e.getConflictingFiles().contains("conflict.txt"));
        }
        assertTrue("Should have caught GitCheckoutConflictException on checkout conflict", caughtCheckoutConflict);
    }

    @Test
    public void testMergeBranchUsesConfiguredAuthorInsteadOfRoot() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-merge-author");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "file1.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("line 1\n");
        }
        gitRepository.stageFile("file1.txt");
        org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(repoDir);
        git.commit().setMessage("Initial commit").call();

        // Create feature branch and add a commit
        gitRepository.createBranch("feature", "master");
        gitRepository.checkoutBranch("feature");
        File f2 = new File(repoDir, "file2.txt");
        try (FileWriter fw = new FileWriter(f2)) {
            fw.write("feature work\n");
        }
        gitRepository.stageFile("file2.txt");
        git.commit().setMessage("Feature work commit").call();

        // Checkout master and add another commit to cause a 3-way merge commit (not fast-forward)
        gitRepository.checkoutBranch("master");
        File f3 = new File(repoDir, "file3.txt");
        try (FileWriter fw = new FileWriter(f3)) {
            fw.write("master independent work\n");
        }
        gitRepository.stageFile("file3.txt");
        git.commit().setMessage("Master independent work commit").call();

        // Now merge feature branch with explicit author
        String testAuthorName = "Dev User";
        String testAuthorEmail = "dev@example.com";
        gitRepository.mergeBranch("feature", testAuthorName, testAuthorEmail);

        // Verify the latest commit on master is the merge commit, and author/committer is Dev User, not root!
        Iterable<org.eclipse.jgit.revwalk.RevCommit> logs = git.log().setMaxCount(1).call();
        org.eclipse.jgit.revwalk.RevCommit latestCommit = logs.iterator().next();

        assertEquals(2, latestCommit.getParentCount()); // It is a merge commit
        assertEquals("Dev User", latestCommit.getAuthorIdent().getName());
        assertEquals("dev@example.com", latestCommit.getAuthorIdent().getEmailAddress());
        assertEquals("Dev User", latestCommit.getCommitterIdent().getName());
        assertEquals("dev@example.com", latestCommit.getCommitterIdent().getEmailAddress());
    }

    @Test
    public void testBoundedDiffOutputStreamNormal() throws Exception {
        GitRepository.BoundedDiffOutputStream out = new GitRepository.BoundedDiffOutputStream(100);
        byte[] data = "Hello, world! Normal diff line\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.write(data);
        assertFalse(out.isTruncated());
        assertEquals(data.length, out.getByteCount());
        assertEquals("Hello, world! Normal diff line\n", out.toDiffString());
    }

    @Test
    public void testBoundedDiffOutputStreamTruncation() throws Exception {
        GitRepository.BoundedDiffOutputStream out = new GitRepository.BoundedDiffOutputStream(50);
        byte[] chunk1 = new byte[30];
        byte[] chunk2 = new byte[30];
        java.util.Arrays.fill(chunk1, (byte) 'a');
        java.util.Arrays.fill(chunk2, (byte) 'b');

        out.write(chunk1);
        assertFalse(out.isTruncated());

        boolean caughtTruncated = false;
        try {
            out.write(chunk2);
        } catch (GitRepository.DiffTruncatedException e) {
            caughtTruncated = true;
        }
        assertTrue("Should throw DiffTruncatedException when exceeding capacity", caughtTruncated);
        assertTrue(out.isTruncated());
        assertEquals(50, out.getByteCount());

        // Subsequent writes after truncation must be silently dropped without exception or growth
        out.write((byte) 'c');
        out.write(chunk1);
        assertEquals(50, out.getByteCount());

        String result = out.toDiffString();
        assertTrue(result.endsWith(GitRepository.DIFF_TRUNCATED_MARKER));
        assertEquals(50 + GitRepository.DIFF_TRUNCATED_MARKER.length(), result.length());
    }

    @Test
    public void testGetFileDiffUnderLimit() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-diff-small");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "small.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("line 1\nline 2\n");
        }
        gitRepository.stageFile("small.txt");
        org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(repoDir);
        git.commit().setMessage("Initial commit").call();

        try (FileWriter fw = new FileWriter(f1, true)) {
            fw.write("line 3 modified\n");
        }

        String diff = gitRepository.getFileDiff("small.txt", false);
        assertFalse("Small diff must not contain truncation marker", diff.contains(GitRepository.DIFF_TRUNCATED_MARKER));
        assertTrue("Diff must contain added line", diff.contains("+line 3 modified"));
    }

    @Test
    public void testGetFileDiffOverLimitTruncated() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-diff-large");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "large.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("initial\n");
        }
        gitRepository.stageFile("large.txt");
        org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(repoDir);
        git.commit().setMessage("Initial commit").call();

        // Write > 1.2 MB of text changes to exceed the 1 MB diff cap
        try (FileWriter fw = new FileWriter(f1, true)) {
            char[] lineChars = new char[100];
            java.util.Arrays.fill(lineChars, 'x');
            String line = new String(lineChars) + "\n";
            for (int i = 0; i < 13_000; i++) {
                fw.write(line);
            }
        }

        String diff = gitRepository.getFileDiff("large.txt", false);
        assertTrue("Large diff must contain truncation marker", diff.contains(GitRepository.DIFF_TRUNCATED_MARKER));
        assertTrue("Diff string must end with truncation marker", diff.endsWith(GitRepository.DIFF_TRUNCATED_MARKER));
        assertTrue("Formatted diff must not exceed 1 MB + marker length",
                diff.length() <= GitRepository.MAX_DIFF_BYTES + GitRepository.DIFF_TRUNCATED_MARKER.length());
    }

    @Test
    public void testGetCommitFileDiffOverLimitTruncated() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-commit-diff-large");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "large.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("initial\n");
        }
        gitRepository.stageFile("large.txt");
        org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(repoDir);
        git.commit().setMessage("Initial commit").call();

        try (FileWriter fw = new FileWriter(f1, true)) {
            char[] lineChars = new char[100];
            java.util.Arrays.fill(lineChars, 'y');
            String line = new String(lineChars) + "\n";
            for (int i = 0; i < 13_000; i++) {
                fw.write(line);
            }
        }
        gitRepository.stageFile("large.txt");
        org.eclipse.jgit.revwalk.RevCommit largeCommit = git.commit().setMessage("Large commit").call();

        String diff = gitRepository.getCommitFileDiff(largeCommit.getName(), "large.txt");
        assertTrue("Commit diff must contain truncation marker", diff.contains(GitRepository.DIFF_TRUNCATED_MARKER));
        assertTrue("Formatted diff must not exceed 1 MB + marker length",
                diff.length() <= GitRepository.MAX_DIFF_BYTES + GitRepository.DIFF_TRUNCATED_MARKER.length());
    }

    @Test
    public void testGetDiffBetweenRefsForFileOverLimitTruncated() throws Exception {
        File repoDir = tempFolder.newFolder("test-repo-refs-diff-large");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "large.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("initial\n");
        }
        gitRepository.stageFile("large.txt");
        org.eclipse.jgit.api.Git git = org.eclipse.jgit.api.Git.open(repoDir);
        git.commit().setMessage("Initial commit").call();

        gitRepository.createBranch("large-branch", "master");
        gitRepository.checkoutBranch("large-branch");

        try (FileWriter fw = new FileWriter(f1, true)) {
            char[] lineChars = new char[100];
            java.util.Arrays.fill(lineChars, 'z');
            String line = new String(lineChars) + "\n";
            for (int i = 0; i < 13_000; i++) {
                fw.write(line);
            }
        }
        gitRepository.stageFile("large.txt");
        git.commit().setMessage("Large branch commit").call();

        String diff = gitRepository.getDiffBetweenRefsForFile("master", "large-branch", "large.txt");
        assertTrue("Refs diff must contain truncation marker", diff.contains(GitRepository.DIFF_TRUNCATED_MARKER));
        assertTrue("Formatted diff must not exceed 1 MB + marker length",
                diff.length() <= GitRepository.MAX_DIFF_BYTES + GitRepository.DIFF_TRUNCATED_MARKER.length());
    }

    @Test
    public void testConcurrentReadsAndWritesWithSafeClose() throws Exception {
        File repoDir = tempFolder.newFolder("test-concurrent-repo");
        gitRepository.setConfiguredDefaultBranch("master");
        gitRepository.openRepository(repoDir);

        File f1 = new File(repoDir, "file.txt");
        try (FileWriter fw = new FileWriter(f1)) {
            fw.write("line 1\n");
        }
        gitRepository.stageFile("file.txt");
        gitRepository.commit("Initial commit");

        int threadCount = 4;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger failures = new AtomicInteger(0);

        executor.submit(() -> {
            while (running.get()) {
                try {
                    gitRepository.getStagedFiles();
                } catch (IllegalStateException expectedOnClose) {
                } catch (Exception e) {
                    failures.incrementAndGet();
                }
            }
        });

        executor.submit(() -> {
            while (running.get()) {
                try {
                    gitRepository.getFileDiff("file.txt");
                } catch (IllegalStateException expectedOnClose) {
                } catch (Exception e) {
                    failures.incrementAndGet();
                }
            }
        });

        executor.submit(() -> {
            int i = 0;
            while (running.get()) {
                try {
                    if (i % 2 == 0) {
                        gitRepository.stageFile("file.txt");
                    } else {
                        gitRepository.unstageFile("file.txt");
                    }
                    i++;
                } catch (IllegalStateException expectedOnClose) {
                } catch (Exception e) {
                    failures.incrementAndGet();
                }
            }
        });

        Thread.sleep(150);

        gitRepository.close();
        running.set(false);

        executor.shutdown();
        assertTrue("Executor threads should terminate cleanly", executor.awaitTermination(3, TimeUnit.SECONDS));
        assertEquals("There should be zero lock or concurrency failures", 0, failures.get());
        assertTrue("Repository must report closed", gitRepository.isClosed());
    }
}
