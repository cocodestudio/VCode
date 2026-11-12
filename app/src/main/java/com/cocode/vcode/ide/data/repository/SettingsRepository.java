package com.cocode.vcode.ide.data.repository;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.prefs.PreferenceKeys;
import com.cocode.vcode.ide.data.settings.SettingsJsonSerializer;
import com.cocode.vcode.ide.git.core.GitCredentialStore;
import com.cocode.vcode.ide.utils.ExecutorProvider;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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

    public interface OnSettingsChangedListener {
        void onSettingsChanged(@NonNull AppSettings settings);
    }

    private static final class SharedSettingsChannel {
        final Object lock = new Object();
        final List<OnSettingsChangedListener> listeners = new CopyOnWriteArrayList<>();
        final Context appContext;
        final SharedPreferences prefs;
        @Nullable
        final Handler debounceHandler;
        @Nullable
        AppSettings inMemorySnapshot;
        @Nullable
        AppSettings pendingDiskSnapshot;
        long latestRevision = 0L;
        long persistedRevision = 0L;
        final Runnable debouncedDiskWriteRunnable;

        SharedSettingsChannel(@NonNull Context appContext, @NonNull SharedPreferences prefs) {
            this.appContext = appContext;
            this.prefs = prefs;
            Handler handler = null;
            try {
                Looper mainLooper = Looper.getMainLooper();
                if (mainLooper != null) {
                    handler = new Handler(mainLooper);
                }
            } catch (Throwable ignored) {
            }
            this.debounceHandler = handler;
            this.debouncedDiskWriteRunnable = () -> {
                final AppSettings toWrite;
                final long targetRev;
                synchronized (lock) {
                    toWrite = pendingDiskSnapshot;
                    targetRev = latestRevision;
                    pendingDiskSnapshot = null;
                }
                if (toWrite != null) {
                    ExecutorProvider.getInstance().runOnIo(() -> persistAndFinalizeRevision(toWrite, targetRev));
                }
            };
        }

        void persistAndFinalizeRevision(@NonNull AppSettings snapshot, long revision) {
            try {
                writeSettingsSync(appContext, prefs, snapshot);
            } finally {
                synchronized (lock) {
                    if (revision > persistedRevision) {
                        persistedRevision = revision;
                    }
                    // Clear the transient in-memory override once disk catches up so subsequent
                    // external edits to settings.json are still observable on reload.
                    if (latestRevision == persistedRevision && pendingDiskSnapshot == null) {
                        inMemorySnapshot = null;
                    }
                }
            }
        }
    }

    private final SharedPreferences prefs;
    private final Context context;
    private final SharedSettingsChannel channel;

    public SettingsRepository(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        this.channel = getOrCreateChannel(this.context, this.prefs);
    }

    @NonNull
    private static SharedSettingsChannel getOrCreateChannel(@NonNull Context appContext, @NonNull SharedPreferences prefs) {
        synchronized (CHANNEL_MAP_LOCK) {
            SharedSettingsChannel existing = CHANNELS.get(appContext);
            if (existing == null) {
                existing = new SharedSettingsChannel(appContext, prefs);
                CHANNELS.put(appContext, existing);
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
     */
    public AppSettings loadMergedSettings(java.io.File projectDir) {
        AppSettings global = loadSettings();
        if (projectDir == null) return global;

        java.io.File metaFile = new java.io.File(new java.io.File(new java.io.File(projectDir, ProjectRepository.VCODE_DIR), ProjectRepository.META_DIR), ProjectRepository.PROJECT_FILE);
        if (!metaFile.exists()) return global;

        try {
            java.io.File settingsFile = new java.io.File(projectDir, "project_settings.json");
            java.io.File targetFile = settingsFile.exists() ? settingsFile : metaFile;

            if (targetFile.exists()) {
                JSONObject sObj = getJsonObject(targetFile, metaFile, settingsFile);

                if (sObj != null) {
                    if (sObj.has("tabSize")) global.tabSize = sObj.getInt("tabSize");
                    if (sObj.has("insertSpaces")) global.insertSpaces = sObj.getBoolean("insertSpaces");
                    if (sObj.has("autoIndent")) global.autoIndent = sObj.getBoolean("autoIndent");

                    if (sObj.has("jsonFormatOnSave"))
                        global.jsonFormatOnSave = sObj.getBoolean("jsonFormatOnSave");
                    if (sObj.has("autoCloseBrackets"))
                        global.autoCloseBrackets = sObj.getBoolean("autoCloseBrackets");
                    if (sObj.has("autoCloseHtmlTags"))
                        global.autoCloseHtmlTags = sObj.getBoolean("autoCloseHtmlTags");
                }
            }
        } catch (Exception ignored) {
        }
        return global;
    }

    @Nullable
    private JSONObject getJsonObject(File targetFile, File metaFile, File settingsFile) throws IOException, JSONException {
        StringBuilder sb = new StringBuilder();
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(targetFile), StandardCharsets.UTF_8))) {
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
     */
    public void saveSettings(AppSettings s) {
        if (s == null) return;
        if (!s.enableDiagnostics) {
            s.showSquigglyLines = false;
        }
        AppSettings snapshot = new AppSettings(s);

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
        if (Looper.myLooper() == Looper.getMainLooper()) {
            notifyTask.run();
        } else {
            ExecutorProvider.getInstance().runOnMain(notifyTask);
        }
    }

    private static void scheduleDebouncedDiskWrite(@NonNull SharedSettingsChannel channel) {
        Handler mainHandler = channel.debounceHandler;
        if (mainHandler != null) {
            mainHandler.removeCallbacks(channel.debouncedDiskWriteRunnable);
            mainHandler.postDelayed(channel.debouncedDiskWriteRunnable, DISK_WRITE_DEBOUNCE_MS);
        } else {
            // Fallback for headless environments lacking a main Looper.
            ExecutorProvider.getInstance().runOnIo(channel.debouncedDiskWriteRunnable);
        }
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
        Handler mainHandler = channel.debounceHandler;
        if (mainHandler != null) {
            mainHandler.removeCallbacks(channel.debouncedDiskWriteRunnable);
        }
        channel.debouncedDiskWriteRunnable.run();
    }

    /**
     * Synchronously flushes any pending debounced write on the calling thread. Intended for shutdown or unit tests.
     */
    @VisibleForTesting
    public void flushPendingSavesSync() {
        Handler mainHandler = channel.debounceHandler;
        if (mainHandler != null) {
            mainHandler.removeCallbacks(channel.debouncedDiskWriteRunnable);
        }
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
                                          @NonNull AppSettings s) {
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
        try {
            File extFile = SettingsJsonSerializer.getExternalSettingsFile(appContext);
            SettingsJsonSerializer.writeSettingsToFile(extFile, s);
        } catch (Exception ignored) {
        }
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
    public SettingsJsonSerializer.ValidationResult importSettingsFromUri(Uri uri) {
        AppSettings current = loadSettings();
        SettingsJsonSerializer.ValidationResult result =
                SettingsJsonSerializer.readAndValidateFromUri(context, uri, current);
        if (result.isValid && result.settings != null) {
            saveSettings(result.settings);
        }
        return result;
    }

    /**
     * Saves per-project settings overrides into the project's metadata configuration file.
     */
    public void saveProjectSettings(java.io.File projectDir, AppSettings s) {
        if (projectDir == null || s == null) return;
        java.io.File metaFile = new java.io.File(new java.io.File(new java.io.File(projectDir, ProjectRepository.VCODE_DIR), ProjectRepository.META_DIR), ProjectRepository.PROJECT_FILE);
        if (!metaFile.exists()) return;

        try {
            StringBuilder sb = new StringBuilder();
            try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(metaFile), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }
            org.json.JSONObject obj = new org.json.JSONObject(sb.toString());
            org.json.JSONObject sObj = new org.json.JSONObject();
            sObj.put("tabSize", s.tabSize);
            sObj.put("insertSpaces", s.insertSpaces);
            sObj.put("autoIndent", s.autoIndent);
            sObj.put("jsonFormatOnSave", s.jsonFormatOnSave);
            sObj.put("autoCloseBrackets", s.autoCloseBrackets);
            sObj.put("autoCloseHtmlTags", s.autoCloseHtmlTags);

            obj.put("settings", sObj);

            try (java.io.BufferedWriter writer = new java.io.BufferedWriter(new java.io.OutputStreamWriter(new java.io.FileOutputStream(metaFile), StandardCharsets.UTF_8))) {
                writer.write(obj.toString(2));
            }
        } catch (Exception ignored) {
        }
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