package com.cocode.vcode.ide.utils;

import com.cocode.vcode.ide.core.console.ConsoleScript;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Injects browser import maps and the preview console bridge into HTML documents
 * without duplicating existing tags or breaking headless HTML fragments.
 */
public final class PreviewHtmlInjector {

    private static final Pattern DOCTYPE_PATTERN = Pattern.compile("<!DOCTYPE\\s+html[^>]*>", Pattern.CASE_INSENSITIVE);

    private PreviewHtmlInjector() {
    }

    @NonNull
    public static String injectPreviewScripts(@Nullable String html, @Nullable File projectRoot) {
        String source = html != null ? html : "";
        boolean hasConsoleBridge = source.contains("window.__vcode_console_injected__");
        boolean hasImportMap = source.contains("type=\"importmap\"")
                || source.contains("type='importmap'")
                || containsImportMapTag(source);

        if (hasConsoleBridge && hasImportMap) {
            return source;
        }

        StringBuilder injection = new StringBuilder();
        if (!hasImportMap) {
            String importMapJson = ImportMapResolver.buildImportMapJson(projectRoot);
            injection.append("<script type=\"importmap\">\n")
                    .append(importMapJson)
                    .append("\n</script>\n");
        }
        if (!hasConsoleBridge) {
            injection.append("<script>")
                    .append(ConsoleScript.INJECTION_SCRIPT)
                    .append("</script>\n");
        }

        int insertIndex = findOpeningHeadTagEnd(source);
        if (insertIndex < 0) {
            Matcher doctypeMatcher = DOCTYPE_PATTERN.matcher(source);
            if (doctypeMatcher.find()) {
                insertIndex = doctypeMatcher.end();
                if (insertIndex < source.length() && source.charAt(insertIndex) == '\r') insertIndex++;
                if (insertIndex < source.length() && source.charAt(insertIndex) == '\n') insertIndex++;
            } else {
                insertIndex = 0;
            }
        }
        return source.substring(0, insertIndex) + injection + source.substring(insertIndex);
    }

    private static int findOpeningHeadTagEnd(@NonNull String html) {
        int len = html.length();
        int i = 0;
        while (i < len) {
            int lt = html.indexOf('<', i);
            if (lt < 0) return -1;
            if (html.regionMatches(lt, "<!--", 0, 4)) {
                int commentEnd = html.indexOf("-->", lt + 4);
                if (commentEnd < 0) return -1;
                i = commentEnd + 3;
                continue;
            }
            if (lt + 5 <= len && html.regionMatches(true, lt, "<head", 0, 5)) {
                if (lt + 5 == len) return -1;
                char next = html.charAt(lt + 5);
                if (next == '>' || next == '/' || Character.isWhitespace(next)) {
                    int cursor = lt + 5;
                    char quote = 0;
                    while (cursor < len) {
                        char c = html.charAt(cursor);
                        if (quote != 0) {
                            if (c == quote) quote = 0;
                        } else if (c == '"' || c == '\'') {
                            quote = c;
                        } else if (c == '>') {
                            return cursor + 1;
                        }
                        cursor++;
                    }
                    return -1;
                }
            }
            i = lt + 1;
        }
        return -1;
    }

    private static boolean containsImportMapTag(@NonNull String html) {
        String lower = html.toLowerCase(Locale.ROOT);
        return lower.contains("type=\"importmap\"") || lower.contains("type='importmap'");
    }
}
