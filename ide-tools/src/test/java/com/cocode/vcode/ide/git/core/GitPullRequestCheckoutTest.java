package com.cocode.vcode.ide.git.core;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.RefSpec;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class GitPullRequestCheckoutTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static void writeText(File dir, String relPath, String content) throws Exception {
        File file = new File(dir, relPath);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String readTextNormalized(File dir, String relPath) throws Exception {
        return new String(Files.readAllBytes(new File(dir, relPath).toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    public void checkoutPullRequest_fetchesRefAndChecksOutLocalBranch() throws Exception {
        File bareDir = tempFolder.newFolder("remote.git");
        try (Git bare = Git.init().setBare(true).setInitialBranch("main").setDirectory(bareDir).call()) {
            assertTrue(bare.getRepository().isBare());
        }

        String remoteUri = bareDir.toURI().toString();
        File authorDir = tempFolder.newFolder("author");
        GitRepository authorRepo = new GitRepository();
        authorRepo.openRepository(authorDir);
        authorRepo.addRemote("origin", remoteUri);
        writeText(authorDir, "app.txt", "main content\n");
        authorRepo.stageAll();
        authorRepo.commit("Initial main", "Author", "author@example.com");
        authorRepo.pushToRemote("origin", null, null, "main", false);

        authorRepo.createBranch("feature-pr", "main");
        authorRepo.checkoutBranch("feature-pr");
        writeText(authorDir, "app.txt", "pr 42 content\n");
        authorRepo.stageAll();
        authorRepo.commit("PR 42 change", "Author", "author@example.com");
        String prSha = authorRepo.getCommitHistory().get(0).getSha();

        // Push feature branch commit to refs/pull/42/head on the bare remote.
        try (Git authorGit = Git.open(authorDir)) {
            authorGit.push()
                    .setRemote("origin")
                    .setRefSpecs(new RefSpec("refs/heads/feature-pr:refs/pull/42/head"))
                    .call();
        }
        authorRepo.close();

        // Confirm bare repo holds refs/pull/42/head.
        try (Git bare = Git.open(bareDir)) {
            Repository r = bare.getRepository();
            ObjectId prRef = r.resolve("refs/pull/42/head");
            assertEquals(prSha, prRef.getName());
            RefUpdate ignored = null;
        }

        File consumerDir = tempFolder.newFolder("consumer");
        GitOperationResult cloneRes = GitRepository.cloneRepo(null, remoteUri, consumerDir, null, null, null);
        assertTrue(cloneRes.isSuccess());

        GitRepository consumer = new GitRepository();
        try {
            consumer.openRepository(consumerDir);
            String checkedOut = consumer.checkoutPullRequest("origin", 42, null, null, null);
            assertEquals("pr-42", checkedOut);
            assertEquals("pr-42", consumer.getCurrentBranchName());
            assertEquals(prSha, consumer.getCommitHistory().get(0).getSha());
            assertEquals("pr 42 content\n", readTextNormalized(consumerDir, "app.txt"));
        } finally {
            consumer.close();
        }
    }
}
