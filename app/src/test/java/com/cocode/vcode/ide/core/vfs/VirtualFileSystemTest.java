package com.cocode.vcode.ide.core.vfs;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.utils.FileUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests verifying {@link DefaultVirtualFileSystem} memory buffer overlays,
 * URI normalization consistency, SAF content URI reads/writes, directory caching,
 * and immediate mutation invalidation.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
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
        vfs.setSafContentPort(new com.cocode.vcode.ide.platform.AndroidSafContentPort(RuntimeEnvironment.getApplication()));
        docStore = DocumentStore.getInstance();
        docStore.clear();
        projectRoot = tempFolder.newFolder("vfs_test_workspace");
        TestSafContentProvider.backingFile = null;
        TestSafContentProvider.lastOpenMode = null;
    }

    @After
    public void tearDown() {
        if (vfs != null) {
            vfs.clearCache();
            vfs.setSafContentPort(null);
        }
        if (docStore != null) {
            docStore.clear();
        }
        WorkspaceIndexService.getInstance().reset();
        DiagnosticEngine.clearAllLaneCaches();
        TestSafContentProvider.backingFile = null;
        TestSafContentProvider.lastOpenMode = null;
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

        // Add a second file to disk externally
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

    @Test
    public void testUriNormalizationAcrossAllVfsAndDocumentStoreOperations() throws IOException {
        File srcDir = new File(projectRoot, "my modules");
        srcDir.mkdirs();
        File target = new File(srcDir, "index.js");
        try (FileWriter writer = new FileWriter(target)) {
            writer.write("export const version = 1;");
        }

        String rawPath = target.getAbsolutePath();
        String fileUri = target.toURI().toString();
        String encodedUri = fileUri.replace(" ", "%20");
        String dotDotPath = projectRoot.getAbsolutePath() + File.separator + "my modules"
                + File.separator + ".." + File.separator + "my modules" + File.separator + "index.js";

        assertTrue(vfs.exists(encodedUri));
        assertTrue(vfs.exists(dotDotPath));
        assertEquals("export const version = 1;", vfs.readText(encodedUri).toString());

        // Buffer opened under file:// URI must be served regardless of path/URI representation
        docStore.openDocument(encodedUri, "javascript", 3, "export const version = 99;");
        assertEquals("export const version = 99;", vfs.readText(dotDotPath).toString());
        assertEquals("export const version = 99;", vfs.readText(rawPath).toString());
        docStore.closeDocument(rawPath);

        // writeText and list and delete normalize URI / relative forms consistently
        assertTrue(vfs.writeText(encodedUri, "export const version = 2;"));
        assertEquals("export const version = 2;", vfs.readText(rawPath).toString());

        String dotDotDir = projectRoot.getAbsolutePath() + File.separator + "my modules" + File.separator + ".";
        List<VirtualFile> entries = vfs.list(dotDotDir);
        assertEquals(1, entries.size());
        assertEquals("index.js", entries.get(0).getName());

        assertTrue(vfs.delete(encodedUri));
        assertFalse(target.exists());
        assertFalse(vfs.exists(rawPath));
        assertEquals(0, vfs.list(srcDir.getAbsolutePath()).size());
    }

    @Test
    public void testImmediateDirectoryCacheInvalidationInCreateDeleteMkdirAndRename() {
        File srcDir = new File(projectRoot, "explorer_src");
        assertTrue(srcDir.mkdirs());
        VirtualFile vSrc = vfs.findFile(srcDir.getAbsolutePath());
        assertNotNull(vSrc);

        // Prime cache when empty
        assertEquals(0, vfs.list(vSrc).size());

        // 1. createFile() immediately invalidates parent cache
        VirtualFile created = vfs.createFile(vSrc, "hello.js", "console.log('hi');");
        assertNotNull(created);
        List<VirtualFile> afterCreate = vfs.list(vSrc);
        assertEquals(1, afterCreate.size());
        assertEquals("hello.js", afterCreate.get(0).getName());

        // 2. mkdir() immediately invalidates parent cache
        VirtualFile subFolder = vfs.mkdir(vSrc, "components");
        assertNotNull(subFolder);
        assertTrue(subFolder.isDirectory());
        List<VirtualFile> afterMkdir = vfs.list(vSrc);
        assertEquals(2, afterMkdir.size());

        // Populate child cache under components/, then rename components -> widgets
        VirtualFile innerFile = vfs.createFile(subFolder, "Button.js", "export class Button {}");
        assertNotNull(innerFile);
        assertEquals(1, vfs.list(subFolder).size());

        // 3. rename() immediately invalidates parent cache and evicted directory subtree
        VirtualFile renamedFolder = vfs.rename(subFolder, "widgets");
        assertNotNull(renamedFolder);
        List<VirtualFile> afterRename = vfs.list(vSrc);
        assertEquals(2, afterRename.size());
        assertTrue(afterRename.stream().anyMatch(vf -> "widgets".equals(vf.getName())));
        assertFalse(afterRename.stream().anyMatch(vf -> "components".equals(vf.getName())));
        assertEquals(0, vfs.list(subFolder).size());
        assertEquals(1, vfs.list(renamedFolder).size());

        // Also test file rename()
        VirtualFile renamedFile = vfs.rename(created, "greeting.js");
        assertNotNull(renamedFile);
        List<VirtualFile> afterFileRename = vfs.list(vSrc);
        assertTrue(afterFileRename.stream().anyMatch(vf -> "greeting.js".equals(vf.getName())));
        assertFalse(afterFileRename.stream().anyMatch(vf -> "hello.js".equals(vf.getName())));

        // 4. deleteFile() / delete() immediately invalidates parent cache and evicted subtree
        assertTrue(vfs.deleteFile(renamedFile));
        List<VirtualFile> afterDelete = vfs.list(vSrc);
        assertEquals(1, afterDelete.size());
        assertEquals("widgets", afterDelete.get(0).getName());

        assertTrue(vfs.delete(renamedFolder));
        assertEquals(0, vfs.list(vSrc).size());
        assertEquals(0, vfs.list(renamedFolder).size());
    }

    @Test
    public void testSafContentUriReadWriteAndExistsViaContentProvider() throws IOException {
        File backingFile = new File(tempFolder.getRoot(), "saf_backed.txt");
        try (FileOutputStream fos = new FileOutputStream(backingFile)) {
            fos.write("longer initial SAF document contents".getBytes(StandardCharsets.UTF_8));
        }
        TestSafContentProvider.backingFile = backingFile;
        TestSafContentProvider.displayName = "saf_backed.txt";
        Robolectric.setupContentProvider(TestSafContentProvider.class, TestSafContentProvider.AUTHORITY);

        String rawSafUri = "content://" + TestSafContentProvider.AUTHORITY + "/document/primary%3Asaf_backed.txt";
        VirtualFile vf = vfs.findFile(rawSafUri);
        assertNotNull(vf);
        assertEquals(rawSafUri, vf.getPath());
        assertEquals("saf_backed.txt", vf.getName());
        assertTrue(vfs.exists(vf));
        assertEquals("longer initial SAF document contents", vfs.readText(vf).toString());

        // Overwrite with shorter content -> "wt" mode must truncate so no old tail remains
        assertTrue(vfs.writeText(vf, "short SAF"));
        assertEquals("wt", TestSafContentProvider.lastOpenMode);
        assertEquals("short SAF", vfs.readText(vf).toString());

        assertTrue(vfs.delete(vf));
        assertFalse(vfs.exists(vf));
    }

    @Test
    public void testRenameSingleFileMigratesDocumentStoreAndWorkspaceIndex() throws IOException {
        File file = new File(projectRoot, "module.js");
        FileUtils.writeFile(file, "console.log('original disk');");

        VirtualFile vf = vfs.findFile(file.getAbsolutePath());
        assertNotNull(vf);

        String unsavedEdits = "console.log('unsaved edits in memory ✨');";
        docStore.openDocument(file.getAbsolutePath(), "javascript", 3, unsavedEdits);
        assertTrue(docStore.isDocumentOpen(file.getAbsolutePath()));

        // Also add document to WorkspaceIndexService
        WorkspaceIndexService indexService = WorkspaceIndexService.getInstance();
        indexService.indexFile(file);

        // Rename via VFS
        VirtualFile renamedVf = vfs.rename(vf, "module_renamed.js");
        assertNotNull(renamedVf);

        File renamedFile = new File(projectRoot, "module_renamed.js");
        assertTrue(renamedFile.exists());
        assertFalse(file.exists());

        // Old key should no longer be open in DocumentStore
        assertFalse(docStore.isDocumentOpen(file.getAbsolutePath()));
        // New key should be open in DocumentStore with unsaved edits preserved
        assertTrue(docStore.isDocumentOpen(renamedFile.getAbsolutePath()));
        assertEquals(unsavedEdits, docStore.getSnapshot(renamedFile.getAbsolutePath()).getText());

        // VFS reading renamed file should yield the unsaved memory buffer
        assertEquals(unsavedEdits, vfs.readText(renamedVf).toString());
    }

    @Test
    public void testRenameDirectoryMigratesNestedDocumentStoreBuffers() throws IOException {
        File dir = new File(projectRoot, "components");
        assertTrue(dir.mkdirs());
        File child1 = new File(dir, "Button.js");
        File child2 = new File(dir, "Icon.js");
        FileUtils.writeFile(child1, "export const Button = 1;");
        FileUtils.writeFile(child2, "export const Icon = 2;");

        String child1Unsaved = "export const Button = 'unsaved-button';";
        String child2Unsaved = "export const Icon = 'unsaved-icon';";
        docStore.openDocument(child1.getAbsolutePath(), "javascript", 5, child1Unsaved);
        docStore.openDocument(child2.getAbsolutePath(), "javascript", 7, child2Unsaved);

        VirtualFile dirVf = vfs.findFile(dir.getAbsolutePath());
        assertNotNull(dirVf);

        File targetDir = new File(projectRoot, "ui_components");
        VirtualFile renamedDirVf = vfs.rename(dirVf, VirtualFile.fromFile(targetDir));
        assertNotNull(renamedDirVf);
        assertTrue(targetDir.exists());
        assertFalse(dir.exists());

        File newChild1 = new File(targetDir, "Button.js");
        File newChild2 = new File(targetDir, "Icon.js");

        assertFalse(docStore.isDocumentOpen(child1.getAbsolutePath()));
        assertFalse(docStore.isDocumentOpen(child2.getAbsolutePath()));

        assertTrue(docStore.isDocumentOpen(newChild1.getAbsolutePath()));
        assertTrue(docStore.isDocumentOpen(newChild2.getAbsolutePath()));

        assertEquals(child1Unsaved, docStore.getSnapshot(newChild1.getAbsolutePath()).getText());
        assertEquals(child2Unsaved, docStore.getSnapshot(newChild2.getAbsolutePath()).getText());

        VirtualFile newVf1 = vfs.findFile(newChild1.getAbsolutePath());
        VirtualFile newVf2 = vfs.findFile(newChild2.getAbsolutePath());
        assertNotNull(newVf1);
        assertNotNull(newVf2);
        assertEquals(child1Unsaved, vfs.readText(newVf1).toString());
        assertEquals(child2Unsaved, vfs.readText(newVf2).toString());
    }

    @Test
    public void testDeleteFilePurgesDocumentStoreBufferAndDiagnostics() throws IOException {
        File file = new File(projectRoot, "delete_me.js");
        FileUtils.writeFile(file, "console.log('on disk');");
        VirtualFile vf = vfs.findFile(file.getAbsolutePath());
        assertNotNull(vf);

        String unsavedEdits = "console.log('unsaved in memory');";
        docStore.openDocument(file.getAbsolutePath(), "javascript", 1, unsavedEdits);
        assertTrue(docStore.isDocumentOpen(file.getAbsolutePath()));

        Diagnostic diag = new Diagnostic(new LspRange(new LspPosition(0, 0), new LspPosition(0, 5)),
                DiagnosticSeverity.WARNING, "Unused var");
        DiagnosticEngine.updateFastLaneDiagnostics(file.getAbsolutePath(), file, Collections.singletonList(diag));
        assertFalse(DiagnosticEngine.getMergedProblems(file.getAbsolutePath()).isEmpty());

        // Verify VFS returns in-memory buffer before deletion
        assertTrue(vfs.exists(vf));
        assertEquals(unsavedEdits, vfs.readText(vf).toString());

        // Delete via VFS
        boolean deleted = vfs.delete(vf);
        assertTrue(deleted);
        assertFalse(file.exists());

        // After deletion, DocumentStore must not have the buffer
        assertFalse(docStore.isDocumentOpen(file.getAbsolutePath()));
        assertNull(docStore.getSnapshot(file.getAbsolutePath()));

        // vfs.exists and vfs.readText must return false / empty, not returning the deleted buffer
        assertFalse(vfs.exists(file.getAbsolutePath()));
        assertFalse(vfs.exists(vf));
        assertEquals("", vfs.readText(vf).toString());
        assertFalse(vfs.readText(vf).toString().contains(unsavedEdits));

        // Diagnostics must also be cleared
        assertTrue(DiagnosticEngine.getMergedProblems(file.getAbsolutePath()).isEmpty());
    }

    @Test
    public void testRenameFileAndFolderUpdatesWorkspaceIndexQueryPrefixRelativePath() throws IOException {
        WorkspaceIndexService indexService = WorkspaceIndexService.getInstance();
        indexService.setProjectRoot(projectRoot.getAbsolutePath());

        File srcDir = new File(projectRoot, "src");
        assertTrue(srcDir.mkdirs());
        File mathFile = new File(srcDir, "math.js");
        String jsContent = "function calculateTotal(price, tax) { return price + tax; }\n";
        FileUtils.writeFile(mathFile, jsContent);

        // Open in DocumentStore and index file
        docStore.openDocument(mathFile.getAbsolutePath(), "javascript", 1, jsContent);
        indexService.indexFileSyncForTest(mathFile);

        // Check queryPrefix returns old relative path "src/math.js"
        List<IndexSymbolEntry> initialSymbols = indexService.queryPrefix("js:sym:calculatetotal");
        assertFalse("Initial query must find calculateTotal", initialSymbols.isEmpty());
        String initialPath = SymbolKey.extractPath(initialSymbols.get(0).getKey());
        assertEquals("src/math.js", initialPath.replace('\\', '/'));

        // 1. Rename single file: src/math.js -> src/calculator.js
        VirtualFile mathVf = vfs.findFile(mathFile.getAbsolutePath());
        assertNotNull(mathVf);
        VirtualFile renamedFileVf = vfs.rename(mathVf, "calculator.js");
        assertNotNull(renamedFileVf);

        File calculatorFile = new File(srcDir, "calculator.js");
        assertTrue(calculatorFile.exists());
        assertFalse(mathFile.exists());

        // Query prefix after file rename
        List<IndexSymbolEntry> fileRenamedSymbols = indexService.queryPrefix("js:sym:calculatetotal");
        assertFalse("Query after file rename must find calculateTotal", fileRenamedSymbols.isEmpty());
        String renamedFilePath = SymbolKey.extractPath(fileRenamedSymbols.get(0).getKey());
        assertEquals("src/calculator.js", renamedFilePath.replace('\\', '/'));

        // 2. Rename parent folder: src -> core_lib
        VirtualFile srcDirVf = vfs.findFile(srcDir.getAbsolutePath());
        assertNotNull(srcDirVf);
        File coreLibDir = new File(projectRoot, "core_lib");
        VirtualFile renamedDirVf = vfs.rename(srcDirVf, VirtualFile.fromFile(coreLibDir));
        assertNotNull(renamedDirVf);
        assertTrue(coreLibDir.exists());
        assertFalse(srcDir.exists());

        // Query prefix after folder rename
        List<IndexSymbolEntry> folderRenamedSymbols = indexService.queryPrefix("js:sym:calculatetotal");
        assertFalse("Query after folder rename must find calculateTotal", folderRenamedSymbols.isEmpty());
        String renamedFolderPath = SymbolKey.extractPath(folderRenamedSymbols.get(0).getKey());
        assertEquals("core_lib/calculator.js", renamedFolderPath.replace('\\', '/'));
    }

    public static class TestSafContentProvider extends ContentProvider {
        static final String AUTHORITY = "com.cocode.vcode.vfs.testprovider";
        static volatile File backingFile;
        static volatile String displayName = "doc.txt";
        static volatile String lastOpenMode;

        @Override
        public boolean onCreate() {
            return true;
        }

        @Nullable
        @Override
        public Cursor query(@NonNull Uri uri,
                            @Nullable String[] projection,
                            @Nullable String selection,
                            @Nullable String[] selectionArgs,
                            @Nullable String sortOrder) {
            if (backingFile == null || !backingFile.exists()) {
                return null;
            }
            MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            cursor.addRow(new Object[]{displayName, backingFile.length()});
            return cursor;
        }

        @Nullable
        @Override
        public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
            lastOpenMode = mode;
            if (backingFile == null || (!"wt".equals(mode) && !backingFile.exists())) {
                throw new FileNotFoundException("No backing file configured");
            }
            int parsedMode = ParcelFileDescriptor.parseMode(mode);
            return ParcelFileDescriptor.open(backingFile, parsedMode);
        }

        @Nullable
        @Override
        public String getType(@NonNull Uri uri) {
            return "text/plain";
        }

        @Nullable
        @Override
        public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
            return null;
        }

        @Override
        public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
            return backingFile != null && backingFile.delete() ? 1 : 0;
        }

        @Override
        public int update(@NonNull Uri uri, @Nullable ContentValues values,
                          @Nullable String selection, @Nullable String[] selectionArgs) {
            return 0;
        }
    }
}
