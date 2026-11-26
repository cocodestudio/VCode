package com.cocode.vcode.ide.core.lsp;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.concurrency.DebouncedJob;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticLane;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentChangeListener;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.CompletionItemKind;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.lsp.servers.JsSignatureParser;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bridges {@link EditorHost} to the in-process {@link LanguageServiceFacade}.
 *
 * <h3>Responsibilities</h3>
 * <ul>
 *   <li>Listens to text changes via {@link ContentChangeListener}.</li>
 *   <li>Debounces rapid keystrokes across fast (100 ms) and slow (300 ms) diagnostic lanes.</li>
 *   <li>Builds a {@link TextSnapshot} snapshot from the editor's current text on every change.</li>
 *   <li>Feeds merged diagnostic results to {@link EditorHost#applyDiagnostics(List)}.</li>
 *   <li>Exposes async methods for completion, definition, references, and signature help
 *       that callers can invoke directly (e.g., from a long-press context menu).</li>
 * </ul>
 *
 * <h3>Lifecycle</h3>
 * <ol>
 *   <li>Construct once and call {@link #attach(EditorHost)} when a file is loaded.</li>
 *   <li>Call {@link #detach()} when the file is closed or the editor is destroyed.</li>
 * </ol>
 *
 * <h3>Thread safety</h3>
 * All methods must be called on the Android main thread. The bridge posts debounced
 * work via {@link Handler} and receives all LSP callbacks on the main thread via
 * {@link LspCallback}.
 */
public class LspEditorBridge {

    private static final long COMPLETION_DEBOUNCE_MS = 100L;
    /**
     * Tracks whether the one-time incremental project index scan has been started
     * for the current project session. Reset to {@code false} by {@link #reset()}
     * when the project is closed. This prevents {@link #setFile(File)} from launching
     * a new full index scan on every tab switch, which would wipe live in-memory data.
     */
    private static final java.util.concurrent.atomic.AtomicBoolean hasIndexedProject = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final String JOB_SIGNATURE_HELP = "signature-help";
    private static final String JOB_CHANGE_SYNC = "change-sync";
    private static final String JOB_PROJECT_INDEX = "project-index";
    private static final String JOB_COMPLETION = "completion";
    private static final String JOB_DIAG_FAST = "diag-fast";
    private static final String JOB_DIAG_SLOW = "diag-slow";
    private static final String JOB_SYNC_WATCHDOG = "sync-watchdog";
    private final DebouncedJob<String> debouncedJobs = new DebouncedJob<>(IdeScheduler.Lane.UI);
    /**
     * Monotonically increasing document version counter — invalidates stale responses.
     */
    final AtomicInteger docVersion = new AtomicInteger(0);
    private EditorHost editor;
    private File currentFile;
    private FileType fileType;
    /**
     * Whether the bridge is actively connected to an editor instance.
     */
    private boolean attached = false;
    private boolean diagnosticsEnabled = true;
    private EditorBridgeCallback editorCallback;
    /**
     * Active cancellation tokens for ongoing background diagnostic and completion jobs.
     * Cancelled instantly on every keystroke to abort stale worker tasks without CPU churn.
     */
    private volatile CancellationToken activeFastDiagnosticToken;
    private volatile CancellationToken activeSlowDiagnosticToken;
    private volatile CancellationToken activeCompletionToken;
    private final Runnable fastDiagnosticRunnable = () -> performLaneDiagnostics(DiagnosticLane.FAST);
    private final Runnable slowDiagnosticRunnable = () -> performLaneDiagnostics(DiagnosticLane.SLOW);
    private final Runnable updateProjectIndexRunnable = this::updateProjectIndex;
    private static final long PROJECT_INDEX_DEBOUNCE_MS = 150L;
    private static final long CHANGE_SYNC_DEBOUNCE_MS = 75L;
    private int lastSyncedVersion = -1;
    private volatile long lastFlushedContentVersion = -1L;
    private final Runnable changeSyncRunnable = this::performChangeSync;
    /**
     * True from the moment {@link #setFile(File)} switches {@code currentFile} until
     * {@link #textLoadListener} reports the load complete. {@link CodeEditText#setText}
     * (which loads the new file's actual text into the editor) runs AFTER
     * {@link #setFile(File)} returns and does so asynchronously — so {@code editor.getText()}
     * still holds the PREVIOUS file's content for a window after the switch. Note this can
     * NOT be detected via {@code OnContentChangeListener}: {@code setText()} is a bulk load
     * that bypasses the insert/delete edit path that listener is wired to, so it never fires
     * for a file open. While this flag is set, {@link #buildSnapshot()}'s (uri, text) pairing
     * cannot be trusted, so diagnostics are withheld. {@link #textLoadListener} clears the
     * flag when the load actually completes and triggers the deferred diagnostic pass.
     */
    private boolean contentSyncPending = false;
    /**
     * True when the current language has a registered LSP server.
     * When true, the legacy autocomplete engine in {@link CodeEditText} is suppressed
     * and all completions flow exclusively through the LSP pipeline.
     */
    private boolean hasLspServer = false;
    private boolean lastActionWasTextChange = false;
    private PathAutoCompleteEngine pathEngine;
    private final Runnable completionRunnable = this::performCompletion;

    // Cached snapshot of the active document to eliminate redundant String allocations
    private final Object snapshotCacheLock = new Object();
    private volatile TextSnapshot cachedSnapshotDoc = null;
    private volatile int lastSnapshotVersion = -1;
    private volatile long lastSnapshotContentVersion = -1L;
    private volatile String lastSnapshotUri = null;

    /**
     * Fires when {@link EditorHost#setText} finishes loading new content into the editor.
     * Used to detect the moment a file switch's content has landed (see
     * {@link #contentSyncPending}) and to run the diagnostic pass that {@link #setFile(File)}
     * had to defer, once {@code editor.getText()} matches {@code currentFile}.
     */
    private final EditorHost.TextLoadListener textLoadListener = isLoading -> {
        if (isLoading) return;
        // Bulk loads bump Content.version without touching docVersion, so drop any cached snapshot
        invalidateSnapshotCache();
        if (!contentSyncPending) return;
        contentSyncPending = false;
        if (!attached || editor == null) return;
        streamDidOpen();
        scheduleInitialDiagnosticPasses();
    };

    // -------------------------------------------------------------------------
    // Debounce runnables — cancelled and rescheduled on every keystroke
    // -------------------------------------------------------------------------
    private final Runnable signatureHelpRunnable = this::performSignatureHelp;
    private final Runnable cursorChangeListener = () -> {
        if (!attached || editor == null) return;
        lastActionWasTextChange = false;
        debouncedJobs.cancel(JOB_SIGNATURE_HELP);
        debouncedJobs.schedule(JOB_SIGNATURE_HELP, COMPLETION_DEBOUNCE_MS, signatureHelpRunnable);
    };

    private final DocumentStore.DocumentListener documentStoreListener = new DocumentStore.DocumentListener() {
        @Override
        public void onDocumentRenamed(@NonNull String oldUri, @NonNull TextSnapshot newSnapshot) {
            handleDocumentRenamed(oldUri, newSnapshot);
        }
    };

    private void handleDocumentRenamed(@NonNull String oldUri, @NonNull TextSnapshot newSnapshot) {
        if (currentFile == null) return;
        String normCurrent = UriNormalizer.normalize(currentFile.getAbsolutePath());
        if (normCurrent != null && normCurrent.equals(oldUri)) {
            String newUri = newSnapshot.getUri();
            String cleanPath = newUri.startsWith("file://") ? newUri.substring(7) : newUri;
            File newFile = new File(cleanPath);
            currentFile = newFile;
            invalidateSnapshotCache();
            if (editor != null) {
                if (IdeScheduler.getInstance().isMainThread()) {
                    editor.setCurrentFile(newFile);
                } else {
                    IdeScheduler.getInstance().runOnUi(() -> {
                        if (editor != null && currentFile != null && currentFile.equals(newFile)) {
                            editor.setCurrentFile(newFile);
                        }
                    });
                }
            }
        }
    }



    /**
     * Called only when the entire project session is closed (different from tab close).
     */
    public static void resetProjectSession() {
        hasIndexedProject.set(false);
    }

    private static boolean isInsideCallArguments(String text, int cursor) {
        if (cursor <= 0 || cursor > text.length()) return false;
        int i = cursor - 1;
        int parenDepth = 0;
        int braceDepth = 0;
        boolean inString = false;
        char stringChar = 0;
        int maxDepth = 2000;
        int scanned = 0;

        while (i >= 0 && scanned < maxDepth) {
            scanned++;
            char c = text.charAt(i);

            if (inString) {
                if (c == stringChar) {
                    int backslashes = 0;
                    int k = i - 1;
                    while (k >= 0 && text.charAt(k) == '\\') {
                        backslashes++;
                        k--;
                    }
                    if (backslashes % 2 == 0) {
                        inString = false;
                    }
                }
            } else {
                if (c == '"' || c == '\'' || c == '`') {
                    inString = true;
                    stringChar = c;
                } else if (c == ')') {
                    parenDepth++;
                } else if (c == '(') {
                    if (parenDepth == 0) {
                        int prev = i - 1;
                        while (prev >= 0 && (text.charAt(prev) == ' ' || text.charAt(prev) == '\t')) {
                            prev--;
                        }
                        if (prev >= 0 && text.charAt(prev) == ']') {
                            return false;
                        }
                        return true;
                    }
                    parenDepth--;
                } else if (c == '}') {
                    braceDepth++;
                } else if (c == '{') {
                    if (braceDepth > 0) {
                        braceDepth--;
                    } else if (parenDepth == 0) {
                        return false;
                    }
                } else if (c == ';') {
                    if (parenDepth == 0) {
                        return false;
                    }
                }
            }
            i--;
        }
        return false;
    }

    private static boolean isInsideFunctionDefinition(String text, int cursor) {
        if (cursor <= 0 || cursor > text.length()) return false;

        // Check for single-arg arrow function (no parens) e.g. `const fn = x =>`
        int forward = cursor;
        while (forward < text.length() && forward - cursor < 500) {
            char c = text.charAt(forward);
            if (Character.isWhitespace(c) || Character.isLetterOrDigit(c) || c == '_' || c == '$') {
                forward++;
            } else if (c == '=' && forward + 1 < text.length() && text.charAt(forward + 1) == '>') {
                return true;
            } else {
                break;
            }
        }

        int i = cursor - 1;
        int parenDepth = 0;
        int braceDepth = 0;
        boolean inString = false;
        char stringChar = 0;
        int maxDepth = 2000;
        int scanned = 0;

        while (i >= 0 && scanned < maxDepth) {
            scanned++;
            char c = text.charAt(i);
            if (inString) {
                if (c == stringChar) {
                    int backslashes = 0;
                    int k = i - 1;
                    while (k >= 0 && text.charAt(k) == '\\') {
                        backslashes++;
                        k--;
                    }
                    if (backslashes % 2 == 0) inString = false;
                }
            } else {
                if (c == '"' || c == '\'' || c == '`') {
                    inString = true;
                    stringChar = c;
                } else if (c == ')') {
                    parenDepth++;
                } else if (c == '(') {
                    if (parenDepth == 0) {
                        // Found the opening parenthesis. Now check what precedes it.
                        int j = i - 1;
                        while (j >= 0 && Character.isWhitespace(text.charAt(j))) j--;
                        if (j < 0) return false;

                        // Check if it's an arrow function: `(...) =>`
                        int fwd = cursor;
                        while (fwd < text.length() && fwd - cursor < 500) {
                            char fc = text.charAt(fwd);
                            if (Character.isWhitespace(fc) || Character.isLetterOrDigit(fc) ||
                                    fc == ',' || fc == ')' || fc == ':' || fc == '<' || fc == '>' || fc == '[' || fc == ']' || fc == '_' || fc == '$') {
                                if (fc == ')') {
                                    int next = fwd + 1;
                                    while (next < text.length() && Character.isWhitespace(text.charAt(next)))
                                        next++;
                                    if (next + 1 < text.length() && text.charAt(next) == '=' && text.charAt(next + 1) == '>') {
                                        return true;
                                    }
                                    break;
                                }
                                fwd++;
                            } else {
                                break;
                            }
                        }

                        // Check for standard function: `function foo(` or `class A { constructor(` or `foo(` in a class
                        int endWord = j + 1;
                        while (j >= 0 && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '_' || text.charAt(j) == '$'))
                            j--;
                        int startWord = j + 1;
                        if (startWord <= endWord) {
                            String word = text.substring(startWord, endWord);
                            while (j >= 0 && Character.isWhitespace(text.charAt(j))) j--;

                            if (word.equals("function") || word.equals("constructor") || word.equals("catch")) {
                                return true;
                            }

                            // Check if preceded by "function" (e.g. `function foo(`)
                            if (j >= 7) {
                                int k = j;
                                int endKeyword = k + 1;
                                while (k >= 0 && (Character.isLetterOrDigit(text.charAt(k)) || text.charAt(k) == '_' || text.charAt(k) == '$'))
                                    k--;
                                int startKeyword = k + 1;
                                if (startKeyword < endKeyword) {
                                    String keyword = text.substring(startKeyword, endKeyword);
                                    if (keyword.equals("function")) {
                                        return true;
                                    }
                                }
                            }

                            // Check for class methods by finding the enclosing '{' and tracing back to 'class'
                            int tempDepth = 0;
                            int classBrace = -1;
                            int scanIndex = startWord - 1;
                            int braceLookDepth = 2000;
                            while (scanIndex >= 0 && braceLookDepth-- > 0) {
                                char sc = text.charAt(scanIndex);
                                if (sc == '}') {
                                    tempDepth++;
                                } else if (sc == '{') {
                                    if (tempDepth == 0) {
                                        classBrace = scanIndex;
                                        break;
                                    }
                                    tempDepth--;
                                }
                                scanIndex--;
                            }

                            if (classBrace != -1) {
                                int k = classBrace - 1;
                                int maxLook = 150;
                                boolean foundClass = false;
                                int braceSkipDepth = 0;
                                while (k >= 0 && maxLook > 0) {
                                    char sc = text.charAt(k);
                                    if (sc == '}') {
                                        braceSkipDepth++;
                                    } else if (sc == '{') {
                                        if (braceSkipDepth > 0) {
                                            braceSkipDepth--;
                                        } else {
                                            break; // Hit an unmatched '{' — went too far
                                        }
                                    } else if (sc == ';' && braceSkipDepth == 0) {
                                        break; // Statement boundary outside any brace pair
                                    } else if (braceSkipDepth == 0 && k >= 4 &&
                                            text.substring(k - 4, k + 1).equals("class") &&
                                            (k == 4 || !Character.isLetterOrDigit(text.charAt(k - 5))) &&
                                            (k == text.length() - 1 || !Character.isLetterOrDigit(text.charAt(k + 1)))) {
                                        foundClass = true;
                                        break;
                                    }
                                    k--;
                                    // Only spend the lookback budget on chars OUTSIDE skipped brace
                                    // pairs (method bodies). Otherwise a class with a couple of
                                    // sibling methods before the current one burns through maxLook
                                    // while skipping their bodies and never reaches the `class`
                                    // keyword, incorrectly reporting foundClass = false.
                                    if (braceSkipDepth == 0) maxLook--;
                                }

                                if (foundClass && j >= 0) {
                                    // Extra guard: ensure the context looks like a class body, not an object literal.
                                    // In a class body, the first non-whitespace after '{' should be a modifier, method name,
                                    // or '#'. In an object literal, a property is always followed by ':' or '('.
                                    // We verify: at no point between classBrace+1 and startWord does a bare ':' appear
                                    // at depth 0 (outside of nested parens/braces/strings). If it does, it's object literal.
                                    boolean looksLikeClassBody = true;
                                    int checkDepth = 0;
                                    boolean inStr = false;
                                    char strCh = 0;
                                    for (int ci = classBrace + 1; ci < startWord && ci < text.length(); ci++) {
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
                                            // A bare ':' can be either:
                                            //   - Object literal property separator: { key: value, ... }
                                            //   - TypeScript type annotation: class { prop: Type; method() }
                                            // Distinguish by checking if a ';' appears before the next unbalanced ','
                                            // If yes: it's a TS type annotation — don't disqualify.
                                            // If no: it's an object literal separator — disqualify.
                                            boolean foundSemicolon = false;
                                            int lookahead = ci + 1;
                                            int laDepth = 0;
                                            while (lookahead < startWord && lookahead < text.length()) {
                                                char lc = text.charAt(lookahead);
                                                if (lc == '(' || lc == '[' || lc == '{') laDepth++;
                                                else if (lc == ')' || lc == ']' || lc == '}')
                                                    laDepth--;
                                                else if (lc == ';' && laDepth == 0) {
                                                    foundSemicolon = true;
                                                    break;
                                                } else if (lc == ',' && laDepth == 0)
                                                    break; // object literal separator
                                                lookahead++;
                                            }
                                            if (!foundSemicolon) {
                                                looksLikeClassBody = false;
                                                break;
                                            }
                                            // else: it's a type annotation — continue scanning
                                        }
                                    }

                                    if (!looksLikeClassBody) {
                                        return false; // object literal, not a class body
                                    }

                                    char beforeName = text.charAt(j);
                                    if (beforeName == '{' || beforeName == '}' || beforeName == ';') {
                                        return true;
                                    }

                                    // Modifiers (static, async, get, set, etc.)
                                    int m = j;
                                    int endMod = m + 1;
                                    while (m >= 0 && (Character.isLetterOrDigit(text.charAt(m)) || text.charAt(m) == '_' || text.charAt(m) == '$'))
                                        m--;
                                    int startMod = m + 1;
                                    if (startMod < endMod) {
                                        String mod = text.substring(startMod, endMod);
                                        if (mod.equals("static") || mod.equals("async") || mod.equals("get") || mod.equals("set") ||
                                                mod.equals("public") || mod.equals("private") || mod.equals("protected") || mod.equals("readonly")) {
                                            return true;
                                        }
                                    }

                                    // Fallback for methods preceded by comments e.g. /* ... */ method()
                                    return beforeName == '/' || beforeName == '*';
                                }
                            }
                        }
                        return false; // Found a `(`, but doesn't look like a definition
                    }
                    parenDepth--;
                } else if (c == '}') {
                    braceDepth++;
                } else if (c == '{') {
                    if (braceDepth > 0) braceDepth--;
                    else if (parenDepth == 0) return false;
                } else if (c == ';') {
                    if (parenDepth == 0) return false;
                }
            }
            i--;
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // ContentChangeListener wired to the editor
    // -------------------------------------------------------------------------

    private static List<CompletionItem> filterForArgumentContext(List<CompletionItem> items) {
        List<CompletionItem> filtered = new ArrayList<>();
        for (CompletionItem item : items) {
            if (item == null) continue;
            CompletionItemKind k = item.getKind();
            if (k == CompletionItemKind.FUNCTION
                    || k == CompletionItemKind.METHOD
                    || k == CompletionItemKind.VARIABLE
                    || k == CompletionItemKind.VALUE
                    || k == CompletionItemKind.TEXT
                    || k == CompletionItemKind.PROPERTY
                    || k == CompletionItemKind.FILE
                    || k == CompletionItemKind.FOLDER
                    || k == CompletionItemKind.REFERENCE) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    private void handleContentMutated() {
        if (!attached || editor == null) return;
        lastActionWasTextChange = true;

        cancelPendingCompletion();

        // Reschedule debounced LSP document change sync
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        debouncedJobs.schedule(JOB_CHANGE_SYNC, CHANGE_SYNC_DEBOUNCE_MS, changeSyncRunnable);

        // Cancel stale workers and reschedule fast (100 ms) and slow (300 ms) diagnostic lanes
        rescheduleDebouncedDiagnosticPasses();

        // Reschedule debounced in-memory live-buffer symbol update (150ms, zero disk segment writes)
        debouncedJobs.cancel(JOB_PROJECT_INDEX);
        debouncedJobs.schedule(JOB_PROJECT_INDEX, PROJECT_INDEX_DEBOUNCE_MS, updateProjectIndexRunnable);

        // Suppress completion and signature popups during automated edits, undo/redo, or highlight passes
        if (editor.isProgrammaticChange() || editor.isUndoRedoActive() || editor.isApplyingHighlight()) {
            cancelPendingCompletion();
            debouncedJobs.cancel(JOB_SIGNATURE_HELP);
            editor.dismissAutoCompletePopup();
            editor.dismissSignatureHint();
            return;
        }

        if (editor.isInsertingCompletion()) {
            cancelPendingCompletion();
            editor.dismissAutoCompletePopup();
        } else if (editor.isAutoClosing()) {
            // Keep pending completion alive when auto-closing inserts a closing delimiter behind the caret
            scheduleCompletion();
        } else if (editor.isDeletingText() && !editor.wasAutoCompleteVisibleBeforeDelete()) {
            // On deletion, only keep completions active if the popup was already visible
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
                    final FileType ft = (editor.getFileType() != null)
                            ? editor.getFileType()
                            : (currentFile != null ? FileType.fromExtension(currentFile.getName()) : FileType.TEXT);
                    final String langId = ft != null ? ft.getLspLanguageId() : null;
                    if (isPrefixContinuationChar(lastChar, langId) && !isTemplateDollar) {
                        editor.refilterAutoCompletePopup();
                    }
                }
            }
            scheduleCompletion();
        }

        debouncedJobs.cancel(JOB_SIGNATURE_HELP);
        debouncedJobs.schedule(JOB_SIGNATURE_HELP, COMPLETION_DEBOUNCE_MS, signatureHelpRunnable);
    }

    private void editorCallbackReport(List<Problem> problems) {
        if (editorCallback != null && currentFile != null) {
            editorCallback.reportProblems(currentFile, problems);
        }
    }

    private final ContentChangeListener rawContentListener = new ContentChangeListener() {
        @Override
        public void onInsert(int line, int column, CharSequence inserted) {
            if (!attached || editor == null || currentFile == null) return;
            if (contentSyncPending || editor.isSettingText() || editor.isReloadingExternalContent()) return;
            cancelPendingDiagnostics();
            int newVersion = docVersion.incrementAndGet();
            LspPosition pos = new LspPosition(line, column);
            LspRange range = new LspRange(pos, pos);
            String text = (inserted != null) ? inserted.toString() : "";
            LanguageServiceFacade.getInstance().didChange(currentFile.getAbsolutePath(), newVersion, range, 0, text);
            invalidateSnapshotCache();

            int startLine1Based = line + 1;
            int startCol1Based = column + 1;
            int newlines = 0;
            int lastNewlineIdx = -1;
            if (inserted != null) {
                for (int i = 0; i < inserted.length(); i++) {
                    if (inserted.charAt(i) == '\n') {
                        newlines++;
                        lastNewlineIdx = i;
                    }
                }
            }
            int lineDelta = newlines;
            int colDelta;
            if (newlines == 0) {
                colDelta = (inserted != null) ? inserted.length() : 0;
            } else {
                int charsAfterLastNewline = inserted.length() - (lastNewlineIdx + 1);
                colDelta = (1 + charsAfterLastNewline) - startCol1Based;
            }
            DiagnosticEngine.shiftCachedProblemsOnEdit(currentFile.getAbsolutePath(), startLine1Based, startCol1Based, lineDelta, colDelta);
            List<Problem> shiftedProblems = DiagnosticEngine.getMergedProblems(currentFile.getAbsolutePath());
            editor.applyDiagnostics(shiftedProblems);

            handleContentMutated();
        }

        @Override
        public void onDelete(int startLine, int startColumn, int endLine, int endColumn) {
            if (!attached || editor == null || currentFile == null) return;
            if (contentSyncPending || editor.isSettingText() || editor.isReloadingExternalContent()) return;
            cancelPendingDiagnostics();
            int newVersion = docVersion.incrementAndGet();
            LspPosition start = new LspPosition(startLine, startColumn);
            LspPosition end = new LspPosition(endLine, endColumn);
            LspRange range = new LspRange(start, end);
            LanguageServiceFacade.getInstance().didChange(currentFile.getAbsolutePath(), newVersion, range, 0, "");
            invalidateSnapshotCache();

            int startLine1Based = startLine + 1;
            int startCol1Based = startColumn + 1;
            int lineDelta = -(endLine - startLine);
            int colDelta;
            if (lineDelta == 0) {
                colDelta = -(endColumn - startColumn);
            } else {
                colDelta = (startColumn + 1) - (endColumn + 1);
            }
            DiagnosticEngine.shiftCachedProblemsOnEdit(currentFile.getAbsolutePath(), startLine1Based, startCol1Based, lineDelta, colDelta);
            List<Problem> shiftedProblems = DiagnosticEngine.getMergedProblems(currentFile.getAbsolutePath());
            editor.applyDiagnostics(shiftedProblems);

            handleContentMutated();
        }

        @Override
        public void onReplace(int startLine, int startColumn,
                              int endLine, int endColumn,
                              int deletedLength, CharSequence inserted) {
            if (!attached || editor == null || currentFile == null) return;
            if (contentSyncPending || editor.isSettingText() || editor.isReloadingExternalContent()) return;
            cancelPendingDiagnostics();
            int newVersion = docVersion.incrementAndGet();
            LspPosition start = new LspPosition(startLine, startColumn);
            LspPosition end = new LspPosition(endLine, endColumn);
            LspRange range = new LspRange(start, end);
            String text = (inserted != null) ? inserted.toString() : "";
            LanguageServiceFacade.getInstance().didChange(currentFile.getAbsolutePath(), newVersion, range, deletedLength, text);
            invalidateSnapshotCache();

            int startLine1Based = startLine + 1;
            int startCol1Based = startColumn + 1;
            int delLineDelta = -(endLine - startLine);
            int delColDelta;
            if (delLineDelta == 0) {
                delColDelta = -(endColumn - startColumn);
            } else {
                delColDelta = (startColumn + 1) - (endColumn + 1);
            }
            DiagnosticEngine.shiftCachedProblemsOnEdit(currentFile.getAbsolutePath(), startLine1Based, startCol1Based, delLineDelta, delColDelta);

            if (inserted != null && inserted.length() > 0) {
                int newlines = 0;
                int lastNewlineIdx = -1;
                for (int i = 0; i < inserted.length(); i++) {
                    if (inserted.charAt(i) == '\n') {
                        newlines++;
                        lastNewlineIdx = i;
                    }
                }
                int insLineDelta = newlines;
                int insColDelta;
                if (newlines == 0) {
                    insColDelta = inserted.length();
                } else {
                    int charsAfterLastNewline = inserted.length() - (lastNewlineIdx + 1);
                    insColDelta = (1 + charsAfterLastNewline) - startCol1Based;
                }
                DiagnosticEngine.shiftCachedProblemsOnEdit(currentFile.getAbsolutePath(), startLine1Based, startCol1Based, insLineDelta, insColDelta);
            }

            List<Problem> shiftedProblems = DiagnosticEngine.getMergedProblems(currentFile.getAbsolutePath());
            editor.applyDiagnostics(shiftedProblems);

            handleContentMutated();
        }
    };

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Debounces keystroke-triggered completion requests through the unified bridge pipeline.
     * Trigger characters (., :, <, /, @, ${) dispatch immediately with 0ms debounce.
     */
    public void scheduleCompletion() {
        scheduleCompletion(-1L);
    }

    /**
     * Dispatches completion requests with a custom debounce or auto-detected trigger bypass.
     */
    public void scheduleCompletion(long customDebounceMs) {
        if (!attached || editor == null) return;
        debouncedJobs.cancel(JOB_COMPLETION);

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
                boolean isTrigger = isTriggerSequence(lastChar, prevChar);
                if (isTrigger && lastChar == '$' && editor.isAutoCompletePopupShowing()) {
                    boolean isTemplateTrigger = (prevChar == '`')
                            || (col < lineLen && content.charAt(cursorLine, col) == '{');
                    if (!isTemplateTrigger) {
                        isTrigger = false;
                    }
                }
                if (isTrigger) {
                    delay = 0L;
                } else {
                    delay = COMPLETION_DEBOUNCE_MS;
                }
            } else {
                delay = COMPLETION_DEBOUNCE_MS;
            }
        }

        debouncedJobs.schedule(JOB_COMPLETION, delay, completionRunnable);
    }

    /**
     * Cancels any queued or in-flight completion request immediately.
     */
    public void cancelPendingCompletion() {
        debouncedJobs.cancel(JOB_COMPLETION);
        if (activeCompletionToken != null) {
            activeCompletionToken.cancel();
            activeCompletionToken = null;
        }
    }

    /**
     * Checks if the character is an immediate completion trigger bypassing debounce.
     */
    public static boolean isTriggerChar(char c) {
        return c == '.' || c == ':' || c == '<' || c == '/' || c == '@' || c == '"' || c == '\'';
    }

    /**
     * Checks if the trailing character sequence is an immediate trigger bypassing debounce.
     */
    public static boolean isTriggerSequence(char lastChar, char prevChar) {
        return isTriggerChar(lastChar) || (lastChar == '{' && prevChar == '$') || lastChar == '$';
    }

    /**
     * Language-aware prefix continuation check. Supports digits, underscores, hyphens,
     * colons (for HTML/XML), and currency symbols where appropriate.
     */
    public static boolean isPrefixContinuationChar(char c, @Nullable String languageId) {
        return LanguageHub.getInstance().isIdentifierContinuationChar(languageId, c);
    }

    /**
     * Checks if the character is a standard identifier character.
     */
    public static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    /**
     * Language-aware identifier character check. Permits hyphens for CSS/SCSS/HTML.
     */
    public static boolean isIdentifierChar(char c, @Nullable String languageId) {
        return isPrefixContinuationChar(c, languageId);
    }

    public void setEditorCallback(EditorBridgeCallback callback) {
        this.editorCallback = callback;
    }

    public boolean isLspActive() {
        return hasLspServer;
    }

    /**
     * Attaches this bridge to the given editor instance and file.
     * Safe to call multiple times — detaches from the previous editor first.
     *
     * @param codeEditor the editor host to observe
     */
    public void attach(EditorHost codeEditor) {
        detach();
        this.editor = codeEditor;
        this.fileType = codeEditor.getFileType();
        this.attached = true;
        this.pathEngine = new PathAutoCompleteEngine(codeEditor.getContext());
        codeEditor.setLspBridge(this);
        if (codeEditor.getContent() != null) {
            codeEditor.getContent().addChangeListener(rawContentListener);
        }
        codeEditor.addCursorChangeListener(cursorChangeListener);
        codeEditor.addTextLoadListener(textLoadListener);
        DocumentStore.getInstance().addListener(documentStoreListener);
        // Pass the application context so language services can load JSON assets (keywords, etc.)
        LanguageHub.getInstance().initialize(codeEditor.getContext());
    }

    public void setDiagnosticsEnabled(boolean enabled) {
        this.diagnosticsEnabled = enabled;
        if (!enabled) {
            cancelPendingDiagnostics();
            if (currentFile != null) {
                DiagnosticEngine.clearLaneCache(currentFile.getAbsolutePath());
            }
            if (editor != null) editor.applyDiagnostics(Collections.emptyList());
            if (editorCallback != null && currentFile != null) {
                editorCallback.reportProblems(currentFile, Collections.emptyList());
            }
        }
    }

    /**
     * Sets the file currently open in the editor.
     * Must be called after {@link #attach(CodeEditText)} whenever a new file is loaded.
     *
     * @param file the open file (used as the document URI)
     */
    public void setFile(File file) {
        File previousFile = this.currentFile;

        // Flush the previous file's latest in-memory snapshot and persist its binary segment on tab switch
        if (previousFile != null) {
            final int prevVersion = docVersion.incrementAndGet();
            final File prevFile = previousFile;
            final Content prevContent = editor != null ? editor.getContent() : null;
            final Content.ContentSnapshot prevSnap = prevContent != null ? prevContent.snapshot() : null;
            final FileType prevFileType = this.fileType;
            final boolean isSwitchingFile = !previousFile.equals(file);
            if (isSwitchingFile) {
                String prevPath = previousFile.getAbsolutePath();
                DiagnosticEngine.clearLaneCache(prevPath);
                LanguageServiceFacade.getInstance().didClose(prevPath);
            }
            if (prevSnap != null || isSwitchingFile) {
                IdeScheduler.getInstance().runOnCompute(() -> {
                    if (prevSnap != null) {
                        TextSnapshot doc = buildSnapshotFromContent(prevSnap, prevVersion, prevFile.getAbsolutePath(), prevFileType, false);
                        if (doc != null) {
                            ProjectIndex.getInstance().updateDocument(doc);
                        }
                    }
                    if (isSwitchingFile) {
                        WorkspaceIndexService.getInstance().flushFileSegmentToDisk(prevFile);
                    }
                });
            }
        }

        // Switch to the new file
        this.currentFile = file;
        this.fileType = editor != null ? editor.getFileType() : fileType;
        invalidateSnapshotCache();
        if (pathEngine != null) {
            pathEngine.setCurrentFile(file);
        }

        // Ensure the new file has an entry in ProjectIndex.
        // We cannot use updateProjectIndex() here because the editor still
        // contains the previous file's text — the caller's editor.setText(newContent)
        // call hasn't happened yet.
        //    Use the existing in-memory document if available, otherwise schedule
        //    a disk read from the incremental scanner.
        if (file != null) {
            String uri = file.getAbsolutePath();
            boolean incrementalWillRun = !hasIndexedProject.get(); // about to be flipped below
            if (!incrementalWillRun && ProjectIndex.getInstance().getDocument(uri) == null) {
                // Only schedule a single-file read when the incremental scan has ALREADY run.
                // If it hasn't run yet, the upcoming indexProjectIncremental() will cover it.
                final File fileRef = file;
                com.cocode.vcode.ide.utils.ExecutorProvider.getInstance().runOnIo(() -> ProjectIndex.getInstance().indexFile(fileRef));
            }
        }

        String languageId = this.fileType != null ? this.fileType.getLspLanguageId() : "plaintext";
        hasLspServer = LanguageServiceFacade.getInstance().hasLanguageSupport(languageId);
        // ONE-TIME incremental project scan per session. Unlike indexProject() this does
        // NOT wipe live in-memory data — it only fills gaps for files not yet opened.
        if (file != null && hasIndexedProject.compareAndSet(false, true)) {
            File projectRoot = com.cocode.vcode.ide.data.repository.ProjectRepository.findProjectRoot(file);
            if (projectRoot == null) projectRoot = file.getParentFile();
            WorkspaceIndexService.getInstance().indexProjectIncremental(projectRoot);
        }
        // Do NOT post an immediate diagnostic pass here. The caller's subsequent
        // editor.setText(newContent) call — which actually loads the new file's text into
        // the editor — runs AFTER this method returns and completes asynchronously, so
        // editor.getText() still holds the PREVIOUS file's content right now — see the
        // ProjectIndex comment above. Posting a diagnostic run here would build a snapshot
        // that pairs the NEW file's URI with the OLD file's text. Instead, mark the switch
        // as pending; textLoadListener fires once that setText() call completes and runs
        // diagnostics immediately at that point (see textLoadListener). Note this can't be
        // detected via contentListener/OnContentChangeListener — setText() is a bulk load
        // that never triggers it (see contentSyncPending).
        cancelPendingDiagnostics();
        this.contentSyncPending = (file != null);
        if (contentSyncPending) {
            final File expectedFile = file;
            // Watchdog fallback: if text loading finishes without a listener event or setText is skipped,
            // ensure contentSyncPending is automatically cleared after 800ms.
            debouncedJobs.schedule(JOB_SYNC_WATCHDOG, 800L, () -> {
                if (contentSyncPending && attached && editor != null && !editor.isSettingText()
                        && expectedFile != null && expectedFile.equals(currentFile)) {
                    contentSyncPending = false;
                    streamDidOpen();
                    scheduleInitialDiagnosticPasses();
                }
            });
        }
    }

    public void clearContentSyncPending() {
        if (!attached || !contentSyncPending) return;
        contentSyncPending = false;
        streamDidOpen();
        scheduleInitialDiagnosticPasses();
    }

    /**
     * Re-synchronizes LSP document version, folding ranges, and diagnostics cleanly after
     * external disk content replaces the buffer in-place (e.g. git checkout, pull, conflict resolve).
     */
    public void onExternalContentReloaded() {
        if (!attached || editor == null || currentFile == null) return;
        contentSyncPending = false;
        cancelPendingCompletion();
        cancelPendingDiagnostics();
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        debouncedJobs.cancel(JOB_PROJECT_INDEX);

        String path = currentFile.getAbsolutePath();
        int storeVersion = DocumentStore.getInstance().getDocumentVersion(path);
        docVersion.updateAndGet(v -> Math.max(v, Math.max(0, storeVersion)) + 1);
        invalidateSnapshotCache();
        DiagnosticEngine.clearLaneCache(path);

        streamDidOpen();
        scheduleInitialDiagnosticPasses();
    }

    /**
     * Cleans up language service state, diagnostic caches, and pending workers when an open file
     * is deleted externally (e.g. branch checkout or reset), without resurrecting the closed
     * document in {@link DocumentStore}.
     */
    public void onExternalFileDeleted() {
        if (!attached || currentFile == null) return;
        contentSyncPending = false;
        cancelPendingCompletion();
        cancelPendingDiagnostics();
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        debouncedJobs.cancel(JOB_PROJECT_INDEX);

        String path = currentFile.getAbsolutePath();
        String normalizedUri = UriNormalizer.normalize(path);
        String targetUri = normalizedUri != null ? normalizedUri : path;
        invalidateSnapshotCache();
        DiagnosticEngine.clearLaneCache(targetUri);
        DiagnosticEngine.clearLaneCache(path);
        LanguageServiceFacade.getInstance().didClose(targetUri);
    }

    /**
     * Cancels any pending 75ms debounced change sync and immediately commits the current
     * {@link CodeEditText} buffer state and incremented document version into {@link DocumentStore}
     * so language servers always inspect the exact keystroke state that triggered a request.
     */
    public void flushPendingChangesSync() {
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        if (editor == null || currentFile == null) {
            return;
        }
        if (contentSyncPending && editor.isSettingText()) {
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            return;
        }
        String normalizedUri = UriNormalizer.normalize(currentFile.getAbsolutePath());
        if (normalizedUri == null) {
            return;
        }

        long currentContentVersion = content.getVersion();
        int currentDocVersion = docVersion.get();
        DocumentStore store = DocumentStore.getInstance();
        TextSnapshot existing = store.getSnapshot(normalizedUri);
        FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        String languageId = resolvedType != null ? resolvedType.getLspLanguageId() : "plaintext";

        boolean hasPendingChange = currentDocVersion > lastSyncedVersion
                || currentContentVersion != lastFlushedContentVersion
                || existing == null
                || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(languageId));

        if (!hasPendingChange) {
            return;
        }

        int committedVersion = docVersion.incrementAndGet();
        Content.ContentSnapshot snap = content.snapshot();

        LanguageServiceFacade.getInstance().didChange(normalizedUri, languageId, committedVersion, snap);

        lastSyncedVersion = committedVersion;
        lastFlushedContentVersion = currentContentVersion;
        invalidateSnapshotCache();
    }

    /**
     * Requests completion items at the current caret position.
     * The result is delivered to the editor's AutoCompletePopup on the main thread.
     *
     * @param callback optional external callback; may be null
     */
    public void requestCompletion(LspCallback<List<CompletionItem>> callback) {
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final LspPosition pos = cursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(Collections.emptyList());
                });
                return;
            }
            ensureDocumentOpen(doc);
            LanguageServiceFacade.getInstance().requestCompletion(doc.getUri(), pos, token, new Callback<List<CompletionItem>>() {
                @Override
                public void onResult(List<CompletionItem> result) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(result != null ? result : Collections.emptyList());
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    /**
     * Resolves the target virtual projected document if the cursor is within an embedded
     * script or style block inside an HTML document.
     */
    private TextSnapshot resolveProjectedDocument(TextSnapshot doc, LspPosition pos) {
        if ((fileType == FileType.HTML || "html".equalsIgnoreCase(doc != null ? doc.getLanguageId() : ""))
                && doc != null) {
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                    HtmlEmbeddedProjector.findEmbeddedRegions(doc.getText());
            int cursorOffset = doc.toOffset(pos != null ? pos : new LspPosition(0, 0));
            HtmlEmbeddedProjector.EmbeddedRegion region =
                    HtmlEmbeddedProjector.getRegionAt(regions, cursorOffset);
            if (region != null) {
                if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                    TextSnapshot virtualCssDoc = HtmlEmbeddedProjector.createVirtualCssSnapshot(doc, regions);
                    if (virtualCssDoc != null) {
                        return virtualCssDoc;
                    }
                } else if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                    TextSnapshot virtualJsDoc = HtmlEmbeddedProjector.createVirtualJsSnapshot(doc, regions);
                    if (virtualJsDoc != null) {
                        return virtualJsDoc;
                    }
                }
            }
        }
        return doc;
    }

    /**
     * Performs a definition jump for the symbol under the caret.
     */
    public void performDefinitionJump(LspCallback<LspLocation> callback) {
        requestDefinition(callback);
    }

    /**
     * Requests the definition location for the symbol under the caret.
     * When inside an embedded HTML &lt;style&gt; or &lt;script&gt; region, routes through virtual projected documents.
     *
     * @param callback delivers the result on the main thread
     */
    public void requestDefinition(LspCallback<LspLocation> callback) {
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final LspPosition pos = cursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError("No document");
                });
                return;
            }
            ensureDocumentOpen(doc);
            TextSnapshot targetDoc = resolveProjectedDocument(doc, pos);
            LanguageServiceFacade.getInstance().requestDefinition(targetDoc, pos, token, new Callback<LspLocation>() {
                @Override
                public void onResult(LspLocation result) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(result);
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    /**
     * Requests all references to the symbol under the caret.
     * When inside an embedded HTML &lt;style&gt; or &lt;script&gt; region, routes through virtual projected documents.
     *
     * @param callback delivers the result list on the main thread
     */
    public void requestReferences(LspCallback<List<LspLocation>> callback) {
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final LspPosition pos = cursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError("No document");
                });
                return;
            }
            ensureDocumentOpen(doc);
            TextSnapshot targetDoc = resolveProjectedDocument(doc, pos);
            LanguageServiceFacade.getInstance().requestReferences(targetDoc, pos, token, new Callback<List<LspLocation>>() {
                @Override
                public void onResult(List<LspLocation> result) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback == null) return;
                    callback.onResult(result != null ? result : Collections.emptyList());
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    // -------------------------------------------------------------------------
    // Private — debounced operations
    // -------------------------------------------------------------------------

    /**
     * Requests all locations of the symbol to be renamed.
     *
     * @param callback delivers the result list on the main thread
     */
    public void requestRename(LspCallback<List<LspLocation>> callback) {
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final LspPosition pos = cursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError("No document");
                });
                return;
            }
            ensureDocumentOpen(doc);
            LanguageServiceFacade.getInstance().requestRename(doc.getUri(), pos, token, new Callback<List<LspLocation>>() {
                @Override
                public void onResult(List<LspLocation> result) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback == null) return;
                    callback.onResult(result != null ? result : Collections.emptyList());
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    /**
     * Performs a rich hover documentation lookup for the symbol under the caret.
     */
    public void performHover(LspCallback<Hover> callback) {
        requestHover(callback);
    }

    /**
     * Requests rich hover documentation for the symbol under the caret.
     * When inside an embedded HTML &lt;style&gt; or &lt;script&gt; region, routes through virtual projected documents.
     *
     * @param callback delivers the result on the main thread
     */
    public void requestHover(LspCallback<Hover> callback) {
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final LspPosition pos = cursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError("No document");
                });
                return;
            }
            ensureDocumentOpen(doc);
            TextSnapshot targetDoc = resolveProjectedDocument(doc, pos);
            LanguageServiceFacade.getInstance().requestHover(targetDoc, pos, token, new Callback<Hover>() {
                @Override
                public void onResult(Hover result) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(result);
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    /**
     * Requests signature help at the current caret position.
     * Typically called when the user types {@code (} or {@code ,}.
     *
     * @param callback delivers the result on the main thread
     */
    public void requestSignatureHelp(LspCallback<SignatureHelp> callback) {
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onResult(null);
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onResult(null);
            return;
        }
        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final LspPosition pos = cursorPosition();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(null);
                });
                return;
            }
            ensureDocumentOpen(doc);
            LanguageServiceFacade.getInstance().requestSignatureHelp(doc.getUri(), pos, token, new Callback<SignatureHelp>() {
                @Override
                public void onResult(SignatureHelp result) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(result);
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    /**
     * Requests formatting for the active document via LSP.
     */
    public void requestFormatting(LspCallback<List<TextEdit>> callback) {
        if (editor == null || currentFile == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        Content content = editor.getContent();
        if (content == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final int tabSize = editor.getTabSize();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(Collections.emptyList());
                });
                return;
            }
            ensureDocumentOpen(doc);
            FormattingOptions options = new FormattingOptions(tabSize, true);
            LanguageServiceFacade.getInstance().requestFormatting(doc.getUri(), options, new Callback<List<TextEdit>>() {
                @Override
                public void onResult(List<TextEdit> edits) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onResult(edits);
                }

                @Override
                public void onError(String errorMessage) {
                    if (requestVersion != docVersion.get() || token.isCancelled()) return;
                    if (callback != null) callback.onError(errorMessage);
                }
            });
        });
    }

    /**
     * Detaches this bridge from the editor, cancelling all pending callbacks.
     * Safe to call even if not attached.
     */
    public void detach() {
        attached = false;
        contentSyncPending = false;
        cancelPendingDiagnostics();
        cancelPendingCompletion();
        debouncedJobs.cancel(JOB_CHANGE_SYNC);
        debouncedJobs.cancel(JOB_SIGNATURE_HELP);
        debouncedJobs.cancel(JOB_PROJECT_INDEX);
        if (editor != null) {
            if (editor.getContent() != null) {
                editor.getContent().removeChangeListener(rawContentListener);
            }
            editor.setLspBridge(null);
            editor.removeCursorChangeListener(cursorChangeListener);
            editor.removeTextLoadListener(textLoadListener);
            editor.dismissSignatureHint();
            editor = null;
        }
        this.pathEngine = null;
        DocumentStore.getInstance().removeListener(documentStoreListener);
        invalidateSnapshotCache();
        // DO NOT clear currentFile here — it is needed by setFile() to detect the previous file
    }

    /**
     * Completely resets the bridge state. Call this when the project is closed.
     */
    public void reset() {
        if (currentFile != null) {
            String uri = currentFile.getAbsolutePath();
            LanguageServiceFacade.getInstance().didClose(uri);
        }
        detach();
        currentFile = null;
        invalidateSnapshotCache();
        // Do NOT reset hasIndexedProject here — it is session-level state shared
        // across all tabs. Only resetProjectSession() should reset it.
    }

    /**
     * Notifies LSP language servers and document manager that the active file was saved to disk.
     */
    public void notifyFileSaved(File savedFile) {
        if (savedFile == null) return;
        String lang = (fileType != null) ? fileType.getLspLanguageId() : "plaintext";
        LanguageServiceFacade.getInstance().didSave(savedFile.getAbsolutePath(), lang);
    }

    private void performChangeSync() {
        if (!attached || editor == null || currentFile == null) return;
        if (contentSyncPending && editor.isSettingText()) return;
        Content content = editor.getContent();
        if (content == null) return;

        String normalizedUri = UriNormalizer.normalize(currentFile.getAbsolutePath());
        if (normalizedUri == null) return;

        long currentContentVersion = content.getVersion();
        int currentDocVersion = docVersion.get();
        DocumentStore store = DocumentStore.getInstance();
        TextSnapshot existing = store.getSnapshot(normalizedUri);
        FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        String languageId = resolvedType != null ? resolvedType.getLspLanguageId() : "plaintext";

        boolean hasPendingChange = currentDocVersion > lastSyncedVersion
                || currentContentVersion != lastFlushedContentVersion
                || existing == null
                || ("plaintext".equals(existing.getLanguageId()) && !"plaintext".equals(languageId));

        if (!hasPendingChange) {
            return;
        }

        int committedVersion = (currentDocVersion > lastSyncedVersion)
                ? currentDocVersion
                : docVersion.incrementAndGet();
        Content.ContentSnapshot snap = content.snapshot();

        LanguageServiceFacade.getInstance().didChange(normalizedUri, languageId, committedVersion, snap);

        lastSyncedVersion = committedVersion;
        lastFlushedContentVersion = currentContentVersion;
        invalidateSnapshotCache();

        String uri = currentFile.getAbsolutePath();
        LanguageServiceFacade.getInstance().requestFoldingRanges(uri, new Callback<List<FoldingRange>>() {
            @Override
            public void onResult(List<FoldingRange> ranges) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (editor != null && attached) {
                        editor.setFoldingRanges(ranges != null ? ranges : Collections.emptyList());
                    }
                });
            }

            @Override
            public void onError(String errorMessage) {
            }
        });
    }

    private static boolean isContentBlank(Content content) {
        int lineCount = content.lineCount();
        for (int line = 0; line < lineCount; line++) {
            int len = content.lineLength(line);
            for (int col = 0; col < len; col++) {
                if (!Character.isWhitespace(content.charAt(line, col))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Ensures {@link DocumentStore} holds an active entry with the resolved non-plaintext
     * {@code languageId} and version for {@code doc}.
     */
    private void ensureDocumentOpen(TextSnapshot doc) {
        if (doc == null) return;
        TextSnapshot existingSnap = DocumentStore.getInstance().getSnapshot(doc.getUri());
        boolean needsOpen = existingSnap == null
                || ("plaintext".equals(existingSnap.getLanguageId()) && !"plaintext".equals(doc.getLanguageId()));
        if (needsOpen) {
            LanguageServiceFacade.getInstance().didOpen(doc.getUri(), doc.getLanguageId(), doc.getVersion(), doc.getText());
        } else if (existingSnap.getVersion() < doc.getVersion()) {
            LanguageServiceFacade.getInstance().didChange(doc.getUri(), doc.getText(), doc.getVersion());
        }
    }

    private void streamDidOpen() {
        if (!attached || editor == null || currentFile == null) return;
        Content content = editor.getContent();
        if (content == null) return;

        final Content.ContentSnapshot contentSnap = content.snapshot();
        final int capturedVersion = docVersion.get();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        lastSyncedVersion = capturedVersion;
        lastFlushedContentVersion = content.getVersion();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (!attached) return;
            if (capturedVersion != docVersion.get()) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && currentFile != null && currentUri.equals(currentFile.getAbsolutePath())) {
                        streamDidOpen();
                    }
                });
                return;
            }
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, capturedVersion, currentUri, resolvedType);
            if (doc == null) return;

            LanguageServiceFacade.getInstance().didOpen(doc.getUri(), doc.getLanguageId(), doc.getVersion(), doc.getText());
            LanguageServiceFacade.getInstance().requestFoldingRanges(doc.getUri(), new Callback<List<FoldingRange>>() {
                @Override
                public void onResult(List<FoldingRange> ranges) {
                    IdeScheduler.getInstance().runOnUi(() -> {
                        if (editor != null && attached) {
                            editor.setFoldingRanges(ranges != null ? ranges : Collections.emptyList());
                        }
                    });
                }

                @Override
                public void onError(String errorMessage) {
                }
            });
        });
    }



    private void cancelPendingDiagnostics() {
        debouncedJobs.cancel(JOB_DIAG_FAST);
        debouncedJobs.cancel(JOB_DIAG_SLOW);
        debouncedJobs.cancel(JOB_SYNC_WATCHDOG);
        if (activeFastDiagnosticToken != null) {
            activeFastDiagnosticToken.cancel();
            activeFastDiagnosticToken = null;
        }
        if (activeSlowDiagnosticToken != null) {
            activeSlowDiagnosticToken.cancel();
            activeSlowDiagnosticToken = null;
        }
    }

    private void scheduleInitialDiagnosticPasses() {
        cancelPendingDiagnostics();
        if (!attached || editor == null || !diagnosticsEnabled) return;
        if (editorCallback != null && currentFile != null) {
            editorCallback.reportDiagnosticLoading(currentFile);
        }
        debouncedJobs.schedule(JOB_DIAG_FAST, 0L, fastDiagnosticRunnable);
        debouncedJobs.schedule(JOB_DIAG_SLOW, 0L, slowDiagnosticRunnable);
    }

    private void rescheduleDebouncedDiagnosticPasses() {
        cancelPendingDiagnostics();
        if (!attached || editor == null || !diagnosticsEnabled) return;
        debouncedJobs.schedule(JOB_DIAG_FAST, Scheduler.FAST_DIAGNOSTIC_DEBOUNCE_MS, fastDiagnosticRunnable);
        debouncedJobs.schedule(JOB_DIAG_SLOW, Scheduler.SLOW_DIAGNOSTIC_DEBOUNCE_MS, slowDiagnosticRunnable);
    }

    private void performLaneDiagnostics(DiagnosticLane lane) {
        if (!attached || editor == null || !diagnosticsEnabled) return;
        // Defense in depth: if we're still waiting for the post-file-switch content sync
        // (see contentSyncPending), check if editor is actually still setting text.
        if (contentSyncPending) {
            if (editor.isSettingText()) {
                return;
            }
            contentSyncPending = false;
        }
        Content content = editor.getContent();
        if (content == null || currentFile == null) {
            if (editorCallback != null && currentFile != null) {
                editorCallback.reportProblems(currentFile, Collections.emptyList());
            }
            return;
        }

        // Fast-path: empty documents have no diagnostics. Checking line-by-line avoids
        // flattening Content on the UI thread just to verify emptiness.
        if (isContentBlank(content)) {
            DiagnosticEngine.clearLaneCache(currentFile.getAbsolutePath());
            editor.applyDiagnostics(Collections.emptyList());
            if (editorCallback != null) {
                editorCallback.reportProblems(currentFile, Collections.emptyList());
            }
            return;
        }

        flushPendingChangesSync();
        final int capturedVersion = docVersion.get();

        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final Content.ContentSnapshot contentSnap = content.snapshot();

        final CancellationToken token = new CancellationToken();
        if (lane == DiagnosticLane.FAST) {
            if (activeFastDiagnosticToken != null) {
                activeFastDiagnosticToken.cancel();
            }
            activeFastDiagnosticToken = token;
        } else {
            if (activeSlowDiagnosticToken != null) {
                activeSlowDiagnosticToken.cancel();
            }
            activeSlowDiagnosticToken = token;
        }

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (!attached || token.isCancelled()) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, capturedVersion, currentUri, resolvedType);
            if (doc == null) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (editorCallback != null && currentFile != null && currentUri.equals(currentFile.getAbsolutePath())) {
                        editorCallback.reportProblems(currentFile, Collections.emptyList());
                    }
                });
                return;
            }
            ensureDocumentOpen(doc);

            Callback<List<Problem>> laneCallback = new Callback<List<Problem>>() {
                @Override
                public void onResult(List<Problem> result) {
                    if (!attached || editor == null || !diagnosticsEnabled || token.isCancelled()) return;
                    if (currentFile == null || !currentUri.equals(currentFile.getAbsolutePath())) return;
                    if (capturedVersion != docVersion.get()) {
                        rescheduleSingleLane(lane);
                        return;
                    }
                    List<Problem> finalResult = result != null ? result : Collections.emptyList();
                    editor.applyDiagnostics(finalResult);
                    editorCallbackReport(finalResult);
                }

                @Override
                public void onError(String errorMessage) {
                    if (token.isCancelled()) return;
                    if (attached && editor != null && currentFile != null && currentUri.equals(currentFile.getAbsolutePath())) {
                        List<Problem> recovered = DiagnosticEngine.getMergedProblems(currentUri);
                        editor.applyDiagnostics(recovered);
                        editorCallbackReport(recovered);
                    }
                    if (capturedVersion != docVersion.get()) {
                        rescheduleSingleLane(lane);
                    }
                }

                private void rescheduleSingleLane(DiagnosticLane targetLane) {
                    Runnable targetRunnable = (targetLane == DiagnosticLane.FAST)
                            ? fastDiagnosticRunnable : slowDiagnosticRunnable;
                    String jobKey = (targetLane == DiagnosticLane.FAST) ? JOB_DIAG_FAST : JOB_DIAG_SLOW;
                    long delayMs = (targetLane == DiagnosticLane.FAST)
                            ? Scheduler.FAST_DIAGNOSTIC_DEBOUNCE_MS : Scheduler.SLOW_DIAGNOSTIC_DEBOUNCE_MS;
                    debouncedJobs.schedule(jobKey, delayMs, targetRunnable);
                }
            };

            if (lane == DiagnosticLane.FAST) {
                LanguageServiceFacade.getInstance().requestFastProblems(doc.getUri(), token, laneCallback);
            } else {
                LanguageServiceFacade.getInstance().requestSlowProblems(doc.getUri(), token, laneCallback);
            }
        });
    }

    private boolean isGitIgnoreFile() {
        if (fileType == FileType.GITIGNORE) return true;
        if (currentFile != null) {
            String name = currentFile.getName().toLowerCase(java.util.Locale.ROOT);
            return name.equals(".gitignore") || name.endsWith(".gitignore");
        }
        return false;
    }

    private void performGitIgnoreCompletion() {
        if (editor == null) return;
        performGitIgnoreCompletion(editor.getCursorLine(), editor.getCursorColumn());
    }

    private void performGitIgnoreCompletion(int cursorLine, int cursorCol) {
        if (!attached || editor == null || currentFile == null) return;
        final com.cocode.vcode.ide.core.editor.text.Content content = editor.getContent();
        if (content == null || cursorLine < 0 || cursorLine >= content.lineCount()) return;
        int lineLen = content.lineLength(cursorLine);
        if (cursorCol < 0 || cursorCol > lineLen || (cursorLine == 0 && cursorCol == 0)) {
            editor.dismissAutoCompletePopup();
            return;
        }

        final String currentUri = currentFile.getAbsolutePath();
        final int capturedVersion = docVersion.get();
        final long capturedContentVersion = content.getVersion();
        final int capturedLine = cursorLine;
        final int capturedCol = cursorCol;
        final com.cocode.vcode.ide.core.editor.text.Content.ContentSnapshot contentSnap = content.snapshot();
        activeCompletionToken = new CancellationToken();
        final CancellationToken token = activeCompletionToken;

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token != null && token.isCancelled()) return;
            if (capturedVersion != docVersion.get() || !attached) return;

            TextSnapshot doc = buildSnapshotFromContent(contentSnap, capturedVersion, currentUri, fileType);
            if (doc == null) return;
            String text = doc.getText();

            int flatCursor = contentSnap.flatOffset(cursorLine, cursorCol);
            if (flatCursor <= 0 || flatCursor > text.length()) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                });
                return;
            }

            char lastChar = text.charAt(flatCursor - 1);
            if (Character.isWhitespace(lastChar)) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                });
                return;
            }

            boolean isPathChar = Character.isLetterOrDigit(lastChar)
                    || lastChar == '/' || lastChar == '.' || lastChar == '_' || lastChar == '-'
                    || lastChar == '!' || lastChar == '*' || lastChar == '$';
            if (!isPathChar) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                });
                return;
            }

            int lineStart = text.lastIndexOf('\n', flatCursor - 1);
            lineStart = (lineStart == -1) ? 0 : lineStart + 1;
            String lineBefore = text.substring(lineStart, flatCursor);
            if (lineBefore.trim().startsWith("#")) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                });
                return;
            }

            LanguageServiceFacade.getInstance().didOpen(doc.getUri(), "gitignore", doc.getVersion(), text);
            LspPosition pos = new LspPosition(cursorLine, cursorCol);
            LanguageServiceFacade.getInstance().requestCompletion(doc.getUri(), pos, token, new Callback<List<CompletionItem>>() {
                @Override
                public void onResult(List<CompletionItem> result) {
                    IdeScheduler.getInstance().runOnUi(() -> {
                        if (token != null && token.isCancelled()) return;
                        if (!attached || editor == null) return;
                        Content curContent = editor.getContent();
                        if (curContent == null) return;

                        if (result == null || result.isEmpty()) {
                            editor.dismissAutoCompletePopup();
                            return;
                        }

                        if (curContent.getVersion() != capturedContentVersion) {
                            int curLine = editor.getCursorLine();
                            int curCol = editor.getCursorColumn();
                            if (curLine != capturedLine || curLine < 0 || curLine >= curContent.lineCount()) {
                                return;
                            }
                            int curLineLen = curContent.lineLength(curLine);
                            if (curCol < 0 || curCol > curLineLen) {
                                return;
                            }
                            int minCol = Math.min(capturedCol, curCol);
                            int maxCol = Math.max(capturedCol, curCol);
                            for (int k = minCol; k < maxCol; k++) {
                                char ch = curContent.charAt(curLine, k);
                                if (!isIdentifierChar(ch, "gitignore")) {
                                    return;
                                }
                            }
                            editor.showLspCompletions(result);
                            editor.refilterAutoCompletePopup();
                            return;
                        }

                        if (capturedVersion != docVersion.get()) {
                            return;
                        }

                        editor.showLspCompletions(result);
                    });
                }

                @Override
                public void onError(String errorMessage) {
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                }
            });
        });
    }

    public void performCompletion() {
        if (editor == null) return;
        requestCompletion(editor.getCursorLine(), editor.getCursorColumn());
    }

    /**
     * Unified entry point for keystroke-driven completion requests from {@link CodeEditText}.
     * Performs lightweight trigger/boundary checks on the UI thread, captures a lock-safe
     * {@link com.cocode.vcode.ide.core.editor.text.Content.ContentSnapshot} without materializing
     * a full-document {@link String}, and dispatches resolution asynchronously.
     */
    public void requestCompletion(int cursorLine, int cursorCol) {
        cancelPendingCompletion();
        final boolean isGitIgnore = isGitIgnoreFile();
        if (!attached || editor == null || (!hasLspServer && !isGitIgnore)) return;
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
        if (content == null) return;
        if (cursorLine < 0 || cursorLine >= content.lineCount()) {
            editor.dismissAutoCompletePopup();
            return;
        }
        int lineLen = content.lineLength(cursorLine);
        if (cursorCol < 0 || cursorCol > lineLen) {
            editor.dismissAutoCompletePopup();
            return;
        }
        if (cursorCol == 0 && cursorLine == 0) {
            editor.dismissAutoCompletePopup();
            return;
        }

        char lastChar = cursorCol > 0 ? content.charAt(cursorLine, cursorCol - 1) : '\n';
        final FileType ft = (editor.getFileType() != null)
                ? editor.getFileType()
                : (currentFile != null ? FileType.fromExtension(currentFile.getName()) : FileType.TEXT);
        final String langId = ft != null ? ft.getLspLanguageId() : "plaintext";
        final boolean isJsOrTs = "javascript".equals(langId) || "typescript".equals(langId);

        // Semicolons, line breaks, and whitespace terminate active words and must never trigger completion
        if (lastChar == ';' || lastChar == '\n' || lastChar == '\r' || Character.isWhitespace(lastChar)) {
            editor.dismissAutoCompletePopup();
            return;
        }

        String facadeTriggers = LanguageServiceFacade.getInstance().getTriggerCharacters(langId);
        String triggerChars = (facadeTriggers != null && !facadeTriggers.isEmpty())
                ? facadeTriggers
                : (editor.getTriggerCharacters() != null ? editor.getTriggerCharacters() : AutoCompleteEngine.getTriggerCharacters(ft != null ? ft : FileType.TEXT));
        boolean isUnifiedTrigger = lastChar == '.' || lastChar == ':' || lastChar == '<'
                || lastChar == '"' || lastChar == '/' || lastChar == '@' || lastChar == '$';
        boolean isTemplateInterpolationTrigger = lastChar == '{'
                && cursorCol >= 2 && content.charAt(cursorLine, cursorCol - 2) == '$';
        boolean isTriggerChar = (triggerChars != null && triggerChars.indexOf(lastChar) >= 0)
                || isUnifiedTrigger || isTemplateInterpolationTrigger;
        boolean isIdentifier = isPrefixContinuationChar(lastChar, langId);

        if (!isIdentifier && !isTriggerChar) {
            editor.dismissAutoCompletePopup();
            return;
        }

        if (currentFile == null) return;
        flushPendingChangesSync();
        final LspPosition pos = new LspPosition(cursorLine, cursorCol);
        final int requestVersion = docVersion.get();
        final long requestContentVersion = content.getVersion();
        final int requestLine = cursorLine;
        final int requestCol = cursorCol;
        final String currentUri = currentFile.getAbsolutePath();
        final Content.ContentSnapshot contentSnap = content.snapshot();

        activeCompletionToken = new CancellationToken();
        final CancellationToken token = activeCompletionToken;

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token != null && token.isCancelled()) return;
            if (requestVersion != docVersion.get() || !attached) return;

            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, ft);
            if (doc == null) return;
            String text = doc.getText();

            ensureDocumentOpen(doc);
            WorkspaceIndexService.getInstance().updateDocumentSnapshot(doc.getUri(), text, doc.getLanguageId());

            int flatCursor = contentSnap.flatOffset(pos.line, pos.character);
            if (flatCursor <= 0 || flatCursor > text.length()) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && editor != null && requestVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                });
                return;
            }

            final boolean isInsideCallArgs = isJsOrTs && isInsideCallArguments(text, flatCursor);
            final boolean isInsideFuncDef = isJsOrTs && isInsideFunctionDefinition(text, flatCursor);

            if (isInsideFuncDef) {
                IdeScheduler.getInstance().runOnUi(() -> {
                    if (attached && editor != null && requestVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                });
                return;
            }

            LanguageServiceFacade.getInstance().requestCompletion(doc.getUri(), pos, token, new Callback<List<CompletionItem>>() {
                @Override
                public void onResult(List<CompletionItem> result) {
                    IdeScheduler.getInstance().runOnUi(() -> {
                        if (token != null && token.isCancelled()) return;
                        if (!attached || editor == null) return;
                        Content curContent = editor.getContent();
                        if (curContent == null) return;

                        List<CompletionItem> items = result;
                        if (items != null && isInsideCallArgs) {
                            items = filterForArgumentContext(items);
                        }

                        if (items == null || items.isEmpty()) {
                            editor.dismissAutoCompletePopup();
                            return;
                        }

                        if (curContent.getVersion() != requestContentVersion) {
                            int curLine = editor.getCursorLine();
                            int curCol = editor.getCursorColumn();
                            if (curLine != requestLine || curLine < 0 || curLine >= curContent.lineCount()) {
                                return;
                            }
                            int curLineLen = curContent.lineLength(curLine);
                            if (curCol < 0 || curCol > curLineLen) {
                                return;
                            }
                            int minCol = Math.min(requestCol, curCol);
                            int maxCol = Math.max(requestCol, curCol);
                            for (int k = minCol; k < maxCol; k++) {
                                char ch = curContent.charAt(curLine, k);
                                if (!isIdentifierChar(ch, langId)) {
                                    return;
                                }
                            }
                            editor.showLspCompletions(items);
                            editor.refilterAutoCompletePopup();
                            return;
                        }

                        if (requestVersion != docVersion.get()) {
                            return;
                        }

                        editor.showLspCompletions(items);
                    });
                }

                @Override
                public void onError(String errorMessage) {
                    if (token != null && token.isCancelled()) return;
                    IdeScheduler.getInstance().runOnUi(() -> {
                        if (attached && editor != null && requestVersion == docVersion.get()) {
                            editor.dismissAutoCompletePopup();
                        }
                    });
                }
            });
        });
    }

    private void performSignatureHelp() {
        if (!attached || editor == null || !hasLspServer || currentFile == null) return;
        Content content = editor.getContent();
        if (content == null) return;

        flushPendingChangesSync();
        final int requestVersion = docVersion.get();
        final CancellationToken token = new CancellationToken();

        final LspPosition pos = cursorPosition();
        final int flatOffset = getCursorFlatOffset();
        final boolean isTextChange = lastActionWasTextChange;
        final boolean isAlreadyVisible = editor.isSignatureHintVisible();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;
        final Content.ContentSnapshot contentSnap = content.snapshot();

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (token.isCancelled() || requestVersion != docVersion.get() || !attached) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, requestVersion, currentUri, resolvedType);
            if (doc == null) return;
            ensureDocumentOpen(doc);

            LanguageServiceFacade.getInstance().requestSignatureHelp(doc.getUri(), pos, token, new Callback<SignatureHelp>() {
                @Override
                public void onResult(SignatureHelp result) {
                    if (requestVersion != docVersion.get() || !attached || editor == null || token.isCancelled()) return;
                    if (result != null) {
                        if (JsSignatureParser.shouldTriggerSignatureHelp(
                                doc.getText(), result.openParenOffset, flatOffset, isTextChange, isAlreadyVisible)) {
                            editor.showSignatureHint(result);
                            return;
                        }
                    }
                    editor.dismissSignatureHint();
                }

                @Override
                public void onError(String errorMessage) {
                    if (token.isCancelled()) return;
                    if (attached && editor != null && requestVersion == docVersion.get()) {
                        editor.dismissSignatureHint();
                    }
                }
            });
        });
    }



    CancellationToken getActiveCompletionToken() {
        return activeCompletionToken;
    }

    private void invalidateSnapshotCache() {
        synchronized (snapshotCacheLock) {
            cachedSnapshotDoc = null;
            lastSnapshotVersion = -1;
            lastSnapshotContentVersion = -1L;
            lastSnapshotUri = null;
        }
    }

    /**
     * Builds an immutable {@link TextSnapshot} on a background thread from a captured
     * {@link Content.ContentSnapshot}, reusing the cached snapshot when both {@code docVersion}
     * and the underlying {@link Content} version plus URI match.
     */
    private TextSnapshot buildSnapshotFromContent(
            Content.ContentSnapshot snap,
            int capturedVersion,
            String currentUri,
            FileType effectiveType) {
        return buildSnapshotFromContent(snap, capturedVersion, currentUri, effectiveType, true);
    }

    private TextSnapshot buildSnapshotFromContent(
            Content.ContentSnapshot snap,
            int capturedVersion,
            String currentUri,
            FileType effectiveType,
            boolean updateCache) {
        if (snap == null || currentUri == null) return null;
        final long capturedContentVersion = snap.getVersion();
        if (updateCache) {
            synchronized (snapshotCacheLock) {
                if (cachedSnapshotDoc != null
                        && capturedVersion == lastSnapshotVersion
                        && capturedContentVersion == lastSnapshotContentVersion
                        && currentUri.equals(lastSnapshotUri)) {
                    return cachedSnapshotDoc;
                }
            }
        }
        String text = snap.toText();
        FileType resolvedType = (effectiveType != null) ? effectiveType : fileType;
        String languageId = resolvedType != null ? resolvedType.getLspLanguageId() : "plaintext";
        TextSnapshot doc = new TextSnapshot(currentUri, capturedVersion, languageId, text, snap.toOffsetIndexCache());
        if (updateCache) {
            synchronized (snapshotCacheLock) {
                if (capturedVersion > lastSnapshotVersion
                        || (capturedVersion == lastSnapshotVersion
                                && capturedContentVersion >= lastSnapshotContentVersion)
                        || !currentUri.equals(lastSnapshotUri)) {
                    cachedSnapshotDoc = doc;
                    lastSnapshotVersion = capturedVersion;
                    lastSnapshotContentVersion = capturedContentVersion;
                    lastSnapshotUri = currentUri;
                }
            }
        }
        return doc;
    }

    /**
     * Builds an immutable {@link TextSnapshot} from the editor's current content.
     */
    TextSnapshot buildSnapshot() {
        if (editor == null || currentFile == null) return null;
        int currentVersion = docVersion.get();
        Content content = editor.getContent();
        long currentContentVersion = content != null ? content.getVersion() : -1L;
        String currentUri = currentFile.getAbsolutePath();

        synchronized (snapshotCacheLock) {
            if (cachedSnapshotDoc != null
                    && currentVersion == lastSnapshotVersion
                    && currentContentVersion == lastSnapshotContentVersion
                    && currentUri.equals(lastSnapshotUri)) {
                return cachedSnapshotDoc;
            }
        }

        String text;
        TextSnapshot facadeSnap = currentVersion > 0
                ? LanguageServiceFacade.getInstance().resolveSnapshot(currentUri)
                : null;
        if (facadeSnap != null && facadeSnap.getVersion() == currentVersion) {
            text = facadeSnap.getText();
        } else if (content != null) {
            text = content.snapshot().toText();
        } else {
            text = editor.getText() != null ? editor.getText().toString() : "";
        }
        String languageId = fileType != null ? fileType.getLspLanguageId() : "plaintext";
        TextSnapshot doc = new TextSnapshot(currentUri, currentVersion, languageId, text);

        synchronized (snapshotCacheLock) {
            cachedSnapshotDoc = doc;
            lastSnapshotVersion = currentVersion;
            lastSnapshotContentVersion = currentContentVersion;
            lastSnapshotUri = currentUri;
        }

        return doc;
    }

    TextSnapshot getCachedSnapshotDoc() {
        return cachedSnapshotDoc;
    }

    int getLastSnapshotVersion() {
        return lastSnapshotVersion;
    }

    /**
     * Returns the current caret position as an {@link LspPosition}.
     * Falls back to (0, 0) if the position cannot be determined.
     */
    private LspPosition cursorPosition() {
        if (editor == null) return new LspPosition(0, 0);
        try {
            return new LspPosition(editor.getCursorLine(), editor.getCursorColumn());
        } catch (Exception e) {
            return new LspPosition(0, 0);
        }
    }

    // -------------------------------------------------------------------------
    // Private — helpers
    // -------------------------------------------------------------------------

    /**
     * Reads the flat cursor offset from the editor using the public
     * {@link CodeEditText#getSelectionStart()} accessor.
     */
    private int getCursorFlatOffset() {
        if (editor == null) return 0;
        try {
            return editor.getSelectionStart();
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * Updates the {@link ProjectIndex} with the latest in-memory snapshot of the current file.
     */
    private void updateProjectIndex() {
        if (!attached || editor == null || currentFile == null) return;
        Content content = editor.getContent();
        if (content == null) return;
        final Content.ContentSnapshot contentSnap = content.snapshot();
        final int capturedVersion = docVersion.get();
        final String currentUri = currentFile.getAbsolutePath();
        final FileType resolvedType = (editor.getFileType() != null) ? editor.getFileType() : fileType;

        IdeScheduler.getInstance().runOnCompute(() -> {
            if (capturedVersion != docVersion.get() || !attached) return;
            TextSnapshot doc = buildSnapshotFromContent(contentSnap, capturedVersion, currentUri, resolvedType);
            if (doc != null) {
                ProjectIndex.getInstance().updateDocument(doc);
            }
        });
    }

    public File getCurrentFile() {
        return currentFile;
    }

    /**
     * Resolves available CodeActions for the given problem diagnostic.
     * Routes code action requests through {@link LanguageServiceFacade} when enabled,
     * seamlessly passing metadata payloads and falling back to legacy LSP servers if empty.
     */
    public static List<CodeAction> getCodeActionsForProblem(Problem problem, EditorHost editor) {
        if (problem == null) return Collections.emptyList();
        File file = problem.getFile();
        if (file == null && editor != null && editor.getCurrentFile() != null) {
            file = editor.getCurrentFile();
        }
        if (file == null) return Collections.emptyList();

        FileType ft = (editor != null && editor.getFileType() != null)
                ? editor.getFileType()
                : FileType.fromExtension(file.getName());
        String langId = ft != null ? ft.getLspLanguageId() : "plaintext";

        String uri = file.getAbsolutePath();
        int line = Math.max(0, problem.getLine() - 1);
        int col = Math.max(0, problem.getColumn() - 1);
        int length = Math.max(1, problem.getLength());
        LspRange range = new LspRange(line, col, line, col + length);

        Diagnostic diag = new Diagnostic(
                range,
                mapSeverityToLsp(problem.getSeverity()),
                problem.getCode() != null ? problem.getCode() : "",
                langId,
                problem.getMessage() != null ? problem.getMessage() : "",
                null,
                problem.getData()
        );

        try {
            List<CodeAction> facadeActions = LanguageServiceFacade.getInstance()
                    .requestCodeActionSync(uri, range, Collections.singletonList(diag), 150);
            return facadeActions != null ? facadeActions : Collections.emptyList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /**
     * Checks if any CodeAction / QuickFix is available for the given problem.
     */
    public static boolean hasCodeActionsForProblem(Problem problem, EditorHost editor) {
        List<CodeAction> actions = getCodeActionsForProblem(problem, editor);
        return actions != null && !actions.isEmpty();
    }

    private static DiagnosticSeverity mapSeverityToLsp(Problem.Severity severity) {
        if (severity == null) return DiagnosticSeverity.WARNING;
        switch (severity) {
            case ERROR: return DiagnosticSeverity.ERROR;
            case INFO: return DiagnosticSeverity.INFORMATION;
            case WARNING:
            default:
                return DiagnosticSeverity.WARNING;
        }
    }
}
