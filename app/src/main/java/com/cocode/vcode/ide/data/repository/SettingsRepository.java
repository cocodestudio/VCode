package com.cocode.vcode.ide.data.repository;

import android.content.Context;
import android.content.SharedPreferences;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.prefs.PreferenceKeys;
import com.cocode.vcode.ide.data.settings.SettingsJsonSerializer;
import com.cocode.vcode.ide.git.core.GitCredentialStore;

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
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Repository for managing global IDE settings (via {@link SharedPreferences}) and per-project settings overrides.
 *
 * <p>Propagates in-memory settings changes immediately to UI listeners on the main thread while
 * debouncing {@code settings.json} and preference disk writes on the I/O executor.
 */
public class SettingsRepository {

    public static final long DISK_WRITE_DEBOUNCE_MS = 400L;
    private static final String PREFS_NAME = "vcode_settings";
    private static final Object CHANNEL_MAP_LOCK = new Object();
    private static final Map<Context, SharedSettingsChannel> CHANNELS = new WeakHashMap<>();
    private static final Map<String, SharedSettingsChannel> HEADLESS_CHANNELS = new java.util.HashMap<>();

    public interface OnSettingsChangedListener {
        void onSettingsChanged(@NonNull AppSettings settings);
    }

    private static final class SharedSettingsChannel {
        private static final String DISK_WRITE_JOB_KEY = "settings-disk-write";

        final Object lock = new Object();
        final Object diskWriteLock = new Object();
        final List<OnSettingsChangedListener> listeners = new CopyOnWriteArrayList<>();
        @Nullable
        final Context appContext;
        @Nullable
        final SharedPreferences prefs;
        @Nullable
        final File headlessFilesDir;
        @Nullable
        final IdeScheduler fixedScheduler;
        final DebouncedJob<String> debouncedDiskWriter;
        @Nullable
        AppSettings inMemorySnapshot;
        @Nullable
        AppSettings pendingDiskSnapshot;
        long latestRevision = 0L;
        long persistedRevision = 0L;
        final Runnable debouncedDiskWriteRunnable;

        SharedSettingsChannel(@Nullable Context appContext,
                              @Nullable SharedPreferences prefs,
                              @Nullable File headlessFilesDir,
                              @Nullable IdeScheduler fixedScheduler) {
            this.appContext = appContext;
            this.prefs = prefs;
            this.headlessFilesDir = headlessFilesDir;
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

        void persistAndFinalizeRevision(@NonNull AppSettings snapshot, long revision) {
            synchronized (diskWriteLock) {
                if (revision <= persistedRevision) {
                    return;
                }
                try {
                    if (appContext != null && prefs != null) {
                        writeSettingsSync(appContext, prefs, snapshot);
                    } else if (headlessFilesDir != null) {
                        File target = SettingsJsonSerializer.getExternalSettingsFile(headlessFilesDir);
                        SettingsJsonSerializer.writeSettingsToFile(target, snapshot);
                    }
                    persistedRevision = revision;
                    synchronized (lock) {
                        // Clear the transient in-memory override once disk catches up so subsequent
                        // external edits to settings.json are still observable on reload.
                        if (latestRevision == persistedRevision && pendingDiskSnapshot == null) {
                            inMemorySnapshot = null;
                        }
                    }
                } catch (Throwable t) {
                    // Retain inMemorySnapshot and keep persistedRevision untouched on disk failure
                }
            }
        }
    }

    @Nullable
    private final SharedPreferences prefs;
    @Nullable
    private final Context context;
    @Nullable
    private final File headlessFilesDir;
    private final SharedSettingsChannel channel;

    public SettingsRepository(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.headlessFilesDir = null;
        this.channel = getOrCreateChannel(this.context, this.prefs);
    }

