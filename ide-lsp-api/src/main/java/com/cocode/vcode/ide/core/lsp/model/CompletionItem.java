package com.cocode.vcode.ide.core.lsp.model;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Canonical LSP 3.17 completion suggestion enriched with VCode editor ranking,
 * replacement-bound, snippet, and auto-import metadata.
 */
public final class CompletionItem {

    /**
     * Editor display category used by popup badges and priority tie-breaking.
     * Mapped bidirectionally to {@link CompletionItemKind}.
     */
    public enum Type {
        TAG,
        ATTRIBUTE,
        VALUE,
        CSS_PROPERTY,
        CSS_VALUE,
        KEYWORD,
        FUNCTION,
        BUILTIN,
        SNIPPET,
        JSON_KEY,
        FILE,
        FOLDER
    }

    public final String label;
    public CompletionItemLabelDetails labelDetails;
    public final CompletionItemKind kind;
    public final List<CompletionItemTag> tags;
    public String detail;
    public MarkupContent documentation;
    public final String sortText;
    public String filterText;
    public final String insertText;
    public InsertTextFormat insertTextFormat;
    public final TextEdit textEdit;
    public List<TextEdit> additionalTextEdits;
    public final Object data;

    private final int cursorOffset;
    private int replaceLength = -1;
    private int initialReplaceLength = -1;
    private int replaceAfterLength = 0;
    private int sortScore = 0;
    private int initialSortScore = -1;
    private int proximityBoost = 0;
    private String sourceUri;
    private String autoImportPath;
    private int customColor = 0;
    private boolean snippetChoice = false;
    private boolean isSnippet = false;
    private boolean commitTriggerReRequest = false;
    private boolean staticMember = false;
    private Type type;

    public CompletionItem(String label,
                          CompletionItemLabelDetails labelDetails,
                          CompletionItemKind kind,
                          List<CompletionItemTag> tags,
                          String detail,
                          MarkupContent documentation,
                          String sortText,
                          String filterText,
                          String insertText,
                          InsertTextFormat insertTextFormat,
                          TextEdit textEdit,
                          List<TextEdit> additionalTextEdits,
                          Object data) {
        this(label, labelDetails, kind, tags, detail, documentation, sortText, filterText,
                insertText, insertTextFormat, textEdit, additionalTextEdits, data,
                0, -1, 0, 0, 0, null, null, 0, false, false, false, null);
    }

    private CompletionItem(String label,
                           CompletionItemLabelDetails labelDetails,
                           CompletionItemKind kind,
                           List<CompletionItemTag> tags,
                           String detail,
                           MarkupContent documentation,
                           String sortText,
                           String filterText,
                           String insertText,
                           InsertTextFormat insertTextFormat,
                           TextEdit textEdit,
                           List<TextEdit> additionalTextEdits,
                           Object data,
                           int cursorOffset,
                           int replaceLength,
                           int replaceAfterLength,
                           int sortScore,
                           int proximityBoost,
                           String sourceUri,
                           String autoImportPath,
                           int customColor,
                           boolean snippetChoice,
                           boolean isSnippet,
                           boolean commitTriggerReRequest,
                           Type explicitType) {
        this.label = label != null ? label : "";
        this.labelDetails = labelDetails;
        this.type = explicitType != null ? explicitType : inferType(kind, detail);
        this.kind = kind != null ? kind : mapKind(this.type);
        this.tags = tags != null ? Collections.unmodifiableList(new ArrayList<>(tags)) : Collections.emptyList();
        this.detail = detail != null ? detail : "";
        this.documentation = documentation;
        this.sortText = sortText != null ? sortText : this.label;
        this.filterText = (filterText != null && !filterText.isEmpty()) ? filterText : this.label;
        this.insertText = insertText != null ? insertText : this.label;
        boolean snippetFlag = isSnippet
                || this.kind == CompletionItemKind.SNIPPET
                || this.type == Type.SNIPPET
                || insertTextFormat == InsertTextFormat.SNIPPET;
        this.insertTextFormat = insertTextFormat != null
                ? insertTextFormat
                : (snippetFlag ? InsertTextFormat.SNIPPET : InsertTextFormat.PLAIN_TEXT);
        this.textEdit = textEdit;
        this.additionalTextEdits = additionalTextEdits != null
                ? new ArrayList<>(additionalTextEdits)
                : Collections.emptyList();
        this.data = data;

        this.cursorOffset = cursorOffset;
        this.replaceLength = replaceLength;
        this.initialReplaceLength = replaceLength;
        this.replaceAfterLength = Math.max(0, replaceAfterLength);
        this.sortScore = sortScore;
        this.initialSortScore = sortScore > 0 ? sortScore : -1;
        this.proximityBoost = proximityBoost;
        this.sourceUri = sourceUri;
        this.autoImportPath = autoImportPath;
        this.customColor = customColor;
        this.snippetChoice = snippetChoice;
        this.isSnippet = snippetFlag;
        this.commitTriggerReRequest = commitTriggerReRequest;
    }

