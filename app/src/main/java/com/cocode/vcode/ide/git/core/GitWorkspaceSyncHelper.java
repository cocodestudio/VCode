package com.cocode.vcode.ide.git.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.event.WorkspaceEventManager;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem;
import com.cocode.vcode.ide.views.CodeEditText;

import org.eclipse.jgit.lib.ObjectId;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Coordinates open editor buffers, {@link DocumentStore} snapshots, live {@link CodeEditText}
 * instances, and {@link WorkspaceIndexService} delta indexing after Git working-tree mutations.
 */
public final class GitWorkspaceSyncHelper {

    private GitWorkspaceSyncHelper() {
    }

    /**
     * Captures repository HEAD and dirty paths immediately before a Git command alters the
     * working tree, ensuring resets and conflict resolutions know every affected path afterward.
     */
    public static final class PreMutationSnapshot {
        @Nullable
        final ObjectId headId;
        @NonNull
        final Set<String> dirtyRelativePaths;

        PreMutationSnapshot(@Nullable ObjectId headId, @NonNull Set<String> dirtyRelativePaths) {
            this.headId = headId;
            this.dirtyRelativePaths = dirtyRelativePaths;
        }
    }

    @NonNull
    public static PreMutationSnapshot capturePreState(@Nullable GitRepository repository) {
        if (repository == null) {
            return new PreMutationSnapshot(null, Collections.emptySet());
        }
        return new PreMutationSnapshot(
                repository.getHeadObjectId(),
                repository.getWorkingTreeChangedPaths()
        );
    }

    /**
     * Synchronizes all open documents in {@link DocumentStore}, refreshes matching live
     * {@link CodeEditText} views, triggers targeted {@link WorkspaceIndexService#indexFilesDelta},
     * and notifies workspace listeners after a Git mutation.
     */
    public static void syncAfterGitMutation(@Nullable GitRepository repository,
                                            @Nullable File projectDir,
                                            @Nullable PreMutationSnapshot preSnapshot,
                                            @Nullable Collection<String> explicitRelPaths,
                                            boolean forceOverwriteDirtyTabs) {
        File repoRoot = projectDir != null
                ? projectDir
                : (repository != null ? repository.getRepoDir() : null);

        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        if (repoRoot != null) {
            vfs.invalidateSubtree(repoRoot);
        }

        Map<String, File> dirtyFilesByKey = new LinkedHashMap<>();
        Map<String, File> deletedFilesByKey = new LinkedHashMap<>();

        if (repository != null) {
            ObjectId oldHead = preSnapshot != null ? preSnapshot.headId : null;
            Set<String> preDirty = preSnapshot != null ? preSnapshot.dirtyRelativePaths : Collections.emptySet();
            GitRepository.FileDelta delta = repository.collectChangedFilesSince(oldHead, preDirty, explicitRelPaths);
            for (File dirty : delta.getDirtyFiles()) {
                putUniqueFile(dirtyFilesByKey, dirty);
            }
            for (File deleted : delta.getDeletedFiles()) {
                putUniqueFile(deletedFilesByKey, deleted);
            }
        } else if (repoRoot != null && explicitRelPaths != null) {
            for (String rel : explicitRelPaths) {
                if (rel == null || rel.isEmpty()) continue;
                File target = new File(repoRoot, rel);
                if (target.exists() && target.isFile()) {
                    putUniqueFile(dirtyFilesByKey, target);
                } else if (!target.exists()) {
                    putUniqueFile(deletedFilesByKey, target);
                }
            }
        }

        List<String> syncedOpenPaths = reloadOpenDocuments(repoRoot, dirtyFilesByKey, deletedFilesByKey);

        List<File> dirtyList = new ArrayList<>(dirtyFilesByKey.values());
        List<File> deletedList = new ArrayList<>(deletedFilesByKey.values());
        evictClosedDocumentCaches(dirtyList);

        if (repoRoot != null && (!dirtyList.isEmpty() || !deletedList.isEmpty())) {
            WorkspaceIndexService.getInstance().indexFilesDelta(repoRoot, dirtyList, deletedList);
        }

        if (repoRoot != null) {
            List<String> forceReloadTargets = new ArrayList<>();
            if (forceOverwriteDirtyTabs) {
                forceReloadTargets.addAll(syncedOpenPaths);
                if (explicitRelPaths != null) {
                    for (String rel : explicitRelPaths) {
                        if (rel != null && !rel.isEmpty()) {
                            forceReloadTargets.add(new File(repoRoot, rel).getAbsolutePath());
                        }
                    }
                }
            }
            WorkspaceEventManager.getInstance().notifyWorkspaceSync(repoRoot, forceReloadTargets, true);
        }
    }

