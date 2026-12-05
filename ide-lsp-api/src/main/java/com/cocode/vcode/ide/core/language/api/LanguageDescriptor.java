package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.model.FileType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Immutable declarative metadata describing a programming, markup, or configuration language.
 * Consolidates syntax delimiters, completion triggers, file associations, and UI tokens so
 * core and UI layers query language capabilities without hardcoded extension switches.
 */
public final class LanguageDescriptor {

    /**
     * Pure-Java preview modality declaration resolved to drawable icons in the UI layer.
     */
    public enum PreviewKind {
        NONE,
        HTML,
        MARKDOWN,
        SVG,
        CSV
    }

    private static final String DEFAULT_IDENTIFIER_PART_REGEX = "[a-zA-Z0-9_$]";

    private final String id;
    private final String displayName;
    private final List<String> aliases;
    private final List<String> extensions;
    private final List<String> exactFileNames;
    private final List<String> mimeTypes;
    @Nullable
    private final String lineCommentPrefix;
    @Nullable
    private final String blockCommentStart;
    @Nullable
    private final String blockCommentEnd;
    private final String triggerCharacters;
    private final String identifierPartRegex;
    private final Pattern identifierPartPattern;
    private final Map<Character, Character> autoClosePairs;
    private final boolean embeddedHost;
    private final boolean supportsFormatting;
    private final boolean hasTreeSitterGrammar;
    private final FileType fileType;
    private final List<FileType> additionalFileTypes;
    private final boolean supportsDiagnostics;
    private final boolean supportsInlinePreview;
    private final PreviewKind previewKind;

    private LanguageDescriptor(@NonNull Builder builder) {
        this.id = Objects.requireNonNull(builder.id, "language id must not be null")
                .toLowerCase(Locale.ROOT).trim();
        this.displayName = (builder.displayName != null && !builder.displayName.isEmpty())
                ? builder.displayName
                : this.id;
        this.aliases = Collections.unmodifiableList(new ArrayList<>(builder.aliases));
        this.extensions = Collections.unmodifiableList(new ArrayList<>(builder.extensions));
        this.exactFileNames = Collections.unmodifiableList(new ArrayList<>(builder.exactFileNames));
        this.mimeTypes = Collections.unmodifiableList(new ArrayList<>(builder.mimeTypes));
        this.lineCommentPrefix = builder.lineCommentPrefix;
        this.blockCommentStart = builder.blockCommentStart;
        this.blockCommentEnd = builder.blockCommentEnd;
        this.triggerCharacters = builder.triggerCharacters != null ? builder.triggerCharacters : ".";
        this.identifierPartRegex = (builder.identifierPartRegex != null && !builder.identifierPartRegex.isEmpty())
                ? builder.identifierPartRegex
                : DEFAULT_IDENTIFIER_PART_REGEX;
        this.identifierPartPattern = Pattern.compile(this.identifierPartRegex);
        this.autoClosePairs = Collections.unmodifiableMap(new LinkedHashMap<>(builder.autoClosePairs));
        this.embeddedHost = builder.embeddedHost;
        this.supportsFormatting = builder.supportsFormatting;
        this.hasTreeSitterGrammar = builder.hasTreeSitterGrammar;
        this.fileType = builder.fileType != null ? builder.fileType : FileType.TEXT;
        this.additionalFileTypes = Collections.unmodifiableList(new ArrayList<>(builder.additionalFileTypes));
        this.supportsDiagnostics = builder.supportsDiagnostics;
        this.previewKind = builder.previewKind != null ? builder.previewKind : PreviewKind.NONE;
        this.supportsInlinePreview = builder.supportsInlinePreview
                || this.previewKind == PreviewKind.MARKDOWN
                || this.previewKind == PreviewKind.SVG
                || this.previewKind == PreviewKind.CSV;
    }

    @NonNull
    public String getId() {
        return id;
    }

    @NonNull
    public String getDisplayName() {
        return displayName;
    }

    @NonNull
    public List<String> getAliases() {
        return aliases;
    }

    @NonNull
    public List<String> getExtensions() {
        return extensions;
    }

    @NonNull
    public List<String> getExactFileNames() {
        return exactFileNames;
    }

    @NonNull
    public List<String> getMimeTypes() {
        return mimeTypes;
    }

    @Nullable
    public String getLineCommentPrefix() {
        return lineCommentPrefix;
    }

    @Nullable
    public String getBlockCommentStart() {
        return blockCommentStart;
    }

    @Nullable
    public String getBlockCommentEnd() {
        return blockCommentEnd;
    }

    public boolean hasLineComment() {
        return lineCommentPrefix != null && !lineCommentPrefix.isEmpty();
    }

    public boolean hasBlockComment() {
        return blockCommentStart != null && !blockCommentStart.isEmpty()
                && blockCommentEnd != null && !blockCommentEnd.isEmpty();
    }

    @NonNull
    public String getTriggerCharacters() {
        return triggerCharacters;
    }

    @NonNull
    public String getIdentifierPartRegex() {
        return identifierPartRegex;
    }

    /**
     * Checks whether {@code c} is a legal continuation character for an identifier or tag/property
     * name in this language without compiling per-call regex objects.
     */
    public boolean isIdentifierPart(char c) {
        if (Character.isLetterOrDigit(c) || c == '_') {
            return true;
        }
        return identifierPartPattern.matcher(String.valueOf(c)).matches();
    }

    @NonNull
    public Map<Character, Character> getAutoClosePairs() {
        return autoClosePairs;
    }