    public CompletionItem(String label) {
        this(label, null, CompletionItemKind.TEXT, null, null, null, null, null,
                label, InsertTextFormat.PLAIN_TEXT, null, null, null);
    }

    public CompletionItem(String label, CompletionItemKind kind) {
        this(label, null, kind, null, null, null, null, null,
                label, InsertTextFormat.PLAIN_TEXT, null, null, null);
    }

    public CompletionItem(String label, String detail, CompletionItemKind kind) {
        this(label, null, kind, null, detail, null, null, null,
                label, InsertTextFormat.PLAIN_TEXT, null, null, null);
    }

    public CompletionItem(String label, String insertText, CompletionItemKind kind, String detail) {
        this(label, null, kind, null, detail, null, null, null,
                insertText, InsertTextFormat.PLAIN_TEXT, null, null, null);
    }

    public CompletionItem(String label, String insertText, CompletionItemKind kind, String detail, MarkupContent documentation) {
        this(label, null, kind, null, detail, documentation, null, null,
                insertText, InsertTextFormat.PLAIN_TEXT, null, null, null);
    }

    public CompletionItem(String label, String insertText, String detail, Type type, int cursorOffset) {
        this(label, null, mapKind(type), null, detail, null, null, null,
                insertText, type == Type.SNIPPET ? InsertTextFormat.SNIPPET : InsertTextFormat.PLAIN_TEXT,
                null, null, null,
                cursorOffset, -1, 0, 0, 0, null, null, 0, false, type == Type.SNIPPET, false, type);
    }

    public CompletionItem(String label, String insertText, String detail, Type type) {
        this(label, insertText, detail, type, 0);
    }

    public CompletionItem(String label, String insertText, String detail, String typeName) {
        this(label, insertText, detail, parseType(typeName), 0);
    }

    public CompletionItem(String label, String insertText, String detail, Type type, int cursorOffset, String sourceUri) {
        this(label, null, mapKind(type), null, detail, null, null, null,
                insertText, type == Type.SNIPPET ? InsertTextFormat.SNIPPET : InsertTextFormat.PLAIN_TEXT,
                null, null, null,
                cursorOffset, -1, 0, 0, 0, sourceUri, null, 0, false, type == Type.SNIPPET, false, type);
    }

    public CompletionItem(@NonNull CompletionItem other) {
        this(other.label, other.labelDetails, other.kind, other.tags, other.detail, other.documentation,
                other.sortText, other.filterText, other.insertText, other.insertTextFormat,
                other.textEdit, other.additionalTextEdits, other.data,
                other.cursorOffset, other.replaceLength, other.replaceAfterLength,
                other.sortScore, other.proximityBoost, other.sourceUri, other.autoImportPath,
                other.customColor, other.snippetChoice, other.isSnippet(),
                other.commitTriggerReRequest, other.type);
        this.initialReplaceLength = other.initialReplaceLength;
        this.initialSortScore = other.initialSortScore;
        this.staticMember = other.staticMember;
    }

