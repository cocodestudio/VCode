package com.cocode.vcode.ide.ui.editor;

import android.content.Context;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.model.Result;
import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.autocomplete.ProjectSymbolIndex;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.refactor.FileReferenceUpdater;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.ui.editor.helper.EditorGitHelper;
import com.cocode.vcode.ide.ui.editor.helper.ProjectMetaHelper;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * EditorViewModel serves as the centralized state manager for the EditorActivity.
 * it orchestrates file system operations, project state persistence, settings management,
 * and Git status tracking to ensure a reactive and consistent editing experience.
 */
public class EditorViewModel extends ViewModel {

    private final Context appContext;
    private final FileRepository fileRepo;
    private final ProjectStateRepository stateRepo;
    private final SettingsRepository settingsRepo;
    private final ProjectRepository projectRepo;

    // Reactive streams for UI components to observe
    private final MutableLiveData<List<EditorFile>> openFilesLiveData = new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<Integer> activeTabIndexLiveData = new MutableLiveData<>(-1);
    private final MutableLiveData<Result<Boolean>> fileSaveResult = new MutableLiveData<>();
    private final MutableLiveData<ProjectState> projectStateLiveData = new MutableLiveData<>();
    private final MutableLiveData<List<FileNode>> fileTreeLiveData = new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<AppSettings> settingsLiveData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> isEditorLoadingLiveData = new MutableLiveData<>(false);
    private final MutableLiveData<List<File>> refactoredFilesLiveData = new MutableLiveData<>();
    private final MutableLiveData<List<File>> externallyChangedFilesLiveData = new MutableLiveData<>();

    /**
     * Maps repository-relative file paths to their current Git status (e.g., Modified, Untracked).
     * This is used to provide visual feedback (colored overlays) in the File Tree.
     */
    private final MutableLiveData<Map<String, FileStatus.Type>> gitStatusesLiveData = new MutableLiveData<>(new HashMap<>());
    private final MutableLiveData<List<Problem>> problemsLiveData = new MutableLiveData<>(new ArrayList<>());
    private final Map<String, List<Problem>> fileProblemsMap = new HashMap<>();
    private final MutableLiveData<int[]> activeFileDiagnostics = new MutableLiveData<>();

    private File projectRoot;
    private String projectId;
    private String projectName;
    private ProjectState currentState;
    private ProjectFileWatcher projectFileWatcher;
    /**
     * Background task for periodic automatic saving of all dirty files.
     */
    private final Runnable autoSaveRunnable = this::saveAll;
    /**
     * When true, the default "open project mainFile" step inside restoreTabsFromState is skipped.
     * Set by EditorActivity when the editor is launched from an external file intent so that the
     * externally-requested file (opened after session restore) stays as the active tab.
     */
    private boolean skipDefaultFileOpen = false;
    private boolean isFromIntent = false;

    private final AtomicLong settingsSequence = new AtomicLong(0);

    private final SettingsRepository.OnSettingsChangedListener settingsChangedListener;

    private final com.cocode.vcode.ide.core.event.WorkspaceEventManager.WorkspaceSyncListener workspaceSyncListener =
            (changedRoot, forceReloadPaths, alreadyDeltaIndexed) -> {
                if (changedRoot == null || (projectRoot != null && FileUtils.isSameFile(changedRoot, projectRoot))) {
                    onWorkspaceSynced(forceReloadPaths, alreadyDeltaIndexed);
                }
            };

