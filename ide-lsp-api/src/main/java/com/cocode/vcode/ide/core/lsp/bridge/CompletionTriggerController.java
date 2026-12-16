package com.cocode.vcode.ide.core.lsp.bridge;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.EditOrigin;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.lsp.LspCallback;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Coordinates keystroke-driven and explicit autocomplete requests: debounced/immediate triggers,
 * optimistic refiltering vs. authoritative re-querying, `.gitignore` completions, call-argument
 * context filtering, and monotonic version/cancellation gating.
 */
public final class CompletionTriggerController {

    static final long COMPLETION_DEBOUNCE_MS = 100L;
    static final String JOB_COMPLETION = "completion";

    private final BridgeContext context;
    private volatile CancellationToken activeCompletionToken;
    private final Runnable completionRunnable = this::performCompletion;

    public CompletionTriggerController(@NonNull BridgeContext context) {
        this.context = context;
    }

    public void scheduleCompletion() {
        scheduleCompletion(-1L);
    }

    public void scheduleCompletion(long customDebounceMs) {
        EditorHost editor = context.getEditor();
        if (!context.isAttached() || editor == null) return;
        context.getDebouncedJobs().cancel(JOB_COMPLETION);

        long delay = customDebounceMs;
        if (delay < 0) {
            Content content = editor.getContent();
            int cursorLine = editor.getCursorLine();
            int cursorCol = editor.getCursorColumn();
            if (content != null && cursorLine >= 0 && cursorLine < content.lineCount()) {
                int lineLen = content.lineLength(cursorLine);
                int col = Math.min(cursorCol, lineLen);
                char lastChar = col > 0 ? content.charAt(cursorLine, col - 1) : '\0';
                char prevChar = col >= 2 ? content.charAt(cursorLine, col - 2) : '\0';
                boolean isTrigger = isTriggerSequence(lastChar, prevChar)
                        || (lastChar == '{' && isInsideJsDocAtLineCol(content, cursorLine, col));
                if (isTrigger && lastChar == '$' && editor.isAutoCompletePopupShowing()) {
                    boolean isTemplate = prevChar == '`' || (col < lineLen && content.charAt(cursorLine, col) == '{');
                    if (!isTemplate) isTrigger = false;
                }
                delay = isTrigger ? 0L : COMPLETION_DEBOUNCE_MS;
            } else {
                delay = COMPLETION_DEBOUNCE_MS;
            }
        }
        context.getDebouncedJobs().schedule(JOB_COMPLETION, delay, completionRunnable);
    }

    public void cancelPendingCompletion() {
        context.getDebouncedJobs().cancel(JOB_COMPLETION);
        if (activeCompletionToken != null) {
            activeCompletionToken.cancel();
            activeCompletionToken = null;
        }
    }

    @Nullable
    public CancellationToken getActiveCompletionToken() {
        return activeCompletionToken;
    }

    public static boolean shouldSuppressCompletion(@Nullable EditOrigin origin) {
        return origin == EditOrigin.EXTERNAL_RELOAD
                || origin == EditOrigin.EXTERNAL_DELETE
                || origin == EditOrigin.UNDO_REDO
                || origin == EditOrigin.FORMAT
                || origin == EditOrigin.PROGRAMMATIC;
    }

    public void handleContentMutationCompletion(@NonNull EditorHost editor) {
        handleContentMutationCompletion(editor, null);
    }

