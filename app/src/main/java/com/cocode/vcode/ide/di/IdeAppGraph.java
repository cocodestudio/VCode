package com.cocode.vcode.ide.di;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;

import com.cocode.vcode.ide.core.command.CommandRegistry;
import com.cocode.vcode.ide.core.completion.staticdata.StaticAssetReader;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.console.LiveConsoleManager;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.event.WorkspaceEventManager;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreeManager;
import com.cocode.vcode.ide.core.language.treesitter.SyntaxTreePort;
import com.cocode.vcode.ide.core.language.web.WebLanguagePack;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.resolution.PackageManifestCache;
import com.cocode.vcode.ide.core.platform.AssetProvider;
import com.cocode.vcode.ide.core.platform.DeviceEnvironmentPort;
import com.cocode.vcode.ide.core.platform.DynamicConfigPort;
import com.cocode.vcode.ide.core.platform.FileWatcherPort;
import com.cocode.vcode.ide.core.platform.IdeLogger;
import com.cocode.vcode.ide.core.platform.IdeStringProvider;
import com.cocode.vcode.ide.core.platform.PosixFilePort;
import com.cocode.vcode.ide.core.platform.SafContentPort;
import com.cocode.vcode.ide.core.platform.SecretStore;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.core.terminal.pty.PtyBridge;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.data.npm.PackageManagerService;
import com.cocode.vcode.ide.data.preferences.ConfigurationRegistry;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.data.settings.SettingsService;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.platform.AndroidAssetProvider;
import com.cocode.vcode.ide.platform.AndroidDeviceEnvironmentPort;
import com.cocode.vcode.ide.platform.AndroidIdeLogger;
import com.cocode.vcode.ide.platform.AndroidMainDispatcher;
import com.cocode.vcode.ide.platform.AndroidPosixFilePort;
import com.cocode.vcode.ide.platform.AndroidSafContentPort;
import com.cocode.vcode.ide.platform.AndroidSecretStore;
import com.cocode.vcode.ide.platform.AndroidStoragePaths;
import com.cocode.vcode.ide.platform.AndroidStringProvider;
import com.cocode.vcode.ide.views.util.SyntaxColorPaletteLoader;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Lightweight manual-DI composition root wiring all pure-Java ports, daemon schedulers,
 * core engines, and data services in strict dependency order without Dagger/Hilt.
 */
public final class IdeAppGraph {

    private static volatile IdeAppGraph activeGraph;

    @Nullable
    private final Context appContext;
    private final Object languageInitLock = new Object();
    private final Object cacheValidationLock = new Object();
    private final AtomicBoolean completionCachesValidated = new AtomicBoolean(false);
    private final ThreadLocal<Boolean> validatingCompletionCaches = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private final AtomicBoolean postFirstFrameWarmUpScheduled = new AtomicBoolean(false);
    private volatile boolean languagesInitialized = false;
    private final IdeLogger logger;
    private final IdeScheduler scheduler;
    private final IdeEventBus eventBus;
    private final AssetProvider assetProvider;
    private final StoragePaths storagePaths;
    private final SecretStore secretStore;
    @Nullable
    private final SafContentPort safContentPort;
    private final IdeStringProvider stringProvider;

    private final WorkspaceEventManager workspaceEventManager;
    private final DocumentStore documentStore;
    private final DefaultVirtualFileSystem virtualFileSystem;
    private final LanguageHub languageHub;
    private final WorkspaceIndexService workspaceIndexService;
    private final DiagnosticEngine diagnosticEngine;
    private final Scheduler legacyScheduler;
    private final SyntaxTreeManager syntaxTreeManager;
    private final LanguageServiceFacade languageServiceFacade;
    private final SettingsRepository settingsRepository;
    private final CommandRegistry commandRegistry;
    private final KeybindingManager keybindingManager;
    private final PackageManifestCache packageManifestCache;
    private final PackageManagerService packageManagerService;
    private final LiveConsoleManager liveConsoleManager;

