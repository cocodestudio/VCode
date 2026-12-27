package com.cocode.vcode.ide.data.filetree;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.io.IOException;

/**
 * Validates file names, nested relative creation paths, and copy/move containment rules
 * so explorer actions cannot traverse outside their parent directory or recurse infinitely.
 */
public final class FilePathValidator {

    public static final class ValidationResult {
        private final boolean valid;
        @Nullable
        private final String normalizedPath;
        @Nullable
        private final String errorReason;

        private ValidationResult(boolean valid, @Nullable String normalizedPath, @Nullable String errorReason) {
            this.valid = valid;
            this.normalizedPath = normalizedPath;
            this.errorReason = errorReason;
        }

        public static ValidationResult ok(@NonNull String normalizedPath) {
            return new ValidationResult(true, normalizedPath, null);
        }

        public static ValidationResult error(@NonNull String reason) {
            return new ValidationResult(false, null, reason);
        }

        public boolean isValid() {
            return valid;
        }

        @Nullable
        public String getNormalizedPath() {
            return normalizedPath;
        }

        @Nullable
        public String getErrorReason() {
            return errorReason;
        }
    }

    private FilePathValidator() {
    }

    /**
     * Validates a single filename or folder name (used for rename and individual path segments).
     */
    @NonNull
    public static ValidationResult validateSingleName(@Nullable String rawName) {
        if (rawName == null || rawName.isEmpty()) {
            return ValidationResult.error("Name cannot be empty");
        }
        if (rawName.trim().isEmpty()) {
            return ValidationResult.error("Name cannot be blank");
        }
        if (rawName.charAt(0) <= ' ' || rawName.charAt(rawName.length() - 1) <= ' ') {
            return ValidationResult.error("Name cannot start or end with whitespace");
        }
        if (".".equals(rawName) || "..".equals(rawName)) {
            return ValidationResult.error("Name cannot be '.' or '..'");
        }
        if (rawName.endsWith(".")) {
            return ValidationResult.error("Name cannot end with a dot");
        }
        for (int i = 0; i < rawName.length(); i++) {
            char c = rawName.charAt(i);
            if (c < 0x20 || c == '\0') {
                return ValidationResult.error("Name contains invalid control characters");
            }
            if (c == '/' || c == '\\') {
                return ValidationResult.error("Name cannot contain path separators");
            }
        }
        return ValidationResult.ok(rawName);
    }

    /**
     * Validates a relative path for creating a file or folder (e.g., {@code src/utils/helper.ts})
     * and verifies canonical containment inside {@code parentDir}.
     */
    @NonNull
    public static ValidationResult validateRelativeCreationPath(@Nullable File parentDir, @Nullable String rawInput) {
        if (parentDir == null) {
            return ValidationResult.error("Parent directory is missing");
        }
        if (rawInput == null || rawInput.isEmpty() || rawInput.trim().isEmpty()) {
            return ValidationResult.error("Path cannot be empty");
        }
        if (rawInput.charAt(0) <= ' ' || rawInput.charAt(rawInput.length() - 1) <= ' ') {
            return ValidationResult.error("Path cannot start or end with whitespace");
        }
        for (int i = 0; i < rawInput.length(); i++) {
            char c = rawInput.charAt(i);
            if (c < 0x20 || c == '\0') {
                return ValidationResult.error("Path contains invalid control characters");
            }
            if (c == '\\') {
                return ValidationResult.error("Backslashes are not allowed in paths");
            }
        }
        if (rawInput.startsWith("/") || rawInput.endsWith("/")) {
            return ValidationResult.error("Path cannot start or end with '/'");
        }
        if (rawInput.contains("//")) {
            return ValidationResult.error("Path cannot contain empty segments");
        }

        String[] segments = rawInput.split("/", -1);
        for (String segment : segments) {
            ValidationResult segmentResult = validateSingleName(segment);
            if (!segmentResult.isValid()) {
                return segmentResult;
            }
        }

        String parentCanonical = safeCanonicalPath(parentDir);
        File target = new File(parentDir, rawInput);
        String targetCanonical = safeCanonicalPath(target);
        String prefix = parentCanonical.endsWith(File.separator)
                ? parentCanonical
                : parentCanonical + File.separator;
        if (!targetCanonical.startsWith(prefix)) {
            return ValidationResult.error("Path escapes the parent directory");
        }

        return ValidationResult.ok(rawInput);
    }

    /**
     * Returns true when {@code candidateTarget} points to {@code ancestorDir} itself
     * or lies anywhere underneath it according to canonical paths.
     */
    public static boolean isSameOrDescendant(@Nullable File ancestorDir, @Nullable File candidateTarget) {
        if (ancestorDir == null || candidateTarget == null) {
            return false;
        }
        String ancestorCanonical = stripTrailingSeparator(safeCanonicalPath(ancestorDir));
        String candidateCanonical = stripTrailingSeparator(safeCanonicalPath(candidateTarget));
        if (candidateCanonical.equals(ancestorCanonical)) {
            return true;
        }
        return candidateCanonical.startsWith(ancestorCanonical + File.separator);
    }

    private static String safeCanonicalPath(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException ignored) {
            return file.getAbsolutePath();
        }
    }

    private static String stripTrailingSeparator(@NonNull String path) {
        if (path.length() > 1 && path.endsWith(File.separator)) {
            return path.substring(0, path.length() - 1);
        }
        return path;
    }
}
