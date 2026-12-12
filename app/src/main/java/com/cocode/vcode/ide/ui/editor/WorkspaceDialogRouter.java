package com.cocode.vcode.ide.ui.editor;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.index.IndexingProgressListener;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.core.quickfix.QuickFixEngine;
import com.cocode.vcode.ide.views.editor.WorkspaceResourceExecutor;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.databinding.ActivityEditorBinding;
import com.cocode.vcode.ide.databinding.DialogUnsavedChangesBinding;
import com.cocode.vcode.ide.databinding.ViewIndexingProgressCardBinding;
import com.cocode.vcode.ide.ui.editor.helper.EditorMenuHelper;
import com.cocode.vcode.ide.ui.editor.viewer.IFileViewer;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets;
import com.cocode.vcode.ide.ui.sheets.editor.ProblemsBottomSheet;
import com.cocode.vcode.ide.ui.sheets.files.ProjectSearchBottomSheet;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.utils.TagExtractor;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.CustomPopupMenu;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.List;

/**
 * Presents modal sheets, unsaved-change dialogs, overflow menus, reference search,
 * and background indexing progress UI for {@link EditorActivity}.
 */
final class WorkspaceDialogRouter {

    interface Callbacks {
        @Nullable IFileViewer getActiveViewer();
        @Nullable CodeEditText getActiveCodeEditor();
        boolean isReadOnly();
        void showFindReplaceBar();
        void toggleReadOnly();
        void updateCursorQuickFixCount();
        void jumpToPosition(int line, int column);
        void jumpToPosition(File file, int line, int column);
        void jumpToLine(int line);
        void saveCurrentEditorState();
        void schedulePendingDrawerAction(Runnable action);
    }

    private final EditorActivity activity;
    private final ActivityEditorBinding binding;
    private final EditorChromeViews chromeViews;
    private final EditorViewModel viewModel;
    private final Callbacks callbacks;
    private IndexingProgressListener indexingProgressListener;

    private final Runnable hideIndexingCardRunnable = new Runnable() {
        @Override
        public void run() {
            ViewIndexingProgressCardBinding cardBinding = chromeViews.getIndexingCardIfInflated();
            if (cardBinding == null) return;
            View card = cardBinding.getRoot();
            float hideY = getIndexingCardOffscreenTranslationY();
            card.animate()
                    .alpha(0f)
                    .translationY(hideY)
                    .setDuration(280)
                    .setInterpolator(new AccelerateInterpolator(1.5f))
                    .withEndAction(() -> {
                        ViewIndexingProgressCardBinding currentCard = chromeViews.getIndexingCardIfInflated();
                        if (!activity.isDestroyed() && currentCard != null) {
                            card.setVisibility(View.GONE);
                            card.setTranslationY(0f);
                            currentCard.ivIndexingIcon.animate().cancel();
                            currentCard.ivIndexingIcon.setRotation(0f);
                            currentCard.ivIndexingIcon.setImageResource(R.drawable.ic_arrows_rotate);
                            currentCard.ivIndexingIcon.setColorFilter(
                                    ContextCompat.getColor(activity, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary));
                        }
                    })
                    .start();
        }
    };

    WorkspaceDialogRouter(@NonNull EditorActivity activity,
                          @NonNull ActivityEditorBinding binding,
                          @NonNull EditorChromeViews chromeViews,
                          @NonNull EditorViewModel viewModel,
                          @NonNull Callbacks callbacks) {
        this.activity = activity;
        this.binding = binding;
        this.chromeViews = chromeViews;
        this.viewModel = viewModel;
        this.callbacks = callbacks;
    }

