package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.UriNormalizer;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.DocumentStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe accumulator and two-lane problem cache for diagnostic passes.
 * Keeps fast-lane (syntactic) and slow-lane (semantic) results isolated per URI so
 * neither lane clears the other while typing.
 */
public final class DiagnosticCollector {

    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private final List<Problem> problems = new ArrayList<>();

    private final ConcurrentHashMap<String, List<Problem>> fastLaneCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<Problem>> slowLaneCache = new ConcurrentHashMap<>();
    private final Object laneLock = new Object();

    public synchronized void report(@NonNull Diagnostic diagnostic) {
        if (diagnostic != null) {
            diagnostics.add(diagnostic);
        }
    }

    public synchronized void report(@NonNull Problem problem) {
        if (problem != null) {
            problems.add(problem);
            diagnostics.add(toDiagnostic(problem));
        }
    }

    public synchronized void reportAll(@NonNull List<Diagnostic> items) {
        if (items != null) {
            diagnostics.addAll(items);
        }
    }

    @NonNull
    public synchronized List<Diagnostic> getDiagnostics() {
        return Collections.unmodifiableList(new ArrayList<>(diagnostics));
    }

    @NonNull
    public synchronized List<Problem> getProblems(@Nullable File fallbackFile) {
        if (!problems.isEmpty()) {
            return Collections.unmodifiableList(new ArrayList<>(problems));
        }
        return toProblems(diagnostics, fallbackFile);
    }

    /**
     * Updates the fast-lane cache slot for {@code uri} and immediately returns the merged
     * view combining fast-lane and slow-lane problems for that URI.
     */
    @NonNull
    public List<Problem> updateFastLane(@Nullable String uri,
                                        @Nullable List<Problem> fastProblems,
                                        @Nullable CancellationToken token) {
        String key = normalizeUriKey(uri);
        if (key == null) {
            return Collections.emptyList();
        }
        List<Problem> snapshot = snapshotList(fastProblems);
        synchronized (laneLock) {
            File fallbackFile = extractFallbackFile(snapshot, key);
            if (token != null && token.isCancelled()) {
                return mergeLocked(key, fallbackFile);
            }
            fastLaneCache.put(key, snapshot);
            return mergeLocked(key, fallbackFile);
        }
    }

    @NonNull
    public List<Problem> updateFastLane(@Nullable String uri, @Nullable List<Problem> fastProblems) {
        return updateFastLane(uri, fastProblems, null);
    }

    /**
     * Updates the slow-lane cache slot for {@code uri} and immediately returns the merged
     * view combining fast-lane and slow-lane problems without discarding fast-lane errors.
     */
    @NonNull
    public List<Problem> updateSlowLane(@Nullable String uri,
                                        @Nullable List<Problem> slowProblems,
                                        @Nullable CancellationToken token) {
        String key = normalizeUriKey(uri);
        if (key == null) {
            return Collections.emptyList();
        }
        List<Problem> snapshot = snapshotList(slowProblems);
        synchronized (laneLock) {
            File fallbackFile = extractFallbackFile(snapshot, key);
            if (token != null && token.isCancelled()) {
                return mergeLocked(key, fallbackFile);
            }
            slowLaneCache.put(key, snapshot);
            return mergeLocked(key, fallbackFile);
        }
    }

    @NonNull
    public List<Problem> updateSlowLane(@Nullable String uri, @Nullable List<Problem> slowProblems) {
        return updateSlowLane(uri, slowProblems, null);
    }

    /**
     * Converts fast-lane LSP diagnostics into {@link Problem} entries and updates the fast slot.
     */
    @NonNull
    public List<Problem> updateFastLaneDiagnostics(@Nullable String uri,
                                                   @Nullable File fallbackFile,
                                                   @Nullable List<Diagnostic> fastDiagnostics,
                                                   @Nullable CancellationToken token) {
        File resolved = fallbackFile != null ? fallbackFile : fileFromUri(uri);
        return updateFastLane(uri, toProblems(fastDiagnostics, resolved), token);
    }

