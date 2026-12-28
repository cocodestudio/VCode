package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.indent.IndentationEngine;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FoldingRangeKind;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.model.SearchResult;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.views.TextDecorationManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Owns the mutable document, cursor/selection, configuration, snippet session, and decoration
 * layers for an editor instance so layout, rendering, input, and touch controllers read from one
 * coherent model.
 */
public final class EditorState {

    /**
     * Tunable typography and editing-behavior flags derived from {@link AppSettings}.
     */
    public static final class EditorConfig {
        public float fontSizeSp = 14f;
        public int tabSize = 2;
        public String tabSpaces = "  ";
        public boolean insertSpaces = true;
        public boolean wordWrap = false;
        public boolean showSquigglyLines = true;
        public boolean rainbowBrackets = true;
        public boolean bracketHighlighting = true;
        public boolean autoCloseBrackets = true;
        public boolean autoCloseQuotes = true;
        public boolean autoCloseHtmlTags = true;
        public boolean autoIndent = true;
        public boolean deleteMatchingPairs = true;
        public boolean acceptCompletionOnEnter = false;
        public boolean forceLargeFileHighlighting = false;
        public boolean readOnly = false;
    }

    /**
     * Holds diagnostics, search highlights, bracket pairs, fold state, and custom text
     * decorations painted over the document buffer.
     */
    public static final class DecorationLayer {
        @NonNull
        public List<Problem> currentProblems = new ArrayList<>();
        @Nullable
        public ContentPosition bracketMatchOpen = null;
        @Nullable
        public ContentPosition bracketMatchClose = null;
        @NonNull
        public List<SearchResult> searchDecorations = new ArrayList<>();
        public int searchActiveIndex = -1;
        @NonNull
        public List<FoldingRange> foldingRanges = Collections.emptyList();
        @NonNull
        public final Set<Integer> collapsedStartLines = new HashSet<>();
        @Nullable
        public Set<Integer> pendingRestoreCollapsedStartLines;
        @NonNull
        public final Map<Integer, String> foldPillLabels = new HashMap<>();
        @NonNull
        public final Map<Integer, Integer> foldHiddenSeverity = new HashMap<>();
        @Nullable
        public boolean[] lineCollapsedMask;
        @NonNull
        public final TextDecorationManager textDecorationManager = new TextDecorationManager();
    }

    private final Content content = new Content();
    private final UndoStack undoStack = new UndoStack();
    private final EditorConfig config = new EditorConfig();
    private final DecorationLayer decorations = new DecorationLayer();

    @NonNull
    private ContentPosition cursor = ContentPosition.ZERO;
    @Nullable
    private ContentPosition selectionAnchor = null;
    private boolean cursorVisible = true;
    private float preferredVisualX = -1f;
    private boolean insertionHandleVisible = false;

    @Nullable
    private SnippetSession activeSnippetSession = null;
    private boolean isNavigatingSnippetTabstop = false;
    private boolean isSuppressingMirrorUndo = false;
    private int pendingAtomicCursorFlat = -1;

    @Nullable
    private IndentationEngine indentEngine;
    private volatile FileType fileType = FileType.TEXT;
    @Nullable
    private File currentFile;

    private int longestLineLength = 0;
    private boolean longestLineDirty = false;
    private volatile long textLoadToken = 0;

    // Mutation phase flags kept in sync with EditOrigin for EditorHost callers.
    private boolean isAutoClosing = false;
    private boolean isApplyingHighlight = false;
    private boolean isUndoRedoActive = false;
    private boolean isSettingText = false;
    private boolean isTypingText = false;
    private boolean isInsertingCompletion = false;
    private boolean isProgrammaticChange = false;
    private volatile boolean isReloadingExternalContent = false;
    private boolean isDeletingText = false;
    private boolean wasAutoCompleteVisibleBeforeDelete = false;
    @NonNull
    private EditOrigin currentEditOrigin = EditOrigin.PROGRAMMATIC;

    public EditorState() {
        applyTabSize(new AppSettings().tabSize);
    }

    @NonNull
    public Content getContent() {
        return content;
    }

    @NonNull
    public UndoStack getUndoStack() {
        return undoStack;
    }

    @NonNull
    public EditorConfig getConfig() {
        return config;
    }

    @NonNull
    public DecorationLayer getDecorations() {
        return decorations;
    }

    @NonNull
    public ContentPosition getCursor() {
        return cursor;
    }

