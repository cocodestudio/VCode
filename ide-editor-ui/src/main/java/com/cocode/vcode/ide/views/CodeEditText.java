package com.cocode.vcode.ide.views;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.editor.ui.R;
import com.cocode.vcode.ide.core.autocomplete.AutoCompleteEngine;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.editor.text.ContentPosition;
import com.cocode.vcode.ide.core.editor.text.UndoStack;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.ModalKeyTarget;
import com.cocode.vcode.ide.core.formatting.ArrowParens;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.FormatterResult;
import com.cocode.vcode.ide.core.formatting.QuoteProps;
import com.cocode.vcode.ide.core.formatting.TrailingComma;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.lsp.EditorHost;
import com.cocode.vcode.ide.core.lsp.LspCallback;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.FoldingRange;
import com.cocode.vcode.ide.core.lsp.model.Hover;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.model.SearchResult;
import com.cocode.vcode.ide.core.quickfix.CodeEditorTarget;
import com.cocode.vcode.ide.core.snippet.SnippetSession;
import com.cocode.vcode.ide.core.snippet.TextMateSnippetParser;
import com.cocode.vcode.ide.core.snippet.ast.ParsedSnippet;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.views.editor.CodeInputConnection;
import com.cocode.vcode.ide.views.editor.EditorConfigurationCoordinator;
import com.cocode.vcode.ide.views.editor.EditorDocumentMutations;
import com.cocode.vcode.ide.views.editor.EditorEditCommands;
import com.cocode.vcode.ide.views.editor.EditorHighlightController;
import com.cocode.vcode.ide.views.editor.EditorHostAdapter;
import com.cocode.vcode.ide.views.editor.EditorInputController;
import com.cocode.vcode.ide.views.editor.EditorNavigationController;
import com.cocode.vcode.ide.views.editor.EditorPopupCoordinator;
import com.cocode.vcode.ide.views.editor.EditorRenderer;
import com.cocode.vcode.ide.views.editor.GutterDiffMarker;
import com.cocode.vcode.ide.views.editor.EditorSnippetCoordinator;
import com.cocode.vcode.ide.views.editor.EditorState;
import com.cocode.vcode.ide.views.editor.EditorTouchController;
import com.cocode.vcode.ide.views.editor.VisualLayoutEngine;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Thin Android {@link View} facade for VCode's code editor. Wires {@link EditorState}, layout,
 * rendering, touch, IME/input, snippets, popups, editing commands, document mutations, and
 * configuration coordinators behind a backward-compatible View API.
 */
public class CodeEditText extends View implements CodeEditorTarget, ModalKeyTarget, EditorHost, EditorHostAdapter.Callbacks {

    public static final int LARGE_FILE_LINE_THRESHOLD = EditorHighlightController.LARGE_FILE_LINE_THRESHOLD;
    private static final int CURSOR_IDLE_DELAY_MS = 800;

    private final EditorState state = new EditorState();
    private final EditorHostAdapter hostAdapter = new EditorHostAdapter(state, this);
    private final VisualLayoutEngine visualLayoutEngine = new VisualLayoutEngine(state, hostAdapter);
    private EditorRenderer renderer;
    private EditorTouchController touchController;
    private EditorPopupCoordinator popupCoordinator;
    private EditorHighlightController highlightController;
    private EditorSnippetCoordinator snippetCoordinator;
    private EditorNavigationController navigationController;
    private EditorEditCommands editCommands;
    private EditorDocumentMutations documentMutations;
    private EditorInputController inputController;
    private EditorConfigurationCoordinator configCoordinator;

    private final Content content = state.getContent();
    private final UndoStack undoStack = state.getUndoStack();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<OnContentChangeListener> contentChangeListeners = new CopyOnWriteArrayList<>();
    private final List<Runnable> cursorChangeListeners = new CopyOnWriteArrayList<>();
    private final TextDecorationManager textDecorationManager = state.getDecorations().textDecorationManager;

    private final AutoCompletePopup autoCompletePopup;
    private final DocumentationPopup documentationPopup;
    private final SignatureHintPopup signatureHintPopup;
    private final HoverDocPopup hoverDocPopup;
    private LspNavigationToolbar lspNavigationToolbar;
    private LspEditorBridge lspBridge;

    boolean autoCloseHtmlTags = true;
    int composingStart = -1;
    int composingEnd = -1;
    @VisibleForTesting int composingRestartInputCountForTest = 0;

    private float density = 1f;
    private float fontSizeSp = 14f;
    private float charWidth;
    private float spaceWidth;
    private int lineHeightPx;
    private int tabSize = 2;
    private int longestLineLength;
    private boolean longestLineDirty = false;
    private ContentPosition cursor = ContentPosition.ZERO;
    private ContentPosition selectionAnchor = null;
    private boolean cursorVisible = true;
    private volatile FileType fileType = FileType.TEXT;
    private File currentFile;
    private final Rect lastCaretRect = new Rect();
    private final Rect dirtyCaretRect = new Rect();
    private int lastKeyboardType = Configuration.KEYBOARD_UNDEFINED;
    private int lastHardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_UNDEFINED;

    private boolean isApplyingHighlight = false;
    private boolean isUndoRedoActive = false;
    private boolean isSettingText = false;
    private boolean isProgrammaticChange = false;
    private volatile boolean isReloadingExternalContent = false;

    private OnScrollChangeListener scrollChangeListener;
    private OnSelectionChangeListener selectionChangeListener;
    private OnCursorIdleListener cursorIdleListener;
    private final Runnable cursorIdleRunnable = () -> {
        if (cursorIdleListener != null) cursorIdleListener.onCursorIdle(getSelectionStart());
    };
    private final Runnable blinkRunnable = () -> {
        if (!shouldBlink()) {
            mainHandler.removeCallbacks(this.blinkRunnable);
            return;
        }
        cursorVisible = !cursorVisible;
        invalidateCaretRect();
        scheduleBlink();
    };

    public CodeEditText(Context context) { this(context, (AttributeSet) null); }

    public CodeEditText(Context context, @Nullable AttributeSet attrs) { this(context, attrs, 0); }

    public CodeEditText(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        autoCompletePopup = new AutoCompletePopup(context);
        documentationPopup = new DocumentationPopup(context);
        signatureHintPopup = new SignatureHintPopup(documentationPopup);
        hoverDocPopup = new HoverDocPopup(documentationPopup);
        init(context);
    }

    @VisibleForTesting
    protected CodeEditText(@NonNull Context context, boolean headless) {
        super(context);
        if (!headless) throw new IllegalArgumentException("Use CodeEditText(Context) for full view inflation");
        autoCompletePopup = null;
        documentationPopup = null;
        signatureHintPopup = null;
        hoverDocPopup = null;
        renderer = new EditorRenderer(context, state, visualLayoutEngine, true);
        lineHeightPx = renderer.getLineHeightPx();
        charWidth = renderer.getCharWidth();
        spaceWidth = renderer.getSpaceWidth();
        initControllers(context);
        applyTabSize(new AppSettings().tabSize);
        configCoordinator.ensureExternalSyncSubscribed(this);
        hostAdapter.attachContentChangeListener(content);
    }

