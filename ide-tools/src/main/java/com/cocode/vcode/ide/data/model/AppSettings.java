package com.cocode.vcode.ide.data.model;

import com.cocode.vcode.ide.core.formatting.ArrowParens;
import com.cocode.vcode.ide.core.formatting.EmbeddedLanguageFormatting;
import com.cocode.vcode.ide.core.formatting.EndOfLine;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.FormatterOptionsOverlay;
import com.cocode.vcode.ide.core.formatting.HtmlWhitespaceSensitivity;
import com.cocode.vcode.ide.core.formatting.ProseWrap;
import com.cocode.vcode.ide.core.formatting.QuoteProps;
import com.cocode.vcode.ide.core.formatting.TrailingComma;
import com.cocode.vcode.ide.core.platform.DynamicConfigPort;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Data model for global and project-level settings (editor preferences, Git defaults, appearance, preview, and auto-save).
 */
public class AppSettings {

    // Editor Configurations
    public int fontSize = 14;
    public int tabSize = 2;
    public boolean insertSpaces = true;
    public boolean showLineNumbers = true;
    public boolean autoCloseBrackets = true;
    public boolean autoCloseHtmlTags = true;
    public boolean autoCloseQuotes = true;
    public boolean wordWrap = false;
    public boolean highlightCurrentLine = true;
    public boolean autoIndent = true;
    public boolean matchBrackets = true;
    public boolean rainbowBrackets = true;
    public boolean bracketHighlighting = true;
    public boolean enableDiagnostics = true;
    public boolean showSquigglyLines = true;
    public boolean deleteMatchingPairs = true;
    public boolean forceLargeFileHighlighting = false;
    public boolean showQuickSymbolBar = true;
    public List<String> quickSymbols = null;

    public static final List<String> DEFAULT_QUICK_SYMBOLS = Collections.unmodifiableList(
            Arrays.asList("Tab", "{", "}", "(", ")", "[", "]", ";", ":", "\"", "'", "=", ">", "<", "!", "/", "->", "=>")
    );

    /**
     * Set of configuration keys that have been overridden by project-local configuration.
     * This metadata allows global settings persistence to preserve global defaults
     * rather than saving project-specific overrides into global user preferences.
     */
    @NonNull
    private final Set<String> projectOverrideKeys = new HashSet<>();
    private final Map<String, Object> projectOverrideValues = new HashMap<>();

    // Code Formatting (tabWidth/useTabs bind to tabSize/insertSpaces)
    public boolean formatOnSave = false;
    public int formatPrintWidth = 80;
    public boolean formatSemi = true;
    public boolean formatSingleQuote = false;
    public QuoteProps formatQuoteProps = QuoteProps.AS_NEEDED;
    public boolean formatJsxSingleQuote = false;
    public TrailingComma formatTrailingComma = TrailingComma.ALL;
    public boolean formatBracketSpacing = true;
    public boolean formatBracketSameLine = false;
    public ArrowParens formatArrowParens = ArrowParens.ALWAYS;
    public boolean formatRequirePragma = false;
    public boolean formatInsertPragma = false;
    public ProseWrap formatProseWrap = ProseWrap.PRESERVE;
    public HtmlWhitespaceSensitivity formatHtmlWhitespaceSensitivity = HtmlWhitespaceSensitivity.CSS;
    public boolean formatVueIndentScriptAndStyle = false;
    public EndOfLine formatEndOfLine = EndOfLine.LF;
    public EmbeddedLanguageFormatting formatEmbeddedLanguageFormatting = EmbeddedLanguageFormatting.AUTO;
    public boolean formatSingleAttributePerLine = false;

    // Git Integration Settings
    public String gitAuthorName = "";
    public String gitAuthorEmail = "";
    public String gitDefaultBranch = "main";
    public boolean gitAutoFetch = false;
    public boolean gitConfirmPush = true;
    public boolean gitConfirmHardReset = true;
    public boolean gitShowFileTreeStatus = true;
    public String gitDefaultRemote = "origin";

