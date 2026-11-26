package com.cocode.vcode.ide.views;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.RectF;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.SnippetVariableResolver;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.OverScroller;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;
import androidx.core.view.GestureDetectorCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxHighlighter;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.events.Disposable;
import com.cocode.vcode.ide.core.events.DocumentEvent;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyInput;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.keybinding.ModalKeyTarget;
import com.cocode.vcode.ide.core.quickfix.CodeEditorTarget;
import com.cocode.vcode.ide.ui.editor.helper.EditorCommentHelper;
import com.cocode.vcode.ide.core.editor.highlight.GradientPreview;
import com.cocode.vcode.ide.core.editor.highlight.HighlightToken;
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.editor.indent.IndentationEngine;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentChangeListener;
import com.cocode.vcode.ide.core.editor.text.ContentLine;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.css.CssSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.html.HtmlTagParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.json.JsonSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.md.MarkdownSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.ts.TsSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.model.SearchResult;
import com.cocode.vcode.ide.core.service.Scheduler;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.FontManager;

import java.io.Closeable;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * High-performance code editor View for the VCode Android IDE.
 *
 * <p>Built directly on {@link android.view.View} for optimal rendering efficiency and memory utilization.
 * Text storage is backed by the line-indexed {@link Content} model with undo/redo handled by {@link UndoStack}.
 * Rendering in {@link #onDraw(Canvas)} uses viewport culling to draw only the visible lines for smooth 60fps
 * scrolling on large files.
 */
public class CodeEditText extends View implements CodeEditorTarget, ModalKeyTarget, EditorHost {

    // Editor settings
    public static final int LARGE_FILE_LINE_THRESHOLD = 10000;
    private static final int VIEWPORT_BUFFER_LINES = 200;
    private static final long AUTOCOMPLETE_DELAY_MS = 100;

    /**
     * Returns the trigger characters for the currently active language/engine.
     */
    public String getTriggerCharacters() {
        return AutoCompleteEngine.getTriggerCharacters(fileType);
    }
    // Selection handle drag states
    private static final int HANDLE_DRAG_NONE = 0;
    private static final int HANDLE_DRAG_START = 1;
    private static final int HANDLE_DRAG_END = 2;
    // Debounced visual layout rebuild (avoids scroll jumps during flings)
    private static final long VISUAL_LAYOUT_DEBOUNCE_MS = 32; // ~2 frames
    // Text model and state
    private final Content content = new Content();
    private final UndoStack undoStack = new UndoStack();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final HtmlTagParser htmlTagParser = new HtmlTagParser();
    private final BracketMatcher bracketMatcher = new BracketMatcher();
    /**
     * Multiple listeners for text-load lifecycle (used e.g. by a "loading…" UI and by
     * LspEditorBridge to know when a fresh file's content has actually landed in the
     * editor, since {@link #setText(CharSequence)} does NOT fire {@link OnContentChangeListener}
     * — see {@link #dispatchContentChanged()}, which is wired to discrete Content
     * insert/delete edits, not to bulk loads).
     */
    private final List<EditorHost.TextLoadListener> textLoadListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<OnContentChangeListener> contentChangeListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<Runnable> cursorChangeListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final AutoCompletePopup autoCompletePopup;
    private final DocumentationPopup documentationPopup;
    private final SignatureHintPopup signatureHintPopup;
    private final HoverDocPopup hoverDocPopup;
    private LspNavigationToolbar lspNavigationToolbar;
    @Nullable
    private CodeEditorLayout codeEditorLayout;
    private LineNumberView lineNumberView;
    private static final String FOLD_ELLIPSIS = " ...";
    private List<com.cocode.vcode.ide.core.lsp.model.FoldingRange> foldingRanges = Collections.emptyList();
    private final java.util.Set<Integer> collapsedStartLines = new java.util.HashSet<>();
    private boolean[] lineCollapsedMask;
    private SignatureHelp pendingSignatureHelp = null;
    private static final int CURSOR_IDLE_DELAY_MS = 800;
    // Pre-allocated wave path and paints to keep onDraw() free of allocations
    private static final float WAVE_SEGMENT_WIDTH = 40f;
    private static final float WAVE_AMPLITUDE = 4f;
    private final Path staticWavePath = new Path();
    private final Paint reusableBgDecorationPaint = new Paint();
    private final Paint reusableGenericDecorationPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    boolean autoCloseHtmlTags = true;
    // IME composing region and initial snapshot owned on the View so input restarts
    // (restartInput / new InputConnection) never orphan pending composing undo state.
    int composingStart = -1;
    int composingEnd = -1;
    private int initialComposingStart = -1;
    private String initialComposingSnapshot = "";
    @Nullable
    private UndoStack.EditorSnapshot initialComposingEditorSnapshot = null;
    @Nullable
    private SnippetSession.TabstopGroup composingMirrorGroup = null;
    @NonNull
    private List<ComposingMirrorEntry> initialComposingMirrors = Collections.emptyList();
    private boolean isFlushingComposing = false;
    @VisibleForTesting
    int composingRestartInputCountForTest = 0;
    private int imeBatchDepth = 0;
    private boolean pendingBatchInvalidate = false;
    private boolean pendingBatchContentChanged = false;
    private boolean autoCloseQuotes = true;
    private boolean wordWrap = false;
    private int[] visualRowStarts;
    private int[][] lineWrapBreaks;
    private int cachedWrapCharsPerRow = -1;
    private int totalVisualRows;
    private boolean visualLayoutPending = false;
    private boolean isSettingSelectionFromIme = false;
    private boolean isAdjustingScrollForConfiguration = false;
    // Rendering and paint state
    private float charWidth;
    private float spaceWidth;
    private int drawVisualCol = 0;
    private final char[] surrogateBuffer = new char[2];
    private final Runnable visualLayoutRunnable = () -> {
        visualLayoutPending = false;
        rebuildVisualLayout();
        requestLayout();
        invalidate();
    };
    private int lineHeightPx;
    private Paint textPaint;
    private Paint lineHighlightPaint;
    private Paint cursorPaint;
    private Paint selectionPaint;
    private Paint diagnosticPaint;
    private Paint searchMatchPaint;
    private Paint searchActivePaint;
    private Paint bracketHighlightPaint;
    // Interactive snippet session state and zero-allocation canvas visual markers
    private SnippetSession activeSnippetSession = null;
    private Paint tabstopHighlightPaint;
    private Paint mirrorHighlightPaint;
    private RectF snippetHighlightRect;
    private float snippetHighlightCornerRadius;
    private final ContentPosition reusableSnippetStartPos = new ContentPosition(0, 0);
    private final ContentPosition reusableSnippetEndPos = new ContentPosition(0, 0);
    private boolean isNavigatingSnippetTabstop = false;
    private boolean isSuppressingMirrorUndo = false;
    private int pendingAtomicCursorFlat = -1;
    private int longestLineLength;
    private boolean longestLineDirty = false;
    // Cached theme colors
    private int cachedErrorColor;
    private int cachedWarningColor;
    private int cachedInfoColor;
    private int cachedBracketHighlightColor;
    // Scrolling and gestures
    private OverScroller overScroller;
    private GestureDetectorCompat gestureDetector;
    private OnScrollChangeListener scrollChangeListener;
    // Cursor and selection
    private ContentPosition cursor = ContentPosition.ZERO;
    private ContentPosition selectionAnchor = null; // null == no selection
    private boolean cursorVisible = true;
    private OnSelectionChangeListener selectionChangeListener;
    private OnCursorIdleListener cursorIdleListener;
    private final Runnable cursorIdleRunnable = () -> {
        if (cursorIdleListener != null) {
            cursorIdleListener.onCursorIdle(getSelectionStart());
        }
    };
    private int activeDragHandle = HANDLE_DRAG_NONE;
    private Paint handlePaint;
    // File and syntax
    private volatile FileType fileType = FileType.TEXT;
    private File currentFile;
    private volatile SyntaxHighlighter syntaxHighlighter;
    private LspEditorBridge lspBridge;
    // State flags
    private boolean isAutoClosing = false;
    private boolean isApplyingHighlight = false;
    private boolean isUndoRedoActive = false;
    private boolean isSettingText = false;
    private boolean isTypingText = false;
    private boolean isInsertingCompletion = false;
    private boolean isProgrammaticChange = false;
    private volatile boolean isReloadingExternalContent = false;
    private boolean isDeletingText = false;
    private OnExternalReloadListener externalReloadListener;

    /**
     * Listener invoked after external disk content is reloaded into the editor buffer.
     */
    public interface OnExternalReloadListener {
        void onExternalContentReloaded(@NonNull String newContent);
    }

    private static final CopyOnWriteArrayList<WeakReference<CodeEditText>> ACTIVE_EDITORS =
            new CopyOnWriteArrayList<>();
    private Disposable externalReloadSub;
    private Disposable externalDeleteSub;
    private boolean wasAutoCompleteVisibleBeforeDelete = false;
    private List<Problem> currentProblems = new ArrayList<>();
    private boolean autoCloseBrackets = true;
    private boolean autoIndent = true;
    private boolean showSquigglyLines = true;
    private boolean deleteMatchingPairs = true;
    private volatile boolean forceLargeFileHighlighting = false;
    private volatile boolean rainbowBrackets = true;
    private boolean bracketHighlighting = true;
    private IndentationEngine indentEngine;
    private int defaultTextColor;
    private volatile int[] rainbowColors;
    private int[] colorBuffer = new int[1024];
    private boolean[] underlineBuffer = new boolean[1024];
    private boolean[] previewBuffer = new boolean[1024];
    private int[] previewColorBuffer = new int[1024];
    private GradientPreview[] previewGradientBuffer = new GradientPreview[1024];
    private char[] lineBuffer = new char[1024];

    // Bracket match positions
    private ContentPosition bracketMatchOpen = null;
    private ContentPosition bracketMatchClose = null;
    final Runnable bracketMatchRunnable = () -> {
        CharSequence text = content;
        int flatCursor = content.flatOffset(cursor);
        updateBracketMatch(text, flatCursor);
    };

    // Search decorations
    private List<SearchResult> searchDecorations = new ArrayList<>();
    private int searchActiveIndex = -1;
    private volatile long textLoadToken = 0;

    // Generic text canvas decoration manager
    private final TextDecorationManager textDecorationManager = new TextDecorationManager();

    public TextDecorationManager getTextDecorationManager() {
        return textDecorationManager;
    }

    private final Runnable autoCompleteRunnable = this::triggerAutoComplete;
    private float density = 1f;
    private float handleRadiusPx = 10f;
    private float handleThresholdPx = 40f;
    private int tabSize = 2;
    private String tabSpaces = "  ";
    private boolean insertSpaces = true;

    public boolean isInsertSpaces() {
        return insertSpaces;
    }

    public void setInsertSpaces(boolean insertSpaces) {
        this.insertSpaces = insertSpaces;
    }

    @NonNull
    public String getIndentUnit() {
        if (!insertSpaces) {
            return "\t";
        }
        return tabSpaces != null && !tabSpaces.isEmpty() ? tabSpaces : "  ";
    }
    public CodeEditText(Context context) {
        super(context);
        autoCompletePopup = new AutoCompletePopup(context);
        documentationPopup = new DocumentationPopup(context);
        signatureHintPopup = new SignatureHintPopup(documentationPopup);
        hoverDocPopup = new HoverDocPopup(documentationPopup);
        init(context);
    }

    /**
     * Headless constructor for unit tests exercising {@link LspEditorBridge} wiring and
     * buffer edits without inflating XML popups or resolving compiled theme colors.
     */
    @VisibleForTesting
    protected CodeEditText(@NonNull Context context, boolean headless) {
        super(context);
        if (!headless) {
            throw new IllegalArgumentException("Use CodeEditText(Context) for full view inflation");
        }
        this.autoCompletePopup = null;
        this.documentationPopup = null;
        this.signatureHintPopup = null;
        this.hoverDocPopup = null;
        // Provide non-zero geometry metrics and paints so measure/onDraw tests execute without theme resources
        this.textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        this.textPaint.setTextSize(14f);
        this.lineHeightPx = 20;
        this.charWidth = 8f;
        this.spaceWidth = 8f;
        this.lineHighlightPaint = new Paint();
        this.cursorPaint = new Paint();
        this.selectionPaint = new Paint();
        this.bracketHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        this.handlePaint = new Paint();
        this.overScroller = new android.widget.OverScroller(context);
        setTabSize(new AppSettings().tabSize);
        initDiagnosticPaint();
        initWavePath();
        registerActiveEditor();
        registerContentChangeListener();
    }

    public CodeEditText(Context context, AttributeSet attrs) {
        super(context, attrs);
        autoCompletePopup = new AutoCompletePopup(context);
        documentationPopup = new DocumentationPopup(context);
        signatureHintPopup = new SignatureHintPopup(documentationPopup);
        hoverDocPopup = new HoverDocPopup(documentationPopup);
        init(context);
    }

    public CodeEditText(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        autoCompletePopup = new AutoCompletePopup(context);
        documentationPopup = new DocumentationPopup(context);
        signatureHintPopup = new SignatureHintPopup(documentationPopup);
        hoverDocPopup = new HoverDocPopup(documentationPopup);
        init(context);
    }

    /**
     * Returns true if {@code ch} is a "word" character for selection purposes.
     */
    private static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$';
    }    // Cursor blink runnable
    private final Runnable blinkRunnable = () -> {
        cursorVisible = !cursorVisible;
        invalidate();
        scheduleBlink();
    };

    private static boolean isUnclosedDelimiter(String s, char open, char close) {
        if (s == null) return false;
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == open) depth++;
            else if (c == close) depth--;
        }
        return depth > 0;
    }

    public int getTabSize() {
        return tabSize;
    }

    private void applyTabSizeInternal(int size) {
        if (size <= 0) size = 2;
        if (this.tabSize == size && this.indentEngine != null && this.tabSpaces != null
                && this.tabSpaces.length() == size) {
            return;
        }
        this.tabSize = size;
        StringBuilder sb = new StringBuilder(size);
        for (int i = 0; i < size; i++) sb.append(' ');
        this.tabSpaces = sb.toString();
        this.indentEngine = new IndentationEngine(size);
    }

    public void setTabSize(int size) {
        int previousTabSize = this.tabSize;
        applyTabSizeInternal(size);
        if (previousTabSize != this.tabSize && wordWrap && content != null) {
            invalidateAndRebuildVisualLayout();
            requestLayout();
            invalidate();
            repositionVisiblePopups();
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void init(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        Typeface codeFont = FontManager.getInstance().getCodeFont(context);

        // Apply theme-specific surface background color
        setBackgroundColor(ContextCompat.getColor(context, R.color.vcode_bg_surface));

        textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        defaultTextColor = ContextCompat.getColor(context, R.color.vcode_text_primary);
        textPaint.setColor(defaultTextColor);
        applyFontMetrics(14f, codeFont);

        lineHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        lineHighlightPaint.setColor(ContextCompat.getColor(context, R.color.vcode_active_line_highlight));
        lineHighlightPaint.setStyle(Paint.Style.FILL);

        cursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        cursorPaint.setColor(ContextCompat.getColor(context, R.color.vcode_accent_primary));
        cursorPaint.setStrokeWidth(dpToPx(2f));
        cursorPaint.setStyle(Paint.Style.STROKE);

        selectionPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        selectionPaint.setColor(ContextCompat.getColor(context, R.color.vcode_selection_color));
        selectionPaint.setStyle(Paint.Style.FILL);

        initDiagnosticPaint();
        initWavePath();

        cachedErrorColor = ContextCompat.getColor(context, R.color.vcode_accent_error);
        cachedWarningColor = ContextCompat.getColor(context, R.color.vcode_accent_warning);
        registerActiveEditor();
        cachedInfoColor = ContextCompat.getColor(context, R.color.vcode_accent_primary);
        cachedBracketHighlightColor = ContextCompat.getColor(context, R.color.vcode_bracket_match_bg);
        rainbowColors = new int[]{
                ContextCompat.getColor(context, R.color.vcode_rainbow_1),
                ContextCompat.getColor(context, R.color.vcode_rainbow_2),
                ContextCompat.getColor(context, R.color.vcode_rainbow_3),
                ContextCompat.getColor(context, R.color.vcode_rainbow_4)
        };

        handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        handlePaint.setColor(ContextCompat.getColor(context, R.color.vcode_accent_primary));
        handlePaint.setStyle(Paint.Style.FILL);

        overScroller = new OverScroller(context);

        searchMatchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        searchMatchPaint.setColor(ContextCompat.getColor(context, R.color.vcode_search_match_bg));
        searchMatchPaint.setStyle(Paint.Style.FILL);
        searchActivePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        searchActivePaint.setColor(ContextCompat.getColor(context, R.color.vcode_search_active_bg));
        searchActivePaint.setStyle(Paint.Style.FILL);

        bracketHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bracketHighlightPaint.setStyle(Paint.Style.STROKE);
        bracketHighlightPaint.setStrokeWidth(3f);

        tabstopHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tabstopHighlightPaint.setStyle(Paint.Style.STROKE);
        tabstopHighlightPaint.setStrokeWidth(dpToPx(1.5f, context));
        tabstopHighlightPaint.setColor(ContextCompat.getColor(context, R.color.vcode_snippet_tabstop_active));

        mirrorHighlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        mirrorHighlightPaint.setStyle(Paint.Style.STROKE);
        mirrorHighlightPaint.setStrokeWidth(dpToPx(1.5f, context));
        mirrorHighlightPaint.setPathEffect(new DashPathEffect(new float[]{dpToPx(3f, context), dpToPx(3f, context)}, 0));
        mirrorHighlightPaint.setColor(ContextCompat.getColor(context, R.color.vcode_snippet_tabstop_mirror));

        snippetHighlightRect = new RectF();
        snippetHighlightCornerRadius = dpToPx(3f, context);

        handleRadiusPx = dpToPx(5);
        handleThresholdPx = dpToPx(20);
        setTabSize(new AppSettings().tabSize);
        textDecorationManager.addListener(this::postInvalidate);

        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setLongClickable(true); // allow long-press just like EditText
        setVerticalScrollBarEnabled(true);
        setHorizontalScrollBarEnabled(true);
        // Disable overscroll to prevent rubber-band bounce effects that misalign
        // the line-number gutter when content is shorter than the viewport.
        setOverScrollMode(View.OVER_SCROLL_NEVER);

        // GestureDetector for scroll, fling, long-press and double-tap
        gestureDetector = new GestureDetectorCompat(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2,
                                    float distanceX, float distanceY) {
                scrollBy((int) distanceX, (int) distanceY);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, @NonNull MotionEvent e2,
                                   float velocityX, float velocityY) {
                int maxScrollX;
                int maxScrollY;
                if (wordWrap) {
                    // In word-wrap mode there is no horizontal scrolling and the vertical
                    // content height is based on visual rows, NOT logical line count.
                    // Using lineCount() here would massively underestimate the content
                    // height, causing the fling to snap back early (the scroll jump bug).
                    maxScrollX = 0;
                    int totalContentH = totalVisualRows * lineHeightPx + getPaddingTop() + getPaddingBottom();
                    maxScrollY = Math.max(0, totalContentH - getHeight());
                } else {
                    maxScrollX = Math.max(0, (int) (getLongestLineLength() * charWidth) - getWidth() + getPaddingRight());
                    int totalContentH = totalVisualRows * lineHeightPx + getPaddingTop() + getPaddingBottom();
                    maxScrollY = Math.max(0, totalContentH - getHeight());
                }
                overScroller.fling(getScrollX(), getScrollY(),
                        (int) -velocityX, (int) -velocityY,
                        0, maxScrollX, 0, maxScrollY,
                        0, 0);
                postInvalidateOnAnimation();
                return true;
            }

            @Override
            public boolean onSingleTapUp(@NonNull MotionEvent e) {
                flushActiveComposingToUndo();
                cursor = touchToPosition(e.getX(), e.getY());
                selectionAnchor = null;
                undoStack.commitPending();
                // Reset the blink cycle so the cursor is always immediately visible
                // after a tap. Without this, if the tap lands during the "off" phase
                // of the blink the cursor stays invisible until the next blink tick.
                cursorVisible = true;
                scheduleBlink();
                invalidate();
                mainHandler.removeCallbacks(bracketMatchRunnable);
                mainHandler.postDelayed(bracketMatchRunnable, 80);
                if (autoCompletePopup != null && !isTypingText) {
                    autoCompletePopup.dismiss();
                }
                if (documentationPopup != null && documentationPopup.isHoverMode()) {
                    documentationPopup.dismiss();
                }
                // Always notify the IME of the new cursor position so it syncs
                // its internal state regardless of whether there was a selection.
                notifySelectionChanged();
                // Request soft keyboard display on confirmed single-tap rather than touch-down,
                // preventing unintentional keyboard popups during scroll gestures.
                showKeyboard();
                return true;
            }

            /**
             * Long-press: select the word under the finger, identical to stock EditText.
             * Provides haptic feedback and raises the SelectionToolbar.
             */
            @Override
            public void onLongPress(@NonNull MotionEvent e) {
                flushActiveComposingToUndo();
                ContentPosition pressed = touchToPosition(e.getX(), e.getY());
                if (selectWordAt(pressed)) {
                    // Haptic feedback — same as native long-click
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    notifySelectionChanged();
                    invalidate();
                } else {
                    if (hasSelection() || cursor == null || cursor.line != pressed.line || Math.abs(cursor.column - pressed.column) > 1) {
                        cursor = pressed;
                    }
                    selectionAnchor = null;
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    showKeyboard();
                    cursorVisible = true;
                    scheduleBlink();
                    invalidate();
                    if (selectionChangeListener != null && !isSettingSelectionFromIme) {
                        selectionChangeListener.onEmptyLongPress();
                    }
                }
            }

            /**
             * Double-tap: select the word under the finger (matches stock EditText).
             */
            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                flushActiveComposingToUndo();
                ContentPosition pressed = touchToPosition(e.getX(), e.getY());
                if (selectWordAt(pressed)) {
                    notifySelectionChanged();
                    invalidate();
                }
                return true;
            }
        });
        // Ensure the GestureDetector recognises long-press
        gestureDetector.setIsLongpressEnabled(true);

        registerContentChangeListener();

        autoCompletePopup.setOnItemSelectedListener(this::insertCompletion);

        // Start cursor blink
        scheduleBlink();
    }

    private void registerContentChangeListener() {
        content.addChangeListener(new ContentChangeListener() {
            @Override
            public void onInsert(int line, int col, CharSequence inserted) {
                updateLongestLine(line);
                int addedNewlines = countNewlines(inserted);
                bracketMatchOpen = null;
                bracketMatchClose = null;
                markHighlightDirtyFromEdit(line, line + addedNewlines, addedNewlines);
                int flatOffset = content.flatOffset(new ContentPosition(line, col));
                handleSnippetTextChange(flatOffset, 0, inserted != null ? inserted.length() : 0);
                scheduleHighlight();
                dispatchContentChanged();
                handleContentInsertForWordWrap(line, addedNewlines);
            }

            @Override
            public void onDelete(int startLine, int startCol, int endLine, int endCol) {
                onDelete(startLine, startCol, endLine, endCol, 1);
            }

            @Override
            public void onDelete(int startLine, int startCol, int endLine, int endCol, int deletedLength) {
                longestLineDirty = true;
                bracketMatchOpen = null;
                bracketMatchClose = null;
                markHighlightDirtyFromEdit(startLine, startLine, -(endLine - startLine));
                int flatOffset = content.flatOffset(new ContentPosition(startLine, startCol));
                handleSnippetTextChange(flatOffset, deletedLength, 0);
                scheduleHighlight();
                boolean externalDelete = !isDeletingText && !isProgrammaticChange;
                if (externalDelete) {
                    isDeletingText = true;
                    wasAutoCompleteVisibleBeforeDelete = isAutoCompleteVisible();
                }
                try {
                    dispatchContentChanged();
                } finally {
                    if (externalDelete) {
                        isDeletingText = false;
                    }
                }
                handleContentDeleteForWordWrap(startLine, endLine);
            }

            @Override
            public void onReplace(int startLine, int startCol, int endLine, int endCol,
                                  int deletedLength, CharSequence inserted) {
                longestLineDirty = true;
                updateLongestLine(startLine);
                int addedNewlines = countNewlines(inserted);
                int removedLines = Math.max(0, endLine - startLine);
                bracketMatchOpen = null;
                bracketMatchClose = null;
                markHighlightDirtyFromEdit(startLine, startLine + addedNewlines, addedNewlines - removedLines);
                int flatOffset = content.flatOffset(new ContentPosition(startLine, startCol));
                handleSnippetTextChange(flatOffset, deletedLength, inserted != null ? inserted.length() : 0);
                scheduleHighlight();
                dispatchContentChanged();
                handleContentReplaceForWordWrap(startLine, endLine, addedNewlines);
            }
        });
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (wordWrap) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int contentHeight = totalVisualRows * lineHeightPx + getPaddingTop() + getPaddingBottom();
            int h = Math.max(resolveSize(contentHeight, heightMeasureSpec), MeasureSpec.getSize(heightMeasureSpec));
            setMeasuredDimension(w, h);
            return;
        }

        int contentWidth = (int) (getLongestLineLength() * charWidth)
                + getPaddingLeft() + getPaddingRight() + (int) dpToPx(64, getContext());
        int contentHeight = totalVisualRows * lineHeightPx
                + getPaddingTop() + getPaddingBottom();

        int w = Math.max(resolveSize(contentWidth, widthMeasureSpec),
                MeasureSpec.getSize(widthMeasureSpec));
        int h = Math.max(resolveSize(contentHeight, heightMeasureSpec),
                MeasureSpec.getSize(heightMeasureSpec));
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        repositionVisiblePopups();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (content == null || content.lineCount() == 0) return;
        if (wordWrap && (lineWrapBreaks == null || lineWrapBreaks.length != content.lineCount())) {
            invalidateAndRebuildVisualLayout();
        }
        int scrollY = getScrollY();
        int scrollX = getScrollX();
        int viewH = getHeight();
        int viewW = getWidth();

        int firstVisualRow = scrollY / lineHeightPx;
        int lastVisualRow = (scrollY + viewH) / lineHeightPx + 1;
        int firstLine = visualRowToLogicalLine(firstVisualRow);
        int lastLine = Math.min(content.lineCount() - 1, visualRowToLogicalLine(lastVisualRow) + 1);

        float paddingLeft = getPaddingLeft();
        float paddingTop = getPaddingTop();

        // 1. Line highlight for cursor line
        if (isFocused()) {
            int cursorVisualRow = absoluteVisualRow(cursor.line, cursor.column);
            float rectTop = paddingTop + cursorVisualRow * lineHeightPx;
            canvas.drawRect(scrollX, rectTop, scrollX + viewW, rectTop + lineHeightPx, lineHighlightPaint);
        }

        // 2. Selection background
        drawSelection(canvas, firstLine, lastLine, paddingLeft, paddingTop);

        // 3. Search decorations background
        drawSearchDecorations(canvas, firstLine, lastLine, paddingLeft, paddingTop);

        // 3b. Generic background decorations
        drawBackgroundDecorations(canvas, firstLine, lastLine, paddingLeft, paddingTop);

        // 4. Text (token-colored using char array buffer to avoid allocations per line)
        textPaint.setStyle(Paint.Style.FILL);

        Paint.FontMetricsInt fm = textPaint.getFontMetricsInt();
        int ascent = fm.ascent;

        for (int line = firstLine; line <= lastLine; line++) {
            if (isLineInsideCollapsedBlock(line)) {
                continue;
            }
            int lineLen = content.lineLength(line);
            if (lineLen == 0) continue;

            int subRows = wordWrap ? getSubRowCount(line) : 1;

            ContentLine contentLine = content.getLine(line);
            List<HighlightToken> lineTokens = contentLine.getTokens();

            for (int sr = 0; sr < subRows; sr++) {
                int srStart = wordWrap ? getSubRowStart(line, sr) : 0;
                int srEnd = wordWrap ? getSubRowEnd(line, sr) : lineLen;
                srStart = Math.max(0, Math.min(srStart, lineLen));
                srEnd = Math.max(srStart, Math.min(srEnd, lineLen));

                int startVisCol, endVisCol;
                if (wordWrap) {
                    startVisCol = srStart;
                    endVisCol = srEnd;
                } else {
                    startVisCol = Math.max(0, (int) (scrollX / charWidth) - 20);
                    endVisCol = Math.min(lineLen, (int) ((scrollX + viewW) / charWidth) + 20);
                }
                startVisCol = Math.max(srStart, Math.min(startVisCol, lineLen));
                endVisCol = Math.max(startVisCol, Math.min(srEnd, Math.min(endVisCol, lineLen)));
                if (startVisCol > srStart && startVisCol < srEnd
                        && Character.isLowSurrogate(contentLine.charAt(startVisCol))
                        && Character.isHighSurrogate(contentLine.charAt(startVisCol - 1))) {
                    startVisCol--;
                }
                if (endVisCol > startVisCol && endVisCol < srEnd
                        && Character.isHighSurrogate(contentLine.charAt(endVisCol - 1))
                        && Character.isLowSurrogate(contentLine.charAt(endVisCol))) {
                    endVisCol++;
                }

                int renderLen = Math.max(0, endVisCol - startVisCol);
                if (renderLen <= 0) continue;

                if (lineBuffer == null || lineBuffer.length < renderLen) {
                    int newCap = Math.max(1024, renderLen * 2);
                    lineBuffer = new char[newCap];
                    colorBuffer = new int[newCap];
                    underlineBuffer = new boolean[newCap];
                    previewBuffer = new boolean[newCap];
                    previewColorBuffer = new int[newCap];
                    previewGradientBuffer = new GradientPreview[newCap];
                }
                int copied = content.getLineChars(line, startVisCol, endVisCol, lineBuffer);
                renderLen = Math.min(renderLen, copied);
                if (renderLen <= 0) continue;

                int visualRow = visualRowOf(line) + sr;
                float x = paddingLeft + (wordWrap ? 0 : getCursorX(line, startVisCol));
                float baseY = paddingTop + (visualRow * lineHeightPx) - ascent;

                int effectiveTabSize = Math.max(1, tabSize);
                float spaceW = spaceWidth > 0 ? spaceWidth : charWidth;
                drawVisualCol = computeVisualCol(contentLine, srStart, startVisCol, effectiveTabSize);

                if (lineTokens == null || lineTokens.isEmpty()) {
                    textPaint.setColor(defaultTextColor);
                    drawLineSegment(canvas, lineBuffer, 0, renderLen, x, baseY, spaceW, effectiveTabSize, defaultTextColor, false);
                } else {
                    Arrays.fill(colorBuffer, 0, renderLen, defaultTextColor);
                    Arrays.fill(underlineBuffer, 0, renderLen, false);
                    Arrays.fill(previewBuffer, 0, renderLen, false);
                    Arrays.fill(previewGradientBuffer, 0, renderLen, null);

                    // Apply tokens (later tokens overwrite earlier ones)
                    for (HighlightToken tok : lineTokens) {
                        int s = Math.max(0, Math.min(renderLen, tok.startCol - startVisCol));
                        int e = Math.max(0, Math.min(renderLen, tok.endCol - startVisCol));
                        for (int i = s; i < e; i++) {
                            if (tok.color != 0) {
                                colorBuffer[i] = tok.color;
                            }
                            if (tok.underline) {
                                underlineBuffer[i] = true;
                            }
                        }
                        if (tok.hasPreviewColor && s < renderLen && (tok.startCol >= startVisCol)) {
                            previewBuffer[s] = true;
                            previewColorBuffer[s] = tok.previewColor;
                            previewGradientBuffer[s] = tok.gradientPreview;
                        }
                    }

                    // Draw contiguous segments without resetting drawVisualCol across token runs
                    int start = 0;
                    float currentX = x;
                    while (start < renderLen) {
                        if (previewBuffer[start]) {
                            float circleRadius = charWidth * 0.45f;
                            float circleX = currentX + circleRadius + charWidth * 0.05f;
                            float circleY = baseY + (textPaint.ascent() + textPaint.descent()) / 2f;

                            textPaint.setStyle(Paint.Style.FILL);
                            GradientPreview grad = previewGradientBuffer[start];
                            if (grad != null) {
                                Shader shader = grad.createShader(circleX, circleY, circleRadius);
                                textPaint.setShader(shader);
                                canvas.drawCircle(circleX, circleY, circleRadius, textPaint);
                                textPaint.setShader(null);
                            } else {
                                textPaint.setColor(previewColorBuffer[start]);
                                canvas.drawCircle(circleX, circleY, circleRadius, textPaint);
                            }

                            textPaint.setStyle(Paint.Style.STROKE);
                            textPaint.setColor(android.graphics.Color.argb(50, 128, 128, 128));
                            textPaint.setStrokeWidth(2f);
                            canvas.drawCircle(circleX, circleY, circleRadius, textPaint);
                            textPaint.setStyle(Paint.Style.FILL);

                            currentX += charWidth * 1.2f;
                        }

                        int c = colorBuffer[start];
                        boolean u = underlineBuffer[start];
                        int end = start + 1;
                        while (end < renderLen && !previewBuffer[end] && colorBuffer[end] == c && underlineBuffer[end] == u) {
                            end++;
                        }

                        currentX = drawLineSegment(canvas, lineBuffer, start, end - start, currentX, baseY, spaceW, effectiveTabSize, c, u);
                        start = end;
                    }
                    // Restore paint state
                    textPaint.setColor(defaultTextColor);
                    textPaint.setStyle(Paint.Style.FILL);
                }
            }
            if (collapsedStartLines.contains(line)) {
                float lastX = paddingLeft + (wordWrap ? 0 : getCursorX(line, lineLen));
                int visualRow = visualRowOf(line) + (subRows - 1);
                float baseY = paddingTop + (visualRow * lineHeightPx) - ascent;
                textPaint.setColor(defaultTextColor);
                canvas.drawText(FOLD_ELLIPSIS, lastX, baseY, textPaint);
            }
        }

        // 5. Bracket match highlights
        drawBracketHighlights(canvas, paddingLeft, paddingTop);

        // 5b. Snippet session active and mirror highlights
        drawSnippetSessionHighlights(canvas, firstLine, lastLine, paddingLeft, paddingTop);

        // 6. Cursor
        if (isFocused() && cursorVisible && selectionAnchor == null) {
            float cx = paddingLeft + getCursorX(cursor.line, cursor.column);
            int cursorVisualRow = absoluteVisualRow(cursor.line, cursor.column);
            float cy = paddingTop + cursorVisualRow * lineHeightPx;
            canvas.drawLine(cx, cy, cx, cy + lineHeightPx, cursorPaint);
        }

        // 7. Diagnostic squiggles
        drawDiagnostics(canvas, firstLine, lastLine, paddingLeft, paddingTop);
        drawGenericDecorations(canvas, firstLine, lastLine, paddingLeft, paddingTop);

        // 8. Selection handles (drawn at start and end of selection)
        if (selectionAnchor != null) {
            drawSelectionHandle(canvas, ContentPosition.min(cursor, selectionAnchor),
                    paddingLeft, paddingTop, true);
            drawSelectionHandle(canvas, ContentPosition.max(cursor, selectionAnchor),
                    paddingLeft, paddingTop, false);
        }
    }

    private static int computeVisualCol(@NonNull ContentLine line, int fromCol, int toCol, int effectiveTabSize) {
        int visualCol = 0;
        int end = Math.min(toCol, line.length());
        int i = Math.max(0, fromCol);
        while (i < end) {
            char c = line.charAt(i);
            if (c == '\t') {
                int spacesToNextTab = effectiveTabSize - (visualCol % effectiveTabSize);
                visualCol += spacesToNextTab;
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < end && Character.isLowSurrogate(line.charAt(i + 1))) {
                visualCol += 2;
                i += 2;
            } else if (Character.isLowSurrogate(c)) {
                i++;
            } else {
                visualCol++;
                i++;
            }
        }
        return visualCol;
    }

    /**
     * Draws a token-uniform segment, splitting on {@code '\t'} so Canvas never renders raw tabs
     * as single spaces while advancing {@link #drawVisualCol} cumulatively from column 0 of the sub-row.
     *
     * @return the horizontal X coordinate reached after rendering the segment
     */
    private float drawLineSegment(Canvas canvas, char[] buffer, int start, int count,
                                  float startX, float baseY, float spaceW, int effectiveTabSize,
                                  int color, boolean underline) {
        textPaint.setColor(color);
        float curX = startX;
        int visualCol = drawVisualCol;
        int i = start;
        int end = start + count;

        while (i < end) {
            char c = buffer[i];
            if (c == '\t') {
                int spacesToNextTab = effectiveTabSize - (visualCol % effectiveTabSize);
                curX += spacesToNextTab * spaceW;
                visualCol += spacesToNextTab;
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < end && Character.isLowSurrogate(buffer[i + 1])) {
                float pairW = textPaint.measureText(buffer, i, 2);
                canvas.drawText(buffer, i, 2, curX, baseY, textPaint);
                if (underline) {
                    textPaint.setStyle(Paint.Style.STROKE);
                    textPaint.setStrokeWidth(1f);
                    canvas.drawLine(curX, baseY + 2, curX + pairW, baseY + 2, textPaint);
                    textPaint.setStyle(Paint.Style.FILL);
                }
                curX += pairW;
                visualCol += 2;
                i += 2;
            } else if (Character.isLowSurrogate(c)) {
                i++;
            } else {
                int runStart = i;
                while (i < end && buffer[i] != '\t'
                        && !(Character.isHighSurrogate(buffer[i]) && i + 1 < end && Character.isLowSurrogate(buffer[i + 1]))
                        && !Character.isLowSurrogate(buffer[i])) {
                    i++;
                }
                int runLen = i - runStart;
                float runW = runLen * charWidth;
                canvas.drawText(buffer, runStart, runLen, curX, baseY, textPaint);
                if (underline) {
                    textPaint.setStyle(Paint.Style.STROKE);
                    textPaint.setStrokeWidth(1f);
                    canvas.drawLine(curX, baseY + 2, curX + runW, baseY + 2, textPaint);
                    textPaint.setStyle(Paint.Style.FILL);
                }
                curX += runW;
                visualCol += runLen;
            }
        }
        drawVisualCol = visualCol;
        return curX;
    }

    private void drawSelection(Canvas canvas, int firstLine, int lastLine,
                               float paddingLeft, float paddingTop) {
        if (selectionAnchor == null) return;
        ContentPosition selStart = ContentPosition.min(cursor, selectionAnchor);
        ContentPosition selEnd = ContentPosition.max(cursor, selectionAnchor);

        for (int line = Math.max(firstLine, selStart.line); line <= Math.min(lastLine, selEnd.line); line++) {
            if (isLineInsideCollapsedBlock(line)) continue;
            int lineLen = content.lineLength(line);
            int colStart = (line == selStart.line) ? selStart.column : 0;
            int colEnd = (line == selEnd.line) ? selEnd.column : lineLen;

            if (!wordWrap) {
                float x0 = paddingLeft + getCursorX(line, colStart);
                float x1 = paddingLeft + getCursorX(line, colEnd);
                float y0 = paddingTop + visualRowOf(line) * lineHeightPx;
                canvas.drawRect(x0, y0, x1, y0 + lineHeightPx, selectionPaint);
            } else {
                int subRows = getSubRowCount(line);
                for (int sr = 0; sr < subRows; sr++) {
                    int srStart = getSubRowStart(line, sr);
                    int srEndRow = getSubRowEnd(line, sr);
                    if (colEnd <= srStart || colStart >= srEndRow) continue;
                    int s = Math.max(colStart, srStart);
                    int e = Math.min(colEnd, srEndRow);
                    float x0 = paddingLeft + getSubRowCursorX(line, sr, s);
                    float x1 = paddingLeft + getSubRowCursorX(line, sr, e);
                    float y0 = paddingTop + (visualRowOf(line) + sr) * lineHeightPx;
                    canvas.drawRect(x0, y0, x1, y0 + lineHeightPx, selectionPaint);
                }
            }
        }
    }

    private void drawSearchDecorations(Canvas canvas, int firstLine, int lastLine,
                                       float paddingLeft, float paddingTop) {
        if (searchDecorations == null || searchDecorations.isEmpty()) return;

        int total = content.totalLength();
        int firstLineFlat = content.flatOffset(new ContentPosition(firstLine, 0));
        int lastLineEndCol = content.lineLength(lastLine);
        int lastLineFlat = content.flatOffset(new ContentPosition(lastLine, lastLineEndCol));

        // Binary search for first decoration whose absoluteEnd >= firstLineFlat
        int low = 0;
        int high = searchDecorations.size() - 1;
        int startIndex = searchDecorations.size();
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (searchDecorations.get(mid).absoluteEnd >= firstLineFlat) {
                startIndex = mid;
                high = mid - 1;
            } else {
                low = mid + 1;
            }
        }

        for (int i = startIndex; i < searchDecorations.size(); i++) {
            SearchResult r = searchDecorations.get(i);
            if (r.absoluteStart > lastLineFlat) {
                break; // Ordered by start offset — no subsequent match can be visible
            }
            if (r.absoluteStart < 0 || r.absoluteEnd > total || r.absoluteStart >= r.absoluteEnd)
                continue;

            ContentPosition startPos = content.positionAt(r.absoluteStart);
            ContentPosition endPos = content.positionAt(r.absoluteEnd);

            if (endPos.line < firstLine || startPos.line > lastLine) continue;

            Paint paint = (i == searchActiveIndex) ? searchActivePaint : searchMatchPaint;

            for (int line = Math.max(startPos.line, firstLine); line <= Math.min(endPos.line, lastLine); line++) {
                if (isLineInsideCollapsedBlock(line)) continue;
                int lineLen = content.lineLength(line);
                int colStart = (line == startPos.line) ? startPos.column : 0;
                int colEnd = (line == endPos.line) ? endPos.column : lineLen;

                if (!wordWrap) {
                    float x0 = paddingLeft + getCursorX(line, colStart);
                    float x1 = paddingLeft + getCursorX(line, colEnd);
                    float y0 = paddingTop + visualRowOf(line) * lineHeightPx;
                    canvas.drawRect(x0, y0, x1, y0 + lineHeightPx, paint);
                } else {
                    int subRows = getSubRowCount(line);
                    for (int sr = 0; sr < subRows; sr++) {
                        int srStart = getSubRowStart(line, sr);
                        int srEndRow = getSubRowEnd(line, sr);
                        if (colEnd <= srStart || colStart >= srEndRow) continue;
                        int s = Math.max(colStart, srStart);
                        int e = Math.min(colEnd, srEndRow);
                        float x0 = paddingLeft + getSubRowCursorX(line, sr, s);
                        float x1 = paddingLeft + getSubRowCursorX(line, sr, e);
                        float y0 = paddingTop + (visualRowOf(line) + sr) * lineHeightPx;
                        canvas.drawRect(x0, y0, x1, y0 + lineHeightPx, paint);
                    }
                }
            }
        }
    }

    private void drawBracketHighlights(Canvas canvas, float paddingLeft, float paddingTop) {
        if (!bracketHighlighting) return;
        // bracketHighlightPaint is allocated once in init() — no per-frame allocation
        bracketHighlightPaint.setColor(cachedBracketHighlightColor);

        if (bracketMatchOpen != null) {
            float x = paddingLeft + getCursorX(bracketMatchOpen.line, bracketMatchOpen.column);
            float y = paddingTop + absoluteVisualRow(bracketMatchOpen.line, bracketMatchOpen.column) * lineHeightPx;
            canvas.drawRect(x, y, x + charWidth, y + lineHeightPx, bracketHighlightPaint);
        }
        if (bracketMatchClose != null) {
            float x = paddingLeft + getCursorX(bracketMatchClose.line, bracketMatchClose.column);
            float y = paddingTop + absoluteVisualRow(bracketMatchClose.line, bracketMatchClose.column) * lineHeightPx;
            canvas.drawRect(x, y, x + charWidth, y + lineHeightPx, bracketHighlightPaint);
        }
    }

    private void initDiagnosticPaint() {
        diagnosticPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        diagnosticPaint.setStyle(Paint.Style.STROKE);
        diagnosticPaint.setStrokeWidth(3f);
    }

    private void initWavePath() {
        staticWavePath.reset();
        staticWavePath.moveTo(0f, 0f);
        staticWavePath.quadTo(5f, -WAVE_AMPLITUDE, 10f, 0f);
        staticWavePath.quadTo(15f, WAVE_AMPLITUDE, 20f, 0f);
        staticWavePath.quadTo(25f, -WAVE_AMPLITUDE, 30f, 0f);
        staticWavePath.quadTo(35f, WAVE_AMPLITUDE, WAVE_SEGMENT_WIDTH, 0f);
    }

    @VisibleForTesting
    @NonNull
    public Path getStaticWavePathForTest() {
        return staticWavePath;
    }

    private void drawWaveUnderline(Canvas canvas, float startX, float endX, float baselineY, Paint paint) {
        if (endX <= startX || paint == null) return;
        float width = endX - startX;
        float clipPadding = WAVE_AMPLITUDE + paint.getStrokeWidth() + 1f;
        canvas.save();
        canvas.clipRect(startX, baselineY - clipPadding, endX, baselineY + clipPadding);
        canvas.translate(startX, baselineY);
        for (float x = 0; x < width; x += WAVE_SEGMENT_WIDTH) {
            canvas.drawPath(staticWavePath, paint);
            canvas.translate(WAVE_SEGMENT_WIDTH, 0f);
        }
        canvas.restore();
    }

    private void drawLineWave(Canvas canvas, int lineIdx, int colStart, int colEnd,
                              float paddingLeft, float paddingTop, Paint paint) {
        if (colEnd <= colStart) return;
        if (!wordWrap) {
            float x0 = paddingLeft + getCursorX(lineIdx, colStart);
            float x1 = paddingLeft + getCursorX(lineIdx, colEnd);
            float baselineY = paddingTop + visualRowOf(lineIdx) * lineHeightPx + lineHeightPx + 2;
            drawWaveUnderline(canvas, x0, x1, baselineY, paint);
            return;
        }
        int subRows = getSubRowCount(lineIdx);
        int baseVisualRow = visualRowOf(lineIdx);
        for (int sr = 0; sr < subRows; sr++) {
            int srStart = getSubRowStart(lineIdx, sr);
            int srEndRow = getSubRowEnd(lineIdx, sr);
            if (colEnd <= srStart || colStart >= srEndRow) continue;
            int s = Math.max(colStart, srStart);
            int e = Math.min(colEnd, srEndRow);
            float x0 = paddingLeft + getSubRowCursorX(lineIdx, sr, s);
            float x1 = paddingLeft + getSubRowCursorX(lineIdx, sr, e);
            float baselineY = paddingTop + (baseVisualRow + sr) * lineHeightPx + lineHeightPx + 2;
            drawWaveUnderline(canvas, x0, x1, baselineY, paint);
        }
    }

    /**
     * Draws pre-allocated squiggly diagnostic underlines for visible problems without dynamic path construction.
     */
    private void drawDiagnostics(Canvas canvas, int firstLine, int lastLine,
                                 float paddingLeft, float paddingTop) {
        if (!showSquigglyLines || currentProblems == null || currentProblems.isEmpty()) return;

        int lineCount = content.lineCount();

        for (Problem problem : currentProblems) {
            int lineIdx = problem.getLine() - 1;
            if (lineIdx < firstLine || lineIdx > lastLine) continue;
            if (lineIdx < 0 || lineIdx >= lineCount) continue;
            if (isLineInsideCollapsedBlock(lineIdx)) continue;
            if (problem.getSeverity() == Problem.Severity.INFO) continue;

            int colStart = Math.max(0, problem.getColumn() - 1);
            int lineLen = content.lineLength(lineIdx);
            if (lineLen > 0 && colStart >= lineLen) {
                colStart = lineLen - 1;
            }
            int colEnd = Math.min(colStart + Math.max(1, problem.getLength()), lineLen);
            if (colStart >= colEnd && lineLen > 0) {
                colEnd = Math.min(colStart + 1, lineLen);
            }

            int color;
            if (problem.getSeverity() == Problem.Severity.ERROR) {
                color = cachedErrorColor;
            } else if (problem.getSeverity() == Problem.Severity.WARNING) {
                color = cachedWarningColor;
            } else {
                color = cachedInfoColor;
            }
            diagnosticPaint.setColor(color);
            drawLineWave(canvas, lineIdx, colStart, colEnd, paddingLeft, paddingTop, diagnosticPaint);
        }
    }

    private void drawBackgroundDecorations(Canvas canvas, int firstLine, int lastLine,
                                           float paddingLeft, float paddingTop) {
        List<TextDecoration> list = textDecorationManager.getDecorationsInRangeAndType(
                firstLine, lastLine, TextDecoration.Type.BACKGROUND_HIGHLIGHT);
        if (list.isEmpty()) return;

        reusableBgDecorationPaint.setStyle(Paint.Style.FILL);

        for (TextDecoration dec : list) {
            reusableBgDecorationPaint.setColor(dec.getColor());
            int startL = Math.max(dec.getStartLine(), firstLine);
            int endL = Math.min(dec.getEndLine(), lastLine);
            for (int line = startL; line <= endL; line++) {
                if (isLineInsideCollapsedBlock(line)) continue;
                int lineLen = content.lineLength(line);
                int colStart = (line == dec.getStartLine()) ? dec.getStartCol() : 0;
                int colEnd = (line == dec.getEndLine()) ? dec.getEndCol() : lineLen;
                if (!wordWrap) {
                    float x0 = paddingLeft + getCursorX(line, colStart);
                    float x1 = paddingLeft + getCursorX(line, colEnd);
                    float y0 = paddingTop + visualRowOf(line) * lineHeightPx;
                    canvas.drawRect(x0, y0, x1, y0 + lineHeightPx, reusableBgDecorationPaint);
                } else {
                    int subRows = getSubRowCount(line);
                    for (int sr = 0; sr < subRows; sr++) {
                        int srStart = getSubRowStart(line, sr);
                        int srEndRow = getSubRowEnd(line, sr);
                        if (colEnd <= srStart || colStart >= srEndRow) continue;
                        int s = Math.max(colStart, srStart);
                        int e = Math.min(colEnd, srEndRow);
                        float x0 = paddingLeft + getSubRowCursorX(line, sr, s);
                        float x1 = paddingLeft + getSubRowCursorX(line, sr, e);
                        float y0 = paddingTop + (visualRowOf(line) + sr) * lineHeightPx;
                        canvas.drawRect(x0, y0, x1, y0 + lineHeightPx, reusableBgDecorationPaint);
                    }
                }
            }
        }
    }

    private void drawGenericDecorations(Canvas canvas, int firstLine, int lastLine,
                                        float paddingLeft, float paddingTop) {
        List<TextDecoration> list = textDecorationManager.getDecorationsInRangeAndType(
                firstLine, lastLine, TextDecoration.Type.SQUIGGLY_UNDERLINE);
        if (list.isEmpty()) return;

        reusableGenericDecorationPaint.setStyle(Paint.Style.STROKE);
        reusableGenericDecorationPaint.setStrokeWidth(3f);

        for (TextDecoration dec : list) {
            reusableGenericDecorationPaint.setColor(dec.getColor());
            int lineIdx = dec.getStartLine();
            if (lineIdx < firstLine || lineIdx > lastLine || lineIdx < 0 || lineIdx >= content.lineCount()) continue;
            if (isLineInsideCollapsedBlock(lineIdx)) continue;

            int colStart = Math.max(0, dec.getStartCol());
            int colEnd = Math.min(dec.getEndCol(), content.lineLength(lineIdx));
            drawLineWave(canvas, lineIdx, colStart, colEnd, paddingLeft, paddingTop, reusableGenericDecorationPaint);
        }
    }

    private void drawSelectionHandle(Canvas canvas, ContentPosition pos,
                                     float paddingLeft, float paddingTop,
                                     boolean isStart) {
        float cx = paddingLeft + getCursorX(pos.line, pos.column);
        int vRow = absoluteVisualRow(pos.line, pos.column);
        float cy = paddingTop + vRow * lineHeightPx;
        float handleY = isStart ? cy : cy + lineHeightPx;

        // Draw the cursor line at this position
        canvas.drawLine(cx, cy, cx, cy + lineHeightPx, cursorPaint);
        // Draw a small filled circle as the drag handle
        canvas.drawCircle(cx, handleY, handleRadiusPx, handlePaint);
    }

    private int hitTestHandle(float touchX, float touchY) {
        if (selectionAnchor == null) return HANDLE_DRAG_NONE;
        float threshold = handleThresholdPx;

        ContentPosition startPos = ContentPosition.min(cursor, selectionAnchor);
        ContentPosition endPos = ContentPosition.max(cursor, selectionAnchor);

        float startX = getPaddingLeft() + getCursorX(startPos.line, startPos.column);
        float startY = getPaddingTop() + absoluteVisualRow(startPos.line, startPos.column) * lineHeightPx;

        float endX = getPaddingLeft() + getCursorX(endPos.line, endPos.column);
        float endY = getPaddingTop() + (absoluteVisualRow(endPos.line, endPos.column) + 1) * lineHeightPx;

        float testX = touchX + (wordWrap ? 0 : getScrollX());
        float testY = touchY + getScrollY();

        if (Math.abs(testX - startX) < threshold && Math.abs(testY - startY) < threshold) {
            return HANDLE_DRAG_START;
        }
        if (Math.abs(testX - endX) < threshold && Math.abs(testY - endY) < threshold) {
            return HANDLE_DRAG_END;
        }
        return HANDLE_DRAG_NONE;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getAction();
        if (action == MotionEvent.ACTION_DOWN) {
            // Check if touch hits a selection handle before anything else
            if (selectionAnchor != null) {
                int hitHandle = hitTestHandle(event.getX(), event.getY());
                if (hitHandle != HANDLE_DRAG_NONE) {
                    flushActiveComposingToUndo();
                    activeDragHandle = hitHandle;
                    if (selectionChangeListener != null) {
                        selectionChangeListener.onSelectionChanged(false);
                    }
                    return true;
                }
            }
            activeDragHandle = HANDLE_DRAG_NONE;

            requestFocus();
            overScroller.abortAnimation();
            // Soft keyboard is triggered in onSingleTapUp() once a stationary tap is confirmed,
            // ensuring scroll gestures (ACTION_DOWN followed by MOVE) do not open the IME.
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (activeDragHandle != HANDLE_DRAG_NONE) {
                ContentPosition dragPos = touchToPosition(event.getX(), event.getY());
                if (activeDragHandle == HANDLE_DRAG_START) {
                    selectionAnchor = dragPos;
                } else {
                    cursor = dragPos;
                }
                invalidate();
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL) {
            if (activeDragHandle != HANDLE_DRAG_NONE) {
                activeDragHandle = HANDLE_DRAG_NONE;
                notifySelectionChanged();
                return true;
            }
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        gestureDetector.onTouchEvent(event);
        return true;
    }

    @Override
    public void computeScroll() {
        if (overScroller.computeScrollOffset()) {
            scrollTo(overScroller.getCurrX(), overScroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    @Override
    public void scrollTo(int x, int y) {
        if (wordWrap) {
            int totalContentH = totalVisualRows * lineHeightPx + getPaddingTop() + getPaddingBottom();
            int maxScrollY = Math.max(0, totalContentH - getHeight());
            x = 0;
            y = Math.max(0, Math.min(y, maxScrollY));
            super.scrollTo(x, y);
            return;
        }
        // Full content dimensions (same formula as onMeasure)
        int totalContentH = totalVisualRows * lineHeightPx + getPaddingTop() + getPaddingBottom();
        int totalContentW = (int) (getLongestLineLength() * charWidth) + getPaddingLeft() + getPaddingRight();
        // Max scroll = content that overflows the viewport; 0 when content fits
        int maxScrollY = Math.max(0, totalContentH - getHeight());
        int maxScrollX = Math.max(0, totalContentW - getWidth());
        x = Math.max(0, Math.min(x, maxScrollX));
        y = Math.max(0, Math.min(y, maxScrollY));
        super.scrollTo(x, y);
    }

    @Override
    protected int computeVerticalScrollRange() {
        return totalVisualRows * lineHeightPx + getPaddingTop() + getPaddingBottom();
    }

    @Override
    protected void onScrollChanged(int horiz, int vert, int oldHoriz, int oldVert) {
        super.onScrollChanged(horiz, vert, oldHoriz, oldVert);
        if (!isAdjustingScrollForConfiguration && documentationPopup != null && documentationPopup.isHoverMode()) {
            documentationPopup.dismiss();
        }
        if (scrollChangeListener != null) scrollChangeListener.onScrollChanged(horiz, vert);
        scheduleHighlight();
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction,
                                  android.graphics.Rect previouslyFocusedRect) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect);
        if (focused) {
            scheduleBlink();
        } else {
            flushActiveComposingToUndo(false);
            mainHandler.removeCallbacks(blinkRunnable);
            cursorVisible = true;
            if (autoCompletePopup != null) autoCompletePopup.dismiss();
            if (documentationPopup != null) documentationPopup.dismiss();
        }
    }

    private void scheduleBlink() {
        mainHandler.removeCallbacks(blinkRunnable);
        if (isFocused()) mainHandler.postDelayed(blinkRunnable, 500);
    }

    private void showKeyboard() {
        InputMethodManager imm =
                (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }

    @Override
    protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        snippetHighlightCornerRadius = dpToPx(3f, getContext());
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildVisualLayout();
        if (h != oldh) {
            post(this::ensureCursorVisible);
            if (h > 0) {
                scheduleHighlight();
            }
        }
        if ((wordWrap && w != oldw) || h != oldh) {
            repositionVisiblePopups();
        }
    }

    public void ensureCursorVisible() {
        if (cursor == null || getHeight() <= 0 || getWidth() <= 0) return;

        // Vertical
        int cursorVisualRow = absoluteVisualRow(cursor.line, cursor.column);
        int cursorYTop = getPaddingTop() + cursorVisualRow * lineHeightPx;
        int cursorYBottom = cursorYTop + lineHeightPx;
        int currentScrollY = getScrollY();
        int viewHeight = getHeight() - getPaddingTop() - getPaddingBottom();
        int bufferY = lineHeightPx;

        int newScrollY = currentScrollY;
        if (cursorYTop - bufferY < currentScrollY) {
            newScrollY = Math.max(0, cursorYTop - bufferY);
        } else if (cursorYBottom + bufferY > currentScrollY + viewHeight) {
            newScrollY = cursorYBottom + bufferY - viewHeight;
        }

        // Horizontal
        int newScrollX = getScrollX();
        if (!wordWrap) {
            int cursorXLeft = getPaddingLeft() + (int) (getCursorX(cursor.line, cursor.column));
            int cursorXRight = cursorXLeft + (int) charWidth;
            int currentScrollX = getScrollX();
            int viewWidth = getWidth() - getPaddingLeft() - getPaddingRight();
            int bufferX = (int) (charWidth * 4);

            if (cursorXLeft - bufferX < currentScrollX) {
                newScrollX = Math.max(0, cursorXLeft - bufferX);
            } else if (cursorXRight + bufferX > currentScrollX + viewWidth) {
                newScrollX = cursorXRight + bufferX - viewWidth;
            }
        }

        if (newScrollX != getScrollX() || newScrollY != currentScrollY) {
            scrollTo(newScrollX, newScrollY);
        }
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        forceUnwindImeBatchEdit();
        flushActiveComposingToUndo(false);
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI;
        outAttrs.initialSelStart = getSelectionStart();
        outAttrs.initialSelEnd = getSelectionEnd();
        return new CodeInputConnection(this);
    }

    /**
     * Compatibility shim: sets whether the cursor blink is visible (used by read-only mode).
     */
    public void setCursorVisible(boolean visible) {
        this.cursorVisible = visible;
        invalidate();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (isApplyingHighlight || isUndoRedoActive || isSettingText)
            return super.onKeyDown(keyCode, event);

        boolean hasCommandModifier = event.isCtrlPressed() || event.isMetaPressed() || event.isAltPressed();

        // Modal precedence 1: active autocomplete popup owns list navigation, accept, and dismiss keys
        // unless Ctrl/Meta/Alt is held (exception: Shift+Tab retreats an active snippet choice stop).
        if (!hasCommandModifier && isAutoCompletePopupShowing()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    autoCompletePopup.moveSelection(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    autoCompletePopup.moveSelection(-1);
                    return true;
                case KeyEvent.KEYCODE_TAB:
                    if (event.isShiftPressed() && isSnippetSessionActive()) {
                        retreatSnippetTabstop();
                        return true;
                    }
                    // Fall through to accept suggestion
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER: {
                    CompletionItem selected = autoCompletePopup.getSelectedItem();
                    if (selected != null) {
                        insertCompletion(selected);
                    } else {
                        dismissAutoCompletePopup();
                    }
                    return true;
                }
                case KeyEvent.KEYCODE_ESCAPE:
                    dismissAutoCompletePopup();
                    return true;
            }
        }

        // Modal precedence 1b: active floating popups (signature hint, hover doc, documentation) consume Escape
        if (!hasCommandModifier && keyCode == KeyEvent.KEYCODE_ESCAPE && isAnyFloatingPopupShowing()) {
            dismissAllFloatingPopups();
            return true;
        }

        // Modal precedence 2: active snippet session owns Tab/Shift+Tab tabstop jumps and Escape cancel
        // before KeybindingManager shortcuts or indentation run.
        if (!hasCommandModifier && isSnippetSessionActive()) {
            if (keyCode == KeyEvent.KEYCODE_TAB) {
                if (event.isShiftPressed()) {
                    retreatSnippetTabstop();
                } else {
                    advanceSnippetTabstop();
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
                cancelSnippetSession();
                return true;
            }
        }

        // 1. Dispatch configured shortcuts through KeybindingManager
        KeybindingManager km = KeybindingManager.getInstance();
        KeyInput keyInput = new KeyInput(
                keyCode,
                event.getAction() == KeyEvent.ACTION_DOWN,
                event.isCtrlPressed(),
                event.isAltPressed(),
                event.isShiftPressed(),
                event.isMetaPressed()
        );
        KeyCommand cmd = km.findCommand(keyInput, KeyCommand.Scope.EDITOR, this);
        if (cmd != null && executeEditorCommand(cmd)) {
            return true;
        }

        // 1a. Fallback for Ctrl+Shift+Z / Cmd+Shift+Z (universal Redo alias)
        if (keyCode == KeyEvent.KEYCODE_Z && (event.isCtrlPressed() || event.isMetaPressed()) && event.isShiftPressed()) {
            redo();
            return true;
        }

        // 1b. If it's a global command and arrived directly at CodeEditText (e.g. via IME sendKeyEvent),
        // forward it to the host Activity
        if (cmd == null && (event.isCtrlPressed() || event.isMetaPressed() || event.isAltPressed()
                || (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12))) {
            KeyCommand globalCmd = km.findCommand(keyInput, KeyCommand.Scope.GLOBAL, this);
            if (globalCmd != null && getContext() instanceof Activity) {
                if (((Activity) getContext()).dispatchKeyEvent(event)) {
                    return true;
                }
            }
        }

        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (isAnyFloatingPopupShowing()) {
                dismissAllFloatingPopups();
                return true;
            }
            if (autoCompletePopup != null && autoCompletePopup.isShowing()) {
                autoCompletePopup.dismiss();
                return true;
            }
            if (activeSnippetSession != null && activeSnippetSession.isActive()) {
                cancelSnippetSession();
                return true;
            }
            if (hasSelection()) {
                collapseSelection();
                return true;
            }
        }

        boolean isShift = event.isShiftPressed();
        boolean isCtrl = event.isCtrlPressed() || event.isMetaPressed();

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (isCtrl) {
                    moveCursorWord(false, isShift);
                } else {
                    moveCursorHorizontal(false, isShift);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (isCtrl) {
                    moveCursorWord(true, isShift);
                } else {
                    moveCursorHorizontal(true, isShift);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_UP:
                moveCursorVertical(true, isShift);
                return true;

            case KeyEvent.KEYCODE_DPAD_DOWN:
                moveCursorVertical(false, isShift);
                return true;

            case KeyEvent.KEYCODE_MOVE_HOME:
                if (isCtrl) {
                    moveCursorDocumentBoundary(true, isShift);
                } else {
                    moveCursorLineBoundary(true, isShift);
                }
                return true;

            case KeyEvent.KEYCODE_MOVE_END:
                if (isCtrl) {
                    moveCursorDocumentBoundary(false, isShift);
                } else {
                    moveCursorLineBoundary(false, isShift);
                }
                return true;

            case KeyEvent.KEYCODE_PAGE_UP:
                moveCursorPage(true, isShift);
                return true;

            case KeyEvent.KEYCODE_PAGE_DOWN:
                moveCursorPage(false, isShift);
                return true;

            case KeyEvent.KEYCODE_DEL:
                if (isCtrl) {
                    deleteWord(false);
                    return true;
                }
                performBackspace();
                return true;

            case KeyEvent.KEYCODE_FORWARD_DEL:
                if (isCtrl) {
                    deleteWord(true);
                    return true;
                }
                performForwardDelete();
                return true;

            case KeyEvent.KEYCODE_ENTER:
                performInsertText();
                return true;

            case KeyEvent.KEYCODE_TAB:
                if (isCtrl) {
                    return false;
                }
                if (activeSnippetSession != null && activeSnippetSession.isActive()) {
                    if (isShift) {
                        retreatSnippetTabstop();
                    } else {
                        advanceSnippetTabstop();
                    }
                    return true;
                }
                if (isShift) {
                    outdent();
                } else {
                    indent();
                }
                return true;
        }

        return super.onKeyDown(keyCode, event);
    }

    // Key events

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_UP) {
            if (autoCompletePopup != null && autoCompletePopup.isShowing()) {
                autoCompletePopup.dismiss();
                return true;
            }
        }
        return super.onKeyPreIme(keyCode, event);
    }

    /**
     * Performs a Backspace operation from the hardware keyboard.
     * Mirrors {@code CodeInputConnection.handleBackspace()} but is accessible from the outer class.
     */
    void performBackspace() {
        flushActiveComposingToUndo();
        executeDeletion(this::performBackspaceInternal);
    }

    private void deleteRangeWithMirrorUndo(int startLine, int startCol, int endLine, int endCol,
                                           int afterCursorFlatBeforeDelete,
                                           @NonNull String deletedText,
                                           @NonNull UndoStack.EditorSnapshot before,
                                           @NonNull UndoStack.EditorSnapshot after) {
        boolean mirrorUndo = hasActiveSnippetMirrors();
        if (mirrorUndo) {
            undoStack.beginAtomicGroup();
            pendingAtomicCursorFlat = afterCursorFlatBeforeDelete;
            undoStack.recordDelete(startLine, startCol, endLine, endCol, deletedText, before, after);
        }
        try {
            content.delete(startLine, startCol, endLine, endCol);
            if (!mirrorUndo) {
                undoStack.recordDelete(startLine, startCol, endLine, endCol, deletedText, before, after);
            }
        } finally {
            if (mirrorUndo) {
                int resolvedFlat = pendingAtomicCursorFlat;
                pendingAtomicCursorFlat = -1;
                if (resolvedFlat >= 0) {
                    cursor = content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength())));
                }
                undoStack.endAtomicGroup();
            }
        }
    }

    private void performBackspaceInternal() {
        if (selectionAnchor != null) {
            // Delete selection
            int start = getSelectionStart();
            int end = getSelectionEnd();
            if (start != end) {
                ContentPosition startPos = content.positionAt(start);
                ContentPosition endPos = content.positionAt(end);
                ContentPosition selAnchorBefore = selectionAnchor;
                ContentPosition beforeCursor = cursor;
                String deleted;
                try {
                    deleted = content.getSubstring(start, end);
                } catch (Exception e) {
                    deleted = "";
                }
                cursor = startPos;
                selectionAnchor = null;
                deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                        start, deleted, snapshotAt(beforeCursor, selAnchorBefore), snapshotAt(startPos, null));
                cursorVisible = true;
                scheduleBlink();
                invalidate();
                scheduleHighlight();
                return;
            }
            selectionAnchor = null;
        }
        int cursorFlat = content.flatOffset(cursor);
        if (cursorFlat <= 0) return;
        ContentPosition newPos = content.positionAt(cursorFlat - 1);
        String deleted;
        if (newPos.column < content.lineLength(newPos.line)) {
            deleted = String.valueOf(content.charAt(newPos.line, newPos.column));
        } else {
            deleted = "\n";
        }

        boolean deletePair = false;
        if (deleteMatchingPairs
                && newPos.line == cursor.line
                && cursor.column < content.lineLength(cursor.line)
                && (autoCloseBrackets || autoCloseQuotes)) {
            char before = deleted.charAt(0);
            char after = content.charAt(cursor.line, cursor.column);
            if ((before == '{' && after == '}')
                    || (before == '[' && after == ']')
                    || (before == '(' && after == ')')
                    || (before == '"' && after == '"')
                    || (before == '\'' && after == '\'')
                    || (before == '`' && after == '`')) {
                deletePair = true;
            }
        }

        ContentPosition oldCursor = cursor;
        ContentPosition delEnd = deletePair ? content.positionAt(cursorFlat + 1) : oldCursor;
        String totalDeleted = deletePair ? (deleted + content.charAt(cursor.line, cursor.column)) : deleted;

        cursor = newPos;
        selectionAnchor = null;
        deleteRangeWithMirrorUndo(newPos.line, newPos.column, delEnd.line, delEnd.column,
                cursorFlat - 1, totalDeleted, snapshotAt(oldCursor, null), snapshotAt(newPos, null));
        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
    }

    /**
     * Performs a Forward Delete (Delete key) operation from the hardware keyboard.
     */
    void performForwardDelete() {
        executeDeletion(this::performForwardDeleteInternal);
    }

    private void performForwardDeleteInternal() {
        if (hasSelection()) {
            int start = getSelectionStart();
            int end = getSelectionEnd();
            if (start < end) {
                ContentPosition startPos = content.positionAt(start);
                ContentPosition endPos = content.positionAt(end);
                ContentPosition selAnchorBefore = selectionAnchor;
                ContentPosition beforeCursor = cursor;
                String deleted;
                try {
                    deleted = content.getSubstring(start, end);
                } catch (Exception e) {
                    deleted = "";
                }
                cursor = startPos;
                selectionAnchor = null;
                deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                        start, deleted, snapshotAt(beforeCursor, selAnchorBefore), snapshotAt(startPos, null));
                cursorVisible = true;
                scheduleBlink();
                post(this::ensureCursorVisible);
                invalidate();
                scheduleHighlight();
                notifySelectionChanged();
                return;
            }
            selectionAnchor = null;
        }

        int cursorFlat = content.flatOffset(cursor);
        int total = content.totalLength();
        if (cursorFlat >= total) return;

        ContentPosition endPos = content.positionAt(cursorFlat + 1);
        String deleted;
        if (cursor.column < content.lineLength(cursor.line)) {
            deleted = String.valueOf(content.charAt(cursor.line, cursor.column));
        } else {
            deleted = "\n";
        }
        ContentPosition fixedCursor = cursor;
        deleteRangeWithMirrorUndo(fixedCursor.line, fixedCursor.column, endPos.line, endPos.column,
                cursorFlat, deleted, snapshotAt(fixedCursor, null), snapshotAt(fixedCursor, null));
        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
    }

    /**
     * Sets the caret position and updates the selection anchor if selecting.
     */
    public void setCursorPosition(int line, int col, boolean select) {
        flushActiveComposingToUndo();
        line = Math.max(0, Math.min(line, content.lineCount() - 1));
        col = Math.max(0, Math.min(col, content.lineLength(line)));
        ContentPosition newPos = new ContentPosition(line, col);

        if (select) {
            if (selectionAnchor == null) {
                selectionAnchor = cursor;
            }
            cursor = newPos;
        } else {
            selectionAnchor = null;
            cursor = newPos;
        }

        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        notifySelectionChanged();
    }

    /**
     * Moves caret horizontally left or right by 1 character, wrapping lines if needed.
     */
    public void moveCursorHorizontal(boolean right, boolean select) {
        flushActiveComposingToUndo();
        if (!select && hasSelection()) {
            cursor = right ? ContentPosition.max(cursor, selectionAnchor)
                           : ContentPosition.min(cursor, selectionAnchor);
            selectionAnchor = null;
            cursorVisible = true;
            scheduleBlink();
            post(this::ensureCursorVisible);
            invalidate();
            notifySelectionChanged();
            return;
        }

        if (right) {
            if (cursor.column < content.lineLength(cursor.line)) {
                setCursorPosition(cursor.line, cursor.column + 1, select);
            } else if (cursor.line < content.lineCount() - 1) {
                setCursorPosition(cursor.line + 1, 0, select);
            }
        } else {
            if (cursor.column > 0) {
                setCursorPosition(cursor.line, cursor.column - 1, select);
            } else if (cursor.line > 0) {
                setCursorPosition(cursor.line - 1, content.lineLength(cursor.line - 1), select);
            }
        }
    }

    /**
     * Moves caret vertically up or down by 1 visual row, preserving column position where possible.
     */
    public void moveCursorVertical(boolean up, boolean select) {
        flushActiveComposingToUndo();
        if (!select && hasSelection()) {
            cursor = up ? ContentPosition.min(cursor, selectionAnchor)
                        : ContentPosition.max(cursor, selectionAnchor);
            selectionAnchor = null;
            cursorVisible = true;
            scheduleBlink();
            post(this::ensureCursorVisible);
            invalidate();
            notifySelectionChanged();
            return;
        }

        if (!wordWrap) {
            int targetLine = up ? cursor.line - 1 : cursor.line + 1;
            while (targetLine >= 0 && targetLine < content.lineCount() && isLineInsideCollapsedBlock(targetLine)) {
                targetLine = up ? targetLine - 1 : targetLine + 1;
            }
            if (targetLine >= 0 && targetLine < content.lineCount()) {
                int targetCol = Math.min(cursor.column, content.lineLength(targetLine));
                setCursorPosition(targetLine, targetCol, select);
            }
        } else {
            int curVisRow = absoluteVisualRow(cursor.line, cursor.column);
            int targetVisRow = up ? curVisRow - 1 : curVisRow + 1;
            if (targetVisRow >= 0 && targetVisRow < totalVisualRows) {
                int targetLine = visualRowToLogicalLine(targetVisRow);
                int targetSubRow = targetVisRow - visualRowOf(targetLine);
                int colOffset = getSubRowStart(targetLine, targetSubRow);
                int colEnd = getSubRowEnd(targetLine, targetSubRow);
                int subRowLen = Math.max(0, colEnd - colOffset);
                int colInSub = colInSubRow(cursor.line, cursor.column);
                int targetCol = colOffset + Math.min(colInSub, subRowLen);
                setCursorPosition(targetLine, targetCol, select);
            }
        }
    }

    /**
     * Finds the nearest word boundary backward or forward from the given position.
     */
    private ContentPosition findWordBoundary(ContentPosition from, boolean forward) {
        int line = from.line;
        int col = from.column;
        int lineLen = content.lineLength(line);

        if (forward) {
            if (col >= lineLen) {
                if (line < content.lineCount() - 1) {
                    return new ContentPosition(line + 1, 0);
                }
                return from;
            }

            while (col < lineLen && Character.isWhitespace(content.charAt(line, col))) {
                col++;
            }
            if (col >= lineLen) {
                return new ContentPosition(line, lineLen);
            }

            boolean isWord = isWordChar(content.charAt(line, col));
            while (col < lineLen) {
                char ch = content.charAt(line, col);
                if (Character.isWhitespace(ch)) break;
                if (isWordChar(ch) != isWord) break;
                col++;
            }
            return new ContentPosition(line, col);
        } else {
            if (col <= 0) {
                if (line > 0) {
                    return new ContentPosition(line - 1, content.lineLength(line - 1));
                }
                return from;
            }

            while (col > 0 && Character.isWhitespace(content.charAt(line, col - 1))) {
                col--;
            }
            if (col <= 0) {
                return new ContentPosition(line, 0);
            }

            boolean isWord = isWordChar(content.charAt(line, col - 1));
            while (col > 0) {
                char ch = content.charAt(line, col - 1);
                if (Character.isWhitespace(ch)) break;
                if (isWordChar(ch) != isWord) break;
                col--;
            }
            return new ContentPosition(line, col);
        }
    }

    /**
     * Moves caret to the nearest word boundary backward or forward.
     */
    public void moveCursorWord(boolean forward, boolean select) {
        flushActiveComposingToUndo();
        if (!select && hasSelection()) {
            cursor = forward ? ContentPosition.max(cursor, selectionAnchor)
                             : ContentPosition.min(cursor, selectionAnchor);
            selectionAnchor = null;
            cursorVisible = true;
            scheduleBlink();
            post(this::ensureCursorVisible);
            invalidate();
            notifySelectionChanged();
            return;
        }

        ContentPosition target = findWordBoundary(cursor, forward);
        setCursorPosition(target.line, target.column, select);
    }

    /**
     * Moves caret to the start or end of the current line.
     * Smart Home: toggles between first non-whitespace character and column 0.
     */
    public void moveCursorLineBoundary(boolean toStart, boolean select) {
        if (toStart) {
            int lineLen = content.lineLength(cursor.line);
            int firstNonWs = 0;
            while (firstNonWs < lineLen && Character.isWhitespace(content.charAt(cursor.line, firstNonWs))) {
                firstNonWs++;
            }
            int targetCol = (cursor.column == firstNonWs) ? 0 : firstNonWs;
            setCursorPosition(cursor.line, targetCol, select);
        } else {
            setCursorPosition(cursor.line, content.lineLength(cursor.line), select);
        }
    }

    /**
     * Moves caret to the beginning or end of the document.
     */
    public void moveCursorDocumentBoundary(boolean toStart, boolean select) {
        if (toStart) {
            setCursorPosition(0, 0, select);
        } else {
            int lastLine = Math.max(0, content.lineCount() - 1);
            setCursorPosition(lastLine, content.lineLength(lastLine), select);
        }
    }

    /**
     * Moves caret up or down by 1 page (viewport height).
     */
    public void moveCursorPage(boolean up, boolean select) {
        int linesPerPage = Math.max(1, (getHeight() - getPaddingTop() - getPaddingBottom()) / Math.max(1, lineHeightPx));
        if (!wordWrap) {
            int targetLine = up ? Math.max(0, cursor.line - linesPerPage)
                                : Math.min(content.lineCount() - 1, cursor.line + linesPerPage);
            while (targetLine > 0 && targetLine < content.lineCount() - 1 && isLineInsideCollapsedBlock(targetLine)) {
                targetLine = up ? targetLine - 1 : targetLine + 1;
            }
            int targetCol = Math.min(cursor.column, content.lineLength(targetLine));
            setCursorPosition(targetLine, targetCol, select);
        } else {
            int curVisRow = absoluteVisualRow(cursor.line, cursor.column);
            int targetVisRow = up ? Math.max(0, curVisRow - linesPerPage)
                                  : Math.min(totalVisualRows - 1, curVisRow + linesPerPage);
            int targetLine = visualRowToLogicalLine(targetVisRow);
            int targetSubRow = targetVisRow - visualRowOf(targetLine);
            int colOffset = getSubRowStart(targetLine, targetSubRow);
            int colEnd = getSubRowEnd(targetLine, targetSubRow);
            int subRowLen = Math.max(0, colEnd - colOffset);
            int colInSub = colInSubRow(cursor.line, cursor.column);
            int targetCol = colOffset + Math.min(colInSub, subRowLen);
            setCursorPosition(targetLine, targetCol, select);
        }
    }

    /**
     * Deletes the word before (forward=false) or after (forward=true) the caret.
     */
    public void deleteWord(boolean forward) {
        flushActiveComposingToUndo();
        if (hasSelection()) {
            performForwardDelete();
            return;
        }

        ContentPosition target = findWordBoundary(cursor, forward);
        if (target.isSameAs(cursor)) return;

        ContentPosition startPos = forward ? cursor : target;
        ContentPosition endPos = forward ? target : cursor;

        int startFlat = content.flatOffset(startPos);
        int endFlat = content.flatOffset(endPos);
        if (startFlat >= endFlat) return;

        String deleted;
        try {
            deleted = content.getSubstring(startFlat, endFlat);
        } catch (Exception e) {
            deleted = "";
        }

        ContentPosition beforeCursor = cursor;
        final String finalDeleted = deleted;
        executeDeletion(() -> {
            cursor = startPos;
            selectionAnchor = null;
            deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                    startFlat, finalDeleted, snapshotAt(beforeCursor, null), snapshotAt(startPos, null));
        });

        cursorVisible = true;
        if (!isFocused()) {
            requestFocus();
        }
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Executes an editor-level KeyCommand mapped to text manipulation.
     * Returns true if handled, false otherwise.
     */
    public boolean executeEditorCommand(@NonNull KeyCommand cmd) {
        switch (cmd) {
            case UNDO:
                undo();
                return true;
            case REDO:
                redo();
                return true;
            case SELECT_ALL:
                selectAll();
                return true;
            case CUT:
                executeCut();
                return true;
            case COPY:
                executeCopy();
                return true;
            case PASTE:
                paste();
                return true;
            case DUPLICATE_LINE:
                duplicateLine();
                return true;
            case DELETE_LINE:
                deleteLine();
                return true;
            case MOVE_LINE_UP:
                moveLine(true);
                return true;
            case MOVE_LINE_DOWN:
                moveLine(false);
                return true;
            case COPY_LINE_UP:
                copyLine(true);
                return true;
            case COPY_LINE_DOWN:
                copyLine(false);
                return true;
            case TOGGLE_COMMENT:
                toggleComment();
                return true;
            case INDENT:
                indent();
                return true;
            case OUTDENT:
                outdent();
                return true;
            case INSERT_LINE_BELOW:
                insertLineBelow();
                return true;
            case INSERT_LINE_ABOVE:
                insertLineAbove();
                return true;
            default:
                return false;
        }
    }

    /**
     * Copies active selection to clipboard, or entire current line if no selection.
     */
    public void executeCopy() {
        if (hasSelection()) {
            copySelection();
        } else {
            copyCurrentLine();
        }
    }

    private void copyCurrentLine() {
        int line = cursor.line;
        if (line < 0 || line >= content.lineCount()) return;
        String lineText = content.getLineCopy(line) + "\n";
        ClipboardManager clipboard = (ClipboardManager) getContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("code", lineText));
        }
    }

    /**
     * Cuts active selection to clipboard, or entire current line if no selection.
     */
    public void executeCut() {
        if (hasSelection()) {
            cutSelection();
        } else {
            cutCurrentLine();
        }
    }

    private void cutCurrentLine() {
        copyCurrentLine();
        deleteLine();
    }

    /**
     * Duplicates current selection or current line.
     */
    public void duplicateLine() {
        if (hasSelection()) {
            int start = getSelectionStart();
            int end = getSelectionEnd();
            if (start < end) {
                String selected;
                try {
                    selected = content.getSubstring(start, end);
                } catch (Exception e) {
                    selected = "";
                }
                if (!selected.isEmpty()) {
                    ContentPosition endPos = content.positionAt(end);
                    UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
                    content.insert(endPos.line, endPos.column, selected);
                    ContentPosition newEndPos = UndoStack.advancePosition(endPos.line, endPos.column, selected);
                    selectionAnchor = endPos;
                    cursor = newEndPos;
                    UndoStack.EditorSnapshot after = snapshotAt(cursor, selectionAnchor);
                    undoStack.recordInsert(endPos.line, endPos.column, selected, before, after);
                    undoStack.commitPending();
                    invalidate();
                    scheduleHighlight();
                    notifySelectionChanged();
                    return;
                }
            }
        }

        int line = cursor.line;
        if (line < 0 || line >= content.lineCount()) return;
        String lineText = content.getLineCopy(line);
        int col = cursor.column;
        UndoStack.EditorSnapshot before = snapshotAt(cursor, null);

        int lineLen = content.lineLength(line);
        content.insert(line, lineLen, "\n" + lineText);
        ContentPosition newCursor = new ContentPosition(line + 1, Math.min(col, lineText.length()));
        UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);
        undoStack.recordInsert(line, lineLen, "\n" + lineText, before, after);
        undoStack.commitPending();

        cursor = newCursor;
        selectionAnchor = null;
        cursorVisible = true;
        scheduleBlink();
        if (!isFocused()) {
            requestFocus();
        }
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Deletes the entire current line with atomic undo.
     */
    public void deleteLine() {
        executeDeletion(this::deleteLineInternal);
    }

    private void deleteLineInternal() {
        int line = cursor.line;
        int lineCount = content.lineCount();
        if (lineCount == 0) return;

        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
        String deletedText;
        ContentPosition newCursor;

        if (lineCount == 1) {
            int len = content.lineLength(0);
            if (len == 0) return;
            deletedText = content.getLineCopy(0);
            content.delete(0, 0, 0, len);
            newCursor = new ContentPosition(0, 0);
            UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);
            undoStack.recordDelete(0, 0, 0, len, deletedText, before, after);
        } else if (line < lineCount - 1) {
            deletedText = content.getLineCopy(line) + "\n";
            content.delete(line, 0, line + 1, 0);
            int nextLen = content.lineLength(line);
            newCursor = new ContentPosition(line, Math.min(cursor.column, nextLen));
            UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);
            undoStack.recordDelete(line, 0, line + 1, 0, deletedText, before, after);
        } else {
            int prevLen = content.lineLength(line - 1);
            int curLen = content.lineLength(line);
            deletedText = "\n" + content.getLineCopy(line);
            content.delete(line - 1, prevLen, line, curLen);
            newCursor = new ContentPosition(line - 1, Math.min(cursor.column, prevLen));
            UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);
            undoStack.recordDelete(line - 1, prevLen, line, curLen, deletedText, before, after);
        }

        undoStack.commitPending();
        cursor = newCursor;
        selectionAnchor = null;
        cursorVisible = true;
        scheduleBlink();
        if (!isFocused()) {
            requestFocus();
        }
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Moves the current line or selected lines up or down.
     */
    public void moveLine(boolean up) {
        int startLine, endLine;
        if (hasSelection()) {
            int s = getSelectionStart();
            int e = getSelectionEnd();
            startLine = content.positionAt(s).line;
            ContentPosition endPos = content.positionAt(e);
            endLine = (endPos.column == 0 && endPos.line > startLine) ? endPos.line - 1 : endPos.line;
        } else {
            startLine = cursor.line;
            endLine = cursor.line;
        }

        if (up) {
            if (startLine <= 0) return;
            undoStack.beginAtomicGroup();
            try {
                String prevLineText = content.getLineCopy(startLine - 1);
                UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);

                content.delete(startLine - 1, 0, startLine, 0);
                undoStack.recordDelete(startLine - 1, 0, startLine, 0, prevLineText + "\n", before, null);

                int targetLine = endLine - 1;
                int targetLineLen = content.lineLength(targetLine);
                content.insert(targetLine, targetLineLen, "\n" + prevLineText);

                int cursorCol = cursor.column;
                cursor = new ContentPosition(cursor.line - 1, Math.min(cursorCol, content.lineLength(cursor.line - 1)));
                if (selectionAnchor != null) {
                    selectionAnchor = new ContentPosition(selectionAnchor.line - 1,
                            Math.min(selectionAnchor.column, content.lineLength(selectionAnchor.line - 1)));
                }
                UndoStack.EditorSnapshot after = snapshotAt(cursor, selectionAnchor);
                undoStack.recordInsert(targetLine, targetLineLen, "\n" + prevLineText, null, after);
            } finally {
                undoStack.endAtomicGroup();
            }
        } else {
            int lineCount = content.lineCount();
            if (endLine >= lineCount - 1) return;
            undoStack.beginAtomicGroup();
            try {
                String nextLineText = content.getLineCopy(endLine + 1);
                UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);

                if (endLine + 1 == lineCount - 1) {
                    int lenBefore = content.lineLength(endLine);
                    content.delete(endLine, lenBefore, endLine + 1, content.lineLength(endLine + 1));
                    undoStack.recordDelete(endLine, lenBefore, endLine + 1, content.lineLength(endLine + 1),
                            "\n" + nextLineText, before, null);
                } else {
                    content.delete(endLine + 1, 0, endLine + 2, 0);
                    undoStack.recordDelete(endLine + 1, 0, endLine + 2, 0,
                            nextLineText + "\n", before, null);
                }
                content.insert(startLine, 0, nextLineText + "\n");

                int cursorCol = cursor.column;
                cursor = new ContentPosition(cursor.line + 1, Math.min(cursorCol, content.lineLength(cursor.line + 1)));
                if (selectionAnchor != null) {
                    selectionAnchor = new ContentPosition(selectionAnchor.line + 1,
                            Math.min(selectionAnchor.column, content.lineLength(selectionAnchor.line + 1)));
                }
                UndoStack.EditorSnapshot after = snapshotAt(cursor, selectionAnchor);
                undoStack.recordInsert(startLine, 0, nextLineText + "\n", null, after);
            } finally {
                undoStack.endAtomicGroup();
            }
        }

        cursorVisible = true;
        scheduleBlink();
        if (!isFocused()) {
            requestFocus();
        }
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Copies the current line or selected lines above or below.
     */
    public void copyLine(boolean up) {
        int startLine, endLine;
        if (hasSelection()) {
            int s = getSelectionStart();
            int e = getSelectionEnd();
            startLine = content.positionAt(s).line;
            ContentPosition endPos = content.positionAt(e);
            endLine = (endPos.column == 0 && endPos.line > startLine) ? endPos.line - 1 : endPos.line;
        } else {
            startLine = cursor.line;
            endLine = cursor.line;
        }

        StringBuilder block = new StringBuilder();
        for (int l = startLine; l <= endLine; l++) {
            if (l > startLine) block.append('\n');
            block.append(content.getLineCopy(l));
        }
        String blockText = block.toString();
        int numLines = endLine - startLine + 1;

        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
        undoStack.beginAtomicGroup();
        try {
            if (up) {
                content.insert(startLine, 0, blockText + "\n");
                ContentPosition newCursor = new ContentPosition(cursor.line, cursor.column);
                UndoStack.EditorSnapshot after = snapshotAt(newCursor, selectionAnchor);
                undoStack.recordInsert(startLine, 0, blockText + "\n", before, after);
            } else {
                ContentPosition newCursor = new ContentPosition(cursor.line + numLines, cursor.column);
                ContentPosition newAnchor = selectionAnchor != null
                        ? new ContentPosition(selectionAnchor.line + numLines, selectionAnchor.column) : null;
                UndoStack.EditorSnapshot after = snapshotAt(newCursor, newAnchor);
                if (endLine == content.lineCount() - 1) {
                    int targetCol = content.lineLength(endLine);
                    content.insert(endLine, targetCol, "\n" + blockText);
                    undoStack.recordInsert(endLine, targetCol, "\n" + blockText, before, after);
                } else {
                    content.insert(endLine + 1, 0, blockText + "\n");
                    undoStack.recordInsert(endLine + 1, 0, blockText + "\n", before, after);
                }
                cursor = newCursor;
                selectionAnchor = newAnchor;
            }
        } finally {
            undoStack.endAtomicGroup();
        }

        cursorVisible = true;
        scheduleBlink();
        if (!isFocused()) {
            requestFocus();
        }
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Inserts a newline below the current line preserving indentation.
     */
    public void insertLineBelow() {
        int line = cursor.line;
        int lineLen = content.lineLength(line);
        String lineText = content.getLineCopy(line);
        String indent = getLeadingWhitespace(lineText);

        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
        String toInsert = "\n" + indent;
        content.insert(line, lineLen, toInsert);
        ContentPosition newCursor = new ContentPosition(line + 1, indent.length());
        UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);
        undoStack.recordInsert(line, lineLen, toInsert, before, after);
        undoStack.commitPending();

        cursor = newCursor;
        selectionAnchor = null;
        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Inserts a newline above the current line preserving indentation.
     */
    public void insertLineAbove() {
        int line = cursor.line;
        String lineText = content.getLineCopy(line);
        String indent = getLeadingWhitespace(lineText);

        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
        String toInsert = indent + "\n";
        content.insert(line, 0, toInsert);
        ContentPosition newCursor = new ContentPosition(line, indent.length());
        UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);
        undoStack.recordInsert(line, 0, toInsert, before, after);
        undoStack.commitPending();

        cursor = newCursor;
        selectionAnchor = null;
        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Indents current line or selected lines.
     */
    public void indent() {
        if (hasSelection()) {
            int s = getSelectionStart();
            int e = getSelectionEnd();
            ContentPosition startPos = content.positionAt(s);
            ContentPosition endPos = content.positionAt(e);
            int startLine = startPos.line;
            int endLine = (endPos.column == 0 && endPos.line > startLine) ? endPos.line - 1 : endPos.line;

            String spaces = buildTabSpaces();
            UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
            ContentPosition newCursor = new ContentPosition(cursor.line, cursor.column + spaces.length());
            ContentPosition newAnchor = selectionAnchor != null
                    ? new ContentPosition(selectionAnchor.line, selectionAnchor.column + spaces.length()) : null;
            UndoStack.EditorSnapshot after = snapshotAt(newCursor, newAnchor);
            undoStack.beginAtomicGroup();
            try {
                for (int l = startLine; l <= endLine; l++) {
                    content.insert(l, 0, spaces);
                    undoStack.recordInsert(l, 0, spaces, before, after);
                }
                cursor = newCursor;
                selectionAnchor = newAnchor;
            } finally {
                undoStack.endAtomicGroup();
            }
            invalidate();
            scheduleHighlight();
            notifySelectionChanged();
        } else {
            int start = getSelectionStart();
            String spaces = buildTabSpaces();
            ContentPosition startPos = content.positionAt(start);
            UndoStack.EditorSnapshot before = snapshotAt(cursor, null);
            content.insert(startPos.line, startPos.column, spaces);
            ContentPosition newCursor = content.positionAt(start + spaces.length());
            UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);
            undoStack.recordInsert(startPos.line, startPos.column, spaces, before, after);
            cursor = newCursor;
            selectionAnchor = null;
            cursorVisible = true;
            scheduleBlink();
            post(this::ensureCursorVisible);
            invalidate();
            scheduleHighlight();
        }
    }

    /**
     * Outdents current line or selected lines.
     */
    public void outdent() {
        int startLine, endLine;
        if (hasSelection()) {
            int s = getSelectionStart();
            int e = getSelectionEnd();
            ContentPosition startPos = content.positionAt(s);
            ContentPosition endPos = content.positionAt(e);
            startLine = startPos.line;
            endLine = (endPos.column == 0 && endPos.line > startLine) ? endPos.line - 1 : endPos.line;
        } else {
            startLine = cursor.line;
            endLine = cursor.line;
        }

        int tabSize = tabSpaces != null ? tabSpaces.length() : 4;
        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
        ContentPosition newCursor = new ContentPosition(cursor.line, Math.max(0, cursor.column - tabSize));
        ContentPosition newAnchor = selectionAnchor != null
                ? new ContentPosition(selectionAnchor.line, Math.max(0, selectionAnchor.column - tabSize)) : null;
        UndoStack.EditorSnapshot after = snapshotAt(newCursor, newAnchor);
        boolean modified = false;

        undoStack.beginAtomicGroup();
        try {
            for (int l = startLine; l <= endLine; l++) {
                int lineLen = content.lineLength(l);
                if (lineLen == 0) continue;
                int removeChars = 0;
                if (content.charAt(l, 0) == '\t') {
                    removeChars = 1;
                } else {
                    while (removeChars < tabSize && removeChars < lineLen && content.charAt(l, removeChars) == ' ') {
                        removeChars++;
                    }
                }
                if (removeChars > 0) {
                    String removed = content.getLineCopy(l).substring(0, removeChars);
                    content.delete(l, 0, l, removeChars);
                    undoStack.recordDelete(l, 0, l, removeChars, removed, before, after);
                    modified = true;
                }
            }
            if (modified) {
                cursor = newCursor;
                selectionAnchor = newAnchor;
            }
        } finally {
            undoStack.endAtomicGroup();
        }

        if (modified) {
            cursorVisible = true;
            scheduleBlink();
            post(this::ensureCursorVisible);
            invalidate();
            scheduleHighlight();
            notifySelectionChanged();
        }
    }

    /**
     * Toggles comment on the current line or selection.
     */
    public void toggleComment() {
        int startLine, endLine;
        if (hasSelection()) {
            int s = getSelectionStart();
            int e = getSelectionEnd();
            startLine = content.positionAt(s).line;
            ContentPosition endPos = content.positionAt(e);
            endLine = (endPos.column == 0 && endPos.line > startLine) ? endPos.line - 1 : endPos.line;
        } else {
            startLine = cursor.line;
            endLine = cursor.line;
        }

        EditorCommentHelper.CommentResult result = EditorCommentHelper.toggleComment(
                content, undoStack, startLine, endLine, fileType, cursor, selectionAnchor);

        cursor = result.newCursor;
        selectionAnchor = result.newSelectionAnchor;
        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    private static String getLeadingWhitespace(String s) {
        if (s == null) return "";
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return s.substring(0, i);
    }

    // Hardware-keyboard helpers (called from onKeyDown)

    /**
     * Inserts {@code text} at the current cursor position from the hardware keyboard.
     * Triggers auto-indent for {@code "\n"} and auto-close for single bracket characters.
     * Mirrors {@code CodeInputConnection.insertAtCursor()} but accessible from the outer class.
     */
    void performInsertText() {

        ContentPosition selAnchorBefore = selectionAnchor;
        ContentPosition beforeCursor = cursor;
        String deletedSel = "";
        ContentPosition delStart = null;
        ContentPosition delEnd = null;

        // Delete selection first if any
        if (selectionAnchor != null) {
            int start = getSelectionStart();
            int end = getSelectionEnd();
            if (start != end) {
                delStart = content.positionAt(start);
                delEnd = content.positionAt(end);
                try {
                    deletedSel = content.getSubstring(start, end);
                } catch (Exception e) {
                    deletedSel = "";
                }
                content.delete(delStart.line, delStart.column, delEnd.line, delEnd.column);
                cursor = delStart;
            }
            selectionAnchor = null;
        }

        int beforeFlat = content.flatOffset(cursor);
        ContentPosition insertStart = cursor;
        boolean mayHaveSideEffects = true;
        if (mayHaveSideEffects) {
            undoStack.beginAtomicGroup();
        }

        content.insert(cursor.line, cursor.column, "\n");
        // Advance cursor past inserted text
        ContentPosition after = cursor;
        for (int i = 0; i < "\n".length(); i++) {
            after = new ContentPosition(after.line + 1, 0);
        }
        if (!deletedSel.isEmpty()) {
            undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                    deletedSel, "\n", snapshotAt(beforeCursor, selAnchorBefore), snapshotAt(after, null));
        } else {
            undoStack.recordInsert(insertStart.line, insertStart.column, "\n",
                    snapshotAt(insertStart, null), snapshotAt(after, null));
        }
        cursor = after;
        selectionAnchor = null;
        // Side effects
        if (mayHaveSideEffects) {
            char typed = '\n';
            if (autoCloseBrackets) {
                handleAutoClose(content, beforeFlat + 1, typed);
            }
            int indentTextEnd = Math.min(content.totalLength(), beforeFlat + 2);
            handleAutoIndent(content.getSubstring(0, indentTextEnd), beforeFlat);
            mainHandler.post(undoStack::endAtomicGroup);
        }
        invalidate();
        cursorVisible = true;
        scheduleBlink();
        scheduleHighlight();
        cancelAutoComplete();
        mainHandler.removeCallbacks(bracketMatchRunnable);
        mainHandler.postDelayed(bracketMatchRunnable, 150);
    }

    /**
     * Returns a {@link CharSequence} view of the full document content.
     * {@code toString()} materialises the full text; {@code length()} is O(1) via Content.
     */
    public CharSequence getText() {
        return content;
    }

    public void setText(CharSequence text) {
        setText(text, null);
    }

    /**
     * Returns the document length in characters (O(1)).
     */
    public int length() {
        return content.totalLength();
    }

    /**
     * Materialises the full document text as a String.
     */
    public String getTextAsString() {
        return content.getText();
    }

    public int getSelectionStart() {
        if (selectionAnchor == null) return content.flatOffset(cursor);
        return content.flatOffset(ContentPosition.min(cursor, selectionAnchor));
    }

    public int getSelectionEnd() {
        if (selectionAnchor == null) return content.flatOffset(cursor);
        return content.flatOffset(ContentPosition.max(cursor, selectionAnchor));
    }

    public int getCursorLine() {
        return cursor.line;
    }

    public int getCursorColumn() {
        return cursor.column;
    }

    public void setLspBridge(LspEditorBridge bridge) {
        this.lspBridge = bridge;
    }

    public LspEditorBridge getLspBridge() {
        return lspBridge;
    }

    public void setLspNavigationToolbar(LspNavigationToolbar toolbar) {
        this.lspNavigationToolbar = toolbar;
    }

    public boolean isTypingText() {
        return isTypingText;
    }

    public SignatureHelp getPendingSignatureHelp() {
        return pendingSignatureHelp;
    }

    private void showAutoComplete(java.util.List<CompletionItem> items, int offset) {
        if (autoCompletePopup == null || items == null || items.isEmpty()) {
            dismissAutoCompletePopup();
            return;
        }
        if (signatureHintPopup != null && signatureHintPopup.isShowing()) {
            signatureHintPopup.dismiss();
        }
        if (lspNavigationToolbar != null && lspNavigationToolbar.isVisible()) {
            lspNavigationToolbar.hide();
        }
        autoCompletePopup.show(items, this, offset);
    }

    /**
     * Displays LSP-generated completion items in the autocomplete popup.
     * Called on the main thread by {@link com.cocode.vcode.ide.core.lsp.LspEditorBridge}
     * after the LSP server returns its result.
     *
     * @param items the completion items to show; must not be null or empty
     */
    public void showLspCompletions(java.util.List<CompletionItem> items) {
        showAutoComplete(items, getSelectionStart());
    }

    /**
     * Appends deferred project symbols to the active autocomplete popup without resetting
     * scroll position or keyboard selection.
     */
    public void appendLspCompletions(java.util.List<CompletionItem> items) {
        if (autoCompletePopup != null && autoCompletePopup.isShowing()) {
            autoCompletePopup.appendItems(items);
        }
    }

    /**
     * Dismisses the autocomplete popup if it is currently showing.
     * Called by {@link com.cocode.vcode.ide.core.lsp.LspEditorBridge} when the LSP
     * server returns an empty completion list for the current position.
     */
    public void dismissAutoCompletePopup() {
        if (autoCompletePopup != null) {
            autoCompletePopup.dismiss();
        }
        if (pendingSignatureHelp != null) {
            SignatureHelp help = pendingSignatureHelp;
            pendingSignatureHelp = null;
            showSignatureHint(help);
        }
    }

    public void showSignatureHint(SignatureHelp help) {
        int flatCursor = (content != null && cursor != null) ? content.flatOffset(cursor) : -1;
        if (help == null || (flatCursor >= 0 && isInsideImportStatement(flatCursor))) {
            dismissSignatureHint();
            return;
        }
        if (isAutoCompleteVisible()) {
            pendingSignatureHelp = help;
            if (signatureHintPopup != null) {
                signatureHintPopup.dismiss();
            }
            return;
        }
        if (lspNavigationToolbar != null && lspNavigationToolbar.isVisible()) {
            lspNavigationToolbar.hide();
        }
        signatureHintPopup.show(help, this, flatCursor);
    }

    public void dismissSignatureHint() {
        pendingSignatureHelp = null;
        if (signatureHintPopup != null) {
            signatureHintPopup.dismiss();
        }
    }

    public boolean isSignatureHintVisible() {
        return (signatureHintPopup != null && signatureHintPopup.isShowing()) || pendingSignatureHelp != null;
    }

    public boolean isSignatureHintShowing() {
        return signatureHintPopup != null && signatureHintPopup.isShowing();
    }

    public void showHoverDoc(Hover info) {
        if (info == null || hoverDocPopup == null) {
            dismissHoverDoc();
            return;
        }
        int flatCursor = content.flatOffset(cursor);
        hoverDocPopup.show(info, this, flatCursor);
    }

    public void dismissHoverDoc() {
        if (hoverDocPopup != null) {
            hoverDocPopup.dismiss();
        }
    }

    public boolean isHoverDocVisible() {
        return hoverDocPopup != null && hoverDocPopup.isShowing();
    }

    public boolean isHoverDocShowing() {
        return hoverDocPopup != null && hoverDocPopup.isShowing();
    }

    public boolean isDocumentationPopupShowing() {
        return documentationPopup != null && documentationPopup.isShowing();
    }

    public boolean isAnyFloatingPopupShowing() {
        return isSignatureHintShowing() || isHoverDocShowing() || isDocumentationPopupShowing();
    }

    public void dismissAllFloatingPopups() {
        dismissSignatureHint();
        dismissHoverDoc();
        if (documentationPopup != null && documentationPopup.isShowing()) {
            documentationPopup.dismiss();
        }
    }

    public DocumentationPopup getDocumentationPopup() {
        return documentationPopup;
    }

    public boolean isAutoCompleteVisible() {
        return autoCompletePopup != null && autoCompletePopup.isShowing();
    }

    public boolean isAutoCompletePopupShowing() {
        return isAutoCompleteVisible();
    }

    public boolean isSnippetSessionActive() {
        return hasActiveSnippetSession();
    }

    /**
     * Language-aware prefix continuation check. Supports digits, underscores, hyphens,
     * colons (for HTML/XML), and currency symbols where appropriate.
     */
    public static boolean isPrefixContinuationChar(char c, @Nullable String languageId) {
        if (Character.isLetterOrDigit(c) || c == '_' || c == '$') {
            return true;
        }
        if (languageId != null) {
            String lower = languageId.toLowerCase(java.util.Locale.ROOT);
            if ("html".equals(lower) || "xml".equals(lower)) {
                return c == '-' || c == '_' || c == ':';
            }
            if ("css".equals(lower) || "scss".equals(lower)) {
                return c == '-' || c == '_';
            }
        }
        return false;
    }

    /**
     * Returns true if {@code c} is a legal identifier character (letter, digit, _, $).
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

    public boolean isIdentifierCharForCurrentFile(char c) {
        return isPrefixContinuationChar(c, fileType != null ? fileType.getLspLanguageId() : null);
    }

    public boolean isPrefixContinuationString(@Nullable CharSequence s) {
        if (s == null || s.length() == 0) return false;
        String langId = fileType != null ? fileType.getLspLanguageId() : null;
        for (int i = 0; i < s.length(); i++) {
            if (!isPrefixContinuationChar(s.charAt(i), langId)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks if a typed dollar sign at the caret forms part of a template literal trigger (${ or `$).
     */
    public boolean isDollarTemplateTriggerAtCursor() {
        if (content == null || cursor == null) return false;
        int cLine = cursor.line;
        int cCol = cursor.column;
        if (cLine < 0 || cLine >= content.lineCount()) return false;
        int lineLen = content.lineLength(cLine);
        char prev = cCol >= 2 ? content.charAt(cLine, cCol - 2) : '\0';
        char next = cCol < lineLen ? content.charAt(cLine, cCol) : '\0';
        return prev == '`' || next == '{';
    }

    /**
     * Extracts the identifier prefix immediately preceding the cursor on the current line.
     */
    public String getWordBeforeCursor() {
        if (content == null || cursor == null) return "";
        int line = cursor.line;
        int col = cursor.column;
        if (line < 0 || line >= content.lineCount() || col <= 0) return "";
        int len = content.lineLength(line);
        col = Math.min(col, len);
        int start = col;
        while (start > 0) {
            char c = content.charAt(line, start - 1);
            if (isIdentifierCharForCurrentFile(c)) {
                start--;
            } else {
                break;
            }
        }
        if (start == col) return "";
        StringBuilder sb = new StringBuilder(col - start);
        for (int i = start; i < col; i++) {
            sb.append(content.charAt(line, i));
        }
        return sb.toString();
    }

    /**
     * Re-filters and re-ranks currently displayed completion suggestions in memory
     * on the UI thread without background latency (<1ms).
     */
    public boolean refilterAutoCompletePopup() {
        if (autoCompletePopup != null && autoCompletePopup.isShowing()) {
            String prefix = getWordBeforeCursor();
            int offset = content != null && cursor != null ? content.flatOffset(cursor) : 0;
            return autoCompletePopup.filterAndRank(prefix, offset);
        }
        return false;
    }

    /**
     * Checks if a debounced background completion query should run even after an instant
     * UI re-filter (e.g. prefix was shortened via backspace or initial matches were clamped).
     */
    public boolean shouldScheduleBackgroundCompletionRefresh() {
        if (autoCompletePopup == null || !autoCompletePopup.isShowing()) {
            return true;
        }
        if (autoCompletePopup.getBaseItemCount() >= 35) {
            return true;
        }
        String initialPrefix = autoCompletePopup.getInitialPrefix();
        String currentPrefix = getWordBeforeCursor();
        if (initialPrefix != null && currentPrefix.length() < initialPrefix.length()) {
            return true;
        }
        return false;
    }

    @VisibleForTesting
    @Nullable
    public AutoCompletePopup getAutoCompletePopupForTest() {
        return autoCompletePopup;
    }

    @VisibleForTesting
    @Nullable
    public SignatureHintPopup getSignatureHintPopupForTest() {
        return signatureHintPopup;
    }

    @VisibleForTesting
    @Nullable
    public HoverDocPopup getHoverDocPopupForTest() {
        return hoverDocPopup;
    }

    @VisibleForTesting
    @Nullable
    public SnippetSession getActiveSnippetSessionForTest() {
        return activeSnippetSession;
    }

    @VisibleForTesting
    @NonNull
    public ContentPosition getCursorPositionForTest() {
        return cursor;
    }

    @VisibleForTesting
    @Nullable
    public ContentPosition getSelectionAnchorForTest() {
        return selectionAnchor;
    }

    @VisibleForTesting
    @Nullable
    public int[] getLineWrapBreaksForTest(int line) {
        if (lineWrapBreaks == null || line < 0 || line >= lineWrapBreaks.length) {
            return null;
        }
        return lineWrapBreaks[line];
    }

    @VisibleForTesting
    public int getLineWrapBreaksCountForTest() {
        return lineWrapBreaks != null ? lineWrapBreaks.length : 0;
    }

    @VisibleForTesting
    public int getTotalVisualRowsForTest() {
        return totalVisualRows;
    }

    public boolean isProgrammaticChange() {
        return isProgrammaticChange;
    }

    public boolean isReloadingExternalContent() {
        return isReloadingExternalContent;
    }

    public void setOnExternalReloadListener(@Nullable OnExternalReloadListener listener) {
        this.externalReloadListener = listener;
    }

    public void setProgrammaticChange(boolean programmatic) {
        this.isProgrammaticChange = programmatic;
    }

    public boolean isDeletingText() {
        return isDeletingText;
    }

    public boolean isAutoClosing() {
        return isAutoClosing;
    }

    public boolean isUndoRedoActive() {
        return isUndoRedoActive;
    }

    public boolean isApplyingHighlight() {
        return isApplyingHighlight;
    }

    public boolean wasAutoCompleteVisibleBeforeDelete() {
        return wasAutoCompleteVisibleBeforeDelete;
    }

    static boolean isCompletionTerminator(char c) {
        return c == ';' || c == '\n' || c == '\r' || Character.isWhitespace(c)
                || c == ')' || c == ']' || c == '}';
    }

    static boolean endsWithCompletionTerminator(@Nullable String text) {
        if (text == null || text.isEmpty()) return false;
        return isCompletionTerminator(text.charAt(text.length() - 1));
    }

    public void cancelPendingAutoComplete() {
        mainHandler.removeCallbacks(autoCompleteRunnable);
        if (lspBridge != null) {
            lspBridge.cancelPendingCompletion();
        }
    }

    public void cancelAutoComplete() {
        cancelPendingAutoComplete();
        dismissAutoCompletePopup();
        dismissHoverDoc();
    }

    void executeDeletion(Runnable deletionAction) {
        flushActiveComposingToUndo();
        boolean wasVisible = isAutoCompleteVisible();
        isDeletingText = true;
        wasAutoCompleteVisibleBeforeDelete = wasVisible;
        char deletedChar = '\0';
        boolean singleCharDeleted = false;
        if (wasVisible && content != null && cursor != null) {
            if (hasSelection()) {
                int start = getSelectionStart();
                int end = getSelectionEnd();
                if (end - start == 1) {
                    ContentPosition p = content.positionAt(start);
                    if (p.line < content.lineCount() && p.column < content.lineLength(p.line)) {
                        deletedChar = content.charAt(p.line, p.column);
                        singleCharDeleted = true;
                    }
                }
            } else {
                int flat = content.flatOffset(cursor);
                if (flat > 0) {
                    ContentPosition p = content.positionAt(flat - 1);
                    if (p.line < content.lineCount() && p.column < content.lineLength(p.line)) {
                        deletedChar = content.charAt(p.line, p.column);
                        singleCharDeleted = true;
                    }
                }
            }
        }
        try {
            deletionAction.run();
        } finally {
            isDeletingText = false;
        }
        if (wasVisible) {
            String wordAfterDelete = getWordBeforeCursor();
            if (!wordAfterDelete.isEmpty() && isPrefixContinuationString(wordAfterDelete)) {
                // Instantly re-filter and re-rank on deletion when an active prefix remains (<1ms)
                refilterAutoCompletePopup();
                scheduleAutoComplete();
            } else if (singleCharDeleted && (deletedChar == '.' || deletedChar == ':' || deletedChar == '<' || deletedChar == '/' || deletedChar == '@')) {
                // Backspacing over a trigger character terminates active member/tag completion
                dismissAutoCompletePopup();
                cancelAutoComplete();
            } else {
                scheduleAutoComplete();
            }
        } else {
            cancelAutoComplete();
        }
    }

    public void setSelection(int index) {
        flushActiveComposingToUndo();
        cursor = content.positionAt(Math.max(0, Math.min(index, content.totalLength())));
        selectionAnchor = null;
        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        invalidate();
        notifySelectionChanged();
    }

    public void setSelection(int start, int end) {
        flushActiveComposingToUndo();
        if (start == end) {
            selectionAnchor = null;
            cursor = content.positionAt(Math.max(0, Math.min(start, content.totalLength())));
        } else {
            selectionAnchor = content.positionAt(Math.max(0, Math.min(start, content.totalLength())));
            cursor = content.positionAt(Math.min(end, content.totalLength()));
        }
        post(this::ensureCursorVisible);
        invalidate();
        notifySelectionChanged();
    }

    /**
     * Selects all text in the document.
     */
    public void selectAll() {
        flushActiveComposingToUndo();
        selectionAnchor = ContentPosition.ZERO;
        cursor = content.positionAt(content.totalLength());
        invalidate();
        notifySelectionChanged();
    }

    /**
     * Returns true if the editor currently has a non-empty text selection.
     */
    public boolean hasSelection() {
        return selectionAnchor != null && getSelectionStart() != getSelectionEnd();
    }

    /**
     * Returns true if the entire document is currently selected.
     */
    public boolean isAllSelected() {
        return hasSelection() && getSelectionStart() == 0 && getSelectionEnd() >= length();
    }

    /**
     * Collapses the selection to the cursor position (clears selection without moving cursor).
     */
    public void collapseSelection() {
        flushActiveComposingToUndo();
        selectionAnchor = null;
        invalidate();
        notifySelectionChanged();
    }

    /**
     * Cuts the current selection to the system clipboard.
     */
    public void cutSelection() {
        if (selectionAnchor == null) return;
        copySelectionToClipboard();
        int start = getSelectionStart();
        int end = getSelectionEnd();
        if (start >= end) {
            selectionAnchor = null;
            invalidate();
            notifySelectionChanged();
            return;
        }
        ContentPosition startPos = content.positionAt(start);
        ContentPosition endPos = content.positionAt(end);
        ContentPosition selAnchorBefore = selectionAnchor;
        ContentPosition beforeCursor = cursor;
        String deleted;
        try {
            deleted = content.getSubstring(start, end);
        } catch (Exception e) {
            deleted = "";
        }
        final String finalDeleted = deleted;
        executeDeletion(() -> {
            cursor = startPos;
            selectionAnchor = null;
            deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                    start, finalDeleted, snapshotAt(beforeCursor, selAnchorBefore), snapshotAt(startPos, null));
        });
        undoStack.commitPending();
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Copies the current selection to the system clipboard (no document mutation).
     */
    public void copySelection() {
        copySelectionToClipboard();
        collapseSelection();
    }

    /**
     * Internal helper: copies selected text to clipboard without changing selection state.
     */
    private void copySelectionToClipboard() {
        if (selectionAnchor == null) return;
        int start = getSelectionStart();
        int end = getSelectionEnd();
        if (start >= end) return;
        try {
            String selectedText = content.getSubstring(start, end);
            ClipboardManager clipboard = (ClipboardManager) getContext()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("code", selectedText));
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Pastes clipboard text at the current cursor position.
     */
    public void paste() {
        ClipboardManager clipboard = (ClipboardManager) getContext()
                .getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null || !clipboard.hasPrimaryClip()) return;
        ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence text = clip.getItemAt(0).coerceToText(getContext());
        if (text == null || text.length() == 0) return;
        insertOrReplaceSelection(text.toString(), false, false);
    }

    /**
     * Inserts text at the current cursor position, replacing any active selection.
     * Records an undoable transaction and schedules syntax highlighting.
     */
    public void insertText(String textToInsert) {
        if (textToInsert == null || textToInsert.isEmpty()) return;
        insertOrReplaceSelection(textToInsert, true, true);
    }

    private void insertOrReplaceSelection(@NonNull String textToInsert,
                                          boolean dispatchContentChange,
                                          boolean showCursor) {
        flushActiveComposingToUndo();

        ContentPosition selAnchorBefore = selectionAnchor;
        ContentPosition beforeCursor = cursor;
        String deletedSel = "";
        ContentPosition delStart = null;
        ContentPosition delEnd = null;
        int selStart = -1;

        if (selectionAnchor != null) {
            selStart = getSelectionStart();
            int selEnd = getSelectionEnd();
            if (selStart != selEnd) {
                delStart = content.positionAt(selStart);
                delEnd = content.positionAt(selEnd);
                try {
                    deletedSel = content.getSubstring(selStart, selEnd);
                } catch (Exception e) {
                    deletedSel = "";
                }
            }
            selectionAnchor = null;
        }

        boolean mirrorUndo = hasActiveSnippetMirrors();
        ContentPosition newCursor;
        if (!deletedSel.isEmpty() && delStart != null && delEnd != null) {
            newCursor = UndoStack.advancePosition(delStart.line, delStart.column, textToInsert);
            UndoStack.EditorSnapshot snapBefore = snapshotAt(beforeCursor, selAnchorBefore);
            UndoStack.EditorSnapshot snapAfter = snapshotAt(newCursor, null);
            if (mirrorUndo) {
                undoStack.beginAtomicGroup();
                pendingAtomicCursorFlat = selStart + textToInsert.length();
                undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                        deletedSel, textToInsert, snapBefore, snapAfter);
            }
            try {
                content.replace(delStart.line, delStart.column, delEnd.line, delEnd.column, textToInsert);
                if (!mirrorUndo) {
                    undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                            deletedSel, textToInsert, snapBefore, snapAfter);
                    undoStack.commitPending();
                }
            } finally {
                if (mirrorUndo) {
                    int resolvedFlat = pendingAtomicCursorFlat;
                    pendingAtomicCursorFlat = -1;
                    if (resolvedFlat >= 0) {
                        newCursor = content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength())));
                    }
                    undoStack.endAtomicGroup();
                }
            }
        } else {
            ContentPosition insertStart = cursor;
            int insertStartFlat = content.flatOffset(insertStart);
            newCursor = UndoStack.advancePosition(insertStart.line, insertStart.column, textToInsert);
            UndoStack.EditorSnapshot snapBefore = snapshotAt(insertStart, null);
            UndoStack.EditorSnapshot snapAfter = snapshotAt(newCursor, null);
            if (mirrorUndo) {
                undoStack.beginAtomicGroup();
                pendingAtomicCursorFlat = insertStartFlat + textToInsert.length();
                undoStack.recordInsert(insertStart.line, insertStart.column, textToInsert, snapBefore, snapAfter);
            }
            try {
                content.insert(insertStart.line, insertStart.column, textToInsert);
                if (!mirrorUndo) {
                    undoStack.recordInsert(insertStart.line, insertStart.column, textToInsert, snapBefore, snapAfter);
                    undoStack.commitPending();
                }
            } finally {
                if (mirrorUndo) {
                    int resolvedFlat = pendingAtomicCursorFlat;
                    pendingAtomicCursorFlat = -1;
                    if (resolvedFlat >= 0) {
                        newCursor = content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength())));
                    }
                    undoStack.endAtomicGroup();
                }
            }
        }

        cursor = newCursor;
        selectionAnchor = null;
        if (showCursor) {
            cursorVisible = true;
            scheduleBlink();
        }
        invalidate();
        scheduleHighlight();
        if (dispatchContentChange) {
            dispatchContentChanged();
        }
        notifySelectionChanged();
    }

    /**
     * Wraps the current selection with opening and closing delimiters (e.g. quotes or brackets).
     * If there is no selection, inserts the paired symbols and places the cursor between them.
     */
    public void wrapSelection(String open, String close) {
        if (open == null || close == null) return;
        if (selectionAnchor == null || getSelectionStart() == getSelectionEnd()) {
            insertText(open + close);
            // Move cursor inside the pair
            if (cursor.column >= close.length()) {
                cursor = new ContentPosition(cursor.line, cursor.column - close.length());
                invalidate();
                scheduleBlink();
            }
            return;
        }

        flushActiveComposingToUndo();
        int selStart = getSelectionStart();
        int selEnd = getSelectionEnd();
        String selected;
        try {
            selected = content.getSubstring(selStart, selEnd);
        } catch (Exception e) {
            selected = "";
        }
        String wrapped = open + selected + close;
        ContentPosition selAnchorBefore = selectionAnchor;
        ContentPosition beforeCursor = cursor;
        ContentPosition delStart = content.positionAt(selStart);
        ContentPosition delEnd = content.positionAt(selEnd);
        ContentPosition newCursor = UndoStack.advancePosition(delStart.line, delStart.column, wrapped);
        UndoStack.EditorSnapshot snapBefore = snapshotAt(beforeCursor, selAnchorBefore);
        UndoStack.EditorSnapshot snapAfter = snapshotAt(newCursor, null);

        boolean mirrorUndo = hasActiveSnippetMirrors();
        if (mirrorUndo) {
            undoStack.beginAtomicGroup();
            pendingAtomicCursorFlat = selStart + wrapped.length();
            undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                    selected, wrapped, snapBefore, snapAfter);
        }
        try {
            content.replace(delStart.line, delStart.column, delEnd.line, delEnd.column, wrapped);
            if (!mirrorUndo) {
                undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                        selected, wrapped, snapBefore, snapAfter);
                undoStack.commitPending();
            }
        } finally {
            if (mirrorUndo) {
                int resolvedFlat = pendingAtomicCursorFlat;
                pendingAtomicCursorFlat = -1;
                if (resolvedFlat >= 0) {
                    newCursor = content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength())));
                }
                undoStack.endAtomicGroup();
            }
        }

        cursor = newCursor;
        selectionAnchor = null;
        cursorVisible = true;
        invalidate();
        scheduleHighlight();
        dispatchContentChanged();
        notifySelectionChanged();
        scheduleBlink();
    }

    public void beginAtomicGroup() {
        undoStack.beginAtomicGroup();
    }

    public void endAtomicGroup() {
        undoStack.endAtomicGroup();
    }

    public void replaceRange(int startLine, int startCol, int endLine, int endCol, String replacement) {
        flushActiveComposingToUndo();
        if (replacement == null) replacement = "";
        ContentPosition beforeCursor = cursor;
        ContentPosition selAnchorBefore = selectionAnchor;

        String oldText = "";
        try {
            int sOffset = content.flatOffset(new ContentPosition(startLine, startCol));
            int eOffset = content.flatOffset(new ContentPosition(endLine, endCol));
            oldText = content.getSubstring(sOffset, eOffset);
        } catch (Exception ignored) {
        }

        content.delete(startLine, startCol, endLine, endCol);
        if (!replacement.isEmpty()) {
            content.insert(startLine, startCol, replacement);
        }
        ContentPosition newCursor = UndoStack.advancePosition(startLine, startCol, replacement);

        undoStack.recordReplace(startLine, startCol, endLine, endCol,
                oldText, replacement, snapshotAt(beforeCursor, selAnchorBefore), snapshotAt(newCursor, null));
        undoStack.commitPending();

        cursor = newCursor;
        selectionAnchor = null;
        cursorVisible = true;
        invalidate();
        scheduleHighlight();
        dispatchContentChanged();
        notifySelectionChanged();
        scheduleBlink();
    }

    public String getLineText(int line) {
        if (line >= 0 && line < content.lineCount()) {
            return content.getLineCopy(line);
        }
        return "";
    }

    public void addCursorChangeListener(Runnable listener) {
        if (!cursorChangeListeners.contains(listener)) {
            cursorChangeListeners.add(listener);
        }
    }

    public void removeCursorChangeListener(Runnable listener) {
        cursorChangeListeners.remove(listener);
    }

    /**
     * Notifies any registered selection-change observer (e.g. to show/hide the SelectionToolbar).
     * Called whenever the selection state changes.
     */
    private void notifySelectionChanged() {
        cursorVisible = true;
        scheduleBlink();
        // Only show/hide the selection toolbar for genuine user-initiated selections
        // (long-press, double-tap, drag handles, selectAll).
        // IME-driven selections (backspace-slide, spacebar-slide) set
        // isSettingSelectionFromIme = true — skip the toolbar in that case.
        if (selectionChangeListener != null && !isSettingSelectionFromIme) {
            selectionChangeListener.onSelectionChanged(selectionAnchor != null);
        }
        for (Runnable listener : cursorChangeListeners) {
            listener.run();
        }

        if (activeSnippetSession != null && !isNavigatingSnippetTabstop && activeSnippetSession.isActive()) {
            int cur = content.flatOffset(cursor);
            if (cur < activeSnippetSession.getSnippetStart() || cur > activeSnippetSession.getSnippetEnd()) {
                cancelSnippetSession();
            }
        }

        if (lspNavigationToolbar != null && lspNavigationToolbar.isVisible()) {
            lspNavigationToolbar.hide();
        }

        mainHandler.removeCallbacks(cursorIdleRunnable);
        if (selectionAnchor == null) {
            mainHandler.postDelayed(cursorIdleRunnable, CURSOR_IDLE_DELAY_MS);
        }
        mainHandler.removeCallbacks(bracketMatchRunnable);
        mainHandler.postDelayed(bracketMatchRunnable, 80);

        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && imm.isActive(this) && !isSettingSelectionFromIme) {
            imm.updateSelection(this, getSelectionStart(), getSelectionEnd(), composingStart, composingEnd);
        }
    }

    public void setOnSelectionChangeListener(OnSelectionChangeListener listener) {
        this.selectionChangeListener = listener;
    }

    public void setOnCursorIdleListener(OnCursorIdleListener listener) {
        this.cursorIdleListener = listener;
    }

    public void setText(CharSequence text, Object bufferType) {
        wrapRecomputeSeq.incrementAndGet();
        if (autoCompletePopup != null) autoCompletePopup.dismiss();
        final String textStr = text != null ? text.toString() : "";
        final long myToken = ++textLoadToken;
        isSettingText = true;
        if (!textLoadListeners.isEmpty()) {
            mainHandler.post(() -> {
                for (EditorHost.TextLoadListener l : textLoadListeners) l.onTextLoadStateChanged(true);
            });
        }
        ExecutorProvider.getInstance().runOnCpu(() -> {
            Content.LoadedLines loaded;
            try {
                loaded = Content.prepareLoad(textStr);
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (myToken == textLoadToken) {
                        isSettingText = false;
                        for (EditorHost.TextLoadListener l : textLoadListeners)
                            l.onTextLoadStateChanged(false);
                    }
                });
                return;
            }
            mainHandler.post(() -> {
                if (myToken != textLoadToken) return;
                wrapRecomputeSeq.incrementAndGet();
                try {
                    content.applyLoaded(loaded);
                    resetComposingTracking();
                    cursor = ContentPosition.ZERO;
                    selectionAnchor = null;
                    undoStack.reset();
                    longestLineLength = loaded.longestLineLength;
                    longestLineDirty = false;
                    resetHighlightState();
                    SyntaxHighlighter activeHl = this.syntaxHighlighter;
                    if (activeHl != null) {
                        activeHl.setContent(content);
                    }
                    rebuildVisualLayout();
                    requestLayout();
                    invalidate();
                    scheduleHighlight();
                    notifySelectionChanged();
                } finally {
                    isSettingText = false;
                    for (EditorHost.TextLoadListener l : textLoadListeners) l.onTextLoadStateChanged(false);
                }
            });
        });
    }

    public boolean isSettingText() {
        return isSettingText;
    }

    private float fontSizeSp = 14f;

    public void setCodeEditorLayout(@Nullable CodeEditorLayout codeEditorLayout) {
        this.codeEditorLayout = codeEditorLayout;
        syncLineMetricsToGutter();
    }

    /**
     * Reconfigures editor typography, gutter metrics, word wrap break offsets, behavior flags, and
     * visible floating popups from {@link AppSettings}.
     */
    public void reconfigureFromSettings(@Nullable AppSettings settings) {
        if (settings == null) {
            return;
        }
        boolean wordWrapChanged = (this.wordWrap != settings.wordWrap);
        boolean fontSizeChanged = Math.abs(this.fontSizeSp - settings.getFontSize()) > 0.01f;
        int scrollY = getScrollY();
        int oldLineHeight = this.lineHeightPx;
        int topVisualRow = oldLineHeight > 0 ? scrollY / oldLineHeight : 0;
        int topLogicalLine = visualRowToLogicalLine(topVisualRow);
        int subRowOffset = oldLineHeight > 0 ? scrollY % oldLineHeight : 0;

        Typeface codeFont = textPaint.getTypeface();
        if (codeFont == null) {
            codeFont = FontManager.getInstance().getCodeFont(getContext());
        }
        float oldCharWidth = this.charWidth;
        int oldTabSize = this.tabSize;

        applyFontMetrics(settings.getFontSize(), codeFont);
        applyTabSizeInternal(settings.tabSize);
        this.insertSpaces = settings.insertSpaces;
        this.autoCloseBrackets = settings.isAutoCloseBrackets();
        this.autoCloseQuotes = settings.autoCloseQuotes;
        this.autoCloseHtmlTags = settings.autoCloseHtmlTags;
        this.autoIndent = settings.autoIndent;
        this.deleteMatchingPairs = settings.deleteMatchingPairs;
        this.wordWrap = settings.wordWrap;
        setRainbowBrackets(settings.rainbowBrackets);
        setBracketHighlighting(settings.bracketHighlighting);
        setShowSquigglyLines(settings.enableDiagnostics && settings.showSquigglyLines);
        setForceLargeFileHighlighting(settings.forceLargeFileHighlighting);

        syncLineMetricsToGutter();

        int lineCount = content != null ? content.lineCount() : 0;
        boolean charWidthOrTabChanged = Math.abs(this.charWidth - oldCharWidth) > 0.001f || this.tabSize != oldTabSize;
        boolean shouldThrottleWrap = this.wordWrap && charWidthOrTabChanged && lineCount > 500;

        if (shouldThrottleWrap) {
            int viewH = getHeight();
            if (viewH <= 0 && getResources() != null && getResources().getDisplayMetrics() != null) {
                viewH = getResources().getDisplayMetrics().heightPixels;
            }
            int visibleRowCount = Math.max(1, viewH / Math.max(1, lineHeightPx));
            int firstVisibleLine = Math.max(0, Math.min(lineCount - 1, topLogicalLine));
            int lastVisibleLine = Math.min(lineCount - 1, firstVisibleLine + visibleRowCount);
            int windowStart = Math.max(0, firstVisibleLine - 10);
            int windowEnd = Math.min(lineCount - 1, lastVisibleLine + 50);

            rebuildVisualLayoutViewportWindow(windowStart, windowEnd, topLogicalLine, subRowOffset);
        } else {
            invalidateAndRebuildVisualLayout();
        }

        requestLayout();
        invalidate();

        if (wordWrapChanged || fontSizeChanged) {
            int newTopVisualRow = visualRowOf(topLogicalLine);
            int targetScrollY = Math.max(0, newTopVisualRow * lineHeightPx + subRowOffset);
            boolean targetWordWrap = this.wordWrap;
            post(() -> {
                isAdjustingScrollForConfiguration = true;
                try {
                    scrollTo(targetWordWrap ? 0 : getScrollX(), targetScrollY);
                } finally {
                    isAdjustingScrollForConfiguration = false;
                }
            });
        }

        postOnAnimation(this::repositionVisiblePopups);
    }

    public void setTextSize(float sizeSp) {
        applyFontMetrics(sizeSp, textPaint.getTypeface());
        syncLineMetricsToGutter();
        invalidateAndRebuildVisualLayout();
        requestLayout();
        invalidate();
        postOnAnimation(this::repositionVisiblePopups);
    }

    private void applyFontMetrics(float sizeSp, @Nullable Typeface typeface) {
        this.fontSizeSp = sizeSp;
        if (typeface != null) {
            textPaint.setTypeface(typeface);
        }
        float textSizePx = spToPx(sizeSp, getContext());
        textPaint.setTextSize(textSizePx);
        Paint.FontMetricsInt fm = textPaint.getFontMetricsInt();
        int measuredHeight = fm.descent - fm.ascent + 2;
        float measuredChar = textPaint.measureText("m");
        float measuredSpace = textPaint.measureText(" ");
        boolean isStubbedPaint = textSizePx > 4f
                && (measuredChar <= 0f || textPaint.measureText("mm") <= 2.01f);
        lineHeightPx = (!isStubbedPaint && measuredHeight > 2)
                ? measuredHeight
                : Math.max(1, Math.round(textSizePx * 1.3f));
        charWidth = !isStubbedPaint ? measuredChar : Math.max(1f, textSizePx * 0.6f);
        spaceWidth = (!isStubbedPaint && measuredSpace > 0f) ? measuredSpace : charWidth;
    }

    private void syncLineMetricsToGutter() {
        float textSizePx = textPaint != null ? textPaint.getTextSize() : 0f;
        Typeface typeface = textPaint != null ? textPaint.getTypeface() : null;
        if (codeEditorLayout != null) {
            codeEditorLayout.syncLineMetrics(lineHeightPx, textSizePx, typeface);
        } else if (lineNumberView != null) {
            if (typeface != null) {
                lineNumberView.setTypeface(typeface);
            }
            if (textSizePx > 0f) {
                lineNumberView.setTextSize(textSizePx);
            }
            lineNumberView.setLineHeight(lineHeightPx);
            lineNumberView.updateGutterWidth(getLogicalLineCount());
            lineNumberView.invalidate();
        }
    }

    private void invalidateAndRebuildVisualLayout() {
        lineWrapBreaks = null;
        cachedWrapCharsPerRow = -1;
        visualRowStarts = null;
        rebuildVisualLayout();
    }

    private void repositionVisiblePopups() {
        int flatCursor = (content != null && cursor != null) ? content.flatOffset(cursor) : 0;
        // Recompute current screen anchor before shifting any visible popup.
        getCursorScreenCoords(flatCursor);
        if (isAutoCompletePopupShowing()) {
            autoCompletePopup.updatePosition();
        }
        if (signatureHintPopup != null && signatureHintPopup.isShowing()) {
            signatureHintPopup.updatePosition();
        }
        if (hoverDocPopup != null && hoverDocPopup.isShowing()) {
            hoverDocPopup.updatePosition();
        }
    }

    public float getCharWidth() {
        return charWidth;
    }

    public float getSpaceWidth() {
        return spaceWidth;
    }

    public float getTextSizePx() {
        return textPaint != null ? textPaint.getTextSize() : 0f;
    }

    public float getFontSizeSp() {
        return fontSizeSp;
    }

    public void zoomIn() {
        if (fontSizeSp < 36f) {
            setTextSize(Math.min(36f, fontSizeSp + 2f));
        }
    }

    public void zoomOut() {
        if (fontSizeSp > 8f) {
            setTextSize(Math.max(8f, fontSizeSp - 2f));
        }
    }

    public void zoomReset() {
        setTextSize(14f);
    }

    public Typeface getTypeface() {
        return textPaint.getTypeface();
    }

    public int getCurrentTextColor() {
        return textPaint.getColor();
    }

    public void addContentChangeListener(OnContentChangeListener listener) {
        if (listener != null && !contentChangeListeners.contains(listener)) {
            contentChangeListeners.add(listener);
        }
    }

    /**
     * Registers a listener for text-load lifecycle events (fired by {@link #setText(CharSequence, Object)}).
     * Adds to an internal list rather than replacing — safe to call from multiple independent
     * observers (e.g. a loading-state UI and {@code LspEditorBridge}) without one clobbering another.
     */
    @Override
    public void addTextLoadListener(EditorHost.TextLoadListener listener) {
        if (listener != null && !textLoadListeners.contains(listener)) {
            textLoadListeners.add(listener);
        }
    }

    @Override
    public void removeTextLoadListener(EditorHost.TextLoadListener listener) {
        textLoadListeners.remove(listener);
    }

    public void removeContentChangeListener(OnContentChangeListener listener) {
        contentChangeListeners.remove(listener);
    }

    @VisibleForTesting
    int getImeBatchDepthForTest() {
        return imeBatchDepth;
    }

    void beginImeBatchEdit() {
        imeBatchDepth++;
    }

    void endImeBatchEdit() {
        if (imeBatchDepth > 0) {
            imeBatchDepth--;
            if (imeBatchDepth == 0) {
                flushPendingImeBatch();
            }
        }
    }

    void forceUnwindImeBatchEdit() {
        if (imeBatchDepth > 0) {
            imeBatchDepth = 0;
            flushPendingImeBatch();
        }
    }

    private void flushPendingImeBatch() {
        if (pendingBatchContentChanged) {
            pendingBatchContentChanged = false;
            dispatchContentChanged();
        }
        if (pendingBatchInvalidate) {
            pendingBatchInvalidate = false;
            super.invalidate();
        }
    }

    @Override
    public void invalidate() {
        if (imeBatchDepth > 0) {
            pendingBatchInvalidate = true;
            return;
        }
        super.invalidate();
    }

    private void dispatchContentChanged() {
        if (isApplyingHighlight || isUndoRedoActive || isSettingText || isProgrammaticChange) return;
        if (imeBatchDepth > 0) {
            pendingBatchContentChanged = true;
            return;
        }
        for (OnContentChangeListener listener : contentChangeListeners) {
            listener.onContentChanged();
        }
    }

    public int getEditorLineHeight() {
        return lineHeightPx;
    }

    public int getLineHeightPx() {
        return lineHeightPx;
    }

    public int getFirstVisibleLine() {
        return visualRowToLogicalLine(getScrollY() / lineHeightPx);
    }

    public int getLogicalLineCount() {
        return content.lineCount();
    }

    /**
     * Returns the top padding of the editor in pixels — used by LineNumberView to align baselines.
     */
    public int getEditorPaddingTop() {
        return getPaddingTop();
    }

    public int[] getCursorScreenCoords(int flatOffset) {
        if (content == null || content.lineCount() == 0) {
            return new int[]{0, 0, 0};
        }
        if (wordWrap && (lineWrapBreaks == null || lineWrapBreaks.length != content.lineCount())) {
            invalidateAndRebuildVisualLayout();
        }
        int total = content.totalLength();
        int safeOffset = Math.max(0, Math.min(flatOffset, total));
        ContentPosition pos = content.positionAt(safeOffset);
        int line = Math.max(0, Math.min(pos.line, content.lineCount() - 1));
        int lineLen = content.lineLength(line);
        int col = Math.max(0, Math.min(pos.column, lineLen));
        int[] loc = new int[2];
        getLocationInWindow(loc);
        int screenX = loc[0] + (int) (getPaddingLeft() + getCursorX(line, col)) - (wordWrap ? 0 : getScrollX());
        int screenYTop = loc[1] + getPaddingTop() + absoluteVisualRow(line, col) * lineHeightPx - getScrollY();
        int screenYBottom = screenYTop + lineHeightPx;
        return new int[]{screenX, screenYTop, screenYBottom};
    }

    public void replaceRange(int absoluteStart, int absoluteEnd, String replacement) {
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
        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);

        dismissAutoCompletePopup();
        mainHandler.removeCallbacks(autoCompleteRunnable);
        isProgrammaticChange = true;
        try {
            content.replace(startPos.line, startPos.column, endPos.line, endPos.column, rep);

            ContentPosition newCursor = content.positionAt(safeStart + rep.length());
            cursor = newCursor;
            selectionAnchor = null;
            longestLineLength = content.longestLineLength();
            UndoStack.EditorSnapshot after = snapshotAt(newCursor, null);

            undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                    deletedText, rep, before, after);
        } finally {
            isProgrammaticChange = false;
        }

        cursorVisible = true;
        scheduleBlink();
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
    }

    /**
     * Applies formatted code to the editor as an atomic undoable operation,
     * preserving cursor position (clamped) and all prior undo/redo history.
     */
    public void formatText(String formattedText) {
        if (formattedText == null) return;
        flushActiveComposingToUndo();
        String currentText = content.getText();
        if (!currentText.endsWith("\n") && formattedText.endsWith("\n")) {
            formattedText = formattedText.substring(0, formattedText.length() - 1);
        }
        if (currentText.equals(formattedText)) return;

        int originalCursorFlat = getSelectionStart();
        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);

        dismissAutoCompletePopup();
        mainHandler.removeCallbacks(autoCompleteRunnable);
        isProgrammaticChange = true;
        try {
            undoStack.beginAtomicGroup();
            try {
                int lineCount = content.lineCount();
                int lastLine = lineCount > 0 ? lineCount - 1 : 0;
                int lastCol = lineCount > 0 ? content.lineLength(lastLine) : 0;

                content.replace(0, 0, lastLine, lastCol, formattedText);

                int safeCursor = Math.min(originalCursorFlat, formattedText.length());
                cursor = content.positionAt(safeCursor);
                selectionAnchor = null;
                longestLineLength = content.longestLineLength();
                UndoStack.EditorSnapshot after = snapshotAt(cursor, null);

                undoStack.recordReplace(0, 0, lastLine, lastCol, currentText, formattedText, before, after);
            } finally {
                undoStack.endAtomicGroup();
            }
        } finally {
            isProgrammaticChange = false;
        }

        cursorVisible = true;
        scheduleBlink();
        requestLayout();
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
        post(this::ensureCursorVisible);
    }

    /**
     * Updates the editor content in-place after an automatic refactoring operation (e.g. file rename or move),
     * preserving the cursor line and column, viewport scroll position, and undo/redo history.
     */
    public void updateRefactoredContent(String newContent) {
        if (newContent == null) return;
        flushActiveComposingToUndo();
        String currentText = content.getText();
        if (currentText.equals(newContent)) return;

        ContentPosition oldCursor = cursor;
        int oldFlatOffset = getSelectionStart();
        int oldScrollX = getScrollX();
        int oldScrollY = getScrollY();
        UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);

        dismissAutoCompletePopup();
        mainHandler.removeCallbacks(autoCompleteRunnable);
        isProgrammaticChange = true;
        try {
            undoStack.beginAtomicGroup();
            try {
                int lineCount = content.lineCount();
                int lastLine = lineCount > 0 ? lineCount - 1 : 0;
                int lastCol = lineCount > 0 ? content.lineLength(lastLine) : 0;

                wrapRecomputeSeq.incrementAndGet();
                content.replace(0, 0, lastLine, lastCol, newContent);

                if (oldCursor != null && oldCursor.line < content.lineCount()) {
                    int lineLen = content.lineLength(oldCursor.line);
                    cursor = new ContentPosition(oldCursor.line, Math.min(oldCursor.column, lineLen));
                } else {
                    cursor = content.positionAt(Math.min(oldFlatOffset, content.totalLength()));
                }
                selectionAnchor = null;
                longestLineLength = content.longestLineLength();
                longestLineDirty = false;
                resetHighlightState();
                rebuildVisualLayout();
                UndoStack.EditorSnapshot after = snapshotAt(cursor, null);

                undoStack.recordReplace(0, 0, lastLine, lastCol, currentText, newContent, before, after);
            } finally {
                undoStack.endAtomicGroup();
            }

            cursorVisible = true;
            scheduleBlink();
            requestLayout();
            invalidate();
            scheduleHighlight();
            notifySelectionChanged();
            scrollTo(oldScrollX, oldScrollY);
            post(() -> scrollTo(oldScrollX, oldScrollY));
            dispatchContentChanged();
        } finally {
            isProgrammaticChange = false;
        }
    }

    /**
     * Reloads external disk content cleanly into the editor in-place (e.g. from Git revert,
     * pull, checkout, or external disk sync), preserving cursor and viewport scroll position,
     * resetting the undo baseline, and strictly suppressing dirty listener events.
     */
    /**
     * Hot-reloads content into the active editor buffer from an external mutation (e.g. git
     * pull, checkout, or external disk sync), preserving cursor and viewport scroll position,
     * resetting the undo baseline, and strictly suppressing dirty listener events.
     */
    public void reloadExternalContent(String newContent) {
        reloadExternalContent(newContent, false);
    }

    /**
     * Hot-reloads content into the active editor buffer from an external mutation (e.g. git
     * pull, checkout, or external disk sync), preserving cursor and viewport scroll position,
     * resetting the undo baseline, and strictly suppressing dirty listener events.
     *
     * @param newContent  new content to load into the buffer
     * @param fileDeleted true if the underlying file was deleted on disk and the editor buffer
     *                    should be cleared and closed from language services without resurrecting
     */
    public void reloadExternalContent(String newContent, boolean fileDeleted) {
        if (newContent == null) return;
        wrapRecomputeSeq.incrementAndGet();
        // Cancel any in-flight async setText() load so stale text never overwrites a fresh reload.
        ++textLoadToken;
        if (isSettingText) {
            isSettingText = false;
            if (!textLoadListeners.isEmpty()) {
                for (EditorHost.TextLoadListener l : textLoadListeners) {
                    l.onTextLoadStateChanged(false);
                }
            }
        }

        if (fileDeleted) {
            dismissAutoCompletePopup();
            cancelSnippetSession();
            resetComposingTracking();
            Context ctx = getContext();
            InputMethodManager imm = ctx != null
                    ? (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE)
                    : null;
            if (imm != null) {
                composingRestartInputCountForTest++;
                imm.restartInput(this);
            }
            mainHandler.removeCallbacks(autoCompleteRunnable);
            isProgrammaticChange = true;
            isReloadingExternalContent = true;
            try {
                int lineCount = content.lineCount();
                int lastLine = lineCount > 0 ? lineCount - 1 : 0;
                int lastCol = lineCount > 0 ? content.lineLength(lastLine) : 0;

                wrapRecomputeSeq.incrementAndGet();
                content.replace(0, 0, lastLine, lastCol, "");

                cursor = new ContentPosition(0, 0);
                selectionAnchor = null;
                resetComposingTracking();
                longestLineLength = 0;
                longestLineDirty = false;
                resetHighlightState();
                undoStack.clear();

                rebuildVisualLayout();
                cursorVisible = true;
                requestLayout();
                invalidate();
                notifySelectionChanged();
                scrollTo(0, 0);
            } finally {
                isReloadingExternalContent = false;
                isProgrammaticChange = false;
            }
            if (externalReloadListener != null) {
                externalReloadListener.onExternalContentReloaded("");
            }
            if (lspBridge != null) {
                lspBridge.onExternalFileDeleted();
            }
            return;
        }

        String currentText = content.getText();
        if (currentText.equals(newContent)) {
            cancelSnippetSession();
            resetComposingTracking();
            undoStack.clear();
            if (externalReloadListener != null) {
                externalReloadListener.onExternalContentReloaded(newContent);
            }
            if (lspBridge != null) {
                lspBridge.onExternalContentReloaded();
            }
            return;
        }

        ContentPosition oldCursor = cursor;
        ContentPosition oldSelectionAnchor = selectionAnchor;
        int oldScrollX = getScrollX();
        int oldScrollY = getScrollY();

        dismissAutoCompletePopup();
        cancelSnippetSession();
        resetComposingTracking();
        if (lspBridge != null) {
            lspBridge.cancelPendingCompletion();
        }
        Context ctx = getContext();
        InputMethodManager imm = ctx != null
                ? (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE)
                : null;
        if (imm != null) {
            composingRestartInputCountForTest++;
            imm.restartInput(this);
        }
        mainHandler.removeCallbacks(autoCompleteRunnable);
        isProgrammaticChange = true;
        isReloadingExternalContent = true;
        try {
            int lineCount = content.lineCount();
            int lastLine = lineCount > 0 ? lineCount - 1 : 0;
            int lastCol = lineCount > 0 ? content.lineLength(lastLine) : 0;

            wrapRecomputeSeq.incrementAndGet();
            content.replace(0, 0, lastLine, lastCol, newContent);

            cursor = clampPosition(oldCursor);
            if (oldSelectionAnchor != null) {
                ContentPosition clampedAnchor = clampPosition(oldSelectionAnchor);
                selectionAnchor = clampedAnchor.isSameAs(cursor) ? null : clampedAnchor;
            } else {
                selectionAnchor = null;
            }
            resetComposingTracking();
            longestLineLength = content.longestLineLength();
            longestLineDirty = false;
            resetHighlightState();
            undoStack.clear();

            rebuildVisualLayout();
            cursorVisible = true;
            scheduleBlink();
            requestLayout();
            invalidate();
            scheduleHighlight();
            notifySelectionChanged();
            scrollTo(oldScrollX, oldScrollY);
            post(() -> scrollTo(oldScrollX, oldScrollY));
        } finally {
            isReloadingExternalContent = false;
            isProgrammaticChange = false;
        }
        if (externalReloadListener != null) {
            externalReloadListener.onExternalContentReloaded(newContent);
        }
        if (lspBridge != null) {
            lspBridge.onExternalContentReloaded();
        }
    }

    public void setSearchDecorations(List<SearchResult> results, int activeIndex) {
        this.searchDecorations = results != null ? results : new ArrayList<>();
        this.searchActiveIndex = activeIndex;
        invalidate();
    }

    public void clearSearchDecorations() {
        searchDecorations.clear();
        searchActiveIndex = -1;
        invalidate();
    }

    public void scrollToOffset(int flatOffset) {
        ContentPosition pos = content.positionAt(flatOffset);
        int targetY = pos.line * lineHeightPx;
        scrollTo(0, Math.max(0, targetY - getHeight() / 3));
    }

    public void goToPosition(int line, int column) {
        if (content == null || content.lineCount() == 0) return;
        flushActiveComposingToUndo();
        int targetLine = Math.max(0, Math.min(line - 1, content.lineCount() - 1));
        int lineLen = content.lineLength(targetLine);
        int targetCol = Math.max(0, Math.min(column > 0 ? column - 1 : 0, lineLen));
        cursor = new ContentPosition(targetLine, targetCol);
        selectionAnchor = null;

        int visualRow = absoluteVisualRow(targetLine, targetCol);
        int targetScrollY = visualRow * lineHeightPx;
        int newScrollY = Math.max(0, targetScrollY - getHeight() / 3);

        int newScrollX = 0;
        if (!wordWrap) {
            int cursorXLeft = getPaddingLeft() + (int) getCursorX(targetLine, targetCol);
            int viewWidth = getWidth() - getPaddingLeft() - getPaddingRight();
            if (viewWidth > 0) {
                int bufferX = (int) (charWidth * 6);
                if (cursorXLeft - bufferX < 0) {
                    newScrollX = 0;
                } else if (cursorXLeft + bufferX > viewWidth) {
                    newScrollX = Math.max(0, cursorXLeft - viewWidth / 3);
                }
            }
        }

        scrollTo(newScrollX, newScrollY);
        cursorVisible = true;
        scheduleBlink();
        invalidate();
        notifySelectionChanged();
        post(this::ensureCursorVisible);
    }

    public void goToLine(int line) {
        goToPosition(line, 1);
    }

    public int getLineCount() {
        return content.lineCount();
    }

    public int getCurrentLine() {
        return cursor != null ? cursor.line + 1 : 1;
    }

    public int getCurrentColumn() {
        return cursor != null ? cursor.column + 1 : 1;
    }

    public void setOnScrollChangeListener(OnScrollChangeListener listener) {
        this.scrollChangeListener = listener;
    }

    private final List<Runnable> diagnosticsChangeListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public void addDiagnosticsChangeListener(Runnable listener) {
        if (listener != null && !diagnosticsChangeListeners.contains(listener)) {
            diagnosticsChangeListeners.add(listener);
        }
    }

    public void removeDiagnosticsChangeListener(Runnable listener) {
        if (listener != null) {
            diagnosticsChangeListeners.remove(listener);
        }
    }

    private void notifyDiagnosticsChanged() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            for (Runnable listener : diagnosticsChangeListeners) {
                listener.run();
            }
        } else {
            post(() -> {
                for (Runnable listener : diagnosticsChangeListeners) {
                    listener.run();
                }
            });
        }
    }

    public void applyDiagnostics(List<Problem> problems) {
        this.currentProblems = problems != null ? new ArrayList<>(problems) : new ArrayList<>();
        invalidate();
        notifyDiagnosticsChanged();
    }

    public interface OnProblemRemovedListener {
        void onProblemRemoved(Problem problem);
    }

    private OnProblemRemovedListener onProblemRemovedListener;

    public void setOnProblemRemovedListener(OnProblemRemovedListener listener) {
        this.onProblemRemovedListener = listener;
    }

    public void removeProblem(Problem problem) {
        if (currentProblems != null && problem != null) {
            boolean removed = currentProblems.remove(problem);
            if (!removed) {
                for (int i = 0; i < currentProblems.size(); i++) {
                    Problem p = currentProblems.get(i);
                    if (p.getLine() == problem.getLine() &&
                            ((problem.getCode() != null && problem.getCode().equals(p.getCode()))
                            || (problem.getMessage() != null && problem.getMessage().equals(p.getMessage())))) {
                        currentProblems.remove(i);
                        removed = true;
                        break;
                    }
                }
            }
            if (removed) {
                invalidate();
                notifyDiagnosticsChanged();
                if (onProblemRemovedListener != null) {
                    onProblemRemovedListener.onProblemRemoved(problem);
                }
            }
        }
    }

    public List<Problem> getProblemsAtCursor() {
        if (currentProblems == null || currentProblems.isEmpty()) return java.util.Collections.emptyList();
        int curLine = cursor.line + 1;
        List<Problem> result = new ArrayList<>();
        for (Problem p : currentProblems) {
            if (p.getLine() == curLine) {
                result.add(p);
            }
        }
        return result;
    }

    public boolean isShowSquigglyLines() {
        return showSquigglyLines;
    }

    public void setShowSquigglyLines(boolean showSquigglyLines) {
        if (this.showSquigglyLines != showSquigglyLines) {
            this.showSquigglyLines = showSquigglyLines;
            invalidate();
        }
    }

    public boolean isDeleteMatchingPairs() {
        return deleteMatchingPairs;
    }

    public void setDeleteMatchingPairs(boolean deleteMatchingPairs) {
        this.deleteMatchingPairs = deleteMatchingPairs;
    }

    public boolean isForceLargeFileHighlighting() {
        return forceLargeFileHighlighting;
    }

    public void setForceLargeFileHighlighting(boolean forceLargeFileHighlighting) {
        if (this.forceLargeFileHighlighting != forceLargeFileHighlighting) {
            this.forceLargeFileHighlighting = forceLargeFileHighlighting;
            scheduleHighlight();
            invalidate();
        }
    }

    public boolean isRainbowBrackets() {
        return rainbowBrackets;
    }

    public void setRainbowBrackets(boolean rainbowBrackets) {
        if (this.rainbowBrackets != rainbowBrackets) {
            this.rainbowBrackets = rainbowBrackets;
            if (content != null) {
                content.acquireReadLock();
                try {
                    int count = content.lineCount();
                    for (int i = 0; i < count; i++) {
                        ContentLine line = content.getLine(i);
                        if (line != null && line.getTokens() != null) {
                            line.markTokensDirty();
                        }
                    }
                } finally {
                    content.releaseReadLock();
                }
            }
            resetHighlightState();
            scheduleHighlight();
            postInvalidateOnAnimation();
        }
    }

    public boolean isBracketHighlighting() {
        return bracketHighlighting;
    }

    public void setBracketHighlighting(boolean bracketHighlighting) {
        if (this.bracketHighlighting != bracketHighlighting) {
            this.bracketHighlighting = bracketHighlighting;
            if (!bracketHighlighting) {
                bracketMatchOpen = null;
                bracketMatchClose = null;
            } else if (content != null) {
                mainHandler.removeCallbacks(bracketMatchRunnable);
                bracketMatchRunnable.run();
            }
            invalidate();
        }
    }

    public FileType getFileType() {
        return fileType;
    }

    public void setFileType(FileType fileType) {
        this.fileType = fileType;

        SyntaxHighlighter nextHighlighter = null;
        if (fileType != null) {
            Context ctx = getContext();
            nextHighlighter = LanguageHub.getInstance().createHighlighter(ctx, fileType);
        }
        applySyntaxHighlighter(nextHighlighter);
    }

    void setSyntaxHighlighterForTest(@Nullable SyntaxHighlighter highlighter) {
        applySyntaxHighlighter(highlighter);
    }

    @VisibleForTesting
    protected void setFileTypeForTest(@Nullable FileType fileType) {
        this.fileType = fileType != null ? fileType : FileType.TEXT;
    }

    private void applySyntaxHighlighter(@Nullable SyntaxHighlighter nextHighlighter) {
        SyntaxHighlighter oldHighlighter = this.syntaxHighlighter;
        this.syntaxHighlighter = nextHighlighter;
        if (oldHighlighter instanceof Closeable && oldHighlighter != nextHighlighter) {
            final Closeable toClose = (Closeable) oldHighlighter;
            Scheduler.getInstance().runOnCpu(() -> {
                try {
                    toClose.close();
                } catch (Exception ignored) {
                }
            });
        }
        if (nextHighlighter != null && content != null) {
            nextHighlighter.setContent(content);
        }
        if (nextHighlighter instanceof TreeSitterSyntaxHighlighter && currentFile != null) {
            ((TreeSitterSyntaxHighlighter) nextHighlighter).setDocumentUri(currentFile.getAbsolutePath());
        }
        if (content != null) {
            content.acquireReadLock();
            try {
                int count = content.lineCount();
                for (int i = 0; i < count; i++) {
                    ContentLine line = content.getLine(i);
                    if (line != null && line.getTokens() != null) {
                        if (nextHighlighter == null) {
                            line.setTokens(null);
                        } else {
                            line.markTokensDirty();
                        }
                    }
                }
            } finally {
                content.releaseReadLock();
            }
        }
        resetHighlightState();
        scheduleHighlight();
        invalidate();
    }

    @Nullable
    public SyntaxHighlighter getSyntaxHighlighter() {
        return syntaxHighlighter;
    }

    // Public API — diagnostics

    public void setAutoCloseBrackets(boolean autoClose) {
        this.autoCloseBrackets = autoClose;
    }

    // Public API — settings

    public void setAutoCloseHtmlTags(boolean autoClose) {
        this.autoCloseHtmlTags = autoClose;
    }

    public void setAutoCloseQuotes(boolean autoClose) {
        this.autoCloseQuotes = autoClose;
    }

    public void setWordWrap(boolean wordWrap) {
        if (this.wordWrap == wordWrap) return;
        // Preserve scroll position in terms of logical line so toggling wrap
        // doesn't jump the viewport.
        int scrollY = getScrollY();
        int topVisualRow = lineHeightPx > 0 ? scrollY / lineHeightPx : 0;
        int topLogicalLine = visualRowToLogicalLine(topVisualRow);
        int subRowOffset = lineHeightPx > 0 ? scrollY % lineHeightPx : 0;

        this.wordWrap = wordWrap;
        rebuildVisualLayout();
        requestLayout();
        invalidate();

        // Restore scroll to same logical line in the new coordinate system
        int newTopVisualRow = visualRowOf(topLogicalLine);
        int newScrollY = getPaddingTop() + newTopVisualRow * lineHeightPx + subRowOffset;
        post(() -> scrollTo(wordWrap ? 0 : getScrollX(), Math.max(0, newScrollY - getPaddingTop())));
    }

    private void scheduleVisualLayoutDebounce() {
        if (!visualLayoutPending) {
            visualLayoutPending = true;
            mainHandler.postDelayed(visualLayoutRunnable, VISUAL_LAYOUT_DEBOUNCE_MS);
        }
    }

    private void handleContentInsertForWordWrap(int line, int addedNewlines) {
        wrapRecomputeSeq.incrementAndGet();
        if (content == null) return;
        int n = content.lineCount();
        if (!wordWrap) {
            rebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        int availableWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        if (availableWidth <= 0 && getResources() != null && getResources().getDisplayMetrics() != null) {
            availableWidth = getResources().getDisplayMetrics().widthPixels - getPaddingLeft() - getPaddingRight();
        }
        int charsPerRow = (availableWidth > 0 && charWidth > 0) ? Math.max(1, (int) (availableWidth / charWidth)) : 80;
        cachedWrapCharsPerRow = charsPerRow;

        int oldN = n - addedNewlines;
        if (lineWrapBreaks == null || lineWrapBreaks.length != oldN || addedNewlines < 0 || line < 0 || line >= oldN) {
            invalidateAndRebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        if (addedNewlines == 0) {
            int lineLen = content.lineLength(line);
            lineWrapBreaks[line] = WordWrapHelper.computeLineWrapBreaks(content.getLine(line), lineLen, charsPerRow, tabSize);
            rebuildVisualRowStartsFrom(line);
        } else {
            int[][] newBreaks = new int[n][];
            if (line > 0) {
                System.arraycopy(lineWrapBreaks, 0, newBreaks, 0, line);
            }
            for (int i = line; i <= line + addedNewlines; i++) {
                int lineLen = content.lineLength(i);
                newBreaks[i] = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
            }
            int remaining = oldN - (line + 1);
            if (remaining > 0) {
                System.arraycopy(lineWrapBreaks, line + 1, newBreaks, line + addedNewlines + 1, remaining);
            }
            lineWrapBreaks = newBreaks;
            updateLineCollapsedMask(n);
            if (visualRowStarts == null || visualRowStarts.length < n + 1) {
                visualRowStarts = new int[n + 65];
            }
            rebuildVisualRowStartsFrom(line);
        }
        syncLineMetricsToGutter();
        scheduleVisualLayoutDebounce();
    }

    private void handleContentDeleteForWordWrap(int startLine, int endLine) {
        wrapRecomputeSeq.incrementAndGet();
        if (content == null) return;
        int n = content.lineCount();
        if (!wordWrap) {
            rebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        int availableWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        if (availableWidth <= 0 && getResources() != null && getResources().getDisplayMetrics() != null) {
            availableWidth = getResources().getDisplayMetrics().widthPixels - getPaddingLeft() - getPaddingRight();
        }
        int charsPerRow = (availableWidth > 0 && charWidth > 0) ? Math.max(1, (int) (availableWidth / charWidth)) : 80;
        cachedWrapCharsPerRow = charsPerRow;

        int deletedLines = Math.max(0, endLine - startLine);
        int oldN = n + deletedLines;
        if (lineWrapBreaks == null || lineWrapBreaks.length != oldN || startLine < 0 || startLine >= n) {
            invalidateAndRebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        if (deletedLines == 0) {
            int lineLen = content.lineLength(startLine);
            lineWrapBreaks[startLine] = WordWrapHelper.computeLineWrapBreaks(content.getLine(startLine), lineLen, charsPerRow, tabSize);
            rebuildVisualRowStartsFrom(startLine);
        } else {
            int[][] newBreaks = new int[n][];
            if (startLine > 0) {
                System.arraycopy(lineWrapBreaks, 0, newBreaks, 0, startLine);
            }
            int lineLen = content.lineLength(startLine);
            newBreaks[startLine] = WordWrapHelper.computeLineWrapBreaks(content.getLine(startLine), lineLen, charsPerRow, tabSize);
            int remaining = oldN - (endLine + 1);
            if (remaining > 0) {
                System.arraycopy(lineWrapBreaks, endLine + 1, newBreaks, startLine + 1, remaining);
            }
            lineWrapBreaks = newBreaks;
            updateLineCollapsedMask(n);
            if (visualRowStarts == null || visualRowStarts.length < n + 1) {
                visualRowStarts = new int[n + 65];
            }
            rebuildVisualRowStartsFrom(startLine);
        }
        syncLineMetricsToGutter();
        scheduleVisualLayoutDebounce();
    }

    private void handleContentReplaceForWordWrap(int startLine, int endLine, int addedNewlines) {
        wrapRecomputeSeq.incrementAndGet();
        if (content == null) return;
        int n = content.lineCount();
        if (!wordWrap) {
            rebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        int availableWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        if (availableWidth <= 0 && getResources() != null && getResources().getDisplayMetrics() != null) {
            availableWidth = getResources().getDisplayMetrics().widthPixels - getPaddingLeft() - getPaddingRight();
        }
        int charsPerRow = (availableWidth > 0 && charWidth > 0) ? Math.max(1, (int) (availableWidth / charWidth)) : 80;
        cachedWrapCharsPerRow = charsPerRow;

        int removedLines = Math.max(0, endLine - startLine);
        int oldN = n - addedNewlines + removedLines;
        if (lineWrapBreaks == null || lineWrapBreaks.length != oldN || startLine < 0 || startLine >= n) {
            invalidateAndRebuildVisualLayout();
            scheduleVisualLayoutDebounce();
            return;
        }

        if (removedLines == 0 && addedNewlines == 0) {
            int lineLen = content.lineLength(startLine);
            lineWrapBreaks[startLine] = WordWrapHelper.computeLineWrapBreaks(content.getLine(startLine), lineLen, charsPerRow, tabSize);
            rebuildVisualRowStartsFrom(startLine);
        } else {
            int[][] newBreaks = new int[n][];
            if (startLine > 0) {
                System.arraycopy(lineWrapBreaks, 0, newBreaks, 0, startLine);
            }
            for (int i = startLine; i <= startLine + addedNewlines; i++) {
                int lineLen = content.lineLength(i);
                newBreaks[i] = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
            }
            int remaining = oldN - (endLine + 1);
            if (remaining > 0) {
                System.arraycopy(lineWrapBreaks, endLine + 1, newBreaks, startLine + addedNewlines + 1, remaining);
            }
            lineWrapBreaks = newBreaks;
            updateLineCollapsedMask(n);
            if (visualRowStarts == null || visualRowStarts.length < n + 1) {
                visualRowStarts = new int[n + 65];
            }
            rebuildVisualRowStartsFrom(startLine);
        }
        syncLineMetricsToGutter();
        scheduleVisualLayoutDebounce();
    }

    private void rebuildVisualRowStartsFrom(int fromLine) {
        if (content == null) return;
        int n = content.lineCount();
        if (visualRowStarts == null || visualRowStarts.length < n + 1) {
            visualRowStarts = new int[n + 65];
            fromLine = 0;
        }
        int row = (fromLine > 0 && fromLine < visualRowStarts.length) ? visualRowStarts[fromLine] : 0;
        for (int i = fromLine; i < n; i++) {
            visualRowStarts[i] = row;
            if (lineCollapsedMask != null && i < lineCollapsedMask.length && lineCollapsedMask[i]) {
                continue;
            }
            int[] breaks = (lineWrapBreaks != null && i < lineWrapBreaks.length) ? lineWrapBreaks[i] : null;
            row += (breaks != null ? breaks.length : 1);
        }
        visualRowStarts[n] = row;
        totalVisualRows = row;
    }

    private void scheduleVisualLayoutRebuild() {
        if (!wordWrap) {
            rebuildVisualLayout();
            return;
        }
        rebuildVisualLayout();
        scheduleVisualLayoutDebounce();
    }

    private void updateLineCollapsedMask(int lineCount) {
        if (lineCollapsedMask == null || lineCollapsedMask.length < lineCount) {
            lineCollapsedMask = new boolean[lineCount + 64];
        } else {
            Arrays.fill(lineCollapsedMask, false);
        }

        if (!collapsedStartLines.isEmpty() && !foldingRanges.isEmpty()) {
            for (int i = 0; i < foldingRanges.size(); i++) {
                FoldingRange fr = foldingRanges.get(i);
                if (collapsedStartLines.contains(fr.startLine)) {
                    int start = Math.max(0, fr.startLine + 1);
                    int end = Math.min(lineCount - 1, fr.endLine);
                    for (int l = start; l <= end; l++) {
                        lineCollapsedMask[l] = true;
                    }
                }
            }
        }
    }

    private void rebuildVisualLayout() {
        rebuildVisualLayout(false);
    }

    private void rebuildVisualLayout(boolean reuseExistingBreaks) {
        if (content == null) {
            return;
        }
        int n = content.lineCount();
        updateLineCollapsedMask(n);

        int availableWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        if (availableWidth <= 0 && getResources() != null && getResources().getDisplayMetrics() != null) {
            availableWidth = getResources().getDisplayMetrics().widthPixels - getPaddingLeft() - getPaddingRight();
        }

        if (!wordWrap || availableWidth <= 0) {
            if (visualRowStarts == null || visualRowStarts.length < n + 1)
                visualRowStarts = new int[n + 65];
            int row = 0;
            for (int i = 0; i < n; i++) {
                visualRowStarts[i] = row;
                if (!lineCollapsedMask[i]) {
                    row++;
                }
            }
            visualRowStarts[n] = row;
            totalVisualRows = row;
            lineWrapBreaks = null;
            cachedWrapCharsPerRow = -1;
            return;
        }

        if (visualRowStarts == null || visualRowStarts.length < n + 1)
            visualRowStarts = new int[n + 65];
        int[][] oldBreaks = lineWrapBreaks;
        if (lineWrapBreaks == null || lineWrapBreaks.length != n)
            lineWrapBreaks = new int[n][];

        int charsPerRow = Math.max(1, (int) (availableWidth / charWidth));
        boolean widthMatches = (cachedWrapCharsPerRow == charsPerRow);
        cachedWrapCharsPerRow = charsPerRow;

        int row = 0;
        for (int i = 0; i < n; i++) {
            visualRowStarts[i] = row;
            if (lineCollapsedMask[i]) {
                lineWrapBreaks[i] = null;
                continue;
            }
            int[] breaks;
            if (reuseExistingBreaks && oldBreaks != null && i < oldBreaks.length && oldBreaks[i] != null) {
                breaks = oldBreaks[i];
                lineWrapBreaks[i] = breaks;
            } else if (widthMatches && oldBreaks != null && i < oldBreaks.length && oldBreaks[i] != null && oldBreaks == lineWrapBreaks) {
                breaks = lineWrapBreaks[i];
            } else {
                int lineLen = content.lineLength(i);
                breaks = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
                lineWrapBreaks[i] = breaks;
            }
            row += (breaks != null ? breaks.length : 1);
        }
        visualRowStarts[n] = row;
        totalVisualRows = row;
    }

    /**
     * Recomputes word-wrap break offsets synchronously only for the visible viewport window,
     * maintaining high frame rates (60-120 FPS) during slider adjustments on large files,
     * and schedules off-screen line wrapping asynchronously on a background worker thread.
     */
    private void rebuildVisualLayoutViewportWindow(int windowStart, int windowEnd) {
        rebuildVisualLayoutViewportWindow(windowStart, windowEnd, 0, 0);
    }

    private void rebuildVisualLayoutViewportWindow(int windowStart, int windowEnd, int anchorLogicalLine, int anchorSubRowOffset) {
        if (content == null) {
            return;
        }
        int n = content.lineCount();
        updateLineCollapsedMask(n);

        int availableWidth = getWidth() - getPaddingLeft() - getPaddingRight();
        if (availableWidth <= 0 && getResources() != null && getResources().getDisplayMetrics() != null) {
            availableWidth = getResources().getDisplayMetrics().widthPixels - getPaddingLeft() - getPaddingRight();
        }
        float availableWrapWidth = Math.max(1f, (float) availableWidth);
        int charsPerRow = Math.max(1, (int) (availableWrapWidth / charWidth));
        cachedWrapCharsPerRow = charsPerRow;

        if (visualRowStarts == null || visualRowStarts.length < n + 1) {
            visualRowStarts = new int[n + 65];
        }
        if (lineWrapBreaks == null || lineWrapBreaks.length != n) {
            lineWrapBreaks = new int[n][];
        }

        int row = 0;
        for (int i = 0; i < n; i++) {
            visualRowStarts[i] = row;
            if (lineCollapsedMask[i]) {
                lineWrapBreaks[i] = null;
                continue;
            }
            if (i >= windowStart && i <= windowEnd) {
                int lineLen = content.lineLength(i);
                lineWrapBreaks[i] = WordWrapHelper.computeLineWrapBreaks(content.getLine(i), lineLen, charsPerRow, tabSize);
            } else {
                lineWrapBreaks[i] = null;
            }
            int[] breaks = lineWrapBreaks[i];
            row += (breaks != null ? breaks.length : 1);
        }
        visualRowStarts[n] = row;
        totalVisualRows = row;

        scheduleOffscreenWordWrapRecompute(windowStart, windowEnd, availableWrapWidth, anchorLogicalLine, anchorSubRowOffset);
    }

    private final AtomicInteger wrapRecomputeSeq = new AtomicInteger(0);

    private void scheduleOffscreenWordWrapRecompute(int windowStart, int windowEnd, float availableWrapWidth, int anchorLogicalLine, int anchorSubRowOffset) {
        if (content == null) {
            return;
        }
        wrapRecomputeSeq.incrementAndGet();
        final int seq = wrapRecomputeSeq.get();
        final TextPaint workerPaint = new TextPaint(this.textPaint);
        final Content.ContentSnapshot snapshot = this.content.snapshot();
        final int targetTabSize = this.tabSize;
        final float targetWrapWidth = availableWrapWidth;
        final float targetCharWidth = this.charWidth;
        final int lineCount = snapshot.lineCount();

        Scheduler.getInstance().runOnCpu(() -> {
            if (wrapRecomputeSeq.get() != seq) {
                return;
            }
            float charW = workerPaint.measureText("m");
            float effectiveCharWidth = (charW > 2.01f) ? charW : targetCharWidth;
            int workerCharsPerRow = Math.max(1, (int) (targetWrapWidth / Math.max(1f, effectiveCharWidth)));

            int[][] offscreenBreaks = new int[lineCount][];
            for (int i = 0; i < lineCount; i++) {
                if (wrapRecomputeSeq.get() != seq) {
                    return;
                }
                if (i >= windowStart && i <= windowEnd) {
                    continue;
                }
                if (lineCollapsedMask != null && i < lineCollapsedMask.length && lineCollapsedMask[i]) {
                    offscreenBreaks[i] = null;
                    continue;
                }
                int lineLen = snapshot.lineLength(i);
                String lineText = snapshot.getLine(i);
                offscreenBreaks[i] = WordWrapHelper.computeLineWrapBreaks(
                        lineText, lineLen, workerCharsPerRow, targetTabSize);
            }

            if (wrapRecomputeSeq.get() != seq) {
                return;
            }

            post(() -> {
                if (wrapRecomputeSeq.get() != seq || !wordWrap || content == null || content.lineCount() != lineCount) {
                    return;
                }

                if (lineWrapBreaks == null || lineWrapBreaks.length != lineCount) {
                    lineWrapBreaks = new int[lineCount][];
                }
                for (int i = 0; i < lineCount; i++) {
                    if (i < windowStart || i > windowEnd) {
                        lineWrapBreaks[i] = offscreenBreaks[i];
                    }
                }

                rebuildVisualLayout(true);

                // Restore scrollY using the anchorLogicalLine and anchorSubRowOffset passed in
                int newTopVisualRow = visualRowOf(anchorLogicalLine);
                int restoredScrollY = Math.max(0, newTopVisualRow * lineHeightPx + anchorSubRowOffset);
                isAdjustingScrollForConfiguration = true;
                try {
                    scrollTo(getScrollX(), restoredScrollY);
                } finally {
                    isAdjustingScrollForConfiguration = false;
                }

                syncLineMetricsToGutter();
                requestLayout();
                invalidate();
                postOnAnimation(this::repositionVisiblePopups);
            });
        });
    }

    private int getSubRowCount(int line) {
        if (isLineInsideCollapsedBlock(line)) return 0;
        if (!wordWrap || visualRowStarts == null || line + 1 >= visualRowStarts.length) return 1;
        return Math.max(1, visualRowStarts[line + 1] - visualRowStarts[line]);
    }

    private int getSubRowStart(int line, int sr) {
        if (content == null || line < 0 || line >= content.lineCount()) return 0;
        int lineLen = content.lineLength(line);
        if (!wordWrap || lineWrapBreaks == null || line >= lineWrapBreaks.length) return 0;
        int start = WordWrapHelper.getSubRowStart(lineWrapBreaks[line], sr);
        return Math.max(0, Math.min(start, lineLen));
    }

    private int getSubRowEnd(int line, int sr) {
        if (content == null || line < 0 || line >= content.lineCount()) return 0;
        int lineLen = content.lineLength(line);
        if (!wordWrap || lineWrapBreaks == null || line >= lineWrapBreaks.length) return lineLen;
        int end = WordWrapHelper.getSubRowEnd(lineWrapBreaks[line], sr, lineLen);
        return Math.max(0, Math.min(end, lineLen));
    }

    public int visualRowOf(int logicalLine) {
        if (visualRowStarts == null || logicalLine < 0 || logicalLine >= visualRowStarts.length) return Math.max(0, logicalLine);
        return visualRowStarts[logicalLine];
    }

    private int visualSubRow(int line, int col) {
        if (!wordWrap || lineWrapBreaks == null || line < 0 || line >= lineWrapBreaks.length) return 0;
        return WordWrapHelper.visualSubRow(lineWrapBreaks[line], col);
    }

    private int colInSubRow(int line, int col) {
        if (!wordWrap || lineWrapBreaks == null || line < 0 || line >= lineWrapBreaks.length) return col;
        return WordWrapHelper.colInSubRow(lineWrapBreaks[line], col);
    }

    private int colInSpecificSubRow(int line, int sr, int col) {
        if (!wordWrap || lineWrapBreaks == null || line < 0 || line >= lineWrapBreaks.length) return col;
        return WordWrapHelper.colInSpecificSubRow(lineWrapBreaks[line], sr, col);
    }

    private int absoluteVisualRow(int logicalLine, int col) {
        return visualRowOf(logicalLine) + visualSubRow(logicalLine, col);
    }

    public int visualRowToLogicalLine(int visualRow) {
        if (visualRowStarts == null || content == null || content.lineCount() == 0) return Math.max(0, visualRow);
        if (visualRow <= 0) return 0;
        int n = Math.min(content.lineCount(), visualRowStarts.length - 1);
        if (n <= 0) return 0;
        int lo = 0, hi = n - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (visualRowStarts[mid] <= visualRow) lo = mid;
            else hi = mid - 1;
        }
        while (lo > 0 && isLineInsideCollapsedBlock(lo)) {
            lo--;
        }
        return lo;
    }

    public int getVisualRowStart(int logicalLine) {
        return visualRowOf(logicalLine);
    }

    public void setLineNumberView(LineNumberView lineNumberView) {
        this.lineNumberView = lineNumberView;
        if (lineNumberView != null) {
            lineNumberView.setFoldingRanges(this.foldingRanges, this.collapsedStartLines);
        }
    }

    public void setFoldingRanges(List<com.cocode.vcode.ide.core.lsp.model.FoldingRange> ranges) {
        this.foldingRanges = ranges != null ? ranges : Collections.emptyList();
        if (!collapsedStartLines.isEmpty()) {
            java.util.Set<Integer> validStarts = new java.util.HashSet<>();
            for (int i = 0; i < this.foldingRanges.size(); i++) {
                validStarts.add(this.foldingRanges.get(i).startLine);
            }
            collapsedStartLines.retainAll(validStarts);
        }
        rebuildVisualLayout();
        if (lineNumberView != null) {
            lineNumberView.setFoldingRanges(this.foldingRanges, this.collapsedStartLines);
        }
        requestLayout();
        postInvalidate();
    }

    public List<com.cocode.vcode.ide.core.lsp.model.FoldingRange> getFoldingRanges() {
        return Collections.unmodifiableList(foldingRanges);
    }

    public boolean isLineCollapsed(int line) {
        return collapsedStartLines.contains(line);
    }

    public boolean isLineInsideCollapsedBlock(int line) {
        if (collapsedStartLines.isEmpty()) return false;
        if (lineCollapsedMask != null && line >= 0 && line < lineCollapsedMask.length) {
            return lineCollapsedMask[line];
        }
        for (int i = 0; i < foldingRanges.size(); i++) {
            com.cocode.vcode.ide.core.lsp.model.FoldingRange fr = foldingRanges.get(i);
            if (collapsedStartLines.contains(fr.startLine) && line > fr.startLine && line <= fr.endLine) {
                return true;
            }
        }
        return false;
    }

    public void toggleFold(int startLine) {
        if (collapsedStartLines.contains(startLine)) {
            collapsedStartLines.remove(startLine);
        } else {
            collapsedStartLines.add(startLine);
            if (isLineInsideCollapsedBlock(cursor.line)) {
                setCursorPosition(startLine, content.lineLength(startLine), false);
            }
        }
        rebuildVisualLayout();
        if (lineNumberView != null) {
            lineNumberView.setFoldingRanges(this.foldingRanges, this.collapsedStartLines);
        }
        requestLayout();
        invalidate();
    }

    public void setAutoIndent(boolean autoIndent) {
        this.autoIndent = autoIndent;
    }

    public void insertSnippet(String snippetTemplate) {
        if (snippetTemplate == null || snippetTemplate.isEmpty()) return;

        requestFocus();

        int insertOffset = content.flatOffset(cursor);
        String selectedText = hasSelection() ? getSelectedText() : null;
        int selStart = hasSelection() ? getSelectionStart() : -1;
        int selEnd = hasSelection() ? getSelectionEnd() : -1;

        SnippetVariableResolver resolver = new SnippetVariableResolver(
                currentFile != null ? currentFile.getAbsolutePath() : null,
                fileType,
                selectedText
        );
        ParsedSnippet parsed = TextMateSnippetParser.parse(snippetTemplate, resolver);
        if (parsed != null) {
            undoStack.beginAtomicGroup();
            try {
                if (hasSelection()) {
                    ContentPosition delStart = content.positionAt(selStart);
                    ContentPosition delEnd = content.positionAt(selEnd);
                    UndoStack.EditorSnapshot before = snapshotAt(delStart, selectionAnchor);
                    content.delete(delStart.line, delStart.column, delEnd.line, delEnd.column);
                    cursor = delStart;
                    selectionAnchor = null;
                    insertOffset = selStart;
                    UndoStack.EditorSnapshot after = snapshotAt(cursor, null);
                    undoStack.recordDelete(delStart.line, delStart.column, delEnd.line, delEnd.column, selectedText, before, after);
                }
                startSnippetSession(parsed, insertOffset);
            } finally {
                undoStack.endAtomicGroup();
            }
            return;
        }

        String currentText = content.getText();
        String formattedSnippet = getFormattedSnippet(snippetTemplate, insertOffset, currentText);
        isApplyingHighlight = true;
        ContentPosition insertStart = cursor;
        UndoStack.EditorSnapshot before = snapshotAt(insertStart, selectionAnchor);
        content.insert(cursor.line, cursor.column, formattedSnippet);
        cursor = content.positionAt(insertOffset + formattedSnippet.length());
        UndoStack.EditorSnapshot after = snapshotAt(cursor, null);
        undoStack.commitPending();
        undoStack.recordInsert(insertStart.line, insertStart.column, formattedSnippet, before, after);
        undoStack.commitPending();
        selectionAnchor = null;
        isApplyingHighlight = false;
        scheduleHighlight();
        invalidate();
    }

    @NonNull
    private String getFormattedSnippet(String snippetTemplate, int flatCursor, String currentText) {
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
        return snippetTemplate.replace("\n", "\n" + baseIndent);
    }


    // -------------------------------------------------------------------------
    // Snippet Session Navigation and Rendering
    // -------------------------------------------------------------------------

    public String getSelectedText() {
        if (!hasSelection()) return "";
        int start = getSelectionStart();
        int end = getSelectionEnd();
        return content.getSubstring(start, end);
    }

    public boolean hasActiveSnippetSession() {
        return activeSnippetSession != null && activeSnippetSession.isActive();
    }

    private boolean hasActiveSnippetMirrors() {
        return activeSnippetSession != null
                && activeSnippetSession.isActive()
                && activeSnippetSession.activeGroupHasMirrors();
    }

    private void handleSnippetTextChange(int flatOffset, int deletedCount, int insertedCount) {
        SnippetSession session = activeSnippetSession;
        if (session == null || !session.isActive() || session.isSynchronizingMirrors()) {
            return;
        }
        if (isUndoRedoActive) {
            session.handleTextChange(flatOffset, deletedCount, insertedCount, content, true);
            return;
        }
        boolean wrapAtomic = !isSuppressingMirrorUndo && session.activeGroupHasMirrors();
        if (wrapAtomic) {
            undoStack.beginAtomicGroup();
        }
        try {
            session.handleTextChange(flatOffset, deletedCount, insertedCount, content, false);
        } finally {
            if (wrapAtomic) {
                undoStack.endAtomicGroup();
            }
        }
    }

    /**
     * Shifts active caret and selection coordinates by {@code delta} characters to compensate
     * for preceding mirror replacements during snippet synchronization.
     */
    private void shiftCaretAndSelection(int delta) {
        if (delta == 0) return;
        int total = content.totalLength();
        if (selectionAnchor != null) {
            int anchorFlat = content.flatOffset(selectionAnchor);
            int newAnchorFlat = Math.max(0, Math.min(total, anchorFlat + delta));
            selectionAnchor = content.positionAt(newAnchorFlat);
        }
        int cursorFlat = content.flatOffset(cursor);
        int newCursorFlat = Math.max(0, Math.min(total, cursorFlat + delta));
        cursor = content.positionAt(newCursorFlat);
        if (composingStart != -1) {
            composingStart = Math.max(0, Math.min(total, composingStart + delta));
            composingEnd = Math.max(composingStart, Math.min(total, composingEnd + delta));
            if (initialComposingStart >= 0) {
                initialComposingStart = Math.max(0, Math.min(total, initialComposingStart + delta));
            }
        }
        cursorVisible = true;
        post(this::ensureCursorVisible);
        notifySelectionChanged();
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

    private void captureComposingMirrors() {
        SnippetSession session = activeSnippetSession;
        if (session != null && session.isActive() && session.activeGroupHasMirrors()) {
            SnippetSession.TabstopGroup group = session.getActiveGroup();
            if (group != null) {
                composingMirrorGroup = group;
                List<SnippetSession.TextRange> mirrors = group.getMirrorRanges();
                List<ComposingMirrorEntry> entries = new ArrayList<>(mirrors.size());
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

    private void resetComposingTracking() {
        composingStart = -1;
        composingEnd = -1;
        initialComposingStart = -1;
        initialComposingSnapshot = "";
        initialComposingEditorSnapshot = null;
        composingMirrorGroup = null;
        initialComposingMirrors = Collections.emptyList();
    }

    boolean flushActiveComposingToUndo() {
        return flushActiveComposingToUndo(true);
    }

    /**
     * Commits any active IME composing edit into {@link UndoStack} if its text (or mirrored
     * snippet regions) changed since composition began, then clears composing bounds.
     *
     * @param syncIme {@code true} for external user interruptions so the IME resets its own
     *                composing state; {@code false} when already inside an IME lifecycle callback.
     * @return {@code true} if a modified composing edit was recorded to the undo stack
     */
    boolean flushActiveComposingToUndo(boolean syncIme) {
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
        boolean changed = false;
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

            String initial = initialComposingSnapshot != null ? initialComposingSnapshot : "";
            changed = !currentText.equals(initial);

            boolean hasMirrorsForComposition = composingMirrorGroup != null
                    && !initialComposingMirrors.isEmpty()
                    && activeSnippetSession != null
                    && activeSnippetSession.isActive()
                    && activeSnippetSession.getActiveGroup() == composingMirrorGroup;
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
                UndoStack.EditorSnapshot before = initialComposingEditorSnapshot != null
                        ? initialComposingEditorSnapshot
                        : snapshotAt(cursor, null);
                UndoStack.EditorSnapshot after = snapshotAt(cursor, null);
                recordCompletedCompositionUndo(start, initial, currentText, before, after);
            }
            resetComposingTracking();
            if (syncIme) {
                Context ctx = getContext();
                InputMethodManager imm = ctx != null
                        ? (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE)
                        : null;
                if (imm != null) {
                    composingRestartInputCountForTest++;
                    imm.restartInput(this);
                }
            }
        } finally {
            isFlushingComposing = false;
        }
        return changed;
    }

    private void recordCompletedCompositionUndo(int finalPrimaryStart,
                                                @NonNull String deleted,
                                                @NonNull String committedText,
                                                @NonNull UndoStack.EditorSnapshot before,
                                                @NonNull UndoStack.EditorSnapshot after) {
        SnippetSession session = activeSnippetSession;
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
            if (spans.isEmpty()) {
                return;
            }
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
                        undoStack.recordInsert(startPos.line, startPos.column,
                                span.newText, stepBefore, after);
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
                undoStack.recordInsert(origStartPos.line, origStartPos.column,
                        committedText, before, after);
            }
            undoStack.commitPending();
        }
    }

    private void activateTabstopGroup(@NonNull SnippetSession.TabstopGroup group) {
        resetComposingTracking();
        cancelAutoComplete();

        SnippetSession.TextRange primary = group.getPrimaryRange();
        int total = content.totalLength();
        int start = Math.max(0, Math.min(primary.getStart(), total));
        int end = Math.max(start, Math.min(primary.getEnd(), total));

        isNavigatingSnippetTabstop = true;
        try {
            if (start == end) {
                setSelection(start);
            } else {
                setSelection(start, end);
            }
        } finally {
            isNavigatingSnippetTabstop = false;
        }

        if (group.hasChoices()) {
            String choiceDetail = getContext().getString(R.string.vcode_snippet_choice);
            List<String> choices = group.getChoices();
            List<CompletionItem> choiceItems = new ArrayList<>(choices.size());
            for (String choice : choices) {
                String value = choice != null ? choice : "";
                CompletionItem item = new CompletionItem(value, value, choiceDetail, CompletionItem.Type.VALUE, 0);
                item.setSnippetChoice(true);
                choiceItems.add(item);
            }
            showAutoComplete(choiceItems, start);
        } else {
            dismissAutoCompletePopup();
        }
    }

    private void applySnippetChoiceCompletion(@NonNull SnippetSession.TabstopGroup activeGroup,
                                              @NonNull String choiceText) {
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
        UndoStack.EditorSnapshot beforeSnap = snapshotAt(cursor, selectionAnchor);
        UndoStack.EditorSnapshot afterSnap = snapshotAt(afterCursor, null);

        boolean mirrorUndo = hasActiveSnippetMirrors();
        undoStack.beginAtomicGroup();
        if (mirrorUndo) {
            pendingAtomicCursorFlat = startFlat + choiceText.length();
        }
        try {
            if (!oldText.isEmpty()) {
                undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                        oldText, choiceText, beforeSnap, afterSnap);
            } else if (!choiceText.isEmpty()) {
                undoStack.recordInsert(startPos.line, startPos.column, choiceText, beforeSnap, afterSnap);
            }
            content.replace(startPos.line, startPos.column, endPos.line, endPos.column, choiceText);
        } finally {
            int resolvedFlat = pendingAtomicCursorFlat;
            pendingAtomicCursorFlat = -1;
            undoStack.endAtomicGroup();
            if (resolvedFlat >= 0) {
                afterCursor = content.positionAt(Math.max(0, Math.min(resolvedFlat, content.totalLength())));
            } else {
                int updatedEnd = Math.max(0, Math.min(primary.getEnd(), content.totalLength()));
                afterCursor = content.positionAt(updatedEnd);
            }
        }

        dismissAutoCompletePopup();
        int finalCursorOffset = Math.max(0, Math.min(primary.getEnd(), content.totalLength()));
        isNavigatingSnippetTabstop = true;
        try {
            setSelection(finalCursorOffset, finalCursorOffset);
        } finally {
            isNavigatingSnippetTabstop = false;
        }
        cursorVisible = true;
        scheduleBlink();
        post(this::ensureCursorVisible);
        scheduleHighlight();
        invalidate();
    }

    public void advanceSnippetTabstop() {
        SnippetSession session = activeSnippetSession;
        if (session == null || !session.isActive()) return;
        flushActiveComposingToUndo();
        isNavigatingSnippetTabstop = true;
        try {
            int exitOffset = session.getFinalCursorOffset();
            boolean hasNext = session.nextTabstop();
            if (hasNext && activeSnippetSession != null) {
                SnippetSession.TabstopGroup group = session.getActiveGroup();
                if (group != null) {
                    activateTabstopGroup(group);
                }
            } else {
                dismissAutoCompletePopup();
                if (exitOffset >= 0 && exitOffset <= content.totalLength()) {
                    setSelection(exitOffset);
                }
                activeSnippetSession = null;
            }
        } finally {
            isNavigatingSnippetTabstop = false;
        }
        invalidate();
    }

    public void retreatSnippetTabstop() {
        SnippetSession session = activeSnippetSession;
        if (session == null || !session.isActive()) return;
        flushActiveComposingToUndo();
        isNavigatingSnippetTabstop = true;
        try {
            boolean hasPrev = session.previousTabstop();
            if (hasPrev) {
                SnippetSession.TabstopGroup group = session.getActiveGroup();
                if (group != null) {
                    activateTabstopGroup(group);
                }
            }
        } finally {
            isNavigatingSnippetTabstop = false;
        }
        invalidate();
    }

    public void cancelSnippetSession() {
        flushActiveComposingToUndo();
        dismissAutoCompletePopup();
        if (activeSnippetSession != null) {
            activeSnippetSession.cancel();
            activeSnippetSession = null;
            invalidate();
        }
    }

    public void startSnippetSession(@NonNull ParsedSnippet snippet, int insertionOffset) {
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

        SnippetSession session = SnippetSession.create(snippet, insertionOffset, baseIndent.toString(), getIndentUnit());
        startSnippetSession(session);
    }

    public void startSnippetSession(@NonNull SnippetSession session) {
        flushActiveComposingToUndo();
        if (activeSnippetSession != null) {
            activeSnippetSession.cancel();
            activeSnippetSession = null;
        }

        int insertionOffset = session.getSnippetStart();
        ContentPosition pos = content.positionAt(insertionOffset);
        session.setListener(new SnippetSession.SessionListener() {
            @Override
            public void onSessionTerminated(boolean cancelled) {
                if (activeSnippetSession == session) {
                    activeSnippetSession = null;
                    dismissAutoCompletePopup();
                }
                invalidate();
            }

            @Override
            public void onMirrorSynchronized(int cursorShiftDelta) {
                if (cursorShiftDelta != 0) {
                    shiftCaretAndSelection(cursorShiftDelta);
                }
                invalidate();
            }
        });
        session.setDocumentEditor((startOffset, endOffset, oldText, newText) -> {
            ContentPosition startPos = content.positionAt(startOffset);
            ContentPosition endPos = content.positionAt(endOffset);
            ContentPosition curBefore = pendingAtomicCursorFlat >= 0
                    ? content.positionAt(Math.max(0, Math.min(pendingAtomicCursorFlat, content.totalLength())))
                    : cursor;
            ContentPosition selBefore = pendingAtomicCursorFlat >= 0 ? null : selectionAnchor;
            UndoStack.EditorSnapshot snapshotBefore = snapshotAt(curBefore, selBefore);

            content.replace(startPos.line, startPos.column, endPos.line, endPos.column, newText);

            if (pendingAtomicCursorFlat >= 0 && endOffset <= pendingAtomicCursorFlat) {
                pendingAtomicCursorFlat += newText.length() - oldText.length();
            }
            ContentPosition curAfter = pendingAtomicCursorFlat >= 0
                    ? content.positionAt(Math.max(0, Math.min(pendingAtomicCursorFlat, content.totalLength())))
                    : cursor;
            ContentPosition selAfter = pendingAtomicCursorFlat >= 0 ? null : selectionAnchor;
            UndoStack.EditorSnapshot snapshotAfter = snapshotAt(curAfter, selAfter);

            if (!isSuppressingMirrorUndo) {
                undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                        oldText, newText, snapshotBefore, snapshotAfter);
            }
        });

        String expanded = session.getExpandedText();
        isApplyingHighlight = true;
        UndoStack.EditorSnapshot before = snapshotAt(pos, selectionAnchor);
        content.insert(pos.line, pos.column, expanded);
        ContentPosition afterPos = UndoStack.advancePosition(pos.line, pos.column, expanded);
        UndoStack.EditorSnapshot after = snapshotAt(afterPos, null);
        undoStack.commitPending();
        undoStack.recordInsert(pos.line, pos.column, expanded, before, after);
        undoStack.commitPending();
        isApplyingHighlight = false;

        if (session.isActive()) {
            this.activeSnippetSession = session;
            SnippetSession.TabstopGroup activeGroup = session.getActiveGroup();
            if (activeGroup != null) {
                activateTabstopGroup(activeGroup);
            }
        } else {
            dismissAutoCompletePopup();
            int exitOffset = session.getFinalCursorOffset();
            setSelection(exitOffset);
        }
        scheduleHighlight();
        invalidate();
    }

    private void drawSnippetSessionHighlights(Canvas canvas, int firstLine, int lastLine,
                                              float paddingLeft, float paddingTop) {
        if (activeSnippetSession == null || !activeSnippetSession.isActive()) return;

        SnippetSession.TabstopGroup group = activeSnippetSession.getActiveGroup();
        if (group == null) return;

        float cornerRadius = snippetHighlightCornerRadius;

        // 1. Draw mirror highlights using indexed loop to avoid Iterator allocations
        int mirrorCount = group.getMirrorCount();
        for (int i = 0; i < mirrorCount; i++) {
            drawTextRangeHighlight(canvas, group.getMirrorRange(i), firstLine, lastLine, paddingLeft, paddingTop,
                    mirrorHighlightPaint, cornerRadius);
        }

        // 2. Draw active primary tabstop highlight
        drawTextRangeHighlight(canvas, group.getPrimaryRange(), firstLine, lastLine, paddingLeft, paddingTop,
                tabstopHighlightPaint, cornerRadius);
    }

    private void drawTextRangeHighlight(Canvas canvas, SnippetSession.TextRange range,
                                        int firstLine, int lastLine,
                                        float paddingLeft, float paddingTop,
                                        Paint paint, float cornerRadius) {
        if (range == null) return;
        content.positionAt(range.getStart(), reusableSnippetStartPos);
        content.positionAt(range.getEnd(), reusableSnippetEndPos);

        int startLine = reusableSnippetStartPos.line;
        int startCol = reusableSnippetStartPos.column;
        int endLine = reusableSnippetEndPos.line;
        int endCol = reusableSnippetEndPos.column;

        if (endLine < firstLine || startLine > lastLine) return;

        for (int line = Math.max(startLine, firstLine); line <= Math.min(endLine, lastLine); line++) {
            if (isLineInsideCollapsedBlock(line)) continue;
            int lineLen = content.lineLength(line);
            int colStart = (line == startLine) ? startCol : 0;
            int colEnd = (line == endLine) ? endCol : lineLen;

            if (!wordWrap) {
                float x0 = paddingLeft + getCursorX(line, colStart);
                float x1 = paddingLeft + getCursorX(line, colEnd);
                float y0 = paddingTop + visualRowOf(line) * lineHeightPx;
                if (x1 > x0) {
                    snippetHighlightRect.set(x0, y0, x1, y0 + lineHeightPx);
                    canvas.drawRoundRect(snippetHighlightRect, cornerRadius, cornerRadius, paint);
                } else if (range.getLength() == 0) {
                    canvas.drawLine(x0, y0, x0, y0 + lineHeightPx, paint);
                }
            } else {
                int subRows = getSubRowCount(line);
                for (int sr = 0; sr < subRows; sr++) {
                    int srStart = getSubRowStart(line, sr);
                    int srEndRow = getSubRowEnd(line, sr);
                    if (colEnd <= srStart || colStart >= srEndRow) continue;
                    int s = Math.max(colStart, srStart);
                    int e = Math.min(colEnd, srEndRow);
                    float x0 = paddingLeft + getSubRowCursorX(line, sr, s);
                    float x1 = paddingLeft + getSubRowCursorX(line, sr, e);
                    float y0 = paddingTop + (visualRowOf(line) + sr) * lineHeightPx;
                    if (x1 > x0) {
                        snippetHighlightRect.set(x0, y0, x1, y0 + lineHeightPx);
                        canvas.drawRoundRect(snippetHighlightRect, cornerRadius, cornerRadius, paint);
                    } else if (range.getLength() == 0) {
                        canvas.drawLine(x0, y0, x0, y0 + lineHeightPx, paint);
                    }
                }
            }
        }
    }

    private ContentPosition clampPosition(ContentPosition pos) {
        if (pos == null) return ContentPosition.ZERO;
        int lineCount = content.lineCount();
        if (lineCount == 0) return ContentPosition.ZERO;
        int line = Math.max(0, Math.min(pos.line, lineCount - 1));
        int col = Math.max(0, Math.min(pos.column, content.lineLength(line)));
        return new ContentPosition(line, col);
    }

    private UndoStack.EditorSnapshot snapshotAt(ContentPosition cur, ContentPosition sel) {
        return new UndoStack.EditorSnapshot(cur, sel, getScrollX(), getScrollY());
    }

    public void undo() {
        flushActiveComposingToUndo();
        undoStack.commitPending();
        if (!undoStack.canUndo()) return;
        isUndoRedoActive = true;
        UndoStack.EditorSnapshot restored;
        try {
            restored = undoStack.undo(content);
            if (restored != null) {
                cursor = clampPosition(restored.cursor);
                selectionAnchor = restored.selectionAnchor != null ? clampPosition(restored.selectionAnchor) : null;
            } else {
                cursor = clampPosition(cursor);
                selectionAnchor = selectionAnchor != null ? clampPosition(selectionAnchor) : null;
            }
            longestLineLength = content.longestLineLength();
        } finally {
            isUndoRedoActive = false;
        }
        dispatchContentChanged();
        if (!isFocused()) {
            requestFocus();
        }
        requestLayout();
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
        final int sx = restored != null ? restored.scrollX : getScrollX();
        final int sy = restored != null ? restored.scrollY : getScrollY();
        post(() -> {
            scrollTo(sx, sy);
            ensureCursorVisible();
        });
    }

    // Public API — snippet

    public void redo() {
        flushActiveComposingToUndo(true);
        if (!undoStack.canRedo()) return;
        isUndoRedoActive = true;
        UndoStack.EditorSnapshot restored;
        try {
            restored = undoStack.redo(content);
            if (restored != null) {
                cursor = clampPosition(restored.cursor);
                selectionAnchor = restored.selectionAnchor != null ? clampPosition(restored.selectionAnchor) : null;
            } else {
                cursor = clampPosition(cursor);
                selectionAnchor = selectionAnchor != null ? clampPosition(selectionAnchor) : null;
            }
            longestLineLength = content.longestLineLength();
        } finally {
            isUndoRedoActive = false;
        }
        dispatchContentChanged();
        if (!isFocused()) {
            requestFocus();
        }
        requestLayout();
        invalidate();
        scheduleHighlight();
        notifySelectionChanged();
        final int sx = restored != null ? restored.scrollX : getScrollX();
        final int sy = restored != null ? restored.scrollY : getScrollY();
        post(() -> {
            scrollTo(sx, sy);
            ensureCursorVisible();
        });
    }

    public boolean canUndo() {
        return undoStack.canUndo();
    }

    // Public API — undo / redo

    public boolean canRedo() {
        return undoStack.canRedo();
    }

    @Override
    protected void onDetachedFromWindow() {
        forceUnwindImeBatchEdit();
        flushActiveComposingToUndo(false);
        super.onDetachedFromWindow();

        mainHandler.removeCallbacks(autoCompleteRunnable);
        mainHandler.removeCallbacksAndMessages(null);
        mainHandler.removeCallbacks(blinkRunnable);
        mainHandler.removeCallbacks(bracketMatchRunnable);
        mainHandler.removeCallbacksAndMessages(null);
        if (autoCompletePopup != null) autoCompletePopup.dismiss();
        if (signatureHintPopup != null) signatureHintPopup.dismiss();
    }

    private final Object stateRangeLock = new Object();
    private int stateDirtyFromLine = 0;
    private int stateDirtyConvergeLine = 0;
    private int propagatedUpToLine = -1;
    private long lastHighlightedContentVersion = -1L;

    private final AtomicBoolean isHighlightScheduled = new AtomicBoolean(false);
    private final AtomicLong highlightRequestSeq = new AtomicLong(0L);
    private final AtomicInteger highlightGeneration = new AtomicInteger(0);
    private final AtomicLong pendingHighlightRange = new AtomicLong(-1L);

    private static int countNewlines(CharSequence text) {
        if (text == null) return 0;
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    private void markHighlightDirtyFromEdit(int startLine, int affectedEndLine, int lineDelta) {
        int safeStart = Math.max(0, startLine);
        int safeEnd = Math.max(safeStart, affectedEndLine);
        synchronized (stateRangeLock) {
            if (lineDelta != 0 && propagatedUpToLine >= safeStart) {
                propagatedUpToLine = Math.max(safeStart - 1, propagatedUpToLine + lineDelta);
            }
            if (safeStart < stateDirtyFromLine) {
                stateDirtyFromLine = safeStart;
            }
            if (safeEnd > stateDirtyConvergeLine) {
                stateDirtyConvergeLine = safeEnd;
            }
        }
    }

    private void resetHighlightState() {
        synchronized (stateRangeLock) {
            stateDirtyFromLine = 0;
            stateDirtyConvergeLine = 0;
            propagatedUpToLine = -1;
            lastHighlightedContentVersion = -1L;
        }
        highlightGeneration.incrementAndGet();
    }

    private void scheduleHighlight() {
        if (syntaxHighlighter == null) return;
        int lineCount = content.lineCount();
        if (lineCount <= 0) return;
        if (lineCount > LARGE_FILE_LINE_THRESHOLD && !forceLargeFileHighlighting) {
            return;
        }

        int firstLine = 0;
        int lastLine = Math.min(lineCount - 1, VIEWPORT_BUFFER_LINES);
        if (lineHeightPx > 0 && getHeight() > 0) {
            int scrollY = getScrollY();
            int viewH = getHeight();
            int firstVisualRow = scrollY / lineHeightPx;
            int lastVisualRow = (scrollY + viewH) / lineHeightPx + 1;
            firstLine = Math.max(0, visualRowToLogicalLine(firstVisualRow) - 5);
            lastLine = Math.min(lineCount - 1, visualRowToLogicalLine(lastVisualRow) + 10);
        }
        scheduleViewportHighlight(firstLine, lastLine);
    }

    /**
     * Schedules asynchronous viewport syntax highlighting and state propagation for
     * {@code [startLine, endLine]} on the shared CPU executor, redrawing via
     * {@link #postInvalidateOnAnimation()} once line tokens are updated.
     */
    public void scheduleViewportHighlight(int startLine, int endLine) {
        if (syntaxHighlighter == null) return;
        int lineCount = content.lineCount();
        if (lineCount <= 0) return;
        if (lineCount > LARGE_FILE_LINE_THRESHOLD && !forceLargeFileHighlighting) {
            return;
        }

        int safeStart = Math.max(0, Math.min(startLine, lineCount - 1));
        int safeEnd = Math.max(safeStart, Math.min(endLine, lineCount - 1));
        long packed = (((long) safeStart) << 32) | (safeEnd & 0xFFFFFFFFL);

        // Strict happens-before write ordering: publish the packed viewport range first,
        // then increment the request sequence number so any worker thread reading seq
        // is guaranteed to observe this range or a newer one.
        pendingHighlightRange.set(packed);
        highlightRequestSeq.incrementAndGet();

        if (!isHighlightScheduled.compareAndSet(false, true)) {
            return;
        }

        Scheduler.getInstance().runOnCpu(this::runViewportHighlightWorker);
    }

    private void runViewportHighlightWorker() {
        // Strict happens-before read ordering: read the sequence number first,
        // then read the pending viewport range.
        long handledSeq = highlightRequestSeq.get();
        try {
            int abortRetries = 0;
            while (true) {
                handledSeq = highlightRequestSeq.get();
                long packed = pendingHighlightRange.get();
                if (packed < 0L) {
                    break;
                }

                int reqStart = (int) (packed >>> 32);
                int reqEnd = (int) packed;
                final SyntaxHighlighter hl = this.syntaxHighlighter;
                final FileType ft = this.fileType;
                final boolean rb = this.rainbowBrackets;
                final int[] rbColors = this.rainbowColors;
                final int gen = highlightGeneration.get();

                if (hl == null) {
                    break;
                }

                boolean anyUpdated = false;
                boolean aborted = false;

                content.acquireReadLock();
                try {
                    long ver = content.getVersion();
                    int lineCount = content.lineCount();
                    if (lineCount > 0 && (lineCount <= LARGE_FILE_LINE_THRESHOLD || forceLargeFileHighlighting)) {
                        int safeStart = Math.max(0, Math.min(reqStart, lineCount - 1));
                        int safeEnd = Math.max(safeStart, Math.min(reqEnd, lineCount - 1));

                        int dirtyStart;
                        int convergeEnd;
                        int maxValid;
                        long lastVer;
                        synchronized (stateRangeLock) {
                            dirtyStart = stateDirtyFromLine;
                            convergeEnd = stateDirtyConvergeLine;
                            maxValid = propagatedUpToLine;
                            lastVer = lastHighlightedContentVersion;
                        }

                        if (dirtyStart <= safeEnd) {
                            int sLine = Math.max(0, dirtyStart);
                            int state = (sLine > 0) ? content.getLine(sLine - 1).getTokenizerEndState() : 0;
                            int depth = (sLine > 0) ? content.getLine(sLine - 1).getBracketEndDepth() : 0;
                            int lastProcessed = sLine - 1;
                            boolean converged = false;

                            for (int li = sLine; li < lineCount; li++) {
                                if (content.getVersion() != ver || highlightGeneration.get() != gen) {
                                    aborted = true;
                                    break;
                                }
                                ContentLine line = content.getLine(li);
                                if (li > convergeEnd && li <= maxValid && li > sLine
                                        && line.getTokenizerStartState() == state
                                        && line.getBracketStartDepth() == depth) {
                                    converged = true;
                                    break;
                                }
                                if (li > safeEnd && li > convergeEnd) {
                                    break;
                                }

                                if (line.getTokenizerStartState() != state || line.getBracketStartDepth() != depth) {
                                    line.setTokenizerStartState(state);
                                    line.setBracketStartDepth(depth);
                                    line.markTokensDirty();
                                }

                                int newState = hl.computeEndState(line, state);
                                int newDepth = BracketMatcher.computeBracketDepth(line, depth, state, ft);

                                if (line.getTokenizerEndState() != newState || line.getBracketEndDepth() != newDepth) {
                                    line.setTokenizerEndState(newState);
                                    line.setBracketEndDepth(newDepth);
                                    if (li + 1 < lineCount) {
                                        content.getLine(li + 1).markTokensDirty();
                                    }
                                }

                                state = newState;
                                depth = newDepth;
                                lastProcessed = li;
                            }

                            if (!aborted && content.getVersion() == ver && highlightGeneration.get() == gen) {
                                synchronized (stateRangeLock) {
                                    if (content.getVersion() == ver && highlightGeneration.get() == gen) {
                                        if (converged) {
                                            stateDirtyFromLine = Math.max(stateDirtyFromLine, maxValid + 1);
                                            stateDirtyConvergeLine = 0;
                                        } else if (lastProcessed >= sLine) {
                                            stateDirtyFromLine = Math.max(stateDirtyFromLine, Math.min(lineCount, lastProcessed + 1));
                                            if (lastProcessed > propagatedUpToLine) {
                                                propagatedUpToLine = lastProcessed;
                                            }
                                            if (lastProcessed >= stateDirtyConvergeLine) {
                                                stateDirtyConvergeLine = 0;
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (!aborted && content.getVersion() == ver && highlightGeneration.get() == gen) {
                            boolean anyNeedsHighlight = (hl instanceof TreeSitterSyntaxHighlighter && lastVer != ver);
                            if (!anyNeedsHighlight) {
                                for (int l = safeStart; l <= safeEnd; l++) {
                                    ContentLine lineObj = content.getLine(l);
                                    if (lineObj.getTokens() == null
                                            || lineObj.isTokensDirty()
                                            || (rb && !lineObj.isRainbowApplied())
                                            || (!rb && lineObj.isRainbowApplied())) {
                                        anyNeedsHighlight = true;
                                        break;
                                    }
                                }
                            }

                            if (anyNeedsHighlight) {
                                hl.highlightViewport(content, safeStart, safeEnd);
                                anyUpdated = true;
                                for (int l = safeStart; l <= safeEnd && l < lineCount; l++) {
                                    if (content.getVersion() != ver || highlightGeneration.get() != gen) {
                                        aborted = true;
                                        break;
                                    }
                                    ContentLine lineObj = content.getLine(l);
                                    List<HighlightToken> lineTokens = lineObj.getTokens();
                                    if (lineTokens == null || lineObj.isTokensDirty()) {
                                        int lineState = lineObj.getTokenizerStartState();
                                        List<HighlightToken> fallbackTokens = hl.tokenizeLine(lineObj.toLineString(), l, lineState);
                                        if (rb && fallbackTokens != null) {
                                            List<HighlightToken> rbCopy = new ArrayList<>(fallbackTokens);
                                            BracketMatcher.applyRainbowBrackets(
                                                    rbCopy,
                                                    lineObj.toLineString(),
                                                    rbColors,
                                                    lineObj.getBracketStartDepth(),
                                                    lineState,
                                                    l,
                                                    ft);
                                            lineObj.setTokens(rbCopy, true);
                                        } else {
                                            lineObj.setTokens(fallbackTokens, false);
                                        }
                                    } else if (rb && !lineObj.isRainbowApplied()) {
                                        List<HighlightToken> rbCopy = new ArrayList<>(lineTokens);
                                        BracketMatcher.applyRainbowBrackets(
                                                rbCopy,
                                                lineObj.toLineString(),
                                                rbColors,
                                                lineObj.getBracketStartDepth(),
                                                lineObj.getTokenizerStartState(),
                                                l,
                                                ft);
                                        lineObj.setTokens(rbCopy, true);
                                    }
                                }
                                if (!aborted && content.getVersion() == ver && highlightGeneration.get() == gen) {
                                    synchronized (stateRangeLock) {
                                        if (content.getVersion() == ver && highlightGeneration.get() == gen) {
                                            lastHighlightedContentVersion = ver;
                                        }
                                    }
                                }
                            }
                        } else {
                            aborted = true;
                        }
                    }
                } finally {
                    content.releaseReadLock();
                }

                if (anyUpdated && !aborted) {
                    postInvalidateOnAnimation();
                }

                if (aborted) {
                    abortRetries++;
                    if (abortRetries < 3) {
                        continue;
                    }
                    break;
                }

                break;
            }
        } finally {
            isHighlightScheduled.set(false);
            // Check if another scroll or edit requested viewport highlighting while this worker was running.
            // If the sequence moved ahead, re-schedule immediately to eliminate lost-wakeup window.
            if (highlightRequestSeq.get() != handledSeq
                    && isHighlightScheduled.compareAndSet(false, true)) {
                Scheduler.getInstance().runOnCpu(this::runViewportHighlightWorker);
            }
        }
    }

    private void scheduleAutoComplete() {
        mainHandler.removeCallbacks(autoCompleteRunnable);
        if (lspBridge != null) {
            lspBridge.scheduleCompletion();
        } else {
            mainHandler.postDelayed(autoCompleteRunnable, AUTOCOMPLETE_DELAY_MS);
        }
    }

    public void triggerAutoComplete(boolean force) {
        if (lspBridge != null) {
            lspBridge.requestCompletion(cursor.line, cursor.column);
        }
    }

    private void triggerAutoComplete() {
        if (isProgrammaticChange || isUndoRedoActive) return;
        if (lspBridge != null) {
            lspBridge.requestCompletion(cursor.line, cursor.column);
        }
    }

    // Lifecycle

    /**
     * Returns true if the editor is currently inserting a completion item.
     */
    public boolean isInsertingCompletion() {
        return isInsertingCompletion;
    }

    // Internal — highlight

    /**
     * Checks whether {@code text} contains an unescaped TextMate tabstop, placeholder,
     * choice, or built-in variable syntax rather than literal identifier dollars like {@code $el}.
     */
    static boolean hasTextMateSnippetSyntax(@Nullable String text) {
        return com.cocode.vcode.ide.core.snippet.TextMateSnippetParser.containsSnippetSyntax(text);
    }

    /**
     * Injects selected autocomplete text, properly computing replace range.
     */
    void insertCompletion(CompletionItem item) {
        if (item == null || isInsertingCompletion) return;
        String insertText = item.getEffectiveInsertText();
        if (insertText == null) return;

        isInsertingCompletion = true;
        try {
            dismissAutoCompletePopup();
            mainHandler.removeCallbacks(autoCompleteRunnable);
            if (lspBridge != null) {
                lspBridge.cancelPendingCompletion();
            }
            flushActiveComposingToUndo();

            if (item.isSnippetChoice() && activeSnippetSession != null && activeSnippetSession.isActive()) {
                SnippetSession.TabstopGroup activeGroup = activeSnippetSession.getActiveGroup();
                if (activeGroup != null && !activeGroup.isFinalTabstop()) {
                    String choiceText = item.getInsertText() != null ? item.getInsertText() : insertText;
                    applySnippetChoiceCompletion(activeGroup, choiceText);
                    return;
                }
            }

            int flatCursor = content.flatOffset(cursor);
            int lineStartFlat = flatCursor - cursor.column;
            String linePrefix = content.getSubstring(lineStartFlat, flatCursor);

            // Compute wordStart
            int identCol = cursor.column;
            while (identCol > 0) {
                char c = linePrefix.charAt(identCol - 1);
                if (Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '$' || c == '@') {
                    identCol--;
                } else break;
            }
            int currentWordLen = cursor.column - identCol;

            // Update matched item replacement length if standard completion (snippets manage their own replace bounds)
            if (!item.isSnippetChoice() && !item.isSnippet() && item.getReplaceAfterLength() <= 0
                    && (item.getAdditionalTextEdits() == null || item.getAdditionalTextEdits().isEmpty())) {
                item.setReplaceLength(currentWordLen);
            }

            int col;
            if (item.getReplaceLength() > 0) {
                col = Math.max(0, cursor.column - item.getReplaceLength());
                if (identCol < col) {
                    col = identCol;
                }
            } else if (item.getReplaceLength() == 0) {
                if (currentWordLen > 0) {
                    col = identCol;
                } else {
                    col = cursor.column;
                }
            } else {
                col = identCol;
                if (col > 0 && linePrefix.charAt(col - 1) == '<' && insertText.startsWith("<")) {
                    col--;
                }
                if (col > 0 && linePrefix.charAt(col - 1) == '&' && insertText.startsWith("&")) {
                    col--;
                }
                if (col > 0 && linePrefix.charAt(col - 1) == '.' && insertText.startsWith(".")) {
                    col--;
                }
                if (col > 0 && linePrefix.charAt(col - 1) == '#' && insertText.startsWith("#")) {
                    col--;
                }
                if (col > 0 && linePrefix.charAt(col - 1) == ':' && insertText.startsWith(":")) {
                    col--;
                }
                if (col > 0 && linePrefix.charAt(col - 1) == '@' && insertText.startsWith("@")) {
                    col--;
                }
                if (col > 0 && insertText.length() > 0) {
                    char firstChar = insertText.charAt(0);
                    if ((firstChar == '.' || firstChar == '#' || firstChar == ':' || firstChar == '@')
                            && linePrefix.charAt(col - 1) == firstChar) {
                        col--;
                    }
                }
            }
            int wordStart = lineStartFlat + col;

            // Handle indentation for multi-line insertions
            StringBuilder baseIndent = new StringBuilder();
            for (int i = 0; i < col; i++) {
                char c = linePrefix.charAt(i);
                if (c == ' ' || c == '\t') baseIndent.append(c);
                else break;
            }
            String rawInsertText = insertText;
            boolean insideImport = isInsideImportStatement(flatCursor);

            // 1. Snippet detection and interactive expansion (suppressed inside import clauses)
            boolean isSnippet = !insideImport && (item.isSnippet()
                    || item.getType() == CompletionItem.Type.SNIPPET
                    || (item.getInsertTextFormat() == com.cocode.vcode.ide.core.lsp.model.InsertTextFormat.SNIPPET)
                    || hasTextMateSnippetSyntax(insertText));

            if (isSnippet) {
                SnippetVariableResolver resolver = new SnippetVariableResolver(
                        currentFile != null ? currentFile.getAbsolutePath() : null,
                        fileType,
                        hasSelection() ? getSelectedText() : null
                );
                ParsedSnippet parsedSnippet = TextMateSnippetParser.parse(rawInsertText, resolver);
                if (parsedSnippet != null) {
                    undoStack.beginAtomicGroup();
                    try {
                        if (item.getAutoImportPath() != null && !item.getAutoImportPath().isEmpty() && !insideImport) {
                            File curFile = getCurrentFile();
                            com.cocode.vcode.ide.core.lsp.model.TextEdit importEdit =
                                    com.cocode.vcode.ide.core.autocomplete.AutoImportHelper.computeAutoImportEdit(
                                            content.getText(), item.getAutoImportPath(), item.getLabel(), curFile);
                            if (importEdit != null) {
                                java.util.List<com.cocode.vcode.ide.core.lsp.model.TextEdit> existingEdits = item.getAdditionalTextEdits();
                                java.util.List<com.cocode.vcode.ide.core.lsp.model.TextEdit> updatedEdits = existingEdits != null
                                        ? new java.util.ArrayList<>(existingEdits)
                                        : new java.util.ArrayList<>();
                                updatedEdits.add(importEdit);
                                item.setAdditionalTextEdits(updatedEdits);
                            }
                        }

                        if (item.getAdditionalTextEdits() != null && !item.getAdditionalTextEdits().isEmpty()) {
                            int delta = 0;
                            for (com.cocode.vcode.ide.core.lsp.model.TextEdit edit : item.getAdditionalTextEdits()) {
                                if (edit.range != null && edit.range.start != null && edit.range.end != null) {
                                    int editStartFlat = content.flatOffset(new ContentPosition(edit.range.start.line, edit.range.start.character));
                                    int editEndFlat = content.flatOffset(new ContentPosition(edit.range.end.line, edit.range.end.character));
                                    if (editEndFlat <= wordStart) {
                                        int oldLen = Math.max(0, editEndFlat - editStartFlat);
                                        int newLen = edit.newText != null ? edit.newText.length() : 0;
                                        delta += (newLen - oldLen);
                                    }
                                }
                            }
                            applyTextEdits(item.getAdditionalTextEdits());
                            wordStart += delta;
                            flatCursor += delta;
                        }

                        int deleteEnd = flatCursor + Math.max(0, item.getReplaceAfterLength());
                        deleteEnd = Math.min(deleteEnd, content.totalLength());

                        // Clean up redundant trailing delimiter left by auto-close or duplicate bracket
                        if (deleteEnd < content.totalLength() && wordStart < flatCursor) {
                            String replacedPrefix = content.getSubstring(wordStart, flatCursor);
                            ContentPosition nextPos = content.positionAt(deleteEnd);
                            if (nextPos.column < content.lineLength(nextPos.line)) {
                                char nextCharInDoc = content.charAt(nextPos.line, nextPos.column);
                                if (nextCharInDoc == '}') {
                                    boolean hadBrace = replacedPrefix.contains("{");
                                    if (hadBrace && (autoCloseBrackets || item.getReplaceAfterLength() > 0 || isUnclosedDelimiter(replacedPrefix, '{', '}'))) {
                                        deleteEnd++;
                                    }
                                } else if (nextCharInDoc == ']') {
                                    boolean hadBracket = replacedPrefix.contains("[");
                                    if (hadBracket && (autoCloseBrackets || item.getReplaceAfterLength() > 0 || isUnclosedDelimiter(replacedPrefix, '[', ']'))) {
                                        deleteEnd++;
                                    }
                                }
                            }
                        }

                        if (deleteEnd > wordStart) {
                            String deletedText = content.getSubstring(wordStart, deleteEnd);
                            ContentPosition startPos = content.positionAt(wordStart);
                            ContentPosition endPos = content.positionAt(deleteEnd);
                            UndoStack.EditorSnapshot before = snapshotAt(cursor, selectionAnchor);
                            content.delete(startPos.line, startPos.column, endPos.line, endPos.column);
                            cursor = startPos;
                            selectionAnchor = null;
                            UndoStack.EditorSnapshot after = snapshotAt(cursor, null);
                            undoStack.recordDelete(startPos.line, startPos.column, endPos.line, endPos.column, deletedText, before, after);
                        }
                        startSnippetSession(parsedSnippet, wordStart);
                    } finally {
                        undoStack.endAtomicGroup();
                    }
                    return;
                }
            }

            if (insertText.contains("\n")) {
                String unit = getIndentUnit();
                if (!"\t".equals(unit)) {
                    insertText = insertText.replace("\t", unit);
                }
                insertText = insertText.replace("\n", "\n" + baseIndent);
            }

            if (insideImport) {
                // In import statements, never append parentheses, snippets or parameter placeholders
                insertText = item.getLabel();
            }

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

            // Deduplicate trailing bracket/quote
            int docLen = content.totalLength();
            if (!cleanInsert.isEmpty() && flatCursor < docLen) {
                char lastInserted = cleanInsert.charAt(cleanInsert.length() - 1);
                char nextInDoc = (cursor.column < content.lineLength(cursor.line))
                        ? content.charAt(cursor.line, cursor.column)
                        : '\n';
                if ((lastInserted == ')' || lastInserted == ']' || lastInserted == '}'
                        || lastInserted == '"' || lastInserted == '\'')
                        && lastInserted == nextInDoc) {
                    cleanInsert = cleanInsert.substring(0, cleanInsert.length() - 1);
                    finalCursorFlat = Math.min(finalCursorFlat, wordStart + cleanInsert.length());
                }
            }
            ContentPosition wordStartPos = content.positionAt(wordStart);
            ContentPosition beforeCursor = cursor;
            UndoStack.EditorSnapshot before = snapshotAt(beforeCursor, selectionAnchor);
            String deletedText = "";
            int deleteEnd = flatCursor + Math.max(0, item.getReplaceAfterLength());
            deleteEnd = Math.min(deleteEnd, content.totalLength());

            // Clean up redundant trailing delimiter left by auto-close or duplicate bracket
            if (deleteEnd < content.totalLength() && wordStart < flatCursor) {
                String replacedPrefix = content.getSubstring(wordStart, flatCursor);
                ContentPosition nextPos = content.positionAt(deleteEnd);
                if (nextPos.column < content.lineLength(nextPos.line)) {
                    char nextCharInDoc = content.charAt(nextPos.line, nextPos.column);
                    if (nextCharInDoc == '}') {
                        boolean hadBrace = replacedPrefix.contains("{");
                        if (hadBrace && (autoCloseBrackets || item.getReplaceAfterLength() > 0 || isUnclosedDelimiter(replacedPrefix, '{', '}'))) {
                            deleteEnd++;
                        }
                    } else if (nextCharInDoc == ']') {
                        boolean hadBracket = replacedPrefix.contains("[");
                        if (hadBracket && (autoCloseBrackets || item.getReplaceAfterLength() > 0 || isUnclosedDelimiter(replacedPrefix, '[', ']'))) {
                            deleteEnd++;
                        }
                    }
                }
            }
            try {
                if (deleteEnd > wordStart) {
                    deletedText = content.getSubstring(wordStart, deleteEnd);
                }
            } catch (Exception ignored) {
            }
            ContentPosition deleteEndPos = content.positionAt(deleteEnd);
            content.replace(wordStartPos.line, wordStartPos.column,
                    deleteEndPos.line, deleteEndPos.column, cleanInsert);
            int safeFinal = Math.min(finalCursorFlat, content.totalLength());
            cursor = content.positionAt(safeFinal);
            UndoStack.EditorSnapshot after = snapshotAt(cursor, null);
            undoStack.beginAtomicGroup();
            try {
                if (!deletedText.isEmpty()) {
                    undoStack.recordReplace(wordStartPos.line, wordStartPos.column,
                            deleteEndPos.line, deleteEndPos.column, deletedText, cleanInsert, before, after);
                } else {
                    undoStack.recordInsert(wordStartPos.line, wordStartPos.column, cleanInsert, before, after);
                }

                if (item.getAutoImportPath() != null && !item.getAutoImportPath().isEmpty() && !insideImport) {
                    File curFile = getCurrentFile();
                    com.cocode.vcode.ide.core.lsp.model.TextEdit importEdit =
                            com.cocode.vcode.ide.core.autocomplete.AutoImportHelper.computeAutoImportEdit(
                                    content.getText(), item.getAutoImportPath(), item.getLabel(), curFile);
                    if (importEdit != null) {
                        java.util.List<com.cocode.vcode.ide.core.lsp.model.TextEdit> existingEdits = item.getAdditionalTextEdits();
                        java.util.List<com.cocode.vcode.ide.core.lsp.model.TextEdit> updatedEdits = existingEdits != null
                                ? new java.util.ArrayList<>(existingEdits)
                                : new java.util.ArrayList<>();
                        updatedEdits.add(importEdit);
                        item.setAdditionalTextEdits(updatedEdits);
                    }
                }

                if (item.getAdditionalTextEdits() != null && !item.getAdditionalTextEdits().isEmpty()) {
                    int cursorFlat = content.flatOffset(cursor);
                    int adjustedCursorFlat = cursorFlat;
                    for (com.cocode.vcode.ide.core.lsp.model.TextEdit edit : item.getAdditionalTextEdits()) {
                        if (edit.range != null && edit.range.start != null && edit.range.end != null) {
                            int editStartFlat = content.flatOffset(new ContentPosition(edit.range.start.line, edit.range.start.character));
                            int editEndFlat = content.flatOffset(new ContentPosition(edit.range.end.line, edit.range.end.character));
                            if (editEndFlat <= cursorFlat) {
                                int oldLen = Math.max(0, editEndFlat - editStartFlat);
                                int newLen = edit.newText != null ? edit.newText.length() : 0;
                                adjustedCursorFlat += (newLen - oldLen);
                            }
                        }
                    }
                    applyTextEdits(item.getAdditionalTextEdits());
                    adjustedCursorFlat = Math.max(0, Math.min(adjustedCursorFlat, content.totalLength()));
                    cursor = content.positionAt(adjustedCursorFlat);
                    selectionAnchor = null;
                }
            } finally {
                undoStack.endAtomicGroup();
            }

            dismissAutoCompletePopup();
            scheduleHighlight();
            invalidate();
        } finally {
            isInsertingCompletion = false;
        }
    }

    private boolean isInsideImportStatement(int flatCursor) {
        if (content == null || flatCursor <= 0 || flatCursor > content.totalLength()) return false;
        int scanStart = Math.max(0, flatCursor - 400);
        String textBefore = content.getSubstring(scanStart, flatCursor);

        // Check if inside import { ... } block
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

        // Check if on a statement/line starting with import (e.g. import debounce from 'lodash')
        int lineStart = textBefore.lastIndexOf('\n');
        String currentLine = lineStart >= 0 ? textBefore.substring(lineStart + 1) : textBefore;
        String trimmed = currentLine.trim();
        return trimmed.startsWith("import ") || trimmed.startsWith("import{") || trimmed.startsWith("import*")
                || trimmed.startsWith("import\t") || trimmed.startsWith("import\n");
    }

    private void handleAutoClose(CharSequence text, int insertFlatPos, char typed) {
        String closing = getClosingPair(typed);
        if (closing == null) return;

        boolean isQuote = typed == '"' || typed == '\'' || typed == '`';
        if (isQuote && !autoCloseQuotes) return;
        if (!isQuote && !autoCloseBrackets) return;

        // Don't auto-close if the next char is already the closing char
        if (insertFlatPos < text.length() && text.charAt(insertFlatPos) == closing.charAt(0))
            return;

        final String toInsert = closing;
        mainHandler.post(() -> {
            isAutoClosing = true;
            // Insert closing char at cursor position (cursor was already advanced past typed char)
            int safeFlat = Math.min(content.flatOffset(cursor), content.totalLength());
            ContentPosition pos = content.positionAt(safeFlat);
            UndoStack.EditorSnapshot snapBefore = snapshotAt(cursor, null);
            content.insert(pos.line, pos.column, toInsert);
            // cursor stays before the inserted closing char — don't advance
            UndoStack.EditorSnapshot snapAfter = snapshotAt(cursor, null);
            undoStack.recordInsert(pos.line, pos.column, toInsert, snapBefore, snapAfter);
            isAutoClosing = false;
            scheduleHighlight();
            invalidate();
        });
    }

    // Internal — autocomplete

    private String getClosingPair(char open) {
        Character closing = IndentationEngine.checkAutoClose(open);
        return closing != null ? String.valueOf(closing) : null;
    }

    private void handleAutoCloseHtmlTag(int cursorAfterGt) {
        mainHandler.post(() -> {
            String currentText = content.getSubstring(0, Math.min(content.totalLength(), cursorAfterGt));
            String tagName = htmlTagParser.getCurrentOpenTagName(currentText, cursorAfterGt - 1);
            if (tagName == null || tagName.isEmpty() || HtmlTagParser.isVoidElement(tagName)) {
                return;
            }

            String closing = "</" + tagName + ">";
            isAutoClosing = true;
            ContentPosition insertPos = content.positionAt(cursorAfterGt);
            UndoStack.EditorSnapshot snapBefore = snapshotAt(cursor, null);
            content.insert(insertPos.line, insertPos.column, closing);
            UndoStack.EditorSnapshot snapAfter = snapshotAt(cursor, null);
            undoStack.recordInsert(insertPos.line, insertPos.column, closing, snapBefore, snapAfter);
            isAutoClosing = false;
            scheduleHighlight();
            invalidate();
        });
    }

    private void handleAutoIndent(String text, int newlineIndex) {
        if (!autoIndent || indentEngine == null) return;

        String innerIndent = indentEngine.getIndentForNewLine(text, newlineIndex, fileType);
        if (innerIndent == null) innerIndent = "";

        boolean isBracketSplit = false;
        String outerIndent = "";

        if (newlineIndex > 0 && newlineIndex + 1 < text.length()) {
            char before = text.charAt(newlineIndex - 1);
            char after = text.charAt(newlineIndex + 1);

            if ((before == '{' && after == '}')
                    || (before == '[' && after == ']')
                    || (before == '(' && after == ')')
                    || (before == '>' && after == '<')) {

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

        final String finalInnerIndent = innerIndent;
        final boolean finalSplit = isBracketSplit;
        final String finalOuterIndent = outerIndent;
        final int insertFlat = newlineIndex + 1;

        if (!finalInnerIndent.isEmpty() || finalSplit) {
            mainHandler.post(() -> {
                isApplyingHighlight = true;
                ContentPosition insertPos = content.positionAt(insertFlat);
                if (finalSplit) {
                    String injection = finalInnerIndent + "\n" + finalOuterIndent;
                    UndoStack.EditorSnapshot snapBefore = snapshotAt(cursor, null);
                    content.insert(insertPos.line, insertPos.column, injection);
                    // cursor is placed at end of inner-indent line
                    ContentPosition newCursor = content.positionAt(insertFlat + finalInnerIndent.length());
                    cursor = newCursor;
                    UndoStack.EditorSnapshot snapAfter = snapshotAt(cursor, null);
                    undoStack.recordInsert(insertPos.line, insertPos.column, injection, snapBefore, snapAfter);
                } else {
                    UndoStack.EditorSnapshot snapBefore = snapshotAt(cursor, null);
                    content.insert(insertPos.line, insertPos.column, finalInnerIndent);
                    ContentPosition newCursor = content.positionAt(insertFlat + finalInnerIndent.length());
                    cursor = newCursor;
                    UndoStack.EditorSnapshot snapAfter = snapshotAt(cursor, null);
                    undoStack.recordInsert(insertPos.line, insertPos.column, finalInnerIndent, snapBefore, snapAfter);
                }
                // Use setSelection only for scroll-sync, cursor already set above.
                setSelection(content.flatOffset(cursor));
                isApplyingHighlight = false;
            });
        }
    }

    private void updateBracketMatch(CharSequence text, int cursorFlat) {
        bracketMatchOpen = null;
        bracketMatchClose = null;
        if (!bracketHighlighting) {
            invalidate();
            return;
        }
        if (text.length() > 60000) {
            invalidate();
            return;
        }

        BracketMatcher.MatchResult match = null;
        if (cursorFlat < text.length()) match = bracketMatcher.findMatch(text, cursorFlat);
        if ((match == null || !match.found) && cursorFlat > 0)
            match = bracketMatcher.findMatch(text, cursorFlat - 1);
        if (match == null || !match.found)
            match = bracketMatcher.findEnclosing(text, cursorFlat);

        if (match != null && match.found) {
            bracketMatchOpen = content.positionAt(match.openPos);
            bracketMatchClose = content.positionAt(match.closePos);
        }
        invalidate();
    }

    private float spToPx(float sp, Context ctx) {
        return sp * ctx.getResources().getDisplayMetrics().scaledDensity;
    }

    private float dpToPx(float dp) {
        return dp * density;
    }

    private float dpToPx(float dp, Context ctx) {
        return dpToPx(dp);
    }

    // Internal — bracket match

    Paint getCursorPaint() {
        return cursorPaint;
    }

    float getDensity() {
        return density;
    }

    private void updateLongestLine(int changedLine) {
        int len = content.lineLength(changedLine);
        if (len > longestLineLength) longestLineLength = len;
    }

    private int getLongestLineLength() {
        if (longestLineDirty) {
            longestLineLength = content.longestLineLength();
            longestLineDirty = false;
        }
        return longestLineLength;
    }

    // Internal — comment detection

    private String buildTabSpaces() {
        return getIndentUnit();
    }

    // Internal — helpers

    private float getCursorX(int line, int col) {
        return getSubRowCursorX(line, wordWrap ? visualSubRow(line, col) : 0, col);
    }

    private float getSubRowCursorX(int line, int sr, int col) {
        if (content == null || line < 0 || line >= content.lineCount()) return 0f;
        int lineLen = content.lineLength(line);
        int subRowStart = wordWrap ? getSubRowStart(line, sr) : 0;
        subRowStart = Math.max(0, Math.min(subRowStart, lineLen));
        int targetCol = Math.max(0, Math.min(col, lineLen));
        if (targetCol <= subRowStart) {
            return 0f;
        }

        int effectiveTabSize = Math.max(1, tabSize);
        float spaceW = spaceWidth > 0 ? spaceWidth : charWidth;
        float cx = 0f;
        int visualCol = 0;

        int i = subRowStart;
        while (i < targetCol && i < lineLen) {
            char c = content.charAt(line, i);
            if (c == '\t') {
                int spacesToNextTab = effectiveTabSize - (visualCol % effectiveTabSize);
                cx += spacesToNextTab * spaceW;
                visualCol += spacesToNextTab;
                i++;
            } else if (Character.isHighSurrogate(c) && i + 1 < targetCol && i + 1 < lineLen && Character.isLowSurrogate(content.charAt(line, i + 1))) {
                surrogateBuffer[0] = c;
                surrogateBuffer[1] = content.charAt(line, i + 1);
                cx += textPaint.measureText(surrogateBuffer, 0, 2);
                visualCol += 2;
                i += 2;
            } else if (Character.isLowSurrogate(c)) {
                i++;
            } else {
                cx += charWidth;
                visualCol++;
                i++;
            }
        }

        List<HighlightToken> tokens = content.getLine(line).getTokens();
        if (tokens != null) {
            for (HighlightToken t : tokens) {
                if (t.hasPreviewColor && t.startCol >= subRowStart && t.startCol < targetCol) {
                    cx += charWidth * 1.2f;
                }
            }
        }
        return cx;
    }

    @VisibleForTesting
    ContentPosition touchToPosition(float touchX, float touchY) {
        if (content == null || content.lineCount() == 0) {
            return ContentPosition.ZERO;
        }
        if (wordWrap && (lineWrapBreaks == null || lineWrapBreaks.length != content.lineCount())) {
            invalidateAndRebuildVisualLayout();
        }
        int visualRow = (int) ((touchY + getScrollY() - getPaddingTop()) / lineHeightPx);
        int logicalLine = visualRowToLogicalLine(visualRow);
        logicalLine = Math.max(0, Math.min(logicalLine, content.lineCount() - 1));

        int lineLen = content.lineLength(logicalLine);
        int subRow = wordWrap ? Math.max(0, visualRow - visualRowOf(logicalLine)) : 0;
        int colOffset = wordWrap ? getSubRowStart(logicalLine, subRow) : 0;
        int colEnd = wordWrap ? getSubRowEnd(logicalLine, subRow) : lineLen;
        colOffset = Math.max(0, Math.min(colOffset, lineLen));
        colEnd = Math.max(colOffset, Math.min(colEnd, lineLen));

        float relativeX = touchX + (wordWrap ? 0 : getScrollX()) - getPaddingLeft();

        List<HighlightToken> tokens = content.getLine(logicalLine).getTokens();
        int effectiveTabSize = Math.max(1, tabSize);
        float spaceW = spaceWidth > 0 ? spaceWidth : charWidth;
        float currentX = 0f;
        int visualCol = 0;
        int i = colOffset;

        while (i < colEnd && i < lineLen) {
            char c = content.charAt(logicalLine, i);
            float circleExtra = 0f;
            if (tokens != null) {
                for (HighlightToken t : tokens) {
                    if (t.hasPreviewColor && t.startCol == i) {
                        circleExtra = charWidth * 1.2f;
                        break;
                    }
                }
            }

            float charAdvance;
            int colAdvance = 0;
            int charStep;
            if (c == '\t') {
                int spacesToNextTab = effectiveTabSize - (visualCol % effectiveTabSize);
                charAdvance = circleExtra + (spacesToNextTab * spaceW);
                colAdvance = spacesToNextTab;
                charStep = 1;
            } else if (Character.isHighSurrogate(c) && i + 1 < colEnd && i + 1 < lineLen && Character.isLowSurrogate(content.charAt(logicalLine, i + 1))) {
                surrogateBuffer[0] = c;
                surrogateBuffer[1] = content.charAt(logicalLine, i + 1);
                charAdvance = circleExtra + textPaint.measureText(surrogateBuffer, 0, 2);
                colAdvance = 2;
                charStep = 2;
            } else if (Character.isLowSurrogate(c)) {
                charAdvance = circleExtra;
                charStep = 1;
            } else {
                charAdvance = circleExtra + charWidth;
                colAdvance = 1;
                charStep = 1;
            }

            if (relativeX < currentX + charAdvance / 2f) {
                break;
            }
            currentX += charAdvance;
            visualCol += colAdvance;
            i += charStep;
        }

        int col = Math.max(0, Math.min(i, lineLen));
        return new ContentPosition(logicalLine, col);
    }

    /**
     * Selects the word at {@code pos}, mirroring Android stock EditText long-press behaviour.
     *
     * <ul>
     *   <li>Word characters: letter, digit, underscore, dollar sign (same as
     *       {@code android.text.method.WordIterator}).</li>
     *   <li>If the finger lands on a word character, the enclosing word is selected.</li>
     *   <li>If the finger lands at the end of a line or whitespace immediately after a word, that word is selected.</li>
     *   <li>If the line is empty or pos is on punctuation/whitespace not touching a word, returns {@code false}.</li>
     * </ul>
     *
     * @return {@code true} if a non-empty selection was made.
     */
    boolean selectWordAt(ContentPosition pos) {
        if (pos == null || pos.line < 0 || pos.line >= content.lineCount()) return false;
        int lineLen = content.lineLength(pos.line);
        if (lineLen == 0) return false;

        int targetCol = -1;
        if (pos.column < lineLen && isWordChar(content.charAt(pos.line, pos.column))) {
            targetCol = pos.column;
        } else if (pos.column > 0 && isWordChar(content.charAt(pos.line, pos.column - 1))) {
            // Only select preceding word if touch landed on trailing whitespace or at the end of the line
            // (prevents selecting words across punctuation like ';' or '>')
            if (pos.column >= lineLen || Character.isWhitespace(content.charAt(pos.line, pos.column))) {
                targetCol = pos.column - 1;
            }
        }

        if (targetCol == -1) return false;

        // Expand left to word start
        int wordStart = targetCol;
        while (wordStart > 0 && isWordChar(content.charAt(pos.line, wordStart - 1))) {
            wordStart--;
        }

        // Expand right to word end
        int wordEnd = targetCol + 1;
        while (wordEnd < lineLen && isWordChar(content.charAt(pos.line, wordEnd))) {
            wordEnd++;
        }

        if (wordStart >= wordEnd) return false;

        // Apply selection: anchor at start, cursor at end (matches EditText convention)
        selectionAnchor = new ContentPosition(pos.line, wordStart);
        cursor = new ContentPosition(pos.line, wordEnd);
        return true;
    }

    public Content getContent() {
        return content;
    }

    public UndoStack getUndoStack() {
        return undoStack;
    }

    public File getCurrentFile() {
        return currentFile != null ? currentFile : (lspBridge != null ? lspBridge.getCurrentFile() : null);
    }

    public void setCurrentFile(File file) {
        this.currentFile = file;
        if (file != null) {
            if (syntaxHighlighter instanceof TreeSitterSyntaxHighlighter) {
                ((TreeSitterSyntaxHighlighter) syntaxHighlighter).setDocumentUri(file.getAbsolutePath());
            }
            registerActiveEditor();
        }
    }

    private void registerActiveEditor() {
        ensureExternalSyncSubscribed();
        for (WeakReference<CodeEditText> ref : ACTIVE_EDITORS) {
            CodeEditText existing = ref.get();
            if (existing == null) {
                ACTIVE_EDITORS.remove(ref);
            } else if (existing == this) {
                return;
            }
        }
        ACTIVE_EDITORS.add(new WeakReference<>(this));
    }

    public void unregisterActiveEditor() {
        unsubscribeExternalSync();
        for (WeakReference<CodeEditText> ref : ACTIVE_EDITORS) {
            CodeEditText existing = ref.get();
            if (existing == null || existing == this) {
                ACTIVE_EDITORS.remove(ref);
            }
        }
    }

    private void ensureExternalSyncSubscribed() {
        if (externalReloadSub != null && externalDeleteSub != null) {
            return;
        }
        WeakReference<CodeEditText> selfRef = new WeakReference<>(this);
        IdeEventBus bus = IdeEventBus.getInstance();
        if (externalReloadSub == null) {
            final Disposable[] holder = new Disposable[1];
            Disposable sub = bus.subscribe(
                    DocumentEvent.DocumentExternalReloadEvent.class,
                    IdeEventBus.ThreadMode.MAIN,
                    event -> {
                        CodeEditText editor = selfRef.get();
                        if (editor == null) {
                            if (holder[0] != null) holder[0].dispose();
                            return;
                        }
                        if (editor.matchesExternalSyncUri(event.getCanonicalUri())) {
                            editor.reloadExternalContent(event.getNewText(), false);
                        }
                    }
            );
            holder[0] = sub;
            externalReloadSub = sub;
        }
        if (externalDeleteSub == null) {
            final Disposable[] holder = new Disposable[1];
            Disposable sub = bus.subscribe(
                    DocumentEvent.DocumentExternalDeleteEvent.class,
                    IdeEventBus.ThreadMode.MAIN,
                    event -> {
                        CodeEditText editor = selfRef.get();
                        if (editor == null) {
                            if (holder[0] != null) holder[0].dispose();
                            return;
                        }
                        if (editor.matchesExternalSyncUri(event.getCanonicalUri())) {
                            editor.reloadExternalContent("", true);
                        }
                    }
            );
            holder[0] = sub;
            externalDeleteSub = sub;
        }
    }

    private void unsubscribeExternalSync() {
        if (externalReloadSub != null) {
            externalReloadSub.dispose();
            externalReloadSub = null;
        }
        if (externalDeleteSub != null) {
            externalDeleteSub.dispose();
            externalDeleteSub = null;
        }
    }

    private boolean matchesExternalSyncUri(@Nullable String canonicalTarget) {
        if (canonicalTarget == null || canonicalTarget.isEmpty()) {
            return false;
        }
        File editorFile = getCurrentFile();
        if (editorFile == null) {
            return false;
        }
        String editorNorm = UriNormalizer.normalize(editorFile.getAbsolutePath());
        if (canonicalTarget.equals(editorNorm)) {
            return true;
        }
        return !UriNormalizer.isContentUri(canonicalTarget)
                && FileUtils.isSameFile(editorFile, new File(canonicalTarget));
    }

    public void applyWorkspaceEdit(WorkspaceEdit edit) {
        if (edit == null || edit.changes == null || edit.changes.isEmpty()) return;
        File cur = getCurrentFile();
        for (java.util.Map.Entry<String, List<TextEdit>> entry : edit.changes.entrySet()) {
            String uri = entry.getKey();
            List<TextEdit> edits = entry.getValue();
            if (edits == null || edits.isEmpty()) continue;

            File targetFile = com.cocode.vcode.ide.utils.FileUtils.uriToFile(uri);
            if (targetFile != null && cur != null && com.cocode.vcode.ide.utils.FileUtils.isSameFile(targetFile, cur)) {
                applyTextEdits(edits);
            } else if (targetFile != null) {
                try {
                    String languageId = FileType.fromFileName(targetFile.getName()).getLspLanguageId();
                    if (targetFile.exists()) {
                        String originalContent = com.cocode.vcode.ide.utils.FileUtils.readFile(targetFile);
                        if (originalContent != null) {
                            String updatedContent = applyEditsToString(originalContent, edits);
                            com.cocode.vcode.ide.utils.FileUtils.writeFile(targetFile, updatedContent);
                            com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().updateDocument(
                                    new TextSnapshot(targetFile.getAbsolutePath(), 0, languageId, updatedContent)
                            );
                        }
                    } else {
                        File parent = targetFile.getParentFile();
                        if (parent != null && !parent.exists()) {
                            parent.mkdirs();
                        }
                        StringBuilder sb = new StringBuilder();
                        for (TextEdit te : edits) {
                            if (te.newText != null) sb.append(te.newText);
                        }
                        String newContent = sb.toString();
                        com.cocode.vcode.ide.utils.FileUtils.writeFile(targetFile, newContent);
                        com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().updateDocument(
                                new TextSnapshot(targetFile.getAbsolutePath(), 0, languageId, newContent)
                        );
                    }
                } catch (Exception ignored) {
                }
            } else if (edit.changes.size() == 1) {
                applyTextEdits(edits);
            }
        }
    }

    public static String applyEditsToString(String text, List<TextEdit> edits) {
        if (text == null || edits == null || edits.isEmpty()) return text;
        List<TextEdit> sorted = new ArrayList<>(edits);
        Collections.sort(sorted, (a, b) -> {
            if (a.range == null || b.range == null) return 0;
            if (a.range.start == null || b.range.start == null) return 0;
            int lineCmp = Integer.compare(b.range.start.line, a.range.start.line);
            if (lineCmp != 0) return lineCmp;
            return Integer.compare(b.range.start.character, a.range.start.character);
        });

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

    private static int positionToOffset(String text, int line, int character) {
        if (text == null || line < 0) return 0;
        int currentLine = 0;
        int offset = 0;
        int len = text.length();
        while (offset < len && currentLine < line) {
            if (text.charAt(offset) == '\n') {
                currentLine++;
            }
            offset++;
        }
        if (currentLine < line) return len;
        return Math.min(len, offset + Math.max(0, character));
    }

    public void applyTextEdits(List<TextEdit> edits) {
        if (edits == null || edits.isEmpty()) return;
        List<TextEdit> sorted = new ArrayList<>(edits);
        Collections.sort(sorted, (a, b) -> {
            if (a.range == null || b.range == null) return 0;
            if (a.range.start == null || b.range.start == null) return 0;
            int lineCmp = Integer.compare(b.range.start.line, a.range.start.line);
            if (lineCmp != 0) return lineCmp;
            return Integer.compare(b.range.start.character, a.range.start.character);
        });

        beginAtomicGroup();
        try {
            int docTotal = content.totalLength();
            String currentDocText = docTotal > 0 ? content.getText() : "";
            boolean docHadTrailingNl = currentDocText.endsWith("\n");

            for (TextEdit edit : sorted) {
                if (edit.range == null || edit.range.start == null || edit.range.end == null) continue;
                String newText = edit.newText != null ? edit.newText : "";
                int editEndOffset = toOffset(edit.range.end);
                if (editEndOffset >= docTotal && !docHadTrailingNl && newText.endsWith("\n")) {
                    newText = newText.substring(0, newText.length() - 1);
                }
                replaceRange(
                        edit.range.start.line,
                        edit.range.start.character,
                        edit.range.end.line,
                        edit.range.end.character,
                        newText
                );
            }
        } finally {
            endAtomicGroup();
        }
    }

    public int toOffset(LspPosition pos) {
        if (pos == null) return -1;
        return content.flatOffset(new ContentPosition(pos.line, pos.character));
    }

    public interface OnContentChangeListener {
        void onContentChanged();
    }

    public interface OnTextLoadListener extends EditorHost.TextLoadListener {
    }

    /**
     * Listener notified when selection becomes active, collapses, or when an empty area is long-pressed.
     */
    public interface OnSelectionChangeListener {
        void onSelectionChanged(boolean hasSelection);

        void onEmptyLongPress();
    }

    // Inner classes

    public interface OnCursorIdleListener {
        void onCursorIdle(int flatOffset);
    }

    public interface OnScrollChangeListener {
        void onScrollChanged(int scrollX, int scrollY);
    }

    /**
     * Custom InputConnection that routes all IME mutations through the {@link Content} model.
     *
     * <p>This is the highest-risk section for OEM keyboard regressions (Samsung, Xiaomi/MIUI,
     * Gboard, SwiftKey all have quirks). Implements the minimum required subset robustly:
     * commitText, deleteSurroundingText, setComposingText/finishComposingText,
     * getTextBeforeCursor/getTextAfterCursor, setSelection, sendKeyEvent.
     */
    private static final class CodeInputConnection extends BaseInputConnection {

        private final CodeEditText editor;

        CodeInputConnection(CodeEditText editor) {
            super(editor, true);
            this.editor = editor;
        }

        /**
         * Computes the cursor position after inserting {@code text} starting at {@code from}.
         */
        private static ContentPosition advanceCursor(ContentPosition from, String text) {
            int line = from.line;
            int col = from.column;
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') {
                    line++;
                    col = 0;
                } else col++;
            }
            return new ContentPosition(line, col);
        }

        @Override
        public boolean beginBatchEdit() {
            editor.beginImeBatchEdit();
            return true;
        }

        @Override
        public boolean endBatchEdit() {
            editor.endImeBatchEdit();
            return true;
        }

        @Override
        public void closeConnection() {
            editor.forceUnwindImeBatchEdit();
            editor.flushActiveComposingToUndo(false);
            super.closeConnection();
        }

        @Override
        public boolean commitText(CharSequence text, int newCursorPosition) {
            if (text == null) return false;
            String insertText = text.toString();

            if (editor.composingStart >= 0 && editor.composingEnd >= editor.composingStart) {
                int total = editor.content.totalLength();
                int start = Math.max(0, Math.min(editor.composingStart, total));
                int end = Math.max(start, Math.min(editor.composingEnd, total));
                ContentPosition startPos = editor.content.positionAt(start);
                ContentPosition endPos = editor.content.positionAt(end);

                UndoStack.EditorSnapshot before = editor.initialComposingEditorSnapshot != null
                        ? editor.initialComposingEditorSnapshot
                        : editor.snapshotAt(editor.cursor, null);
                String deleted = editor.initialComposingSnapshot != null ? editor.initialComposingSnapshot : "";

                // When IME commits a closing bracket or quote matching the character right after the active composing range, skip over it
                boolean skippedOver = false;
                if (!insertText.isEmpty() && end < total) {
                    char lastCh = insertText.charAt(insertText.length() - 1);
                    boolean isBracket = (lastCh == ')' || lastCh == ']' || lastCh == '}') && editor.autoCloseBrackets;
                    boolean isQuote = (lastCh == '"' || lastCh == '\'' || lastCh == '`') && editor.autoCloseQuotes;
                    if ((isBracket || isQuote) && endPos.column < editor.content.lineLength(endPos.line)
                            && editor.content.charAt(endPos.line, endPos.column) == lastCh) {
                        String cleanInsert = insertText.substring(0, insertText.length() - 1);
                        if (cleanInsert.isEmpty() && end > start) {
                            try {
                                cleanInsert = editor.content.getSubstring(start, end);
                            } catch (Exception e) {
                                cleanInsert = "";
                            }
                        }
                        insertText = cleanInsert;
                        skippedOver = true;
                    }
                }

                editor.isSuppressingMirrorUndo = true;
                try {
                    editor.content.replace(startPos.line, startPos.column, endPos.line, endPos.column, insertText);
                } finally {
                    editor.isSuppressingMirrorUndo = false;
                }

                int finalPrimaryStart;
                SnippetSession session = editor.activeSnippetSession;
                if (editor.composingMirrorGroup != null && session != null && session.isActive()
                        && session.getActiveGroup() == editor.composingMirrorGroup) {
                    finalPrimaryStart = editor.composingMirrorGroup.getPrimaryRange().getStart();
                } else {
                    finalPrimaryStart = editor.initialComposingStart >= 0 ? editor.initialComposingStart : start;
                }

                int finalCursorFlat = Math.max(0, Math.min(finalPrimaryStart + insertText.length() + (skippedOver ? 1 : 0), editor.content.totalLength()));
                ContentPosition after = editor.content.positionAt(finalCursorFlat);
                editor.cursor = after;
                editor.selectionAnchor = null;

                editor.recordCompletedCompositionUndo(finalPrimaryStart, deleted, insertText,
                        before, editor.snapshotAt(after, null));
                editor.resetComposingTracking();

                editor.post(editor::ensureCursorVisible);
                editor.cursorVisible = true;
                editor.scheduleBlink();
                editor.invalidate();
                editor.scheduleHighlight();
                if (endsWithCompletionTerminator(insertText)) {
                    editor.cancelAutoComplete();
                } else {
                    editor.scheduleAutoComplete();
                }
                editor.mainHandler.removeCallbacks(editor.bracketMatchRunnable);
                editor.mainHandler.postDelayed(editor.bracketMatchRunnable, 150);
            } else {
                ContentPosition selAnchorBefore = editor.selectionAnchor;
                ContentPosition beforeCursor = editor.cursor;
                String deletedSel = "";
                ContentPosition delStart = null;
                ContentPosition delEnd = null;
                int selStart = -1;

                if (editor.selectionAnchor != null) {
                    selStart = editor.getSelectionStart();
                    int selEnd = editor.getSelectionEnd();
                    if (selStart != selEnd) {
                        delStart = editor.content.positionAt(selStart);
                        delEnd = editor.content.positionAt(selEnd);
                        try {
                            deletedSel = editor.content.getSubstring(selStart, selEnd);
                        } catch (Exception e) {
                            deletedSel = "";
                        }
                        if (insertText.isEmpty()) {
                            editor.cursor = delStart;
                            editor.selectionAnchor = null;
                            editor.deleteRangeWithMirrorUndo(delStart.line, delStart.column, delEnd.line, delEnd.column,
                                    selStart, deletedSel, editor.snapshotAt(beforeCursor, selAnchorBefore),
                                    editor.snapshotAt(delStart, null));
                            editor.invalidate();
                            editor.scheduleHighlight();
                            return true;
                        }
                    }
                    editor.selectionAnchor = null;
                }

                insertAtCursor(insertText, deletedSel, delStart, delEnd, beforeCursor, selAnchorBefore);
            }
            return true;
        }

        @Override
        public boolean setComposingText(CharSequence text, int newCursorPosition) {
            if (editor.composingStart < 0) {
                if (editor.hasSelection()) {
                    int rawStart = editor.getSelectionStart();
                    int rawEnd = editor.getSelectionEnd();
                    int total = editor.content.totalLength();
                    int selMin = Math.max(0, Math.min(Math.min(rawStart, rawEnd), total));
                    int selMax = Math.max(selMin, Math.min(Math.max(rawStart, rawEnd), total));
                    editor.initialComposingStart = selMin;
                    editor.composingStart = selMin;
                    editor.composingEnd = selMax;
                    try {
                        editor.initialComposingSnapshot = editor.content.getSubstring(selMin, selMax);
                    } catch (Exception ex) {
                        editor.initialComposingSnapshot = "";
                    }
                    editor.initialComposingEditorSnapshot = editor.snapshotAt(editor.cursor, editor.selectionAnchor);
                    editor.selectionAnchor = null;
                } else {
                    editor.selectionAnchor = null;
                    int curFlat = editor.content.flatOffset(editor.cursor);
                    editor.initialComposingStart = curFlat;
                    editor.composingStart = curFlat;
                    editor.composingEnd = curFlat;
                    editor.initialComposingSnapshot = "";
                    editor.initialComposingEditorSnapshot = editor.snapshotAt(editor.cursor, null);
                }
                editor.captureComposingMirrors();
            }

            // Suppress IndentationEngine.checkAutoClose() and BracketMatcher during active composing
            editor.mainHandler.removeCallbacks(editor.bracketMatchRunnable);

            // Replace active composing range in Content with live mirror preview but suppressed partial undo
            String str = text != null ? text.toString() : "";
            editor.isSuppressingMirrorUndo = true;
            try {
                replaceRange(editor.composingStart, editor.composingEnd, str, false);
            } finally {
                editor.isSuppressingMirrorUndo = false;
            }

            SnippetSession session = editor.activeSnippetSession;
            if (editor.composingMirrorGroup != null && session != null && session.isActive()
                    && session.getActiveGroup() == editor.composingMirrorGroup) {
                editor.composingStart = editor.composingMirrorGroup.getPrimaryRange().getStart();
                editor.initialComposingStart = editor.composingStart;
            }

            editor.composingEnd = editor.composingStart + str.length();
            editor.cursor = editor.content.positionAt(editor.composingEnd);
            return true;
        }

        @Override
        public boolean finishComposingText() {
            if (editor.composingStart >= 0 && editor.composingEnd >= editor.composingStart) {
                int total = editor.content.totalLength();
                int start = Math.max(0, Math.min(
                        editor.initialComposingStart >= 0 ? editor.initialComposingStart : editor.composingStart, total));
                int end = Math.max(start, Math.min(editor.composingEnd, total));

                String committedText;
                try {
                    committedText = editor.content.getSubstring(start, end);
                } catch (Exception e) {
                    committedText = "";
                }

                editor.flushActiveComposingToUndo(false);

                if (committedText.isEmpty() || endsWithCompletionTerminator(committedText)) {
                    editor.cancelAutoComplete();
                } else {
                    editor.scheduleAutoComplete();
                }
                editor.mainHandler.removeCallbacks(editor.bracketMatchRunnable);
                editor.mainHandler.postDelayed(editor.bracketMatchRunnable, 150);
            }
            super.finishComposingText();
            return true;
        }

        @Override
        public boolean setComposingRegion(int start, int end) {
            editor.flushActiveComposingToUndo(false);
            int total = editor.content.totalLength();
            int rawMin = Math.min(start, end);
            int rawMax = Math.max(start, end);
            editor.composingStart = Math.max(0, Math.min(rawMin, total));
            editor.composingEnd = Math.max(editor.composingStart, Math.min(rawMax, total));
            editor.initialComposingStart = editor.composingStart;
            try {
                editor.initialComposingSnapshot = editor.content.getSubstring(editor.composingStart, editor.composingEnd);
            } catch (Exception e) {
                editor.initialComposingSnapshot = "";
            }
            editor.initialComposingEditorSnapshot = editor.snapshotAt(editor.cursor, editor.selectionAnchor);
            editor.captureComposingMirrors();
            return true;
        }

        private static boolean splitsSurrogatePair(Content content, int flatOffset) {
            if (flatOffset <= 0 || flatOffset >= content.totalLength()) {
                return false;
            }
            ContentPosition pos = content.positionAt(flatOffset);
            return pos.column > 0
                    && pos.column < content.lineLength(pos.line)
                    && Character.isHighSurrogate(content.charAt(pos.line, pos.column - 1))
                    && Character.isLowSurrogate(content.charAt(pos.line, pos.column));
        }

        @Override
        public boolean deleteSurroundingText(int beforeLength, int afterLength) {
            editor.flushActiveComposingToUndo(false);
            editor.executeDeletion(() -> deleteSurroundingTextInternal(beforeLength, afterLength));
            return true;
        }

        private void deleteSurroundingTextInternal(int beforeLength, int afterLength) {
            if (deleteSelection()) return;

            int beforeLineCount = editor.content.lineCount();

            int cursorFlat = editor.content.flatOffset(editor.cursor);
            int totalLen = editor.content.totalLength();

            if (beforeLength == 1 && afterLength == 0 && (editor.autoCloseBrackets || editor.autoCloseQuotes)) {
                int newCursorFlat = editor.content.flatOffset(editor.cursor);
                if (newCursorFlat > 0 && newCursorFlat < totalLen) {
                    ContentPosition prevPos = editor.content.positionAt(newCursorFlat - 1);
                    if (prevPos.line == editor.cursor.line && editor.cursor.column < editor.content.lineLength(editor.cursor.line)) {
                        char beforeCh = editor.content.charAt(prevPos.line, prevPos.column);
                        char afterCh = editor.content.charAt(editor.cursor.line, editor.cursor.column);
                        if ((beforeCh == '{' && afterCh == '}')
                                || (beforeCh == '[' && afterCh == ']')
                                || (beforeCh == '(' && afterCh == ')')
                                || (beforeCh == '"' && afterCh == '"')
                                || (beforeCh == '\'' && afterCh == '\'')
                                || (beforeCh == '`' && afterCh == '`')) {
                            afterLength = 1;
                        }
                    }
                }
            }

            boolean hasSnippetMirrors = editor.hasActiveSnippetMirrors();
            if (hasSnippetMirrors) {
                editor.undoStack.beginAtomicGroup();
            }
            try {
                if (afterLength > 0) {
                    int afterEnd = Math.min(cursorFlat + afterLength, totalLen);
                    if (afterEnd > cursorFlat && splitsSurrogatePair(editor.content, afterEnd)) {
                        afterEnd++;
                    }
                    if (afterEnd > cursorFlat) {
                        ContentPosition startPos = editor.content.positionAt(cursorFlat);
                        ContentPosition endPos = editor.content.positionAt(afterEnd);
                        String deleted;
                        try {
                            deleted = editor.content.getSubstring(cursorFlat, afterEnd);
                        } catch (Exception e) {
                            deleted = "";
                        }
                        if (hasSnippetMirrors) {
                            editor.pendingAtomicCursorFlat = cursorFlat;
                            editor.undoStack.recordDelete(startPos.line, startPos.column,
                                    endPos.line, endPos.column, deleted,
                                    editor.snapshotAt(editor.cursor, null), editor.snapshotAt(editor.cursor, null));
                        }
                        editor.content.delete(startPos.line, startPos.column, endPos.line, endPos.column);
                        if (!hasSnippetMirrors) {
                            editor.undoStack.recordDelete(startPos.line, startPos.column,
                                    endPos.line, endPos.column, deleted,
                                    editor.snapshotAt(editor.cursor, null), editor.snapshotAt(editor.cursor, null));
                        }
                    }
                }

                if (beforeLength > 0) {
                    int newCursorFlat = editor.content.flatOffset(editor.cursor);
                    int beforeStart = Math.max(0, newCursorFlat - beforeLength);
                    if (beforeStart < newCursorFlat && splitsSurrogatePair(editor.content, beforeStart)) {
                        beforeStart--;
                    }
                    if (beforeStart < newCursorFlat) {
                        ContentPosition startPos = editor.content.positionAt(beforeStart);
                        ContentPosition endPos = editor.content.positionAt(newCursorFlat);
                        String deleted;
                        try {
                            deleted = editor.content.getSubstring(beforeStart, newCursorFlat);
                        } catch (Exception e) {
                            deleted = "";
                        }
                        if (hasSnippetMirrors) {
                            editor.pendingAtomicCursorFlat = beforeStart;
                            editor.undoStack.recordDelete(startPos.line, startPos.column,
                                    endPos.line, endPos.column, deleted,
                                    editor.snapshotAt(endPos, null), editor.snapshotAt(startPos, null));
                        }
                        editor.content.delete(startPos.line, startPos.column, endPos.line, endPos.column);
                        editor.cursor = startPos;
                        if (!hasSnippetMirrors) {
                            editor.undoStack.recordDelete(startPos.line, startPos.column,
                                    endPos.line, endPos.column, deleted,
                                    editor.snapshotAt(endPos, null), editor.snapshotAt(startPos, null));
                        }
                    }
                }
            } finally {
                if (hasSnippetMirrors) {
                    int resolvedFlat = editor.pendingAtomicCursorFlat;
                    editor.pendingAtomicCursorFlat = -1;
                    if (resolvedFlat >= 0) {
                        editor.cursor = editor.content.positionAt(Math.max(0, Math.min(resolvedFlat, editor.content.totalLength())));
                    }
                    editor.undoStack.endAtomicGroup();
                }
            }

            int afterLineCount = editor.content.lineCount();
            if (afterLineCount != beforeLineCount) {
                // Tokens now shift implicitly with the lines.
            }

            editor.post(editor::ensureCursorVisible);
            editor.cursorVisible = true;
            editor.scheduleBlink();
            editor.invalidate();
            editor.scheduleHighlight();
        }

        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            int cursorFlat = editor.content.flatOffset(editor.cursor);
            int start = Math.max(0, cursorFlat - n);
            try {
                return editor.content.getSubstring(start, cursorFlat);
            } catch (Exception e) {
                return "";
            }
        }

        @Override
        public CharSequence getTextAfterCursor(int n, int flags) {
            int cursorFlat = editor.content.flatOffset(editor.cursor);
            int total = editor.content.totalLength();
            int end = Math.min(total, cursorFlat + n);
            try {
                return editor.content.getSubstring(cursorFlat, end);
            } catch (Exception e) {
                return "";
            }
        }

        @Override
        public CharSequence getSelectedText(int flags) {
            if (editor.selectionAnchor == null) return "";
            int start = editor.getSelectionStart();
            int end = editor.getSelectionEnd();
            try {
                return editor.content.getSubstring(start, end);
            } catch (Exception e) {
                return "";
            }
        }

        @Override
        public boolean setSelection(int start, int end) {
            editor.isSettingSelectionFromIme = true;
            try {
                // Flush any edited composing text to undo and clear composing bounds so the IME
                // does not snap back to the composing anchor when moving cursor (e.g. spacebar slide).
                editor.flushActiveComposingToUndo(false);
                editor.setSelection(start, end);
            } finally {
                editor.isSettingSelectionFromIme = false;
            }
            return true;
        }

        @Override
        public boolean sendKeyEvent(android.view.KeyEvent event) {
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN)
                return super.sendKeyEvent(event);

            switch (event.getKeyCode()) {
                case android.view.KeyEvent.KEYCODE_DEL:
                    if (event.isCtrlPressed() || event.isMetaPressed()) {
                        editor.flushActiveComposingToUndo(false);
                        editor.deleteWord(false);
                    } else {
                        handleBackspace();
                    }
                    return true;
                case android.view.KeyEvent.KEYCODE_FORWARD_DEL:
                    editor.flushActiveComposingToUndo(false);
                    if (event.isCtrlPressed() || event.isMetaPressed()) {
                        editor.deleteWord(true);
                    } else {
                        editor.performForwardDelete();
                    }
                    return true;
                case android.view.KeyEvent.KEYCODE_ENTER:
                    if (editor.isAutoCompletePopupShowing()
                            || event.isCtrlPressed() || event.isMetaPressed()
                            || event.isShiftPressed() || event.isAltPressed()) {
                        if (editor.onKeyDown(event.getKeyCode(), event)) {
                            return true;
                        }
                    }
                    commitText("\n", 1);
                    return true;
                case android.view.KeyEvent.KEYCODE_TAB:
                    if (event.isCtrlPressed() || event.isMetaPressed()) {
                        if (editor.getContext() instanceof Activity) {
                            if (((Activity) editor.getContext()).dispatchKeyEvent(event)) {
                                return true;
                            }
                        }
                        return false;
                    }
                    if (editor.isAutoCompletePopupShowing()
                            || editor.isSnippetSessionActive()
                            || event.isShiftPressed() || event.isAltPressed() || editor.hasSelection()) {
                        if (editor.onKeyDown(event.getKeyCode(), event)) {
                            return true;
                        }
                    }
                    commitText(editor.buildTabSpaces(), 1);
                    return true;
                default:
                    if (editor.onKeyDown(event.getKeyCode(), event)) {
                        return true;
                    }
                    return super.sendKeyEvent(event);
            }
        }

        /**
         * Inserts {@code text} at the current cursor position. If {@code deletedSel} is non-empty,
         * replaces {@code [delStart, delEnd)} atomically so both deletion and insertion combine
         * with any active snippet mirror synchronization into a single undo unit.
         */
        private void insertAtCursor(String text, String deletedSel,
                                    ContentPosition delStart, ContentPosition delEnd,
                                    ContentPosition beforeCursor, ContentPosition selAnchorBefore) {
            if (text == null || text.isEmpty()) {
                return;
            }

            boolean hasDeletedSel = deletedSel != null && !deletedSel.isEmpty() && delStart != null && delEnd != null;
            ContentPosition before = hasDeletedSel ? delStart : editor.cursor;
            int beforeFlat = editor.content.flatOffset(before);

            // Skip over already closed bracket/quote when typed
            if (text.length() == 1 && !hasDeletedSel) {
                char typed = text.charAt(0);
                boolean isBracket = (typed == ')' || typed == ']' || typed == '}') && editor.autoCloseBrackets;
                boolean isQuote = (typed == '"' || typed == '\'' || typed == '`') && editor.autoCloseQuotes;
                if (isBracket || isQuote) {
                    if (beforeFlat < editor.content.totalLength()
                            && before.column < editor.content.lineLength(before.line)
                            && editor.content.charAt(before.line, before.column) == typed) {
                        editor.cursor = editor.content.positionAt(beforeFlat + 1);
                        editor.selectionAnchor = null;
                        editor.post(editor::ensureCursorVisible);
                        editor.cursorVisible = true;
                        editor.scheduleBlink();
                        editor.invalidate();
                        editor.scheduleHighlight();
                        editor.cancelAutoComplete();
                        editor.mainHandler.removeCallbacks(editor.bracketMatchRunnable);
                        editor.mainHandler.postDelayed(editor.bracketMatchRunnable, 150);
                        return;
                    }
                }
            }

            // Group the keystroke and its async side effects (auto-close, auto-indent)
            // into a single undo step. Group is closed via a posted Runnable to ensure
            // it executes after the async handlers finish.
            char typedChar = (text.length() == 1) ? text.charAt(0) : 0;
            boolean mayHaveSideEffects = text.length() == 1 && !editor.isAutoClosing && (
                    typedChar == '\n'
                    || ((editor.autoCloseBrackets || editor.autoCloseQuotes) && editor.getClosingPair(typedChar) != null)
                    || (editor.autoCloseHtmlTags && editor.fileType == com.cocode.vcode.ide.core.model.FileType.HTML && typedChar == '>')
            );
            boolean hasSnippetMirrors = editor.hasActiveSnippetMirrors();
            if (mayHaveSideEffects || hasSnippetMirrors) {
                editor.undoStack.beginAtomicGroup();
            }

            ContentPosition after = advanceCursor(before, text);
            if (hasSnippetMirrors) {
                editor.pendingAtomicCursorFlat = beforeFlat + text.length();
                if (hasDeletedSel) {
                    editor.undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                            deletedSel, text, editor.snapshotAt(beforeCursor, selAnchorBefore), editor.snapshotAt(after, null));
                } else {
                    editor.undoStack.recordInsert(before.line, before.column, text,
                            editor.snapshotAt(before, null), editor.snapshotAt(after, null));
                }
            }

            editor.isTypingText = true;
            try {
                if (hasDeletedSel) {
                    editor.content.replace(delStart.line, delStart.column, delEnd.line, delEnd.column, text);
                } else {
                    editor.content.insert(before.line, before.column, text);
                }
            } finally {
                editor.isTypingText = false;
                if (hasSnippetMirrors) {
                    int resolvedFlat = editor.pendingAtomicCursorFlat;
                    editor.pendingAtomicCursorFlat = -1;
                    if (resolvedFlat >= 0) {
                        after = editor.content.positionAt(Math.max(0, Math.min(resolvedFlat, editor.content.totalLength())));
                    }
                }
            }

            editor.cursor = after;
            editor.selectionAnchor = null;

            if (!hasSnippetMirrors) {
                if (hasDeletedSel) {
                    editor.undoStack.recordReplace(delStart.line, delStart.column, delEnd.line, delEnd.column,
                            deletedSel, text, editor.snapshotAt(beforeCursor, selAnchorBefore), editor.snapshotAt(after, null));
                } else {
                    editor.undoStack.recordInsert(before.line, before.column, text,
                            editor.snapshotAt(before, null), editor.snapshotAt(after, null));
                }
            }

            // Side effects
            if (mayHaveSideEffects) {
                char typed = text.charAt(0);
                if (editor.autoCloseBrackets || editor.autoCloseQuotes) {
                    editor.handleAutoClose(editor.content, beforeFlat + 1, typed);
                }
                if (editor.autoCloseHtmlTags
                        && editor.fileType == FileType.HTML
                        && typed == '>') {
                    editor.handleAutoCloseHtmlTag(beforeFlat + 1);
                }
                if (typed == '\n') {
                    int indentTextEnd = Math.min(editor.content.totalLength(), beforeFlat + 2);
                    editor.handleAutoIndent(editor.content.getSubstring(0, indentTextEnd), beforeFlat);
                }
                // Close atomic group after all async handlers have posted their operations
                editor.mainHandler.post(editor.undoStack::endAtomicGroup);
            } else if (hasSnippetMirrors) {
                editor.undoStack.endAtomicGroup();
            }

            editor.post(editor::ensureCursorVisible);
            editor.cursorVisible = true;
            editor.scheduleBlink();
            editor.invalidate();
            editor.scheduleHighlight();
            if (endsWithCompletionTerminator(text)) {
                editor.cancelAutoComplete();
            } else {
                boolean fastFiltered = false;
                char typed = text.charAt(0);
                boolean isTemplateDollar = typed == '$' && editor.isDollarTemplateTriggerAtCursor();
                if (editor.isAutoCompletePopupShowing() && !isTemplateDollar
                        && editor.isPrefixContinuationString(text)) {
                    fastFiltered = editor.refilterAutoCompletePopup();
                }
                if (fastFiltered) {
                    if (editor.shouldScheduleBackgroundCompletionRefresh()) {
                        editor.scheduleAutoComplete();
                    } else {
                        editor.cancelPendingAutoComplete();
                    }
                } else {
                    editor.scheduleAutoComplete();
                }
            }
            editor.mainHandler.removeCallbacks(editor.bracketMatchRunnable);
            editor.mainHandler.postDelayed(editor.bracketMatchRunnable, 150);
        }

        /**
         * Replaces [start, end) flat-offset range with replacement text.
         */
        private void replaceRange(int start, int end, String replacement, boolean recordUndo) {
            int total = editor.content.totalLength();
            start = Math.max(0, Math.min(start, total));
            end = Math.max(start, Math.min(end, total));

            ContentPosition startPos = editor.content.positionAt(start);
            ContentPosition endPos = editor.content.positionAt(end);

            if (recordUndo) {
                String deleted;
                try {
                    deleted = editor.content.getSubstring(start, end);
                } catch (Exception e) {
                    deleted = "";
                }
                UndoStack.EditorSnapshot before = editor.snapshotAt(editor.cursor, editor.selectionAnchor);
                editor.content.replace(startPos.line, startPos.column,
                        endPos.line, endPos.column, replacement);
                int newFlat = start + (replacement != null ? replacement.length() : 0);
                ContentPosition afterPos = editor.content.positionAt(newFlat);
                UndoStack.EditorSnapshot after = editor.snapshotAt(afterPos, null);
                if (!deleted.isEmpty() || (replacement != null && !replacement.isEmpty())) {
                    editor.undoStack.recordReplace(startPos.line, startPos.column, endPos.line, endPos.column,
                            deleted, replacement != null ? replacement : "", before, after);
                    editor.undoStack.commitPending();
                }
            } else {
                editor.content.replace(startPos.line, startPos.column,
                        endPos.line, endPos.column, replacement);
            }

            int newFlat = start + (replacement != null ? replacement.length() : 0);
            editor.cursor = editor.content.positionAt(newFlat);
            editor.selectionAnchor = null;
            editor.post(editor::ensureCursorVisible);
            editor.cursorVisible = true;
            editor.scheduleBlink();
            editor.invalidate();
            editor.scheduleHighlight();
            if (replacement == null || replacement.isEmpty() || endsWithCompletionTerminator(replacement)) {
                editor.cancelAutoComplete();
            } else {
                boolean fastFiltered = false;
                char typed = replacement.charAt(0);
                boolean isTemplateDollar = typed == '$' && editor.isDollarTemplateTriggerAtCursor();
                if (editor.isAutoCompletePopupShowing() && !isTemplateDollar
                        && editor.isPrefixContinuationString(replacement)) {
                    fastFiltered = editor.refilterAutoCompletePopup();
                }
                if (fastFiltered) {
                    if (editor.shouldScheduleBackgroundCompletionRefresh()) {
                        editor.scheduleAutoComplete();
                    } else {
                        editor.cancelPendingAutoComplete();
                    }
                } else {
                    editor.scheduleAutoComplete();
                }
            }
        }

        /**
         * Deletes the current selection if any. Returns true if something was deleted.
         */
        private boolean deleteSelection() {
            if (editor.selectionAnchor == null) return false;
            int start = editor.getSelectionStart();
            int end = editor.getSelectionEnd();
            if (start == end) {
                editor.selectionAnchor = null;
                return false;
            }

            ContentPosition startPos = editor.content.positionAt(start);
            ContentPosition endPos = editor.content.positionAt(end);
            ContentPosition selAnchorBefore = editor.selectionAnchor;
            ContentPosition beforeCursor = editor.cursor;
            String deleted;
            try {
                deleted = editor.content.getSubstring(start, end);
            } catch (Exception e) {
                deleted = "";
            }

            editor.cursor = startPos;
            editor.selectionAnchor = null;
            editor.deleteRangeWithMirrorUndo(startPos.line, startPos.column, endPos.line, endPos.column,
                    start, deleted, editor.snapshotAt(beforeCursor, selAnchorBefore), editor.snapshotAt(startPos, null));
            return true;
        }

        /**
         * Deletes the character immediately before the cursor (Backspace).
         */
        private void handleBackspace() {
            editor.flushActiveComposingToUndo(false);
            editor.executeDeletion(this::handleBackspaceInternal);
        }

        private void handleBackspaceInternal() {
            if (deleteSelection()) return;
            int cursorFlat = editor.content.flatOffset(editor.cursor);
            if (cursorFlat <= 0) return;

            ContentPosition newCursorPos = editor.content.positionAt(cursorFlat - 1);
            String deleted;
            if (newCursorPos.column < editor.content.lineLength(newCursorPos.line)) {
                deleted = String.valueOf(editor.content.charAt(newCursorPos.line, newCursorPos.column));
            } else {
                deleted = "\n";
            }

            boolean deletePair = false;
            if (editor.deleteMatchingPairs
                    && newCursorPos.line == editor.cursor.line
                    && editor.cursor.column < editor.content.lineLength(editor.cursor.line)
                    && (editor.autoCloseBrackets || editor.autoCloseQuotes)) {
                char before = deleted.charAt(0);
                char after = editor.content.charAt(editor.cursor.line, editor.cursor.column);
                if ((before == '{' && after == '}')
                        || (before == '[' && after == ']')
                        || (before == '(' && after == ')')
                        || (before == '"' && after == '"')
                        || (before == '\'' && after == '\'')
                        || (before == '`' && after == '`')) {
                    deletePair = true;
                }
            }

            ContentPosition oldCursor = editor.cursor;
            ContentPosition delEnd = deletePair ? editor.content.positionAt(cursorFlat + 1) : oldCursor;
            String totalDeleted = deletePair ? (deleted + editor.content.charAt(editor.cursor.line, editor.cursor.column)) : deleted;

            editor.cursor = newCursorPos;
            editor.selectionAnchor = null;
            editor.deleteRangeWithMirrorUndo(newCursorPos.line, newCursorPos.column,
                    delEnd.line, delEnd.column, cursorFlat - 1, totalDeleted,
                    editor.snapshotAt(oldCursor, null), editor.snapshotAt(newCursorPos, null));
            editor.post(editor::ensureCursorVisible);
            editor.cursorVisible = true;
            editor.scheduleBlink();
            editor.invalidate();
            editor.scheduleHighlight();
            editor.mainHandler.removeCallbacks(editor.bracketMatchRunnable);
            editor.mainHandler.postDelayed(editor.bracketMatchRunnable, 150);
        }

        /**
         * Deletes the character immediately after the cursor (Delete key).
         */
        private void handleForwardDelete() {
            editor.executeDeletion(this::handleForwardDeleteInternal);
        }

        private void handleForwardDeleteInternal() {
            if (deleteSelection()) return;
            int cursorFlat = editor.content.flatOffset(editor.cursor);
            int total = editor.content.totalLength();
            if (cursorFlat >= total) return;

            ContentPosition endPos = editor.content.positionAt(cursorFlat + 1);
            String deleted;
            if (editor.cursor.column < editor.content.lineLength(editor.cursor.line)) {
                deleted = String.valueOf(editor.content.charAt(editor.cursor.line, editor.cursor.column));
            } else {
                deleted = "\n";
            }
            ContentPosition fixedCursor = editor.cursor;
            editor.deleteRangeWithMirrorUndo(fixedCursor.line, fixedCursor.column,
                    endPos.line, endPos.column, cursorFlat, deleted,
                    editor.snapshotAt(fixedCursor, null), editor.snapshotAt(fixedCursor, null));
            editor.post(editor::ensureCursorVisible);
            editor.invalidate();
            editor.scheduleHighlight();
        }
    }


}
