package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.events.Disposable;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.FormatterResult;
import com.cocode.vcode.ide.core.formatting.SkipReason;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.language.base.DomNode;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspServer;
import com.cocode.vcode.ide.core.lsp.ServerCapabilities;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.middleware.LspMiddleware;
import com.cocode.vcode.ide.core.lsp.model.CodeActionContext;
import com.cocode.vcode.ide.core.lsp.model.CodeActionParams;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionParams;
import com.cocode.vcode.ide.core.lsp.model.DefinitionParams;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DocumentDiagnosticParams;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.HoverParams;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.ReferenceContext;
import com.cocode.vcode.ide.core.lsp.model.ReferenceParams;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelpParams;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Central language registry and coordinator unifying {@link LanguageDescriptor} metadata,
 * {@link LanguagePlugin} SPI factories, active {@link LspServer} lifecycles, middleware hooks,
 * and feature provider dispatch across VCode.
 */
public final class LanguageHub {

    private static volatile LanguageHub instance;

    private final Map<String, LanguagePlugin> pluginsById = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin> pluginsByAlias = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin> pluginsByExtension = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin> pluginsByExactFileName = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin> pluginsByMimeType = new ConcurrentHashMap<>();
    private final Map<FileType, LanguagePlugin> pluginsByFileType = new ConcurrentHashMap<>();

    private final Map<String, LspServer> activeServers = new ConcurrentHashMap<>();
    private final List<LspMiddleware> middlewares = new CopyOnWriteArrayList<>();

    private final Map<String, LanguagePlugin.CompletionProvider> completionOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.DiagnosticProvider> diagnosticOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.HoverProvider> hoverOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.DefinitionProvider> definitionOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.CodeActionProvider> codeActionOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.ReferencesProvider> referencesOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.SignatureHelpProvider> signatureHelpOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.RenameProvider> renameOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.DocumentSyncProvider> syncOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.ParserProvider> parserOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.DocumentSymbolProvider> documentSymbolOverrides = new ConcurrentHashMap<>();
    private final Map<String, LanguagePlugin.FoldingRangeProvider> foldingRangeOverrides = new ConcurrentHashMap<>();

    public interface DefaultSyntaxParserFactory {
        @NonNull
        SyntaxParser create(@NonNull String languageId, boolean hasTreeSitterGrammar);
    }

    public interface HighlighterWrapperFactory {
        @NonNull
        SyntaxHighlighter wrap(@Nullable SyntaxColorPalette palette,
                               @NonNull String languageId,
                               @NonNull SyntaxHighlighter fallback);
    }

    public interface CstLexicalProbe {
        @Nullable Boolean isInsideStringLiteral(@Nullable CstLease lease, @NonNull String text, int limit);
        @Nullable Boolean isInsideComment(@Nullable CstLease lease, @NonNull String text, int limit);
    }

    private static final List<LanguagePackRegistrar> STATIC_REGISTRARS = new CopyOnWriteArrayList<>();

    private final IdeScheduler scheduler;
    private volatile SyntaxColorPalette colorPalette = SyntaxColorPalette.DEFAULT;
    private volatile java.util.function.Supplier<SyntaxColorPalette> colorPaletteSupplier;
    private volatile DefaultSyntaxParserFactory defaultParserFactory;
    private volatile HighlighterWrapperFactory highlighterWrapperFactory;
    private volatile CstLexicalProbe cstLexicalProbe;
    private volatile boolean defaultsInitialized = false;
    private final ThreadLocal<Boolean> registeringOnCurrentThread = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static void addBuiltInRegistrar(@Nullable LanguagePackRegistrar registrar) {
        if (registrar != null && !STATIC_REGISTRARS.contains(registrar)) {
            STATIC_REGISTRARS.add(registrar);
        }
    }

    public LanguageHub() {
        this(null);
    }

    public LanguageHub(@Nullable IdeScheduler scheduler) {
        this(scheduler, true);
    }

    public LanguageHub(@Nullable IdeScheduler scheduler, boolean initDefaults) {
        this.scheduler = scheduler;
        registerFileTypeResolver(this);
        if (initDefaults) {
            registerBuiltInDefaults();
        }
    }

    private static void registerFileTypeResolver(@NonNull LanguageHub hub) {
        FileType.setLanguageResolver(new FileType.LanguageResolver() {
            @Override
            public FileType resolveForExtension(String extension) {
                LanguageDescriptor descriptor = hub.getDescriptorForExtension(extension);
                return descriptor != null ? descriptor.getFileType() : null;
            }

            @Override
            public String resolveLanguageId(FileType fileType) {
                return hub.resolveLanguageId(fileType);
            }
        });
    }

    @NonNull
    public static LanguageHub getInstance() {
        LanguageHub current = instance;
        if (current == null) {
            synchronized (LanguageHub.class) {
                current = instance;
                if (current == null) {
                    current = new LanguageHub(null, false);
                    instance = current;
                }
            }
        }
        current.ensureDefaultsInitialized();
        return current;
    }

    public static void installInstance(@NonNull LanguageHub custom) {
        instance = java.util.Objects.requireNonNull(custom, "custom");
        registerFileTypeResolver(instance);
    }