    public EditorViewModel(Context appContext, FileRepository fileRepo, ProjectStateRepository stateRepo, SettingsRepository settingsRepo, ProjectRepository projectRepo) {
        this.appContext = appContext != null ? appContext.getApplicationContext() : null;
        if (this.appContext != null) {
            com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem.getInstance().setSafContentPort(
                    new com.cocode.vcode.ide.platform.AndroidSafContentPort(this.appContext));
        }
        this.fileRepo = fileRepo;
        this.stateRepo = stateRepo;
        this.settingsRepo = settingsRepo;
        this.projectRepo = projectRepo;
        this.settingsChangedListener = updated -> {
            final long seq = settingsSequence.incrementAndGet();
            // When a project is open, re-layer the project's local overrides on top of the updated
            // global settings snapshot so rapid slider drags do not erase project-specific tabSize or wordWrap.
            AppSettings effective = (projectRoot != null) ? this.settingsRepo.loadMergedSettings(projectRoot) : updated;
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                settingsLiveData.setValue(effective);
            } else {
                settingsLiveData.postValue(effective);
            }
        };
        this.settingsRepo.addListener(settingsChangedListener);
        reloadSettings();
        com.cocode.vcode.ide.core.event.WorkspaceEventManager.getInstance().addSyncListener(workspaceSyncListener);
    }

    public void setSkipDefaultFileOpen(boolean skip) {
        this.skipDefaultFileOpen = skip;
    }

    public boolean isFromIntent() {
        return isFromIntent;
    }

    // --- Getters for reactive data streams ---
    public LiveData<List<FileNode>> getFileTree() {
        return fileTreeLiveData;
    }

    public File getProjectRoot() {
        return projectRoot;
    }

    public LiveData<List<EditorFile>> getOpenFiles() {
        return openFilesLiveData;
    }

    public LiveData<List<File>> getRefactoredFiles() {
        return refactoredFilesLiveData;
    }

    public LiveData<List<File>> getExternallyChangedFiles() {
        return externallyChangedFilesLiveData;
    }

    public LiveData<Integer> getActiveTabIndex() {
        return activeTabIndexLiveData;
    }

    public LiveData<Result<Boolean>> getFileSaveResult() {
        return fileSaveResult;
    }

    public LiveData<ProjectState> getProjectState() {
        return projectStateLiveData;
    }

    public String getProjectName() {
        return projectName;
    }

    public LiveData<List<Problem>> getProblems() {
        return problemsLiveData;
    }

    public LiveData<List<com.cocode.vcode.ide.core.console.ConsoleLogEntry>> getLiveConsoleLogs() {
        return com.cocode.vcode.ide.core.console.LiveConsoleManager.getInstance().getLogs();
    }

    public void clearLiveConsoleLogs() {
        com.cocode.vcode.ide.core.console.LiveConsoleManager.getInstance().clearLogs();
    }

    public LiveData<int[]> getActiveFileDiagnostics() {
        return activeFileDiagnostics;
    }

    public void reportProblems(File file, List<Problem> problems) {
        if (file == null) return;
        String path = file.getAbsolutePath();
        if (problems == null || problems.isEmpty()) {
            fileProblemsMap.remove(path);
        } else {
            fileProblemsMap.put(path, problems);
        }

        List<Problem> allProblems = new ArrayList<>();
        for (List<Problem> list : fileProblemsMap.values()) {
            allProblems.addAll(list);
        }
        problemsLiveData.postValue(allProblems);

        int activeIndex = getActiveTabIndexValue();
        if (activeIndex >= 0 && activeIndex < getOpenFilesList().size()) {
            EditorFile activeFile = getOpenFilesList().get(activeIndex);
            if (activeFile.getFile().getAbsolutePath().equals(path)) {
                recalculateActiveDiagnostics(path);
            }
        }
    }

    public void removeProblem(Problem problem) {
        if (problem == null) return;
        String path = problem.getFile() != null ? problem.getFile().getAbsolutePath() : null;
        if (path != null) {
            List<Problem> list = fileProblemsMap.get(path);
            if (list != null) {
                List<Problem> mutableList = new ArrayList<>(list);
                boolean removed = mutableList.remove(problem);
                if (!removed) {
                    for (int i = 0; i < mutableList.size(); i++) {
                        Problem p = mutableList.get(i);
                        if (p.getLine() == problem.getLine() &&
                                ((problem.getCode() != null && problem.getCode().equals(p.getCode()))
                                || (problem.getMessage() != null && problem.getMessage().equals(p.getMessage())))) {
                            mutableList.remove(i);
                            removed = true;
                            break;
                        }
                    }
                }
                if (removed) {
                    if (mutableList.isEmpty()) {
                        fileProblemsMap.remove(path);
                    } else {
                        fileProblemsMap.put(path, mutableList);
                    }
                    List<Problem> allProblems = new ArrayList<>();
                    for (List<Problem> l : fileProblemsMap.values()) {
                        allProblems.addAll(l);
                    }
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                        problemsLiveData.setValue(allProblems);
                    } else {
                        problemsLiveData.postValue(allProblems);
                    }
                    recalculateActiveDiagnostics(path);
                }
            }
        } else {
            for (Map.Entry<String, List<Problem>> entry : new ArrayList<>(fileProblemsMap.entrySet())) {
                List<Problem> mutableList = new ArrayList<>(entry.getValue());
                boolean removed = mutableList.remove(problem);
                if (!removed) {
                    for (int i = 0; i < mutableList.size(); i++) {
                        Problem p = mutableList.get(i);
                        if (p.getLine() == problem.getLine() &&
                                ((problem.getCode() != null && problem.getCode().equals(p.getCode()))
                                || (problem.getMessage() != null && problem.getMessage().equals(p.getMessage())))) {
                            mutableList.remove(i);
                            removed = true;
                            break;
                        }
                    }
                }
                if (removed) {
                    if (mutableList.isEmpty()) {
                        fileProblemsMap.remove(entry.getKey());
                    } else {
                        fileProblemsMap.put(entry.getKey(), mutableList);
                    }
                    List<Problem> allProblems = new ArrayList<>();
                    for (List<Problem> l : fileProblemsMap.values()) {
                        allProblems.addAll(l);
                    }
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                        problemsLiveData.setValue(allProblems);
                    } else {
                        problemsLiveData.postValue(allProblems);
                    }
                    recalculateActiveDiagnostics(entry.getKey());
                    break;
                }
            }
        }
    }

    private void recalculateActiveDiagnostics(String path) {
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(diagnosticWatchdogRunnable);
        List<Problem> problems = fileProblemsMap.get(path);
        int[] counts = new int[]{0, 0, 0};
        if (problems != null) {
            for (Problem p : problems) {
                if (p.getSeverity() == Problem.Severity.ERROR) {
                    counts[0]++;
                } else if (p.getSeverity() == Problem.Severity.WARNING) {
                    counts[1]++;
                } else {
                    counts[2]++;
                }
            }
        }
        activeFileDiagnostics.postValue(counts);
    }    private final Runnable diagnosticWatchdogRunnable = () -> {
        if (activeFileDiagnostics.getValue() == null) {
            int activeIndex = getActiveTabIndexValue();
            if (activeIndex >= 0 && activeIndex < getOpenFilesList().size()) {
                EditorFile activeFile = getOpenFilesList().get(activeIndex);
                recalculateActiveDiagnostics(activeFile.getFile().getAbsolutePath());
            } else {
                activeFileDiagnostics.postValue(new int[]{0, 0, 0});
            }
        }
    };

    public void setDiagnosticLoading(File file) {
        if (projectRoot == null || file == null) return;
        List<EditorFile> openFiles = getOpenFilesList();
        Integer activeIdx = getActiveTabIndexValue();
        if (activeIdx != null && activeIdx >= 0 && activeIdx < openFiles.size()) {
            if (openFiles.get(activeIdx).getFile().getAbsolutePath().equals(file.getAbsolutePath())) {
                activeFileDiagnostics.postValue(null);
                ExecutorProvider.getInstance().getMainHandler().removeCallbacks(diagnosticWatchdogRunnable);
                ExecutorProvider.getInstance().getMainHandler().postDelayed(diagnosticWatchdogRunnable, 4000L);
            }
        }
    }

    public LiveData<AppSettings> getSettingsLiveData() {
        return settingsLiveData;
    }

    public LiveData<Map<String, FileStatus.Type>> getGitStatuses() {
        return gitStatusesLiveData;
    }

    public LiveData<Boolean> getIsEditorLoading() {
        return isEditorLoadingLiveData;
    }

    public void setEditorLoading(boolean loading) {
        if (Boolean.TRUE.equals(isEditorLoadingLiveData.getValue()) == loading) return;
        isEditorLoadingLiveData.setValue(loading);
    }

    /**
     * Loads the latest application settings from the repository and updates the LiveData.
     */
    public void reloadSettings() {
        final long seq = settingsSequence.incrementAndGet();
        ExecutorProvider.getInstance().runOnIo(() -> {
            AppSettings freshSettings = projectRoot != null ? settingsRepo.loadMergedSettings(projectRoot) : settingsRepo.loadSettings();
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (settingsSequence.get() == seq) {
                    settingsLiveData.setValue(freshSettings);
                }
            });
        });
    }

    /**
     * Initializes the ViewModel with project metadata and restores the previous session's state.
     *
     * @param root  The root directory of the project.
     * @param pId   Unique identifier for the project.
     * @param pName Human-friendly name of the project.
     */
    public void loadProject(File root) {
        if (root == null) return;
        initProject(root, root.getName(), root.getName());
        WorkspaceIndexService.getInstance().indexProjectIncremental(root);
    }

    public void initProject(File root, String pId, String pName) {
        initProject(root, pId, pName, false);
    }

    /**
     * Initializes the ViewModel with project metadata and restores the previous session's state.
     *
     * @param root        The root directory of the project.
     * @param pId         Unique identifier for the project.
     * @param pName       Human-friendly name of the project.
     * @param fromIntent  True if the editor was launched from an external file intent.
     */
    public void initProject(File root, String pId, String pName, boolean fromIntent) {
        if (this.projectRoot != null) return; // Guard against multiple initializations

        this.projectRoot = root;
        this.projectId = pId;
        this.projectName = pName;
        this.isFromIntent = fromIntent;

        // Cleanup legacy virtual files that may have been written to disk previously
        File legacyApiFile = new File(projectRoot, "vcode_api_tester.api");
        if (legacyApiFile.exists() && legacyApiFile.isFile()) {
            legacyApiFile.delete();
        }
        File[] legacyTermFiles = projectRoot.listFiles((dir, name) -> name != null && name.startsWith("vcode_terminal") && name.endsWith(".term"));
        if (legacyTermFiles != null) {
            for (File f : legacyTermFiles) {
                if (f.isFile()) f.delete();
            }
        }

        refreshFileTree();
        if (projectFileWatcher != null) {
            projectFileWatcher.stopWatching();
        }
        projectFileWatcher = new ProjectFileWatcher(projectRoot, new ProjectFileWatcher.Callback() {
            @Override
            public void onFileSystemChanged() {
                EditorViewModel.this.onFileSystemChanged();
            }

            @Override
            public void onFileSystemChanged(List<ProjectFileWatcher.FileChangeEvent> events) {
                EditorViewModel.this.onFileSystemChanged(events);
            }
        });
        projectFileWatcher.startWatching();

        isEditorLoadingLiveData.setValue(true);

        // Load project-specific state (open tabs, scroll positions) from the metadata repository
        ExecutorProvider.getInstance().runOnIo(() -> {
            ProjectState state = stateRepo.loadStateSync(projectRoot, projectId, isFromIntent);
            ExecutorProvider.getInstance().runOnMain(() -> {
                currentState = state;
                projectStateLiveData.setValue(currentState);
                restoreTabsFromState(currentState);
            });
        });
    }

    /**
     * Restores file tabs based on the persisted project state.
     */
    private void restoreTabsFromState(ProjectState state) {
        List<String> paths = state.getOpenFilePaths();
        if (paths == null || paths.isEmpty()) {
            isEditorLoadingLiveData.setValue(false);
            if (!skipDefaultFileOpen && !isFromIntent) {
                ExecutorProvider.getInstance().runOnIo(() -> {
                    try {
                        File metaFile = new File(new File(new File(projectRoot, ProjectRepository.VCODE_DIR), ProjectRepository.META_DIR), ProjectRepository.PROJECT_FILE);
                        if (metaFile.exists()) {
                            String metaContent = FileUtils.readFile(metaFile);
                            org.json.JSONObject metaJson = new org.json.JSONObject(metaContent);
                            String mainFileName = metaJson.optString("mainFile", "index.html");
                            File mainFile = new File(projectRoot, mainFileName);
                            if (mainFile.exists()) {
                                ExecutorProvider.getInstance().runOnMain(() -> openFile(mainFile));
                            }
                        }
                    } catch (Exception ignored) {
                    }
                });
            }
            return;
        }

        ExecutorProvider.getInstance().runOnIo(() -> {
            List<EditorFile> restoredFiles = new ArrayList<>();
            for (String relativePath : paths) {
                File file = new File(projectRoot, relativePath);
                FileType fileType = FileType.fromExtension(com.cocode.vcode.ide.utils.FileUtils.getExtension(file.getName()));
                boolean isVirtual = (state.getVirtualFiles() != null && state.getVirtualFiles().containsKey(relativePath)) || fileType == FileType.API_TESTER || fileType == FileType.TERMINAL;

                if (isVirtual || (file.exists() && file.isFile())) {
                    try {
                        EditorFile ef = new EditorFile(UUID.randomUUID().toString(), file, "", fileType);
                        ef.setScrollY(state.getScrollFor(relativePath));
                        ef.setCursorPosition(state.getCursorFor(relativePath));
                        if (isVirtual) ef.setVirtual(true);
                        ef.setContentLoaded(false);
                        restoredFiles.add(ef);
                    } catch (Exception ignored) {
                    }
                }
            }

            int targetTab = state.getActiveTabIndex();
            if (targetTab < 0 || targetTab >= restoredFiles.size()) {
                targetTab = restoredFiles.isEmpty() ? -1 : 0;
            }

            if (targetTab >= 0) {
                EditorFile active = restoredFiles.get(targetTab);
                if (active.isVirtual()) {
                    String relativePath = active.getRelativePath(projectRoot);
                    String content = state.getVirtualFile(relativePath);
                    active.setContent(content != null ? content : "");
                    active.markSaved();
                    active.setContentLoaded(true);
                } else if (!active.isBinaryAsset()) {
                    try {
                        String content = FileUtils.readFile(active.getFile());
                        active.setContent(content);
                        active.markSaved();
                        active.setLastDiskModified(active.getFile().lastModified());
                        active.setLastDiskSize(active.getFile().length());
                        // Only mark loaded on success — if this throws, contentLoaded stays
                        // false so CodeFileViewer.bindFile() will retry the read.
                        active.setContentLoaded(true);
                    } catch (Exception e) {
                        // Leave contentLoaded = false intentionally. bindFile will detect
                        // the unloaded state and load content asynchronously as a fallback.
                        active.setContentLoaded(false);
                    }
                } else {
                    // Binary assets don't have text content — mark loaded so bindFile
                    // doesn't try to read them as text.
                    active.setContentLoaded(true);
                }
            }

            final int finalTargetTab = targetTab;
            ExecutorProvider.getInstance().runOnMain(() -> {
                openFilesLiveData.setValue(restoredFiles);
                activeTabIndexLiveData.setValue(finalTargetTab);
                isEditorLoadingLiveData.setValue(false);

                loadRemainingTabsAsync(restoredFiles);
            });
        });
    }

    private void loadRemainingTabsAsync(List<EditorFile> files) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            boolean updated = false;
            Integer activeIdx = activeTabIndexLiveData.getValue();
            for (int i = 0; i < files.size(); i++) {
                EditorFile ef = files.get(i);
                // Skip the active tab — it was already loaded synchronously in restoreTabsFromState.
                if (activeIdx != null && i == activeIdx) continue;
                if (!ef.isContentLoaded()) {
                    if (ef.isVirtual()) {
                        String relativePath = ef.getRelativePath(projectRoot);
                        String content = currentState != null ? currentState.getVirtualFile(relativePath) : null;
                        ef.setContent(content != null ? content : "");
                        ef.markSaved();
                    } else if (!ef.isBinaryAsset()) {
                        try {
                            String content = FileUtils.readFile(ef.getFile());
                            ef.setContent(content);
                            ef.markSaved();
                            ef.setLastDiskModified(ef.getFile().lastModified());
                            ef.setLastDiskSize(ef.getFile().length());
                        } catch (Exception ignored) {
                        }
                    }
                    ef.setContentLoaded(true);
                    updated = true;
                }
            }
            if (updated) {
                ExecutorProvider.getInstance().runOnMain(() -> {
                    List<EditorFile> currentDocs = getOpenFilesList();
                    if (!currentDocs.isEmpty()) {
                        openFilesLiveData.setValue(new ArrayList<>(currentDocs));
                    }
                });
            }
        });
    }

    private final Runnable refreshFileTreeRunnable = this::executeRefreshFileTree;

    /**
     * Rebuilds the file tree representation based on the current disk state.
     * Debounced by 300ms to coalesce rapid successive triggers.
     */
    public void refreshFileTree() {
        if (projectRoot == null) return;
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(refreshFileTreeRunnable);
        ExecutorProvider.getInstance().getMainHandler().postDelayed(refreshFileTreeRunnable, 300L);
    }

    private void executeRefreshFileTree() {
        if (projectRoot == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            List<FileNode> nodes = FileUtils.buildFileTree(projectRoot);
            ExecutorProvider.getInstance().runOnMain(() -> {
                fileTreeLiveData.setValue(nodes);
                // Trigger a refresh of Git statuses to sync with the new tree
                refreshGitStatuses();
            });
        });
    }

    /**
     * Reacts to real-time filesystem events (e.g. from FileObserver or terminal commands).
     * Refreshes the file tree and synchronizes open editor buffers.
     */
    public void onFileSystemChanged() {
        onFileSystemChanged(null);
    }

    public void onFileSystemChanged(@androidx.annotation.Nullable List<ProjectFileWatcher.FileChangeEvent> events) {
        refreshFileTree();
        validateOpenFilesWithDisk();
        if (projectRoot == null) return;

        if (events == null || events.isEmpty()) {
            ProjectIndex.getInstance().indexProjectIncremental(projectRoot);
            return;
        }

        List<File> dirtyFiles = new ArrayList<>();
        List<File> deletedFiles = new ArrayList<>();
        for (ProjectFileWatcher.FileChangeEvent ev : events) {
            if (ev.getType() == ProjectFileWatcher.ChangeType.DELETED) {
                deletedFiles.add(ev.getFile());
            } else {
                dirtyFiles.add(ev.getFile());
            }
        }

        ProjectIndex.getInstance().indexFilesDelta(projectRoot, dirtyFiles, deletedFiles);
    }

    public void startFileWatcher() {
        if (projectFileWatcher != null) {
            projectFileWatcher.startWatching();
        }
    }

    public void stopFileWatcher() {
        if (projectFileWatcher != null) {
            projectFileWatcher.stopWatching();
        }
    }

    public void saveActiveFileImmediately() {
        AppSettings settings = settingsLiveData.getValue();
        if (settings != null && settings.autoSave) {
            cancelPendingAutoSave();
            saveFile(getActiveTabIndexValue());
        }
    }

    /**
     * Cancels any queued debounced auto-save callback.
     */
    public void cancelPendingAutoSave() {
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(autoSaveRunnable);
    }

    /**
     * Analyzes the project's Git repository to identify modified, untracked, or staged files.
     * Results are mapped by relative path for easy lookup by the UI.
     */
    public void refreshGitStatuses() {
        EditorGitHelper.refreshGitStatuses(projectRoot, gitStatusesLiveData);
    }

    /**
     * Refreshes workspace state after an external Git or sync operation, avoiding duplicate
     * project-wide index scans when targeted delta indexing has already been scheduled.
     */
    public void onWorkspaceSynced(@androidx.annotation.Nullable Set<String> forceReloadCanonicalPaths,
                                  boolean alreadyDeltaIndexed) {
        refreshFileTree();
        validateOpenFilesWithDisk(forceReloadCanonicalPaths);
        if (!alreadyDeltaIndexed && projectRoot != null) {
            ProjectIndex.getInstance().indexProjectIncremental(projectRoot);
        }
        refreshGitStatuses();
    }

    /**
     * Synchronizes open file content with their respective files on disk.
     * This handles scenarios where files were modified or deleted by external processes.
     */
    public void validateOpenFilesWithDisk() {
        validateOpenFilesWithDisk(null);
    }

    /**
     * Synchronizes open file content with disk, optionally forcing reload for dirty buffers
     * whose on-disk contents were replaced by operations such as conflict resolution or reset.
     */
    public void validateOpenFilesWithDisk(@androidx.annotation.Nullable Set<String> forceReloadCanonicalPaths) {
        if (projectRoot == null) return;

        ExecutorProvider.getInstance().runOnIo(() -> {
            List<EditorFile> currentDocs = getOpenFilesList();
            if (currentDocs.isEmpty()) return;

            java.util.Set<String> missingPaths = new java.util.HashSet<>();
            java.util.Map<String, String> updatedContent = new java.util.HashMap<>();
            java.util.Map<String, String> expectedDocContent = new java.util.HashMap<>();

            for (EditorFile doc : currentDocs) {
                if (doc.isVirtual()) continue;

                File fileOnDisk = doc.getFile();
                if (!fileOnDisk.exists()) {
                    missingPaths.add(fileOnDisk.getAbsolutePath());
                } else if (!doc.isBinaryAsset()) {
                    boolean forceReload = isForceReloadTarget(fileOnDisk, forceReloadCanonicalPaths);
                    if (doc.isDirty() && !forceReload) {
                        continue;
                    }
                    long diskMod = fileOnDisk.lastModified();
                    long diskSize = fileOnDisk.length();

                    try {
                        String currentDocContent = doc.getContent();
                        String diskContent = com.cocode.vcode.ide.utils.FileUtils.readFile(fileOnDisk);
                        doc.setLastDiskModified(diskMod);
                        doc.setLastDiskSize(diskSize);
                        boolean matches = !forceReload
                                && FileUtils.matchesDiskContent(fileOnDisk, diskContent, currentDocContent);
                        if (!matches || (forceReload && doc.isDirty())) {
                            updatedContent.put(fileOnDisk.getAbsolutePath(), diskContent);
                            expectedDocContent.put(fileOnDisk.getAbsolutePath(), currentDocContent);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }

            if (!missingPaths.isEmpty() || !updatedContent.isEmpty()) {
                if (!missingPaths.isEmpty()) {
                    for (String missing : missingPaths) {
                        com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().removeFileFromIndex(new File(missing));
                    }
                }
                ExecutorProvider.getInstance().runOnMain(() -> {
                    List<EditorFile> latestDocs = new java.util.ArrayList<>(getOpenFilesList());
                    boolean actuallyAltered = false;
                    int activeIndex = getActiveTabIndexValue();
                    String activeFileId = (activeIndex >= 0 && activeIndex < latestDocs.size())
                            ? latestDocs.get(activeIndex).getId() : null;
                    List<File> externallyModifiedFiles = new ArrayList<>();

                    java.util.Iterator<EditorFile> iterator = latestDocs.iterator();
                    while (iterator.hasNext()) {
                        EditorFile doc = iterator.next();
                        String path = doc.getFile().getAbsolutePath();
                        if (missingPaths.contains(path)) {
                            iterator.remove();
                            actuallyAltered = true;
                        } else {
                            if (updatedContent.containsKey(path)) {
                                // Re-check on main thread so edits made while the IO read was in flight are never overwritten.
                                boolean forceReload = isForceReloadTarget(doc.getFile(), forceReloadCanonicalPaths);
                                String captured = expectedDocContent.get(path);
                                if (!forceReload && (doc.isDirty() || !Objects.equals(doc.getContent(), captured))) {
                                    continue;
                                }
                                doc.setContent(updatedContent.get(path));
                                doc.markSaved();
                                actuallyAltered = true;
                                if (doc.getFile() != null) {
                                    externallyModifiedFiles.add(doc.getFile());
                                }
                            }
                        }
                    }

                    if (actuallyAltered) {
                        openFilesLiveData.setValue(latestDocs);
                        if (!missingPaths.isEmpty()) {
                            int newActiveIndex = -1;
                            if (activeFileId != null) {
                                for (int k = 0; k < latestDocs.size(); k++) {
                                    if (activeFileId.equals(latestDocs.get(k).getId())) {
                                        newActiveIndex = k;
                                        break;
                                    }
                                }
                            }
                            if (newActiveIndex == -1 && !latestDocs.isEmpty()) {
                                newActiveIndex = Math.min(activeIndex, latestDocs.size() - 1);
                            }
                            activeTabIndexLiveData.setValue(newActiveIndex);
                        }
                        updateCurrentStateObject();
                        persistStateAsync();
                        if (!externallyModifiedFiles.isEmpty()) {
                            externallyChangedFilesLiveData.setValue(externallyModifiedFiles);
                        }
                    }
                });
            }
        });
    }

    /**
     * Creates a new file on disk and refreshes the tree.
     */
    private String getMainFileFromMeta() {
        return ProjectMetaHelper.getMainFileFromMeta(projectRoot);
    }

    private void updateMainFileInMeta(String newMainFile) {
        ProjectMetaHelper.updateMainFileInMeta(projectRoot, newMainFile);
    }

    public void createFile(File parentDir, String name, String content) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                if (parentDir == null) return;
                VirtualFile createdVf = DefaultVirtualFileSystem.getInstance()
                        .createFile(VirtualFile.fromFile(parentDir), name, content);
                File newFile = createdVf != null ? createdVf.toJavaFile() : null;
                if (newFile == null) return;

                String relPath = getRelativePath(newFile);
                if (relPath.endsWith(".html")) {
                    String currentMain = getMainFileFromMeta();
                    if (currentMain.isEmpty()) {
                        updateMainFileInMeta(relPath);
                    }
                }

                String langId = FileType.fromFileName(name).getLspLanguageId();
                WorkspaceIndexService.getInstance().updateDocument(
                        new TextSnapshot(newFile.getAbsolutePath(), 1, langId, content)
                );
                ProjectSymbolIndex.getInstance().updateFileSilently(newFile);
                if (projectRoot != null) {
                    ProjectIndex.getInstance().indexFilesDelta(
                            projectRoot,
                            Collections.singletonList(newFile),
                            Collections.emptyList()
                    );
                }

                refreshFileTree();
                touchCurrentProject();
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * Creates a new directory on disk and refreshes the tree.
     */
    public void createDirectory(File parentDir, String name) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                if (parentDir == null) return;
                VirtualFile created = DefaultVirtualFileSystem.getInstance()
                        .mkdir(VirtualFile.fromFile(parentDir), name);
                if (created != null) {
                    refreshFileTree();
                    touchCurrentProject();
                }
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * Deletes a file or directory recursively and refreshes the tree.
     */
    public void deleteNode(File file) {
        if (file == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            String deletedPath = file.getAbsolutePath();
            String relPath = getRelativePath(file);
            boolean isDir = file.isDirectory();

            DefaultVirtualFileSystem.getInstance().deleteFile(VirtualFile.fromFile(file));

            if (isDir) {
                com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().onDirectoryDeleted(file);
            } else {
                com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().onFileDeleted(file);
            }

            ExecutorProvider.getInstance().runOnMain(() -> {
                List<EditorFile> openFiles = getOpenFilesList();
                for (int i = openFiles.size() - 1; i >= 0; i--) {
                    String openFilePath = openFiles.get(i).getFile().getAbsolutePath();
                    if (openFilePath.equals(deletedPath) || openFilePath.startsWith(deletedPath + File.separator)) {
                        closeFile(i);
                    }
                }
            });

            String mainFile = getMainFileFromMeta();
            if (mainFile.equals(relPath) || mainFile.startsWith(relPath + "/")) {
                updateMainFileInMeta("");
            }

            refreshFileTree();
            touchCurrentProject();
        });
    }

    /**
     * Renames an existing file or directory and refreshes the tree.
     */
    public void renameNode(File file, String newName) {
        if (file == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                boolean isDir = file.isDirectory();
                VirtualFile renamedVf = DefaultVirtualFileSystem.getInstance()
                        .rename(VirtualFile.fromFile(file), newName);
                File renamedFile = renamedVf != null ? renamedVf.toJavaFile() : null;
                if (renamedFile == null) {
                    return;
                }

                if (isDir) {
                    com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().onDirectoryDeleted(file);
                } else {
                    com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().onFileDeleted(file);
                }

                List<EditorFile> currentDocs = getOpenFilesList();

                FileReferenceUpdater.RefactorResult result = FileReferenceUpdater.updateReferences(
                        projectRoot, file, renamedFile, currentDocs
                );

                if (projectRoot != null) {
                    ProjectIndex.getInstance().indexFilesDelta(
                            projectRoot,
                            Collections.singletonList(renamedFile),
                            Collections.singletonList(file)
                    );
                }

                openFilesLiveData.postValue(new java.util.ArrayList<>(currentDocs));
                refreshFileTree();
                touchCurrentProject();

                if (result.referencesUpdatedCount > 0) {
                    refactoredFilesLiveData.postValue(result.modifiedFiles);
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        Toast.makeText(appContext, appContext.getString(
                                R.string.vcode_references_updated, result.referencesUpdatedCount),
                                Toast.LENGTH_SHORT).show();
                    });
                }
            } catch (Exception e) {
                android.util.Log.e("EditorViewModel", "renameNode failed for " + file + " -> " + newName, e);
            }
        });
    }

    /**
     * Handles updating open tabs and refactoring cross-file references when a file or directory
     * is moved (e.g. via Cut & Paste).
     */
    public void handleNodeMoved(File source, File destination) {
        if (source == null || destination == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                if (destination.isDirectory()) {
                    com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().onDirectoryDeleted(source);
                } else {
                    com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService.getInstance().removeFileFromIndex(source);
                }
                List<EditorFile> currentDocs = getOpenFilesList();
                FileReferenceUpdater.RefactorResult result = FileReferenceUpdater.updateReferences(
                        projectRoot, source, destination, currentDocs
                );

                DefaultVirtualFileSystem.getInstance().invalidateDirectory(source.getParentFile());
                DefaultVirtualFileSystem.getInstance().invalidateDirectory(destination.getParentFile());
                if (destination.isDirectory()) {
                    DefaultVirtualFileSystem.getInstance().invalidateDirectory(destination);
                }

                if (projectRoot != null) {
                    ProjectIndex.getInstance().indexFilesDelta(
                            projectRoot,
                            Collections.singletonList(destination),
                            Collections.singletonList(source)
                    );
                }

                openFilesLiveData.postValue(new java.util.ArrayList<>(currentDocs));
                refreshFileTree();
                touchCurrentProject();

                if (result.referencesUpdatedCount > 0) {
                    refactoredFilesLiveData.postValue(result.modifiedFiles);
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        Toast.makeText(appContext, appContext.getString(
                                R.string.vcode_references_updated, result.referencesUpdatedCount),
                                Toast.LENGTH_SHORT).show();
                    });
                }
            } catch (Exception e) {
                android.util.Log.e("EditorViewModel", "handleNodeMoved failed for " + source + " -> " + destination, e);
            }
        });
    }

    /**
     * Opens an externally-sourced file. The sourceUriString (content:// URI as a string)
     * is attached to the EditorFile so saves are written back to the original source.
     */
    public void openFile(File file, String sourceUriString) {
        List<EditorFile> currentDocs = getOpenFilesList();
        for (int i = 0; i < currentDocs.size(); i++) {
            EditorFile ef = currentDocs.get(i);
            if (FileUtils.isSameFile(ef.getFile(), file)) {
                activeTabIndexLiveData.setValue(i);
                if (!ef.isDirty() && !ef.isVirtual() && !ef.isBinaryAsset() && file.exists()) {
                    long diskMod = file.lastModified();
                    long diskSize = file.length();
                    if (ef.getLastDiskModified() == -1 || diskMod != ef.getLastDiskModified() || diskSize != ef.getLastDiskSize()) {
                        validateOpenFilesWithDisk();
                    }
                }
                return;
            }
        }

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                FileType fileType = FileType.fromExtension(FileUtils.getExtension(file.getName()));
                String content = "";

                if (fileType == null || fileType.isTextBased()) {
                    if (file.exists()) {
                        content = FileUtils.readFile(file);
                    }
                }

                EditorFile newFile = new EditorFile(UUID.randomUUID().toString(), file, content, fileType);
                newFile.markSaved();
                newFile.setContentLoaded(true);
                if (file != null && file.exists()) {
                    newFile.setLastDiskModified(file.lastModified());
                    newFile.setLastDiskSize(file.length());
                }
                if (sourceUriString != null) {
                    newFile.setSourceUriString(sourceUriString);
                }

                // Restore previous scroll and cursor if available in the state object
                if (currentState != null) {
                    String relativePath = getRelativePath(file);
                    newFile.setScrollY(currentState.getScrollFor(relativePath));
                    newFile.setCursorPosition(currentState.getCursorFor(relativePath));
                }

                ExecutorProvider.getInstance().runOnMain(() -> {
                    List<EditorFile> latestDocs = getOpenFilesList();
                    for (int i = 0; i < latestDocs.size(); i++) {
                        if (FileUtils.isSameFile(latestDocs.get(i).getFile(), file)) {
                            activeTabIndexLiveData.setValue(i);
                            com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                                    new com.cocode.vcode.ide.core.events.DocumentEvent.DocumentOpenEvent(file, sourceUriString));
                            return;
                        }
                    }
                    List<EditorFile> updated = new ArrayList<>(latestDocs);
                    updated.add(newFile);
                    openFilesLiveData.setValue(updated);
                    activeTabIndexLiveData.setValue(updated.size() - 1);
                    persistStateAsync();
                    com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                            new com.cocode.vcode.ide.core.events.DocumentEvent.DocumentOpenEvent(file, sourceUriString));
                });
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * Asynchronously warms the disk/page cache for a file on the IO thread
     * so that subsequent open operations are instantaneous.
     */
    public void preloadFile(File file) {
        if (file == null || !file.exists() || file.isDirectory()) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                FileUtils.readFile(file);
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * Opens a file in the editor, or switches to its tab if it is already open.
     *
     * @param file The file to open.
     */
    public void openFile(File file) {
        List<EditorFile> currentDocs = getOpenFilesList();
        // Check if the file is already loaded in a tab
        for (int i = 0; i < currentDocs.size(); i++) {
            EditorFile ef = currentDocs.get(i);
            if (FileUtils.isSameFile(ef.getFile(), file)) {
                activeTabIndexLiveData.setValue(i);
                if (!ef.isDirty() && !ef.isVirtual() && !ef.isBinaryAsset() && file.exists()) {
                    long diskMod = file.lastModified();
                    long diskSize = file.length();
                    if (ef.getLastDiskModified() == -1 || diskMod != ef.getLastDiskModified() || diskSize != ef.getLastDiskSize()) {
                        validateOpenFilesWithDisk();
                    }
                }
                return;
            }
        }

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                FileType fileType = FileType.fromExtension(FileUtils.getExtension(file.getName()));
                String content = "";

                if (fileType == null || fileType.isTextBased()) {
                    if (file.exists()) {
                        content = FileUtils.readFile(file);
                    } else {
                        content = ""; // Empty content for new/virtual files
                    }
                }

                EditorFile newFile = new EditorFile(UUID.randomUUID().toString(), file, content, fileType);
                newFile.markSaved();
                newFile.setContentLoaded(true);
                if (file != null && file.exists()) {
                    newFile.setLastDiskModified(file.lastModified());
                    newFile.setLastDiskSize(file.length());
                }

                // Restore previous scroll and cursor if available in the state object
                if (currentState != null) {
                    String relativePath = getRelativePath(file);
                    newFile.setScrollY(currentState.getScrollFor(relativePath));
                    newFile.setCursorPosition(currentState.getCursorFor(relativePath));
                }

                ExecutorProvider.getInstance().runOnMain(() -> {
                    // Re-check for existing tabs on the main thread to prevent race conditions
                    List<EditorFile> latestDocs = getOpenFilesList();
                    for (int i = 0; i < latestDocs.size(); i++) {
                        if (FileUtils.isSameFile(latestDocs.get(i).getFile(), file)) {
                            activeTabIndexLiveData.setValue(i);
                            com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                                    new com.cocode.vcode.ide.core.events.DocumentEvent.DocumentOpenEvent(file, null));
                            return;
                        }
                    }

                    List<EditorFile> updated = new ArrayList<>(latestDocs);
                    updated.add(newFile);
                    openFilesLiveData.setValue(updated);
                    activeTabIndexLiveData.setValue(updated.size() - 1);
                    persistStateAsync();
                    com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                            new com.cocode.vcode.ide.core.events.DocumentEvent.DocumentOpenEvent(file, null));
                });
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * Opens the integrated API Tester tool as a dedicated virtual file tab.
     */
    public void openApiTester() {
        if (projectRoot == null) return;
        String virtualName = "vcode_api_tester.api";
        File virtualFile = new File(projectRoot, virtualName);

        List<EditorFile> currentDocs = getOpenFilesList();
        for (int i = 0; i < currentDocs.size(); i++) {
            if (currentDocs.get(i).getFile().getAbsolutePath().equals(virtualFile.getAbsolutePath())) {
                activeTabIndexLiveData.setValue(i);
                return;
            }
        }

        EditorFile newFile = new EditorFile(UUID.randomUUID().toString(), virtualFile, "", FileType.API_TESTER);
        newFile.setVirtual(true);
        if (currentState != null) {
            String relativePath = newFile.getRelativePath(projectRoot);
            String content = currentState.getVirtualFile(relativePath);
            newFile.setContent(content != null ? content : "");
            newFile.setScrollY(currentState.getScrollFor(relativePath));
            newFile.setCursorPosition(currentState.getCursorFor(relativePath));
        }
        newFile.markSaved();
        newFile.setContentLoaded(true);

        List<EditorFile> updated = new ArrayList<>(currentDocs);
        updated.add(newFile);
        openFilesLiveData.setValue(updated);
        activeTabIndexLiveData.setValue(updated.size() - 1);
        persistStateAsync();
    }

    /**
     * Opens an integrated Terminal tool as a dedicated virtual file tab.
     * Supports opening multiple concurrent terminal instances with persistent history.
     */
    public void openTerminal() {
        if (projectRoot == null) return;

        List<EditorFile> currentDocs = getOpenFilesList();

        // Find existing terminal indices to allocate the lowest unused slot
        Set<Integer> usedSlots = new HashSet<>();
        for (EditorFile ef : currentDocs) {
            if (ef.getFileType() == FileType.TERMINAL && ef.getFile() != null) {
                String name = ef.getFile().getName();
                if ("vcode_terminal.term".equals(name)) {
                    usedSlots.add(1);
                } else if (name.startsWith("vcode_terminal_") && name.endsWith(".term")) {
                    try {
                        String numPart = name.substring("vcode_terminal_".length(), name.length() - ".term".length());
                        usedSlots.add(Integer.parseInt(numPart));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        int slot = 1;
        while (usedSlots.contains(slot)) {
            slot++;
        }

        String virtualName = (slot == 1) ? "vcode_terminal.term" : ("vcode_terminal_" + slot + ".term");
        File virtualFile = new File(projectRoot, virtualName);

        EditorFile newFile = new EditorFile(UUID.randomUUID().toString(), virtualFile, "", FileType.TERMINAL);
        newFile.setVirtual(true);
        if (currentState != null) {
            String relativePath = newFile.getRelativePath(projectRoot);
            String content = currentState.getVirtualFile(relativePath);
            newFile.setContent(content != null ? content : "");
            newFile.setScrollY(currentState.getScrollFor(relativePath));
            newFile.setCursorPosition(currentState.getCursorFor(relativePath));
        }
        newFile.markSaved();
        newFile.setContentLoaded(true);

        List<EditorFile> updated = new ArrayList<>(currentDocs);
        updated.add(newFile);
        openFilesLiveData.setValue(updated);
        activeTabIndexLiveData.setValue(updated.size() - 1);
        persistStateAsync();
    }

    /**
     * Closes the file tab at the specified index and manages the active tab transition.
     */
    public void closeFile(int index) {
        List<EditorFile> currentDocs = new ArrayList<>(getOpenFilesList());
        if (index < 0 || index >= currentDocs.size()) return;

        EditorFile fileToClose = currentDocs.remove(index);
        openFilesLiveData.setValue(currentDocs);
        if (fileToClose != null && fileToClose.getFile() != null) {
            com.cocode.vcode.ide.core.events.IdeEventBus.getInstance().publish(
                    new com.cocode.vcode.ide.core.events.DocumentEvent.DocumentCloseEvent(fileToClose.getFile()));
        }

        if (fileToClose != null && fileToClose.getFileType() == FileType.TERMINAL && projectRoot != null) {
            String relPath = fileToClose.getRelativePath(projectRoot);
            if (currentState != null) {
                currentState.removeVirtualFile(relPath);
            }
            ExecutorProvider.getInstance().runOnIo(() -> {
                File vDir = ProjectStateRepository.getVirtualStorageDir(projectRoot, isFromIntent);
                File vFile = new File(vDir, ProjectStateRepository.toVirtualFileName(relPath));
                if (vFile.exists()) {
                    vFile.delete();
                }
            });
        }

        int currentIndex = activeTabIndexLiveData.getValue() != null ? activeTabIndexLiveData.getValue() : -1;
        if (currentDocs.isEmpty()) {
            activeTabIndexLiveData.setValue(-1);
        } else if (index < currentIndex) {
            activeTabIndexLiveData.setValue(currentIndex - 1);
        } else if (index == currentIndex) {
            activeTabIndexLiveData.setValue(Math.min(currentIndex, currentDocs.size() - 1));
        }

        persistStateAsync();
    }

    /**
     * Closes all currently open file tabs.
     */
    public void closeAll() {
        List<EditorFile> currentDocs = getOpenFilesList();
        if (projectRoot != null) {
            for (EditorFile ef : currentDocs) {
                if (ef != null && ef.getFileType() == FileType.TERMINAL) {
                    String relPath = ef.getRelativePath(projectRoot);
                    if (currentState != null) {
                        currentState.removeVirtualFile(relPath);
                    }
                    ExecutorProvider.getInstance().runOnIo(() -> {
                        File vDir = ProjectStateRepository.getVirtualStorageDir(projectRoot, isFromIntent);
                        File vFile = new File(vDir, ProjectStateRepository.toVirtualFileName(relPath));
                        if (vFile.exists()) {
                            vFile.delete();
                        }
                    });
                }
            }
        }
        openFilesLiveData.setValue(new ArrayList<>());
        activeTabIndexLiveData.setValue(-1);
        persistStateAsync();
    }

    /**
     * Sets a specific tab as the active (visible) editor tab.
     */
    public void setActiveTab(int index) {
        List<EditorFile> docs = getOpenFilesList();
        if (index >= 0 && index < docs.size()) {
            EditorFile target = docs.get(index);
            if (!target.isContentLoaded()) {
                isEditorLoadingLiveData.setValue(true);
                ExecutorProvider.getInstance().runOnIo(() -> {
                    if (!target.isContentLoaded()) {
                        if (!target.isBinaryAsset()) {
                            try {
                                String content = FileUtils.readFile(target.getFile());
                                target.setContent(content);
                                target.markSaved();
                            } catch (Exception ignored) {
                            }
                        }
                        target.setContentLoaded(true);
                    }
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        openFilesLiveData.setValue(new ArrayList<>(docs));
                        activeTabIndexLiveData.setValue(index);
                        isEditorLoadingLiveData.setValue(false);
                        persistStateAsync();
                        recalculateActiveDiagnostics(target.getFile().getAbsolutePath());
                    });
                });
            } else {
                activeTabIndexLiveData.setValue(index);
                persistStateAsync();
                recalculateActiveDiagnostics(target.getFile().getAbsolutePath());
            }
        }
    }

    public void notifyFileDirtyStatusChanged() {
        openFilesLiveData.setValue(new ArrayList<>(getOpenFilesList()));
    }

    /**
     * Pushes the latest in-memory content of every open {@link EditorFile} into
     * {@link com.cocode.vcode.ide.core.lsp.ProjectIndex}.
     *
     * <p>Must be called on the <strong>main thread</strong> immediately before (or after)
     * a tab switch, so the index always reflects what's in the editor buffers rather than
     * what was last written to disk. This is critical when auto-save is disabled, because
     * the disk may be many edits behind the editor's current state.
     */
    public void syncAllOpenFilesToIndex() {
        Integer activeIndex = activeTabIndexLiveData.getValue();
        List<EditorFile> docs = getOpenFilesList();
        for (int i = 0; i < docs.size(); i++) {
            EditorFile ef = docs.get(i);
            // Skip the active file — it is already kept live by contentListener in LspEditorBridge
            // with the real docVersion. Overwriting it here with version=1 would corrupt versioning.
            if (activeIndex != null && i == activeIndex) continue;
            if (ef.isBinaryAsset() || ef.getFile() == null) continue;
            // Only push if content has actually been loaded into the editor buffer.
            // A file restored from session state that was never activated has content
            // loaded from disk by ProjectIndex already — skip it to avoid overwriting.
            if (!ef.isContentLoaded()) continue;
            String content = ef.getContent();
            if (content == null || content.isEmpty()) continue;
            String langId = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
            // Use version 1 so ProjectIndex.indexFile() knows this is a live editor snapshot
            // and will not overwrite it with a disk-read (version 0) document.
            TextSnapshot doc =
                    new TextSnapshot(ef.getFile().getAbsolutePath(), 1, langId, content);
            com.cocode.vcode.ide.core.lsp.ProjectIndex.getInstance().updateDocument(doc);
        }
    }

    public void triggerAutoSave() {
        AppSettings settings = settingsLiveData.getValue();

        boolean hasDirtyVirtual = false;
        for (EditorFile ef : getOpenFilesList()) {
            if (ef.isDirty() && (ef.getFileType() == FileType.API_TESTER || ef.getFileType() == FileType.TERMINAL)) {
                hasDirtyVirtual = true;
                break;
            }
        }

        if (hasDirtyVirtual || (settings != null && settings.autoSave)) {
            ExecutorProvider.getInstance().getMainHandler().removeCallbacks(autoSaveRunnable);
            long delay = hasDirtyVirtual ? 1000L : ((settings != null && settings.autoSaveDelay > 0) ? settings.autoSaveDelay * 1000L : 2000L);
            ExecutorProvider.getInstance().getMainHandler().postDelayed(autoSaveRunnable, delay);
        }
    }

    public void saveFile(int index) {
        saveFile(index, null);
    }

    /**
     * Saves the content of the file at the specified index to disk.
     */
    public void saveFile(int index, Runnable onComplete) {
        List<EditorFile> docs = getOpenFilesList();
        if (index < 0 || index >= docs.size()) return;

        EditorFile ef = docs.get(index);

        // Skip saving if the file isn't modified or is a binary asset
        if (!ef.isDirty() || ef.isBinaryAsset()) {
            fileSaveResult.setValue(Result.success(true));
            if (onComplete != null) onComplete.run();
            return;
        }

        if (ef.isVirtual()) {
            ef.markSaved();
            openFilesLiveData.setValue(new ArrayList<>(docs));
            ProjectState state = projectStateLiveData.getValue();
            if (state != null) {
                state.setVirtualFile(ef.getRelativePath(projectRoot), ef.getContent());
                persistStateAsync();
            }
            if (onComplete != null) onComplete.run();
            return;
        }

        final String contentToSave = ef.getContent();
        androidx.lifecycle.LiveData<com.cocode.vcode.ide.data.model.Result<Boolean>> liveData = fileRepo.writeFile(ef.getFile(), contentToSave);
        liveData.observeForever(new androidx.lifecycle.Observer<>() {
            @Override
            public void onChanged(com.cocode.vcode.ide.data.model.Result<Boolean> result) {
                liveData.removeObserver(this);
                if (result != null && result.isSuccess()) {
                    // Preserve dirty state if newer edits landed while disk I/O was in flight
                    if (contentToSave.equals(ef.getContent())) {
                        ef.markSaved();
                        if (ef.getFile() != null) {
                            ef.setLastDiskModified(ef.getFile().lastModified());
                            ef.setLastDiskSize(ef.getFile().length());
                        }
                    }
                    openFilesLiveData.setValue(new ArrayList<>(docs));
                    touchCurrentProject();

                    // Write back to the original content:// source if applicable
                    if (ef.getSourceUriString() != null) {
                        ExecutorProvider.getInstance().runOnIo(() -> writeBackToSourceUri(ef));
                    }

                    // Update Git status as the file change is now committed to the filesystem
                    refreshGitStatuses();

                    // Update symbol index silently so catalog timestamp remains in sync with disk
                    ProjectSymbolIndex.getInstance().updateFileSilently(ef.getFile());

                    if (ef.getFile() != null) {
                        String lang = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
                        LanguageServiceFacade.getInstance().didSave(ef.getFile().getAbsolutePath(), lang);
                    }

                    if (onComplete != null) onComplete.run();
                }
                fileSaveResult.setValue(result);
            }
        });
    }

    public void saveActiveFile() {
        saveFile(getActiveTabIndexValue());
    }

    /**
     * Checks if there are any open files with unsaved changes.
     */
    public boolean hasUnsavedFiles() {
        List<EditorFile> docs = getOpenFilesList();
        for (EditorFile ef : docs) {
            if (ef.isDirty() && !ef.isBinaryAsset()) {
                return true;
            }
        }
        return false;
    }

    public void saveAll() {
        saveAll(null);
    }

    /**
     * Bulk saves all open files that have unsaved changes.
     */
    public void saveAll(Runnable onComplete) {
        List<EditorFile> docs = getOpenFilesList();
        final Map<EditorFile, String> snapshotByFile = new LinkedHashMap<>();
        for (EditorFile ef : docs) {
            if (ef.isDirty() && !ef.isBinaryAsset()) {
                snapshotByFile.put(ef, ef.getContent());
            }
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            boolean allSuccess = true;
            boolean anySaved = false;
            boolean anyVirtualSaved = false;
            final Map<EditorFile, String> savedOnDisk = new LinkedHashMap<>();
            final Map<EditorFile, String> savedVirtual = new LinkedHashMap<>();

            for (Map.Entry<EditorFile, String> entry : snapshotByFile.entrySet()) {
                EditorFile ef = entry.getKey();
                String contentToSave = entry.getValue();
                if (ef.isVirtual()) {
                    savedVirtual.put(ef, contentToSave);
                    anySaved = true;
                    anyVirtualSaved = true;
                } else {
                    try {
                        fileRepo.writeFileSync(ef.getFile(), contentToSave);
                        savedOnDisk.put(ef, contentToSave);
                        if (ef.getFile() != null) {
                            String lang = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
                            LanguageServiceFacade.getInstance().didSave(ef.getFile().getAbsolutePath(), lang);
                        }
                        anySaved = true;
                        // Write back to the original content:// source if applicable
                        writeBackToSourceUri(ef);
                    } catch (Exception e) {
                        allSuccess = false;
                    }
                }
            }

            boolean finalAllSuccess = allSuccess;
            boolean finalAnySaved = anySaved;
            boolean finalAnyVirtualSaved = anyVirtualSaved;

            ExecutorProvider.getInstance().runOnMain(() -> {
                for (Map.Entry<EditorFile, String> entry : savedVirtual.entrySet()) {
                    EditorFile ef = entry.getKey();
                    String savedContent = entry.getValue();
                    if (savedContent.equals(ef.getContent())) {
                        ef.markSaved();
                    }
                    if (currentState != null) {
                        currentState.setVirtualFile(ef.getRelativePath(projectRoot), savedContent);
                    }
                }
                for (Map.Entry<EditorFile, String> entry : savedOnDisk.entrySet()) {
                    EditorFile ef = entry.getKey();
                    String savedContent = entry.getValue();
                    // Only clear dirty flag when no newer Main-thread edit superseded this save
                    if (savedContent.equals(ef.getContent())) {
                        ef.markSaved();
                        if (ef.getFile() != null) {
                            ef.setLastDiskModified(ef.getFile().lastModified());
                            ef.setLastDiskSize(ef.getFile().length());
                        }
                    }
                }
                if (finalAnyVirtualSaved) {
                    persistStateAsync();
                }
                if (finalAnySaved) {
                    openFilesLiveData.setValue(new ArrayList<>(docs));
                    touchCurrentProject();
                    refreshGitStatuses();
                }
                if (finalAllSuccess) {
                    fileSaveResult.setValue(Result.success(true));
                } else {
                    fileSaveResult.setValue(Result.error("Failed to save some files"));
                }
                if (onComplete != null) onComplete.run();
            });
        });
    }

    /**
     * Updates the UI-only state (cursor, scroll) for the active file.
     */
    public void updateActiveFileState(int cursor, int scrollY) {
        int index = getActiveTabIndexValue();
        if (index < 0) return;
        List<EditorFile> docs = getOpenFilesList();
        if (index >= docs.size()) return;

        EditorFile file = docs.get(index);
        if (cursor >= 0) file.setCursorPosition(cursor);
        if (scrollY >= 0) file.setScrollY(scrollY);
    }

    /**
     * Triggers an asynchronous save of the project's metadata (tabs, positions).
     */
    public void persistStateAsync() {
        if (currentState == null || projectRoot == null) return;
        updateCurrentStateObject();
        stateRepo.saveState(projectRoot, currentState, isFromIntent);
    }

    /**
     * Performs a final synchronous state sync and auto-save before the activity is destroyed.
     */
    public void onStopSync() {
        if (currentState == null || projectRoot == null || projectId == null) return;

        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(autoSaveRunnable);

        AppSettings appSettings = getSettingsLiveData().getValue();
        if (appSettings != null && appSettings.autoSave) {
            saveAllSync();
        } else {
            saveDirtyVirtualFilesSync();
        }

        updateCurrentStateObject();
        stateRepo.saveStateSync(projectRoot, currentState, isFromIntent);
        settingsRepo.flushPendingSaves();
    }

    private void saveDirtyVirtualFilesSync() {
        List<EditorFile> docs = getOpenFilesList();
        boolean anySaved = false;
        for (EditorFile ef : docs) {
            if (ef.isDirty() && ef.isVirtual()) {
                ef.markSaved();
                if (currentState != null) {
                    currentState.setVirtualFile(ef.getRelativePath(projectRoot), ef.getContent());
                }
                anySaved = true;
            }
        }
        if (anySaved) {
            touchCurrentProject();
        }
    }

    /**
     * Synchronous version of saveAll for lifecycle-critical cleanup.
     */
    private void saveAllSync() {
        List<EditorFile> docs = getOpenFilesList();
        boolean anySaved = false;

        for (EditorFile ef : docs) {
            if (ef.isDirty() && !ef.isBinaryAsset()) {
                if (ef.isVirtual()) {
                    ef.markSaved();
                    if (currentState != null) {
                        currentState.setVirtualFile(ef.getRelativePath(projectRoot), ef.getContent());
                    }
                    anySaved = true;
                } else {
                    try {
                        fileRepo.writeFileSync(ef.getFile(), ef.getContent());
                        ef.markSaved();
                        if (ef.getFile() != null) {
                            String lang = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
                            LanguageServiceFacade.getInstance().didSave(ef.getFile().getAbsolutePath(), lang);
                        }
                        anySaved = true;
                        // Write back to the original content:// source if applicable
                        writeBackToSourceUri(ef);
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        if (anySaved) {
            touchCurrentProject();
        }
    }

    private void writeBackToSourceUri(EditorFile ef) {
        if (ef == null || ef.getSourceUriString() == null || appContext == null) {
            return;
        }
        try {
            VirtualFile sourceVf = VirtualFile.fromUriString(
                    ef.getSourceUriString(),
                    ef.getFileName(),
                    false,
                    0L,
                    System.currentTimeMillis()
            );
            FileUtils.atomicWrite(appContext, sourceVf, ef.getContent());
        } catch (Exception e) {
            android.util.Log.w("VCode", "SAF write-back skipped or failed: " + ef.getSourceUriString(), e);
        }
    }

    private void touchCurrentProject() {
        if (!isFromIntent && projectId != null) {
            projectRepo.touchProjectById(projectId);
        }
    }

    /**
     * Updates the internal ProjectState model with current UI data (open paths, cursor positions).
     */
    private void updateCurrentStateObject() {
        if (currentState == null) return;
        List<EditorFile> docs = getOpenFilesList();
        int activeIdx = getActiveTabIndexValue();

        currentState.setActiveTabIndex(activeIdx);

        List<String> paths = new ArrayList<>();
        for (EditorFile doc : docs) {
            String rel = getRelativePath(doc.getFile());
            paths.add(rel);
            currentState.setScrollFor(rel, doc.getScrollY());
            currentState.setCursorFor(rel, doc.getCursorPosition());
        }
        currentState.setOpenFilePaths(paths);
    }

    private List<EditorFile> getOpenFilesList() {
        List<EditorFile> list = openFilesLiveData.getValue();
        return list != null ? list : new ArrayList<>();
    }

    private int getActiveTabIndexValue() {
        Integer val = activeTabIndexLiveData.getValue();
        return val != null ? val : -1;
    }

    /**
     * Computes the relative path of a file with respect to the project root.
     */
    public String getRelativePath(File file) {
        if (projectRoot == null) return file != null ? file.getName() : "";
        return FileUtils.getRelativePath(projectRoot, file);
    }

    public void setPreviewState(String relativePath, boolean isPreview) {
        if (currentState != null) {
            currentState.setPreviewStateFor(relativePath, isPreview);
            persistStateAsync();
        }
    }

    public boolean getPreviewState(String relativePath) {
        if (currentState != null) {
            return currentState.getPreviewStateFor(relativePath);
        }
        return false;
    }

    public boolean hasExplicitPreviewState(String relativePath) {
        if (currentState != null) {
            return currentState.hasExplicitPreviewState(relativePath);
        }
        return false;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        if (projectFileWatcher != null) {
            projectFileWatcher.stopWatching();
            projectFileWatcher = null;
        }
        com.cocode.vcode.ide.core.event.WorkspaceEventManager.getInstance().removeSyncListener(workspaceSyncListener);
        settingsRepo.removeListener(settingsChangedListener);
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(diagnosticWatchdogRunnable);
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(autoSaveRunnable);
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(refreshFileTreeRunnable);
    }

    private static boolean isForceReloadTarget(@androidx.annotation.Nullable File fileOnDisk,
                                               @androidx.annotation.Nullable Set<String> forceReloadCanonicalPaths) {
        if (fileOnDisk == null || forceReloadCanonicalPaths == null || forceReloadCanonicalPaths.isEmpty()) {
            return false;
        }
        String abs = fileOnDisk.getAbsolutePath();
        if (forceReloadCanonicalPaths.contains(abs)) {
            return true;
        }
        String normalized = com.cocode.vcode.ide.core.lsp.UriNormalizer.normalize(abs);
        if (normalized != null && forceReloadCanonicalPaths.contains(normalized)) {
            return true;
        }
        try {
            return forceReloadCanonicalPaths.contains(fileOnDisk.getCanonicalPath());
        } catch (Exception ignored) {
            return false;
        }
    }


}