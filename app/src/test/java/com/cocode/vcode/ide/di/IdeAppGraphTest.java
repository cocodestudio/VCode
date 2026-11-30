package com.cocode.vcode.ide.di;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.cocode.vcode.ide.core.command.CommandRegistry;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyStroke;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.index.SegmentedSymbolStore;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.data.npm.PackageManagerService;
import com.cocode.vcode.ide.data.preferences.ConfigurationRegistry;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileWriter;

/**
 * Pure-JVM tests verifying {@link IdeAppGraph} initialization without Android {@code Context},
 * singleton shim coherence, and clean isolation across {@link IdeAppGraph#resetForTest()}.
 */
public class IdeAppGraphTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void tearDown() {
        IdeAppGraph.resetForTest();
    }

    @Test
    public void createForTest_andInstall_wiresAllCoreAndDataServicesWithoutAndroidContext() throws Exception {
        File dir = tempFolder.newFolder("graph_a");
        IdeAppGraph graph = IdeAppGraph.createForTest(dir);
        IdeAppGraph.install(graph);

        assertNotNull(graph.getLogger());
        assertNotNull(graph.getScheduler());
        assertNotNull(graph.getEventBus());
        assertNotNull(graph.getAssetProvider());
        assertNotNull(graph.getStoragePaths());
        assertNotNull(graph.getSecretStore());
        assertNotNull(graph.getDocumentStore());
        assertNotNull(graph.getVirtualFileSystem());
        assertNotNull(graph.getLanguageHub());
        assertNotNull(graph.getWorkspaceIndex());
        assertSame(graph.getWorkspaceIndexService(), graph.getWorkspaceIndex());
        assertNotNull(graph.getWorkspaceIndexService());
        assertNotNull(graph.getDiagnosticEngine());
        assertNotNull(graph.getLanguageServiceFacade());
        assertNotNull(graph.getSettingsRepository());
        assertNotNull(graph.getCommandRegistry());
        assertNotNull(graph.getKeybindingManager());
        assertNotNull(graph.getPackageManifestCache());
        assertNotNull(graph.getPackageManagerService());
        assertNotNull(graph.getLiveConsoleManager());

        assertSame(graph.getEventBus(), IdeEventBus.getInstance());
        assertSame(graph.getDocumentStore(), DocumentStore.getInstance());
        assertSame(graph.getVirtualFileSystem(), DefaultVirtualFileSystem.getInstance());
        assertSame(graph.getLanguageHub(), LanguageHub.getInstance());
        assertSame(graph.getWorkspaceIndexService(), WorkspaceIndexService.getInstance());
        assertSame(graph.getLanguageServiceFacade(), LanguageServiceFacade.getInstance());
        assertSame(graph.getCommandRegistry(), CommandRegistry.getInstance());
        assertSame(graph.getKeybindingManager(), KeybindingManager.getInstance());
        assertSame(graph.getPackageManifestCache(), PackageManifestCache.getInstance());
        assertSame(graph.getPackageManagerService(), PackageManagerService.getInstance());
        assertSame(graph.getSettingsService(), graph.getSettingsRepository().getSettingsService());
        assertSame(graph.getSettingsService(), ConfigurationRegistry.getInstance().getSettingsService());

        graph.getSecretStore().put("gh_pat", "secret-123");
        assertEquals("secret-123", graph.getSecretStore().get("gh_pat"));
    }

    @Test
    public void resetForTest_isolatesStateAcrossSequentialTestGraphs() throws Exception {
        File dir1 = tempFolder.newFolder("graph_one");
        IdeAppGraph graph1 = IdeAppGraph.createForTest(dir1);
        IdeAppGraph.install(graph1);

        graph1.getDocumentStore().openDocument("/tmp/demo.js", "javascript", 1, "const x = 1;");
        graph1.getCommandRegistry().registerCommand("demo.cmd", "Demo", args -> {});
        graph1.getWorkspaceIndexService().getCoordinator()
                .setSegmentedStoreForTesting(new SegmentedSymbolStore(dir1), dir1.getAbsolutePath());
        graph1.getWorkspaceIndex().updateDocumentSnapshot(new File(dir1, "live.js").getAbsolutePath(), "export const y = 2;", "javascript");
        assertNotNull(DocumentStore.getInstance().getSnapshot("/tmp/demo.js"));

        IdeAppGraph.resetForTest();
        assertNull("resetForTest must close SegmentedDiskIndex so channels and catalog detach cleanly",
                graph1.getWorkspaceIndexService().getSegmentedStore());

        File dir2 = tempFolder.newFolder("graph_two");
        IdeAppGraph graph2 = IdeAppGraph.createForTest(dir2);
        IdeAppGraph.install(graph2);

        assertNotSame(graph1.getDocumentStore(), graph2.getDocumentStore());
        assertNull("New graph DocumentStore must start clean",
                DocumentStore.getInstance().getSnapshot("/tmp/demo.js"));
        assertNull("New graph CommandRegistry must start clean",
                CommandRegistry.getInstance().getCommand("demo.cmd"));
        assertSame(graph2.getSettingsService(), ConfigurationRegistry.getInstance().getSettingsService());
        assertNotSame(graph1.getSettingsService(), ConfigurationRegistry.getInstance().getSettingsService());
    }

    @Test
    public void createForTest_doesNotEagerlyReadKeybindingsJsonDuringConstruction() throws Exception {
        File dir = tempFolder.newFolder("lazy_kb");
        IdeAppGraph graph = IdeAppGraph.createForTest(dir);
        IdeAppGraph.install(graph);

        // Write keybindings.json AFTER constructing IdeAppGraph; lazy disk loading ensures
        // startup never touched keybindings.json eagerly and picks it up on first access.
        File kbFile = new File(dir, "keybindings.json");
        try (FileWriter fw = new FileWriter(kbFile)) {
            fw.write("[{\"command\":\"" + KeyCommand.SAVE_ALL.getCommandId() + "\",\"key\":\"Alt+W\"}]");
        }

        KeyStroke loaded = graph.getKeybindingManager().getKeyStroke(KeyCommand.SAVE_ALL);
        assertNotNull(loaded);
        assertEquals("Alt+W", loaded.toSpecString());
    }
}