    /**
     * Returns a copy with an updated {@code replaceLength}, preserving all metadata.
     */
    @NonNull
    public CompletionItem withReplaceLength(int newReplaceLength) {
        if (this.replaceLength == newReplaceLength) return this;
        CompletionItem copy = new CompletionItem(this);
        copy.setReplaceLength(newReplaceLength);
        return copy;
    }

    /**
     * Returns a copy of this item with an LSP {@link TextEdit} derived from {@code replaceLength} /
     * {@code replaceAfterLength} at {@code flatOffset} when present, preserving all ranking and
     * auto-import metadata.
     */
    @NonNull
    public CompletionItem withResolvedTextEdit(@Nullable TextSnapshot snapshot,
                                               int flatOffset,
                                               @Nullable CompletionItemKind overrideKind,
                                               @Nullable String overrideFilterText,
                                               @Nullable String overrideEditInsertText) {
        CompletionItemKind effectiveKind = overrideKind != null ? overrideKind : this.kind;
        String effectiveFilter = (overrideFilterText != null && !overrideFilterText.isEmpty())
                ? overrideFilterText
                : getFilterText();
        TextEdit resolvedEdit = this.textEdit;
        if (resolvedEdit == null && replaceLength >= 0 && snapshot != null) {
            int docLen = snapshot.length();
            int clamped = Math.max(0, Math.min(flatOffset, docLen));
            int startOff = Math.max(0, clamped - replaceLength);
            int endOff = Math.min(docLen, clamped + Math.max(0, replaceAfterLength));
            String editText = overrideEditInsertText != null ? overrideEditInsertText : getEffectiveInsertText();
            resolvedEdit = new TextEdit(snapshot.toRange(startOff, endOff), editText);
        }
        CompletionItem built = toBuilder()
                .setKind(effectiveKind)
                .setFilterText(effectiveFilter)
                .setTextEdit(resolvedEdit)
                .build();
        built.setStaticMember(staticMember);
        return built;
    }

    @NonNull
    public String getLabel() {
        return label;
    }

    @Nullable
    public CompletionItemLabelDetails getLabelDetails() {
        return labelDetails;
    }

    public void setLabelDetails(@Nullable CompletionItemLabelDetails labelDetails) {
        this.labelDetails = labelDetails;
    }

    @NonNull
    public CompletionItemKind getKind() {
        return kind;
    }

    @NonNull
    public String getInsertText() {
        return insertText;
    }

    /**
     * Returns the text to insert, falling back to {@link #label} when empty.
     */
    @NonNull
    public String getEffectiveInsertText() {
        if (textEdit != null && textEdit.newText != null && !textEdit.newText.isEmpty()) {
            return textEdit.newText;
        }
        return (insertText != null && !insertText.isEmpty()) ? insertText : label;
    }

    @NonNull
    public String getFilterText() {
        return filterText != null ? filterText : label;
    }

    public void setFilterText(@Nullable String filterText) {
        this.filterText = (filterText != null && !filterText.isEmpty()) ? filterText : this.label;
    }

    @NonNull
    public String getSortText() {
        return sortText;
    }

    @NonNull
    public String getDetail() {
        return detail;
    }

    public void setDetail(@Nullable String detail) {
        this.detail = detail != null ? detail : "";
    }

    @Nullable
    public String getDocumentation() {
        if (documentation == null || documentation.value == null || documentation.value.isEmpty()) {
            return null;
        }
        return documentation.value;
    }

    @NonNull
    public CompletionItem setDocumentation(@Nullable String docText) {
        this.documentation = (docText != null && !docText.isEmpty())
                ? MarkupContent.markdown(docText)
                : null;
        return this;
    }

