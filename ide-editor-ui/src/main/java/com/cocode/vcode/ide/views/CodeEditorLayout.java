package com.cocode.vcode.ide.views;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.View;
import android.widget.LinearLayout;

import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.data.model.AppSettings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Composite container linking the editor workspace components.
 * Manages layout, scrolling synchronization, and selection toolbar binding
 * between the line number gutter ({@link LineNumberView}) and the main code view ({@link CodeEditText}).
 */
public class CodeEditorLayout extends LinearLayout {

    private static final long SYNC_DEBOUNCE_MS = 16; // ~1 frame — enough to batch rapid text changes
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LineNumberView lineNumberView;
    private CodeEditText codeEditText;
    private final Runnable syncRunnable = this::syncLineNumberView;
    private SelectionToolbar selectionToolbar;
    private LspNavigationToolbar lspNavigationToolbar;

    public CodeEditorLayout(Context context) {
        super(context);
        init(context);
    }

    public CodeEditorLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public CodeEditorLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setOrientation(HORIZONTAL);

        lineNumberView = new LineNumberView(context);
        codeEditText = new CodeEditText(context);

        LayoutParams lineParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT);
        lineNumberView.setLayoutParams(lineParams);

        LayoutParams editorParams = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
        codeEditText.setLayoutParams(editorParams);

        int dp12 = (int) (4 * context.getResources().getDisplayMetrics().density);
        codeEditText.setPadding(dp12, dp12, dp12, 0);

        addView(lineNumberView);
        addView(codeEditText);

        lineNumberView.bindEditor(codeEditText);
        codeEditText.setCodeEditorLayout(this);

        selectionToolbar = new SelectionToolbar(context);
        selectionToolbar.bindEditor(codeEditText);
        selectionToolbar.hide();

        lspNavigationToolbar = new LspNavigationToolbar(context);
        lspNavigationToolbar.bindEditor(codeEditText);
        lspNavigationToolbar.hide();
        codeEditText.setLspNavigationToolbar(lspNavigationToolbar);

        codeEditText.setOnCursorIdleListener(offset -> {
            if (lspNavigationToolbar != null && (selectionToolbar == null || !selectionToolbar.isVisible())) {
                if (!codeEditText.isAutoCompleteVisible() && !codeEditText.isSignatureHintVisible() && !codeEditText.isTypingText()) {
                    lspNavigationToolbar.onCursorIdle(offset);
                }
            }
        });

        codeEditText.addCursorChangeListener(() -> {
            if (lspNavigationToolbar != null && lspNavigationToolbar.isVisible()) {
                lspNavigationToolbar.hide();
            }
        });

        codeEditText.addContentChangeListener(() -> {
            if (lspNavigationToolbar != null && lspNavigationToolbar.isVisible()) {
                lspNavigationToolbar.hide();
            }
        });

        codeEditText.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                if (selectionToolbar != null) selectionToolbar.hide();
                if (lspNavigationToolbar != null) lspNavigationToolbar.hide();
            }
        });

        codeEditText.setOnSelectionChangeListener(new CodeEditText.OnSelectionChangeListener() {
            @Override
            public void onSelectionChanged(boolean hasSelection) {
                if (hasSelection && !codeEditText.isSnippetSessionActive()) {
                    selectionToolbar.show();
                    if (lspNavigationToolbar != null) lspNavigationToolbar.hide();
                } else {
                    selectionToolbar.hide();
                }
            }

            @Override
            public void onEmptyLongPress() {
                if (selectionToolbar != null && !codeEditText.isSnippetSessionActive()) {
                    selectionToolbar.show();
                    if (lspNavigationToolbar != null) lspNavigationToolbar.hide();
                }
            }
        });

        // Synchronize scroll offsets between the editor and line number gutter.
        codeEditText.setOnScrollChangeListener((scrollX, scrollY) -> {
            lineNumberView.setScrollY(scrollY);
            if (selectionToolbar.isVisible()) {
                if (codeEditText.isSnippetSessionActive()) {
                    selectionToolbar.hide();
                } else {
                    selectionToolbar.show();
                }
            }
            if (lspNavigationToolbar.isVisible()) {
                lspNavigationToolbar.hide();
            }
        });

        codeEditText.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot || r - l != or - ol) {
                lineNumberView.post(lineNumberView::requestLayout);
            }
        });

        codeEditText.setOnClickListener(v -> syncLineNumberView());

        codeEditText.addContentChangeListener(this::scheduleSyncLineNumberView);
    }

    private void scheduleSyncLineNumberView() {
        handler.removeCallbacks(syncRunnable);
        handler.postDelayed(syncRunnable, SYNC_DEBOUNCE_MS);
    }

    /**
     * Synchronizes cursor position, scroll offset, and line count metrics with the line number gutter.
     */
    private void syncLineNumberView() {
        int lineCount = codeEditText.getLogicalLineCount();

        lineNumberView.setLineCount();
        lineNumberView.setLineHeight(codeEditText.getEditorLineHeight());
        lineNumberView.setTextSize(codeEditText.getTextSizePx());
        lineNumberView.setTypeface(codeEditText.getTypeface());
        lineNumberView.setCursorOffset(codeEditText.getSelectionStart());
        lineNumberView.setScrollY(codeEditText.getScrollY());
        lineNumberView.updateGutterWidth(lineCount);
    }

    /**
     * Pushes updated editor row height, text size, and typeface to the line number gutter immediately.
     */
    public void syncLineMetrics(int lineHeightPx, float textSizePx, @Nullable Typeface typeface) {
        if (lineNumberView == null) {
            return;
        }
        if (typeface != null) {
            lineNumberView.setTypeface(typeface);
        }
        if (textSizePx > 0f) {
            lineNumberView.setTextSize(textSizePx);
        }
        lineNumberView.setLineHeight(lineHeightPx);
        if (codeEditText != null) {
            lineNumberView.updateGutterWidth(codeEditText.getLogicalLineCount());
        }
        lineNumberView.invalidate();
    }

    /**
     * Reconfigures both the code editor view and line number gutter from updated settings.
     */
    public void reconfigureFromSettings(@Nullable AppSettings settings) {
        if (settings == null) {
            return;
        }
        if (codeEditText != null) {
            codeEditText.reconfigureFromSettings(settings);
        }
        setShowLineNumbers(settings.isShowLineNumbers());
    }

    /**
     * Toggles the visibility of the line number gutter.
     */
    public void setShowLineNumbers(boolean show) {
        if (lineNumberView != null) {
            lineNumberView.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    public CodeEditText getCodeEditText() {
        return codeEditText;
    }

    public LspNavigationToolbar getLspNavigationToolbar() {
        return lspNavigationToolbar;
    }

    public LineNumberView getLineNumberView() {
        return lineNumberView;
    }

    /**
     * Returns the {@link SelectionToolbar} bound to this editor layout.
     */
    public SelectionToolbar getSelectionToolbar() {
        return selectionToolbar;
    }

    /**
     * Executes a rename of a symbol across all provided locations across open and closed files.
     * Groups edits into a {@link WorkspaceEdit} and delegates application to {@link CodeEditText#applyWorkspaceEdit}.
     */
    public void onRenameSymbol(String newName, List<LspLocation> locations) {
        if (codeEditText == null || locations == null || locations.isEmpty() || newName == null) {
            return;
        }

        Map<String, List<TextEdit>> changes = new HashMap<>();
        for (LspLocation loc : locations) {
            if (loc == null || loc.range == null || loc.uri == null) continue;
            LspPosition start = new LspPosition(loc.range.start.line, loc.range.start.character);
            LspPosition end = new LspPosition(loc.range.end.line, loc.range.end.character);
            LspRange range = new LspRange(start, end);
            changes.computeIfAbsent(loc.uri, k -> new ArrayList<>())
                   .add(new TextEdit(range, newName));
        }

        codeEditText.cancelAutoComplete();
        codeEditText.applyWorkspaceEdit(new WorkspaceEdit(changes));
        codeEditText.invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(this::syncLineNumberView);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (selectionToolbar != null) {
            selectionToolbar.hideImmediate();
        }
        if (lspNavigationToolbar != null) {
            lspNavigationToolbar.hideImmediate();
        }
        super.onDetachedFromWindow();
    }
}