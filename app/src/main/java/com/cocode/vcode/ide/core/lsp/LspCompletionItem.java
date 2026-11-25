package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A code completion suggestion returned by an {@link LspServer}.
 * <p>
 * Mirrors the essential fields of the LSP specification's {@code CompletionItem} type
 * without pulling in the full lsp4j transport layer.
 */
public final class LspCompletionItem {

    // -------------------------------------------------------------------------
    // Completion item kinds — mirrors LSP CompletionItemKind values
    // -------------------------------------------------------------------------
    public static final int KIND_TEXT = 1;
    public static final int KIND_METHOD = 2;
    public static final int KIND_FUNCTION = 3;
    public static final int KIND_CONSTRUCTOR = 4;
    public static final int KIND_FIELD = 5;
    public static final int KIND_VARIABLE = 6;
    public static final int KIND_CLASS = 7;
    public static final int KIND_INTERFACE = 8;
    public static final int KIND_MODULE = 9;
    public static final int KIND_PROPERTY = 10;
    public static final int KIND_UNIT = 11;
    public static final int KIND_VALUE = 12;
    public static final int KIND_ENUM = 13;
    public static final int KIND_KEYWORD = 14;
    public static final int KIND_SNIPPET = 15;
    public static final int KIND_COLOR = 16;
    public static final int KIND_FILE = 17;
    public static final int KIND_REFERENCE = 18;
    public static final int KIND_FOLDER = 19;

    /**
     * The label shown in the autocomplete popup list.
     */
    public final String label;

    /**
     * Text inserted into the document when this item is selected.
     * If null, {@link #label} is inserted instead.
     */
    public final String insertText;

    /**
     * Item kind constant (one of KIND_* constants above).
     */
    public final int kind;

    /**
     * Optional detail shown to the right of the label (e.g. type signature, source file).
     */
    public final String detail;

    /**
     * Optional documentation shown below the item.
     */
    public final String documentation;

    /**
     * Sort key — lower sort text sorts earlier in the list.
     */
    public final String sortText;

    /**
     * Whether inserting this item should trigger a re-request for completions (e.g. after a dot).
     */
    public final boolean commitTriggerReRequest;

    /**
     * Length of text to replace before cursor. Defaults to -1 if unspecified.
     */
    public final int replaceLength;

    /**
     * Length of text to replace after cursor (e.g. closing delimiter cleanup).
     */
    public final int replaceAfterLength;

    /**
     * Relative cursor offset into {@link #insertText} when pipe markers aren't used.
     */
    public final int cursorOffset;

    /**
     * Tiered semantic proximity boost used for ranking.
     */
    public final int proximityBoost;

    /**
     * Fine-grained fuzzy/match score preserved across transport layers.
     */
    public final int sortScore;

    /**
     * Dedicated filter prefix when the popup matches differently from {@link #label}.
     */
    public final String filterText;

    /**
     * Optional additional text edits to apply (e.g. auto-imports).
     */
    public final List<TextEdit> additionalTextEdits;

    /**
     * Relative module specifier for cross-file auto-import insertion (e.g. "./utils/math").
     */
    public final String autoImportPath;

    /**
     * Absolute URI of the originating symbol file for cross-file completions.
     */
    public final String sourceUri;

    /**
     * Format of {@link #insertText} (plain text vs TextMate snippet).
     */
    public final InsertTextFormat insertTextFormat;

    public LspCompletionItem(String label, String insertText, int kind, String detail, String documentation) {
        this(label, insertText, kind, detail, documentation, -1, Collections.emptyList(), null);
    }

    public LspCompletionItem(String label, String insertText, int kind, String detail, String documentation, int replaceLength) {
        this(label, insertText, kind, detail, documentation, replaceLength, Collections.emptyList(), null);
    }

    public LspCompletionItem(String label, String insertText, int kind, String detail, String documentation, int replaceLength, List<TextEdit> additionalTextEdits) {
        this(label, insertText, kind, detail, documentation, replaceLength, additionalTextEdits, null);
    }

    public LspCompletionItem(String label, String insertText, int kind, String detail, String documentation, int replaceLength, List<TextEdit> additionalTextEdits, String autoImportPath) {
        this(label, insertText, kind, detail, documentation, label, replaceLength, 0, 0, 0, 0,
                label, additionalTextEdits, autoImportPath, null, InsertTextFormat.PLAIN_TEXT, false);
    }

    public LspCompletionItem(String label, int kind) {
        this(label, null, kind, null, null, -1, Collections.emptyList(), null);
    }

    public LspCompletionItem(String label, String insertText, int kind) {
        this(label, insertText, kind, null, null, -1, Collections.emptyList(), null);
    }

    public LspCompletionItem(String label,
                             String insertText,
                             int kind,
                             String detail,
                             String documentation,
                             String sortText,
                             int replaceLength,
                             int replaceAfterLength,
                             int cursorOffset,
                             int proximityBoost,
                             int sortScore,
                             String filterText,
                             List<TextEdit> additionalTextEdits,
                             String autoImportPath,
                             String sourceUri,
                             InsertTextFormat insertTextFormat,
                             boolean commitTriggerReRequest) {
        this.label = label;
        this.insertText = insertText != null ? insertText : label;
        this.kind = kind;
        this.detail = detail;
        this.documentation = documentation;
        this.sortText = sortText != null ? sortText : label;
        this.commitTriggerReRequest = commitTriggerReRequest;
        this.replaceLength = replaceLength;
        this.replaceAfterLength = Math.max(0, replaceAfterLength);
        this.cursorOffset = cursorOffset;
        this.proximityBoost = proximityBoost;
        this.sortScore = sortScore;
        this.filterText = (filterText != null && !filterText.isEmpty()) ? filterText : label;
        this.additionalTextEdits = additionalTextEdits != null
                ? Collections.unmodifiableList(new ArrayList<>(additionalTextEdits))
                : Collections.emptyList();
        this.autoImportPath = autoImportPath;
        this.sourceUri = sourceUri;
        this.insertTextFormat = insertTextFormat != null ? insertTextFormat : InsertTextFormat.PLAIN_TEXT;
    }

    /**
     * Returns a copy of this item with an updated {@link #replaceLength}, preserving all metadata.
     */
    public LspCompletionItem withReplaceLength(int newReplaceLength) {
        if (this.replaceLength == newReplaceLength) return this;
        return new LspCompletionItem(
                label, insertText, kind, detail, documentation, sortText,
                newReplaceLength, replaceAfterLength, cursorOffset, proximityBoost, sortScore,
                filterText, additionalTextEdits, autoImportPath, sourceUri, insertTextFormat,
                commitTriggerReRequest
        );
    }

    /**
     * Returns the text that should be physically inserted into the editor buffer.
     */
    public String getInsertText() {
        return insertText != null ? insertText : label;
    }

    public List<TextEdit> getAdditionalTextEdits() {
        return additionalTextEdits;
    }

    public String getAutoImportPath() {
        return autoImportPath;
    }

    public int getCursorOffset() {
        return cursorOffset;
    }

    public int getReplaceAfterLength() {
        return replaceAfterLength;
    }

    public int getProximityBoost() {
        return proximityBoost;
    }

    public int getSortScore() {
        return sortScore;
    }

    public String getFilterText() {
        return filterText;
    }

    public String getSourceUri() {
        return sourceUri;
    }

    public InsertTextFormat getInsertTextFormat() {
        return insertTextFormat;
    }

    public boolean isSnippet() {
        return kind == KIND_SNIPPET || insertTextFormat == InsertTextFormat.SNIPPET;
    }
}
