package com.cocode.vcode.ide.core.lsp.presentation;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemLabelDetails;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

/**
 * Standardizes {@link CompletionItemLabelDetails} ({@code detail} inline hint and {@code description}
 * right-aligned origin/kind tag) and {@link CompletionItem#detail} from {@code completion_presentation.json}.
 */
public final class CompletionPresentationNormalizer {

    private static final char ELLIPSIS = '\u2026';

    private CompletionPresentationNormalizer() {
    }

    @NonNull
    public static CompletionItemLabelDetails forKindKey(@NonNull String kindKey) {
        return forKindKey(null, kindKey);
    }

    @NonNull
    public static CompletionItemLabelDetails forKindKey(@Nullable String label, @NonNull String kindKey) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        return build(cfg, label, null, cfg.getKindLabel(kindKey));
    }

    @NonNull
    public static CompletionItemLabelDetails withInlineAndKind(@Nullable String inline, @NonNull String kindKey) {
        return withInlineAndKind(null, inline, kindKey);
    }

    @NonNull
    public static CompletionItemLabelDetails withInlineAndKind(@Nullable String label,
                                                               @Nullable String inline,
                                                               @NonNull String kindKey) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        return build(cfg, label, inline, cfg.getKindLabel(kindKey));
    }

    @NonNull
    public static CompletionItemLabelDetails withOrigin(@Nullable String inline, @Nullable String compactOrigin) {
        return withOrigin(null, inline, compactOrigin);
    }

    @NonNull
    public static CompletionItemLabelDetails withOrigin(@Nullable String label,
                                                        @Nullable String inline,
                                                        @Nullable String compactOrigin) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        return build(cfg, label, inline, compactOrigin);
    }

    @NonNull
    public static CompletionItemLabelDetails withAutoImport(@Nullable String inline, @Nullable String relPath) {
        return withAutoImport(null, inline, relPath);
    }

    @NonNull
    public static CompletionItemLabelDetails withAutoImport(@Nullable String label,
                                                            @Nullable String inline,
                                                            @Nullable String relPath) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        String compact = compactPathOrigin(relPath, cfg.getMaxDescriptionChars());
        String desc = compact.isEmpty() ? "" : cfg.getAutoImportPrefix() + compact;
        return build(cfg, label, inline, desc);
    }

    @NonNull
    public static CompletionItem applyKind(@NonNull CompletionItem item, @NonNull String kindKey) {
        return applyInlineAndKind(item, null, kindKey);
    }

    @NonNull
    public static CompletionItem applyInlineAndKind(@NonNull CompletionItem item,
                                                    @Nullable String inlineDetail,
                                                    @NonNull String kindKey) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        CompletionItemLabelDetails details = build(cfg, item.getLabel(), inlineDetail, cfg.getKindLabel(kindKey));
        return applyDetails(item, details);
    }

    @NonNull
    public static CompletionItem applyOrigin(@NonNull CompletionItem item,
                                             @Nullable String inlineDetail,
                                             @Nullable String rawOrigin) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        CompletionItemLabelDetails details = build(cfg, item.getLabel(), inlineDetail, rawOrigin);
        return applyDetails(item, details);
    }

    @NonNull
    public static CompletionItem applyPathOrigin(@NonNull CompletionItem item,
                                                 @Nullable String inlineDetail,
                                                 @Nullable String relPath) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        String compact = compactPathOrigin(relPath, cfg.getMaxDescriptionChars());
        CompletionItemLabelDetails details = build(cfg, item.getLabel(), inlineDetail, compact);
        return applyDetails(item, details);
    }

    @NonNull
    public static CompletionItem applyAutoImport(@NonNull CompletionItem item,
                                                 @Nullable String inlineDetail,
                                                 @Nullable String relPath) {
        CompletionPresentationConfig cfg = CompletionPresentationConfig.getInstance();
        String prefix = cfg.getAutoImportPrefix();
        int pathBudget = Math.max(6, cfg.getMaxDescriptionChars() - prefix.length());
        String compact = compactPathOrigin(relPath, pathBudget);
        String desc = compact.isEmpty() ? cfg.getKindLabel("js.export") : prefix + compact;
        CompletionItemLabelDetails details = build(cfg, item.getLabel(), inlineDetail, desc);
        return applyDetails(item, details);
    }

    @NonNull
    public static CompletionItem applyDetails(@NonNull CompletionItem item,
                                              @NonNull CompletionItemLabelDetails details) {
        item.setLabelDetails(details);
        item.setDetail(details.description);
        return item;
    }

    @NonNull
    public static String compactPathOrigin(@Nullable String relPath) {
        return compactPathOrigin(relPath, CompletionPresentationConfig.getInstance().getMaxDescriptionChars());
    }

    @NonNull
    public static String compactPathOrigin(@Nullable String relPath, int maxChars) {
        if (relPath == null) return "";
        String normalized = relPath.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty()) return "";
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        int lastSlash = normalized.lastIndexOf('/');
        if (lastSlash <= 0) {
            return truncateStart(normalized, maxChars);
        }
        String fileName = normalized.substring(lastSlash + 1);
        int prevSlash = normalized.lastIndexOf('/', lastSlash - 1);
        if (prevSlash >= 0) {
            String twoSegments = normalized.substring(prevSlash + 1);
            if (twoSegments.length() <= maxChars) {
                return twoSegments;
            }
        }
        if (fileName.length() + 2 <= maxChars) {
            return truncateStart(normalized, maxChars);
        }
        return truncateEnd(fileName, maxChars);
    }

    @NonNull
    public static String compactParentDir(@Nullable String relPath) {
        if (relPath == null) return "";
        String normalized = relPath.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        int lastSlash = normalized.lastIndexOf('/');
        if (lastSlash <= 0) {
            return "";
        }
        String parent = normalized.substring(0, lastSlash);
        int maxChars = CompletionPresentationConfig.getInstance().getMaxDescriptionChars();
        return parent.length() <= maxChars ? parent : truncateStart(parent, maxChars);
    }

    /**
     * Extracts a compact parameter list such as {@code (id)} or {@code (...items)} from a
     * signature string, dropping verbose return types or leading identifier prefixes.
     */
    @NonNull
    public static String extractInlineParams(@Nullable String signature, @Nullable String label) {
        if (signature == null) return "";
        String trimmed = signature.trim();
        if (trimmed.isEmpty()) return "";
        if (label != null && !label.isEmpty() && trimmed.startsWith(label)) {
            trimmed = trimmed.substring(label.length()).trim();
        }
        int openIdx = trimmed.indexOf('(');
        if (openIdx >= 0) {
            int depth = 0;
            int closeIdx = -1;
            for (int i = openIdx; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') {
                    depth--;
                    if (depth == 0) {
                        closeIdx = i;
                        break;
                    }
                }
            }
            if (closeIdx > openIdx) {
                return trimmed.substring(openIdx, closeIdx + 1).replaceAll("\\s+", " ").trim();
            }
        }
        return trimmed;
    }

    @NonNull
    public static String formatKindLabel(@NonNull String kindKey) {
        return CompletionPresentationConfig.getInstance().getKindLabel(kindKey);
    }

    @NonNull
    static CompletionItemLabelDetails build(@NonNull CompletionPresentationConfig cfg,
                                            @Nullable String label,
                                            @Nullable String rawInline,
                                            @Nullable String rawDescription) {
        String inline = sanitizeInline(rawInline, label);
        inline = truncateEnd(inline, cfg.getMaxInlineDetailChars());

        String desc = rawDescription != null ? rawDescription.trim() : "";
        if (cfg.isSuppressWhenEqualsLabel() && label != null && !label.isEmpty()
                && desc.equalsIgnoreCase(label.trim())) {
            desc = "";
        }
        desc = truncateEnd(desc, cfg.getMaxDescriptionChars());
        return new CompletionItemLabelDetails(inline, desc);
    }

    @NonNull
    private static String sanitizeInline(@Nullable String rawInline, @Nullable String label) {
        if (rawInline == null) return "";
        String cleaned = rawInline.replace('\n', ' ').replace('\r', ' ').trim();
        if (cleaned.isEmpty()) return "";
        if (label != null && !label.isEmpty() && cleaned.equalsIgnoreCase(label.trim())) {
            return "";
        }
        return cleaned;
    }

    @NonNull
    public static String truncateEnd(@NonNull String text, int maxChars) {
        if (text.length() <= maxChars) return text;
        if (maxChars <= 1) return text.substring(0, Math.max(0, maxChars));
        return text.substring(0, maxChars - 1) + ELLIPSIS;
    }

    @NonNull
    public static String truncateStart(@NonNull String text, int maxChars) {
        if (text.length() <= maxChars) return text;
        if (maxChars <= 1) return text.substring(Math.max(0, text.length() - maxChars));
        return ELLIPSIS + text.substring(text.length() - (maxChars - 1));
    }
}