    private void initControllers(@NonNull Context context) {
        touchController = new EditorTouchController(context, state, visualLayoutEngine, hostAdapter);
        popupCoordinator = new EditorPopupCoordinator(
                autoCompletePopup, documentationPopup, signatureHintPopup, hoverDocPopup,
                visualLayoutEngine, hostAdapter);
        highlightController = new EditorHighlightController(state, visualLayoutEngine, renderer, hostAdapter);
        snippetCoordinator = new EditorSnippetCoordinator(state, hostAdapter);
        navigationController = new EditorNavigationController(state, visualLayoutEngine, hostAdapter);
        editCommands = new EditorEditCommands(state, hostAdapter);
        documentMutations = new EditorDocumentMutations(state, visualLayoutEngine, hostAdapter);
        inputController = new EditorInputController(state, hostAdapter);
        configCoordinator = new EditorConfigurationCoordinator(
                state, visualLayoutEngine, renderer, highlightController, inputController, hostAdapter);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void init(@NonNull Context context) {
        setBackgroundColor(ContextCompat.getColor(context, R.color.vcode_bg_surface));
        renderer = new EditorRenderer(context, state, visualLayoutEngine, false);
        density = renderer.getDensity();
        charWidth = renderer.getCharWidth();
        spaceWidth = renderer.getSpaceWidth();
        lineHeightPx = renderer.getLineHeightPx();
        initControllers(context);
        touchController.updateHandleMetrics(density);
        applyTabSize(new AppSettings().tabSize);
        configCoordinator.ensureExternalSyncSubscribed(this);
        textDecorationManager.addListener(this::postInvalidate);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setLongClickable(true);
        setVerticalScrollBarEnabled(true);
        setHorizontalScrollBarEnabled(true);
        setOverScrollMode(View.OVER_SCROLL_NEVER);
        hostAdapter.attachContentChangeListener(content);
        autoCompletePopup.setOnItemSelectedListener(this::insertCompletion);
        Configuration cfg = context.getResources().getConfiguration();
        if (cfg != null) {
            lastKeyboardType = cfg.keyboard;
            lastHardKeyboardHidden = cfg.hardKeyboardHidden;
        }
    }

    private void syncCursorToState() {
        state.setCursor(cursor);
        state.setSelectionAnchor(selectionAnchor);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int rows = visualLayoutEngine.getTotalVisualRows();
        int contentHeight = rows * lineHeightPx + getPaddingTop() + getPaddingBottom();
        if (state.getConfig().wordWrap) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec),
                    Math.max(resolveSize(contentHeight, heightMeasureSpec), MeasureSpec.getSize(heightMeasureSpec)));
            return;
        }
        int contentWidth = (int) (getLongestLineLength() * charWidth)
                + getPaddingLeft() + getPaddingRight() + (int) (64f * density);
        setMeasuredDimension(
                Math.max(resolveSize(contentWidth, widthMeasureSpec), MeasureSpec.getSize(widthMeasureSpec)),
                Math.max(resolveSize(contentHeight, heightMeasureSpec), MeasureSpec.getSize(heightMeasureSpec)));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        repositionVisiblePopups();
        if (changed) {
            hostAdapter.emitCursorAnchorInfoIfMonitored();
        }
    }

    @Override protected void onDraw(@NonNull Canvas canvas) {
        if (content.lineCount() == 0) return;
        if (visualLayoutEngine.needsWrapArrayRebuild()) visualLayoutEngine.invalidateAndRebuildVisualLayout();
        syncCursorToState();
        state.setCursorVisible(cursorVisible);
        renderer.draw(canvas, getScrollX(), getScrollY(), getWidth(), getHeight(),
                getPaddingLeft(), getPaddingTop(), isFocused(), touchController.getHandleRadiusPx());
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        syncCursorToState();
        state.setLongestLineLength(longestLineLength);
        state.setLongestLineDirty(longestLineDirty);
        return touchController.onTouchEvent(event);
    }

    @Override public void computeScroll() { touchController.computeScroll(); }

    @Override public void scrollTo(int x, int y) {
        int totalContentH = visualLayoutEngine.getTotalVisualRows() * lineHeightPx + getPaddingTop() + getPaddingBottom();
        int maxScrollY = Math.max(0, totalContentH - getHeight());
        if (state.getConfig().wordWrap) {
            super.scrollTo(0, Math.max(0, Math.min(y, maxScrollY)));
            return;
        }
        int totalContentW = (int) (getLongestLineLength() * charWidth) + getPaddingLeft() + getPaddingRight();
        int maxScrollX = Math.max(0, totalContentW - getWidth());
        super.scrollTo(Math.max(0, Math.min(x, maxScrollX)), Math.max(0, Math.min(y, maxScrollY)));
    }

    @Override protected int computeVerticalScrollRange() {
        return visualLayoutEngine.getTotalVisualRows() * lineHeightPx + getPaddingTop() + getPaddingBottom();
    }

    @Override protected void onScrollChanged(int h, int v, int oldH, int oldV) {
        super.onScrollChanged(h, v, oldH, oldV);
        popupCoordinator.dismissHoverOnScroll();
        if (scrollChangeListener != null) scrollChangeListener.onScrollChanged(h, v);
        highlightController.scheduleHighlight();
        hostAdapter.emitCursorAnchorInfoIfMonitored();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (shouldShowCaret()) {
            cursorVisible = true;
            scheduleBlink();
        } else {
            cursorVisible = false;
        }
    }

    @Override protected void onFocusChanged(boolean focused, int direction, Rect prevRect) {
        super.onFocusChanged(focused, direction, prevRect);
        if (focused) {
            cursorVisible = shouldShowCaret();
            scheduleBlink();
            invalidate();
        } else {
            if (inputController != null) inputController.clearPendingDeadAccent();
            if (touchController != null) touchController.cancelActiveInteractions();
            flushActiveComposingToUndo(false);
            mainHandler.removeCallbacks(blinkRunnable);
            cursorVisible = false;
            popupCoordinator.dismissOnFocusLost();
            invalidate();
        }
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus && shouldShowCaret()) {
            cursorVisible = true;
            scheduleBlink();
            invalidateCaretRect();
        } else {
            mainHandler.removeCallbacks(blinkRunnable);
            cursorVisible = false;
            invalidateCaretRect();
        }
    }

    @Override protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == View.VISIBLE && shouldShowCaret()) {
            cursorVisible = true;
            scheduleBlink();
            invalidateCaretRect();
        } else {
            mainHandler.removeCallbacks(blinkRunnable);
            cursorVisible = false;
        }
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == View.VISIBLE && shouldShowCaret()) {
            cursorVisible = true;
            scheduleBlink();
            invalidateCaretRect();
        } else {
            mainHandler.removeCallbacks(blinkRunnable);
            cursorVisible = false;
        }
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (renderer != null) renderer.updateCornerRadius(3f * density);
        if (newConfig != null) {
            boolean hardwareKbChanged = newConfig.keyboard != lastKeyboardType
                    || newConfig.hardKeyboardHidden != lastHardKeyboardHidden;
            lastKeyboardType = newConfig.keyboard;
            lastHardKeyboardHidden = newConfig.hardKeyboardHidden;
            if (hardwareKbChanged) {
                flushActiveComposingToUndo(false);
                if (isFocused()) {
                    post(this::ensureCursorVisible);
                }
            }
        }
    }
    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        visualLayoutEngine.rebuildVisualLayout();
        if (oldh > 0 && h < oldh && isFocused()) {
            post(this::ensureCursorVisible);
        }
        if (h != oldh && h > 0) {
            highlightController.scheduleHighlight();
        }
        if ((state.getConfig().wordWrap && w != oldw) || h != oldh) repositionVisiblePopups();
    }
    @Override public boolean onCheckIsTextEditor() { return !state.getConfig().readOnly; }
    @Override public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        if (state.getConfig().readOnly) {
            return null;
        }
        inputController.forceUnwindImeBatchEdit();
        flushActiveComposingToUndo(false);
        outAttrs.inputType = android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN;
        outAttrs.initialCapsMode = 0;
        outAttrs.initialSelStart = getSelectionStart();
        outAttrs.initialSelEnd = getSelectionEnd();
        return new CodeInputConnection(this, inputController);
    }
    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (touchController != null) touchController.hideInsertionHandle();
        syncCursorToState();
        return inputController.onKeyDown(keyCode, event);
    }
    @Override public boolean onKeyMultiple(int keyCode, int repeatCount, KeyEvent event) {
        if (!state.getConfig().readOnly && keyCode == KeyEvent.KEYCODE_UNKNOWN && event != null) {
            String chars = event.getCharacters();
            if (chars != null && !chars.isEmpty()) {
                if (touchController != null) touchController.hideInsertionHandle();
                hostAdapter.insertTypedText(chars);
                return true;
            }
        }
        return super.onKeyMultiple(keyCode, repeatCount, event);
    }
    @Override public boolean onKeyPreIme(int keyCode, KeyEvent event) { return inputController.onKeyPreIme(keyCode, event); }
    @Override public void invalidate() { if (inputController == null || !inputController.deferInvalidateIfInBatch()) super.invalidate(); }
    @Override protected void onDetachedFromWindow() {
        if (touchController != null) touchController.cancelActiveInteractions();
        inputController.forceUnwindImeBatchEdit();
        flushActiveComposingToUndo(false);
        super.onDetachedFromWindow();
        inputController.cancelScheduledRunnables();
        mainHandler.removeCallbacksAndMessages(null);
        if (autoCompletePopup != null) autoCompletePopup.dismissImmediate();
        if (documentationPopup != null) documentationPopup.dismissImmediate();
        if (lspNavigationToolbar != null) lspNavigationToolbar.hideImmediate();
    }
    private int getLongestLineLength() {
        if (longestLineDirty) { longestLineLength = content.longestLineLength(); longestLineDirty = false; }
        return longestLineLength;
    }
    private void repositionVisiblePopups() { syncCursorToState(); popupCoordinator.repositionVisiblePopups(); }

    // Callbacks & internal bridge helpers
    @NonNull @Override public View asView() { return this; }
    @Nullable @Override public Context getViewContext() { return getContext(); }
    @Override public int getViewWidth() { return getWidth(); }
    @Override public int getViewHeight() { return getHeight(); }
    @Override public int getPaddingLeftPx() { return getPaddingLeft(); }
    @Override public int getPaddingTopPx() { return getPaddingTop(); }
    @Override public int getPaddingRightPx() { return getPaddingRight(); }
    @Override public int getPaddingBottomPx() { return getPaddingBottom(); }
    @Override public int getScrollXPx() { return getScrollX(); }
    @Override public int getScrollYPx() { return getScrollY(); }
    @Override public void postToUi(@NonNull Runnable action) { mainHandler.post(action); }
    @Override public void postDelayedToUi(@NonNull Runnable action, long delayMs) { mainHandler.postDelayed(action, delayMs); }
    @Override public void removeUiCallbacks(@NonNull Runnable action) { mainHandler.removeCallbacks(action); }
    @Override public void requestViewLayout() { requestLayout(); }
    @Override public void invalidateView() { invalidate(); }
    @Override public void superInvalidateView() { super.invalidate(); }
    @Override public void postInvalidateView() { postInvalidate(); }
    @Override public void scrollByDelta(int dx, int dy) { scrollBy(dx, dy); }
    @Override public void scrollViewTo(int x, int y) { scrollTo(x, y); }
    @Override public boolean isViewFocused() { return isFocused(); }
    @Override public void requestViewFocus() { requestFocus(); }
    @Override public boolean superOnKeyDown(int keyCode, @NonNull KeyEvent event) { return super.onKeyDown(keyCode, event); }
    @Override public boolean superOnKeyPreIme(int keyCode, @NonNull KeyEvent event) { return super.onKeyPreIme(keyCode, event); }
    @Override public void showKeyboard() {
        if (state.getConfig().readOnly) return;
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT);
    }
    @Override public void setCursor(@NonNull ContentPosition c) { cursor = c; state.setCursor(c); }
    @Override public void setSelectionAnchor(@Nullable ContentPosition a) { selectionAnchor = a; state.setSelectionAnchor(a); }
    @Override public void setCursorVisible(boolean visible) {
        boolean effective = visible && !state.getConfig().readOnly;
        if (cursorVisible != effective) {
            cursorVisible = effective;
            invalidateCaretRect();
        }
    }
    @Override public void scheduleBlink() {
        mainHandler.removeCallbacks(blinkRunnable);
        if (!shouldShowCaret()) {
            cursorVisible = false;
            return;
        }
        if (!areBlinkAnimationsEnabled()) {
            cursorVisible = true;
            return;
        }
        mainHandler.postDelayed(blinkRunnable, 500);
    }

    /**
     * Pauses cursor blinking and commits any active composition without restarting the IME.
     */
    public void pauseCursorSession() {
        if (touchController != null) touchController.cancelActiveInteractions();
        mainHandler.removeCallbacks(blinkRunnable);
        flushActiveComposingToUndo(false);
        cursorVisible = false;
        invalidateCaretRect();
    }

    /**
     * Resumes cursor blinking if the editor is currently attached, visible, focused, and editable.
     */
    public void resumeCursorSession() {
        if (shouldShowCaret()) {
            cursorVisible = true;
            scheduleBlink();
            invalidateCaretRect();
        } else {
            cursorVisible = false;
        }
    }

    public boolean isReadOnly() {
        return state.getConfig().readOnly;
    }

    /**
     * Enables or disables Read-Only mode while keeping the editor focusable for arrow navigation,
     * selection, and copy.
     */
    public void setReadOnly(boolean readOnly) {
        if (state.getConfig().readOnly == readOnly) {
            return;
        }
        state.getConfig().readOnly = readOnly;
        setFocusable(true);
        setFocusableInTouchMode(true);
        if (readOnly) {
            if (inputController != null) inputController.clearPendingDeadAccent();
            if (touchController != null) touchController.cancelActiveInteractions();
            flushActiveComposingToUndo(false);
            mainHandler.removeCallbacks(blinkRunnable);
            cursorVisible = false;
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(getWindowToken(), 0);
                imm.restartInput(this);
            }
        } else {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.restartInput(this);
            }
            if (shouldShowCaret()) {
                cursorVisible = true;
                scheduleBlink();
            }
        }
        invalidate();
    }

    private boolean areBlinkAnimationsEnabled() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return ValueAnimator.areAnimatorsEnabled();
        }
        try {
            float scale = Settings.Global.getFloat(
                    getContext().getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            return scale != 0f;
        } catch (Exception ignored) {
            return true;
        }
    }

    private boolean shouldShowCaret() {
        return isAttachedToWindow()
                && isFocused()
                && hasWindowFocus()
                && isShown()
                && selectionAnchor == null
                && !state.getConfig().readOnly;
    }

    private boolean shouldBlink() {
        return shouldShowCaret() && areBlinkAnimationsEnabled();
    }

    private void computeCaretBounds(@NonNull Rect outRect) {
        if (content.lineCount() == 0 || cursor == null) {
            outRect.setEmpty();
            return;
        }
        int pad = Math.max(2, Math.round(2f * density));
        float cx = getPaddingLeft() + visualLayoutEngine.getCursorX(cursor.line, cursor.column);
        int vRow = visualLayoutEngine.absoluteVisualRow(cursor.line, cursor.column);
        int cyTop = getPaddingTop() + vRow * lineHeightPx;
        int cyBottom = cyTop + lineHeightPx;
        int left = Math.round(cx) - pad;
        int right = Math.round(cx) + pad;
        outRect.set(left, cyTop - pad, right, cyBottom + pad);
    }

    private void invalidateCaretRect() {
        computeCaretBounds(dirtyCaretRect);
        if (!lastCaretRect.isEmpty()) {
            if (dirtyCaretRect.isEmpty()) {
                dirtyCaretRect.set(lastCaretRect);
            } else {
                dirtyCaretRect.union(lastCaretRect);
            }
        }
        computeCaretBounds(lastCaretRect);
        if (!dirtyCaretRect.isEmpty()) {
            super.invalidate(dirtyCaretRect);
        }
    }
    @Override public void setLongestLineLength(int longest) { longestLineLength = longest; }
    @Override public void updateLongestLine(int line) { int len = content.lineLength(line); if (len > longestLineLength) longestLineLength = len; }
    @Override public void setLongestLineDirty(boolean dirty) { longestLineDirty = dirty; }
    @Override public void setSettingTextFlag(boolean setting) { isSettingText = setting; state.setSettingText(setting); }
    @Override public void setProgrammaticChangeFlag(boolean programmatic) { isProgrammaticChange = programmatic; }
    @Override public void setReloadingExternalContentFlag(boolean reloading) { isReloadingExternalContent = reloading; }
    @Override public void setUndoRedoActive(boolean active) { isUndoRedoActive = active; }
    @Override public void setApplyingHighlight(boolean applying) { isApplyingHighlight = applying; }
    @Override public boolean isUndoOrApplyingOrSettingText() { return isApplyingHighlight || isUndoRedoActive || isSettingText; }
    @Override public void syncLegacyComposingFields(int start, int end, int restartCount) { composingStart = start; composingEnd = end; composingRestartInputCountForTest = restartCount; }
    @Override public int getComposingStart() { return composingStart; }
    @Override public int getComposingEnd() { return composingEnd; }
    @NonNull @Override public UndoStack.EditorSnapshot snapshotAt(@NonNull ContentPosition cur, @Nullable ContentPosition sel) {
        return new UndoStack.EditorSnapshot(cur, sel, getScrollX(), getScrollY());
    }
    @Override public void dispatchContentChanged() {
        if (isApplyingHighlight || isUndoRedoActive || isSettingText || isProgrammaticChange) return;
        if (touchController != null) touchController.hideInsertionHandle();
        if (inputController != null && inputController.deferContentChangedIfInBatch()) return;
        for (OnContentChangeListener listener : contentChangeListeners) listener.onContentChanged();
    }
    @Override public void notifySelectionChanged() {
        syncCursorToState();
        for (Runnable listener : cursorChangeListeners) listener.run();
        if (lspNavigationToolbar != null && lspNavigationToolbar.isVisible()) lspNavigationToolbar.hide();
        hostAdapter.handleSelectionChanged(
                this, cursorIdleRunnable, CURSOR_IDLE_DELAY_MS, null,
                selectionAnchor != null, getSelectionStart(), getSelectionEnd(),
                composingStart, composingEnd);
    }
    @Override public void onSelectionChangedExplicit(boolean hasSel) { if (selectionChangeListener != null) selectionChangeListener.onSelectionChanged(hasSel); }
    @Override public void onEmptyLongPressUi() { if (selectionChangeListener != null) selectionChangeListener.onEmptyLongPress(); }
    @Override public void showChoiceCompletions(@NonNull List<CompletionItem> choices, int startOffset) { popupCoordinator.showAutoComplete(choices, startOffset); }
    @Override public void applySettingsFlags(@NonNull AppSettings s) { autoCloseHtmlTags = s.autoCloseHtmlTags; }
    @Override public void applyTabSize(int size) {
        if (size <= 0) size = 2;
        if (tabSize == size && state.getConfig().tabSize == size) return;
        tabSize = size;
        state.applyTabSize(size);
        if (inputController != null) inputController.syncIndentEngine();
    }
    @Override public void syncMetrics(float sizeSp, float cw, float sw, int lhp) { fontSizeSp = sizeSp; charWidth = cw; spaceWidth = sw; lineHeightPx = lhp; }
    @NonNull @Override public String getSnippetChoiceLabel() { return getContext().getString(R.string.vcode_snippet_choice); }
    @Nullable @Override public EditorRenderer getRenderer() { return renderer; }

    public void setConflictRanges(@Nullable List<GutterDiffMarker.ConflictHighlightRange> ranges) {
        if (renderer != null) {
            renderer.setConflictRanges(ranges);
            invalidate();
        }
    }
    @Nullable @Override public EditorPopupCoordinator getPopupCoordinator() { return popupCoordinator; }
    @Nullable @Override public EditorHighlightController getHighlightController() { return highlightController; }
    @Nullable @Override public EditorSnippetCoordinator getSnippetCoordinator() { return snippetCoordinator; }
    @Nullable @Override public EditorInputController getInputController() { return inputController; }
    @Nullable @Override public EditorConfigurationCoordinator getConfigCoordinator() { return configCoordinator; }
    @Nullable @Override public VisualLayoutEngine getVisualLayoutEngine() { return visualLayoutEngine; }

    // Public & package-private Editor API
    public EditorState getEditorState() { return state; }
    public TextDecorationManager getTextDecorationManager() { return textDecorationManager; }
    public Content getContent() { return content; }
    public UndoStack getUndoStack() { return undoStack; }
    @Override public CharSequence getText() { return content; }
    @Override public void setText(CharSequence text) { setText(text, null); }
    public void setText(CharSequence text, Object bufferType) { documentMutations.setText(text); }
    public int length() { return content.totalLength(); }
    public String getTextAsString() { return content.getText(); }
    public String getLineText(int line) { return (line >= 0 && line < content.lineCount()) ? content.getLineCopy(line) : ""; }
    public int getLogicalLineCount() { return content.lineCount(); }
    public int getLineCount() { return content.lineCount(); }
    @Override public int getCursorLine() { return cursor.line; }
    @Override public int getCursorColumn() { return cursor.column; }
    public int getCurrentLine() { return cursor != null ? cursor.line + 1 : 1; }
    public int getCurrentColumn() { return cursor != null ? cursor.column + 1 : 1; }
    @Override public int getSelectionStart() { return selectionAnchor == null ? content.flatOffset(cursor) : content.flatOffset(ContentPosition.min(cursor, selectionAnchor)); }
    @Override public int getSelectionEnd() { return selectionAnchor == null ? content.flatOffset(cursor) : content.flatOffset(ContentPosition.max(cursor, selectionAnchor)); }
    @Override public boolean hasSelection() { return selectionAnchor != null && getSelectionStart() != getSelectionEnd(); }
    public boolean isAllSelected() { return hasSelection() && getSelectionStart() == 0 && getSelectionEnd() >= length(); }
    @Override public String getSelectedText() { return hasSelection() ? content.getSubstring(getSelectionStart(), getSelectionEnd()) : ""; }
    @Override public String getTriggerCharacters() { return AutoCompleteEngine.getTriggerCharacters(fileType); }
    @Override public File getCurrentFile() { return currentFile != null ? currentFile : (lspBridge != null ? lspBridge.getCurrentFile() : null); }
    @Override public void setCurrentFile(File file) {
        currentFile = file;
        state.setCurrentFile(file);
        if (file != null) {
            highlightController.onCurrentFileChanged(file);
            configCoordinator.ensureExternalSyncSubscribed(this);
        }
    }
    @Override public FileType getFileType() { return fileType; }
    public void setFileType(FileType ft) { fileType = ft; highlightController.setFileType(getContext(), ft); }
    @VisibleForTesting protected void setFileTypeForTest(@Nullable FileType ft) { fileType = ft != null ? ft : FileType.TEXT; state.setFileType(fileType); }
    void setSyntaxHighlighterForTest(@Nullable SyntaxHighlighter h) { highlightController.applySyntaxHighlighter(h); }
    @Nullable public SyntaxHighlighter getSyntaxHighlighter() { return highlightController.getSyntaxHighlighter(); }
    @Override public void setLspBridge(LspEditorBridge bridge) { lspBridge = bridge; }
    public LspEditorBridge getLspBridge() { return lspBridge; }
    public void setLspNavigationToolbar(LspNavigationToolbar toolbar) { lspNavigationToolbar = toolbar; popupCoordinator.setLspNavigationToolbar(toolbar); }
    public void setCodeEditorLayout(@Nullable CodeEditorLayout layout) { configCoordinator.setCodeEditorLayout(layout); }
    public void setLineNumberView(LineNumberView lnv) { configCoordinator.setLineNumberView(lnv); }
    public void reconfigureFromSettings(@Nullable AppSettings settings) {
        configCoordinator.reconfigureFromSettings(settings, fontSizeSp, charWidth, tabSize, state.getConfig().wordWrap);
        postOnAnimation(this::repositionVisiblePopups);
    }
    public void setTextSize(float sizeSp) { configCoordinator.setTextSize(sizeSp); postOnAnimation(this::repositionVisiblePopups); }
    public int getTabSize() { return tabSize; }
    public void setTabSize(int size) {
        int prev = tabSize;
        applyTabSize(size);
        if (prev != tabSize && state.getConfig().wordWrap) {
            visualLayoutEngine.invalidateAndRebuildVisualLayout();
            requestLayout();
            invalidate();
            repositionVisiblePopups();
        }
    }
    public boolean isInsertSpaces() { return state.getConfig().insertSpaces; }
    public void setInsertSpaces(boolean v) { state.getConfig().insertSpaces = v; }
    @NonNull public String getIndentUnit() { return state.getIndentUnit(); }
    public void setWordWrap(boolean wrap) { if (state.getConfig().wordWrap != wrap) configCoordinator.setWordWrap(wrap); }
    public boolean isWordWrapEnabled() { return state.getConfig().wordWrap; }
    public boolean isShowSquigglyLines() { return state.getConfig().showSquigglyLines; }
    public void setShowSquigglyLines(boolean v) { configCoordinator.setShowSquigglyLines(v); }
    public boolean isDeleteMatchingPairs() { return state.getConfig().deleteMatchingPairs; }
    public void setDeleteMatchingPairs(boolean v) { state.getConfig().deleteMatchingPairs = v; }
    public boolean isForceLargeFileHighlighting() { return state.getConfig().forceLargeFileHighlighting; }
    public void setForceLargeFileHighlighting(boolean v) { highlightController.setForceLargeFileHighlighting(v); }
    public boolean isRainbowBrackets() { return state.getConfig().rainbowBrackets; }
    public void setRainbowBrackets(boolean v) { highlightController.setRainbowBrackets(v); }
    public boolean isBracketHighlighting() { return state.getConfig().bracketHighlighting; }
    public void setBracketHighlighting(boolean v) { configCoordinator.setBracketHighlighting(v); }
    public void setAutoCloseBrackets(boolean v) { state.getConfig().autoCloseBrackets = v; }
    public void setAutoCloseHtmlTags(boolean v) { autoCloseHtmlTags = v; state.getConfig().autoCloseHtmlTags = v; }
    public void setAutoCloseQuotes(boolean v) { state.getConfig().autoCloseQuotes = v; }
    public void setAutoIndent(boolean v) { state.getConfig().autoIndent = v; }
    public float getCharWidth() { return charWidth; }
    public float getSpaceWidth() { return spaceWidth; }
    public float getTextSizePx() { return renderer != null ? renderer.getTextPaint().getTextSize() : 0f; }
    public float getFontSizeSp() { return fontSizeSp; }
    public int getEditorLineHeight() { return lineHeightPx; }
    public int getLineHeightPx() { return lineHeightPx; }
    public int getEditorPaddingTop() { return getPaddingTop(); }
    public Typeface getTypeface() { return renderer.getTextPaint().getTypeface(); }
    public int getCurrentTextColor() { return renderer.getTextPaint().getColor(); }
    Paint getCursorPaint() { return renderer.getCursorPaint(); }
    float getDensity() { return density; }
    public void zoomIn() { if (fontSizeSp < 36f) setTextSize(Math.min(36f, fontSizeSp + 2f)); }
    public void zoomOut() { if (fontSizeSp > 8f) setTextSize(Math.max(8f, fontSizeSp - 2f)); }
    public void zoomReset() { setTextSize(14f); }

    @Override public void setFoldingRanges(List<FoldingRange> ranges) { configCoordinator.setFoldingRanges(ranges); }
    public List<FoldingRange> getFoldingRanges() { return Collections.unmodifiableList(state.getDecorations().foldingRanges); }
    public boolean isLineCollapsed(int line) { return state.getDecorations().collapsedStartLines.contains(line); }
    public boolean isLineInsideCollapsedBlock(int line) { return state.isLineInsideCollapsedBlock(line); }
    public void toggleFold(int startLine) { configCoordinator.toggleFold(startLine); }
    public boolean toggleFoldAtCursor() { return configCoordinator.toggleFoldAtCursor(); }
    public boolean foldInnermostAtCursor() { return configCoordinator.foldInnermostAtCursor(); }
    public boolean unfoldInnermostAtCursor() { return configCoordinator.unfoldInnermostAtCursor(); }
    public boolean foldAll() { return configCoordinator.foldAll(); }
    public boolean unfoldAll() { return configCoordinator.unfoldAll(); }
    public boolean foldLevel(int maxDepth) { return configCoordinator.foldLevel(maxDepth); }
    public boolean foldAllComments() { return configCoordinator.foldAllComments(); }
    public boolean foldAllImports() { return configCoordinator.foldAllImports(); }
    @NonNull public Set<Integer> getCollapsedStartLinesSnapshot() {
        return configCoordinator.getCollapsedStartLinesSnapshot();
    }
    public void restoreCollapsedStartLines(@Nullable Set<Integer> startLines) {
        configCoordinator.restoreCollapsedStartLines(startLines);
    }
    public boolean unfoldRangesContaining(int line) { return configCoordinator.unfoldRangesContaining(line); }
    public boolean unfoldRangesIntersecting(int startLine, int endLine) {
        return configCoordinator.unfoldRangesIntersecting(startLine, endLine);
    }

    @Override public void applyDiagnostics(List<Problem> problems) { configCoordinator.applyDiagnostics(problems); }
    public void addDiagnosticsChangeListener(Runnable l) { configCoordinator.addDiagnosticsChangeListener(l); }
    public void removeDiagnosticsChangeListener(Runnable l) { configCoordinator.removeDiagnosticsChangeListener(l); }
    public void setOnProblemRemovedListener(OnProblemRemovedListener l) {
        configCoordinator.setOnProblemRemovedListener(l == null ? null : l::onProblemRemoved);
    }
    public void removeProblem(Problem problem) { configCoordinator.removeProblem(problem); }
    public List<Problem> getProblemsAtCursor() { return configCoordinator.getProblemsAtCursor(); }
    public List<Problem> getProblems() { return new ArrayList<>(state.getDecorations().currentProblems); }
    public void setSearchDecorations(List<SearchResult> results, int activeIndex) {
        state.getDecorations().searchDecorations = results != null ? results : new ArrayList<>();
        state.getDecorations().searchActiveIndex = activeIndex;
        invalidate();
    }
    public void clearSearchDecorations() { state.getDecorations().searchDecorations.clear(); state.getDecorations().searchActiveIndex = -1; invalidate(); }

    public int getFirstVisibleLine() { return visualRowToLogicalLine(getScrollY() / lineHeightPx); }
    public int[] getCursorScreenCoords(int flatOffset) { return visualLayoutEngine.getCursorScreenCoords(flatOffset); }
    public int visualRowOf(int logicalLine) { return visualLayoutEngine.visualRowOf(logicalLine); }
    public int visualRowToLogicalLine(int visualRow) { return visualLayoutEngine.visualRowToLogicalLine(visualRow); }
    public int getVisualRowStart(int logicalLine) { return visualLayoutEngine.visualRowOf(logicalLine); }
    @Override public void ensureCursorVisible() { if (cursor != null) visualLayoutEngine.ensureCursorVisible(cursor.line, cursor.column); }
    public void scrollToOffset(int flatOffset) { navigationController.scrollToOffset(flatOffset); }
    public void goToPosition(int line, int col) { syncCursorToState(); navigationController.goToPosition(line, col); }
    public void goToLine(int line) { goToPosition(line, 1); }
    @Override public void setCursorPosition(int line, int col, boolean select) { syncCursorToState(); navigationController.setCursorPosition(line, col, select); }
    @Override public void moveCursorHorizontal(boolean r, boolean s) { syncCursorToState(); navigationController.moveCursorHorizontal(r, s); }
    @Override public void moveCursorVertical(boolean u, boolean s) { syncCursorToState(); navigationController.moveCursorVertical(u, s); }
    @Override public ContentPosition findWordBoundary(ContentPosition from, boolean f) { return navigationController.findWordBoundary(from, f); }
    @Override public void moveCursorWord(boolean f, boolean s) { syncCursorToState(); navigationController.moveCursorWord(f, s); }
    @Override public void moveCursorLineBoundary(boolean st, boolean s) { syncCursorToState(); navigationController.moveCursorLineBoundary(st, s); }
    @Override public void moveCursorDocumentBoundary(boolean st, boolean s) { syncCursorToState(); navigationController.moveCursorDocumentBoundary(st, s); }
    @Override public void moveCursorPage(boolean u, boolean s) { syncCursorToState(); navigationController.moveCursorPage(u, s); }
    @Override public void setSelection(int index) { syncCursorToState(); navigationController.setSelection(index); }
    @Override public void setSelection(int start, int end) { syncCursorToState(); navigationController.setSelection(start, end); }
    @Override public void selectAll() { syncCursorToState(); navigationController.selectAll(); }
    @Override public void collapseSelection() { syncCursorToState(); navigationController.collapseSelection(); }
    @VisibleForTesting ContentPosition touchToPosition(float x, float y) { return visualLayoutEngine.touchToPosition(x, y); }
    boolean selectWordAt(ContentPosition pos) { syncCursorToState(); return touchController.selectWordAt(pos); }

    @Override public boolean executeEditorCommand(@NonNull KeyCommand cmd) { syncCursorToState(); return editCommands.executeEditorCommand(cmd); }
    public void executeCopy() { syncCursorToState(); editCommands.executeCopy(); }
    public void executeCut() { syncCursorToState(); editCommands.executeCut(); }
    public void duplicateLine() { syncCursorToState(); editCommands.duplicateLine(); }
    public void deleteLine() { syncCursorToState(); editCommands.deleteLine(); }
    public void moveLine(boolean up) { syncCursorToState(); editCommands.moveLine(up); }
    public void copyLine(boolean up) { syncCursorToState(); editCommands.copyLine(up); }
    public void insertLineBelow() { syncCursorToState(); editCommands.insertLineBelow(); }
    public void insertLineAbove() { syncCursorToState(); editCommands.insertLineAbove(); }
    @Override public void indent() { syncCursorToState(); editCommands.indent(); }
    @Override public void outdent() { syncCursorToState(); editCommands.outdent(); }
    public void toggleComment() { syncCursorToState(); editCommands.toggleComment(); }
    public void cutSelection() { syncCursorToState(); editCommands.cutSelection(); }
    public void copySelection() { syncCursorToState(); editCommands.copySelection(); }
    public void paste() { syncCursorToState(); editCommands.paste(); }
    public void insertText(String text) { syncCursorToState(); editCommands.insertText(text); }
    public void wrapSelection(String open, String close) { syncCursorToState(); editCommands.wrapSelection(open, close); }
    @Override public void undo() { syncCursorToState(); editCommands.undo(); }
    @Override public void redo() { syncCursorToState(); editCommands.redo(); }
    public boolean canUndo() { return undoStack.canUndo(); }
    public boolean canRedo() { return undoStack.canRedo(); }
    @Override public void beginAtomicGroup() { undoStack.beginAtomicGroup(); }
    @Override public void endAtomicGroup() { undoStack.endAtomicGroup(); }
    public void deleteWord(boolean forward) { syncCursorToState(); inputController.deleteWord(forward); }
    void performBackspace() { syncCursorToState(); inputController.performBackspace(); }
    void performForwardDelete() { syncCursorToState(); inputController.performForwardDelete(); }
    void performInsertText() { syncCursorToState(); inputController.performNewlineInsert(); }
    void executeDeletion(Runnable action) { syncCursorToState(); inputController.executeDeletion(action); }

    public void replaceRange(int sl, int sc, int el, int ec, String rep) { syncCursorToState(); documentMutations.replaceRange(sl, sc, el, ec, rep); }
    public void replaceRange(int start, int end, String rep) { syncCursorToState(); documentMutations.replaceRange(start, end, rep); }
    public void formatText(String text) { syncCursorToState(); documentMutations.formatText(text); }

    public void formatSelection() {
        if (!hasSelection()) return;
        syncCursorToState();
        int startOff = Math.min(getSelectionStart(), getSelectionEnd());
        int endOff = Math.max(getSelectionStart(), getSelectionEnd());
        ContentPosition startPos = state.getContent().positionAt(startOff);
        ContentPosition endPos = state.getContent().positionAt(endOff);
        LspRange range = new LspRange(
                new LspPosition(startPos.line, startPos.column),
                new LspPosition(endPos.line, endPos.column));
        if (lspBridge != null && lspBridge.isLspActive()) {
            lspBridge.requestRangeFormatting(range, new LspCallback<List<TextEdit>>() {
                @Override
                public void onResult(List<TextEdit> edits) {
                    if (edits != null && !edits.isEmpty()) {
                        applyTextEdits(edits);
                    }
                }

                @Override
                public void onError(String error) {
                    // Range formatting fallback handled below if needed
                }
            });
            return;
        }
        FileType ft = getFileType();
        String langId = ft != null ? ft.getLspLanguageId() : "plaintext";
        Content.ContentSnapshot snap = state.getContent().snapshot();
        int tabSize = getTabSize();
        IdeScheduler.getInstance().runOnCompute(() -> {
            BaseFormatter fmt = LanguageHub.getInstance().getFormatter(langId);
            if (fmt == null) return;
            String text = snap.toString();
            FormatterOptions opts = new FormatterOptions(
                    80, FormatterOptions.clampTabWidth(tabSize), false,
                    true, false, QuoteProps.AS_NEEDED,
                    false, TrailingComma.ALL,
                    true, false, ArrowParens.ALWAYS,
                    startOff, endOff);
            FormatterResult res = fmt.format(text, opts, startOff, null);
            if (res.getChanged()) {
                IdeScheduler.getInstance().runOnUi(() -> formatText(res.getFormattedText()));
            }
        });
    }
    public void updateRefactoredContent(String text) { syncCursorToState(); documentMutations.updateRefactoredContent(text); }
    public void reloadExternalContent(String text) { reloadExternalContent(text, false); }
    @Override public void reloadExternalContent(String text, boolean deleted) { syncCursorToState(); documentMutations.reloadExternalContent(text, deleted); }
    public void applyWorkspaceEdit(WorkspaceEdit edit) { syncCursorToState(); documentMutations.applyWorkspaceEdit(edit); }
    public void setWorkspaceResourceExecutor(@Nullable com.cocode.vcode.ide.views.editor.WorkspaceResourceExecutor executor) {
        documentMutations.setWorkspaceResourceExecutor(executor);
    }
    @Override public void applyTextEdits(List<TextEdit> edits) { syncCursorToState(); documentMutations.applyTextEdits(edits); }
    public static String applyEditsToString(String text, List<TextEdit> edits) { return EditorDocumentMutations.applyEditsToString(text, edits); }
    public int toOffset(LspPosition pos) { return documentMutations.toOffset(pos); }

    public void insertSnippet(String template) { syncCursorToState(); snippetCoordinator.insertSnippet(template); }
    public boolean hasActiveSnippetSession() { return snippetCoordinator.hasActiveSnippetSession(); }
    @Override public boolean isSnippetSessionActive() { return hasActiveSnippetSession(); }
    public void advanceSnippetTabstop() { syncCursorToState(); snippetCoordinator.advanceSnippetTabstop(); }
    public void retreatSnippetTabstop() { syncCursorToState(); snippetCoordinator.retreatSnippetTabstop(); }
    public void cancelSnippetSession() { snippetCoordinator.cancelSnippetSession(); }
    public void startSnippetSession(@NonNull ParsedSnippet s, int off) { syncCursorToState(); snippetCoordinator.startSnippetSession(s, off); }
    public void startSnippetSession(@NonNull SnippetSession s) { syncCursorToState(); snippetCoordinator.startSnippetSession(s); }

    public void setOnSnippetSessionStateListener(@Nullable EditorSnippetCoordinator.SessionStateListener listener) {
        snippetCoordinator.setSessionStateListener(listener);
    }

    /**
     * Returns the active snippet placeholder's bounding box in screen-space coordinates
     * ({@code getLocationOnScreen} origin) for overlay spotlights, or {@code null} when no
     * snippet session is active or the view is not laid out.
     */
    @Nullable
    public RectF getActiveSnippetPlaceholderScreenRect() {
        SnippetSession session = state.getActiveSnippetSession();
        if (session == null || !session.isActive() || !isAttachedToWindow() || getWidth() <= 0 || getHeight() <= 0) {
            return null;
        }
        SnippetSession.TabstopGroup activeGroup = session.getActiveGroup();
        if (activeGroup == null) {
            return null;
        }
        SnippetSession.TextRange primary = activeGroup.getPrimaryRange();
        int total = state.getContent().totalLength();
        int start = Math.max(0, Math.min(primary.getStart(), total));
        int end = Math.max(start, Math.min(primary.getEnd(), total));

        int[] startWin = getCursorScreenCoords(start);
        int[] endWin = getCursorScreenCoords(end);
        int[] winLoc = new int[2];
        int[] screenLoc = new int[2];
        getLocationInWindow(winLoc);
        getLocationOnScreen(screenLoc);
        int dx = screenLoc[0] - winLoc[0];
        int dy = screenLoc[1] - winLoc[1];

        float density = getResources().getDisplayMetrics().density;
        float padH = 3f * density;
        float padV = 2f * density;
        float minWidth = 24f * density;

        float viewLeft = screenLoc[0];
        float viewTop = screenLoc[1];
        float viewRight = viewLeft + getWidth();
        float viewBottom = viewTop + getHeight();

        float left = startWin[0] + dx;
        float top = startWin[1] + dy;
        float bottom = startWin[2] + dy;
        float right = endWin[1] > startWin[1]
                ? viewRight - padH
                : endWin[0] + dx;

        if (right < left) {
            float tmp = left;
            left = right;
            right = tmp;
        }
        if (right - left < minWidth) {
            float cx = (left + right) * 0.5f;
            left = cx - minWidth * 0.5f;
            right = cx + minWidth * 0.5f;
        }

        left = Math.max(viewLeft, left - padH);
        top = Math.max(viewTop, top - padV);
        right = Math.min(viewRight, right + padH);
        bottom = Math.min(viewBottom, bottom + padV);
        if (right <= left || bottom <= top) {
            return null;
        }
        return new RectF(left, top, right, bottom);
    }
    boolean flushActiveComposingToUndo() { return flushActiveComposingToUndo(true); }
    boolean flushActiveComposingToUndo(boolean syncIme) {
        syncCursorToState();
        snippetCoordinator.syncFromLegacyComposingFields(composingStart, composingEnd);
        return snippetCoordinator.flushActiveComposingToUndo(syncIme);
    }

    public SignatureHelp getPendingSignatureHelp() { return popupCoordinator.getPendingSignatureHelp(); }
    @Override public void showLspCompletions(List<CompletionItem> items) { popupCoordinator.showLspCompletions(items); }
    public void appendLspCompletions(List<CompletionItem> items) { popupCoordinator.appendLspCompletions(items); }
    @Override public void dismissAutoCompletePopup() { popupCoordinator.dismissAutoCompletePopup(); }
    @Override public void showSignatureHint(SignatureHelp help) { popupCoordinator.showSignatureHint(help); }
    @Override public void dismissSignatureHint() { popupCoordinator.dismissSignatureHint(); }
    @Override public boolean isSignatureHintVisible() { return popupCoordinator.isSignatureHintVisible(); }
    public boolean isSignatureHintShowing() { return popupCoordinator.isSignatureHintShowing(); }
    public void showHoverDoc(Hover info) { popupCoordinator.showHoverDoc(info); }
    public void dismissHoverDoc() { popupCoordinator.dismissHoverDoc(); }
    public boolean isHoverDocVisible() { return popupCoordinator.isHoverDocShowing(); }
    public boolean isHoverDocShowing() { return popupCoordinator.isHoverDocShowing(); }
    public boolean isDocumentationPopupShowing() { return popupCoordinator.isDocumentationPopupShowing(); }
    @Override public boolean isAnyFloatingPopupShowing() { return popupCoordinator.isAnyFloatingPopupShowing(); }
    public void dismissAllFloatingPopups() { popupCoordinator.dismissAllFloatingPopups(); }

    /**
     * Idempotently dismisses all floating editor overlays (autocomplete, signature hint,
     * hover/documentation, and LSP navigation toolbar) and cancels pending trigger timers
     * without mutating text or cursor state.
     */
    public void dismissAllPopups() {
        removeCallbacks(cursorIdleRunnable);
        if (inputController != null) {
            inputController.cancelAutoComplete();
        }
        if (lspBridge != null) {
            lspBridge.cancelPendingCompletion();
        }
        if (popupCoordinator != null) {
            popupCoordinator.dismissAutoCompletePopup();
            popupCoordinator.dismissAllFloatingPopups();
            if (popupCoordinator.getLspNavigationToolbar() != null) {
                popupCoordinator.getLspNavigationToolbar().hide();
            }
        }
    }
    public DocumentationPopup getDocumentationPopup() { return documentationPopup; }
    public boolean isAutoCompleteVisible() { return popupCoordinator.isAutoCompleteVisible(); }
    @Override public boolean isAutoCompletePopupShowing() { return isAutoCompleteVisible(); }
    @Override public boolean refilterAutoCompletePopup() { syncCursorToState(); return popupCoordinator.refilterAutoCompletePopup(); }
    public boolean shouldScheduleBackgroundCompletionRefresh() { return popupCoordinator.shouldScheduleBackgroundCompletionRefresh(); }
    public void cancelPendingAutoComplete() { inputController.cancelPendingAutoComplete(); }
    @Override public void cancelAutoComplete() { inputController.cancelAutoComplete(); }
    public void triggerAutoComplete(boolean force) { syncCursorToState(); inputController.triggerAutoComplete(force); }
    void insertCompletion(CompletionItem item) { syncCursorToState(); inputController.insertCompletion(item); }
    public boolean isInsertingCompletion() { return inputController.isInsertingCompletion(); }
    public boolean isTypingText() { return inputController.isTypingText(); }
    public boolean isDeletingText() { return inputController.isDeletingText(); }
    public boolean isAutoClosing() { return inputController.isAutoClosing(); }
    public boolean isProgrammaticChange() { return isProgrammaticChange; }
    public boolean isReloadingExternalContent() { return isReloadingExternalContent; }
    public boolean isUndoRedoActive() { return isUndoRedoActive; }
    public boolean isApplyingHighlight() { return isApplyingHighlight; }
    public boolean isSettingText() { return isSettingText; }
    public boolean wasAutoCompleteVisibleBeforeDelete() { return inputController.wasAutoCompleteVisibleBeforeDelete(); }
    public void setProgrammaticChange(boolean p) { isProgrammaticChange = p; }
    public void scheduleViewportHighlight(int startLine, int endLine) { highlightController.scheduleViewportHighlight(startLine, endLine); }
    public String getWordBeforeCursor() { syncCursorToState(); return inputController.getWordBeforeCursor(); }
    public boolean isDollarTemplateTriggerAtCursor() { syncCursorToState(); return inputController.isDollarTemplateTriggerAtCursor(); }
    public boolean isPrefixContinuationString(@Nullable CharSequence s) { return inputController.isPrefixContinuationString(s); }
    public boolean isIdentifierCharForCurrentFile(char c) { return isPrefixContinuationChar(c, fileType != null ? fileType.getLspLanguageId() : null); }
    public static boolean isPrefixContinuationChar(char c, @Nullable String langId) { return EditorInputController.isPrefixContinuationChar(c, langId); }
    public static boolean isIdentifierChar(char c) { return Character.isLetterOrDigit(c) || c == '_' || c == '$'; }
    public static boolean isIdentifierChar(char c, @Nullable String langId) { return EditorInputController.isPrefixContinuationChar(c, langId); }
    static boolean isCompletionTerminator(char c) { return EditorInputController.isCompletionTerminator(c); }
    static boolean endsWithCompletionTerminator(@Nullable String s) { return EditorInputController.endsWithCompletionTerminator(s); }
    static boolean hasTextMateSnippetSyntax(@Nullable String text) { return TextMateSnippetParser.containsSnippetSyntax(text); }

    public void addContentChangeListener(OnContentChangeListener l) { if (l != null && !contentChangeListeners.contains(l)) contentChangeListeners.add(l); }
    public void removeContentChangeListener(OnContentChangeListener l) { contentChangeListeners.remove(l); }
    @Override public void addTextLoadListener(EditorHost.TextLoadListener l) { documentMutations.addTextLoadListener(l); }
    @Override public void removeTextLoadListener(EditorHost.TextLoadListener l) { documentMutations.removeTextLoadListener(l); }
    @Override public void addCursorChangeListener(Runnable l) { if (!cursorChangeListeners.contains(l)) cursorChangeListeners.add(l); }
    @Override public void removeCursorChangeListener(Runnable l) { cursorChangeListeners.remove(l); }
    public void setOnScrollChangeListener(OnScrollChangeListener l) { scrollChangeListener = l; }
    public void setOnSelectionChangeListener(OnSelectionChangeListener l) { selectionChangeListener = l; }
    public void setOnCursorIdleListener(OnCursorIdleListener l) { cursorIdleListener = l; }
    public void setOnExternalReloadListener(@Nullable OnExternalReloadListener l) {
        documentMutations.setOnExternalReloadListener(l == null ? null : l::onExternalContentReloaded);
    }
    public void unregisterActiveEditor() { configCoordinator.unsubscribeExternalSync(); }

    @VisibleForTesting @Nullable public AutoCompletePopup getAutoCompletePopupForTest() { return autoCompletePopup; }
    @VisibleForTesting @Nullable public SignatureHintPopup getSignatureHintPopupForTest() { return signatureHintPopup; }
    @VisibleForTesting @Nullable public HoverDocPopup getHoverDocPopupForTest() { return hoverDocPopup; }
    @VisibleForTesting @Nullable public LspNavigationToolbar getLspNavigationToolbarForTest() { return lspNavigationToolbar; }
    @VisibleForTesting @Nullable public SnippetSession getActiveSnippetSessionForTest() { return state.getActiveSnippetSession(); }
    @VisibleForTesting @NonNull public ContentPosition getCursorPositionForTest() { return cursor; }
    @VisibleForTesting @Nullable public ContentPosition getSelectionAnchorForTest() { return selectionAnchor; }
    @VisibleForTesting @Nullable public int[] getLineWrapBreaksForTest(int line) { return visualLayoutEngine.getLineWrapBreaks(line); }
    @VisibleForTesting public int getLineWrapBreaksCountForTest() { return visualLayoutEngine.getLineWrapBreaksCount(); }
    @VisibleForTesting public int getTotalVisualRowsForTest() { return visualLayoutEngine.getTotalVisualRows(); }
    @VisibleForTesting @NonNull public Path getStaticWavePathForTest() { return renderer.getStaticWavePath(); }
    @VisibleForTesting int getImeBatchDepthForTest() { return inputController.getImeBatchDepth(); }

    public interface OnExternalReloadListener { void onExternalContentReloaded(@NonNull String newContent); }
    public interface OnProblemRemovedListener { void onProblemRemoved(Problem problem); }
    public interface OnContentChangeListener { void onContentChanged(); }
    public interface OnTextLoadListener extends EditorHost.TextLoadListener {}
    public interface OnSelectionChangeListener { void onSelectionChanged(boolean hasSelection); void onEmptyLongPress(); }
    public interface OnCursorIdleListener { void onCursorIdle(int flatOffset); }
    public interface OnScrollChangeListener { void onScrollChanged(int scrollX, int scrollY); }
}
