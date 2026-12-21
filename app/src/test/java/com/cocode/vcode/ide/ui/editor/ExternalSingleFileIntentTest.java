package com.cocode.vcode.ide.ui.editor;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.model.Result;
import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.views.BreadcrumbView;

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
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Robolectric tests covering External Single-File Mode cache isolation, stale cache cleanup,
 * honest SAF write-back failure propagation, read-only save guards, and rootless breadcrumbs.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class ExternalSingleFileIntentTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        TestIntentSafProvider.reset();
        Robolectric.setupContentProvider(TestIntentSafProvider.class, TestIntentSafProvider.AUTHORITY);
    }

    @After
    public void tearDown() {
        TestIntentSafProvider.reset();
        File openRoot = new File(context.getCacheDir(), FileUtils.OPEN_CACHE_DIR_NAME);
        FileUtils.deleteRecursive(openRoot);
    }

    @Test
    public void copyingTwoUrisWithSameDisplayNameDoesNotCollide() throws IOException {
        File srcA = tempFolder.newFile("a.html");
        File srcB = tempFolder.newFile("b.html");
        Files.write(srcA.toPath(), "<h1>A</h1>".getBytes(StandardCharsets.UTF_8));
        Files.write(srcB.toPath(), "<h1>B</h1>".getBytes(StandardCharsets.UTF_8));
        TestIntentSafProvider.registerFile("docA", "index.html", srcA);
        TestIntentSafProvider.registerFile("docB", "index.html", srcB);

        Uri uriA = Uri.parse("content://" + TestIntentSafProvider.AUTHORITY + "/docA");
        Uri uriB = Uri.parse("content://" + TestIntentSafProvider.AUTHORITY + "/docB");

        File copiedA = FileUtils.resolveUri(context, VfsUri.parse(uriA.toString()));
        File copiedB = FileUtils.resolveUri(context, VfsUri.parse(uriB.toString()));

        assertNotNull(copiedA);
        assertNotNull(copiedB);
        assertEquals("index.html", copiedA.getName());
        assertEquals("index.html", copiedB.getName());
        assertNotEquals("Different URIs must map to distinct cache session directories",
                copiedA.getParentFile(), copiedB.getParentFile());
        assertEquals("<h1>A</h1>", FileUtils.readFile(copiedA));
        assertEquals("<h1>B</h1>", FileUtils.readFile(copiedB));
        assertTrue(FileUtils.isInsideOpenCache(context, copiedA));
        assertTrue(FileUtils.isInsideOpenCache(context, copiedB));
    }

    @Test
    public void cleanupStaleOpenCacheDeletesOnlyExpiredDirs() throws IOException {
        File openRoot = new File(context.getCacheDir(), FileUtils.OPEN_CACHE_DIR_NAME);
        File staleDir = new File(openRoot, "aaaaaaaaaaaa");
        File freshDir = new File(openRoot, "bbbbbbbbbbbb");
        assertTrue(staleDir.mkdirs());
        assertTrue(freshDir.mkdirs());
        File staleFile = new File(staleDir, "old.js");
        File freshFile = new File(freshDir, "new.js");
        Files.write(staleFile.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        Files.write(freshFile.toPath(), "new".getBytes(StandardCharsets.UTF_8));

        long now = System.currentTimeMillis();
        long twoDaysMs = 48L * 60L * 60L * 1000L;
        assertTrue(staleDir.setLastModified(now - twoDaysMs));
        assertTrue(freshDir.setLastModified(now));

        FileUtils.cleanupStaleOpenCache(context, FileUtils.DEFAULT_OPEN_CACHE_MAX_AGE_MS);

        assertFalse("Stale cache directory older than 24h must be removed", staleDir.exists());
        assertTrue("Fresh cache directory must remain intact", freshDir.exists());
    }

    @Test
    public void deleteOpenCacheSessionDirRefusesPathsOutsideOpenCache() throws IOException {
        File openRoot = new File(context.getCacheDir(), FileUtils.OPEN_CACHE_DIR_NAME);
        File sessionDir = new File(openRoot, "123456abcdef");
        assertTrue(sessionDir.mkdirs());
        File cachedFile = new File(sessionDir, "note.txt");
        Files.write(cachedFile.toPath(), "temp".getBytes(StandardCharsets.UTF_8));

        File externalFile = tempFolder.newFile("keep_me.txt");
        Files.write(externalFile.toPath(), "important".getBytes(StandardCharsets.UTF_8));

        assertFalse("Must refuse deleting files outside <cacheDir>/vcode_open/",
                FileUtils.deleteOpenCacheSessionDir(context, externalFile));
        assertTrue(externalFile.exists());
        assertFalse(FileUtils.isInsideOpenCache(context, externalFile));

        assertTrue(FileUtils.deleteOpenCacheSessionDir(context, cachedFile));
        assertFalse(sessionDir.exists());
    }

    @Test
    public void safWriteBackFailureKeepsTabDirtyAndDemotesToReadOnlyOnSecurityException() throws Exception {
        File localShadow = tempFolder.newFile("shadow.js");
        Files.write(localShadow.toPath(), "initial".getBytes(StandardCharsets.UTF_8));
        TestIntentSafProvider.throwSecurityOnWrite = true;
        Uri uri = Uri.parse("content://" + TestIntentSafProvider.AUTHORITY + "/readonly_fail");

        MutableLiveData<List<EditorFile>> openFiles = new MutableLiveData<>(new ArrayList<>());
        MutableLiveData<Integer> activeIdx = new MutableLiveData<>(0);
        MutableLiveData<Result<Boolean>> saveResult = new MutableLiveData<>();
        MutableLiveData<ProjectState> stateLive = new MutableLiveData<>();
        MutableLiveData<Boolean> loading = new MutableLiveData<>(false);
        MutableLiveData<List<File>> extChanged = new MutableLiveData<>();

        AtomicBoolean fallbackCalled = new AtomicBoolean(false);
        AtomicReference<Boolean> fallbackReadOnly = new AtomicReference<>(false);

        TabSessionCoordinator coordinator = new TabSessionCoordinator(
                context,
                new FileRepository(),
                new ProjectStateRepository(),
                new ProjectRepository(context),
                openFiles,
                activeIdx,
                saveResult,
                stateLive,
                loading,
                extChanged,
                new TabSessionCoordinator.Host() {
                    @Nullable @Override public AppSettings getCurrentSettings() { return new AppSettings(); }
                    @Override public void refreshGitStatuses() {}
                    @Override public void recalculateActiveDiagnostics(String filePath) {}
                    @Override public void flushSettingsSaves() {}
                    @Override public void onExternalSaveFallbackNeeded(@Nullable EditorFile file, boolean readOnly) {
                        fallbackCalled.set(true);
                        fallbackReadOnly.set(readOnly);
                    }
                });

        coordinator.initProject(localShadow.getParentFile(), "ext_test", true, true,
                EditorFile.ExternalWriteMode.SAF_WRITE_BACK);

        EditorFile ef = new EditorFile("id1", localShadow, "edited", FileType.JAVASCRIPT);
        ef.setSourceUriString(uri.toString());
        ef.setExternalWriteMode(EditorFile.ExternalWriteMode.SAF_WRITE_BACK);
        ef.setDirty(true);
        openFiles.setValue(Collections.singletonList(ef));

        coordinator.saveFile(0, null);
        long deadline = System.currentTimeMillis() + 3000L;
        while (saveResult.getValue() == null && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper();
            Thread.yield();
        }

        assertNotNull(saveResult.getValue());
        assertFalse("Save must report failure when SAF write-back fails", saveResult.getValue().isSuccess());
        assertTrue("Tab must stay dirty when SAF write-back fails", ef.isDirty());
        assertEquals(EditorFile.ExternalWriteMode.READ_ONLY, ef.getExternalWriteMode());
        assertTrue(fallbackCalled.get());
        assertTrue(Boolean.TRUE.equals(fallbackReadOnly.get()));
    }

    @Test
    public void readOnlySaveTriggersFallbackWithoutMarkingClean() throws IOException {
        File readOnlyFile = tempFolder.newFile("locked.txt");
        Files.write(readOnlyFile.toPath(), "original".getBytes(StandardCharsets.UTF_8));

        MutableLiveData<List<EditorFile>> openFiles = new MutableLiveData<>(new ArrayList<>());
        MutableLiveData<Integer> activeIdx = new MutableLiveData<>(0);
        MutableLiveData<Result<Boolean>> saveResult = new MutableLiveData<>();
        AtomicBoolean fallbackCalled = new AtomicBoolean(false);
        AtomicReference<Boolean> fallbackReadOnly = new AtomicReference<>(false);

        TabSessionCoordinator coordinator = new TabSessionCoordinator(
                context,
                new FileRepository(),
                new ProjectStateRepository(),
                new ProjectRepository(context),
                openFiles,
                activeIdx,
                saveResult,
                new MutableLiveData<>(),
                new MutableLiveData<>(false),
                new MutableLiveData<>(),
                new TabSessionCoordinator.Host() {
                    @Nullable @Override public AppSettings getCurrentSettings() { return new AppSettings(); }
                    @Override public void refreshGitStatuses() {}
                    @Override public void recalculateActiveDiagnostics(String filePath) {}
                    @Override public void flushSettingsSaves() {}
                    @Override public void onExternalSaveFallbackNeeded(@Nullable EditorFile file, boolean readOnly) {
                        fallbackCalled.set(true);
                        fallbackReadOnly.set(readOnly);
                    }
                });

        coordinator.initProject(readOnlyFile.getParentFile(), "ext_ro", true, true,
                EditorFile.ExternalWriteMode.READ_ONLY);

        EditorFile ef = new EditorFile("id_ro", readOnlyFile, "modified", FileType.TEXT);
        ef.setExternalWriteMode(EditorFile.ExternalWriteMode.READ_ONLY);
        ef.setDirty(true);
        openFiles.setValue(Collections.singletonList(ef));

        coordinator.saveFile(0, null);

        assertNotNull(saveResult.getValue());
        assertFalse(saveResult.getValue().isSuccess());
        assertTrue(ef.isDirty());
        assertTrue(fallbackCalled.get());
        assertTrue(Boolean.TRUE.equals(fallbackReadOnly.get()));
        assertEquals("original", FileUtils.readFile(readOnlyFile));
    }

    @Test
    public void singleFileModeSkipsIntentSessionDiskPersistence() throws IOException {
        File externalDir = tempFolder.newFolder("Download");
        File intentSessionsRoot = new File(context.getFilesDir(), "intent_sessions");
        FileUtils.deleteRecursive(intentSessionsRoot);

        TabSessionCoordinator coordinator = new TabSessionCoordinator(
                context,
                new FileRepository(),
                new ProjectStateRepository(),
                new ProjectRepository(context),
                new MutableLiveData<>(new ArrayList<>()),
                new MutableLiveData<>(-1),
                new MutableLiveData<>(),
                new MutableLiveData<>(),
                new MutableLiveData<>(false),
                new MutableLiveData<>(),
                new TabSessionCoordinator.Host() {
                    @Nullable @Override public AppSettings getCurrentSettings() { return new AppSettings(); }
                    @Override public void refreshGitStatuses() {}
                    @Override public void recalculateActiveDiagnostics(String filePath) {}
                    @Override public void flushSettingsSaves() {}
                });

        coordinator.initProject(externalDir, "ext_nosave", true, true,
                EditorFile.ExternalWriteMode.DIRECT_FILE);
        coordinator.persistStateAsync();
        coordinator.onStopSync();
        ShadowLooper.idleMainLooper();

        assertFalse("Single-File Mode must not create intent_sessions/ on disk", intentSessionsRoot.exists());
    }

    @Test
    public void breadcrumbHideRootPathOmitsRedundantProjectSegment() {
        BreadcrumbView view = new BreadcrumbView(context);
        view.setHideRootPath(true);
        view.setPathAndSymbols("Download", "index.html", Collections.emptyList(), null);

        LinearLayout container = (LinearLayout) view.getChildAt(0);
        assertNotNull(container);
        assertEquals("Only the file segment should be rendered when hideRootPath is true",
                1, container.getChildCount());
    }

    /**
     * Minimal Robolectric ContentProvider simulating distinct content:// URIs with identical display names
     * and optional SecurityException on write.
     */
    public static class TestIntentSafProvider extends ContentProvider {
        static final String AUTHORITY = "com.cocode.vcode.ide.test.external_intent_saf";
        private static final Map<String, File> FILES = new HashMap<>();
        private static final Map<String, String> NAMES = new HashMap<>();
        static volatile boolean throwSecurityOnWrite = false;

        static void reset() {
            FILES.clear();
            NAMES.clear();
            throwSecurityOnWrite = false;
        }

        static void registerFile(String key, String displayName, File file) {
            FILES.put(key, file);
            NAMES.put(key, displayName);
        }

        @Override public boolean onCreate() { return true; }

        @Nullable
        @Override
        public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                            @Nullable String[] selectionArgs, @Nullable String sortOrder) {
            String key = uri.getLastPathSegment();
            String name = NAMES.get(key);
            if (name == null) return null;
            MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME});
            cursor.addRow(new Object[]{name});
            return cursor;
        }

        @Nullable @Override public String getType(@NonNull Uri uri) { return "text/html"; }
        @Nullable @Override public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) { return null; }
        @Override public int delete(@NonNull Uri uri, @Nullable String s, @Nullable String[] args) { return 0; }
        @Override public int update(@NonNull Uri uri, @Nullable ContentValues v, @Nullable String s, @Nullable String[] args) { return 0; }

        @Nullable
        @Override
        public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode) throws FileNotFoundException {
            if (mode.contains("w") && throwSecurityOnWrite) {
                throw new SecurityException("Permission denied: read-only URI");
            }
            String key = uri.getLastPathSegment();
            File f = FILES.get(key);
            if (f == null) throw new FileNotFoundException("Not found: " + uri);
            int pfdMode = mode.contains("w")
                    ? (ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_TRUNCATE)
                    : ParcelFileDescriptor.MODE_READ_ONLY;
            return ParcelFileDescriptor.open(f, pfdMode);
        }
    }
}
