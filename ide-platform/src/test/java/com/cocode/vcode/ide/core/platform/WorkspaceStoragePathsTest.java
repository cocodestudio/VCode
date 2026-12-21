package com.cocode.vcode.ide.core.platform;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests verifying {@link WorkspaceStoragePaths} isolates derived caches and terminal
 * history strictly inside app-private storage with deterministic, collision-resistant hashing.
 */
public class WorkspaceStoragePathsTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private StoragePaths previousStoragePaths;
    private File storageRoot;

    @Before
    public void setUp() throws IOException {
        previousStoragePaths = StoragePaths.Global.get();
        storageRoot = tempFolder.newFolder("app_private_storage");
        StoragePaths.Global.set(StoragePaths.forRootDir(storageRoot));
    }

    @After
    public void tearDown() {
        if (previousStoragePaths != null) {
            StoragePaths.Global.set(previousStoragePaths);
        }
    }

    @Test
    public void allPathsResolveInsideAppPrivateStorageAndNeverInsideProjectRoot() throws IOException {
        File projectRoot = tempFolder.newFolder("external_download");
        StoragePaths paths = StoragePaths.Global.get();

        String cachePrefix = paths.cacheDir().getCanonicalPath() + File.separator;
        String filesPrefix = paths.filesDir().getCanonicalPath() + File.separator;
        String projectPrefix = projectRoot.getCanonicalPath() + File.separator;

        File indexCacheDir = WorkspaceStoragePaths.indexCacheDir(projectRoot);
        File symbolStoreDir = WorkspaceStoragePaths.symbolStoreDir(projectRoot);
        File liveSymbolsFile = WorkspaceStoragePaths.liveSymbolsFile(projectRoot);
        File depsSymbolsFile = WorkspaceStoragePaths.depsSymbolsFile(projectRoot);
        File terminalHistoryFile = WorkspaceStoragePaths.terminalHistoryFile(projectRoot);

        assertTrue(indexCacheDir.getCanonicalPath().startsWith(cachePrefix));
        assertTrue(symbolStoreDir.getCanonicalPath().startsWith(cachePrefix));
        assertTrue(liveSymbolsFile.getCanonicalPath().startsWith(cachePrefix));
        assertTrue(depsSymbolsFile.getCanonicalPath().startsWith(cachePrefix));
        assertTrue(terminalHistoryFile.getCanonicalPath().startsWith(filesPrefix));

        assertFalse(indexCacheDir.getCanonicalPath().startsWith(projectPrefix));
        assertFalse(symbolStoreDir.getCanonicalPath().startsWith(projectPrefix));
        assertFalse(liveSymbolsFile.getCanonicalPath().startsWith(projectPrefix));
        assertFalse(depsSymbolsFile.getCanonicalPath().startsWith(projectPrefix));
        assertFalse(terminalHistoryFile.getCanonicalPath().startsWith(projectPrefix));
    }

    @Test
    public void distinctDirectoriesWithSameLeafNameProduceDifferentHashes() throws IOException {
        File dirA = new File(tempFolder.newFolder("parent_a"), "app");
        File dirB = new File(tempFolder.newFolder("parent_b"), "app");
        assertTrue(dirA.mkdirs());
        assertTrue(dirB.mkdirs());

        String keyA = WorkspaceStoragePaths.workspaceKey(dirA);
        String keyB = WorkspaceStoragePaths.workspaceKey(dirB);

        assertEquals(16, keyA.length());
        assertEquals(16, keyB.length());
        assertNotEquals(keyA, keyB);
        assertNotEquals(
                WorkspaceStoragePaths.indexCacheDir(dirA),
                WorkspaceStoragePaths.indexCacheDir(dirB));
    }

    @Test
    public void identicalCanonicalPathsProduceStableRepeatableHash() throws IOException {
        File projectRoot = tempFolder.newFolder("stable_project");
        File equivalentPath = new File(projectRoot, "sub/..");

        String first = WorkspaceStoragePaths.workspaceKey(projectRoot);
        String second = WorkspaceStoragePaths.workspaceKey(equivalentPath);

        assertEquals(16, first.length());
        assertEquals(first, second);
    }
}
