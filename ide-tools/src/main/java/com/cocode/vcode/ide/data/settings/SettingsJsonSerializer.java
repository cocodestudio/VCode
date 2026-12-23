package com.cocode.vcode.ide.data.settings;

import com.cocode.vcode.ide.core.formatting.ArrowParens;
import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting;
import com.cocode.vcode.ide.core.formatting.EndOfLine;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.HtmlWhitespaceSensitivity;
import com.cocode.vcode.ide.core.formatting.ProseWrap;
import com.cocode.vcode.ide.core.formatting.QuoteProps;
import com.cocode.vcode.ide.core.formatting.TrailingComma;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.SafContentPort;
import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.data.model.AppSettings;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/**
 * Manages serialization, deserialization, and schema validation
 * for settings.json.
 * <p>
 * Supports both hierarchical JSON objects and flat dot-notation keys.
 */
public final class SettingsJsonSerializer {

    public static final String SETTINGS_FILE_NAME = "settings.json";

    private SettingsJsonSerializer() {
    }

    /**
     * Serializes only the active, configurable application settings into a structured JSONObject.
     */
    @NonNull
    public static JSONObject serialize(@NonNull AppSettings s) throws JSONException {
        JSONObject root = new JSONObject();

        // Editor settings
        JSONObject editor = new JSONObject();
        editor.put("fontSize", s.fontSize);
        editor.put("tabSize", s.tabSize);
        editor.put("insertSpaces", s.insertSpaces);
        editor.put("showLineNumbers", s.showLineNumbers);
        editor.put("autoCloseBrackets", s.autoCloseBrackets);
        editor.put("autoCloseQuotes", s.autoCloseQuotes);
        editor.put("autoCloseHtmlTags", s.autoCloseHtmlTags);
        editor.put("wordWrap", s.wordWrap);
        editor.put("autoIndent", s.autoIndent);
        editor.put("rainbowBrackets", s.rainbowBrackets);
        editor.put("bracketHighlighting", s.bracketHighlighting);
        editor.put("enableDiagnostics", s.enableDiagnostics);
        editor.put("showSquigglyLines", s.showSquigglyLines);
        editor.put("deleteMatchingPairs", s.deleteMatchingPairs);
        editor.put("acceptCompletionOnEnter", s.acceptCompletionOnEnter);
        editor.put("forceLargeFileHighlighting", s.forceLargeFileHighlighting);
        editor.put("showQuickSymbolBar", s.showQuickSymbolBar);
        if (s.quickSymbols != null) {
            org.json.JSONArray symArray = new org.json.JSONArray();
            for (String sym : s.quickSymbols) {
                symArray.put(sym);
            }
            editor.put("quickSymbols", symArray);
        }
        root.put("editor", editor);

        // Appearance settings
        JSONObject appearance = new JSONObject();
        appearance.put("theme", s.theme != null ? s.theme.name() : AppSettings.Theme.SYSTEM.name());
        root.put("appearance", appearance);

        // Git settings
        JSONObject git = new JSONObject();
        git.put("defaultBranch", s.gitDefaultBranch != null ? s.gitDefaultBranch : "main");
        git.put("confirmHardReset", s.gitConfirmHardReset);
        git.put("showFileTreeStatus", s.gitShowFileTreeStatus);
        git.put("authorName", s.gitAuthorName != null ? s.gitAuthorName : "");
        git.put("authorEmail", s.gitAuthorEmail != null ? s.gitAuthorEmail : "");
        root.put("git", git);

        // General settings
        JSONObject general = new JSONObject();
        general.put("openPreviewInApp", s.openPreviewInApp);
        general.put("autoSave", s.autoSave);
        general.put("autoSaveDelay", clampAutoSaveDelay(s.autoSaveDelay));
        general.put("confirmOnTabClose", s.confirmOnTabClose);
        root.put("general", general);

        // Formatter settings
        JSONObject formatter = new JSONObject();
        formatter.put("formatOnSave", s.formatOnSave);
        formatter.put("printWidth", s.formatPrintWidth);
        formatter.put("semi", s.formatSemi);
        formatter.put("singleQuote", s.formatSingleQuote);
        formatter.put("quoteProps", s.formatQuoteProps.name());
        formatter.put("jsxSingleQuote", s.formatJsxSingleQuote);
        formatter.put("trailingComma", s.formatTrailingComma.name());
        formatter.put("bracketSpacing", s.formatBracketSpacing);
        formatter.put("bracketSameLine", s.formatBracketSameLine);
        formatter.put("arrowParens", s.formatArrowParens.name());
        formatter.put("requirePragma", s.formatRequirePragma);
        formatter.put("insertPragma", s.formatInsertPragma);
        formatter.put("proseWrap", s.formatProseWrap.name());
        formatter.put("htmlWhitespaceSensitivity", s.formatHtmlWhitespaceSensitivity.name());
        formatter.put("vueIndentScriptAndStyle", s.formatVueIndentScriptAndStyle);
        formatter.put("endOfLine", s.formatEndOfLine.name());
        formatter.put("embeddedLanguageFormatting", s.formatEmbeddedLanguageFormatting.name());
        formatter.put("singleAttributePerLine", s.formatSingleAttributePerLine);
        root.put("formatter", formatter);

        return root;
    }