    @NonNull
    public CompletionItem setDocumentation(@Nullable MarkupContent documentation) {
        this.documentation = documentation;
        return this;
    }

    /**
     * Alias retained for legacy doc call sites.
     */
    @Nullable
    public String getDoc() {
        return getDocumentation();
    }

    public void setDoc(@Nullable String doc) {
        setDocumentation(doc);
    }

    @NonNull
    public Type getType() {
        return type != null ? type : inferType(kind, detail);
    }

    public void setType(@Nullable Type type) {
        this.type = type != null ? type : inferType(kind, detail);
    }

    public boolean isSnippet() {
        return isSnippet
                || kind == CompletionItemKind.SNIPPET
                || type == Type.SNIPPET
                || insertTextFormat == InsertTextFormat.SNIPPET;
    }

    public void setSnippet(boolean snippet) {
        this.isSnippet = snippet;
        if (snippet) {
            this.insertTextFormat = InsertTextFormat.SNIPPET;
        }
    }

    @Nullable
    public InsertTextFormat getInsertTextFormat() {
        return insertTextFormat;
    }

    public void setInsertTextFormat(@Nullable InsertTextFormat insertTextFormat) {
        this.insertTextFormat = insertTextFormat;
        if (insertTextFormat == InsertTextFormat.SNIPPET) {
            this.isSnippet = true;
        }
    }

    public boolean isSnippetChoice() {
        return snippetChoice;
    }

    public void setSnippetChoice(boolean snippetChoice) {
        this.snippetChoice = snippetChoice;
    }

    public boolean isCommitTriggerReRequest() {
        return commitTriggerReRequest;
    }

    public void setCommitTriggerReRequest(boolean commitTriggerReRequest) {
        this.commitTriggerReRequest = commitTriggerReRequest;
    }

    public boolean isStaticMember() {
        return staticMember;
    }

    public void setStaticMember(boolean staticMember) {
        this.staticMember = staticMember;
    }

    public int getCursorOffset() {
        return cursorOffset;
    }

    public int getReplaceLength() {
        return replaceLength;
    }

    public void setReplaceLength(int replaceLength) {
        this.replaceLength = replaceLength;
        if (this.initialReplaceLength < 0) {
            this.initialReplaceLength = replaceLength;
        }
    }

    public int getInitialReplaceLength() {
        return initialReplaceLength >= 0 ? initialReplaceLength : replaceLength;
    }

    public void setInitialReplaceLength(int initialReplaceLength) {
        this.initialReplaceLength = initialReplaceLength;
    }

    public int getReplaceAfterLength() {
        return replaceAfterLength;
    }

    public void setReplaceAfterLength(int replaceAfterLength) {
        this.replaceAfterLength = Math.max(0, replaceAfterLength);
    }

    public int getSortScore() {
        return sortScore;
    }

    public void setSortScore(int sortScore) {
        this.sortScore = sortScore;
        if (this.initialSortScore < 0) {
            this.initialSortScore = sortScore;
        }
    }

    public int getInitialSortScore() {
        return initialSortScore >= 0 ? initialSortScore : sortScore;
    }

    public void setInitialSortScore(int initialSortScore) {
        this.initialSortScore = initialSortScore;
    }

    @Nullable
    public String getSourceUri() {
        return sourceUri;
    }

    public void setSourceUri(@Nullable String sourceUri) {
        this.sourceUri = sourceUri;
    }

    @Nullable
    public String getAutoImportPath() {
        return autoImportPath;
    }

    public void setAutoImportPath(@Nullable String autoImportPath) {
        this.autoImportPath = autoImportPath;
    }

    @NonNull
    public List<TextEdit> getAdditionalTextEdits() {
        return additionalTextEdits != null ? additionalTextEdits : Collections.emptyList();
    }

    public void setAdditionalTextEdits(@Nullable List<TextEdit> additionalTextEdits) {
        this.additionalTextEdits = additionalTextEdits != null
                ? new ArrayList<>(additionalTextEdits)
                : Collections.emptyList();
    }

