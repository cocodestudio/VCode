package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.utils.ColorParser;

import java.util.Objects;

/**
 * Compact record representing an indexed symbol entry for flat-memory segment storage.
 */
public final class IndexSymbolEntry {

    public static final byte KIND_CSS_CLASS = 0;
    public static final byte KIND_CSS_ID = 1;
    public static final byte KIND_HTML_ID = 2;
    public static final byte KIND_HTML_TAG = 3;
    public static final byte KIND_JS_EXPORT = 4;
    public static final byte KIND_JS_CLASS_MEMBER = 5;
    public static final byte KIND_JS_MODULE = 6;
    public static final byte KIND_CSS_VARIABLE = 7;
    public static final byte KIND_JS_GLOBAL = 8;
    public static final byte KIND_TS_TYPE = 9;
    public static final byte KIND_JS_MEMBER = 10;
    public static final byte KIND_JSON_KEY = 11;

    public static final byte FLAG_NONE = 0;
    public static final byte FLAG_DEPRECATED = 1;
    public static final byte FLAG_EXPORTED = 2;
    public static final byte FLAG_ASYNC = 4;
    public static final byte FLAG_STATIC = 8;

    public static final String DETAIL_SEPARATOR = "||";

    private final String key;
    private final String name;
    private final byte kind;
    private final byte flags;
    private final int fileId;
    private final int line;
    private final String detail;
    @Nullable
    private final String docSummary;

    public IndexSymbolEntry(String key, String name, byte kind, byte flags, int fileId, int line, String detail) {
        this(key, name, kind, flags, fileId, line, detail, null);
    }

    public IndexSymbolEntry(String key, String name, byte kind, byte flags, int fileId, int line, String detail, @Nullable String docSummary) {
        this.key = key != null ? key : "";
        this.name = name != null ? name : "";
        this.kind = kind;
        this.flags = flags;
        this.fileId = fileId;
        this.line = line;
        this.detail = detail != null ? detail : "";
        this.docSummary = (docSummary != null && !docSummary.isEmpty()) ? docSummary : extractDocSummary(this.detail);
    }

    public static String formatDetail(String signatureOrOrigin, String inferredTypeOrReturnShape) {
        return formatDetail(signatureOrOrigin, inferredTypeOrReturnShape, null);
    }

    public static String formatDetail(String signatureOrOrigin, String inferredTypeOrReturnShape, @Nullable String docSummary) {
        String sig = signatureOrOrigin != null ? signatureOrOrigin : "";
        String shape = inferredTypeOrReturnShape != null ? inferredTypeOrReturnShape : "";
        String doc = docSummary != null ? docSummary.trim() : "";
        if (shape.isEmpty() && doc.isEmpty()) {
            return sig;
        }
        if (doc.isEmpty()) {
            return sig + DETAIL_SEPARATOR + shape;
        }
        return sig + DETAIL_SEPARATOR + shape + DETAIL_SEPARATOR + doc;
    }

    public static String extractSignature(String detail) {
        if (detail == null || detail.isEmpty()) return "";
        int idx = detail.indexOf(DETAIL_SEPARATOR);
        return idx >= 0 ? detail.substring(0, idx) : detail;
    }

    public static String extractReturnShape(String detail) {
        if (detail == null || detail.isEmpty()) return "";
        int first = detail.indexOf(DETAIL_SEPARATOR);
        if (first < 0) return "";
        int second = detail.indexOf(DETAIL_SEPARATOR, first + DETAIL_SEPARATOR.length());
        if (second >= 0) {
            return detail.substring(first + DETAIL_SEPARATOR.length(), second);
        }
        return detail.substring(first + DETAIL_SEPARATOR.length());
    }

    @Nullable
    public static String extractDocSummary(String detail) {
        if (detail == null || detail.isEmpty()) return null;
        int first = detail.indexOf(DETAIL_SEPARATOR);
        if (first < 0) return null;
        int second = detail.indexOf(DETAIL_SEPARATOR, first + DETAIL_SEPARATOR.length());
        if (second >= 0) {
            String doc = detail.substring(second + DETAIL_SEPARATOR.length()).trim();
            return doc.isEmpty() ? null : doc;
        }
        return null;
    }

    @Nullable
    public String getDocSummary() {
        return docSummary;
    }

    public String getKey() {
        return key;
    }

    public String getName() {
        return name;
    }

    public byte getKind() {
        return kind;
    }

    public byte getFlags() {
        return flags;
    }

    public int getFileId() {
        return fileId;
    }

    public int getLine() {
        return line;
    }

    public String getDetail() {
        return detail;
    }