    public void handleContentMutationCompletion(@NonNull EditorHost editor, @Nullable EditOrigin origin) {
        if (shouldSuppressCompletion(origin)
                || editor.isProgrammaticChange()
                || editor.isUndoRedoActive()
                || editor.isApplyingHighlight()) {
            cancelPendingCompletion();
            editor.dismissAutoCompletePopup();
            editor.dismissSignatureHint();
            return;
        }
        if (editor.isInsertingCompletion()) {
            cancelPendingCompletion();
            editor.dismissAutoCompletePopup();
        } else if (editor.isAutoClosing()) {
            scheduleCompletion();
        } else if (editor.isDeletingText() && !editor.wasAutoCompleteVisibleBeforeDelete()) {
            cancelPendingCompletion();
            editor.dismissAutoCompletePopup();
        } else {
            if (editor.isAutoCompletePopupShowing()) {
                Content content = editor.getContent();
                int cursorLine = editor.getCursorLine();
                int cursorCol = editor.getCursorColumn();
                if (content != null && cursorLine >= 0 && cursorLine < content.lineCount()) {
                    int lineLen = content.lineLength(cursorLine);
                    int col = Math.min(cursorCol, lineLen);
                    char lastChar = col > 0 ? content.charAt(cursorLine, col - 1) : '\0';
                    char prevChar = col >= 2 ? content.charAt(cursorLine, col - 2) : '\0';
                    boolean isTemplateDollar = lastChar == '$'
                            && (prevChar == '`' || (col < lineLen && content.charAt(cursorLine, col) == '{'));
                    String langId = resolveLanguageId(editor);
                    if (isPrefixContinuationChar(lastChar, langId) && !isTemplateDollar) {
                        editor.refilterAutoCompletePopup();
                    }
                }
            }
            scheduleCompletion();
        }
    }

    public void performCompletion() {
        EditorHost editor = context.getEditor();
        if (editor == null) return;
        requestCompletion(editor.getCursorLine(), editor.getCursorColumn());
    }

