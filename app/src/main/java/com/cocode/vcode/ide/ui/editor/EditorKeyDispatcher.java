package com.cocode.vcode.ide.ui.editor;

import android.content.Intent;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.GravityCompat;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyInput;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.databinding.ActivityEditorBinding;
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.IFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer;
import com.cocode.vcode.ide.ui.git.GitActivity;
import com.cocode.vcode.ide.ui.settings.SettingsActivity;
import com.cocode.vcode.ide.ui.sheets.editor.KeyboardShortcutsBottomSheet;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.TagExtractor;
import com.cocode.vcode.ide.views.CodeEditText;

import java.util.List;

/**
 * Routes physical/IME keyboard events and global/editor keybinding commands inside
 * {@link EditorActivity}, preserving modal popup & snippet interception precedence.
 */
final class EditorKeyDispatcher {

    interface Callbacks {
        @Nullable IFileViewer getActiveViewer();
        @Nullable CodeEditText getActiveCodeEditor();
        void saveCurrentEditorState();
        void switchToTab(int index);
        void handleTabClose(int index);
        void handleRunAction();
        void showFindBar();
        void showReplaceBar();
        void toggleReadOnly();
    }

    private final EditorActivity activity;
    private final ActivityEditorBinding binding;
    private final EditorChromeViews chromeViews;
    private final EditorViewModel viewModel;
    private final WorkspaceDialogRouter dialogRouter;
    private final Callbacks callbacks;

    EditorKeyDispatcher(@NonNull EditorActivity activity,
                        @NonNull ActivityEditorBinding binding,
                        @NonNull EditorChromeViews chromeViews,
                        @NonNull EditorViewModel viewModel,
                        @NonNull WorkspaceDialogRouter dialogRouter,
                        @NonNull Callbacks callbacks) {
        this.activity = activity;
        this.binding = binding;
        this.chromeViews = chromeViews;
        this.viewModel = viewModel;
        this.dialogRouter = dialogRouter;
        this.callbacks = callbacks;
    }

    boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        IFileViewer activeViewer = callbacks.getActiveViewer();
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START);
                    return true;
                }
                if (chromeViews.isFindReplaceExpanded()) {
                    FloatingFindReplaceView findView = chromeViews.getFindReplaceViewIfCreated();
                    if (findView != null) findView.collapse();
                    return true;
                }
            }

            if (activeViewer instanceof TerminalViewer) {
                TerminalViewer tv = (TerminalViewer) activeViewer;
                if (tv.getTerminalView() != null && tv.getTerminalView().handleKeyEvent(event)) {
                    return true;
                }
            }

            FloatingFindReplaceView findView = chromeViews.getFindReplaceViewIfCreated();
            boolean findBarFocused = findView != null && findView.isExpanded()
                    && findView.getFloatingCardView().hasFocus();
            CodeEditText focusedEditor = null;
            if (!findBarFocused && activeViewer instanceof CodeFileViewer) {
                CodeEditText candidate = ((CodeFileViewer) activeViewer).getCodeEditor();
                if (candidate != null && (candidate.isFocused()
                        || candidate.isAutoCompletePopupShowing()
                        || candidate.isAnyFloatingPopupShowing()
                        || candidate.isSnippetSessionActive())) {
                    focusedEditor = candidate;
                }
            }

            if (event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE && focusedEditor != null
                    && !focusedEditor.isFocused()
                    && (focusedEditor.isAutoCompletePopupShowing()
                            || focusedEditor.isAnyFloatingPopupShowing()
                            || focusedEditor.isSnippetSessionActive())
                    && focusedEditor.onKeyDown(KeyEvent.KEYCODE_ESCAPE, event)) {
                return true;
            }

            KeybindingManager km = KeybindingManager.getInstance();
            KeyInput keyInput = AndroidKeyInputMapper.fromKeyEvent(event);
            KeyCommand cmd = km.findCommand(keyInput, focusedEditor);
            if (cmd != null && handleGlobalCommand(cmd)) {
                return true;
            }

            if (focusedEditor != null) {
                KeyCommand editorCmd = km.findCommand(keyInput, KeyCommand.Scope.EDITOR, focusedEditor);
                if (editorCmd != null && editorCmd.getScope() == KeyCommand.Scope.EDITOR
                        && focusedEditor.executeEditorCommand(editorCmd)) {
                    return true;
                }
            }
        } else if (event.getAction() == KeyEvent.ACTION_MULTIPLE) {
            if (activeViewer instanceof TerminalViewer) {
                TerminalViewer tv = (TerminalViewer) activeViewer;
                if (tv.getTerminalView() != null
                        && tv.getTerminalView().onKeyMultiple(event.getKeyCode(), event.getRepeatCount(), event)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean handleGlobalCommand(@NonNull KeyCommand cmd) {
        IFileViewer activeViewer = callbacks.getActiveViewer();
        switch (cmd) {
            case SAVE_ALL: {
                if (activeViewer instanceof CodeFileViewer) {
                    ((CodeFileViewer) activeViewer).flushContentToViewModel();
                }
                viewModel.saveAll();
                Toast.makeText(activity, R.string.vcode_all_files_saved, Toast.LENGTH_SHORT).show();
                return true;
            }
            case CLOSE_TAB: {
                Integer activeIndex = viewModel.getActiveTabIndex().getValue();
                if (activeIndex != null && activeIndex >= 0) {
                    callbacks.saveCurrentEditorState();
                    callbacks.handleTabClose(activeIndex);
                }
                return true;
            }
            case NEXT_TAB: {
                List<EditorFile> files = viewModel.getOpenFiles().getValue();
                Integer activeIndex = viewModel.getActiveTabIndex().getValue();
                if (files != null && files.size() > 1 && activeIndex != null) {
                    callbacks.switchToTab((activeIndex + 1) % files.size());
                }
                return true;
            }
            case PREV_TAB: {
                List<EditorFile> files = viewModel.getOpenFiles().getValue();
                Integer activeIndex = viewModel.getActiveTabIndex().getValue();
                if (files != null && files.size() > 1 && activeIndex != null) {
                    callbacks.switchToTab((activeIndex - 1 + files.size()) % files.size());
                }
                return true;
            }
            case NEW_FILE:
                dialogRouter.openNewFileSheetForRoot();
                return true;
            case NEW_FOLDER:
                dialogRouter.openNewFolderSheetForRoot();
                return true;
            case TOGGLE_SIDEBAR: {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START);
                } else {
                    callbacks.saveCurrentEditorState();
                    UiUtils.hideKeyboard(activity);
                    CodeEditText codeEditText = callbacks.getActiveCodeEditor();
                    if (codeEditText != null) codeEditText.clearFocus();
                    binding.drawerLayout.openDrawer(GravityCompat.START);
                }
                return true;
            }
            case FIND:
                callbacks.showFindBar();
                return true;
            case REPLACE: {
                CodeEditText ed = callbacks.getActiveCodeEditor();
                if (ed != null && ed.isReadOnly()) {
                    callbacks.showFindBar();
                } else {
                    callbacks.showReplaceBar();
                }
                return true;
            }
            case FIND_NEXT: {
                FloatingFindReplaceView findView = chromeViews.getFindReplaceViewIfCreated();
                if (findView != null && chromeViews.isFindReplaceActive()) {
                    findView.navigateNext();
                } else {
                    callbacks.showFindBar();
                }
                return true;
            }
            case FIND_PREV: {
                FloatingFindReplaceView findView = chromeViews.getFindReplaceViewIfCreated();
                if (findView != null && chromeViews.isFindReplaceActive()) {
                    findView.navigatePrev();
                } else {
                    callbacks.showFindBar();
                }
                return true;
            }
            case GO_TO_LINE:
                dialogRouter.showGoToLineDialog();
                return true;
            case FORMAT_DOCUMENT: {
                CodeEditText ed = callbacks.getActiveCodeEditor();
                if (ed != null && ed.isReadOnly()) return true;
                FileActionController.formatCurrentFile(
                        activity, viewModel, activeViewer, ed);
                return true;
            }
            case EXTRACT_CSS: {
                CodeEditText ed = callbacks.getActiveCodeEditor();
                if (ed != null && ed.isReadOnly()) return true;
                FileActionController.extractTagsFromCurrentFile(
                        activity, activity.getSupportFragmentManager(),
                        viewModel, ed, TagExtractor.Type.STYLE);
                return true;
            }
            case EXTRACT_JS: {
                CodeEditText ed = callbacks.getActiveCodeEditor();
                if (ed != null && ed.isReadOnly()) return true;
                FileActionController.extractTagsFromCurrentFile(
                        activity, activity.getSupportFragmentManager(),
                        viewModel, ed, TagExtractor.Type.SCRIPT);
                return true;
            }
            case SHOW_PROBLEMS:
                dialogRouter.showProblemsSheet();
                return true;
            case RUN_PREVIEW:
                callbacks.handleRunAction();
                return true;
            case OPEN_SETTINGS:
                activity.startActivity(new Intent(activity, SettingsActivity.class));
                return true;
            case OPEN_GIT: {
                if (viewModel.getProjectRoot() != null) {
                    callbacks.saveCurrentEditorState();
                    Intent navToGit = new Intent(activity, GitActivity.class);
                    navToGit.putExtra("project_path", viewModel.getProjectRoot().getAbsolutePath());
                    navToGit.putExtra("project_name",
                            activity.getIntent().getStringExtra(EditorActivity.EXTRA_PROJECT_NAME));
                    AppSettings settings = viewModel.getSettingsLiveData().getValue();
                    if (settings != null && settings.gitDefaultBranch != null) {
                        navToGit.putExtra("default_branch", settings.gitDefaultBranch);
                    }
                    activity.startActivity(navToGit);
                } else {
                    Toast.makeText(activity, R.string.vcode_error_project_directory_not_loaded, Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            case SHOW_SHORTCUTS:
                KeyboardShortcutsBottomSheet.show(activity.getSupportFragmentManager());
                return true;
            case TOGGLE_READ_ONLY:
                callbacks.toggleReadOnly();
                return true;
            default:
                return false;
        }
    }
}
