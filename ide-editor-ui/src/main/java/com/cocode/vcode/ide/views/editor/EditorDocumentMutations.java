package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.TextBoundaries;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.ResourceOperation;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.DocumentStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Coordinates bulk document loads, external disk reloads/deletes, formatting, refactoring content
 * updates, and LSP workspace/text edit application while preserving undo, token, and wrap state.
 */
public final class EditorDocumentMutations {

    /**
     * Listener invoked after external disk content is reloaded into the editor buffer.
     */
    public interface OnExternalReloadListener {
        void onExternalContentReloaded(@NonNull String newContent);
    }

    /**
     * Host view callbacks for layout rebuilds, scroll restoration, and IME sync during bulk changes.
     */
    public interface Host {
        void postToUi(@NonNull Runnable action);
        int getScrollXPx();
        int getScrollYPx();
        void scrollToCoords(int x, int y);
        void postScrollToCoords(int x, int y);
        @NonNull UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel);
        void setCursor(@NonNull ContentPosition cursor);
        void setSelectionAnchor(@Nullable ContentPosition anchor);
        void setLongestLineLength(int longest);
        void setLongestLineDirty(boolean dirty);
        void setCursorVisible(boolean visible);
        void scheduleBlink();
        void requestViewLayout();
        void invalidateView();
        void scheduleHighlight();
        void resetHighlightState();
        void onHighlighterContentReloaded();
        void rebuildVisualLayout();
        void dismissAutoCompletePopup();
        void cancelPendingAutoComplete();
        void cancelSnippetSession();
        void flushActiveComposingToUndo(boolean syncIme);
        void resetComposingTracking();
        void restartImeInputOnReload();
        void dispatchContentChanged();
        void notifySelectionChanged();
        default void onSelectionChangedExplicit(boolean hasSelection) {}
        void postEnsureCursorVisible();
        void setSettingTextFlag(boolean setting);
        void setProgrammaticChangeFlag(boolean programmatic);
        void setReloadingExternalContentFlag(boolean reloading);
        void beginAtomicUndoGroup();
        void endAtomicUndoGroup();
        @Nullable File getCurrentFile();
        @Nullable LspEditorBridge getLspBridge();
    }

    private final EditorState state;
    private final VisualLayoutEngine layout;
    private final Host host;
    private final List<EditorHost.TextLoadListener> textLoadListeners = new CopyOnWriteArrayList<>();

    @Nullable
    private OnExternalReloadListener externalReloadListener;
    private volatile long textLoadToken = 0;

    @Nullable
    private WorkspaceResourceExecutor workspaceResourceExecutor;

    public EditorDocumentMutations(@NonNull EditorState state,
                                   @NonNull VisualLayoutEngine layout,
                                   @NonNull Host host) {
        this.state = state;
        this.layout = layout;
        this.host = host;
    }

    public void addTextLoadListener(@Nullable EditorHost.TextLoadListener listener) {
        if (listener != null && !textLoadListeners.contains(listener)) {
            textLoadListeners.add(listener);
        }
    }

    public void removeTextLoadListener(@Nullable EditorHost.TextLoadListener listener) {
        if (listener != null) {
            textLoadListeners.remove(listener);
        }
    }

    public void setOnExternalReloadListener(@Nullable OnExternalReloadListener listener) {
        this.externalReloadListener = listener;
    }

    public void setText(@Nullable CharSequence text) {
        layout.bumpWrapRecomputeSeq();
        host.dismissAutoCompletePopup();
        final String textStr = text != null ? text.toString() : "";
        final long myToken = ++textLoadToken;
        host.setSettingTextFlag(true);
        if (!textLoadListeners.isEmpty()) {
            host.postToUi(() -> {
                for (EditorHost.TextLoadListener l : textLoadListeners) l.onTextLoadStateChanged(true);
            });
        }
        IdeScheduler.getInstance().runOnCompute(() -> {
            Content.LoadedLines loaded;
            try {
                loaded = Content.prepareLoad(textStr);
            } catch (Throwable t) {
                host.postToUi(() -> {
                    if (myToken == textLoadToken) {
                        host.setSettingTextFlag(false);
                        for (EditorHost.TextLoadListener l : textLoadListeners) {
                            l.onTextLoadStateChanged(false);
                        }
                    }
                });
                return;
            }
            host.postToUi(() -> {
                if (myToken != textLoadToken) return;
                layout.bumpWrapRecomputeSeq();
                try {
                    state.getContent().applyLoaded(loaded);
                    host.resetComposingTracking();
                    host.setCursor(ContentPosition.ZERO);
                    host.setSelectionAnchor(null);
                    state.getUndoStack().reset();
                    host.setLongestLineLength(loaded.longestLineLength);
                    host.setLongestLineDirty(false);
                    host.resetHighlightState();
                    host.onHighlighterContentReloaded();
                    state.clearFolds();
                    host.rebuildVisualLayout();
                    host.requestViewLayout();
                    host.invalidateView();
                    host.scheduleHighlight();
                    host.notifySelectionChanged();
                } finally {
                    host.setSettingTextFlag(false);
                    for (EditorHost.TextLoadListener l : textLoadListeners) l.onTextLoadStateChanged(false);
                }
            });
        });
    }

    public void replaceRange(int startLine, int startCol, int endLine, int endCol, @Nullable String replacement) {
        host.flushActiveComposingToUndo(true);
        String rep = replacement != null ? replacement : "";
        Content content = state.getContent();
        ContentPosition beforeCursor = state.getCursor();
        ContentPosition selAnchorBefore = state.getSelectionAnchor();

        String oldText = "";
        try {
            int sOffset = content.flatOffset(new ContentPosition(startLine, startCol));
            int eOffset = content.flatOffset(new ContentPosition(endLine, endCol));
            oldText = content.getSubstring(sOffset, eOffset);
        } catch (Exception ignored) {
        }

        content.delete(startLine, startCol, endLine, endCol, EditOrigin.PROGRAMMATIC);
        if (!rep.isEmpty()) {
            content.insert(startLine, startCol, rep, EditOrigin.PROGRAMMATIC);
        }
        ContentPosition newCursor = UndoStack.advancePosition(startLine, startCol, rep);
        state.getUndoStack().recordReplace(startLine, startCol, endLine, endCol,
                oldText, rep, host.snapshotAt(beforeCursor, selAnchorBefore), host.snapshotAt(newCursor, null));
        state.getUndoStack().commitPending();

        host.setCursor(newCursor);
        host.setSelectionAnchor(null);
        host.setCursorVisible(true);
        host.invalidateView();
        host.scheduleHighlight();
        host.dispatchContentChanged();
        host.notifySelectionChanged();
        host.scheduleBlink();
    }

    public void replaceRange(int absoluteStart, int absoluteEnd, @Nullable String replacement) {
        Content content = state.getContent();
        int total = content.totalLength();
        int safeStart = Math.max(0, Math.min(absoluteStart, total));
        int safeEnd = Math.max(safeStart, Math.min(absoluteEnd, total));
        String rep = replacement != null ? replacement : "";

        String deletedText;
        try {
            deletedText = safeEnd > safeStart ? content.getSubstring(safeStart, safeEnd) : "";
        } catch (Exception e) {
            deletedText = "";
        }

        ContentPosition startPos = content.positionAt(safeStart);
        ContentPosition endPos = content.positionAt(safeEnd);
        UndoStack.EditorSnapshot before = host.snapshotAt(state.getCursor(), state.getSelectionAnchor());

        host.dismissAutoCompletePopup();
        host.cancelPendingAutoComplete();
        host.setProgrammaticChangeFlag(true);
        try {
            content.replace(startPos.line, startPos.column, endPos.line, endPos.column, rep, EditOrigin.PROGRAMMATIC);
            ContentPosition newCursor = content.positionAt(safeStart + rep.length());
            host.setCursor(newCursor);
            host.setSelectionAnchor(null);
            host.setLongestLineLength(content.longestLineLength());
            state.getUndoStack().recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                    deletedText, rep, before, host.snapshotAt(newCursor, null));
        } finally {
            host.setProgrammaticChangeFlag(false);
        }

        host.setCursorVisible(true);
        host.scheduleBlink();
        host.invalidateView();
        host.scheduleHighlight();
        host.notifySelectionChanged();
    }

    public void formatText(@Nullable String formattedText) {
        if (formattedText == null) return;
        host.flushActiveComposingToUndo(true);
        Content content = state.getContent();
        String currentText = content.getText();
        if (!currentText.endsWith("\n") && formattedText.endsWith("\n")) {
            formattedText = formattedText.substring(0, formattedText.length() - 1);
        }
        if (currentText.equals(formattedText)) return;

        int curLen = currentText.length();
        int newLen = formattedText.length();
        int minLen = Math.min(curLen, newLen);
        int prefixLen = 0;
        while (prefixLen < minLen && currentText.charAt(prefixLen) == formattedText.charAt(prefixLen)) {
            prefixLen++;
        }
        int suffixLen = 0;
        int maxSuffix = minLen - prefixLen;
        while (suffixLen < maxSuffix
                && currentText.charAt(curLen - 1 - suffixLen) == formattedText.charAt(newLen - 1 - suffixLen)) {
            suffixLen++;
        }

        int oldChangeEnd = curLen - suffixLen;
        int newChangeEnd = newLen - suffixLen;
        String oldSlice = currentText.substring(prefixLen, oldChangeEnd);
        String newSlice = formattedText.substring(prefixLen, newChangeEnd);

        int originalCursorFlat = state.getSelectionStart();
        int remappedCursor;
        if (originalCursorFlat <= prefixLen) {
            remappedCursor = originalCursorFlat;
        } else if (originalCursorFlat >= oldChangeEnd) {
            remappedCursor = newLen - (curLen - originalCursorFlat);
        } else {
            int offsetInOld = originalCursorFlat - prefixLen;
            int newSliceLen = newChangeEnd - prefixLen;
            remappedCursor = prefixLen + Math.min(offsetInOld, Math.max(0, newSliceLen));
        }
        remappedCursor = Math.max(0, Math.min(remappedCursor, newLen));

        int oldScrollX = host.getScrollXPx();
        int oldScrollY = host.getScrollYPx();
        UndoStack.EditorSnapshot before = host.snapshotAt(state.getCursor(), state.getSelectionAnchor());

        host.dismissAutoCompletePopup();
        host.cancelPendingAutoComplete();
        host.setProgrammaticChangeFlag(true);
        try {
            UndoStack undoStack = state.getUndoStack();
            undoStack.beginAtomicGroup();
            try {
                ContentPosition startPos = content.positionAt(prefixLen);
                ContentPosition endPos = content.positionAt(oldChangeEnd);

                content.replace(startPos.line, startPos.column, endPos.line, endPos.column, newSlice, EditOrigin.FORMAT);

                ContentPosition newCursor = content.positionAt(remappedCursor);
                newCursor = new ContentPosition(newCursor.line,
                        TextBoundaries.snapBoundary(content.getLineCopy(newCursor.line), newCursor.column, false));
                state.clearPreferredVisualX();
                host.setCursor(newCursor);
                host.setSelectionAnchor(null);
                host.setLongestLineLength(content.longestLineLength());
                undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                        oldSlice, newSlice, before, host.snapshotAt(newCursor, null));
            } finally {
                undoStack.endAtomicGroup();
            }
        } finally {
            host.setProgrammaticChangeFlag(false);
        }

        host.scrollToCoords(oldScrollX, oldScrollY);
        host.setCursorVisible(!state.getConfig().readOnly);
        host.scheduleBlink();
        host.requestViewLayout();
        host.invalidateView();
        host.scheduleHighlight();
        host.onSelectionChangedExplicit(false);
        host.notifySelectionChanged();
    }

    public void updateRefactoredContent(@Nullable String newContent) {
        if (newContent == null) return;
        host.flushActiveComposingToUndo(true);
        Content content = state.getContent();
        String currentText = content.getText();
        if (currentText.equals(newContent)) return;

        ContentPosition oldCursor = state.getCursor();
        int oldFlatOffset = state.getSelectionStart();
        int oldScrollX = host.getScrollXPx();
        int oldScrollY = host.getScrollYPx();
        UndoStack.EditorSnapshot before = host.snapshotAt(oldCursor, state.getSelectionAnchor());

        host.dismissAutoCompletePopup();
        host.cancelPendingAutoComplete();
        host.setProgrammaticChangeFlag(true);
        try {
            UndoStack undoStack = state.getUndoStack();
            undoStack.beginAtomicGroup();
            try {
                int lineCount = content.lineCount();
                int lastLine = lineCount > 0 ? lineCount - 1 : 0;
                int lastCol = lineCount > 0 ? content.lineLength(lastLine) : 0;

                layout.bumpWrapRecomputeSeq();
                content.replace(0, 0, lastLine, lastCol, newContent, EditOrigin.PROGRAMMATIC);

                ContentPosition nextCursor;
                if (oldCursor.line < content.lineCount()) {
                    int lineLen = content.lineLength(oldCursor.line);
                    nextCursor = new ContentPosition(oldCursor.line, Math.min(oldCursor.column, lineLen));
                } else {
                    nextCursor = content.positionAt(Math.min(oldFlatOffset, content.totalLength()));
                }
                host.setCursor(nextCursor);
                host.setSelectionAnchor(null);
                host.setLongestLineLength(content.longestLineLength());
                host.setLongestLineDirty(false);
                host.resetHighlightState();
                host.rebuildVisualLayout();
                undoStack.recordReplace(0, 0, lastLine, lastCol, currentText, newContent,
                        before, host.snapshotAt(nextCursor, null));
            } finally {
                undoStack.endAtomicGroup();
            }

            host.setCursorVisible(true);
            host.scheduleBlink();
            host.requestViewLayout();
            host.invalidateView();
            host.scheduleHighlight();
            host.notifySelectionChanged();
            host.scrollToCoords(oldScrollX, oldScrollY);
            host.postScrollToCoords(oldScrollX, oldScrollY);
            host.dispatchContentChanged();
        } finally {
            host.setProgrammaticChangeFlag(false);
        }
    }

    public void reloadExternalContent(@Nullable String newContent, boolean fileDeleted) {
        if (newContent == null) return;
        layout.bumpWrapRecomputeSeq();
        ++textLoadToken;
        if (state.isSettingText()) {
            host.setSettingTextFlag(false);
            if (!textLoadListeners.isEmpty()) {
                for (EditorHost.TextLoadListener l : textLoadListeners) {
                    l.onTextLoadStateChanged(false);
                }
            }
        }

        Content content = state.getContent();
        LspEditorBridge lspBridge = host.getLspBridge();
        if (fileDeleted) {
            host.dismissAutoCompletePopup();
            host.cancelSnippetSession();
            host.resetComposingTracking();
            host.restartImeInputOnReload();
            host.cancelPendingAutoComplete();
            host.setProgrammaticChangeFlag(true);
            host.setReloadingExternalContentFlag(true);
            try {
                int lineCount = content.lineCount();
                int lastLine = lineCount > 0 ? lineCount - 1 : 0;
                int lastCol = lineCount > 0 ? content.lineLength(lastLine) : 0;
                layout.bumpWrapRecomputeSeq();
                content.replace(0, 0, lastLine, lastCol, "", EditOrigin.EXTERNAL_DELETE);

                host.setCursor(new ContentPosition(0, 0));
                host.setSelectionAnchor(null);
                host.resetComposingTracking();
                host.setLongestLineLength(0);
                host.setLongestLineDirty(false);
                host.resetHighlightState();
                state.getUndoStack().clear();

                host.rebuildVisualLayout();
                host.setCursorVisible(true);
                host.requestViewLayout();
                host.invalidateView();
                host.notifySelectionChanged();
                host.scrollToCoords(0, 0);
            } finally {
                host.setReloadingExternalContentFlag(false);
                host.setProgrammaticChangeFlag(false);
            }
            if (externalReloadListener != null) externalReloadListener.onExternalContentReloaded("");
            if (lspBridge != null) lspBridge.onExternalFileDeleted();
            return;
        }

        if (content.getText().equals(newContent)) {
            host.cancelSnippetSession();
            host.resetComposingTracking();
            state.getUndoStack().clear();
            if (externalReloadListener != null) externalReloadListener.onExternalContentReloaded(newContent);
            if (lspBridge != null) lspBridge.onExternalContentReloaded();
            return;
        }

        ContentPosition oldCursor = state.getCursor();
        ContentPosition oldSelectionAnchor = state.getSelectionAnchor();
        int oldScrollX = host.getScrollXPx();
        int oldScrollY = host.getScrollYPx();

        host.dismissAutoCompletePopup();
        host.cancelSnippetSession();
        host.resetComposingTracking();
        if (lspBridge != null) lspBridge.cancelPendingCompletion();
        host.restartImeInputOnReload();
        host.cancelPendingAutoComplete();
        host.setProgrammaticChangeFlag(true);
        host.setReloadingExternalContentFlag(true);
        try {
            int lineCount = content.lineCount();
            int lastLine = lineCount > 0 ? lineCount - 1 : 0;
            int lastCol = lineCount > 0 ? content.lineLength(lastLine) : 0;
            layout.bumpWrapRecomputeSeq();
            content.replace(0, 0, lastLine, lastCol, newContent, EditOrigin.EXTERNAL_RELOAD);

            ContentPosition clampedCursor = state.clampPosition(oldCursor);
            clampedCursor = new ContentPosition(clampedCursor.line,
                    TextBoundaries.snapBoundary(content.getLineCopy(clampedCursor.line), clampedCursor.column, false));
            state.clearPreferredVisualX();
            host.setCursor(clampedCursor);
            boolean hasRemainingSelection = false;
            if (oldSelectionAnchor != null) {
                ContentPosition clampedAnchor = state.clampPosition(oldSelectionAnchor);
                clampedAnchor = new ContentPosition(clampedAnchor.line,
                        TextBoundaries.snapBoundary(content.getLineCopy(clampedAnchor.line), clampedAnchor.column, false));
                if (clampedAnchor.isSameAs(clampedCursor)) {
                    host.setSelectionAnchor(null);
                } else {
                    host.setSelectionAnchor(clampedAnchor);
                    hasRemainingSelection = true;
                }
            } else {
                host.setSelectionAnchor(null);
            }
            host.resetComposingTracking();
            host.setLongestLineLength(content.longestLineLength());
            host.setLongestLineDirty(false);
            host.resetHighlightState();
            state.getUndoStack().clear();

            host.rebuildVisualLayout();
            host.setCursorVisible(!state.getConfig().readOnly);
            host.scheduleBlink();
            host.requestViewLayout();
            host.invalidateView();
            host.scheduleHighlight();
            if (!hasRemainingSelection) {
                host.onSelectionChangedExplicit(false);
            }
            host.notifySelectionChanged();
            host.scrollToCoords(oldScrollX, oldScrollY);
            host.postScrollToCoords(oldScrollX, oldScrollY);
        } finally {
            host.setReloadingExternalContentFlag(false);
            host.setProgrammaticChangeFlag(false);
        }
        if (externalReloadListener != null) externalReloadListener.onExternalContentReloaded(newContent);
        if (lspBridge != null) lspBridge.onExternalContentReloaded();
    }

    public void setWorkspaceResourceExecutor(@Nullable WorkspaceResourceExecutor executor) {
        this.workspaceResourceExecutor = executor;
    }

    public void applyWorkspaceEdit(@Nullable WorkspaceEdit edit) {
        if (edit == null || edit.isEmpty()) return;
        List<ResourceOperation> resourceOps = edit.getResourceOperations();
        Set<String> handledCreatePaths = new HashSet<>();
        if (resourceOps != null && !resourceOps.isEmpty()) {
            for (ResourceOperation op : resourceOps) {
                if (op instanceof ResourceOperation.CreateFile) {
                    File f = PlatformFileOps.uriToFile(((ResourceOperation.CreateFile) op).getUri());
                    if (f != null) {
                        handledCreatePaths.add(f.getAbsolutePath());
                    }
                }
            }
            if (workspaceResourceExecutor != null) {
                workspaceResourceExecutor.execute(resourceOps);
            } else {
                WorkspaceResourceExecutor.executeSafely(resourceOps, null, null);
            }
        }
        if (edit.changes == null || edit.changes.isEmpty()) return;
        File cur = host.getCurrentFile();
        Set<String> appliedCanonicalFiles = new HashSet<>();
        List<TextEdit> currentEditorEdits = new ArrayList<>();

        for (Map.Entry<String, List<TextEdit>> entry : edit.changes.entrySet()) {
            String uri = entry.getKey();
            List<TextEdit> edits = entry.getValue();
            if (edits == null || edits.isEmpty()) continue;

            File targetFile = PlatformFileOps.uriToFile(uri);
            if (targetFile != null) {
                if (handledCreatePaths.contains(targetFile.getAbsolutePath())) continue;
                String canonicalKey;
                try {
                    canonicalKey = targetFile.getCanonicalPath();
                } catch (Exception e) {
                    canonicalKey = targetFile.getAbsolutePath();
                }
                if (!appliedCanonicalFiles.add(canonicalKey)) continue;
            }
            if (targetFile != null && cur != null && PlatformFileOps.isSameFile(targetFile, cur)) {
                currentEditorEdits.addAll(edits);
            } else if (targetFile != null) {
                applyEditsToDiskFile(targetFile, edits);
            } else if (edit.changes.size() == 1) {
                currentEditorEdits.addAll(edits);
            }
        }
        if (!currentEditorEdits.isEmpty()) {
            applyTextEdits(deduplicateTextEdits(currentEditorEdits));
        }
    }

    private static void applyEditsToDiskFile(@NonNull File targetFile, @NonNull List<TextEdit> edits) {
        try {
            String languageId = FileType.fromFileName(targetFile.getName()).getLspLanguageId();
            if (targetFile.exists()) {
                String originalContent = PlatformFileOps.readFile(targetFile);
                if (originalContent != null) {
                    String updated = applyEditsToString(originalContent, deduplicateTextEdits(edits));
                    PlatformFileOps.writeFile(targetFile, updated);
                    String targetPath = targetFile.getAbsolutePath();
                    WorkspaceIndex.getInstance().updateDocumentSnapshot(targetPath, updated, languageId);
                    DocumentStore.getInstance().notifyExternalReload(targetPath, updated, System.currentTimeMillis());
                }
            } else {
                File parent = targetFile.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                StringBuilder sb = new StringBuilder();
                for (TextEdit te : edits) {
                    if (te.newText != null) sb.append(te.newText);
                }
                String newContent = sb.toString();
                PlatformFileOps.writeFile(targetFile, newContent);
                String targetPath = targetFile.getAbsolutePath();
                WorkspaceIndex.getInstance().updateDocumentSnapshot(targetPath, newContent, languageId);
                DocumentStore.getInstance().notifyExternalReload(targetPath, newContent, System.currentTimeMillis());
            }
        } catch (Exception ignored) {
        }
    }

    public void applyTextEdits(@Nullable List<TextEdit> edits) {
        if (edits == null || edits.isEmpty()) return;
        Content content = state.getContent();
        int docTotal = content.totalLength();
        if (edits.size() == 1) {
            TextEdit single = edits.get(0);
            if (single != null && single.range != null && single.range.start != null && single.range.end != null
                    && single.range.start.line == 0 && single.range.start.character == 0
                    && toOffset(single.range.end) >= docTotal) {
                formatText(single.newText != null ? single.newText : "");
                return;
            }
        }

        List<TextEdit> sorted = new ArrayList<>(edits);
        Collections.sort(sorted, (a, b) -> compareEditPositionsDescending(a, b));

        int oldScrollX = host.getScrollXPx();
        int oldScrollY = host.getScrollYPx();
        host.beginAtomicUndoGroup();
        try {
            int lastAppliedStartLine = Integer.MAX_VALUE;
            int lastAppliedStartCol = Integer.MAX_VALUE;

            for (TextEdit edit : sorted) {
                if (edit.range == null || edit.range.start == null || edit.range.end == null) continue;
                // Skip overlapping edits whose end extends past the previously applied start
                if (edit.range.end.line > lastAppliedStartLine ||
                        (edit.range.end.line == lastAppliedStartLine && edit.range.end.character > lastAppliedStartCol)) {
                    continue;
                }
                String newText = edit.newText != null ? edit.newText : "";
                int curTotal = content.totalLength();
                String curText = curTotal > 0 ? content.getText() : "";
                boolean docHadTrailingNl = curText.endsWith("\n");
                int editEndOffset = toOffset(edit.range.end);
                if (editEndOffset >= curTotal && !docHadTrailingNl && newText.endsWith("\n")) {
                    newText = newText.substring(0, newText.length() - 1);
                }
                replaceRange(edit.range.start.line, edit.range.start.character,
                        edit.range.end.line, edit.range.end.character, newText);
                lastAppliedStartLine = edit.range.start.line;
                lastAppliedStartCol = edit.range.start.character;
            }
        } finally {
            host.endAtomicUndoGroup();
        }
        host.scrollToCoords(oldScrollX, oldScrollY);
    }

    public int toOffset(@Nullable LspPosition pos) {
        return pos != null ? state.getContent().flatOffset(new ContentPosition(pos.line, pos.character)) : -1;
    }

    public static String applyEditsToString(@Nullable String text, @Nullable List<TextEdit> edits) {
        if (text == null || edits == null || edits.isEmpty()) return text;
        List<TextEdit> sorted = new ArrayList<>(edits);
        Collections.sort(sorted, (a, b) -> compareEditPositionsDescending(a, b));

        StringBuilder sb = new StringBuilder(text);
        for (TextEdit edit : sorted) {
            if (edit.range == null || edit.range.start == null || edit.range.end == null) continue;
            int startOff = positionToOffset(sb.toString(), edit.range.start.line, edit.range.start.character);
            int endOff = positionToOffset(sb.toString(), edit.range.end.line, edit.range.end.character);
            if (startOff > endOff) {
                int tmp = startOff;
                startOff = endOff;
                endOff = tmp;
            }
            startOff = Math.max(0, Math.min(startOff, sb.length()));
            endOff = Math.max(0, Math.min(endOff, sb.length()));
            sb.replace(startOff, endOff, edit.newText != null ? edit.newText : "");
        }
        return sb.toString();
    }

    private static int compareEditPositionsDescending(@NonNull TextEdit a, @NonNull TextEdit b) {
        if (a.range == null || b.range == null || a.range.start == null || b.range.start == null) return 0;
        int lineCmp = Integer.compare(b.range.start.line, a.range.start.line);
        return lineCmp != 0 ? lineCmp : Integer.compare(b.range.start.character, a.range.start.character);
    }

    @NonNull
    private static List<TextEdit> deduplicateTextEdits(@NonNull List<TextEdit> edits) {
        Set<String> seen = new HashSet<>();
        List<TextEdit> unique = new ArrayList<>(edits.size());
        for (TextEdit te : edits) {
            if (te == null || te.range == null || te.range.start == null || te.range.end == null) continue;
            String key = te.range.start.line + ":" + te.range.start.character
                    + "-" + te.range.end.line + ":" + te.range.end.character;
            if (seen.add(key)) unique.add(te);
        }
        return unique;
    }

    private static int positionToOffset(@Nullable String text, int line, int character) {
        if (text == null || line < 0) return 0;
        int currentLine = 0;
        int offset = 0;
        int len = text.length();
        while (offset < len && currentLine < line) {
            if (text.charAt(offset) == '\n') currentLine++;
            offset++;
        }
        return currentLine < line ? len : Math.min(len, offset + Math.max(0, character));
    }
}
