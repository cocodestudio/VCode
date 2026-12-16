package com.cocode.vcode.ide.ui.editor;

import android.content.Context;
import android.view.View;

import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.databinding.ActivityEditorBinding;
import com.cocode.vcode.ide.databinding.ViewIndexingProgressCardBinding;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.DiagnosticBar;
import com.cocode.vcode.ide.views.QuickSymbolBar;

import java.util.List;

/**
 * Lazily inflates secondary {@link EditorActivity} chrome stored behind {@code ViewStub}s so the
 * initial editor frame only pays layout and Compose initialization costs for views actually shown.
 */
final class EditorChromeViews {

    private final Context context;
    private final ActivityEditorBinding binding;

    @Nullable private FloatingFindReplaceView findReplaceView;
    @Nullable private DiagnosticBar diagnosticBar;
    @Nullable private QuickSymbolBar quickSymbolBar;
    @Nullable private ViewIndexingProgressCardBinding indexingCardBinding;

    @Nullable private View.OnClickListener diagnosticClickListener;
    @Nullable private Runnable diagnosticQuickFixListener;
    @Nullable private Runnable diagnosticJumpNextListener;
    @Nullable private List<String> cachedQuickSymbols;

    EditorChromeViews(@NonNull Context context, @NonNull ActivityEditorBinding binding) {
        this.context = context;
        this.binding = binding;
    }

    void configureDiagnosticBarCallbacks(@NonNull View.OnClickListener onClick,
                                         @NonNull Runnable onQuickFixClick,
                                         @NonNull Runnable onJumpToNext) {
        this.diagnosticClickListener = onClick;
        this.diagnosticQuickFixListener = onQuickFixClick;
        this.diagnosticJumpNextListener = onJumpToNext;
        if (diagnosticBar != null) {
            applyDiagnosticBarCallbacks(diagnosticBar);
        }
    }

    private void applyDiagnosticBarCallbacks(@NonNull DiagnosticBar bar) {
        if (diagnosticClickListener != null) {
            bar.setOnClickListener(diagnosticClickListener);
        }
        if (diagnosticQuickFixListener != null) {
            bar.setOnQuickFixClickListener(diagnosticQuickFixListener);
        }
        if (diagnosticJumpNextListener != null) {
            bar.setOnJumpToNextProblemListener(diagnosticJumpNextListener);
        }
    }

    @Nullable
    FloatingFindReplaceView getFindReplaceViewIfCreated() {
        return findReplaceView;
    }

    @NonNull
    FloatingFindReplaceView getOrCreateFindReplaceView() {
        if (findReplaceView == null) {
            findReplaceView = new FloatingFindReplaceView(context);
            binding.editorOverlayContainer.addView(
                    findReplaceView,
                    new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT));
            syncFindReplacePreviewStacking();
        }
        return findReplaceView;
    }

    boolean isFindReplaceExpanded() {
        return findReplaceView != null && findReplaceView.isExpanded();
    }

    boolean isFindReplaceActive() {
        return findReplaceView != null && findReplaceView.isActive();
    }

    void closeFindReplaceIfActive() {
        if (findReplaceView != null && findReplaceView.isActive()) {
            findReplaceView.close();
        }
    }

    void syncFindReplacePreviewStacking() {
        if (findReplaceView == null) return;
        boolean toggleVisible = binding.ivTogglePreview.getVisibility() == View.VISIBLE;
        boolean viewVisible = binding.ivViewPreview.getVisibility() == View.VISIBLE;
        findReplaceView.updatePreviewFabStacking(toggleVisible, viewVisible);
    }

    @Nullable
    DiagnosticBar getDiagnosticBarIfInflated() {
        return diagnosticBar;
    }

    @NonNull
    DiagnosticBar getOrInflateDiagnosticBar() {
        if (diagnosticBar == null) {
            View inflated = binding.stubDiagnosticBar.inflate();
            diagnosticBar = (DiagnosticBar) inflated;
            diagnosticBar.setVisibility(View.GONE);
            applyDiagnosticBarCallbacks(diagnosticBar);
        }
        return diagnosticBar;
    }

    boolean isDiagnosticBarVisible() {
        return diagnosticBar != null && diagnosticBar.getVisibility() == View.VISIBLE;
    }

    void hideDiagnosticBarIfInflated() {
        if (diagnosticBar != null) {
            diagnosticBar.setVisibility(View.GONE);
            diagnosticBar.updateCursorQuickFixes(0);
        }
    }

    @Nullable
    QuickSymbolBar getQuickSymbolBarIfInflated() {
        return quickSymbolBar;
    }

    @NonNull
    QuickSymbolBar getOrInflateQuickSymbolBar() {
        if (quickSymbolBar == null) {
            View inflated = binding.stubQuickSymbolBar.inflate();
            quickSymbolBar = (QuickSymbolBar) inflated;
            quickSymbolBar.setVisibility(View.GONE);
            if (cachedQuickSymbols != null) {
                quickSymbolBar.setSymbols(cachedQuickSymbols);
            }
        }
        return quickSymbolBar;
    }

    void setQuickSymbols(@Nullable List<String> symbols) {
        cachedQuickSymbols = symbols;
        if (quickSymbolBar != null && symbols != null) {
            quickSymbolBar.setSymbols(symbols);
        }
    }

    void hideQuickSymbolBarIfInflated() {
        if (quickSymbolBar != null) {
            quickSymbolBar.setVisibility(View.GONE);
            quickSymbolBar.bindEditor(null);
        }
    }

    @Nullable
    ViewIndexingProgressCardBinding getIndexingCardIfInflated() {
        return indexingCardBinding;
    }

    @NonNull
    ViewIndexingProgressCardBinding getOrInflateIndexingCard() {
        if (indexingCardBinding == null) {
            View inflated = binding.stubCardIndexingStatus.inflate();
            indexingCardBinding = ViewIndexingProgressCardBinding.bind(inflated);
            indexingCardBinding.getRoot().setVisibility(View.GONE);
            indexingCardBinding.tvIndexingTitle.setTypeface(FontManager.getInstance().getUiSemiBold(context));
            if (indexingCardBinding.tvIndexingPercentage != null) {
                indexingCardBinding.tvIndexingPercentage.setTypeface(FontManager.getInstance().getUiSemiBold(context));
            }
        }
        return indexingCardBinding;
    }
}
