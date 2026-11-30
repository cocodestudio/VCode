package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.vfs.VfsLifecycleHooks;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Central orchestrator and SPI registry for code diagnostics and linting across all supported languages.
 */
public class DiagnosticEngine {

    @FunctionalInterface
    public interface SyntacticLinterPort {
        @NonNull
        List<Problem> lint(@Nullable File file, @NonNull String text, @Nullable FileType type);
    }

    private static final int MAX_PROBLEMS = 60;
    private static final List<DiagnosticProvider> providers = new CopyOnWriteArrayList<>();
    private static volatile SyntacticLinterPort syntacticLinter = (file, text, type) -> Collections.emptyList();
    private static final DiagnosticCollector laneCollector = new DiagnosticCollector();

    /**
     * Separate fast-lane (100 ms syntactic) and slow-lane (300 ms semantic) diagnostic caches
     * keyed by normalized URI so neither pass clears results produced by the other.
     */
    public static final ConcurrentHashMap<String, List<Problem>> fastLaneCache = laneCollector.getFastLaneCache();
    public static final ConcurrentHashMap<String, List<Problem>> slowLaneCache = laneCollector.getSlowLaneCache();

    static {
        VfsLifecycleHooks.register(new VfsLifecycleHooks.Listener() {
            @Override
            public void onClearDiagnosticCache(@NonNull String uriOrKey) {
                clearLaneCache(uriOrKey);
            }
        });
    }

    public static DiagnosticCollector getLaneCollector() {
        return laneCollector;
    }

    public static List<Problem> updateFastLane(String uri, List<Problem> fastProblems, CancellationToken token) {
        return laneCollector.updateFastLane(uri, fastProblems, token);
    }

    public static List<Problem> updateFastLane(String uri, List<Problem> fastProblems) {
        return laneCollector.updateFastLane(uri, fastProblems, null);
    }

    public static List<Problem> updateSlowLane(String uri, List<Problem> slowProblems, CancellationToken token) {
        return laneCollector.updateSlowLane(uri, slowProblems, token);
    }

    public static List<Problem> updateSlowLane(String uri, List<Problem> slowProblems) {
        return laneCollector.updateSlowLane(uri, slowProblems, null);
    }

    public static List<Problem> updateFastLaneDiagnostics(String uri, File fallbackFile, List<Diagnostic> fastDiagnostics, CancellationToken token) {
        return laneCollector.updateFastLaneDiagnostics(uri, fallbackFile, fastDiagnostics, token);
    }

    public static List<Problem> updateFastLaneDiagnostics(String uri, File fallbackFile, List<Diagnostic> fastDiagnostics) {
        return laneCollector.updateFastLaneDiagnostics(uri, fallbackFile, fastDiagnostics, null);
    }

    public static List<Problem> updateSlowLaneDiagnostics(String uri, File fallbackFile, List<Diagnostic> slowDiagnostics, CancellationToken token) {
        return laneCollector.updateSlowLaneDiagnostics(uri, fallbackFile, slowDiagnostics, token);
    }

    public static List<Problem> updateSlowLaneDiagnostics(String uri, File fallbackFile, List<Diagnostic> slowDiagnostics) {
        return laneCollector.updateSlowLaneDiagnostics(uri, fallbackFile, slowDiagnostics, null);
    }

    public static List<Problem> getMergedProblems(String uri) {
        return laneCollector.getMergedProblems(uri);
    }

    public static void clearLaneCache(String uri) {
        laneCollector.clearUri(uri);
    }

    public static void clearAllLaneCaches() {
        laneCollector.clearLanes();
    }

    /**
     * Shifts cached problems across fast and slow lanes on buffer edits to prevent
     * line drift while waiting for debounced diagnostic passes.
     */
    public static void shiftCachedProblemsOnEdit(String uri, int startLine1Based, int startCol1Based, int lineDelta, int colDelta) {
        laneCollector.shiftCachedProblems(uri, startLine1Based, startCol1Based, lineDelta, colDelta);
    }

    public static void setSyntacticLinter(@Nullable SyntacticLinterPort linter) {
        syntacticLinter = linter != null ? linter : (file, text, type) -> Collections.emptyList();
    }

    /**
     * Registers a new diagnostic provider (e.g. from an extension, ESLint, or custom linter).
     */
    public static void registerProvider(DiagnosticProvider provider) {
        if (provider != null && !providers.contains(provider)) {
            providers.add(provider);
        }
    }

    /**
     * Unregisters a diagnostic provider.
     */
    public static void unregisterProvider(DiagnosticProvider provider) {
        if (provider != null) {
            providers.remove(provider);
        }
    }