    /**
     * Immediately pushes resolved conflict content from disk into any open {@link DocumentStore}
     * buffer and live {@link CodeEditText} view, then triggers delta indexing and workspace sync.
     */
    public static void syncResolvedFiles(@Nullable GitRepository repository,
                                         @Nullable Collection<String> resolvedRelativePaths) {
        if (repository == null && (resolvedRelativePaths == null || resolvedRelativePaths.isEmpty())) {
            return;
        }
        File repoRoot = repository != null ? repository.getRepoDir() : null;
        if (repoRoot == null) return;

        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        vfs.invalidateSubtree(repoRoot);

        Map<String, File> dirtyFilesByKey = new LinkedHashMap<>();
        Map<String, File> deletedFilesByKey = new LinkedHashMap<>();
        List<String> resolvedAbsPaths = new ArrayList<>();

        DocumentStore documentStore = DocumentStore.getInstance();
        Collection<String> openPaths = documentStore.getOpenDocumentPaths();

        if (resolvedRelativePaths != null) {
            for (String relPath : resolvedRelativePaths) {
                if (relPath == null || relPath.isEmpty()) continue;
                File target = new File(repoRoot, relPath);
                String absPath = target.getAbsolutePath();
                resolvedAbsPaths.add(absPath);

                boolean existsOnDisk = vfs.existsOnDisk(absPath);
                if (existsOnDisk && target.isFile()) {
                    putUniqueFile(dirtyFilesByKey, target);
                    String freshContent = vfs.readTextFromDisk(absPath).toString();

                    updateMatchingOpenDocument(documentStore, openPaths, target, freshContent);
                    CodeEditText.refreshActiveEditorsForFile(absPath, freshContent);
                } else {
                    putUniqueFile(deletedFilesByKey, target);
                    closeMatchingOpenDocument(documentStore, openPaths, target);
                    CodeEditText.refreshActiveEditorsForFile(absPath, "");
                }
            }
        }

        List<File> dirtyList = new ArrayList<>(dirtyFilesByKey.values());
        List<File> deletedList = new ArrayList<>(deletedFilesByKey.values());
        evictClosedDocumentCaches(dirtyList);

        if (!dirtyList.isEmpty() || !deletedList.isEmpty()) {
            WorkspaceIndexService.getInstance().indexFilesDelta(repoRoot, dirtyList, deletedList);
        }

        WorkspaceEventManager.getInstance().notifyWorkspaceSync(repoRoot, resolvedAbsPaths, true);
    }

    @NonNull
    private static List<String> reloadOpenDocuments(@Nullable File repoRoot,
                                                    @NonNull Map<String, File> dirtyFilesByKey,
                                                    @NonNull Map<String, File> deletedFilesByKey) {
        DocumentStore documentStore = DocumentStore.getInstance();
        DefaultVirtualFileSystem vfs = DefaultVirtualFileSystem.getInstance();
        Collection<String> openPaths = documentStore.getOpenDocumentPaths();
        List<String> syncedPaths = new ArrayList<>();
        String repoCanon = repoRoot != null ? canonicalPathOrAbsolute(repoRoot) : null;

        for (String openPath : openPaths) {
            if (openPath == null || openPath.isEmpty()) continue;
            if (!belongsToRepository(openPath, repoCanon)) continue;

            boolean isContentUri = UriNormalizer.isContentUri(openPath);
            File openFile = !isContentUri ? new File(openPath) : null;

            if (vfs.existsOnDisk(openPath)) {
                TextSnapshot previous = documentStore.getSnapshot(openPath);
                String reloadedText = vfs.readTextFromDisk(openPath).toString();
                boolean changedFromSnapshot = previous == null || !reloadedText.contentEquals(previous.getText());

                int nextVersion = Math.max(1, documentStore.getDocumentVersion(openPath) + 1);
                documentStore.applyChange(openPath, nextVersion, null, 0, reloadedText);

                if (openFile != null) {
                    String langId = resolveLanguageId(documentStore, openPath, openFile.getName());
                    WorkspaceIndexService.getInstance().updateDocumentSnapshot(
                            openFile.getAbsolutePath(), reloadedText, langId);
                    if (changedFromSnapshot && openFile.isFile()) {
                        putUniqueFile(dirtyFilesByKey, openFile);
                    }
                }

                CodeEditText.refreshActiveEditorsForFile(openPath, reloadedText);
                syncedPaths.add(openPath);
            } else {
                documentStore.closeDocument(openPath);
                CodeEditText.refreshActiveEditorsForFile(openPath, "");
                if (openFile != null) {
                    WorkspaceIndexService.getInstance().closeDocument(openFile.getAbsolutePath());
                    putUniqueFile(deletedFilesByKey, openFile);
                }
            }
        }
        return syncedPaths;
    }