    public int getCustomColor() {
        return customColor;
    }

    public void setCustomColor(int customColor) {
        this.customColor = customColor;
    }

    public int getProximityBoost() {
        // Explicit non-zero boosts (including negative deprecation/vendor penalties) take precedence over defaults.
        if (proximityBoost != 0) {
            return proximityBoost;
        }
        return computeDefaultProximityBoost();
    }

    public void setProximityBoost(int proximityBoost) {
        this.proximityBoost = proximityBoost;
    }

    private int computeDefaultProximityBoost() {
        if (autoImportPath != null || (detail != null && (detail.startsWith("Auto-import") || detail.startsWith("+ ")))) {
            return 40;
        }
        if (getType() == Type.SNIPPET) {
            return 40;
        }
        if (detail != null) {
            if (detail.equals("Local Variable") || detail.equals("Parameter")
                    || detail.contains("member") || detail.equals("Property")
                    || detail.equals("local") || detail.equals("param") || detail.equals("prop")
                    || detail.equals("method")) {
                return 140;
            }
            if (detail.equals("Variable") || detail.equals("Function")
                    || detail.equals("Global Variable") || detail.equals("Class")
                    || detail.equals("Export") || detail.equals("Interface")
                    || detail.equals("var") || detail.equals("fn") || detail.equals("global")
                    || detail.equals("class") || detail.equals("export") || detail.equals("interface")) {
                return 120;
            }
            if (detail.contains("CSS Class") || detail.contains("CSS ID")
                    || detail.contains("CSS Variable") || detail.contains("HTML ID")
                    || detail.contains("HTML Class") || detail.contains("Linked Script")
                    || detail.contains("DOM") || detail.contains("Web API")
                    || detail.equals("id") || detail.equals("css")) {
                return 100;
            }
            if (detail.equalsIgnoreCase("Word")) {
                return 10;
            }
        }
        if (getType() == Type.VALUE || getType() == Type.FUNCTION) {
            return 120;
        }
        return 70;
    }

    public int getTypePriority() {
        Type t = getType();
        switch (t) {
            case FUNCTION:
                return 7;
            case VALUE:
                return 6;
            case BUILTIN:
                return 5;
            case KEYWORD:
                return 4;
            case TAG:
            case ATTRIBUTE:
            case CSS_PROPERTY:
                return 3;
            case CSS_VALUE:
            case JSON_KEY:
            case SNIPPET:
                return 2;
            case FILE:
            case FOLDER:
                return 1;
            default:
                return 0;
        }
    }

    @NonNull
    public static CompletionItemKind mapKind(@Nullable Type type) {
        if (type == null) return CompletionItemKind.TEXT;
        switch (type) {
            case TAG:
                return CompletionItemKind.CLASS;
            case ATTRIBUTE:
            case CSS_PROPERTY:
            case JSON_KEY:
                return CompletionItemKind.PROPERTY;
            case VALUE:
            case CSS_VALUE:
                return CompletionItemKind.VALUE;
            case FUNCTION:
            case BUILTIN:
                return CompletionItemKind.FUNCTION;
            case KEYWORD:
                return CompletionItemKind.KEYWORD;
            case SNIPPET:
                return CompletionItemKind.SNIPPET;
            case FILE:
                return CompletionItemKind.FILE;
            case FOLDER:
                return CompletionItemKind.FOLDER;
            default:
                return CompletionItemKind.TEXT;
        }
    }

