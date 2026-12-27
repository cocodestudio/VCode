package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.data.model.FileNode;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileTreeEngineTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void fileNodeCachesDirectoryAndRelativePathWithoutExtraDiskStats() throws IOException {
        File root = tempFolder.newFolder("project");
        File dir = new File(root, "src");
        assertTrue(dir.mkdirs());
        File file = new File(dir, "Main.java");
        assertTrue(file.createNewFile());

        FileNode dirNode = new FileNode(dir, 1, true, "src", 1234L, true);
        FileNode fileNode = new FileNode(file, 2, false, "src/Main.java", 5678L, true);

        // Delete on disk to confirm cached fields do not re-stat the filesystem.
        assertTrue(file.delete());
        assertTrue(dir.delete());

        assertTrue(dirNode.isDirectory());
        assertEquals("src", dirNode.getRelativePath());
        assertEquals(1234L, dirNode.getLastModified());
        assertFalse(fileNode.isDirectory());
        assertEquals("src/Main.java", fileNode.getRelativePath());
        assertEquals(5678L, fileNode.getLastModified());
    }

    @Test
    public void filePathValidator_rejectsTraversalAndIllegalCharsAndAllowsSafeNestedPaths() throws IOException {
        File parent = tempFolder.newFolder("workspace");

        assertFalse(FilePathValidator.validateSingleName(null).isValid());
        assertFalse(FilePathValidator.validateSingleName("").isValid());
        assertFalse(FilePathValidator.validateSingleName("   ").isValid());
        assertFalse(FilePathValidator.validateSingleName(".").isValid());
        assertFalse(FilePathValidator.validateSingleName("..").isValid());
        assertFalse(FilePathValidator.validateSingleName("foo/bar").isValid());
        assertFalse(FilePathValidator.validateSingleName("foo\\bar").isValid());
        assertFalse(FilePathValidator.validateSingleName("bad\0name").isValid());
        assertFalse(FilePathValidator.validateSingleName("trailing.").isValid());
        assertFalse(FilePathValidator.validateSingleName(" leading").isValid());
        assertFalse(FilePathValidator.validateSingleName("trailing ").isValid());
        assertTrue(FilePathValidator.validateSingleName("helper.ts").isValid());

        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "../evil.txt").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "a/../b.txt").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "./x.txt").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, ".").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "a\\b.txt").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "a\0b.txt").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "/abs.txt").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "dir/").isValid());
        assertFalse(FilePathValidator.validateRelativeCreationPath(parent, "dir//file.ts").isValid());

        FilePathValidator.ValidationResult ok = FilePathValidator.validateRelativeCreationPath(parent, "src/utils/helper.ts");
        assertTrue(ok.isValid());
        assertEquals("src/utils/helper.ts", ok.getNormalizedPath());
    }

    @Test
    public void filePathValidator_isSameOrDescendantDetectsSelfAndNestedTarget() throws IOException {
        File root = tempFolder.newFolder("root");
        File src = new File(root, "src");
        File nested = new File(src, "components/ui");
        File sibling = new File(root, "src2");
        assertTrue(nested.mkdirs());
        assertTrue(sibling.mkdirs());

        assertTrue(FilePathValidator.isSameOrDescendant(src, src));
        assertTrue(FilePathValidator.isSameOrDescendant(src, nested));
        assertFalse(FilePathValidator.isSameOrDescendant(src, root));
        assertFalse(FilePathValidator.isSameOrDescendant(src, sibling));
    }

    @Test
    public void fileTreeBuilder_compactsSingleChildDirectoryChainsAndStopsAtMultiChildBranch() throws IOException {
        File root = tempFolder.newFolder("compact_proj");
        File chainLeaf = new File(root, "a/b/c");
        assertTrue(chainLeaf.mkdirs());
        assertTrue(new File(chainLeaf, "file.kt").createNewFile());

        File branchA = new File(root, "x/y/left");
        File branchB = new File(root, "x/y/right");
        assertTrue(branchA.mkdirs());
        assertTrue(branchB.mkdirs());

        FileTreeOptions compactedOpts = new FileTreeOptions(FileTreeSortMode.NAME_ASC, true, true, true, 2000);
        List<FileNode> compactedTree = FileTreeBuilder.buildTree(root, Collections.emptySet(), compactedOpts);
        List<FileNode> topLevel = compactedTree.get(0).getChildren();

        assertEquals(2, topLevel.size());
        assertEquals("a/b/c", topLevel.get(0).getDisplayName());
        assertEquals(3, topLevel.get(0).getCompactChain().size());
        assertEquals("x/y", topLevel.get(1).getDisplayName());
        assertEquals(2, topLevel.get(1).getCompactChain().size());

        List<FileNode> uncompactedTree = FileTreeBuilder.buildTree(root, Collections.emptySet(), FileTreeOptions.DEFAULT);
        List<FileNode> rawTop = uncompactedTree.get(0).getChildren();
        assertEquals("a", rawTop.get(0).getDisplayName());
        assertEquals("x", rawTop.get(1).getDisplayName());
    }

    @Test
    public void fileTreeBuilder_respectsSortModesAndHiddenFileToggle() throws IOException {
        File root = tempFolder.newFolder("sort_proj");
        File zFile = new File(root, "z.txt");
        File aFile = new File(root, "a.js");
        File hidden = new File(root, ".env");
        assertTrue(zFile.createNewFile());
        assertTrue(aFile.createNewFile());
        assertTrue(hidden.createNewFile());
        assertTrue(aFile.setLastModified(10_000L));
        assertTrue(zFile.setLastModified(50_000L));
        assertTrue(hidden.setLastModified(5_000L));

        List<FileNode> nameAsc = FileTreeBuilder.buildTree(
                root, Collections.emptySet(), new FileTreeOptions(FileTreeSortMode.NAME_ASC, true, false, false, 100));
        assertEquals(2, nameAsc.get(0).getChildren().size());
        assertEquals("a.js", nameAsc.get(0).getChildren().get(0).getName());
        assertEquals("z.txt", nameAsc.get(0).getChildren().get(1).getName());

        List<FileNode> nameDesc = FileTreeBuilder.buildTree(
                root, Collections.emptySet(), new FileTreeOptions(FileTreeSortMode.NAME_DESC, true, false, false, 100));
        assertEquals("z.txt", nameDesc.get(0).getChildren().get(0).getName());

        List<FileNode> typeAsc = FileTreeBuilder.buildTree(
                root, Collections.emptySet(), new FileTreeOptions(FileTreeSortMode.TYPE_ASC, true, false, false, 100));
        assertEquals("a.js", typeAsc.get(0).getChildren().get(0).getName());
        assertEquals("z.txt", typeAsc.get(0).getChildren().get(1).getName());

        List<FileNode> modDesc = FileTreeBuilder.buildTree(
                root, Collections.emptySet(), new FileTreeOptions(FileTreeSortMode.MODIFIED_DESC, true, false, false, 100));
        assertEquals("z.txt", modDesc.get(0).getChildren().get(0).getName());

        List<FileNode> withHidden = FileTreeBuilder.buildTree(
                root, Collections.emptySet(), new FileTreeOptions(FileTreeSortMode.NAME_ASC, true, true, false, 100));
        assertEquals(3, withHidden.get(0).getChildren().size());
    }

    @Test
    public void fileTreeBuilder_breaksSymlinkLoopsWithoutStackOverflow() throws IOException {
        File root = tempFolder.newFolder("cycle_proj");
        File sub = new File(root, "sub");
        assertTrue(sub.mkdirs());

        // Always verify the canonical-set cycle guard even without OS symlink privileges.
        Set<String> ancestors = new HashSet<>();
        ancestors.add(root.getCanonicalPath());
        assertTrue(FileTreeBuilder.wouldCreateCycle(ancestors, root));
        assertFalse(FileTreeBuilder.wouldCreateCycle(ancestors, sub));

        File link = new File(sub, "loop_to_root");
        boolean linkCreated = false;
        try {
            Files.createSymbolicLink(link.toPath(), root.toPath());
            linkCreated = true;
        } catch (UnsupportedOperationException | SecurityException | IOException ignored) {
            // Windows without Developer Mode / symlink privilege cannot create symbolic links.
        }
        Assume.assumeTrue("OS does not allow creating symbolic links in this environment", linkCreated);

        Set<String> expanded = new HashSet<>();
        expanded.add(sub.getAbsolutePath());
        expanded.add(link.getAbsolutePath());
        List<FileNode> tree = FileTreeBuilder.buildTree(root, expanded, FileTreeOptions.DEFAULT);
        assertEquals(1, tree.size());
    }
}