    private IdeAppGraph(@NonNull IdeLogger logger,
                        @NonNull IdeScheduler scheduler,
                        @NonNull AssetProvider assetProvider,
                        @NonNull StoragePaths storagePaths,
                        @NonNull SecretStore secretStore,
                        @Nullable SafContentPort safContentPort,
                        @NonNull IdeStringProvider stringProvider,
                        @Nullable Context androidContext) {
        this.appContext = androidContext != null ? androidContext.getApplicationContext() : null;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.assetProvider = Objects.requireNonNull(assetProvider, "assetProvider");
        this.storagePaths = Objects.requireNonNull(storagePaths, "storagePaths");
        this.secretStore = Objects.requireNonNull(secretStore, "secretStore");
        this.safContentPort = safContentPort;
        this.stringProvider = Objects.requireNonNull(stringProvider, "stringProvider");

        // Publish platform ports before language packs or rules load static assets during startup.
        IdeLogger.Global.set(this.logger);
        StoragePaths.Global.set(this.storagePaths);
        SafContentPort.Global.set(this.safContentPort);
        StaticAssetReader.setAssetProvider(this.assetProvider);

        // Strict initialization order matching documented dependency topology
        this.eventBus = new IdeEventBus(scheduler);
        this.workspaceEventManager = new WorkspaceEventManager();
        this.documentStore = new DocumentStore(eventBus);
        this.virtualFileSystem = new DefaultVirtualFileSystem(documentStore, safContentPort);
        LanguageHub.addBuiltInRegistrar(WebLanguagePack::registerAll);
        this.languageHub = new LanguageHub(scheduler, false);
        LanguageHub.installInstance(this.languageHub);
        if (androidContext != null) {
            Context paletteContext = androidContext.getApplicationContext() != null
                    ? androidContext.getApplicationContext()
                    : androidContext;
            this.languageHub.setColorPaletteSupplier(() -> SyntaxColorPaletteLoader.load(paletteContext));
        }
        this.workspaceIndexService = new WorkspaceIndexService(scheduler, eventBus);
        this.diagnosticEngine = new DiagnosticEngine();
        this.legacyScheduler = new Scheduler(scheduler);
        this.syntaxTreeManager = new SyntaxTreeManager();
        SyntaxTreePort.Global.set(this.syntaxTreeManager);
        this.languageServiceFacade = new LanguageServiceFacade(
                documentStore, legacyScheduler, languageHub, stringProvider, syntaxTreeManager);
        this.workspaceIndexService.addCrossFileInvalidationListener(
                this.languageServiceFacade::invalidateDependentOpenDocuments);
        this.settingsRepository = androidContext != null
                ? new SettingsRepository(androidContext)
                : new SettingsRepository(storagePaths, scheduler);
        this.commandRegistry = new CommandRegistry();
        this.keybindingManager = new KeybindingManager(storagePaths, stringProvider);
        this.packageManifestCache = new PackageManifestCache();
        this.packageManagerService = new PackageManagerService(scheduler, packageManifestCache);
        this.liveConsoleManager = new LiveConsoleManager(scheduler);
    }

