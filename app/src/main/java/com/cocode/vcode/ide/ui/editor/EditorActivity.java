package com.cocode.vcode.ide.ui.editor;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.view.GravityCompat;
import androidx.core.view.OneShotPreDrawListener;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;

import android.net.Uri;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.events.ProjectEvent;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.PtyTransport;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.data.model.Project;
import com.cocode.vcode.ide.data.model.Result;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.databinding.ActivityEditorBinding;
import com.cocode.vcode.ide.di.IdeAppGraph;
import com.cocode.vcode.ide.ui.base.BaseActivity;
import com.cocode.vcode.ide.ui.editor.helper.ServerNotificationHelper;
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.IEditorCallback;
import com.cocode.vcode.ide.ui.editor.viewer.IFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.TerminalViewer;
import com.cocode.vcode.ide.ui.editor.viewer.ViewerManager;
import com.cocode.vcode.ide.ui.editor.viewer.WebPreviewViewer;
import com.cocode.vcode.ide.ui.filetree.FileTreeFragment;
import com.cocode.vcode.ide.ui.filetree.FileTreeStatePrefs;
import com.cocode.vcode.ide.ui.sheets.common.ActionItem;
import com.cocode.vcode.ide.ui.sheets.common.IconTintMode;
import com.cocode.vcode.ide.ui.sheets.common.InputFieldSpec;
import com.cocode.vcode.ide.ui.sheets.common.InputKind;
import com.cocode.vcode.ide.ui.sheets.common.InputSheetConfig;
import com.cocode.vcode.ide.ui.sheets.common.OptionsLayoutStyle;
import com.cocode.vcode.ide.ui.sheets.common.OptionsSheetConfig;
import com.cocode.vcode.ide.ui.sheets.common.SelectionMode;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputBottomSheet;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedOptionsBottomSheet;
import com.cocode.vcode.ide.ui.sheets.common.ValidationRule;
import com.cocode.focora.FocoraShape;
import com.cocode.vcode.ide.ui.tour.PopupMirrorSpec;
import com.cocode.vcode.ide.ui.tour.TourCoordinator;
import com.cocode.vcode.ide.ui.tour.TourKeys;
import com.cocode.vcode.ide.ui.tour.TourOptionTracker;
import com.cocode.vcode.ide.ui.tour.TourStepSpec;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.utils.LocalWebServer;
import com.cocode.vcode.ide.views.BreadcrumbView;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.CodeEditorLayout;
import com.cocode.vcode.ide.views.DiagnosticBar;
import com.cocode.vcode.ide.views.LspNavigationToolbar;
import com.cocode.vcode.ide.views.QuickSymbolBar;
import com.cocode.vcode.ide.views.SelectionToolbar;

import kotlin.Pair;
import kotlin.Unit;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Main IDE editor activity hosting the code editor, file tabs, drawer, and action bars.
 */
public class EditorActivity extends BaseActivity implements FileTreeFragment.FileSelectionListener, IEditorCallback {

    public static final String EXTRA_PROJECT_PATH = "extra_project_path";
    public static final String EXTRA_PROJECT_ID = "extra_project_id";
    public static final String EXTRA_PROJECT_NAME = "extra_project_name";
    public static final String EXTRA_OPEN_FILE_PATH = "extra_open_file_path";
    public static final String EXTRA_LINE_NUMBER = "extra_line_number";
    public static final String EXTRA_SOURCE_URI = "extra_source_uri";
    public static final String EXTRA_FROM_INTENT = "extra_from_intent";
    public static final String EXTRA_EXTERNAL_SINGLE_FILE = "extra_external_single_file";
    public static final String EXTRA_IS_CACHED_COPY = "extra_is_cached_copy";
    public static final String EXTRA_WRITE_MODE = "extra_write_mode";

    private static final String ACTION_SAVE_AS = "external_save_as";
    private static final String ACTION_COPY_TO_PROJECT = "external_copy_to_project";
    private static final String ACTION_OPEN_PARENT_FOLDER = "external_open_parent_folder";
    private static final String REQ_EXTERNAL_ACTIONS = "req_external_file_actions";
    private static final String REQ_COPY_TO_PROJECT = "req_copy_to_project";
    private static final String FIELD_PROJECT_NAME = "project_name";

    private ActivityEditorBinding binding;
    private EditorChromeViews chromeViews;
    private EditorViewModel viewModel;
    private ViewerManager viewerManager;
    private WorkspaceDialogRouter dialogRouter;
    private EditorViewerCoordinator viewerCoordinator;
    private EditorKeyDispatcher keyDispatcher;
    private File projectDirectory;
    private boolean externalSingleFileMode = false;
    private boolean isCachedExternalCopy = false;
    private File externalTargetFile = null;
    private EditorFile pendingSaveAsFile = null;

