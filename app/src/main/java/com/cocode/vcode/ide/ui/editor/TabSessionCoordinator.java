package com.cocode.vcode.ide.ui.editor;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;

import com.cocode.vcode.ide.core.events.DocumentEvent;
import com.cocode.vcode.ide.core.events.IdeEventBus;
import com.cocode.vcode.ide.core.formatting.FormatterOptions;
import com.cocode.vcode.ide.core.formatting.FormatterResult;
import com.cocode.vcode.ide.core.keybinding.KeybindingManager;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.base.BaseFormatter;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.data.model.AppSettings;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.ProjectState;
import com.cocode.vcode.ide.data.model.Result;
import com.cocode.vcode.ide.data.repository.FileRepository;
import com.cocode.vcode.ide.data.repository.ProjectRepository;
import com.cocode.vcode.ide.data.repository.ProjectStateRepository;
import com.cocode.vcode.ide.data.settings.FormatterSettingsBridge;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Coordinates open editor tabs, lazy/async session restoration, disk validation,
 * index synchronization, and single/bulk save lifecycles for {@link EditorViewModel}.
 */
public final class TabSessionCoordinator {

    public interface Host {
        @Nullable AppSettings getCurrentSettings();
        void refreshGitStatuses();
        void recalculateActiveDiagnostics(String filePath);
        void flushSettingsSaves();
        default void onExternalSaveFallbackNeeded(@Nullable EditorFile file, boolean readOnly) {}
    }

    private final Context appContext;
    private final FileRepository fileRepo;
    private final ProjectStateRepository stateRepo;
    private final ProjectRepository projectRepo;
    private final MutableLiveData<List<EditorFile>> openFilesLiveData;
    private final MutableLiveData<Integer> activeTabIndexLiveData;
    private final MutableLiveData<Result<Boolean>> fileSaveResult;
    private final MutableLiveData<ProjectState> projectStateLiveData;
    private final MutableLiveData<Boolean> isEditorLoadingLiveData;
    private final MutableLiveData<List<File>> externallyChangedFilesLiveData;
    private final Host host;

    private File projectRoot;
    private String projectId;
    private ProjectState currentState;
    private boolean skipDefaultFileOpen = false;
    private boolean isFromIntent = false;
    private boolean externalSingleFileMode = false;
    private EditorFile.ExternalWriteMode initialExternalWriteMode = EditorFile.ExternalWriteMode.DIRECT_FILE;
    private List<EditorFile> pendingRemainingTabs;
    private boolean deferredTabLoadRequested = false;

    private final Runnable autoSaveRunnable = this::saveAll;

    public TabSessionCoordinator(Context appContext,
                                 FileRepository fileRepo,
                                 ProjectStateRepository stateRepo,
                                 ProjectRepository projectRepo,
                                 MutableLiveData<List<EditorFile>> openFilesLiveData,
                                 MutableLiveData<Integer> activeTabIndexLiveData,
                                 MutableLiveData<Result<Boolean>> fileSaveResult,
                                 MutableLiveData<ProjectState> projectStateLiveData,
                                 MutableLiveData<Boolean> isEditorLoadingLiveData,
                                 MutableLiveData<List<File>> externallyChangedFilesLiveData,
                                 Host host) {
        this.appContext = appContext;
        this.fileRepo = fileRepo;
        this.stateRepo = stateRepo;
        this.projectRepo = projectRepo;
        this.openFilesLiveData = openFilesLiveData;
        this.activeTabIndexLiveData = activeTabIndexLiveData;
        this.fileSaveResult = fileSaveResult;
        this.projectStateLiveData = projectStateLiveData;
        this.isEditorLoadingLiveData = isEditorLoadingLiveData;
        this.externallyChangedFilesLiveData = externallyChangedFilesLiveData;
        this.host = host;
    }

    public void initProject(File root, String pId, boolean fromIntent) {
        initProject(root, pId, fromIntent, false, EditorFile.ExternalWriteMode.DIRECT_FILE);
    }

