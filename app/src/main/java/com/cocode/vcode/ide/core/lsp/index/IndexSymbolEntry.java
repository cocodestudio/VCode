package com.cocode.vcode.ide.core.lsp.index;

import com.cocode.vcode.ide.core.model.CompletionItem;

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

    public IndexSymbolEntry(String key, String name, byte kind, byte flags, int fileId, int line, String detail) {
        this.key = key != null ? key : "";
        this.name = name != null ? name : "";
        this.kind = kind;
        this.flags = flags;
        this.fileId = fileId;
        this.line = line;
        this.detail = detail != null ? detail : "";
    }

    public static String formatDetail(String signatureOrOrigin, String inferredTypeOrReturnShape) {
        String sig = signatureOrOrigin != null ? signatureOrOrigin : "";
        String shape = inferredTypeOrReturnShape != null ? inferredTypeOrReturnShape : "";
        if (shape.isEmpty()) {
            return sig;
        }
        return sig + DETAIL_SEPARATOR + shape;
    }

    public static String extractSignature(String detail) {
        if (detail == null || detail.isEmpty()) return "";
        int idx = detail.indexOf(DETAIL_SEPARATOR);
        return idx >= 0 ? detail.substring(0, idx) : detail;
    }

    public static String extractReturnShape(String detail) {
        if (detail == null || detail.isEmpty()) return "";
        int idx = detail.indexOf(DETAIL_SEPARATOR);
        return idx >= 0 ? detail.substring(idx + DETAIL_SEPARATOR.length()) : "";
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
        if (displayDetail.isEmpty()) {
            displayDetail = extractReturnShape(detail);
        }

        if (sourceUri != null && !sourceUri.isEmpty()) {
            return new CompletionItem(name, name, displayDetail, type, 0, sourceUri);
        } else {
            return new CompletionItem(name, name, displayDetail, type, 0);
        }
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