    public static void resetForTest() {
        instance = null;
        FileType.setLanguageResolver(null);
    }

    public void initialize() {
        initializeDefaults();
    }

    public void setColorPalette(@Nullable SyntaxColorPalette palette) {
        this.colorPalette = palette != null ? palette : SyntaxColorPalette.DEFAULT;
    }

    public void setColorPaletteSupplier(@Nullable java.util.function.Supplier<SyntaxColorPalette> supplier) {
        this.colorPaletteSupplier = supplier;
    }

    @NonNull
    public SyntaxColorPalette getColorPalette() {
        java.util.function.Supplier<SyntaxColorPalette> supplier = this.colorPaletteSupplier;
        if (supplier != null) {
            SyntaxColorPalette loaded = supplier.get();
            if (loaded != null) {
                this.colorPalette = loaded;
                return loaded;
            }
        }
        return colorPalette;
    }

    public void setDefaultParserFactory(@Nullable DefaultSyntaxParserFactory factory) {
        this.defaultParserFactory = factory;
    }

    public void setHighlighterWrapperFactory(@Nullable HighlighterWrapperFactory factory) {
        this.highlighterWrapperFactory = factory;
    }

    public void setCstLexicalProbe(@Nullable CstLexicalProbe probe) {
        this.cstLexicalProbe = probe;
    }

    @Nullable
    public CstLexicalProbe getCstLexicalProbe() {
        return cstLexicalProbe;
    }

    @NonNull
    public SyntaxParser createDefaultSyntaxParser(@NonNull String languageId, boolean hasTreeSitterGrammar) {
        DefaultSyntaxParserFactory factory = this.defaultParserFactory;
        if (factory != null) {
            return factory.create(languageId, hasTreeSitterGrammar);
        }
        return new SyntaxParser() {
            @NonNull @Override public String getLanguageId() { return languageId; }
            @NonNull @Override public com.cocode.vcode.ide.core.language.ParseResult parse(@NonNull com.cocode.vcode.ide.core.language.TextSource source, @Nullable com.cocode.vcode.ide.core.language.ParseResult oldResult) {
                return new com.cocode.vcode.ide.core.language.ParseResult(null, 0L, false, null);
            }
            @NonNull @Override public com.cocode.vcode.ide.core.language.ParseResult parseIncremental(@NonNull com.cocode.vcode.ide.core.language.TextSource source, @NonNull com.cocode.vcode.ide.core.lsp.model.TextEdit edit, @NonNull com.cocode.vcode.ide.core.language.ParseResult oldResult) {
                return parse(source, oldResult);
            }
            @Override public void close() {}
        };
    }

    @NonNull
    public SyntaxHighlighter wrapHighlighterWithTreeSitter(@Nullable SyntaxColorPalette palette,
                                                           @NonNull String languageId,
                                                           @NonNull SyntaxHighlighter fallback) {
        ensureDefaultsInitialized();
        HighlighterWrapperFactory factory = this.highlighterWrapperFactory;
        if (factory != null) {
            return factory.wrap(palette != null ? palette : getColorPalette(), languageId, fallback);
        }
        return fallback;
    }

    private void ensureDefaultsInitialized() {
        if (!defaultsInitialized && !Boolean.TRUE.equals(registeringOnCurrentThread.get())) {
            initializeDefaults();
        }
    }

    public void initializeDefaults() {
        if (defaultsInitialized && !pluginsById.isEmpty()) {
            return;
        }
        synchronized (this) {
            if (!defaultsInitialized || pluginsById.isEmpty()) {
                registerBuiltInDefaults();
            }
        }
    }

    public synchronized void reset() {
        shutdownAllServersSync();
        pluginsById.clear();
        pluginsByAlias.clear();
        pluginsByExtension.clear();
        pluginsByExactFileName.clear();
        pluginsByMimeType.clear();
        pluginsByFileType.clear();
        middlewares.clear();
        completionOverrides.clear();
        diagnosticOverrides.clear();
        hoverOverrides.clear();
        definitionOverrides.clear();
        codeActionOverrides.clear();
        referencesOverrides.clear();
        signatureHelpOverrides.clear();
        renameOverrides.clear();
        syncOverrides.clear();
        parserOverrides.clear();
        documentSymbolOverrides.clear();
        foldingRangeOverrides.clear();
        defaultsInitialized = false;
        registerBuiltInDefaults();
    }

