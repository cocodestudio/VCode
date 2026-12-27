package com.cocode.vcode.ide.ui.editor;

import android.content.Context;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.core.editor.text.Content;
import com.cocode.vcode.ide.core.lsp.LspCallback;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.refactor.FileReferenceUpdater;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.core.vfs.VirtualFile;
import com.cocode.vcode.ide.data.filetree.FilePathValidator;
import com.cocode.vcode.ide.data.filetree.FileTreeOptions;
import com.cocode.vcode.ide.data.model.EditorFile;
import com.cocode.vcode.ide.data.model.FileNode;
import com.cocode.vcode.ide.data.watcher.ProjectFileWatcher;
import com.cocode.vcode.ide.ui.editor.helper.ProjectMetaHelper;
import com.cocode.vcode.ide.ui.editor.viewer.CodeFileViewer;
import com.cocode.vcode.ide.ui.editor.viewer.IFileViewer;
import com.cocode.vcode.ide.ui.sheets.common.UnifiedInputPresets;
import com.cocode.vcode.ide.utils.CodeFormatter;
import com.cocode.vcode.ide.utils.ExecutorProvider;
import com.cocode.vcode.ide.utils.FileUtils;
import com.cocode.vcode.ide.utils.TagExtractor;
import com.cocode.vcode.ide.views.CodeEditText;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates workspace file-tree refreshes, filesystem watching, file/directory
 * CRUD + reference updates, formatting, and HTML tag extraction.
 */
public final class FileActionController {

    private final Context appContext;
    private final MutableLiveData<List<FileNode>> fileTreeLiveData;
    private final MutableLiveData<List<File>> refactoredFilesLiveData;
    private final MutableLiveData<Boolean> fileTreeLoadingLiveData = new MutableLiveData<>(false);
    private final TabSessionCoordinator tabSession;

    private File projectRoot;
    private ProjectFileWatcher projectFileWatcher;
    private Runnable pendingAfterTreeRefreshed;
    private FileTreeOptions fileTreeOptions = FileTreeOptions.DEFAULT;
    private Set<String> initialExpandedPaths = Collections.emptySet();
    private final AtomicLong treeRefreshGeneration = new AtomicLong(0L);
    private final Runnable refreshFileTreeRunnable = this::executeRefreshFileTree;

    public FileActionController(Context appContext,
                                MutableLiveData<List<FileNode>> fileTreeLiveData,
                                MutableLiveData<List<File>> refactoredFilesLiveData,
                                TabSessionCoordinator tabSession) {
        this.appContext = appContext;
        this.fileTreeLiveData = fileTreeLiveData;
        this.refactoredFilesLiveData = refactoredFilesLiveData;
        this.tabSession = tabSession;
    }

    public void initProject(File root, EditorViewModel viewModel) {
        this.projectRoot = root;
        if (projectFileWatcher != null) {
            projectFileWatcher.stopWatching();
        }
        projectFileWatcher = new ProjectFileWatcher(projectRoot, new ProjectFileWatcher.Callback() {
            @Override
            public void onFileSystemChanged() {
                FileActionController.this.onFileSystemChanged(null, viewModel);
            }

            @Override
            public void onFileSystemChanged(List<ProjectFileWatcher.FileChangeEvent> events) {
                FileActionController.this.onFileSystemChanged(events, viewModel);
            }

            @Override
            public void onGitMetadataChanged() {
                viewModel.refreshGitStatuses();
            }
        });
        projectFileWatcher.startWatching();
    }

    public void startStage2FileTreeAndWatcher(@NonNull EditorViewModel viewModel,
                                              @Nullable Runnable afterTreeRefreshed) {
        if (projectRoot == null) return;
        refreshFileTreeImmediate(afterTreeRefreshed);
        if (projectFileWatcher == null) {
            initProject(projectRoot, viewModel);
        } else {
            projectFileWatcher.startWatching();
        }
    }

    public void refreshFileTreeImmediate(@Nullable Runnable afterTreeRefreshed) {
        if (projectRoot == null) return;
        this.pendingAfterTreeRefreshed = afterTreeRefreshed;
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(refreshFileTreeRunnable);
        executeRefreshFileTree();
    }

