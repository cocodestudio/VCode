package com.cocode.vcode.ide.utils;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests verifying crash-safe atomic write functionality in {@link FileUtils}
 * across local POSIX/{@code file://} paths and SAF {@code content://} URIs.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class FileUtilsAtomicTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        TestAtomicSafProvider.reset();
        Robolectric.setupContentProvider(TestAtomicSafProvider.class, TestAtomicSafProvider.AUTHORITY);
    }

    @After
    public void tearDown() {
        TestAtomicSafProvider.reset();
    }

    @Test
    public void testAtomicWriteCreatesNewFileAndDirectories() throws IOException {
        File subDir = new File(tempFolder.getRoot(), "sub/nested/dir");
        File target = new File(subDir, "test.txt");

        String content = "Hello Atomic World!\nLine 2";
        FileUtils.writeFile(target, content);

        assertTrue(target.exists());
        assertEquals(content, FileUtils.readFile(target));
    }

    @Test
    public void testAtomicWriteOverwritesExistingFileSafely() throws IOException {
        File target = tempFolder.newFile("override.txt");
        FileUtils.writeFile(target, "Initial Content");
        assertEquals("Initial Content", FileUtils.readFile(target));

        String newContent = "Updated Content with UTF-8 characters: ⚡🚀✨";
        FileUtils.writeFile(target, newContent);
        assertEquals(newContent, FileUtils.readFile(target));

        // Ensure no temporary residue files remain
        File parent = target.getParentFile();
        assertNotNull(parent);
        File[] siblings = parent.listFiles();
        assertNotNull(siblings);
        for (File f : siblings) {
            assertFalse("Temporary file should be cleaned up: " + f.getName(), f.getName().endsWith(".tmp"));
        }
    }

    @Test
    public void testAtomicWriteVirtualFile_posixAndFileUri() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        File target = new File(tempFolder.getRoot(), "nested/atomic_vf.js");

        FileUtils.atomicWrite(context, VirtualFile.fromFile(target), "const v = 1;\n");
        assertTrue(target.exists());
        assertEquals("const v = 1;", FileUtils.readFile(target));

        String fileUri = target.toURI().toString();
        VirtualFile uriVf = VirtualFile.fromUriString(fileUri, null, false, 0L, 0L);
        String updated = "const v = 'updated ✨';";
        FileUtils.atomicWrite(context, uriVf, updated);
        assertEquals(updated, FileUtils.readFile(target));

        File[] siblings = target.getParentFile().listFiles();
        assertNotNull(siblings);
        for (File sibling : siblings) {
            assertFalse("Temporary file should not remain after rename: " + sibling.getName(),
                    sibling.getName().endsWith(".tmp"));
        }
    }

    @Test
    public void testAtomicWriteContentUri_usesWtModeTruncatesAndFlushesSafely() throws IOException {
        File backingFile = new File(tempFolder.getRoot(), "saf_notes.txt");
        try (FileOutputStream fos = new FileOutputStream(backingFile)) {
            fos.write("initial longer SAF content that must be completely truncated on wt rewrite"
                    .getBytes(StandardCharsets.UTF_8));
        }
        TestAtomicSafProvider.backingFile = backingFile;

        Context context = RuntimeEnvironment.getApplication();
        Uri contentUri = Uri.parse("content://" + TestAtomicSafProvider.AUTHORITY + "/document/primary%3Anotes.txt");
        String payload = "SAF Atomic UTF-8 🚀";
        VirtualFile safFile = VirtualFile.fromUri(VfsUri.parse(contentUri.toString()), "notes.txt", false, 0L, 0L);

        FileUtils.atomicWrite(context, safFile, payload);

        assertEquals("wt", TestAtomicSafProvider.lastOpenMode);
        String written = new String(Files.readAllBytes(backingFile.toPath()), StandardCharsets.UTF_8);
        assertEquals(payload, written);
    }

    @Test
    public void testWriteFileAtomicMove_throwsExplicitIOExceptionOnFailure() throws IOException {
        // Target is an existing directory, so Files.move(tempFile, dir, REPLACE_EXISTING) will fail with IOException
        File dirTarget = tempFolder.newFolder("target_dir");
        try {
            FileUtils.writeFile(dirTarget, "Attempting to write over a directory");
            fail("Expected IOException when atomic write cannot commit");
        } catch (IOException e) {
            assertNotNull(e.getMessage());
            assertTrue("Exception message should indicate failed atomic write commit: " + e.getMessage(),
                    e.getMessage().startsWith("Failed to commit atomic write for "));
        }
    }

    @Test
    public void testAtomicWriteContentUri_throwsWhenStreamUnavailableOrDenied() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        Uri contentUri = Uri.parse("content://" + TestAtomicSafProvider.AUTHORITY + "/document/primary%3Areadonly.txt");
        VirtualFile safFile = VirtualFile.fromUri(VfsUri.parse(contentUri.toString()), "readonly.txt", false, 0L, 0L);

        // Missing descriptor / null stream case
        TestAtomicSafProvider.returnNullDescriptor = true;
        try {
            FileUtils.atomicWrite(context, safFile, "fail");
            fail("Expected IOException when openOutputStream cannot open descriptor");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
            assertEquals("wt", TestAtomicSafProvider.lastOpenMode);
        }

        // SecurityException from SAF provider must propagate cleanly as IOException
        TestAtomicSafProvider.returnNullDescriptor = false;
        TestAtomicSafProvider.throwSecurityException = true;
        try {
            FileUtils.atomicWrite(context, safFile, "fail");
            fail("Expected IOException when SAF provider throws SecurityException");
        } catch (IOException expected) {
            assertTrue(expected.getCause() instanceof SecurityException);
        }

        // Null Context must fail cleanly with IOException rather than NullPointerException
        TestAtomicSafProvider.throwSecurityException = false;
        try {
            FileUtils.writeToUri(null, VfsUri.parse(contentUri.toString()), "fail");
            fail("Expected IOException when Context is null");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Context"));
        }
        try {
            FileUtils.atomicWrite(null, safFile, "fail");
            fail("Expected IOException when descriptor is unavailable or Context is null");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Test
    public void testReadFileExactPreservesTrailingNewlineAndMatchesDiskContent() throws IOException {
        File target = new File(tempFolder.getRoot(), "trailing_newline.js");
        String bufferText = "const x = 1;\nexport default x;\n";
        FileUtils.writeFile(target, bufferText);

        String normalizedRead = FileUtils.readFile(target);
        assertEquals("const x = 1;\nexport default x;", normalizedRead);
        assertEquals(bufferText, FileUtils.readFileExact(target));
        assertTrue(FileUtils.matchesDiskContent(target, normalizedRead, bufferText));
        assertFalse(FileUtils.matchesDiskContent(target, normalizedRead, "const x = 2;\nexport default x;\n"));

        File crlfTarget = new File(tempFolder.getRoot(), "crlf_trailing.js");
        try (FileOutputStream fos = new FileOutputStream(crlfTarget)) {
            fos.write("const a = 1;\r\nconst b = 2;\r\n".getBytes(StandardCharsets.UTF_8));
        }
        assertEquals("const a = 1;\nconst b = 2;\n", FileUtils.readFileExact(crlfTarget));
        assertTrue(FileUtils.matchesDiskContent(
                crlfTarget,
                FileUtils.readFile(crlfTarget),
                "const a = 1;\nconst b = 2;\n"));
    }

    public static class TestAtomicSafProvider extends ContentProvider {
        static final String AUTHORITY = "com.cocode.vcode.fileutils.testprovider";
        static volatile File backingFile;
        static volatile String lastOpenMode;
        static volatile boolean returnNullDescriptor;
        static volatile boolean throwSecurityException;

        static void reset() {
            backingFile = null;
            lastOpenMode = null;
            returnNullDescriptor = false;
            throwSecurityException = false;
        }

        @Override
        public boolean onCreate() {
            return true;
        }

        @Nullable
        @Override
        public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
            lastOpenMode = mode;
            if (throwSecurityException) {
                throw new SecurityException("Mock persistable permission failure");
            }
            if (returnNullDescriptor || backingFile == null) {
                return null;
            }
            return ParcelFileDescriptor.open(backingFile, ParcelFileDescriptor.parseMode(mode));
        }

        @Nullable
        @Override
        public Cursor query(@NonNull Uri uri,
                            @Nullable String[] projection,
                            @Nullable String selection,
                            @Nullable String[] selectionArgs,
                            @Nullable String sortOrder) {
            return null;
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
            return 0;
        }

        @Override
        public int update(@NonNull Uri uri, @Nullable ContentValues values,
                          @Nullable String selection, @Nullable String[] selectionArgs) {
            return 0;
        }
    }
}
