package com.cocode.vcode.ide.ui.editor;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.databinding.DialogUnsavedChangesBinding;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.ViewGroup;

import com.cocode.vcode.ide.core.keybinding.KeyCommand;
import com.cocode.vcode.ide.core.keybinding.KeyInput;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.ui.git.GitActivity;
import com.cocode.vcode.ide.ui.settings.SettingsActivity;
import com.cocode.vcode.ide.ui.sheets.editor.KeyboardShortcutsBottomSheet;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.lsp.LspEditorBridge;
import com.cocode.vcode.ide.core.lsp.model.CodeAction;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.databinding.ActivityEditorBinding;
import com.cocode.vcode.ide.ui.base.BaseActivity;
import com.cocode.vcode.ide.ui.editor.helper.EditorMenuHelper;
import com.cocode.vcode.ide.ui.editor.helper.EditorPreviewHelper;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.ui.editor.helper.ServerNotificationHelper;
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.IEditorCallback;
import com.cocode.vcode.ide.ui.editor.viewer.IFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.ViewerManager;
import com.cocode.vcode.ide.ui.filetree.FileTreeFragment;
import com.cocode.vcode.ide.ui.util.FileIconHelper;
import com.cocode.vcode.ide.ui.sheets.editor.GoToLineBottomSheet;
import com.cocode.vcode.ide.ui.sheets.editor.ProblemsBottomSheet;
import com.cocode.vcode.ide.ui.sheets.files.NewFileBottomSheet;
import com.cocode.vcode.ide.ui.sheets.files.NewFolderBottomSheet;
import com.cocode.vcode.ide.ui.sheets.files.ProjectSearchBottomSheet;
import com.cocode.vcode.ide.utils.CodeFormatter;
import com.cocode.vcode.ide.views.BreadcrumbView;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.views.CustomPopupMenu;
import com.cocode.vcode.ide.utils.LocalWebServer;
import com.cocode.vcode.ide.utils.ProjectFileRecovery;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.views.CodeEditText;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * Main IDE editor activity hosting the code editor, file tabs, drawer, and action bars.
 */
public class EditorActivity extends BaseActivity implements FileTreeFragment.FileSelectionListener, IEditorCallback {

    public static final String EXTRA_PROJECT_PATH = "extra_project_path";
    public static final String EXTRA_PROJECT_ID = "extra_project_id";
    public static final String EXTRA_PROJECT_NAME = "extra_project_name";
    public static final String EXTRA_OPEN_FILE_PATH = "extra_open_file_path";
    public static final String EXTRA_SOURCE_URI = "extra_source_uri";
    public static final String EXTRA_FROM_INTENT = "extra_from_intent";

    private ActivityEditorBinding binding;
    private LocalWebServer localWebServer;
    private EditorViewModel viewModel;
    private ViewerManager viewerManager;
    private File projectDirectory;

    /**
     * Extras for the external file that should be opened once session restore completes.
     * Stored here to avoid a race where openFile() fires before restoreTabsFromState() runs.
     */
    private String pendingOpenFilePath = null;
    private String pendingOpenSourceUri = null;
    private IFileViewer activeViewer;
    private boolean isReadOnly = false;
    private Runnable pendingDrawerAction = null;
    private com.cocode.vcode.ide.core.lsp.index.IndexingProgressListener indexingProgressListener;
    private final Runnable hideIndexingCardRunnable = () -> {
        if (binding == null || binding.cardIndexingStatus == null) return;
        View card = binding.cardIndexingStatus.getRoot();
        float hideY = getIndexingCardOffscreenTranslationY();
        card.animate()
                .alpha(0f)
                .translationY(hideY)
                .setDuration(280)
                .setInterpolator(new android.view.animation.AccelerateInterpolator(1.5f))
                .withEndAction(() -> {
                    if (binding != null && binding.cardIndexingStatus != null) {
                        card.setVisibility(View.GONE);
                        card.setTranslationY(0f);
                        binding.cardIndexingStatus.ivIndexingIcon.animate().cancel();
                        binding.cardIndexingStatus.ivIndexingIcon.setRotation(0f);
                        binding.cardIndexingStatus.ivIndexingIcon.setImageResource(R.drawable.ic_arrows_rotate);
                        binding.cardIndexingStatus.ivIndexingIcon.setColorFilter(
                                ContextCompat.getColor(EditorActivity.this, R.color.vcode_accent_primary));
                    }
                })
                .start();
    };

    private float getIndexingCardOffscreenTranslationY() {
        if (binding == null || binding.cardIndexingStatus == null) return 500f;
        View card = binding.cardIndexingStatus.getRoot();
        int[] location = new int[2];
        card.getLocationOnScreen(location);
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        if (location[1] > 0) {
            return (float) (screenHeight - location[1] + UiUtils.dpToPx(this, 16));
        }
        View parent = binding.mainContent != null ? binding.mainContent : binding.getRoot();
        int parentHeight = parent != null && parent.getHeight() > 0 ? parent.getHeight() : screenHeight;
        return (float) (parentHeight + UiUtils.dpToPx(this, 32));
    }