    public void refreshFileTree(Runnable afterTreeRefreshed) {
        if (projectRoot == null) return;
        this.pendingAfterTreeRefreshed = afterTreeRefreshed;
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(refreshFileTreeRunnable);
        ExecutorProvider.getInstance().getMainHandler().postDelayed(refreshFileTreeRunnable, 300L);
    }

    public MutableLiveData<Boolean> getFileTreeLoadingLiveData() {
        return fileTreeLoadingLiveData;
    }

    public void setFileTreeOptions(@NonNull FileTreeOptions options) {
        this.fileTreeOptions = options;
    }

    @NonNull
    public FileTreeOptions getFileTreeOptions() {
        return fileTreeOptions;
    }

    public void setInitialExpandedPaths(@Nullable Set<String> paths) {
        this.initialExpandedPaths = paths != null ? new HashSet<>(paths) : Collections.emptySet();
    }

    private void executeRefreshFileTree() {
        if (projectRoot == null) return;
        final long generation = treeRefreshGeneration.incrementAndGet();
        Runnable callback = pendingAfterTreeRefreshed;
        Set<String> expandedPaths = new HashSet<>();
        List<FileNode> currentNodes = fileTreeLiveData.getValue();
        if (currentNodes == null || currentNodes.isEmpty()) {
            expandedPaths.addAll(initialExpandedPaths);
        } else {
            collectExpandedPaths(currentNodes, expandedPaths);
        }
        File root = projectRoot;
        FileTreeOptions optionsSnapshot = fileTreeOptions;
        fileTreeLoadingLiveData.postValue(true);
        ExecutorProvider.getInstance().runOnIo(() -> {
            List<FileNode> nodes = FileUtils.buildFileTree(root, expandedPaths, optionsSnapshot);
            ExecutorProvider.getInstance().runOnMain(() -> {
                if (treeRefreshGeneration.get() != generation) {
                    return;
                }
                fileTreeLiveData.setValue(nodes);
                fileTreeLoadingLiveData.setValue(false);
                if (callback != null) callback.run();
            });
        });
    }

    private static void collectExpandedPaths(@Nullable List<FileNode> nodes, @NonNull Set<String> out) {
        if (nodes == null) return;
        for (FileNode node : nodes) {
            if (node != null && node.isDirectory() && node.isExpanded() && node.getFile() != null) {
                out.add(node.getFile().getAbsolutePath());
                collectExpandedPaths(node.getChildren(), out);
            }
        }
    }

    public void onFileSystemChanged(@Nullable List<ProjectFileWatcher.FileChangeEvent> events,
                                    EditorViewModel viewModel) {
        viewModel.refreshFileTree();
        viewModel.validateOpenFilesWithDisk();
        if (projectRoot == null) return;

        if (events == null || events.isEmpty()) {
            WorkspaceIndex.getInstance().indexProjectIncremental(projectRoot);
            return;
        }
        List<File> dirtyFiles = new ArrayList<>();
        List<File> deletedFiles = new ArrayList<>();
        for (ProjectFileWatcher.FileChangeEvent ev : events) {
            if (ev.getType() == ProjectFileWatcher.ChangeType.DELETED) deletedFiles.add(ev.getFile());
            else dirtyFiles.add(ev.getFile());
        }
        WorkspaceIndex.getInstance().indexFilesDelta(projectRoot, dirtyFiles, deletedFiles);
    }

    public void startFileWatcher() {
        if (projectFileWatcher != null) projectFileWatcher.startWatching();
    }

    public void stopFileWatcher() {
        if (projectFileWatcher != null) projectFileWatcher.stopWatching();
    }

    public void createFile(File parentDir, String name, String content, Runnable refreshTree) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                if (parentDir == null) return;
                if (!FilePathValidator.validateRelativeCreationPath(parentDir, name).isValid()) {
                    return;
                }
                VirtualFile createdVf = DefaultVirtualFileSystem.getInstance()
                        .createFile(VirtualFile.fromFile(parentDir), name, content);
                File newFile = createdVf != null ? createdVf.toJavaFile() : null;
                if (newFile == null) return;

                String relPath = tabSession.getRelativePath(newFile);
                if (relPath.endsWith(".html") && ProjectMetaHelper.getMainFileFromMeta(projectRoot).isEmpty()) {
                    ProjectMetaHelper.updateMainFileInMeta(projectRoot, relPath);
                }