    private synchronized void registerBuiltInDefaults() {
        if (Boolean.TRUE.equals(registeringOnCurrentThread.get())) {
            return;
        }
        registeringOnCurrentThread.set(Boolean.TRUE);
        try {
            registerPlugin(new GitIgnoreLanguagePlugin());
            registerPlugin(new PlainTextLanguagePlugin());

            // Built-in metadata-only defaults (registered before LanguagePackRegistrars so real plugins override them)
            registerMetadataOnlyDefaults();

            for (LanguagePackRegistrar registrar : STATIC_REGISTRARS) {
                try {
                    registrar.register(this);
                } catch (Throwable ignored) {
                }
            }
            try {
                java.util.ServiceLoader<LanguagePackRegistrar> loader =
                        java.util.ServiceLoader.load(LanguagePackRegistrar.class, LanguageHub.class.getClassLoader());
                for (LanguagePackRegistrar registrar : loader) {
                    try {
                        registrar.register(this);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        } finally {
            registeringOnCurrentThread.remove();
        }
        defaultsInitialized = true;
    }

    private void registerMetadataOnlyDefaults() {
        registerDescriptor(LanguageDescriptor.builder("svg")
                .displayName("SVG")
                .addExtension("svg")
                .addMimeType("image/svg+xml")
                .blockComment("<!--", "-->")
                .identifierPartRegex("[a-zA-Z0-9_:-]")
                .previewKind(LanguageDescriptor.PreviewKind.SVG)
                .fileType(FileType.SVG)
                .build());

        registerDescriptor(LanguageDescriptor.builder("csv")
                .displayName("CSV")
                .addExtension("csv")
                .addMimeType("text/csv")
                .previewKind(LanguageDescriptor.PreviewKind.CSV)
                .fileType(FileType.CSV)
                .build());

        registerDescriptor(LanguageDescriptor.builder("env")
                .displayName("Env")
                .extensions("env", "local")
                .addExactFileName(".env")
                .lineComment("#")
                .fileType(FileType.ENV)
                .build());

        registerDescriptor(LanguageDescriptor.builder("gitattributes")
                .displayName("Git Attributes")
                .addExtension("gitattributes")
                .addExactFileName(".gitattributes")
                .lineComment("#")
                .fileType(FileType.GITATTRIBUTES)
                .build());

        registerDescriptor(LanguageDescriptor.builder("gitconfig")
                .displayName("Git Config")
                .addExtension("gitconfig")
                .addExactFileName(".gitconfig")
                .lineComment("#")
                .fileType(FileType.GITCONFIG)
                .build());

        registerDescriptor(LanguageDescriptor.builder("firebase")
                .displayName("Firebase")
                .extensions("firebaserc", "rules")
                .addExactFileName(".firebaserc")
                .lineComment("//")
                .fileType(FileType.FIREBASE)
                .build());

        registerDescriptor(LanguageDescriptor.builder("yaml")
                .displayName("YAML")
                .extensions("yaml", "yml")
                .lineComment("#")
                .fileType(FileType.YAML)
                .build());

        registerDescriptor(LanguageDescriptor.builder("toml")
                .displayName("TOML")
                .addExtension("toml")
                .lineComment("#")
                .fileType(FileType.TOML)
                .build());

        registerDescriptor(LanguageDescriptor.builder("formatterrc")
                .displayName("Formatter Config")
                .addExtension("formatterrc")
                .addExactFileName(".formatterrc")
                .lineComment("#")
                .blockComment("/*", "*/")
                .defaultBracketPairs()
                .fileType(FileType.FORMATTERRC)
                .build());

        registerDescriptor(LanguageDescriptor.builder("xml")
                .displayName("XML")
                .addExtension("xml")
                .addMimeType("application/xml")
                .blockComment("<!--", "-->")
                .identifierPartRegex("[a-zA-Z0-9_:-]")
                .build());

        registerDescriptor(LanguageDescriptor.builder("shell")
                .displayName("Shell Script")
                .addAlias("sh")
                .addAlias("bash")
                .extensions("sh", "bash")
                .lineComment("#")
                .build());
    }

    /**
     * Registers or replaces a {@link LanguagePlugin} and updates all lookup indices atomically.
     */
    public synchronized void registerPlugin(@NonNull LanguagePlugin plugin) {
        LanguageDescriptor descriptor = plugin.getDescriptor();
        String canonicalId = normalize(descriptor.getId());
        if (canonicalId == null) return;

        pluginsById.put(canonicalId, plugin);
        pluginsByAlias.put(canonicalId, plugin);

        for (String alias : descriptor.getAliases()) {
            String key = normalize(alias);
            if (key != null) {
                pluginsByAlias.put(key, plugin);
            }
        }
        for (String ext : descriptor.getExtensions()) {
            String key = normalizeExtension(ext);
            if (key != null) {
                pluginsByExtension.put(key, plugin);
            }
        }
        for (String exact : descriptor.getExactFileNames()) {
            String key = normalize(exact);
            if (key != null) {
                pluginsByExactFileName.put(key, plugin);
            }
        }
        for (String mime : descriptor.getMimeTypes()) {
            String key = normalize(mime);
            if (key != null) {
                pluginsByMimeType.put(key, plugin);
            }
        }
        if (descriptor.getFileType() != FileType.TEXT || "plaintext".equals(canonicalId)) {
            pluginsByFileType.put(descriptor.getFileType(), plugin);
        }
        for (FileType extraType : descriptor.getAdditionalFileTypes()) {
            if (extraType != FileType.TEXT && !pluginsByFileType.containsKey(extraType)) {
                pluginsByFileType.put(extraType, plugin);
            }
        }

        // Shutdown any prior LSP server instance for this language so reload takes effect cleanly.
        LspServer oldServer = activeServers.remove(canonicalId);
        if (oldServer != null) {
            try {
                oldServer.shutdown();
            } catch (Throwable ignored) {
            }
        }
    }

    @NonNull
    public Disposable registerPluginDisposable(@NonNull LanguagePlugin plugin) {
        registerPlugin(plugin);
        String registeredId = plugin.getLanguageId();
        return () -> unregisterPlugin(registeredId);
    }

    /**
     * Registers a declarative metadata-only language without requiring a full plugin implementation.
     */
    public synchronized void registerDescriptor(@NonNull LanguageDescriptor descriptor) {
        registerPlugin(() -> descriptor);
    }

    public synchronized void unregisterPlugin(@Nullable String languageId) {
        String key = normalize(languageId);
        if (key == null) return;
        LanguagePlugin removed = pluginsById.remove(key);
        if (removed == null) return;

        pluginsByAlias.values().removeIf(p -> p == removed);
        pluginsByExtension.values().removeIf(p -> p == removed);
        pluginsByExactFileName.values().removeIf(p -> p == removed);
        pluginsByMimeType.values().removeIf(p -> p == removed);
        pluginsByFileType.values().removeIf(p -> p == removed);

        LspServer server = activeServers.remove(key);
        if (server != null) {
            try {
                server.shutdown();
            } catch (Throwable ignored) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // Plugin & Descriptor Lookups
    // -------------------------------------------------------------------------

    @Nullable
    public LanguagePlugin getPlugin(@Nullable String languageId) {
        ensureDefaultsInitialized();
        String key = normalize(languageId);
        if (key == null) return null;
        LanguagePlugin direct = pluginsById.get(key);
        return direct != null ? direct : pluginsByAlias.get(key);
    }

    @Nullable
    public LanguagePlugin getPluginForExtension(@Nullable String extension) {
        ensureDefaultsInitialized();
        String key = normalizeExtension(extension);
        return key != null ? pluginsByExtension.get(key) : null;
    }

    @Nullable
    public LanguagePlugin getPluginForUri(@Nullable String uriOrFileName) {
        ensureDefaultsInitialized();
        if (uriOrFileName == null || uriOrFileName.isEmpty()) return null;
        String fileName = extractFileName(uriOrFileName);
        if (fileName.isEmpty()) return null;

        LanguagePlugin exactMatch = pluginsByExactFileName.get(fileName.toLowerCase(Locale.ROOT));
        if (exactMatch != null) return exactMatch;

        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            return getPluginForExtension(fileName.substring(dot + 1));
        }
        return null;
    }

    @Nullable
    public LanguagePlugin getPluginForFileType(@Nullable FileType fileType) {
        ensureDefaultsInitialized();
        if (fileType == null) return null;
        LanguagePlugin byEnum = pluginsByFileType.get(fileType);
        if (byEnum != null) return byEnum;
        return getPlugin(resolveLanguageId(fileType));
    }

    @Nullable
    public LanguageDescriptor getDescriptor(@Nullable String languageId) {
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin != null ? plugin.getDescriptor() : null;
    }

    @Nullable
    public LanguageDescriptor getDescriptorForExtension(@Nullable String extension) {
        LanguagePlugin plugin = getPluginForExtension(extension);
        return plugin != null ? plugin.getDescriptor() : null;
    }

    @Nullable
    public LanguageDescriptor getDescriptorForFileType(@Nullable FileType fileType) {
        LanguagePlugin plugin = getPluginForFileType(fileType);
        return plugin != null ? plugin.getDescriptor() : null;
    }

    @Nullable
    public LanguageDescriptor getDescriptorForUri(@Nullable String uriOrFileName) {
        LanguagePlugin plugin = getPluginForUri(uriOrFileName);
        return plugin != null ? plugin.getDescriptor() : null;
    }

    @NonNull
    public String resolveLanguageId(@Nullable String uriOrFileName) {
        LanguagePlugin plugin = getPluginForUri(uriOrFileName);
        return plugin != null ? plugin.getLanguageId() : "plaintext";
    }

    @NonNull
    public String resolveLanguageId(@Nullable FileType fileType) {
        ensureDefaultsInitialized();
        if (fileType == null) return "plaintext";
        LanguagePlugin plugin = pluginsByFileType.get(fileType);
        return plugin != null ? plugin.getLanguageId() : "plaintext";
    }

    /**
     * Resolves a language id, alias, or file extension into its registered canonical language id.
     */
    @NonNull
    public String normalizeLanguageId(@Nullable String languageIdOrAlias) {
        String key = normalize(languageIdOrAlias);
        if (key == null) return "plaintext";
        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            return plugin.getLanguageId();
        }
        LanguagePlugin byExt = getPluginForExtension(key);
        return byExt != null ? byExt.getLanguageId() : key;
    }

    @NonNull
    public FileType resolveFileType(@Nullable String extension) {
        LanguageDescriptor descriptor = getDescriptorForExtension(extension);
        return descriptor != null ? descriptor.getFileType() : FileType.TEXT;
    }

    @NonNull
    public Set<String> getRegisteredLanguageIds() {
        return Collections.unmodifiableSet(new HashSet<>(pluginsById.keySet()));
    }

    @NonNull
    public Collection<LanguagePlugin> getAllPlugins() {
        return Collections.unmodifiableCollection(new ArrayList<>(pluginsById.values()));
    }

    // -------------------------------------------------------------------------
    // Declarative Language Capability Queries
    // -------------------------------------------------------------------------

    @NonNull
    public String getTriggerCharacters(@Nullable String languageId) {
        LanguagePlugin plugin = getPlugin(languageId);
        if (plugin != null) {
            return plugin.getDescriptor().getTriggerCharacters();
        }
        return ".";
    }

    public boolean isIdentifierContinuationChar(@Nullable String languageId, char c) {
        if (Character.isLetterOrDigit(c) || c == '_' || c == '$') {
            return true;
        }
        LanguageDescriptor descriptor = getDescriptor(languageId);
        return descriptor != null && descriptor.isIdentifierPart(c);
    }

    public boolean supportsFormatting(@Nullable String languageId) {
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin != null && (plugin.getDescriptor().supportsFormatting() || plugin.createFormatter() != null);
    }

    public boolean hasTreeSitterGrammar(@Nullable String languageId) {
        LanguageDescriptor descriptor = getDescriptor(languageId);
        return descriptor != null && descriptor.hasTreeSitterGrammar();
    }

    public boolean supportsDiagnostics(@Nullable FileType fileType) {
        LanguageDescriptor descriptor = getDescriptorForFileType(fileType);
        return descriptor != null && descriptor.supportsDiagnostics();
    }

    public boolean supportsInlinePreview(@Nullable FileType fileType) {
        LanguageDescriptor descriptor = getDescriptorForFileType(fileType);
        return descriptor != null && descriptor.supportsInlinePreview();
    }

    public boolean isEmbeddedHost(@Nullable FileType fileType) {
        LanguageDescriptor descriptor = getDescriptorForFileType(fileType);
        return descriptor != null && descriptor.isEmbeddedHost();
    }

    @NonNull
    public LanguageDescriptor.PreviewKind getPreviewKind(@Nullable FileType fileType) {
        LanguageDescriptor descriptor = getDescriptorForFileType(fileType);
        return descriptor != null ? descriptor.getPreviewKind() : LanguageDescriptor.PreviewKind.NONE;
    }

    /**
     * Dispatches diagnostic parsing to the registered plugin for {@code languageId}, falling
     * back to lightweight lexical parsing when no plugin parser is registered.
     */
    @NonNull
    public IndexedParseState parseForDiagnostics(@NonNull VirtualFile file,
                                                   @NonNull String text,
                                                   @NonNull String languageId,
                                                   @Nullable Object existingTree) {
        initializeDefaults();
        File javaFile = file.toJavaFile();
        LanguagePlugin plugin = getPlugin(languageId);
        if (plugin != null) {
            IndexedParseState result = plugin.parseForDiagnostics(javaFile, text, existingTree);
            if (result != null) {
                return result;
            }
        }
        LanguagePlugin fallback = getPlugin("javascript");
        if (fallback != null && fallback != plugin) {
            IndexedParseState result = fallback.parseForDiagnostics(javaFile, text, existingTree);
            if (result != null) {
                return result;
            }
        }
        return new IndexedParseState() {
            @Nullable @Override public File getSourceFile() { return javaFile; }
            @Override public long getFileLastModified() { return javaFile != null ? javaFile.lastModified() : 0L; }
            @Nullable @Override public String getSourceText() { return text; }
            @Override public boolean hasSyntaxTree() { return false; }
            @NonNull @Override public com.cocode.vcode.ide.core.lsp.index.ExportTableSnapshot buildExportTable(@NonNull String sourceUri) {
                return com.cocode.vcode.ide.core.lsp.index.ExportTableSnapshot.EMPTY;
            }
        };
    }

    /**
     * Extracts indexable workspace symbols via the plugin bound to {@code snapshot}'s language.
     */
    @NonNull
    public List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        LanguagePlugin plugin = getPlugin(snapshot.getLanguageId());
        if (plugin != null) {
            return plugin.extractSymbols(snapshot);
        }
        return Collections.emptyList();
    }

    /**
     * Extracts unified index and live-overlay symbols via the registered {@link SymbolIndexExtractor}.
     */
    @NonNull
    public ExtractedFileSymbols extractIndexSymbols(@NonNull VfsUri uri,
                                                    @NonNull String relPath,
                                                    @NonNull TextSnapshot snapshot,
                                                    @Nullable CstLease cst) {
        LanguagePlugin plugin = getPlugin(snapshot.getLanguageId());
        if (plugin == null) {
            plugin = getPluginForUri(uri.getRaw());
        }
        SymbolIndexExtractor extractor = plugin != null ? plugin.indexExtractor() : null;
        if (extractor == null) {
            return ExtractedFileSymbols.EMPTY;
        }
        return extractor.extract(uri, relPath, snapshot, cst);
    }

    @Nullable
    public String formatCode(@Nullable String languageId, @NonNull String code) {
        BaseFormatter formatter = getFormatter(languageId);
        return formatter != null ? formatter.format(code) : null;
    }

    @NonNull
    public FormatterResult formatCode(@Nullable String languageId,
                                      @NonNull String code,
                                      @NonNull FormatterOptions options,
                                      int cursorOffset,
                                      @Nullable CancellationToken token) {
        BaseFormatter formatter = getFormatter(languageId);
        if (formatter == null) {
            return FormatterResult.unchanged(code, cursorOffset, SkipReason.UNSUPPORTED);
        }
        return formatter.format(code, options, cursorOffset, token);
    }

    @Nullable
    public BaseFormatter getFormatter(@Nullable String languageId) {
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin != null ? plugin.createFormatter() : null;
    }

    @Nullable
    public BaseFormatter getFormatter(@Nullable FileType fileType) {
        LanguagePlugin plugin = getPluginForFileType(fileType);
        return plugin != null ? plugin.createFormatter() : null;
    }

    @Nullable
    public SyntaxHighlighter createHighlighter(@Nullable String languageId) {
        return createHighlighter(null, languageId);
    }

    @Nullable
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette, @Nullable String languageId) {
        initializeDefaults();
        LanguagePlugin plugin = getPlugin(languageId);
        SyntaxColorPalette resolved = palette != null ? palette : getColorPalette();
        return plugin != null ? plugin.createHighlighter(resolved) : null;
    }

    @Nullable
    public SyntaxHighlighter createHighlighter(@Nullable FileType fileType) {
        return createHighlighter(null, fileType);
    }

    @Nullable
    public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette, @Nullable FileType fileType) {
        initializeDefaults();
        LanguagePlugin plugin = getPluginForFileType(fileType);
        SyntaxColorPalette resolved = palette != null ? palette : getColorPalette();
        return plugin != null ? plugin.createHighlighter(resolved) : null;
    }