    public void setCursor(@NonNull ContentPosition cursor) {
        this.cursor = cursor;
    }

    @Nullable
    public ContentPosition getSelectionAnchor() {
        return selectionAnchor;
    }

    public void setSelectionAnchor(@Nullable ContentPosition selectionAnchor) {
        this.selectionAnchor = selectionAnchor;
    }

    public boolean isCursorVisible() {
        return cursorVisible;
    }

    public void setCursorVisible(boolean cursorVisible) {
        this.cursorVisible = cursorVisible;
    }

    public float getPreferredVisualX() {
        return preferredVisualX;
    }

    public void setPreferredVisualX(float preferredVisualX) {
        this.preferredVisualX = preferredVisualX;
    }

    public void clearPreferredVisualX() {
        this.preferredVisualX = -1f;
    }

    public boolean isInsertionHandleVisible() {
        return insertionHandleVisible;
    }

    public void setInsertionHandleVisible(boolean insertionHandleVisible) {
        this.insertionHandleVisible = insertionHandleVisible;
    }

    @Nullable
    public SnippetSession getActiveSnippetSession() {
        return activeSnippetSession;
    }

    public void setActiveSnippetSession(@Nullable SnippetSession activeSnippetSession) {
        this.activeSnippetSession = activeSnippetSession;
    }

    public boolean isNavigatingSnippetTabstop() {
        return isNavigatingSnippetTabstop;
    }

    public void setNavigatingSnippetTabstop(boolean navigatingSnippetTabstop) {
        isNavigatingSnippetTabstop = navigatingSnippetTabstop;
    }

    public boolean isSuppressingMirrorUndo() {
        return isSuppressingMirrorUndo;
    }

    public void setSuppressingMirrorUndo(boolean suppressingMirrorUndo) {
        isSuppressingMirrorUndo = suppressingMirrorUndo;
    }

    public int getPendingAtomicCursorFlat() {
        return pendingAtomicCursorFlat;
    }

    public void setPendingAtomicCursorFlat(int pendingAtomicCursorFlat) {
        this.pendingAtomicCursorFlat = pendingAtomicCursorFlat;
    }

    @Nullable
    public IndentationEngine getIndentEngine() {
        return indentEngine;
    }

    public FileType getFileType() {
        return fileType;
    }

    public void setFileType(@Nullable FileType fileType) {
        this.fileType = fileType != null ? fileType : FileType.TEXT;
    }

    @Nullable
    public File getCurrentFile() {
        return currentFile;
    }

    public void setCurrentFile(@Nullable File currentFile) {
        this.currentFile = currentFile;
    }

    public int getLongestLineLengthCached() {
        if (longestLineDirty) {
            longestLineLength = content.longestLineLength();
            longestLineDirty = false;
        }
        return longestLineLength;
    }

    public int getRawLongestLineLength() {
        return longestLineLength;
    }

    public void setLongestLineLength(int longestLineLength) {
        this.longestLineLength = longestLineLength;
    }

    public void setLongestLineDirty(boolean longestLineDirty) {
        this.longestLineDirty = longestLineDirty;
    }

    public void updateLongestLine(int changedLine) {
        if (changedLine >= 0 && changedLine < content.lineCount()) {
            int len = content.lineLength(changedLine);
            if (len > longestLineLength) {
                longestLineLength = len;
            }
        }
    }

    public long getTextLoadToken() {
        return textLoadToken;
    }

    public long incrementAndGetTextLoadToken() {
        return ++textLoadToken;
    }

    @NonNull
    public EditOrigin getCurrentEditOrigin() {
        return currentEditOrigin;
    }

    public void setCurrentEditOrigin(@Nullable EditOrigin origin) {
        this.currentEditOrigin = origin != null ? origin : EditOrigin.PROGRAMMATIC;
    }

    public boolean isAutoClosing() {
        return isAutoClosing;
    }

    public void setAutoClosing(boolean autoClosing) {
        isAutoClosing = autoClosing;
    }

    public boolean isApplyingHighlight() {
        return isApplyingHighlight;
    }

    public void setApplyingHighlight(boolean applyingHighlight) {
        isApplyingHighlight = applyingHighlight;
    }

    public boolean isUndoRedoActive() {
        return isUndoRedoActive;
    }

    public void setUndoRedoActive(boolean undoRedoActive) {
        isUndoRedoActive = undoRedoActive;
    }

