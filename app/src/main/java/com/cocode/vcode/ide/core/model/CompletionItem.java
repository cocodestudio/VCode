package com.cocode.vcode.ide.core.model;

/**
 * Model representing an autocomplete suggestion item in the editor popup.
 */
public class CompletionItem {

    private final String label;
    private final String insertText;
    private final int cursorOffset;
    private String detail;
    private Type type;
    private int replaceLength = -1;
    private int initialReplaceLength = -1;
    private int replaceAfterLength = 0;
    private int sortScore = 0;
    private int initialSortScore = -1;
    /**
     * Absolute URI of the file this completion came from. Used by
     * cross-file completion to remember the source
     * of an export so the import-statement auto-insert can compute
     * the relative path. {@code null} for non-cross-file completions.
     */
    private String sourceUri;
    private String autoImportPath;
    private int proximityBoost = 0;
    private android.graphics.drawable.Drawable iconDrawable;
    private int customColor = 0;
    private java.util.List<com.cocode.vcode.ide.core.lsp.model.TextEdit> additionalTextEdits;
    /**
     * Dedicated trigger or filter prefix (e.g. for TextMate snippets where prefix differs
     * from display label).
     */
    private String filterText;
    private String doc;
    @androidx.annotation.Nullable
    private String documentation;
    private boolean snippetChoice = false;
    private boolean isSnippet = false;
    @androidx.annotation.Nullable
    private com.cocode.vcode.ide.core.lsp.model.InsertTextFormat insertTextFormat;

    public CompletionItem(String label, String insertText, String detail, Type type, int cursorOffset) {
        this.label = label;
        this.insertText = insertText;
        this.detail = detail;
        this.type = type;
        this.cursorOffset = cursorOffset;
    }

    public CompletionItem(String label, String insertText, String detail, Type type) {
        this(label, insertText, detail, type, 0);
    }

    public CompletionItem(String label, String insertText, String detail, String typeName) {
        this(label, insertText, detail, parseType(typeName), 0);
    }

    private static Type parseType(String typeName) {
        if (typeName == null) return Type.KEYWORD;
        for (Type t : Type.values()) {
            if (t.name().equalsIgnoreCase(typeName)) return t;
        }
        return Type.KEYWORD;
    }

    /**
     * Constructor with source-URI attached. Use for cross-file
     * completions so the import-statement auto-insert
     * can compute the relative path.
     */
    public CompletionItem(String label, String insertText, String detail, Type type, int cursorOffset, String sourceUri) {
        this.label = label;
        this.insertText = insertText;
        this.detail = detail;
        this.type = type;
        this.cursorOffset = cursorOffset;
        this.sourceUri = sourceUri;
    }

    /**
     * Copy constructor.
     */
    public CompletionItem(CompletionItem other) {
        this.label = other.label;
        this.insertText = other.insertText;
        this.detail = other.detail;
        this.type = other.type;
        this.cursorOffset = other.cursorOffset;
        this.replaceLength = other.replaceLength;
        this.initialReplaceLength = other.initialReplaceLength;
        this.replaceAfterLength = other.replaceAfterLength;
        this.sortScore = other.sortScore;
        this.initialSortScore = other.initialSortScore;
        this.sourceUri = other.sourceUri;
        this.autoImportPath = other.autoImportPath;
        this.proximityBoost = other.proximityBoost;
        this.iconDrawable = other.iconDrawable;
        this.customColor = other.customColor;
        this.additionalTextEdits = other.additionalTextEdits != null
                ? new java.util.ArrayList<>(other.additionalTextEdits) : null;
        this.filterText = other.filterText;
        this.documentation = other.documentation != null ? other.documentation : other.doc;
        this.doc = this.documentation;
        this.snippetChoice = other.snippetChoice;
        this.isSnippet = other.isSnippet;
        this.insertTextFormat = other.insertTextFormat;
    }

    public java.util.List<com.cocode.vcode.ide.core.lsp.model.TextEdit> getAdditionalTextEdits() {
        return additionalTextEdits;
    }

    public void setAdditionalTextEdits(java.util.List<com.cocode.vcode.ide.core.lsp.model.TextEdit> additionalTextEdits) {
        this.additionalTextEdits = additionalTextEdits;
    }

    /**
     * Returns the text to insert, falling back to label if insertText is null or empty.
     */
    public String getEffectiveInsertText() {
        return (insertText != null && !insertText.isEmpty()) ? insertText : label;
    }

    public String getInsertText() {
        return insertText;
    }

    public String getFilterText() {
        return filterText;
    }

    public void setFilterText(String filterText) {
        this.filterText = filterText;
    }

