package com.cocode.vcode.ide.data.settings;

import com.cocode.vcode.ide.core.events.ConfigurationEvent;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.formatting.ArrowParens;
import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting;
import com.cocode.vcode.ide.core.formatting.EndOfLine;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.HtmlWhitespaceSensitivity;
import com.cocode.vcode.ide.core.formatting.ProseWrap;
import com.cocode.vcode.ide.core.formatting.QuoteProps;
import com.cocode.vcode.ide.core.formatting.TrailingComma;
import com.cocode.vcode.ide.core.platform.SafContentPort;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.preferences.ConfigurationItem;
import com.cocode.vcode.ide.data.prefs.PreferenceKeys;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Unified pure-Java settings and dynamic configuration service combining global
 * {@link PreferenceStore} + {@code settings.json} persistence (with 400ms debounced
 * monotonic {@code diskWriteLock} commits), non-destructive per-project override isolation,
 * and extensible dynamic extension configuration keys.
 */
public class SettingsService {

    public static final long DISK_WRITE_DEBOUNCE_MS = 400L;
    private static final String VCODE_DIR = ".vcode";
    private static final String META_DIR = "meta";
    private static final String PROJECT_FILE = "project.json";

    public interface OnSettingsChangedListener {
        void onSettingsChanged(@NonNull AppSettings settings);
    }

    public interface OnConfigurationChangeListener {
        void onConfigurationChanged(@NonNull String key, @Nullable Object newValue);
    }

    public interface AuthorProfileStore {
        @Nullable String getAuthorName();
        @Nullable String getAuthorEmail();
        void saveAuthor(@NonNull String name, @NonNull String email);
    }

    private static final Map<String, SettingsChannel> CHANNELS = new HashMap<>();
    private static final Object CHANNEL_MAP_LOCK = new Object();

    private static final class SettingsChannel {
        private static final String DISK_WRITE_JOB_KEY = "settings-disk-write";

        final Object lock = new Object();
        final Object diskWriteLock = new Object();
        final List<OnSettingsChangedListener> listeners = new CopyOnWriteArrayList<>();
        @Nullable PreferenceStore preferenceStore;
        @Nullable volatile File externalSettingsFile;
        @Nullable volatile Supplier<File> externalSettingsFileSupplier;
        @Nullable AuthorProfileStore authorStore;
        @Nullable final IdeScheduler fixedScheduler;
        final DebouncedJob<String> debouncedDiskWriter;
        @Nullable volatile AppSettings inMemorySnapshot;
        @Nullable volatile AppSettings cachedSnapshot;
        @Nullable AppSettings pendingDiskSnapshot;
        long latestRevision = 0L;
        long persistedRevision = 0L;
        final Runnable debouncedDiskWriteRunnable;

        SettingsChannel(@Nullable PreferenceStore preferenceStore,
                        @Nullable File externalSettingsFile,
                        @Nullable Supplier<File> externalSettingsFileSupplier,
                        @Nullable AuthorProfileStore authorStore,
                        @Nullable IdeScheduler fixedScheduler) {
            this.preferenceStore = preferenceStore;
            this.externalSettingsFile = externalSettingsFile;
            this.externalSettingsFileSupplier = externalSettingsFileSupplier;
            this.authorStore = authorStore;
            this.fixedScheduler = fixedScheduler;
            this.debouncedDiskWriter = fixedScheduler != null
                    ? new DebouncedJob<>(fixedScheduler, IdeScheduler.Lane.UI)
                    : new DebouncedJob<>(IdeScheduler.Lane.UI);
            this.debouncedDiskWriteRunnable = () -> {
                final AppSettings toWrite;
                final long targetRev;
                synchronized (lock) {
                    toWrite = pendingDiskSnapshot;
                    targetRev = latestRevision;
                    pendingDiskSnapshot = null;
                }
                if (toWrite != null) {
                    activeScheduler().runOnIo(() -> persistAndFinalizeRevision(toWrite, targetRev));
                }
            };
        }

        @NonNull
        IdeScheduler activeScheduler() {
            return fixedScheduler != null ? fixedScheduler : IdeScheduler.getInstance();
        }

        @Nullable
        File resolveExternalSettingsFile() {
            File current = externalSettingsFile;
            if (current != null) {
                return current;
            }
            Supplier<File> supplier = externalSettingsFileSupplier;
            if (supplier == null) {
                return null;
            }
            synchronized (diskWriteLock) {
                if (externalSettingsFile == null) {
                    externalSettingsFile = supplier.get();
                }
                return externalSettingsFile;
            }
        }

        void persistAndFinalizeRevision(@NonNull AppSettings snapshot, long revision) {
            synchronized (diskWriteLock) {
                if (revision <= persistedRevision) {
                    return;
                }
                try {
                    writeSettingsSync(preferenceStore, resolveExternalSettingsFile(), authorStore, snapshot);
                    persistedRevision = revision;
                    synchronized (lock) {
                        if (latestRevision == persistedRevision && pendingDiskSnapshot == null) {
                            inMemorySnapshot = null;
                        }
                        cachedSnapshot = new AppSettings(snapshot);
                    }
                } catch (Throwable ignored) {
                    // Retain inMemorySnapshot and keep persistedRevision unchanged on I/O failure.
                }
            }
        }
    }

    private final String channelKey;
    private final SettingsChannel channel;

    // Dynamic extension configuration partition
    private final Map<String, ConfigurationItem> registeredItems = new ConcurrentHashMap<>();
    private final Map<String, Object> memoryStore = new ConcurrentHashMap<>();
    private final Map<String, List<OnConfigurationChangeListener>> configListeners = new ConcurrentHashMap<>();
    @Nullable
    private volatile PreferenceStore dynamicPrefs;