    private final ActivityResultLauncher<String> saveAsLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("*/*"),
            this::handleSaveAsUriSelected);

    private String pendingOpenFilePath = null;
    private String pendingOpenSourceUri = null;
    private Runnable pendingDrawerAction = null;
    private boolean hasPausedOnce = false;
    private boolean hasReportedFullyDrawn = false;
    private boolean stage2Started = false;
    private boolean tabletPanePinned = false;
    private long lastKeybindingsMtime = -1L;
    private TourCoordinator tourCoordinator;
    private boolean editorCoreTourTriggered = false;
    @Nullable
    private Runnable pendingEditorTourRunnable = null;
    private boolean fileTreeTourTriggered = false;
    @Nullable
    private Runnable pendingFileTreeTourRunnable = null;
    private boolean breadcrumbTourTriggered = false;
    @Nullable
    private Runnable pendingBreadcrumbTourRunnable = null;
    private boolean selectionMoreTourTriggered = false;
    @Nullable
    private Runnable pendingSelectionMoreTourRunnable = null;
    @Nullable
    private Runnable cancelPendingSelectionImeWait = null;
    @Nullable
    private SelectionToolbar observedSelectionToolbar = null;
    private final Set<String> seenLspToolbarOptionsInSession = new HashSet<>();
    @Nullable
    private Runnable pendingLspToolbarTourRunnable = null;
    @Nullable
    private Runnable cancelPendingLspImeWait = null;
    @Nullable
    private LspNavigationToolbar observedLspToolbar = null;
    private boolean snippetTabStopTourTriggered = false;
    @Nullable
    private Runnable pendingSnippetTourRunnable = null;
    @Nullable
    private Runnable cancelPendingSnippetImeWait = null;
    @Nullable
    private CodeEditText observedSnippetEditor = null;
    private boolean terminalTourTriggered = false;
    @Nullable
    private Runnable pendingTerminalTourRunnable = null;
    @Nullable
    private Runnable cancelPendingTerminalImeWait = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivityEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        UiUtils.applySystemBarInsets(binding.drawerLayout, binding.mainContent, binding.drawerContainer);
        tourCoordinator = new TourCoordinator(this);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        String projectPath = getIntent().getStringExtra(EXTRA_PROJECT_PATH);
        String projectId = getIntent().getStringExtra(EXTRA_PROJECT_ID);
        String projectName = getIntent().getStringExtra(EXTRA_PROJECT_NAME);
        boolean isFromIntent = getIntent().getBooleanExtra(EXTRA_FROM_INTENT, false);
        externalSingleFileMode = getIntent().getBooleanExtra(EXTRA_EXTERNAL_SINGLE_FILE, false);
        isCachedExternalCopy = getIntent().getBooleanExtra(EXTRA_IS_CACHED_COPY, false);
        EditorFile.ExternalWriteMode initialWriteMode = parseWriteMode(getIntent().getStringExtra(EXTRA_WRITE_MODE));

        if (projectPath == null) {
            Toast.makeText(this, R.string.vcode_no_project_path_provided, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        projectDirectory = new File(projectPath);
        if (projectId == null) projectId = projectDirectory.getName();
        String openPathExtra = getIntent().getStringExtra(EXTRA_OPEN_FILE_PATH);
        if (openPathExtra != null && !openPathExtra.isEmpty()) {
            externalTargetFile = new File(openPathExtra);
        }

        boolean needsAsyncProjectName = (projectName == null || projectName.equals("Project")
                || projectName.equals(projectDirectory.getName()));
        if (projectName == null || projectName.isEmpty()) {
            projectName = !projectDirectory.getName().isEmpty() ? projectDirectory.getName() : "Project";
        }

        viewModel = new ViewModelProvider(this, new EditorViewModelFactory(this)).get(EditorViewModel.class);
        viewerManager = new ViewerManager();
        chromeViews = new EditorChromeViews(this, binding);
        initCoordinators();

        binding.tvProjectName.setText(projectName);
        binding.tvProjectName.setTypeface(FontManager.getInstance().getUiSemiBold(this));
        binding.tvOpenFileFromTree.setTypeface(FontManager.getInstance().getUiFont(this));

        dialogRouter.setupIndexingProgressCard();
        viewModel.initProject(
                projectDirectory,
                projectId,
                projectName,
                isFromIntent,
                externalSingleFileMode,
                isCachedExternalCopy,
                initialWriteMode);
        if (externalSingleFileMode) {
            binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED);
            if (initialWriteMode == EditorFile.ExternalWriteMode.READ_ONLY) {
                Toast.makeText(this, R.string.vcode_external_file_read_only, Toast.LENGTH_LONG).show();
            }
        }
        if (needsAsyncProjectName && !isFromIntent) {
            final File dir = projectDirectory;
            final String initialName = projectName;
            ExecutorProvider.getInstance().runOnIo(() -> {
                String resolved = ProjectRepository.getProjectName(dir);
                if (!resolved.isEmpty() && !resolved.equals(initialName)) {
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            binding.tvProjectName.setText(resolved);
                            viewModel.setProjectName(resolved);
                        }
                    });
                }
            });
        }

        setupFragments();
        setupFloatingPreviewStyles();
        observeGitGutterUpdates();
        setupListeners();
        setupObservers();
        IdeEventBus.getInstance().publish(new ProjectEvent.ProjectLoadedEvent(projectDirectory, projectName));

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                FileTreeFragment treeFragment = findFileTreeFragment();
                if (treeFragment != null && treeFragment.exitSelectionModeIfActive()) {
                    return;
                }
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START);
                    return;
                }
                if (chromeViews.isFindReplaceExpanded()) {
                    FloatingFindReplaceView findView = chromeViews.getFindReplaceViewIfCreated();
                    if (findView != null) findView.collapse();
                    return;
                }
                CodeEditText codeEditText = viewerCoordinator.getActiveCodeEditor();
                if (codeEditText != null && codeEditText.getSelectionStart() != codeEditText.getSelectionEnd()) {
                    codeEditText.collapseSelection();
                    return;
                }
                dialogRouter.navigateWithUnsavedCheck(EditorActivity.this::finish);
            }
        });

        extractPendingOpenIntent(getIntent());
        if (pendingOpenFilePath != null) viewModel.setSkipDefaultFileOpen(true);
    }

    private void initCoordinators() {
        dialogRouter = new WorkspaceDialogRouter(this, binding, chromeViews, viewModel, new WorkspaceDialogRouter.Callbacks() {
            @Override public IFileViewer getActiveViewer() { return viewerCoordinator.getActiveViewer(); }
            @Override public CodeEditText getActiveCodeEditor() { return viewerCoordinator.getActiveCodeEditor(); }
            @Override public boolean isReadOnly() { return viewerCoordinator.isReadOnly(); }
            @Override public void showFindReplaceBar() { viewerCoordinator.showFindReplaceBar(); }
            @Override public void toggleReadOnly() { viewerCoordinator.toggleReadOnly(); }
            @Override public void updateCursorQuickFixCount() { viewerCoordinator.updateCursorQuickFixCount(); }
            @Override public void jumpToPosition(int line, int column) { viewerCoordinator.jumpToPosition(line, column); }
            @Override public void jumpToPosition(File file, int line, int column) { viewerCoordinator.jumpToPosition(file, line, column); }
            @Override public void jumpToLine(int line) { EditorActivity.this.jumpToLine(line); }
            @Override public void saveCurrentEditorState() { viewerCoordinator.saveCurrentEditorState(); }
            @Override public void schedulePendingDrawerAction(Runnable action) { pendingDrawerAction = action; }
        });
        viewerCoordinator = new EditorViewerCoordinator(this, binding, chromeViews, viewModel, viewerManager, dialogRouter);
        keyDispatcher = new EditorKeyDispatcher(this, binding, chromeViews, viewModel, dialogRouter, new EditorKeyDispatcher.Callbacks() {
            @Override public IFileViewer getActiveViewer() { return viewerCoordinator.getActiveViewer(); }
            @Override public CodeEditText getActiveCodeEditor() { return viewerCoordinator.getActiveCodeEditor(); }
            @Override public void saveCurrentEditorState() { viewerCoordinator.saveCurrentEditorState(); }
            @Override public void switchToTab(int index) { viewerCoordinator.switchToTab(index); }
            @Override public void handleTabClose(int index) { viewerCoordinator.handleTabClose(index); }
            @Override public void handleRunAction() { viewerCoordinator.handleRunAction(); }
            @Override public void showFindBar() { viewerCoordinator.openFindReplace(false, false); }
            @Override public void showReplaceBar() { viewerCoordinator.openFindReplace(true, false); }
            @Override public void toggleReadOnly() { viewerCoordinator.toggleReadOnly(); }
        });
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOpenFileIntent(intent);
    }

    private void extractPendingOpenIntent(Intent intent) {
        if (intent != null && intent.hasExtra(EXTRA_OPEN_FILE_PATH)) {
            pendingOpenFilePath = intent.getStringExtra(EXTRA_OPEN_FILE_PATH);
            pendingOpenSourceUri = intent.getStringExtra(EXTRA_SOURCE_URI);
        }
    }

    private void handleOpenFileIntent(Intent intent) {
        if (intent == null || !intent.hasExtra(EXTRA_OPEN_FILE_PATH)) return;
        String path = intent.getStringExtra(EXTRA_OPEN_FILE_PATH);
        String sourceUri = intent.getStringExtra(EXTRA_SOURCE_URI);
        int targetLine = intent.getIntExtra(EXTRA_LINE_NUMBER, -1);
        if (path != null) {
            File file = new File(path);
            if (file.exists() && file.isFile()) {
                if (sourceUri != null) viewModel.openFile(file, sourceUri);
                else viewModel.openFile(file);
                viewModel.validateOpenFilesWithDisk();
                if (targetLine > 0) {
                    binding.getRoot().post(() -> {
                        CodeEditText editor = viewerCoordinator.getActiveCodeEditor();
                        if (editor != null) {
                            editor.goToLine(targetLine);
                        }
                    });
                }
            }
        }
    }

    private boolean isTabletDevice() {
        return getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    @Nullable
    private FileTreeFragment findFileTreeFragment() {
        Fragment pinned = getSupportFragmentManager().findFragmentById(binding.pinnedExplorerContainer.getId());
        if (pinned instanceof FileTreeFragment) return (FileTreeFragment) pinned;
        Fragment modal = getSupportFragmentManager().findFragmentById(binding.drawerContainer.getId());
        return modal instanceof FileTreeFragment ? (FileTreeFragment) modal : null;
    }

    private void setupFragments() {
        boolean shouldPin = isTabletDevice()
                && !externalSingleFileMode
                && new FileTreeStatePrefs(this).isTabletPanePinned();
        applyTabletPinnedPane(shouldPin, false);
    }

    private void applyTabletPinnedPane(boolean pin, boolean persist) {
        boolean eligible = isTabletDevice() && !externalSingleFileMode;
        boolean effectivePin = eligible && pin;
        tabletPanePinned = effectivePin;
        if (persist && eligible) {
            new FileTreeStatePrefs(this).setTabletPanePinned(effectivePin);
        }

        int targetId = effectivePin
                ? binding.pinnedExplorerContainer.getId()
                : binding.drawerContainer.getId();
        int otherId = effectivePin
                ? binding.drawerContainer.getId()
                : binding.pinnedExplorerContainer.getId();

        Fragment existingAtTarget = getSupportFragmentManager().findFragmentById(targetId);
        Fragment existingAtOther = getSupportFragmentManager().findFragmentById(otherId);

        if (existingAtTarget == null) {
            FragmentTransaction ft = getSupportFragmentManager().beginTransaction();
            if (existingAtOther instanceof FileTreeFragment) {
                ft.remove(existingAtOther);
            }
            ft.replace(targetId, new FileTreeFragment());
            ft.commitAllowingStateLoss();
        }

        if (effectivePin) {
            if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                binding.drawerLayout.closeDrawer(GravityCompat.START, false);
            }
            binding.pinnedExplorerContainer.setVisibility(View.VISIBLE);
            binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED);
        } else {
            binding.pinnedExplorerContainer.setVisibility(View.GONE);
            binding.drawerLayout.setDrawerLockMode(
                    externalSingleFileMode ? DrawerLayout.LOCK_MODE_LOCKED_CLOSED : DrawerLayout.LOCK_MODE_UNLOCKED
            );
        }

        binding.getRoot().post(() -> {
            FileTreeFragment tree = findFileTreeFragment();
            if (tree != null) {
                tree.syncTabletPinState(eligible, effectivePin);
            }
        });
    }

    private void observeGitGutterUpdates() {
        viewModel.getGitRepoSummary().observe(this, summary -> {
            IFileViewer viewer = viewerCoordinator.getActiveViewer();
            if (viewer instanceof CodeFileViewer) {
                ((CodeFileViewer) viewer).scheduleGitGutterRefresh();
            }
        });
    }

    private void setupFloatingPreviewStyles() {
        TypedValue value = new TypedValue();
        getTheme().resolveAttribute(androidx.appcompat.R.attr.colorPrimary, value, true);
        GradientDrawable ovalDrawable = new GradientDrawable();
        ovalDrawable.setShape(GradientDrawable.OVAL);
        ovalDrawable.setColor((value.data & 0x00FFFFFF) | 0xD9000000);
        binding.ivViewPreview.setBackground(ovalDrawable);
        binding.ivTogglePreview.setBackground(ovalDrawable);
    }

    private void setupListeners() {
        binding.drawerLayout.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override public void onDrawerOpened(@NonNull View drawerView) {
                viewerCoordinator.saveCurrentEditorState();
                triggerStage2IfNeeded();
                if (drawerView.getId() == binding.drawerContainer.getId()) {
                    scheduleFileTreeTour();
                }
            }

            @Override
            public void onDrawerClosed(@NonNull View drawerView) {
                if (drawerView.getId() == binding.drawerContainer.getId()) {
                    cancelPendingFileTreeTour();
                }
                Fragment fragment = getSupportFragmentManager().findFragmentById(binding.drawerContainer.getId());
                if (fragment instanceof FileTreeFragment) ((FileTreeFragment) fragment).clearClipboardState();
                if (pendingDrawerAction != null) {
                    Runnable action = pendingDrawerAction;
                    pendingDrawerAction = null;
                    action.run();
                }
            }
        });

        binding.btnMenu.setOnClickListener(v -> {
            viewerCoordinator.dismissBreadcrumbDropdown();
            viewerCoordinator.saveCurrentEditorState();
            UiUtils.hideKeyboard(this);
            CodeEditText codeEditText = viewerCoordinator.getActiveCodeEditor();
            if (codeEditText != null) codeEditText.clearFocus();
            if (viewModel.isExternalSingleFileMode()) {
                showExternalFileActionSheet(null);
            } else if (isTabletDevice() && tabletPanePinned) {
                applyTabletPinnedPane(false, true);
            } else {
                binding.drawerLayout.openDrawer(GravityCompat.START);
            }
        });
        binding.btnUndo.setOnClickListener(v -> {
            CodeEditText e = viewerCoordinator.getActiveCodeEditor();
            if (e != null && e.canUndo()) e.undo();
        });
        binding.btnRedo.setOnClickListener(v -> {
            CodeEditText e = viewerCoordinator.getActiveCodeEditor();
            if (e != null && e.canRedo()) e.redo();
        });
        binding.btnRun.setOnClickListener(v -> viewerCoordinator.handleRunAction());
        binding.ivViewPreview.setOnClickListener(v -> viewerCoordinator.executeActiveFilePreviewIntent());
        binding.ivTogglePreview.setOnClickListener(v -> viewerCoordinator.toggleInlinePreview());
        binding.btnSaveCurrent.setOnClickListener(v -> {
            IFileViewer viewer = viewerCoordinator.getActiveViewer();
            if (viewer instanceof CodeFileViewer) ((CodeFileViewer) viewer).flushContentToViewModel();
            Integer activeIndex = viewModel.getActiveTabIndex().getValue();
            if (activeIndex != null && activeIndex >= 0) viewModel.saveActiveFile();
        });
        chromeViews.configureDiagnosticBarCallbacks(
                v -> dialogRouter.showProblemsSheet(),
                dialogRouter::triggerQuickFixAtCursor,
                dialogRouter::jumpToNextProblem);
        binding.btnOverflow.setOnClickListener(v -> dialogRouter.showOverflowMenu());
        binding.tabBar.setOnTabClickListener(viewerCoordinator::switchToTab);
        binding.tabBar.setOnTabCloseListener(index -> {
            viewerCoordinator.saveCurrentEditorState();
            viewerCoordinator.handleTabClose(index);
        });
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (tourCoordinator != null && tourCoordinator.isShowing()) {
            // Deliver Escape straight to Focora's overlay before KeybindingManager can intercept it.
            if (super.dispatchKeyEvent(event)) {
                return true;
            }
            if (tourCoordinator.handleKeyEvent(event)) {
                return true;
            }
            return event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE && event.getAction() == KeyEvent.ACTION_DOWN;
        }
        if (keyDispatcher != null && keyDispatcher.dispatchKeyEvent(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    private void setupObservers() {
        viewModel.getSettingsLiveData().observe(this, settings -> {
            if (settings == null) return;
            int mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
            if (settings.theme == AppSettings.Theme.DARK) {
                mode = AppCompatDelegate.MODE_NIGHT_YES;
            } else if (settings.theme == AppSettings.Theme.LIGHT) {
                mode = AppCompatDelegate.MODE_NIGHT_NO;
            }
            if (AppCompatDelegate.getDefaultNightMode() != mode) {
                AppCompatDelegate.setDefaultNightMode(mode);
            }

            IFileViewer activeViewer = viewerCoordinator.getActiveViewer();
            if (activeViewer instanceof CodeFileViewer) {
                ((CodeFileViewer) activeViewer).applySettings(settings);
            } else if (activeViewer != null) {
                Integer activeIndex = viewModel.getActiveTabIndex().getValue();
                List<EditorFile> files = viewModel.getOpenFiles().getValue();
                if (files != null && activeIndex != null && activeIndex >= 0 && activeIndex < files.size()) {
                    activeViewer.bindFile(files.get(activeIndex), viewModel);
                }
            }
            binding.tabBar.setAutoSaveOn(settings.autoSave);
            viewerCoordinator.updateDiagnosticBarVisibility();
            chromeViews.setQuickSymbols(settings.getQuickSymbolsList());
            viewerCoordinator.updateQuickSymbolBarVisibility();
            viewerCoordinator.updateToolbarVisibility();
        });

        viewModel.getIsEditorLoading().observe(this, isLoading -> {
            if (Boolean.TRUE.equals(isLoading)) {
                binding.progressEditorLoading.setVisibility(View.VISIBLE);
                binding.viewerContainer.setVisibility(View.GONE);
                binding.layoutEmptyEditor.setVisibility(View.GONE);
                return;
            }
            binding.progressEditorLoading.setVisibility(View.GONE);
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            if (files != null && !files.isEmpty()) {
                binding.viewerContainer.setVisibility(View.VISIBLE);
                binding.layoutEmptyEditor.setVisibility(View.GONE);
                Integer activeIdx = viewModel.getActiveTabIndex().getValue();
                IFileViewer activeViewer = viewerCoordinator.getActiveViewer();
                if (activeIdx != null && activeIdx >= 0 && activeIdx < files.size() && activeViewer != null) {
                    EditorFile activeFile = files.get(activeIdx);
                    binding.viewerContainer.post(() -> {
                        activeViewer.bindFile(activeFile, viewModel);
                        CodeEditText editor = viewerCoordinator.getActiveCodeEditor();
                        if (editor != null && !viewerCoordinator.isReadOnly()) editor.requestFocus();
                        if (editor != null) viewerCoordinator.updateQuickSymbolBarVisibility();
                        UiUtils.hideKeyboard(EditorActivity.this);
                        scheduleFirstFrameDrawn();
                    });
                } else {
                    scheduleFirstFrameDrawn();
                }
            } else {
                binding.viewerContainer.setVisibility(View.GONE);
                binding.layoutEmptyEditor.setVisibility(View.VISIBLE);
                scheduleFirstFrameDrawn();
            }

            if (pendingOpenFilePath != null) {
                String path = pendingOpenFilePath;
                String sourceUri = pendingOpenSourceUri;
                pendingOpenFilePath = null;
                pendingOpenSourceUri = null;
                File file = new File(path);
                if (file.exists() && file.isFile()) {
                    if (sourceUri != null) viewModel.openFile(file, sourceUri);
                    else viewModel.openFile(file);
                }
            }
        });

        viewModel.getOpenFiles().observe(this, files -> {
            int activeIndex = viewModel.getActiveTabIndex().getValue() != null ? viewModel.getActiveTabIndex().getValue() : -1;
            boolean isLoading = Boolean.TRUE.equals(viewModel.getIsEditorLoading().getValue());
            IFileViewer activeViewer = viewerCoordinator.getActiveViewer();
            if (files != null && !files.isEmpty()) {
                if (!isLoading) {
                    binding.layoutEmptyEditor.setVisibility(View.GONE);
                    binding.viewerContainer.setVisibility(View.VISIBLE);
                }
                binding.tabBar.setVisibility(View.VISIBLE);
                binding.tabBar.setTabs(files, activeIndex);
                viewerCoordinator.updateBreadcrumbVisibility();
                if (activeViewer instanceof CodeFileViewer && activeIndex >= 0 && activeIndex < files.size()) {
                    EditorFile currentActiveFile = files.get(activeIndex);
                    CodeFileViewer cfv = (CodeFileViewer) activeViewer;
                    CodeEditText editor = cfv.getCodeEditor();
                    if (editor != null) {
                        File editorFile = editor.getCurrentFile();
                        boolean fileChanged = (editorFile == null && currentActiveFile.getFile() != null)
                                || (editorFile != null && !FileUtils.isSameFile(editorFile, currentActiveFile.getFile()));
                        if (fileChanged) {
                            editor.setCurrentFile(currentActiveFile.getFile());
                            editor.setFileType(currentActiveFile.getFileType());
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
                chromeViews.hideDiagnosticBarIfInflated();
                chromeViews.hideQuickSymbolBarIfInflated();
                viewerCoordinator.updateBreadcrumbVisibility();
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
                binding.ivTogglePreview.setVisibility(View.GONE);
                LocalWebServer server = viewerCoordinator.getLocalWebServer();
                binding.ivViewPreview.setVisibility(server != null && server.isRunning() ? View.VISIBLE : View.GONE);
                chromeViews.closeFindReplaceIfActive();
                chromeViews.syncFindReplacePreviewStacking();
                viewerCoordinator.updateToolbarVisibility();
                cancelPendingBreadcrumbTour();
                cancelPendingSelectionMoreTour();
                detachSelectionToolbarTourListener();
                cancelPendingLspToolbarTour();
                detachLspToolbarTourListener();
                cancelPendingSnippetTour();
                detachSnippetTourListener();
            }
        });

        viewModel.getRefactoredFiles().observe(this, modifiedFiles -> {
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            if (modifiedFiles == null || modifiedFiles.isEmpty() || files == null || files.isEmpty()) return;
            IFileViewer activeViewer = viewerCoordinator.getActiveViewer();
            for (File f : modifiedFiles) {
                if (f == null) continue;
                boolean updatedViewer = false;
                String fallbackContent = null;
                for (EditorFile ef : files) {
                    if (ef.getFile() != null && FileUtils.isSameFile(f, ef.getFile()) && ef.getContent() != null) {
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
                            ? files.get(activeIdx) : null;
                    if (activeFile != null && activeFile.getFile() != null && FileUtils.isSameFile(f, activeFile.getFile())) {
                        ((CodeFileViewer) activeViewer).updateRefactoredContent(fallbackContent);
                    }
                }
            }
        });

        viewModel.getExternallyChangedFiles().observe(this, modifiedFiles -> {
            List<EditorFile> files = viewModel.getOpenFiles().getValue();
            if (modifiedFiles == null || modifiedFiles.isEmpty() || files == null || files.isEmpty()) return;
            for (File f : modifiedFiles) {
                if (f == null) continue;
                for (EditorFile ef : files) {
                    if (ef.getFile() != null && FileUtils.isSameFile(f, ef.getFile())) {
                        IFileViewer viewer = viewerManager != null ? viewerManager.getViewer(ef.getId()) : null;
                        if (viewer instanceof CodeFileViewer && ef.getContent() != null) {
                            ((CodeFileViewer) viewer).reloadExternalContent(ef.getContent());
                        } else if (viewer instanceof WebPreviewViewer) {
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
                viewerCoordinator.updateBreadcrumbVisibility();
                boolean supportsInlinePreview = LanguageHub.getInstance().supportsInlinePreview(activeFile.getFileType());
                boolean isPreview = supportsInlinePreview && viewModel.getPreviewState(relPath);
                if (isPreview && !viewModel.hasExplicitPreviewState(relPath)) {
                    String content = activeFile.getContent();
                    if (content == null || content.trim().isEmpty()) isPreview = false;
                }
                viewerCoordinator.updateActiveViewer(activeFile, isPreview);
                viewerCoordinator.updateDiagnosticBarVisibility();
                bindSelectionToolbarTourListener();
                bindLspToolbarTourListener();
                bindSnippetTourListener();
                scheduleBreadcrumbTour();
                IFileViewer currentViewer = viewerCoordinator.getActiveViewer();
                if (currentViewer instanceof TerminalViewer) {
                    scheduleTerminalTour((TerminalViewer) currentViewer);
                } else {
                    cancelPendingTerminalTour();
                }
            }
            viewerCoordinator.updateToolbarVisibility();
        });

        viewModel.getActiveFileDiagnostics().observe(this, counts -> {
            viewerCoordinator.updateDiagnosticBarVisibility();
            DiagnosticBar bar = chromeViews.getDiagnosticBarIfInflated();
            if (bar == null || bar.getVisibility() != View.VISIBLE) return;
            if (counts != null) bar.update(counts[0], counts[1], counts[2]);
            else bar.setLoading();
        });

        viewModel.getExternalSaveFallbackEvent().observe(this, event -> {
            if (event == null) return;
            viewModel.clearExternalSaveFallbackEvent();
            Toast.makeText(this,
                    event.readOnly ? R.string.vcode_external_save_as_prompt : R.string.vcode_external_save_failed,
                    Toast.LENGTH_LONG).show();
            showExternalFileActionSheet(event.file);
        });
    }

    private static EditorFile.ExternalWriteMode parseWriteMode(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return EditorFile.ExternalWriteMode.DIRECT_FILE;
        try {
            return EditorFile.ExternalWriteMode.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return EditorFile.ExternalWriteMode.DIRECT_FILE;
        }
    }

    @Nullable
    private EditorFile getActiveEditorFile() {
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer idx = viewModel.getActiveTabIndex().getValue();
        if (files == null || idx == null || idx < 0 || idx >= files.size()) return null;
        return files.get(idx);
    }

    private void showExternalFileActionSheet(@Nullable EditorFile explicitFile) {
        EditorFile activeFile = explicitFile != null ? explicitFile : getActiveEditorFile();
        if (activeFile == null) return;

        String subtitle;
        EditorFile.ExternalWriteMode mode = activeFile.getExternalWriteMode();
        if (mode == EditorFile.ExternalWriteMode.READ_ONLY) {
            subtitle = getString(R.string.vcode_external_file_read_only_short);
        } else if (mode == EditorFile.ExternalWriteMode.SAF_WRITE_BACK) {
            subtitle = getString(R.string.vcode_external_file_linked);
        } else {
            File parent = activeFile.getFile() != null ? activeFile.getFile().getParentFile() : projectDirectory;
            subtitle = parent != null ? parent.getAbsolutePath() : activeFile.getFileName();
        }

        List<ActionItem> items = new ArrayList<>();
        items.add(new ActionItem(
                ACTION_SAVE_AS,
                getString(R.string.vcode_action_save_as),
                getString(R.string.vcode_action_save_as_desc),
                R.drawable.ic_floppy_disk,
                IconTintMode.PRIMARY,
                false, false, true));
        items.add(new ActionItem(
                ACTION_COPY_TO_PROJECT,
                getString(R.string.vcode_action_copy_to_project),
                getString(R.string.vcode_action_copy_to_project_desc),
                R.drawable.ic_folder_plus,
                IconTintMode.PRIMARY,
                false, false, true));

        File parentDir = activeFile.getFile() != null ? activeFile.getFile().getParentFile() : projectDirectory;
        boolean canOpenParent = !viewModel.isCachedExternalCopy()
                && parentDir != null && parentDir.isDirectory() && parentDir.canRead();
        if (canOpenParent) {
            items.add(new ActionItem(
                    ACTION_OPEN_PARENT_FOLDER,
                    getString(R.string.vcode_action_open_parent_folder),
                    getString(R.string.vcode_action_open_parent_folder_desc),
                    R.drawable.ic_folder_open,
                    IconTintMode.DEFAULT,
                    false, false, true));
        }

        OptionsSheetConfig config = new OptionsSheetConfig(
                REQ_EXTERNAL_ACTIONS,
                activeFile.getFileName(),
                subtitle,
                OptionsLayoutStyle.LIST,
                items);
        UnifiedOptionsBottomSheet.newInstance(config)
                .setOnOptionSelectedListener(optionId -> {
                    if (ACTION_SAVE_AS.equals(optionId)) {
                        IFileViewer viewer = viewerCoordinator.getActiveViewer();
                        if (viewer instanceof CodeFileViewer) ((CodeFileViewer) viewer).flushContentToViewModel();
                        pendingSaveAsFile = activeFile;
                        saveAsLauncher.launch(activeFile.getFileName());
                    } else if (ACTION_COPY_TO_PROJECT.equals(optionId)) {
                        showCopyToProjectSheet(activeFile);
                    } else if (ACTION_OPEN_PARENT_FOLDER.equals(optionId)) {
                        viewModel.exitExternalSingleFileMode();
                        binding.drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED);
                        viewerCoordinator.updateBreadcrumbVisibility();
                        binding.drawerLayout.openDrawer(GravityCompat.START);
                    }
                })
                .show(getSupportFragmentManager(), "ExternalFileActions");
    }

    private void handleSaveAsUriSelected(@Nullable Uri targetUri) {
        EditorFile file = pendingSaveAsFile;
        pendingSaveAsFile = null;
        if (targetUri == null || file == null) return;

        IFileViewer viewer = viewerCoordinator.getActiveViewer();
        if (viewer instanceof CodeFileViewer) ((CodeFileViewer) viewer).flushContentToViewModel();
        final String content = file.getContent();

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                VirtualFile destVf = VirtualFile.fromUriString(
                        targetUri.toString(), file.getFileName(), false, 0L, System.currentTimeMillis());
                FileUtils.atomicWrite(EditorActivity.this, destVf, content);
                file.setSourceUriString(targetUri.toString());
                file.setExternalWriteMode(EditorFile.ExternalWriteMode.SAF_WRITE_BACK);
                if (content.equals(file.getContent())) {
                    file.markSaved();
                }
                ExecutorProvider.getInstance().runOnMain(() -> {
                    viewModel.notifyFileDirtyStatusChanged();
                    Toast.makeText(EditorActivity.this, R.string.vcode_save_as_success, Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                ExecutorProvider.getInstance().runOnMain(() ->
                        Toast.makeText(EditorActivity.this, R.string.vcode_save_as_failed, Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showCopyToProjectSheet(@NonNull EditorFile activeFile) {
        IFileViewer viewer = viewerCoordinator.getActiveViewer();
        if (viewer instanceof CodeFileViewer) ((CodeFileViewer) viewer).flushContentToViewModel();

        String name = activeFile.getFileName();
        int dot = name.lastIndexOf('.');
        String defaultProjectName = dot > 0 ? name.substring(0, dot) : name;

        InputFieldSpec field = new InputFieldSpec(
                FIELD_PROJECT_NAME,
                getString(R.string.vcode_copy_to_project_hint),
                getString(R.string.vcode_copy_to_project_hint),
                defaultProjectName,
                null,
                InputKind.TEXT,
                false,
                SelectionMode.SELECT_ALL,
                ValidationRule.nonEmpty(R.string.vcode_copy_to_project_failed));

        InputSheetConfig config = new InputSheetConfig(
                REQ_COPY_TO_PROJECT,
                getString(R.string.vcode_copy_to_project_title),
                activeFile.getFileName(),
                Collections.singletonList(field),
                getString(R.string.vcode_action_copy_to_project),
                null,
                false,
                null,
                false);

        getSupportFragmentManager().setFragmentResultListener(REQ_COPY_TO_PROJECT, this, (key, bundle) -> {
            String newProjectName = bundle.getString(FIELD_PROJECT_NAME, "").trim();
            if (newProjectName.isEmpty()) return;
            copyExternalFileToNewProject(activeFile, newProjectName);
        });
        UnifiedInputBottomSheet.newInstance(config).show(getSupportFragmentManager(), "CopyToProject");
    }

    private void copyExternalFileToNewProject(@NonNull EditorFile activeFile, @NonNull String newProjectName) {
        final String fileName = activeFile.getFileName();
        final String content = activeFile.getContent();
        viewModel.getProjectRepository()
                .createProject(newProjectName, fileName, "Blank", false, "main")
                .observe(this, result -> {
                    if (result == null || !result.isSuccess() || result.getData() == null) {
                        Toast.makeText(this, R.string.vcode_copy_to_project_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Project created = result.getData();
                    File projectDir = created.getRootDir();
                    if (projectDir == null) {
                        projectDir = new File(FileUtils.getProjectsDir(this), created.getId());
                    }
                    final File finalProjectDir = projectDir;
                    final File targetFile = new File(finalProjectDir, fileName);
                    ExecutorProvider.getInstance().runOnIo(() -> {
                        try {
                            FileUtils.writeFile(targetFile, content);
                            ExecutorProvider.getInstance().runOnMain(() -> {
                                Toast.makeText(this,
                                        getString(R.string.vcode_copy_to_project_created, created.getName()),
                                        Toast.LENGTH_SHORT).show();
                                Intent intent = new Intent(this, EditorActivity.class);
                                intent.putExtra(EXTRA_PROJECT_PATH, finalProjectDir.getAbsolutePath());
                                intent.putExtra(EXTRA_PROJECT_ID, created.getId());
                                intent.putExtra(EXTRA_PROJECT_NAME, created.getName());
                                intent.putExtra(EXTRA_OPEN_FILE_PATH, targetFile.getAbsolutePath());
                                startActivity(intent);
                                finish();
                            });
                        } catch (Exception e) {
                            ExecutorProvider.getInstance().runOnMain(() ->
                                    Toast.makeText(this, R.string.vcode_copy_to_project_failed, Toast.LENGTH_SHORT).show());
                        }
                    });
                });
    }

    private void scheduleFirstFrameDrawn() {
        if (hasReportedFullyDrawn && stage2Started) return;
        OneShotPreDrawListener.add(binding.getRoot(), () -> {
            reportFullyDrawnSafe();
            triggerStage2IfNeeded();
            binding.getRoot().post(() -> IdeAppGraph.getInstance().schedulePostFirstFrameWarmUp());
            scheduleEditorCoreTour();
        });
    }

    private void scheduleEditorCoreTour() {
        if (editorCoreTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        if (pendingEditorTourRunnable != null) {
            binding.getRoot().removeCallbacks(pendingEditorTourRunnable);
        }
        pendingEditorTourRunnable = () -> {
            pendingEditorTourRunnable = null;
            if (editorCoreTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
                return;
            }
            if (binding == null || binding.progressEditorLoading.getVisibility() == View.VISIBLE) {
                return;
            }
            if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                return;
            }
            CodeEditText activeEditor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
            if (activeEditor != null && activeEditor.isAnyFloatingPopupShowing()) {
                return;
            }

            List<TourStepSpec> steps = new ArrayList<>(4);
            if (binding.btnMenu.getVisibility() == View.VISIBLE) {
                steps.add(TourStepSpec.forView(
                        binding.btnMenu,
                        getString(R.string.vcode_tour_editor_menu_title),
                        getString(R.string.vcode_tour_editor_menu_desc),
                        FocoraShape.CIRCLE
                ));
            }
            steps.add(TourStepSpec.forView(
                    binding.btnOverflow,
                    getString(R.string.vcode_tour_editor_overflow_title),
                    getString(R.string.vcode_tour_editor_overflow_desc),
                    FocoraShape.CIRCLE
            ));

            QuickSymbolBar symbolBar = chromeViews != null ? chromeViews.getQuickSymbolBarIfInflated() : null;
            if (symbolBar != null && symbolBar.getVisibility() == View.VISIBLE) {
                steps.add(TourStepSpec.forView(
                        symbolBar,
                        getString(R.string.vcode_tour_editor_symbols_title),
                        getString(R.string.vcode_tour_editor_symbols_desc),
                        FocoraShape.ROUNDED_RECT,
                        12f
                ));
            }

            if (binding.btnRun.getVisibility() == View.VISIBLE) {
                steps.add(TourStepSpec.forView(
                        binding.btnRun,
                        getString(R.string.vcode_tour_editor_run_title),
                        getString(R.string.vcode_tour_editor_run_desc),
                        FocoraShape.CIRCLE
                ));
            }

            boolean started = tourCoordinator != null && tourCoordinator.tryStartTour(
                    TourKeys.EDITOR_CORE,
                    steps,
                    true,
                    false,
                    externalSingleFileMode,
                    () -> {
                        CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                        if (editor != null) {
                            editor.pauseCursorSession();
                        }
                        return Unit.INSTANCE;
                    },
                    () -> {
                        CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                        if (editor != null) {
                            editor.resumeCursorSession();
                        }
                        if (tabletPanePinned) {
                            scheduleFileTreeTour();
                        }
                        return Unit.INSTANCE;
                    }
            );
            if (started) {
                editorCoreTourTriggered = true;
            }
        };
        binding.getRoot().postDelayed(pendingEditorTourRunnable, 250L);
    }

    private void scheduleFileTreeTour() {
        if (fileTreeTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        cancelPendingFileTreeTour();
        pendingFileTreeTourRunnable = () -> {
            pendingFileTreeTourRunnable = null;
            if (fileTreeTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
                return;
            }
            if (!tabletPanePinned && !binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                return;
            }
            if (tourCoordinator == null || tourCoordinator.isShowing()) {
                return;
            }
            FileTreeFragment treeFragment = findFileTreeFragment();
            if (treeFragment == null || !treeFragment.isAdded() || !treeFragment.isResumed()) {
                return;
            }
            List<TourStepSpec> steps = treeFragment.buildTourSteps(EditorActivity.this);
            if (steps.isEmpty()) {
                return;
            }
            boolean started = tourCoordinator.tryStartTour(
                    TourKeys.FILE_TREE,
                    steps,
                    true,
                    false,
                    externalSingleFileMode,
                    () -> {
                        CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                        if (editor != null) {
                            editor.pauseCursorSession();
                        }
                        return Unit.INSTANCE;
                    },
                    () -> {
                        CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                        if (editor != null) {
                            editor.resumeCursorSession();
                        }
                        return Unit.INSTANCE;
                    }
            );
            if (started) {
                fileTreeTourTriggered = true;
            }
        };
        binding.getRoot().postDelayed(pendingFileTreeTourRunnable, 220L);
    }

    private void cancelPendingFileTreeTour() {
        if (pendingFileTreeTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingFileTreeTourRunnable);
            pendingFileTreeTourRunnable = null;
        }
    }

    private void scheduleBreadcrumbTour() {
        if (breadcrumbTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        if (pendingEditorTourRunnable != null || (tourCoordinator != null && tourCoordinator.isShowing())) {
            return;
        }
        cancelPendingBreadcrumbTour();
        pendingBreadcrumbTourRunnable = () -> {
            pendingBreadcrumbTourRunnable = null;
            if (breadcrumbTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
                return;
            }
            if (binding == null || binding.progressEditorLoading.getVisibility() == View.VISIBLE) {
                return;
            }
            if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                return;
            }
            if (pendingEditorTourRunnable != null || tourCoordinator == null || tourCoordinator.isShowing()) {
                return;
            }
            CodeEditText activeEditor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
            if (activeEditor != null && activeEditor.isAnyFloatingPopupShowing()) {
                return;
            }
            BreadcrumbView breadcrumb = binding.breadcrumb;
            if (breadcrumb.getVisibility() != View.VISIBLE
                    || breadcrumb.getWidth() <= 0
                    || breadcrumb.getHeight() <= 0
                    || !breadcrumb.hasSegments()) {
                return;
            }

            List<TourStepSpec> steps = Collections.singletonList(
                    TourStepSpec.forView(
                            breadcrumb,
                            getString(R.string.vcode_tour_breadcrumb_title),
                            getString(R.string.vcode_tour_breadcrumb_desc),
                            FocoraShape.ROUNDED_RECT,
                            10f
                    )
            );
            boolean started = tourCoordinator.tryStartTour(
                    TourKeys.BREADCRUMB,
                    steps,
                    true,
                    false,
                    externalSingleFileMode,
                    () -> {
                        CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                        if (editor != null) {
                            editor.pauseCursorSession();
                        }
                        return Unit.INSTANCE;
                    },
                    () -> {
                        CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                        if (editor != null) {
                            editor.resumeCursorSession();
                        }
                        return Unit.INSTANCE;
                    }
            );
            if (started) {
                breadcrumbTourTriggered = true;
            }
        };
        binding.getRoot().postDelayed(pendingBreadcrumbTourRunnable, 250L);
    }

    private void cancelPendingBreadcrumbTour() {
        if (pendingBreadcrumbTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingBreadcrumbTourRunnable);
            pendingBreadcrumbTourRunnable = null;
        }
    }

    private void bindSelectionToolbarTourListener() {
        IFileViewer activeViewer = viewerCoordinator != null ? viewerCoordinator.getActiveViewer() : null;
        SelectionToolbar toolbar = null;
        if (activeViewer instanceof CodeFileViewer) {
            CodeEditorLayout layout = ((CodeFileViewer) activeViewer).getEditorLayout();
            if (layout != null) {
                toolbar = layout.getSelectionToolbar();
            }
        }
        if (toolbar == observedSelectionToolbar) {
            return;
        }
        detachSelectionToolbarTourListener();
        if (toolbar == null) {
            return;
        }
        observedSelectionToolbar = toolbar;
        final SelectionToolbar trackedToolbar = toolbar;
        trackedToolbar.setOnTourAvailabilityChangedListener(available -> {
            if (Boolean.TRUE.equals(available)) {
                scheduleSelectionMoreTour(trackedToolbar);
            } else {
                cancelPendingSelectionMoreTour();
            }
            return Unit.INSTANCE;
        });
    }

    private void detachSelectionToolbarTourListener() {
        cancelPendingSelectionMoreTour();
        if (observedSelectionToolbar != null) {
            observedSelectionToolbar.clearTourSuspend();
            observedSelectionToolbar.setOnTourAvailabilityChangedListener(null);
            observedSelectionToolbar = null;
        }
    }

    private void scheduleSelectionMoreTour(@NonNull SelectionToolbar toolbar) {
        if (selectionMoreTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        cancelPendingSelectionMoreTour();
        pendingSelectionMoreTourRunnable = () -> {
            pendingSelectionMoreTourRunnable = null;
            if (!canProceedSelectionMoreTour(toolbar)) {
                return;
            }
            if (!TourCoordinator.hasUnseenSteps(EditorActivity.this, TourKeys.SELECTION_MORE, 1)) {
                selectionMoreTourTriggered = true;
                return;
            }
            cancelPendingSelectionImeWait = tourCoordinator.dismissImeAndRun(500L, () -> {
                cancelPendingSelectionImeWait = null;
                launchSelectionMoreTourIfReady(toolbar);
            });
        };
        binding.getRoot().postDelayed(pendingSelectionMoreTourRunnable, 300L);
    }

    private boolean canProceedSelectionMoreTour(@NonNull SelectionToolbar toolbar) {
        if (selectionMoreTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return false;
        }
        if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            return false;
        }
        if (pendingEditorTourRunnable != null || tourCoordinator == null || tourCoordinator.isShowing()) {
            return false;
        }
        CodeEditText activeEditor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
        if (activeEditor == null
                || !activeEditor.hasSelection()
                || activeEditor.isReadOnly()
                || activeEditor.isAnyFloatingPopupShowing()) {
            return false;
        }
        return toolbar == observedSelectionToolbar && toolbar.isVisible() && !toolbar.isMoreMenuShowing();
    }

    private void launchSelectionMoreTourIfReady(@NonNull SelectionToolbar toolbar) {
        if (!canProceedSelectionMoreTour(toolbar)) {
            return;
        }
        View popupContentView = toolbar.getPopupContentViewForTour();
        RectF moreBounds = toolbar.getMoreAnchorBounds();
        if (popupContentView == null || moreBounds == null || moreBounds.isEmpty()) {
            return;
        }

        List<TourStepSpec> steps = Collections.singletonList(
                TourStepSpec.forScreenRect(
                        moreBounds,
                        getString(R.string.vcode_tour_selection_more_title),
                        getString(R.string.vcode_tour_selection_more_desc),
                        FocoraShape.CIRCLE,
                        12f,
                        false
                )
        );
        PopupMirrorSpec mirrorSpec = new PopupMirrorSpec(
                popupContentView,
                toolbar::suspendForTour,
                () -> {
                    CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                    if (editor != null && !viewerCoordinator.isReadOnly() && editor.hasSelection()) {
                        editor.requestFocus();
                    }
                    toolbar.resumeAfterTour();
                }
        );
        boolean started = tourCoordinator.tryStartTour(
                TourKeys.SELECTION_MORE,
                steps,
                true,
                false,
                externalSingleFileMode,
                () -> {
                    CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                    if (editor != null) {
                        editor.pauseCursorSession();
                    }
                    return Unit.INSTANCE;
                },
                () -> {
                    CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                    if (editor != null) {
                        editor.resumeCursorSession();
                    }
                    return Unit.INSTANCE;
                },
                mirrorSpec
        );
        if (started) {
            selectionMoreTourTriggered = true;
        }
    }

    private void cancelPendingSelectionMoreTour() {
        if (pendingSelectionMoreTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingSelectionMoreTourRunnable);
            pendingSelectionMoreTourRunnable = null;
        }
        if (cancelPendingSelectionImeWait != null) {
            Runnable cancel = cancelPendingSelectionImeWait;
            cancelPendingSelectionImeWait = null;
            cancel.run();
        }
    }

    private void bindLspToolbarTourListener() {
        IFileViewer activeViewer = viewerCoordinator != null ? viewerCoordinator.getActiveViewer() : null;
        LspNavigationToolbar toolbar = null;
        if (activeViewer instanceof CodeFileViewer) {
            CodeEditorLayout layout = ((CodeFileViewer) activeViewer).getEditorLayout();
            if (layout != null) {
                toolbar = layout.getLspNavigationToolbar();
            }
        }
        if (toolbar == observedLspToolbar) {
            return;
        }
        detachLspToolbarTourListener();
        if (toolbar == null) {
            return;
        }
        observedLspToolbar = toolbar;
        final LspNavigationToolbar trackedToolbar = toolbar;
        trackedToolbar.setOnTourAvailabilityChangedListener(available -> {
            if (Boolean.TRUE.equals(available)) {
                scheduleLspToolbarTour(trackedToolbar);
            } else {
                cancelPendingLspToolbarTour();
            }
            return Unit.INSTANCE;
        });
    }

    private void detachLspToolbarTourListener() {
        cancelPendingLspToolbarTour();
        if (observedLspToolbar != null) {
            observedLspToolbar.clearTourSuspend();
            observedLspToolbar.setOnTourAvailabilityChangedListener(null);
            observedLspToolbar = null;
        }
    }

    private void scheduleLspToolbarTour(@NonNull LspNavigationToolbar toolbar) {
        if (externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        cancelPendingLspToolbarTour();
        pendingLspToolbarTourRunnable = () -> {
            pendingLspToolbarTourRunnable = null;
            if (!canProceedLspToolbarTour(toolbar)) {
                return;
            }
            if (!hasUnseenLspToolbarOptions(toolbar)) {
                return;
            }
            cancelPendingLspImeWait = tourCoordinator.dismissImeAndRun(500L, () -> {
                cancelPendingLspImeWait = null;
                launchLspToolbarTourIfReady(toolbar);
            });
        };
        binding.getRoot().postDelayed(pendingLspToolbarTourRunnable, 300L);
    }

    private boolean canProceedLspToolbarTour(@NonNull LspNavigationToolbar toolbar) {
        if (externalSingleFileMode || isFinishing() || isDestroyed()) {
            return false;
        }
        if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            return false;
        }
        if (pendingEditorTourRunnable != null || tourCoordinator == null || tourCoordinator.isShowing()) {
            return false;
        }
        if (toolbar != observedLspToolbar || !toolbar.isVisible()) {
            return false;
        }
        CodeEditText activeEditor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
        if (activeEditor != null
                && (activeEditor.isAnyFloatingPopupShowing() || activeEditor.isAutoCompleteVisible())) {
            return false;
        }
        return observedSelectionToolbar == null || !observedSelectionToolbar.isVisible();
    }

    private boolean hasUnseenLspToolbarOptions(@NonNull LspNavigationToolbar toolbar) {
        List<Pair<String, RectF>> optionBounds = toolbar.getOptionAnchorBounds();
        if (optionBounds.isEmpty()) {
            return false;
        }
        Set<String> seenOptions = TourOptionTracker.getSeenOptions(
                EditorActivity.this,
                TourKeys.LSP_TOOLBAR,
                seenLspToolbarOptionsInSession
        );
        for (Pair<String, RectF> entry : optionBounds) {
            RectF rect = entry.getSecond();
            if (rect != null && !rect.isEmpty() && !seenOptions.contains(entry.getFirst())) {
                return true;
            }
        }
        return false;
    }

    private void launchLspToolbarTourIfReady(@NonNull LspNavigationToolbar toolbar) {
        if (!canProceedLspToolbarTour(toolbar)) {
            return;
        }
        List<Pair<String, RectF>> optionBounds = toolbar.getOptionAnchorBounds();
        if (optionBounds.isEmpty()) {
            return;
        }
        Set<String> seenOptions = TourOptionTracker.getSeenOptions(
                EditorActivity.this,
                TourKeys.LSP_TOOLBAR,
                seenLspToolbarOptionsInSession
        );
        List<TourStepSpec> steps = new ArrayList<>(optionBounds.size());
        List<String> offeredOptionIds = new ArrayList<>(optionBounds.size());
        for (Pair<String, RectF> entry : optionBounds) {
            String action = entry.getFirst();
            RectF rect = entry.getSecond();
            if (rect == null || rect.isEmpty() || seenOptions.contains(action)) {
                continue;
            }
            int titleRes;
            int descRes;
            switch (action) {
                case "definition":
                    titleRes = R.string.vcode_tour_lsp_definition_title;
                    descRes = R.string.vcode_tour_lsp_definition_desc;
                    break;
                case "references":
                    titleRes = R.string.vcode_tour_lsp_references_title;
                    descRes = R.string.vcode_tour_lsp_references_desc;
                    break;
                case "rename":
                    titleRes = R.string.vcode_tour_lsp_rename_title;
                    descRes = R.string.vcode_tour_lsp_rename_desc;
                    break;
                case "hover":
                    titleRes = R.string.vcode_tour_lsp_hover_title;
                    descRes = R.string.vcode_tour_lsp_hover_desc;
                    break;
                default:
                    continue;
            }
            steps.add(TourStepSpec.forScreenRect(
                    rect,
                    getString(titleRes),
                    getString(descRes),
                    FocoraShape.CIRCLE,
                    12f,
                    false
            ));
            offeredOptionIds.add(action);
        }
        View popupContentView = toolbar.getPopupContentViewForTour();
        if (steps.isEmpty() || popupContentView == null) {
            return;
        }

        PopupMirrorSpec mirrorSpec = new PopupMirrorSpec(
                popupContentView,
                toolbar::suspendForTour,
                () -> {
                    CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                    if (editor != null && !editor.hasSelection()) {
                        editor.requestFocus();
                    }
                    toolbar.resumeAfterTour();
                }
        );
        tourCoordinator.tryStartTour(
                TourKeys.LSP_TOOLBAR,
                steps,
                true,
                false,
                externalSingleFileMode,
                () -> {
                    CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                    if (editor != null) {
                        editor.pauseCursorSession();
                    }
                    return Unit.INSTANCE;
                },
                () -> {
                    CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
                    if (editor != null) {
                        editor.resumeCursorSession();
                    }
                    return Unit.INSTANCE;
                },
                mirrorSpec,
                true,
                (completedOrSkipped, maxShownStepIndex) -> {
                    if (Boolean.TRUE.equals(completedOrSkipped)) {
                        TourOptionTracker.markSeen(
                                EditorActivity.this,
                                TourKeys.LSP_TOOLBAR,
                                seenLspToolbarOptionsInSession,
                                offeredOptionIds
                        );
                    } else if (maxShownStepIndex >= 0) {
                        int end = Math.min(offeredOptionIds.size(), maxShownStepIndex + 1);
                        TourOptionTracker.markSeen(
                                EditorActivity.this,
                                TourKeys.LSP_TOOLBAR,
                                seenLspToolbarOptionsInSession,
                                offeredOptionIds.subList(0, end)
                        );
                    }
                    return Unit.INSTANCE;
                }
        );
    }

    private void cancelPendingLspToolbarTour() {
        if (pendingLspToolbarTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingLspToolbarTourRunnable);
            pendingLspToolbarTourRunnable = null;
        }
        if (cancelPendingLspImeWait != null) {
            Runnable cancel = cancelPendingLspImeWait;
            cancelPendingLspImeWait = null;
            cancel.run();
        }
    }

    private void bindSnippetTourListener() {
        CodeEditText editor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
        if (editor == observedSnippetEditor) {
            return;
        }
        detachSnippetTourListener();
        if (editor == null) {
            return;
        }
        observedSnippetEditor = editor;
        final CodeEditText trackedEditor = editor;
        trackedEditor.setOnSnippetSessionStateListener(active -> {
            if (active) {
                scheduleSnippetTabStopTour(trackedEditor);
            } else {
                cancelPendingSnippetTour();
            }
        });
    }

    private void detachSnippetTourListener() {
        cancelPendingSnippetTour();
        if (observedSnippetEditor != null) {
            observedSnippetEditor.setOnSnippetSessionStateListener(null);
            observedSnippetEditor = null;
        }
    }

    private void scheduleSnippetTabStopTour(@NonNull CodeEditText editor) {
        if (snippetTabStopTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        cancelPendingSnippetTour();
        pendingSnippetTourRunnable = () -> {
            pendingSnippetTourRunnable = null;
            if (!canProceedSnippetTabStopTour(editor)) {
                return;
            }
            if (!TourCoordinator.hasUnseenSteps(EditorActivity.this, TourKeys.SNIPPET_TABSTOP, 1)) {
                snippetTabStopTourTriggered = true;
                return;
            }
            cancelPendingSnippetImeWait = tourCoordinator.dismissImeAndRun(500L, () -> {
                cancelPendingSnippetImeWait = null;
                launchSnippetTabStopTourIfReady(editor);
            });
        };
        binding.getRoot().postDelayed(pendingSnippetTourRunnable, 260L);
    }

    private boolean canProceedSnippetTabStopTour(@NonNull CodeEditText editor) {
        if (snippetTabStopTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return false;
        }
        if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            return false;
        }
        if (pendingEditorTourRunnable != null || tourCoordinator == null || tourCoordinator.isShowing()) {
            return false;
        }
        CodeEditText activeEditor = viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
        if (activeEditor != editor
                || editor != observedSnippetEditor
                || !editor.isSnippetSessionActive()
                || editor.isReadOnly()
                || editor.isAutoCompleteVisible()
                || editor.isAnyFloatingPopupShowing()) {
            return false;
        }
        return (observedSelectionToolbar == null || !observedSelectionToolbar.isVisible())
                && (observedLspToolbar == null || !observedLspToolbar.isVisible());
    }

    private void launchSnippetTabStopTourIfReady(@NonNull CodeEditText expectedEditor) {
        if (!canProceedSnippetTabStopTour(expectedEditor)) {
            return;
        }

        View visibleTabKey = findVisibleQuickSymbolTabKey();
        TourStepSpec step;
        if (visibleTabKey != null) {
            step = TourStepSpec.forView(
                    visibleTabKey,
                    getString(R.string.vcode_tour_snippet_tab_title),
                    getString(R.string.vcode_tour_snippet_tab_on_desc),
                    FocoraShape.ROUNDED_RECT,
                    8f
            );
        } else {
            RectF placeholderRect = expectedEditor.getActiveSnippetPlaceholderScreenRect();
            if (placeholderRect == null || placeholderRect.isEmpty()) {
                return;
            }
            step = TourStepSpec.forScreenRect(
                    placeholderRect,
                    getString(R.string.vcode_tour_snippet_tab_title),
                    getString(R.string.vcode_tour_snippet_tab_off_desc),
                    FocoraShape.ROUNDED_RECT,
                    8f,
                    false
            );
        }

        boolean started = tourCoordinator.tryStartTour(
                TourKeys.SNIPPET_TABSTOP,
                Collections.singletonList(step),
                true,
                false,
                externalSingleFileMode,
                () -> {
                    expectedEditor.pauseCursorSession();
                    return Unit.INSTANCE;
                },
                () -> {
                    if (!expectedEditor.isReadOnly()) {
                        expectedEditor.requestFocus();
                    }
                    expectedEditor.resumeCursorSession();
                    return Unit.INSTANCE;
                }
        );
        if (started) {
            snippetTabStopTourTriggered = true;
        }
    }

    @Nullable
    private View findVisibleQuickSymbolTabKey() {
        QuickSymbolBar symbolBar = chromeViews != null ? chromeViews.getQuickSymbolBarIfInflated() : null;
        if (symbolBar == null || symbolBar.getVisibility() != View.VISIBLE) {
            return null;
        }
        View tabView = symbolBar.getTabKeyView();
        if (tabView == null || !tabView.isAttachedToWindow() || tabView.getWidth() <= 0 || tabView.getHeight() <= 0) {
            return null;
        }
        Rect visibleRect = new Rect();
        if (!tabView.getGlobalVisibleRect(visibleRect)) {
            return null;
        }
        return visibleRect.width() >= tabView.getWidth() / 2 ? tabView : null;
    }

    private void cancelPendingSnippetTour() {
        if (pendingSnippetTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingSnippetTourRunnable);
            pendingSnippetTourRunnable = null;
        }
        if (cancelPendingSnippetImeWait != null) {
            Runnable cancel = cancelPendingSnippetImeWait;
            cancelPendingSnippetImeWait = null;
            cancel.run();
        }
    }

    private void scheduleTerminalTour(@NonNull TerminalViewer terminalViewer) {
        if (terminalTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        cancelPendingTerminalTour();
        pendingTerminalTourRunnable = () -> {
            pendingTerminalTourRunnable = null;
            if (terminalTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
                return;
            }
            if (binding == null || binding.progressEditorLoading.getVisibility() == View.VISIBLE) {
                return;
            }
            if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                return;
            }
            if (pendingEditorTourRunnable != null || tourCoordinator == null || tourCoordinator.isShowing()) {
                return;
            }
            if (viewerCoordinator == null || viewerCoordinator.getActiveViewer() != terminalViewer) {
                return;
            }
            if (!terminalViewer.isReadyForTour()) {
                return;
            }
            List<TourStepSpec> precheckSteps = buildTerminalTourSteps(terminalViewer);
            if (precheckSteps.isEmpty()) {
                return;
            }
            // Pre-check before dismissing IME so returning release users keep their keyboard open.
            if (!TourCoordinator.hasUnseenSteps(this, TourKeys.TERMINAL, precheckSteps.size())) {
                terminalTourTriggered = true;
                return;
            }
            cancelPendingTerminalImeWait = tourCoordinator.dismissImeAndRun(500L, () -> {
                cancelPendingTerminalImeWait = null;
                launchTerminalTourIfReady(terminalViewer);
            });
        };
        binding.getRoot().postDelayed(pendingTerminalTourRunnable, 300L);
    }

    private void launchTerminalTourIfReady(@NonNull TerminalViewer expectedViewer) {
        if (terminalTourTriggered || externalSingleFileMode || isFinishing() || isDestroyed()) {
            return;
        }
        if (binding == null || binding.progressEditorLoading.getVisibility() == View.VISIBLE) {
            return;
        }
        if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            return;
        }
        if (pendingEditorTourRunnable != null || tourCoordinator == null || tourCoordinator.isShowing()) {
            return;
        }
        if (viewerCoordinator == null || viewerCoordinator.getActiveViewer() != expectedViewer) {
            return;
        }
        if (!expectedViewer.isReadyForTour()) {
            return;
        }
        List<TourStepSpec> steps = buildTerminalTourSteps(expectedViewer);
        if (steps.isEmpty()) {
            return;
        }
        boolean started = tourCoordinator.tryStartTour(
                TourKeys.TERMINAL,
                steps,
                true,
                false,
                externalSingleFileMode,
                null,
                () -> {
                    if (!isFinishing() && !isDestroyed()
                            && viewerCoordinator != null
                            && viewerCoordinator.getActiveViewer() == expectedViewer) {
                        expectedViewer.requestTerminalFocus();
                    }
                    return Unit.INSTANCE;
                }
        );
        if (started) {
            terminalTourTriggered = true;
        }
    }

    private List<TourStepSpec> buildTerminalTourSteps(@NonNull TerminalViewer terminalViewer) {
        List<TourStepSpec> steps = new ArrayList<>(3);
        View keyBar = terminalViewer.getKeyBarView();
        if (keyBar != null && keyBar.getVisibility() == View.VISIBLE
                && keyBar.getWidth() > 0 && keyBar.getHeight() > 0) {
            steps.add(TourStepSpec.forView(
                    keyBar,
                    getString(R.string.vcode_tour_terminal_keys_title),
                    getString(R.string.vcode_tour_terminal_keys_desc),
                    FocoraShape.ROUNDED_RECT,
                    10f
            ));
        }
        View clearBtn = terminalViewer.getClearButtonView();
        if (clearBtn != null && clearBtn.getVisibility() == View.VISIBLE
                && clearBtn.getWidth() > 0 && clearBtn.getHeight() > 0) {
            steps.add(TourStepSpec.forView(
                    clearBtn,
                    getString(R.string.vcode_tour_terminal_clear_title),
                    getString(R.string.vcode_tour_terminal_clear_desc),
                    FocoraShape.CIRCLE
            ));
        }
        View restartBtn = terminalViewer.getRestartButtonView();
        if (restartBtn != null && restartBtn.getVisibility() == View.VISIBLE
                && restartBtn.getWidth() > 0 && restartBtn.getHeight() > 0) {
            steps.add(TourStepSpec.forView(
                    restartBtn,
                    getString(R.string.vcode_tour_terminal_restart_title),
                    getString(R.string.vcode_tour_terminal_restart_desc),
                    FocoraShape.CIRCLE
            ));
        }
        return steps;
    }

    private void cancelPendingTerminalTour() {
        if (pendingTerminalTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingTerminalTourRunnable);
            pendingTerminalTourRunnable = null;
        }
        if (cancelPendingTerminalImeWait != null) {
            Runnable cancel = cancelPendingTerminalImeWait;
            cancelPendingTerminalImeWait = null;
            cancel.run();
        }
    }

    public TourCoordinator getTourCoordinator() {
        return tourCoordinator;
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        cancelPendingTerminalTour();
        cancelPendingSnippetTour();
        cancelPendingLspToolbarTour();
        cancelPendingSelectionMoreTour();
        cancelPendingBreadcrumbTour();
        cancelPendingFileTreeTour();
        if (pendingEditorTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingEditorTourRunnable);
            pendingEditorTourRunnable = null;
        }
        if (tourCoordinator != null) {
            tourCoordinator.dismissActiveTour();
        }
    }

    private void reportFullyDrawnSafe() {
        if (hasReportedFullyDrawn || isFinishing() || isDestroyed()) return;
        hasReportedFullyDrawn = true;
        try {
            reportFullyDrawn();
        } catch (SecurityException ignored) {
        }
    }

    private void triggerStage2IfNeeded() {
        if (stage2Started || isFinishing() || isDestroyed()) return;
        stage2Started = true;
        if (viewModel != null) {
            viewModel.startStage2BackgroundLoad();
        }
    }

    public void toggleReadOnly() { viewerCoordinator.toggleReadOnly(); }
    @Override public void onFileSelected(FileNode fileNode) { dialogRouter.onFileSelected(fileNode, false); }
    @Override public void onFindInFile(FileNode fileNode) { dialogRouter.onFileSelected(fileNode, true); }
    @Override public void onTabSelectedFromExplorer(int index) {
        if (viewerCoordinator != null) {
            viewerCoordinator.switchToTab(index);
        }
        if (!tabletPanePinned && binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayout.closeDrawer(GravityCompat.START);
        }
    }
    @Override public void onTabCloseFromExplorer(int index) {
        if (viewerCoordinator != null) {
            viewerCoordinator.saveCurrentEditorState();
            viewerCoordinator.handleTabClose(index);
        }
    }
    @Override public void onTabletPanePinChanged(boolean pinned) {
        applyTabletPinnedPane(pinned, true);
    }
    public void jumpToPosition(int line, int column) { viewerCoordinator.jumpToPosition(line, column); }
    public void jumpToPosition(File file, int line, int column) { viewerCoordinator.jumpToPosition(file, line, column); }
    public void jumpToLine(int line) { jumpToPosition(line, 1); }

    @Nullable
    public IFileViewer getActiveViewer() {
        return viewerCoordinator != null ? viewerCoordinator.getActiveViewer() : null;
    }

    @Nullable
    public CodeEditText getActiveCodeEditor() {
        return viewerCoordinator != null ? viewerCoordinator.getActiveCodeEditor() : null;
    }

    void switchToTab(int index) {
        if (viewerCoordinator != null) viewerCoordinator.switchToTab(index);
    }

    void openSelectedFile(@Nullable File file) {
        if (file != null && viewModel != null) {
            viewModel.openFile(file);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (viewModel != null) viewModel.stopFileWatcher();
        IFileViewer activeViewer = viewerCoordinator != null ? viewerCoordinator.getActiveViewer() : null;
        if (activeViewer instanceof CodeFileViewer) ((CodeFileViewer) activeViewer).flushContentToViewModel();
        if (viewerCoordinator != null) viewerCoordinator.saveCurrentEditorState();
        if (viewModel != null) viewModel.onStopSync();
    }

    @Override
    protected void onPause() {
        super.onPause();
        hasPausedOnce = true;
        if (viewerCoordinator != null) {
            viewerCoordinator.dismissBreadcrumbDropdown();
            IFileViewer activeViewer = viewerCoordinator.getActiveViewer();
            if (activeViewer != null) activeViewer.onPause();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        reloadKeybindingsIfModified();
        if (viewModel != null) {
            if (hasPausedOnce) {
                viewModel.reloadSettings();
                viewModel.startFileWatcher();
                viewModel.refreshFileTree();
                viewModel.validateOpenFilesWithDisk();
            } else if (stage2Started) {
                viewModel.startFileWatcher();
            }
        }
        IFileViewer activeViewer = viewerCoordinator != null ? viewerCoordinator.getActiveViewer() : null;
        if (activeViewer != null) activeViewer.onResume();
    }

    private void reloadKeybindingsIfModified() {
        KeybindingManager km = KeybindingManager.getInstance();
        File kbFile = km.getKeybindingsJsonFile();
        if (!kbFile.exists()) {
            return;
        }
        long mtime = kbFile.lastModified();
        if (lastKeybindingsMtime == -1L) {
            lastKeybindingsMtime = mtime;
            return;
        }
        if (mtime != lastKeybindingsMtime) {
            lastKeybindingsMtime = mtime;
            km.reload();
        }
    }

    @Override
    protected void onDestroy() {
        cancelPendingTerminalTour();
        detachSnippetTourListener();
        detachLspToolbarTourListener();
        detachSelectionToolbarTourListener();
        cancelPendingBreadcrumbTour();
        cancelPendingFileTreeTour();
        if (pendingEditorTourRunnable != null && binding != null) {
            binding.getRoot().removeCallbacks(pendingEditorTourRunnable);
            pendingEditorTourRunnable = null;
        }
        if (tourCoordinator != null) {
            tourCoordinator.dismissActiveTour();
        }
        if (viewerCoordinator != null) viewerCoordinator.dismissBreadcrumbDropdown();
        if (dialogRouter != null) dialogRouter.dispose();
        if (projectDirectory != null) IdeEventBus.getInstance().publish(new ProjectEvent.ProjectClosedEvent(projectDirectory));
        super.onDestroy();
        if (viewerCoordinator != null) viewerCoordinator.stopWebServer();
        ServerNotificationHelper.cancelServerNotification(this);
        if (viewerManager != null) viewerManager.destroyAll();
        PtyTransport.Global.get().reapDeadProcesses();
        if (isFinishing() && externalSingleFileMode && isCachedExternalCopy && externalTargetFile != null) {
            final File fileToClean = externalTargetFile;
            ExecutorProvider.getInstance().runOnIo(() ->
                    FileUtils.deleteOpenCacheSessionDir(getApplicationContext(), fileToClean));
        }
    }

    @Override public void reportDiagnosticLoading(File file) { if (viewModel != null) viewModel.setDiagnosticLoading(file); }
    @Override public void reportProblems(File file, List<Problem> problems) { if (viewModel != null) viewModel.reportProblems(file, problems); }
    @Override public void navigateToLocation(LspLocation result) { dialogRouter.navigateToLocation(result); }
    @Override public void showReferences(List<LspLocation> result) { dialogRouter.showReferences(result); }
    @Override public void reportBreadcrumbSymbols(File file, List<BreadcrumbView.BreadcrumbSymbol> symbols) {
        viewerCoordinator.reportBreadcrumbSymbols(file, symbols);
        scheduleBreadcrumbTour();
    }
}
