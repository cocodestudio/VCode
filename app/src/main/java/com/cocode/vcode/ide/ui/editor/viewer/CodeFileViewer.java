package com.cocode.vcode.ide.ui.editor.viewer;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.app.AppCompatActivity;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.OffsetIndexCache;
import com.cocode.vcode.ide.core.lsp.model.DocumentSymbol;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.SymbolKind;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.Callback;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.git.model.ConflictBlock;
import com.cocode.vcode.ide.git.model.ConflictReplacement;
import com.cocode.vcode.ide.git.model.GitLineChange;
import com.cocode.vcode.ide.ui.editor.EditorViewModel;
import com.cocode.vcode.ide.ui.editor.InlineConflictBarView;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.views.BreadcrumbView;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.CodeEditorLayout;
import com.cocode.vcode.ide.views.LineNumberView;
import com.cocode.vcode.ide.views.editor.GutterDiffMarker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;


/**
 * Primary code file viewer tab component wrapping the CodeEditText editor.
 */
public class CodeFileViewer implements IFileViewer {

    private static final long BREADCRUMB_CACHE_HIT_DEBOUNCE_MS = 40L;
    private static final long BREADCRUMB_PARSE_DEBOUNCE_MS = 160L;
    private static final long GUTTER_GIT_DEBOUNCE_MS = 350L;

    private final Handler jsonValidationHandler = new Handler(Looper.getMainLooper());
    private final Handler breadcrumbHandler = new Handler(Looper.getMainLooper());
    private final Handler gitGutterHandler = new Handler(Looper.getMainLooper());
    private final LspEditorBridge lspBridge = new LspEditorBridge();
    private final Runnable autoSaveValidationRunnable = this::performAutoSaveAndSnapshot;
    private final Runnable breadcrumbRunnable = this::resolveBreadcrumbSymbols;
    private final Runnable gitGutterRunnable = this::refreshGutterAndConflicts;
    private final Runnable cursorChangeListener = this::onCursorMovedDebounced;
    private FrameLayout viewContainer;
    private InlineConflictBarView conflictBar;
    private CodeEditorLayout editorLayout;
    private CodeEditText codeEditText;
    private EditorFile currentFile;
    private EditorViewModel viewModel;
    private IEditorCallback editorCallback;
    private boolean isPositionRestoring = false;
    private List<ConflictBlock> activeConflictBlocks = Collections.emptyList();
    private int activeConflictIndex = 0;

    private String cachedSymbolUri;
    private long cachedSymbolDocVersion = -1L;
    private OffsetIndexCache cachedOffsetIndexCache;
    private List<DocumentSymbol> cachedRootSymbols = Collections.emptyList();
    private CancellationToken activeSymbolToken;

    public boolean isPositionRestoring() {
        return isPositionRestoring;
    }

    public void flushContentToViewModel() {
        if (currentFile != null && codeEditText != null) {
            // Prevent flushing during async text load or position restoration to avoid
            // overwriting the data model with uninitialized (0, 0) coordinates.
            if (codeEditText.isSettingText() || isPositionRestoring) {
                return;
            }
            currentFile.setContent(codeEditText.getTextAsString());
            if (codeEditText.getContent() != null) {
                currentFile.setLineEnding(codeEditText.getContent().getLineEnding());
            }
            currentFile.setCursorPosition(codeEditText.getSelectionStart());
            currentFile.setSelectionEnd(codeEditText.hasSelection() ? codeEditText.getSelectionEnd() : -1);
            currentFile.setScrollX(codeEditText.getScrollX());
            currentFile.setScrollY(codeEditText.getScrollY());
            currentFile.setCollapsedFoldStartLines(codeEditText.getCollapsedStartLinesSnapshot());
        }
    }

    @Override
    public View getView(Context context, ViewGroup parent) {
        if (editorLayout == null) {
            // Outer FrameLayout — holds the editor + the floating selection toolbar
            FrameLayout container = new FrameLayout(context);
            container.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout verticalStack = new LinearLayout(context);
            verticalStack.setOrientation(LinearLayout.VERTICAL);
            verticalStack.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));

            conflictBar = new InlineConflictBarView(context);
            conflictBar.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            conflictBar.setListener(new InlineConflictBarView.Listener() {
                @Override
                public void onNavigatePrevious() {
                    navigateConflict(-1);
                }

                @Override
                public void onNavigateNext() {
                    navigateConflict(1);
                }

                @Override
                public void onResolve(@NonNull GitRepository.ConflictStrategy strategy) {
                    resolveActiveConflictBlock(strategy);
                }
            });
            verticalStack.addView(conflictBar);