    public void requestCompletion(@Nullable LspCallback<List<CompletionItem>> callback) {
        EditorHost editor = context.getEditor();
        File currentFile = context.getCurrentFile();
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        context.flushPendingChangesSync();
        final int requestVersion = context.getDocVersion().get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = editor.getFileType() != null ? editor.getFileType() : context.getFileType();
        final LspPosition pos = context.getCursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != context.getDocVersion().get()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != context.getDocVersion().get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(Collections.emptyList());
                });
                return;
            }
            context.ensureDocumentOpen(doc);
            LanguageServiceFacade.getInstance().requestCompletion(doc.getUri(), pos, token, new Callback<List<CompletionItem>>() {
                @Override
                public void onResult(List<CompletionItem> result) {
                    if (requestVersion != context.getDocVersion().get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(result != null ? result : Collections.emptyList());
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != context.getDocVersion().get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    public void requestCompletion(int cursorLine, int cursorCol) {
        cancelPendingCompletion();
        EditorHost editor = context.getEditor();
        final boolean isGitIgnore = isGitIgnoreFile();
        if (!context.isAttached() || editor == null || (!context.hasLspServer() && !isGitIgnore)) return;
        if (editor.isProgrammaticChange()
                || editor.isUndoRedoActive()
                || editor.isApplyingHighlight()
                || (editor.isDeletingText() && !editor.wasAutoCompleteVisibleBeforeDelete())) {
            editor.dismissAutoCompletePopup();
            return;
        }
        if (isGitIgnore) {
            performGitIgnoreCompletion(cursorLine, cursorCol);
            return;
        }

        final Content content = editor.getContent();
        if (content == null || cursorLine < 0 || cursorLine >= content.lineCount()) {
            if (editor != null) editor.dismissAutoCompletePopup();
            return;
        }
        int lineLen = content.lineLength(cursorLine);
        if (cursorCol < 0 || cursorCol > lineLen || (cursorCol == 0 && cursorLine == 0)) {
            editor.dismissAutoCompletePopup();
            return;
        }

        char lastChar = cursorCol > 0 ? content.charAt(cursorLine, cursorCol - 1) : '\n';
        if (lastChar == ';' || lastChar == '\n' || lastChar == '\r' || Character.isWhitespace(lastChar)) {
            editor.dismissAutoCompletePopup();
            return;
        }

        final FileType resolvedType = resolveFileType(editor);
        final String langId = resolvedType != null ? resolvedType.getLspLanguageId() : "plaintext";
        final boolean isJsOrTs = "javascript".equals(langId) || "typescript".equals(langId);

        String facadeTriggers = LanguageServiceFacade.getInstance().getTriggerCharacters(langId);
        String triggerChars = (facadeTriggers != null && !facadeTriggers.isEmpty())
                ? facadeTriggers
                : (editor.getTriggerCharacters() != null
                        ? editor.getTriggerCharacters()
                        : AutoCompleteEngine.getTriggerCharacters(resolvedType != null ? resolvedType : FileType.TEXT));
        boolean isUnifiedTrigger = lastChar == '.' || lastChar == ':' || lastChar == '<'
                || lastChar == '"' || lastChar == '\'' || lastChar == '/' || lastChar == '@' || lastChar == '$'
                || (lastChar == '(' && ("markdown".equals(langId) || "css".equals(langId) || "html".equals(langId)));
        boolean isTemplateTrigger = lastChar == '{'
                && ((cursorCol >= 2 && content.charAt(cursorLine, cursorCol - 2) == '$')
                || isInsideJsDocAtLineCol(content, cursorLine, cursorCol));
        boolean isTriggerChar = (triggerChars != null && triggerChars.indexOf(lastChar) >= 0)
                || isUnifiedTrigger || isTemplateTrigger;
        boolean isIdentifier = isPrefixContinuationChar(lastChar, langId);
        if (!isIdentifier && !isTriggerChar) {
            editor.dismissAutoCompletePopup();
            return;
        }

        File currentFile = context.getCurrentFile();
        if (currentFile == null) return;
        context.flushPendingChangesSync();

        final LspPosition pos = new LspPosition(cursorLine, cursorCol);
        final int requestVersion = context.getDocVersion().get();
        final long requestContentVersion = content.getVersion();
        final String currentUri = currentFile.getAbsolutePath();
        final Content.ContentSnapshot contentSnap = content.snapshot();

        activeCompletionToken = new CancellationToken();
        final CancellationToken token = activeCompletionToken;

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != context.getDocVersion().get() || !context.isAttached()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) return;
            String text = doc.getText();
            context.ensureDocumentOpen(doc);
            WorkspaceIndex.getInstance().updateDocumentSnapshot(doc.getUri(), text, doc.getLanguageId());

            int flatCursor = contentSnap.flatOffset(pos.line, pos.character);
            if (flatCursor <= 0 || flatCursor > text.length()) {
                dismissPopupOnUi(requestVersion);
                return;
            }
            final boolean isInsideJsDoc = isJsOrTs && isInsideJsDocComment(text, flatCursor);
            final boolean isDotAccess = isJsOrTs && !isInsideJsDoc && isDotMemberAccess(text, flatCursor);
            if (isJsOrTs && !isInsideJsDoc && !isDotAccess && isInsideFunctionDefinition(text, flatCursor)) {
                dismissPopupOnUi(requestVersion);
                return;
            }
            // Bypass argument-kind filtering on dot-member accesses and JSDoc blocks so SNIPPET/KEYWORD items survive.
            final boolean isInsideCallArgs = isJsOrTs && !isInsideJsDoc && !isDotAccess && isInsideCallArguments(text, flatCursor);

            LanguageServiceFacade.getInstance().requestCompletion(doc.getUri(), pos, token, new Callback<List<CompletionItem>>() {
                @Override
                public void onResult(List<CompletionItem> result) {
                    IdeScheduler.getInstance().runOnUi(() -> deliverCompletionResult(
                            token, requestVersion, requestContentVersion, cursorLine, cursorCol,
                            langId, isInsideCallArgs ? filterForArgumentContext(result) : result));
                }

                @Override
                public void onError(String errorMessage) {
                    if (token.isCancelled()) return;
                    dismissPopupOnUi(requestVersion);
                }
            });
        });
    }

    private void performGitIgnoreCompletion(int cursorLine, int cursorCol) {
        EditorHost editor = context.getEditor();
        File currentFile = context.getCurrentFile();
        if (!context.isAttached() || editor == null || currentFile == null) return;
        Content content = editor.getContent();
        if (content == null || cursorLine < 0 || cursorLine >= content.lineCount()) return;
        int lineLen = content.lineLength(cursorLine);
        if (cursorCol < 0 || cursorCol > lineLen || (cursorLine == 0 && cursorCol == 0)) {
            editor.dismissAutoCompletePopup();
            return;
        }

        final String currentUri = currentFile.getAbsolutePath();
        final int capturedVersion = context.getDocVersion().get();
        final long capturedContentVersion = content.getVersion();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        activeCompletionToken = new CancellationToken();
        final CancellationToken token = activeCompletionToken;

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || capturedVersion != context.getDocVersion().get() || !context.isAttached()) return;
            TextSnapshot doc = context.buildSnapshotFromContent(
                    contentSnap, capturedVersion, currentUri, context.getFileType());
            if (doc == null) return;
            String text = doc.getText();
            int flatCursor = contentSnap.flatOffset(cursorLine, cursorCol);
            if (flatCursor <= 0 || flatCursor > text.length()) {
                dismissPopupOnUi(capturedVersion);
                return;
            }
            char lastChar = text.charAt(flatCursor - 1);
            boolean isPathChar = Character.isLetterOrDigit(lastChar)
                    || lastChar == '/' || lastChar == '.' || lastChar == '_' || lastChar == '-'
                    || lastChar == '!' || lastChar == '*' || lastChar == '$';
            if (Character.isWhitespace(lastChar) || !isPathChar) {
                dismissPopupOnUi(capturedVersion);
                return;
            }
            int lineStart = text.lastIndexOf('\n', flatCursor - 1);
            String lineBefore = text.substring(lineStart == -1 ? 0 : lineStart + 1, flatCursor);
            if (lineBefore.trim().startsWith("#")) {
                dismissPopupOnUi(capturedVersion);
                return;
            }

            LanguageServiceFacade.getInstance().didOpen(doc.getUri(), "gitignore", doc.getVersion(), text);
            LanguageServiceFacade.getInstance().requestCompletion(
                    doc.getUri(), new LspPosition(cursorLine, cursorCol), token, new Callback<List<CompletionItem>>() {
                        @Override
                        public void onResult(List<CompletionItem> result) {
                            IdeScheduler.getInstance().runOnUi(() -> deliverCompletionResult(
                                    token, capturedVersion, capturedContentVersion, cursorLine, cursorCol,
                                    "gitignore", result));
                        }

                        @Override
                        public void onError(String errorMessage) {
                            EditorHost curEditor = context.getEditor();
                            if (context.isAttached() && curEditor != null
                                    && capturedVersion == context.getDocVersion().get()) {
                                curEditor.dismissAutoCompletePopup();
                            }
                        }
                    });
        });
    }

    private void deliverCompletionResult(@NonNull CancellationToken token,
                                         int requestVersion,
                                         long requestContentVersion,
                                         int requestLine,
                                         int requestCol,
                                         @Nullable String langId,
                                         @Nullable List<CompletionItem> items) {
        if (token.isCancelled()) return;
        EditorHost editor = context.getEditor();
        if (!context.isAttached() || editor == null) return;
        Content curContent = editor.getContent();
        if (curContent == null) return;
        if (items == null || items.isEmpty()) {
            editor.dismissAutoCompletePopup();
            return;
        }
        if (curContent.getVersion() != requestContentVersion) {
            int curLine = editor.getCursorLine();
            int curCol = editor.getCursorColumn();
            if (curLine != requestLine || curLine < 0 || curLine >= curContent.lineCount()) return;
            if (curCol < 0 || curCol > curContent.lineLength(curLine)) return;
            int minCol = Math.min(requestCol, curCol);
            int maxCol = Math.max(requestCol, curCol);
            for (int k = minCol; k < maxCol; k++) {
                if (!isIdentifierChar(curContent.charAt(curLine, k), langId)) return;
            }
            editor.showLspCompletions(items);
            editor.refilterAutoCompletePopup();
            return;
        }
        if (requestVersion != context.getDocVersion().get()) return;
        editor.showLspCompletions(items);
    }

    private void dismissPopupOnUi(int expectedVersion) {
        IdeScheduler.getInstance().runOnUi(() -> {
            EditorHost editor = context.getEditor();
            if (context.isAttached() && editor != null && expectedVersion == context.getDocVersion().get()) {
                editor.dismissAutoCompletePopup();
            }
        });
    }

    private boolean isGitIgnoreFile() {
        if (context.getFileType() == FileType.GITIGNORE) return true;
        File currentFile = context.getCurrentFile();
        if (currentFile != null) {
            String name = currentFile.getName().toLowerCase(Locale.ROOT);
            return ".gitignore".equals(name) || name.endsWith(".gitignore");
        }
        return false;
    }

    @Nullable
    private FileType resolveFileType(@NonNull EditorHost editor) {
        if (editor.getFileType() != null) return editor.getFileType();
        File currentFile = context.getCurrentFile();
        return currentFile != null ? FileType.fromExtension(currentFile.getName()) : FileType.TEXT;
    }

    @Nullable
    private String resolveLanguageId(@NonNull EditorHost editor) {
        FileType ft = resolveFileType(editor);
        return ft != null ? ft.getLspLanguageId() : null;
    }

    @Nullable
    private static List<CompletionItem> filterForArgumentContext(@Nullable List<CompletionItem> items) {
        if (items == null) return null;
        List<CompletionItem> filtered = new ArrayList<>();
        for (CompletionItem item : items) {
            if (item == null) continue;
            CompletionItemKind k = item.getKind();
            if (k == CompletionItemKind.FUNCTION || k == CompletionItemKind.METHOD
                    || k == CompletionItemKind.VARIABLE || k == CompletionItemKind.VALUE
                    || k == CompletionItemKind.TEXT || k == CompletionItemKind.PROPERTY
                    || k == CompletionItemKind.CONSTANT || k == CompletionItemKind.FIELD
                    || k == CompletionItemKind.ENUM_MEMBER || k == CompletionItemKind.CLASS
                    || k == CompletionItemKind.INTERFACE || k == CompletionItemKind.MODULE
                    || k == CompletionItemKind.CONSTRUCTOR || k == CompletionItemKind.EVENT
                    || k == CompletionItemKind.FILE || k == CompletionItemKind.FOLDER
                    || k == CompletionItemKind.REFERENCE) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    static boolean isDotMemberAccess(@NonNull String text, int cursor) {
        if (cursor <= 0 || cursor > text.length()) return false;
        int i = cursor - 1;
        while (i >= 0 && isIdentifierChar(text.charAt(i))) {
            i--;
        }
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) {
            i--;
        }
        if (i < 0 || text.charAt(i) != '.') return false;
        // Spread operator (...) is a prefix operator, not a member access dot.
        return !(i > 0 && text.charAt(i - 1) == '.');
    }

    public static boolean isTriggerChar(char c) {
        return c == '.' || c == ':' || c == '<' || c == '/' || c == '@' || c == '"' || c == '\'';
    }

    public static boolean isTriggerSequence(char lastChar, char prevChar) {
        return isTriggerChar(lastChar)
                || (lastChar == '{' && prevChar == '$')
                || (lastChar == '*' && prevChar == '*')
                || lastChar == '$';
    }

    private static boolean isInsideJsDocAtLineCol(@NonNull Content content, int cursorLine, int cursorCol) {
        int startLine = Math.max(0, cursorLine - 64);
        int openLine = -1;
        int openCol = -1;
        for (int line = cursorLine; line >= startLine; line--) {
            String lineStr = content.getLine(line).toLineString();
            int limit = (line == cursorLine) ? Math.min(cursorCol, lineStr.length()) : lineStr.length();
            int closeIdx = lineStr.lastIndexOf("*/", limit - 1);
            int openIdx = lineStr.lastIndexOf("/**", limit - 1);
            if (openIdx >= 0 && openIdx > closeIdx) {
                if (openIdx + 3 >= lineStr.length()
                        || (lineStr.charAt(openIdx + 3) != '*' && lineStr.charAt(openIdx + 3) != '/')) {
                    openLine = line;
                    openCol = openIdx;
                }
                break;
            }
            if (closeIdx >= 0) {
                return false;
            }
        }
        return openLine >= 0 && openCol >= 0;
    }

    static boolean isInsideJsDocComment(@NonNull String text, int cursor) {
        if (cursor <= 0 || cursor > text.length()) return false;
        int scanFrom = Math.max(0, cursor - 4096);
        int open = text.lastIndexOf("/**", cursor - 1);
        if (open < scanFrom) return false;
        if (open + 3 < text.length()) {
            char fourth = text.charAt(open + 3);
            if (fourth == '/') return false;
            if (fourth == '*' && !(open + 4 < text.length() && text.charAt(open + 4) == '/')) {
                return false;
            }
        }
        int close = text.indexOf("*/", open + 3);
        return close < 0 || close >= cursor;
    }

    public static boolean isPrefixContinuationChar(char c, @Nullable String languageId) {
        return LanguageHub.getInstance().isIdentifierContinuationChar(languageId, c);
    }

    public static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    public static boolean isIdentifierChar(char c, @Nullable String languageId) {
        return isPrefixContinuationChar(c, languageId);
    }

    static boolean isInsideCallArguments(@NonNull String text, int cursor) {
        if (cursor <= 0 || cursor > text.length()) return false;
        int i = cursor - 1;
        int parenDepth = 0;
        int braceDepth = 0;
        boolean inString = false;
        char stringChar = 0;
        int scanned = 0;
        while (i >= 0 && scanned++ < 2000) {
            char c = text.charAt(i);
            if (inString) {
                if (c == stringChar && !isEscaped(text, i)) inString = false;
            } else {
                if (c == '"' || c == '\'' || c == '`') {
                    inString = true;
                    stringChar = c;
                } else if (c == ')') {
                    parenDepth++;
                } else if (c == '(') {
                    if (parenDepth == 0) {
                        int prev = i - 1;
                        while (prev >= 0 && (text.charAt(prev) == ' ' || text.charAt(prev) == '\t')) prev--;
                        return prev < 0 || text.charAt(prev) != ']';
                    }
                    parenDepth--;
                } else if (c == '}') {
                    braceDepth++;
                } else if (c == '{') {
                    if (braceDepth > 0) braceDepth--;
                    else if (parenDepth == 0) return false;
                } else if (c == ';' && parenDepth == 0) {
                    return false;
                }
            }
            i--;
        }
        return false;
    }

    static boolean isInsideFunctionDefinition(@NonNull String text, int cursor) {
        if (cursor <= 0 || cursor > text.length()) return false;
        int forward = cursor;
        while (forward < text.length() && forward - cursor < 500) {
            char c = text.charAt(forward);
            if (Character.isWhitespace(c) || Character.isLetterOrDigit(c) || c == '_' || c == '$') forward++;
            else if (c == '=' && forward + 1 < text.length() && text.charAt(forward + 1) == '>') return true;
            else break;
        }
        int i = cursor - 1;
        int parenDepth = 0;
        int braceDepth = 0;
        boolean inString = false;
        char stringChar = 0;
        int scanned = 0;
        while (i >= 0 && scanned++ < 2000) {
            char c = text.charAt(i);
            if (inString) {
                if (c == stringChar && !isEscaped(text, i)) inString = false;
            } else if (c == '"' || c == '\'' || c == '`') {
                inString = true;
                stringChar = c;
            } else if (c == ')') {
                parenDepth++;
            } else if (c == '(') {
                if (parenDepth == 0) return isOpeningParenFunctionHeader(text, cursor, i);
                parenDepth--;
            } else if (c == '}') {
                braceDepth++;
            } else if (c == '{') {
                if (braceDepth > 0) braceDepth--;
                else if (parenDepth == 0) return false;
            } else if (c == '>' && parenDepth == 0 && braceDepth == 0 && i > 0 && text.charAt(i - 1) == '=') {
                // Past `=>` means we are inside the arrow function body, not its parameter header.
                return false;
            } else if (c == ';' && parenDepth == 0) {
                return false;
            }
            i--;
        }
        return false;
    }

    private static boolean isOpeningParenFunctionHeader(@NonNull String text, int cursor, int openParenIndex) {
        int j = openParenIndex - 1;
        while (j >= 0 && Character.isWhitespace(text.charAt(j))) j--;
        if (j < 0) return false;

        int fwd = cursor;
        while (fwd < text.length() && fwd - cursor < 500) {
            char fc = text.charAt(fwd);
            if (Character.isWhitespace(fc) || Character.isLetterOrDigit(fc) || fc == ',' || fc == ')'
                    || fc == ':' || fc == '<' || fc == '>' || fc == '[' || fc == ']' || fc == '_' || fc == '$') {
                if (fc == ')') {
                    int next = fwd + 1;
                    while (next < text.length() && Character.isWhitespace(text.charAt(next))) next++;
                    if (next + 1 < text.length() && text.charAt(next) == '=' && text.charAt(next + 1) == '>') return true;
                    break;
                }
                fwd++;
            } else {
                break;
            }
        }

        int endWord = j + 1;
        while (j >= 0 && isIdentifierChar(text.charAt(j))) j--;
        int startWord = j + 1;
        if (startWord <= endWord) {
            String word = text.substring(startWord, endWord);
            while (j >= 0 && Character.isWhitespace(text.charAt(j))) j--;
            if ("function".equals(word) || "constructor".equals(word) || "catch".equals(word)) return true;
            if (j >= 7) {
                int k = j;
                int endKeyword = k + 1;
                while (k >= 0 && isIdentifierChar(text.charAt(k))) k--;
                if (k + 1 < endKeyword && "function".equals(text.substring(k + 1, endKeyword))) return true;
            }
            return isMethodInsideClassBody(text, startWord, j);
        }
        return false;
    }

    private static boolean isMethodInsideClassBody(@NonNull String text, int startWord, int beforeWordIdx) {
        int tempDepth = 0;
        int classBrace = -1;
        int scan = startWord - 1;
        int budget = 2000;
        while (scan >= 0 && budget-- > 0) {
            char sc = text.charAt(scan);
            if (sc == '}') tempDepth++;
            else if (sc == '{') {
                if (tempDepth == 0) {
                    classBrace = scan;
                    break;
                }
                tempDepth--;
            }
            scan--;
        }
        if (classBrace == -1 || beforeWordIdx < 0) return false;

        int k = classBrace - 1;
        while (k >= 0 && Character.isWhitespace(text.charAt(k))) k--;
        if (k < 0) return false;
        char beforeBrace = text.charAt(k);
        // A method/if/try/block opening brace cannot belong directly to a class body header.
        if (beforeBrace == ')' || beforeBrace == '=' || beforeBrace == ':' || beforeBrace == ','
                || beforeBrace == '(' || beforeBrace == '[' || (beforeBrace == '>' && k > 0 && text.charAt(k - 1) == '=')) {
            return false;
        }
        if (isIdentifierChar(beforeBrace)) {
            int kwEnd = k + 1;
            int kwStart = k;
            while (kwStart >= 0 && isIdentifierChar(text.charAt(kwStart))) kwStart--;
            String wordBeforeBrace = text.substring(kwStart + 1, kwEnd);
            if ("try".equals(wordBeforeBrace) || "else".equals(wordBeforeBrace)
                    || "do".equals(wordBeforeBrace) || "finally".equals(wordBeforeBrace)
                    || "return".equals(wordBeforeBrace)) {
                return false;
            }
        }
        int maxLook = 150;
        boolean foundClass = false;
        int braceSkipDepth = 0;
        while (k >= 0 && maxLook > 0) {
            char sc = text.charAt(k);
            if (sc == '}') braceSkipDepth++;
            else if (sc == '{') {
                if (braceSkipDepth > 0) braceSkipDepth--;
                else break;
            } else if (braceSkipDepth == 0 && (sc == ';' || sc == ')' || (sc == '>' && k > 0 && text.charAt(k - 1) == '='))) {
                break;
            } else if (braceSkipDepth == 0 && k >= 4 && "class".equals(text.substring(k - 4, k + 1))
                    && (k == 4 || !Character.isLetterOrDigit(text.charAt(k - 5)))
                    && (k == text.length() - 1 || !Character.isLetterOrDigit(text.charAt(k + 1)))) {
                foundClass = true;
                break;
            }
            k--;
            if (braceSkipDepth == 0) maxLook--;
        }
        if (!foundClass || !looksLikeClassBody(text, classBrace + 1, startWord)) return false;

        char beforeName = text.charAt(beforeWordIdx);
        if (beforeName == '{' || beforeName == '}' || beforeName == ';') return true;
        int m = beforeWordIdx;
        int endMod = m + 1;
        while (m >= 0 && isIdentifierChar(text.charAt(m))) m--;
        if (m + 1 < endMod) {
            String mod = text.substring(m + 1, endMod);
            if ("static".equals(mod) || "async".equals(mod) || "get".equals(mod) || "set".equals(mod)
                    || "public".equals(mod) || "private".equals(mod) || "protected".equals(mod) || "readonly".equals(mod)) {
                return true;
            }
        }
        return beforeName == '/' || beforeName == '*';
    }

    private static boolean looksLikeClassBody(@NonNull String text, int startIdx, int endIdx) {
        int checkDepth = 0;
        boolean inStr = false;
        char strCh = 0;
        for (int ci = startIdx; ci < endIdx && ci < text.length(); ci++) {
            char ch = text.charAt(ci);
            if (inStr) {
                if (ch == strCh) inStr = false;
            } else if (ch == '"' || ch == '\'' || ch == '`') {
                inStr = true;
                strCh = ch;
            } else if (ch == '(' || ch == '[' || ch == '{') {
                checkDepth++;
            } else if (ch == ')' || ch == ']' || ch == '}') {
                checkDepth--;
            } else if (ch == ':' && checkDepth == 0) {
                boolean foundSemicolon = false;
                int laDepth = 0;
                for (int la = ci + 1; la < endIdx && la < text.length(); la++) {
                    char lc = text.charAt(la);
                    if (lc == '(' || lc == '[' || lc == '{') laDepth++;
                    else if (lc == ')' || lc == ']' || lc == '}') laDepth--;
                    else if (lc == ';' && laDepth == 0) {
                        foundSemicolon = true;
                        break;
                    } else if (lc == ',' && laDepth == 0) {
                        break;
                    }
                }
                if (!foundSemicolon) return false;
            }
        }
        return true;
    }

    private static boolean isEscaped(@NonNull String text, int index) {
        int backslashes = 0;
        for (int k = index - 1; k >= 0 && text.charAt(k) == '\\'; k--) backslashes++;
        return backslashes % 2 != 0;
    }
}
