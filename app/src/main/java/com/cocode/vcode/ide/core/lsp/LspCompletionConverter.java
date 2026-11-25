package com.cocode.vcode.ide.core.lsp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.CompletionItem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Shared utility for converting between legacy {@link CompletionItem}, {@link LspCompletionItem},
 * and LSP 3.17 {@code model.CompletionItem} instances without dropping metadata.
 */
public final class LspCompletionConverter {

    private LspCompletionConverter() {
    }

    /**
     * Lossless payload attached to {@code model.CompletionItem.data} so editor-specific
     * cursor placement, ranking, replacement bounds, and auto-import metadata survive the
     * LSP 3.17 transport round-trip intact.
     */
    public static final class CompletionMetadata {
        public final int cursorOffset;
        public final int replaceLength;
        public final int replaceAfterLength;
        public final int proximityBoost;
        public final int sortScore;
        public final String autoImportPath;
        public final String sourceUri;
        public final boolean commitTriggerReRequest;

        public CompletionMetadata(int cursorOffset,
                                  int replaceLength,
                                  int replaceAfterLength,
                                  int proximityBoost,
                                  int sortScore,
                                  @Nullable String autoImportPath,
                                  @Nullable String sourceUri,
                                  boolean commitTriggerReRequest) {
            this.cursorOffset = cursorOffset;
            this.replaceLength = replaceLength;
            this.replaceAfterLength = Math.max(0, replaceAfterLength);
            this.proximityBoost = proximityBoost;
            this.sortScore = sortScore;
            this.autoImportPath = autoImportPath;
            this.sourceUri = sourceUri;
            this.commitTriggerReRequest = commitTriggerReRequest;
        }
    }

    /**
     * Converts a list of legacy {@link CompletionItem} suggestions to a list of {@link LspCompletionItem}.
     */
    public static List<LspCompletionItem> convert(List<CompletionItem> legacy) {
        if (legacy == null || legacy.isEmpty()) return Collections.emptyList();
        List<LspCompletionItem> result = new ArrayList<>(legacy.size());
        for (CompletionItem ci : legacy) {
            if (ci == null) continue;
            String insert = ci.getEffectiveInsertText();
            int curOffset = ci.getCursorOffset();
            if (insert != null && insert.indexOf('|') < 0) {
                if (curOffset < 0) {
                    int pipeIdx = insert.length() + curOffset;
                    if (pipeIdx >= 0 && pipeIdx <= insert.length()) {
                        insert = insert.substring(0, pipeIdx) + "|" + insert.substring(pipeIdx);
                    }
                } else if (curOffset > 0 && curOffset <= insert.length()) {
                    insert = insert.substring(0, curOffset) + "|" + insert.substring(curOffset);
                }
            }
            int kind = mapKind(ci.getType());
            InsertTextFormat format = (ci.isSnippet() || ci.getInsertTextFormat() == InsertTextFormat.SNIPPET || kind == LspCompletionItem.KIND_SNIPPET)
                    ? InsertTextFormat.SNIPPET : InsertTextFormat.PLAIN_TEXT;
            result.add(new LspCompletionItem(
                    ci.getLabel(),
                    insert,
                    kind,
                    ci.getDetail(),
                    ci.getDocumentation(),
                    ci.getLabel(),
                    ci.getReplaceLength(),
                    ci.getReplaceAfterLength(),
                    curOffset,
                    ci.getProximityBoost(),
                    ci.getSortScore(),
                    ci.getFilterText(),
                    ci.getAdditionalTextEdits(),
                    ci.getAutoImportPath(),
                    ci.getSourceUri(),
                    format,
                    false
            ));
        }
        return result;
    }

    /**
     * Converts a legacy {@link CompletionItem} to an LSP 3.17 {@code model.CompletionItem}
     * with full metadata preserved for downstream round-tripping.
     */
    @NonNull
    public static com.cocode.vcode.ide.core.lsp.model.CompletionItem toModelItem(
            @NonNull CompletionItem ci,
            @Nullable LspDocument doc,
            int flatOffset,
            @Nullable CompletionItemKind overrideKind) {
        return toModelItem(ci, doc, flatOffset, overrideKind, null, null);
    }