    @NonNull
    public SyntaxParser createParser(@Nullable String languageId) {
        initializeDefaults();
        String key = normalize(languageId);
        if (key != null) {
            LanguagePlugin.ParserProvider override = parserOverrides.get(key);
            if (override != null) {
                return override.createParser();
            }
        }
        LanguagePlugin plugin = getPlugin(languageId);
        if (plugin != null) {
            return plugin.createParser();
        }
        return createDefaultSyntaxParser(key != null ? key : "plaintext", false);
    }

    @Nullable
    public DomNode parseToDom(@Nullable FileType fileType, @Nullable CharSequence text) {
        LanguagePlugin plugin = getPluginForFileType(fileType);
        return plugin != null ? plugin.parseToDom(text) : null;
    }

    // -------------------------------------------------------------------------
    // Middleware Management
    // -------------------------------------------------------------------------

    public void addMiddleware(@NonNull LspMiddleware middleware) {
        if (!middlewares.contains(middleware)) {
            middlewares.add(middleware);
        }
    }

    public void removeMiddleware(@NonNull LspMiddleware middleware) {
        middlewares.remove(middleware);
    }

    @NonNull
    public List<LspMiddleware> getMiddlewares() {
        return Collections.unmodifiableList(middlewares);
    }

    // -------------------------------------------------------------------------
    // Active LSP Server Lifecycle
    // -------------------------------------------------------------------------

