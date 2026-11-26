package com.cocode.vcode.ide.core.autocomplete;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.data.repository.ProjectRepository;

import java.io.File;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Utility for resolving relative module paths and creating or updating
 * import declarations when accepting auto-import completion suggestions.
 */
public final class AutoImportHelper {

    private static final Pattern IMPORT_STMT_PATTERN = Pattern.compile(
            "(?m)^[ \t]*import(?:[ \t]+type)?[ \t]+([\\s\\S]*?)[ \t]+from[ \t]+['\"]([^'\"]+)['\"][ \t]*;?"
    );

    private AutoImportHelper() {
    }

    /**
     * Computes the relative import specifier (e.g. "./utils/math" or "../components/Button")
     * from the current file to the target file.
     */
    public static String computeRelativeImportSpecifier(@Nullable File currentFile, @Nullable String targetRelPath, @Nullable String projectRootStr) {
        if (targetRelPath == null || targetRelPath.isEmpty()) return "";
        String cleanTarget = targetRelPath.replace('\\', '/');

        if (currentFile == null) {
            if (cleanTarget.startsWith("./") || cleanTarget.startsWith("../")) {
                return stripJsTsExtension(cleanTarget);
            }
            if (!cleanTarget.contains("/")) {
                return cleanTarget;
            }
            return "./" + stripJsTsExtension(cleanTarget);
        }

        File projectRoot = projectRootStr != null ? new File(projectRootStr) : ProjectRepository.findProjectRoot(currentFile);
        if (projectRoot == null) {
            if (cleanTarget.startsWith("./") || cleanTarget.startsWith("../")) {
                return stripJsTsExtension(cleanTarget);
            }
            return "./" + stripJsTsExtension(cleanTarget);
        }

        File targetFile = new File(projectRoot, cleanTarget);
        File baseDir = currentFile.getParentFile();
        if (baseDir == null) {
            return "./" + stripJsTsExtension(cleanTarget);
        }

        String rel = PathAutoCompleteEngine.getRelativePath(baseDir, targetFile);
        if (rel == null || rel.isEmpty()) {
            return "./" + stripJsTsExtension(cleanTarget);
        }
        rel = rel.replace('\\', '/');
        if (!rel.startsWith("./") && !rel.startsWith("../")) {
            rel = "./" + rel;
        }
        return stripJsTsExtension(rel);
    }