    @NonNull
    public List<Problem> updateFastLaneDiagnostics(@Nullable String uri,
                                                   @Nullable File fallbackFile,
                                                   @Nullable List<Diagnostic> fastDiagnostics) {
        return updateFastLaneDiagnostics(uri, fallbackFile, fastDiagnostics, null);
    }

    /**
     * Converts slow-lane LSP diagnostics into {@link Problem} entries and updates the slow slot.
     */
    @NonNull
    public List<Problem> updateSlowLaneDiagnostics(@Nullable String uri,
                                                   @Nullable File fallbackFile,
                                                   @Nullable List<Diagnostic> slowDiagnostics,
                                                   @Nullable CancellationToken token) {
        File resolved = fallbackFile != null ? fallbackFile : fileFromUri(uri);
        return updateSlowLane(uri, toProblems(slowDiagnostics, resolved), token);
    }

    @NonNull
    public List<Problem> updateSlowLaneDiagnostics(@Nullable String uri,
                                                   @Nullable File fallbackFile,
                                                   @Nullable List<Diagnostic> slowDiagnostics) {
        return updateSlowLaneDiagnostics(uri, fallbackFile, slowDiagnostics, null);
    }

    /**
     * Returns an immutable merged snapshot of fast-lane and slow-lane problems for {@code uri}.
     */
    @NonNull
    public List<Problem> getMergedProblems(@Nullable String uri) {
        String key = normalizeUriKey(uri);
        if (key == null) {
            return Collections.emptyList();
        }
        synchronized (laneLock) {
            return mergeLocked(key, fileFromUri(key));
        }
    }

    @NonNull
    public ConcurrentHashMap<String, List<Problem>> getFastLaneCache() {
        return fastLaneCache;
    }

    @NonNull
    public ConcurrentHashMap<String, List<Problem>> getSlowLaneCache() {
        return slowLaneCache;
    }

    public void clearUri(@Nullable String uri) {
        String key = normalizeUriKey(uri);
        if (key == null) return;
        synchronized (laneLock) {
            fastLaneCache.remove(key);
            slowLaneCache.remove(key);
            fastLaneCache.keySet().removeIf(k -> DocumentStore.isSameOrChildPath(k, key));
            slowLaneCache.keySet().removeIf(k -> DocumentStore.isSameOrChildPath(k, key));
        }
    }

    public void clearLanes() {
        synchronized (laneLock) {
            fastLaneCache.clear();
            slowLaneCache.clear();
        }
    }

    /**
     * Shifts cached problems in both slow and fast lanes across buffer edits.
     * Adjusts line and column numbers in place, and removes stale problems whose ranges
     * are deleted so invalid squiggles do not linger during the slow-lane debounce window.
     */
    public void shiftCachedProblems(@Nullable String uri, int startLine1Based, int startCol1Based, int lineDelta, int colDelta) {
        String key = normalizeUriKey(uri);
        if (key == null) return;
        synchronized (laneLock) {
            shiftLaneListLocked(slowLaneCache, key, startLine1Based, startCol1Based, lineDelta, colDelta);
            shiftLaneListLocked(fastLaneCache, key, startLine1Based, startCol1Based, lineDelta, colDelta);
        }
    }

    /**
     * Static utility entry point to shift cached problems in both lanes on buffer mutations.
     */
    public static void shiftCachedProblemsOnEdit(String uri, int startLine1Based, int startCol1Based, int lineDelta, int colDelta) {
        DiagnosticEngine.getLaneCollector().shiftCachedProblems(uri, startLine1Based, startCol1Based, lineDelta, colDelta);
    }