    public SettingsService(@NonNull String channelKey,
                           @Nullable PreferenceStore preferenceStore,
                           @Nullable File externalSettingsFile,
                           @Nullable AuthorProfileStore authorStore,
                           @Nullable IdeScheduler scheduler) {
        this.channelKey = channelKey;
        this.channel = getOrCreateChannel(channelKey, preferenceStore, externalSettingsFile, null, authorStore, scheduler);
        this.dynamicPrefs = preferenceStore;
    }

    private SettingsService(@NonNull String channelKey,
                            @Nullable PreferenceStore preferenceStore,
                            @Nullable Supplier<File> externalSettingsFileSupplier,
                            @Nullable AuthorProfileStore authorStore,
                            @Nullable IdeScheduler scheduler,
                            boolean lazyExternalFile) {
        this.channelKey = channelKey;
        this.channel = getOrCreateChannel(channelKey, preferenceStore, null, externalSettingsFileSupplier, authorStore, scheduler);
        this.dynamicPrefs = preferenceStore;
    }

    @NonNull
    public static SettingsService withLazyExternalFile(@NonNull String channelKey,
                                                       @Nullable PreferenceStore preferenceStore,
                                                       @Nullable Supplier<File> externalSettingsFileSupplier,
                                                       @Nullable AuthorProfileStore authorStore,
                                                       @Nullable IdeScheduler scheduler) {
        return new SettingsService(
                channelKey, preferenceStore, externalSettingsFileSupplier, authorStore, scheduler, true);
    }

    public SettingsService(@NonNull StoragePaths storagePaths, @NonNull IdeScheduler scheduler) {
        File filesDir = storagePaths.filesDir();
        this.channelKey = "headless:" + filesDir.getAbsolutePath();
        this.channel = getOrCreateChannel(
                this.channelKey,
                null,
                SettingsJsonSerializer.getExternalSettingsFile(filesDir),
                null,
                null,
                scheduler);
    }

    @NonNull
    public String getChannelKey() {
        return channelKey;
    }

    @NonNull
    private static SettingsChannel getOrCreateChannel(@NonNull String key,
                                                      @Nullable PreferenceStore preferenceStore,
                                                      @Nullable File externalSettingsFile,
                                                      @Nullable Supplier<File> externalSettingsFileSupplier,
                                                      @Nullable AuthorProfileStore authorStore,
                                                      @Nullable IdeScheduler scheduler) {
        synchronized (CHANNEL_MAP_LOCK) {
            SettingsChannel existing = CHANNELS.get(key);
            if (existing == null) {
                existing = new SettingsChannel(
                        preferenceStore, externalSettingsFile, externalSettingsFileSupplier, authorStore, scheduler);
                CHANNELS.put(key, existing);
            } else {
                if (existing.preferenceStore == null && preferenceStore != null) {
                    existing.preferenceStore = preferenceStore;
                }
                if (existing.externalSettingsFile == null && externalSettingsFile != null) {
                    existing.externalSettingsFile = externalSettingsFile;
                }
                if (existing.externalSettingsFileSupplier == null && externalSettingsFileSupplier != null) {
                    existing.externalSettingsFileSupplier = externalSettingsFileSupplier;
                }
                if (existing.authorStore == null && authorStore != null) {
                    existing.authorStore = authorStore;
                }
            }
            return existing;
        }
    }

    public void addListener(@NonNull OnSettingsChangedListener listener) {
        if (!channel.listeners.contains(listener)) {
            channel.listeners.add(listener);
        }
    }

    public void removeListener(@NonNull OnSettingsChangedListener listener) {
        channel.listeners.remove(listener);
    }

    @Nullable
    public AppSettings getCachedSettings() {
        AppSettings inMem = channel.inMemorySnapshot;
        if (inMem != null) {
            return new AppSettings(inMem);
        }
        AppSettings cached = channel.cachedSnapshot;
        return cached != null ? new AppSettings(cached) : null;
    }

    @NonNull
    public AppSettings.Theme loadThemeFast() {
        AppSettings inMem = channel.inMemorySnapshot;
        if (inMem != null) {
            return inMem.theme;
        }
        AppSettings cached = channel.cachedSnapshot;
        if (cached != null) {
            return cached.theme;
        }
        PreferenceStore prefs = channel.preferenceStore;
        if (prefs == null) {
            return AppSettings.Theme.SYSTEM;
        }
        String themeStr = prefs.getString(PreferenceKeys.THEME, AppSettings.Theme.SYSTEM.name());
        try {
            return AppSettings.Theme.valueOf(themeStr);
        } catch (Exception e) {
            return AppSettings.Theme.SYSTEM;
        }
    }

    @NonNull
    public AppSettings loadSettings() {
        synchronized (channel.lock) {
            if (channel.inMemorySnapshot != null) {
                return new AppSettings(channel.inMemorySnapshot);
            }
            if (channel.cachedSnapshot != null) {
                return new AppSettings(channel.cachedSnapshot);
            }
        }
        return refreshSettingsFromDisk();
    }

    @NonNull
    public AppSettings refreshSettingsFromDisk() {
        synchronized (channel.lock) {
            if (channel.inMemorySnapshot != null) {
                return new AppSettings(channel.inMemorySnapshot);
            }
        }
        AppSettings loaded = loadSettingsFromDisk();
        synchronized (channel.lock) {
            if (channel.inMemorySnapshot != null) {
                return new AppSettings(channel.inMemorySnapshot);
            }
            channel.cachedSnapshot = new AppSettings(loaded);
        }
        return loaded;
    }

