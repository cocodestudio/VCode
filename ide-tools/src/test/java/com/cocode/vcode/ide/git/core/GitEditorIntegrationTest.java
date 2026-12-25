package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.git.model.ConflictBlock;
import com.cocode.vcode.ide.git.model.ConflictReplacement;
import com.cocode.vcode.ide.git.model.GitLineChange;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Pure-JVM unit tests for in-memory line diff hunks, single-block conflict resolution,
 * .gitignore helpers, and ignored-path detection.
 */
public class GitEditorIntegrationTest {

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
    public void computeLineChanges_detectsAddedModifiedAndDeletedLinesAndGuards() throws Exception {
        File repoDir = tempFolder.newFolder("gutter-diff-repo");
        gitRepository.openRepository(repoDir);

        File f = new File(repoDir, "sample.txt");
        writeText(f, "line1\nline2\nline3\nline4\n");
        gitRepository.stageFile("sample.txt");
        gitRepository.commit("initial", "Dev", "dev@example.com");

        // Clean file -> empty
        assertTrue(gitRepository.computeLineChanges("sample.txt", "line1\nline2\nline3\nline4\n").isEmpty());

        // Untracked file -> empty
        writeText(new File(repoDir, "new.txt"), "hello\n");
        assertTrue(gitRepository.computeLineChanges("new.txt", "hello\n").isEmpty());

        // Over 512 KB -> empty
        StringBuilder huge = new StringBuilder(520 * 1024);
        for (int i = 0; i < 520 * 1024; i++) {
            huge.append('a');
        }
        assertTrue(gitRepository.computeLineChanges("sample.txt", huge.toString()).isEmpty());

        // Modified line 2, deleted line 4, added line 5
        List<GitLineChange> modified = gitRepository.computeLineChanges(
                "sample.txt", "line1\nline2-edited\nline3\n");
        assertTrue(modified.stream().anyMatch(c -> c.getType() == GitLineChange.Type.MODIFIED && c.getStartLine() == 1));
        assertTrue(modified.stream().anyMatch(c -> c.getType() == GitLineChange.Type.DELETED));

        List<GitLineChange> added = gitRepository.computeLineChanges(
                "sample.txt", "line1\nline2\nline3\nline4\nline5\n");
        assertEquals(1, added.size());
        assertEquals(GitLineChange.Type.ADDED, added.get(0).getType());
        assertEquals(4, added.get(0).getStartLine());
        assertEquals(4, added.get(0).getEndLine());
    }

    @Test
    public void isPathTracked_distinguishesCommittedFilesFoldersUntrackedAndIgnored() throws Exception {
        File repoDir = tempFolder.newFolder("tracked-check-repo");
        gitRepository.openRepository(repoDir);

        File srcDir = new File(repoDir, "src");
        assertTrue(srcDir.mkdirs());
        writeText(new File(srcDir, "App.kt"), "fun main() {}\n");
        writeText(new File(repoDir, ".gitignore"), "build/\n");
        gitRepository.stageAll();
        gitRepository.commit("initial", "Dev", "dev@example.com");

        writeText(new File(repoDir, "new_untracked.kt"), "// untracked\n");
        File buildDir = new File(repoDir, "build");
        assertTrue(buildDir.mkdirs());
        writeText(new File(buildDir, "out.txt"), "ignored\n");

        assertTrue(gitRepository.isPathTracked("src/App.kt"));
        assertTrue(gitRepository.isPathTracked("src"));
        assertFalse(gitRepository.isPathTracked("new_untracked.kt"));
        assertFalse(gitRepository.isPathTracked("build/out.txt"));
        assertFalse(gitRepository.isPathTracked("build"));
        assertFalse(gitRepository.isPathTracked(""));
    }

