package com.cocode.vcode.ide.core.extension;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central registry managing all registered {@link LanguageModule} extensions
 * and their corresponding feature providers.
 */
public final class LanguageExtensionRegistry {

    private static volatile LanguageExtensionRegistry sInstance;

    private final LanguageServiceProviderRegistry providerRegistry = new LanguageServiceProviderRegistry();
    private final Map<String, LanguageModule> modulesByLanguageId = new ConcurrentHashMap<>();
    private final Map<String, LanguageModule> modulesByExtension = new ConcurrentHashMap<>();

    private LanguageExtensionRegistry() {
        registerDefaults();
    }

    @NonNull
    public static LanguageExtensionRegistry getInstance() {
        if (sInstance == null) {
            synchronized (LanguageExtensionRegistry.class) {
                if (sInstance == null) {
                    sInstance = new LanguageExtensionRegistry();
                }
            }
        }
        return sInstance;
    }

    /**
     * Registers default language intelligence modules for JavaScript, TypeScript, HTML,
     * CSS, JSON, Markdown, and GitIgnore.
     */
    private void registerDefaults() {
        registerModule(new JsLanguageModule());
        registerModule(new TsLanguageModule());
        registerModule(new HtmlLanguageModule());
        registerModule(new CssLanguageModule());
        registerModule(new JsonLanguageModule());
        registerModule(new MdLanguageModule());
        registerModule(new GitIgnoreLanguageModule());
    }

    /**
     * Registers a new language module and installs its providers into the provider registry.
     *
     * @param module language module to install
     */
    public void registerModule(@NonNull LanguageModule module) {
        String langId = module.getLanguageId().toLowerCase(Locale.ROOT).trim();
        modulesByLanguageId.put(langId, module);

        for (String ext : module.getFileExtensions()) {
            if (ext != null && !ext.isEmpty()) {
                String cleanExt = ext.toLowerCase(Locale.ROOT).trim();
                if (cleanExt.startsWith(".")) {
                    cleanExt = cleanExt.substring(1);
                }
                modulesByExtension.put(cleanExt, module);
            }
        }

        module.registerProviders(providerRegistry);
    }

    /**
     * Returns the language module registered for the given LSP language ID.
     */
    @Nullable
    public LanguageModule getModule(@Nullable String languageId) {
        if (languageId == null) return null;
        return modulesByLanguageId.get(languageId.toLowerCase(Locale.ROOT).trim());
    }

    /**
     * Returns the language module mapped to the given file extension (without dot).
     */
    @Nullable
    public LanguageModule getModuleForExtension(@Nullable String extension) {
        if (extension == null) return null;
        String clean = extension.toLowerCase(Locale.ROOT).trim();
        if (clean.startsWith(".")) {
            clean = clean.substring(1);
        }
        return modulesByExtension.get(clean);
    }

    /**
     * Resolves the matching language module for a given file URI or absolute path.
     */
    @Nullable
    public LanguageModule getModuleForUri(@Nullable String uri) {
        if (uri == null) return null;
        String fileName = new File(uri).getName().toLowerCase(Locale.ROOT);
        if (fileName.equals(".gitignore") || fileName.endsWith(".gitignore")) {
            return getModule("gitignore");
        }

        int dot = fileName.lastIndexOf('.');
        if (dot >= 0 && dot < fileName.length() - 1) {
            String ext = fileName.substring(dot + 1);
            return getModuleForExtension(ext);
        }
        return null;
    }

    /**
     * Returns the shared provider registry containing all registered feature providers.
     */
    @NonNull
    public LanguageServiceProviderRegistry getProviderRegistry() {
        return providerRegistry;
    }

    /**
     * Returns an unmodifiable collection of all currently registered language modules.
     */
    @NonNull
    public Collection<LanguageModule> getAllModules() {
        return Collections.unmodifiableCollection(modulesByLanguageId.values());
    }
}
