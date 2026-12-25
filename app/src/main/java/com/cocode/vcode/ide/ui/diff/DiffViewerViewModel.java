package com.cocode.vcode.ide.ui.diff;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.cocode.vcode.ide.R;
import com.cocode.vcode.ide.git.core.GitRepository;
import com.cocode.vcode.ide.git.core.GitWorkspaceSyncHelper;
import com.cocode.vcode.ide.utils.ExecutorProvider;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DiffViewerViewModel loads Git diffs asynchronously and precomputes unified diff lines
 * along with bounded word-level LCS delta highlights off the UI thread.
 */
public class DiffViewerViewModel extends AndroidViewModel {

    /**
     * Upper line-length bound for word/character-level LCS delta computation.
     * Modified lines exceeding this threshold skip LCS completely to avoid quadratic DP freezes
     * and out-of-memory failures on minified assets (e.g. bundled JS/CSS).
     */
    public static final int MAX_WORD_DIFF_LINE_LENGTH = 500;
    private static final Pattern HUNK_HEADER_PATTERN =
            Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@");

    public enum DiffLineType {
        FILE_HEADER,
        HUNK_HEADER,
        CONTEXT,
        ADDED,
        REMOVED,
        META
    }

    /**
     * Half-open character range [start, end) relative to a diff line body (without leading +/-).
     */
    public static final class DiffRange {
        public final int start;
        public final int end;

        public DiffRange(int start, int end) {
            this.start = start;
            this.end = end;
        }
    }

    /**
     * Result of computing word-level delta ranges for a modified old/new line pair.
     */
    public static final class WordDiffResult {
        @NonNull
        public final List<DiffRange> oldRanges;
        @NonNull
        public final List<DiffRange> newRanges;
        public final boolean lcsBypassed;

        public WordDiffResult(@NonNull List<DiffRange> oldRanges,
                              @NonNull List<DiffRange> newRanges,
                              boolean lcsBypassed) {
            this.oldRanges = oldRanges;
            this.newRanges = newRanges;
            this.lcsBypassed = lcsBypassed;
        }
    }

    /**
     * Pre-parsed unified diff line ready for UI rendering.
     */
    public static final class DiffLineItem {
        @NonNull
        public final DiffLineType type;
        @NonNull
        public final String rawLine;
        @NonNull
        public final List<DiffRange> wordHighlights;
        public final int oldLineNumber;
        public final int newLineNumber;

        public DiffLineItem(@NonNull DiffLineType type,
                            @NonNull String rawLine,
                            @NonNull List<DiffRange> wordHighlights) {
            this(type, rawLine, wordHighlights, -1, -1);
        }

        public DiffLineItem(@NonNull DiffLineType type,
                            @NonNull String rawLine,
                            @NonNull List<DiffRange> wordHighlights,
                            int oldLineNumber,
                            int newLineNumber) {
            this.type = type;
            this.rawLine = rawLine;
            this.wordHighlights = wordHighlights;
            this.oldLineNumber = oldLineNumber;
            this.newLineNumber = newLineNumber;
        }
    }

    /**
     * Parsed unified diff payload computed on a worker thread.
     */
    public static final class DiffRenderData {
        @NonNull
        public final List<DiffLineItem> lines;
        public final int additions;
        public final int deletions;
        public final boolean isBinary;
        public final boolean isTruncated;
        @NonNull
        public final List<Integer> hunkIndices;

        public DiffRenderData(@NonNull List<DiffLineItem> lines, int additions, int deletions) {
            this(lines, additions, deletions, false, false, Collections.emptyList());
        }

        public DiffRenderData(@NonNull List<DiffLineItem> lines,
                              int additions,
                              int deletions,
                              boolean isBinary,
                              boolean isTruncated,
                              @NonNull List<Integer> hunkIndices) {
            this.lines = lines;
            this.additions = additions;
            this.deletions = deletions;
            this.isBinary = isBinary;
            this.isTruncated = isTruncated;
            this.hunkIndices = hunkIndices;
        }

        public boolean isEmpty() {
            return lines.isEmpty() && !isBinary;
        }
    }

