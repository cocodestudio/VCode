package com.cocode.vcode.ide.core.snippet;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.model.FileType;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Resolves context-dependent variables in TextMate snippets (e.g. $TM_FILENAME,
 * $CURRENT_YEAR, $LINE_COMMENT) according to the VS Code TextMate specification.
 */
public class SnippetVariableResolver {

    private final String filePath;
    private final String workspaceRoot;
    private final String selectedText;
    private final String clipboardText;
    private final FileType fileType;
    private final Map<String, String> customOverrides;
    private final Random random = new Random();

    public SnippetVariableResolver(
            @Nullable String filePath,
            @Nullable FileType fileType,
            @Nullable String selectedText) {
        this(filePath, null, selectedText, null, fileType, null);
    }

    public SnippetVariableResolver(
            @Nullable String filePath,
            @Nullable String workspaceRoot,
            @Nullable String selectedText,
            @Nullable String clipboardText,
            @Nullable FileType fileType,
            @Nullable Map<String, String> customOverrides) {
        this.filePath = filePath;
        this.workspaceRoot = workspaceRoot;
        this.selectedText = selectedText;
        this.clipboardText = clipboardText;
        this.fileType = fileType;
        this.customOverrides = customOverrides != null ? new HashMap<>(customOverrides) : new HashMap<>();
    }

    /**
     * Resolves the variable by name, checking custom overrides first, then system/context variables.
     * Returns null if the variable is completely unknown or unresolvable.
     */
    @Nullable
    public String resolve(@NonNull String name) {
        if (customOverrides.containsKey(name)) {
            return customOverrides.get(name);
        }

        switch (name) {
            // File & Workspace
            case "TM_FILENAME":
                return getFileName();
            case "TM_FILENAME_BASE":
                return getFileNameBase();
            case "TM_DIRECTORY":
                return getFileDirectory();
            case "TM_FILEPATH":
                return filePath;
            case "WORKSPACE_NAME":
                return getWorkspaceName();
            case "WORKSPACE_FOLDER":
                return workspaceRoot;
            case "RELATIVE_FILEPATH":
                return getRelativeFilePath();

            // Date & Time
            case "CURRENT_YEAR":
                return new SimpleDateFormat("yyyy", Locale.US).format(new Date());
            case "CURRENT_YEAR_SHORT":
                return new SimpleDateFormat("yy", Locale.US).format(new Date());
            case "CURRENT_MONTH":
                return new SimpleDateFormat("MM", Locale.US).format(new Date());
            case "CURRENT_MONTH_NAME":
                return new SimpleDateFormat("MMMM", Locale.US).format(new Date());
            case "CURRENT_MONTH_NAME_SHORT":
                return new SimpleDateFormat("MMM", Locale.US).format(new Date());
            case "CURRENT_DATE":
                return new SimpleDateFormat("dd", Locale.US).format(new Date());
            case "CURRENT_DAY_NAME":
                return new SimpleDateFormat("EEEE", Locale.US).format(new Date());
            case "CURRENT_DAY_NAME_SHORT":
                return new SimpleDateFormat("EEE", Locale.US).format(new Date());
            case "CURRENT_HOUR":
                return new SimpleDateFormat("HH", Locale.US).format(new Date());
            case "CURRENT_MINUTE":
                return new SimpleDateFormat("mm", Locale.US).format(new Date());
            case "CURRENT_SECOND":
                return new SimpleDateFormat("ss", Locale.US).format(new Date());
            case "CURRENT_SECONDS_UNIX":
                return String.valueOf(System.currentTimeMillis() / 1000L);
            case "CURRENT_TIMEZONE_OFFSET":
                return new SimpleDateFormat("Z", Locale.US).format(new Date());

            // Random Values
            case "RANDOM":
                return String.format(Locale.US, "%06d", random.nextInt(1000000));
            case "RANDOM_HEX":
                return String.format(Locale.US, "%06x", random.nextInt(0x1000000));
            case "UUID":
                return UUID.randomUUID().toString();

            // Editor Selection & Clipboard
            case "TM_SELECTED_TEXT":
                return selectedText != null ? selectedText : "";
            case "CLIPBOARD":
                return clipboardText != null ? clipboardText : "";

            // Language Comments
            case "LINE_COMMENT":
                return getLineComment();
            case "BLOCK_COMMENT_START":
                return getBlockCommentStart();
            case "BLOCK_COMMENT_END":
                return getBlockCommentEnd();

            default:
                return null;
        }
    }

    @Nullable
    private String getFileName() {
        if (filePath == null) return null;
        return new File(filePath).getName();
    }

    @Nullable
    private String getFileNameBase() {
        String name = getFileName();
        if (name == null) return null;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    @Nullable
    private String getFileDirectory() {
        if (filePath == null) return null;
        File parent = new File(filePath).getParentFile();
        return parent != null ? parent.getAbsolutePath() : null;
    }

    @Nullable
    private String getWorkspaceName() {
        if (workspaceRoot == null) return null;
        return new File(workspaceRoot).getName();
    }

    @Nullable
    private String getRelativeFilePath() {
        if (filePath == null || workspaceRoot == null) return filePath;
        if (filePath.startsWith(workspaceRoot)) {
            String rel = filePath.substring(workspaceRoot.length());
            if (rel.startsWith(File.separator) || rel.startsWith("/")) {
                rel = rel.substring(1);
            }
            return rel;
        }
        return filePath;
    }

    @NonNull
    private String getLineComment() {
        LanguageDescriptor desc = fileType != null
                ? LanguageHub.getInstance().getDescriptorForFileType(fileType)
                : null;
        if (desc != null) {
            if (desc.hasLineComment()) {
                return desc.getLineCommentPrefix();
            }
            if ("<!--".equals(desc.getBlockCommentStart())) {
                return "";
            }
        }
        return "//";
    }

    @NonNull
    private String getBlockCommentStart() {
        LanguageDescriptor desc = fileType != null
                ? LanguageHub.getInstance().getDescriptorForFileType(fileType)
                : null;
        return (desc != null && desc.getBlockCommentStart() != null) ? desc.getBlockCommentStart() : "/*";
    }

    @NonNull
    private String getBlockCommentEnd() {
        LanguageDescriptor desc = fileType != null
                ? LanguageHub.getInstance().getDescriptorForFileType(fileType)
                : null;
        return (desc != null && desc.getBlockCommentEnd() != null) ? desc.getBlockCommentEnd() : "*/";
    }

    /**
     * Builder for constructing a configured {@link SnippetVariableResolver}.
     */
    public static class Builder {
        private String filePath;
        private String workspaceRoot;
        private String selectedText;
        private String clipboardText;
        private FileType fileType;
        private final Map<String, String> customOverrides = new HashMap<>();

        public Builder setFilePath(@Nullable String filePath) {
            this.filePath = filePath;
            return this;
        }

        public Builder setWorkspaceRoot(@Nullable String workspaceRoot) {
            this.workspaceRoot = workspaceRoot;
            return this;
        }

        public Builder setSelectedText(@Nullable String selectedText) {
            this.selectedText = selectedText;
            return this;
        }

        public Builder setClipboardText(@Nullable String clipboardText) {
            this.clipboardText = clipboardText;
            return this;
        }

        public Builder setFileType(@Nullable FileType fileType) {
            this.fileType = fileType;
            return this;
        }

        public Builder setVariable(@NonNull String name, @NonNull String value) {
            this.customOverrides.put(name, value);
            return this;
        }

        public SnippetVariableResolver build() {
            return new SnippetVariableResolver(filePath, workspaceRoot, selectedText, clipboardText, fileType, customOverrides);
        }
    }
}