    public CompletionItem toCompletionItem(String sourceUri) {
        CompletionItem.Type type;
        switch (kind) {
            case KIND_CSS_CLASS:
            case KIND_CSS_ID:
            case KIND_CSS_VARIABLE:
                type = CompletionItem.Type.CSS_VALUE;
                break;
            case KIND_HTML_ID:
                type = CompletionItem.Type.VALUE;
                break;
            case KIND_HTML_TAG:
                type = CompletionItem.Type.TAG;
                break;
            case KIND_JS_EXPORT:
            case KIND_JS_GLOBAL:
                if (detail != null && (detail.startsWith("(") || detail.contains("=>") || detail.contains("function"))) {
                    type = CompletionItem.Type.FUNCTION;
                } else {
                    type = CompletionItem.Type.VALUE;
                }
                break;
            case KIND_JS_CLASS_MEMBER:
            case KIND_JS_MEMBER:
                if (detail != null && (detail.startsWith("(") || detail.contains("method") || detail.contains("=>") || detail.contains("function"))) {
                    type = CompletionItem.Type.FUNCTION;
                } else {
                    type = CompletionItem.Type.VALUE;
                }
                break;
            case KIND_TS_TYPE:
                type = CompletionItem.Type.KEYWORD;
                break;
            case KIND_JSON_KEY:
                type = CompletionItem.Type.JSON_KEY;
                break;
            case KIND_JS_MODULE:
                type = CompletionItem.Type.FILE;
                break;
            default:
                type = CompletionItem.Type.VALUE;
                break;
        }

        String displayDetail = extractSignature(detail);
        String shape = extractReturnShape(detail);
        if (displayDetail.isEmpty()) {
            displayDetail = shape;
        }

        CompletionItem item;
        if (sourceUri != null && !sourceUri.isEmpty()) {
            item = new CompletionItem(name, name, displayDetail, type, 0, sourceUri);
        } else {
            item = new CompletionItem(name, name, displayDetail, type, 0);
        }
        applyNormalizedPresentation(item, displayDetail, shape, sourceUri);
        if (docSummary != null && !docSummary.isEmpty()) {
            item.setDoc(docSummary);
        }
        return item;
    }

    private void applyNormalizedPresentation(CompletionItem item,
                                             String displayDetail,
                                             String shape,
                                             @Nullable String sourceUri) {
        switch (kind) {
            case KIND_CSS_CLASS:
                CompletionPresentationNormalizer.applyKind(item, "css.class");
                break;
            case KIND_CSS_ID:
                CompletionPresentationNormalizer.applyKind(item, "css.id");
                break;
            case KIND_CSS_VARIABLE:
                if (displayDetail != null && !displayDetail.isEmpty()) {
                    Integer parsed = ColorParser.parse(displayDetail);
                    if (parsed != null) {
                        item.setCustomColor(parsed);
                    }
                    CompletionPresentationNormalizer.applyOrigin(item, null, displayDetail);
                } else {
                    CompletionPresentationNormalizer.applyKind(item, "css.customProperty");
                }
                break;
            case KIND_HTML_ID:
                CompletionPresentationNormalizer.applyKind(item, "html.id");
                break;
            case KIND_HTML_TAG:
                CompletionPresentationNormalizer.applyKind(item, "html.tag");
                break;
            case KIND_JS_EXPORT: {
                String relPath = SymbolKey.extractPath(key);
                if ((relPath == null || relPath.isEmpty()) && sourceUri != null && !sourceUri.isEmpty()) {
                    relPath = sourceUri;
                }
                String inline = resolveInlineHint(displayDetail, shape);
                if (relPath != null && !relPath.isEmpty()) {
                    CompletionPresentationNormalizer.applyPathOrigin(item, inline, relPath);
                } else {
                    CompletionPresentationNormalizer.applyInlineAndKind(item, inline, "js.export");
                }
                break;
            }
            case KIND_JS_GLOBAL: {
                String relPath = SymbolKey.extractPath(key);
                String inline = resolveInlineHint(displayDetail, shape);
                if (relPath != null && !relPath.isEmpty()) {
                    CompletionPresentationNormalizer.applyPathOrigin(item, inline, relPath);
                } else {
                    CompletionPresentationNormalizer.applyInlineAndKind(item, inline, "js.global");
                }
                break;
            }
            case KIND_JS_CLASS_MEMBER: {
                String className = extractClassNameFromKey(key);
                boolean isFn = item.getType() == CompletionItem.Type.FUNCTION;
                String inline = isFn ? "()" : null;
                if (className != null && !className.isEmpty()) {
                    CompletionPresentationNormalizer.applyOrigin(item, inline, className);
                } else {
                    CompletionPresentationNormalizer.applyInlineAndKind(item, inline, isFn ? "js.method" : "js.property");
                }
                break;
            }
            case KIND_JS_MEMBER: {
                boolean isFn = item.getType() == CompletionItem.Type.FUNCTION;
                String inline = resolveInlineHint(displayDetail, shape);
                if (inline == null && isFn) inline = "()";
                CompletionPresentationNormalizer.applyInlineAndKind(item, inline, isFn ? "js.method" : "js.property");
                break;
            }
            case KIND_TS_TYPE:
                CompletionPresentationNormalizer.applyKind(item, "js.type");
                break;
            case KIND_JSON_KEY:
                CompletionPresentationNormalizer.applyKind(item, "json.key");
                break;
            case KIND_JS_MODULE:
                CompletionPresentationNormalizer.applyKind(item, "js.module");
                break;
            default:
                CompletionPresentationNormalizer.applyKind(item, "js.variable");
                break;
        }
    }

    @Nullable
    private String resolveInlineHint(String displayDetail, String shape) {
        if (displayDetail != null && displayDetail.startsWith("(")) {
            return CompletionPresentationNormalizer.extractInlineParams(displayDetail, name);
        }
        if (shape != null && !shape.isEmpty()) {
            return ": " + shape;
        }
        return null;
    }

    @Nullable
    private static String extractClassNameFromKey(@Nullable String key) {
        if (key == null || !key.startsWith(SymbolKey.PREFIX_JS_CLASS)) return null;
        int start = SymbolKey.PREFIX_JS_CLASS.length();
        int dot = key.indexOf('.', start);
        return dot > start ? key.substring(start, dot) : null;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        IndexSymbolEntry that = (IndexSymbolEntry) o;
        return kind == that.kind &&
                flags == that.flags &&
                fileId == that.fileId &&
                line == that.line &&
                key.equals(that.key) &&
                name.equals(that.name) &&
                detail.equals(that.detail);
    }

    @Override
    public int hashCode() {
        return Objects.hash(key, name, kind, flags, fileId, line, detail);
    }
}