    @NonNull
    private AppSettings loadSettingsFromDisk() {
        AppSettings s = new AppSettings();
        PreferenceStore prefs = channel.preferenceStore;
        File extFile = channel.resolveExternalSettingsFile();

        if (prefs == null) {
            if (extFile != null && extFile.exists() && extFile.length() > 0) {
                SettingsJsonSerializer.ValidationResult result =
                        SettingsJsonSerializer.readAndValidateFromFile(extFile, s);
                if (result.isValid && result.settings != null) {
                    s = result.settings;
                }
            }
            return s;
        }

        s.fontSize = prefs.getInt(PreferenceKeys.FONT_SIZE, s.fontSize);
        s.tabSize = prefs.getInt(PreferenceKeys.TAB_SIZE, s.tabSize);
        s.insertSpaces = prefs.getBoolean(PreferenceKeys.INSERT_SPACES, s.insertSpaces);
        s.showLineNumbers = prefs.getBoolean(PreferenceKeys.SHOW_LINE_NUMBERS, s.showLineNumbers);
        s.autoCloseBrackets = prefs.getBoolean(PreferenceKeys.AUTO_CLOSE_BRACKETS, s.autoCloseBrackets);
        s.autoCloseHtmlTags = prefs.getBoolean(PreferenceKeys.AUTO_CLOSE_HTML_TAGS, s.autoCloseHtmlTags);
        s.autoCloseQuotes = prefs.getBoolean(PreferenceKeys.AUTO_CLOSE_QUOTES, s.autoCloseQuotes);
        s.wordWrap = prefs.getBoolean(PreferenceKeys.WORD_WRAP, s.wordWrap);
        s.autoIndent = prefs.getBoolean(PreferenceKeys.AUTO_INDENT, s.autoIndent);
        s.rainbowBrackets = prefs.getBoolean(PreferenceKeys.RAINBOW_BRACKETS, s.rainbowBrackets);
        s.bracketHighlighting = prefs.getBoolean(PreferenceKeys.BRACKET_HIGHLIGHTING,
                prefs.getBoolean(PreferenceKeys.MATCH_BRACKETS, s.bracketHighlighting));
        s.enableDiagnostics = prefs.getBoolean(PreferenceKeys.ENABLE_DIAGNOSTICS, s.enableDiagnostics);
        s.showSquigglyLines = prefs.getBoolean(PreferenceKeys.SHOW_SQUIGGLY_LINES, s.showSquigglyLines);
        if (!s.enableDiagnostics) s.showSquigglyLines = false;
        s.deleteMatchingPairs = prefs.getBoolean(PreferenceKeys.DELETE_MATCHING_PAIRS, s.deleteMatchingPairs);
        s.acceptCompletionOnEnter = prefs.getBoolean(PreferenceKeys.ACCEPT_COMPLETION_ON_ENTER, s.acceptCompletionOnEnter);
        s.forceLargeFileHighlighting = prefs.getBoolean(PreferenceKeys.FORCE_LARGE_FILE_HIGHLIGHTING, s.forceLargeFileHighlighting);
        s.showQuickSymbolBar = prefs.getBoolean(PreferenceKeys.SHOW_QUICK_SYMBOL_BAR, s.showQuickSymbolBar);
        String quickSymbolsJson = prefs.getString(PreferenceKeys.QUICK_SYMBOLS, null);
        if (quickSymbolsJson != null && !quickSymbolsJson.trim().isEmpty()) {
            try {
                JSONArray arr = new JSONArray(quickSymbolsJson);
                List<String> list = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) list.add(arr.optString(i));
                s.quickSymbols = list;
            } catch (Exception ignored) {
            }
        }

        s.formatOnSave = prefs.getBoolean(PreferenceKeys.FORMAT_ON_SAVE, s.formatOnSave);
        s.formatPrintWidth = FormatterOptions.clampPrintWidth(
                prefs.getInt(PreferenceKeys.FORMAT_PRINT_WIDTH, s.formatPrintWidth));
        s.formatSemi = prefs.getBoolean(PreferenceKeys.FORMAT_SEMI, s.formatSemi);
        s.formatSingleQuote = prefs.getBoolean(PreferenceKeys.FORMAT_SINGLE_QUOTE, s.formatSingleQuote);
        QuoteProps qp = QuoteProps.fromConfigValue(prefs.getString(PreferenceKeys.FORMAT_QUOTE_PROPS, null));
        if (qp != null) s.formatQuoteProps = qp;
        s.formatJsxSingleQuote = prefs.getBoolean(PreferenceKeys.FORMAT_JSX_SINGLE_QUOTE, s.formatJsxSingleQuote);
        TrailingComma tc = TrailingComma.fromConfigValue(prefs.getString(PreferenceKeys.FORMAT_TRAILING_COMMA, null));
        if (tc != null) s.formatTrailingComma = tc;
        s.formatBracketSpacing = prefs.getBoolean(PreferenceKeys.FORMAT_BRACKET_SPACING, s.formatBracketSpacing);
        s.formatBracketSameLine = prefs.getBoolean(PreferenceKeys.FORMAT_BRACKET_SAME_LINE, s.formatBracketSameLine);
        ArrowParens ap = ArrowParens.fromConfigValue(prefs.getString(PreferenceKeys.FORMAT_ARROW_PARENS, null));
        if (ap != null) s.formatArrowParens = ap;
        s.formatRequirePragma = prefs.getBoolean(PreferenceKeys.FORMAT_REQUIRE_PRAGMA, s.formatRequirePragma);
        s.formatInsertPragma = prefs.getBoolean(PreferenceKeys.FORMAT_INSERT_PRAGMA, s.formatInsertPragma);
        ProseWrap pw = ProseWrap.fromConfigValue(prefs.getString(PreferenceKeys.FORMAT_PROSE_WRAP, null));
        if (pw != null) s.formatProseWrap = pw;
        HtmlWhitespaceSensitivity hws = HtmlWhitespaceSensitivity.fromConfigValue(
                prefs.getString(PreferenceKeys.FORMAT_HTML_WHITESPACE_SENSITIVITY, null));
        if (hws != null) s.formatHtmlWhitespaceSensitivity = hws;
        s.formatVueIndentScriptAndStyle = prefs.getBoolean(
                PreferenceKeys.FORMAT_VUE_INDENT_SCRIPT_AND_STYLE, s.formatVueIndentScriptAndStyle);
        EndOfLine eol = EndOfLine.fromConfigValue(prefs.getString(PreferenceKeys.FORMAT_END_OF_LINE, null));
        if (eol != null) s.formatEndOfLine = eol;
        EmbeddedLanguageFormatting elf = EmbeddedLanguageFormatting.fromConfigValue(
                prefs.getString(PreferenceKeys.FORMAT_EMBEDDED_LANGUAGE_FORMATTING, null));
        if (elf != null) s.formatEmbeddedLanguageFormatting = elf;
        s.formatSingleAttributePerLine = prefs.getBoolean(
                PreferenceKeys.FORMAT_SINGLE_ATTRIBUTE_PER_LINE, s.formatSingleAttributePerLine);

