package com.cocode.vcode.ide.ui.editor;

import android.content.Context;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.cocode.vcode.ide.core.console.ConsoleLogEntry;
import com.cocode.vcode.ide.core.console.LiveConsoleManager;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticCollector;
import com.cocode.vcode.ide.core.event.WorkspaceEventManager;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.data.filetree.FileTreeOptions;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.model.Result;
import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.data.repository.SettingsRepository;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.git.model.FileStatus;
import com.cocode.vcode.ide.platform.AndroidSafContentPort;
import com.cocode.vcode.ide.ui.editor.helper.EditorGitHelper;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.ProjectFileRecovery;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates workspace state, settings synchronization, and diagnostics for {@link EditorActivity},
 * delegating tab/save lifecycle to {@link TabSessionCoordinator} and file operations to {@link FileActionController}.
 */
public class EditorViewModel extends ViewModel {

    private final SettingsRepository settingsRepo;
    private final ProjectRepository projectRepo;
    private final MutableLiveData<List<EditorFile>> openFilesLiveData = new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<Integer> activeTabIndexLiveData = new MutableLiveData<>(-1);
    private final MutableLiveData<Result<Boolean>> fileSaveResult = new MutableLiveData<>();
    private final MutableLiveData<ProjectState> projectStateLiveData = new MutableLiveData<>();
    private final MutableLiveData<List<FileNode>> fileTreeLiveData = new MutableLiveData<>(new ArrayList<>());
    private final MutableLiveData<AppSettings> settingsLiveData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> isEditorLoadingLiveData = new MutableLiveData<>(false);
    private final MutableLiveData<List<File>> refactoredFilesLiveData = new MutableLiveData<>();
    private final MutableLiveData<List<File>> externallyChangedFilesLiveData = new MutableLiveData<>();
    private final MutableLiveData<Map<String, FileStatus.Type>> gitStatusesLiveData = new MutableLiveData<>(new HashMap<>());
    private final MutableLiveData<Set<String>> ignoredPathsLiveData = new MutableLiveData<>(Collections.emptySet());
    private final MutableLiveData<EditorGitHelper.GitRepoSummary> gitRepoSummaryLiveData =
            new MutableLiveData<>(EditorGitHelper.GitRepoSummary.NONE);
    private final MutableLiveData<List<Problem>> problemsLiveData = new MutableLiveData<>(new ArrayList<>());
    private final Map<String, List<Problem>> fileProblemsMap = new HashMap<>();
    private final MutableLiveData<int[]> activeFileDiagnostics = new MutableLiveData<>();
    private final MutableLiveData<ExternalSaveFallbackEvent> externalSaveFallbackEvent = new MutableLiveData<>();

    public static final class ExternalSaveFallbackEvent {
        public final EditorFile file;
        public final boolean readOnly;

        public ExternalSaveFallbackEvent(@Nullable EditorFile file, boolean readOnly) {
            this.file = file;
            this.readOnly = readOnly;
        }
    }

    private File projectRoot;
    private String projectId;
    private String projectName;
    private boolean isCachedExternalCopy = false;

    private final AtomicLong settingsSequence = new AtomicLong(0);
    private final SettingsRepository.OnSettingsChangedListener settingsChangedListener;
    private final WorkspaceEventManager.WorkspaceSyncListener workspaceSyncListener =
            (changedRoot, forceReloadPaths, alreadyDeltaIndexed) -> {
                if (changedRoot == null || (projectRoot != null && FileUtils.isSameFile(changedRoot, projectRoot))) {
                    onWorkspaceSynced(forceReloadPaths, alreadyDeltaIndexed);
                }
            };

    private final TabSessionCoordinator tabSession;
    private final FileActionController fileActions;

    private final Runnable diagnosticWatchdogRunnable = () -> {
        if (activeFileDiagnostics.getValue() == null) {
            List<EditorFile> files = openFilesLiveData.getValue();
            Integer activeIdx = activeTabIndexLiveData.getValue();
            if (files != null && activeIdx != null && activeIdx >= 0 && activeIdx < files.size()) {
                recalculateActiveDiagnostics(files.get(activeIdx).getFile().getAbsolutePath());
            } else {
                activeFileDiagnostics.postValue(new int[]{0, 0, 0});
            }
        }
    };