    /**
     * Pure-JVM / DI constructor persisting settings JSON directly inside {@link StoragePaths#filesDir()}.
     */
    public SettingsRepository(@NonNull StoragePaths storagePaths, @NonNull IdeScheduler scheduler) {
        this.context = null;
        this.prefs = null;
        this.headlessFilesDir = storagePaths.filesDir();
        this.channel = getOrCreateHeadlessChannel(this.headlessFilesDir, scheduler);
    }

    @NonNull
    private static SharedSettingsChannel getOrCreateChannel(@NonNull Context appContext,
                                                            @NonNull SharedPreferences prefs) {
        synchronized (CHANNEL_MAP_LOCK) {
            SharedSettingsChannel existing = CHANNELS.get(appContext);
            if (existing == null) {
                existing = new SharedSettingsChannel(appContext, prefs, null, null);
                CHANNELS.put(appContext, existing);
            }
            return existing;
        }
    }

    @NonNull
    private static SharedSettingsChannel getOrCreateHeadlessChannel(@NonNull File filesDir,
                                                                    @NonNull IdeScheduler scheduler) {
        String key = filesDir.getAbsolutePath();
        synchronized (CHANNEL_MAP_LOCK) {
            SharedSettingsChannel existing = HEADLESS_CHANNELS.get(key);
            if (existing == null) {
                existing = new SharedSettingsChannel(null, null, filesDir, scheduler);
                HEADLESS_CHANNELS.put(key, existing);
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

    /**
     * Loads the global application settings, preferring the latest unflushed in-memory snapshot
     * if a debounced write is still pending.
     */
    public AppSettings loadSettings() {
        synchronized (channel.lock) {
            if (channel.inMemorySnapshot != null) {
                return new AppSettings(channel.inMemorySnapshot);
            }
        }
        AppSettings s = new AppSettings();
        if (prefs == null || context == null) {
            if (headlessFilesDir != null) {
                File extFile = SettingsJsonSerializer.getExternalSettingsFile(headlessFilesDir);
                if (extFile.exists() && extFile.length() > 0) {
                    SettingsJsonSerializer.ValidationResult result =
                            SettingsJsonSerializer.readAndValidateFromFile(extFile, s);
                    if (result.isValid && result.settings != null) {
                        s = result.settings;
                    }
                }
            }
            return s;
        }

        // Editor layout preferences
        s.fontSize = prefs.getInt(PreferenceKeys.FONT_SIZE, s.fontSize);
        s.tabSize = prefs.getInt(PreferenceKeys.TAB_SIZE, s.tabSize);
        s.insertSpaces = prefs.getBoolean(PreferenceKeys.INSERT_SPACES, s.insertSpaces);
        s.showLineNumbers = prefs.getBoolean(PreferenceKeys.SHOW_LINE_NUMBERS, s.showLineNumbers);
        s.autoCloseBrackets = prefs.getBoolean(PreferenceKeys.AUTO_CLOSE_BRACKETS, s.autoCloseBrackets);
        s.autoCloseHtmlTags = prefs.getBoolean(PreferenceKeys.AUTO_CLOSE_HTML_TAGS, s.autoCloseHtmlTags);
        s.autoCloseQuotes = prefs.getBoolean(PreferenceKeys.AUTO_CLOSE_QUOTES, s.autoCloseQuotes);
        s.wordWrap = prefs.getBoolean(PreferenceKeys.WORD_WRAP, s.wordWrap);
        s.highlightCurrentLine = prefs.getBoolean(PreferenceKeys.HIGHLIGHT_CURRENT_LINE, s.highlightCurrentLine);
        s.autoIndent = prefs.getBoolean(PreferenceKeys.AUTO_INDENT, s.autoIndent);
        s.matchBrackets = prefs.getBoolean(PreferenceKeys.MATCH_BRACKETS, s.matchBrackets);
        s.rainbowBrackets = prefs.getBoolean(PreferenceKeys.RAINBOW_BRACKETS, s.rainbowBrackets);
        s.bracketHighlighting = prefs.getBoolean(PreferenceKeys.BRACKET_HIGHLIGHTING, prefs.getBoolean(PreferenceKeys.MATCH_BRACKETS, s.bracketHighlighting));
        s.matchBrackets = s.bracketHighlighting;
        s.enableDiagnostics = prefs.getBoolean(PreferenceKeys.ENABLE_DIAGNOSTICS, s.enableDiagnostics);
        s.showSquigglyLines = prefs.getBoolean(PreferenceKeys.SHOW_SQUIGGLY_LINES, s.showSquigglyLines);
        if (!s.enableDiagnostics) {
            s.showSquigglyLines = false;
        }
        s.deleteMatchingPairs = prefs.getBoolean(PreferenceKeys.DELETE_MATCHING_PAIRS, s.deleteMatchingPairs);
        s.forceLargeFileHighlighting = prefs.getBoolean(PreferenceKeys.FORCE_LARGE_FILE_HIGHLIGHTING, s.forceLargeFileHighlighting);
        s.showQuickSymbolBar = prefs.getBoolean(PreferenceKeys.SHOW_QUICK_SYMBOL_BAR, s.showQuickSymbolBar);
        String quickSymbolsJson = prefs.getString(PreferenceKeys.QUICK_SYMBOLS, null);
        if (quickSymbolsJson != null && !quickSymbolsJson.trim().isEmpty()) {
            try {
                org.json.JSONArray arr = new org.json.JSONArray(quickSymbolsJson);
                java.util.List<String> list = new java.util.ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    list.add(arr.optString(i));
                }
                s.quickSymbols = list;
            } catch (Exception ignored) {
            }
        }

        // Language syntax preferences
        s.jsonFormatOnSave = prefs.getBoolean(PreferenceKeys.JSON_FORMAT_ON_SAVE, s.jsonFormatOnSave);

        // Git author credentials
        GitCredentialStore credentialStore = new GitCredentialStore();
        s.gitAuthorName = credentialStore.getLocalAuthorName(context);
        s.gitAuthorEmail = credentialStore.getLocalAuthorEmail(context);

        if (s.gitAuthorName == null || s.gitAuthorName.isEmpty()) {
            s.gitAuthorName = prefs.getString(PreferenceKeys.GIT_AUTHOR_NAME, "");
        }
        if (s.gitAuthorEmail == null || s.gitAuthorEmail.isEmpty()) {
            s.gitAuthorEmail = prefs.getString(PreferenceKeys.GIT_AUTHOR_EMAIL, "");
        }

        s.gitDefaultBranch = prefs.getString(PreferenceKeys.GIT_DEFAULT_BRANCH, s.gitDefaultBranch);
        s.gitAutoFetch = prefs.getBoolean(PreferenceKeys.GIT_AUTO_FETCH, s.gitAutoFetch);
        s.gitConfirmPush = prefs.getBoolean(PreferenceKeys.GIT_CONFIRM_PUSH, s.gitConfirmPush);
        s.gitConfirmHardReset = prefs.getBoolean(PreferenceKeys.GIT_CONFIRM_HARD_RESET, s.gitConfirmHardReset);
        s.gitShowFileTreeStatus = prefs.getBoolean(PreferenceKeys.GIT_SHOW_FILE_STATUS, s.gitShowFileTreeStatus);
        s.gitDefaultRemote = prefs.getString(PreferenceKeys.GIT_DEFAULT_REMOTE, s.gitDefaultRemote);

        // Theme and appearance
        String themeStr = prefs.getString(PreferenceKeys.THEME, s.theme.name());
        try {
            s.theme = AppSettings.Theme.valueOf(themeStr);
        } catch (Exception e) {
            s.theme = AppSettings.Theme.SYSTEM;
        }

        // Preview options
        s.openPreviewInApp = prefs.getBoolean(PreferenceKeys.OPEN_PREVIEW_IN_APP, s.openPreviewInApp);
        s.autoRefreshPreview = prefs.getBoolean(PreferenceKeys.AUTO_REFRESH_PREVIEW, s.autoRefreshPreview);

        // Auto-save
        s.autoSave = prefs.getBoolean(PreferenceKeys.AUTO_SAVE, s.autoSave);
        s.autoSaveDelay = prefs.getInt(PreferenceKeys.AUTO_SAVE_INTERVAL, s.autoSaveDelay);

        // Confirmation dialogs
        s.confirmOnTabClose = prefs.getBoolean(PreferenceKeys.CONFIRM_ON_TAB_CLOSE, s.confirmOnTabClose);
        s.confirmOnProjectDelete = prefs.getBoolean(PreferenceKeys.CONFIRM_ON_PROJECT_DEL, s.confirmOnProjectDelete);

        // Sync with external settings.json if present, or seed it
        File extFile = SettingsJsonSerializer.getExternalSettingsFile(context);
        if (extFile.exists() && extFile.length() > 0) {
            SettingsJsonSerializer.ValidationResult result =
                    SettingsJsonSerializer.readAndValidateFromFile(extFile, s);
            if (result.isValid && result.settings != null) {
                s = result.settings;
            }
        } else {
            try {
                SettingsJsonSerializer.writeSettingsToFile(extFile, s);
            } catch (Exception ignored) {
            }
        }

        return s;
    }

    /**
     * Loads settings merged with project-specific settings if present.
     *
     * <p>Applies project-level JSON overrides as a read-only overlay without mutating
     * global user settings or polluting {@code channel.inMemorySnapshot}.
     */
    public AppSettings loadMergedSettings(@Nullable File projectDir) {
        AppSettings global = loadSettings();
        if (projectDir == null) return global;

        File settingsFile = new File(projectDir, "project_settings.json");
        File metaFile = new File(new File(new File(projectDir, ProjectRepository.VCODE_DIR), ProjectRepository.META_DIR), ProjectRepository.PROJECT_FILE);
        if (!settingsFile.exists() && !metaFile.exists()) return global;

        try {
            File targetFile = settingsFile.exists() ? settingsFile : metaFile;
            if (targetFile.exists()) {
                JSONObject sObj = getJsonObject(targetFile, metaFile, settingsFile);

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
        if (sObj.has("jsonFormatOnSave")) {
            target.jsonFormatOnSave = sObj.optBoolean("jsonFormatOnSave", target.jsonFormatOnSave);
            target.markProjectOverride("jsonFormatOnSave", target.jsonFormatOnSave);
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
    private JSONObject getJsonObject(File targetFile, File metaFile, File settingsFile) throws IOException, JSONException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(targetFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        JSONObject obj = new JSONObject(sb.toString());
        JSONObject sObj = null;

        if (targetFile == metaFile && obj.has("settings")) {
            sObj = obj.getJSONObject("settings");
        } else if (targetFile == settingsFile) {
            sObj = obj;
        }
        return sObj;
    }

    /**
     * Propagates updated settings immediately to UI listeners on the main thread while
     * debouncing SharedPreferences, Git author store, and {@code settings.json} persistence
     * by {@value #DISK_WRITE_DEBOUNCE_MS} ms on the I/O executor.
     *
     * <p>Reverts any project-level JSON overrides present on the incoming settings instance
     * back to the existing global configuration so project-local overrides never pollute
     * global preferences or {@link #loadSettings()}.
     */
    public void saveSettings(AppSettings s) {
        if (s == null) return;
        if (!s.enableDiagnostics) {
            s.showSquigglyLines = false;
        }
        AppSettings snapshot = new AppSettings(s);

        if (!snapshot.getProjectOverrideKeys().isEmpty()) {
            AppSettings globalBaseline = loadSettings();
            for (String key : new java.util.HashSet<>(snapshot.getProjectOverrideKeys())) {
                Object origVal = snapshot.getProjectOverrideValue(key);
                Object currentVal = getFieldValue(snapshot, key);
                if (origVal != null && currentVal != null && !origVal.equals(currentVal)) {
                    // User explicitly updated this field to a new value; preserve it as a global preference.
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
            channel.pendingDiskSnapshot = snapshot;
        }

        scheduleDebouncedDiskWrite(channel);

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

    @Nullable
    private static Object getFieldValue(@NonNull AppSettings s, @NonNull String key) {
        switch (key) {
            case "tabSize":
                return s.tabSize;
            case "insertSpaces":
                return s.insertSpaces;
            case "autoIndent":
                return s.autoIndent;
            case "jsonFormatOnSave":
                return s.jsonFormatOnSave;
            case "autoCloseBrackets":
                return s.autoCloseBrackets;
            case "autoCloseHtmlTags":
                return s.autoCloseHtmlTags;
            case "fontSize":
                return s.fontSize;
            case "wordWrap":
                return s.wordWrap;
            default:
                return null;
        }
    }

    private static void revertFieldToGlobal(@NonNull AppSettings target, @NonNull AppSettings global, @NonNull String key) {
        switch (key) {
            case "tabSize":
                target.tabSize = global.tabSize;
                break;
            case "insertSpaces":
                target.insertSpaces = global.insertSpaces;
                break;
            case "autoIndent":
                target.autoIndent = global.autoIndent;
                break;
            case "jsonFormatOnSave":
                target.jsonFormatOnSave = global.jsonFormatOnSave;
                break;
            case "autoCloseBrackets":
                target.autoCloseBrackets = global.autoCloseBrackets;
                break;
            case "autoCloseHtmlTags":
                target.autoCloseHtmlTags = global.autoCloseHtmlTags;
                break;
            case "fontSize":
                target.fontSize = global.fontSize;
                break;
            case "wordWrap":
                target.wordWrap = global.wordWrap;
                break;
            default:
                break;
        }
    }

    private static void scheduleDebouncedDiskWrite(@NonNull SharedSettingsChannel channel) {
        channel.debouncedDiskWriter.schedule(
                SharedSettingsChannel.DISK_WRITE_JOB_KEY,
                DISK_WRITE_DEBOUNCE_MS,
                channel.debouncedDiskWriteRunnable
        );
    }

    /**
     * Returns true if a debounced or in-flight disk persistence operation is still pending.
     */
    public boolean hasPendingDiskWrite() {
        synchronized (channel.lock) {
            return channel.pendingDiskSnapshot != null || channel.latestRevision > channel.persistedRevision;
        }
    }

    /**
     * Cancels any active 400ms debounce delay and dispatches the pending snapshot immediately to the I/O executor.
     */
    public void flushPendingSaves() {
        channel.debouncedDiskWriter.cancel(SharedSettingsChannel.DISK_WRITE_JOB_KEY);
        channel.debouncedDiskWriteRunnable.run();
    }

    /**
     * Synchronously flushes any pending debounced write on the calling thread. Intended for shutdown or unit tests.
     */
    @VisibleForTesting
    public void flushPendingSavesSync() {
        channel.debouncedDiskWriter.cancel(SharedSettingsChannel.DISK_WRITE_JOB_KEY);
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

    private static void writeSettingsSync(@NonNull Context appContext,
                                          @NonNull SharedPreferences prefs,
                                          @NonNull AppSettings s) throws IOException, JSONException {
        SharedPreferences.Editor ed = prefs.edit();

        ed.putInt(PreferenceKeys.FONT_SIZE, s.fontSize);
        ed.putInt(PreferenceKeys.TAB_SIZE, s.tabSize);
        ed.putBoolean(PreferenceKeys.INSERT_SPACES, s.insertSpaces);
        ed.putBoolean(PreferenceKeys.SHOW_LINE_NUMBERS, s.showLineNumbers);
        ed.putBoolean(PreferenceKeys.AUTO_CLOSE_BRACKETS, s.autoCloseBrackets);
        ed.putBoolean(PreferenceKeys.AUTO_CLOSE_HTML_TAGS, s.autoCloseHtmlTags);
        ed.putBoolean(PreferenceKeys.AUTO_CLOSE_QUOTES, s.autoCloseQuotes);
        ed.putBoolean(PreferenceKeys.WORD_WRAP, s.wordWrap);
        ed.putBoolean(PreferenceKeys.HIGHLIGHT_CURRENT_LINE, s.highlightCurrentLine);
        ed.putBoolean(PreferenceKeys.AUTO_INDENT, s.autoIndent);
        ed.putBoolean(PreferenceKeys.MATCH_BRACKETS, s.bracketHighlighting);
        ed.putBoolean(PreferenceKeys.RAINBOW_BRACKETS, s.rainbowBrackets);
        ed.putBoolean(PreferenceKeys.BRACKET_HIGHLIGHTING, s.bracketHighlighting);
        if (!s.enableDiagnostics) {
            s.showSquigglyLines = false;
        }
        ed.putBoolean(PreferenceKeys.ENABLE_DIAGNOSTICS, s.enableDiagnostics);
        ed.putBoolean(PreferenceKeys.SHOW_SQUIGGLY_LINES, s.showSquigglyLines);
        ed.putBoolean(PreferenceKeys.DELETE_MATCHING_PAIRS, s.deleteMatchingPairs);
        ed.putBoolean(PreferenceKeys.FORCE_LARGE_FILE_HIGHLIGHTING, s.forceLargeFileHighlighting);
        ed.putBoolean(PreferenceKeys.SHOW_QUICK_SYMBOL_BAR, s.showQuickSymbolBar);
        if (s.quickSymbols != null) {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String sym : s.quickSymbols) {
                arr.put(sym);
            }
            ed.putString(PreferenceKeys.QUICK_SYMBOLS, arr.toString());
        } else {
            ed.remove(PreferenceKeys.QUICK_SYMBOLS);
        }

        ed.putBoolean(PreferenceKeys.JSON_FORMAT_ON_SAVE, s.jsonFormatOnSave);

        ed.putString(PreferenceKeys.GIT_AUTHOR_NAME, s.gitAuthorName != null ? s.gitAuthorName : "");
        ed.putString(PreferenceKeys.GIT_AUTHOR_EMAIL, s.gitAuthorEmail != null ? s.gitAuthorEmail : "");
        ed.putString(PreferenceKeys.GIT_DEFAULT_BRANCH, s.gitDefaultBranch != null ? s.gitDefaultBranch : "main");
        ed.putBoolean(PreferenceKeys.GIT_AUTO_FETCH, s.gitAutoFetch);
        ed.putBoolean(PreferenceKeys.GIT_CONFIRM_PUSH, s.gitConfirmPush);
        ed.putBoolean(PreferenceKeys.GIT_CONFIRM_HARD_RESET, s.gitConfirmHardReset);
        ed.putBoolean(PreferenceKeys.GIT_SHOW_FILE_STATUS, s.gitShowFileTreeStatus);
        ed.putString(PreferenceKeys.GIT_DEFAULT_REMOTE, s.gitDefaultRemote != null ? s.gitDefaultRemote : "origin");

        ed.putString(PreferenceKeys.THEME, s.theme != null ? s.theme.name() : AppSettings.Theme.SYSTEM.name());

        ed.putBoolean(PreferenceKeys.OPEN_PREVIEW_IN_APP, s.openPreviewInApp);
        ed.putBoolean(PreferenceKeys.AUTO_REFRESH_PREVIEW, s.autoRefreshPreview);

        ed.putBoolean(PreferenceKeys.AUTO_SAVE, s.autoSave);
        ed.putInt(PreferenceKeys.AUTO_SAVE_INTERVAL, s.autoSaveDelay);

        ed.putBoolean(PreferenceKeys.CONFIRM_ON_TAB_CLOSE, s.confirmOnTabClose);
        ed.putBoolean(PreferenceKeys.CONFIRM_ON_PROJECT_DEL, s.confirmOnProjectDelete);

        ed.apply();

        // Update Git author credentials store
        GitCredentialStore credentialStore = new GitCredentialStore();
        credentialStore.saveLocalAuthor(
                appContext,
                s.gitAuthorName != null ? s.gitAuthorName : "",
                s.gitAuthorEmail != null ? s.gitAuthorEmail : ""
        );

        // Sync external settings.json file
        File extFile = SettingsJsonSerializer.getExternalSettingsFile(appContext);
        SettingsJsonSerializer.writeSettingsToFile(extFile, s);
    }

    /**
     * Exports settings to settings.json inside VCodeProjects directory.
     *
     * @param s The settings to export.
     * @return The target File where settings were exported.
     */
    public File exportSettingsToProjects(AppSettings s) throws IOException, JSONException {
        File target = SettingsJsonSerializer.getProjectsExportFile();
        SettingsJsonSerializer.writeSettingsToFile(target, s);
        return target;
    }

    /**
     * Imports settings from a content URI, validates its format, and persists if valid.
     *
     * @param uri The URI of the JSON file.
     * @return ValidationResult containing the imported settings or a human-friendly error message.
     */
    public SettingsJsonSerializer.ValidationResult importSettingsFromUri(@NonNull VfsUri uri) {
        AppSettings current = loadSettings();
        SettingsJsonSerializer.ValidationResult result =
                SettingsJsonSerializer.readAndValidateFromUri(context, uri, current);
        if (result.isValid && result.settings != null) {
            saveSettings(result.settings);
        }
        return result;
    }

    /**
     * Saves per-project settings overrides from a JSON object into the project configuration file.
     *
     * @param projectDir the root directory of the project
     * @param overrides  JSON object containing key-value settings overrides
     */
    public void saveProjectSettings(@NonNull File projectDir, @NonNull JSONObject overrides) {
        File settingsFile = new File(projectDir, "project_settings.json");
        File metaFile = new File(new File(new File(projectDir, ProjectRepository.VCODE_DIR), ProjectRepository.META_DIR), ProjectRepository.PROJECT_FILE);

        File targetFile = settingsFile.exists() ? settingsFile : (metaFile.exists() ? metaFile : settingsFile);
        try {
            JSONObject rootObj = new JSONObject();
            if (targetFile.exists()) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(targetFile), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line);
                    }
                }
                String content = sb.toString().trim();
                if (!content.isEmpty()) {
                    rootObj = new JSONObject(content);
                }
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
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }

            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(targetFile), StandardCharsets.UTF_8))) {
                writer.write(rootObj.toString(2));
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Saves per-project settings overrides from a key-value map into the project configuration file.
     *
     * @param projectDir the root directory of the project
     * @param overrides  map containing key-value settings overrides
     */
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

    /**
     * Saves per-project settings overrides into the project configuration file.
     */
    public void saveProjectSettings(File projectDir, AppSettings s) {
        if (projectDir == null || s == null) return;
        JSONObject overrides = new JSONObject();
        try {
            overrides.put("tabSize", s.tabSize);
            overrides.put("insertSpaces", s.insertSpaces);
            overrides.put("autoIndent", s.autoIndent);
            overrides.put("jsonFormatOnSave", s.jsonFormatOnSave);
            overrides.put("autoCloseBrackets", s.autoCloseBrackets);
            overrides.put("autoCloseHtmlTags", s.autoCloseHtmlTags);
        } catch (JSONException ignored) {
        }
        saveProjectSettings(projectDir, overrides);
    }

    /**
     * Caches the ID of the last active project.
     */
    public void saveLastProjectId(String projectId) {
        prefs.edit().putString(PreferenceKeys.LAST_PROJECT_ID, projectId != null ? projectId : "").apply();
    }

    /**
     * Returns the ID of the last active project.
     */
    public String loadLastProjectId() {
        return prefs.getString(PreferenceKeys.LAST_PROJECT_ID, "");
    }
}