    /**
     * Strips JavaScript/TypeScript file extensions (.js, .ts, .mjs, .cjs) while preserving asset extensions.
     */
    public static String stripJsTsExtension(String path) {
        if (path == null) return "";
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) {
            int dot = path.lastIndexOf('.');
            return dot > 0 ? path.substring(0, dot) : path;
        }
        return path;
    }

    private static String normalizeModulePath(String path) {
        if (path == null) return "";
        String clean = path.trim().replace('\\', '/');
        if (clean.startsWith("\"") || clean.startsWith("'")) {
            clean = clean.substring(1);
        }
        if (clean.endsWith("\"") || clean.endsWith("'")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return stripJsTsExtension(clean);
    }

    private static boolean pathsMatch(String existingPath, String targetPath) {
        String n1 = normalizeModulePath(existingPath);
        String n2 = normalizeModulePath(targetPath);
        if (n1.equals(n2)) return true;
        if (n1.startsWith("./") && n2.equals(n1.substring(2))) return true;
        if (n2.startsWith("./") && n1.equals(n2.substring(2))) return true;
        return false;
    }

    /**
     * Generates a {@link TextEdit} to insert or update the import statement for {@code symbolName}
     * from {@code autoImportPath} in {@code documentText}.
     *
     * @return the {@link TextEdit} or {@code null} if {@code symbolName} is already imported.
     */
    @Nullable
    public static TextEdit computeAutoImportEdit(
            @Nullable String documentText,
            @NonNull String autoImportPath,
            @NonNull String symbolName,
            @Nullable File currentFile) {
        if (documentText == null) documentText = "";
        String cleanSymbol = symbolName.trim();
        if (cleanSymbol.isEmpty()) return null;

        String rootStr = null;
        if (currentFile != null) {
            File root = ProjectRepository.findProjectRoot(currentFile);
            if (root != null) {
                rootStr = root.getAbsolutePath();
            } else if (com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().getProjectRoot() != null) {
                rootStr = com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().getProjectRoot();
            }
        } else if (com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().getProjectRoot() != null) {
            rootStr = com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().getProjectRoot();
        }
        String importSpecifier = computeRelativeImportSpecifier(currentFile, autoImportPath, rootStr);
        if (importSpecifier.isEmpty()) {
            importSpecifier = autoImportPath;
        }

        // Case A: Scan for existing import matching this module
        Matcher matcher = IMPORT_STMT_PATTERN.matcher(documentText);
        while (matcher.find()) {
            String existingMod = matcher.group(2);
            if (pathsMatch(existingMod, importSpecifier) || pathsMatch(existingMod, autoImportPath)) {
                String clause = matcher.group(1);
                int clauseStart = matcher.start(1);
                int braceOpen = clause.indexOf('{');
                int braceClose = clause.lastIndexOf('}');

                if (braceOpen >= 0 && braceClose > braceOpen) {
                    String inside = clause.substring(braceOpen + 1, braceClose);
                    for (String part : inside.split(",")) {
                        String clean = part.trim();
                        if (clean.contains(" as ")) {
                            clean = clean.split("\\s+as\\s+")[0].trim();
                        }
                        if (clean.equals(cleanSymbol)) {
                            return null;
                        }
                    }

                    int absBraceClose = clauseStart + braceClose;
                    int p = absBraceClose - 1;
                    while (p >= clauseStart + braceOpen + 1 && Character.isWhitespace(documentText.charAt(p))) {
                        p--;
                    }

                    char lastChar = p >= 0 ? documentText.charAt(p) : '{';
                    int replaceStart = p + 1;
                    int replaceEnd = absBraceClose + 1;

                    String replacementText;
                    if (lastChar == '{' || lastChar == ',') {
                        replacementText = " " + cleanSymbol + " }";
                    } else {
                        replacementText = ", " + cleanSymbol + " }";
                    }

                    LspPosition startPos = offsetToPosition(documentText, replaceStart);
                    LspPosition endPos = offsetToPosition(documentText, replaceEnd);
                    return new TextEdit(new LspRange(startPos, endPos), replacementText);
                } else if (!clause.contains("*") && !clause.contains("{")) {
                    int clauseEnd = clauseStart + clause.trim().length();
                    LspPosition pos = offsetToPosition(documentText, clauseEnd);
                    return new TextEdit(new LspRange(pos, pos), ", { " + cleanSymbol + " }");
                }
            }
        }

        // Case B: New Import Statement
        int lastImportEndOffset = -1;
        matcher.reset();
        while (matcher.find()) {
            int end = matcher.end();
            if (end < documentText.length() && documentText.charAt(end) == '\r') end++;
            if (end < documentText.length() && documentText.charAt(end) == '\n') end++;
            lastImportEndOffset = end;
        }

        int insertOffset = lastImportEndOffset >= 0 ? lastImportEndOffset : 0;
        String lineEnding = documentText.contains("\r\n") ? "\r\n" : "\n";
        String importLine = "import { " + cleanSymbol + " } from '" + importSpecifier + "';" + lineEnding;

        LspPosition insertPos = offsetToPosition(documentText, insertOffset);
        return new TextEdit(new LspRange(insertPos, insertPos), importLine);
    }

    public static String applyAutoImportToString(String documentText, String autoImportPath, String symbolName, File currentFile) {
        TextEdit edit = computeAutoImportEdit(documentText, autoImportPath, symbolName, currentFile);
        if (edit == null) return documentText;
        return applyEditToString(documentText, edit);
    }

    public static String applyEditToString(String text, TextEdit edit) {
        if (text == null || edit == null || edit.range == null) return text;
        int start = positionToOffset(text, edit.range.start);
        int end = positionToOffset(text, edit.range.end);
        if (start < 0 || end < start || end > text.length()) return text;
        return text.substring(0, start) + edit.newText + text.substring(end);
    }

    public static LspPosition offsetToPosition(String text, int offset) {
        if (text == null || offset <= 0) return new LspPosition(0, 0);
        int line = 0;
        int lastLineStart = 0;
        int len = Math.min(offset, text.length());
        for (int i = 0; i < len; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lastLineStart = i + 1;
            }
        }
        return new LspPosition(line, len - lastLineStart);
    }

    public static int positionToOffset(String text, LspPosition pos) {
        if (text == null || pos == null || pos.line < 0 || pos.character < 0) return 0;
        int curLine = 0;
        int lineStart = 0;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (curLine == pos.line) {
                return Math.min(len, lineStart + pos.character);
            }
            if (text.charAt(i) == '\n') {
                curLine++;
                lineStart = i + 1;
            }
        }
        if (curLine == pos.line) {
            return Math.min(len, lineStart + pos.character);
        }
        return len;
    }
}