    @NonNull
    public static Type inferType(@Nullable CompletionItemKind kind, @Nullable String detail) {
        if (kind == null) return Type.KEYWORD;
        switch (kind) {
            case METHOD:
            case FUNCTION:
            case CONSTRUCTOR:
                return Type.FUNCTION;
            case PROPERTY:
                if (detail != null) {
                    if (detail.contains("JSON") || "key".equals(detail)) return Type.JSON_KEY;
                    if (detail.contains("Attribute") || "attr".equals(detail)
                            || "bool attr".equals(detail) || "global attr".equals(detail)
                            || "event".equals(detail)) return Type.ATTRIBUTE;
                    if (detail.contains("Property") || detail.contains("CSS")
                            || "property".equals(detail) || "var".equals(detail)) return Type.CSS_PROPERTY;
                }
                return Type.VALUE;
            case FIELD:
            case VARIABLE:
            case VALUE:
            case INTERFACE:
            case ENUM_MEMBER:
            case COLOR:
            case UNIT:
                return Type.VALUE;
            case CLASS:
                if (detail != null && (detail.contains("Tag") || detail.contains("HTML")
                        || detail.contains("Element") || "tag".equals(detail) || "close".equals(detail))) {
                    return Type.TAG;
                }
                return Type.VALUE;
            case MODULE:
            case CONSTANT:
            case STRUCT:
            case EVENT:
            case OPERATOR:
            case TYPE_PARAMETER:
            case REFERENCE:
                return Type.BUILTIN;
            case KEYWORD:
            case ENUM:
            case TEXT:
                return Type.KEYWORD;
            case SNIPPET:
                return Type.SNIPPET;
            case FILE:
                return Type.FILE;
            case FOLDER:
                return Type.FOLDER;
            default:
                return Type.KEYWORD;
        }
    }

    @NonNull
    private static Type parseType(@Nullable String typeName) {
        if (typeName == null) return Type.KEYWORD;
        for (Type t : Type.values()) {
            if (t.name().equalsIgnoreCase(typeName)) return t;
        }
        return Type.KEYWORD;
    }

    @NonNull
    @Override
    public String toString() {
        return "CompletionItem{" + label + " (" + kind + ")}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CompletionItem)) return false;
        CompletionItem that = (CompletionItem) o;
        return Objects.equals(label, that.label)
                && kind == that.kind
                && Objects.equals(detail, that.detail)
                && Objects.equals(insertText, that.insertText);
    }

    @Override
    public int hashCode() {
        return Objects.hash(label, kind, detail, insertText);
    }

    @NonNull
    public static Builder builder(@NonNull String label) {
        return new Builder(label);
    }

    @NonNull
    public Builder toBuilder() {
        return new Builder(label)
                .setLabelDetails(labelDetails)
                .setKind(kind)
                .setTags(tags)
                .setDetail(detail)
                .setDocumentation(documentation)
                .setSortText(sortText)
                .setFilterText(filterText)
                .setInsertText(insertText)
                .setInsertTextFormat(insertTextFormat)
                .setTextEdit(textEdit)
                .setAdditionalTextEdits(additionalTextEdits)
                .setData(data)
                .setCursorOffset(cursorOffset)
                .setReplaceLength(replaceLength)
                .setReplaceAfterLength(replaceAfterLength)
                .setSortScore(sortScore)
                .setProximityBoost(proximityBoost)
                .setSourceUri(sourceUri)
                .setAutoImportPath(autoImportPath)
                .setCustomColor(customColor)
                .setSnippetChoice(snippetChoice)
                .setSnippet(isSnippet)
                .setCommitTriggerReRequest(commitTriggerReRequest)
                .setType(type);
    }

    public static class Builder {
        private final String label;
        private CompletionItemLabelDetails labelDetails;
        private CompletionItemKind kind = CompletionItemKind.TEXT;
        private List<CompletionItemTag> tags;
        private String detail;
        private MarkupContent documentation;
        private String sortText;
        private String filterText;
        private String insertText;
        private InsertTextFormat insertTextFormat = InsertTextFormat.PLAIN_TEXT;
        private TextEdit textEdit;
        private List<TextEdit> additionalTextEdits;
        private Object data;