    @NonNull
    public static IdeAppGraph createAndroid(@NonNull Context context) {
        Objects.requireNonNull(context, "context");
        Context app = context.getApplicationContext();
        Context appContext = app != null ? app : context;

        IdeLogger logger = new AndroidIdeLogger();
        IdeScheduler.setDefaultMainDispatcherFactory(AndroidMainDispatcher::new);
        IdeScheduler scheduler = new IdeScheduler(logger, new AndroidMainDispatcher(), lane -> {
            if (lane == IdeScheduler.Lane.INDEX) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            } else if (lane != IdeScheduler.Lane.UI) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE);
            }
        });
        AssetProvider assetProvider = new AndroidAssetProvider(appContext);
        StoragePaths storagePaths = new AndroidStoragePaths(appContext);
        SecretStore secretStore = new AndroidSecretStore(appContext, logger);
        SafContentPort safContentPort = new AndroidSafContentPort(appContext);
        IdeStringProvider stringProvider = new AndroidStringProvider(appContext);
        DeviceEnvironmentPort.Global.set(new AndroidDeviceEnvironmentPort(appContext));
        FileWatcherPort.Global.set(ProjectFileWatcher.asPort());
        PosixFilePort.Global.set(new AndroidPosixFilePort());
        PtyBridge.registerGlobalTransport();

        return new IdeAppGraph(
                logger,
                scheduler,
                assetProvider,
                storagePaths,
                secretStore,
                safContentPort,
                stringProvider,
                appContext
        );
    }

    @NonNull
    public static IdeAppGraph createForTest(@NonNull File rootDir) {
        Objects.requireNonNull(rootDir, "rootDir");
        IdeLogger logger = IdeLogger.NO_OP;
        IdeScheduler scheduler = new IdeScheduler(logger, IdeScheduler.createInlineMainDispatcher());
        StoragePaths storagePaths = StoragePaths.forRootDir(rootDir);
        AssetProvider assetProvider = createFilesystemAssetProvider();
        return createForTest(logger, scheduler, assetProvider, storagePaths, SecretStore.inMemory());
    }

    @NonNull
    public static IdeAppGraph createForTest(@NonNull IdeLogger logger,
                                            @NonNull IdeScheduler scheduler,
                                            @NonNull AssetProvider assetProvider,
                                            @NonNull StoragePaths storagePaths,
                                            @NonNull SecretStore secretStore) {
        return new IdeAppGraph(
                logger,
                scheduler,
                assetProvider,
                storagePaths,
                secretStore,
                null,
                IdeStringProvider.fallback(),
                null
        );
    }

    private static AssetProvider createFilesystemAssetProvider() {
        return new AssetProvider() {
            @NonNull
            @Override
            public InputStream open(@NonNull String assetPath) throws IOException {
                File f = resolve(assetPath);
                if (f != null && f.isFile()) {
                    return new FileInputStream(f);
                }
                ClassLoader cl = IdeAppGraph.class.getClassLoader();
                InputStream cp = cl != null ? cl.getResourceAsStream(assetPath) : null;
                if (cp != null) {
                    return cp;
                }
                throw new FileNotFoundException("Asset not found: " + assetPath);
            }

            @Override
            public boolean exists(@NonNull String assetPath) {
                File f = resolve(assetPath);
                if (f != null && f.isFile()) {
                    return true;
                }
                ClassLoader cl = IdeAppGraph.class.getClassLoader();
                return cl != null && cl.getResource(assetPath) != null;
            }

            @Nullable
            private File resolve(@NonNull String assetPath) {
                File direct = new File("src/main/assets", assetPath);
                if (direct.isFile()) return direct;
                File fromRoot = new File("app/src/main/assets", assetPath);
                if (fromRoot.isFile()) return fromRoot;
                File fromSubmodule = new File("../app/src/main/assets", assetPath);
                return fromSubmodule.isFile() ? fromSubmodule : null;
            }
        };
    }

    public static synchronized void install(@NonNull IdeAppGraph graph) {
        Objects.requireNonNull(graph, "graph");
        if (activeGraph != null && activeGraph != graph) {
            activeGraph.workspaceIndexService.close();
            activeGraph.getScheduler().shutdown();
        }
        activeGraph = graph;

        IdeLogger.Global.set(graph.logger);
        StoragePaths.Global.set(graph.storagePaths);
        SafContentPort.Global.set(graph.safContentPort);
        StaticAssetReader.setAssetProvider(graph.assetProvider);
        IdeScheduler.install(graph.scheduler);
        IdeEventBus.installInstance(graph.eventBus);
        WorkspaceEventManager.installInstance(graph.workspaceEventManager);
        DocumentStore.installInstance(graph.documentStore);
        DefaultVirtualFileSystem.installInstance(graph.virtualFileSystem);
        LanguageHub.installInstance(graph.languageHub);
        WorkspaceIndexService.installInstance(graph.workspaceIndexService);
        Scheduler.installInstance(graph.legacyScheduler);
        SyntaxTreeManager.installInstance(graph.syntaxTreeManager);
        LanguageServiceFacade.installInstance(graph.languageServiceFacade);
        CommandRegistry.installInstance(graph.commandRegistry);
        KeybindingManager.installInstance(graph.keybindingManager);
        PackageManifestCache.installInstance(graph.packageManifestCache);
        PackageManagerService.installInstance(graph.packageManagerService);
        LiveConsoleManager.installInstance(graph.liveConsoleManager);
        ConfigurationRegistry.installSettingsService(graph.getSettingsService());
        StaticCompletionLoader.setBeforeBinaryCacheAccessHook(graph::invalidateStaleCompletionCachesIfApkUpdated);
    }

    @Nullable
    public static SettingsRepository getInstalledSettingsRepository() {
        IdeAppGraph current = activeGraph;
        return current != null ? current.getSettingsRepository() : null;
    }

    /**
     * Thread-safe, idempotent initialization of {@link LanguageHub} and {@link WebLanguagePack}.
     * Safe to invoke proactively on a background compute thread or lazily on first language lookup.
     */
    public void ensureLanguagesInitialized() {
        if (languagesInitialized) {
            return;
        }
        synchronized (languageInitLock) {
            if (languagesInitialized) {
                return;
            }
            languageHub.initialize();
            if (languageHub.getPlugin("javascript") == null) {
                WebLanguagePack.registerAll(languageHub);
            }
            languagesInitialized = true;
        }
    }

    /**
     * Purges stale binary completion caches if the APK binary changed on disk.
     * Idempotent and thread-safe so both post-first-frame warm-up and direct editor
     * cold-launches validate the APK stamp strictly before reading cached completions.
     */
    public void invalidateStaleCompletionCachesIfApkUpdated() {
        if (completionCachesValidated.get() || Boolean.TRUE.equals(validatingCompletionCaches.get())) {
            return;
        }
        synchronized (cacheValidationLock) {
            if (completionCachesValidated.get()) {
                return;
            }
            validatingCompletionCaches.set(Boolean.TRUE);
            try {
                if (appContext != null) {
                    invalidateStaleCompletionCachesIfApkUpdated(appContext);
                }
                completionCachesValidated.set(true);
            } finally {
                validatingCompletionCaches.set(Boolean.FALSE);
            }
        }
    }

    /**
     * Schedules language pack initialization, static completion warm-up, and keybinding loading
     * once per process after the initial Activity frame has committed.
     */
    public void schedulePostFirstFrameWarmUp() {
        if (!postFirstFrameWarmUpScheduled.compareAndSet(false, true)) {
            return;
        }
        scheduler.runOnCompute(() -> {
            invalidateStaleCompletionCachesIfApkUpdated();
            ensureLanguagesInitialized();
            StaticCompletionLoader.warmUp();
        });
        scheduler.runOnIo(keybindingManager::ensureLoaded);
    }

    @Nullable
    public static SettingsService getInstalledSettingsService(@NonNull String channelKey) {
        IdeAppGraph current = activeGraph;
        if (current != null && channelKey.equals(current.getSettingsService().getChannelKey())) {
            return current.getSettingsService();
        }
        return null;
    }

    @NonNull
    public static IdeAppGraph getInstance() {
        IdeAppGraph current = activeGraph;
        if (current == null) {
            synchronized (IdeAppGraph.class) {
                current = activeGraph;
                if (current == null) {
                    current = createForTest(new File(System.getProperty("java.io.tmpdir", "."), "vcode-default-graph"));
                    install(current);
                }
            }
        }
        return current;
    }

    @VisibleForTesting
    public static synchronized void resetForTest() {
        IdeAppGraph prev = activeGraph;
        activeGraph = null;
        if (prev != null) {
            prev.workspaceIndexService.close();
            prev.scheduler.shutdown();
        }
        LanguageServiceFacade.resetForTest();
        SyntaxTreeManager.resetForTest();
        WorkspaceIndexService.resetForTest();
        LanguageHub.resetForTest();
        DefaultVirtualFileSystem.resetForTest();
        DocumentStore.resetForTest();
        Scheduler.installInstance(new Scheduler(IdeScheduler.getInstance()));
        CommandRegistry.resetForTest();
        KeybindingManager.resetInstanceForTest();
        WorkspaceEventManager.resetForTest();
        PackageManifestCache.resetForTest();
        PackageManagerService.resetForTest();
        LiveConsoleManager.resetForTest();
        StaticAssetReader.setAssetProvider(null);
        StaticCompletionLoader.setBeforeBinaryCacheAccessHook(null);
        SafContentPort.Global.set(null);
        DeviceEnvironmentPort.Global.set(null);
        FileWatcherPort.Global.set(null);
        PosixFilePort.Global.set(null);
        ConfigurationRegistry.resetForTest();
        DynamicConfigPort.Global.set(null);
        IdeScheduler.resetForTest();
        IdeLogger.Global.set(IdeLogger.SYSTEM);
    }

    @NonNull
    public IdeLogger getLogger() {
        return logger;
    }

    @NonNull
    public IdeScheduler getScheduler() {
        return scheduler;
    }

    @NonNull
    public IdeEventBus getEventBus() {
        return eventBus;
    }

    @NonNull
    public AssetProvider getAssetProvider() {
        return assetProvider;
    }

    @NonNull
    public StoragePaths getStoragePaths() {
        return storagePaths;
    }

    @NonNull
    public SecretStore getSecretStore() {
        return secretStore;
    }

    @Nullable
    public SafContentPort getSafContentPort() {
        return safContentPort;
    }

    @NonNull
    public IdeStringProvider getStringProvider() {
        return stringProvider;
    }

    @NonNull
    public WorkspaceEventManager getWorkspaceEventManager() {
        return workspaceEventManager;
    }

    @NonNull
    public DocumentStore getDocumentStore() {
        return documentStore;
    }

    @NonNull
    public DefaultVirtualFileSystem getVirtualFileSystem() {
        return virtualFileSystem;
    }

    @NonNull
    public LanguageHub getLanguageHub() {
        return languageHub;
    }

    @NonNull
    public WorkspaceIndex getWorkspaceIndex() {
        return workspaceIndexService;
    }

    @NonNull
    public WorkspaceIndexService getWorkspaceIndexService() {
        return workspaceIndexService;
    }

    @NonNull
    public DiagnosticEngine getDiagnosticEngine() {
        return diagnosticEngine;
    }

    @NonNull
    public Scheduler getLegacyScheduler() {
        return legacyScheduler;
    }

    @NonNull
    public SyntaxTreeManager getSyntaxTreeManager() {
        return syntaxTreeManager;
    }

    @NonNull
    public LanguageServiceFacade getLanguageServiceFacade() {
        return languageServiceFacade;
    }

    @NonNull
    public SettingsRepository getSettingsRepository() {
        return settingsRepository;
    }

    @NonNull
    public SettingsService getSettingsService() {
        return settingsRepository.getSettingsService();
    }

    @NonNull
    public CommandRegistry getCommandRegistry() {
        return commandRegistry;
    }

    @NonNull
    public KeybindingManager getKeybindingManager() {
        return keybindingManager;
    }

    @NonNull
    public PackageManifestCache getPackageManifestCache() {
        return packageManifestCache;
    }

    @NonNull
    public PackageManagerService getPackageManagerService() {
        return packageManagerService;
    }

    @NonNull
    public LiveConsoleManager getLiveConsoleManager() {
        return liveConsoleManager;
    }

    /**
     * Purges persisted v2_*.bin completion caches whenever the APK binary changes on disk so updated
     * bundled assets (html.json, css.json, javascript.json) are never masked by an older build's cache.
     */
    private static void invalidateStaleCompletionCachesIfApkUpdated(@NonNull Context appContext) {
        try {
            PackageManager pm = appContext.getPackageManager();
            if (pm == null) return;
            PackageInfo pkg = pm.getPackageInfo(appContext.getPackageName(), 0);
            if (pkg == null) return;
            long apkSize = 0L;
            if (appContext.getApplicationInfo() != null && appContext.getApplicationInfo().sourceDir != null) {
                apkSize = new File(appContext.getApplicationInfo().sourceDir).length();
            }
            String currentStamp = pkg.lastUpdateTime + ":" + apkSize;
            File stampFile = new File(StaticCompletionLoader.getCacheDirectory(), ".apk_stamp");
            String previousStamp = readSmallAsciiFile(stampFile);
            if (currentStamp.equals(previousStamp)) {
                return;
            }
            StaticCompletionLoader.clearBinaryCaches();
            try (FileOutputStream out = new FileOutputStream(stampFile, false)) {
                out.write(currentStamp.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    private static String readSmallAsciiFile(@NonNull File file) {
        if (!file.isFile() || file.length() <= 0 || file.length() > 128) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int read = in.read(buf);
            return read > 0 ? new String(buf, 0, read, StandardCharsets.UTF_8).trim() : null;
        } catch (IOException e) {
            return null;
        }
    }
}
