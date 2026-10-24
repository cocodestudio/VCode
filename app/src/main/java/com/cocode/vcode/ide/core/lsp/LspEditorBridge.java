package com.cocode.vcode.ide.core.lsp;

import android.os.Handler;
import android.os.Looper;

import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.autocomplete.PathAutoCompleteEngine;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.lsp.model.CodeActionContext;
import com.cocode.vcode.ide.core.lsp.model.CodeActionKind;
import com.cocode.vcode.ide.core.lsp.model.CodeActionParams;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentContentChangeEvent;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentIdentifier;
import com.cocode.vcode.ide.core.lsp.model.TextDocumentItem;
import com.cocode.vcode.ide.core.lsp.model.VersionedTextDocumentIdentifier;
import com.cocode.vcode.ide.core.model.CompletionItem;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.FormattingOptions;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.servers.HtmlEmbeddedProjector;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.ui.editor.viewer.IEditorCallback;
import com.cocode.vcode.ide.views.CodeEditText;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bridges {@link CodeEditText} to the in-process {@link LspClientManager}.
 *
 * <h3>Responsibilities</h3>
 * <ul>
 *   <li>Listens to text changes via {@link CodeEditText.OnContentChangeListener}.</li>
 *   <li>Debounces rapid keystrokes (300 ms) before dispatching diagnostic requests.</li>
 *   <li>Builds an {@link LspDocument} snapshot from the editor's current text on every change.</li>
 *   <li>Feeds LSP diagnostic results to {@link CodeEditText#applyDiagnostics(List)}.</li>
 *   <li>Exposes async methods for completion, definition, references, and signature help
 *       that callers can invoke directly (e.g., from a long-press context menu).</li>
 * </ul>
 *
 * <h3>Lifecycle</h3>
 * <ol>
 *   <li>Construct once and call {@link #attach(CodeEditText)} when a file is loaded.</li>
 *   <li>Call {@link #detach()} when the file is closed or the editor is destroyed.</li>
 * </ol>
 *
 * <h3>Thread safety</h3>
 * All methods must be called on the Android main thread. The bridge posts debounced
 * work via {@link Handler} and receives all LSP callbacks on the main thread via
 * {@link LspCallback}.
 */
public final class LspEditorBridge {

    private static final long DIAGNOSTIC_DEBOUNCE_MS = 300L;
    private static final long COMPLETION_DEBOUNCE_MS = 100L;
    /**
     * Tracks whether the one-time incremental project index scan has been started
     * for the current project session. Reset to {@code false} by {@link #reset()}
     * when the project is closed. This prevents {@link #setFile(File)} from launching
     * a new full index scan on every tab switch, which would wipe live in-memory data.
     */
    private static final java.util.concurrent.atomic.AtomicBoolean hasIndexedProject = new java.util.concurrent.atomic.AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /**
     * Monotonically increasing document version counter — invalidates stale responses.
     */
    final AtomicInteger docVersion = new AtomicInteger(0);
    private CodeEditText editor;
    private File currentFile;
    private FileType fileType;
    /**
     * Whether the bridge is actively connected to an editor instance.
     */
    private boolean attached = false;
    private boolean diagnosticsEnabled = true;
    private IEditorCallback editorCallback;
    /**
     * Active cancellation tokens for ongoing background diagnostic and completion jobs.
     * Cancelled instantly on every keystroke to abort stale worker tasks without CPU churn.
     */
    private volatile CancellationToken activeDiagnosticToken;
    private volatile CancellationToken activeCompletionToken;
    private final Runnable diagnosticRunnable = this::performDiagnostics;
    private final Runnable updateProjectIndexRunnable = this::updateProjectIndex;
    private static final long PROJECT_INDEX_DEBOUNCE_MS = 300L;
    private static final long SILENT_INDEX_DEBOUNCE_MS = 600L;
    private static final long CHANGE_SYNC_DEBOUNCE_MS = 75L;
    private int lastSyncedVersion = -1;
    private final Runnable changeSyncRunnable = this::performChangeSync;
    private final Runnable silentIndexRunnable = () -> {
        if (currentFile != null) {
            com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.getInstance().updateFileSilently(currentFile);
        }
    };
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
    private LspDocument cachedSnapshotDoc = null;
    private int lastSnapshotVersion = -1;
    private String lastSnapshotUri = null;    /**
     * Fires when {@link CodeEditText#setText} finishes loading new content into the editor.
     * Used to detect the moment a file switch's content has landed (see
     * {@link #contentSyncPending}) and to run the diagnostic pass that {@link #setFile(File)}
     * had to defer, once {@code editor.getText()} matches {@code currentFile}.
     */
    private final CodeEditText.OnTextLoadListener textLoadListener = isLoading -> {
        if (isLoading || !contentSyncPending) return;
        contentSyncPending = false;
        if (!attached || editor == null) return;
        streamDidOpen();
        mainHandler.removeCallbacks(diagnosticRunnable);
        mainHandler.post(diagnosticRunnable);
    };

    // -------------------------------------------------------------------------
    // Debounce runnables — cancelled and rescheduled on every keystroke
    // -------------------------------------------------------------------------
    private final Runnable signatureHelpRunnable = this::performSignatureHelp;
    private final Runnable cursorChangeListener = () -> {
        if (!attached || editor == null) return;
        lastActionWasTextChange = false;
        mainHandler.removeCallbacks(signatureHelpRunnable);
        mainHandler.postDelayed(signatureHelpRunnable, COMPLETION_DEBOUNCE_MS);
    };

    /**
     * Maps an LSP completion kind integer to the editor's {@link CompletionItem.Type} enum.
     */
    private static CompletionItem.Type mapKindToLegacy(int kind) {
        switch (kind) {
            case LspCompletionItem.KIND_FUNCTION:
                return CompletionItem.Type.FUNCTION;
            case LspCompletionItem.KIND_CLASS:
                return CompletionItem.Type.TAG;
            case LspCompletionItem.KIND_PROPERTY:
                return CompletionItem.Type.CSS_PROPERTY;
            case LspCompletionItem.KIND_VALUE:
                return CompletionItem.Type.CSS_VALUE;
            case LspCompletionItem.KIND_KEYWORD:
                return CompletionItem.Type.KEYWORD;
            case LspCompletionItem.KIND_SNIPPET:
                return CompletionItem.Type.SNIPPET;
            case LspCompletionItem.KIND_FILE:
                return CompletionItem.Type.FILE;
            case LspCompletionItem.KIND_FOLDER:
                return CompletionItem.Type.FOLDER;
            case LspCompletionItem.KIND_TEXT:
                return CompletionItem.Type.VALUE;
            default:
                return CompletionItem.Type.BUILTIN;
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

    private static List<LspCompletionItem> filterForArgumentContext(List<LspCompletionItem> items) {
        List<LspCompletionItem> filtered = new ArrayList<>();
        for (LspCompletionItem item : items) {
            int k = item.kind;
            if (k == LspCompletionItem.KIND_FUNCTION
                    || k == LspCompletionItem.KIND_VARIABLE
                    || k == LspCompletionItem.KIND_VALUE
                    || k == LspCompletionItem.KIND_TEXT
                    || k == LspCompletionItem.KIND_PROPERTY
                    || k == LspCompletionItem.KIND_FILE
                    || k == LspCompletionItem.KIND_FOLDER
                    || k == LspCompletionItem.KIND_REFERENCE) {
                filtered.add(item);
            }
        }
        return filtered;
    }

    private final CodeEditText.OnContentChangeListener contentListener = () -> {
        if (!attached || editor == null) return;
        lastActionWasTextChange = true;
        docVersion.incrementAndGet();

        // Cancel active background tasks immediately to prevent CPU churn without allocating new objects
        if (activeDiagnosticToken != null) {
            activeDiagnosticToken.cancel();
            activeDiagnosticToken = null;
        }
        if (activeCompletionToken != null) {
            activeCompletionToken.cancel();
            activeCompletionToken = null;
        }

        // Reschedule debounced LSP document change sync
        mainHandler.removeCallbacks(changeSyncRunnable);
        mainHandler.postDelayed(changeSyncRunnable, CHANGE_SYNC_DEBOUNCE_MS);

        // Reschedule debounced diagnostics
        mainHandler.removeCallbacks(diagnosticRunnable);
        mainHandler.postDelayed(diagnosticRunnable, DIAGNOSTIC_DEBOUNCE_MS);

        // Reschedule debounced ProjectIndex in-memory snapshot update (no per-keystroke full-text allocation)
        mainHandler.removeCallbacks(updateProjectIndexRunnable);
        mainHandler.postDelayed(updateProjectIndexRunnable, PROJECT_INDEX_DEBOUNCE_MS);

        // Reschedule debounced silent single-file indexing in the background
        mainHandler.removeCallbacks(silentIndexRunnable);
        mainHandler.postDelayed(silentIndexRunnable, SILENT_INDEX_DEBOUNCE_MS);

        // Suppress completion and signature popups during automated text updates
        if (editor.isProgrammaticChange()) {
            mainHandler.removeCallbacks(completionRunnable);
            mainHandler.removeCallbacks(signatureHelpRunnable);
            editor.dismissAutoCompletePopup();
            editor.dismissSignatureHint();
            return;
        }

        // On deletion, only trigger completions if the popup was already active
        if (editor.isDeletingText() && !editor.wasAutoCompleteVisibleBeforeDelete()) {
            mainHandler.removeCallbacks(completionRunnable);
            editor.dismissAutoCompletePopup();
        } else {
            // Reschedule debounced completion
            mainHandler.removeCallbacks(completionRunnable);
            if (!editor.isInsertingCompletion()) {
                mainHandler.postDelayed(completionRunnable, COMPLETION_DEBOUNCE_MS);
            } else {
                editor.dismissAutoCompletePopup();
            }
        }

        mainHandler.removeCallbacks(signatureHelpRunnable);
        mainHandler.postDelayed(signatureHelpRunnable, COMPLETION_DEBOUNCE_MS);
    };

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    public void setEditorCallback(IEditorCallback callback) {
        this.editorCallback = callback;
    }

    public boolean isLspActive() {
        return hasLspServer;
    }

    /**
     * Attaches this bridge to the given editor instance and file.
     * Safe to call multiple times — detaches from the previous editor first.
     *
     * @param codeEditor the editor view to observe
     */
    public void attach(CodeEditText codeEditor) {
        detach();
        this.editor = codeEditor;
        this.fileType = codeEditor.getFileType();
        this.attached = true;
        this.pathEngine = new PathAutoCompleteEngine(codeEditor.getContext());
        codeEditor.setLspBridge(this);
        codeEditor.addContentChangeListener(contentListener);
        codeEditor.addCursorChangeListener(cursorChangeListener);
        codeEditor.addTextLoadListener(textLoadListener);
        // Pass the application context so LSP servers can load JSON assets (keywords, etc.)
        LspClientManager.getInstance().setApplicationContext(codeEditor.getContext());
    }

    public void setDiagnosticsEnabled(boolean enabled) {
        this.diagnosticsEnabled = enabled;
        if (!enabled) {
            mainHandler.removeCallbacks(diagnosticRunnable);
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

        // Flush the previous file's latest content under its own URI, then
        // re-derive its symbols before overwriting this.currentFile.
        if (previousFile != null) {
            docVersion.incrementAndGet();
            updateProjectIndex();
            if (!previousFile.equals(file)) {
                String prevPath = previousFile.getAbsolutePath();
                String prevLang = (fileType != null) ? fileType.getLspLanguageId() : "plaintext";
                LspClientManager.getInstance().didClose(new TextDocumentIdentifier(prevPath), prevLang);
                com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.getInstance().invalidateFile(prevPath);
                ProjectIndex.getInstance().reindexFile(previousFile);
                com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.getInstance().updateFileFromIndex(previousFile);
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
        hasLspServer = LspClientManager.getInstance().hasServerForLanguage(languageId);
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
        mainHandler.removeCallbacks(diagnosticRunnable);
        this.contentSyncPending = (file != null);
        if (contentSyncPending) {
            // Watchdog fallback: if text loading finishes without a listener event or setText is skipped,
            // ensure contentSyncPending is automatically cleared after 800ms.
            mainHandler.postDelayed(() -> {
                if (contentSyncPending && attached && editor != null && !editor.isSettingText()) {
                    contentSyncPending = false;
                    streamDidOpen();
                    mainHandler.post(diagnosticRunnable);
                }
            }, 800L);
        }
    }

    public void clearContentSyncPending() {
        if (!attached || !contentSyncPending) return;
        contentSyncPending = false;
        streamDidOpen();
        mainHandler.removeCallbacks(diagnosticRunnable);
        mainHandler.post(diagnosticRunnable);
    }

    /**
     * Requests completion items at the current caret position.
     * The result is delivered to the editor's AutoCompletePopup on the main thread.
     *
     * @param callback optional external callback; may be null
     */
    public void requestCompletion(LspCallback<List<LspCompletionItem>> callback) {
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        LspPosition pos = cursorPosition();
        LspClientManager.getInstance().requestCompletion(doc, pos, new LspCallback<List<LspCompletionItem>>() {
            @Override
            public void onResult(List<LspCompletionItem> result) {
                if (callback != null) callback.onResult(result);
            }

            @Override
            public void onError(String errorMessage) {
                if (callback != null) callback.onError(errorMessage);
            }
        });
    }

    /**
     * Requests the definition location for the symbol under the caret.
     *
    /**
     * Resolves the target virtual projected document if the cursor is within an embedded
     * script or style block inside an HTML document.
     */
    private LspDocument resolveProjectedDocument(LspDocument doc) {
        if (fileType == FileType.HTML && doc != null && doc.text != null) {
            List<HtmlEmbeddedProjector.EmbeddedRegion> regions =
                    HtmlEmbeddedProjector.findEmbeddedRegions(doc.text);
            int cursorOffset = doc.toOffset(cursorPosition());
            HtmlEmbeddedProjector.EmbeddedRegion region =
                    HtmlEmbeddedProjector.getRegionAt(regions, cursorOffset);
            if (region != null) {
                if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_CSS) {
                    LspDocument virtualCssDoc = HtmlEmbeddedProjector.createVirtualCssDocument(doc, regions);
                    if (virtualCssDoc != null) {
                        return virtualCssDoc;
                    }
                } else if (region.type == HtmlEmbeddedProjector.EmbeddedRegion.TYPE_JS) {
                    LspDocument virtualJsDoc = HtmlEmbeddedProjector.createVirtualJsDocument(doc, regions);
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
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        LspDocument targetDoc = resolveProjectedDocument(doc);
        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            LanguageServiceFacade.getInstance().requestDefinition(targetDoc, cursorPosition(), null, new Callback<LspLocation>() {
                @Override
                public void onResult(LspLocation result) {
                    if (callback != null) callback.onResult(result);
                }

                @Override
                public void onError(String errorMessage) {
                    if (callback != null) callback.onError(errorMessage);
                }
            });
            return;
        }
        LspClientManager.getInstance().requestDefinition(targetDoc, cursorPosition(), callback);
    }

    /**
     * Requests all references to the symbol under the caret.
     * When inside an embedded HTML &lt;style&gt; or &lt;script&gt; region, routes through virtual projected documents.
     *
     * @param callback delivers the result list on the main thread
     */
    public void requestReferences(LspCallback<List<LspLocation>> callback) {
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        LspDocument targetDoc = resolveProjectedDocument(doc);
        if (FeatureFlags.NAVIGATION_OVERHAUL_ENABLED) {
            LanguageServiceFacade.getInstance().requestReferences(targetDoc, cursorPosition(), null, new Callback<List<LspLocation>>() {
                @Override
                public void onResult(List<LspLocation> result) {
                    if (callback == null) return;
                    callback.onResult(result != null ? result : Collections.emptyList());
                }

                @Override
                public void onError(String errorMessage) {
                    if (callback != null) callback.onError(errorMessage);
                }
            });
            return;
        }
        LspClientManager.getInstance().requestReferences(targetDoc, cursorPosition(), new LspCallback<List<LspLocation>>() {
            @Override
            public void onResult(List<LspLocation> result) {
                if (callback == null) return;
                if (result != null) {
                    callback.onResult(result);
                } else {
                    callback.onResult(Collections.emptyList());
                }
            }

            @Override
            public void onError(String errorMessage) {
                if (callback != null) callback.onError(errorMessage);
            }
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
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        if (FeatureFlags.NAVIGATION_OVERHAUL_ENABLED) {
            LanguageServiceFacade.getInstance().requestRename(doc.uri, cursorPosition(), null, new Callback<List<LspLocation>>() {
                @Override
                public void onResult(List<LspLocation> result) {
                    if (callback == null) return;
                    callback.onResult(result != null ? result : Collections.emptyList());
                }

                @Override
                public void onError(String errorMessage) {
                    if (callback != null) callback.onError(errorMessage);
                }
            });
            return;
        }
        LspClientManager.getInstance().requestRename(doc, cursorPosition(), new LspCallback<List<LspLocation>>() {
            @Override
            public void onResult(List<LspLocation> result) {
                if (callback == null) return;
                if (result != null) {
                    callback.onResult(result);
                } else {
                    callback.onResult(Collections.emptyList());
                }
            }

            @Override
            public void onError(String errorMessage) {
                if (callback != null) callback.onError(errorMessage);
            }
        });
    }

    /**
     * Performs a rich hover documentation lookup for the symbol under the caret.
     */
    public void performHover(LspCallback<HoverInfo> callback) {
        requestHover(callback);
    }

    /**
     * Requests rich hover documentation for the symbol under the caret.
     * When inside an embedded HTML &lt;style&gt; or &lt;script&gt; region, routes through virtual projected documents.
     *
     * @param callback delivers the result on the main thread
     */
    public void requestHover(LspCallback<HoverInfo> callback) {
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (callback != null) callback.onError("No document");
            return;
        }
        LspDocument targetDoc = resolveProjectedDocument(doc);
        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            LanguageServiceFacade.getInstance().requestHover(targetDoc, cursorPosition(), null, new Callback<HoverInfo>() {
                @Override
                public void onResult(HoverInfo result) {
                    if (callback != null) callback.onResult(result);
                }

                @Override
                public void onError(String errorMessage) {
                    if (callback != null) callback.onError(errorMessage);
                }
            });
            return;
        }
        LspClientManager.getInstance().requestHover(targetDoc, cursorPosition(), callback);
    }

    /**
     * Requests signature help at the current caret position.
     * Typically called when the user types {@code (} or {@code ,}.
     *
     * @param callback delivers the result on the main thread
     */
    public void requestSignatureHelp(LspCallback<LspSignatureHelp> callback) {
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (callback != null) callback.onResult(null);
            return;
        }
        if (FeatureFlags.NAVIGATION_OVERHAUL_ENABLED) {
            LanguageServiceFacade.getInstance().requestSignatureHelp(doc.uri, cursorPosition(), null, new Callback<LspSignatureHelp>() {
                @Override
                public void onResult(LspSignatureHelp result) {
                    if (callback != null) callback.onResult(result);
                }

                @Override
                public void onError(String errorMessage) {
                    if (callback != null) callback.onError(errorMessage);
                }
            });
            return;
        }
        LspClientManager.getInstance().requestSignatureHelp(doc, cursorPosition(), callback);
    }

    /**
     * Requests formatting for the active document via LSP.
     */
    public void requestFormatting(LspCallback<List<TextEdit>> callback) {
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (callback != null) callback.onResult(Collections.emptyList());
            return;
        }
        int tabSize = (editor != null) ? editor.getTabSize() : 4;
        FormattingOptions options = new FormattingOptions(tabSize, true);
        LspClientManager.getInstance().requestFormatting(doc, options, callback);
    }

    /**
     * Detaches this bridge from the editor, cancelling all pending callbacks.
     * Safe to call even if not attached.
     */
    public void detach() {
        attached = false;
        contentSyncPending = false;
        if (activeDiagnosticToken != null) {
            activeDiagnosticToken.cancel();
            activeDiagnosticToken = null;
        }
        if (activeCompletionToken != null) {
            activeCompletionToken.cancel();
            activeCompletionToken = null;
        }
        mainHandler.removeCallbacks(changeSyncRunnable);
        mainHandler.removeCallbacks(diagnosticRunnable);
        mainHandler.removeCallbacks(completionRunnable);
        mainHandler.removeCallbacks(signatureHelpRunnable);
        mainHandler.removeCallbacks(updateProjectIndexRunnable);
        mainHandler.removeCallbacks(silentIndexRunnable);
        if (editor != null) {
            editor.setLspBridge(null);
            editor.removeContentChangeListener(contentListener);
            editor.removeCursorChangeListener(cursorChangeListener);
            editor.removeTextLoadListener(textLoadListener);
            editor.dismissSignatureHint();
            editor = null;
        }
        this.pathEngine = null;
        invalidateSnapshotCache();
        // DO NOT clear currentFile here — it is needed by setFile() to detect the previous file
    }

    /**
     * Completely resets the bridge state. Call this when the project is closed.
     */
    public void reset() {
        if (currentFile != null) {
            String uri = currentFile.getAbsolutePath();
            String lang = (fileType != null) ? fileType.getLspLanguageId() : "plaintext";
            LspClientManager.getInstance().didClose(new TextDocumentIdentifier(uri), lang);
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
        TextDocumentIdentifier docId = new TextDocumentIdentifier(savedFile.getAbsolutePath());
        LspClientManager.getInstance().didSave(docId, lang);
    }

    private void performChangeSync() {
        if (!attached || editor == null || currentFile == null) return;
        if (contentSyncPending && editor.isSettingText()) return;
        LspDocument doc = buildSnapshot();
        if (doc == null) return;

        final int currentVer = doc.version;
        if (currentVer <= lastSyncedVersion) {
            return;
        }
        lastSyncedVersion = currentVer;

        VersionedTextDocumentIdentifier docId = new VersionedTextDocumentIdentifier(doc.uri, currentVer);
        List<TextDocumentContentChangeEvent> changes = Collections.singletonList(
                new TextDocumentContentChangeEvent(doc.text)
        );
        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            LanguageServiceFacade.getInstance().didChange(doc.uri, currentVer, null, 0, doc.text);
            LanguageServiceFacade.getInstance().requestFoldingRanges(doc.uri, new Callback<List<FoldingRange>>() {
                @Override
                public void onResult(List<FoldingRange> ranges) {
                    mainHandler.post(() -> {
                        if (editor != null && attached) {
                            editor.setFoldingRanges(ranges != null ? ranges : Collections.emptyList());
                        }
                    });
                }

                @Override
                public void onError(String errorMessage) {
                }
            });
        } else {
            LspClientManager.getInstance().didChange(docId, changes, doc.languageId, doc.text);
        }
    }

    private void streamDidOpen() {
        if (!attached || editor == null || currentFile == null) return;
        LspDocument doc = buildSnapshot();
        if (doc == null) return;
        lastSyncedVersion = doc.version;
        TextDocumentItem item = new TextDocumentItem(doc.uri, doc.languageId, doc.version, doc.text);
        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            LanguageServiceFacade.getInstance().didOpen(item.uri, item.languageId, item.version, item.text);
            LanguageServiceFacade.getInstance().requestFoldingRanges(doc.uri, new Callback<List<FoldingRange>>() {
                @Override
                public void onResult(List<FoldingRange> ranges) {
                    mainHandler.post(() -> {
                        if (editor != null && attached) {
                            editor.setFoldingRanges(ranges != null ? ranges : Collections.emptyList());
                        }
                    });
                }

                @Override
                public void onError(String errorMessage) {
                }
            });
        } else {
            LspClientManager.getInstance().didOpen(item);
        }
    }

    // -------------------------------------------------------------------------
    // Private — LSP → legacy CompletionItem conversion
    // -------------------------------------------------------------------------

    private void performDiagnostics() {
        if (!attached || editor == null || !diagnosticsEnabled) return;
        // Defense in depth: if we're still waiting for the post-file-switch content sync
        // (see contentSyncPending), check if editor is actually still setting text.
        if (contentSyncPending) {
            if (editor.isSettingText()) {
                return;
            }
            contentSyncPending = false;
        }
        LspDocument doc = buildSnapshot();
        if (doc == null) {
            if (editorCallback != null && currentFile != null) {
                editorCallback.reportProblems(currentFile, Collections.emptyList());
            }
            return;
        }

        // Fast-path: empty documents have no diagnostics. Immediately report empty problems
        // to clear any loading indicator and prevent unnecessary background work.
        if (doc.text == null || doc.text.trim().isEmpty()) {
            if (editor != null) editor.applyDiagnostics(Collections.emptyList());
            if (editorCallback != null && currentFile != null) {
                editorCallback.reportProblems(currentFile, Collections.emptyList());
            }
            return;
        }

        // Ensure language server has received latest didChange before diagnosing
        if (doc.version > lastSyncedVersion) {
            performChangeSync();
        }

        final int capturedVersion = doc.version;
        activeDiagnosticToken = new CancellationToken();
        final CancellationToken token = activeDiagnosticToken;

        if (editorCallback != null && currentFile != null) {
            editorCallback.reportDiagnosticLoading(currentFile);
        }

        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            LanguageServiceFacade.getInstance().requestProblems(doc.uri, token, new Callback<List<Problem>>() {
                @Override
                public void onResult(List<Problem> result) {
                    if (!attached || editor == null || (token != null && token.isCancelled())) return;
                    List<Problem> finalResult = result != null ? result : Collections.emptyList();
                    if (capturedVersion != docVersion.get()) {
                        mainHandler.removeCallbacks(diagnosticRunnable);
                        mainHandler.postDelayed(diagnosticRunnable, DIAGNOSTIC_DEBOUNCE_MS);
                        return;
                    }
                    editor.applyDiagnostics(finalResult);
                    if (editorCallback != null && currentFile != null) {
                        editorCallback.reportProblems(currentFile, finalResult);
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (token != null && token.isCancelled()) return;
                    if (attached && editor != null) {
                        editor.applyDiagnostics(new ArrayList<>());
                        if (editorCallback != null && currentFile != null) {
                            editorCallback.reportProblems(currentFile, new ArrayList<>());
                        }
                    }
                    if (capturedVersion != docVersion.get()) {
                        mainHandler.removeCallbacks(diagnosticRunnable);
                        mainHandler.postDelayed(diagnosticRunnable, DIAGNOSTIC_DEBOUNCE_MS);
                    }
                }
            });
            return;
        }

        LspClientManager.getInstance().requestDiagnostics(doc, token, new LspCallback<List<Problem>>() {
            @Override
            public void onResult(List<Problem> result) {
                if (!attached || editor == null || (token != null && token.isCancelled())) return;
                List<Problem> finalResult = result != null ? result : Collections.emptyList();
                // If the document has changed since this request was made, ensure another diagnostic pass runs
                if (capturedVersion != docVersion.get()) {
                    mainHandler.removeCallbacks(diagnosticRunnable);
                    mainHandler.postDelayed(diagnosticRunnable, DIAGNOSTIC_DEBOUNCE_MS);
                    return;
                }
                editor.applyDiagnostics(finalResult);
                if (editorCallback != null && currentFile != null) {
                    editorCallback.reportProblems(currentFile, finalResult);
                }
            }

            @Override
            public void onError(String errorMessage) {
                if (token != null && token.isCancelled()) return;
                // Clear any stale squiggles and clear the analyzing UI
                if (attached && editor != null) {
                    editor.applyDiagnostics(new ArrayList<>());
                    if (editorCallback != null && currentFile != null) {
                        editorCallback.reportProblems(currentFile, new ArrayList<>());
                    }
                }
                if (capturedVersion != docVersion.get()) {
                    mainHandler.removeCallbacks(diagnosticRunnable);
                    mainHandler.postDelayed(diagnosticRunnable, DIAGNOSTIC_DEBOUNCE_MS);
                }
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
        if (!attached || editor == null) return;
        LspDocument doc = buildSnapshot();
        if (doc == null || doc.text == null) return;

        int flatCursor = getCursorFlatOffset();
        if (flatCursor <= 0 || flatCursor > doc.text.length()) {
            editor.dismissAutoCompletePopup();
            return;
        }

        char lastChar = doc.text.charAt(flatCursor - 1);
        if (Character.isWhitespace(lastChar)) {
            editor.dismissAutoCompletePopup();
            return;
        }

        boolean isPathChar = Character.isLetterOrDigit(lastChar)
                || lastChar == '/' || lastChar == '.' || lastChar == '_' || lastChar == '-'
                || lastChar == '!' || lastChar == '*' || lastChar == '$';
        if (!isPathChar) {
            editor.dismissAutoCompletePopup();
            return;
        }

        int lineStart = doc.text.lastIndexOf('\n', flatCursor - 1);
        lineStart = (lineStart == -1) ? 0 : lineStart + 1;
        String lineBefore = doc.text.substring(lineStart, flatCursor);
        if (lineBefore.trim().startsWith("#")) {
            editor.dismissAutoCompletePopup();
            return;
        }

        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            final int capturedVersion = docVersion.get();
            activeCompletionToken = new CancellationToken();
            final CancellationToken token = activeCompletionToken;

            LanguageServiceFacade.getInstance().didOpen(doc.uri, "gitignore", doc.version, doc.text);
            com.cocode.vcode.ide.core.lsp.model.LspPosition pos = cursorPosition();
            LanguageServiceFacade.getInstance().requestCompletion(doc.uri, pos, token, new Callback<List<com.cocode.vcode.ide.core.lsp.model.CompletionItem>>() {
                @Override
                public void onResult(List<com.cocode.vcode.ide.core.lsp.model.CompletionItem> result) {
                    if (capturedVersion != docVersion.get() || !attached || editor == null || (token != null && token.isCancelled())) {
                        return;
                    }
                    if (result != null && !result.isEmpty()) {
                        List<CompletionItem> items = new ArrayList<>(result.size());
                        for (com.cocode.vcode.ide.core.lsp.model.CompletionItem ci : result) {
                            CompletionItem.Type type = (ci.kind == com.cocode.vcode.ide.core.lsp.model.CompletionItemKind.FOLDER)
                                    ? CompletionItem.Type.FOLDER
                                    : CompletionItem.Type.FILE;
                            items.add(new CompletionItem(
                                    ci.label,
                                    ci.insertText != null ? ci.insertText : ci.label,
                                    ci.detail,
                                    type,
                                    0
                            ));
                        }
                        editor.showLspCompletions(items);
                    } else {
                        editor.dismissAutoCompletePopup();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                }
            });
            return;
        }

        if (pathEngine == null) {
            pathEngine = new PathAutoCompleteEngine(editor.getContext());
        }
        pathEngine.setCurrentFile(currentFile);

        List<CompletionItem> items = pathEngine.getSuggestions(doc.text, flatCursor);
        if (items != null && !items.isEmpty()) {
            editor.showLspCompletions(items);
        } else {
            editor.dismissAutoCompletePopup();
        }
    }

    public void performCompletion() {
        final boolean isGitIgnore = isGitIgnoreFile();
        if (!attached || editor == null || (!hasLspServer && !isGitIgnore)) return;
        if (editor.isProgrammaticChange() || (editor.isDeletingText() && !editor.wasAutoCompleteVisibleBeforeDelete())) {
            editor.dismissAutoCompletePopup();
            return;
        }
        if (isGitIgnore) {
            performGitIgnoreCompletion();
            return;
        }
        LspDocument doc = buildSnapshot();
        if (doc == null || doc.text == null) return;

        // Guarantee the server has the current text before querying. The 75ms sync debounce
        // usually fires first, but if the user types faster than that window, flush now.
        if (doc.version > lastSyncedVersion) {
            performChangeSync();
        }

        // Fast-path: prevent autocomplete popup from flashing/triggering on
        // newlines, spaces, backspaces on empty lines, and non-trigger symbols.
        int flatCursor = getCursorFlatOffset();
        if (flatCursor <= 0 || flatCursor > doc.text.length()) {
            editor.dismissAutoCompletePopup();
            return;
        }

        FileType ft = (editor != null && editor.getFileType() != null)
                ? editor.getFileType()
                : (doc != null ? FileType.fromExtension(doc.uri) : FileType.TEXT);
        String langId = ft != null ? ft.getLspLanguageId() : "plaintext";

        final boolean isInsideCallArgs = ("javascript".equals(langId) || "typescript".equals(langId))
                && isInsideCallArguments(doc.text, flatCursor);
        final boolean isInsideFuncDef = ("javascript".equals(langId) || "typescript".equals(langId))
                && isInsideFunctionDefinition(doc.text, flatCursor);

        if (isInsideFuncDef) {
            editor.dismissAutoCompletePopup();
            return;
        }

        char lastChar = doc.text.charAt(flatCursor - 1);
        if (Character.isWhitespace(lastChar) && !isInsideCallArgs) {
            editor.dismissAutoCompletePopup();
            return;
        }
        LspServer server = LspClientManager.getInstance().getServer(langId);
        String triggerChars = (server != null && server.getTriggerCharacters() != null && !server.getTriggerCharacters().isEmpty())
                ? server.getTriggerCharacters()
                : (editor != null ? editor.getTriggerCharacters() : AutoCompleteEngine.getTriggerCharacters(ft != null ? ft : FileType.TEXT));
        boolean isTriggerChar = triggerChars.indexOf(lastChar) >= 0;
        boolean isIdentifier = Character.isLetterOrDigit(lastChar)
                || lastChar == '_' || lastChar == '$' || lastChar == '-';

        if (!isIdentifier && !isTriggerChar && !isInsideCallArgs) {
            editor.dismissAutoCompletePopup();
            return;
        }

        LspPosition pos = cursorPosition();
        final int capturedVersion = docVersion.get();
        activeCompletionToken = new CancellationToken();
        final CancellationToken token = activeCompletionToken;

        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            LanguageServiceFacade.getInstance().requestCompletionItems(doc.uri, pos, token, new Callback<List<LspCompletionItem>>() {
                @Override
                public void onResult(List<LspCompletionItem> result) {
                    if (capturedVersion != docVersion.get() || !attached || editor == null || (token != null && token.isCancelled())) return;

                    if (result != null && isInsideCallArgs) {
                        result = filterForArgumentContext(result);
                    }

                    if (result != null && !result.isEmpty()) {
                        editor.showLspCompletions(convertToLegacy(result));
                    } else {
                        editor.dismissAutoCompletePopup();
                    }
                }

                @Override
                public void onError(String errorMessage) {
                    if (token != null && token.isCancelled()) return;
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissAutoCompletePopup();
                    }
                }
            });
            return;
        }

        LspClientManager.getInstance().requestCompletion(doc, pos, token, new LspCallback<List<LspCompletionItem>>() {
            @Override
            public void onResult(List<LspCompletionItem> result) {
                if (capturedVersion != docVersion.get() || !attached || editor == null || (token != null && token.isCancelled())) return;

                if (result != null && isInsideCallArgs) {
                    result = filterForArgumentContext(result);
                }

                if (result != null && !result.isEmpty()) {
                    editor.showLspCompletions(convertToLegacy(result));
                } else {
                    // No completions for this position — dismiss any stale popup
                    editor.dismissAutoCompletePopup();
                }
            }

            @Override
            public void onError(String errorMessage) {
                if (token != null && token.isCancelled()) return;
                // Server not ready — dismiss stale popup silently
                if (attached && editor != null && capturedVersion == docVersion.get()) {
                    editor.dismissAutoCompletePopup();
                }
            }
        });
    }

    private void performSignatureHelp() {
        if (!attached || editor == null || !hasLspServer) return;
        LspDocument doc = buildSnapshot();
        if (doc == null || doc.text == null) return;

        if (doc.version > lastSyncedVersion) {
            performChangeSync();
        }

        LspPosition pos = cursorPosition();
        final int capturedVersion = docVersion.get();
        final boolean isTextChange = lastActionWasTextChange;
        final boolean isAlreadyVisible = editor.isSignatureHintVisible();

        if (FeatureFlags.NAVIGATION_OVERHAUL_ENABLED) {
            LanguageServiceFacade.getInstance().requestSignatureHelp(doc.uri, pos, null, new Callback<LspSignatureHelp>() {
                @Override
                public void onResult(LspSignatureHelp result) {
                    if (capturedVersion != docVersion.get() || !attached || editor == null) return;
                    if (result != null) {
                        int flatOffset = getCursorFlatOffset();
                        if (com.cocode.vcode.ide.core.lsp.servers.JsSignatureParser.shouldTriggerSignatureHelp(
                                doc.text, result.openParenOffset, flatOffset, isTextChange, isAlreadyVisible)) {
                            editor.showSignatureHint(result);
                            return;
                        }
                    }
                    editor.dismissSignatureHint();
                }

                @Override
                public void onError(String errorMessage) {
                    if (attached && editor != null && capturedVersion == docVersion.get()) {
                        editor.dismissSignatureHint();
                    }
                }
            });
            return;
        }

        LspClientManager.getInstance().requestSignatureHelp(doc, pos, new LspCallback<LspSignatureHelp>() {
            @Override
            public void onResult(LspSignatureHelp result) {
                if (capturedVersion != docVersion.get() || !attached || editor == null) return;
                if (result != null) {
                    int flatOffset = getCursorFlatOffset();
                    if (com.cocode.vcode.ide.core.lsp.servers.JsSignatureParser.shouldTriggerSignatureHelp(
                            doc.text, result.openParenOffset, flatOffset, isTextChange, isAlreadyVisible)) {
                        editor.showSignatureHint(result);
                        return;
                    }
                }
                editor.dismissSignatureHint();
            }

            @Override
            public void onError(String errorMessage) {
                if (attached && editor != null && capturedVersion == docVersion.get()) {
                    editor.dismissSignatureHint();
                }
            }
        });
    }

    /**
     * Converts a list of {@link LspCompletionItem} objects returned by the LSP server
     * into the editor's native {@link CompletionItem} format expected by
     * {@link com.cocode.vcode.ide.views.AutoCompletePopup}.
     */
    private List<CompletionItem> convertToLegacy(List<LspCompletionItem> lspItems) {
        List<CompletionItem> out = new ArrayList<>(lspItems.size());
        for (LspCompletionItem li : lspItems) {
            if (li == null || li.label == null) continue;
            String insert = (li.insertText != null && !li.insertText.isEmpty())
                    ? li.insertText : li.label;
            // The '|' convention is used by the autocomplete engines to mark cursor position.
            // Retain '|' in insert text so CodeEditText.insertCompletion can position the caret
            // accurately even after multi-line base indentation is applied.
            int cursorOffset = 0;
            CompletionItem ci = new CompletionItem(
                    li.label, insert, li.detail, mapKindToLegacy(li.kind), cursorOffset);
            ci.setReplaceLength(li.replaceLength);
            ci.setAdditionalTextEdits(li.additionalTextEdits);
            out.add(ci);
        }
        return out;
    }

    private void invalidateSnapshotCache() {
        cachedSnapshotDoc = null;
        lastSnapshotVersion = -1;
        lastSnapshotUri = null;
    }

    /**
     * Builds an immutable {@link LspDocument} snapshot from the editor's current content.
     * Reuses the existing cached snapshot if the document version and URI have not changed,
     * avoiding expensive full-text String allocations on cursor moves or selection changes.
     * Returns null if the editor or file is not available.
     */
    LspDocument buildSnapshot() {
        if (editor == null || currentFile == null) return null;
        int currentVersion = docVersion.get();
        String currentUri = currentFile.getAbsolutePath();

        if (FeatureFlags.P0_SAFETY_FIXES_ENABLED) {
            if (cachedSnapshotDoc != null
                    && currentVersion == lastSnapshotVersion
                    && currentUri.equals(lastSnapshotUri)) {
                return cachedSnapshotDoc;
            }
        }

        String text = editor.getText() != null ? editor.getText().toString() : "";
        String languageId = fileType != null ? fileType.getLspLanguageId() : "plaintext";
        LspDocument doc = new LspDocument(currentUri, text, languageId, currentVersion);

        if (FeatureFlags.P0_SAFETY_FIXES_ENABLED) {
            cachedSnapshotDoc = doc;
            lastSnapshotVersion = currentVersion;
            lastSnapshotUri = currentUri;
        }

        return doc;
    }

    LspDocument getCachedSnapshotDoc() {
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
        LspDocument doc = buildSnapshot();
        if (doc != null) {
            LspDocumentManager.getInstance().updateDocument(doc.uri, doc.text, doc.version);
            ProjectIndex.getInstance().updateDocument(doc);
        }
    }

    public File getCurrentFile() {
        return currentFile;
    }

    /**
     * Resolves available CodeActions for the given problem diagnostic.
     * Routes code action requests through {@link LanguageServiceFacade} when enabled,
     * seamlessly passing metadata payloads and falling back to legacy LSP servers if empty.
     */
    public static List<CodeAction> getCodeActionsForProblem(Problem problem, CodeEditText editor) {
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

        if (FeatureFlags.LANGUAGE_FACADE_ENABLED) {
            try {
                List<CodeAction> facadeActions = LanguageServiceFacade.getInstance()
                        .requestCodeActionSync(uri, range, Collections.singletonList(diag), 150);
                if (facadeActions != null && !facadeActions.isEmpty()) {
                    return facadeActions;
                }
            } catch (Exception ignored) {
                // Gracefully fall through to legacy server actions if facade resolution failed
            }
        }

        LspServer server = LspClientManager.getInstance().getServer(langId);
        if (server == null) return Collections.emptyList();

        CodeActionContext context = new CodeActionContext(
                Collections.singletonList(diag),
                Collections.singletonList(CodeActionKind.QUICKFIX)
        );
        CodeActionParams params = new CodeActionParams(new TextDocumentIdentifier(uri), range, context);

        try {
            List<CodeAction> actions = server.codeAction(params, new CancellationToken());
            return actions != null ? actions : Collections.emptyList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /**
     * Checks if any CodeAction / QuickFix is available for the given problem.
     */
    public static boolean hasCodeActionsForProblem(Problem problem, CodeEditText editor) {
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