    @Test
    public void findConflictBlocks_handlesStandardAndDiff3MarkersAndCrlf() {
        String content = "header\r\n"
                + "<<<<<<< HEAD\r\n"
                + "ours-1\r\n"
                + "=======\r\n"
                + "theirs-1\r\n"
                + ">>>>>>> feature\r\n"
                + "middle\r\n"
                + "<<<<<<< HEAD\r\n"
                + "ours-2\r\n"
                + "||||||| base\r\n"
                + "base-2\r\n"
                + "=======\r\n"
                + "theirs-2\r\n"
                + ">>>>>>> other\r\n"
                + "footer\r\n";

        List<ConflictBlock> blocks = GitRepository.findConflictBlocks(content);
        assertEquals(2, blocks.size());

        ConflictBlock first = blocks.get(0);
        assertEquals(0, first.getIndex());
        assertEquals(1, first.getStartLine());
        assertEquals(-1, first.getBaseLine());
        assertEquals(3, first.getSeparatorLine());
        assertEquals(5, first.getEndLine());
        assertEquals("HEAD", first.getCurrentLabel());
        assertEquals("feature", first.getIncomingLabel());

        ConflictBlock second = blocks.get(1);
        assertEquals(1, second.getIndex());
        assertEquals(7, second.getStartLine());
        assertEquals(9, second.getBaseLine());
        assertEquals(11, second.getSeparatorLine());
        assertEquals(13, second.getEndLine());
    }

    @Test
    public void resolveSingleConflictBlock_resolvesOnlyTargetBlockForAllStrategies() {
        String content = "top\n"
                + "<<<<<<< HEAD\n"
                + "a-ours\n"
                + "=======\n"
                + "a-theirs\n"
                + ">>>>>>> branch\n"
                + "mid\n"
                + "<<<<<<< HEAD\n"
                + "b-ours\n"
                + "=======\n"
                + "b-theirs\n"
                + ">>>>>>> branch\n"
                + "end\n";

        String resolvedOurs = GitRepository.resolveSingleConflictBlock(
                content, 0, GitRepository.ConflictStrategy.OURS);
        assertTrue(resolvedOurs.startsWith("top\na-ours\nmid\n"));
        assertTrue(resolvedOurs.contains("b-ours\n=======\nb-theirs\n"));

        String resolvedTheirs = GitRepository.resolveSingleConflictBlock(
                content, 1, GitRepository.ConflictStrategy.THEIRS);
        assertTrue(resolvedTheirs.contains("a-ours\n=======\na-theirs\n"));
        assertTrue(resolvedTheirs.endsWith("mid\nb-theirs\nend\n"));

        String resolvedBoth = GitRepository.resolveSingleConflictBlock(
                content, 0, GitRepository.ConflictStrategy.BOTH);
        assertTrue(resolvedBoth.startsWith("top\na-ours\na-theirs\nmid\n"));

        List<ConflictBlock> blocks = GitRepository.findConflictBlocks(content);
        ConflictReplacement edit = GitRepository.resolveConflictBlockReplacement(
                content, blocks.get(0), GitRepository.ConflictStrategy.OURS);
        assertEquals("a-ours\n", edit.getReplacementText());
    }

    @Test
    public void addToGitIgnore_createsAppendsDeduplicatesAndRejectsTraversal() throws Exception {
        File repoDir = tempFolder.newFolder("gitignore-repo");
        gitRepository.openRepository(repoDir);

        gitRepository.addToGitIgnore("./secret.log");
        gitRepository.addToGitIgnore("secret.log");
        gitRepository.addToGitIgnore("cache/data.bin");

        String text = new String(Files.readAllBytes(new File(repoDir, ".gitignore").toPath()), StandardCharsets.UTF_8);
        long count = text.lines().filter(l -> l.trim().equals("secret.log")).count();
        assertEquals("Duplicate entries must not be appended", 1, count);
        assertTrue(text.contains("cache/data.bin"));

        try {
            gitRepository.addToGitIgnore("../outside.txt");
            fail("Expected SecurityException for path traversal");
        } catch (SecurityException expected) {
            // Expected
        }
    }

    @Test
    public void getIgnoredPaths_returnsIgnoredEntriesFromStatus() throws Exception {
        File repoDir = tempFolder.newFolder("ignored-status-repo");
        gitRepository.openRepository(repoDir);

        gitRepository.addToGitIgnore("ignored.tmp");
        writeText(new File(repoDir, "ignored.tmp"), "skip");
        writeText(new File(repoDir, "tracked.txt"), "keep");

        Set<String> ignored = gitRepository.getIgnoredPaths();
        assertTrue(ignored.contains("ignored.tmp"));
        assertFalse(ignored.contains("tracked.txt"));
    }

    private static void writeText(File file, String text) throws Exception {
        try (FileWriter fw = new FileWriter(file)) {
            fw.write(text);
        }
    }
}
