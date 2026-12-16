package com.cocode.vcode.ide.views.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.autocomplete.AutoImportHelper;
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.editor.indent.IndentationEngine;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.InsertTextFormat;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.SnippetVariableResolver;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;

import java.util.ArrayList;
import java.util.List;

/**
 * Handles structured text assists for {@link EditorInputController}: completion/snippet insertion
 * with auto-imports and trailing delimiter cleanup, auto-close pairs/tags, auto-indent, and
 * enclosing bracket lookup.
 */
final class EditorCompletionInserter {

    private final EditorState state;
    private final EditorInputController.Host host;
    private final Runnable autoCompleteRunnable;
    private final BracketMatcher bracketMatcher = new BracketMatcher();
    private IndentationEngine indentEngine;
    private int indentEngineTabSize = -1;

    private boolean isAutoClosing = false;
    private boolean isInsertingCompletion = false;

    EditorCompletionInserter(@NonNull EditorState state,
                             @NonNull EditorInputController.Host host,
                             @NonNull Runnable autoCompleteRunnable) {
        this.state = state;
        this.host = host;
        this.autoCompleteRunnable = autoCompleteRunnable;
        syncIndentEngine();
    }

    void syncIndentEngine() {
        int tabSize = Math.max(1, state.getConfig().tabSize);
        if (indentEngine == null || indentEngineTabSize != tabSize) {
            indentEngineTabSize = tabSize;
            indentEngine = new IndentationEngine(tabSize);
        }
    }

    boolean isAutoClosing() {
        return isAutoClosing;
    }

    boolean isInsertingCompletion() {
        return isInsertingCompletion;
    }

