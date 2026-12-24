package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.PlatformFileOps;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.ConflictBlock;
import com.cocode.vcode.ide.git.model.ConflictReplacement;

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
import java.util.Collections;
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

    /**
     * Scans {@code content} in a single linear pass for standard 2-way and diff3 conflict blocks.
     */
    @NonNull
    public static List<ConflictBlock> findConflictBlocks(@Nullable String content) {
        if (content == null || content.isEmpty() || !content.contains("<<<<<<<")) {
            return Collections.emptyList();
        }

        List<ConflictBlock> blocks = new ArrayList<>();
        int len = content.length();
        int lineIdx = 0;
        int pos = 0;

        int startLine = -1;
        int baseLine = -1;
        int separatorLine = -1;
        String currentLabel = "";

        while (pos <= len) {
            int nl = content.indexOf('\n', pos);
            int lineEnd = nl >= 0 ? nl : len;
            int contentEnd = (lineEnd > pos && content.charAt(lineEnd - 1) == '\r') ? lineEnd - 1 : lineEnd;
            String line = content.substring(pos, contentEnd);

            if (startLine < 0) {
                if (line.startsWith("<<<<<<<")) {
                    startLine = lineIdx;
                    baseLine = -1;
                    separatorLine = -1;
                    currentLabel = line.substring(7).trim();
                }
            } else if (separatorLine < 0) {
                if (baseLine < 0 && line.startsWith("|||||||")) {
                    baseLine = lineIdx;
                } else if ("=======".equals(line) || line.startsWith("======= ")) {
                    separatorLine = lineIdx;
                }
            } else if (line.startsWith(">>>>>>>")) {
                String incomingLabel = line.substring(7).trim();
                blocks.add(new ConflictBlock(
                        blocks.size(), startLine, baseLine, separatorLine, lineIdx, currentLabel, incomingLabel));
                startLine = -1;
                baseLine = -1;
                separatorLine = -1;
                currentLabel = "";
            }

            if (nl < 0) break;
            pos = nl + 1;
            lineIdx++;
        }
        return blocks;
    }

    /**
     * Resolves strictly the conflict block at {@code blockIndex}, preserving line endings and
     * leaving every other conflict block untouched.
     */
    @NonNull
    public static String resolveSingleConflictBlock(@NonNull String content,
                                                    int blockIndex,
                                                    @NonNull GitRepository.ConflictStrategy strategy) {
        List<ConflictBlock> blocks = findConflictBlocks(content);
        if (blockIndex < 0 || blockIndex >= blocks.size()) {
            return content;
        }
        ConflictReplacement edit = resolveConflictBlockReplacement(content, blocks.get(blockIndex), strategy);
        return content.substring(0, edit.getStartOffset())
                + edit.getReplacementText()
                + content.substring(edit.getEndOffset());
    }

    /**
     * Computes an exact character-offset replacement for a single conflict block so editors
     * can apply the resolution through their native undoable range-replace API.
     */
    @NonNull
    public static ConflictReplacement resolveConflictBlockReplacement(
            @NonNull String content,
            @NonNull ConflictBlock block,
            @NonNull GitRepository.ConflictStrategy strategy) {
        int len = content.length();
        int lineStart = 0;
        int lineIdx = 0;
        int blockStartOffset = -1;
        int blockEndOffset = -1;

        int oursEndLine = block.getBaseLine() >= 0 ? block.getBaseLine() : block.getSeparatorLine();
        StringBuilder ours = new StringBuilder();
        StringBuilder theirs = new StringBuilder();

        while (lineStart <= len) {
            int nl = content.indexOf('\n', lineStart);
            int lineEndWithBreak = nl >= 0 ? nl + 1 : len;

            if (lineIdx == block.getStartLine()) {
                blockStartOffset = lineStart;
            }
            if (lineIdx > block.getStartLine() && lineIdx < oursEndLine) {
                ours.append(content, lineStart, lineEndWithBreak);
            } else if (lineIdx > block.getSeparatorLine() && lineIdx < block.getEndLine()) {
                theirs.append(content, lineStart, lineEndWithBreak);
            }
            if (lineIdx == block.getEndLine()) {
                blockEndOffset = lineEndWithBreak;
                break;
            }

            if (nl < 0) break;
            lineStart = lineEndWithBreak;
            lineIdx++;
        }

        if (blockStartOffset < 0 || blockEndOffset < blockStartOffset) {
            return new ConflictReplacement(0, 0, "");
        }

        String replacement;
        if (strategy == GitRepository.ConflictStrategy.OURS) {
            replacement = ours.toString();
        } else if (strategy == GitRepository.ConflictStrategy.THEIRS) {
            replacement = theirs.toString();
        } else {
            replacement = ours.toString() + theirs.toString();
        }
        return new ConflictReplacement(blockStartOffset, blockEndOffset, replacement);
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