    public static List<DiagnosticProvider> getProviders() {
        LanguageHub.getInstance().initializeDefaults();
        return Collections.unmodifiableList(providers);
    }

    /**
     * Tier 1: Fast syntactic checks executed immediately during active typing (<5ms).
     * Delegates to registered language-pack syntactic analyzers.
     */
    public static List<Problem> runSyntacticLint(File file, String text, FileType type) {
        LanguageHub.getInstance().initializeDefaults();
        if (text == null || text.isEmpty()) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(syntacticLinter.lint(file, text, type));
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    /**
     * Tier 2: Semantic checks executed after a typing pause (e.g. 400ms idle).
     * Executes all applicable registered {@link DiagnosticProvider} instances.
     */
    public static List<Problem> runSemanticLint(File file, String text, FileType type, WorkspaceIndex index) {
        return runSemanticLint(file, text, type, index, null);
    }

    /**
     * Tier 2: Semantic checks executed after a typing pause with cooperative cancellation.
     */
    public static List<Problem> runSemanticLint(File file, String text, FileType type, WorkspaceIndex index, CancellationToken token) {
        if (text == null || text.isEmpty()) return new ArrayList<>();
        if (token != null && token.isCancelled()) return new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        String path = file != null ? file.getAbsolutePath() : null;

        LanguageHub.getInstance().initializeDefaults();
        for (DiagnosticProvider provider : providers) {
            if (token != null && token.isCancelled()) break;
            try {
                if (provider.canLint(type, path)) {
                    List<Problem> results = provider.lint(file, text, type, index, token);
                    if (results != null) {
                        problems.addAll(results);
                    }
                }
            } catch (Throwable e) {
                if (token != null && token.isCancelled()) break;
                problems.add(new Problem(file, 1, 1, 1,
                        "Internal Linter Error (" + provider.getId() + "): " + e.getMessage(),
                        Problem.Severity.ERROR));
            }
        }

        return problems;
    }

    public static List<Problem> analyze(File file, String text, FileType type) {
        return analyze(file, text, type, null, null);
    }

    public static List<Problem> analyze(File file, String text, FileType type, WorkspaceIndex index) {
        return analyze(file, text, type, index, null);
    }

    public static List<Problem> analyze(File file, String text, FileType type, CancellationToken token) {
        return analyze(file, text, type, null, token);
    }

    public static List<Problem> analyze(File file, String text, FileType type, WorkspaceIndex index, CancellationToken token) {
        if (text == null || text.isEmpty()) return new ArrayList<>();
        if (token != null && token.isCancelled()) return new ArrayList<>();

        List<Problem> problems = new ArrayList<>();
        problems.addAll(runSyntacticLint(file, text, type));
        if (token != null && token.isCancelled()) return problems;
        problems.addAll(runSemanticLint(file, text, type, index, token));

        return deduplicateAndSort(file, problems);
    }

    public static List<Problem> deduplicateAndSort(File file, List<Problem> problems) {
        problems = deduplicate(problems);

        problems.sort(Comparator
                .comparingInt((Problem p) -> p.getSeverity().ordinal())
                .thenComparingInt(Problem::getLine)
                .thenComparingInt(Problem::getColumn));

        if (problems.size() > MAX_PROBLEMS) {
            int total = problems.size();
            problems = new ArrayList<>(problems.subList(0, MAX_PROBLEMS));
            problems.add(new Problem(file, 0, 0, 1,
                    (total - MAX_PROBLEMS) + " more issues not shown — fix current errors first",
                    Problem.Severity.INFO));
        }

        return problems;
    }

    private static List<Problem> deduplicate(List<Problem> problems) {
        if (problems == null || problems.isEmpty()) {
            return new ArrayList<>();
        }
        Map<String, Problem> byKey = new LinkedHashMap<>();
        for (Problem p : problems) {
            if (p == null) continue;
            String key = p.getLine() + ":" + p.getColumn() + ":" + p.getMessage();
            Problem existing = byKey.get(key);
            if (existing == null || hasRicherMetadata(p, existing)) {
                byKey.put(key, p);
            }
        }
        return new ArrayList<>(byKey.values());
    }

    private static boolean hasRicherMetadata(Problem candidate, Problem existing) {
        if (existing.getData() == null && candidate.getData() != null) {
            return true;
        }
        if ((existing.getCustomQuickFixes() == null || existing.getCustomQuickFixes().isEmpty())
                && candidate.getCustomQuickFixes() != null && !candidate.getCustomQuickFixes().isEmpty()) {
            return true;
        }
        return (existing.getCode() == null || existing.getCode().isEmpty())
                && candidate.getCode() != null && !candidate.getCode().isEmpty();
    }
}