    /**
     * Converts a legacy {@link CompletionItem} to an LSP 3.17 {@code model.CompletionItem},
     * allowing callers to supply language-specific filter text or text-edit replacement strings
     * (e.g. Markdown heading '#' deduplication).
     */
    @NonNull
    public static com.cocode.vcode.ide.core.lsp.model.CompletionItem toModelItem(
            @NonNull CompletionItem ci,
            @Nullable LspDocument doc,
            int flatOffset,
            @Nullable CompletionItemKind overrideKind,
            @Nullable String overrideFilterText,
            @Nullable String overrideTextEditInsertText) {
        String insertText = ci.getEffectiveInsertText();
        CompletionItemKind kind = overrideKind != null
                ? overrideKind
                : CompletionItemKind.fromValue(mapKind(ci.getType()));
        com.cocode.vcode.ide.core.lsp.model.CompletionItem.Builder b =
                com.cocode.vcode.ide.core.lsp.model.CompletionItem.builder(ci.getLabel())
                        .setInsertText(insertText)
                        .setKind(kind)
                        .setDetail(ci.getDetail());

        String docStr = ci.getDocumentation();
        if (docStr != null && !docStr.isEmpty()) {
            b.setDocumentation(docStr);
        }
        String filter = overrideFilterText != null ? overrideFilterText : ci.getFilterText();
        if (filter != null && !filter.isEmpty()) {
            b.setFilterText(filter);
        }
        if (ci.isSnippet() || ci.getInsertTextFormat() == InsertTextFormat.SNIPPET || kind == CompletionItemKind.SNIPPET) {
            b.setInsertTextFormat(InsertTextFormat.SNIPPET);
        }
        List<TextEdit> additionalEdits = ci.getAdditionalTextEdits();
        if (additionalEdits != null && !additionalEdits.isEmpty()) {
            b.setAdditionalTextEdits(additionalEdits);
        }
        if (ci.getReplaceLength() >= 0 && doc != null) {
            int docLen = doc.text != null ? doc.text.length() : 0;
            int clamped = Math.max(0, Math.min(flatOffset, docLen));
            int startOff = Math.max(0, clamped - ci.getReplaceLength());
            int endOff = Math.min(docLen, clamped + Math.max(0, ci.getReplaceAfterLength()));
            String editText = overrideTextEditInsertText != null ? overrideTextEditInsertText : insertText;
            b.setTextEdit(new TextEdit(
                    new LspRange(doc.toModelPosition(startOff), doc.toModelPosition(endOff)),
                    editText
            ));
        }
        b.setData(new CompletionMetadata(
                ci.getCursorOffset(),
                ci.getReplaceLength(),
                ci.getReplaceAfterLength(),
                ci.getProximityBoost(),
                ci.getSortScore(),
                ci.getAutoImportPath(),
                ci.getSourceUri(),
                false
        ));
        return b.build();
    }

    /**
     * Converts in-process {@link LspCompletionItem} suggestions to LSP 3.17 {@code model.CompletionItem}s.
     */
    @NonNull
    public static List<com.cocode.vcode.ide.core.lsp.model.CompletionItem> modelFromLspItems(
            @Nullable List<LspCompletionItem> items,
            @Nullable LspDocument doc,
            int flatOffset) {
        if (items == null || items.isEmpty()) return Collections.emptyList();
        List<com.cocode.vcode.ide.core.lsp.model.CompletionItem> out = new ArrayList<>(items.size());
        int docLen = (doc != null && doc.text != null) ? doc.text.length() : 0;
        int clamped = Math.max(0, Math.min(flatOffset, docLen));

        for (LspCompletionItem item : items) {
            if (item == null) continue;
            String insert = item.insertText != null ? item.insertText : item.label;
            com.cocode.vcode.ide.core.lsp.model.CompletionItem.Builder b =
                    com.cocode.vcode.ide.core.lsp.model.CompletionItem.builder(item.label)
                            .setInsertText(insert)
                            .setKind(CompletionItemKind.fromValue(item.kind))
                            .setDetail(item.detail);
            if (item.documentation != null && !item.documentation.isEmpty()) {
                b.setDocumentation(item.documentation);
            }
            if (item.sortText != null && !item.sortText.isEmpty()) {
                b.setSortText(item.sortText);
            }
            if (item.filterText != null && !item.filterText.isEmpty()) {
                b.setFilterText(item.filterText);
            }
            if (item.insertTextFormat == InsertTextFormat.SNIPPET || item.kind == LspCompletionItem.KIND_SNIPPET) {
                b.setInsertTextFormat(InsertTextFormat.SNIPPET);
            }
            if (item.additionalTextEdits != null && !item.additionalTextEdits.isEmpty()) {
                b.setAdditionalTextEdits(item.additionalTextEdits);
            }
            if (item.replaceLength >= 0 && doc != null) {
                int startOff = Math.max(0, clamped - item.replaceLength);
                int endOff = Math.min(docLen, clamped + Math.max(0, item.replaceAfterLength));
                b.setTextEdit(new TextEdit(
                        new LspRange(doc.toModelPosition(startOff), doc.toModelPosition(endOff)),
                        insert
                ));
            }
            b.setData(new CompletionMetadata(
                    item.cursorOffset,
                    item.replaceLength,
                    item.replaceAfterLength,
                    item.proximityBoost,
                    item.sortScore,
                    item.autoImportPath,
                    item.sourceUri,
                    item.commitTriggerReRequest
            ));
            out.add(b.build());
        }
        return out;
    }

