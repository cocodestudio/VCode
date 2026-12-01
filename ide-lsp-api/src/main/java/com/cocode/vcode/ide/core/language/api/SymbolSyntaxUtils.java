package com.cocode.vcode.ide.core.language.api;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java identifier, CSS selector, string quoting, and offset utilities shared across
 * language symbol extractors, autocomplete engines, and index components.
 */
public final class SymbolSyntaxUtils {

    private SymbolSyntaxUtils() {
    }

    public static boolean isValidCssClassName(@Nullable String name) {
        if (name == null || name.isEmpty()) return false;
        char first = name.charAt(0);
        if (Character.isDigit(first)) return false;
        if (first == '-' && (name.length() == 1 || Character.isDigit(name.charAt(1)))) {
            return false;
        }
        if (name.endsWith("-")) return false;
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch != '_' && ch != '-' && !Character.isLetterOrDigit(ch) && ch < 128) {
                return false;
            }
        }
        return !isKnownUnitOrExtension(name);
    }

    public static boolean isValidCssId(@Nullable String name) {
        if (!isValidCssClassName(name)) return false;
        return !isHexColorToken(name);
    }

    public static boolean isValidHtmlId(@Nullable String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.startsWith("#")) {
            name = name.substring(1).trim();
            if (name.isEmpty()) return false;
        }
        for (int i = 0; i < name.length(); i++) {
            if (Character.isWhitespace(name.charAt(i))) return false;
        }
        return !isHexColorToken(name);
    }

    public static boolean isValidJsIdentifier(@Nullable String name) {
        if (name == null || name.isEmpty()) return false;
        char first = name.charAt(0);
        if (!Character.isJavaIdentifierStart(first) && first != '$') return false;
        for (int i = 1; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (!Character.isJavaIdentifierPart(ch) && ch != '$') return false;
        }
        return !isJsReservedWord(name);
    }

    public static boolean isJsReservedWord(@Nullable String word) {
        if (word == null) return false;
        switch (word) {
            case "break": case "case": case "catch": case "class": case "const": case "continue":
            case "debugger": case "default": case "delete": case "do": case "else": case "export":
            case "extends": case "finally": case "for": case "function": case "if": case "import":
            case "in": case "instanceof": case "new": case "return": case "super": case "switch":
            case "this": case "throw": case "try": case "typeof": case "var": case "void":
            case "while": case "with": case "yield": case "let": case "static": case "enum":
            case "await": case "null": case "true": case "false": case "undefined": case "NaN":
            case "Infinity":
                return true;
            default:
                return false;
        }
    }

    public static boolean isKnownUnitOrExtension(@Nullable String name) {
        if (name == null || name.length() > 5) return false;
        switch (name.toLowerCase(Locale.US)) {
            case "px": case "cm": case "mm": case "q": case "in": case "pt": case "pc":
            case "em": case "rem": case "ex": case "ch": case "cap": case "ic": case "lh":
            case "rlh": case "vh": case "vw": case "vi": case "vb": case "vmin": case "vmax":
            case "dvh": case "dvw": case "dvi": case "dvb": case "lvh": case "lvw": case "lvi":
            case "lvb": case "svh": case "svw": case "svi": case "svb": case "cqw": case "cqh":
            case "cqi": case "cqb": case "cqmin": case "cqmax": case "deg": case "grad":
            case "rad": case "turn": case "s": case "ms": case "hz": case "khz": case "dpi":
            case "dpcm": case "dppx": case "fr":
            case "png": case "jpg": case "jpeg": case "gif": case "svg": case "webp":
            case "css": case "scss": case "less": case "html": case "htm": case "js":
            case "jsx": case "ts": case "tsx": case "mjs": case "cjs": case "json":
                return true;
            default:
                return false;
        }
    }

    private static boolean isHexColorToken(@NonNull String name) {
        int len = name.length();
        if (len != 3 && len != 4 && len != 6 && len != 8) return false;
        for (int i = 0; i < len; i++) {
            char ch = name.charAt(i);
            boolean hex = (ch >= '0' && ch <= '9')
                    || (ch >= 'a' && ch <= 'f')
                    || (ch >= 'A' && ch <= 'F');
            if (!hex) return false;
        }
        return true;
    }

    @NonNull
    public static String stripQuotes(@Nullable String str) {
        if (str == null || str.length() < 2) return str != null ? str : "";
        char first = str.charAt(0);
        char last = str.charAt(str.length() - 1);
        if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
            return str.substring(1, str.length() - 1);
        }
        return str;
    }

    public static int computeLineNumber(@Nullable String text, int offset) {
        if (text == null || offset <= 0) return 1;
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') line++;
        }
        return line;
    }

    @NonNull
    public static LspPosition offsetToPosition(@NonNull String text, int offset) {
        int line = 0;
        int lastNewline = -1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lastNewline = i;
            }
        }
        int character = limit - lastNewline - 1;
        return new LspPosition(line, Math.max(0, character));
    }

    public static int indexOfIgnoreCase(@Nullable String haystack, @Nullable String needle, int from) {
        if (haystack == null || needle == null) return -1;
        int hLen = haystack.length();
        int nLen = needle.length();
        if (from >= hLen || nLen == 0) return -1;
        for (int i = Math.max(0, from); i <= hLen - nLen; i++) {
            boolean match = true;
            for (int j = 0; j < nLen; j++) {
                if (Character.toLowerCase(haystack.charAt(i + j)) != Character.toLowerCase(needle.charAt(j))) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    public static void addOrMergeJsSymbol(@NonNull Map<String, CompletionItem> result,
                                          @Nullable String key,
                                          @NonNull String label,
                                          @NonNull String insertText,
                                          @Nullable String origin,
                                          @NonNull CompletionItem.Type type) {
        if (key == null || key.isEmpty() || !isValidJsIdentifier(key)) {
            return;
        }
        CompletionItem existing = result.get(key);
        if (existing != null) {
            String existingOrigin = existing.getDetail();
            if (existingOrigin != null && origin != null && !existingOrigin.contains(origin)) {
                CompletionPresentationNormalizer.applyOrigin(existing, null, existingOrigin + ", " + origin);
            }
        } else {
            CompletionItem item = new CompletionItem(label, insertText, "", type, 0);
            if (origin != null && !origin.isEmpty()) {
                CompletionPresentationNormalizer.applyOrigin(item, null, origin);
            } else {
                CompletionPresentationNormalizer.applyKind(item, "js.global");
            }
            result.put(key, item);
        }
    }
}
