package com.cocode.vcode.ide.ui.diff;

import com.cocode.vcode.ide.git.core.GitRepository;

import org.eclipse.jgit.api.Git;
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
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies DiffViewerViewModel word-level diffing, 500-character LCS protection on minified
 * files, and off-main-thread diff parsing.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class DiffViewerViewModelTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void computeWordDelta_shortLines_computesWordLevelRanges() {
        String oldLine = "const value = oldIdentifier + 1;";
        String newLine = "const value = newIdentifier + 1;";

        DiffViewerViewModel.WordDiffResult result =
                DiffViewerViewModel.computeWordDelta(oldLine, newLine);

        assertFalse("Short modified lines should run word-level LCS", result.lcsBypassed);
        assertEquals(1, result.oldRanges.size());
        assertEquals(1, result.newRanges.size());

        DiffViewerViewModel.DiffRange oldRange = result.oldRanges.get(0);
        DiffViewerViewModel.DiffRange newRange = result.newRanges.get(0);
        assertEquals("oldIdentifier", oldLine.substring(oldRange.start, oldRange.end));
        assertEquals("newIdentifier", newLine.substring(newRange.start, newRange.end));
    }

    @Test
    public void computeWordDelta_exact500CharLine_stillRunsWordLcs() {
        String prefix = repeatChar('a', 494);
        String oldLine = prefix + " alpha";
        String newLine = prefix + " omega";
        assertEquals(DiffViewerViewModel.MAX_WORD_DIFF_LINE_LENGTH, oldLine.length());
        assertEquals(DiffViewerViewModel.MAX_WORD_DIFF_LINE_LENGTH, newLine.length());

        DiffViewerViewModel.WordDiffResult result =
                DiffViewerViewModel.computeWordDelta(oldLine, newLine);

        assertFalse("Exactly 500 chars must not trip the > 500 bypass", result.lcsBypassed);
        assertEquals(1, result.oldRanges.size());
        assertEquals(1, result.newRanges.size());
        assertEquals("alpha", oldLine.substring(result.oldRanges.get(0).start, result.oldRanges.get(0).end));
        assertEquals("omega", newLine.substring(result.newRanges.get(0).start, result.newRanges.get(0).end));
    }

    @Test
    public void computeWordDelta_eitherLineExceeds500_bypassesLcsWithFullLineBlock() {
        String longOldLine = repeatChar('x', 501);
        String shortNewLine = "short Replacement";

        DiffViewerViewModel.WordDiffResult oldLongResult =
                DiffViewerViewModel.computeWordDelta(longOldLine, shortNewLine);
        assertTrue("oldLine > 500 must bypass LCS", oldLongResult.lcsBypassed);
        assertEquals(1, oldLongResult.oldRanges.size());
        assertEquals(0, oldLongResult.oldRanges.get(0).start);
        assertEquals(longOldLine.length(), oldLongResult.oldRanges.get(0).end);
        assertEquals(1, oldLongResult.newRanges.size());
        assertEquals(0, oldLongResult.newRanges.get(0).start);
        assertEquals(shortNewLine.length(), oldLongResult.newRanges.get(0).end);

        String shortOldLine = "short Original";
        String longNewLine = repeatChar('y', 501);

        DiffViewerViewModel.WordDiffResult newLongResult =
                DiffViewerViewModel.computeWordDelta(shortOldLine, longNewLine);
        assertTrue("newLine > 500 must bypass LCS", newLongResult.lcsBypassed);
        assertEquals(1, newLongResult.oldRanges.size());
        assertEquals(0, newLongResult.oldRanges.get(0).start);
        assertEquals(shortOldLine.length(), newLongResult.oldRanges.get(0).end);
        assertEquals(1, newLongResult.newRanges.size());
        assertEquals(0, newLongResult.newRanges.get(0).start);
        assertEquals(longNewLine.length(), newLongResult.newRanges.get(0).end);
    }

    @Test
    public void parseUnifiedDiff_massiveMinifiedBundle_completesRapidlyWithoutOom() {
        StringBuilder minOld = new StringBuilder();
        StringBuilder minNew = new StringBuilder();
        for (int i = 0; i < 4000; i++) {
            minOld.append("function a").append(i).append("(x){return x+").append(i).append(";}");
            minNew.append("function b").append(i).append("(y){return y*").append(i).append(";}");
        }
        assertTrue(minOld.length() > 100_000);
        assertTrue(minNew.length() > 100_000);

        String rawDiff = ""
                + "diff --git a/dist/bundle.min.js b/dist/bundle.min.js\n"
                + "--- a/dist/bundle.min.js\n"
                + "+++ b/dist/bundle.min.js\n"
                + "@@ -1 +1 @@\n"
                + "-" + minOld + "\n"
                + "+" + minNew + "\n";

        long startNs = System.nanoTime();
        DiffViewerViewModel.DiffRenderData renderData = DiffViewerViewModel.parseUnifiedDiff(rawDiff);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);

        assertTrue("Minified diff parse should finish in well under 2 seconds, took " + elapsedMs + "ms",
                elapsedMs < 2000L);
        assertEquals(1, renderData.deletions);
        assertEquals(1, renderData.additions);

        List<DiffViewerViewModel.DiffLineItem> lines = renderData.lines;
        DiffViewerViewModel.DiffLineItem removedItem = findFirstByType(lines, DiffViewerViewModel.DiffLineType.REMOVED);
        DiffViewerViewModel.DiffLineItem addedItem = findFirstByType(lines, DiffViewerViewModel.DiffLineType.ADDED);
        assertNotNull(removedItem);
        assertNotNull(addedItem);

        assertEquals(1, removedItem.wordHighlights.size());
        assertEquals(0, removedItem.wordHighlights.get(0).start);
        assertEquals(minOld.length(), removedItem.wordHighlights.get(0).end);

        assertEquals(1, addedItem.wordHighlights.size());
        assertEquals(0, addedItem.wordHighlights.get(0).start);
        assertEquals(minNew.length(), addedItem.wordHighlights.get(0).end);
    }

    @Test
    public void loadDiff_minifiedWorkingTreeChange_publishesRenderDataOffUiThread() throws Exception {
        File repoDir = tempFolder.newFolder("minified-diff-repo");
        GitRepository repo = new GitRepository();
        repo.setConfiguredDefaultBranch("main");
        repo.openRepository(repoDir);

        File minFile = new File(repoDir, "app.min.js");
        String initialMin = repeatPattern("var e=function(t){return t+1};", 40);
        try (FileWriter fw = new FileWriter(minFile)) {
            fw.write(initialMin);
        }
        repo.stageFile("app.min.js");
        Git jgit = Git.open(repoDir);
        jgit.commit().setMessage("Add minified bundle").setAuthor("Dev", "dev@example.com").call();
        jgit.close();

        String modifiedMin = repeatPattern("var e=function(t){return t*2};", 40);
        try (FileWriter fw = new FileWriter(minFile)) {
            fw.write(modifiedMin);
        }
        repo.close();

        DiffViewerViewModel vm = new DiffViewerViewModel(RuntimeEnvironment.getApplication());
        vm.loadDiff(repoDir.getAbsolutePath(), "app.min.js", false, null);

        DiffViewerViewModel.DiffRenderData rendered = null;
        for (int i = 0; i < 60; i++) {
            ShadowLooper.runUiThreadTasksIncludingDelayedTasks();
            rendered = vm.getDiffRenderData().getValue();
            if (rendered != null) {
                break;
            }
            Thread.sleep(20);
        }

        assertNotNull("DiffRenderData LiveData must be populated", rendered);
        assertEquals(1, rendered.deletions);
        assertEquals(1, rendered.additions);
        DiffViewerViewModel.DiffLineItem removedItem = findFirstByType(rendered.lines, DiffViewerViewModel.DiffLineType.REMOVED);
        DiffViewerViewModel.DiffLineItem addedItem = findFirstByType(rendered.lines, DiffViewerViewModel.DiffLineType.ADDED);
        assertNotNull(removedItem);
        assertNotNull(addedItem);
        assertEquals(initialMin.length(), removedItem.wordHighlights.get(0).end);
        assertEquals(modifiedMin.length(), addedItem.wordHighlights.get(0).end);
    }

    private static DiffViewerViewModel.DiffLineItem findFirstByType(List<DiffViewerViewModel.DiffLineItem> items,
                                                                    DiffViewerViewModel.DiffLineType type) {
        for (DiffViewerViewModel.DiffLineItem item : items) {
            if (item.type == type) {
                return item;
            }
        }
        return null;
    }

    private static String repeatChar(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    private static String repeatPattern(String pattern, int count) {
        StringBuilder sb = new StringBuilder(pattern.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(pattern);
        }
        return sb.toString();
    }
}