    public void initProject(File root,
                            String pId,
                            boolean fromIntent,
                            boolean singleFileMode,
                            @Nullable EditorFile.ExternalWriteMode writeMode) {
        this.projectRoot = root;
        this.projectId = pId;
        this.isFromIntent = fromIntent;
        this.externalSingleFileMode = singleFileMode;
        this.initialExternalWriteMode = writeMode != null ? writeMode : EditorFile.ExternalWriteMode.DIRECT_FILE;
        this.pendingRemainingTabs = null;
        this.deferredTabLoadRequested = false;

        isEditorLoadingLiveData.setValue(true);
        if (singleFileMode) {
            currentState = new ProjectState(projectId);
            projectStateLiveData.setValue(currentState);
            isEditorLoadingLiveData.setValue(false);
            return;
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            cleanupLegacyToolFiles(projectRoot);
            ProjectState state = stateRepo.loadStateSync(projectRoot, projectId, isFromIntent);
            ExecutorProvider.getInstance().runOnMain(() -> {
                currentState = state;
                projectStateLiveData.setValue(currentState);
                restoreTabsFromState(currentState);
            });
        });
    }

    private void cleanupLegacyToolFiles(@Nullable File root) {
        if (root == null) return;
        File legacyApiFile = new File(root, "vcode_api_tester.api");
        if (legacyApiFile.exists() && legacyApiFile.isFile()) {
            legacyApiFile.delete();
        }
        File[] legacyTermFiles = root.listFiles(
                (dir, name) -> name != null && name.startsWith("vcode_terminal") && name.endsWith(".term"));
        if (legacyTermFiles != null) {
            for (File f : legacyTermFiles) {
                if (f.isFile()) f.delete();
            }
        }
    }

    public void setSkipDefaultFileOpen(boolean skip) { this.skipDefaultFileOpen = skip; }
    public boolean isFromIntent() { return isFromIntent; }
    public boolean isExternalSingleFileMode() { return externalSingleFileMode; }
    public void setExternalSingleFileMode(boolean singleFileMode) { this.externalSingleFileMode = singleFileMode; }
    @Nullable public ProjectState getCurrentState() { return currentState; }

    private void restoreTabsFromState(ProjectState state) {
        List<String> paths = state.getOpenFilePaths();
        if (paths == null || paths.isEmpty()) {
            isEditorLoadingLiveData.setValue(false);
            if (!skipDefaultFileOpen && !isFromIntent) {
                ExecutorProvider.getInstance().runOnIo(() -> {
                    try {
                        File metaFile = new File(
                                new File(new File(projectRoot, ProjectRepository.VCODE_DIR), ProjectRepository.META_DIR),
                                ProjectRepository.PROJECT_FILE);
                        if (metaFile.exists()) {
                            JSONObject metaJson = new JSONObject(FileUtils.readFile(metaFile));
                            File mainFile = new File(projectRoot, metaJson.optString("mainFile", "index.html"));
                            if (mainFile.exists()) {
                                ExecutorProvider.getInstance().runOnMain(() -> openFile(mainFile, null));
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
                FileType fileType = FileType.fromFileName(file.getName());
                boolean isVirtual = (state.getVirtualFiles() != null && state.getVirtualFiles().containsKey(relativePath))
                        || fileType == FileType.API_TESTER || fileType == FileType.TERMINAL;

                if (isVirtual || (file.exists() && file.isFile())) {
                    try {
                        EditorFile ef = new EditorFile(UUID.randomUUID().toString(), file, "", fileType);
                        ef.setScrollX(state.getScrollXFor(relativePath));
                        ef.setScrollY(state.getScrollFor(relativePath));
                        ef.setCursorPosition(state.getCursorFor(relativePath));
                        ef.setSelectionEnd(state.getSelectionEndFor(relativePath));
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
                    String content = state.getVirtualFile(active.getRelativePath(projectRoot));
                    active.setContent(content != null ? content : "");
                    active.markSaved();
                    active.setContentLoaded(true);
                } else if (!active.isBinaryAsset()) {
                    try {
                        active.setContent(FileUtils.readFile(active.getFile()));
                        active.markSaved();
                        active.setLastDiskModified(active.getFile().lastModified());
                        active.setLastDiskSize(active.getFile().length());
                        active.setContentLoaded(true);
                    } catch (Exception e) {
                        active.setContentLoaded(false);
                    }
                } else {
                    active.setContentLoaded(true);
                }
            }

            final int finalTargetTab = targetTab;
            ExecutorProvider.getInstance().runOnMain(() -> {
                openFilesLiveData.setValue(restoredFiles);
                activeTabIndexLiveData.setValue(finalTargetTab);
                isEditorLoadingLiveData.setValue(false);
                if (deferredTabLoadRequested) {
                    pendingRemainingTabs = null;
                    loadRemainingTabsAsync(restoredFiles);
                } else {
                    pendingRemainingTabs = restoredFiles;
                }
            });
        });
    }

    public void triggerDeferredTabLoads() {
        deferredTabLoadRequested = true;
        List<EditorFile> files = pendingRemainingTabs;
        pendingRemainingTabs = null;
        if (files != null && !files.isEmpty()) {
            loadRemainingTabsAsync(files);
        }
    }

    private void loadRemainingTabsAsync(List<EditorFile> files) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            boolean updated = false;
            Integer activeIdx = activeTabIndexLiveData.getValue();
            for (int i = 0; i < files.size(); i++) {
                if (activeIdx != null && i == activeIdx) continue;
                EditorFile ef = files.get(i);
                if (!ef.isContentLoaded()) {
                    if (ef.isVirtual()) {
                        String content = currentState != null
                                ? currentState.getVirtualFile(ef.getRelativePath(projectRoot)) : null;
                        ef.setContent(content != null ? content : "");
                        ef.markSaved();
                    } else if (!ef.isBinaryAsset()) {
                        try {
                            ef.setContent(FileUtils.readFile(ef.getFile()));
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

    public void saveActiveFileImmediately() {
        AppSettings settings = host.getCurrentSettings();
        if (settings != null && settings.autoSave) {
            cancelPendingAutoSave();
            saveFile(getActiveTabIndexValue(), null);
        }
    }

    public void cancelPendingAutoSave() {
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(autoSaveRunnable);
    }

    public void validateOpenFilesWithDisk(@Nullable Set<String> forceReloadCanonicalPaths) {
        if (projectRoot == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            List<EditorFile> currentDocs = getOpenFilesList();
            if (currentDocs.isEmpty()) return;

            Set<String> missingPaths = new HashSet<>();
            Map<String, String> updatedContent = new HashMap<>();
            Map<String, String> expectedDocContent = new HashMap<>();

            for (EditorFile doc : currentDocs) {
                if (doc.isVirtual()) continue;
                File fileOnDisk = doc.getFile();
                if (!fileOnDisk.exists()) {
                    missingPaths.add(fileOnDisk.getAbsolutePath());
                } else if (!doc.isBinaryAsset()) {
                    boolean forceReload = isForceReloadTarget(fileOnDisk, forceReloadCanonicalPaths);
                    if (doc.isDirty() && !forceReload) continue;
                    long diskMod = fileOnDisk.lastModified();
                    long diskSize = fileOnDisk.length();
                    try {
                        String currentDocContent = doc.getContent();
                        String diskContent = FileUtils.readFile(fileOnDisk);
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
                for (String missing : missingPaths) {
                    WorkspaceIndexService.getInstance().removeFileFromIndex(new File(missing));
                }
                ExecutorProvider.getInstance().runOnMain(() -> {
                    List<EditorFile> latestDocs = new ArrayList<>(getOpenFilesList());
                    boolean actuallyAltered = false;
                    int activeIndex = getActiveTabIndexValue();
                    String activeFileId = (activeIndex >= 0 && activeIndex < latestDocs.size())
                            ? latestDocs.get(activeIndex).getId() : null;
                    List<File> externallyModifiedFiles = new ArrayList<>();

                    Iterator<EditorFile> iterator = latestDocs.iterator();
                    while (iterator.hasNext()) {
                        EditorFile doc = iterator.next();
                        String path = doc.getFile().getAbsolutePath();
                        if (missingPaths.contains(path)) {
                            iterator.remove();
                            actuallyAltered = true;
                        } else if (updatedContent.containsKey(path)) {
                            boolean forceReload = isForceReloadTarget(doc.getFile(), forceReloadCanonicalPaths);
                            String captured = expectedDocContent.get(path);
                            if (!forceReload && (doc.isDirty() || !Objects.equals(doc.getContent(), captured))) {
                                continue;
                            }
                            doc.setContent(updatedContent.get(path));
                            doc.markSaved();
                            actuallyAltered = true;
                            if (doc.getFile() != null) externallyModifiedFiles.add(doc.getFile());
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

    public void preloadFile(File file) {
        if (file == null || !file.exists() || file.isDirectory()) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                FileUtils.readFile(file);
            } catch (Exception ignored) {
            }
        });
    }

    public void openFile(File file, @Nullable String sourceUriString) {
        List<EditorFile> currentDocs = getOpenFilesList();
        for (int i = 0; i < currentDocs.size(); i++) {
            EditorFile ef = currentDocs.get(i);
            if (FileUtils.isSameFile(ef.getFile(), file)) {
                activeTabIndexLiveData.setValue(i);
                if (!ef.isDirty() && !ef.isVirtual() && !ef.isBinaryAsset() && file.exists()) {
                    if (ef.getLastDiskModified() == -1
                            || file.lastModified() != ef.getLastDiskModified()
                            || file.length() != ef.getLastDiskSize()) {
                        validateOpenFilesWithDisk(null);
                    }
                }
                return;
            }
        }

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                FileType fileType = FileType.fromFileName(file.getName());
                String content = "";
                if (fileType == null || fileType.isTextBased()) {
                    if (file.exists()) content = FileUtils.readFile(file);
                }

                EditorFile newFile = new EditorFile(UUID.randomUUID().toString(), file, content, fileType);
                newFile.markSaved();
                newFile.setContentLoaded(true);
                if (file.exists()) {
                    newFile.setLastDiskModified(file.lastModified());
                    newFile.setLastDiskSize(file.length());
                }
                if (sourceUriString != null) {
                    newFile.setSourceUriString(sourceUriString);
                }
                if (externalSingleFileMode) {
                    newFile.setExternalWriteMode(initialExternalWriteMode);
                }
                if (currentState != null) {
                    String relativePath = getRelativePath(file);
                    newFile.setScrollX(currentState.getScrollXFor(relativePath));
                    newFile.setScrollY(currentState.getScrollFor(relativePath));
                    newFile.setCursorPosition(currentState.getCursorFor(relativePath));
                    newFile.setSelectionEnd(currentState.getSelectionEndFor(relativePath));
                }

                ExecutorProvider.getInstance().runOnMain(() -> {
                    List<EditorFile> latestDocs = getOpenFilesList();
                    for (int i = 0; i < latestDocs.size(); i++) {
                        if (FileUtils.isSameFile(latestDocs.get(i).getFile(), file)) {
                            activeTabIndexLiveData.setValue(i);
                            IdeEventBus.getInstance().publish(new DocumentEvent.DocumentOpenEvent(file, sourceUriString));
                            return;
                        }
                    }
                    List<EditorFile> updated = new ArrayList<>(latestDocs);
                    updated.add(newFile);
                    openFilesLiveData.setValue(updated);
                    activeTabIndexLiveData.setValue(updated.size() - 1);
                    persistStateAsync();
                    IdeEventBus.getInstance().publish(new DocumentEvent.DocumentOpenEvent(file, sourceUriString));
                });
            } catch (Exception ignored) {
            }
        });
    }

    public void openVirtualToolTab(String virtualName, FileType fileType) {
        if (projectRoot == null) return;
        File virtualFile = new File(projectRoot, virtualName);
        List<EditorFile> currentDocs = getOpenFilesList();
        for (int i = 0; i < currentDocs.size(); i++) {
            if (currentDocs.get(i).getFile().getAbsolutePath().equals(virtualFile.getAbsolutePath())) {
                activeTabIndexLiveData.setValue(i);
                return;
            }
        }
        openVirtualFileInternal(virtualFile, fileType, currentDocs);
    }

    public void openTerminal() {
        if (projectRoot == null) return;
        List<EditorFile> currentDocs = getOpenFilesList();
        Set<Integer> usedSlots = new HashSet<>();
        for (EditorFile ef : currentDocs) {
            if (ef.getFileType() == FileType.TERMINAL && ef.getFile() != null) {
                String name = ef.getFile().getName();
                if ("vcode_terminal.term".equals(name)) {
                    usedSlots.add(1);
                } else if (name.startsWith("vcode_terminal_") && name.endsWith(".term")) {
                    try {
                        usedSlots.add(Integer.parseInt(name.substring(
                                "vcode_terminal_".length(), name.length() - ".term".length())));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        int slot = 1;
        while (usedSlots.contains(slot)) slot++;
        String virtualName = (slot == 1) ? "vcode_terminal.term" : ("vcode_terminal_" + slot + ".term");
        openVirtualFileInternal(new File(projectRoot, virtualName), FileType.TERMINAL, currentDocs);
    }

    private void openVirtualFileInternal(File virtualFile, FileType fileType, List<EditorFile> currentDocs) {
        EditorFile newFile = new EditorFile(UUID.randomUUID().toString(), virtualFile, "", fileType);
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

    public void closeFile(int index) {
        List<EditorFile> currentDocs = new ArrayList<>(getOpenFilesList());
        if (index < 0 || index >= currentDocs.size()) return;
        EditorFile fileToClose = currentDocs.remove(index);
        openFilesLiveData.setValue(currentDocs);
        if (fileToClose != null && fileToClose.getFile() != null) {
            IdeEventBus.getInstance().publish(new DocumentEvent.DocumentCloseEvent(fileToClose.getFile()));
        }
        if (fileToClose != null && fileToClose.getFileType() == FileType.TERMINAL && projectRoot != null) {
            String relPath = fileToClose.getRelativePath(projectRoot);
            if (currentState != null) currentState.removeVirtualFile(relPath);
            ExecutorProvider.getInstance().runOnIo(() -> {
                File vFile = new File(ProjectStateRepository.getVirtualStorageDir(projectRoot, isFromIntent),
                        ProjectStateRepository.toVirtualFileName(relPath));
                if (vFile.exists()) vFile.delete();
            });
        }

        int currentIndex = getActiveTabIndexValue();
        if (currentDocs.isEmpty()) {
            activeTabIndexLiveData.setValue(-1);
        } else if (index < currentIndex) {
            activeTabIndexLiveData.setValue(currentIndex - 1);
        } else if (index == currentIndex) {
            activeTabIndexLiveData.setValue(Math.min(currentIndex, currentDocs.size() - 1));
        }
        persistStateAsync();
    }

    public void closeAll() {
        List<EditorFile> currentDocs = getOpenFilesList();
        if (projectRoot != null) {
            for (EditorFile ef : currentDocs) {
                if (ef != null && ef.getFileType() == FileType.TERMINAL) {
                    String relPath = ef.getRelativePath(projectRoot);
                    if (currentState != null) currentState.removeVirtualFile(relPath);
                    ExecutorProvider.getInstance().runOnIo(() -> {
                        File vFile = new File(ProjectStateRepository.getVirtualStorageDir(projectRoot, isFromIntent),
                                ProjectStateRepository.toVirtualFileName(relPath));
                        if (vFile.exists()) vFile.delete();
                    });
                }
            }
        }
        openFilesLiveData.setValue(new ArrayList<>());
        activeTabIndexLiveData.setValue(-1);
        persistStateAsync();
    }

    public void setActiveTab(int index) {
        List<EditorFile> docs = getOpenFilesList();
        if (index < 0 || index >= docs.size()) return;
        EditorFile target = docs.get(index);
        if (!target.isContentLoaded()) {
            isEditorLoadingLiveData.setValue(true);
            ExecutorProvider.getInstance().runOnIo(() -> {
                if (!target.isContentLoaded()) {
                    if (!target.isBinaryAsset()) {
                        try {
                            target.setContent(FileUtils.readFile(target.getFile()));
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
                    host.recalculateActiveDiagnostics(target.getFile().getAbsolutePath());
                });
            });
        } else {
            activeTabIndexLiveData.setValue(index);
            persistStateAsync();
            host.recalculateActiveDiagnostics(target.getFile().getAbsolutePath());
        }
    }

    public void syncAllOpenFilesToIndex() {
        Integer activeIndex = activeTabIndexLiveData.getValue();
        List<EditorFile> docs = getOpenFilesList();
        for (int i = 0; i < docs.size(); i++) {
            EditorFile ef = docs.get(i);
            if (activeIndex != null && i == activeIndex) continue;
            if (ef.isBinaryAsset() || ef.getFile() == null || !ef.isContentLoaded()) continue;
            String content = ef.getContent();
            if (content == null || content.isEmpty()) continue;
            String langId = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
            WorkspaceIndex.getInstance().updateDocument(
                    new TextSnapshot(ef.getFile().getAbsolutePath(), 1, langId, content));
        }
    }

    public void triggerAutoSave() {
        AppSettings settings = host.getCurrentSettings();
        boolean hasDirtyVirtual = false;
        for (EditorFile ef : getOpenFilesList()) {
            if (ef.isDirty() && (ef.getFileType() == FileType.API_TESTER || ef.getFileType() == FileType.TERMINAL)) {
                hasDirtyVirtual = true;
                break;
            }
        }
        if (hasDirtyVirtual || (settings != null && settings.autoSave)) {
            ExecutorProvider.getInstance().getMainHandler().removeCallbacks(autoSaveRunnable);
            long delay = hasDirtyVirtual ? 1000L
                    : ((settings != null && settings.autoSaveDelay > 0) ? settings.autoSaveDelay * 1000L : 2000L);
            ExecutorProvider.getInstance().getMainHandler().postDelayed(autoSaveRunnable, delay);
        }
    }

    public void saveFile(int index, @Nullable Runnable onComplete) {
        List<EditorFile> docs = getOpenFilesList();
        if (index < 0 || index >= docs.size()) return;
        EditorFile ef = docs.get(index);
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

        AppSettings settings = host.getCurrentSettings();
        String rawContent = ef.getContent();
        String diskContent = ef.getContentWithLineEnding();
        File targetFile = ef.getFile();
        String fileName = targetFile != null ? targetFile.getName().toLowerCase() : "";
        boolean canFormatOnSave = settings != null && settings.formatOnSave
                && targetFile != null && !fileName.endsWith(".min.js") && !fileName.endsWith(".min.css");

        if (canFormatOnSave) {
            String lang = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
            BaseFormatter fmt = LanguageHub.getInstance().getFormatter(lang);
            if (fmt != null) {
                String rootPath = projectRoot != null ? projectRoot.getAbsolutePath() : null;
                ExecutorProvider.getInstance().runOnIo(() -> {
                    FormatterOptions opts = FormatterSettingsBridge.resolveOptions(
                            settings, targetFile.getAbsolutePath(), rootPath, lang);
                    FormatterResult res = fmt.format(rawContent, opts, 0, null);
                    String nextContent = rawContent;
                    if (res.getChanged()) {
                        String formatted = res.getFormattedText();
                        if (!rawContent.endsWith("\n") && formatted.endsWith("\n")) {
                            formatted = formatted.substring(0, formatted.length() - 1);
                        }
                        if (!rawContent.equals(formatted)) {
                            nextContent = formatted;
                        }
                    }
                    final String finalContent = nextContent;
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        if (!rawContent.equals(finalContent) && rawContent.equals(ef.getContent())) {
                            ef.setContent(finalContent);
                        }
                        persistFileToDisk(ef, docs, ef.getContentWithLineEnding(), onComplete);
                    });
                });
                return;
            }
        }

        persistFileToDisk(ef, docs, diskContent, onComplete);
    }

    private void persistFileToDisk(EditorFile ef, List<EditorFile> docs, String contentToSave,
                                   @Nullable Runnable onComplete) {
        EditorFile.ExternalWriteMode writeMode = ef.getExternalWriteMode();
        if (writeMode == EditorFile.ExternalWriteMode.READ_ONLY) {
            String msg = appContext != null
                    ? appContext.getString(com.cocode.vcode.ide.R.string.vcode_external_file_read_only_short)
                    : "Read-only source";
            fileSaveResult.setValue(Result.error(msg));
            host.onExternalSaveFallbackNeeded(ef, true);
            return;
        }

        if (writeMode == EditorFile.ExternalWriteMode.SAF_WRITE_BACK && ef.getSourceUriString() != null) {
            ExecutorProvider.getInstance().runOnIo(() -> {
                boolean readOnlyFailure = false;
                try {
                    if (ef.getFile() != null) {
                        FileUtils.writeFile(ef.getFile(), contentToSave);
                    }
                    writeBackToSourceUriStrict(ef, contentToSave);
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        if (contentToSave.equals(ef.getContent())) {
                            ef.markSaved();
                            if (ef.getFile() != null) {
                                ef.setLastDiskModified(ef.getFile().lastModified());
                                ef.setLastDiskSize(ef.getFile().length());
                            }
                        }
                        openFilesLiveData.setValue(new ArrayList<>(docs));
                        touchCurrentProject();
                        host.refreshGitStatuses();
                        WorkspaceIndex.getInstance().updateFileSilently(ef.getFile());
                        if (ef.getFile() != null) {
                            String lang = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
                            LanguageServiceFacade.getInstance().didSave(ef.getFile().getAbsolutePath(), lang);
                        }
                        fileSaveResult.setValue(Result.success(true));
                        if (onComplete != null) onComplete.run();
                    });
                } catch (Exception e) {
                    if (isSecurityFailure(e)) {
                        readOnlyFailure = true;
                        ef.setExternalWriteMode(EditorFile.ExternalWriteMode.READ_ONLY);
                    }
                    final boolean finalReadOnly = readOnlyFailure;
                    String msg = appContext != null
                            ? appContext.getString(com.cocode.vcode.ide.R.string.vcode_external_save_failed)
                            : "Could not save back to the original file";
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        openFilesLiveData.setValue(new ArrayList<>(docs));
                        fileSaveResult.setValue(Result.error(msg));
                        host.onExternalSaveFallbackNeeded(ef, finalReadOnly);
                    });
                }
            });
            return;
        }

        LiveData<Result<Boolean>> liveData = fileRepo.writeFile(ef.getFile(), contentToSave);
        liveData.observeForever(new Observer<Result<Boolean>>() {
            @Override
            public void onChanged(Result<Boolean> result) {
                liveData.removeObserver(this);
                if (result != null && result.isSuccess()) {
                    if (contentToSave.equals(ef.getContent())) {
                        ef.markSaved();
                        if (ef.getFile() != null) {
                            ef.setLastDiskModified(ef.getFile().lastModified());
                            ef.setLastDiskSize(ef.getFile().length());
                        }
                    }
                    openFilesLiveData.setValue(new ArrayList<>(docs));
                    touchCurrentProject();
                    host.refreshGitStatuses();
                    WorkspaceIndex.getInstance().updateFileSilently(ef.getFile());
                    if (ef.getFile() != null) {
                        String lang = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
                        LanguageServiceFacade.getInstance().didSave(ef.getFile().getAbsolutePath(), lang);
                    }
                    fileSaveResult.setValue(result);
                    if (onComplete != null) onComplete.run();
                } else if (ef.getSourceUriString() != null) {
                    // Direct POSIX write failed (e.g. Scoped Storage); attempt SAF write-back fallback.
                    ExecutorProvider.getInstance().runOnIo(() -> {
                        boolean readOnlyFailure = false;
                        try {
                            writeBackToSourceUriStrict(ef, contentToSave);
                            ef.setExternalWriteMode(EditorFile.ExternalWriteMode.SAF_WRITE_BACK);
                            ExecutorProvider.getInstance().runOnMain(() -> {
                                if (contentToSave.equals(ef.getContent())) {
                                    ef.markSaved();
                                }
                                openFilesLiveData.setValue(new ArrayList<>(docs));
                                fileSaveResult.setValue(Result.success(true));
                                if (onComplete != null) onComplete.run();
                            });
                        } catch (Exception e) {
                            if (isSecurityFailure(e)) {
                                readOnlyFailure = true;
                                ef.setExternalWriteMode(EditorFile.ExternalWriteMode.READ_ONLY);
                            }
                            final boolean finalReadOnly = readOnlyFailure;
                            String msg = appContext != null
                                    ? appContext.getString(com.cocode.vcode.ide.R.string.vcode_external_save_failed)
                                    : "Could not save back to the original file";
                            ExecutorProvider.getInstance().runOnMain(() -> {
                                fileSaveResult.setValue(Result.error(msg));
                                host.onExternalSaveFallbackNeeded(ef, finalReadOnly);
                            });
                        }
                    });
                } else {
                    fileSaveResult.setValue(result);
                }
            }
        });
    }

    public boolean hasUnsavedFiles() {
        for (EditorFile ef : getOpenFilesList()) {
            if (ef.isDirty() && !ef.isBinaryAsset()) return true;
        }
        return false;
    }

    public void saveAll() { saveAll(null); }

    public void saveAll(@Nullable Runnable onComplete) {
        List<EditorFile> docs = getOpenFilesList();
        Map<EditorFile, String> snapshotByFile = new LinkedHashMap<>();
        for (EditorFile ef : docs) {
            if (ef.isDirty() && !ef.isBinaryAsset()) snapshotByFile.put(ef, ef.getContent());
        }
        ExecutorProvider.getInstance().runOnIo(() -> {
            boolean allSuccess = true;
            boolean anySaved = false;
            boolean anyVirtualSaved = false;
            Map<EditorFile, String> savedOnDisk = new LinkedHashMap<>();
            Map<EditorFile, String> savedVirtual = new LinkedHashMap<>();

            for (Map.Entry<EditorFile, String> entry : snapshotByFile.entrySet()) {
                EditorFile ef = entry.getKey();
                String contentToSave = entry.getValue();
                if (ef.isVirtual()) {
                    savedVirtual.put(ef, contentToSave);
                    anySaved = true;
                    anyVirtualSaved = true;
                } else {
                    if (saveSingleEditorFileSync(ef, contentToSave)) {
                        savedOnDisk.put(ef, contentToSave);
                        anySaved = true;
                    } else {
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
                    if (savedContent.equals(ef.getContent())) ef.markSaved();
                    if (currentState != null) currentState.setVirtualFile(ef.getRelativePath(projectRoot), savedContent);
                }
                for (Map.Entry<EditorFile, String> entry : savedOnDisk.entrySet()) {
                    EditorFile ef = entry.getKey();
                    String savedContent = entry.getValue();
                    if (savedContent.equals(ef.getContent())) {
                        ef.markSaved();
                        if (ef.getFile() != null) {
                            ef.setLastDiskModified(ef.getFile().lastModified());
                            ef.setLastDiskSize(ef.getFile().length());
                        }
                    }
                }
                if (finalAnyVirtualSaved) persistStateAsync();
                if (finalAnySaved) {
                    openFilesLiveData.setValue(new ArrayList<>(docs));
                    touchCurrentProject();
                    host.refreshGitStatuses();
                }
                fileSaveResult.setValue(finalAllSuccess ? Result.success(true) : Result.error("Failed to save some files"));
                if (onComplete != null) onComplete.run();
            });
        });
    }

    public void updateActiveFileState(int cursor, int scrollY) {
        int index = getActiveTabIndexValue();
        List<EditorFile> docs = getOpenFilesList();
        if (index < 0 || index >= docs.size()) return;
        EditorFile file = docs.get(index);
        if (cursor >= 0) file.setCursorPosition(cursor);
        if (scrollY >= 0) file.setScrollY(scrollY);
    }

    public void persistStateAsync() {
        if (externalSingleFileMode || currentState == null || projectRoot == null) return;
        updateCurrentStateObject();
        stateRepo.saveState(projectRoot, currentState, isFromIntent);
    }

    public void onStopSync() {
        if (currentState == null || projectRoot == null || projectId == null) return;
        cancelPendingAutoSave();

        AppSettings appSettings = host.getCurrentSettings();
        boolean autoSave = appSettings != null && appSettings.autoSave;
        final List<DirtyFileSnapshot> dirtySnapshots = new ArrayList<>();
        boolean anyVirtualSaved = false;

        for (EditorFile ef : getOpenFilesList()) {
            if (!ef.isDirty() || ef.isBinaryAsset()) {
                continue;
            }
            if (ef.isVirtual()) {
                ef.markSaved();
                currentState.setVirtualFile(ef.getRelativePath(projectRoot), ef.getContent());
                anyVirtualSaved = true;
            } else if (autoSave) {
                dirtySnapshots.add(new DirtyFileSnapshot(ef, ef.getContent()));
            }
        }

        if (anyVirtualSaved) {
            touchCurrentProject();
        }

        final boolean persistSession = !externalSingleFileMode;
        if (persistSession) {
            updateCurrentStateObject();
        }
        final File targetRoot = projectRoot;
        final boolean fromIntent = isFromIntent;
        final ProjectState stateSnapshot = persistSession
                ? ProjectStateRepository.snapshotState(currentState)
                : null;

        if (!dirtySnapshots.isEmpty() || stateSnapshot != null) {
            ProjectStateRepository.runOnPersistExecutor(() -> {
                List<DirtyFileSnapshot> savedSnapshots = new ArrayList<>();
                for (DirtyFileSnapshot snap : dirtySnapshots) {
                    if (saveSingleEditorFileSync(snap.file, snap.content)) {
                        savedSnapshots.add(snap);
                    }
                }
                if (stateSnapshot != null) {
                    stateRepo.writeStateSnapshotNow(targetRoot, stateSnapshot, fromIntent);
                }
                if (!savedSnapshots.isEmpty()) {
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        boolean anyCleared = false;
                        for (DirtyFileSnapshot snap : savedSnapshots) {
                            if (snap.content.equals(snap.file.getContent())) {
                                snap.file.markSaved();
                                if (snap.file.getFile() != null) {
                                    snap.file.setLastDiskModified(snap.file.getFile().lastModified());
                                    snap.file.setLastDiskSize(snap.file.getFile().length());
                                }
                                anyCleared = true;
                            }
                        }
                        if (anyCleared) {
                            touchCurrentProject();
                        }
                    });
                }
            });
        }

        host.flushSettingsSaves();
    }

    private static final class DirtyFileSnapshot {
        final EditorFile file;
        final String content;

        DirtyFileSnapshot(EditorFile file, String content) {
            this.file = file;
            this.content = content != null ? content : "";
        }
    }

    private boolean saveSingleEditorFileSync(EditorFile ef, String contentToSave) {
        EditorFile.ExternalWriteMode writeMode = ef.getExternalWriteMode();
        if (writeMode == EditorFile.ExternalWriteMode.READ_ONLY) {
            return false;
        }
        if (writeMode == EditorFile.ExternalWriteMode.SAF_WRITE_BACK && ef.getSourceUriString() != null) {
            try {
                if (ef.getFile() != null) {
                    FileUtils.writeFile(ef.getFile(), contentToSave);
                }
                writeBackToSourceUriStrict(ef, contentToSave);
                notifyDidSave(ef);
                return true;
            } catch (Exception e) {
                if (isSecurityFailure(e)) {
                    ef.setExternalWriteMode(EditorFile.ExternalWriteMode.READ_ONLY);
                }
                return false;
            }
        }
        try {
            if (ef.getFile() == null) return false;
            FileUtils.writeFile(ef.getFile(), contentToSave);
            notifyDidSave(ef);
            return true;
        } catch (Exception posixError) {
            if (ef.getSourceUriString() != null) {
                try {
                    writeBackToSourceUriStrict(ef, contentToSave);
                    ef.setExternalWriteMode(EditorFile.ExternalWriteMode.SAF_WRITE_BACK);
                    notifyDidSave(ef);
                    return true;
                } catch (Exception safError) {
                    if (isSecurityFailure(safError)) {
                        ef.setExternalWriteMode(EditorFile.ExternalWriteMode.READ_ONLY);
                    }
                }
            }
            return false;
        }
    }

    private void notifyDidSave(EditorFile ef) {
        if (ef.getFile() != null) {
            KeybindingManager km = KeybindingManager.getInstance();
            File kbFile = km.getKeybindingsJsonFile();
            if (FileUtils.isSameFile(ef.getFile(), kbFile)) {
                km.reload();
            }
            String lang = ef.getFileType() != null ? ef.getFileType().getLspLanguageId() : "plaintext";
            LanguageServiceFacade.getInstance().didSave(ef.getFile().getAbsolutePath(), lang);
        }
    }

    private void writeBackToSourceUriStrict(EditorFile ef, String content) throws Exception {
        if (ef == null || ef.getSourceUriString() == null || appContext == null) {
            throw new java.io.IOException("No source URI available for write-back");
        }
        VirtualFile sourceVf = VirtualFile.fromUriString(
                ef.getSourceUriString(), ef.getFileName(), false, 0L, System.currentTimeMillis());
        FileUtils.atomicWrite(appContext, sourceVf, content);
    }

    private static boolean isSecurityFailure(@Nullable Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            if (cursor instanceof SecurityException) return true;
            cursor = cursor.getCause();
        }
        return false;
    }

    public void touchCurrentProject() {
        if (!isFromIntent && projectId != null) {
            projectRepo.touchProjectById(projectId);
        }
    }

    private void updateCurrentStateObject() {
        if (currentState == null) return;
        List<EditorFile> docs = getOpenFilesList();
        currentState.setActiveTabIndex(getActiveTabIndexValue());
        List<String> paths = new ArrayList<>();
        for (EditorFile doc : docs) {
            String rel = getRelativePath(doc.getFile());
            paths.add(rel);
            currentState.setScrollXFor(rel, doc.getScrollX());
            currentState.setScrollFor(rel, doc.getScrollY());
            currentState.setCursorFor(rel, doc.getCursorPosition());
            currentState.setSelectionEndFor(rel, doc.getSelectionEnd());
        }
        currentState.setOpenFilePaths(paths);
    }

    public String getRelativePath(File file) {
        if (projectRoot == null) return file != null ? file.getName() : "";
        return FileUtils.getRelativePath(projectRoot, file);
    }

    private List<EditorFile> getOpenFilesList() {
        List<EditorFile> list = openFilesLiveData.getValue();
        return list != null ? list : new ArrayList<>();
    }

    private int getActiveTabIndexValue() {
        Integer val = activeTabIndexLiveData.getValue();
        return val != null ? val : -1;
    }

    private static boolean isForceReloadTarget(@Nullable File fileOnDisk,
                                               @Nullable Set<String> forceReloadCanonicalPaths) {
        if (fileOnDisk == null || forceReloadCanonicalPaths == null || forceReloadCanonicalPaths.isEmpty()) {
            return false;
        }
        String abs = fileOnDisk.getAbsolutePath();
        if (forceReloadCanonicalPaths.contains(abs)) return true;
        String normalized = UriNormalizer.normalize(abs);
        if (normalized != null && forceReloadCanonicalPaths.contains(normalized)) return true;
        try {
            return forceReloadCanonicalPaths.contains(fileOnDisk.getCanonicalPath());
        } catch (Exception ignored) {
            return false;
        }
    }
}
