package com.cocode.vcode.ide.ui.editor;

import android.content.Intent;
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
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.view.GravityCompat;
import androidx.core.view.OneShotPreDrawListener;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.events.ProjectEvent;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.PtyTransport;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.databinding.ActivityEditorBinding;
import com.cocode.vcode.ide.di.IdeAppGraph;
import com.cocode.vcode.ide.ui.base.BaseActivity;
import com.cocode.vcode.ide.ui.editor.helper.ServerNotificationHelper;
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.IEditorCallback;
import com.cocode.vcode.ide.ui.editor.viewer.IFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.ViewerManager;
import com.cocode.vcode.ide.ui.editor.viewer.WebPreviewViewer;
import com.cocode.vcode.ide.ui.filetree.FileTreeFragment;
import com.cocode.vcode.ide.ui.util.UiUtils;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.FontManager;
import com.cocode.vcode.ide.utils.LocalWebServer;
import com.cocode.vcode.ide.utils.ProjectFileRecovery;
import com.cocode.vcode.ide.views.BreadcrumbView;
import com.cocode.vcode.ide.views.CodeEditText;
import com.cocode.vcode.ide.views.DiagnosticBar;

import java.io.File;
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
    private EditorChromeViews chromeViews;
    private EditorViewModel viewModel;
    private ViewerManager viewerManager;
    private WorkspaceDialogRouter dialogRouter;
    private EditorViewerCoordinator viewerCoordinator;
    private EditorKeyDispatcher keyDispatcher;
    private File projectDirectory;

    private String pendingOpenFilePath = null;
    private String pendingOpenSourceUri = null;
    private Runnable pendingDrawerAction = null;
    private boolean hasPausedOnce = false;
    private boolean hasReportedFullyDrawn = false;
    private boolean stage2Started = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        binding = ActivityEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        UiUtils.applySystemBarInsets(binding.drawerLayout, binding.mainContent, binding.drawerContainer);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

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
        if (isFromIntent) {
            final File intentDir = projectDirectory;
            ExecutorProvider.getInstance().runOnIo(() -> ProjectFileRecovery.purgeAccidentalIntentVCodeDir(intentDir));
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
        viewModel.initProject(projectDirectory, projectId, projectName, isFromIntent);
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
        setupListeners();
        setupObservers();
        IdeEventBus.getInstance().publish(new ProjectEvent.ProjectLoadedEvent(projectDirectory, projectName));

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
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
        if (path != null) {
            File file = new File(path);
            if (file.exists() && file.isFile()) {
                if (sourceUri != null) viewModel.openFile(file, sourceUri);
                else viewModel.openFile(file);
                viewModel.validateOpenFilesWithDisk();
            }
        }
    }

    private void setupFragments() {
        if (getSupportFragmentManager().findFragmentById(binding.drawerContainer.getId()) == null) {
            FragmentTransaction ft = getSupportFragmentManager().beginTransaction();
            ft.replace(binding.drawerContainer.getId(), new FileTreeFragment());
            ft.commit();
        }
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
            }

            @Override
            public void onDrawerClosed(@NonNull View drawerView) {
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
            binding.drawerLayout.openDrawer(GravityCompat.START);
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
    }

    private void scheduleFirstFrameDrawn() {
        if (hasReportedFullyDrawn && stage2Started) return;
        OneShotPreDrawListener.add(binding.getRoot(), () -> {
            reportFullyDrawnSafe();
            triggerStage2IfNeeded();
            binding.getRoot().post(() -> IdeAppGraph.getInstance().schedulePostFirstFrameWarmUp());
        });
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
        if (viewerCoordinator != null) viewerCoordinator.dismissBreadcrumbDropdown();
    }

    @Override
    protected void onResume() {
        super.onResume();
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

    @Override
    protected void onDestroy() {
        if (viewerCoordinator != null) viewerCoordinator.dismissBreadcrumbDropdown();
        if (dialogRouter != null) dialogRouter.dispose();
        if (projectDirectory != null) IdeEventBus.getInstance().publish(new ProjectEvent.ProjectClosedEvent(projectDirectory));
        super.onDestroy();
        if (viewerCoordinator != null) viewerCoordinator.stopWebServer();
        ServerNotificationHelper.cancelServerNotification(this);
        if (viewerManager != null) viewerManager.destroyAll();
        PtyTransport.Global.get().reapDeadProcesses();
    }

    @Override public void reportDiagnosticLoading(File file) { if (viewModel != null) viewModel.setDiagnosticLoading(file); }
    @Override public void reportProblems(File file, List<Problem> problems) { if (viewModel != null) viewModel.reportProblems(file, problems); }
    @Override public void navigateToLocation(LspLocation result) { dialogRouter.navigateToLocation(result); }
    @Override public void showReferences(List<LspLocation> result) { dialogRouter.showReferences(result); }
    @Override public void reportBreadcrumbSymbols(File file, List<BreadcrumbView.BreadcrumbSymbol> symbols) {
        viewerCoordinator.reportBreadcrumbSymbols(file, symbols);
    }
}