    public boolean isEmbeddedHost() {
        return embeddedHost;
    }

    public boolean supportsFormatting() {
        return supportsFormatting;
    }

    public boolean hasTreeSitterGrammar() {
        return hasTreeSitterGrammar;
    }

    @NonNull
    public FileType getFileType() {
        return fileType;
    }

    @NonNull
    public List<FileType> getAdditionalFileTypes() {
        return additionalFileTypes;
    }

    public boolean supportsDiagnostics() {
        return supportsDiagnostics;
    }

    public boolean supportsInlinePreview() {
        return supportsInlinePreview;
    }

    @NonNull
    public PreviewKind getPreviewKind() {
        return previewKind;
    }

    @NonNull
    public static Builder builder(@NonNull String id) {
        return new Builder(id);
    }

    public static final class Builder {
        private final String id;
        private String displayName;
        private final List<String> aliases = new ArrayList<>();
        private final List<String> extensions = new ArrayList<>();
        private final List<String> exactFileNames = new ArrayList<>();
        private final List<String> mimeTypes = new ArrayList<>();
        private String lineCommentPrefix;
        private String blockCommentStart;
        private String blockCommentEnd;
        private String triggerCharacters = ".";
        private String identifierPartRegex = DEFAULT_IDENTIFIER_PART_REGEX;
        private final Map<Character, Character> autoClosePairs = new LinkedHashMap<>();
        private boolean embeddedHost = false;
        private boolean supportsFormatting = false;
        private boolean hasTreeSitterGrammar = false;
        private FileType fileType = FileType.TEXT;
        private final List<FileType> additionalFileTypes = new ArrayList<>();
        private boolean supportsDiagnostics = false;
        private boolean supportsInlinePreview = false;
        private PreviewKind previewKind = PreviewKind.NONE;

        public Builder(@NonNull String id) {
            this.id = id;
        }

        public Builder displayName(@Nullable String displayName) {
            this.displayName = displayName;
            return this;
        }

        public Builder addAlias(@Nullable String alias) {
            if (alias != null && !alias.isEmpty()) {
                this.aliases.add(alias.toLowerCase(Locale.ROOT).trim());
            }
            return this;
        }

        public Builder addExtension(@Nullable String extension) {
            if (extension != null && !extension.isEmpty()) {
                String normalized = extension.startsWith(".")
                        ? extension.substring(1)
                        : extension;
                if (!normalized.isEmpty()) {
                    this.extensions.add(normalized.toLowerCase(Locale.ROOT).trim());
                }
            }
            return this;
        }

        public Builder extensions(@NonNull String... extensions) {
            for (String ext : extensions) {
                addExtension(ext);
            }
            return this;
        }

        public Builder addExactFileName(@Nullable String fileName) {
            if (fileName != null && !fileName.isEmpty()) {
                this.exactFileNames.add(fileName.toLowerCase(Locale.ROOT).trim());
            }
            return this;
        }

        public Builder addMimeType(@Nullable String mimeType) {
            if (mimeType != null && !mimeType.isEmpty()) {
                this.mimeTypes.add(mimeType.toLowerCase(Locale.ROOT).trim());
            }
            return this;
        }

        public Builder lineComment(@Nullable String prefix) {
            this.lineCommentPrefix = prefix;
            return this;
        }

        public Builder blockComment(@Nullable String start, @Nullable String end) {
            this.blockCommentStart = start;
            this.blockCommentEnd = end;
            return this;
        }

        public Builder triggerCharacters(@Nullable String triggerCharacters) {
            this.triggerCharacters = triggerCharacters != null ? triggerCharacters : "";
            return this;
        }

        public Builder identifierPartRegex(@Nullable String regex) {
            this.identifierPartRegex = regex;
            return this;
        }

        public Builder autoClosePair(char open, char close) {
            this.autoClosePairs.put(open, close);
            return this;
        }

        public Builder defaultBracketPairs() {
            this.autoClosePairs.put('{', '}');
            this.autoClosePairs.put('[', ']');
            this.autoClosePairs.put('(', ')');
            this.autoClosePairs.put('"', '"');
            this.autoClosePairs.put('\'', '\'');
            return this;
        }

        public Builder embeddedHost(boolean embeddedHost) {
            this.embeddedHost = embeddedHost;
            return this;
        }

        public Builder supportsFormatting(boolean supportsFormatting) {
            this.supportsFormatting = supportsFormatting;
            return this;
        }

        public Builder hasTreeSitterGrammar(boolean hasTreeSitterGrammar) {
            this.hasTreeSitterGrammar = hasTreeSitterGrammar;
            return this;
        }

        public Builder fileType(@Nullable FileType fileType) {
            this.fileType = fileType != null ? fileType : FileType.TEXT;
            return this;
        }

        public Builder addAdditionalFileType(@Nullable FileType fileType) {
            if (fileType != null && !this.additionalFileTypes.contains(fileType)) {
                this.additionalFileTypes.add(fileType);
            }
            return this;
        }

        public Builder supportsDiagnostics(boolean supportsDiagnostics) {
            this.supportsDiagnostics = supportsDiagnostics;
            return this;
        }

        public Builder supportsInlinePreview(boolean supportsInlinePreview) {
            this.supportsInlinePreview = supportsInlinePreview;
            return this;
        }

        public Builder previewKind(@Nullable PreviewKind previewKind) {
            this.previewKind = previewKind != null ? previewKind : PreviewKind.NONE;
            return this;
        }

        @NonNull
        public LanguageDescriptor build() {
            return new LanguageDescriptor(this);
        }
    }
}
