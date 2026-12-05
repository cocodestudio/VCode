package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import org.eclipse.jgit.api.CheckoutCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.RebaseCommand;
import org.eclipse.jgit.api.ResetCommand;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Resolves merge/rebase/stash conflicts atomically and aborts conflicting repository states.
 */
final class GitConflictService {

    private final GitRepoHandle handle;
    private final GitStatusService statusService;

    GitConflictService(@NonNull GitRepoHandle handle, @NonNull GitStatusService statusService) {
        this.handle = handle;
        this.statusService = statusService;
    }

    void checkoutConflictFile(String path, boolean ours) throws Exception {
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().checkout()
                    .setStage(ours ? CheckoutCommand.Stage.OURS : CheckoutCommand.Stage.THEIRS)
                    .addPath(path)
                    .call();
        } finally {
            handle.releaseWrite();
        }
    }

    @NonNull
    String resolveConflictFile(@NonNull String path,
                               @NonNull GitRepository.ConflictStrategy strategy) throws Exception {
        Git git = handle.getGit();
        if (git == null || git.getRepository() == null) {
            throw new IllegalStateException("Git repository is not open");
        }
        String normalizedPath = path.replace('\\', '/');
        Repository repository = git.getRepository();
        File workTree = handle.resolveWorkTree();
        File target = new File(workTree, normalizedPath);

        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                DirCacheEntry oursEntry = null;
                DirCacheEntry theirsEntry = null;
                boolean hasUnmergedStages = false;

                DirCache dirCache = repository.readDirCache();
                for (int i = 0; i < dirCache.getEntryCount(); i++) {
                    DirCacheEntry entry = dirCache.getEntry(i);
                    if (!normalizedPath.equals(entry.getPathString())) continue;
                    int stage = entry.getStage();
                    if (stage > 0) {
                        hasUnmergedStages = true;
                        if (stage == DirCacheEntry.STAGE_2) {
                            oursEntry = entry;
                        } else if (stage == DirCacheEntry.STAGE_3) {
                            theirsEntry = entry;
                        }
                    }
                }

                if (strategy == GitRepository.ConflictStrategy.BOTH) {
                    String resolved;
                    if (target.exists() && target.isFile()) {
                        String rawDisk = readRawUtf8(target);
                        if (containsConflictMarkers(rawDisk)) {
                            resolved = resolveConflictMarkers(rawDisk, GitRepository.ConflictStrategy.BOTH);
                        } else if (hasUnmergedStages) {
                            resolved = combineStageBlobs(repository, oursEntry, theirsEntry);
                        } else {
                            resolved = rawDisk;
                        }
                    } else if (hasUnmergedStages) {
                        resolved = combineStageBlobs(repository, oursEntry, theirsEntry);
                    } else {
                        resolved = "";
                    }
                    PlatformFileOps.writeFile(target, resolved);
                    statusService.stageFile(normalizedPath);
                    return target.exists() ? PlatformFileOps.readFile(target) : "";
                }

                if (hasUnmergedStages) {
                    DirCacheEntry chosen = strategy == GitRepository.ConflictStrategy.OURS ? oursEntry : theirsEntry;
                    if (chosen != null) {
                        checkoutConflictFile(normalizedPath, strategy == GitRepository.ConflictStrategy.OURS);
                        statusService.stageFile(normalizedPath);
                        return target.exists() ? PlatformFileOps.readFile(target) : "";
                    }
                    if (target.exists() && !target.delete()) {
                        throw new IllegalStateException("Failed to remove deleted conflict file: " + normalizedPath);
                    }
                    git.rm().addFilepattern(normalizedPath).call();
                    return "";
                }

                if (target.exists() && target.isFile()) {
                    String rawDisk = readRawUtf8(target);
                    String resolved = resolveConflictMarkers(rawDisk, strategy);
                    PlatformFileOps.writeFile(target, resolved);
                    statusService.stageFile(normalizedPath);
                    return PlatformFileOps.readFile(target);
                }

                statusService.stageFile(normalizedPath);
                return "";
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    void abortConflictState() throws Exception {
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                Git git = handle.getGit();
                RepositoryState state = git.getRepository().getRepositoryState();
                if (state.isRebasing()) {
                    git.rebase().setOperation(RebaseCommand.Operation.ABORT).call();
                    return;
                }
                // Resetting to HEAD rather than ORIG_HEAD avoids rewinding unrelated commits
                // when aborting conflicted stash pops or cherry-picks.
                if (git.getRepository().resolve(Constants.HEAD) != null) {
                    git.reset().setMode(ResetCommand.ResetType.HARD).setRef(Constants.HEAD).call();
                }
            } finally {
                handle.releaseWrite();
            }
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    @NonNull
    static String resolveConflictMarkers(@NonNull String content,
                                         @NonNull GitRepository.ConflictStrategy strategy) {
        if (content.isEmpty()) return "";

        String lineEnding = content.contains("\r\n") ? "\r\n" : "\n";
        boolean hadTrailingNewline = content.endsWith("\n");
        String[] lines = content.split("\\r?\\n", -1);
        int limit = lines.length;
        if (hadTrailingNewline && limit > 0 && lines[limit - 1].isEmpty()) {
            limit--;
        }

        List<String> output = new ArrayList<>(limit);
        List<String> oursLines = new ArrayList<>();
        List<String> theirsLines = new ArrayList<>();

        final int stateNormal = 0;
        final int stateOurs = 1;
        final int stateBase = 2;
        final int stateTheirs = 3;
        int state = stateNormal;
        List<String> rawBlockLines = new ArrayList<>();

        for (int i = 0; i < limit; i++) {
            String line = lines[i];
            if (state == stateNormal) {
                if (line.startsWith("<<<<<<<")) {
                    state = stateOurs;
                    oursLines.clear();
                    theirsLines.clear();
                    rawBlockLines.clear();
                    rawBlockLines.add(line);
                } else {
                    output.add(line);
                }
            } else if (state == stateOurs) {
                rawBlockLines.add(line);
                if (line.startsWith("|||||||")) {
                    state = stateBase;
                } else if ("=======".equals(line) || line.startsWith("======= ")) {
                    state = stateTheirs;
                } else {
                    oursLines.add(line);
                }
            } else if (state == stateBase) {
                rawBlockLines.add(line);
                if ("=======".equals(line) || line.startsWith("======= ")) {
                    state = stateTheirs;
                }
            } else {
                rawBlockLines.add(line);
                if (line.startsWith(">>>>>>>")) {
                    if (strategy == GitRepository.ConflictStrategy.OURS) {
                        output.addAll(oursLines);
                    } else if (strategy == GitRepository.ConflictStrategy.THEIRS) {
                        output.addAll(theirsLines);
                    } else {
                        output.addAll(oursLines);
                        output.addAll(theirsLines);
                    }
                    state = stateNormal;
                    rawBlockLines.clear();
                } else {
                    theirsLines.add(line);
                }
            }
        }

        if (state != stateNormal && !rawBlockLines.isEmpty()) {
            output.addAll(rawBlockLines);
        }

        if (output.isEmpty()) {
            return "";
        }
        String joined = String.join(lineEnding, output);
        return hadTrailingNewline ? joined + lineEnding : joined;
    }

    private static boolean containsConflictMarkers(@NonNull String text) {
        return text.contains("<<<<<<<") && text.contains("=======") && text.contains(">>>>>>>");
    }

    @NonNull
    private static String combineStageBlobs(@NonNull Repository repository,
                                            @Nullable DirCacheEntry oursEntry,
                                            @Nullable DirCacheEntry theirsEntry) throws Exception {
        String oursText = oursEntry != null ? readStageBlobText(repository, oursEntry) : "";
        String theirsText = theirsEntry != null ? readStageBlobText(repository, theirsEntry) : "";
        if (oursText.isEmpty()) return theirsText;
        if (theirsText.isEmpty()) return oursText;
        return oursText.endsWith("\n") ? oursText + theirsText : oursText + "\n" + theirsText;
    }

    @NonNull
    private static String readStageBlobText(@NonNull Repository repository,
                                            @NonNull DirCacheEntry entry) throws Exception {
        ObjectLoader loader = repository.open(entry.getObjectId());
        return new String(loader.getBytes(), StandardCharsets.UTF_8);
    }

    @NonNull
    private static String readRawUtf8(@NonNull File file) throws Exception {
        byte[] buffer = new byte[(int) file.length()];
        int offset = 0;
        try (FileInputStream fis = new FileInputStream(file)) {
            while (offset < buffer.length) {
                int read = fis.read(buffer, offset, buffer.length - offset);
                if (read == -1) break;
                offset += read;
            }
        }
        return new String(buffer, 0, offset, StandardCharsets.UTF_8);
    }
}