    /**
     * Deserializes a JSONObject into an AppSettings instance, preserving existing values
     * for any settings omitted in the JSON.
     */
    @NonNull
    public static AppSettings deserialize(@NonNull JSONObject root, @Nullable AppSettings current) {
        AppSettings s = current != null ? current : new AppSettings();

        // 1. Hierarchical: Editor
        if (root.has("editor")) {
            JSONObject ed = root.optJSONObject("editor");
            if (ed != null) {
                if (ed.has("fontSize")) s.fontSize = ed.optInt("fontSize", s.fontSize);
                if (ed.has("tabSize")) s.tabSize = ed.optInt("tabSize", s.tabSize);
                if (ed.has("insertSpaces")) s.insertSpaces = ed.optBoolean("insertSpaces", s.insertSpaces);
                if (ed.has("showLineNumbers"))
                    s.showLineNumbers = ed.optBoolean("showLineNumbers", s.showLineNumbers);
                if (ed.has("autoCloseBrackets"))
                    s.autoCloseBrackets = ed.optBoolean("autoCloseBrackets", s.autoCloseBrackets);
                if (ed.has("autoCloseQuotes"))
                    s.autoCloseQuotes = ed.optBoolean("autoCloseQuotes", s.autoCloseQuotes);
                if (ed.has("autoCloseHtmlTags"))
                    s.autoCloseHtmlTags = ed.optBoolean("autoCloseHtmlTags", s.autoCloseHtmlTags);
                if (ed.has("wordWrap")) s.wordWrap = ed.optBoolean("wordWrap", s.wordWrap);
                if (ed.has("autoIndent")) s.autoIndent = ed.optBoolean("autoIndent", s.autoIndent);
                if (ed.has("rainbowBrackets"))
                    s.rainbowBrackets = ed.optBoolean("rainbowBrackets", s.rainbowBrackets);
                if (ed.has("bracketHighlighting")) {
                    s.bracketHighlighting = ed.optBoolean("bracketHighlighting", s.bracketHighlighting);
                } else if (ed.has("matchBrackets")) {
                    s.bracketHighlighting = ed.optBoolean("matchBrackets", s.bracketHighlighting);
                }
                if (ed.has("enableDiagnostics"))
                    s.enableDiagnostics = ed.optBoolean("enableDiagnostics", s.enableDiagnostics);
                if (ed.has("showSquigglyLines"))
                    s.showSquigglyLines = ed.optBoolean("showSquigglyLines", s.showSquigglyLines);
                if (ed.has("deleteMatchingPairs"))
                    s.deleteMatchingPairs = ed.optBoolean("deleteMatchingPairs", s.deleteMatchingPairs);
                if (ed.has("acceptCompletionOnEnter"))
                    s.acceptCompletionOnEnter = ed.optBoolean("acceptCompletionOnEnter", s.acceptCompletionOnEnter);
                if (ed.has("forceLargeFileHighlighting"))
                    s.forceLargeFileHighlighting = ed.optBoolean("forceLargeFileHighlighting", s.forceLargeFileHighlighting);
                if (ed.has("showQuickSymbolBar"))
                    s.showQuickSymbolBar = ed.optBoolean("showQuickSymbolBar", s.showQuickSymbolBar);
                if (ed.has("quickSymbols")) {
                    org.json.JSONArray arr = ed.optJSONArray("quickSymbols");
                    if (arr != null) {
                        java.util.List<String> list = new java.util.ArrayList<>();
                        for (int i = 0; i < arr.length(); i++) {
                            list.add(arr.optString(i));
                        }
                        s.quickSymbols = list;
                    }
                }
            }
        }

        // 2. Hierarchical: Appearance
        if (root.has("appearance")) {
            JSONObject app = root.optJSONObject("appearance");
            if (app != null && app.has("theme")) {
                parseTheme(app.optString("theme"), s);
            }
        }

        // 3. Hierarchical: Git
        if (root.has("git")) {
            JSONObject git = root.optJSONObject("git");
            if (git != null) {
                if (git.has("defaultBranch"))
                    s.gitDefaultBranch = git.optString("defaultBranch", s.gitDefaultBranch);
                if (git.has("confirmHardReset"))
                    s.gitConfirmHardReset = git.optBoolean("confirmHardReset", s.gitConfirmHardReset);
                if (git.has("showFileTreeStatus"))
                    s.gitShowFileTreeStatus = git.optBoolean("showFileTreeStatus", s.gitShowFileTreeStatus);
                if (git.has("authorName"))
                    s.gitAuthorName = git.optString("authorName", s.gitAuthorName);
                if (git.has("authorEmail"))
                    s.gitAuthorEmail = git.optString("authorEmail", s.gitAuthorEmail);
            }
        }

        // 4. Hierarchical: General
        if (root.has("general")) {
            JSONObject gen = root.optJSONObject("general");
            if (gen != null) {
                if (gen.has("openPreviewInApp"))
                    s.openPreviewInApp = gen.optBoolean("openPreviewInApp", s.openPreviewInApp);
                if (gen.has("autoSave")) s.autoSave = gen.optBoolean("autoSave", s.autoSave);
                if (gen.has("autoSaveDelay"))
                    s.autoSaveDelay = clampAutoSaveDelay(gen.optInt("autoSaveDelay", s.autoSaveDelay));
                if (gen.has("confirmOnTabClose"))
                    s.confirmOnTabClose = gen.optBoolean("confirmOnTabClose", s.confirmOnTabClose);
            }
        }

        // 4b. Hierarchical: Formatter
        if (root.has("formatter")) {
            JSONObject fmt = root.optJSONObject("formatter");
            if (fmt != null) {
                if (fmt.has("formatOnSave")) s.formatOnSave = fmt.optBoolean("formatOnSave", s.formatOnSave);
                if (fmt.has("printWidth"))
                    s.formatPrintWidth = FormatterOptions.clampPrintWidth(fmt.optInt("printWidth", s.formatPrintWidth));
                if (fmt.has("semi")) s.formatSemi = fmt.optBoolean("semi", s.formatSemi);
                if (fmt.has("singleQuote")) s.formatSingleQuote = fmt.optBoolean("singleQuote", s.formatSingleQuote);
                if (fmt.has("quoteProps")) {
                    QuoteProps qp = QuoteProps.fromConfigValue(fmt.optString("quoteProps"));
                    if (qp != null) s.formatQuoteProps = qp;
                }
                if (fmt.has("jsxSingleQuote"))
                    s.formatJsxSingleQuote = fmt.optBoolean("jsxSingleQuote", s.formatJsxSingleQuote);
                if (fmt.has("trailingComma")) {
                    TrailingComma tc = TrailingComma.fromConfigValue(fmt.optString("trailingComma"));
                    if (tc != null) s.formatTrailingComma = tc;
                }
                if (fmt.has("bracketSpacing"))
                    s.formatBracketSpacing = fmt.optBoolean("bracketSpacing", s.formatBracketSpacing);
                if (fmt.has("bracketSameLine"))
                    s.formatBracketSameLine = fmt.optBoolean("bracketSameLine", s.formatBracketSameLine);
                if (fmt.has("arrowParens")) {
                    ArrowParens ap = ArrowParens.fromConfigValue(fmt.optString("arrowParens"));
                    if (ap != null) s.formatArrowParens = ap;
                }
                if (fmt.has("requirePragma"))
                    s.formatRequirePragma = fmt.optBoolean("requirePragma", s.formatRequirePragma);
                if (fmt.has("insertPragma"))
                    s.formatInsertPragma = fmt.optBoolean("insertPragma", s.formatInsertPragma);
                if (fmt.has("proseWrap")) {
                    ProseWrap pw = ProseWrap.fromConfigValue(fmt.optString("proseWrap"));
                    if (pw != null) s.formatProseWrap = pw;
                }
                if (fmt.has("htmlWhitespaceSensitivity")) {
                    HtmlWhitespaceSensitivity hws = HtmlWhitespaceSensitivity.fromConfigValue(fmt.optString("htmlWhitespaceSensitivity"));
                    if (hws != null) s.formatHtmlWhitespaceSensitivity = hws;
                }
                if (fmt.has("vueIndentScriptAndStyle"))
                    s.formatVueIndentScriptAndStyle = fmt.optBoolean("vueIndentScriptAndStyle", s.formatVueIndentScriptAndStyle);
                if (fmt.has("endOfLine")) {
                    EndOfLine eol = EndOfLine.fromConfigValue(fmt.optString("endOfLine"));
                    if (eol != null) s.formatEndOfLine = eol;
                }
                if (fmt.has("embeddedLanguageFormatting")) {
                    EmbeddedLanguageFormatting elf = EmbeddedLanguageFormatting.fromConfigValue(fmt.optString("embeddedLanguageFormatting"));
                    if (elf != null) s.formatEmbeddedLanguageFormatting = elf;
                }
                if (fmt.has("singleAttributePerLine"))
                    s.formatSingleAttributePerLine = fmt.optBoolean("singleAttributePerLine", s.formatSingleAttributePerLine);
            }
        }

        // 5. Flat dot-notation fallbacks (compatibility)
        if (root.has("editor.fontSize")) s.fontSize = root.optInt("editor.fontSize", s.fontSize);
        if (root.has("editor.tabSize")) s.tabSize = root.optInt("editor.tabSize", s.tabSize);
        if (root.has("editor.insertSpaces")) s.insertSpaces = root.optBoolean("editor.insertSpaces", s.insertSpaces);
        if (root.has("editor.showLineNumbers"))
            s.showLineNumbers = root.optBoolean("editor.showLineNumbers", s.showLineNumbers);
        if (root.has("editor.autoCloseBrackets"))
            s.autoCloseBrackets = root.optBoolean("editor.autoCloseBrackets", s.autoCloseBrackets);
        if (root.has("editor.autoCloseQuotes"))
            s.autoCloseQuotes = root.optBoolean("editor.autoCloseQuotes", s.autoCloseQuotes);
        if (root.has("editor.autoCloseHtmlTags"))
            s.autoCloseHtmlTags = root.optBoolean("editor.autoCloseHtmlTags", s.autoCloseHtmlTags);
        if (root.has("editor.wordWrap"))
            s.wordWrap = root.optBoolean("editor.wordWrap", s.wordWrap);
        if (root.has("editor.autoIndent"))
            s.autoIndent = root.optBoolean("editor.autoIndent", s.autoIndent);
        if (root.has("editor.rainbowBrackets"))
            s.rainbowBrackets = root.optBoolean("editor.rainbowBrackets", s.rainbowBrackets);
        if (root.has("editor.bracketHighlighting")) {
            s.bracketHighlighting = root.optBoolean("editor.bracketHighlighting", s.bracketHighlighting);
        } else if (root.has("editor.matchBrackets")) {
            s.bracketHighlighting = root.optBoolean("editor.matchBrackets", s.bracketHighlighting);
        }
        if (root.has("editor.enableDiagnostics"))
            s.enableDiagnostics = root.optBoolean("editor.enableDiagnostics", s.enableDiagnostics);
        if (root.has("editor.showSquigglyLines"))
            s.showSquigglyLines = root.optBoolean("editor.showSquigglyLines", s.showSquigglyLines);
        if (root.has("editor.deleteMatchingPairs"))
            s.deleteMatchingPairs = root.optBoolean("editor.deleteMatchingPairs", s.deleteMatchingPairs);
        if (root.has("editor.acceptCompletionOnEnter"))
            s.acceptCompletionOnEnter = root.optBoolean("editor.acceptCompletionOnEnter", s.acceptCompletionOnEnter);
        if (root.has("editor.forceLargeFileHighlighting"))
            s.forceLargeFileHighlighting = root.optBoolean("editor.forceLargeFileHighlighting", s.forceLargeFileHighlighting);
        if (root.has("editor.showQuickSymbolBar"))
            s.showQuickSymbolBar = root.optBoolean("editor.showQuickSymbolBar", s.showQuickSymbolBar);
        if (root.has("editor.quickSymbols")) {
            org.json.JSONArray arr = root.optJSONArray("editor.quickSymbols");
            if (arr != null) {
                java.util.List<String> list = new java.util.ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    list.add(arr.optString(i));
                }
                s.quickSymbols = list;
            }
        }