    private static void updateMatchingOpenDocument(@NonNull DocumentStore documentStore,
                                                   @NonNull Collection<String> openPaths,
                                                   @NonNull File targetFile,
                                                   @NonNull String freshContent) {
        String targetCanon = canonicalPathOrAbsolute(targetFile);
        String matchedKey = null;

        if (documentStore.isDocumentOpen(targetCanon)) {
            matchedKey = UriNormalizer.normalize(targetCanon);
        } else if (documentStore.isDocumentOpen(targetFile.getAbsolutePath())) {
            matchedKey = UriNormalizer.normalize(targetFile.getAbsolutePath());
        } else {
            for (String candidate : openPaths) {
                if (candidate == null || UriNormalizer.isContentUri(candidate)) continue;
                if (targetCanon.equals(canonicalPathOrAbsolute(new File(candidate)))) {
                    matchedKey = candidate;
                    break;
                }
            }
        }

        if (matchedKey != null) {
            int nextVersion = Math.max(1, documentStore.getDocumentVersion(matchedKey) + 1);
            documentStore.applyChange(matchedKey, nextVersion, null, 0, freshContent);
            String langId = resolveLanguageId(documentStore, matchedKey, targetFile.getName());
            WorkspaceIndexService.getInstance().updateDocumentSnapshot(
                    targetFile.getAbsolutePath(), freshContent, langId);
        } else {
            WorkspaceIndexService.getInstance().closeDocument(targetFile.getAbsolutePath());
        }
    }

    private static void closeMatchingOpenDocument(@NonNull DocumentStore documentStore,
                                                  @NonNull Collection<String> openPaths,
                                                  @NonNull File targetFile) {
        String targetCanon = canonicalPathOrAbsolute(targetFile);
        if (documentStore.isDocumentOpen(targetCanon)) {
            documentStore.closeDocument(targetCanon);
        } else if (documentStore.isDocumentOpen(targetFile.getAbsolutePath())) {
            documentStore.closeDocument(targetFile.getAbsolutePath());
        } else {
            for (String candidate : openPaths) {
                if (candidate == null || UriNormalizer.isContentUri(candidate)) continue;
                if (targetCanon.equals(canonicalPathOrAbsolute(new File(candidate)))) {
                    documentStore.closeDocument(candidate);
                    break;
                }
            }
        }
        WorkspaceIndexService.getInstance().closeDocument(targetFile.getAbsolutePath());
    }

    private static void evictClosedDocumentCaches(@NonNull List<File> dirtyFiles) {
        DocumentStore documentStore = DocumentStore.getInstance();
        WorkspaceIndexService indexService = WorkspaceIndexService.getInstance();
        for (File dirty : dirtyFiles) {
            if (dirty == null) continue;
            if (!documentStore.isDocumentOpen(dirty.getAbsolutePath())) {
                indexService.closeDocument(dirty.getAbsolutePath());
            }
        }
    }

    private static String resolveLanguageId(@NonNull DocumentStore documentStore,
                                            @NonNull String openPath,
                                            @NonNull String fileName) {
        String stored = documentStore.getLanguageId(openPath);
        if (!"plaintext".equals(stored) && !stored.isEmpty()) {
            return stored;
        }
        String detected = FileType.fromFileName(fileName).getLspLanguageId();
        return (detected != null && !detected.isEmpty()) ? detected : "plaintext";
    }

    private static boolean belongsToRepository(@NonNull String openPath, @Nullable String repoCanon) {
        if (repoCanon == null || repoCanon.isEmpty()) {
            return true;
        }
        if (UriNormalizer.isContentUri(openPath)) {
            return true;
        }
        String fileCanon = canonicalPathOrAbsolute(new File(openPath));
        String normFile = fileCanon.replace('\\', '/');
        String normRepo = repoCanon.replace('\\', '/');
        if (normRepo.endsWith("/")) {
            normRepo = normRepo.substring(0, normRepo.length() - 1);
        }
        return normFile.equals(normRepo) || normFile.startsWith(normRepo + "/");
    }

    private static void putUniqueFile(@NonNull Map<String, File> map, @NonNull File file) {
        String key = canonicalPathOrAbsolute(file);
        map.putIfAbsent(key, file);
    }

    @NonNull
    private static String canonicalPathOrAbsolute(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (Exception ignored) {
            return file.getAbsolutePath();
        }
    }
}