    void insertCompletion(@Nullable CompletionItem item) {
        if (item == null || isInsertingCompletion) return;
        String insertText = item.getEffectiveInsertText();
        if (insertText == null) return;

        isInsertingCompletion = true;
        try {
            host.dismissAutoCompletePopup();
            host.removeUiCallbacks(autoCompleteRunnable);
            LspEditorBridge bridge = host.getLspBridge();
            if (bridge != null) bridge.cancelPendingCompletion();
            host.flushActiveComposingToUndo(true);

            SnippetSession activeSession = state.getActiveSnippetSession();
            if (item.isSnippetChoice() && activeSession != null && activeSession.isActive()) {
                SnippetSession.TabstopGroup activeGroup = activeSession.getActiveGroup();
                if (activeGroup != null && !activeGroup.isFinalTabstop()) {
                    String choiceText = item.getInsertText() != null ? item.getInsertText() : insertText;
                    host.applySnippetChoiceCompletion(activeGroup, choiceText);
                    return;
                }
            }

            Content content = state.getContent();
            ContentPosition cursor = state.getCursor();
            int flatCursor = content.flatOffset(cursor);
            int lineStartFlat = flatCursor - cursor.column;
            String linePrefix = content.getSubstring(lineStartFlat, flatCursor);

            int identCol = cursor.column;
            while (identCol > 0) {
                char c = linePrefix.charAt(identCol - 1);
                if (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '$' || c == '@') identCol--;
                else break;
            }
            int currentWordLen = cursor.column - identCol;

            boolean hasLeadingDelimPrefix = !insertText.isEmpty()
                    && (insertText.charAt(0) == '.' || insertText.charAt(0) == '#'
                    || insertText.charAt(0) == '@' || insertText.charAt(0) == '<'
                    || insertText.charAt(0) == '&' || insertText.charAt(0) == '{');
            if (!hasLeadingDelimPrefix && !item.isSnippetChoice() && !item.isSnippet() && item.getReplaceAfterLength() <= 0
                    && (item.getAdditionalTextEdits() == null || item.getAdditionalTextEdits().isEmpty())) {
                item.setReplaceLength(currentWordLen);
            }

            int col;
            if (item.getReplaceLength() > 0) {
                col = Math.max(0, cursor.column - item.getReplaceLength());
                if (!hasLeadingDelimPrefix && identCol < col) col = identCol;
            } else if (item.getReplaceLength() == 0) {
                col = currentWordLen > 0 ? identCol : cursor.column;
            } else {
                col = identCol;
            }

            if (col > 0 && !insertText.isEmpty()) {
                char firstChar = insertText.charAt(0);
                char prevChar = linePrefix.charAt(col - 1);
                if ((firstChar == '.' || firstChar == '#' || firstChar == '@' || firstChar == '&'
                        || firstChar == '<' || firstChar == '{')
                        && prevChar == firstChar) {
                    col--;
                } else if (firstChar == ':' && prevChar == ':') {
                    String itemLabel = item.getLabel();
                    boolean doubleColonInDoc = col > 1 && linePrefix.charAt(col - 2) == ':';
                    if (doubleColonInDoc) {
                        col--;
                        if (insertText.startsWith("::")) col--;
                    } else if (itemLabel == null || !itemLabel.startsWith("::")) {
                        col--;
                    }
                }
            }
            int wordStart = lineStartFlat + col;

            StringBuilder baseIndent = new StringBuilder();
            for (int i = 0; i < col; i++) {
                char c = linePrefix.charAt(i);
                if (c == ' ' || c == '\t') baseIndent.append(c);
                else break;
            }
            String rawInsertText = insertText;
            boolean insideImport = isInsideImportStatement(flatCursor);

            boolean isSnippet = !insideImport && (item.isSnippet()
                    || item.getType() == CompletionItem.Type.SNIPPET
                    || item.getInsertTextFormat() == InsertTextFormat.SNIPPET
                    || TextMateSnippetParser.containsSnippetSyntax(insertText));

            if (isSnippet && tryInsertSnippetCompletion(item, content, rawInsertText, wordStart, flatCursor, insideImport)) {
                return;
            }

            if (insertText.contains("\n")) {
                String unit = state.getIndentUnit();
                if (!"\t".equals(unit)) insertText = insertText.replace("\t", unit);
                insertText = insertText.replace("\n", "\n" + baseIndent);
            }
            if (insideImport) insertText = item.getLabel();

            String cleanInsert = insertText;
            int finalCursorFlat;
            int pipeIdx = !insideImport ? cleanInsert.indexOf('|') : -1;
            if (pipeIdx >= 0 && !cleanInsert.contains("||") && cleanInsert.indexOf('|', pipeIdx + 1) < 0) {
                cleanInsert = cleanInsert.substring(0, pipeIdx) + cleanInsert.substring(pipeIdx + 1);
                finalCursorFlat = wordStart + pipeIdx;
            } else if (item.getCursorOffset() > 0) {
                int targetOffset = Math.min(rawInsertText.length(), item.getCursorOffset());
                int newlinesBefore = 0;
                for (int i = 0; i < targetOffset; i++) {
                    if (rawInsertText.charAt(i) == '\n') newlinesBefore++;
                }
                int adjustedOffset = item.getCursorOffset() + (newlinesBefore * baseIndent.length());
                finalCursorFlat = wordStart + Math.min(cleanInsert.length(), adjustedOffset);
            } else if (item.getCursorOffset() < 0) {
                finalCursorFlat = wordStart + Math.max(0, cleanInsert.length() + item.getCursorOffset());
            } else {
                finalCursorFlat = wordStart + cleanInsert.length();
            }

            int docLen = content.totalLength();
            ContentPosition latestCursor = state.getCursor();
            if (!cleanInsert.isEmpty() && flatCursor < docLen) {
                char lastInserted = cleanInsert.charAt(cleanInsert.length() - 1);
                char nextInDoc = latestCursor.column < content.lineLength(latestCursor.line)
                        ? content.charAt(latestCursor.line, latestCursor.column) : '\n';
                if (item.getType() == CompletionItem.Type.ATTRIBUTE
                        && cleanInsert.endsWith("=\"\"") && nextInDoc == '=') {
                    // Avoid doubling `=""` when renaming an existing attribute before `=...`.
                    cleanInsert = cleanInsert.substring(0, cleanInsert.length() - 3);
                    int afterEqCol = latestCursor.column + 1;
                    char quoteAfterEq = afterEqCol < content.lineLength(latestCursor.line)
                            ? content.charAt(latestCursor.line, afterEqCol) : '\n';
                    finalCursorFlat = (quoteAfterEq == '"' || quoteAfterEq == '\'')
                            ? wordStart + cleanInsert.length() + 2
                            : wordStart + cleanInsert.length() + 1;
                } else if ((lastInserted == ')' || lastInserted == ']' || lastInserted == '}'
                        || lastInserted == '"' || lastInserted == '\'') && lastInserted == nextInDoc
                        && hasUnmatchedClosingDelimiter(cleanInsert, lastInserted)) {
                    cleanInsert = cleanInsert.substring(0, cleanInsert.length() - 1);
                    finalCursorFlat = Math.min(finalCursorFlat, wordStart + cleanInsert.length());
                }
            }

            ContentPosition wordStartPos = content.positionAt(wordStart);
            UndoStack.EditorSnapshot before = host.snapshotAt(latestCursor, state.getSelectionAnchor());
            int deleteEnd = computeCompletionDeleteEnd(content, wordStart, flatCursor, item.getReplaceAfterLength());
            String deletedText = deleteEnd > wordStart ? safeSubstring(content, wordStart, deleteEnd) : "";
            ContentPosition deleteEndPos = content.positionAt(deleteEnd);
            content.replace(wordStartPos.line, wordStartPos.column,
                    deleteEndPos.line, deleteEndPos.column, cleanInsert, EditOrigin.COMPLETION);
            ContentPosition finalCursor = content.positionAt(Math.min(finalCursorFlat, content.totalLength()));
            host.setCursor(finalCursor);
            UndoStack.EditorSnapshot after = host.snapshotAt(finalCursor, null);

            UndoStack undoStack = state.getUndoStack();
            undoStack.beginAtomicGroup();
            try {
                if (!deletedText.isEmpty()) {
                    undoStack.recordReplace(wordStartPos.line, wordStartPos.column,
                            deleteEndPos.line, deleteEndPos.column, deletedText, cleanInsert, before, after);
                } else {
                    undoStack.recordInsert(wordStartPos.line, wordStartPos.column, cleanInsert, before, after);
                }
                appendAutoImportEditIfNeeded(item, insideImport);
                if (item.getAdditionalTextEdits() != null && !item.getAdditionalTextEdits().isEmpty()) {
                    int cursorFlat = content.flatOffset(state.getCursor());
                    int adjustedCursorFlat = cursorFlat
                            + computePreCursorEditDelta(content, item.getAdditionalTextEdits(), cursorFlat);
                    host.applyTextEdits(item.getAdditionalTextEdits());
                    adjustedCursorFlat = Math.max(0, Math.min(adjustedCursorFlat, content.totalLength()));
                    host.setCursor(content.positionAt(adjustedCursorFlat));
                    host.setSelectionAnchor(null);
                }
            } finally {
                undoStack.endAtomicGroup();
            }

            host.dismissAutoCompletePopup();
            host.scheduleHighlight();
            host.invalidateView();
            if (item.isCommitTriggerReRequest() || item.getType() == CompletionItem.Type.FOLDER) {
                host.postToUi(autoCompleteRunnable);
            }
        } finally {
            isInsertingCompletion = false;
        }
    }

