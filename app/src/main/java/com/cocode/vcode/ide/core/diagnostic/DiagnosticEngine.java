package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.language.css.CssLinter;
import com.cocode.vcode.ide.core.language.html.HtmlLinter;
import com.cocode.vcode.ide.core.language.js.JsLinter;
import com.cocode.vcode.ide.core.language.json.JsonLinter;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.NativeTreeSitterBridge;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider;
import com.cocode.vcode.ide.core.language.ts.TsLinter;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;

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
    private static final int MAX_PROBLEMS = 60;
    private static final List<DiagnosticProvider> providers = new CopyOnWriteArrayList<>();
    private static final DiagnosticCollector laneCollector = new DiagnosticCollector();

    /**
     * Separate fast-lane (100 ms syntactic) and slow-lane (300 ms semantic) diagnostic caches
     * keyed by normalized URI so neither pass clears results produced by the other.
     */
    public static final ConcurrentHashMap<String, List<Problem>> fastLaneCache = laneCollector.getFastLaneCache();
    public static final ConcurrentHashMap<String, List<Problem>> slowLaneCache = laneCollector.getSlowLaneCache();

    static {
        registerBuiltInProviders();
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

    private static void registerBuiltInProviders() {
        registerProvider(new HtmlDiagnosticProvider());
        registerProvider(new CssDiagnosticProvider());
        registerProvider(new JsDiagnosticProvider());
        registerProvider(new TsDiagnosticProvider());
        registerProvider(new MarkdownDiagnosticProvider());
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
        return Collections.unmodifiableList(providers);
    }

    /**
     * Tier 1: Fast syntactic checks executed immediately during active typing (<5ms).
     * Validates bracket nesting, JSON structure, and basic lexical errors.
     */
    public static List<Problem> runSyntacticLint(File file, String text, FileType type) {
        if (NativeTreeSitterBridge.isAvailable() && file != null) {
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireLatestCstLease(file.getAbsolutePath())) {
                if (lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L) {
                    List<Problem> cstProblems = TreeSitterDiagnosticProvider.getProblems(file, lease, text);
                    if (cstProblems != null && !cstProblems.isEmpty()) {
                        return cstProblems;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (text == null || text.isEmpty()) return new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        try {
            if (type != null && type.isTextBased()
                    && type != FileType.CSS && type != FileType.SCSS
                    && type != FileType.HTML && type != FileType.MARKDOWN) {
                problems.addAll(BracketMatcher.findMismatches(file, text));
            }
            if (type == FileType.JSON) {
                problems.addAll(JsonLinter.analyze(file, text));
            }
        } catch (Throwable ignored) {
        }
        return problems;
    }

    /**
     * Tier 2: Semantic checks executed after a typing pause (e.g. 400ms idle).
     * Executes all applicable registered {@link DiagnosticProvider} instances.
     */
    public static List<Problem> runSemanticLint(File file, String text, FileType type, ProjectIndex index) {
        return runSemanticLint(file, text, type, index, null);
    }

    /**
     * Tier 2: Semantic checks executed after a typing pause with cooperative cancellation.
     */
    public static List<Problem> runSemanticLint(File file, String text, FileType type, ProjectIndex index, com.cocode.vcode.ide.core.lsp.CancellationToken token) {
        if (text == null || text.isEmpty()) return new ArrayList<>();
        if (token != null && token.isCancelled()) return new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        String path = file != null ? file.getAbsolutePath() : null;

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

    public static List<Problem> analyze(File file, String text, FileType type, ProjectIndex index) {
        return analyze(file, text, type, index, null);
    }

    public static List<Problem> analyze(File file, String text, FileType type, com.cocode.vcode.ide.core.lsp.CancellationToken token) {
        return analyze(file, text, type, null, token);
    }

    public static List<Problem> analyze(File file, String text, FileType type, ProjectIndex index, com.cocode.vcode.ide.core.lsp.CancellationToken token) {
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

    // Built-in Diagnostic Providers

    private static class HtmlDiagnosticProvider implements DiagnosticProvider {
        @Override
        public String getId() {
            return "builtin-html-linter";
        }

        @Override
        public boolean canLint(FileType fileType, String path) {
            return fileType == FileType.HTML;
        }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, ProjectIndex index) {
            List<Problem> problems = new ArrayList<>();
            com.cocode.vcode.ide.core.language.js.ParseResult parseResult = (index != null && file != null)
                    ? index.getParseResult(file.getAbsolutePath()) : null;
            if (parseResult != null && parseResult.htmlTree != null && parseResult.htmlTokens != null) {
                problems.addAll(HtmlLinter.analyze(file, text, parseResult.htmlTree, parseResult.htmlTokens));
            } else {
                problems.addAll(HtmlLinter.analyze(file, text));
            }
            if (parseResult == null) {
                try {
                    parseResult = com.cocode.vcode.ide.core.language.html.HtmlParser.parse(text);
                } catch (Throwable ignored) {
                }
            }
            if (parseResult != null && parseResult.embeddedResults != null) {
                for (com.cocode.vcode.ide.core.language.js.ParseResult.EmbeddedResult emb : parseResult.embeddedResults) {
                    String embeddedText = text.substring(emb.startOffset, Math.min(emb.endOffset, text.length()));
                    List<Problem> sub = new ArrayList<>();

                    if (emb.result.cssTree != null) {
                        sub = CssLinter.analyze(file, embeddedText);
                    } else if (emb.result.tree != null) {
                        sub = JsLinter.analyze(file, embeddedText, index);
                    }

                    for (Problem p : sub) {
                        int pOffset = com.cocode.vcode.ide.core.diagnostic.util.LinterUtils.lineStartOffset(embeddedText, p.getLine()) + p.getColumn() - 1;
                        int absoluteOffset = emb.startOffset + pOffset;
                        int absLine = com.cocode.vcode.ide.core.diagnostic.util.LinterUtils.getLine(text, absoluteOffset);
                        int absCol = com.cocode.vcode.ide.core.diagnostic.util.LinterUtils.getColumn(text, absoluteOffset);
                        problems.add(new Problem(p.getFile(), absLine, absCol, p.getLength(), p.getMessage(), p.getSeverity(), p.getCode()));
                    }
                }
            }
            return problems;
        }
    }

    private static class CssDiagnosticProvider implements DiagnosticProvider {
        @Override
        public String getId() {
            return "builtin-css-linter";
        }

        @Override
        public boolean canLint(FileType fileType, String path) {
            return fileType == FileType.CSS || fileType == FileType.SCSS;
        }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, ProjectIndex index) {
            List<Problem> problems = new ArrayList<>();
            com.cocode.vcode.ide.core.language.js.ParseResult parseResult = (index != null && file != null)
                    ? index.getParseResult(file.getAbsolutePath()) : null;
            if (parseResult != null && parseResult.cssTree != null && parseResult.cssTokens != null) {
                problems.addAll(CssLinter.analyze(file, text, parseResult.cssTree, parseResult.cssTokens));
            } else {
                problems.addAll(CssLinter.analyze(file, text));
            }
            return problems;
        }
    }

    private static class JsDiagnosticProvider implements DiagnosticProvider {
        @Override
        public String getId() {
            return "builtin-js-linter";
        }

        @Override
        public boolean canLint(FileType fileType, String path) {
            return fileType == FileType.JAVASCRIPT;
        }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, ProjectIndex index) {
            return new ArrayList<>(JsLinter.analyze(file, text, index));
        }
    }

    private static class TsDiagnosticProvider implements DiagnosticProvider {
        @Override
        public String getId() {
            return "builtin-ts-linter";
        }

        @Override
        public boolean canLint(FileType fileType, String path) {
            return fileType == FileType.TYPESCRIPT;
        }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, ProjectIndex index) {
            return new ArrayList<>(TsLinter.analyze(file, text, index));
        }
    }

    private static class MarkdownDiagnosticProvider implements DiagnosticProvider {
        @Override
        public String getId() {
            return "builtin-markdown-linter";
        }

        @Override
        public boolean canLint(FileType fileType, String path) {
            return fileType == FileType.MARKDOWN;
        }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, ProjectIndex index) {
            return new ArrayList<>(com.cocode.vcode.ide.core.language.md.MarkdownLinter.analyze(file, text));
        }
    }
}