    private final GitRepository repository;
    private final MutableLiveData<String> diffContent = new MutableLiveData<>();
    private final MutableLiveData<DiffRenderData> diffRenderData = new MutableLiveData<>();
    private final MutableLiveData<Boolean> isBinaryFile = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> isTruncated = new MutableLiveData<>(false);
    private final MutableLiveData<Integer> addedLineCount = new MutableLiveData<>(0);
    private final MutableLiveData<Integer> deletedLineCount = new MutableLiveData<>(0);
    private final MutableLiveData<Boolean> isLoading = new MutableLiveData<>(false);
    private final MutableLiveData<String> errorMessage = new MutableLiveData<>(null);
    private final MutableLiveData<Boolean> hunkMutated = new MutableLiveData<>(false);

    public DiffViewerViewModel(@NonNull Application application) {
        super(application);
        this.repository = new GitRepository();
    }

    public LiveData<String> getDiffContent() {
        return diffContent;
    }

    public LiveData<DiffRenderData> getDiffRenderData() {
        return diffRenderData;
    }

    public LiveData<Boolean> getIsBinaryFile() {
        return isBinaryFile;
    }

    public LiveData<Boolean> getIsTruncated() {
        return isTruncated;
    }

    public LiveData<Integer> getAddedLineCount() {
        return addedLineCount;
    }

    public LiveData<Integer> getDeletedLineCount() {
        return deletedLineCount;
    }

    public LiveData<Boolean> getIsLoading() {
        return isLoading;
    }

    public LiveData<String> getErrorMessage() {
        return errorMessage;
    }

    public LiveData<Boolean> getHunkMutated() {
        return hunkMutated;
    }

    public void stageHunk(String projectPath, String filePath, int hunkIndex, boolean reloadStaged) {
        runHunkAction(projectPath, filePath, hunkIndex, reloadStaged, HunkActionType.STAGE);
    }

    public void unstageHunk(String projectPath, String filePath, int hunkIndex, boolean reloadStaged) {
        runHunkAction(projectPath, filePath, hunkIndex, reloadStaged, HunkActionType.UNSTAGE);
    }

    public void discardHunk(String projectPath, String filePath, int hunkIndex, boolean reloadStaged) {
        runHunkAction(projectPath, filePath, hunkIndex, reloadStaged, HunkActionType.DISCARD);
    }

    private enum HunkActionType { STAGE, UNSTAGE, DISCARD }

