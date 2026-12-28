package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.SnippetVariableResolver;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Coordinates interactive TextMate snippet sessions, placeholder/mirror synchronization, atomic undo
 * grouping across mirror edits, and IME composing region tracking inside active tabstops.
 */
public final class EditorSnippetCoordinator {

    /**
     * Editor host callbacks invoked when snippet navigation, choice lists, or IME restarts occur.
     */
    public interface Host {
        @NonNull UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel);
        void syncLegacyComposingFields(int start, int end, int restartCount);
        void setCursor(@NonNull ContentPosition cursor);
        void setSelectionAnchor(@Nullable ContentPosition anchor);
        void setSelection(int offset);
        void setSelection(int start, int end);
        boolean hasSelection();
        int getSelectionStart();
        int getSelectionEnd();
        @NonNull String getSelectedText();
        void showChoiceCompletions(@NonNull List<CompletionItem> choices, int startOffset);
        void dismissAutoCompletePopup();
        void cancelAutoComplete();
        void postEnsureCursorVisible();
        void notifySelectionChanged();
        void scheduleBlink();
        void setCursorVisible(boolean visible);
        void setApplyingHighlight(boolean applying);
        void scheduleHighlight();
        void invalidateView();
        void requestViewFocus();
        void restartImeInput();
        @NonNull String getSnippetChoiceLabel();
        boolean isUndoRedoActive();
    }

    private static final class ComposingMirrorEntry {
        final SnippetSession.TextRange range;
        final String initialText;

        ComposingMirrorEntry(@NonNull SnippetSession.TextRange range, @NonNull String initialText) {
            this.range = range;
            this.initialText = initialText;
        }
    }

    private static final class UndoSpan {
        final int finalStart;
        final String oldText;
        final String newText;

        UndoSpan(int finalStart, @NonNull String oldText, @NonNull String newText) {
            this.finalStart = finalStart;
            this.oldText = oldText;
            this.newText = newText;
        }
    }

    public interface SessionStateListener {
        void onSnippetSessionStateChanged(boolean active);
    }

    private final EditorState state;
    private final Host host;
    @Nullable
    private SessionStateListener sessionStateListener;

    private int composingStart = -1;
    private int composingEnd = -1;
    private int initialComposingStart = -1;
    private String initialComposingSnapshot = "";
    @Nullable
    private UndoStack.EditorSnapshot initialComposingEditorSnapshot = null;
    @Nullable
    private SnippetSession.TabstopGroup composingMirrorGroup = null;
    @NonNull
    private List<ComposingMirrorEntry> initialComposingMirrors = Collections.emptyList();
    private boolean isFlushingComposing = false;
    private int composingRestartInputCount = 0;

    public EditorSnippetCoordinator(@NonNull EditorState state, @NonNull Host host) {
        this.state = state;
        this.host = host;
    }

    public int getComposingStart() {
        return composingStart;
    }

    public int getComposingEnd() {
        return composingEnd;
    }

    public int getInitialComposingStart() {
        return initialComposingStart;
    }

    @NonNull
    public String getInitialComposingSnapshot() {
        return initialComposingSnapshot != null ? initialComposingSnapshot : "";
    }

    @Nullable
    public UndoStack.EditorSnapshot getInitialComposingEditorSnapshot() {
        return initialComposingEditorSnapshot;
    }

    @Nullable
    public SnippetSession.TabstopGroup getComposingMirrorGroup() {
        return composingMirrorGroup;
    }

    public int getComposingRestartInputCount() {
        return composingRestartInputCount;
    }

    public void setComposingBounds(int start, int end) {
        this.composingStart = start;
        this.composingEnd = end;
        host.syncLegacyComposingFields(start, end, composingRestartInputCount);
    }

    public void beginComposingAt(int start, int end, @NonNull String snapshot,
                                 @Nullable UndoStack.EditorSnapshot editorSnapshot) {
        this.initialComposingStart = start;
        this.composingStart = start;
        this.composingEnd = end;
        this.initialComposingSnapshot = snapshot;
        this.initialComposingEditorSnapshot = editorSnapshot;
        captureComposingMirrors();
        host.syncLegacyComposingFields(composingStart, composingEnd, composingRestartInputCount);
    }

    public void updateComposingMirrorsAndBounds(int newEnd) {
        SnippetSession session = state.getActiveSnippetSession();
        if (composingMirrorGroup != null && session != null && session.isActive()
                && session.getActiveGroup() == composingMirrorGroup) {
            this.composingStart = composingMirrorGroup.getPrimaryRange().getStart();
            this.initialComposingStart = this.composingStart;
        }
        this.composingEnd = newEnd;
        host.syncLegacyComposingFields(composingStart, composingEnd, composingRestartInputCount);
    }

    public void syncFromLegacyComposingFields(int legacyStart, int legacyEnd) {
        if (composingStart != legacyStart || composingEnd != legacyEnd) {
            this.composingStart = legacyStart;
            this.composingEnd = legacyEnd;
        }
    }

    public void setSessionStateListener(@Nullable SessionStateListener listener) {
        this.sessionStateListener = listener;
    }

    public boolean hasActiveSnippetSession() {
        SnippetSession session = state.getActiveSnippetSession();
        return session != null && session.isActive();
    }

    public boolean hasActiveSnippetMirrors() {
        SnippetSession session = state.getActiveSnippetSession();
        return session != null && session.isActive() && session.activeGroupHasMirrors();
    }

    public void handleSnippetTextChange(int flatOffset, int deletedCount, int insertedCount) {
        SnippetSession session = state.getActiveSnippetSession();
        if (session == null || !session.isActive() || session.isSynchronizingMirrors()) {
            return;
        }
        if (host.isUndoRedoActive()) {
            session.handleTextChange(flatOffset, deletedCount, insertedCount, state.getContent(), true);
            return;
        }
        UndoStack undoStack = state.getUndoStack();
        boolean wrapAtomic = !state.isSuppressingMirrorUndo() && session.activeGroupHasMirrors();
        if (wrapAtomic) {
            undoStack.beginAtomicGroup();
        }
        try {
            session.handleTextChange(flatOffset, deletedCount, insertedCount, state.getContent(), false);
        } finally {
            if (wrapAtomic) {
                undoStack.endAtomicGroup();
            }
        }
    }

    public void onCursorChangedExternally() {
        SnippetSession session = state.getActiveSnippetSession();
        if (session != null && !state.isNavigatingSnippetTabstop() && session.isActive()) {
            int cur = state.getContent().flatOffset(state.getCursor());
            if (cur < session.getSnippetStart() || cur > session.getSnippetEnd()) {
                cancelSnippetSession();
            }
        }
    }

    public void shiftCaretAndSelection(int delta) {
        if (delta == 0) return;
        Content content = state.getContent();
        int total = content.totalLength();
        ContentPosition selectionAnchor = state.getSelectionAnchor();
        if (selectionAnchor != null) {
            int anchorFlat = content.flatOffset(selectionAnchor);
            int newAnchorFlat = Math.max(0, Math.min(total, anchorFlat + delta));
            host.setSelectionAnchor(content.positionAt(newAnchorFlat));
        }
        int cursorFlat = content.flatOffset(state.getCursor());
        int newCursorFlat = Math.max(0, Math.min(total, cursorFlat + delta));
        host.setCursor(content.positionAt(newCursorFlat));
        if (composingStart != -1) {
            composingStart = Math.max(0, Math.min(total, composingStart + delta));
            composingEnd = Math.max(composingStart, Math.min(total, composingEnd + delta));
            if (initialComposingStart >= 0) {
                initialComposingStart = Math.max(0, Math.min(total, initialComposingStart + delta));
            }
            host.syncLegacyComposingFields(composingStart, composingEnd, composingRestartInputCount);
        }
        host.setCursorVisible(true);
        host.postEnsureCursorVisible();
        host.notifySelectionChanged();
    }

    public void captureComposingMirrors() {
        SnippetSession session = state.getActiveSnippetSession();
        if (session != null && session.isActive() && session.activeGroupHasMirrors()) {
            SnippetSession.TabstopGroup group = session.getActiveGroup();
            if (group != null) {
                composingMirrorGroup = group;
                List<SnippetSession.TextRange> mirrors = group.getMirrorRanges();
                List<ComposingMirrorEntry> entries = new ArrayList<>(mirrors.size());
                Content content = state.getContent();
                int total = content.totalLength();
                for (SnippetSession.TextRange mirror : mirrors) {
                    int s = Math.max(0, Math.min(mirror.getStart(), total));
                    int e = Math.max(s, Math.min(mirror.getEnd(), total));
                    entries.add(new ComposingMirrorEntry(mirror, content.getSubstring(s, e)));
                }
                initialComposingMirrors = entries;
                return;
            }
        }
        composingMirrorGroup = null;
        initialComposingMirrors = Collections.emptyList();
    }

    public void resetComposingTracking() {
        composingStart = -1;
        composingEnd = -1;
        initialComposingStart = -1;
        initialComposingSnapshot = "";
        initialComposingEditorSnapshot = null;
        composingMirrorGroup = null;
        initialComposingMirrors = Collections.emptyList();
        host.syncLegacyComposingFields(-1, -1, composingRestartInputCount);
    }

    public boolean flushActiveComposingToUndo() {
        return flushActiveComposingToUndo(true);
    }

    public boolean flushActiveComposingToUndo(boolean syncIme) {
        if (isFlushingComposing) {
            return false;
        }
        if (composingStart == -1 || composingEnd < composingStart) {
            if (composingStart != -1 || composingEnd != -1) {
                resetComposingTracking();
            }
            return false;
        }

        isFlushingComposing = true;
        boolean changed;
        Content content = state.getContent();
        try {
            int total = content.totalLength();
            int start = Math.max(0, Math.min(initialComposingStart >= 0 ? initialComposingStart : composingStart, total));
            int end = Math.max(start, Math.min(composingEnd, total));
            String currentText;
            try {
                currentText = content.getSubstring(start, end);
            } catch (Exception e) {
                currentText = "";
            }

            String initial = getInitialComposingSnapshot();
            changed = !currentText.equals(initial);

            SnippetSession session = state.getActiveSnippetSession();
            boolean hasMirrorsForComposition = composingMirrorGroup != null
                    && !initialComposingMirrors.isEmpty()
                    && session != null
                    && session.isActive()
                    && session.getActiveGroup() == composingMirrorGroup;
            if (!changed && hasMirrorsForComposition) {
                for (ComposingMirrorEntry entry : initialComposingMirrors) {
                    int ms = Math.max(0, Math.min(entry.range.getStart(), total));
                    int me = Math.max(ms, Math.min(entry.range.getEnd(), total));
                    if (!content.getSubstring(ms, me).equals(entry.initialText)) {
                        changed = true;
                        break;
                    }
                }
            }

            if (changed) {
                ContentPosition cursor = state.getCursor();
                UndoStack.EditorSnapshot before = initialComposingEditorSnapshot != null
                        ? initialComposingEditorSnapshot
                        : host.snapshotAt(cursor, null);
                UndoStack.EditorSnapshot after = host.snapshotAt(cursor, null);
                recordCompletedCompositionUndo(start, initial, currentText, before, after);
            }
            resetComposingTracking();
            if (syncIme) {
                composingRestartInputCount++;
                host.syncLegacyComposingFields(-1, -1, composingRestartInputCount);
                host.restartImeInput();
            }
        } finally {
            isFlushingComposing = false;
        }
        return changed;
    }

    public void recordCompletedCompositionUndo(int finalPrimaryStart,
                                               @NonNull String deleted,
                                               @NonNull String committedText,
                                               @NonNull UndoStack.EditorSnapshot before,
                                               @NonNull UndoStack.EditorSnapshot after) {
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        SnippetSession session = state.getActiveSnippetSession();
        boolean hasMirrorsForComposition = composingMirrorGroup != null
                && !initialComposingMirrors.isEmpty()
                && session != null
                && session.isActive()
                && session.getActiveGroup() == composingMirrorGroup;

        if (hasMirrorsForComposition) {
            List<UndoSpan> spans = new ArrayList<>(1 + initialComposingMirrors.size());
            if (!deleted.isEmpty() || !committedText.isEmpty()) {
                spans.add(new UndoSpan(finalPrimaryStart, deleted, committedText));
            }
            for (ComposingMirrorEntry entry : initialComposingMirrors) {
                if (!entry.initialText.isEmpty() || !committedText.isEmpty()) {
                    spans.add(new UndoSpan(entry.range.getStart(), entry.initialText, committedText));
                }
            }
            if (spans.isEmpty()) return;
            spans.sort((a, b) -> Integer.compare(a.finalStart, b.finalStart));
            undoStack.beginAtomicGroup();
            try {
                for (int i = 0; i < spans.size(); i++) {
                    UndoSpan span = spans.get(i);
                    int safeStart = Math.max(0, Math.min(span.finalStart, content.totalLength()));
                    ContentPosition startPos = content.positionAt(safeStart);
                    UndoStack.EditorSnapshot stepBefore = (i == 0) ? before : after;
                    if (!span.oldText.isEmpty()) {
                        ContentPosition oldEndPos = UndoStack.advancePosition(startPos.line, startPos.column, span.oldText);
                        undoStack.recordReplace(startPos.line, startPos.column, oldEndPos.line, oldEndPos.column,
                                span.oldText, span.newText, stepBefore, after);
                    } else if (!span.newText.isEmpty()) {
                        undoStack.recordInsert(startPos.line, startPos.column, span.newText, stepBefore, after);
                    }
                }
            } finally {
                undoStack.endAtomicGroup();
            }
            return;
        }

        if (!deleted.isEmpty() || !committedText.isEmpty()) {
            int safeStart = Math.max(0, Math.min(finalPrimaryStart, content.totalLength()));
            ContentPosition origStartPos = content.positionAt(safeStart);
            if (!deleted.isEmpty()) {
                ContentPosition origEndPos = UndoStack.advancePosition(origStartPos.line, origStartPos.column, deleted);
                undoStack.recordReplace(origStartPos.line, origStartPos.column, origEndPos.line, origEndPos.column,
                        deleted, committedText, before, after);
            } else {
                undoStack.recordInsert(origStartPos.line, origStartPos.column, committedText, before, after);
            }
            undoStack.commitPending();
        }
    }

    public void activateTabstopGroup(@NonNull SnippetSession.TabstopGroup group) {
        resetComposingTracking();
        host.cancelAutoComplete();

        SnippetSession.TextRange primary = group.getPrimaryRange();
        int total = state.getContent().totalLength();
        int start = Math.max(0, Math.min(primary.getStart(), total));
        int end = Math.max(start, Math.min(primary.getEnd(), total));

        state.setNavigatingSnippetTabstop(true);
        try {
            if (start == end) {
                host.setSelection(start);
            } else {
                host.setSelection(start, end);
            }
        } finally {
            state.setNavigatingSnippetTabstop(false);
        }

        if (group.hasChoices()) {
            String choiceDetail = host.getSnippetChoiceLabel();
            List<String> choices = group.getChoices();
            List<CompletionItem> choiceItems = new ArrayList<>(choices.size());
            for (String choice : choices) {
                String value = choice != null ? choice : "";
                CompletionItem item = new CompletionItem(value, value, choiceDetail, CompletionItem.Type.VALUE, 0);
                item.setSnippetChoice(true);
                choiceItems.add(item);
            }
            host.showChoiceCompletions(choiceItems, start);
        } else {
            host.dismissAutoCompletePopup();
        }
    }

    public void applySnippetChoiceCompletion(@NonNull SnippetSession.TabstopGroup activeGroup,
                                             @NonNull String choiceText) {
        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        SnippetSession.TextRange primary = activeGroup.getPrimaryRange();
        int total = content.totalLength();
        int startFlat = Math.max(0, Math.min(primary.getStart(), total));
        int endFlat = Math.max(startFlat, Math.min(primary.getEnd(), total));

        ContentPosition startPos = content.positionAt(startFlat);
        ContentPosition endPos = content.positionAt(endFlat);
        String oldText;
        try {
            oldText = content.getSubstring(startFlat, endFlat);
        } catch (Exception e) {
            oldText = "";
        }

        ContentPosition afterCursor = UndoStack.advancePosition(startPos.line, startPos.column, choiceText);
        UndoStack.EditorSnapshot beforeSnap = host.snapshotAt(state.getCursor(), state.getSelectionAnchor());
        UndoStack.EditorSnapshot afterSnap = host.snapshotAt(afterCursor, null);

        boolean mirrorUndo = hasActiveSnippetMirrors();
        undoStack.beginAtomicGroup();
        if (mirrorUndo) {
            state.setPendingAtomicCursorFlat(startFlat + choiceText.length());
        }
        try {
            if (!oldText.isEmpty()) {
                undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                        oldText, choiceText, beforeSnap, afterSnap);
            } else if (!choiceText.isEmpty()) {
                undoStack.recordInsert(startPos.line, startPos.column, choiceText, beforeSnap, afterSnap);
            }
            content.replace(startPos.line, startPos.column, endPos.line, endPos.column, choiceText, EditOrigin.SNIPPET);
        } finally {
            state.setPendingAtomicCursorFlat(-1);
            undoStack.endAtomicGroup();
        }

        host.dismissAutoCompletePopup();
        int finalCursorOffset = Math.max(0, Math.min(primary.getEnd(), content.totalLength()));
        state.setNavigatingSnippetTabstop(true);
        try {
            host.setSelection(finalCursorOffset, finalCursorOffset);
        } finally {
            state.setNavigatingSnippetTabstop(false);
        }
        host.setCursorVisible(true);
        host.scheduleBlink();
        host.postEnsureCursorVisible();
        host.scheduleHighlight();
        host.invalidateView();
    }

    public void advanceSnippetTabstop() {
        SnippetSession session = state.getActiveSnippetSession();
        if (session == null || !session.isActive()) return;
        flushActiveComposingToUndo();
        state.setNavigatingSnippetTabstop(true);
        try {
            int exitOffset = session.getFinalCursorOffset();
            boolean hasNext = session.nextTabstop();
            if (hasNext && state.getActiveSnippetSession() != null) {
                SnippetSession.TabstopGroup group = session.getActiveGroup();
                if (group != null) {
                    activateTabstopGroup(group);
                }
            } else {
                host.dismissAutoCompletePopup();
                if (exitOffset >= 0 && exitOffset <= state.getContent().totalLength()) {
                    host.setSelection(exitOffset);
                }
                state.setActiveSnippetSession(null);
                notifySessionStateChanged(false);
            }
        } finally {
            state.setNavigatingSnippetTabstop(false);
        }
        host.invalidateView();
    }

    public void retreatSnippetTabstop() {
        SnippetSession session = state.getActiveSnippetSession();
        if (session == null || !session.isActive()) return;
        flushActiveComposingToUndo();
        state.setNavigatingSnippetTabstop(true);
        try {
            if (session.previousTabstop()) {
                SnippetSession.TabstopGroup group = session.getActiveGroup();
                if (group != null) {
                    activateTabstopGroup(group);
                }
            }
        } finally {
            state.setNavigatingSnippetTabstop(false);
        }
        host.invalidateView();
    }

    public void cancelSnippetSession() {
        flushActiveComposingToUndo();
        host.dismissAutoCompletePopup();
        SnippetSession session = state.getActiveSnippetSession();
        if (session != null) {
            session.cancel();
            state.setActiveSnippetSession(null);
            notifySessionStateChanged(false);
            host.invalidateView();
        }
    }

    public void insertSnippet(@Nullable String snippetTemplate) {
        if (snippetTemplate == null || snippetTemplate.isEmpty()) return;
        host.requestViewFocus();

        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        int insertOffset = content.flatOffset(state.getCursor());
        String selectedText = host.hasSelection() ? host.getSelectedText() : null;
        int selStart = host.hasSelection() ? host.getSelectionStart() : -1;
        int selEnd = host.hasSelection() ? host.getSelectionEnd() : -1;

        File curFile = state.getCurrentFile();
        SnippetVariableResolver resolver = new SnippetVariableResolver(
                curFile != null ? curFile.getAbsolutePath() : null,
                state.getFileType(),
                selectedText);
        ParsedSnippet parsed = TextMateSnippetParser.parse(snippetTemplate, resolver);
        if (parsed != null) {
            undoStack.beginAtomicGroup();
            try {
                if (host.hasSelection()) {
                    ContentPosition delStart = content.positionAt(selStart);
                    ContentPosition delEnd = content.positionAt(selEnd);
                    UndoStack.EditorSnapshot before = host.snapshotAt(delStart, state.getSelectionAnchor());
                    content.delete(delStart.line, delStart.column, delEnd.line, delEnd.column, EditOrigin.SNIPPET);
                    host.setCursor(delStart);
                    host.setSelectionAnchor(null);
                    insertOffset = selStart;
                    UndoStack.EditorSnapshot after = host.snapshotAt(delStart, null);
                    undoStack.recordDelete(delStart.line, delStart.column, delEnd.line, delEnd.column, selectedText, before, after);
                }
                startSnippetSession(parsed, insertOffset);
            } finally {
                undoStack.endAtomicGroup();
            }
            return;
        }

        String formattedSnippet = formatPlainSnippet(snippetTemplate, insertOffset, content.getText());
        host.setApplyingHighlight(true);
        ContentPosition insertStart = state.getCursor();
        UndoStack.EditorSnapshot before = host.snapshotAt(insertStart, state.getSelectionAnchor());
        content.insert(insertStart.line, insertStart.column, formattedSnippet, EditOrigin.SNIPPET);
        ContentPosition newCursor = content.positionAt(insertOffset + formattedSnippet.length());
        host.setCursor(newCursor);
        UndoStack.EditorSnapshot after = host.snapshotAt(newCursor, null);
        undoStack.commitPending();
        undoStack.recordInsert(insertStart.line, insertStart.column, formattedSnippet, before, after);
        undoStack.commitPending();
        host.setSelectionAnchor(null);
        host.setApplyingHighlight(false);
        host.scheduleHighlight();
        host.invalidateView();
    }

    public void startSnippetSession(@NonNull ParsedSnippet snippet, int insertionOffset) {
        Content content = state.getContent();
        ContentPosition pos = content.positionAt(insertionOffset);
        String lineText = content.getLineCopy(pos.line);
        StringBuilder baseIndent = new StringBuilder();
        for (int i = 0; i < pos.column && i < lineText.length(); i++) {
            char c = lineText.charAt(i);
            if (c == ' ' || c == '\t') {
                baseIndent.append(c);
            } else {
                break;
            }
        }
        SnippetSession session = SnippetSession.create(snippet, insertionOffset, baseIndent.toString(), state.getIndentUnit());
        startSnippetSession(session);
    }

    public void startSnippetSession(@NonNull SnippetSession session) {
        flushActiveComposingToUndo();
        SnippetSession previous = state.getActiveSnippetSession();
        if (previous != null) {
            previous.cancel();
            state.setActiveSnippetSession(null);
        }

        Content content = state.getContent();
        UndoStack undoStack = state.getUndoStack();
        int insertionOffset = session.getSnippetStart();
        ContentPosition pos = content.positionAt(insertionOffset);

        session.setListener(new SnippetSession.SessionListener() {
            @Override
            public void onSessionTerminated(boolean cancelled) {
                if (state.getActiveSnippetSession() == session) {
                    state.setActiveSnippetSession(null);
                    host.dismissAutoCompletePopup();
                    notifySessionStateChanged(false);
                }
                host.invalidateView();
            }

            @Override
            public void onMirrorSynchronized(int cursorShiftDelta) {
                if (cursorShiftDelta != 0) {
                    shiftCaretAndSelection(cursorShiftDelta);
                }
                host.invalidateView();
            }
        });
        session.setDocumentEditor((startOffset, endOffset, oldText, newText) -> {
            ContentPosition startPos = content.positionAt(startOffset);
            ContentPosition endPos = content.positionAt(endOffset);
            int pendingFlat = state.getPendingAtomicCursorFlat();
            ContentPosition curBefore = pendingFlat >= 0
                    ? content.positionAt(Math.max(0, Math.min(pendingFlat, content.totalLength())))
                    : state.getCursor();
            ContentPosition selBefore = pendingFlat >= 0 ? null : state.getSelectionAnchor();
            UndoStack.EditorSnapshot snapshotBefore = host.snapshotAt(curBefore, selBefore);

            content.replace(startPos.line, startPos.column, endPos.line, endPos.column, newText, EditOrigin.SNIPPET);

            if (pendingFlat >= 0 && endOffset <= pendingFlat) {
                pendingFlat += newText.length() - oldText.length();
                state.setPendingAtomicCursorFlat(pendingFlat);
            }
            ContentPosition curAfter = pendingFlat >= 0
                    ? content.positionAt(Math.max(0, Math.min(pendingFlat, content.totalLength())))
                    : state.getCursor();
            ContentPosition selAfter = pendingFlat >= 0 ? null : state.getSelectionAnchor();
            UndoStack.EditorSnapshot snapshotAfter = host.snapshotAt(curAfter, selAfter);

            if (!state.isSuppressingMirrorUndo()) {
                undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                        oldText, newText, snapshotBefore, snapshotAfter);
            }
        });

        String expanded = session.getExpandedText();
        host.setApplyingHighlight(true);
        UndoStack.EditorSnapshot before = host.snapshotAt(pos, state.getSelectionAnchor());
        content.insert(pos.line, pos.column, expanded, EditOrigin.SNIPPET);
        ContentPosition afterPos = UndoStack.advancePosition(pos.line, pos.column, expanded);
        UndoStack.EditorSnapshot after = host.snapshotAt(afterPos, null);
        undoStack.commitPending();
        undoStack.recordInsert(pos.line, pos.column, expanded, before, after);
        undoStack.commitPending();
        host.setApplyingHighlight(false);

        if (session.isActive()) {
            state.setActiveSnippetSession(session);
            SnippetSession.TabstopGroup activeGroup = session.getActiveGroup();
            if (activeGroup != null) {
                activateTabstopGroup(activeGroup);
            }
            notifySessionStateChanged(true);
        } else {
            host.dismissAutoCompletePopup();
            host.setSelection(session.getFinalCursorOffset());
        }
        host.scheduleHighlight();
        host.invalidateView();
    }

    private void notifySessionStateChanged(boolean active) {
        SessionStateListener listener = sessionStateListener;
        if (listener != null) {
            listener.onSnippetSessionStateChanged(active);
        }
    }

    @NonNull
    private static String formatPlainSnippet(@NonNull String template, int flatCursor, @NonNull String currentText) {
        int lineStart = flatCursor - 1;
        while (lineStart >= 0 && currentText.charAt(lineStart) != '\n') {
            lineStart--;
        }
        lineStart++;
        StringBuilder baseIndent = new StringBuilder();
        for (int i = lineStart; i < flatCursor; i++) {
            char c = currentText.charAt(i);
            if (c == ' ' || c == '\t') baseIndent.append(c);
            else break;
        }
        return template.replace("\n", "\n" + baseIndent);
    }
}
