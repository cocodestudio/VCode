package com.cocode.vcode.ide.ui.editor;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.databinding.ActivityEditorBinding;
import com.cocode.vcode.ide.ui.editor.helper.EditorPreviewHelper;
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.IFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.ViewerManager;
import com.cocode.vcode.ide.ui.util.FileIconHelper;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.LocalWebServer;
import com.cocode.vcode.ide.views.BreadcrumbView;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.DiagnosticBar;
import com.cocode.vcode.ide.views.QuickSymbolBar;
import com.cocode.vcode.ide.views.editor.WorkspaceResourceExecutor;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Coordinates the active file viewer, toolbar/diagnostic/breadcrumb chrome,
 * tab switching, read-only toggles, and preview execution inside {@link EditorActivity}.
 */
final class EditorViewerCoordinator {

    private final EditorActivity activity;
    private final ActivityEditorBinding binding;
    private final EditorChromeViews chromeViews;
    private final EditorViewModel viewModel;
    private final ViewerManager viewerManager;
    private final WorkspaceDialogRouter dialogRouter;

    private IFileViewer activeViewer;
    private LocalWebServer localWebServer;
    private boolean isReadOnly = false;
    private WeakReference<CodeEditText> diagnosticEditorRef;
    private final Runnable diagnosticQuickFixListener = this::updateCursorQuickFixCount;
    private BreadcrumbDropdownPopup breadcrumbDropdown;
    private List<BreadcrumbView.BreadcrumbSymbol> latestBreadcrumbSymbols = Collections.emptyList();
    private boolean breadcrumbListenersWired = false;

    EditorViewerCoordinator(@NonNull EditorActivity activity,
                            @NonNull ActivityEditorBinding binding,
                            @NonNull EditorChromeViews chromeViews,
                            @NonNull EditorViewModel viewModel,
                            @NonNull ViewerManager viewerManager,
                            @NonNull WorkspaceDialogRouter dialogRouter) {
        this.activity = activity;
        this.binding = binding;
        this.chromeViews = chromeViews;
        this.viewModel = viewModel;
        this.viewerManager = viewerManager;
        this.dialogRouter = dialogRouter;
    }

    @Nullable IFileViewer getActiveViewer() { return activeViewer; }
    @Nullable CodeEditText getActiveCodeEditor() { return activeViewer != null ? activeViewer.getCodeEditor() : null; }
    @Nullable LocalWebServer getLocalWebServer() { return localWebServer; }
    boolean isReadOnly() { return isReadOnly; }

    void switchToTab(int index) {
        dismissBreadcrumbDropdown();
        View currentFocus = activity.getCurrentFocus();
        if (currentFocus != null) {
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(currentFocus.getWindowToken(), 0);
            currentFocus.clearFocus();
        }
        CodeEditText activeEditor = getActiveCodeEditor();
        if (activeEditor != null) activeEditor.dismissSignatureHint();
        if (activeViewer instanceof CodeFileViewer) {
            ((CodeFileViewer) activeViewer).flushContentToViewModel();
            viewModel.saveActiveFileImmediately();
            viewModel.triggerAutoSave();
        }
        viewModel.syncAllOpenFilesToIndex();
        viewModel.validateOpenFilesWithDisk();
        viewModel.setActiveTab(index);
        binding.viewerContainer.post(() -> {
            CodeEditText newEditor = getActiveCodeEditor();
            if (newEditor != null) newEditor.requestFocus();
        });
    }

    void handleTabClose(int index) {
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        if (files == null || index < 0 || index >= files.size()) return;
        if (activeViewer instanceof CodeFileViewer) ((CodeFileViewer) activeViewer).flushContentToViewModel();
        viewModel.syncAllOpenFilesToIndex();

        EditorFile file = files.get(index);
        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        boolean confirm = settings == null || settings.confirmOnTabClose;
        Runnable doClose = () -> {
            viewerManager.destroyViewer(file.getId());
            viewModel.closeFile(index);
            if (!file.isBinaryAsset() && file.getFile() != null) {
                WorkspaceIndex.getInstance().revertToDisk(file.getFile());
            }
        };
        if (file.isDirty() && confirm) dialogRouter.showSingleFileUnsavedDialog(file, index, doClose);
        else doClose.run();
    }