        private int cursorOffset = 0;
        private int replaceLength = -1;
        private int replaceAfterLength = 0;
        private int sortScore = 0;
        private int proximityBoost = 0;
        private String sourceUri;
        private String autoImportPath;
        private int customColor = 0;
        private boolean snippetChoice = false;
        private boolean isSnippet = false;
        private boolean commitTriggerReRequest = false;
        private Type explicitType;

        public Builder(String label) {
            this.label = label;
            this.insertText = label;
            this.sortText = label;
            this.filterText = label;
        }

        public Builder setLabelDetails(CompletionItemLabelDetails labelDetails) {
            this.labelDetails = labelDetails;
            return this;
        }

        public Builder setKind(CompletionItemKind kind) {
            this.kind = kind;
            return this;
        }

        public Builder setKind(int kindValue) {
            this.kind = CompletionItemKind.fromValue(kindValue);
            return this;
        }

        public Builder setTags(List<CompletionItemTag> tags) {
            this.tags = tags;
            return this;
        }

        public Builder setDetail(String detail) {
            this.detail = detail;
            return this;
        }

        public Builder setDocumentation(MarkupContent documentation) {
            this.documentation = documentation;
            return this;
        }

        public Builder setDocumentation(String markdown) {
            this.documentation = (markdown != null && !markdown.isEmpty())
                    ? MarkupContent.markdown(markdown)
                    : null;
            return this;
        }

        public Builder setSortText(String sortText) {
            this.sortText = sortText;
            return this;
        }

        public Builder setFilterText(String filterText) {
            this.filterText = filterText;
            return this;
        }

        public Builder setInsertText(String insertText) {
            this.insertText = insertText;
            return this;
        }

        public Builder setInsertTextFormat(InsertTextFormat insertTextFormat) {
            this.insertTextFormat = insertTextFormat;
            return this;
        }

        public Builder setTextEdit(TextEdit textEdit) {
            this.textEdit = textEdit;
            return this;
        }

        public Builder setAdditionalTextEdits(List<TextEdit> additionalTextEdits) {
            this.additionalTextEdits = additionalTextEdits;
            return this;
        }

        public Builder setData(Object data) {
            this.data = data;
            return this;
        }

        public Builder setCursorOffset(int cursorOffset) {
            this.cursorOffset = cursorOffset;
            return this;
        }

        public Builder setReplaceLength(int replaceLength) {
            this.replaceLength = replaceLength;
            return this;
        }

        public Builder setReplaceAfterLength(int replaceAfterLength) {
            this.replaceAfterLength = replaceAfterLength;
            return this;
        }

        public Builder setSortScore(int sortScore) {
            this.sortScore = sortScore;
            return this;
        }

        public Builder setProximityBoost(int proximityBoost) {
            this.proximityBoost = proximityBoost;
            return this;
        }

        public Builder setSourceUri(String sourceUri) {
            this.sourceUri = sourceUri;
            return this;
        }

        public Builder setAutoImportPath(String autoImportPath) {
            this.autoImportPath = autoImportPath;
            return this;
        }

        public Builder setCustomColor(int customColor) {
            this.customColor = customColor;
            return this;
        }

        public Builder setSnippetChoice(boolean snippetChoice) {
            this.snippetChoice = snippetChoice;
            return this;
        }

        public Builder setSnippet(boolean snippet) {
            this.isSnippet = snippet;
            return this;
        }

        public Builder setCommitTriggerReRequest(boolean commitTriggerReRequest) {
            this.commitTriggerReRequest = commitTriggerReRequest;
            return this;
        }

        public Builder setType(Type type) {
            this.explicitType = type;
            return this;
        }

        public CompletionItem build() {
            return new CompletionItem(label, labelDetails, kind, tags, detail, documentation,
                    sortText, filterText, insertText, insertTextFormat, textEdit, additionalTextEdits,
                    data, cursorOffset, replaceLength, replaceAfterLength, sortScore,
                    proximityBoost, sourceUri, autoImportPath, customColor,
                    snippetChoice, isSnippet, commitTriggerReRequest, explicitType);
        }
    }
}