        if (root.has("appearance.theme")) parseTheme(root.optString("appearance.theme"), s);
        if (root.has("theme")) parseTheme(root.optString("theme"), s);

        if (root.has("git.defaultBranch"))
            s.gitDefaultBranch = root.optString("git.defaultBranch", s.gitDefaultBranch);
        if (root.has("git.confirmHardReset"))
            s.gitConfirmHardReset = root.optBoolean("git.confirmHardReset", s.gitConfirmHardReset);
        if (root.has("git.showFileTreeStatus"))
            s.gitShowFileTreeStatus = root.optBoolean("git.showFileTreeStatus", s.gitShowFileTreeStatus);
        if (root.has("git.authorName"))
            s.gitAuthorName = root.optString("git.authorName", s.gitAuthorName);
        if (root.has("git.authorEmail"))
            s.gitAuthorEmail = root.optString("git.authorEmail", s.gitAuthorEmail);

        if (root.has("general.openPreviewInApp"))
            s.openPreviewInApp = root.optBoolean("general.openPreviewInApp", s.openPreviewInApp);
        if (root.has("general.autoSave"))
            s.autoSave = root.optBoolean("general.autoSave", s.autoSave);
        if (root.has("general.autoSaveDelay"))
            s.autoSaveDelay = clampAutoSaveDelay(root.optInt("general.autoSaveDelay", s.autoSaveDelay));
        if (root.has("general.confirmOnTabClose"))
            s.confirmOnTabClose = root.optBoolean("general.confirmOnTabClose", s.confirmOnTabClose);