    void handleRunAction() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
        }
        localWebServer = EditorPreviewHelper.handleRunAction(
                activity, viewModel, localWebServer, createPreviewCallbacks(),
                () -> {
                    binding.btnRun.setImageResource(R.drawable.ic_play);
                    binding.ivViewPreview.setVisibility(View.GONE);
                    chromeViews.syncFindReplacePreviewStacking();
                },
                () -> {
                    binding.btnRun.setImageResource(R.drawable.ic_stop);
                    binding.ivViewPreview.setVisibility(View.VISIBLE);
                    chromeViews.syncFindReplacePreviewStacking();
                });
    }

    void toggleInlinePreview() {
        EditorPreviewHelper.toggleInlinePreview(viewModel, createPreviewCallbacks());
    }

    void executeActiveFilePreviewIntent() {
        EditorPreviewHelper.executeActiveFilePreviewIntent(activity, viewModel, localWebServer);
    }

    private EditorPreviewHelper.PreviewCallbacks createPreviewCallbacks() {
        return new EditorPreviewHelper.PreviewCallbacks() {
            @Override public void updateToolbarVisibility() { EditorViewerCoordinator.this.updateToolbarVisibility(); }
            @Override public void executeActiveFilePreviewIntent() { EditorViewerCoordinator.this.executeActiveFilePreviewIntent(); }
            @Override public void updateActiveViewer(EditorFile file, boolean isPreview) { EditorViewerCoordinator.this.updateActiveViewer(file, isPreview); }
        };
    }

    void updateToolbarVisibility() {
        boolean isServerRunning = localWebServer != null && localWebServer.isRunning();
        Integer activeIdx = viewModel.getActiveTabIndex().getValue();
        int activeIndex = activeIdx != null ? activeIdx : -1;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        boolean hasOpenFile = files != null && activeIndex >= 0 && activeIndex < files.size();
        boolean isActiveHtml = false;
        if (hasOpenFile) {
            EditorFile activeFile = files.get(activeIndex);
            isActiveHtml = LanguageHub.getInstance().isEmbeddedHost(activeFile.getFileType());
            binding.btnUndo.setVisibility(View.VISIBLE);
            binding.btnRedo.setVisibility(View.VISIBLE);
            binding.btnUndo.setEnabled(!isReadOnly);
            binding.btnRedo.setEnabled(!isReadOnly);
            float editAlpha = isReadOnly ? 0.38f : 1f;
            binding.btnUndo.setAlpha(editAlpha);
            binding.btnRedo.setAlpha(editAlpha);
            AppSettings settings = viewModel.getSettingsLiveData().getValue();
            binding.btnSaveCurrent.setVisibility(settings != null && settings.autoSave ? View.GONE : View.VISIBLE);
        } else {
            binding.btnUndo.setVisibility(View.GONE);
            binding.btnRedo.setVisibility(View.GONE);
            binding.btnSaveCurrent.setVisibility(View.GONE);
        }
        binding.btnRun.setVisibility((isServerRunning || isActiveHtml) ? View.VISIBLE : View.GONE);
    }

    void updateQuickSymbolBarVisibility() {
        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        boolean shouldShow = (settings == null || settings.showQuickSymbolBar) && !isReadOnly;
        CodeEditText editor = getActiveCodeEditor();
        if (shouldShow && editor != null) {
            QuickSymbolBar bar = chromeViews.getOrInflateQuickSymbolBar();
            bar.setVisibility(View.VISIBLE);
            bar.bindEditor(editor);
        } else {
            chromeViews.hideQuickSymbolBarIfInflated();
        }
    }

    void updateDiagnosticBarVisibility() {
        AppSettings currentSettings = viewModel.getSettingsLiveData().getValue();
        if (currentSettings != null && !currentSettings.enableDiagnostics) {
            chromeViews.hideDiagnosticBarIfInflated();
            bindDiagnosticEditor(null);
            return;
        }
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer idx = viewModel.getActiveTabIndex().getValue();
        if (files == null || idx == null || idx < 0 || idx >= files.size()
                || !(activeViewer instanceof CodeFileViewer) || getActiveCodeEditor() == null) {
            chromeViews.hideDiagnosticBarIfInflated();
            bindDiagnosticEditor(null);
            return;
        }
        EditorFile activeFile = files.get(idx);
        if (activeFile == null || !LanguageHub.getInstance().supportsDiagnostics(activeFile.getFileType())) {
            chromeViews.hideDiagnosticBarIfInflated();
            bindDiagnosticEditor(null);
            return;
        }
        CodeEditText editor = getActiveCodeEditor();
        boolean isEmpty = editor != null ? editor.length() == 0
                : (activeFile.getContent() == null || activeFile.getContent().trim().isEmpty());
        if (isEmpty) {
            chromeViews.hideDiagnosticBarIfInflated();
            bindDiagnosticEditor(null);
            return;
        }
        int[] counts = viewModel.getActiveFileDiagnostics().getValue();
        // Keep the ViewStub uninflated when diagnostics are clean or pending until a real problem or explicit loading indicator needs display.
        DiagnosticBar bar = chromeViews.getOrInflateDiagnosticBar();
        bar.setVisibility(View.VISIBLE);
        if (counts != null) bar.update(counts[0], counts[1], counts[2]);
        else bar.setLoading();
        bindDiagnosticEditor(editor);
        updateCursorQuickFixCount();
    }

    private void bindDiagnosticEditor(@Nullable CodeEditText editor) {
        CodeEditText oldEditor = diagnosticEditorRef != null ? diagnosticEditorRef.get() : null;
        if (oldEditor == editor) return;
        if (oldEditor != null) {
            oldEditor.removeCursorChangeListener(diagnosticQuickFixListener);
            oldEditor.removeDiagnosticsChangeListener(diagnosticQuickFixListener);
        }
        diagnosticEditorRef = editor != null ? new WeakReference<>(editor) : null;
        if (editor != null) {
            editor.addCursorChangeListener(diagnosticQuickFixListener);
            editor.addDiagnosticsChangeListener(diagnosticQuickFixListener);
        }
    }

    void updateCursorQuickFixCount() {
        DiagnosticBar bar = chromeViews.getDiagnosticBarIfInflated();
        if (bar == null) return;
        CodeEditText editor = getActiveCodeEditor();
        if (editor == null || bar.getVisibility() != View.VISIBLE) {
            bar.updateCursorQuickFixes(0);
            return;
        }
        List<Problem> problems = editor.getProblemsAtCursor();
        int fixCount = 0;
        for (Problem p : problems) {
            if (LspEditorBridge.hasCodeActionsForProblem(p, editor)) {
                fixCount++;
            }
        }
        bar.updateCursorQuickFixes(fixCount);
    }

    void updateBreadcrumbVisibility() {
        wireBreadcrumbListeners();
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer index = viewModel.getActiveTabIndex().getValue();
        if (files != null && !files.isEmpty() && index != null && index >= 0 && index < files.size()) {
            EditorFile activeFile = files.get(index);
            if (activeFile.getFileType() == FileType.API_TESTER || activeFile.getFileType() == FileType.TERMINAL) {
                dismissBreadcrumbDropdown();
                binding.breadcrumb.setVisibility(View.GONE);
            } else {
                binding.breadcrumb.setVisibility(View.VISIBLE);
                binding.breadcrumb.setHideRootPath(viewModel.isExternalSingleFileMode());
                binding.breadcrumb.updateBasePath(viewModel.getProjectName(), activeFile.getRelativePath(viewModel.getProjectRoot()));
            }
        } else {
            dismissBreadcrumbDropdown();
            binding.breadcrumb.setVisibility(View.GONE);
        }
    }

    void updateActiveViewer(EditorFile activeFile, boolean isPreview) {
        IFileViewer targetViewer = viewerManager.getOrCreateViewer(activity, activeFile, isPreview);
        if (activeViewer == targetViewer) {
            wireWorkspaceResourceExecutor();
            updateQuickSymbolBarVisibility();
            applyReadOnlyState();
            updateDiagnosticBarVisibility();
            return;
        }
        if (activeViewer != null) {
            activeViewer.flushContentToViewModel();
            activeViewer.onPause();
        }
        activeViewer = targetViewer;
        View viewerView = activeViewer.getView(activity, binding.viewerContainer);
        if (viewerView.getParent() == null) binding.viewerContainer.addView(viewerView);
        for (int i = 0; i < binding.viewerContainer.getChildCount(); i++) {
            View child = binding.viewerContainer.getChildAt(i);
            child.setVisibility(child == viewerView ? View.VISIBLE : View.GONE);
        }
        activeViewer.bindFile(activeFile, viewModel);
        activeViewer.onResume();
        wireWorkspaceResourceExecutor();
        updateQuickSymbolBarVisibility();
        applyReadOnlyState();

        FileType type = activeFile.getFileType();
        if (LanguageHub.getInstance().supportsInlinePreview(type)) {
            binding.ivTogglePreview.setVisibility(View.VISIBLE);
            binding.ivTogglePreview.setImageResource(isPreview ? com.cocode.vcode.ide.editor.ui.R.drawable.ic_code
                    : FileIconHelper.getPreviewIconResId(LanguageHub.getInstance().getPreviewKind(type)));
        } else {
            binding.ivTogglePreview.setVisibility(View.GONE);
        }
        chromeViews.syncFindReplacePreviewStacking();
        if (activeViewer instanceof CodeFileViewer) {
            FloatingFindReplaceView findView = chromeViews.getFindReplaceViewIfCreated();
            if (findView != null && findView.isActive()) {
                findView.setEditor(getActiveCodeEditor());
            }
        } else {
            chromeViews.closeFindReplaceIfActive();
        }
        dialogRouter.updateIndexingCardMargin();
        updateDiagnosticBarVisibility();
    }

    private void wireWorkspaceResourceExecutor() {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText != null) {
            codeEditText.setWorkspaceResourceExecutor(operations ->
                    WorkspaceResourceExecutor.executeSafely(
                            operations,
                            viewModel.getProjectRoot(),
                            viewModel::refreshFileTree));
        }
    }

    void toggleReadOnly() {
        if (getActiveCodeEditor() == null) return;
        isReadOnly = !isReadOnly;
        applyReadOnlyState();
        Toast.makeText(activity, isReadOnly ? R.string.vcode_read_only_enabled : R.string.vcode_read_only_disabled,
                Toast.LENGTH_SHORT).show();
    }

    void applyReadOnlyState() {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText == null) return;
        // Keep editor focusable so arrow navigation, selection, and Copy continue to work.
        codeEditText.setReadOnly(isReadOnly);
        if (isReadOnly) {
            UiUtils.hideKeyboard(activity);
        }
        FloatingFindReplaceView findView = chromeViews.getFindReplaceViewIfCreated();
        if (findView != null) {
            findView.setReadOnly(isReadOnly);
        }
        updateQuickSymbolBarVisibility();
        updateToolbarVisibility();
    }

    void showFindReplaceBar() {
        openFindReplace(false, true);
    }

    void openFindReplace(boolean replaceMode, boolean toggleIfExpanded) {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText == null) return;
        FloatingFindReplaceView findView = chromeViews.getOrCreateFindReplaceView();
        findView.setOnBeforeExpand(() -> {
            dismissEditorPopups();
            return kotlin.Unit.INSTANCE;
        });
        findView.setEditor(codeEditText);
        findView.setReadOnly(isReadOnly);
        if (toggleIfExpanded && findView.isExpanded() && !replaceMode) {
            findView.close();
            return;
        }
        String selectedText = null;
        int selStart = codeEditText.getSelectionStart();
        int selEnd = codeEditText.getSelectionEnd();
        if (selStart >= 0 && selEnd > selStart && codeEditText.getText() != null) {
            CharSequence slice = codeEditText.getText().subSequence(selStart, selEnd);
            String candidate = slice.toString();
            if (!candidate.contains("\n") && candidate.length() <= 120) {
                selectedText = candidate;
            }
        }
        if (replaceMode) {
            findView.openReplace(selectedText);
        } else {
            findView.openFind(selectedText);
        }
    }

    void saveCurrentEditorState() {
        if (activeViewer instanceof CodeFileViewer) {
            CodeFileViewer cfv = (CodeFileViewer) activeViewer;
            cfv.flushContentToViewModel();
            if (cfv.isPositionRestoring()) return;
        }
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText != null && !codeEditText.isSettingText()) {
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            Integer activeIndex = viewModel.getActiveTabIndex().getValue();
            if (files != null && activeIndex != null && activeIndex >= 0 && activeIndex < files.size()) {
                EditorFile activeFile = files.get(activeIndex);
                if (!activeFile.isBinaryAsset() && codeEditText.getTag() != null
                        && codeEditText.getTag().equals(activeFile.getId())) {
                    viewModel.updateActiveFileState(codeEditText.getSelectionStart(), codeEditText.getScrollY());
                }
            }
        }
    }

    void jumpToPosition(int line, int column) {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText != null) codeEditText.goToPosition(line, column);
    }

    void jumpToPosition(File file, int line, int column) {
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();
        List<EditorFile> openFiles = viewModel.getOpenFiles().getValue();
        boolean isAlreadyActive = false;
        if (file != null && activeIndex != null && activeIndex >= 0 && openFiles != null && activeIndex < openFiles.size()) {
            File activeFile = openFiles.get(activeIndex).getFile();
            if (activeFile != null && activeFile.equals(file)) isAlreadyActive = true;
        }
        if (isAlreadyActive) jumpToPosition(line, column);
        else if (file != null) {
            viewModel.openFile(file);
            binding.viewerContainer.postDelayed(() -> jumpToPosition(line, column), 300);
        }
    }

    void reportBreadcrumbSymbols(@Nullable File file, List<BreadcrumbView.BreadcrumbSymbol> symbols) {
        if (file == null) return;
        wireBreadcrumbListeners();
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer index = viewModel.getActiveTabIndex().getValue();
        if (files == null || index == null || index < 0 || index >= files.size()) return;
        EditorFile activeFile = files.get(index);
        if (activeFile == null || activeFile.getFile() == null || !FileUtils.isSameFile(activeFile.getFile(), file)) return;
        if (activeFile.getFileType() == FileType.API_TESTER || activeFile.getFileType() == FileType.TERMINAL) {
            dismissBreadcrumbDropdown();
            binding.breadcrumb.setVisibility(View.GONE);
            return;
        }
        latestBreadcrumbSymbols = symbols != null ? symbols : Collections.emptyList();
        binding.breadcrumb.setVisibility(View.VISIBLE);
        binding.breadcrumb.setHideRootPath(viewModel.isExternalSingleFileMode());
        binding.breadcrumb.setPathAndSymbols(viewModel.getProjectName(),
                activeFile.getRelativePath(viewModel.getProjectRoot()), symbols, null);
    }

    private void wireBreadcrumbListeners() {
        if (breadcrumbListenersWired) return;
        breadcrumbListenersWired = true;
        binding.breadcrumb.setOnPathSegmentClickListener((anchorView, segmentType, relativePath, displayName) -> {
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            Integer index = viewModel.getActiveTabIndex().getValue();
            File activeFile = (files != null && index != null && index >= 0 && index < files.size())
                    ? files.get(index).getFile()
                    : null;
            Set<File> openFiles = new HashSet<>();
            if (files != null) {
                for (EditorFile ef : files) {
                    if (ef != null && ef.getFile() != null) {
                        openFiles.add(ef.getFile());
                    }
                }
            }
            CodeFileViewer codeViewer = (activeViewer instanceof CodeFileViewer) ? (CodeFileViewer) activeViewer : null;
            if (viewModel.isExternalSingleFileMode()) {
                if (codeViewer != null) {
                    ensureBreadcrumbDropdown().showForSymbol(
                            anchorView,
                            codeViewer,
                            latestBreadcrumbSymbols,
                            -1,
                            offset -> {
                                jumpToSymbolOffset(offset);
                                return kotlin.Unit.INSTANCE;
                            }
                    );
                }
                return;
            }
            ensureBreadcrumbDropdown().showForPath(
                    anchorView,
                    segmentType,
                    relativePath,
                    viewModel.getProjectRoot(),
                    viewModel.getProjectName(),
                    activeFile,
                    openFiles,
                    codeViewer,
                    openedFile -> {
                        viewModel.openFile(openedFile);
                        return kotlin.Unit.INSTANCE;
                    },
                    offset -> {
                        jumpToSymbolOffset(offset);
                        return kotlin.Unit.INSTANCE;
                    }
            );
        });
        binding.breadcrumb.setOnPathSegmentLongClickListener((segmentType, relativePath, displayName) -> {
            String pathToCopy = (relativePath != null && !relativePath.isEmpty())
                    ? relativePath
                    : (displayName != null ? displayName : viewModel.getProjectName());
            if (pathToCopy != null && !pathToCopy.isEmpty()) {
                ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("path", pathToCopy));
                    Toast.makeText(activity, R.string.vcode_path_copied_to_clipboard, Toast.LENGTH_SHORT).show();
                }
            }
        });
        binding.breadcrumb.setOnSymbolClickListener((anchorView, symbol, symbolIndex) -> {
            if (activeViewer instanceof CodeFileViewer) {
                ensureBreadcrumbDropdown().showForSymbol(
                        anchorView,
                        (CodeFileViewer) activeViewer,
                        latestBreadcrumbSymbols,
                        symbolIndex,
                        offset -> {
                            jumpToSymbolOffset(offset);
                            return kotlin.Unit.INSTANCE;
                        }
                );
            } else {
                jumpToSymbolOffset(symbol.getSelectionStartOffset());
            }
        });
        binding.breadcrumb.setOnSymbolLongClickListener(symbol ->
                jumpToSymbolOffset(symbol.getSelectionStartOffset()));
    }

    private BreadcrumbDropdownPopup ensureBreadcrumbDropdown() {
        if (breadcrumbDropdown == null) {
            breadcrumbDropdown = new BreadcrumbDropdownPopup(
                    activity,
                    binding.breadcrumb,
                    () -> {
                        dismissEditorPopups();
                        return kotlin.Unit.INSTANCE;
                    });
        }
        return breadcrumbDropdown;
    }

    public void dismissEditorPopups() {
        if (activeViewer != null) {
            activeViewer.dismissAllPopups();
        }
        dialogRouter.dismissQuickFixPopup();
    }

    void dismissBreadcrumbDropdown() {
        if (breadcrumbDropdown != null) {
            breadcrumbDropdown.dismiss();
        }
    }

    private void jumpToSymbolOffset(int offset) {
        if (activeViewer instanceof CodeFileViewer) {
            CodeEditText editor = ((CodeFileViewer) activeViewer).getCodeEditor();
            if (editor != null) {
                int clamped = Math.max(0, Math.min(offset, editor.length()));
                editor.setSelection(clamped);
                editor.ensureCursorVisible();
                editor.requestFocus();
            }
        }
    }

    void stopWebServer() {
        if (localWebServer != null) localWebServer.stop();
    }
}
