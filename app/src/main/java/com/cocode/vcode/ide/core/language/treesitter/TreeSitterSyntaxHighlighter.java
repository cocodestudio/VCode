package com.cocode.vcode.ide.core.language.treesitter;

import android.content.Context;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentChangeListener;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.TextSource;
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
    private final TreeSitterSyntaxParser parser;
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

    private static final int MAX_PENDING_EDITS = 64;

    private ParseResult currentParseResult;
    private long lastContentVersion = -1L;
    private boolean closed = false;

    private final Object editQueueLock = new Object();
    private final List<TreeSitterSyntaxParser.Utf8EditRecord> pendingEdits = new ArrayList<>();
    private Content attachedContent;
    private ContentChangeListener editListener;

    public TreeSitterSyntaxHighlighter(@NonNull Context context,
                                      @NonNull String languageId,
                                      @Nullable SyntaxHighlighter fallbackHighlighter) {
        super(context);
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.fallbackHighlighter = fallbackHighlighter;
        this.parser = new TreeSitterSyntaxParser(languageId);

        Context appCtx = context.getApplicationContext();
        if ("html".equalsIgnoreCase(languageId) || "htm".equalsIgnoreCase(languageId)) {
            this.colorTag = resolveColor(appCtx, R.color.vcode_color_html_tag);
            this.colorAttribute = resolveColor(appCtx, R.color.vcode_color_html_attribute);
            this.colorProperty = resolveColor(appCtx, R.color.vcode_color_html_attribute);
            this.colorFunction = resolveColor(appCtx, R.color.vcode_color_js_function);
            this.colorType = resolveColor(appCtx, R.color.vcode_color_js_function);
            this.colorVariable = 0;
            this.colorKeywordOverride = 0;
            this.colorStringOverride = 0;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = resolveColor(appCtx, R.color.vcode_color_html_bracket);
        } else if ("css".equalsIgnoreCase(languageId) || "scss".equalsIgnoreCase(languageId)) {
            this.colorTag = resolveColor(appCtx, R.color.vcode_color_css_selector);
            this.colorAttribute = resolveColor(appCtx, R.color.vcode_color_css_property);
            this.colorProperty = resolveColor(appCtx, R.color.vcode_color_css_property);
            this.colorFunction = resolveColor(appCtx, R.color.vcode_color_css_selector);
            this.colorType = resolveColor(appCtx, R.color.vcode_color_css_property);
            this.colorVariable = 0;
            this.colorKeywordOverride = resolveColor(appCtx, R.color.vcode_color_css_at_rule);
            this.colorStringOverride = resolveColor(appCtx, R.color.vcode_color_css_value);
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = resolveColor(appCtx, R.color.vcode_color_html_bracket);
        } else if ("json".equalsIgnoreCase(languageId) || "jsonc".equalsIgnoreCase(languageId)) {
            this.colorTag = 0;
            this.colorAttribute = resolveColor(appCtx, R.color.vcode_color_json_key);
            this.colorProperty = resolveColor(appCtx, R.color.vcode_color_json_key);
            this.colorFunction = 0;
            this.colorType = 0;
            this.colorVariable = 0;
            this.colorKeywordOverride = resolveColor(appCtx, R.color.vcode_color_json_boolean);
            this.colorStringOverride = resolveColor(appCtx, R.color.vcode_color_json_string);
            this.colorNumberOverride = resolveColor(appCtx, R.color.vcode_color_json_number);
            this.colorOperatorOverride = resolveColor(appCtx, R.color.vcode_color_json_bracket);
        } else if ("markdown".equalsIgnoreCase(languageId) || "md".equalsIgnoreCase(languageId)) {
            this.colorTag = 0;
            this.colorAttribute = 0;
            this.colorProperty = resolveColor(appCtx, R.color.vcode_color_md_header);
            this.colorFunction = resolveColor(appCtx, R.color.vcode_color_md_bold);
            this.colorType = resolveColor(appCtx, R.color.vcode_color_md_italic);
            this.colorVariable = 0;
            this.colorKeywordOverride = resolveColor(appCtx, R.color.vcode_color_md_header);
            this.colorStringOverride = resolveColor(appCtx, R.color.vcode_color_md_code);
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0;
        } else {
            // JavaScript, TypeScript, and standard scripting languages
            this.colorTag = resolveColor(appCtx, R.color.vcode_color_html_tag);
            this.colorAttribute = resolveColor(appCtx, R.color.vcode_color_html_attribute);
            this.colorProperty = resolveColor(appCtx, R.color.vcode_color_html_attribute);
            this.colorFunction = resolveColor(appCtx, R.color.vcode_color_js_function);
            this.colorType = resolveColor(appCtx, R.color.vcode_color_js_function);
            this.colorVariable = 0;
            this.colorKeywordOverride = 0;
            this.colorStringOverride = 0;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0;
        }
    }

    /**
     * Test-only constructor skipping Android Context and system color lookups.
     */
    public TreeSitterSyntaxHighlighter(@NonNull String languageId,
                                      @Nullable SyntaxHighlighter fallbackHighlighter) {
        super(0xFF565F89, 0xFF9ECE6A, 0xFFBB9AF7, 0xFFFF9E64, 0xFF89DCEB);
        this.languageId = Objects.requireNonNull(languageId, "languageId must not be null");
        this.fallbackHighlighter = fallbackHighlighter;
        this.parser = new TreeSitterSyntaxParser(languageId);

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
        } else if ("css".equalsIgnoreCase(languageId) || "scss".equalsIgnoreCase(languageId)) {
            this.colorFunction = 0xFFF7768E;
            this.colorType = 0xFF7AA2F7;
            this.colorTag = 0xFFF7768E;
            this.colorAttribute = 0xFF7AA2F7;
            this.colorProperty = 0xFF7AA2F7;
            this.colorVariable = 0;
            this.colorKeywordOverride = 0xFFFF9E64;
            this.colorStringOverride = 0xFFBB9AF7;
            this.colorNumberOverride = 0;
            this.colorOperatorOverride = 0xFF7DCFFF;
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
            this.colorOperatorOverride = 0xFF000CBF;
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
        }
    }

    private static int resolveColor(@Nullable Context context, int resId) {
        if (context == null) return 0;
        try {
            return ContextCompat.getColor(context, resId);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    @NonNull
    public String getLanguageId() {
        return languageId;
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
        if (content == null) return;
        ensureEditListenerAttached(content);

        int lineCount = content.lineCount();
        int safeStart = Math.max(0, startLine);
        int safeEnd = Math.min(lineCount - 1, endLine);
        if (safeStart > safeEnd) return;

        ParseResult pr = getOrUpdateParseResult(content);
        if (pr == null || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            if (fallbackHighlighter != null) {
                fallbackHighlighter.highlightViewport(content, safeStart, safeEnd);
            } else {
                super.highlightViewport(content, safeStart, safeEnd);
            }
            return;
        }

        long treePtr = pr.getNativeTreeHandle();
        int queryStartByte = content.getUtf8ByteOffset(safeStart, 0);
        int queryEndByte = content.getUtf8ByteOffset(safeEnd, content.getLineLength(safeEnd));

        int[] rawTokens;
        try {
            rawTokens = NativeTreeSitterBridge.nativeGetViewportHighlightTokens(treePtr, queryStartByte, queryEndByte);
        } catch (Throwable ignored) {
            rawTokens = null;
        }

        if (rawTokens == null) {
            for (int r = safeStart; r <= safeEnd; r++) {
                ContentLine line = content.getLine(r);
                List<HighlightToken> existing = line.getTokens();
                if (existing != null && existing.isEmpty()) {
                    line.markTokensDirty();
                }
            }
            if (fallbackHighlighter != null) {
                fallbackHighlighter.highlightViewport(content, safeStart, safeEnd);
            } else {
                super.highlightViewport(content, safeStart, safeEnd);
            }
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
                TreeSitterSyntaxParser.Utf8EditRecord last = pendingEdits.get(pendingEdits.size() - 1);
                if (last.toVersion != fromVersion) {
                    pendingEdits.clear();
                }
            }
            pendingEdits.add(new TreeSitterSyntaxParser.Utf8EditRecord(
                    fromVersion, toVersion,
                    startByte, oldEndByte, newEndByte,
                    startRow, startColByte,
                    oldEndRow, oldEndColByte,
                    newEndRow, newEndColByte));
        }
    }

    private synchronized ParseResult getOrUpdateParseResult(Content content) {
        if (content == null || closed) return null;
        long version = content.getVersion();
        if (currentParseResult != null && !currentParseResult.isClosed() && lastContentVersion == version) {
            return currentParseResult;
        }

        List<TreeSitterSyntaxParser.Utf8EditRecord> editsSnapshot;
        synchronized (editQueueLock) {
            if (pendingEdits.isEmpty()) {
                editsSnapshot = null;
            } else {
                editsSnapshot = new ArrayList<>(pendingEdits);
                pendingEdits.clear();
            }
        }

        // Snapshot text and verify version did not change concurrently between queue drain and read.
        String text = content.getText();
        long postReadVersion = content.getVersion();
        if (postReadVersion != version) {
            version = postReadVersion;
            editsSnapshot = null;
        }

        ParseResult oldResult = currentParseResult;
        boolean canApplyIncremental = oldResult != null
                && !oldResult.isClosed()
                && oldResult.getNativeTreeHandle() != 0L
                && editsSnapshot != null
                && !editsSnapshot.isEmpty()
                && editsSnapshot.get(0).fromVersion == lastContentVersion
                && editsSnapshot.get(editsSnapshot.size() - 1).toVersion == version;

        ParseResult newResult;
        try {
            if (canApplyIncremental) {
                newResult = parser.parseIncrementalEdits(TextSource.from(text), editsSnapshot, oldResult, null);
            } else {
                newResult = parser.parse(TextSource.from(text), null);
            }
        } catch (Throwable t) {
            newResult = null;
        }

        if (newResult != null && newResult != oldResult) {
            if (oldResult != null && !oldResult.isClosed()) {
                oldResult.close();
            }
            currentParseResult = newResult;
            lastContentVersion = version;
        }
        return currentParseResult;
    }

    @Override
    public synchronized void close() {
        closed = true;
        synchronized (editQueueLock) {
            detachEditListenerLocked();
        }
        if (currentParseResult != null && !currentParseResult.isClosed()) {
            currentParseResult.close();
            currentParseResult = null;
        }
        if (parser != null) {
            parser.close();
        }
    }
}