    // Appearance Settings
    public Theme theme = Theme.SYSTEM;

    // Live Preview Preferences
    public boolean openPreviewInApp = true;
    public boolean autoRefreshPreview = false;

    // Auto-Save Settings
    public boolean autoSave = false;
    public int autoSaveDelay = 2; // seconds

    // Desktop Terminal & Rootless Userland
    public boolean desktopTerminalEnabled = false;

    // Safety and Confirmation Dialogs
    public boolean confirmOnTabClose = true;
    public boolean confirmOnProjectDelete = true;

    public AppSettings() {
    }

    /**
     * Deep-copy constructor used to snapshot settings before asynchronous persistence or listener dispatch.
     */
    public AppSettings(@Nullable AppSettings other) {
        if (other == null) {
            return;
        }
        this.fontSize = other.fontSize;
        this.tabSize = other.tabSize;
        this.insertSpaces = other.insertSpaces;
        this.showLineNumbers = other.showLineNumbers;
        this.autoCloseBrackets = other.autoCloseBrackets;
        this.autoCloseHtmlTags = other.autoCloseHtmlTags;
        this.autoCloseQuotes = other.autoCloseQuotes;
        this.wordWrap = other.wordWrap;
        this.highlightCurrentLine = other.highlightCurrentLine;
        this.autoIndent = other.autoIndent;
        this.matchBrackets = other.matchBrackets;
        this.rainbowBrackets = other.rainbowBrackets;
        this.bracketHighlighting = other.bracketHighlighting;
        this.enableDiagnostics = other.enableDiagnostics;
        this.showSquigglyLines = other.showSquigglyLines;
        this.deleteMatchingPairs = other.deleteMatchingPairs;
        this.forceLargeFileHighlighting = other.forceLargeFileHighlighting;
        this.showQuickSymbolBar = other.showQuickSymbolBar;
        this.quickSymbols = other.quickSymbols != null ? new java.util.ArrayList<>(other.quickSymbols) : null;

        this.formatOnSave = other.formatOnSave;
        this.formatPrintWidth = other.formatPrintWidth;
        this.formatSemi = other.formatSemi;
        this.formatSingleQuote = other.formatSingleQuote;
        this.formatQuoteProps = other.formatQuoteProps;
        this.formatJsxSingleQuote = other.formatJsxSingleQuote;
        this.formatTrailingComma = other.formatTrailingComma;
        this.formatBracketSpacing = other.formatBracketSpacing;
        this.formatBracketSameLine = other.formatBracketSameLine;
        this.formatArrowParens = other.formatArrowParens;
        this.formatRequirePragma = other.formatRequirePragma;
        this.formatInsertPragma = other.formatInsertPragma;
        this.formatProseWrap = other.formatProseWrap;
        this.formatHtmlWhitespaceSensitivity = other.formatHtmlWhitespaceSensitivity;
        this.formatVueIndentScriptAndStyle = other.formatVueIndentScriptAndStyle;
        this.formatEndOfLine = other.formatEndOfLine;
        this.formatEmbeddedLanguageFormatting = other.formatEmbeddedLanguageFormatting;
        this.formatSingleAttributePerLine = other.formatSingleAttributePerLine;

        this.gitAuthorName = other.gitAuthorName;
        this.gitAuthorEmail = other.gitAuthorEmail;
        this.gitDefaultBranch = other.gitDefaultBranch;
        this.gitAutoFetch = other.gitAutoFetch;
        this.gitConfirmPush = other.gitConfirmPush;
        this.gitConfirmHardReset = other.gitConfirmHardReset;
        this.gitShowFileTreeStatus = other.gitShowFileTreeStatus;
        this.gitDefaultRemote = other.gitDefaultRemote;

        this.theme = other.theme;

        this.openPreviewInApp = other.openPreviewInApp;
        this.autoRefreshPreview = other.autoRefreshPreview;

        this.autoSave = other.autoSave;
        this.autoSaveDelay = other.autoSaveDelay;

        this.desktopTerminalEnabled = other.desktopTerminalEnabled;

        this.confirmOnTabClose = other.confirmOnTabClose;
        this.confirmOnProjectDelete = other.confirmOnProjectDelete;

        if (other.projectOverrideKeys != null) {
            this.projectOverrideKeys.addAll(other.projectOverrideKeys);
        }
        if (other.projectOverrideValues != null) {
            this.projectOverrideValues.putAll(other.projectOverrideValues);
        }
    }