    public String getLabel() {
        return label;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    @androidx.annotation.Nullable
    public String getDocumentation() {
        return documentation != null ? documentation : doc;
    }

    public CompletionItem setDocumentation(@androidx.annotation.Nullable String documentation) {
        this.documentation = documentation;
        this.doc = documentation;
        return this;
    }

    public String getDoc() {
        return documentation != null ? documentation : doc;
    }

    public void setDoc(String doc) {
        this.doc = doc;
        this.documentation = doc;
    }

    public Type getType() {
        return type;
    }

    public boolean isSnippet() {
        return isSnippet || type == Type.SNIPPET
                || (insertTextFormat == com.cocode.vcode.ide.core.lsp.model.InsertTextFormat.SNIPPET);
    }

    public void setSnippet(boolean snippet) {
        this.isSnippet = snippet;
    }

    @androidx.annotation.Nullable
    public com.cocode.vcode.ide.core.lsp.model.InsertTextFormat getInsertTextFormat() {
        return insertTextFormat;
    }

    public void setInsertTextFormat(@androidx.annotation.Nullable com.cocode.vcode.ide.core.lsp.model.InsertTextFormat insertTextFormat) {
        this.insertTextFormat = insertTextFormat;
    }

    public boolean isSnippetChoice() {
        return snippetChoice;
    }

    public void setSnippetChoice(boolean snippetChoice) {
        this.snippetChoice = snippetChoice;
    }

    public void setType(Type type) {
        this.type = type;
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
        this.replaceAfterLength = replaceAfterLength;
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

    /**
     * Returns the absolute URI of the file this completion came
     * from, or {@code null} for non-cross-file completions.
     */
    public String getSourceUri() {
        return sourceUri;
    }

    /**
     * Sets the absolute URI of the file this completion came from.
     * Used by cross-file completion to remember the export's source
     * so the import-statement auto-insert can compute
     * the relative path.
     */
    public void setSourceUri(String sourceUri) {
        this.sourceUri = sourceUri;
    }

    public String getAutoImportPath() {
        return autoImportPath;
    }

    public void setAutoImportPath(String autoImportPath) {
        this.autoImportPath = autoImportPath;
    }

    public android.graphics.drawable.Drawable getIconDrawable() {
        return iconDrawable;
    }

    public void setIconDrawable(android.graphics.drawable.Drawable iconDrawable) {
        this.iconDrawable = iconDrawable;
    }

    public int getCustomColor() {
        return customColor;
    }

    public void setCustomColor(int customColor) {
        this.customColor = customColor;
    }

    /**
     * Returns the semantic proximity boost score for this item.
     * Uses explicitly configured values (140, 120, 100, 70, 40) or dynamically
     * infers from symbol type, detail, and declaration locality.
     */
    public int getProximityBoost() {
        if (proximityBoost > 0) {
            return proximityBoost;
        }
        return computeDefaultProximityBoost();
    }

    public void setProximityBoost(int proximityBoost) {
        this.proximityBoost = proximityBoost;
    }

    private int computeDefaultProximityBoost() {
        if (autoImportPath != null || (detail != null && detail.startsWith("Auto-import"))) {
            return 40; // Tier 5: Cross-file auto-imports
        }
        if (type == Type.SNIPPET) {
            return 40; // Tier 5: Template snippets
        }
        if (detail != null) {
            if (detail.equals("Local Variable") || detail.equals("Parameter") || detail.contains("member") || detail.equals("Property")) {
                return 140; // Tier 1: Local variables, parameters, members
            }
            if (detail.equals("Variable") || detail.equals("Function") || detail.equals("Global Variable") || detail.equals("Class") || detail.equals("Export") || detail.equals("Interface")) {
                return 120; // Tier 2: Top-level declarations & exports
            }
            if (detail.contains("CSS Class") || detail.contains("CSS ID") || detail.contains("CSS Variable")
                    || detail.contains("HTML ID") || detail.contains("HTML Class") || detail.contains("Linked Script")
                    || detail.contains("DOM") || detail.contains("Web API")) {
                return 100; // Tier 3: HTML linked/embedded globals, CSS classes/IDs/variables
            }
            if (detail.equals("Word")) {
                return 10; // Tier 6: Raw buffer text fallback words
            }
        }
        if (type == Type.VALUE || type == Type.FUNCTION) {
            return 120; // Tier 2 default for user values and functions
        }
        // Baseline Tier 4: Keywords, builtins, tags, attributes, CSS properties
        return 70;
    }

    /**
     * Returns the base priority rank for this item's Type.
     * Functions and user variables outrank static keywords and snippets.
     */
    public int getTypePriority() {
        if (type == null) return 0;
        switch (type) {
            case FUNCTION:
                return 7;
            case VALUE:
                return 6;
            case BUILTIN:
                return 5;
            case KEYWORD:
                return 4;
            case TAG:
                return 3;
            case ATTRIBUTE:
                return 3;
            case CSS_PROPERTY:
                return 3;
            case CSS_VALUE:
                return 2;
            case JSON_KEY:
                return 2;
            case SNIPPET:
                return 2;
            case FILE:
                return 1;
            case FOLDER:
                return 1;
            default:
                return 0;
        }
    }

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
}