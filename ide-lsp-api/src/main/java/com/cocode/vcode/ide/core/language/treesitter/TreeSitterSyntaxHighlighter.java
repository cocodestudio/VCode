package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.highlight.JsDocLineScanner;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentChangeListener;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.editor.text.Utf8EditRecord;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;

import java.io.Closeable;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * High-performance viewport syntax highlighter backed by native Tree-sitter queries.
 *
 * <p>Executes compiled {@code highlights.scm} queries directly against the in-memory
 * concrete syntax tree, spatially restricted to visible line bounds via query byte ranges.
 * This guarantees 100% grammar-accurate syntax colouring across arbitrary multi-line
 * constructs without the state-packing glitches inherent to regex line scanners.
 *
 * <p>Falls back seamlessly to language-specific {@link SyntaxHighlighter} implementations
 * whenever the native runtime is unavailable.
 */
public class TreeSitterSyntaxHighlighter extends SyntaxHighlighter implements Closeable {

    private final String languageId;
    private final SyntaxHighlighter fallbackHighlighter;

    protected final int colorFunction;
    protected final int colorType;
    protected final int colorTag;
    protected final int colorAttribute;
    protected final int colorProperty;
    protected final int colorVariable;
    protected final int colorKeywordOverride;
    protected final int colorStringOverride;
    protected final int colorNumberOverride;
    protected final int colorOperatorOverride;
    protected final int colorBooleanOverride;
    protected final int colorColonOverride;
    protected final int colorCommaOverride;
    private final boolean isJsOrTs;
    private final JsDocLineScanner.JsDocColors jsDocColors;

    private static final int MAX_PENDING_EDITS = 64;

    private volatile boolean closed = false;
    @Nullable
    private volatile String documentUri;
    @Nullable
    private volatile String fallbackBufferUri;

    private final Object editQueueLock = new Object();
    private final List<Utf8EditRecord> pendingEdits = new ArrayList<>();
    private Content attachedContent;
    private ContentChangeListener editListener;