    public boolean hasLspServer(@Nullable String languageId) {
        initializeDefaults();
        LanguagePlugin plugin = getPlugin(languageId);
        if (plugin == null) return false;
        return plugin.getServerCapabilities() != ServerCapabilities.NONE
                || activeServers.containsKey(plugin.getLanguageId())
                || plugin.createLspServer() != null;
    }

    @NonNull
    public ServerCapabilities getServerCapabilities(@Nullable String languageId) {
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin != null ? plugin.getServerCapabilities() : ServerCapabilities.NONE;
    }

    public boolean isServerReady(@Nullable String languageId) {
        String key = canonicalKey(languageId);
        if (key == null) return false;
        LspServer server = activeServers.get(key);
        return server != null && server.isReady();
    }

    @Nullable
    public LspServer getOrStartServer(@Nullable String languageId) {
        initializeDefaults();
        LanguagePlugin plugin = getPlugin(languageId);
        if (plugin == null) return null;
        String canonicalId = plugin.getLanguageId();

        LspServer existing = activeServers.get(canonicalId);
        if (existing != null) return existing;

        synchronized (this) {
            existing = activeServers.get(canonicalId);
            if (existing != null) return existing;

            LspServer created = plugin.createLspServer();
            if (created == null) return null;

            activeServers.put(canonicalId, created);
            created.initialize(WorkspaceIndex.getInstance());
            return created;
        }
    }