    public boolean isSettingText() {
        return isSettingText;
    }

    public void setSettingText(boolean settingText) {
        isSettingText = settingText;
    }

    public boolean isTypingText() {
        return isTypingText;
    }

    public void setTypingText(boolean typingText) {
        isTypingText = typingText;
    }

    public boolean isInsertingCompletion() {
        return isInsertingCompletion;
    }

    public void setInsertingCompletion(boolean insertingCompletion) {
        isInsertingCompletion = insertingCompletion;
    }

    public boolean isProgrammaticChange() {
        return isProgrammaticChange;
    }

    public void setProgrammaticChange(boolean programmaticChange) {
        isProgrammaticChange = programmaticChange;
    }

    public boolean isReloadingExternalContent() {
        return isReloadingExternalContent;
    }

    public void setReloadingExternalContent(boolean reloadingExternalContent) {
        isReloadingExternalContent = reloadingExternalContent;
    }

    public boolean isDeletingText() {
        return isDeletingText;
    }

    public void setDeletingText(boolean deletingText) {
        isDeletingText = deletingText;
    }

    public boolean wasAutoCompleteVisibleBeforeDelete() {
        return wasAutoCompleteVisibleBeforeDelete;
    }

    public void setWasAutoCompleteVisibleBeforeDelete(boolean wasVisible) {
        this.wasAutoCompleteVisibleBeforeDelete = wasVisible;
    }

    public int getSelectionStart() {
        if (selectionAnchor == null) {
            return content.flatOffset(cursor);
        }
        return content.flatOffset(ContentPosition.min(cursor, selectionAnchor));
    }

    public int getSelectionEnd() {
        if (selectionAnchor == null) {
            return content.flatOffset(cursor);
        }
        return content.flatOffset(ContentPosition.max(cursor, selectionAnchor));
    }

    public boolean hasSelection() {
        return selectionAnchor != null && getSelectionStart() != getSelectionEnd();
    }

    public boolean isAllSelected() {
        return hasSelection() && getSelectionStart() == 0 && getSelectionEnd() >= content.totalLength();
    }

    @NonNull
    public ContentPosition clampPosition(@Nullable ContentPosition pos) {
        if (pos == null) return ContentPosition.ZERO;
        int lineCount = content.lineCount();
        if (lineCount == 0) return ContentPosition.ZERO;
        int line = Math.max(0, Math.min(pos.line, lineCount - 1));
        int col = Math.max(0, Math.min(pos.column, content.lineLength(line)));
        return new ContentPosition(line, col);
    }

    @NonNull
    public String getIndentUnit() {
        if (!config.insertSpaces) {
            return "\t";
        }
        return config.tabSpaces != null && !config.tabSpaces.isEmpty() ? config.tabSpaces : "  ";
    }

    public void applyTabSize(int size) {
        if (size <= 0) size = 2;
        if (config.tabSize == size && indentEngine != null && config.tabSpaces != null
                && config.tabSpaces.length() == size) {
            return;
        }
        config.tabSize = size;
        StringBuilder sb = new StringBuilder(size);
        for (int i = 0; i < size; i++) {
            sb.append(' ');
        }
        config.tabSpaces = sb.toString();
        indentEngine = new IndentationEngine(size);
    }

    public void applySettings(@NonNull AppSettings settings) {
        applyTabSize(settings.tabSize);
        config.fontSizeSp = settings.getFontSize();
        config.insertSpaces = settings.insertSpaces;
        config.autoCloseBrackets = settings.isAutoCloseBrackets();
        config.autoCloseQuotes = settings.autoCloseQuotes;
        config.autoCloseHtmlTags = settings.autoCloseHtmlTags;
        config.autoIndent = settings.autoIndent;
        config.deleteMatchingPairs = settings.deleteMatchingPairs;
        config.acceptCompletionOnEnter = settings.acceptCompletionOnEnter;
        config.wordWrap = settings.wordWrap;
        config.rainbowBrackets = settings.rainbowBrackets;
        config.bracketHighlighting = settings.bracketHighlighting;
        config.showSquigglyLines = settings.enableDiagnostics && settings.showSquigglyLines;
        config.forceLargeFileHighlighting = settings.forceLargeFileHighlighting;
    }