    private boolean tryInsertSnippetCompletion(@NonNull CompletionItem item, @NonNull Content content,
                                               @NonNull String rawInsertText, int wordStart, int flatCursor,
                                               boolean insideImport) {
        String selectedText = state.hasSelection()
                ? safeSubstring(content, state.getSelectionStart(), state.getSelectionEnd()) : null;
        SnippetVariableResolver resolver = new SnippetVariableResolver(
                host.getCurrentFile() != null ? host.getCurrentFile().getAbsolutePath() : null,
                state.getFileType(), selectedText);
        ParsedSnippet parsedSnippet = TextMateSnippetParser.parse(rawInsertText, resolver);
        if (parsedSnippet == null) return false;

        UndoStack undoStack = state.getUndoStack();
        undoStack.beginAtomicGroup();
        try {
            appendAutoImportEditIfNeeded(item, insideImport);
            if (item.getAdditionalTextEdits() != null && !item.getAdditionalTextEdits().isEmpty()) {
                int delta = computePreCursorEditDelta(content, item.getAdditionalTextEdits(), wordStart);
                host.applyTextEdits(item.getAdditionalTextEdits());
                wordStart += delta;
                flatCursor += delta;
            }
            int deleteEnd = computeCompletionDeleteEnd(content, wordStart, flatCursor, item.getReplaceAfterLength());
            if (deleteEnd > wordStart) {
                String deletedText = content.getSubstring(wordStart, deleteEnd);
                ContentPosition startPos = content.positionAt(wordStart);
                ContentPosition endPos = content.positionAt(deleteEnd);
                UndoStack.EditorSnapshot before = host.snapshotAt(state.getCursor(), state.getSelectionAnchor());
                content.delete(startPos.line, startPos.column, endPos.line, endPos.column, EditOrigin.COMPLETION);
                host.setCursor(startPos);
                host.setSelectionAnchor(null);
                undoStack.recordDelete(startPos.line, startPos.column, endPos.line, endPos.column,
                        deletedText, before, host.snapshotAt(startPos, null));
            }
            host.startSnippetSession(parsedSnippet, wordStart);
        } finally {
            undoStack.endAtomicGroup();
        }
        return true;
    }