    /**
     * Converts LSP 3.17 {@code model.CompletionItem} results back to {@link LspCompletionItem},
     * restoring replacement bounds, auto-imports, snippets, documentation, and ranking metadata.
     */
    @NonNull
    public static List<LspCompletionItem> fromModelItems(
            @Nullable List<com.cocode.vcode.ide.core.lsp.model.CompletionItem> modelItems,
            @Nullable LspDocument doc,
            @Nullable LspPosition pos,
            boolean inferReplaceLengthFromWord) {
        if (modelItems == null || modelItems.isEmpty()) return Collections.emptyList();
        int fallbackWordReplaceLen = -1;
        if (inferReplaceLengthFromWord && doc != null && doc.text != null && pos != null) {
            int flatCursor = doc.toOffset(pos);
            if (flatCursor > 0 && flatCursor <= doc.text.length()) {
                int wordStart = flatCursor;
                while (wordStart > 0) {
                    char c = doc.text.charAt(wordStart - 1);
                    if (Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '-') {
                        wordStart--;
                    } else {
                        break;
                    }
                }
                fallbackWordReplaceLen = flatCursor - wordStart;
            }
        }
        int cursorOff = (doc != null && pos != null) ? doc.toOffset(pos) : -1;

        List<LspCompletionItem> out = new ArrayList<>(modelItems.size());
        for (com.cocode.vcode.ide.core.lsp.model.CompletionItem mi : modelItems) {
            if (mi == null) continue;
            CompletionMetadata meta = (mi.data instanceof CompletionMetadata)
                    ? (CompletionMetadata) mi.data : null;
            int kind = mi.kind != null ? mi.kind.getValue() : LspCompletionItem.KIND_TEXT;
            String docStr = mi.documentation != null ? mi.documentation.value : null;
            String insert = (mi.textEdit != null && mi.textEdit.newText != null)
                    ? mi.textEdit.newText
                    : (mi.insertText != null ? mi.insertText : mi.label);

            int replaceLength = meta != null ? meta.replaceLength : -1;
            int replaceAfterLength = meta != null ? meta.replaceAfterLength : 0;
            if (replaceLength < 0 && mi.textEdit != null && mi.textEdit.range != null && doc != null) {
                int startOffset = doc.toOffset(mi.textEdit.range.start);
                int endOffset = doc.toOffset(mi.textEdit.range.end);
                if (startOffset >= 0 && endOffset >= startOffset) {
                    if (cursorOff >= startOffset && cursorOff <= endOffset) {
                        replaceLength = cursorOff - startOffset;
                        if (replaceAfterLength == 0) {
                            replaceAfterLength = endOffset - cursorOff;
                        }
                    } else {
                        replaceLength = endOffset - startOffset;
                    }
                }
            }
            if (replaceLength < 0 && fallbackWordReplaceLen >= 0) {
                replaceLength = fallbackWordReplaceLen;
            }

            out.add(new LspCompletionItem(
                    mi.label,
                    insert,
                    kind,
                    mi.detail,
                    docStr,
                    mi.sortText,
                    replaceLength,
                    replaceAfterLength,
                    meta != null ? meta.cursorOffset : 0,
                    meta != null ? meta.proximityBoost : 0,
                    meta != null ? meta.sortScore : 0,
                    mi.filterText,
                    mi.additionalTextEdits,
                    meta != null ? meta.autoImportPath : null,
                    meta != null ? meta.sourceUri : null,
                    mi.insertTextFormat,
                    meta != null && meta.commitTriggerReRequest
            ));
        }
        return out;
    }

    /**
     * Maps legacy {@link CompletionItem.Type} to LSP completion item kind constants.
     */
    public static int mapKind(CompletionItem.Type type) {
        if (type == null) return LspCompletionItem.KIND_TEXT;
        switch (type) {
            case TAG:
                return LspCompletionItem.KIND_CLASS;
            case ATTRIBUTE:
            case CSS_PROPERTY:
            case JSON_KEY:
                return LspCompletionItem.KIND_PROPERTY;
            case VALUE:
            case CSS_VALUE:
                return LspCompletionItem.KIND_VALUE;
            case FUNCTION:
            case BUILTIN:
                return LspCompletionItem.KIND_FUNCTION;
            case KEYWORD:
                return LspCompletionItem.KIND_KEYWORD;
            case SNIPPET:
                return LspCompletionItem.KIND_SNIPPET;
            case FILE:
                return LspCompletionItem.KIND_FILE;
            case FOLDER:
                return LspCompletionItem.KIND_FOLDER;
            default:
                return LspCompletionItem.KIND_TEXT;
        }
    }
}