        String storeAuthorName = null;
        String storeAuthorEmail = null;
        if (channel.authorStore != null) {
            storeAuthorName = channel.authorStore.getAuthorName();
            storeAuthorEmail = channel.authorStore.getAuthorEmail();
            s.gitAuthorName = storeAuthorName;
            s.gitAuthorEmail = storeAuthorEmail;
        }
        if (s.gitAuthorName == null || s.gitAuthorName.isEmpty()) {
            s.gitAuthorName = prefs.getString(PreferenceKeys.GIT_AUTHOR_NAME, "");
        }
        if (s.gitAuthorEmail == null || s.gitAuthorEmail.isEmpty()) {
            s.gitAuthorEmail = prefs.getString(PreferenceKeys.GIT_AUTHOR_EMAIL, "");
        }

        s.gitDefaultBranch = prefs.getString(PreferenceKeys.GIT_DEFAULT_BRANCH, s.gitDefaultBranch);
        s.gitConfirmHardReset = prefs.getBoolean(PreferenceKeys.GIT_CONFIRM_HARD_RESET, s.gitConfirmHardReset);
        s.gitShowFileTreeStatus = prefs.getBoolean(PreferenceKeys.GIT_SHOW_FILE_STATUS, s.gitShowFileTreeStatus);

        String themeStr = prefs.getString(PreferenceKeys.THEME, s.theme.name());
        try {
            s.theme = AppSettings.Theme.valueOf(themeStr);
        } catch (Exception e) {
            s.theme = AppSettings.Theme.SYSTEM;
        }

        s.openPreviewInApp = prefs.getBoolean(PreferenceKeys.OPEN_PREVIEW_IN_APP, s.openPreviewInApp);
        s.autoSave = prefs.getBoolean(PreferenceKeys.AUTO_SAVE, s.autoSave);
        s.autoSaveDelay = Math.max(1, Math.min(30, prefs.getInt(PreferenceKeys.AUTO_SAVE_INTERVAL, s.autoSaveDelay)));
        s.confirmOnTabClose = prefs.getBoolean(PreferenceKeys.CONFIRM_ON_TAB_CLOSE, s.confirmOnTabClose);