    private void appendAutoImportEditIfNeeded(@NonNull CompletionItem item, boolean insideImport) {
        if (insideImport || item.getAutoImportPath() == null || item.getAutoImportPath().isEmpty()) return;
        TextEdit importEdit = AutoImportHelper.computeAutoImportEdit(
                state.getContent().getText(), item.getAutoImportPath(), item.getLabel(), host.getCurrentFile());
        if (importEdit != null) {
            List<TextEdit> existing = item.getAdditionalTextEdits();
            List<TextEdit> updated = existing != null ? new ArrayList<>(existing) : new ArrayList<>();
            updated.add(importEdit);
            item.setAdditionalTextEdits(updated);
        }
    }

    private static int computePreCursorEditDelta(@NonNull Content content, @NonNull List<TextEdit> edits, int pivotFlat) {
        int delta = 0;
        for (TextEdit edit : edits) {
            if (edit.range != null && edit.range.start != null && edit.range.end != null) {
                int startFlat = content.flatOffset(new ContentPosition(edit.range.start.line, edit.range.start.character));
                int endFlat = content.flatOffset(new ContentPosition(edit.range.end.line, edit.range.end.character));
                if (endFlat <= pivotFlat) {
                    int oldLen = Math.max(0, endFlat - startFlat);
                    int newLen = edit.newText != null ? edit.newText.length() : 0;
                    delta += (newLen - oldLen);
                }
            }
        }
        return delta;
    }

    private int computeCompletionDeleteEnd(@NonNull Content content, int wordStart, int flatCursor, int replaceAfterLen) {
        int deleteEnd = Math.min(flatCursor + Math.max(0, replaceAfterLen), content.totalLength());
        if (deleteEnd < content.totalLength() && wordStart < flatCursor) {
            String replacedPrefix = content.getSubstring(wordStart, flatCursor);
            ContentPosition nextPos = content.positionAt(deleteEnd);
            if (nextPos.column < content.lineLength(nextPos.line)) {
                char nextChar = content.charAt(nextPos.line, nextPos.column);
                boolean autoCloseBrackets = state.getConfig().autoCloseBrackets;
                if (nextChar == '}' && replacedPrefix.contains("{")
                        && (autoCloseBrackets || replaceAfterLen > 0 || isUnclosedDelimiter(replacedPrefix, '{', '}'))) {
                    deleteEnd++;
                } else if (nextChar == ']' && replacedPrefix.contains("[")
                        && (autoCloseBrackets || replaceAfterLen > 0 || isUnclosedDelimiter(replacedPrefix, '[', ']'))) {
                    deleteEnd++;
                }
            }
        }
        return deleteEnd;
    }

