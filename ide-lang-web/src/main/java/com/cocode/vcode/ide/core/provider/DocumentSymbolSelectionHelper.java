package com.cocode.vcode.ide.core.provider;

import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

/**
 * Resolves {@code selectionRange} spans (identifier, tag name, selector, key, or heading text)
 * inside a symbol's full {@code range}, falling back to {@code fullRange} when no narrower
 * token match exists.
 */
final class DocumentSymbolSelectionHelper {

    private DocumentSymbolSelectionHelper() {
    }

    @NonNull
    static LspRange findIdentifierSelectionRange(@NonNull TextSnapshot snapshot,
                                                 @NonNull LspRange fullRange,
                                                 @Nullable String identifier) {
        if (identifier == null || identifier.isEmpty()) {
            return fullRange;
        }
        String text = snapshot.getText();
        int start = clamp(snapshot.toOffset(fullRange.start), 0, text.length());
        int end = clamp(snapshot.toOffset(fullRange.end), start, text.length());
        if (start >= end) {
            return fullRange;
        }

        int searchFrom = start;
        int len = identifier.length();
        while (searchFrom + len <= end) {
            int idx = text.indexOf(identifier, searchFrom);
            if (idx < 0 || idx + len > end) {
                break;
            }
            boolean leftBoundary = idx == start || !Character.isJavaIdentifierPart(text.charAt(idx - 1));
            boolean rightBoundary = (idx + len == end) || !Character.isJavaIdentifierPart(text.charAt(idx + len));
            if (leftBoundary && rightBoundary) {
                return snapshot.toRange(idx, idx + len);
            }
            searchFrom = idx + 1;
        }
        return fullRange;
    }

    @NonNull
    static LspRange findTagSelectionRange(@NonNull TextSnapshot snapshot,
                                          @NonNull LspRange fullRange,
                                          @Nullable String tagName) {
        if (tagName == null || tagName.isEmpty()) {
            return fullRange;
        }
        String cleanTag = tagName;
        if (cleanTag.startsWith("<") && cleanTag.endsWith(">") && cleanTag.length() > 2) {
            cleanTag = cleanTag.substring(1, cleanTag.length() - 1);
        }
        if (cleanTag.isEmpty()) {
            return fullRange;
        }

        String text = snapshot.getText();
        int start = clamp(snapshot.toOffset(fullRange.start), 0, text.length());
        int end = clamp(snapshot.toOffset(fullRange.end), start, text.length());
        if (start >= end) {
            return fullRange;
        }

        int lt = text.indexOf('<', start);
        if (lt >= 0 && lt + 1 + cleanTag.length() <= end) {
            int nameStart = lt + 1;
            if (text.regionMatches(true, nameStart, cleanTag, 0, cleanTag.length())) {
                return snapshot.toRange(nameStart, nameStart + cleanTag.length());
            }
        }
        return findSubstringSelectionRange(snapshot, fullRange, cleanTag);
    }

    @NonNull
    static LspRange findSubstringSelectionRange(@NonNull TextSnapshot snapshot,
                                                @NonNull LspRange fullRange,
                                                @Nullable String target) {
        if (target == null || target.isEmpty()) {
            return fullRange;
        }
        String text = snapshot.getText();
        int start = clamp(snapshot.toOffset(fullRange.start), 0, text.length());
        int end = clamp(snapshot.toOffset(fullRange.end), start, text.length());
        if (start >= end) {
            return fullRange;
        }

        int idx = text.indexOf(target, start);
        if (idx >= start && idx + target.length() <= end) {
            return snapshot.toRange(idx, idx + target.length());
        }
        return fullRange;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
