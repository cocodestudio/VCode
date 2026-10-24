package com.cocode.vcode.ide.core.extension;

import com.cocode.vcode.ide.core.lsp.FeatureFlags;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit test verifying legacy code cleanup and deprecation removal.
 * Confirms that FastTrie and VFSManager have been permanently deleted,
 * with DefaultVirtualFileSystem taking over all VFS directory queries and invalidations.
 */
public class LegacyCleanupVerificationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testFastTrieIsDeletedFromClasspath() {
        boolean fastTrieExists = false;
        try {
            Class.forName("com.cocode.vcode.ide.core.autocomplete.FastTrie");
            fastTrieExists = true;
        } catch (ClassNotFoundException expected) {
            fastTrieExists = false;
        }
        assertFalse("FastTrie.java must be deleted after TwoTierIndex migration", fastTrieExists);
    }

    @Test
    public void testVFSManagerIsDeletedFromClasspath() {
        boolean vfsManagerExists = false;
        try {
            Class.forName("com.cocode.vcode.ide.core.autocomplete.VFSManager");
            vfsManagerExists = true;
        } catch (ClassNotFoundException expected) {
            vfsManagerExists = false;
        }
        assertFalse("VFSManager.java must be deleted after DefaultVirtualFileSystem migration", vfsManagerExists);
    }

    @Test
    public void testDefaultVirtualFileSystemReplacementOperations() throws IOException {
        File projectDir = tempFolder.newFolder("workspace_cleanup");
        File srcDir = new File(projectDir, "src");
        srcDir.mkdir();
        File mainJs = new File(srcDir, "main.js");
        mainJs.createNewFile();
        File appCss = new File(srcDir, "app.css");
        appCss.createNewFile();

        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        vfs.clearCache();

        // 1. Verify file lookup
        VirtualFile vf = vfs.findFile(mainJs.getAbsolutePath());
        assertNotNull("DefaultVirtualFileSystem must resolve file", vf);

        // 2. Verify cached listing operations that replaced VFSManager
        List<File> cachedFiles = vfs.listCachedFiles(srcDir);
        assertNotNull("listCachedFiles must return directory contents", cachedFiles);
        assertEquals(2, cachedFiles.size());

        // 3. Verify directory invalidation
        vfs.invalidateDirectory(srcDir);

        // 4. Verify feature flag state
        assertTrue("Extended LSP capabilities feature flag must be enabled", FeatureFlags.EXTENDED_LSP_CAPABILITIES_ENABLED);
    }
}