    void handleAutoClose(@NonNull CharSequence text, int insertFlatPos, char typed) {
        String closing = getClosingPair(typed);
        if (closing == null) return;
        boolean isQuote = typed == '"' || typed == '\'' || typed == '`';
        if (isQuote && !state.getConfig().autoCloseQuotes) return;
        if (!isQuote && !state.getConfig().autoCloseBrackets) return;
        if (insertFlatPos < text.length() && text.charAt(insertFlatPos) == closing.charAt(0)) return;

        host.postToUi(() -> {
            isAutoClosing = true;
            Content content = state.getContent();
            ContentPosition cursor = state.getCursor();
            int safeFlat = Math.min(content.flatOffset(cursor), content.totalLength());
            ContentPosition pos = content.positionAt(safeFlat);
            UndoStack.EditorSnapshot snapBefore = host.snapshotAt(cursor, null);
            content.insert(pos.line, pos.column, closing, EditOrigin.AUTO_CLOSE);
            state.getUndoStack().recordInsert(pos.line, pos.column, closing, snapBefore, host.snapshotAt(cursor, null));
            isAutoClosing = false;
            host.scheduleHighlight();
            host.invalidateView();
        });
    }

    void handleAutoCloseHtmlTag(int cursorAfterGt) {
        host.postToUi(() -> {
            Content content = state.getContent();
            String currentText = content.getSubstring(0, Math.min(content.totalLength(), cursorAfterGt));
            String tagName = LanguageHub.getInstance().resolveAutoCloseTagName("html", currentText, cursorAfterGt - 1);
            if (tagName == null || tagName.isEmpty()) return;

            String closing = "</" + tagName + ">";
            isAutoClosing = true;
            ContentPosition cursor = state.getCursor();
            ContentPosition insertPos = content.positionAt(cursorAfterGt);
            UndoStack.EditorSnapshot snapBefore = host.snapshotAt(cursor, null);
            content.insert(insertPos.line, insertPos.column, closing, EditOrigin.AUTO_CLOSE);
            state.getUndoStack().recordInsert(insertPos.line, insertPos.column, closing, snapBefore, host.snapshotAt(cursor, null));
            isAutoClosing = false;
            host.scheduleHighlight();
            host.invalidateView();
        });
    }