        if (extFile != null) {
            if (extFile.exists() && extFile.length() > 0) {
                SettingsJsonSerializer.ValidationResult result =
                        SettingsJsonSerializer.readAndValidateFromFile(extFile, s);
                if (result.isValid && result.settings != null) {
                    s = result.settings;
                    // AuthorProfileStore is the source of truth when non-empty so direct Git commits/dialogs
                    // aren't overwritten by a stale settings.json snapshot.
                    if (storeAuthorName != null && !storeAuthorName.isEmpty()) {
                        s.gitAuthorName = storeAuthorName;
                    }
                    if (storeAuthorEmail != null && !storeAuthorEmail.isEmpty()) {
                        s.gitAuthorEmail = storeAuthorEmail;
                    }
                }
            } else {
                try {
                    SettingsJsonSerializer.writeSettingsToFile(extFile, s);
                } catch (Exception ignored) {
                }
            }
        }
        return s;
    }

    @NonNull
    public AppSettings loadMergedSettings(@Nullable File projectDir) {
        AppSettings global = loadSettings();
        if (projectDir == null) return global;

        File settingsFile = new File(projectDir, "project_settings.json");
        File metaFile = new File(new File(new File(projectDir, VCODE_DIR), META_DIR), PROJECT_FILE);
        if (!settingsFile.exists() && !metaFile.exists()) return global;

        try {
            File targetFile = settingsFile.exists() ? settingsFile : metaFile;
            if (targetFile.exists()) {
                JSONObject sObj = readProjectOverridesJson(targetFile, metaFile, settingsFile);
                if (sObj != null) {
                    AppSettings merged = new AppSettings(global);
                    applyProjectJsonOverrides(merged, sObj);
                    return merged;
                }
            }
        } catch (Exception ignored) {
        }
        return global;
    }

    public void saveSettings(@Nullable AppSettings s) {
        if (s == null) return;
        if (!s.enableDiagnostics) s.showSquigglyLines = false;
        AppSettings snapshot = new AppSettings(s);

        if (!snapshot.getProjectOverrideKeys().isEmpty()) {
            AppSettings globalBaseline = loadSettings();
            for (String key : new HashSet<>(snapshot.getProjectOverrideKeys())) {
                Object origVal = snapshot.getProjectOverrideValue(key);
                Object currentVal = getFieldValue(snapshot, key);
                if (origVal != null && currentVal != null && !origVal.equals(currentVal)) {
                    snapshot.removeProjectOverride(key);
                } else {
                    revertFieldToGlobal(snapshot, globalBaseline, key);
                }
            }
            snapshot.clearProjectOverrides();
        }

        synchronized (channel.lock) {
            channel.latestRevision++;
            channel.inMemorySnapshot = snapshot;
            channel.cachedSnapshot = snapshot;
            channel.pendingDiskSnapshot = snapshot;
        }

        channel.debouncedDiskWriter.schedule(
                SettingsChannel.DISK_WRITE_JOB_KEY,
                DISK_WRITE_DEBOUNCE_MS,
                channel.debouncedDiskWriteRunnable);

        Runnable notifyTask = () -> {
            for (OnSettingsChangedListener listener : channel.listeners) {
                listener.onSettingsChanged(new AppSettings(snapshot));
            }
        };
        IdeScheduler active = channel.activeScheduler();
        if (active.isMainThread()) {
            notifyTask.run();
        } else {
            active.runOnUi(notifyTask);
        }
    }

    public boolean hasPendingDiskWrite() {
        synchronized (channel.lock) {
            return channel.pendingDiskSnapshot != null || channel.latestRevision > channel.persistedRevision;
        }
    }

    public void flushPendingSaves() {
        channel.debouncedDiskWriter.cancel(SettingsChannel.DISK_WRITE_JOB_KEY);
        channel.debouncedDiskWriteRunnable.run();
    }

    @VisibleForTesting
    public void flushPendingSavesSync() {
        channel.debouncedDiskWriter.cancel(SettingsChannel.DISK_WRITE_JOB_KEY);
        final AppSettings toWrite;
        final long targetRev;
        synchronized (channel.lock) {
            toWrite = channel.pendingDiskSnapshot;
            targetRev = channel.latestRevision;
            channel.pendingDiskSnapshot = null;
        }
        if (toWrite != null) {
            channel.persistAndFinalizeRevision(toWrite, targetRev);
        }
    }

    public File exportSettingsToProjects(AppSettings s) throws IOException, JSONException {
        File target = SettingsJsonSerializer.getProjectsExportFile();
        SettingsJsonSerializer.writeSettingsToFile(target, s);
        return target;
    }

    @NonNull
    public SettingsJsonSerializer.ValidationResult importSettingsFromUri(@NonNull VfsUri uri) {
        AppSettings current = loadSettings();
        SettingsJsonSerializer.ValidationResult result =
                SettingsJsonSerializer.readAndValidateFromUri(uri, current);
        if (result.isValid && result.settings != null) {
            saveSettings(result.settings);
        }
        return result;
    }

    public void saveProjectSettings(@NonNull File projectDir, @NonNull JSONObject overrides) {
        File settingsFile = new File(projectDir, "project_settings.json");
        File metaFile = new File(new File(new File(projectDir, VCODE_DIR), META_DIR), PROJECT_FILE);
        File targetFile = settingsFile.exists() ? settingsFile : (metaFile.exists() ? metaFile : settingsFile);
        try {
            JSONObject rootObj = new JSONObject();
            if (targetFile.exists()) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(new FileInputStream(targetFile), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) sb.append(line);
                }
                String content = sb.toString().trim();
                if (!content.isEmpty()) rootObj = new JSONObject(content);
            }
            if (targetFile.equals(metaFile)) {
                JSONObject sObj = rootObj.optJSONObject("settings");
                if (sObj == null) {
                    sObj = new JSONObject();
                    rootObj.put("settings", sObj);
                }
                Iterator<String> keys = overrides.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    sObj.put(k, overrides.get(k));
                }
            } else {
                Iterator<String> keys = overrides.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    rootObj.put(k, overrides.get(k));
                }
            }
            File parent = targetFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(new FileOutputStream(targetFile), StandardCharsets.UTF_8))) {
                writer.write(rootObj.toString(2));
            }
        } catch (Exception ignored) {
        }
    }

    public void saveProjectSettings(@NonNull File projectDir, @NonNull Map<String, ?> overrides) {
        JSONObject obj = new JSONObject();
        try {
            for (Map.Entry<String, ?> entry : overrides.entrySet()) {
                obj.put(entry.getKey(), entry.getValue());
            }
        } catch (JSONException ignored) {
        }
        saveProjectSettings(projectDir, obj);
    }

    public void saveProjectSettings(@Nullable File projectDir, @Nullable AppSettings s) {
        if (projectDir == null || s == null) return;
        JSONObject overrides = new JSONObject();
        try {
            overrides.put("tabSize", s.tabSize);
            overrides.put("insertSpaces", s.insertSpaces);
            overrides.put("autoIndent", s.autoIndent);
            overrides.put("formatOnSave", s.formatOnSave);
            overrides.put("autoCloseBrackets", s.autoCloseBrackets);
            overrides.put("autoCloseHtmlTags", s.autoCloseHtmlTags);
            overrides.put("fontSize", s.fontSize);
            overrides.put("wordWrap", s.wordWrap);
        } catch (JSONException ignored) {
        }
        saveProjectSettings(projectDir, overrides);
    }

    public void saveLastProjectId(@Nullable String projectId) {
        PreferenceStore prefs = channel.preferenceStore;
        if (prefs != null) {
            prefs.edit().putString(PreferenceKeys.LAST_PROJECT_ID, projectId != null ? projectId : "").apply();
        }
    }

    @NonNull
    public String loadLastProjectId() {
        PreferenceStore prefs = channel.preferenceStore;
        if (prefs == null) return "";
        String val = prefs.getString(PreferenceKeys.LAST_PROJECT_ID, "");
        return val != null ? val : "";
    }

    // --- Dynamic Configuration Key API (unified from ConfigurationRegistry) ---

    public synchronized void setDynamicPreferenceStore(@Nullable PreferenceStore store) {
        this.dynamicPrefs = store;
    }

    public <T> void registerKey(@NonNull String key,
                                @NonNull Class<T> type,
                                @Nullable T defaultValue,
                                @NonNull String title,
                                @NonNull String description,
                                @NonNull String category) {
        ConfigurationItem item = new ConfigurationItem(key, type, defaultValue, title, description, category);
        registeredItems.put(key, item);
        if (defaultValue != null && !memoryStore.containsKey(key)) {
            memoryStore.put(key, defaultValue);
        }
    }

    public <T> void registerKey(@NonNull String key,
                                @NonNull Class<T> type,
                                @Nullable T defaultValue,
                                @NonNull String title,
                                @NonNull String description) {
        registerKey(key, type, defaultValue, title, description, "general");
    }

    public synchronized void unregisterKey(@NonNull String key) {
        registeredItems.remove(key);
        memoryStore.remove(key);
    }

    public boolean hasKey(@NonNull String key) {
        return registeredItems.containsKey(key);
    }

    @Nullable
    public ConfigurationItem getItem(@NonNull String key) {
        return registeredItems.get(key);
    }

    @NonNull
    public Collection<ConfigurationItem> getRegisteredItems() {
        return Collections.unmodifiableCollection(registeredItems.values());
    }

    @NonNull
    public List<ConfigurationItem> getAllItems() {
        return new ArrayList<>(registeredItems.values());
    }

    @NonNull
    public List<ConfigurationItem> getItemsByCategory(@NonNull String category) {
        List<ConfigurationItem> list = new ArrayList<>();
        for (ConfigurationItem item : registeredItems.values()) {
            if (category.equalsIgnoreCase(item.getCategory())) list.add(item);
        }
        return list;
    }

    @Nullable
    public String getString(@NonNull String key, @Nullable String fallback) {
        PreferenceStore prefs = dynamicPrefs;
        if (prefs != null && prefs.contains(key)) return prefs.getString(key, fallback);
        Object mem = memoryStore.get(key);
        if (mem != null) return String.valueOf(mem);
        ConfigurationItem item = registeredItems.get(key);
        if (item != null && item.getDefaultValue() != null) return String.valueOf(item.getDefaultValue());
        return fallback;
    }

    public boolean getBoolean(@NonNull String key, boolean fallback) {
        PreferenceStore prefs = dynamicPrefs;
        if (prefs != null && prefs.contains(key)) return prefs.getBoolean(key, fallback);
        Object mem = memoryStore.get(key);
        if (mem instanceof Boolean) return (Boolean) mem;
        ConfigurationItem item = registeredItems.get(key);
        if (item != null && item.getDefaultValue() instanceof Boolean) return (Boolean) item.getDefaultValue();
        return fallback;
    }

    public int getInt(@NonNull String key, int fallback) {
        PreferenceStore prefs = dynamicPrefs;
        if (prefs != null && prefs.contains(key)) return prefs.getInt(key, fallback);
        Object mem = memoryStore.get(key);
        if (mem instanceof Number) return ((Number) mem).intValue();
        ConfigurationItem item = registeredItems.get(key);
        if (item != null && item.getDefaultValue() instanceof Number) {
            return ((Number) item.getDefaultValue()).intValue();
        }
        return fallback;
    }

    @Nullable
    public Object get(@NonNull String key) {
        ConfigurationItem item = registeredItems.get(key);
        Object fallback = item != null ? item.getDefaultValue() : null;
        PreferenceStore prefs = dynamicPrefs;
        if (prefs != null && prefs.contains(key)) {
            if (item != null) {
                if (item.getType() == Boolean.class) {
                    return prefs.getBoolean(key, fallback instanceof Boolean ? (Boolean) fallback : false);
                } else if (item.getType() == Integer.class) {
                    return prefs.getInt(key, fallback instanceof Integer ? (Integer) fallback : 0);
                } else if (item.getType() == Long.class) {
                    return prefs.getLong(key, fallback instanceof Long ? (Long) fallback : 0L);
                } else if (item.getType() == Float.class) {
                    return prefs.getFloat(key, fallback instanceof Float ? (Float) fallback : 0f);
                } else {
                    return prefs.getString(key, fallback != null ? String.valueOf(fallback) : null);
                }
            }
            return prefs.getAll().get(key);
        }
        if (memoryStore.containsKey(key)) return memoryStore.get(key);
        return fallback;
    }

    public synchronized void set(@NonNull String key, @Nullable Object value) {
        Object oldValue = get(key);
        if (value != null) memoryStore.put(key, value);
        else memoryStore.remove(key);

        PreferenceStore prefs = dynamicPrefs;
        if (prefs != null) {
            PreferenceStore.Editor editor = prefs.edit();
            if (value == null) editor.remove(key);
            else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
            else if (value instanceof Integer) editor.putInt(key, (Integer) value);
            else if (value instanceof Long) editor.putLong(key, (Long) value);
            else if (value instanceof Float) editor.putFloat(key, (Float) value);
            else editor.putString(key, String.valueOf(value));
            editor.apply();
        }
        notifyConfigurationChanged(key, value, oldValue);
    }

    public void addChangeListener(@NonNull String key, @NonNull OnConfigurationChangeListener listener) {
        configListeners.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    public void removeChangeListener(@NonNull String key, @NonNull OnConfigurationChangeListener listener) {
        List<OnConfigurationChangeListener> list = configListeners.get(key);
        if (list != null) list.remove(listener);
    }

    public synchronized void clearDynamicKeys() {
        registeredItems.clear();
        memoryStore.clear();
        configListeners.clear();
    }

    private void notifyConfigurationChanged(String key, Object newValue, Object oldValue) {
        List<OnConfigurationChangeListener> list = configListeners.get(key);
        if (list != null) {
            for (OnConfigurationChangeListener listener : list) {
                try {
                    listener.onConfigurationChanged(key, newValue);
                } catch (Exception ignored) {
                }
            }
        }
        IdeEventBus.getInstance().publish(new ConfigurationEvent(key, newValue, oldValue));
    }

    private static void writeSettingsSync(@Nullable PreferenceStore prefs,
                                          @Nullable File extFile,
                                          @Nullable AuthorProfileStore authorStore,
                                          @NonNull AppSettings s) throws IOException, JSONException {
        if (prefs != null) {
            PreferenceStore.Editor ed = prefs.edit();
            ed.putInt(PreferenceKeys.FONT_SIZE, s.fontSize);
            ed.putInt(PreferenceKeys.TAB_SIZE, s.tabSize);
            ed.putBoolean(PreferenceKeys.INSERT_SPACES, s.insertSpaces);
            ed.putBoolean(PreferenceKeys.SHOW_LINE_NUMBERS, s.showLineNumbers);
            ed.putBoolean(PreferenceKeys.AUTO_CLOSE_BRACKETS, s.autoCloseBrackets);
            ed.putBoolean(PreferenceKeys.AUTO_CLOSE_HTML_TAGS, s.autoCloseHtmlTags);
            ed.putBoolean(PreferenceKeys.AUTO_CLOSE_QUOTES, s.autoCloseQuotes);
            ed.putBoolean(PreferenceKeys.WORD_WRAP, s.wordWrap);
            ed.putBoolean(PreferenceKeys.AUTO_INDENT, s.autoIndent);
            ed.putBoolean(PreferenceKeys.RAINBOW_BRACKETS, s.rainbowBrackets);
            ed.putBoolean(PreferenceKeys.BRACKET_HIGHLIGHTING, s.bracketHighlighting);
            if (!s.enableDiagnostics) s.showSquigglyLines = false;
            ed.putBoolean(PreferenceKeys.ENABLE_DIAGNOSTICS, s.enableDiagnostics);
            ed.putBoolean(PreferenceKeys.SHOW_SQUIGGLY_LINES, s.showSquigglyLines);
            ed.putBoolean(PreferenceKeys.DELETE_MATCHING_PAIRS, s.deleteMatchingPairs);
            ed.putBoolean(PreferenceKeys.ACCEPT_COMPLETION_ON_ENTER, s.acceptCompletionOnEnter);
            ed.putBoolean(PreferenceKeys.FORCE_LARGE_FILE_HIGHLIGHTING, s.forceLargeFileHighlighting);
            ed.putBoolean(PreferenceKeys.SHOW_QUICK_SYMBOL_BAR, s.showQuickSymbolBar);
            if (s.quickSymbols != null) {
                JSONArray arr = new JSONArray();
                for (String sym : s.quickSymbols) arr.put(sym);
                ed.putString(PreferenceKeys.QUICK_SYMBOLS, arr.toString());
            } else {
                ed.remove(PreferenceKeys.QUICK_SYMBOLS);
            }
            ed.putBoolean(PreferenceKeys.FORMAT_ON_SAVE, s.formatOnSave);
            ed.putInt(PreferenceKeys.FORMAT_PRINT_WIDTH, FormatterOptions.clampPrintWidth(s.formatPrintWidth));
            ed.putBoolean(PreferenceKeys.FORMAT_SEMI, s.formatSemi);
            ed.putBoolean(PreferenceKeys.FORMAT_SINGLE_QUOTE, s.formatSingleQuote);
            ed.putString(PreferenceKeys.FORMAT_QUOTE_PROPS, s.formatQuoteProps.name());
            ed.putBoolean(PreferenceKeys.FORMAT_JSX_SINGLE_QUOTE, s.formatJsxSingleQuote);
            ed.putString(PreferenceKeys.FORMAT_TRAILING_COMMA, s.formatTrailingComma.name());
            ed.putBoolean(PreferenceKeys.FORMAT_BRACKET_SPACING, s.formatBracketSpacing);
            ed.putBoolean(PreferenceKeys.FORMAT_BRACKET_SAME_LINE, s.formatBracketSameLine);
            ed.putString(PreferenceKeys.FORMAT_ARROW_PARENS, s.formatArrowParens.name());
            ed.putBoolean(PreferenceKeys.FORMAT_REQUIRE_PRAGMA, s.formatRequirePragma);
            ed.putBoolean(PreferenceKeys.FORMAT_INSERT_PRAGMA, s.formatInsertPragma);
            ed.putString(PreferenceKeys.FORMAT_PROSE_WRAP, s.formatProseWrap.name());
            ed.putString(PreferenceKeys.FORMAT_HTML_WHITESPACE_SENSITIVITY, s.formatHtmlWhitespaceSensitivity.name());
            ed.putBoolean(PreferenceKeys.FORMAT_VUE_INDENT_SCRIPT_AND_STYLE, s.formatVueIndentScriptAndStyle);
            ed.putString(PreferenceKeys.FORMAT_END_OF_LINE, s.formatEndOfLine.name());
            ed.putString(PreferenceKeys.FORMAT_EMBEDDED_LANGUAGE_FORMATTING, s.formatEmbeddedLanguageFormatting.name());
            ed.putBoolean(PreferenceKeys.FORMAT_SINGLE_ATTRIBUTE_PER_LINE, s.formatSingleAttributePerLine);
            ed.putString(PreferenceKeys.GIT_DEFAULT_BRANCH, s.gitDefaultBranch != null ? s.gitDefaultBranch : "main");
            ed.putBoolean(PreferenceKeys.GIT_CONFIRM_HARD_RESET, s.gitConfirmHardReset);
            ed.putBoolean(PreferenceKeys.GIT_SHOW_FILE_STATUS, s.gitShowFileTreeStatus);
            ed.putString(PreferenceKeys.THEME, s.theme != null ? s.theme.name() : AppSettings.Theme.SYSTEM.name());
            ed.putBoolean(PreferenceKeys.OPEN_PREVIEW_IN_APP, s.openPreviewInApp);
            ed.putBoolean(PreferenceKeys.AUTO_SAVE, s.autoSave);
            ed.putInt(PreferenceKeys.AUTO_SAVE_INTERVAL, Math.max(1, Math.min(30, s.autoSaveDelay)));
            ed.putBoolean(PreferenceKeys.CONFIRM_ON_TAB_CLOSE, s.confirmOnTabClose);
            ed.apply();
        }
        if (authorStore != null) {
            authorStore.saveAuthor(
                    s.gitAuthorName != null ? s.gitAuthorName : "",
                    s.gitAuthorEmail != null ? s.gitAuthorEmail : "");
        }
        if (extFile != null) {
            SettingsJsonSerializer.writeSettingsToFile(extFile, s);
        }
    }

    @Nullable
    private static JSONObject readProjectOverridesJson(File targetFile, File metaFile, File settingsFile)
            throws IOException, JSONException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(targetFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
        }
        JSONObject obj = new JSONObject(sb.toString());
        if (targetFile.equals(metaFile) && obj.has("settings")) return obj.getJSONObject("settings");
        if (targetFile.equals(settingsFile)) return obj;
        return null;
    }

    private static void applyProjectJsonOverrides(@NonNull AppSettings target, @NonNull JSONObject sObj) {
        if (sObj.has("tabSize")) {
            target.tabSize = sObj.optInt("tabSize", target.tabSize);
            target.markProjectOverride("tabSize", target.tabSize);
        }
        if (sObj.has("insertSpaces")) {
            target.insertSpaces = sObj.optBoolean("insertSpaces", target.insertSpaces);
            target.markProjectOverride("insertSpaces", target.insertSpaces);
        }
        if (sObj.has("autoIndent")) {
            target.autoIndent = sObj.optBoolean("autoIndent", target.autoIndent);
            target.markProjectOverride("autoIndent", target.autoIndent);
        }
        if (sObj.has("formatOnSave")) {
            target.formatOnSave = sObj.optBoolean("formatOnSave", target.formatOnSave);
            target.markProjectOverride("formatOnSave", target.formatOnSave);
        }
        if (sObj.has("autoCloseBrackets")) {
            target.autoCloseBrackets = sObj.optBoolean("autoCloseBrackets", target.autoCloseBrackets);
            target.markProjectOverride("autoCloseBrackets", target.autoCloseBrackets);
        }
        if (sObj.has("autoCloseHtmlTags")) {
            target.autoCloseHtmlTags = sObj.optBoolean("autoCloseHtmlTags", target.autoCloseHtmlTags);
            target.markProjectOverride("autoCloseHtmlTags", target.autoCloseHtmlTags);
        }
        if (sObj.has("fontSize")) {
            target.fontSize = sObj.optInt("fontSize", target.fontSize);
            target.markProjectOverride("fontSize", target.fontSize);
        }
        if (sObj.has("wordWrap")) {
            target.wordWrap = sObj.optBoolean("wordWrap", target.wordWrap);
            target.markProjectOverride("wordWrap", target.wordWrap);
        }
    }

    @Nullable
    private static Object getFieldValue(@NonNull AppSettings s, @NonNull String key) {
        switch (key) {
            case "tabSize": return s.tabSize;
            case "insertSpaces": return s.insertSpaces;
            case "autoIndent": return s.autoIndent;
            case "formatOnSave": return s.formatOnSave;
            case "autoCloseBrackets": return s.autoCloseBrackets;
            case "autoCloseHtmlTags": return s.autoCloseHtmlTags;
            case "fontSize": return s.fontSize;
            case "wordWrap": return s.wordWrap;
            default: return null;
        }
    }

    private static void revertFieldToGlobal(@NonNull AppSettings target, @NonNull AppSettings global, @NonNull String key) {
        switch (key) {
            case "tabSize": target.tabSize = global.tabSize; break;
            case "insertSpaces": target.insertSpaces = global.insertSpaces; break;
            case "autoIndent": target.autoIndent = global.autoIndent; break;
            case "formatOnSave": target.formatOnSave = global.formatOnSave; break;
            case "autoCloseBrackets": target.autoCloseBrackets = global.autoCloseBrackets; break;
            case "autoCloseHtmlTags": target.autoCloseHtmlTags = global.autoCloseHtmlTags; break;
            case "fontSize": target.fontSize = global.fontSize; break;
            case "wordWrap": target.wordWrap = global.wordWrap; break;
            default: break;
        }
    }
}