    private void updateIndexingCardMargin() {
        if (binding == null || binding.cardIndexingStatus == null) return;
        View card = binding.cardIndexingStatus.getRoot();
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) card.getLayoutParams();
        if (lp != null) {
            boolean previewVisible = (binding.ivTogglePreview != null && binding.ivTogglePreview.getVisibility() == View.VISIBLE)
                    || (binding.ivViewPreview != null && binding.ivViewPreview.getVisibility() == View.VISIBLE);
            int newMargin = previewVisible ? UiUtils.dpToPx(this, 8) : 0;
            if (lp.bottomMargin != newMargin) {
                lp.bottomMargin = newMargin;
                card.setLayoutParams(lp);
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivityEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        UiUtils.applySystemBarInsets(binding.drawerLayout, binding.mainContent, binding.drawerContainer);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        String projectPath = getIntent().getStringExtra(EXTRA_PROJECT_PATH);
        String projectId = getIntent().getStringExtra(EXTRA_PROJECT_ID);
        String projectName = getIntent().getStringExtra(EXTRA_PROJECT_NAME);
        boolean isFromIntent = getIntent().getBooleanExtra(EXTRA_FROM_INTENT, false);

        if (projectPath == null) {
            Toast.makeText(this, R.string.vcode_no_project_path_provided, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        projectDirectory = new File(projectPath);
        if (projectId == null) projectId = projectDirectory.getName();
        if (!isFromIntent) {
            ProjectFileRecovery.ensureProjectFilesExist(projectDirectory);
        } else {
            ProjectFileRecovery.purgeAccidentalIntentVCodeDir(projectDirectory);
        }

        if (projectName == null || projectName.equals("Project") || projectName.equals(projectDirectory.getName())) {
            String resolved = ProjectRepository.getProjectName(projectDirectory);
            if (!resolved.isEmpty()) {
                projectName = resolved;
            }
        }
        if (projectName == null) projectName = "Project";

        EditorViewModelFactory factory = new EditorViewModelFactory(this);
        viewModel = new ViewModelProvider(this, factory).get(EditorViewModel.class);
        viewerManager = new ViewerManager();

        binding.tvProjectName.setText(projectName);
        binding.tvProjectName.setTypeface(FontManager.getInstance().getUiSemiBold(this));
        binding.tvOpenFileFromTree.setTypeface(FontManager.getInstance().getUiMedium(this));

        setupIndexingProgressCard();
        viewModel.initProject(projectDirectory, projectId, projectName, isFromIntent);

        setupFragments();
        setupFloatingPreviewStyles();
        setupListeners();
        setupObservers();
        com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.getInstance().buildIndex(projectDirectory);
        com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                new com.cocode.vcode.ide.core.events.ProjectEvent.ProjectLoadedEvent(
                        projectDirectory, projectName));

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START);
                    return;
                }
                if (binding.findReplaceBar.getVisibility() == View.VISIBLE) {
                    binding.findReplaceBar.slideUp();
                    return;
                }

                CodeEditText codeEditText = getActiveCodeEditor();
                if (codeEditText != null && codeEditText.getSelectionStart() != codeEditText.getSelectionEnd()) {
                    codeEditText.collapseSelection();
                    return;
                }

                navigateWithUnsavedCheck(EditorActivity.this::finish);
            }
        });

        // If launched with an external file, store it as pending.
        // The actual openFile() call is deferred to the isEditorLoading observer (false branch)
        // so it runs AFTER restoreTabsFromState() has fully replaced openFilesLiveData.
        extractPendingOpenIntent(getIntent());
        if (pendingOpenFilePath != null) {
            viewModel.setSkipDefaultFileOpen(true);
        }
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // onNewIntent fires on an already-running Activity; session is already loaded,
        // so it is safe to open the file immediately.
        handleOpenFileIntent(intent);
    }

    private void extractPendingOpenIntent(Intent intent) {
        if (intent != null && intent.hasExtra(EXTRA_OPEN_FILE_PATH)) {
            pendingOpenFilePath = intent.getStringExtra(EXTRA_OPEN_FILE_PATH);
            pendingOpenSourceUri = intent.getStringExtra(EXTRA_SOURCE_URI);
        }
    }

    private void handleOpenFileIntent(Intent intent) {
        if (intent == null) return;

        if (intent.hasExtra(EXTRA_OPEN_FILE_PATH)) {
            String path = intent.getStringExtra(EXTRA_OPEN_FILE_PATH);
            String sourceUri = intent.getStringExtra(EXTRA_SOURCE_URI);
            if (path != null) {
                File file = new File(path);
                if (file.exists() && file.isFile()) {
                    if (sourceUri != null) {
                        viewModel.openFile(file, sourceUri);
                    } else {
                        viewModel.openFile(file);
                    }
                    viewModel.validateOpenFilesWithDisk();
                }
            }
        }
    }

    private void setupFragments() {
        if (getSupportFragmentManager().findFragmentById(binding.drawerContainer.getId()) == null) {
            FileTreeFragment fileTreeFragment = new FileTreeFragment();
            FragmentTransaction ft = getSupportFragmentManager().beginTransaction();
            ft.replace(binding.drawerContainer.getId(), fileTreeFragment);
            ft.commit();
        }
    }

    private void setupFloatingPreviewStyles() {
        TypedValue value = new TypedValue();
        getTheme().resolveAttribute(androidx.appcompat.R.attr.colorPrimary, value, true);
        int baseColor = value.data;
        int glassAccentColor = (baseColor & 0x00FFFFFF) | 0xD9000000;

        GradientDrawable ovalDrawable = new GradientDrawable();
        ovalDrawable.setShape(GradientDrawable.OVAL);
        ovalDrawable.setColor(glassAccentColor);
        binding.ivViewPreview.setBackground(ovalDrawable);
        binding.ivTogglePreview.setBackground(ovalDrawable);
    }

    private void setupListeners() {
        binding.drawerLayout.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override
            public void onDrawerOpened(@NonNull View drawerView) {
                saveCurrentEditorState();
            }

            @Override
            public void onDrawerClosed(@NonNull View drawerView) {
                Fragment fragment = getSupportFragmentManager().findFragmentById(binding.drawerContainer.getId());
                if (fragment instanceof FileTreeFragment) {
                    ((FileTreeFragment) fragment).clearClipboardState();
                }
                if (pendingDrawerAction != null) {
                    Runnable action = pendingDrawerAction;
                    pendingDrawerAction = null;
                    action.run();
                }
            }
        });

        binding.btnMenu.setOnClickListener(v -> {
            saveCurrentEditorState();
            UiUtils.hideKeyboard(this);
            CodeEditText codeEditText = getActiveCodeEditor();
            if (codeEditText != null) {
                codeEditText.clearFocus();
            }
            binding.drawerLayout.openDrawer(GravityCompat.START);
        });

        binding.btnUndo.setOnClickListener(v -> {
            CodeEditText codeEditText = getActiveCodeEditor();
            if (codeEditText != null && codeEditText.canUndo()) codeEditText.undo();
        });

        binding.btnRedo.setOnClickListener(v -> {
            CodeEditText codeEditText = getActiveCodeEditor();
            if (codeEditText != null && codeEditText.canRedo()) codeEditText.redo();
        });

        binding.btnRun.setOnClickListener(v -> handleRunAction());

        binding.ivViewPreview.setOnClickListener(v -> executeActiveFilePreviewIntent());

        binding.ivTogglePreview.setOnClickListener(v -> toggleInlinePreview());

        binding.btnSaveCurrent.setOnClickListener(v -> {
            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
            }
            Integer activeIndex = viewModel.getActiveTabIndex().getValue();
            if (activeIndex != null && activeIndex >= 0) {
                viewModel.saveActiveFile();
            }
        });


        binding.diagnosticBar.setOnClickListener(v -> showProblemsSheet());


        binding.btnOverflow.setOnClickListener(v -> showOverflowMenu());

        binding.tabBar.setOnTabClickListener(this::switchToTab);

        binding.tabBar.setOnTabCloseListener(index -> {
            saveCurrentEditorState();
            handleTabClose(index);
        });
    }

    private void switchToTab(int index) {
        View currentFocus = getCurrentFocus();
        if (currentFocus != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(currentFocus.getWindowToken(), 0);
            currentFocus.clearFocus();
        }

        CodeEditText activeEditor = getActiveCodeEditor();
        if (activeEditor != null) activeEditor.dismissSignatureHint();

        if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
            ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
            viewModel.saveActiveFileImmediately();
            viewModel.triggerAutoSave();
        }
        viewModel.syncAllOpenFilesToIndex();
        viewModel.validateOpenFilesWithDisk();
        viewModel.setActiveTab(index);
        binding.viewerContainer.post(() -> {
            CodeEditText newEditor = getActiveCodeEditor();
            if (newEditor != null) {
                newEditor.requestFocus();
            }
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START);
                    return true;
                }
                if (binding.findReplaceBar.getVisibility() == View.VISIBLE) {
                    binding.findReplaceBar.slideUp();
                    return true;
                }
            }

            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer) {
                com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer tv =
                        (com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer) activeViewer;
                if (tv.getTerminalView() != null && tv.getTerminalView().handleKeyEvent(event)) {
                    return true;
                }
            }

            boolean findBarFocused = binding.findReplaceBar.getVisibility() == View.VISIBLE
                    && binding.findReplaceBar.hasFocus();
            CodeEditText focusedEditor = null;
            if (!findBarFocused && activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                CodeEditText candidate = ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).getCodeEditor();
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

            // Route editor-scoped shortcuts directly to the active editor when not modal-intercepted
            if (focusedEditor != null) {
                KeyCommand editorCmd = km.findCommand(keyInput, KeyCommand.Scope.EDITOR, focusedEditor);
                if (editorCmd != null && editorCmd.getScope() == KeyCommand.Scope.EDITOR
                        && focusedEditor.executeEditorCommand(editorCmd)) {
                    return true;
                }
            }
        } else if (event.getAction() == KeyEvent.ACTION_MULTIPLE) {
            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer) {
                com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer tv =
                        (com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer) activeViewer;
                if (tv.getTerminalView() != null && tv.getTerminalView().onKeyMultiple(event.getKeyCode(), event.getRepeatCount(), event)) {
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean handleGlobalCommand(@NonNull KeyCommand cmd) {
        switch (cmd) {
            case SAVE_ALL: {
                if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                    ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
                }
                viewModel.saveAll();
                Toast.makeText(this, R.string.vcode_all_files_saved, Toast.LENGTH_SHORT).show();
                return true;
            }
            case CLOSE_TAB: {
                Integer activeIndex = viewModel.getActiveTabIndex().getValue();
                if (activeIndex != null && activeIndex >= 0) {
                    saveCurrentEditorState();
                    handleTabClose(activeIndex);
                }
                return true;
            }
            case NEXT_TAB: {
                List<EditorFile> files = viewModel.getOpenFiles().getValue();
                Integer activeIndex = viewModel.getActiveTabIndex().getValue();
                if (files != null && files.size() > 1 && activeIndex != null) {
                    int next = (activeIndex + 1) % files.size();
                    switchToTab(next);
                }
                return true;
            }
            case PREV_TAB: {
                List<EditorFile> files = viewModel.getOpenFiles().getValue();
                Integer activeIndex = viewModel.getActiveTabIndex().getValue();
                if (files != null && files.size() > 1 && activeIndex != null) {
                    int prev = (activeIndex - 1 + files.size()) % files.size();
                    switchToTab(prev);
                }
                return true;
            }
            case NEW_FILE: {
                openNewFileSheetForRoot();
                return true;
            }
            case NEW_FOLDER: {
                openNewFolderSheetForRoot();
                return true;
            }
            case TOGGLE_SIDEBAR: {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START);
                } else {
                    saveCurrentEditorState();
                    UiUtils.hideKeyboard(this);
                    CodeEditText codeEditText = getActiveCodeEditor();
                    if (codeEditText != null) codeEditText.clearFocus();
                    binding.drawerLayout.openDrawer(GravityCompat.START);
                }
                return true;
            }
            case FIND: {
                showFindReplaceBar();
                return true;
            }
            case REPLACE: {
                CodeEditText codeEditText = getActiveCodeEditor();
                if (codeEditText != null) binding.findReplaceBar.setEditor(codeEditText);
                binding.findReplaceBar.focusReplace();
                return true;
            }
            case GO_TO_LINE: {
                showGoToLineDialog();
                return true;
            }
            case FORMAT_DOCUMENT: {
                formatCurrentFile();
                return true;
            }
            case EXTRACT_CSS: {
                extractTagsFromCurrentFile(com.cocode.vcode.ide.utils.TagExtractor.Type.STYLE);
                return true;
            }
            case EXTRACT_JS: {
                extractTagsFromCurrentFile(com.cocode.vcode.ide.utils.TagExtractor.Type.SCRIPT);
                return true;
            }
            case SHOW_PROBLEMS: {
                showProblemsSheet();
                return true;
            }
            case RUN_PREVIEW: {
                handleRunAction();
                return true;
            }
            case OPEN_SETTINGS: {
                startActivity(new Intent(this, SettingsActivity.class));
                return true;
            }
            case OPEN_GIT: {
                if (viewModel.getProjectRoot() != null) {
                    saveCurrentEditorState();
                    Intent navToGit = new Intent(this, GitActivity.class);
                    navToGit.putExtra("project_path", viewModel.getProjectRoot().getAbsolutePath());
                    navToGit.putExtra("project_name", getIntent().getStringExtra(EXTRA_PROJECT_NAME));
                    AppSettings settings = viewModel.getSettingsLiveData().getValue();
                    if (settings != null && settings.gitDefaultBranch != null) {
                        navToGit.putExtra("default_branch", settings.gitDefaultBranch);
                    }
                    startActivity(navToGit);
                } else {
                    Toast.makeText(this, R.string.vcode_error_project_directory_not_loaded, Toast.LENGTH_SHORT).show();
                }
                return true;
            }
            case SHOW_SHORTCUTS: {
                KeyboardShortcutsBottomSheet.show(getSupportFragmentManager());
                return true;
            }
            case TOGGLE_READ_ONLY: {
                toggleReadOnly();
                return true;
            }
            default:
                return false;
        }
    }

    private CodeEditText getActiveCodeEditor() {
        if (activeViewer != null) {
            return activeViewer.getCodeEditor();
        }
        return null;
    }

    private void openNewFileSheetForRoot() {
        File root = viewModel.getProjectRoot();
        if (root != null) {
            String projectName = viewModel.getProjectName();
            if (projectName == null || projectName.isEmpty() || projectName.equals(root.getName())) {
                projectName = ProjectRepository.getProjectName(root);
            }
            NewFileBottomSheet sheet = NewFileBottomSheet.newInstance(root, projectName);
            sheet.setListener((fileName, initialContent) -> viewModel.createFile(root, fileName, initialContent));
            sheet.show(getSupportFragmentManager(), "NewFileBottomSheet");
        }
    }

    private void openNewFolderSheetForRoot() {
        File root = viewModel.getProjectRoot();
        if (root != null) {
            NewFolderBottomSheet sheet = NewFolderBottomSheet.newInstance(root);
            sheet.show(getSupportFragmentManager(), "NewFolderBottomSheet");
        }
    }

    private boolean isSameFile(File f1, File f2) {
        return FileUtils.isSameFile(f1, f2);
    }

    private void handleRunAction() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 101);
            }
        }

        EditorPreviewHelper.PreviewCallbacks callbacks = new EditorPreviewHelper.PreviewCallbacks() {
            @Override
            public void updateToolbarVisibility() {
                EditorActivity.this.updateToolbarVisibility();
            }

            @Override
            public void executeActiveFilePreviewIntent() {
                EditorActivity.this.executeActiveFilePreviewIntent();
            }

            @Override
            public void updateActiveViewer(EditorFile file, boolean isPreview) {
                EditorActivity.this.updateActiveViewer(file, isPreview);
            }
        };

        Runnable stopUI = () -> {
            binding.btnRun.setImageResource(R.drawable.ic_play);
            binding.ivViewPreview.setVisibility(View.GONE);
        };

        Runnable startUI = () -> {
            binding.btnRun.setImageResource(R.drawable.ic_stop);
            binding.ivViewPreview.setVisibility(View.VISIBLE);
        };

        localWebServer = EditorPreviewHelper.handleRunAction(this, viewModel, localWebServer, callbacks, stopUI, startUI);
    }

    private void toggleInlinePreview() {
        EditorPreviewHelper.PreviewCallbacks callbacks = new EditorPreviewHelper.PreviewCallbacks() {
            @Override
            public void updateToolbarVisibility() {
                EditorActivity.this.updateToolbarVisibility();
            }

            @Override
            public void executeActiveFilePreviewIntent() {
                EditorActivity.this.executeActiveFilePreviewIntent();
            }

            @Override
            public void updateActiveViewer(EditorFile file, boolean isPreview) {
                EditorActivity.this.updateActiveViewer(file, isPreview);
            }
        };
        EditorPreviewHelper.toggleInlinePreview(viewModel, callbacks);
    }

    private void updateToolbarVisibility() {
        boolean isServerRunning = localWebServer != null && localWebServer.isRunning();

        int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        boolean hasOpenFile = files != null && activeIndex >= 0 && activeIndex < files.size();
        boolean isActiveHtml = false;

        if (hasOpenFile) {
            EditorFile activeFile = files.get(activeIndex);
            if (LanguageHub.getInstance().isEmbeddedHost(activeFile.getFileType())) {
                isActiveHtml = true;
            }
            binding.btnUndo.setVisibility(View.VISIBLE);
            binding.btnRedo.setVisibility(View.VISIBLE);
            AppSettings settings = viewModel.getSettingsLiveData().getValue();
            boolean autoSave = settings != null && settings.autoSave;
            binding.btnSaveCurrent.setVisibility(autoSave ? View.GONE : View.VISIBLE);
        } else {
            binding.btnUndo.setVisibility(View.GONE);
            binding.btnRedo.setVisibility(View.GONE);
            binding.btnSaveCurrent.setVisibility(View.GONE);
        }

        if (isServerRunning || isActiveHtml) {
            binding.btnRun.setVisibility(View.VISIBLE);
        } else {
            binding.btnRun.setVisibility(View.GONE);
        }
    }

    private void updateQuickSymbolBarVisibility() {
        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        boolean shouldShow = settings == null || settings.showQuickSymbolBar;
        CodeEditText editor = getActiveCodeEditor();
        if (shouldShow && editor != null) {
            binding.quickSymbolBar.setVisibility(View.VISIBLE);
            binding.quickSymbolBar.bindEditor(editor);
        } else {
            binding.quickSymbolBar.setVisibility(View.GONE);
            if (!shouldShow || editor == null) {
                binding.quickSymbolBar.bindEditor(null);
            }
        }
    }

    private void updateDiagnosticBarVisibility() {
        if (viewModel == null || binding == null) return;
        AppSettings currentSettings = viewModel.getSettingsLiveData().getValue();
        boolean diagnosticsAllowed = currentSettings == null || currentSettings.enableDiagnostics;
        if (!diagnosticsAllowed) {
            binding.diagnosticBar.setVisibility(View.GONE);
            return;
        }
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer idx = viewModel.getActiveTabIndex().getValue();
        if (files == null || idx == null || idx < 0 || idx >= files.size()) {
            binding.diagnosticBar.setVisibility(View.GONE);
            return;
        }
        EditorFile activeFile = files.get(idx);
        if (!isFileDiagnosable(activeFile)) {
            binding.diagnosticBar.setVisibility(View.GONE);
            return;
        }
        // Diagnostics only apply when an interactive code editor is active.
        // In preview mode (e.g. Markdown/SVG/CSV in WebPreviewViewer) or for non-code viewers,
        // no editor bridge runs diagnostics and the bar must be hidden.
        if (!(activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) || getActiveCodeEditor() == null) {
            binding.diagnosticBar.setVisibility(View.GONE);
            return;
        }
        CodeEditText editor = getActiveCodeEditor();
        boolean isEmpty = (editor != null) ? editor.length() == 0 : (activeFile.getContent() == null || activeFile.getContent().trim().isEmpty());
        if (isEmpty) {
            binding.diagnosticBar.setVisibility(View.GONE);
            return;
        }
        binding.diagnosticBar.setVisibility(View.VISIBLE);
        int[] counts = viewModel.getActiveFileDiagnostics().getValue();
        if (counts != null) {
            binding.diagnosticBar.update(counts[0], counts[1], counts[2]);
        } else {
            binding.diagnosticBar.setLoading();
        }
    }

    private void executeActiveFilePreviewIntent() {
        EditorPreviewHelper.executeActiveFilePreviewIntent(this, viewModel, localWebServer);
    }

    private void setupObservers() {
        viewModel.getSettingsLiveData().observe(this, settings -> {
            if (settings == null) return;
            int mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
            if (settings.theme == AppSettings.Theme.DARK) mode = AppCompatDelegate.MODE_NIGHT_YES;
            else if (settings.theme == AppSettings.Theme.LIGHT)
                mode = AppCompatDelegate.MODE_NIGHT_NO;
            AppCompatDelegate.setDefaultNightMode(mode);

            // Apply updated settings live to the active viewer without resetting scroll/buffer state
            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).applySettings(settings);
            } else if (activeViewer != null) {
                int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
                List<EditorFile> files = viewModel.getOpenFiles().getValue();
                if (files != null && activeIndex >= 0 && activeIndex < files.size()) {
                    activeViewer.bindFile(files.get(activeIndex), viewModel);
                }
            }
            binding.tabBar.setAutoSaveOn(settings.autoSave);
            updateDiagnosticBarVisibility();
            binding.quickSymbolBar.setSymbols(settings.getQuickSymbolsList());
            updateQuickSymbolBarVisibility();
            updateToolbarVisibility();
        });

        viewModel.getIsEditorLoading().observe(this, isLoading -> {
            if (isLoading != null && isLoading) {
                binding.progressEditorLoading.setVisibility(View.VISIBLE);
                binding.viewerContainer.setVisibility(View.GONE);
                binding.layoutEmptyEditor.setVisibility(View.GONE);
            } else {
                binding.progressEditorLoading.setVisibility(View.GONE);
                List<EditorFile> files = viewModel.getOpenFiles().getValue();
                if (files != null && !files.isEmpty()) {
                    binding.viewerContainer.setVisibility(View.VISIBLE);
                    binding.layoutEmptyEditor.setVisibility(View.GONE);

                    // setText() in CodeEditText dispatches prepareLoad to a CPU background
                    // thread. The viewerContainer was GONE while that work ran, so when
                    // applyLoaded() called invalidate(), the view was hidden and didn't draw.
                    // Now that the container is VISIBLE, post a re-bind on the next frame so
                    // the active viewer is refreshed with its content correctly rendered.
                    Integer activeIdx = viewModel.getActiveTabIndex().getValue();
                    if (activeIdx != null && activeIdx >= 0 && activeIdx < files.size() && activeViewer != null) {
                        final EditorFile activeFile = files.get(activeIdx);
                        binding.viewerContainer.post(() -> {
                            activeViewer.bindFile(activeFile, viewModel);
                            CodeEditText editor = getActiveCodeEditor();
                            if (editor != null && !isReadOnly) {
                                editor.requestFocus();
                            }
                            if (editor != null) {
                                updateQuickSymbolBarVisibility();
                            }
                            UiUtils.hideKeyboard(EditorActivity.this);
                        });
                    }
                } else {
                    binding.viewerContainer.setVisibility(View.GONE);
                    binding.layoutEmptyEditor.setVisibility(View.VISIBLE);
                }

                // Session restore is complete — now it is safe to open the externally-requested
                // file. Doing this here avoids the race where restoreTabsFromState() would wipe
                // the file from openFilesLiveData if we opened it earlier in onCreate().
                if (pendingOpenFilePath != null) {
                    String path = pendingOpenFilePath;
                    String sourceUri = pendingOpenSourceUri;
                    pendingOpenFilePath = null;
                    pendingOpenSourceUri = null;
                    File file = new File(path);
                    if (file.exists() && file.isFile()) {
                        if (sourceUri != null) {
                            viewModel.openFile(file, sourceUri);
                        } else {
                            viewModel.openFile(file);
                        }
                    }
                }
            }
        });

        viewModel.getOpenFiles().observe(this, files -> {
            int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
            boolean isLoading = viewModel.getIsEditorLoading().getValue() != null && viewModel.getIsEditorLoading().getValue();
            if (files != null && !files.isEmpty()) {
                if (!isLoading) {
                    binding.layoutEmptyEditor.setVisibility(View.GONE);
                    binding.viewerContainer.setVisibility(View.VISIBLE);
                }
                binding.tabBar.setVisibility(View.VISIBLE);
                binding.tabBar.setTabs(files, activeIndex);
                updateBreadcrumbVisibility();

                if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer && activeIndex >= 0 && activeIndex < files.size()) {
                    EditorFile currentActiveFile = files.get(activeIndex);
                    com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer cfv = (com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer;
                    if (cfv.getCodeEditor() != null) {
                        File editorFile = cfv.getCodeEditor().getCurrentFile();
                        boolean fileChanged = (editorFile == null && currentActiveFile.getFile() != null)
                                || (editorFile != null && !isSameFile(editorFile, currentActiveFile.getFile()));
                        if (fileChanged) {
                            cfv.getCodeEditor().setCurrentFile(currentActiveFile.getFile());
                            cfv.getCodeEditor().setFileType(currentActiveFile.getFileType());
                            if (cfv.getLspBridge() != null && currentActiveFile.getFile() != null) {
                                cfv.getLspBridge().setFile(currentActiveFile.getFile());
                            }
                        }
                    }
                }
            } else {
                if (!isLoading) {
                    binding.layoutEmptyEditor.setVisibility(View.VISIBLE);
                    binding.viewerContainer.setVisibility(View.GONE);
                }
                binding.tabBar.setVisibility(View.GONE);
                binding.diagnosticBar.setVisibility(View.GONE);
                binding.quickSymbolBar.setVisibility(View.GONE);
                binding.quickSymbolBar.bindEditor(null);
                updateBreadcrumbVisibility();

                // Hide keyboard
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);

                // Hide all toolbar buttons except ivViewPreview (keep visible if server is running)
                binding.ivTogglePreview.setVisibility(View.GONE);
                boolean isServerRunning = localWebServer != null && localWebServer.isRunning();
                binding.ivViewPreview.setVisibility(isServerRunning ? View.VISIBLE : View.GONE);
                updateToolbarVisibility();
            }
        });

        viewModel.getRefactoredFiles().observe(this, modifiedFiles -> {
            if (modifiedFiles == null || modifiedFiles.isEmpty()) return;
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            if (files == null || files.isEmpty()) return;

            for (File f : modifiedFiles) {
                if (f == null) continue;
                boolean updatedViewer = false;
                String fallbackContent = null;
                for (EditorFile ef : files) {
                    if (ef.getFile() != null && isSameFile(f, ef.getFile()) && ef.getContent() != null) {
                        fallbackContent = ef.getContent();
                        IFileViewer viewer = viewerManager != null ? viewerManager.getViewer(ef.getId()) : null;
                        if (viewer instanceof CodeFileViewer) {
                            ((CodeFileViewer) viewer).updateRefactoredContent(ef.getContent());
                            updatedViewer = true;
                        }
                    }
                }
                if (!updatedViewer && fallbackContent != null && activeViewer instanceof CodeFileViewer) {
                    Integer activeIdx = viewModel.getActiveTabIndex().getValue();
                    EditorFile activeFile = (activeIdx != null && activeIdx >= 0 && activeIdx < files.size())
                            ? files.get(activeIdx)
                            : null;
                    if (activeFile != null && activeFile.getFile() != null && isSameFile(f, activeFile.getFile())) {
                        ((CodeFileViewer) activeViewer).updateRefactoredContent(fallbackContent);
                    }
                }
            }
        });

        viewModel.getExternallyChangedFiles().observe(this, modifiedFiles -> {
            if (modifiedFiles == null || modifiedFiles.isEmpty()) return;
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            if (files == null || files.isEmpty()) return;

            for (File f : modifiedFiles) {
                if (f == null) continue;
                for (EditorFile ef : files) {
                    if (ef.getFile() != null && isSameFile(f, ef.getFile())) {
                        IFileViewer viewer = viewerManager != null ? viewerManager.getViewer(ef.getId()) : null;
                        if (viewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                            com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer cfv = (com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) viewer;
                            if (ef.getContent() != null) {
                                cfv.reloadExternalContent(ef.getContent());
                            }
                        } else if (viewer instanceof com.cocode.vcode.ide.ui.editor.viewer.WebPreviewViewer) {
                            viewer.bindFile(ef, viewModel);
                        }
                        break;
                    }
                }
            }
        });

        viewModel.getActiveTabIndex().observe(this, index -> {
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            if (files != null && index >= 0 && index < files.size()) {
                EditorFile activeFile = files.get(index);
                binding.tabBar.setActiveTab(index);

                String relPath = activeFile.getRelativePath(viewModel.getProjectRoot());
                updateBreadcrumbVisibility();

                FileType fileType = activeFile.getFileType();
                boolean supportsInlinePreview = LanguageHub.getInstance().supportsInlinePreview(fileType);
                boolean isPreview = supportsInlinePreview && viewModel.getPreviewState(relPath);
                // Don't default to preview mode for empty files (freshly created)
                if (isPreview && !viewModel.hasExplicitPreviewState(relPath)) {
                    String content = activeFile.getContent();
                    if (content == null || content.trim().isEmpty()) {
                        isPreview = false;
                    }
                }
                updateActiveViewer(activeFile, isPreview);
                updateDiagnosticBarVisibility();
            }
            updateToolbarVisibility();
        });

        viewModel.getActiveFileDiagnostics().observe(this, counts -> {
            updateDiagnosticBarVisibility();
            if (binding.diagnosticBar.getVisibility() != View.VISIBLE) {
                return;
            }
            if (counts != null) {
                binding.diagnosticBar.update(counts[0], counts[1], counts[2]);
            } else {
                binding.diagnosticBar.setLoading();
            }
        });
    }

    private void updateBreadcrumbVisibility() {
        if (viewModel == null || binding == null) return;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer index = viewModel.getActiveTabIndex().getValue();
        if (files != null && !files.isEmpty() && index != null && index >= 0 && index < files.size()) {
            EditorFile activeFile = files.get(index);
            if (activeFile.getFileType() == FileType.API_TESTER || activeFile.getFileType() == FileType.TERMINAL) {
                binding.breadcrumb.setVisibility(View.GONE);
            } else {
                binding.breadcrumb.setVisibility(View.VISIBLE);
                String relPath = activeFile.getRelativePath(viewModel.getProjectRoot());
                binding.breadcrumb.updateBasePath(viewModel.getProjectName(), relPath);
            }
        } else {
            binding.breadcrumb.setVisibility(View.GONE);
        }
    }

    private boolean isFileDiagnosable(EditorFile file) {
        return file != null && LanguageHub.getInstance().supportsDiagnostics(file.getFileType());
    }

    private void updateActiveViewer(EditorFile activeFile, boolean isPreview) {
        IFileViewer targetViewer = viewerManager.getOrCreateViewer(this, activeFile, isPreview);
        if (activeViewer == targetViewer) {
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
        View viewerView = activeViewer.getView(this, binding.viewerContainer);

        // Ensure the view is added to the container
        if (viewerView.getParent() == null) {
            binding.viewerContainer.addView(viewerView);
        }

        // Hide all other views, show this one
        for (int i = 0; i < binding.viewerContainer.getChildCount(); i++) {
            View child = binding.viewerContainer.getChildAt(i);
            child.setVisibility(child == viewerView ? View.VISIBLE : View.GONE);
        }

        activeViewer.bindFile(activeFile, viewModel);
        activeViewer.onResume();

        updateQuickSymbolBarVisibility();

        applyReadOnlyState();

        // Update toggle button UI
        FileType type = activeFile.getFileType();
        if (LanguageHub.getInstance().supportsInlinePreview(type)) {
            binding.ivTogglePreview.setVisibility(View.VISIBLE);
            if (isPreview) {
                binding.ivTogglePreview.setImageResource(R.drawable.ic_code);
            } else {
                binding.ivTogglePreview.setImageResource(
                        FileIconHelper.getPreviewIconResId(
                                LanguageHub.getInstance().getPreviewKind(type)));
            }
        } else {
            binding.ivTogglePreview.setVisibility(View.GONE);
        }

        if (binding.findReplaceBar.getVisibility() == View.VISIBLE) {
            binding.findReplaceBar.slideUp();
        }

        updateIndexingCardMargin();
        updateDiagnosticBarVisibility();
    }

    private void handleTabClose(int index) {
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        if (files == null || index < 0 || index >= files.size()) return;

        if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
            ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
        }
        viewModel.syncAllOpenFilesToIndex();

        EditorFile file = files.get(index);
        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        boolean confirm = settings == null || settings.confirmOnTabClose;

        Runnable doClose = () -> {
            viewerManager.destroyViewer(file.getId());
            viewModel.closeFile(index);
            // Revert LSP index to disk state since the live editor buffer is gone
            if (!file.isBinaryAsset() && file.getFile() != null) {
                com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().revertToDisk(file.getFile());
            }
        };

        if (file.isDirty() && confirm) {
            showSingleFileUnsavedDialog(file, index, doClose);
        } else {
            doClose.run();
        }
    }

    private void showOverflowMenu() {
        EditorMenuHelper.MenuCallbacks callbacks = new EditorMenuHelper.MenuCallbacks() {
            @Override
            public void onShowFindReplace() {
                showFindReplaceBar();
            }

            @Override
            public void onToggleReadOnly() {
                toggleReadOnly();
            }

            @Override
            public void onFormatCode() {
                formatCurrentFile();
            }

            @Override
            public void onGoToLine() {
                showGoToLineDialog();
            }

            @Override
            public void onExtractTags(com.cocode.vcode.ide.utils.TagExtractor.Type type) {
                extractTagsFromCurrentFile(type);
            }

            @Override
            public void onNavigateWithUnsavedCheck(Runnable action) {
                navigateWithUnsavedCheck(action);
            }

            @Override
            public boolean isReadOnly() {
                return isReadOnly;
            }
        };

        String projectName = getIntent().getStringExtra(EXTRA_PROJECT_NAME);
        EditorMenuHelper.showOverflowMenu(this, viewModel, getSupportFragmentManager(), projectName, callbacks);
    }

    private void extractTagsFromCurrentFile(com.cocode.vcode.ide.utils.TagExtractor.Type type) {
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();
        CodeEditText editor = getActiveCodeEditor();

        if (files == null || activeIndex == null || activeIndex < 0 || activeIndex >= files.size() || editor == null) {
            android.widget.Toast.makeText(this, R.string.vcode_no_file_open_to_format, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }

        EditorFile activeFile = files.get(activeIndex);
        if (activeFile.getFileType() != com.cocode.vcode.ide.core.model.FileType.HTML) {
            android.widget.Toast.makeText(this, R.string.vcode_extract_tags_html_only, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }

        com.cocode.vcode.ide.ui.sheets.editor.ExtractTagsBottomSheet.show(getSupportFragmentManager(), type, (filename, extractType) -> {
            CodeEditText codeEditor = getActiveCodeEditor();
            if (codeEditor != null) {
                String text = codeEditor.getText().toString();
                com.cocode.vcode.ide.utils.TagExtractor.Result result = com.cocode.vcode.ide.utils.TagExtractor.extract(text, extractType, filename);
                if (result.success) {
                    java.io.File currentFile = activeFile.getFile();
                    java.io.File newFile = new java.io.File(currentFile.getParentFile(), filename);
                    try {
                        com.cocode.vcode.ide.core.model.FileType targetLang = (extractType == com.cocode.vcode.ide.utils.TagExtractor.Type.STYLE) ? com.cocode.vcode.ide.core.model.FileType.CSS : com.cocode.vcode.ide.core.model.FileType.JAVASCRIPT;
                        String formatted = com.cocode.vcode.ide.utils.CodeFormatter.format(result.extractedContent, targetLang);
                        com.cocode.vcode.ide.utils.FileUtils.writeFile(newFile, formatted);
                        codeEditor.replaceRange(0, codeEditor.length(), result.modifiedHtml);
                        viewModel.saveAll();
                        viewModel.refreshFileTree();
                        android.widget.Toast.makeText(EditorActivity.this, getString(R.string.vcode_extracted_to_file, filename), android.widget.Toast.LENGTH_SHORT).show();
                    } catch (java.io.IOException e) {
                        android.widget.Toast.makeText(EditorActivity.this, getString(R.string.vcode_failed_to_write_file, e.getMessage()), android.widget.Toast.LENGTH_SHORT).show();
                    }
                } else {
                    android.widget.Toast.makeText(EditorActivity.this, result.errorMessage, android.widget.Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    public void toggleReadOnly() {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText == null) {
            return;
        }
        isReadOnly = !isReadOnly;
        applyReadOnlyState();
        int msgRes = isReadOnly ? R.string.vcode_read_only_enabled : R.string.vcode_read_only_disabled;
        Toast.makeText(this, msgRes, Toast.LENGTH_SHORT).show();
    }

    private void applyReadOnlyState() {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText != null) {
            codeEditText.setFocusable(!isReadOnly);
            codeEditText.setFocusableInTouchMode(!isReadOnly);
            codeEditText.setCursorVisible(!isReadOnly);
            if (!isReadOnly) {
                codeEditText.requestFocus();
            } else {
                codeEditText.clearFocus();
                UiUtils.hideKeyboard(this);
            }
        }
    }

    private void showFindReplaceBar() {
        if (binding.findReplaceBar.getVisibility() == View.VISIBLE) {
            binding.findReplaceBar.slideUp();
        } else {
            CodeEditText codeEditText = getActiveCodeEditor();
            if (codeEditText != null) binding.findReplaceBar.setEditor(codeEditText);
            binding.findReplaceBar.slideDown();
        }
    }

    private void saveCurrentEditorState() {
        if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
            com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer cfv = (com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer;
            cfv.flushContentToViewModel();
            if (cfv.isPositionRestoring()) {
                return;
            }
        }
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText != null && !codeEditText.isSettingText()) {
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            Integer activeIndex = viewModel.getActiveTabIndex().getValue();
            if (files != null && activeIndex != null && activeIndex >= 0 && activeIndex < files.size()) {
                EditorFile activeFile = files.get(activeIndex);
                if (!activeFile.isBinaryAsset() && codeEditText.getTag() != null && codeEditText.getTag().equals(activeFile.getId())) {
                    viewModel.updateActiveFileState(codeEditText.getSelectionStart(), codeEditText.getScrollY());
                }
            }
        }
    }

    @Override
    public void onFileSelected(FileNode fileNode) {
        if (fileNode == null || fileNode.getFile() == null) return;
        File file = fileNode.getFile();
        viewModel.preloadFile(file);

        if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            pendingDrawerAction = () -> openSelectedFile(file);
            binding.drawerLayout.closeDrawer(GravityCompat.START);
        } else {
            openSelectedFile(file);
        }
    }

    @Override
    public void onFindInFile(FileNode fileNode) {
        if (fileNode == null || fileNode.getFile() == null) return;
        File file = fileNode.getFile();
        viewModel.preloadFile(file);

        if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            pendingDrawerAction = () -> {
                openSelectedFile(file);
                showFindReplaceBar();
            };
            binding.drawerLayout.closeDrawer(GravityCompat.START);
        } else {
            openSelectedFile(file);
            showFindReplaceBar();
        }
    }

    private void openSelectedFile(File file) {
        if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
            ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
        }
        viewModel.syncAllOpenFilesToIndex();
        saveCurrentEditorState();
        viewModel.openFile(file);
    }

    private void showGoToLineDialog() {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText == null || codeEditText.getText() == null) return;

        int maxLines = Math.max(1, codeEditText.getLineCount());

        GoToLineBottomSheet sheet = new GoToLineBottomSheet();
        sheet.setMaxLines(maxLines);
        sheet.setListener(this::jumpToLine);
        sheet.show(getSupportFragmentManager(), "GoToLineSheet");
    }

    private void showProblemsSheet() {
        ProblemsBottomSheet sheet = new ProblemsBottomSheet();
        sheet.setListener(new ProblemsBottomSheet.ProblemListener() {
            @Override
            public void onProblemSelected(Problem problem) {
                if (problem != null) {
                    jumpToPosition(problem.getFile(), problem.getLine(), problem.getColumn());
                }
            }

            @Override
            public void onQuickFixSelected(Problem problem, View anchorView) {
                if (problem != null) {
                    jumpToPosition(problem.getFile(), problem.getLine(), problem.getColumn());
                    CodeEditText editor = getActiveCodeEditor();
                    if (editor != null) {
                        List<CodeAction> fixes = LspEditorBridge.getCodeActionsForProblem(problem, editor);
                        if (fixes.size() == 1) {
                            CodeAction action = fixes.get(0);
                            if (action.edit != null) {
                                editor.applyWorkspaceEdit(action.edit);
                            }
                            editor.removeProblem(problem);
                            if (viewModel != null) {
                                viewModel.removeProblem(problem);
                            }
                            binding.quickSymbolBar.checkQuickFixAvailable();
                        } else if (fixes.size() > 1) {
                            View anchor = anchorView != null ? anchorView : binding.quickSymbolBar;
                            CustomPopupMenu popup = new CustomPopupMenu(anchor.getContext(), anchor);
                            popup.setTokenView(editor);
                            popup.setCardBackgroundColor(androidx.core.content.ContextCompat.getColor(anchor.getContext(), R.color.vcode_bg_surface));
                            popup.setTextColor(androidx.core.content.ContextCompat.getColor(anchor.getContext(), R.color.vcode_text_primary));
                            for (int i = 0; i < fixes.size(); i++) {
                                final CodeAction fix = fixes.get(i);
                                popup.addItem(R.drawable.ic_lightbulb, R.color.vcode_accent_warning, fix.title, () -> {
                                    if (fix.edit != null) {
                                        editor.applyWorkspaceEdit(fix.edit);
                                    }
                                    editor.removeProblem(problem);
                                    if (viewModel != null) {
                                        viewModel.removeProblem(problem);
                                    }
                                    binding.quickSymbolBar.checkQuickFixAvailable();
                                });
                            }
                            popup.show();
                        }
                    }
                }
            }

            @Override
            public void onQuickFixSelected(Problem problem) {
                onQuickFixSelected(problem, null);
            }
        });
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();
        if (activeIndex != null && activeIndex >= 0) {
            List<EditorFile> openFiles = viewModel.getOpenFiles().getValue();
            if (openFiles != null && activeIndex < openFiles.size()) {
                sheet.setFilterFile(openFiles.get(activeIndex).getFile());
            }
        }
        sheet.show(getSupportFragmentManager(), "ProblemsSheet");
    }

    public void jumpToPosition(int line, int column) {
        CodeEditText codeEditText = getActiveCodeEditor();
        if (codeEditText == null) return;
        codeEditText.goToPosition(line, column);
    }

    public void jumpToPosition(File file, int line, int column) {
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();
        List<EditorFile> openFiles = viewModel.getOpenFiles().getValue();
        boolean isAlreadyActive = false;
        if (file != null && activeIndex != null && activeIndex >= 0 && openFiles != null && activeIndex < openFiles.size()) {
            File activeFile = openFiles.get(activeIndex).getFile();
            if (activeFile != null && activeFile.equals(file)) {
                isAlreadyActive = true;
            }
        }
        if (isAlreadyActive) {
            jumpToPosition(line, column);
        } else if (file != null) {
            viewModel.openFile(file);
            binding.viewerContainer.postDelayed(() -> jumpToPosition(line, column), 300);
        }
    }

    public void jumpToLine(int line) {
        jumpToPosition(line, 1);
    }

    private void formatCurrentFile() {
        CodeEditText codeEditText = getActiveCodeEditor();
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();

        if (files == null || activeIndex == null || activeIndex < 0 || activeIndex >= files.size() || codeEditText == null) {
            Toast.makeText(this, R.string.vcode_no_file_open_to_format, Toast.LENGTH_SHORT).show();
            return;
        }

        EditorFile activeFile = files.get(activeIndex);
        if (activeFile.isBinaryAsset()) {
            Toast.makeText(this, R.string.vcode_cannot_format_a_media_asset, Toast.LENGTH_SHORT).show();
            return;
        }

        String fileName = activeFile.getFile().getName().toLowerCase();
        if (fileName.endsWith(".min.js") || fileName.endsWith(".min.css")) {
            Toast.makeText(this, R.string.vcode_cannot_format_minified, Toast.LENGTH_SHORT).show();
            return;
        }

        String rawCode = java.util.Objects.requireNonNull(codeEditText.getText()).toString();
        FileType lang = activeFile.getFileType();
        int originalCursor = codeEditText.getSelectionStart();

        java.util.List<com.cocode.vcode.ide.core.model.Problem> bracketProblems = com.cocode.vcode.ide.core.editor.indent.BracketMatcher.findMismatches(activeFile.getFile(), rawCode);
        if (bracketProblems != null && !bracketProblems.isEmpty()) {
            Toast.makeText(this, R.string.vcode_cannot_format_unbalanced_brackets, Toast.LENGTH_SHORT).show();
            return;
        }

        Toast.makeText(this, R.string.vcode_formatting, Toast.LENGTH_SHORT).show();

        // Check if LSP bridge is available and active for formatting
        if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
            com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer cfv = (com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer;
            if (cfv.getLspBridge() != null && cfv.getLspBridge().isLspActive()) {
                cfv.getLspBridge().requestFormatting(new com.cocode.vcode.ide.core.lsp.LspCallback<List<com.cocode.vcode.ide.core.lsp.model.TextEdit>>() {
                    @Override
                    public void onResult(List<com.cocode.vcode.ide.core.lsp.model.TextEdit> edits) {
                        if (edits != null && !edits.isEmpty()) {
                            codeEditText.applyTextEdits(edits);
                            String newContent = codeEditText.getTextAsString();
                            activeFile.setContent(newContent);
                            activeFile.setDirty(true);
                            viewModel.notifyFileDirtyStatusChanged();
                            viewModel.triggerAutoSave();
                            Toast.makeText(EditorActivity.this, R.string.vcode_formatted_successfully, Toast.LENGTH_SHORT).show();
                        } else if (edits != null) {
                            Toast.makeText(EditorActivity.this, R.string.vcode_code_is_already_formatted, Toast.LENGTH_SHORT).show();
                        } else {
                            formatWithFallbackFormatter(activeFile, codeEditText, rawCode, lang);
                        }
                    }

                    @Override
                    public void onError(String error) {
                        formatWithFallbackFormatter(activeFile, codeEditText, rawCode, lang);
                    }
                });
                return;
            }
        }

        formatWithFallbackFormatter(activeFile, codeEditText, rawCode, lang);
    }

    private void formatWithFallbackFormatter(EditorFile activeFile, CodeEditText codeEditText, String rawCode, FileType lang) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            String formattedCode = CodeFormatter.format(rawCode, lang);
            ExecutorProvider.getInstance().runOnMain(() -> {
                String normalizedFormatted = formattedCode;
                if (normalizedFormatted != null) {
                    if (!rawCode.endsWith("\n") && normalizedFormatted.endsWith("\n")) {
                        normalizedFormatted = normalizedFormatted.substring(0, normalizedFormatted.length() - 1);
                    } else if (rawCode.endsWith("\n") && !normalizedFormatted.endsWith("\n")) {
                        normalizedFormatted = normalizedFormatted + "\n";
                    }
                }

                if (!rawCode.equals(normalizedFormatted) && normalizedFormatted != null) {
                    activeFile.setContent(normalizedFormatted);
                    activeFile.setDirty(true);
                    viewModel.notifyFileDirtyStatusChanged();
                    viewModel.triggerAutoSave();

                    codeEditText.formatText(normalizedFormatted);
                    Toast.makeText(this, R.string.vcode_formatted_successfully, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, R.string.vcode_code_is_already_formatted, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void navigateWithUnsavedCheck(Runnable navigateAction) {
        if (activeViewer != null) {
            activeViewer.flushContentToViewModel();
        }
        viewModel.syncAllOpenFilesToIndex();

        AppSettings settings = viewModel.getSettingsLiveData().getValue();
        if (settings != null && settings.autoSave) {
            if (viewModel.hasUnsavedFiles()) {
                viewModel.saveAll(navigateAction);
            } else {
                navigateAction.run();
            }
            return;
        }

        if (viewModel.hasUnsavedFiles()) {
            showMultipleFilesUnsavedDialog(navigateAction);
        } else {
            navigateAction.run();
        }
    }

    private void showSingleFileUnsavedDialog(EditorFile file, int index, Runnable doClose) {
        DialogUnsavedChangesBinding dialogBinding = DialogUnsavedChangesBinding.inflate(getLayoutInflater());
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setView(dialogBinding.getRoot())
                .setCancelable(true)
                .create();

        FontManager fm = FontManager.getInstance();
        dialogBinding.tvDialogTitle.setTypeface(fm.getUiSemiBold(this));
        dialogBinding.tvDialogDesc.setTypeface(fm.getUiMedium(this));
        dialogBinding.btnSave.setTypeface(fm.getUiSemiBold(this));
        dialogBinding.btnDiscard.setTypeface(fm.getUiSemiBold(this));
        dialogBinding.btnCancel.setTypeface(fm.getUiSemiBold(this));

        dialogBinding.tvDialogTitle.setText(R.string.vcode_unsaved_changes_2);
        dialogBinding.tvDialogDesc.setText(getString(R.string.vcode_save_changes_to_file_before_closing, file.getFileName()));
        dialogBinding.btnSave.setText(R.string.vcode_save_close);
        dialogBinding.btnDiscard.setText(R.string.vcode_discard_2);

        dialogBinding.btnSave.setOnClickListener(v -> {
            dialog.dismiss();
            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
            }
            viewModel.syncAllOpenFilesToIndex();
            viewModel.saveFile(index, doClose);
        });
        dialogBinding.btnDiscard.setOnClickListener(v -> {
            dialog.dismiss();
            doClose.run();
        });
        dialogBinding.btnCancel.setOnClickListener(v -> dialog.dismiss());

        dialog.show();

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenWidth = getResources().getDisplayMetrics().widthPixels;
            int maxWidth = getResources().getDimensionPixelSize(R.dimen.dialog_max_width);
            int targetWidth = Math.min((int) (screenWidth * 0.92f), maxWidth);
            dialog.getWindow().setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void showMultipleFilesUnsavedDialog(Runnable navigateAction) {
        DialogUnsavedChangesBinding dialogBinding = DialogUnsavedChangesBinding.inflate(getLayoutInflater());
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setView(dialogBinding.getRoot())
                .setCancelable(true)
                .create();

        FontManager fm = FontManager.getInstance();
        dialogBinding.tvDialogTitle.setTypeface(fm.getUiSemiBold(this));
        dialogBinding.tvDialogDesc.setTypeface(fm.getUiMedium(this));
        dialogBinding.btnSave.setTypeface(fm.getUiSemiBold(this));
        dialogBinding.btnDiscard.setTypeface(fm.getUiSemiBold(this));
        dialogBinding.btnCancel.setTypeface(fm.getUiSemiBold(this));

        dialogBinding.tvDialogTitle.setText(R.string.vcode_unsaved_changes);
        dialogBinding.tvDialogDesc.setText(R.string.vcode_you_have_unsaved_files_save);
        dialogBinding.btnSave.setText(R.string.vcode_save_all);
        dialogBinding.btnDiscard.setText(R.string.vcode_discard);

        dialogBinding.btnSave.setOnClickListener(v -> {
            dialog.dismiss();
            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
            }
            viewModel.syncAllOpenFilesToIndex();
            viewModel.saveAll(navigateAction);
        });
        dialogBinding.btnDiscard.setOnClickListener(v -> {
            dialog.dismiss();
            navigateAction.run();
        });
        dialogBinding.btnCancel.setOnClickListener(v -> dialog.dismiss());

        dialog.show();

        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenWidth = getResources().getDisplayMetrics().widthPixels;
            int maxWidth = getResources().getDimensionPixelSize(R.dimen.dialog_max_width);
            int targetWidth = Math.min((int) (screenWidth * 0.92f), maxWidth);
            dialog.getWindow().setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (viewModel != null) {
            viewModel.stopFileWatcher();
        }
        if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
            ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).flushContentToViewModel();
        }
        saveCurrentEditorState();
        if (viewModel != null) viewModel.onStopSync();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (viewModel != null) {
            viewModel.reloadSettings();
            viewModel.startFileWatcher();
            viewModel.refreshFileTree();
            viewModel.validateOpenFilesWithDisk();
        }
        if (activeViewer != null) {
            activeViewer.onResume();
        }
    }

    @Override
    protected void onDestroy() {
        if (indexingProgressListener != null) {
            com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.getInstance().removeProgressListener(indexingProgressListener);
        }
        if (binding != null && binding.cardIndexingStatus != null) {
            binding.cardIndexingStatus.getRoot().removeCallbacks(hideIndexingCardRunnable);
        }
        if (projectDirectory != null) {
            com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                    new com.cocode.vcode.ide.core.events.ProjectEvent.ProjectClosedEvent(projectDirectory));
        }
        super.onDestroy();
        if (localWebServer != null) localWebServer.stop();
        ServerNotificationHelper.cancelServerNotification(this);
        if (viewerManager != null) viewerManager.destroyAll();
        com.cocode.vcode.ide.core.terminal.pty.PtyBridge.reapDeadProcesses();
    }

    @Override
    public void reportDiagnosticLoading(File file) {
        if (viewModel != null) {
            viewModel.setDiagnosticLoading(file);
        }
    }

    @Override
    public void reportProblems(File file, List<Problem> problems) {
        if (viewModel != null) {
            viewModel.reportProblems(file, problems);
        }
    }

    @Override
    public void navigateToLocation(com.cocode.vcode.ide.core.lsp.model.LspLocation result) {
        if (result == null || result.uri == null || result.uri.trim().isEmpty()) {
            Toast.makeText(this, R.string.vcode_lsp_no_definition_found, Toast.LENGTH_SHORT).show();
            return;
        }

        File target = FileUtils.fileFromUri(result.uri);
        if (target == null) {
            Toast.makeText(this, R.string.vcode_lsp_no_definition_found, Toast.LENGTH_SHORT).show();
            return;
        }

        boolean isAlreadyOpen = false;
        if (viewModel != null && viewModel.getOpenFiles() != null) {
            List<EditorFile> openFiles = viewModel.getOpenFiles().getValue();
            if (openFiles != null) {
                for (EditorFile ef : openFiles) {
                    if (ef != null && ef.getFile() != null && FileUtils.isSameFile(ef.getFile(), target)) {
                        isAlreadyOpen = true;
                        break;
                    }
                }
            }
        }

        if (!isAlreadyOpen && !target.exists()) {
            Toast.makeText(this, R.string.vcode_lsp_no_definition_found, Toast.LENGTH_SHORT).show();
            return;
        }

        if (viewModel != null) {
            viewModel.openFile(target);
        }

        int line = result.range != null && result.range.start != null ? result.range.start.line + 1 : 1;
        boolean hasSpecificSymbolRange = result.range != null 
                && ((result.range.start != null && result.range.start.line > 0)
                || (result.range.end != null && (result.range.end.line > 0 || result.range.end.character > 0)));
        if (hasSpecificSymbolRange || isAlreadyOpen || line > 1) {
            binding.viewerContainer.postDelayed(() -> {
                CodeEditText editor = getActiveCodeEditor();
                if (editor != null) {
                    editor.goToLine(line);
                }
            }, 300);
        }
    }

    @Override
    public void showReferences(List<com.cocode.vcode.ide.core.lsp.model.LspLocation> result) {
        if (result == null || result.isEmpty()) {
            Toast.makeText(this, R.string.vcode_no_usages_found, Toast.LENGTH_SHORT).show();
            return;
        }

        CodeEditText editor = getActiveCodeEditor();
        String query = "";
        if (editor != null && editor.getText() != null) {
            query = com.cocode.vcode.ide.core.lsp.SymbolExtractor.extractWord(
                    editor.getText().toString(), editor.getSelectionStart());
        }

        ProjectSearchBottomSheet sheet = new ProjectSearchBottomSheet();
        sheet.setUsages(getString(R.string.vcode_find_usages), query, result);
        sheet.setListener(this::jumpToPosition);
        sheet.show(getSupportFragmentManager(), "FindUsages");
    }

    @Override
    public void reportBreadcrumbSymbols(File file, List<BreadcrumbView.BreadcrumbSymbol> symbols) {
        if (viewModel == null || binding == null || file == null) return;
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer index = viewModel.getActiveTabIndex().getValue();
        if (files == null || index == null || index < 0 || index >= files.size()) return;

        EditorFile activeFile = files.get(index);
        if (activeFile == null || activeFile.getFile() == null || !isSameFile(activeFile.getFile(), file)) {
            return;
        }

        if (activeFile.getFileType() == FileType.API_TESTER || activeFile.getFileType() == FileType.TERMINAL) {
            binding.breadcrumb.setVisibility(View.GONE);
            return;
        }

        binding.breadcrumb.setVisibility(View.VISIBLE);
        String relPath = activeFile.getRelativePath(viewModel.getProjectRoot());
        binding.breadcrumb.setPathAndSymbols(viewModel.getProjectName(), relPath, symbols, symbol -> {
            if (activeViewer instanceof com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) {
                CodeEditText editor = ((com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer) activeViewer).getCodeEditor();
                if (editor != null && symbol.getStartOffset() >= 0 && symbol.getStartOffset() <= editor.length()) {
                    editor.setSelection(symbol.getStartOffset());
                    editor.ensureCursorVisible();
                }
            }
        });
    }

    private void setupIndexingProgressCard() {
        if (binding == null || binding.cardIndexingStatus == null) return;
        binding.cardIndexingStatus.tvIndexingTitle.setTypeface(FontManager.getInstance().getUiSemiBold(this));
        if (binding.cardIndexingStatus.tvIndexingPercentage != null) {
            binding.cardIndexingStatus.tvIndexingPercentage.setTypeface(FontManager.getInstance().getUiSemiBold(this));
        }

        indexingProgressListener = new com.cocode.vcode.ide.core.lsp.index.IndexingProgressListener() {
            @Override
            public void onIndexingStarted(int totalFiles) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isFinishing() || isDestroyed() || binding == null || binding.cardIndexingStatus == null) return;
                    View card = binding.cardIndexingStatus.getRoot();
                    card.removeCallbacks(hideIndexingCardRunnable);
                    card.animate().cancel();
                    updateIndexingCardMargin();

                    binding.cardIndexingStatus.ivIndexingIcon.animate().cancel();
                    binding.cardIndexingStatus.ivIndexingIcon.setRotation(0f);
                    binding.cardIndexingStatus.ivIndexingIcon.setImageResource(R.drawable.ic_arrows_rotate);
                    binding.cardIndexingStatus.ivIndexingIcon.setColorFilter(
                            ContextCompat.getColor(EditorActivity.this, R.color.vcode_accent_primary));
                    binding.cardIndexingStatus.ivIndexingIcon.animate()
                            .rotationBy(360f * 1000f)
                            .setDuration(1000L * 1000L)
                            .setInterpolator(new android.view.animation.LinearInterpolator())
                            .start();

                    binding.cardIndexingStatus.tvIndexingTitle.setText(R.string.vcode_indexing_in_progress);
                    if (binding.cardIndexingStatus.tvIndexingPercentage != null) {
                        binding.cardIndexingStatus.tvIndexingPercentage.setText(
                                String.format(getString(R.string.vcode_indexing_percent_format), 0));
                    }

                    if (card.getVisibility() != View.VISIBLE) {
                        card.setAlpha(0f);
                        card.setVisibility(View.VISIBLE);
                        card.post(() -> {
                            if (isFinishing() || isDestroyed() || binding == null || binding.cardIndexingStatus == null) return;
                            float startY = getIndexingCardOffscreenTranslationY();
                            card.setTranslationY(startY);
                            card.animate()
                                    .alpha(1f)
                                    .translationY(0f)
                                    .setDuration(350)
                                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.5f))
                                    .start();
                        });
                    } else {
                        card.animate().alpha(1f).translationY(0f).setDuration(200).start();
                    }
                });
            }

            @Override
            public void onIndexingProgress(int processedFiles, int totalFiles, String currentFileName) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isFinishing() || isDestroyed() || binding == null || binding.cardIndexingStatus == null) return;
                    int percent = totalFiles > 0 ? Math.min(99, Math.max(0, (int) ((processedFiles * 100f) / totalFiles))) : 0;
                    if (binding.cardIndexingStatus.tvIndexingPercentage != null) {
                        binding.cardIndexingStatus.tvIndexingPercentage.setText(
                                String.format(getString(R.string.vcode_indexing_percent_format), percent));
                    }
                });
            }

            @Override
            public void onIndexingCompleted(int totalIndexedSymbols, long durationMs) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isFinishing() || isDestroyed() || binding == null || binding.cardIndexingStatus == null) return;
                    binding.cardIndexingStatus.ivIndexingIcon.animate().cancel();
                    binding.cardIndexingStatus.ivIndexingIcon.setRotation(0f);
                    binding.cardIndexingStatus.ivIndexingIcon.setImageResource(R.drawable.ic_check);
                    binding.cardIndexingStatus.ivIndexingIcon.setColorFilter(
                            ContextCompat.getColor(EditorActivity.this, R.color.vcode_accent_success));
                    if (binding.cardIndexingStatus.tvIndexingPercentage != null) {
                        binding.cardIndexingStatus.tvIndexingPercentage.setText(
                                String.format(getString(R.string.vcode_indexing_percent_format), 100));
                    }

                    binding.cardIndexingStatus.getRoot().removeCallbacks(hideIndexingCardRunnable);
                    binding.cardIndexingStatus.getRoot().postDelayed(hideIndexingCardRunnable, 1000L);
                });
            }

            @Override
            public void onIndexingError(Throwable error) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    if (isFinishing() || isDestroyed() || binding == null || binding.cardIndexingStatus == null) return;
                    binding.cardIndexingStatus.ivIndexingIcon.animate().cancel();
                    binding.cardIndexingStatus.ivIndexingIcon.setRotation(0f);
                    binding.cardIndexingStatus.getRoot().removeCallbacks(hideIndexingCardRunnable);
                    binding.cardIndexingStatus.getRoot().postDelayed(hideIndexingCardRunnable, 1500L);
                });
            }
        };

        com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex.getInstance().addProgressListener(indexingProgressListener);
    }
}