    void openSelectedFile(@NonNull File file) {
        IFileViewer activeViewer = callbacks.getActiveViewer();
        if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
            ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
        }
        viewModel.syncAllOpenFilesToIndex();
        callbacks.saveCurrentEditorState();
        viewModel.openFile(file);
    }

    void onFileSelected(@Nullable com.cocode.vcode.ide.data.model.FileNode fileNode, boolean showFind) {
        if (fileNode == null || fileNode.getFile() == null) return;
        File file = fileNode.getFile();
        viewModel.preloadFile(file);
        Runnable action = showFind ? () -> {
            openSelectedFile(file);
            callbacks.showFindReplaceBar();
        } : () -> openSelectedFile(file);

        if (binding.drawerLayout.isDrawerOpen(androidx.core.view.GravityCompat.START)) {
            callbacks.schedulePendingDrawerAction(action);
            binding.drawerLayout.closeDrawer(androidx.core.view.GravityCompat.START);
        } else {
            action.run();
        }
    }

    void openNewFileSheetForRoot() {
        File root = viewModel.getProjectRoot();
        if (root == null) return;
        String projectName = viewModel.getProjectName();
        if (projectName == null || projectName.isEmpty() || projectName.equals(root.getName())) {
            projectName = ProjectRepository.getProjectName(root);
        }
        UnifiedInputPresets.showNewFile(
                activity.getSupportFragmentManager(),
                activity,
                root,
                projectName,
                (fileName, initialContent) -> viewModel.createFile(root, fileName, initialContent)
        );
    }

    void openNewFolderSheetForRoot() {
        File root = viewModel.getProjectRoot();
        if (root != null) {
            UnifiedInputPresets.showNewFolder(
                    activity.getSupportFragmentManager(),
                    activity,
                    root,
                    viewModel.getProjectName(),
                    root,
                    folderName -> viewModel.createDirectory(root, folderName)
            );
        }
    }

    void showOverflowMenu() {
        EditorMenuHelper.MenuCallbacks menuCallbacks = new EditorMenuHelper.MenuCallbacks() {
            @Override public void onShowFindReplace() { callbacks.showFindReplaceBar(); }
            @Override public void onToggleReadOnly() { callbacks.toggleReadOnly(); }
            @Override public void onFormatCode() {
                FileActionController.formatCurrentFile(
                        activity, viewModel, callbacks.getActiveViewer(), callbacks.getActiveCodeEditor());
            }
            @Override public void onGoToLine() { showGoToLineDialog(); }
            @Override public void onExtractTags(TagExtractor.Type type) {
                FileActionController.extractTagsFromCurrentFile(
                        activity, activity.getSupportFragmentManager(),
                        viewModel, callbacks.getActiveCodeEditor(), type);
            }
            @Override public void onNavigateWithUnsavedCheck(Runnable action) { navigateWithUnsavedCheck(action); }
            @Override public boolean isReadOnly() { return callbacks.isReadOnly(); }
        };
        String projectName = activity.getIntent().getStringExtra(EditorActivity.EXTRA_PROJECT_NAME);
        EditorMenuHelper.showOverflowMenu(activity, viewModel, activity.getSupportFragmentManager(), projectName, menuCallbacks);
    }

    void showGoToLineDialog() {
        CodeEditText codeEditText = callbacks.getActiveCodeEditor();
        if (codeEditText == null || codeEditText.getText() == null) return;
        UnifiedInputPresets.showGoToLine(
                activity.getSupportFragmentManager(),
                activity,
                Math.max(1, codeEditText.getLineCount()),
                callbacks::jumpToLine
        );
    }

    void showProblemsSheet() {
        ProblemsBottomSheet sheet = new ProblemsBottomSheet();
        sheet.setListener(new ProblemsBottomSheet.ProblemListener() {
            @Override
            public void onProblemSelected(Problem problem) {
                if (problem != null) {
                    callbacks.jumpToPosition(problem.getFile(), problem.getLine(), problem.getColumn());
                }
            }

            @Override
            public void onQuickFixSelected(Problem problem, View anchorView) {
                if (problem == null) return;
                callbacks.jumpToPosition(problem.getFile(), problem.getLine(), problem.getColumn());
                View anchor = anchorView != null ? anchorView : chromeViews.getOrInflateDiagnosticBar();
                anchor.post(() -> {
                    CodeEditText editor = callbacks.getActiveCodeEditor();
                    if (editor == null) return;
                    showOrApplyQuickFixes(problem, anchor, editor);
                });
            }

            @Override
            public void onQuickFixSelected(Problem problem) {
                onQuickFixSelected(problem, null);
            }
        });
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();
        List<EditorFile> openFiles = viewModel.getOpenFiles().getValue();
        if (activeIndex != null && activeIndex >= 0 && openFiles != null && activeIndex < openFiles.size()) {
            sheet.setFilterFile(openFiles.get(activeIndex).getFile());
        }
        sheet.show(activity.getSupportFragmentManager(), "ProblemsSheet");
    }

    void triggerQuickFixAtCursor() {
        CodeEditText editor = callbacks.getActiveCodeEditor();
        if (editor == null) return;
        for (Problem problem : editor.getProblemsAtCursor()) {
            if (LspEditorBridge.hasCodeActionsForProblem(problem, editor)) {
                showOrApplyQuickFixes(problem, chromeViews.getOrInflateDiagnosticBar(), editor);
                return;
            }
        }
    }

    void jumpToNextProblem() {
        CodeEditText editor = callbacks.getActiveCodeEditor();
        if (editor == null) return;
        List<Problem> problems = editor.getProblems();
        if (problems.isEmpty()) return;

        int cursorLine = editor.getCursorLine() + 1;
        Problem nextErrorAfter = null;
        Problem firstErrorWrap = null;
        Problem nextWarningAfter = null;
        Problem firstWarningWrap = null;
        Problem nextAnyAfter = null;
        Problem firstAnyWrap = null;

        for (Problem p : problems) {
            if (p == null) continue;
            int line = p.getLine();
            boolean isAfter = line > cursorLine;

            if (p.getSeverity() == Problem.Severity.ERROR) {
                if (isAfter && (nextErrorAfter == null || line < nextErrorAfter.getLine())) {
                    nextErrorAfter = p;
                }
                if (firstErrorWrap == null || line < firstErrorWrap.getLine()) {
                    firstErrorWrap = p;
                }
            } else if (p.getSeverity() == Problem.Severity.WARNING) {
                if (isAfter && (nextWarningAfter == null || line < nextWarningAfter.getLine())) {
                    nextWarningAfter = p;
                }
                if (firstWarningWrap == null || line < firstWarningWrap.getLine()) {
                    firstWarningWrap = p;
                }
            }
            if (isAfter && (nextAnyAfter == null || line < nextAnyAfter.getLine())) {
                nextAnyAfter = p;
            }
            if (firstAnyWrap == null || line < firstAnyWrap.getLine()) {
                firstAnyWrap = p;
            }
        }

        Problem target = nextErrorAfter != null ? nextErrorAfter
                : firstErrorWrap != null ? firstErrorWrap
                : nextWarningAfter != null ? nextWarningAfter
                : firstWarningWrap != null ? firstWarningWrap
                : nextAnyAfter != null ? nextAnyAfter
                : firstAnyWrap;
        if (target != null) {
            callbacks.jumpToPosition(target.getFile(), target.getLine(), target.getColumn());
        }
    }

    private CustomPopupMenu activeQuickFixPopup;

    public boolean isQuickFixPopupVisible() {
        return activeQuickFixPopup != null && activeQuickFixPopup.isShowing();
    }

    private void showOrApplyQuickFixes(Problem problem, View anchorView, CodeEditText editor) {
        List<CodeAction> fixes = QuickFixEngine.deduplicateActions(
                LspEditorBridge.getCodeActionsForProblem(problem, editor));
        if (fixes.isEmpty()) return;

        if (activeQuickFixPopup != null && activeQuickFixPopup.isShowing()) {
            activeQuickFixPopup.dismiss();
        }
        View anchor = anchorView != null ? anchorView : chromeViews.getOrInflateDiagnosticBar();
        CustomPopupMenu popup = new CustomPopupMenu(anchor.getContext(), anchor);
        popup.setTokenView(editor);
        popup.setCardBackgroundColor(ContextCompat.getColor(anchor.getContext(), com.cocode.vcode.ide.editor.ui.R.color.vcode_bg_surface));
        popup.setTextColor(ContextCompat.getColor(anchor.getContext(), com.cocode.vcode.ide.editor.ui.R.color.vcode_text_primary));
        for (CodeAction fix : fixes) {
            popup.addItem(com.cocode.vcode.ide.editor.ui.R.drawable.ic_lightbulb, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_warning, fix.title,
                    () -> applyQuickFixAction(fix, problem, editor));
        }
        activeQuickFixPopup = popup;
        popup.show();
    }

    void applyQuickFixAction(CodeAction action, Problem problem, CodeEditText editor) {
        editor.setWorkspaceResourceExecutor(operations ->
                WorkspaceResourceExecutor.executeSafely(
                        operations,
                        viewModel.getProjectRoot(),
                        viewModel::refreshFileTree));
        if (action.edit != null) editor.applyWorkspaceEdit(action.edit);
        if (problem != null) {
            editor.removeProblem(problem);
            viewModel.removeProblem(problem);
        }
        callbacks.updateCursorQuickFixCount();
    }

    void navigateWithUnsavedCheck(Runnable navigateAction) {
        IFileViewer activeViewer = callbacks.getActiveViewer();
        if (activeViewer != null) activeViewer.flushContentToViewModel();
        viewModel.syncAllOpenFilesToIndex();

        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        if (settings != null && settings.autoSave) {
            if (viewModel.hasUnsavedFiles()) viewModel.saveAll(navigateAction);
            else navigateAction.run();
            return;
        }
        if (viewModel.hasUnsavedFiles()) showMultipleFilesUnsavedDialog(navigateAction);
        else navigateAction.run();
    }

    void showSingleFileUnsavedDialog(EditorFile file, int index, Runnable doClose) {
        showUnsavedDialog(
                activity.getString(R.string.vcode_unsaved_changes),
                activity.getString(R.string.vcode_save_changes_to_file_before_closing, file.getFileName()),
                activity.getString(R.string.vcode_save_close),
                activity.getString(R.string.vcode_discard),
                () -> viewModel.saveFile(index, doClose),
                doClose);
    }

    private void showMultipleFilesUnsavedDialog(Runnable navigateAction) {
        showUnsavedDialog(
                activity.getString(R.string.vcode_unsaved_changes),
                activity.getString(R.string.vcode_you_have_unsaved_files_save),
                activity.getString(R.string.vcode_save_all),
                activity.getString(R.string.vcode_discard),
                () -> viewModel.saveAll(navigateAction),
                navigateAction);
    }

    private void showUnsavedDialog(String title, String desc, String saveLabel, String discardLabel,
                                   Runnable saveAndContinue, Runnable discardAction) {
        DialogUnsavedChangesBinding dialogBinding = DialogUnsavedChangesBinding.inflate(activity.getLayoutInflater());
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setView(dialogBinding.getRoot())
                .setCancelable(true)
                .create();

        FontManager fm = FontManager.getInstance();
        dialogBinding.tvDialogTitle.setTypeface(fm.getUiSemiBold(activity));
        dialogBinding.tvDialogDesc.setTypeface(fm.getUiMedium(activity));
        dialogBinding.btnSave.setTypeface(fm.getUiSemiBold(activity));
        dialogBinding.btnDiscard.setTypeface(fm.getUiSemiBold(activity));
        dialogBinding.btnCancel.setTypeface(fm.getUiSemiBold(activity));

        dialogBinding.tvDialogTitle.setText(title);
        dialogBinding.tvDialogDesc.setText(desc);
        dialogBinding.btnSave.setText(saveLabel);
        dialogBinding.btnDiscard.setText(discardLabel);

        dialogBinding.btnSave.setOnClickListener(v -> {
            dialog.dismiss();
            IFileViewer activeViewer = callbacks.getActiveViewer();
            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
            }
            viewModel.syncAllOpenFilesToIndex();
            saveAndContinue.run();
        });
        dialogBinding.btnDiscard.setOnClickListener(v -> {
            dialog.dismiss();
            discardAction.run();
        });
        dialogBinding.btnCancel.setOnClickListener(v -> dialog.dismiss());

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
            int maxWidth = activity.getResources().getDimensionPixelSize(com.cocode.vcode.ide.editor.ui.R.dimen.dialog_max_width);
            dialog.getWindow().setLayout(Math.min((int) (screenWidth * 0.92f), maxWidth), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    void showReferences(@Nullable List<LspLocation> result) {
        if (result == null || result.isEmpty()) {
            Toast.makeText(activity, com.cocode.vcode.ide.editor.ui.R.string.vcode_no_usages_found, Toast.LENGTH_SHORT).show();
            return;
        }
        CodeEditText editor = callbacks.getActiveCodeEditor();
        String query = "";
        if (editor != null && editor.getText() != null) {
            query = SymbolExtractor.extractWord(editor.getText().toString(), editor.getSelectionStart());
        }
        ProjectSearchBottomSheet sheet = new ProjectSearchBottomSheet();
        sheet.setUsages(activity.getString(com.cocode.vcode.ide.editor.ui.R.string.vcode_find_usages), query, result);
        sheet.setListener(callbacks::jumpToPosition);
        sheet.show(activity.getSupportFragmentManager(), "FindUsages");
    }

    void navigateToLocation(@Nullable LspLocation result) {
        if (result == null || result.uri == null || result.uri.trim().isEmpty()) {
            Toast.makeText(activity, com.cocode.vcode.ide.editor.ui.R.string.vcode_lsp_no_definition_found, Toast.LENGTH_SHORT).show();
            return;
        }
        File target = FileUtils.fileFromUri(result.uri);
        if (target == null) {
            Toast.makeText(activity, com.cocode.vcode.ide.editor.ui.R.string.vcode_lsp_no_definition_found, Toast.LENGTH_SHORT).show();
            return;
        }
        boolean isAlreadyOpen = false;
        List<EditorFile> openFiles = viewModel.getOpenFiles().getValue();
        if (openFiles != null) {
            for (EditorFile ef : openFiles) {
                if (ef != null && ef.getFile() != null && FileUtils.isSameFile(ef.getFile(), target)) {
                    isAlreadyOpen = true;
                    break;
                }
            }
        }
        if (!isAlreadyOpen && !target.exists()) {
            Toast.makeText(activity, com.cocode.vcode.ide.editor.ui.R.string.vcode_lsp_no_definition_found, Toast.LENGTH_SHORT).show();
            return;
        }
        viewModel.openFile(target);
        int line = result.range != null && result.range.start != null ? result.range.start.line + 1 : 1;
        boolean hasSpecificSymbolRange = result.range != null
                && ((result.range.start != null && result.range.start.line > 0)
                || (result.range.end != null && (result.range.end.line > 0 || result.range.end.character > 0)));
        if (hasSpecificSymbolRange || isAlreadyOpen || line > 1) {
            binding.viewerContainer.postDelayed(() -> {
                CodeEditText editor = callbacks.getActiveCodeEditor();
                if (editor != null) editor.goToLine(line);
            }, 300);
        }
    }

    void updateIndexingCardMargin() {
        ViewIndexingProgressCardBinding cardBinding = chromeViews.getIndexingCardIfInflated();
        if (cardBinding == null) return;
        View card = cardBinding.getRoot();
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) card.getLayoutParams();
        if (lp != null) {
            boolean previewVisible = binding.ivTogglePreview.getVisibility() == View.VISIBLE
                    || binding.ivViewPreview.getVisibility() == View.VISIBLE;
            int newMargin = previewVisible ? UiUtils.dpToPx(activity, 8) : 0;
            if (lp.bottomMargin != newMargin) {
                lp.bottomMargin = newMargin;
                card.setLayoutParams(lp);
            }
        }
    }

    private float getIndexingCardOffscreenTranslationY() {
        ViewIndexingProgressCardBinding cardBinding = chromeViews.getIndexingCardIfInflated();
        if (cardBinding == null) return 500f;
        View card = cardBinding.getRoot();
        int[] location = new int[2];
        card.getLocationOnScreen(location);
        int screenHeight = activity.getResources().getDisplayMetrics().heightPixels;
        if (location[1] > 0) return (float) (screenHeight - location[1] + UiUtils.dpToPx(activity, 16));
        int parentHeight = binding.mainContent.getHeight() > 0 ? binding.mainContent.getHeight() : screenHeight;
        return (float) (parentHeight + UiUtils.dpToPx(activity, 32));
    }

    void setupIndexingProgressCard() {
        indexingProgressListener = new IndexingProgressListener() {
            @Override
            public void onIndexingStarted(int totalFiles) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    ViewIndexingProgressCardBinding cardBinding = chromeViews.getOrInflateIndexingCard();
                    View card = cardBinding.getRoot();
                    card.removeCallbacks(hideIndexingCardRunnable);
                    card.animate().cancel();
                    updateIndexingCardMargin();

                    cardBinding.ivIndexingIcon.animate().cancel();
                    cardBinding.ivIndexingIcon.setRotation(0f);
                    cardBinding.ivIndexingIcon.setImageResource(R.drawable.ic_arrows_rotate);
                    cardBinding.ivIndexingIcon.setColorFilter(
                            ContextCompat.getColor(activity, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_primary));
                    cardBinding.ivIndexingIcon.animate()
                            .rotationBy(360f * 1000f)
                            .setDuration(1000L * 1000L)
                            .setInterpolator(new LinearInterpolator())
                            .start();
                    cardBinding.tvIndexingTitle.setText(R.string.vcode_indexing_in_progress);
                    if (cardBinding.tvIndexingPercentage != null) {
                        cardBinding.tvIndexingPercentage.setText(
                                String.format(activity.getString(R.string.vcode_indexing_percent_format), 0));
                    }
                    if (card.getVisibility() != View.VISIBLE) {
                        card.setAlpha(0f);
                        card.setVisibility(View.VISIBLE);
                        card.post(() -> {
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            card.setTranslationY(getIndexingCardOffscreenTranslationY());
                            card.animate().alpha(1f).translationY(0f).setDuration(350)
                                    .setInterpolator(new DecelerateInterpolator(1.5f)).start();
                        });
                    } else {
                        card.animate().alpha(1f).translationY(0f).setDuration(200).start();
                    }
                });
            }

            @Override
            public void onIndexingProgress(int processedFiles, int totalFiles, String currentFileName) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    ViewIndexingProgressCardBinding cardBinding = chromeViews.getIndexingCardIfInflated();
                    if (activity.isFinishing() || activity.isDestroyed() || cardBinding == null) return;
                    int percent = totalFiles > 0 ? Math.min(99, Math.max(0, (int) ((processedFiles * 100f) / totalFiles))) : 0;
                    if (cardBinding.tvIndexingPercentage != null) {
                        cardBinding.tvIndexingPercentage.setText(
                                String.format(activity.getString(R.string.vcode_indexing_percent_format), percent));
                    }
                });
            }

            @Override
            public void onIndexingCompleted(int totalIndexedSymbols, long durationMs) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    ViewIndexingProgressCardBinding cardBinding = chromeViews.getIndexingCardIfInflated();
                    if (activity.isFinishing() || activity.isDestroyed() || cardBinding == null) return;
                    cardBinding.ivIndexingIcon.animate().cancel();
                    cardBinding.ivIndexingIcon.setRotation(0f);
                    cardBinding.ivIndexingIcon.setImageResource(R.drawable.ic_check);
                    cardBinding.ivIndexingIcon.setColorFilter(
                            ContextCompat.getColor(activity, com.cocode.vcode.ide.editor.ui.R.color.vcode_accent_success));
                    if (cardBinding.tvIndexingPercentage != null) {
                        cardBinding.tvIndexingPercentage.setText(
                                String.format(activity.getString(R.string.vcode_indexing_percent_format), 100));
                    }
                    cardBinding.getRoot().removeCallbacks(hideIndexingCardRunnable);
                    cardBinding.getRoot().postDelayed(hideIndexingCardRunnable, 1000L);
                });
            }

            @Override
            public void onIndexingError(Throwable error) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    ViewIndexingProgressCardBinding cardBinding = chromeViews.getIndexingCardIfInflated();
                    if (activity.isFinishing() || activity.isDestroyed() || cardBinding == null) return;
                    cardBinding.ivIndexingIcon.animate().cancel();
                    cardBinding.ivIndexingIcon.setRotation(0f);
                    cardBinding.getRoot().removeCallbacks(hideIndexingCardRunnable);
                    cardBinding.getRoot().postDelayed(hideIndexingCardRunnable, 1500L);
                });
            }
        };
        WorkspaceIndex.getInstance().addProgressListener(indexingProgressListener);
    }

    void dispose() {
        if (indexingProgressListener != null) {
            WorkspaceIndex.getInstance().removeProgressListener(indexingProgressListener);
            indexingProgressListener = null;
        }
        ViewIndexingProgressCardBinding cardBinding = chromeViews.getIndexingCardIfInflated();
        if (cardBinding != null) {
            cardBinding.getRoot().removeCallbacks(hideIndexingCardRunnable);
        }
    }
}