    public boolean hasProjectOverride(@NonNull String key) {
        return projectOverrideKeys.contains(key);
    }

    public void markProjectOverride(@NonNull String key, @Nullable Object value) {
        projectOverrideKeys.add(key);
        if (value != null) {
            projectOverrideValues.put(key, value);
        }
    }

    public void markProjectOverride(@NonNull String key) {
        markProjectOverride(key, null);
    }

    @Nullable
    public Object getProjectOverrideValue(@NonNull String key) {
        return projectOverrideValues.get(key);
    }

    @NonNull
    public Map<String, Object> getProjectOverrideValues() {
        return Collections.unmodifiableMap(projectOverrideValues);
    }

    public void removeProjectOverride(@NonNull String key) {
        projectOverrideKeys.remove(key);
        projectOverrideValues.remove(key);
    }

    public void clearProjectOverrides() {
        projectOverrideKeys.clear();
        projectOverrideValues.clear();
    }

    @NonNull
    public Set<String> getProjectOverrideKeys() {
        return Collections.unmodifiableSet(projectOverrideKeys);
    }

    public boolean isDesktopTerminalEnabled() {
        return desktopTerminalEnabled;
    }

    public void setDesktopTerminalEnabled(boolean enabled) {
        this.desktopTerminalEnabled = enabled;
    }

    public int getFontSize() {
        return fontSize;
    }

    public void setFontSize(int size) {
        this.fontSize = size;
    }

    public boolean isShowLineNumbers() {
        return showLineNumbers;
    }

    public void setShowLineNumbers(boolean show) {
        this.showLineNumbers = show;
    }

    public boolean isAutoCloseBrackets() {
        return autoCloseBrackets;
    }

    public void setAutoCloseBrackets(boolean auto) {
        this.autoCloseBrackets = auto;
    }

    public boolean isShowQuickSymbolBar() {
        return showQuickSymbolBar;
    }

    public void setShowQuickSymbolBar(boolean show) {
        this.showQuickSymbolBar = show;
    }

    public List<String> getQuickSymbols() {
        return quickSymbols;
    }

    public void setQuickSymbols(List<String> symbols) {
        this.quickSymbols = symbols != null ? new ArrayList<>(symbols) : null;
    }

    public List<String> getQuickSymbolsList() {
        if (quickSymbols == null || quickSymbols.isEmpty()) {
            return new ArrayList<>(DEFAULT_QUICK_SYMBOLS);
        }
        return new ArrayList<>(quickSymbols);
    }

    /**
     * Resolves the configured branch destination metadata rule.
     */
    public String getDefaultBranch() {
        return gitDefaultBranch;
    }

    /**
     * Updates the default target remote branch destination assignment marker.
     */
    public void setDefaultBranch(String branch) {
        this.gitDefaultBranch = branch;
    }

    /**
     * Checks verification rules for deletion and reset confirmations.
     */
    public boolean isConfirmHardReset() {
        return gitConfirmHardReset;
    }

    /**
     * Configures the enforcement prompt checks before permanent item teardowns.
     */
    public void setConfirmHardReset(boolean confirm) {
        this.gitConfirmHardReset = confirm;
    }

    public boolean isEnableDiagnostics() {
        return enableDiagnostics;
    }

    public void setEnableDiagnostics(boolean enable) {
        this.enableDiagnostics = enable;
        if (!enable) {
            this.showSquigglyLines = false;
        }
    }