    void handleAutoIndent(@NonNull String text, int newlineIndex) {
        syncIndentEngine();
        if (!state.getConfig().autoIndent || indentEngine == null) return;

        Content fullContent = state.getContent();
        String fullText = fullContent != null ? fullContent.getText() : text;
        IndentationEngine.JsDocEnterAction jsDocAction =
                indentEngine.getJsDocEnterAction(fullText, newlineIndex, state.getFileType());
        if (jsDocAction != null) {
            final int insertFlat = newlineIndex + 1;
            host.postToUi(() -> {
                host.setApplyingHighlight(true);
                try {
                    Content content = state.getContent();
                    UndoStack.EditorSnapshot snapBefore = host.snapshotAt(state.getCursor(), null);
                    ContentPosition insertPos = content.positionAt(insertFlat);
                    if (jsDocAction.deleteAfterCursor > 0) {
                        int delEndFlat = Math.min(content.totalLength(), insertFlat + jsDocAction.deleteAfterCursor);
                        ContentPosition delEndPos = content.positionAt(delEndFlat);
                        String deleted = safeSubstring(content, insertFlat, delEndFlat);
                        String injection = jsDocAction.insertBeforeCursor + jsDocAction.insertAfterCursor;
                        content.replace(insertPos.line, insertPos.column,
                                delEndPos.line, delEndPos.column, injection, EditOrigin.AUTO_CLOSE);
                        ContentPosition newCursor = content.positionAt(insertFlat + jsDocAction.insertBeforeCursor.length());
                        host.setCursor(newCursor);
                        state.getUndoStack().recordReplace(insertPos.line, insertPos.column,
                                delEndPos.line, delEndPos.column, deleted, injection,
                                snapBefore, host.snapshotAt(newCursor, null));
                        host.setSelectionFlat(content.flatOffset(newCursor));
                    } else {
                        String injection = jsDocAction.insertBeforeCursor + jsDocAction.insertAfterCursor;
                        content.insert(insertPos.line, insertPos.column, injection, EditOrigin.AUTO_CLOSE);
                        ContentPosition newCursor = content.positionAt(insertFlat + jsDocAction.insertBeforeCursor.length());
                        host.setCursor(newCursor);
                        state.getUndoStack().recordInsert(insertPos.line, insertPos.column, injection,
                                snapBefore, host.snapshotAt(newCursor, null));
                        host.setSelectionFlat(content.flatOffset(newCursor));
                    }
                } finally {
                    host.setApplyingHighlight(false);
                }
            });
            return;
        }

        String innerIndent = indentEngine.getIndentForNewLine(text, newlineIndex, state.getFileType());
        if (innerIndent == null) innerIndent = "";

        boolean isBracketSplit = false;
        String outerIndent = "";
        if (newlineIndex > 0 && newlineIndex + 1 < text.length()) {
            char before = text.charAt(newlineIndex - 1);
            char after = text.charAt(newlineIndex + 1);
            if ((before == '{' && after == '}') || (before == '[' && after == ']')
                    || (before == '(' && after == ')') || (before == '>' && after == '<')) {
                isBracketSplit = true;
                int lineStart = newlineIndex - 1;
                while (lineStart > 0 && text.charAt(lineStart - 1) != '\n') lineStart--;
                StringBuilder baseIndent = new StringBuilder();
                for (int i = lineStart; i < newlineIndex; i++) {
                    char c = text.charAt(i);
                    if (c == ' ' || c == '\t') baseIndent.append(c);
                    else break;
                }
                outerIndent = baseIndent.toString();
            }
        }

        final String finalInner = innerIndent;
        final boolean finalSplit = isBracketSplit;
        final String finalOuter = outerIndent;
        final int insertFlat = newlineIndex + 1;

        if (!finalInner.isEmpty() || finalSplit) {
            host.postToUi(() -> {
                host.setApplyingHighlight(true);
                try {
                    Content content = state.getContent();
                    ContentPosition insertPos = content.positionAt(insertFlat);
                    UndoStack.EditorSnapshot snapBefore = host.snapshotAt(state.getCursor(), null);
                    String injection = finalSplit ? (finalInner + "\n" + finalOuter) : finalInner;
                    content.insert(insertPos.line, insertPos.column, injection, EditOrigin.AUTO_CLOSE);
                    ContentPosition newCursor = content.positionAt(insertFlat + finalInner.length());
                    host.setCursor(newCursor);
                    state.getUndoStack().recordInsert(insertPos.line, insertPos.column, injection,
                            snapBefore, host.snapshotAt(newCursor, null));
                    host.setSelectionFlat(content.flatOffset(newCursor));
                } finally {
                    host.setApplyingHighlight(false);
                }
            });
        }
    }

    void updateBracketMatch(@NonNull CharSequence text, int cursorFlat) {
        state.getDecorations().bracketMatchOpen = null;
        state.getDecorations().bracketMatchClose = null;
        if (!state.getConfig().bracketHighlighting || text.length() > 60000) {
            host.invalidateView();
            return;
        }
        Content content = state.getContent();
        BracketMatcher.MatchResult match = null;
        if (cursorFlat < text.length()) match = bracketMatcher.findMatch(text, cursorFlat);
        if ((match == null || !match.found) && cursorFlat > 0) match = bracketMatcher.findMatch(text, cursorFlat - 1);
        if (match == null || !match.found) match = bracketMatcher.findEnclosing(text, cursorFlat);
        if (match != null && match.found) {
            state.getDecorations().bracketMatchOpen = content.positionAt(match.openPos);
            state.getDecorations().bracketMatchClose = content.positionAt(match.closePos);
        }
        host.invalidateView();
    }

    @Nullable
    String getClosingPair(char open) {
        Character closing = IndentationEngine.checkAutoClose(open);
        return closing != null ? String.valueOf(closing) : null;
    }

