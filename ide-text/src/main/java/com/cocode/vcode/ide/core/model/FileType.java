package com.cocode.vcode.ide.core.model;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Supported file types and languages, mapping file extensions and display names cleanly
 * without binding core language logic to Android resource identifiers.
 */
public enum FileType {
    // Standard Languages
    HTML("HTML", true, "html", "htm"),
    CSS("CSS", true, "css"),
    JAVASCRIPT("JavaScript", true, "js", "mjs", "cjs"),
    TYPESCRIPT("TypeScript", true, "ts", "tsx"),
    JSON("JSON", true, "json", "jsonc", "prettierrc", "eslintrc", "babelrc", "stylelintrc", "jshintrc", "swcrc"),
    MARKDOWN("Markdown", true, "md"),
    SCSS("SCSS", true, "scss", "less"),

    // Text-based Assets
    CSV("CSV", true, "csv"),
    MANIFEST("Manifest", true, "webmanifest"),
    ENV("Env", true, "env", "local"),
    FIREBASE("Firebase", true, "firebaserc", "rules"),
    FORMATTERRC("Formatter Config", true, "formatterrc"),
    YAML("YAML", true, "yaml", "yml"),
    TOML("TOML", true, "toml"),
    LOG("Log", true, "log"),
    BAK("Backup", true, "bak"),
    GITIGNORE("Git Ignore", true, "gitignore"),
    GITCONFIG("Git Config", true, "gitconfig"),
    GITATTRIBUTES("Git Attributes", true, "gitattributes"),
    SVG("SVG", true, "svg"),

    // Binary Assets
    IMAGE("Image", false, "png", "jpg", "jpeg", "webp"),
    GIF("GIF", false, "gif"),
    ICO("Icon", false, "ico"),
    BMP("BMP", false, "bmp"),
    FONT("Font", false, "woff", "woff2", "ttf", "otf", "eot"),
    AUDIO("Audio", false, "mp3", "wav", "ogg"),
    VIDEO("Video", false, "mp4", "webm", "mov", "avi"),
    PDF("PDF", false, "pdf"),

    // Fallback
    TEXT("Plain Text", true, "txt"),

    // Virtual Tools
    API_TESTER("API Tester", true, "api"),
    TERMINAL("Terminal", true, "term");

    private final String displayName;
    private final boolean isTextBased;
    private final List<String> extensions;

    FileType(String displayName, boolean isTextBased, String... extensions) {
        this.displayName = displayName;
        this.isTextBased = isTextBased;
        this.extensions = Arrays.asList(extensions);
    }

    /**
     * Resolves a {@link FileType} from a file object. Defaults to {@link #TEXT} if null or unknown.
     */
    public static FileType fromFile(File file) {
        if (file == null) return TEXT;
        return fromFileName(file.getName());
    }

    /**
     * Resolves a {@link FileType} from a filename string. Defaults to {@link #TEXT} if unknown.
     */
    public static FileType fromFileName(String name) {
        if (name == null || name.isEmpty()) return TEXT;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return TEXT;
        return fromExtension(name.substring(dot + 1));
    }

    private static final Map<String, FileType> EXTENSION_MAP = new HashMap<>();

    static {
        for (FileType type : values()) {
            for (String ext : type.extensions) {
                EXTENSION_MAP.put(ext.toLowerCase(Locale.ROOT), type);
            }
        }
    }

    public interface LanguageResolver {
        FileType resolveForExtension(String extension);
        String resolveLanguageId(FileType fileType);
    }

    private static volatile LanguageResolver languageResolver;

    public static void setLanguageResolver(LanguageResolver resolver) {
        languageResolver = resolver;
    }

    /**
     * Resolves a {@link FileType} from a file extension string. Defaults to {@link #TEXT} if unknown.
     */
    public static FileType fromExtension(String ext) {
        if (ext == null || ext.isEmpty()) return TEXT;
        FileType type = EXTENSION_MAP.get(ext.toLowerCase(Locale.ROOT));
        if (type != null) return type;

        LanguageResolver resolver = languageResolver;
        if (resolver != null) {
            FileType resolved = resolver.resolveForExtension(ext);
            if (resolved != null) {
                return resolved;
            }
        }
        return TEXT;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isTextBased() {
        return isTextBased;
    }

    /**
     * Returns the canonical LSP language identifier for this file type, or {@code "plaintext"}.
     */
    public String getLspLanguageId() {
        LanguageResolver resolver = languageResolver;
        if (resolver != null) {
            String resolved = resolver.resolveLanguageId(this);
            if (resolved != null && !resolved.isEmpty()) {
                return resolved;
            }
        }
        switch (this) {
            case HTML: return "html";
            case CSS: return "css";
            case SCSS: return "scss";
            case JAVASCRIPT: return "javascript";
            case TYPESCRIPT: return "typescript";
            case JSON: return "json";
            case MARKDOWN: return "markdown";
            case GITIGNORE: return "gitignore";
            case SVG: return "svg";
            case YAML: return "yaml";
            case TOML: return "toml";
            case FORMATTERRC: return "formatterrc";
            case CSV: return "csv";
            case ENV: return "env";
            case GITCONFIG: return "gitconfig";
            case GITATTRIBUTES: return "gitattributes";
            default: return "plaintext";
        }
    }

    /**
     * Returns true if this file type is a binary asset that cannot be opened as text.
     */
    public boolean isBinaryAsset() {
        return !isTextBased;
    }
}