    public void clearFolds() {
        decorations.foldingRanges = Collections.emptyList();
        decorations.collapsedStartLines.clear();
        decorations.pendingRestoreCollapsedStartLines = null;
        decorations.foldPillLabels.clear();
        decorations.foldHiddenSeverity.clear();
        if (decorations.lineCollapsedMask != null) {
            Arrays.fill(decorations.lineCollapsedMask, false);
        }
    }

    /**
     * Unfolds every collapsed range whose hidden interior contains {@code line}.
     *
     * @return true if at least one collapsed range was unfolded
     */
    public boolean unfoldRangesContaining(int line) {
        return unfoldRangesIntersecting(line, line);
    }

    /**
     * Unfolds every collapsed range whose hidden interior {@code [startLine + 1, endLine]}
     * intersects {@code [startLine, endLine]}.
     *
     * @return true if at least one collapsed range was unfolded
     */
    public boolean unfoldRangesIntersecting(int startLine, int endLine) {
        if (decorations.collapsedStartLines.isEmpty() || decorations.foldingRanges.isEmpty()) {
            return false;
        }
        int minL = Math.min(startLine, endLine);
        int maxL = Math.max(startLine, endLine);
        boolean changed = false;
        for (int i = 0; i < decorations.foldingRanges.size(); i++) {
            FoldingRange fr = decorations.foldingRanges.get(i);
            if (fr == null || !decorations.collapsedStartLines.contains(fr.startLine)) {
                continue;
            }
            if (maxL >= fr.startLine + 1 && minL <= fr.endLine) {
                decorations.collapsedStartLines.remove(fr.startLine);
                changed = true;
            }
        }
        if (changed) {
            updateLineCollapsedMask(content.lineCount());
            rebuildFoldPillMetadata();
        }
        return changed;
    }

    /**
     * Synchronously adjusts folding ranges and collapsed header lines for an edit spanning
     * {@code [editStartLine, oldEndLine]} -> {@code [editStartLine, newEndLine]}, unfolding any
     * collapsed region overlapped by the mutation and refreshing {@code lineCollapsedMask}.
     */
    public void shiftFoldsForEdit(int editStartLine, int oldEndLine, int newEndLine) {
        if (decorations.foldingRanges.isEmpty() && decorations.collapsedStartLines.isEmpty()) {
            return;
        }
        int delta = newEndLine - oldEndLine;
        Set<Integer> prevCollapsed = decorations.collapsedStartLines;
        Set<Integer> nextCollapsed = new HashSet<>();

        if (decorations.foldingRanges.isEmpty()) {
            for (Integer start : prevCollapsed) {
                if (start < editStartLine) {
                    nextCollapsed.add(start);
                } else if (start > oldEndLine) {
                    int shifted = start + delta;
                    if (shifted >= 0) {
                        nextCollapsed.add(shifted);
                    }
                }
            }
            prevCollapsed.clear();
            prevCollapsed.addAll(nextCollapsed);
            updateLineCollapsedMask(content.lineCount());
            return;
        }

        List<FoldingRange> nextRanges = new ArrayList<>(decorations.foldingRanges.size());
        for (int i = 0; i < decorations.foldingRanges.size(); i++) {
            FoldingRange fr = decorations.foldingRanges.get(i);
            if (fr == null) {
                continue;
            }
            if (fr.endLine < editStartLine) {
                nextRanges.add(fr);
                if (prevCollapsed.contains(fr.startLine)) {
                    nextCollapsed.add(fr.startLine);
                }
            } else if (fr.startLine > oldEndLine) {
                int shiftedStart = fr.startLine + delta;
                int shiftedEnd = fr.endLine + delta;
                if (shiftedStart >= 0 && shiftedEnd > shiftedStart) {
                    nextRanges.add(new FoldingRange(
                            shiftedStart, fr.startCharacter, shiftedEnd, fr.endCharacter,
                            fr.kind, fr.collapsedText));
                    if (prevCollapsed.contains(fr.startLine)) {
                        nextCollapsed.add(shiftedStart);
                    }
                }
            } else {
                // Overlapped header or hidden interior: unfold immediately to avoid editing hidden lines.
                if (delta == 0) {
                    if (fr.endLine > fr.startLine) {
                        nextRanges.add(fr);
                    }
                } else if (fr.startLine <= editStartLine && fr.endLine > oldEndLine) {
                    int shiftedEnd = fr.endLine + delta;
                    if (shiftedEnd > fr.startLine) {
                        nextRanges.add(new FoldingRange(
                                fr.startLine, fr.startCharacter, shiftedEnd, fr.endCharacter,
                                fr.kind, fr.collapsedText));
                    }
                }
            }
        }
        decorations.foldingRanges = nextRanges;
        prevCollapsed.clear();
        prevCollapsed.addAll(nextCollapsed);
        updateLineCollapsedMask(content.lineCount());
        rebuildFoldPillMetadata();
    }

