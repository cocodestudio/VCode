package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.data.model.FileNode;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class FileTreeFilterTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void filterTree_matchesNestedFilesAutoExpandsAncestorsAndReportsCount() throws IOException {
        File root = tempFolder.newFolder("filter_proj");
        File deepDir = new File(root, "src/feature/auth");
        assertTrue(deepDir.mkdirs());
        File match1 = new File(deepDir, "LoginScreen.kt");
        File match2 = new File(root, "src/LoginHelper.kt");
        File other = new File(root, "src/MainActivity.kt");
        assertTrue(match1.createNewFile());
        assertTrue(match2.createNewFile());
        assertTrue(other.createNewFile());

        // Start with all nested folders collapsed to verify lazy filter scanning.
        List<FileNode> initialTree = FileTreeBuilder.buildTree(root, Collections.emptySet(), FileTreeOptions.DEFAULT);
        FileTreeFilter.FilterResult result = FileTreeFilter.filterTree(initialTree.get(0), "login", FileTreeOptions.DEFAULT);

        assertEquals(2, result.getMatchCount());
        assertNotNull(result.getFilteredRoot());
        assertTrue(result.getFilteredRoot().isExpanded());
        assertTrue(result.getMatchedAbsolutePaths().contains(match1.getAbsolutePath()));
        assertTrue(result.getMatchedAbsolutePaths().contains(match2.getAbsolutePath()));
    }

    @Test
    public void filterTree_returnsZeroMatchesForUnknownQuery() throws IOException {
        File root = tempFolder.newFolder("filter_empty");
        assertTrue(new File(root, "index.js").createNewFile());

        List<FileNode> tree = FileTreeBuilder.buildTree(root, Collections.emptySet(), FileTreeOptions.DEFAULT);
        FileTreeFilter.FilterResult result = FileTreeFilter.filterTree(tree.get(0), "zzzz_nonexistent", FileTreeOptions.DEFAULT);

        assertEquals(0, result.getMatchCount());
        assertTrue(result.getMatchedAbsolutePaths().isEmpty());
        assertTrue(result.getFilteredRoot().getChildren().isEmpty());
    }

    @Test
    public void collectAncestorPathsForReveal_returnsOrderedChainAndRejectsOutsideFile() throws IOException {
        File root = tempFolder.newFolder("reveal_proj");
        File outside = tempFolder.newFolder("outside_dir");
        File dirA = new File(root, "src");
        File dirB = new File(dirA, "ui");
        assertTrue(dirB.mkdirs());
        File target = new File(dirB, "Home.kt");
        assertTrue(target.createNewFile());
        File outsideFile = new File(outside, "Other.kt");
        assertTrue(outsideFile.createNewFile());

        List<String> ancestors = FileTreeFilter.collectAncestorPathsForReveal(root, target);
        assertEquals(2, ancestors.size());
        assertEquals(dirA.getAbsolutePath(), ancestors.get(0));
        assertEquals(dirB.getAbsolutePath(), ancestors.get(1));

        List<String> emptyForRootFile = FileTreeFilter.collectAncestorPathsForReveal(root, new File(root, "README.md"));
        assertTrue(emptyForRootFile.isEmpty());

        List<String> emptyForOutside = FileTreeFilter.collectAncestorPathsForReveal(root, outsideFile);
        assertTrue(emptyForOutside.isEmpty());
    }
}