    public boolean isShowSquigglyLines() {
        return enableDiagnostics && showSquigglyLines;
    }

    public void setShowSquigglyLines(boolean show) {
        this.showSquigglyLines = enableDiagnostics && show;
    }

    public boolean isRainbowBrackets() {
        return rainbowBrackets;
    }

    public void setRainbowBrackets(boolean rainbowBrackets) {
        this.rainbowBrackets = rainbowBrackets;
    }

    public boolean isBracketHighlighting() {
        return bracketHighlighting;
    }

    public void setBracketHighlighting(boolean bracketHighlighting) {
        this.bracketHighlighting = bracketHighlighting;
        this.matchBrackets = bracketHighlighting;
    }

    public Theme getTheme() {
        return theme;
    }

    public void setTheme(Theme theme) {
        this.theme = theme;
    }

    /**
     * Resolves the preferred baseline layout step block by stacking horizontal tab keys.
     * Used by formatter and auto-indent engines to create baseline padding lines.
     */
    public String getIndent() {
        if (!insertSpaces) {
            return "\t";
        }
        StringBuilder indent = new StringBuilder();
        for (int i = 0; i < tabSize; i++) {
            indent.append(" ");
        }
        return indent.toString();
    }

    /**
     * Reads a dynamically registered configuration setting, falling back to defaultValue.
     */
    public <T> T getDynamicSetting(String key, T defaultValue) {
        if (key == null) return defaultValue;
        Object val = DynamicConfigPort.Global.get().get(key);
        if (val != null) {
            try {
                @SuppressWarnings("unchecked")
                T typed = (T) val;
                return typed;
            } catch (Exception ignored) {
            }
        }
        return defaultValue;
    }

    /**
     * Writes a dynamically registered configuration setting.
     */
    public void setDynamicSetting(String key, Object value) {
        if (key == null) return;
        DynamicConfigPort.Global.get().set(key, value);
    }

    /**
     * Converts global formatter settings (including tabSize/insertSpaces) into a [FormatterOptionsOverlay].
     */
    @NonNull
    public FormatterOptionsOverlay toGlobalFormatterOverlay() {
        return new FormatterOptionsOverlay(
                FormatterOptions.clampPrintWidth(formatPrintWidth),
                FormatterOptions.clampTabWidth(tabSize),
                !insertSpaces,
                formatSemi,
                formatSingleQuote,
                formatQuoteProps,
                formatJsxSingleQuote,
                formatTrailingComma,
                formatBracketSpacing,
                formatBracketSameLine,
                formatArrowParens,
                null,
                null,
                null,
                null,
                formatRequirePragma,
                formatInsertPragma,
                formatProseWrap,
                formatHtmlWhitespaceSensitivity,
                formatVueIndentScriptAndStyle,
                formatEndOfLine,
                formatEmbeddedLanguageFormatting,
                formatSingleAttributePerLine,
                Collections.emptyMap()
        );
    }

    /**
     * Extracts only workspace-overridden indentation keys from `.vcode/settings.json`
     * so Layer 3 overrides Layer 2 without clobbering Layer 4 (`.formatterrc`).
     */
    @NonNull
    public FormatterOptionsOverlay toWorkspaceFormatterOverlay() {
        Integer wsTabWidth = hasProjectOverride("tabSize") ? FormatterOptions.clampTabWidth(tabSize) : null;
        Boolean wsUseTabs = hasProjectOverride("insertSpaces") ? !insertSpaces : null;
        if (wsTabWidth == null && wsUseTabs == null) {
            return FormatterOptionsOverlay.EMPTY;
        }
        return new FormatterOptionsOverlay(
                null, wsTabWidth, wsUseTabs,
                null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null,
                Collections.emptyMap()
        );
    }

    /**
     * Available UI visual style modes supported by the workspace presentation layer.
     */
    public enum Theme {DARK, LIGHT, SYSTEM}
}