    private void shiftLaneListLocked(@NonNull ConcurrentHashMap<String, List<Problem>> cache,
                                     @NonNull String key,
                                     int startLine1Based,
                                     int startCol1Based,
                                     int lineDelta,
                                     int colDelta) {
        List<Problem> list = cache.get(key);
        if (list == null || list.isEmpty()) {
            return;
        }

        boolean isDeletion = lineDelta < 0 || (lineDelta == 0 && colDelta < 0);
        int endLine1Based = startLine1Based - lineDelta;
        int endCol1Based = startCol1Based - colDelta;

        List<Problem> updated = new ArrayList<>(list.size());
        for (Problem problem : list) {
            if (problem == null) continue;

            int pLine = problem.getLine();
            int pCol = problem.getColumn();
            int pLen = Math.max(1, problem.getLength());

            if (isDeletion) {
                if (lineDelta == 0) {
                    if (pLine == startLine1Based) {
                        int delStart = startCol1Based;
                        int delEnd = startCol1Based - colDelta;
                        int probStart = pCol;
                        int probEnd = pCol + pLen;
                        if (delStart < probEnd && delEnd > probStart) {
                            // Deletion spans directly across this problem's range; drop it immediately
                            continue;
                        }
                        if (pCol >= delEnd) {
                            problem.setColumn(Math.max(1, pCol + colDelta));
                            problem.setCachedPath(null);
                        }
                    }
                } else {
                    // Multiline deletion (lineDelta < 0)
                    if (pLine > startLine1Based && pLine < endLine1Based) {
                        // Deletion spans across entire line containing the problem; drop
                        continue;
                    }
                    if (pLine == startLine1Based) {
                        if (pCol + pLen > startCol1Based) {
                            // Deletion spans across problem from start column to line end; drop
                            continue;
                        }
                    } else if (pLine == endLine1Based) {
                        if (pCol < endCol1Based) {
                            // Deletion spans across problem from line start to end column; drop
                            continue;
                        }
                        // Problem is on or after endCol1Based; text survives and moves to startLine1Based
                        problem.setLine(startLine1Based);
                        problem.setColumn(Math.max(1, pCol + colDelta));
                        problem.setCachedPath(null);
                    } else if (pLine > endLine1Based) {
                        // Lines below multiline deletion shift up by lineDelta (< 0)
                        problem.setLine(pLine + lineDelta);
                        problem.setCachedPath(null);
                    }
                }
            } else {
                // Insertion or non-deletion edit
                if (pLine > startLine1Based && lineDelta != 0) {
                    problem.setLine(pLine + lineDelta);
                    problem.setCachedPath(null);
                } else if (pLine == startLine1Based) {
                    int pEnd = pCol + pLen;
                    if ((colDelta != 0 || lineDelta != 0) && startCol1Based > pCol && startCol1Based <= pEnd) {
                        // Interior or boundary edit inside problem span; evict so stale squiggle disappears
                        continue;
                    }
                    if (pCol >= startCol1Based) {
                        problem.setLine(pLine + lineDelta);
                        problem.setColumn(Math.max(1, pCol + colDelta));
                        problem.setCachedPath(null);
                    }
                }
            }
            updated.add(problem);
        }
        cache.put(key, updated.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(updated));
    }