        if (!s.enableDiagnostics) {
            s.showSquigglyLines = false;
        }

        return s;
    }

    private static int clampAutoSaveDelay(int delaySeconds) {
        return Math.max(1, Math.min(30, delaySeconds));
    }

    private static void parseTheme(String themeStr, AppSettings s) {
        if (themeStr != null && !themeStr.trim().isEmpty()) {
            try {
                s.theme = AppSettings.Theme.valueOf(themeStr.trim().toUpperCase());
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Validates JSON string content and parses into AppSettings if valid.
     */
    @NonNull
    public static ValidationResult validateAndParse(@Nullable String jsonString, @Nullable AppSettings current) {
        if (jsonString == null || jsonString.trim().isEmpty()) {
            return ValidationResult.error("The selected file is empty.");
        }

        JSONObject root;
        try {
            root = new JSONObject(jsonString);
        } catch (JSONException e) {
            return ValidationResult.error("The selected file is not valid JSON and could not be parsed.");
        }

        // Domain check: Must contain at least one known section or recognizable VCode setting key
        boolean hasKnownSection = root.has("editor") || root.has("appearance") || root.has("git") || root.has("general");
        boolean hasKnownFlatKey = root.has("editor.fontSize") || root.has("editor.showLineNumbers")
                || root.has("editor.rainbowBrackets") || root.has("editor.bracketHighlighting")
                || root.has("editor.matchBrackets")
                || root.has("editor.enableDiagnostics") || root.has("editor.showSquigglyLines")
                || root.has("editor.deleteMatchingPairs") || root.has("editor.acceptCompletionOnEnter")
                || root.has("editor.forceLargeFileHighlighting")
                || root.has("editor.showQuickSymbolBar")
                || root.has("fontSize") || root.has("theme")
                || root.has("git.defaultBranch") || root.has("defaultBranch")
                || root.has("general.openPreviewInApp") || root.has("autoSave");

        if (!hasKnownSection && !hasKnownFlatKey) {
            return ValidationResult.error("This file does not contain recognized VCode settings. Please select a valid settings.json file.");
        }

        AppSettings parsed = deserialize(root, current);
        return ValidationResult.success(parsed);
    }

    /**
     * Returns the destination for live settings.json in the given external or private files directory.
     */
    @NonNull
    public static File getExternalSettingsFile(@Nullable File dir) {
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        return new File(dir, SETTINGS_FILE_NAME);
    }

    /**
     * Returns the VCodeProjects root destination for settings export.
     */
    @NonNull
    public static File getProjectsExportFile() {
        File projectsDir = PlatformFileOps.getProjectsDirectory();
        if (!projectsDir.exists()) {
            projectsDir.mkdirs();
        }
        return new File(projectsDir, SETTINGS_FILE_NAME);
    }

    /**
     * Writes formatted settings JSON to a destination file.
     */
    public static void writeSettingsToFile(@NonNull File targetFile, @NonNull AppSettings settings) throws IOException, JSONException {
        JSONObject json = serialize(settings);
        String formatted = json.toString(2);
        PlatformFileOps.writeFile(targetFile, formatted);
    }

    /**
     * Reads and validates settings from a local file.
     */
    @NonNull
    public static ValidationResult readAndValidateFromFile(@NonNull File file, @Nullable AppSettings current) {
        if (!file.exists() || file.length() == 0) {
            return ValidationResult.error("The selected file is empty or does not exist.");
        }

        try {
            StringBuilder sb = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            return validateAndParse(sb.toString(), current);
        } catch (IOException e) {
            return ValidationResult.error("Could not read the selected file: " + e.getLocalizedMessage());
        }
    }

    /**
     * Kept for caller compatibility while settings deserialization is pure Java.
     */
    @NonNull
    public static ValidationResult readAndValidateFromUri(@Nullable Object ignoredContext, @NonNull VfsUri uri, @Nullable AppSettings current) {
        return readAndValidateFromUri(uri, current);
    }

    @NonNull
    public static ValidationResult readAndValidateFromUri(@NonNull VfsUri uri, @Nullable AppSettings current) {
        try {
            StringBuilder sb = new StringBuilder();
            SafContentPort saf = SafContentPort.Global.get();
            try (InputStream in = saf != null ? saf.openInputStream(uri) : null) {
                if (in == null) {
                    return ValidationResult.error("Could not open the selected file.");
                }
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
            }
            return validateAndParse(sb.toString(), current);
        } catch (IOException e) {
            return ValidationResult.error("Could not read the selected file: " + e.getLocalizedMessage());
        }
    }

    /**
     * Result container for validation operations.
     */
    public static class ValidationResult {
        public final boolean isValid;
        public final String errorMessage;
        public final AppSettings settings;

        private ValidationResult(boolean isValid, String errorMessage, AppSettings settings) {
            this.isValid = isValid;
            this.errorMessage = errorMessage;
            this.settings = settings;
        }

        public static ValidationResult success(AppSettings settings) {
            return new ValidationResult(true, null, settings);
        }

        public static ValidationResult error(String errorMessage) {
            return new ValidationResult(false, errorMessage, null);
        }
    }
}
