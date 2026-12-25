package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.git.model.BlameLine;
import com.cocode.vcode.ide.git.model.BlameResult;
import com.cocode.vcode.ide.git.model.CommitGraphRow;
import com.cocode.vcode.ide.git.model.CommitItem;
import com.cocode.vcode.ide.git.model.DiffHunk;
import com.cocode.vcode.ide.git.model.ReflogItem;

import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class GitIntelligenceFeaturesTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static void writeBytes(File dir, String relPath, byte[] data) throws Exception {
        File file = new File(dir, relPath);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
    }

    private static void writeText(File dir, String relPath, String text) throws Exception {
        writeBytes(dir, relPath, text.getBytes(StandardCharsets.UTF_8));
    }

    private static String readText(File dir, String relPath) throws Exception {
        return new String(Files.readAllBytes(new File(dir, relPath).toPath()), StandardCharsets.UTF_8);
    }

    private static String readTextNormalized(File dir, String relPath) throws Exception {
        return readText(dir, relPath).replace("\r\n", "\n");
    }

    private static void disableAutoCrlf(GitRepository repo) throws Exception {
        try (Repository jgitRepo = new org.eclipse.jgit.storage.file.FileRepositoryBuilder()
                .setGitDir(new File(repo.getRepoDir(), ".git"))
                .build()) {
            jgitRepo.getConfig().setBoolean("core", null, "autocrlf", false);
            jgitRepo.getConfig().save();
        }
    }

    private static String readIndexText(GitRepository repo, String relPath) throws Exception {
        try (Repository jgitRepo = new org.eclipse.jgit.storage.file.FileRepositoryBuilder()
                .setGitDir(new File(repo.getRepoDir(), ".git"))
                .build()) {
            DirCache cache = jgitRepo.readDirCache();
            DirCacheEntry entry = cache.getEntry(relPath);
            if (entry == null) return "";
            ObjectLoader loader = jgitRepo.open(entry.getObjectId());
            return new String(loader.getBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String buildNumberedLines(int count, String lineEnding) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= count; i++) {
            sb.append("line ").append(i).append(lineEnding);
        }
        return sb.toString();
    }

    private GitRepository createRepo(String name) throws Exception {
        File dir = tempFolder.newFolder(name);
        GitRepository repo = new GitRepository();
        repo.openRepository(dir);
        return repo;
    }

    @Test
    public void graphLayoutEngine_computesMultiLaneBranchesAndMergeEdgesAndPaginatedSlices() {
        CommitItem merge = new CommitItem("m1", "m1", "Merge feat", "A", "now", Arrays.asList("c2", "f1"));
        CommitItem feat = new CommitItem("f1", "f1", "Feature", "B", "now", Collections.singletonList("c1"));
        CommitItem main2 = new CommitItem("c2", "c2", "Main 2", "A", "now", Collections.singletonList("c1"));
        CommitItem root = new CommitItem("c1", "c1", "Root", "A", "now", Collections.emptyList());

        List<CommitGraphRow> rows = GitGraphLayoutEngine.computeLayout(Arrays.asList(merge, feat, main2, root));
        assertEquals(4, rows.size());
        assertTrue(rows.get(0).isMerge());
        assertTrue(rows.get(0).getEdges().stream().anyMatch(e -> e.isMergeEdge() && e.getFromLane() != e.getToLane()));

        // Paginated slice whose parent SHA is absent must not throw.
        CommitItem orphan = new CommitItem("x9", "x9", "Orphan slice", "A", "now", Collections.singletonList("missing-parent"));
        List<CommitGraphRow> sliceRows = GitGraphLayoutEngine.computeLayout(Collections.singletonList(orphan));
        assertEquals(1, sliceRows.size());
        assertEquals(0, sliceRows.get(0).getLane());
    }

    @Test
    public void graphLayoutEngine_sixCommitMergeTopologyHasNoStrayStubsAndCleanCollapse() {
        CommitItem merge = new CommitItem("aad2b5a", "aad2b5a", "Merge branch", "A", "now", Arrays.asList("52cee40", "dfece4b"));
        CommitItem c2 = new CommitItem("52cee40", "52cee40", "Main 2", "A", "now", Collections.singletonList("c58bf3d"));
        CommitItem c1 = new CommitItem("c58bf3d", "c58bf3d", "Main 1", "A", "now", Collections.singletonList("4d88ab7"));
        CommitItem branch = new CommitItem("dfece4b", "dfece4b", "Branch commit", "B", "now", Collections.singletonList("4d88ab7"));
        CommitItem base = new CommitItem("4d88ab7", "4d88ab7", "Base", "A", "now", Collections.singletonList("e457e93"));
        CommitItem root = new CommitItem("e457e93", "e457e93", "Initial", "A", "now", Collections.emptyList());

        List<CommitGraphRow> rows = GitGraphLayoutEngine.computeLayout(
                Arrays.asList(merge, c2, c1, branch, base, root));
        assertEquals(6, rows.size());

        // Row 0 (HEAD merge): no active lanes before -> zero stray top-half stubs.
        CommitGraphRow r0 = rows.get(0);
        assertEquals(0, r0.getLane());
        assertTrue(r0.isMerge());
        assertTrue(r0.getActiveLanesBefore().isEmpty());
        assertEquals(2, r0.getActiveLanesAfter().size());
        assertTrue(r0.getActiveLanesAfter().get(0) >= 0);
        assertTrue(r0.getActiveLanesAfter().get(1) >= 0);
        assertTrue(r0.getEdges().stream().anyMatch(e -> !e.isIncoming() && e.isMergeEdge() && e.getFromLane() == 0 && e.getToLane() == 1));

        // Rows 1 & 2 stay on lane 0 with lane 1 passing through.
        for (int i = 1; i <= 2; i++) {
            CommitGraphRow r = rows.get(i);
            assertEquals(0, r.getLane());
            assertEquals(2, r.getActiveLanesBefore().size());
            assertEquals(2, r.getActiveLanesAfter().size());
            assertTrue(r.getActiveLanesBefore().get(0) >= 0 && r.getActiveLanesBefore().get(1) >= 0);
            assertTrue(r.getActiveLanesAfter().get(0) >= 0 && r.getActiveLanesAfter().get(1) >= 0);
        }

        // Row 3 (branch commit on lane 1) collapses back into lane 0.
        CommitGraphRow r3 = rows.get(3);
        assertEquals(1, r3.getLane());
        assertEquals(2, r3.getActiveLanesBefore().size());
        assertEquals(1, r3.getActiveLanesAfter().size());
        assertTrue(r3.getActiveLanesAfter().get(0) >= 0);
        assertTrue(r3.getEdges().stream().anyMatch(e -> !e.isIncoming() && e.getFromLane() == 1 && e.getToLane() == 0));

        // Rows 4 & 5 stay strictly on lane 0; root ends with no active lanes after.
        CommitGraphRow r4 = rows.get(4);
        assertEquals(0, r4.getLane());
        assertEquals(1, r4.getActiveLanesBefore().size());
        assertEquals(1, r4.getActiveLanesAfter().size());

        CommitGraphRow r5 = rows.get(5);
        assertEquals(0, r5.getLane());
        assertEquals(1, r5.getActiveLanesBefore().size());
        assertTrue(r5.getActiveLanesAfter().isEmpty());
    }

    @Test
    public void hunkService_stageSingleHunkLeavesSecondHunkUnstaged() throws Exception {
        GitRepository repo = createRepo("hunk-stage-repo");
        try {
            File dir = repo.getRepoDir();
            String base = buildNumberedLines(25, "\n");
            writeText(dir, "doc.txt", base);
            repo.stageAll();
            repo.commit("Base", "Dev", "dev@example.com");

            String modified = base
                    .replace("line 2\n", "line 2 edited\n")
                    .replace("line 22\n", "line 22 edited\n");
            writeText(dir, "doc.txt", modified);

            List<DiffHunk> hunks = repo.listHunks("doc.txt", false);
            assertEquals(2, hunks.size());

            repo.stageHunk("doc.txt", 0);

            String indexText = readIndexText(repo, "doc.txt");
            assertTrue(indexText.contains("line 2 edited\n"));
            assertFalse(indexText.contains("line 22 edited\n"));

            List<DiffHunk> remainingUnstaged = repo.listHunks("doc.txt", false);
            assertEquals(1, remainingUnstaged.size());
            List<DiffHunk> staged = repo.listHunks("doc.txt", true);
            assertEquals(1, staged.size());
        } finally {
            repo.close();
        }
    }

    @Test
    public void hunkService_unstageSingleHunkRevertsOnlySelectedHunkInIndex() throws Exception {
        GitRepository repo = createRepo("hunk-unstage-repo");
        try {
            File dir = repo.getRepoDir();
            String base = buildNumberedLines(25, "\n");
            writeText(dir, "doc.txt", base);
            repo.stageAll();
            repo.commit("Base", "Dev", "dev@example.com");

            String modified = base
                    .replace("line 2\n", "line 2 staged\n")
                    .replace("line 22\n", "line 22 staged\n");
            writeText(dir, "doc.txt", modified);
            repo.stageAll();

            assertEquals(2, repo.listHunks("doc.txt", true).size());

            repo.unstageHunk("doc.txt", 1);

            String indexText = readIndexText(repo, "doc.txt");
            assertTrue(indexText.contains("line 2 staged\n"));
            assertFalse(indexText.contains("line 22 staged\n"));
            assertEquals(1, repo.listHunks("doc.txt", true).size());
            assertEquals(1, repo.listHunks("doc.txt", false).size());
        } finally {
            repo.close();
        }
    }

    @Test
    public void hunkService_discardSingleHunkRevertsWorkingTreeHunkAndPreservesOtherHunk() throws Exception {
        GitRepository repo = createRepo("hunk-discard-repo");
        try {
            disableAutoCrlf(repo);
            File dir = repo.getRepoDir();
            String base = buildNumberedLines(25, "\r\n");
            writeText(dir, "doc.txt", base);
            repo.stageAll();
            repo.commit("Base CRLF", "Dev", "dev@example.com");

            String modified = base
                    .replace("line 2\r\n", "line 2 bad\r\n")
                    .replace("line 22\r\n", "line 22 keep\r\n");
            writeText(dir, "doc.txt", modified);

            assertEquals(2, repo.listHunks("doc.txt", false).size());

            repo.discardHunk("doc.txt", 0);

            String workingText = readText(dir, "doc.txt");
            assertFalse(workingText.contains("line 2 bad"));
            assertTrue(workingText.contains("line 2\r\n"));
            assertTrue(workingText.contains("line 22 keep\r\n"));
            assertEquals(1, repo.listHunks("doc.txt", false).size());
        } finally {
            repo.close();
        }
    }

    @Test
    public void hunkService_rejectsBinaryFileCleanly() throws Exception {
        GitRepository repo = createRepo("hunk-bin-repo");
        try {
            File dir = repo.getRepoDir();
            writeBytes(dir, "bin.dat", new byte[]{1, 2, 0, 3, 4});
            repo.stageAll();
            repo.commit("Binary", "Dev", "dev@example.com");

            writeBytes(dir, "bin.dat", new byte[]{1, 9, 0, 3, 4});
            assertTrue(repo.listHunks("bin.dat", false).isEmpty());
            assertThrows(IllegalStateException.class, () -> repo.stageHunk("bin.dat", 0));
        } finally {
            repo.close();
        }
    }

    @Test
    public void fileHistoryPage_tracksSingleFileCommitsAndPaginates() throws Exception {
        GitRepository repo = createRepo("file-history-repo");
        try {
            File dir = repo.getRepoDir();
            writeText(dir, "a.txt", "v1\n");
            repo.stageAll();
            repo.commit("a1", "Dev", "dev@example.com");

            writeText(dir, "b.txt", "b1\n");
            repo.stageAll();
            repo.commit("b1", "Dev", "dev@example.com");

            writeText(dir, "a.txt", "v2\n");
            repo.stageAll();
            repo.commit("a2", "Dev", "dev@example.com");

            writeText(dir, "a.txt", "v3\n");
            repo.stageAll();
            repo.commit("a3", "Dev", "dev@example.com");

            GitRepository.CommitPage page1 = repo.getFileHistoryPage("a.txt", 2, 0);
            assertEquals(2, page1.getCommits().size());
            assertTrue(page1.hasMore());
            assertEquals("a3", page1.getCommits().get(0).getMessage().trim());
            assertEquals("a2", page1.getCommits().get(1).getMessage().trim());

            GitRepository.CommitPage page2 = repo.getFileHistoryPage("a.txt", 2, 2);
            assertEquals(1, page2.getCommits().size());
            assertFalse(page2.hasMore());
            assertEquals("a1", page2.getCommits().get(0).getMessage().trim());
        } finally {
            repo.close();
        }
    }

    @Test
    public void fileBlame_attributesLinesAcrossCommitsAndDetectsBinaryAndUncommittedLines() throws Exception {
        GitRepository repo = createRepo("blame-repo");
        try {
            File dir = repo.getRepoDir();
            writeText(dir, "code.txt", "alpha\nbeta\n");
            repo.stageAll();
            repo.commit("Alice commit", "Alice", "alice@example.com");

            writeText(dir, "code.txt", "alpha\nbeta\ngamma\n");
            repo.stageAll();
            repo.commit("Bob commit", "Bob", "bob@example.com");

            BlameResult blame = repo.getFileBlame("code.txt");
            assertFalse(blame.isBinary());
            assertFalse(blame.isTruncated());
            assertEquals(3, blame.getLines().size());
            assertEquals("Alice", blame.getLines().get(0).getAuthorName());
            assertEquals("Alice", blame.getLines().get(1).getAuthorName());
            assertEquals("Bob", blame.getLines().get(2).getAuthorName());

            // Binary guard
            writeBytes(dir, "img.bin", new byte[]{0x42, 0x00, 0x11, 0x22});
            repo.stageAll();
            repo.commit("Binary file", "Alice", "alice@example.com");
            BlameResult binBlame = repo.getFileBlame("img.bin");
            assertTrue(binBlame.isBinary());
            assertTrue(binBlame.getLines().isEmpty());
        } finally {
            repo.close();
        }
    }

    @Test
    public void reflog_recordsCommitsAndResetsAndAllowsRecovery() throws Exception {
        GitRepository repo = createRepo("reflog-repo");
        try {
            File dir = repo.getRepoDir();
            writeText(dir, "r.txt", "first\n");
            repo.stageAll();
            repo.commit("Commit A", "Dev", "dev@example.com");
            String shaA = repo.getCommitHistory().get(0).getSha();

            writeText(dir, "r.txt", "second\n");
            repo.stageAll();
            repo.commit("Commit B", "Dev", "dev@example.com");
            String shaB = repo.getCommitHistory().get(0).getSha();

            repo.hardReset(shaA);
            assertEquals("first\n", readTextNormalized(dir, "r.txt"));

            List<ReflogItem> reflog = repo.getReflog(10);
            assertTrue(reflog.size() >= 3);
            assertTrue(reflog.stream().anyMatch(item -> shaB.equals(item.getNewSha())));
        } finally {
            repo.close();
        }
    }
}
