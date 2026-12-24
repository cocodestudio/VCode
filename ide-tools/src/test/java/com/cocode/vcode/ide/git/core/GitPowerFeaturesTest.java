package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.RemoteItem;
import com.cocode.vcode.ide.git.model.RepoStateInfo;
import com.cocode.vcode.ide.git.model.TagItem;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class GitPowerFeaturesTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static void writeFile(File dir, String relPath, String content) throws Exception {
        File file = new File(dir, relPath);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String readFile(File dir, String relPath) throws Exception {
        return new String(Files.readAllBytes(new File(dir, relPath).toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    private GitRepository createInitializedRepo(String name) throws Exception {
        File repoDir = tempFolder.newFolder(name);
        GitRepository repo = new GitRepository();
        repo.openRepository(repoDir);
        writeFile(repoDir, "file.txt", "line1\nline2\n");
        repo.stageAll();
        repo.commit("Initial commit", "Test User", "test@example.com");
        return repo;
    }

    @Test
    public void tagsLifecycle_createLightweightAndAnnotatedListCheckoutAndDelete() throws Exception {
        GitRepository repo = createInitializedRepo("tags-repo");
        try {
            repo.createTag("v1.0.0", null, false, null, null, null);
            writeFile(repo.getRepoDir(), "file.txt", "line1\nline2\nline3\n");
            repo.stageAll();
            repo.commit("Second commit", "Test User", "test@example.com");
            repo.createTag("v1.1.0", null, true, "Release 1.1", "Test User", "test@example.com");

            List<TagItem> tags = repo.listTags();
            assertEquals(2, tags.size());
            TagItem annotated = tags.stream().filter(t -> t.getName().equals("v1.1.0")).findFirst().orElseThrow(AssertionError::new);
            TagItem lightweight = tags.stream().filter(t -> t.getName().equals("v1.0.0")).findFirst().orElseThrow(AssertionError::new);
            assertTrue(annotated.isAnnotated());
            assertEquals("Release 1.1", annotated.getMessage());
            assertFalse(lightweight.isAnnotated());

            repo.checkoutTag("v1.0.0");
            assertTrue(repo.getRepositoryStateSummary().isDetachedHead());
            assertEquals("line1\nline2\n", readFile(repo.getRepoDir(), "file.txt"));

            repo.checkoutBranch("main");
            repo.deleteTag("v1.0.0");
            assertEquals(1, repo.listTags().size());
        } finally {
            repo.close();
        }
    }

    @Test
    public void multiRemoteCrud_addListEditRenameRemove() throws Exception {
        GitRepository repo = createInitializedRepo("remotes-repo");
        try {
            assertTrue(repo.listRemotes().isEmpty());

            repo.addRemote("origin", "https://example.com/a.git");
            repo.addRemote("upstream", "https://example.com/b.git");
            assertEquals(2, repo.listRemotes().size());

            repo.setRemoteUrl("origin", "https://example.com/a-updated.git");
            RemoteItem origin = repo.listRemotes().stream()
                    .filter(r -> r.getName().equals("origin")).findFirst().orElseThrow(AssertionError::new);
            assertEquals("https://example.com/a-updated.git", origin.getFetchUrl());

            repo.renameRemote("upstream", "mirror");
            assertTrue(repo.listRemotes().stream().anyMatch(r -> r.getName().equals("mirror")));
            assertFalse(repo.listRemotes().stream().anyMatch(r -> r.getName().equals("upstream")));

            repo.removeRemote("mirror");
            assertEquals(1, repo.listRemotes().size());
        } finally {
            repo.close();
        }
    }

    @Test
    public void stashUpgrades_includeUntrackedPreviewDiffBranchFromStashAndClearAll() throws Exception {
        GitRepository repo = createInitializedRepo("stash-repo");
        try {
            File dir = repo.getRepoDir();
            writeFile(dir, "file.txt", "line1\nmodified\n");
            writeFile(dir, "untracked.txt", "hello untracked\n");

            repo.stashCreate("wip with untracked", true);
            assertEquals("line1\nline2\n", readFile(dir, "file.txt"));
            assertFalse(new File(dir, "untracked.txt").exists());
            assertEquals(1, repo.stashList().size());

            String diff = repo.getStashDiff(0);
            assertTrue(diff.contains("+modified"));
            assertTrue(diff.contains("-line2"));

            repo.createBranchFromStash(0, "stash-branch");
            assertEquals("stash-branch", repo.getCurrentBranchName());
            assertEquals("line1\nmodified\n", readFile(dir, "file.txt"));
            assertTrue(new File(dir, "untracked.txt").exists());

            repo.clearStashes();
            assertTrue(repo.stashList().isEmpty());
        } finally {
            repo.close();
        }
    }

    @Test
    public void mergeModes_noFfCreatesMergeCommitAndSquashStagesChanges() throws Exception {
        GitRepository repo = createInitializedRepo("merge-modes-repo");
        try {
            File dir = repo.getRepoDir();
            repo.createBranch("feat-noff", "main");
            repo.checkoutBranch("feat-noff");
            writeFile(dir, "noff.txt", "no-ff\n");
            repo.stageAll();
            repo.commit("Add noff", "Test User", "test@example.com");

            repo.checkoutBranch("main");
            repo.mergeBranch("feat-noff", GitRepository.MergeMode.NO_FF, "Test User", "test@example.com");
            List<CommitItem> history = repo.getCommitHistory();
            assertTrue(history.get(0).getMessage().contains("Merge"));

            repo.createBranch("feat-squash", "main");
            repo.checkoutBranch("feat-squash");
            writeFile(dir, "squash1.txt", "s1\n");
            repo.stageAll();
            repo.commit("Squash 1", "Test User", "test@example.com");
            writeFile(dir, "squash2.txt", "s2\n");
            repo.stageAll();
            repo.commit("Squash 2", "Test User", "test@example.com");

            repo.checkoutBranch("main");
            int commitsBeforeSquash = repo.getCommitHistory().size();
            repo.mergeBranch("feat-squash", GitRepository.MergeMode.SQUASH, "Test User", "test@example.com");
            assertEquals(commitsBeforeSquash, repo.getCommitHistory().size());
            assertFalse(repo.getStagedFiles().isEmpty());
        } finally {
            repo.close();
        }
    }

    @Test
    public void cherryPick_cleanApplyAndConflictDetection() throws Exception {
        GitRepository repo = createInitializedRepo("cherry-repo");
        try {
            File dir = repo.getRepoDir();
            repo.createBranch("feature", "main");
            repo.checkoutBranch("feature");
            writeFile(dir, "cherry.txt", "picked\n");
            repo.stageAll();
            repo.commit("Add cherry", "Test User", "test@example.com");
            String cleanSha = repo.getCommitHistory().get(0).getSha();

            writeFile(dir, "file.txt", "feature change\n");
            repo.stageAll();
            repo.commit("Conflict commit", "Test User", "test@example.com");
            String conflictSha = repo.getCommitHistory().get(0).getSha();

            repo.checkoutBranch("main");
            writeFile(dir, "file.txt", "main change\n");
            repo.stageAll();
            repo.commit("Main change", "Test User", "test@example.com");

            repo.cherryPick(cleanSha, "Test User", "test@example.com");
            assertTrue(new File(dir, "cherry.txt").exists());

            assertThrows(GitRepository.GitConflictException.class,
                    () -> repo.cherryPick(conflictSha, "Test User", "test@example.com"));
        } finally {
            repo.close();
        }
    }

    @Test
    public void rebase_cleanRebaseAndConflictAbort() throws Exception {
        GitRepository repo = createInitializedRepo("rebase-repo");
        try {
            File dir = repo.getRepoDir();
            repo.createBranch("topic", "main");
            repo.checkoutBranch("topic");
            writeFile(dir, "topic.txt", "topic\n");
            repo.stageAll();
            repo.commit("Topic commit", "Test User", "test@example.com");

            repo.checkoutBranch("main");
            writeFile(dir, "main.txt", "main\n");
            repo.stageAll();
            repo.commit("Main commit", "Test User", "test@example.com");

            repo.checkoutBranch("topic");
            repo.rebase("main");
            assertTrue(new File(dir, "main.txt").exists());
            assertTrue(new File(dir, "topic.txt").exists());
            assertEquals(RepoStateInfo.RepoState.SAFE, repo.getRepositoryStateSummary().getState());

            // Now trigger a rebase conflict and abort cleanly.
            writeFile(dir, "file.txt", "topic conflict\n");
            repo.stageAll();
            repo.commit("Topic conflict", "Test User", "test@example.com");

            repo.checkoutBranch("main");
            writeFile(dir, "file.txt", "main conflict\n");
            repo.stageAll();
            repo.commit("Main conflict", "Test User", "test@example.com");

            repo.checkoutBranch("topic");
            assertThrows(GitRepository.GitConflictException.class, () -> repo.rebase("main"));
            assertEquals(RepoStateInfo.RepoState.REBASING, repo.getRepositoryStateSummary().getState());

            repo.rebaseAbort();
            assertEquals(RepoStateInfo.RepoState.SAFE, repo.getRepositoryStateSummary().getState());
            assertEquals("topic conflict\n", readFile(dir, "file.txt"));
        } finally {
            repo.close();
        }
    }

    @Test
    public void detachedHeadCheckoutAndRepoStateSummaryAndStaleIndexLockRemoval() throws Exception {
        GitRepository repo = createInitializedRepo("state-repo");
        try {
            File dir = repo.getRepoDir();
            String firstSha = repo.getCommitHistory().get(0).getSha();
            writeFile(dir, "file.txt", "second\n");
            repo.stageAll();
            repo.commit("Second", "Test User", "test@example.com");

            repo.checkoutCommitDetached(firstSha);
            RepoStateInfo detached = repo.getRepositoryStateSummary();
            assertTrue(detached.isDetachedHead());
            assertEquals(firstSha.substring(0, 7), detached.getHeadShortSha());
            assertFalse(detached.hasIndexLock());

            File lockFile = new File(dir, ".git/index.lock");
            assertTrue(lockFile.createNewFile());
            assertTrue(repo.getRepositoryStateSummary().hasIndexLock());
            assertTrue(repo.removeStaleIndexLock());
            assertFalse(lockFile.exists());
            assertFalse(repo.getRepositoryStateSummary().hasIndexLock());
        } finally {
            repo.close();
        }
    }

    @Test
    public void pushForceWithLease_succeedsWhenExpectedAndRejectsWhenRemoteMoved() throws Exception {
        File bareDir = tempFolder.newFolder("remote.git");
        try (Git bare = Git.init().setBare(true).setInitialBranch("main").setDirectory(bareDir).call()) {
            Repository ignored = bare.getRepository();
            assertTrue(ignored.isBare());
        }

        GitRepository localA = createInitializedRepo("local-a");
        GitRepository localB = new GitRepository();
        try {
            String remoteUri = bareDir.toURI().toString();
            localA.addRemote("origin", remoteUri);
            localA.pushToRemote("origin", null, null, "main", false);
            localA.fetchFromRemote("origin", null, null);

            // Rewrite localA's history on main so a regular push would be non-fast-forward.
            localA.amendCommit("Rewritten commit A", "Test User", "test@example.com");
            String result = localA.pushToRemote("origin", null, null, "main", true);
            assertTrue(result.toLowerCase().contains("force push"));

            // Clone into localB and advance remote behind localA's back.
            File bDir = tempFolder.newFolder("local-b");
            GitOperationResult cloneRes = GitRepository.cloneRepo(null, remoteUri, bDir, null, null, null);
            assertTrue(cloneRes.isSuccess());
            localB.openRepository(bDir);
            writeFile(bDir, "b.txt", "from b\n");
            localB.stageAll();
            localB.commit("Commit from B", "Test User", "test@example.com");
            localB.pushToRemote("origin", null, null, "main", false);

            // localA still has stale tracking ref, so --force-with-lease must reject.
            localA.amendCommit("Stale rewrite A", "Test User", "test@example.com");
            assertThrows(Exception.class,
                    () -> localA.pushToRemote("origin", null, null, "main", true));
        } finally {
            localA.close();
            localB.close();
        }
    }
}