    public EditorViewModel(Context appContext,
                           FileRepository fileRepo,
                           ProjectStateRepository stateRepo,
                           SettingsRepository settingsRepo,
                           ProjectRepository projectRepo) {
        Context safeAppContext = appContext != null ? appContext.getApplicationContext() : null;
        if (safeAppContext != null) {
            DefaultVirtualFileSystem.getInstance().setSafContentPort(new AndroidSafContentPort(safeAppContext));
        }
        this.settingsRepo = settingsRepo;
        this.projectRepo = projectRepo;

        this.tabSession = new TabSessionCoordinator(
                safeAppContext,
                fileRepo,
                stateRepo,
                projectRepo,
                openFilesLiveData,
                activeTabIndexLiveData,
                fileSaveResult,
                projectStateLiveData,
                isEditorLoadingLiveData,
                externallyChangedFilesLiveData,
                new TabSessionCoordinator.Host() {
                    @Override @Nullable public AppSettings getCurrentSettings() { return settingsLiveData.getValue(); }
                    @Override public void refreshGitStatuses() { EditorViewModel.this.refreshGitStatuses(); }
                    @Override public void recalculateActiveDiagnostics(String path) { EditorViewModel.this.recalculateActiveDiagnostics(path); }
                    @Override public void flushSettingsSaves() { settingsRepo.flushPendingSaves(); }
                    @Override public void onExternalSaveFallbackNeeded(@Nullable EditorFile file, boolean readOnly) {
                        externalSaveFallbackEvent.postValue(new ExternalSaveFallbackEvent(file, readOnly));
                    }
                });
        this.fileActions = new FileActionController(
                safeAppContext, fileTreeLiveData, refactoredFilesLiveData, tabSession);

        this.settingsChangedListener = updated -> {
            settingsSequence.incrementAndGet();
            // Re-layer open project overrides on top of global settings so slider drags
            // never overwrite project-local tabSize or wordWrap.
            AppSettings effective = (projectRoot != null)
                    ? this.settingsRepo.loadMergedSettings(projectRoot) : updated;
            if (Looper.myLooper() == Looper.getMainLooper()) {
                settingsLiveData.setValue(effective);
            } else {
                settingsLiveData.postValue(effective);
            }
        };
        this.settingsRepo.addListener(settingsChangedListener);
        AppSettings cachedSettings = this.settingsRepo.getCachedSettings();
        if (cachedSettings != null) {
            settingsLiveData.setValue(cachedSettings);
        } else {
            reloadSettings();
        }
        WorkspaceEventManager.getInstance().addSyncListener(workspaceSyncListener);
    }

    public void setSkipDefaultFileOpen(boolean skip) { tabSession.setSkipDefaultFileOpen(skip); }
    public boolean isFromIntent() { return tabSession.isFromIntent(); }
    public boolean isExternalSingleFileMode() { return tabSession.isExternalSingleFileMode(); }
    public boolean isCachedExternalCopy() { return isCachedExternalCopy; }
    public LiveData<ExternalSaveFallbackEvent> getExternalSaveFallbackEvent() { return externalSaveFallbackEvent; }
    public void clearExternalSaveFallbackEvent() { externalSaveFallbackEvent.setValue(null); }
    public ProjectRepository getProjectRepository() { return projectRepo; }