    @NonNull
    public static List<Problem> toProblems(@Nullable List<Diagnostic> items, @Nullable File fallbackFile) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        List<Problem> result = new ArrayList<>(items.size());
        for (Diagnostic d : items) {
            if (d != null) {
                result.add(toProblem(d, fallbackFile));
            }
        }
        return Collections.unmodifiableList(result);
    }

    @NonNull
    public static Problem toProblem(@NonNull Diagnostic d, @Nullable File fallbackFile) {
        int line = (d.range != null && d.range.start != null) ? d.range.start.line + 1 : 1;
        int col = (d.range != null && d.range.start != null) ? d.range.start.character + 1 : 1;
        int len = 1;
        if (d.range != null && d.range.start != null && d.range.end != null) {
            len = Math.max(1, d.range.end.character - d.range.start.character);
        }
        Problem.Severity sev = Problem.Severity.WARNING;
        if (d.severity == DiagnosticSeverity.ERROR) {
            sev = Problem.Severity.ERROR;
        } else if (d.severity == DiagnosticSeverity.INFORMATION) {
            sev = Problem.Severity.INFO;
        }
        return new Problem(fallbackFile, line, col, len, d.message, sev, d.code, d.data);
    }

    @NonNull
    public static List<Diagnostic> toDiagnostics(@Nullable List<Problem> items) {
        if (items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        List<Diagnostic> result = new ArrayList<>(items.size());
        for (Problem p : items) {
            if (p != null) {
                result.add(toDiagnostic(p));
            }
        }
        return Collections.unmodifiableList(result);
    }

    @NonNull
    public static Diagnostic toDiagnostic(@NonNull Problem problem) {
        int line0 = Math.max(0, problem.getLine() - 1);
        int col0 = Math.max(0, problem.getColumn() - 1);
        int len = Math.max(1, problem.getLength());
        LspRange range = new LspRange(
                new LspPosition(line0, col0),
                new LspPosition(line0, col0 + len)
        );
        DiagnosticSeverity sev = mapProblemSeverity(problem.getSeverity());
        String codeStr = problem.getCode() != null ? problem.getCode() : "";
        return new Diagnostic(range, sev, codeStr, "diagnostic", problem.getMessage(), null, problem.getData());
    }

    @Nullable
    public static String normalizeUriKey(@Nullable String uri) {
        if (uri == null || uri.isEmpty()) {
            return null;
        }
        String normalized = UriNormalizer.normalize(uri);
        return (normalized != null && !normalized.isEmpty()) ? normalized : uri;
    }

    @NonNull
    private List<Problem> mergeLocked(@NonNull String key, @Nullable File fallbackFile) {
        List<Problem> fast = fastLaneCache.get(key);
        List<Problem> slow = slowLaneCache.get(key);
        if ((fast == null || fast.isEmpty()) && (slow == null || slow.isEmpty())) {
            return Collections.emptyList();
        }
        int capacity = (fast != null ? fast.size() : 0) + (slow != null ? slow.size() : 0);
        List<Problem> combined = new ArrayList<>(capacity);
        if (fast != null) {
            combined.addAll(fast);
        }
        if (slow != null) {
            combined.addAll(slow);
        }
        File targetFile = fallbackFile;
        if (targetFile == null && !combined.isEmpty()) {
            targetFile = combined.get(0).getFile();
        }
        List<Problem> merged = DiagnosticEngine.deduplicateAndSort(targetFile, combined);
        return Collections.unmodifiableList(merged);
    }

    @NonNull
    private static List<Problem> snapshotList(@Nullable List<Problem> problems) {
        if (problems == null || problems.isEmpty()) {
            return Collections.emptyList();
        }
        List<Problem> copy = new ArrayList<>(problems.size());
        for (Problem p : problems) {
            if (p != null) {
                copy.add(p);
            }
        }
        return copy.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(copy);
    }

    @Nullable
    private static File extractFallbackFile(@NonNull List<Problem> snapshot, @NonNull String normalizedKey) {
        for (Problem p : snapshot) {
            if (p.getFile() != null) {
                return p.getFile();
            }
        }
        return fileFromUri(normalizedKey);
    }

    @Nullable
    private static File fileFromUri(@Nullable String uri) {
        String key = normalizeUriKey(uri);
        return key != null ? new File(key) : null;
    }

    public synchronized int size() {
        return diagnostics.size();
    }

    public synchronized boolean isEmpty() {
        return diagnostics.isEmpty() && problems.isEmpty();
    }

    public synchronized void clear() {
        diagnostics.clear();
        problems.clear();
    }

    private static DiagnosticSeverity mapProblemSeverity(@Nullable Problem.Severity severity) {
        if (severity == null) return DiagnosticSeverity.INFORMATION;
        switch (severity) {
            case ERROR: return DiagnosticSeverity.ERROR;
            case WARNING: return DiagnosticSeverity.WARNING;
            case INFO: return DiagnosticSeverity.INFORMATION;
            default: return DiagnosticSeverity.INFORMATION;
        }
    }
}