    public void shutdownAllServers() {
        IdeScheduler active = scheduler != null ? scheduler : IdeScheduler.getInstance();
        active.runOnIo(this::shutdownAllServersSync);
    }

    private void shutdownAllServersSync() {
        for (LspServer server : activeServers.values()) {
            try {
                server.shutdown();
            } catch (Throwable ignored) {
            }
        }
        activeServers.clear();
    }

    // -------------------------------------------------------------------------
    // Provider Override Registration & Unified Provider Resolution
    // -------------------------------------------------------------------------

    public void registerCompletionProvider(@NonNull String languageId, @NonNull LanguagePlugin.CompletionProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) completionOverrides.put(key, provider);
    }

    public void registerDiagnosticProvider(@NonNull String languageId, @NonNull LanguagePlugin.DiagnosticProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) diagnosticOverrides.put(key, provider);
    }

    public void registerHoverProvider(@NonNull String languageId, @NonNull LanguagePlugin.HoverProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) hoverOverrides.put(key, provider);
    }

    public void registerDefinitionProvider(@NonNull String languageId, @NonNull LanguagePlugin.DefinitionProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) definitionOverrides.put(key, provider);
    }

    public void registerCodeActionProvider(@NonNull String languageId, @NonNull LanguagePlugin.CodeActionProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) codeActionOverrides.put(key, provider);
    }

    public void registerReferencesProvider(@NonNull String languageId, @NonNull LanguagePlugin.ReferencesProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) referencesOverrides.put(key, provider);
    }

    public void registerSignatureHelpProvider(@NonNull String languageId, @NonNull LanguagePlugin.SignatureHelpProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) signatureHelpOverrides.put(key, provider);
    }

    public void registerRenameProvider(@NonNull String languageId, @NonNull LanguagePlugin.RenameProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) renameOverrides.put(key, provider);
    }

    public void registerDocumentSyncProvider(@NonNull String languageId, @NonNull LanguagePlugin.DocumentSyncProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) syncOverrides.put(key, provider);
    }

    public void registerParserProvider(@NonNull String languageId, @NonNull LanguagePlugin.ParserProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) parserOverrides.put(key, provider);
    }

    public void registerDocumentSymbolProvider(@NonNull String languageId, @NonNull LanguagePlugin.DocumentSymbolProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) documentSymbolOverrides.put(key, provider);
    }

    public void registerFoldingRangeProvider(@NonNull String languageId, @NonNull LanguagePlugin.FoldingRangeProvider provider) {
        String key = canonicalOrNormalized(languageId);
        if (key != null) foldingRangeOverrides.put(key, provider);
    }

    @Nullable
    public LanguagePlugin.CompletionProvider getCompletionProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.CompletionProvider override = completionOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.CompletionProvider custom = plugin.createCompletionProvider();
            if (custom != null) return custom;
        }
        return (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return Collections.emptyList();
            List<CompletionItem> items = server.completion(
                    new CompletionParams(new TextDocumentIdentifier(snapshot.getUri()), position), token);
            return items != null ? items : Collections.emptyList();
        };
    }

    @Nullable
    public LanguagePlugin.DiagnosticProvider getDiagnosticProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.DiagnosticProvider override = diagnosticOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.DiagnosticProvider custom = plugin.createDiagnosticProvider();
            if (custom != null) return custom;
        }
        return (snapshot, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return Collections.emptyList();
            List<Diagnostic> diags = server.diagnostics(
                    new DocumentDiagnosticParams(new TextDocumentIdentifier(snapshot.getUri())), token);
            return diags != null ? diags : Collections.emptyList();
        };
    }

    public boolean shouldDisplaySignatureHelp(@Nullable String languageId,
                                              @Nullable String text,
                                              int openParen,
                                              int cursorOffset,
                                              boolean isTextChange,
                                              boolean isAlreadyVisible) {
        initializeDefaults();
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin == null || plugin.shouldDisplaySignatureHelp(text, openParen, cursorOffset, isTextChange, isAlreadyVisible);
    }

    @Nullable
    public LanguagePlugin.HoverProvider getHoverProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.HoverProvider override = hoverOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.HoverProvider custom = plugin.createHoverProvider();
            if (custom != null) return custom;
        }
        return (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return null;
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return null;
            Hover direct = server.hover(snapshot, position);
            if (direct != null) return direct;
            return server.hover(new HoverParams(new TextDocumentIdentifier(snapshot.getUri()), position), token);
        };
    }

    @Nullable
    public LanguagePlugin.DefinitionProvider getDefinitionProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.DefinitionProvider override = definitionOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.DefinitionProvider custom = plugin.createDefinitionProvider();
            if (custom != null) return custom;
        }
        return (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return Collections.emptyList();
            List<LspLocation> locs = server.definition(
                    new DefinitionParams(new TextDocumentIdentifier(snapshot.getUri()), position), token);
            return locs != null ? locs : Collections.emptyList();
        };
    }

    @Nullable
    public LanguagePlugin.CodeActionProvider getCodeActionProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.CodeActionProvider override = codeActionOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.CodeActionProvider custom = plugin.createCodeActionProvider();
            if (custom != null) return custom;
        }
        return (snapshot, range, diagnostics, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return Collections.emptyList();
            List<com.cocode.vcode.ide.core.lsp.model.CodeAction> actions = server.codeAction(
                    new CodeActionParams(
                            new TextDocumentIdentifier(snapshot.getUri()),
                            range,
                            new CodeActionContext(diagnostics)
                    ), token);
            return actions != null ? actions : Collections.emptyList();
        };
    }

    @Nullable
    public LanguagePlugin.ReferencesProvider getReferencesProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.ReferencesProvider override = referencesOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.ReferencesProvider custom = plugin.createReferencesProvider();
            if (custom != null) return custom;
        }
        return (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return Collections.emptyList();
            List<LspLocation> refs = server.references(
                    new ReferenceParams(
                            new TextDocumentIdentifier(snapshot.getUri()),
                            position,
                            new ReferenceContext(true)
                    ), token);
            return refs != null ? refs : Collections.emptyList();
        };
    }

    @Nullable
    public LanguagePlugin.SignatureHelpProvider getSignatureHelpProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.SignatureHelpProvider override = signatureHelpOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.SignatureHelpProvider custom = plugin.createSignatureHelpProvider();
            if (custom != null) return custom;
        }
        return (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return null;
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return null;
            return server.signatureHelp(
                    new SignatureHelpParams(new TextDocumentIdentifier(snapshot.getUri()), position), token);
        };
    }

    @Nullable
    public LanguagePlugin.RenameProvider getRenameProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.RenameProvider override = renameOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.RenameProvider custom = plugin.createRenameProvider();
            if (custom != null) return custom;
        }
        return (snapshot, position, token) -> {
            if (token != null && token.isCancelled()) return Collections.emptyList();
            LspServer server = getOrStartServer(key);
            if (server == null || !server.isReady()) return Collections.emptyList();
            List<LspLocation> locs = server.rename(snapshot, position);
            return locs != null ? locs : Collections.emptyList();
        };
    }

    @Nullable
    public LanguagePlugin.DocumentSyncProvider getDocumentSyncProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.DocumentSyncProvider override = syncOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        if (plugin != null) {
            LanguagePlugin.DocumentSyncProvider custom = plugin.createDocumentSyncProvider();
            if (custom != null) return custom;
        }
        return new LanguagePlugin.DocumentSyncProvider() {
            @Override
            public void didOpen(@NonNull TextSnapshot snapshot) {
                LspServer server = getOrStartServer(key);
                if (server != null && server.isReady()) {
                    server.didOpen(new TextDocumentItem(
                            snapshot.getUri(),
                            snapshot.getLanguageId(),
                            snapshot.getVersion(),
                            snapshot.getText()
                    ));
                }
            }

            @Override
            public void didChange(@NonNull TextSnapshot snapshot, @NonNull DocumentStore.EditDiff editDiff) {
                LspServer server = getOrStartServer(key);
                if (server != null && server.isReady()) {
                    server.didChange(
                            new VersionedTextDocumentIdentifier(snapshot.getUri(), snapshot.getVersion()),
                            Collections.singletonList(new TextDocumentContentChangeEvent(snapshot.getText()))
                    );
                }
            }

            @Override
            public void didSave(@NonNull TextSnapshot snapshot) {
                LspServer server = getOrStartServer(key);
                if (server != null && server.isReady()) {
                    server.didSave(new TextDocumentIdentifier(snapshot.getUri()));
                }
            }

            @Override
            public void didClose(@NonNull String uri) {
                LspServer server = getOrStartServer(key);
                if (server != null && server.isReady()) {
                    server.didClose(new TextDocumentIdentifier(uri));
                }
            }
        };
    }

    @Nullable
    public String resolveAutoCloseTagName(@Nullable String languageId,
                                          @NonNull String fullText,
                                          int cursorBeforeGt) {
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin != null ? plugin.resolveAutoCloseTagName(fullText, cursorBeforeGt) : null;
    }

    @Nullable
    public LanguagePlugin.DocumentSymbolProvider getDocumentSymbolProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.DocumentSymbolProvider override = documentSymbolOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        return plugin != null ? plugin.createDocumentSymbolProvider() : null;
    }

    @Nullable
    public LanguagePlugin.FoldingRangeProvider getFoldingRangeProvider(@Nullable String languageId) {
        String key = canonicalOrNormalized(languageId);
        if (key == null) return null;
        LanguagePlugin.FoldingRangeProvider override = foldingRangeOverrides.get(key);
        if (override != null) return override;

        LanguagePlugin plugin = getPlugin(key);
        return plugin != null ? plugin.createFoldingRangeProvider() : null;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    @Nullable
    private String canonicalKey(@Nullable String languageId) {
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin != null ? plugin.getLanguageId() : normalize(languageId);
    }

    @Nullable
    private String canonicalOrNormalized(@Nullable String languageId) {
        LanguagePlugin plugin = getPlugin(languageId);
        return plugin != null ? plugin.getLanguageId() : normalize(languageId);
    }

    @Nullable
    private static String normalize(@Nullable String value) {
        if (value == null) return null;
        String trimmed = value.toLowerCase(Locale.ROOT).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Nullable
    private static String normalizeExtension(@Nullable String ext) {
        String norm = normalize(ext);
        if (norm == null) return null;
        return norm.startsWith(".") ? norm.substring(1) : norm;
    }

    @NonNull
    private static String extractFileName(@NonNull String uriOrFileName) {
        int slash = Math.max(uriOrFileName.lastIndexOf('/'), uriOrFileName.lastIndexOf('\\'));
        return slash >= 0 ? uriOrFileName.substring(slash + 1) : uriOrFileName;
    }
}