    /**
     * Precomputes display labels and hidden diagnostic severity badges for collapsed fold headers
     * so {@link EditorRenderer#draw} performs zero string formatting or problem scanning per frame.
     */
    public void rebuildFoldPillMetadata() {
        decorations.foldPillLabels.clear();
        decorations.foldHiddenSeverity.clear();
        if (decorations.collapsedStartLines.isEmpty() || decorations.foldingRanges.isEmpty()) {
            return;
        }
        List<Problem> problems = decorations.currentProblems;
        for (int i = 0; i < decorations.foldingRanges.size(); i++) {
            FoldingRange fr = decorations.foldingRanges.get(i);
            if (fr == null || fr.endLine <= fr.startLine
                    || !decorations.collapsedStartLines.contains(fr.startLine)) {
                continue;
            }
            decorations.foldPillLabels.put(fr.startLine, formatFoldPillLabel(fr));

            if (problems != null && !problems.isEmpty()) {
                int maxSeverity = 0;
                for (int pIdx = 0; pIdx < problems.size(); pIdx++) {
                    Problem p = problems.get(pIdx);
                    if (p == null) continue;
                    int pLine = p.getLine();
                    if (pLine > fr.startLine && pLine <= fr.endLine) {
                        if (p.getSeverity() == Problem.Severity.ERROR) {
                            maxSeverity = 2;
                            break;
                        } else if (p.getSeverity() == Problem.Severity.WARNING) {
                            maxSeverity = 1;
                        }
                    }
                }
                if (maxSeverity > 0) {
                    decorations.foldHiddenSeverity.put(fr.startLine, maxSeverity);
                }
            }
        }
    }

    @NonNull
    public static String formatFoldPillLabel(@NonNull FoldingRange fr) {
        int hiddenCount = Math.max(1, fr.endLine - fr.startLine);
        String hint = fr.collapsedText != null ? fr.collapsedText.trim() : null;
        if (hint != null && !hint.isEmpty()) {
            if (hint.contains("...")) {
                return hint.replace("...", "\u22EF");
            }
            if (hint.contains("\u22EF")) {
                return hint;
            }
            if (FoldingRangeKind.REGION.equals(fr.kind)) {
                return "\u22EF " + hint + " (" + hiddenCount + ")";
            }
            return "\u22EF " + hint;
        }
        return "\u22EF " + hiddenCount + (hiddenCount == 1 ? " line" : " lines");
    }

    public void updateLineCollapsedMask(int lineCount) {
        if (decorations.lineCollapsedMask == null || decorations.lineCollapsedMask.length < lineCount) {
            decorations.lineCollapsedMask = new boolean[lineCount + 64];
        } else {
            Arrays.fill(decorations.lineCollapsedMask, false);
        }

        if (!decorations.collapsedStartLines.isEmpty() && !decorations.foldingRanges.isEmpty()) {
            for (int i = 0; i < decorations.foldingRanges.size(); i++) {
                FoldingRange fr = decorations.foldingRanges.get(i);
                if (decorations.collapsedStartLines.contains(fr.startLine)) {
                    int start = Math.max(0, fr.startLine + 1);
                    int end = Math.min(lineCount - 1, fr.endLine);
                    for (int l = start; l <= end; l++) {
                        decorations.lineCollapsedMask[l] = true;
                    }
                }
            }
        }
    }

    public boolean isLineInsideCollapsedBlock(int line) {
        if (decorations.collapsedStartLines.isEmpty()) return false;
        boolean[] mask = decorations.lineCollapsedMask;
        if (mask != null && line >= 0 && line < mask.length) {
            return mask[line];
        }
        List<FoldingRange> ranges = decorations.foldingRanges;
        for (int i = 0; i < ranges.size(); i++) {
            FoldingRange fr = ranges.get(i);
            if (decorations.collapsedStartLines.contains(fr.startLine)
                    && line > fr.startLine && line <= fr.endLine) {
                return true;
            }
        }
        return false;
    }
}