                String langId = FileType.fromFileName(name).getLspLanguageId();
                WorkspaceIndex.getInstance().updateDocument(
                        new TextSnapshot(newFile.getAbsolutePath(), 1, langId, content));
                WorkspaceIndex.getInstance().updateFileSilently(newFile);
                if (projectRoot != null) {
                    WorkspaceIndex.getInstance().indexFilesDelta(
                            projectRoot, Collections.singletonList(newFile), Collections.emptyList());
                }
                refreshTree.run();
                tabSession.touchCurrentProject();
            } catch (Exception ignored) {
            }
        });
    }

    public void createDirectory(File parentDir, String name, Runnable refreshTree) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                if (parentDir == null) return;
                if (!FilePathValidator.validateRelativeCreationPath(parentDir, name).isValid()) {
                    return;
                }
                VirtualFile created = DefaultVirtualFileSystem.getInstance()
                        .mkdir(VirtualFile.fromFile(parentDir), name);
                if (created != null) {
                    refreshTree.run();
                    tabSession.touchCurrentProject();
                }
            } catch (Exception ignored) {
            }
        });
    }

    public void deleteNode(File file, MutableLiveData<List<EditorFile>> openFilesLiveData, Runnable refreshTree) {
        if (file == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            String deletedPath = file.getAbsolutePath();
            String relPath = tabSession.getRelativePath(file);
            boolean isDir = file.isDirectory();

            DefaultVirtualFileSystem.getInstance().deleteFile(VirtualFile.fromFile(file));
            if (isDir) WorkspaceIndexService.getInstance().onDirectoryDeleted(file);
            else WorkspaceIndexService.getInstance().onFileDeleted(file);

            ExecutorProvider.getInstance().runOnMain(() -> {
                List<EditorFile> openFiles = openFilesLiveData.getValue();
                if (openFiles != null) {
                    for (int i = openFiles.size() - 1; i >= 0; i--) {
                        String openFilePath = openFiles.get(i).getFile().getAbsolutePath();
                        if (openFilePath.equals(deletedPath) || openFilePath.startsWith(deletedPath + File.separator)) {
                            tabSession.closeFile(i);
                        }
                    }
                }
            });

            String mainFile = ProjectMetaHelper.getMainFileFromMeta(projectRoot);
            if (mainFile.equals(relPath) || mainFile.startsWith(relPath + "/")) {
                ProjectMetaHelper.updateMainFileInMeta(projectRoot, "");
            }
            refreshTree.run();
            tabSession.touchCurrentProject();
        });
    }

    public void renameNode(File file, String newName,
                           MutableLiveData<List<EditorFile>> openFilesLiveData, Runnable refreshTree) {
        if (file == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                if (!FilePathValidator.validateSingleName(newName).isValid()) {
                    return;
                }
                boolean isDir = file.isDirectory();
                VirtualFile renamedVf = DefaultVirtualFileSystem.getInstance()
                        .rename(VirtualFile.fromFile(file), newName);
                File renamedFile = renamedVf != null ? renamedVf.toJavaFile() : null;
                if (renamedFile == null) return;

                if (isDir) WorkspaceIndexService.getInstance().onDirectoryDeleted(file);
                else WorkspaceIndexService.getInstance().onFileDeleted(file);

                List<EditorFile> docs = openFilesLiveData.getValue();
                List<EditorFile> currentDocs = docs != null ? docs : new ArrayList<>();
                FileReferenceUpdater.RefactorResult result =
                        FileReferenceUpdater.updateReferences(projectRoot, file, renamedFile, currentDocs);

                if (projectRoot != null) {
                    WorkspaceIndex.getInstance().indexFilesDelta(
                            projectRoot, Collections.singletonList(renamedFile), Collections.singletonList(file));
                }
                openFilesLiveData.postValue(new ArrayList<>(currentDocs));
                refreshTree.run();
                tabSession.touchCurrentProject();
                notifyRefactoredReferences(result);
            } catch (Exception e) {
                android.util.Log.e("FileActionController", "renameNode failed for " + file + " -> " + newName, e);
            }
        });
    }

    public void handleNodeMoved(File source, File destination,
                                MutableLiveData<List<EditorFile>> openFilesLiveData, Runnable refreshTree) {
        if (source == null || destination == null) return;
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                if (destination.isDirectory()) WorkspaceIndex.getInstance().onDirectoryDeleted(source);
                else WorkspaceIndex.getInstance().removeFileFromIndex(source);

                List<EditorFile> docs = openFilesLiveData.getValue();
                List<EditorFile> currentDocs = docs != null ? docs : new ArrayList<>();
                FileReferenceUpdater.RefactorResult result =
                        FileReferenceUpdater.updateReferences(projectRoot, source, destination, currentDocs);

                DefaultVirtualFileSystem.getInstance().invalidateDirectory(source.getParentFile());
                DefaultVirtualFileSystem.getInstance().invalidateDirectory(destination.getParentFile());
                if (destination.isDirectory()) DefaultVirtualFileSystem.getInstance().invalidateDirectory(destination);

                if (projectRoot != null) {
                    WorkspaceIndex.getInstance().indexFilesDelta(
                            projectRoot, Collections.singletonList(destination), Collections.singletonList(source));
                }
                openFilesLiveData.postValue(new ArrayList<>(currentDocs));
                refreshTree.run();
                tabSession.touchCurrentProject();
                notifyRefactoredReferences(result);
            } catch (Exception e) {
                android.util.Log.e("FileActionController", "handleNodeMoved failed", e);
            }
        });
    }

    private void notifyRefactoredReferences(FileReferenceUpdater.RefactorResult result) {
        if (result.referencesUpdatedCount > 0) {
            refactoredFilesLiveData.postValue(result.modifiedFiles);
            ExecutorProvider.getInstance().runOnMain(() -> Toast.makeText(
                    appContext,
                    appContext.getString(R.string.vcode_references_updated, result.referencesUpdatedCount),
                    Toast.LENGTH_SHORT).show());
        }
    }

    public void dispose() {
        stopFileWatcher();
        projectFileWatcher = null;
        ExecutorProvider.getInstance().getMainHandler().removeCallbacks(refreshFileTreeRunnable);
    }

    // --- UI Formatting & Tag Extraction Actions shared by EditorActivity ---

    public static void formatCurrentFile(Context context,
                                         EditorViewModel viewModel,
                                         @Nullable IFileViewer activeViewer,
                                         @Nullable CodeEditText codeEditText) {
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();
        if (files == null || activeIndex == null || activeIndex < 0
                || activeIndex >= files.size() || codeEditText == null) {
            Toast.makeText(context, R.string.vcode_no_file_open_to_format, Toast.LENGTH_SHORT).show();
            return;
        }
        EditorFile activeFile = files.get(activeIndex);
        if (activeFile.isBinaryAsset()) {
            Toast.makeText(context, R.string.vcode_cannot_format_a_media_asset, Toast.LENGTH_SHORT).show();
            return;
        }
        String fileName = activeFile.getFile().getName().toLowerCase();
        if (fileName.endsWith(".min.js") || fileName.endsWith(".min.css")) {
            Toast.makeText(context, R.string.vcode_cannot_format_minified, Toast.LENGTH_SHORT).show();
            return;
        }

        FileType lang = activeFile.getFileType();
        Content.ContentSnapshot snapshot = codeEditText.getContent() != null
                ? codeEditText.getContent().snapshot() : null;
        Toast.makeText(context, R.string.vcode_formatting, Toast.LENGTH_SHORT).show();

        if (activeViewer instanceof CodeFileViewer) {
            CodeFileViewer cfv = (CodeFileViewer) activeViewer;
            if (cfv.getLspBridge() != null && cfv.getLspBridge().isLspActive()) {
                cfv.getLspBridge().requestFormatting(new LspCallback<List<TextEdit>>() {
                    @Override
                    public void onResult(List<TextEdit> edits) {
                        if (edits != null && !edits.isEmpty()) {
                            codeEditText.applyTextEdits(edits);
                            activeFile.setContent(codeEditText.getTextAsString());
                            activeFile.setDirty(true);
                            viewModel.notifyFileDirtyStatusChanged();
                            viewModel.triggerAutoSave();
                            Toast.makeText(context, R.string.vcode_formatted_successfully, Toast.LENGTH_SHORT).show();
                        } else if (edits != null) {
                            Toast.makeText(context, R.string.vcode_code_is_already_formatted, Toast.LENGTH_SHORT).show();
                        } else {
                            formatWithFallbackFormatter(context, viewModel, activeFile, codeEditText, snapshot, lang);
                        }
                    }

                    @Override
                    public void onError(String error) {
                        formatWithFallbackFormatter(context, viewModel, activeFile, codeEditText, snapshot, lang);
                    }
                });
                return;
            }
        }
        formatWithFallbackFormatter(context, viewModel, activeFile, codeEditText, snapshot, lang);
    }

    private static void formatWithFallbackFormatter(Context context,
                                                    EditorViewModel viewModel,
                                                    EditorFile activeFile,
                                                    CodeEditText codeEditText,
                                                    @Nullable Content.ContentSnapshot snapshot,
                                                    FileType lang) {
        ExecutorProvider.getInstance().runOnIo(() -> {
            String rawCode = snapshot != null ? snapshot.toString() : activeFile.getContent();
            if (rawCode == null) rawCode = "";
            final String sourceCode = rawCode;
            String formattedCode = CodeFormatter.format(sourceCode, lang);
            ExecutorProvider.getInstance().runOnMain(() -> {
                String normalized = formattedCode;
                if (normalized != null) {
                    if (!sourceCode.endsWith("\n") && normalized.endsWith("\n")) {
                        normalized = normalized.substring(0, normalized.length() - 1);
                    } else if (sourceCode.endsWith("\n") && !normalized.endsWith("\n")) {
                        normalized = normalized + "\n";
                    }
                }
                if (!sourceCode.equals(normalized) && normalized != null) {
                    activeFile.setContent(normalized);
                    activeFile.setDirty(true);
                    viewModel.notifyFileDirtyStatusChanged();
                    viewModel.triggerAutoSave();
                    codeEditText.formatText(normalized);
                    Toast.makeText(context, R.string.vcode_formatted_successfully, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(context, R.string.vcode_code_is_already_formatted, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    public static void extractTagsFromCurrentFile(Context context,
                                                  FragmentManager fm,
                                                  EditorViewModel viewModel,
                                                  @Nullable CodeEditText editor,
                                                  TagExtractor.Type type) {
        List<EditorFile> files = viewModel.getOpenFiles().getValue();
        Integer activeIndex = viewModel.getActiveTabIndex().getValue();
        if (files == null || activeIndex == null || activeIndex < 0
                || activeIndex >= files.size() || editor == null) {
            Toast.makeText(context, R.string.vcode_no_file_open_to_format, Toast.LENGTH_SHORT).show();
            return;
        }
        EditorFile activeFile = files.get(activeIndex);
        if (activeFile.getFileType() != FileType.HTML) {
            Toast.makeText(context, R.string.vcode_extract_tags_html_only, Toast.LENGTH_SHORT).show();
            return;
        }

        UnifiedInputPresets.showExtractTags(fm, context, type, (filename, extractType) -> {
            Content.ContentSnapshot snapshot = editor.getContent() != null ? editor.getContent().snapshot() : null;
            int docLen = editor.length();
            ExecutorProvider.getInstance().runOnIo(() -> {
                String text = snapshot != null ? snapshot.toString() : activeFile.getContent();
                TagExtractor.Result result = TagExtractor.extract(text, extractType, filename);
                if (!result.success) {
                    ExecutorProvider.getInstance().runOnMain(() ->
                            Toast.makeText(context, result.errorMessage, Toast.LENGTH_SHORT).show());
                    return;
                }
                File newFile = new File(activeFile.getFile().getParentFile(), filename);
                try {
                    FileType targetLang = extractType == TagExtractor.Type.STYLE
                            ? FileType.CSS : FileType.JAVASCRIPT;
                    String formatted = CodeFormatter.format(result.extractedContent, targetLang);
                    FileUtils.writeFile(newFile, formatted);
                    ExecutorProvider.getInstance().runOnMain(() -> {
                        editor.replaceRange(0, docLen, result.modifiedHtml);
                        viewModel.saveAll();
                        viewModel.refreshFileTree();
                        Toast.makeText(context,
                                context.getString(R.string.vcode_extracted_to_file, filename), Toast.LENGTH_SHORT).show();
                    });
                } catch (IOException e) {
                    ExecutorProvider.getInstance().runOnMain(() ->
                            Toast.makeText(context,
                                    context.getString(R.string.vcode_failed_to_write_file, e.getMessage()),
                                    Toast.LENGTH_SHORT).show());
                }
            });
        });
    }
}
