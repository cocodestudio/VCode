package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.autocomplete.types.TypeDefinitionIndexer;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.WorkspaceStoragePaths;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM verification that indexing, snapshot caching, type-definition caching, and terminal
 * history path resolution never create a {@code .vcode/} directory inside an external folder.
 */
public class ExternalDirZeroVcodePollutionTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private StoragePaths previousStoragePaths;
    private File storageRoot;
    private File externalDir;
    private File sampleJs;

    @Before
    public void setUp() throws IOException {
        previousStoragePaths = StoragePaths.Global.get();
        storageRoot = tempFolder.newFolder("app_private_root");
        StoragePaths.Global.set(StoragePaths.forRootDir(storageRoot));

        externalDir = tempFolder.newFolder("Download");
        sampleJs = new File(externalDir, "app.js");
        Files.write(sampleJs.toPath(),
                "export function greet(name) { return 'hi ' + name; }\n".getBytes(StandardCharsets.UTF_8));
    }

    @After
    public void tearDown() {
        if (previousStoragePaths != null) {
            StoragePaths.Global.set(previousStoragePaths);
        }
    }

    @Test
    public void symbolStoreAndSnapshotCacheWriteToAppPrivateStorageOnly() {
        SegmentedSymbolStore store = new SegmentedSymbolStore(externalDir);
        try {
            List<File> files = Collections.singletonList(sampleJs);
            store.indexFiles(externalDir, files, (file, relPath, fileId) ->
                    Collections.singletonList(new IndexSymbolEntry(
                            SymbolKey.jsExport(relPath, "greet"),
                            "greet",
                            IndexSymbolEntry.KIND_JS_EXPORT,
                            IndexSymbolEntry.FLAG_NONE,
                            fileId,
                            1,
                            "function")));

            LiveOverlayIndex live = new LiveOverlayIndex();
            SymbolEntry entry = new SymbolEntry(
                    "greet",
                    sampleJs.getAbsolutePath(),
                    new LspRange(new LspPosition(0, 0), new LspPosition(0, 10)),
                    12,
                    "function");
            live.fileSymbols.put(sampleJs.getAbsolutePath(), Collections.singletonList(entry));
            LiveSymbolSnapshotCache.save(externalDir, files, live);

            assertFalse("External directory must never contain .vcode/",
                    new File(externalDir, ".vcode").exists());
            assertTrue("SegmentedSymbolStore directory must exist under app-private cache",
                    WorkspaceStoragePaths.symbolStoreDir(externalDir).isDirectory());
            assertTrue("LiveSymbolSnapshotCache file must exist under app-private cache",
                    WorkspaceStoragePaths.liveSymbolsFile(externalDir).isFile());
        } finally {
            store.close();
        }
    }

    @Test
    public void typeDefinitionIndexerAndTerminalHistoryNeverTouchExternalVcodeDir() throws IOException {
        File pkgDir = new File(externalDir, "node_modules/sample-lib");
        assertTrue(pkgDir.mkdirs());
        Files.write(new File(pkgDir, "package.json").toPath(),
                "{\"name\":\"sample-lib\",\"types\":\"index.d.ts\"}".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(pkgDir, "index.d.ts").toPath(),
                "export declare function helper(): string;\n".getBytes(StandardCharsets.UTF_8));

        TypeDefinitionIndexer.indexPackage(externalDir, "sample-lib");

        File historyFile = WorkspaceStoragePaths.terminalHistoryFile(externalDir);
        File historyDir = historyFile.getParentFile();
        assertTrue(historyDir != null && (historyDir.isDirectory() || historyDir.mkdirs()));

        assertFalse("External directory must never contain .vcode/",
                new File(externalDir, ".vcode").exists());
        assertTrue("deps_symbols.idx must live under app-private cache",
                WorkspaceStoragePaths.depsSymbolsFile(externalDir).getCanonicalPath()
                        .startsWith(storageRoot.getCanonicalPath() + File.separator));
        assertTrue("Terminal history must live under app-private filesDir",
                historyFile.getCanonicalPath()
                        .startsWith(storageRoot.getCanonicalPath() + File.separator));
    }
}