            editorLayout = new CodeEditorLayout(context);
            editorLayout.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f));
            verticalStack.addView(editorLayout);

            container.addView(verticalStack);

            this.viewContainer = container;
            codeEditText = editorLayout.getCodeEditText();
            codeEditText.addCursorChangeListener(cursorChangeListener);
            codeEditText.addContentChangeListener(() -> {
                if (currentFile != null && viewModel != null) {
                    if (!currentFile.isDirty()) {
                        currentFile.setDirty(true);
                        viewModel.notifyFileDirtyStatusChanged();
                    }
                    validateCodeIfRequired();
                }
                onCursorMovedDebounced();
            });
            codeEditText.addTextLoadListener(isLoading -> {
                if (viewModel != null) {
                    viewModel.setEditorLoading(isLoading);
                }
            });
            codeEditText.setOnProblemRemovedListener(p -> {
                if (viewModel != null) {
                    viewModel.removeProblem(p);
                }
            });
            codeEditText.setOnExternalReloadListener(newContent -> {
                if (currentFile != null) {
                    currentFile.setContent(newContent);
                    currentFile.markSaved();
                    File diskFile = currentFile.getFile();
                    if (diskFile != null && diskFile.exists()) {
                        currentFile.setLastDiskModified(diskFile.lastModified());
                        currentFile.setLastDiskSize(diskFile.length());
                    }
                    if (viewModel != null) {
                        viewModel.notifyFileDirtyStatusChanged();
                    }
                    validateCodeIfRequired();
                }
            });

            if (context instanceof IEditorCallback) {
                editorCallback = (IEditorCallback) context;
                lspBridge.setEditorCallback(editorCallback);
            }

            // Attach LSP bridge now that the editor view exists.
            // setFile() will be called in bindFile() once a file is known.
            lspBridge.attach(codeEditText);
            if (editorLayout.getLspNavigationToolbar() != null) {
                editorLayout.getLspNavigationToolbar().bindBridge(lspBridge);
                editorLayout.getLspNavigationToolbar().setNavigationListener(new com.cocode.vcode.ide.views.LspNavigationToolbar.NavigationListener() {
                    @Override
                    public void onNavigate(com.cocode.vcode.ide.core.lsp.model.LspLocation loc) {
                        if (editorCallback != null) editorCallback.navigateToLocation(loc);
                    }

                    @Override
                    public void onShowReferences(java.util.List<com.cocode.vcode.ide.core.lsp.model.LspLocation> refs) {
                        if (editorCallback != null) editorCallback.showReferences(refs);
                    }

                    @Override
                    public void onRenameSymbol(String newName, java.util.List<com.cocode.vcode.ide.core.lsp.model.LspLocation> locations) {
                        editorLayout.onRenameSymbol(newName, locations);
                    }

                    @Override
                    public void onRequestSymbolRename(String currentName, List<LspLocation> locations) {
                        Context ctx = editorLayout.getContext();
                        if (ctx instanceof AppCompatActivity) {
                            UnifiedInputPresets.showRename(
                                    ((AppCompatActivity) ctx).getSupportFragmentManager(),
                                    ctx,
                                    UnifiedInputPresets.RenameType.SYMBOL,
                                    currentName,
                                    newName -> editorLayout.onRenameSymbol(newName, locations)
                            );
                        }
                    }
                });
            }
        }
        return viewContainer;
    }


    @Override
    public void bindFile(EditorFile file, EditorViewModel viewModel) {
        if (codeEditText != null && currentFile != null && currentFile != file) {
            // Flush the PREVIOUS file's state before switching to a different file.
            // Guard: only flush when switching to a DIFFERENT file.
            // Flushing when re-binding the same file (e.g., background load notification)
            // would overwrite the model with stale/empty editor content.
            flushContentToViewModel();
        }

        if (file == null) return;
        boolean isDifferentFile = (this.currentFile != file);
        if (isDifferentFile) {
            invalidateSymbolCache();
        }
        this.currentFile = file;
        this.viewModel = viewModel;

        if (codeEditText == null) return;

        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        applySettings(settings);

        codeEditText.setTag(file.getId());
        codeEditText.setCurrentFile(file.getFile());
        codeEditText.setFileType(file.getFileType());

        // Notify LSP bridge of the file that is now open so it can start indexing
        // and schedule an initial diagnostic pass.
        if (file.getFile() != null && !file.isBinaryAsset()) {
            lspBridge.setFile(file.getFile());
        }

        if (!file.isContentLoaded() && !file.isVirtual() && !file.isBinaryAsset()) {
            // Content was never successfully read (e.g. read failed during session restore).
            // Show an empty editor immediately, then load from disk async and push the
            // content back to the UI once ready. This prevents the editor staying blank.
            codeEditText.setText("");
            final EditorFile capturedFile = file;
            final CodeEditText capturedEditor = codeEditText;
            ExecutorProvider.getInstance().runOnIo(() -> {
                try {
                    String content = com.cocode.vcode.ide.utils.FileUtils.readFile(capturedFile.getFile());
                    capturedFile.setContent(content);
                    capturedFile.markSaved();
                    if (capturedFile.getFile() != null) {
                        capturedFile.setLastDiskModified(capturedFile.getFile().lastModified());
                        capturedFile.setLastDiskSize(capturedFile.getFile().length());
                    }
                    capturedFile.setContentLoaded(true);
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        // Only apply if this viewer is still bound to the same file.
                        if (currentFile == capturedFile && capturedEditor == codeEditText) {
                            capturedEditor.addTextLoadListener(new CodeEditText.OnTextLoadListener() {
                                @Override
                                public void onTextLoadStateChanged(boolean isLoading) {
                                    if (!isLoading) {
                                        capturedEditor.removeTextLoadListener(this);
                                        if (currentFile != capturedFile) return;
                                        restoreEditorPosition(capturedEditor, capturedFile);
                                        validateCodeIfRequired();
                                        onCursorMovedDebounced();
                                    }
                                }
                            });
                            capturedEditor.setText(content);
                            capturedEditor.restoreCollapsedStartLines(capturedFile.getCollapsedFoldStartLines());
                        }
                    });
                } catch (Exception ignored) {
                    // If we still can't read, leave editor empty — user can see the file
                    // is missing and act accordingly.
                }
            });
            return;
        }

        // Only set text if it's different to prevent resetting cursor.
        //
        // EXCEPTION: if a load is still in flight (isSettingText()), we must NOT take the
        // "already matches, skip setText()" shortcut below even when the buffer's current
        // text happens to equal this file's content. That in-flight load belongs to some
        // OTHER file (e.g. from a rapid A -> B -> A switch) and, if left unaddressed, will
        // still apply itself into the buffer once it completes — silently swapping the
        // visible editor content to the wrong file's text even though currentFile is
        // correct. Calling setText() here bumps the load token and invalidates that stale
        // load so only content for the file we're actually bound to can ever land.
        String currentText = codeEditText.getText() != null ? codeEditText.getText().toString() : "";
        if (!currentText.equals(file.getContent()) || codeEditText.isSettingText()) {
            isPositionRestoring = true;
            codeEditText.addTextLoadListener(new CodeEditText.OnTextLoadListener() {
                @Override
                public void onTextLoadStateChanged(boolean isLoading) {
                    if (!isLoading) {
                        codeEditText.removeTextLoadListener(this);
                        if (currentFile != file) {
                            isPositionRestoring = false;
                            return;
                        }
                        restoreEditorPosition(codeEditText, file);
                        codeEditText.post(() -> {
                            codeEditText.ensureCursorVisible();
                            isPositionRestoring = false;
                            onCursorMovedDebounced();
                        });
                    }
                }
            });
            codeEditText.setText(file.getContent());
            codeEditText.restoreCollapsedStartLines(file.getCollapsedFoldStartLines());
        } else {
            // Text is identical, so no async load is triggered.
            // Restore scroll/cursor position if switching from another file OR if viewport/cursor
            // is not yet aligned to the file's saved position (e.g. after container became visible).
            if (isDifferentFile) {
                codeEditText.restoreCollapsedStartLines(file.getCollapsedFoldStartLines());
            }
            if (isDifferentFile || codeEditText.getScrollY() != file.getScrollY()
                    || codeEditText.getScrollX() != file.getScrollX()
                    || codeEditText.getSelectionStart() != file.getCursorPosition()) {
                restoreEditorPosition(codeEditText, file);
                codeEditText.post(codeEditText::ensureCursorVisible);
            }
            isPositionRestoring = false;
            // Since setText wasn't called, the async load event won't fire, so we must
            // clear the LSP bridge's content-sync guard manually to allow diagnostics to run.
            lspBridge.clearContentSyncPending();
        }

        validateCodeIfRequired();
        onCursorMovedDebounced();
    }

    /**
     * Updates the active editor content in-place when a refactoring operation modifies the file,
     * preserving live cursor, scroll position, and undo history.
     */
    public void updateRefactoredContent(String newContent) {
        if (codeEditText == null || newContent == null) return;
        if (currentFile != null) {
            currentFile.setContent(newContent);
            if (!currentFile.isDirty()) {
                currentFile.markSaved();
            }
        }
        codeEditText.updateRefactoredContent(newContent);
        if (currentFile != null) {
            currentFile.setCursorPosition(codeEditText.getSelectionStart());
            currentFile.setScrollY(codeEditText.getScrollY());
        }
    }

    /**
     * Reloads external disk content in-place (e.g. from Git revert, pull, checkout, or external sync),
     * ensuring the file model stays marked clean, resetting the undo baseline, and refreshing diagnostics.
     */
    public void reloadExternalContent(String newContent) {
        if (codeEditText == null || newContent == null) return;
        if (currentFile != null) {
            currentFile.setContent(newContent);
            currentFile.markSaved();
        }
        codeEditText.reloadExternalContent(newContent);
        if (currentFile != null) {
            currentFile.setCursorPosition(codeEditText.getSelectionStart());
            currentFile.setScrollY(codeEditText.getScrollY());
        }
        validateCodeIfRequired();
    }

    private static void restoreEditorPosition(@NonNull CodeEditText editor, @NonNull EditorFile file) {
        editor.scrollTo(file.getScrollX(), file.getScrollY());
        int selStart = file.getCursorPosition();
        int selEnd = file.getSelectionEnd();
        if (selEnd >= 0 && selEnd != selStart) {
            editor.setSelection(selStart, selEnd);
        } else {
            editor.setSelection(selStart);
        }
    }

    @Override
    public void onResume() {
        if (currentFile != null && codeEditText != null) {
            codeEditText.resumeCursorSession();
            checkExternalDiskModification();
            validateCodeIfRequired();
            onCursorMovedDebounced();
        }
    }

    private void checkExternalDiskModification() {
        if (currentFile == null || currentFile.isVirtual() || currentFile.isBinaryAsset()) return;
        File fileOnDisk = currentFile.getFile();
        if (fileOnDisk == null || !fileOnDisk.exists()) return;
        if (currentFile.isDirty()) return;

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                long diskMod = fileOnDisk.lastModified();
                long diskSize = fileOnDisk.length();
                String expectedContent = currentFile.getContent();
                String diskContent = com.cocode.vcode.ide.utils.FileUtils.readFile(fileOnDisk);
                currentFile.setLastDiskModified(diskMod);
                currentFile.setLastDiskSize(diskSize);
                if (!FileUtils.matchesDiskContent(fileOnDisk, diskContent, expectedContent)) {
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        if (currentFile != null
                                && !currentFile.isDirty()
                                && Objects.equals(currentFile.getContent(), expectedContent)
                                && com.cocode.vcode.ide.utils.FileUtils.isSameFile(fileOnDisk, currentFile.getFile())) {
                            reloadExternalContent(diskContent);
                        }
                    });
                }
            } catch (Exception ignored) {
            }
        });
    }

    @Override
    public void onPause() {
        flushContentToViewModel();
        if (codeEditText != null) {
            codeEditText.pauseCursorSession();
        }
        jsonValidationHandler.removeCallbacksAndMessages(null);
        breadcrumbHandler.removeCallbacksAndMessages(null);
        gitGutterHandler.removeCallbacksAndMessages(null);
        cancelActiveSymbolRequest();
        dismissAllPopups();
    }

    /**
     * Triggers an immediate debounced refresh of Git gutter diff bars and conflict highlights.
     */
    public void scheduleGitGutterRefresh() {
        gitGutterHandler.removeCallbacks(gitGutterRunnable);
        gitGutterHandler.postDelayed(gitGutterRunnable, GUTTER_GIT_DEBOUNCE_MS);
    }

    private void refreshGutterAndConflicts() {
        if (currentFile == null || codeEditText == null || viewModel == null) {
            return;
        }
        if (codeEditText.isSettingText() || isPositionRestoring) {
            return;
        }
        final File targetFile = currentFile.getFile();
        final File projectRoot = viewModel.getProjectRoot();
        final EditorFile capturedFile = currentFile;
        final long version = getCurrentContentVersion();
        final String content = codeEditText.getTextAsString();

        if (targetFile == null || projectRoot == null || currentFile.isBinaryAsset() || currentFile.isVirtual()) {
            clearGitDecorations();
            return;
        }

        final String relPath = FileUtils.getRelativePath(projectRoot, targetFile);
        final boolean hasGitDir = new File(projectRoot, ".git").exists();

        ExecutorProvider.getInstance().runOnIo(() -> {
            List<ConflictBlock> blocks = GitRepository.findConflictBlocks(content);
            List<GutterDiffMarker.ConflictHighlightRange> conflictRanges = new ArrayList<>(blocks.size());
            for (ConflictBlock b : blocks) {
                conflictRanges.add(new GutterDiffMarker.ConflictHighlightRange(
                        b.getStartLine(), b.getSeparatorLine(), b.getEndLine()));
            }

            List<GutterDiffMarker> gutterMarkers = Collections.emptyList();
            if (hasGitDir && relPath != null && !relPath.isEmpty()) {
                GitRepository repo = new GitRepository();
                try {
                    repo.openRepository(projectRoot);
                    List<GitLineChange> lineChanges = repo.computeLineChanges(relPath, content);
                    if (!lineChanges.isEmpty()) {
                        gutterMarkers = new ArrayList<>(lineChanges.size());
                        for (GitLineChange ch : lineChanges) {
                            GutterDiffMarker.Kind kind;
                            if (ch.getType() == GitLineChange.Type.ADDED) {
                                kind = GutterDiffMarker.Kind.ADDED;
                            } else if (ch.getType() == GitLineChange.Type.DELETED) {
                                kind = GutterDiffMarker.Kind.DELETED;
                            } else {
                                kind = GutterDiffMarker.Kind.MODIFIED;
                            }
                            gutterMarkers.add(new GutterDiffMarker(ch.getStartLine(), ch.getEndLine(), kind));
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    repo.close();
                }
            }

            final List<GutterDiffMarker> finalMarkers = gutterMarkers;
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (currentFile != capturedFile || codeEditText == null || getCurrentContentVersion() != version) {
                    return;
                }
                LineNumberView lnv = editorLayout != null ? editorLayout.getLineNumberView() : null;
                if (lnv != null) {
                    lnv.setDiffMarkers(finalMarkers);
                }
                codeEditText.setConflictRanges(conflictRanges);
                activeConflictBlocks = blocks;
                updateConflictBarForCursor();
            });
        });
    }

    private void clearGitDecorations() {
        activeConflictBlocks = Collections.emptyList();
        activeConflictIndex = 0;
        if (conflictBar != null) {
            conflictBar.updateState(0, 0);
        }
        if (editorLayout != null && editorLayout.getLineNumberView() != null) {
            editorLayout.getLineNumberView().setDiffMarkers(Collections.emptyList());
        }
        if (codeEditText != null) {
            codeEditText.setConflictRanges(Collections.emptyList());
        }
    }

    private void updateConflictBarForCursor() {
        if (conflictBar == null || codeEditText == null) {
            return;
        }
        if (activeConflictBlocks.isEmpty()) {
            conflictBar.updateState(0, 0);
            return;
        }
        int cursorLine = Math.max(0, codeEditText.getCurrentLine() - 1);
        for (int i = 0; i < activeConflictBlocks.size(); i++) {
            ConflictBlock b = activeConflictBlocks.get(i);
            if (cursorLine >= b.getStartLine() && cursorLine <= b.getEndLine()) {
                activeConflictIndex = i;
                break;
            }
        }
        if (activeConflictIndex >= activeConflictBlocks.size()) {
            activeConflictIndex = 0;
        }
        conflictBar.updateState(activeConflictIndex, activeConflictBlocks.size());
    }

    private void navigateConflict(int delta) {
        if (codeEditText == null || activeConflictBlocks.isEmpty()) {
            return;
        }
        int size = activeConflictBlocks.size();
        activeConflictIndex = (activeConflictIndex + delta + size) % size;
        ConflictBlock target = activeConflictBlocks.get(activeConflictIndex);
        codeEditText.goToLine(target.getStartLine() + 1);
        if (conflictBar != null) {
            conflictBar.updateState(activeConflictIndex, size);
        }
    }

    private void resolveActiveConflictBlock(@NonNull GitRepository.ConflictStrategy strategy) {
        if (codeEditText == null || activeConflictBlocks.isEmpty()) {
            return;
        }
        int safeIdx = Math.max(0, Math.min(activeConflictIndex, activeConflictBlocks.size() - 1));
        ConflictBlock block = activeConflictBlocks.get(safeIdx);
        String content = codeEditText.getTextAsString();
        ConflictReplacement edit = GitRepository.resolveConflictBlockReplacement(content, block, strategy);
        if (edit.getEndOffset() > edit.getStartOffset()) {
            codeEditText.replaceRange(edit.getStartOffset(), edit.getEndOffset(), edit.getReplacementText());
            scheduleGitGutterRefresh();
        }
    }

    @Override
    public void dismissAllPopups() {
        if (editorLayout != null) {
            if (editorLayout.getSelectionToolbar() != null) {
                editorLayout.getSelectionToolbar().hideImmediate();
            }
            if (editorLayout.getLspNavigationToolbar() != null) {
                editorLayout.getLspNavigationToolbar().hide();
            }
        }
        if (codeEditText != null) {
            codeEditText.dismissAllPopups();
        }
        lspBridge.cancelPendingCompletion();
    }

    @Override
    public void destroy() {
        jsonValidationHandler.removeCallbacksAndMessages(null);
        breadcrumbHandler.removeCallbacksAndMessages(null);
        gitGutterHandler.removeCallbacksAndMessages(null);
        invalidateSymbolCache();
        if (editorLayout != null && editorLayout.getSelectionToolbar() != null) {
            editorLayout.getSelectionToolbar().hideImmediate();
        }
        if (editorLayout != null && editorLayout.getLspNavigationToolbar() != null) {
            editorLayout.getLspNavigationToolbar().hide();
            editorLayout.getLspNavigationToolbar().setNavigationListener(null);
        }
        lspBridge.detach();
        if (codeEditText != null) {
            codeEditText.removeCursorChangeListener(cursorChangeListener);
            codeEditText.setOnProblemRemovedListener(null);
            codeEditText.setOnExternalReloadListener(null);
            codeEditText.setCurrentFile(null);
            codeEditText.unregisterActiveEditor();
        }
        editorLayout = null;
        codeEditText = null;
        currentFile = null;
        viewModel = null;
        editorCallback = null;
    }

    /**
     * Reconfigures editor typography, gutter metrics, word wrap, and active popups when settings change
     * without rebinding the buffer or resetting cursor/scroll state.
     */
    public void applySettings(@Nullable AppSettings settings) {
        if (settings == null || codeEditText == null) {
            return;
        }
        if (editorLayout != null) {
            editorLayout.reconfigureFromSettings(settings);
        } else {
            codeEditText.reconfigureFromSettings(settings);
        }
        lspBridge.setDiagnosticsEnabled(settings.enableDiagnostics);
    }

    @Override
    public EditorFile getCurrentFile() {
        return currentFile;
    }

    @Nullable
    public CodeEditorLayout getEditorLayout() {
        return editorLayout;
    }

    @Override
    public CodeEditText getCodeEditor() {
        return codeEditText;
    }

    /**
     * Returns the LSP bridge so callers can trigger Go to Definition / Find References.
     */
    public com.cocode.vcode.ide.core.lsp.LspEditorBridge getLspBridge() {
        return lspBridge;
    }

    private void validateCodeIfRequired() {
        if (editorCallback == null || currentFile == null || viewModel == null) return;

        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        if (settings == null) return;

        lspBridge.setDiagnosticsEnabled(settings.enableDiagnostics);
        if (!settings.enableDiagnostics) {
            if (codeEditText != null) {
                codeEditText.applyDiagnostics(new java.util.ArrayList<>());
            }
            if (editorCallback != null && currentFile != null) {
                editorCallback.reportProblems(currentFile.getFile(), new java.util.ArrayList<>());
            }
            return;
        }

        jsonValidationHandler.removeCallbacks(autoSaveValidationRunnable);
        jsonValidationHandler.postDelayed(autoSaveValidationRunnable, 300L);
    }

    private void performAutoSaveAndSnapshot() {
        final EditorFile capturedFile = currentFile;
        if (capturedFile == null || capturedFile.getFile() == null) {
            if (codeEditText != null)
                codeEditText.applyDiagnostics(new java.util.ArrayList<>());
            return;
        }

        // If the editor is currently loading text asynchronously (e.g. from a tab switch),
        // do not snapshot the text! The buffer currently holds the OLD file's text.
        //
        // Do NOT just re-poll on a timer here: a blind postDelayed() re-check can fire
        // AFTER some unrelated, still-in-flight load (e.g. from a rapid A -> B -> A tab
        // switch) flips isSettingText() back to false, at which point the buffer holds
        // a DIFFERENT file's text — snapshotting then would corrupt capturedFile with
        // the wrong file's content. Instead, bail out entirely and re-arm via a one-shot
        // text-load listener gated on capturedFile, so this only ever re-fires once
        // loading has genuinely finished for the bind that's actually current.
        if (codeEditText != null && (codeEditText.isSettingText() || isPositionRestoring)) {
            final CodeEditText ed = codeEditText;
            ed.addTextLoadListener(new CodeEditText.OnTextLoadListener() {
                @Override
                public void onTextLoadStateChanged(boolean isLoading) {
                    if (!isLoading) {
                        ed.removeTextLoadListener(this);
                        if (currentFile == capturedFile) {
                            validateCodeIfRequired();
                        }
                    }
                }
            });
            return;
        }

        // Capture UI state on main thread ONLY AFTER text is fully loaded and positions restored.
        final String textSnapshot = codeEditText != null ? codeEditText.getTextAsString() : "";
        final int cursor = (codeEditText != null && !isPositionRestoring) ? codeEditText.getSelectionStart() : capturedFile.getCursorPosition();
        final int scrollY = (codeEditText != null && !isPositionRestoring) ? codeEditText.getScrollY() : capturedFile.getScrollY();

        // 1. Update EditorFile with latest state synchronously on the Main Thread.
        //    This ensures that the model always gets the most recent keystrokes in order.
        capturedFile.setContent(textSnapshot);
        capturedFile.setCursorPosition(cursor);
        capturedFile.setScrollY(scrollY);


        // 2. Auto-save: dispatch disk write to IO thread (non-blocking for diagnostics).
        AppSettings settings = viewModel != null ? viewModel.getSettingsLiveData().getValue() : null;
        if (settings != null && settings.autoSave && !textSnapshot.isEmpty()) {
            viewModel.triggerAutoSave();
        }
        onCursorMovedDebounced();
    }

    @NonNull
    public List<DocumentSymbol> getCachedDocumentSymbols() {
        return cachedRootSymbols;
    }

    @Nullable
    public OffsetIndexCache getCachedOffsetIndexCache() {
        return cachedOffsetIndexCache;
    }

    private long getCurrentContentVersion() {
        if (codeEditText == null || codeEditText.getContent() == null) {
            return -1L;
        }
        return codeEditText.getContent().getVersion();
    }

    @VisibleForTesting
    public boolean isSymbolCacheHit(@NonNull String uri, long contentVersion) {
        return contentVersion >= 0L
                && Objects.equals(cachedSymbolUri, uri)
                && cachedSymbolDocVersion == contentVersion
                && cachedOffsetIndexCache != null;
    }

    @VisibleForTesting
    public void seedSymbolCacheForTest(
            @NonNull String uri,
            long contentVersion,
            @NonNull OffsetIndexCache cache,
            @NonNull List<DocumentSymbol> symbols) {
        this.cachedSymbolUri = uri;
        this.cachedSymbolDocVersion = contentVersion;
        this.cachedOffsetIndexCache = cache;
        this.cachedRootSymbols = Collections.unmodifiableList(new ArrayList<>(symbols));
    }

    @VisibleForTesting
    @Nullable
    public CancellationToken getActiveSymbolTokenForTest() {
        return activeSymbolToken;
    }

    @VisibleForTesting
    public void invalidateSymbolCache() {
        cancelActiveSymbolRequest();
        cachedSymbolUri = null;
        cachedSymbolDocVersion = -1L;
        cachedOffsetIndexCache = null;
        cachedRootSymbols = Collections.emptyList();
    }

    private void cancelActiveSymbolRequest() {
        if (activeSymbolToken != null) {
            activeSymbolToken.cancel();
            activeSymbolToken = null;
        }
    }

    private void onCursorMovedDebounced() {
        if (currentFile == null || codeEditText == null) return;
        if (codeEditText.isSettingText() || isPositionRestoring) return;

        File file = currentFile.getFile();
        long delayMs = BREADCRUMB_PARSE_DEBOUNCE_MS;
        if (file != null && isSymbolCacheHit(file.getAbsolutePath(), getCurrentContentVersion())) {
            delayMs = BREADCRUMB_CACHE_HIT_DEBOUNCE_MS;
        }

        breadcrumbHandler.removeCallbacks(breadcrumbRunnable);
        breadcrumbHandler.postDelayed(breadcrumbRunnable, delayMs);
        updateConflictBarForCursor();
        scheduleGitGutterRefresh();
    }

    private void resolveBreadcrumbSymbols() {
        if (currentFile == null || codeEditText == null) return;
        if (codeEditText.isSettingText() || isPositionRestoring) return;

        final File file = currentFile.getFile();
        if (file == null) return;

        final int cursorOffset = Math.max(0, codeEditText.getSelectionStart());
        final int textLength = Math.max(0, codeEditText.length());
        final String uri = file.getAbsolutePath();
        final long contentVersion = getCurrentContentVersion();

        if (isSymbolCacheHit(uri, contentVersion)) {
            List<BreadcrumbView.BreadcrumbSymbol> symbolChain = buildBreadcrumbChain(
                    cachedRootSymbols, cachedOffsetIndexCache, cursorOffset, textLength);
            if (editorCallback != null) {
                editorCallback.reportBreadcrumbSymbols(file, symbolChain);
            }
            return;
        }

        cancelActiveSymbolRequest();
        final CancellationToken requestToken = new CancellationToken();
        activeSymbolToken = requestToken;

        LanguageServiceFacade.getInstance().requestDocumentSymbols(uri, requestToken, new Callback<List<DocumentSymbol>>() {
            @Override
            public void onResult(List<DocumentSymbol> symbols) {
                if (requestToken.isCancelled()) {
                    return;
                }
                if (activeSymbolToken == requestToken) {
                    activeSymbolToken = null;
                }
                if (currentFile == null || !FileUtils.isSameFile(currentFile.getFile(), file) || codeEditText == null) {
                    return;
                }

                List<DocumentSymbol> safeSymbols = (symbols != null && !symbols.isEmpty())
                        ? Collections.unmodifiableList(new ArrayList<>(symbols))
                        : Collections.emptyList();

                int liveCursor = Math.max(0, codeEditText.getSelectionStart());
                int liveLength = Math.max(0, codeEditText.length());

                TextSnapshot snapshot = DocumentStore.getInstance().getSnapshot(uri);
                OffsetIndexCache cache = (snapshot != null)
                        ? snapshot.getOffsetIndexCache()
                        : new OffsetIndexCache(codeEditText.getText());

                boolean snapshotMatchesBuffer = snapshot != null && snapshot.getText().length() == liveLength;
                if (snapshotMatchesBuffer && contentVersion >= 0L && getCurrentContentVersion() == contentVersion) {
                    cachedSymbolUri = uri;
                    cachedSymbolDocVersion = contentVersion;
                    cachedOffsetIndexCache = cache;
                    cachedRootSymbols = safeSymbols;
                }

                List<BreadcrumbView.BreadcrumbSymbol> symbolChain = buildBreadcrumbChain(
                        safeSymbols, cache, liveCursor, liveLength);
                if (editorCallback != null) {
                    editorCallback.reportBreadcrumbSymbols(file, symbolChain);
                }
            }

            @Override
            public void onError(String errorMessage) {
                if (requestToken.isCancelled()) {
                    return;
                }
                if (activeSymbolToken == requestToken) {
                    activeSymbolToken = null;
                }
                if (editorCallback != null && currentFile != null && FileUtils.isSameFile(currentFile.getFile(), file)) {
                    editorCallback.reportBreadcrumbSymbols(file, Collections.emptyList());
                }
            }
        });
    }

    @VisibleForTesting
    @NonNull
    public static List<BreadcrumbView.BreadcrumbSymbol> buildBreadcrumbChain(
            List<DocumentSymbol> symbols,
            OffsetIndexCache cache,
            int cursorOffset,
            int textLength) {
        if (symbols == null || symbols.isEmpty() || cache == null) {
            return Collections.emptyList();
        }
        List<BreadcrumbView.BreadcrumbSymbol> chain = new ArrayList<>();
        findEnclosingSymbolChain(symbols, cache, cursorOffset, textLength, 0, chain);
        return chain;
    }

    private static void findEnclosingSymbolChain(
            List<DocumentSymbol> symbols,
            OffsetIndexCache cache,
            int cursorOffset,
            int textLength,
            int depth,
            List<BreadcrumbView.BreadcrumbSymbol> chain) {
        if (symbols == null || symbols.isEmpty()) return;

        DocumentSymbol best = null;
        int bestStart = 0;
        int bestEnd = 0;
        int bestSpan = Integer.MAX_VALUE;
        boolean bestStrict = false;

        for (DocumentSymbol sym : symbols) {
            if (sym == null || sym.range == null) continue;
            int startOffset = clampOffset(cache.toOffset(sym.range.start), 0, textLength);
            int endOffset = clampOffset(cache.toOffset(sym.range.end), startOffset, textLength);
            if (startOffset > cursorOffset || cursorOffset > endOffset) {
                continue;
            }

            boolean strict = cursorOffset < endOffset;
            int span = endOffset - startOffset;
            boolean better = (best == null)
                    || (strict && !bestStrict)
                    || (strict == bestStrict && span < bestSpan);
            if (better) {
                best = sym;
                bestStart = startOffset;
                bestEnd = endOffset;
                bestSpan = span;
                bestStrict = strict;
            }
        }

        if (best == null) {
            return;
        }

        int selStart = bestStart;
        int selEnd = bestEnd;
        if (best.selectionRange != null) {
            selStart = clampOffset(cache.toOffset(best.selectionRange.start), 0, textLength);
            selEnd = clampOffset(cache.toOffset(best.selectionRange.end), selStart, textLength);
        }

        String displayName = formatSymbolName(best);
        int kindVal = (best.kind != null) ? best.kind.getValue() : SymbolKind.VARIABLE.getValue();
        String detail = (best.detail != null && !best.detail.isEmpty()) ? best.detail : null;
        chain.add(new BreadcrumbView.BreadcrumbSymbol(
                displayName, kindVal, bestStart, bestEnd, selStart, selEnd, detail, depth));

        if (best.children != null && !best.children.isEmpty()) {
            findEnclosingSymbolChain(best.children, cache, cursorOffset, textLength, depth + 1, chain);
        }
    }

    private static int clampOffset(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    @VisibleForTesting
    @NonNull
    public static String formatSymbolName(DocumentSymbol sym) {
        if (sym == null) return "";
        String name = sym.name != null ? sym.name.trim() : "";
        if (name.isEmpty()) return "";

        if (sym.detail != null && !sym.detail.isEmpty()) {
            if (name.startsWith("<") && name.endsWith(">")) {
                return name.substring(0, name.length() - 1) + sym.detail + ">";
            } else if (sym.kind == SymbolKind.FIELD || sym.kind == SymbolKind.MODULE) {
                return "<" + name + sym.detail + ">";
            }
        }

        if (sym.kind == SymbolKind.CLASS && !name.startsWith("class ")) {
            return "class " + name;
        } else if (sym.kind == SymbolKind.INTERFACE && !name.startsWith("interface ")) {
            return "interface " + name;
        } else if ((sym.kind == SymbolKind.FUNCTION || sym.kind == SymbolKind.METHOD)
                && !name.endsWith("()") && !name.equals("constructor")) {
            return name + "()";
        } else if ((sym.kind == SymbolKind.FIELD || sym.kind == SymbolKind.MODULE)
                && !name.startsWith("<") && !name.startsWith(".") && !name.startsWith("#")) {
            return "<" + name + ">";
        }
        return name;
    }
}