    public TreeSitterSyntaxHighlighter(@Nullable SyntaxColorPalette palette,
                                       @NonNull String languageId,
                                       @Nullable SyntaxHighlighter fallbackHighlighter) {
        super(palette);
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.fallbackHighlighter = fallbackHighlighter;

        SyntaxColorPalette activePalette = palette != null ? palette : SyntaxColorPalette.Global.get();
        if ("html".equalsIgnoreCase(languageId) || "htm".equalsIgnoreCase(languageId)) {
            this.colorTag = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_TAG);
            this.colorAttribute = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
            this.colorProperty = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
            this.colorFunction = activePalette.getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
            this.colorType = activePalette.getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
            this.colorVariable = 0;
            this.colorKeywordOverride = 0;
            this.colorStringOverride = 0;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_BRACKET);
            this.colorBooleanOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JS_BOOLEAN);
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        } else if ("css".equalsIgnoreCase(languageId) || "scss".equalsIgnoreCase(languageId) || "less".equalsIgnoreCase(languageId)) {
            this.colorTag = activePalette.getColor(SyntaxColorPalette.COLOR_CSS_SELECTOR);
            this.colorAttribute = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
            this.colorProperty = activePalette.getColor(SyntaxColorPalette.COLOR_CSS_PROPERTY);
            this.colorFunction = activePalette.getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
            this.colorType = activePalette.getColor(SyntaxColorPalette.COLOR_CSS_PROPERTY);
            this.colorVariable = 0;
            this.colorKeywordOverride = activePalette.getColor(SyntaxColorPalette.COLOR_CSS_AT_RULE);
            this.colorStringOverride = activePalette.getColor(SyntaxColorPalette.COLOR_CSS_VALUE);
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_BRACKET);
            this.colorBooleanOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JS_BOOLEAN);
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        } else if ("json".equalsIgnoreCase(languageId) || "jsonc".equalsIgnoreCase(languageId)) {
            this.colorTag = 0;
            this.colorAttribute = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_KEY);
            this.colorProperty = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_KEY);
            this.colorFunction = 0;
            this.colorType = 0;
            this.colorVariable = 0;
            this.colorKeywordOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_NULL);
            this.colorStringOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_STRING);
            this.colorNumberOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_NUMBER);
            this.colorOperatorOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_BRACKET);
            this.colorBooleanOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_BOOLEAN);
            this.colorColonOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_COLON);
            this.colorCommaOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JSON_COMMA);
        } else if ("markdown".equalsIgnoreCase(languageId) || "md".equalsIgnoreCase(languageId)) {
            this.colorTag = 0;
            this.colorAttribute = 0;
            this.colorProperty = activePalette.getColor(SyntaxColorPalette.COLOR_MD_HEADER);
            this.colorFunction = activePalette.getColor(SyntaxColorPalette.COLOR_MD_BOLD);
            this.colorType = activePalette.getColor(SyntaxColorPalette.COLOR_MD_ITALIC);
            this.colorVariable = 0;
            this.colorKeywordOverride = activePalette.getColor(SyntaxColorPalette.COLOR_MD_HEADER);
            this.colorStringOverride = activePalette.getColor(SyntaxColorPalette.COLOR_MD_CODE);
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0;
            this.colorBooleanOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JS_BOOLEAN);
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        } else {
            this.colorTag = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_TAG);
            this.colorAttribute = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
            this.colorProperty = activePalette.getColor(SyntaxColorPalette.COLOR_HTML_ATTRIBUTE);
            this.colorFunction = activePalette.getColor(SyntaxColorPalette.COLOR_JS_FUNCTION);
            this.colorType = activePalette.getColor(SyntaxColorPalette.COLOR_CSS_PROPERTY);
            this.colorVariable = 0;
            this.colorKeywordOverride = 0;
            this.colorStringOverride = 0;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0;
            this.colorBooleanOverride = activePalette.getColor(SyntaxColorPalette.COLOR_JS_BOOLEAN);
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        }
        this.isJsOrTs = "javascript".equalsIgnoreCase(languageId)
                || "js".equalsIgnoreCase(languageId)
                || "typescript".equalsIgnoreCase(languageId)
                || "ts".equalsIgnoreCase(languageId);
        this.jsDocColors = new JsDocLineScanner.JsDocColors(
                colorComment,
                colorKeywordOverride != 0 ? colorKeywordOverride : colorKeyword,
                colorType,
                colorOperatorOverride != 0 ? colorOperatorOverride : colorOperator,
                colorStringOverride != 0 ? colorStringOverride : colorString,
                colorNumberOverride != 0 ? colorNumberOverride : colorNumber,
                colorBooleanOverride,
                colorAttribute);
    }

    /**
     * Test-only constructor skipping Android Context and system color lookups.
     */
    public TreeSitterSyntaxHighlighter(@NonNull String languageId,
                                      @Nullable SyntaxHighlighter fallbackHighlighter) {
        super(0xFF767FAC, 0xFF9ECE6A, 0xFFBB9AF7, 0xFFFF9E64, 0xFF89DCEB);
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.fallbackHighlighter = fallbackHighlighter;

        if ("html".equalsIgnoreCase(languageId) || "htm".equalsIgnoreCase(languageId)) {
            this.colorFunction = 0xFF7DCFFF;
            this.colorType = 0xFF7DCFFF;
            this.colorTag = 0xFFF7768E;
            this.colorAttribute = 0xFFE0AF68;
            this.colorProperty = 0xFFE0AF68;
            this.colorVariable = 0;
            this.colorKeywordOverride = 0;
            this.colorStringOverride = 0;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0xFF7DCFFF;
            this.colorBooleanOverride = 0xFFF7768E;
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        } else if ("css".equalsIgnoreCase(languageId) || "scss".equalsIgnoreCase(languageId) || "less".equalsIgnoreCase(languageId)) {
            this.colorFunction = 0xFF7DCFFF;
            this.colorType = 0xFF7AA2F7;
            this.colorTag = 0xFFF7768E;
            this.colorAttribute = 0xFFE0AF68;
            this.colorProperty = 0xFF7AA2F7;
            this.colorVariable = 0;
            this.colorKeywordOverride = 0xFFFF9E64;
            this.colorStringOverride = 0xFFBB9AF7;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0xFF7DCFFF;
            this.colorBooleanOverride = 0xFFF7768E;
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        } else if ("json".equalsIgnoreCase(languageId) || "jsonc".equalsIgnoreCase(languageId)) {
            this.colorFunction = 0;
            this.colorType = 0;
            this.colorTag = 0;
            this.colorAttribute = 0xFF7DCFFF;
            this.colorProperty = 0xFF7DCFFF;
            this.colorVariable = 0;
            this.colorKeywordOverride = 0xFFF7768E;
            this.colorStringOverride = 0xFF9ECE6A;
            this.colorNumberOverride = 0xFFFF9E64;
            this.colorOperatorOverride = 0xFF89DCEB;
            this.colorBooleanOverride = 0xFFF7768E;
            this.colorColonOverride = 0xFF7B82A0;
            this.colorCommaOverride = 0xFF7B82A0;
        } else if ("markdown".equalsIgnoreCase(languageId) || "md".equalsIgnoreCase(languageId)) {
            this.colorFunction = 0xFFF7768E;
            this.colorType = 0xFFBB9AF7;
            this.colorTag = 0;
            this.colorAttribute = 0;
            this.colorProperty = 0xFF7AA2F7;
            this.colorVariable = 0;
            this.colorKeywordOverride = 0xFF7AA2F7;
            this.colorStringOverride = 0xFF9ECE6A;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0;
            this.colorBooleanOverride = 0xFFF7768E;
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        } else {
            this.colorFunction = 0xFF7DCFFF;
            this.colorType = 0xFF7AA2F7;
            this.colorTag = 0xFFF7768E;
            this.colorAttribute = 0xFFE0AF68;
            this.colorProperty = 0xFF7AA2F7;
            this.colorVariable = 0;
            this.colorKeywordOverride = 0;
            this.colorStringOverride = 0;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0;
            this.colorBooleanOverride = 0xFFF7768E;
            this.colorColonOverride = 0;
            this.colorCommaOverride = 0;
        }
        this.isJsOrTs = "javascript".equalsIgnoreCase(languageId)
                || "js".equalsIgnoreCase(languageId)
                || "typescript".equalsIgnoreCase(languageId)
                || "ts".equalsIgnoreCase(languageId);
        this.jsDocColors = new JsDocLineScanner.JsDocColors(
                colorComment,
                colorKeywordOverride != 0 ? colorKeywordOverride : colorKeyword,
                colorType,
                colorOperatorOverride != 0 ? colorOperatorOverride : colorOperator,
                colorStringOverride != 0 ? colorStringOverride : colorString,
                colorNumberOverride != 0 ? colorNumberOverride : colorNumber,
                colorBooleanOverride,
                colorAttribute);
    }

    @NonNull
    public String getLanguageId() {
        return languageId;
    }

    @Override
    public void setDocumentUri(@Nullable String uri) {
        this.documentUri = (uri != null && !uri.isEmpty()) ? uri : null;
    }

    @Override
    public boolean requiresViewportRehighlightOnEdit() {
        return true;
    }

    @Nullable
    public String getDocumentUri() {
        return documentUri;
    }

    @Nullable
    public SyntaxHighlighter getFallbackHighlighter() {
        return fallbackHighlighter;
    }

    @Override
    public List<HighlightToken> tokenizeLine(String lineStr, int lineIndex, int startState) {
        if (fallbackHighlighter != null) {
            return fallbackHighlighter.tokenizeLine(lineStr, lineIndex, startState);
        }
        return super.tokenizeLine(lineStr, lineIndex, startState);
    }

    @Override
    public int computeEndState(ContentLine line, int startState) {
        if (fallbackHighlighter != null) {
            return fallbackHighlighter.computeEndState(line, startState);
        }
        return super.computeEndState(line, startState);
    }

    @Override
    public int getLastLineState() {
        if (fallbackHighlighter != null) {
            return fallbackHighlighter.getLastLineState();
        }
        return super.getLastLineState();
    }

    @Override
    public void setContent(Content content) {
        super.setContent(content);
        ensureEditListenerAttached(content);
    }

    @Override
    public void highlightViewport(Content content, int startLine, int endLine) {
        if (content == null || closed) return;
        ensureEditListenerAttached(content);

        int lineCount = content.lineCount();
        int safeStart = Math.max(0, startLine);
        int safeEnd = Math.min(lineCount - 1, endLine);
        if (safeStart > safeEnd) return;

        if (!TreeSitterNativePort.Global.get().isAvailable() || shouldUseFallbackForUri()) {
            runFallbackHighlight(content, safeStart, safeEnd);
            return;
        }

        int[] rawTokens = null;
        boolean hasNativeTree = false;
        try (CstLease lease = acquireLeaseForContent(content)) {
            long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
            if (treePtr != 0L) {
                hasNativeTree = true;
                int queryStartByte = content.getUtf8ByteOffset(safeStart, 0);
                int queryEndByte = content.getUtf8ByteOffset(safeEnd, content.getLineLength(safeEnd));
                try {
                    rawTokens = TreeSitterNativePort.Global.get()
                            .getViewportHighlightTokens(treePtr, queryStartByte, queryEndByte);
                } catch (Throwable ignored) {
                    rawTokens = null;
                }
            }
        }

        if (!hasNativeTree) {
            runFallbackHighlight(content, safeStart, safeEnd);
            return;
        }

        if (rawTokens == null) {
            for (int r = safeStart; r <= safeEnd; r++) {
                ContentLine line = content.getLine(r);
                List<HighlightToken> existing = line.getTokens();
                if (existing != null && existing.isEmpty()) {
                    line.markTokensDirty();
                }
            }
            runFallbackHighlight(content, safeStart, safeEnd);
            return;
        }

        if (rawTokens.length == 0) {
            for (int r = safeStart; r <= safeEnd; r++) {
                content.getLine(r).setTokens(new ArrayList<>());
            }
            return;
        }

        Map<Integer, List<HighlightToken>> lineMap = new HashMap<>();
        int tokenCount = rawTokens.length / 7;
        for (int k = 0; k < tokenCount; k++) {
            int base = k * 7;
            int startRow = rawTokens[base + 2];
            int startCol = rawTokens[base + 3];
            int endRow = rawTokens[base + 4];
            int endCol = rawTokens[base + 5];
            int tokenType = rawTokens[base + 6];

            if (startRow > endRow) continue;
            int color = getColorForType(tokenType);
            if (color == 0) continue;

            if (tokenType == HighlightToken.TYPE_COMMENT && isJsOrTs
                    && startRow >= 0 && startRow < lineCount
                    && JsDocLineScanner.isJsDocOpener(content.getLine(startRow), startCol)) {
                int firstVisible = Math.max(startRow, safeStart);
                int lastVisible = Math.min(endRow, safeEnd);
                int typeBraceDepth = 0;
                if (firstVisible > startRow) {
                    int startState = content.getLine(firstVisible).getTokenizerStartState();
                    if ((startState & (1 << 26)) != 0) {
                        typeBraceDepth = (startState >>> 23) & 0x7;
                    } else if (firstVisible - startRow <= 64) {
                        for (int pre = startRow; pre < firstVisible; pre++) {
                            ContentLine preLine = content.getLine(pre);
                            int preStart = (pre == startRow) ? Math.max(0, Math.min(startCol, preLine.length())) : 0;
                            typeBraceDepth = JsDocLineScanner.scanLine(
                                    pre, preLine, preStart, preLine.length(), typeBraceDepth, jsDocColors, null);
                        }
                    }
                }
                for (int r = firstVisible; r <= lastVisible; r++) {
                    if (r < 0 || r >= lineCount) continue;
                    ContentLine lineObj = content.getLine(r);
                    int lineLen = lineObj.length();
                    int sCol = (r == startRow) ? Math.max(0, Math.min(startCol, lineLen)) : 0;
                    int eCol = (r == endRow) ? Math.max(sCol, Math.min(endCol, lineLen)) : lineLen;
                    if (eCol > sCol) {
                        List<HighlightToken> target = lineMap.computeIfAbsent(r, key -> new ArrayList<>());
                        typeBraceDepth = JsDocLineScanner.scanLine(
                                r, lineObj, sCol, eCol, typeBraceDepth, jsDocColors, target);
                    }
                }
                continue;
            }

            if (startRow == endRow) {
                if (startRow >= safeStart && startRow <= safeEnd && startRow < lineCount) {
                    int lineLen = content.lineLength(startRow);
                    int sCol = Math.max(0, Math.min(startCol, lineLen));
                    int eCol = Math.max(sCol, Math.min(endCol, lineLen));
                    if (eCol > sCol) {
                        lineMap.computeIfAbsent(startRow, key -> new ArrayList<>())
                               .add(new HighlightToken(startRow, sCol, eCol, color, tokenType, false, false, 0, null));
                    }
                }
            } else {
                for (int r = Math.max(startRow, safeStart); r <= Math.min(endRow, safeEnd); r++) {
                    if (r < 0 || r >= lineCount) continue;
                    int lineLen = content.lineLength(r);
                    int sCol = (r == startRow) ? Math.max(0, Math.min(startCol, lineLen)) : 0;
                    int eCol = (r == endRow) ? Math.max(sCol, Math.min(endCol, lineLen)) : lineLen;
                    if (eCol > sCol) {
                        lineMap.computeIfAbsent(r, key -> new ArrayList<>())
                               .add(new HighlightToken(r, sCol, eCol, color, tokenType, false, false, 0, null));
                    }
                }
            }
        }

        for (int r = safeStart; r <= safeEnd; r++) {
            List<HighlightToken> lineTokens = lineMap.get(r);
            if (lineTokens == null) {
                lineTokens = new ArrayList<>();
            } else {
                lineTokens = deduplicateAndSort(lineTokens);
            }
            content.getLine(r).setTokens(lineTokens);
        }
    }

    @Override
    public List<HighlightToken> highlightLines(Content content, int startLine, int endLine) {
        if (content == null) return new ArrayList<>();

        int lineCount = content.lineCount();
        int safeStart = Math.max(0, startLine);
        int safeEnd = Math.min(lineCount - 1, endLine);
        if (safeStart > safeEnd) return new ArrayList<>();

        highlightViewport(content, safeStart, safeEnd);

        List<HighlightToken> allTokens = new ArrayList<>();
        for (int r = safeStart; r <= safeEnd; r++) {
            List<HighlightToken> lineTokens = content.getLine(r).getTokens();
            if (lineTokens != null) {
                allTokens.addAll(lineTokens);
            }
        }
        return allTokens;
    }

    protected int getColorForType(int tokenType) {
        switch (tokenType) {
            case HighlightToken.TYPE_KEYWORD:
                return colorKeywordOverride != 0 ? colorKeywordOverride : colorKeyword;
            case HighlightToken.TYPE_STRING:
                return colorStringOverride != 0 ? colorStringOverride : colorString;
            case HighlightToken.TYPE_NUMBER:
                return colorNumberOverride != 0 ? colorNumberOverride : colorNumber;
            case HighlightToken.TYPE_FUNCTION:
                return colorFunction;
            case HighlightToken.TYPE_TYPE:
                return colorType;
            case HighlightToken.TYPE_VARIABLE:
                return colorVariable;
            case HighlightToken.TYPE_COMMENT:
                return colorComment;
            case HighlightToken.TYPE_TAG:
                return colorTag;
            case HighlightToken.TYPE_ATTRIBUTE:
                return colorAttribute;
            case HighlightToken.TYPE_OPERATOR:
                return colorOperatorOverride != 0 ? colorOperatorOverride : colorOperator;
            case HighlightToken.TYPE_PROPERTY:
                return colorProperty;
            case HighlightToken.TYPE_BOOLEAN:
                return colorBooleanOverride;
            case HighlightToken.TYPE_COLON:
                return colorColonOverride != 0 ? colorColonOverride : (colorOperatorOverride != 0 ? colorOperatorOverride : colorOperator);
            case HighlightToken.TYPE_COMMA:
                return colorCommaOverride != 0 ? colorCommaOverride : (colorOperatorOverride != 0 ? colorOperatorOverride : colorOperator);
            default:
                return 0;
        }
    }

    private List<HighlightToken> deduplicateAndSort(List<HighlightToken> tokens) {
        if (tokens.size() <= 1) return tokens;
        tokens.sort((a, b) -> {
            if (a.startCol != b.startCol) return Integer.compare(a.startCol, b.startCol);
            return Integer.compare(b.endCol, a.endCol);
        });

        List<HighlightToken> result = new ArrayList<>(tokens.size());
        for (HighlightToken t : tokens) {
            if (result.isEmpty()) {
                result.add(t);
                continue;
            }
            HighlightToken prev = result.get(result.size() - 1);
            if (prev.startCol == t.startCol && prev.endCol == t.endCol) {
                if (prev.tokenType == HighlightToken.TYPE_VARIABLE && t.tokenType != HighlightToken.TYPE_VARIABLE) {
                    result.set(result.size() - 1, t);
                }
            } else if (t.startCol >= prev.endCol) {
                result.add(t);
            } else if (t.endCol <= prev.endCol) {
                if (prev.tokenType == HighlightToken.TYPE_VARIABLE) {
                    result.set(result.size() - 1, t);
                }
            } else {
                result.add(t);
            }
        }
        return result;
    }

    private void ensureEditListenerAttached(@Nullable Content content) {
        if (closed || content == null) return;
        synchronized (editQueueLock) {
            if (attachedContent == content) return;
            detachEditListenerLocked();
            attachedContent = content;
            pendingEdits.clear();
            final WeakReference<TreeSitterSyntaxHighlighter> weakSelf = new WeakReference<>(this);
            editListener = new ContentChangeListener() {
                @Override
                public void onInsert(int line, int column, CharSequence inserted) {
                }

                @Override
                public void onDelete(int startLine, int startColumn, int endLine, int endColumn) {
                }

                @Override
                public void onUtf8Edit(long fromVersion, long toVersion,
                                       int startByte, int oldEndByte, int newEndByte,
                                       int startRow, int startColByte,
                                       int oldEndRow, int oldEndColByte,
                                       int newEndRow, int newEndColByte) {
                    TreeSitterSyntaxHighlighter self = weakSelf.get();
                    if (self == null) return;
                    self.recordEdit(fromVersion, toVersion,
                            startByte, oldEndByte, newEndByte,
                            startRow, startColByte,
                            oldEndRow, oldEndColByte,
                            newEndRow, newEndColByte);
                }
            };
            content.addChangeListener(editListener);
        }
        if (fallbackHighlighter != null) {
            fallbackHighlighter.setContent(content);
        }
    }

    private void detachEditListenerLocked() {
        if (attachedContent != null && editListener != null) {
            attachedContent.removeChangeListener(editListener);
        }
        attachedContent = null;
        editListener = null;
        pendingEdits.clear();
    }

    private void recordEdit(long fromVersion, long toVersion,
                            int startByte, int oldEndByte, int newEndByte,
                            int startRow, int startColByte,
                            int oldEndRow, int oldEndColByte,
                            int newEndRow, int newEndColByte) {
        synchronized (editQueueLock) {
            if (closed) return;
            if (pendingEdits.size() >= MAX_PENDING_EDITS) {
                // Overflow or huge burst — clear queue to force clean full reparse instead of unbounded growth.
                pendingEdits.clear();
                return;
            }
            if (!pendingEdits.isEmpty()) {
                Utf8EditRecord last = pendingEdits.get(pendingEdits.size() - 1);
                if (last.toVersion != fromVersion) {
                    pendingEdits.clear();
                }
            }
            pendingEdits.add(new Utf8EditRecord(
                    fromVersion, toVersion,
                    startByte, oldEndByte, newEndByte,
                    startRow, startColByte,
                    oldEndRow, oldEndColByte,
                    newEndRow, newEndColByte));
        }
    }

    private boolean shouldUseFallbackForUri() {
        String uri = this.documentUri;
        if (uri == null || uri.isEmpty()) {
            return false;
        }
        String lower = uri.toLowerCase(java.util.Locale.ROOT);
        // Bundled Tree-sitter grammars are pure TS and CSS; route TSX, SCSS, and Less to their dedicated fallbacks.
        return lower.endsWith(".tsx") || lower.endsWith(".scss") || lower.endsWith(".less");
    }

    private void runFallbackHighlight(@NonNull Content content, int safeStart, int safeEnd) {
        if (fallbackHighlighter != null) {
            fallbackHighlighter.highlightViewport(content, safeStart, safeEnd);
        } else {
            super.highlightViewport(content, safeStart, safeEnd);
        }
    }

    @Nullable
    private CstLease acquireLeaseForContent(@NonNull Content content) {
        if (closed) {
            return null;
        }
        List<Utf8EditRecord> editsSnapshot;
        synchronized (editQueueLock) {
            if (pendingEdits.isEmpty()) {
                editsSnapshot = null;
            } else {
                editsSnapshot = new ArrayList<>(pendingEdits);
                pendingEdits.clear();
            }
        }
        String key = documentUri;
        if (key == null || key.isEmpty()) {
            key = fallbackBufferUri;
            if (key == null) {
                key = "buffer://highlighter/" + languageId + "/" + System.identityHashCode(content);
                fallbackBufferUri = key;
            }
        }
        return SyntaxTreePort.Global.get().acquireForContent(key, languageId, content, editsSnapshot);
    }

    @Override
    public synchronized void close() {
        closed = true;
        synchronized (editQueueLock) {
            detachEditListenerLocked();
        }
        if (fallbackBufferUri != null) {
            SyntaxTreePort.Global.get().onDocumentClosed(fallbackBufferUri);
            fallbackBufferUri = null;
        }
        if (fallbackHighlighter instanceof Closeable) {
            try {
                ((Closeable) fallbackHighlighter).close();
            } catch (Exception ignored) {
            }
        }
    }
}
