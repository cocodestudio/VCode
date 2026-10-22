package com.cocode.vcode.ide.core.vfs;

import android.net.Uri;

import com.cocode.vcode.ide.core.service.DocumentStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying {@link DefaultVirtualFileSystem} memory buffer overlays,
 * directory caching, invalidation, and SAF URI abstractions.
 */
public class VirtualFileSystemTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private DefaultVirtualFileSystem vfs;
    private DocumentStore docStore;
    private File projectRoot;

    @Before
    public void setUp() throws IOException {
        vfs = DefaultVirtualFileSystem.getInstance();
        vfs.clearCache();
        docStore = DocumentStore.getInstance();
        docStore.clear();
        projectRoot = tempFolder.newFolder("vfs_test_workspace");
    }

    @After
    public void tearDown() {
        if (vfs != null) {
            vfs.clearCache();
        }
        if (docStore != null) {
            docStore.clear();
        }
    }

    @Test
    public void testMemoryBufferOverlayHonorsOpenDocument() throws IOException {
        File file = new File(projectRoot, "app.js");
        String diskContent = "function fromDisk() {\n  return 1;\n}\n";
        try (FileWriter writer = new FileWriter(file)) {
            writer.write(diskContent);
        }

        VirtualFile vf = vfs.findFile(file.getAbsolutePath());
        assertNotNull(vf);
        assertEquals(diskContent.trim(), vfs.readText(vf).toString().trim());

        // Open dirty buffer in DocumentStore
        String dirtyMemoryContent = "function fromMemory() {\n  return 42;\n}\n";
        docStore.openDocument(file.getAbsolutePath(), "javascript", 2, dirtyMemoryContent);

        // Assert VFS now transparently yields dirty memory buffer
        CharSequence liveText = vfs.readText(vf);
        assertEquals(dirtyMemoryContent, liveText.toString());

        byte[] liveBytes = vfs.readBytes(vf);
        assertEquals(dirtyMemoryContent, new String(liveBytes, StandardCharsets.UTF_8));
        assertEquals(dirtyMemoryContent.length(), vfs.getSize(vf));

        // When closed in DocumentStore, VFS falls back to disk content
        docStore.closeDocument(file.getAbsolutePath());
        assertEquals(diskContent.trim(), vfs.readText(vf).toString().trim());
    }

    @Test
    public void testDirectoryListingAndInvalidation() throws IOException {
        File subDir = new File(projectRoot, "src");
        subDir.mkdirs();

        File file1 = new File(subDir, "main.js");
        try (FileWriter writer = new FileWriter(file1)) {
            writer.write("console.log('main');");
        }

        VirtualFile vDir = vfs.findFile(subDir.getAbsolutePath());
        assertNotNull(vDir);

        List<VirtualFile> initialFiles = vfs.listFiles(vDir);
        assertEquals(1, initialFiles.size());
        assertEquals("main.js", initialFiles.get(0).getName());

        // Add a second file to disk
        File file2 = new File(subDir, "util.js");
        try (FileWriter writer = new FileWriter(file2)) {
            writer.write("console.log('util');");
        }

        // Without invalidation, directory cache returns original 1 entry
        List<VirtualFile> cachedFiles = vfs.listFiles(vDir);
        assertEquals(1, cachedFiles.size());

        // Invalidate directory cache
        vfs.invalidateDirectory(vDir);
        List<VirtualFile> updatedFiles = vfs.listFiles(vDir);
        assertEquals(2, updatedFiles.size());
    }

    @Test
    public void testSafContentUriResolution() {
        String contentUriStr = "content://com.android.providers.media.documents/document/document%3A54321";
        VirtualFile vf = vfs.findFile(contentUriStr);
        assertNotNull(vf);
        assertEquals(contentUriStr, vf.getPath());
        assertFalse(vf.isDirectory());

        VirtualFile byUriStr = vfs.findFileByUri(contentUriStr);
        assertNotNull(byUriStr);
        assertEquals(contentUriStr, byUriStr.getPath());
    }
}