    public LiveData<List<FileNode>> getFileTree() { return fileTreeLiveData; }
    public LiveData<Boolean> getFileTreeLoading() { return fileActions.getFileTreeLoadingLiveData(); }
    public void setFileTreeOptions(FileTreeOptions options) { if (options != null) fileActions.setFileTreeOptions(options); }
    public FileTreeOptions getFileTreeOptions() { return fileActions.getFileTreeOptions(); }
    public void setInitialExpandedPaths(@Nullable Set<String> paths) { fileActions.setInitialExpandedPaths(paths); }
    public File getProjectRoot() { return projectRoot; }
    public LiveData<List<EditorFile>> getOpenFiles() { return openFilesLiveData; }
    public LiveData<List<File>> getRefactoredFiles() { return refactoredFilesLiveData; }
    public LiveData<List<File>> getExternallyChangedFiles() { return externallyChangedFilesLiveData; }
    public LiveData<Integer> getActiveTabIndex() { return activeTabIndexLiveData; }
    public LiveData<Result<Boolean>> getFileSaveResult() { return fileSaveResult; }
    public LiveData<ProjectState> getProjectState() { return projectStateLiveData; }
    public String getProjectName() { return projectName; }
    public LiveData<List<Problem>> getProblems() { return problemsLiveData; }
    public LiveData<List<ConsoleLogEntry>> getLiveConsoleLogs() { return LiveConsoleManager.getInstance().getLogs(); }
    public void clearLiveConsoleLogs() { LiveConsoleManager.getInstance().clearLogs(); }
    public LiveData<int[]> getActiveFileDiagnostics() { return activeFileDiagnostics; }
    public LiveData<AppSettings> getSettingsLiveData() { return settingsLiveData; }
    public LiveData<Map<String, FileStatus.Type>> getGitStatuses() { return gitStatusesLiveData; }
    public LiveData<Set<String>> getIgnoredPaths() { return ignoredPathsLiveData; }
    public LiveData<EditorGitHelper.GitRepoSummary> getGitRepoSummary() { return gitRepoSummaryLiveData; }
    public LiveData<Boolean> getIsEditorLoading() { return isEditorLoadingLiveData; }

    public void setEditorLoading(boolean loading) {
        if (Boolean.TRUE.equals(isEditorLoadingLiveData.getValue()) == loading) return;
        isEditorLoadingLiveData.setValue(loading);
    }