    private void runHunkAction(String projectPath, String filePath, int hunkIndex, boolean reloadStaged, HunkActionType type) {
        if (projectPath == null || filePath == null || hunkIndex < 0) return;
        isLoading.setValue(true);
        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                File projectDir = new File(projectPath);
                repository.openRepository(projectDir);
                if (type == HunkActionType.STAGE) {
                    repository.stageHunk(filePath, hunkIndex);
                } else if (type == HunkActionType.UNSTAGE) {
                    repository.unstageHunk(filePath, hunkIndex);
                } else {
                    GitWorkspaceSyncHelper.PreMutationSnapshot pre = GitWorkspaceSyncHelper.capturePreState(repository);
                    repository.discardHunk(filePath, hunkIndex);
                    GitWorkspaceSyncHelper.syncAfterGitMutation(
                            repository,
                            projectDir,
                            pre,
                            Collections.singletonList(filePath),
                            true
                    );
                }
                String diff = repository.getFileDiff(filePath, reloadStaged);
                DiffRenderData renderData = parseUnifiedDiff(diff);
                diffRenderData.postValue(renderData);
                isBinaryFile.postValue(renderData.isBinary);
                isTruncated.postValue(renderData.isTruncated);
                addedLineCount.postValue(renderData.additions);
                deletedLineCount.postValue(renderData.deletions);
                diffContent.postValue(diff);
                hunkMutated.postValue(true);
                isLoading.postValue(false);
            } catch (Exception e) {
                errorMessage.postValue(getApplication().getString(
                        R.string.vcode_git_hunk_action_failed,
                        e.getMessage() != null ? e.getMessage() : ""));
                isLoading.postValue(false);
            }
        });
    }

    /**
     * Loads the unified diff for either a workspace modification or a specific historical commit.
     */
    public void loadDiff(String projectPath, String filePath, boolean isStaged, String commitSha) {
        loadDiff(projectPath, filePath, isStaged, commitSha, null, null);
    }

    /**
     * Loads and precomputes the unified diff for a workspace modification, commit delta,
     * or ref-to-ref branch comparison on an I/O thread.
     *
     * @param projectPath The root directory of the Git project.
     * @param filePath    The relative path of the file to diff.
     * @param isStaged    True if checking staged workspace changes.
     * @param commitSha   Commit SHA if inspecting a historical commit; null/empty otherwise.
     * @param oldRef      Baseline reference (e.g. HEAD, refs/heads/main) for ref-to-ref comparison.
     * @param newRef      Target reference (e.g. refs/remotes/origin/main) for ref-to-ref comparison.
     */
    public void loadDiff(String projectPath, String filePath, boolean isStaged, String commitSha, String oldRef, String newRef) {
        if (projectPath == null || filePath == null) {
            errorMessage.setValue(getApplication().getString(R.string.vcode_failed_to_load_diff));
            return;
        }

        isLoading.setValue(true);
        errorMessage.setValue(null);

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                repository.openRepository(new File(projectPath));
                String diff;
                if (oldRef != null && !oldRef.trim().isEmpty() && newRef != null && !newRef.trim().isEmpty()) {
                    diff = repository.getDiffBetweenRefsForFile(oldRef.trim(), newRef.trim(), filePath);
                } else if (commitSha != null && !commitSha.trim().isEmpty()) {
                    diff = repository.getCommitFileDiff(commitSha.trim(), filePath);
                } else {
                    diff = repository.getFileDiff(filePath, isStaged);
                }
                DiffRenderData renderData = parseUnifiedDiff(diff);
                diffRenderData.postValue(renderData);
                isBinaryFile.postValue(renderData.isBinary);
                isTruncated.postValue(renderData.isTruncated);
                addedLineCount.postValue(renderData.additions);
                deletedLineCount.postValue(renderData.deletions);
                diffContent.postValue(diff);
                isLoading.postValue(false);
            } catch (Exception e) {
                errorMessage.postValue(getApplication().getString(R.string.vcode_failed_to_load_diff));
                isLoading.postValue(false);
            }
        });
    }

    public void loadRawDiff(@Nullable String rawDiff) {
        isLoading.setValue(true);
        errorMessage.setValue(null);
        ExecutorProvider.getInstance().runOnIo(() -> {
            DiffRenderData renderData = parseUnifiedDiff(rawDiff != null ? rawDiff : "");
            diffRenderData.postValue(renderData);
            isBinaryFile.postValue(renderData.isBinary);
            isTruncated.postValue(renderData.isTruncated);
            addedLineCount.postValue(renderData.additions);
            deletedLineCount.postValue(renderData.deletions);
            diffContent.postValue(rawDiff != null ? rawDiff : "");
            isLoading.postValue(false);
        });
    }

    public void loadStashDiff(String projectPath, int stashIndex) {
        if (projectPath == null || stashIndex < 0) {
            errorMessage.setValue(getApplication().getString(R.string.vcode_failed_to_load_diff));
            return;
        }

        isLoading.setValue(true);
        errorMessage.setValue(null);

        ExecutorProvider.getInstance().runOnIo(() -> {
            try {
                repository.openRepository(new File(projectPath));
                String diff = repository.getStashDiff(stashIndex);
                DiffRenderData renderData = parseUnifiedDiff(diff);
                diffRenderData.postValue(renderData);
                isBinaryFile.postValue(renderData.isBinary);
                isTruncated.postValue(renderData.isTruncated);
                addedLineCount.postValue(renderData.additions);
                deletedLineCount.postValue(renderData.deletions);
                diffContent.postValue(diff);
                isLoading.postValue(false);
            } catch (Exception e) {
                errorMessage.postValue(getApplication().getString(R.string.vcode_failed_to_load_diff));
                isLoading.postValue(false);
            }
        });
    }

    /**
     * Parses raw unified diff output and calculates word-level highlight ranges for modified
     * deleted/added line pairs while bypassing LCS cleanly on oversized/minified lines.
     */
    @NonNull
    public static DiffRenderData parseUnifiedDiff(@Nullable String rawDiff) {
        if (rawDiff == null || rawDiff.trim().isEmpty()) {
            return new DiffRenderData(Collections.emptyList(), 0, 0);
        }

        if (isBinaryDiff(rawDiff)) {
            return new DiffRenderData(Collections.emptyList(), 0, 0, true, false, Collections.emptyList());
        }

        boolean truncated = rawDiff.contains(GitRepository.DIFF_TRUNCATED_MARKER.trim());
        List<String> lines = splitLinesPreservingContent(rawDiff);
        List<DiffLineItem> result = new ArrayList<>(lines.size());
        List<Integer> hunkIndices = new ArrayList<>();
        int additions = 0;
        int deletions = 0;
        int oldLine = -1;
        int newLine = -1;

        int i = 0;
        int count = lines.size();
        while (i < count) {
            String line = lines.get(i);
            if (isRemovedContentLine(line)) {
                List<String> removedBlock = new ArrayList<>();
                while (i < count && isRemovedContentLine(lines.get(i))) {
                    removedBlock.add(lines.get(i));
                    deletions++;
                    i++;
                }

                // Single-line minified bundles often omit a trailing newline, placing
                // "\ No newline at end of file" between the '-' and '+' blocks.
                List<String> midRemovedMeta = Collections.emptyList();
                if (i < count && lines.get(i).startsWith("\\")) {
                    midRemovedMeta = new ArrayList<>(1);
                    while (i < count && lines.get(i).startsWith("\\")) {
                        midRemovedMeta.add(lines.get(i));
                        i++;
                    }
                }

                List<String> addedBlock = new ArrayList<>();
                while (i < count && isAddedContentLine(lines.get(i))) {
                    addedBlock.add(lines.get(i));
                    additions++;
                    i++;
                }

                int pairedCount = Math.min(removedBlock.size(), addedBlock.size());
                List<List<DiffRange>> removedHighlights = new ArrayList<>(removedBlock.size());
                List<List<DiffRange>> addedHighlights = new ArrayList<>(addedBlock.size());
                for (int r = 0; r < removedBlock.size(); r++) {
                    removedHighlights.add(Collections.emptyList());
                }
                for (int a = 0; a < addedBlock.size(); a++) {
                    addedHighlights.add(Collections.emptyList());
                }

                for (int k = 0; k < pairedCount; k++) {
                    String oldBody = removedBlock.get(k).substring(1);
                    String newBody = addedBlock.get(k).substring(1);
                    WordDiffResult wordDiff = computeWordDelta(oldBody, newBody);
                    removedHighlights.set(k, wordDiff.oldRanges);
                    addedHighlights.set(k, wordDiff.newRanges);
                }

                for (int r = 0; r < removedBlock.size(); r++) {
                    int ln = oldLine > 0 ? oldLine++ : -1;
                    result.add(new DiffLineItem(DiffLineType.REMOVED, removedBlock.get(r), removedHighlights.get(r), ln, -1));
                }
                for (int m = 0; m < midRemovedMeta.size(); m++) {
                    result.add(new DiffLineItem(DiffLineType.META, midRemovedMeta.get(m), Collections.emptyList()));
                }
                for (int a = 0; a < addedBlock.size(); a++) {
                    int ln = newLine > 0 ? newLine++ : -1;
                    result.add(new DiffLineItem(DiffLineType.ADDED, addedBlock.get(a), addedHighlights.get(a), -1, ln));
                }
                continue;
            }

            if (isAddedContentLine(line)) {
                additions++;
                int ln = newLine > 0 ? newLine++ : -1;
                result.add(new DiffLineItem(DiffLineType.ADDED, line, Collections.emptyList(), -1, ln));
            } else if (line.startsWith("+++") || line.startsWith("---")) {
                result.add(new DiffLineItem(DiffLineType.FILE_HEADER, line, Collections.emptyList()));
            } else if (line.startsWith("@@")) {
                if (!line.contains("Diff truncated")) {
                    hunkIndices.add(result.size());
                    Matcher m = HUNK_HEADER_PATTERN.matcher(line);
                    if (m.find()) {
                        oldLine = Integer.parseInt(m.group(1));
                        newLine = Integer.parseInt(m.group(2));
                    }
                }
                result.add(new DiffLineItem(DiffLineType.HUNK_HEADER, line, Collections.emptyList(), oldLine, newLine));
            } else if (line.startsWith("diff ") || line.startsWith("index ") || line.startsWith("\\")) {
                result.add(new DiffLineItem(DiffLineType.META, line, Collections.emptyList()));
            } else {
                int ol = oldLine > 0 ? oldLine++ : -1;
                int nl = newLine > 0 ? newLine++ : -1;
                result.add(new DiffLineItem(DiffLineType.CONTEXT, line, Collections.emptyList(), ol, nl));
            }
            i++;
        }

        return new DiffRenderData(
                Collections.unmodifiableList(result),
                additions,
                deletions,
                false,
                truncated,
                Collections.unmodifiableList(hunkIndices)
        );
    }

    private static boolean isBinaryDiff(@NonNull String rawDiff) {
        return rawDiff.startsWith("Binary files differ")
                || rawDiff.contains("GIT binary patch")
                || (rawDiff.contains("Binary files ") && rawDiff.contains(" differ"))
                || rawDiff.indexOf('\0') >= 0;
    }

    /**
     * Computes word-level LCS highlight ranges for a modified line pair.
     * Any pair exceeding {@link #MAX_WORD_DIFF_LINE_LENGTH} characters skips LCS completely
     * and treats the entire line as a single deleted/added block.
     */
    @NonNull
    public static WordDiffResult computeWordDelta(@Nullable String rawOldLine, @Nullable String rawNewLine) {
        String oldLine = rawOldLine != null ? rawOldLine : "";
        String newLine = rawNewLine != null ? rawNewLine : "";

        // Guard against minified JS/CSS lines so quadratic DP never freezes or OOMs the app.
        if (oldLine.length() > MAX_WORD_DIFF_LINE_LENGTH || newLine.length() > MAX_WORD_DIFF_LINE_LENGTH) {
            List<DiffRange> oldBlock = oldLine.isEmpty()
                    ? Collections.emptyList()
                    : Collections.singletonList(new DiffRange(0, oldLine.length()));
            List<DiffRange> newBlock = newLine.isEmpty()
                    ? Collections.emptyList()
                    : Collections.singletonList(new DiffRange(0, newLine.length()));
            return new WordDiffResult(oldBlock, newBlock, true);
        }

        if (oldLine.equals(newLine)) {
            return new WordDiffResult(Collections.emptyList(), Collections.emptyList(), false);
        }

        if (oldLine.isEmpty() || newLine.isEmpty()) {
            List<DiffRange> oldBlock = oldLine.isEmpty()
                    ? Collections.emptyList()
                    : Collections.singletonList(new DiffRange(0, oldLine.length()));
            List<DiffRange> newBlock = newLine.isEmpty()
                    ? Collections.emptyList()
                    : Collections.singletonList(new DiffRange(0, newLine.length()));
            return new WordDiffResult(oldBlock, newBlock, false);
        }

        List<DiffRange> oldTokens = tokenizeLine(oldLine);
        List<DiffRange> newTokens = tokenizeLine(newLine);

        int oldCount = oldTokens.size();
        int newCount = newTokens.size();

        int prefix = 0;
        int minCount = Math.min(oldCount, newCount);
        while (prefix < minCount && tokenEquals(oldLine, oldTokens.get(prefix), newLine, newTokens.get(prefix))) {
            prefix++;
        }

        int suffix = 0;
        int remainingMin = minCount - prefix;
        while (suffix < remainingMin && tokenEquals(
                oldLine, oldTokens.get(oldCount - 1 - suffix),
                newLine, newTokens.get(newCount - 1 - suffix))) {
            suffix++;
        }

        int oldMidLen = oldCount - prefix - suffix;
        int newMidLen = newCount - prefix - suffix;

        boolean[] oldMatchedMid = new boolean[oldMidLen];
        boolean[] newMatchedMid = new boolean[newMidLen];

        if (oldMidLen > 0 && newMidLen > 0) {
            int[][] lcs = new int[oldMidLen + 1][newMidLen + 1];
            for (int r = oldMidLen - 1; r >= 0; r--) {
                DiffRange ot = oldTokens.get(prefix + r);
                for (int c = newMidLen - 1; c >= 0; c--) {
                    DiffRange nt = newTokens.get(prefix + c);
                    if (tokenEquals(oldLine, ot, newLine, nt)) {
                        lcs[r][c] = lcs[r + 1][c + 1] + 1;
                    } else {
                        lcs[r][c] = Math.max(lcs[r + 1][c], lcs[r][c + 1]);
                    }
                }
            }

            int r = 0;
            int c = 0;
            while (r < oldMidLen && c < newMidLen) {
                DiffRange ot = oldTokens.get(prefix + r);
                DiffRange nt = newTokens.get(prefix + c);
                if (tokenEquals(oldLine, ot, newLine, nt)) {
                    oldMatchedMid[r] = true;
                    newMatchedMid[c] = true;
                    r++;
                    c++;
                } else if (lcs[r + 1][c] >= lcs[r][c + 1]) {
                    r++;
                } else {
                    c++;
                }
            }
        }

        List<DiffRange> oldHighlights = collectUnmatchedRanges(oldTokens, prefix, oldMidLen, oldMatchedMid);
        List<DiffRange> newHighlights = collectUnmatchedRanges(newTokens, prefix, newMidLen, newMatchedMid);
        return new WordDiffResult(oldHighlights, newHighlights, false);
    }

    private static List<DiffRange> collectUnmatchedRanges(List<DiffRange> tokens,
                                                          int prefix,
                                                          int midLen,
                                                          boolean[] matchedMid) {
        if (midLen <= 0) {
            return Collections.emptyList();
        }
        List<DiffRange> ranges = new ArrayList<>();
        int activeStart = -1;
        int activeEnd = -1;

        for (int idx = 0; idx < midLen; idx++) {
            if (!matchedMid[idx]) {
                DiffRange tok = tokens.get(prefix + idx);
                if (activeStart == -1) {
                    activeStart = tok.start;
                    activeEnd = tok.end;
                } else if (tok.start == activeEnd) {
                    activeEnd = tok.end;
                } else {
                    ranges.add(new DiffRange(activeStart, activeEnd));
                    activeStart = tok.start;
                    activeEnd = tok.end;
                }
            } else if (activeStart != -1) {
                ranges.add(new DiffRange(activeStart, activeEnd));
                activeStart = -1;
                activeEnd = -1;
            }
        }

        if (activeStart != -1) {
            ranges.add(new DiffRange(activeStart, activeEnd));
        }
        return ranges.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(ranges);
    }

    private static List<DiffRange> tokenizeLine(String line) {
        int len = line.length();
        List<DiffRange> tokens = new ArrayList<>();
        int i = 0;
        while (i < len) {
            char c = line.charAt(i);
            if (isWordChar(c)) {
                int start = i;
                i++;
                while (i < len && isWordChar(line.charAt(i))) {
                    i++;
                }
                tokens.add(new DiffRange(start, i));
            } else if (c == ' ' || c == '\t') {
                int start = i;
                i++;
                while (i < len && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
                    i++;
                }
                tokens.add(new DiffRange(start, i));
            } else {
                tokens.add(new DiffRange(i, i + 1));
                i++;
            }
        }
        return tokens;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean tokenEquals(String a, DiffRange ta, String b, DiffRange tb) {
        int lenA = ta.end - ta.start;
        int lenB = tb.end - tb.start;
        if (lenA != lenB) return false;
        return a.regionMatches(ta.start, b, tb.start, lenA);
    }

    private static boolean isRemovedContentLine(String line) {
        return line.startsWith("-") && !line.startsWith("---");
    }

    private static boolean isAddedContentLine(String line) {
        return line.startsWith("+") && !line.startsWith("+++");
    }

    private static List<String> splitLinesPreservingContent(String rawDiff) {
        List<String> lines = new ArrayList<>();
        int len = rawDiff.length();
        int start = 0;
        for (int i = 0; i < len; i++) {
            if (rawDiff.charAt(i) == '\n') {
                int end = (i > start && rawDiff.charAt(i - 1) == '\r') ? i - 1 : i;
                lines.add(rawDiff.substring(start, end));
                start = i + 1;
            }
        }
        if (start < len) {
            int end = (rawDiff.charAt(len - 1) == '\r') ? len - 1 : len;
            lines.add(rawDiff.substring(start, end));
        }
        return lines;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        if (repository != null) {
            repository.close();
        }
    }
}
