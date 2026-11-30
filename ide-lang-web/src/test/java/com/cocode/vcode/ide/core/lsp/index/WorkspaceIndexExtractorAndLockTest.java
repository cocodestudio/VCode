package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.css.CssSymbolIndexExtractor;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests covering shared {@link com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor}
 * parity between live buffers and disk segments, read-to-write lock upgrade guards,
 * and {@link SegmentedDiskIndex#close()} cleanup.
 */
public class WorkspaceIndexExtractorAndLockTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private File projectRoot;
    private WorkspaceIndexCoordinator coordinator;

    @Before
    public void setUp() throws Exception {
        projectRoot = tempFolder.newFolder("extractor_lock_project");
        WorkspaceIndexService.resetForTest();
        coordinator = new WorkspaceIndexCoordinator();
        coordinator.setSegmentedStoreForTesting(new SegmentedSymbolStore(projectRoot), projectRoot.getAbsolutePath());
    }

    @After
    public void tearDown() {
        if (coordinator != null) {
            coordinator.clear();
            coordinator.close();
        }
        WorkspaceIndexService.resetForTest();
    }

    @Test
    public void unifiedSymbolExtractor_parityBetweenDiskIndexAndLiveHtmlBuffer() throws Exception {
        File htmlFile = new File(projectRoot, "index.html");
        String diskHtml = "<!doctype html>\n"
                + "<html><head><style>.disk-banner { color: #333; --disk-accent: #09f; }</style></head>\n"
                + "<body><div id='disk-root'></div>\n"
                + "<script>function diskBootFn() { return 1; }</script>\n"
                + "</body></html>\n";
        try (FileWriter fw = new FileWriter(htmlFile)) {
            fw.write(diskHtml);
        }

        SegmentedDiskIndex diskIndex = new SegmentedDiskIndex();
        diskIndex.setStore(coordinator.getSegmentedStore());
        ExtractedFileSymbols directExtracted = LanguageHub.getInstance().extractIndexSymbols(
                VfsUri.fromFile(htmlFile),
                "index.html",
                new TextSnapshot(htmlFile.getAbsolutePath(), 0, "html", diskHtml),
                null
        );
        ExtractedFileSymbols diskExtracted = diskIndex.extractFileWithLanguageHub(htmlFile, "index.html");

        assertTrue(directExtracted.getHtmlIds().contains("disk-root"));
        assertTrue(directExtracted.getCssClasses().contains("disk-banner"));
        assertEquals(directExtracted.getHtmlIds(), diskExtracted.getHtmlIds());
        assertEquals(directExtracted.getCssClasses(), diskExtracted.getCssClasses());
        assertEquals(directExtracted.getJsSymbols().keySet(), diskExtracted.getJsSymbols().keySet());

        coordinator.indexFileSyncForTest(htmlFile);
        List<IndexSymbolEntry> initialIds = coordinator.queryPrefix(SymbolKey.PREFIX_HTML_ID + "disk-root");
        assertFalse(initialIds.isEmpty());

        String unsavedHtml = "<!doctype html>\n"
                + "<html><head><style>.live-toast { display: flex; --live-gap: 8px; }</style></head>\n"
                + "<body><div id='live-drawer'></div>\n"
                + "<script>function liveToastHandler() { return 'ok'; }</script>\n"
                + "</body></html>\n";
        coordinator.updateDocumentSnapshot(htmlFile.getAbsolutePath(), unsavedHtml, "html");

        List<IndexSymbolEntry> liveIds = coordinator.queryPrefix(SymbolKey.PREFIX_HTML_ID + "live-drawer");
        List<IndexSymbolEntry> liveClasses = coordinator.queryPrefix(SymbolKey.PREFIX_CSS_CLASS + "live-toast");
        List<IndexSymbolEntry> liveJs = coordinator.queryPrefix(SymbolKey.PREFIX_JS_SYMBOL + "livetoasthandler");

        assertFalse("Live HTML ID from unsaved buffer must be immediately queryable", liveIds.isEmpty());
        assertFalse("Live <style> CSS class from unsaved HTML must be immediately queryable", liveClasses.isEmpty());
        assertFalse("Live <script> JS symbol from unsaved HTML must be immediately queryable", liveJs.isEmpty());
    }

    @Test
    public void lockUpgradeGuard_neverDeadlocksWhenReadLockIsHeld() throws Exception {
        File jsFile = new File(projectRoot, "service.js");
        try (FileWriter fw = new FileWriter(jsFile)) {
            fw.write("export function fetchOrder() { return 1; }\n");
        }
        coordinator.indexFileSyncForTest(jsFile);

        ReentrantReadWriteLock lock = coordinator.getIndexLock();
        lock.readLock().lock();
        try {
            assertTrue(lock.getReadHoldCount() > 0);
            coordinator.indexFile(jsFile);
            coordinator.onFileDeleted(jsFile);
            coordinator.onPathRenamed(jsFile.getAbsolutePath(), new File(projectRoot, "renamed.js").getAbsolutePath());
            coordinator.registerDependencySymbols("demo-pkg", Collections.emptyList(), Collections.emptyList());
            assertNotNull(coordinator.queryPrefix(SymbolKey.PREFIX_JS_EXPORT));
        } finally {
            lock.readLock().unlock();
        }
        assertEquals(0, lock.getReadHoldCount());
    }

    @Test
    public void segmentedDiskIndexClose_detachesCatalogAndStoreSafely() throws Exception {
        SegmentedDiskIndex disk = new SegmentedDiskIndex();
        assertTrue(disk.ensureStoreForRoot(projectRoot));
        assertNotNull(disk.getStore());
        assertNotNull(disk.getCatalog());
        assertTrue(new File(projectRoot, "a.css").createNewFile());
        assertFalse(CssSymbolIndexExtractor.extractCssImports("@import './a.css';", new File(projectRoot, "app.css")).isEmpty());

        disk.close();
        disk.close();
    }
}