    boolean isInsideImportStatement(int flatCursor) {
        Content content = state.getContent();
        if (flatCursor <= 0 || flatCursor > content.totalLength()) return false;
        int scanStart = Math.max(0, flatCursor - 400);
        String textBefore = content.getSubstring(scanStart, flatCursor);

        int braceOpen = -1;
        int depth = 0;
        for (int i = textBefore.length() - 1; i >= 0; i--) {
            char c = textBefore.charAt(i);
            if (c == '}') depth++;
            else if (c == '{') {
                if (depth > 0) depth--;
                else {
                    braceOpen = i;
                    break;
                }
            }
        }
        if (braceOpen >= 0) {
            int p = braceOpen - 1;
            while (p >= 0 && Character.isWhitespace(textBefore.charAt(p))) p--;
            if (p >= 0) {
                int end = p + 1;
                while (p >= 0 && Character.isLetterOrDigit(textBefore.charAt(p))) p--;
                String kw = textBefore.substring(p + 1, end);
                if ("import".equals(kw)) return true;
                if ("type".equals(kw)) {
                    while (p >= 0 && Character.isWhitespace(textBefore.charAt(p))) p--;
                    if (p >= 0) {
                        int end2 = p + 1;
                        while (p >= 0 && Character.isLetterOrDigit(textBefore.charAt(p))) p--;
                        if ("import".equals(textBefore.substring(p + 1, end2))) return true;
                    }
                }
            }
        }

        int lineStart = textBefore.lastIndexOf('\n');
        String currentLine = lineStart >= 0 ? textBefore.substring(lineStart + 1) : textBefore;
        String trimmed = currentLine.trim();
        return trimmed.startsWith("import ") || trimmed.startsWith("import{") || trimmed.startsWith("import*")
                || trimmed.startsWith("import\t") || trimmed.startsWith("import\n");
    }

    boolean isDollarTemplateTriggerAtCursor() {
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        int cLine = cursor.line;
        int cCol = cursor.column;
        if (cLine < 0 || cLine >= content.lineCount()) return false;
        int lineLen = content.lineLength(cLine);
        char prev = cCol >= 2 ? content.charAt(cLine, cCol - 2) : '\0';
        char next = cCol < lineLen ? content.charAt(cLine, cCol) : '\0';
        return prev == '`' || next == '{';
    }

    @NonNull
    String getWordBeforeCursor() {
        Content content = state.getContent();
        ContentPosition cursor = state.getCursor();
        int line = cursor.line;
        int col = cursor.column;
        if (line < 0 || line >= content.lineCount() || col <= 0) return "";
        col = Math.min(col, content.lineLength(line));
        FileType ft = state.getFileType();
        String langId = ft != null ? ft.getLspLanguageId() : null;
        int start = col;
        while (start > 0 && EditorInputController.isPrefixContinuationChar(content.charAt(line, start - 1), langId)) start--;
        if (start == col) return "";
        StringBuilder sb = new StringBuilder(col - start);
        for (int i = start; i < col; i++) sb.append(content.charAt(line, i));
        return sb.toString();
    }

    private static boolean hasUnmatchedClosingDelimiter(@NonNull String s, char closing) {
        if (closing == '"' || closing == '\'') {
            int quotes = 0;
            for (int i = 0; i < s.length(); i++) {
                if (s.charAt(i) == closing) {
                    int backslashes = 0;
                    for (int b = i - 1; b >= 0 && s.charAt(b) == '\\'; b--) backslashes++;
                    if (backslashes % 2 == 0) quotes++;
                }
            }
            return (quotes % 2) != 0;
        }
        char open;
        if (closing == ')') open = '(';
        else if (closing == ']') open = '[';
        else if (closing == '}') open = '{';
        else return false;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == open) depth++;
            else if (c == closing) depth--;
        }
        return depth < 0;
    }

    private static boolean isUnclosedDelimiter(@Nullable String s, char open, char close) {
        if (s == null) return false;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == open) depth++;
            else if (c == close) depth--;
        }
        return depth > 0;
    }

    private static String safeSubstring(@NonNull Content content, int start, int end) {
        try {
            return content.getSubstring(start, end);
        } catch (Exception e) {
            return "";
        }
    }
}