    public void reloadSettings() {
        final long seq = settingsSequence.incrementAndGet();
        ExecutorProvider.getInstance().runOnIo(() -> {
            AppSettings freshSettings = projectRoot != null
                    ? settingsRepo.loadMergedSettings(projectRoot) : settingsRepo.loadSettings();
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (settingsSequence.get() == seq) {
                    settingsLiveData.setValue(freshSettings);
                }
            });
        });
    }

    public void loadProject(File root) {
        if (root == null) return;
        initProject(root, root.getName(), root.getName());
        WorkspaceIndex.getInstance().indexProjectIncremental(root);
    }

    public void initProject(File root, String pId, String pName) {
        initProject(root, pId, pName, false);
    }

    public void initProject(File root, String pId, String pName, boolean fromIntent) {
        initProject(root, pId, pName, fromIntent, false, false, EditorFile.ExternalWriteMode.DIRECT_FILE);
    }

    public void initProject(File root,
                            String pId,
                            String pName,
                            boolean fromIntent,
                            boolean externalSingleFileMode,
                            boolean isCachedCopy,
                            @Nullable EditorFile.ExternalWriteMode writeMode) {
        if (this.projectRoot != null) return;
        this.projectRoot = root;
        this.projectId = pId;
        this.projectName = pName;
        this.isCachedExternalCopy = isCachedCopy;
        tabSession.initProject(root, pId, fromIntent, externalSingleFileMode, writeMode);
        if (!externalSingleFileMode) {
            fileActions.initProject(root, this);
        }
    }

    /**
     * Opts out of External Single-File Mode for the current session and enables full folder browsing
     * and indexing on {@code projectRoot} (without creating any {@code .vcode/} folder inside it).
     */
    public void exitExternalSingleFileMode() {
        if (!tabSession.isExternalSingleFileMode() || projectRoot == null) return;
        tabSession.setExternalSingleFileMode(false);
        this.isCachedExternalCopy = false;
        fileActions.initProject(projectRoot, this);
        fileActions.startStage2FileTreeAndWatcher(this, () -> {
            if (projectRoot != null) {
                WorkspaceIndex.getInstance().buildIndex(projectRoot);
            }
            refreshGitStatuses();
        });
    }

    public void setProjectName(@Nullable String projectName) {
        if (projectName != null && !projectName.isEmpty()) {
            this.projectName = projectName;
        }
    }

    public void startStage2BackgroundLoad() {
        if (projectRoot == null) return;
        tabSession.triggerDeferredTabLoads();
        if (tabSession.isExternalSingleFileMode()) {
            // Keep single-file opens instant and isolated: index only the open file in memory.
            tabSession.syncAllOpenFilesToIndex();
            return;
        }
        if (!tabSession.isFromIntent()) {
            ExecutorProvider.getInstance().runOnIo(() ->
                    ProjectFileRecovery.ensureProjectFilesExist(projectRoot));
        }
        fileActions.startStage2FileTreeAndWatcher(this, () -> {
            if (projectRoot != null) {
                WorkspaceIndex.getInstance().buildIndex(projectRoot);
            }
            refreshGitStatuses();
        });
    }

    public static String normalizePathKey(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) return "";
        String normalized = DiagnosticCollector.normalizeUriKey(rawPath);
        String candidate = (normalized != null && !normalized.isEmpty()) ? normalized : rawPath;
        String resolved;
        try {
            resolved = new File(candidate).getCanonicalPath();
        } catch (Throwable ignored) {
            resolved = new File(candidate).getAbsolutePath();
        }
        String unix = resolved.replace('\\', '/');
        if (unix.length() >= 2 && Character.isLetter(unix.charAt(0)) && unix.charAt(1) == ':') {
            unix = unix.substring(2);
        }
        if (unix.equals("/sdcard")) {
            return "/storage/emulated/0";
        }
        if (unix.startsWith("/sdcard/")) {
            return "/storage/emulated/0/" + unix.substring("/sdcard/".length());
        }
        return unix;
    }

    public static String normalizeFileKey(@Nullable File file) {
        if (file == null) return "";
        try {
            return normalizePathKey(file.getCanonicalPath());
        } catch (Throwable ignored) {
            return normalizePathKey(file.getAbsolutePath());
        }
    }

    public List<Problem> getProblemsForFile(@Nullable File file) {
        if (file == null) return Collections.emptyList();
        List<Problem> list = fileProblemsMap.get(normalizeFileKey(file));
        return list != null ? new ArrayList<>(list) : Collections.emptyList();
    }

    public void reportProblems(File file, List<Problem> problems) {
        if (file == null) return;
        String path = normalizeFileKey(file);
        if (problems == null || problems.isEmpty()) {
            fileProblemsMap.remove(path);
        } else {
            List<Problem> normalizedList = new ArrayList<>(problems.size());
            for (Problem p : problems) {
                if (p == null) continue;
                if (p.getFile() == null) {
                    Problem copy = new Problem(
                            file,
                            p.getLine(),
                            p.getColumn(),
                            p.getLength(),
                            p.getMessage(),
                            p.getSeverity(),
                            p.getCode(),
                            p.getSource(),
                            p.getData(),
                            p.isUnnecessary(),
                            p.isDeprecated()
                    );
                    if (p.getCustomQuickFixes() != null) {
                        copy.setCustomQuickFixes(p.getCustomQuickFixes());
                    }
                    normalizedList.add(copy);
                } else {
                    normalizedList.add(p);
                }
            }
            if (normalizedList.isEmpty()) fileProblemsMap.remove(path);
            else fileProblemsMap.put(path, normalizedList);
        }

        List<Problem> allProblems = new ArrayList<>();
        for (List<Problem> list : fileProblemsMap.values()) allProblems.addAll(list);
        problemsLiveData.postValue(allProblems);

        List<EditorFile> files = openFilesLiveData.getValue();
        Integer activeIdx = activeTabIndexLiveData.getValue();
        if (files != null && activeIdx != null && activeIdx >= 0 && activeIdx < files.size()) {
            if (normalizeFileKey(files.get(activeIdx).getFile()).equals(path)) {
                recalculateActiveDiagnostics(path);
            }
        }
    }

    public void removeProblem(Problem problem) {
        if (problem == null) return;
        String path = problem.getFile() != null ? normalizeFileKey(problem.getFile()) : null;
        if (path != null && !path.isEmpty()) {
            if (removeProblemFromPath(path, problem)) publishUpdatedProblems(path);
        } else {
            for (String key : new ArrayList<>(fileProblemsMap.keySet())) {
                if (removeProblemFromPath(key, problem)) {
                    publishUpdatedProblems(key);
                    break;
                }
            }
        }
    }

    private boolean removeProblemFromPath(String path, Problem problem) {
        List<Problem> list = fileProblemsMap.get(path);
        if (list == null) return false;
        List<Problem> mutableList = new ArrayList<>(list);
        boolean removed = mutableList.remove(problem);
        if (!removed) {
            for (int i = 0; i < mutableList.size(); i++) {
                Problem p = mutableList.get(i);
                if (p.getLine() == problem.getLine()
                        && ((problem.getCode() != null && problem.getCode().equals(p.getCode()))
                        || (problem.getMessage() != null && problem.getMessage().equals(p.getMessage())))) {
                    mutableList.remove(i);
                    removed = true;
                    break;
                }
            }
        }
        if (removed) {
            if (mutableList.isEmpty()) fileProblemsMap.remove(path);
            else fileProblemsMap.put(path, mutableList);
        }
        return removed;
    }

    private void publishUpdatedProblems(String path) {
        List<Problem> allProblems = new ArrayList<>();
        for (List<Problem> l : fileProblemsMap.values()) allProblems.addAll(l);
        if (Looper.myLooper() == Looper.getMainLooper()) problemsLiveData.setValue(allProblems);
        else problemsLiveData.postValue(allProblems);
        recalculateActiveDiagnostics(path);
    }

    private void recalculateActiveDiagnostics(String path) {
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(diagnosticWatchdogRunnable);
        String key = normalizePathKey(path);
        List<Problem> problems = fileProblemsMap.get(key);
        int[] counts = new int[]{0, 0, 0};
        if (problems != null) {
            for (Problem p : problems) {
                if (p.getSeverity() == Problem.Severity.ERROR) counts[0]++;
                else if (p.getSeverity() == Problem.Severity.WARNING) counts[1]++;
                else counts[2]++;
            }
        }
        activeFileDiagnostics.postValue(counts);
    }

    public void setDiagnosticLoading(File file) {
        if (projectRoot == null || file == null) return;
        List<EditorFile> openFiles = openFilesLiveData.getValue();
        Integer activeIdx = activeTabIndexLiveData.getValue();
        if (openFiles != null && activeIdx != null && activeIdx >= 0 && activeIdx < openFiles.size()) {
            if (normalizeFileKey(openFiles.get(activeIdx).getFile()).equals(normalizeFileKey(file))) {
                activeFileDiagnostics.postValue(null);
                ExecutorProvider.getInstance().getMainHandler().removeCallbacks(diagnosticWatchdogRunnable);
                ExecutorProvider.getInstance().getMainHandler().postDelayed(diagnosticWatchdogRunnable, 4000L);
            }
        }
    }

    public void refreshFileTree() { fileActions.refreshFileTree(this::refreshGitStatuses); }
    public void onFileSystemChanged() { onFileSystemChanged(null); }

    public void onFileSystemChanged(@Nullable List<ProjectFileWatcher.FileChangeEvent> events) {
        fileActions.onFileSystemChanged(events, this);
    }

    public void startFileWatcher() { fileActions.startFileWatcher(); }
    public void stopFileWatcher() { fileActions.stopFileWatcher(); }
    public void refreshGitStatuses() {
        EditorGitHelper.refreshGitStatuses(projectRoot, gitStatusesLiveData, ignoredPathsLiveData, gitRepoSummaryLiveData);
    }

    public void onWorkspaceSynced(@Nullable Set<String> forceReloadCanonicalPaths, boolean alreadyDeltaIndexed) {
        refreshFileTree();
        validateOpenFilesWithDisk(forceReloadCanonicalPaths);
        if (!alreadyDeltaIndexed && projectRoot != null) {
            WorkspaceIndex.getInstance().indexProjectIncremental(projectRoot);
        }
        refreshGitStatuses();
    }

    public void validateOpenFilesWithDisk() { validateOpenFilesWithDisk(null); }

    public void validateOpenFilesWithDisk(@Nullable Set<String> forceReloadCanonicalPaths) {
        tabSession.validateOpenFilesWithDisk(forceReloadCanonicalPaths);
    }

    public void createFile(File parentDir, String name, String content) {
        fileActions.createFile(parentDir, name, content, this::refreshFileTree);
    }

    public void createDirectory(File parentDir, String name) {
        fileActions.createDirectory(parentDir, name, this::refreshFileTree);
    }

    public void deleteNode(File file) {
        fileActions.deleteNode(file, openFilesLiveData, this::refreshFileTree);
    }

    public void renameNode(File file, String newName) {
        fileActions.renameNode(file, newName, openFilesLiveData, this::refreshFileTree);
    }

    public void handleNodeMoved(File source, File destination) {
        fileActions.handleNodeMoved(source, destination, openFilesLiveData, this::refreshFileTree);
    }

    public void openFile(File file, String sourceUriString) { tabSession.openFile(file, sourceUriString); }
    public void preloadFile(File file) { tabSession.preloadFile(file); }
    public void openFile(File file) { tabSession.openFile(file, null); }
    public void openApiTester() { tabSession.openVirtualToolTab("vcode_api_tester.api", com.cocode.vcode.ide.core.model.FileType.API_TESTER); }
    public void openTerminal() { tabSession.openTerminal(); }
    public void closeFile(int index) { tabSession.closeFile(index); }
    public void closeAll() { tabSession.closeAll(); }
    public void setActiveTab(int index) { tabSession.setActiveTab(index); }
    public void syncAllOpenFilesToIndex() { tabSession.syncAllOpenFilesToIndex(); }
    public void triggerAutoSave() { tabSession.triggerAutoSave(); }
    public void saveActiveFileImmediately() { tabSession.saveActiveFileImmediately(); }
    public void cancelPendingAutoSave() { tabSession.cancelPendingAutoSave(); }
    public void saveFile(int index) { tabSession.saveFile(index, null); }
    public void saveFile(int index, Runnable onComplete) { tabSession.saveFile(index, onComplete); }
    public void saveActiveFile() { Integer idx = activeTabIndexLiveData.getValue(); if (idx != null) tabSession.saveFile(idx, null); }
    public boolean hasUnsavedFiles() { return tabSession.hasUnsavedFiles(); }
    public void saveAll() { tabSession.saveAll(null); }
    public void saveAll(Runnable onComplete) { tabSession.saveAll(onComplete); }
    public void updateActiveFileState(int cursor, int scrollY) { tabSession.updateActiveFileState(cursor, scrollY); }
    public void persistStateAsync() { tabSession.persistStateAsync(); }
    public void onStopSync() { tabSession.onStopSync(); }
    public String getRelativePath(File file) { return tabSession.getRelativePath(file); }

    public void notifyFileDirtyStatusChanged() {
        List<EditorFile> list = openFilesLiveData.getValue();
        openFilesLiveData.setValue(list != null ? new ArrayList<>(list) : new ArrayList<>());
    }

    public void setPreviewState(String relativePath, boolean isPreview) {
        ProjectState state = tabSession.getCurrentState();
        if (state != null) {
            state.setPreviewStateFor(relativePath, isPreview);
            tabSession.persistStateAsync();
        }
    }

    public boolean getPreviewState(String relativePath) {
        ProjectState state = tabSession.getCurrentState();
        return state != null && state.getPreviewStateFor(relativePath);
    }

    public boolean hasExplicitPreviewState(String relativePath) {
        ProjectState state = tabSession.getCurrentState();
        return state != null && state.hasExplicitPreviewState(relativePath);
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        fileActions.dispose();
        tabSession.cancelPendingAutoSave();
        WorkspaceEventManager.getInstance().removeSyncListener(workspaceSyncListener);
        settingsRepo.removeListener(settingsChangedListener);
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(diagnosticWatchdogRunnable);
    }
}
