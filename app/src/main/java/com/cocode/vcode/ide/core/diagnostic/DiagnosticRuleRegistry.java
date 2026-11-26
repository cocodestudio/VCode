package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Extensible registry and runner for modular diagnostic rules.
 * Supports multi-lane execution (fast syntax lane vs slow semantic lane) with cooperative
 * cancellation token enforcement between rule evaluations.
 */
public final class DiagnosticRuleRegistry {

    private static volatile DiagnosticRuleRegistry sInstance;

    private final List<DiagnosticRule> rules = new CopyOnWriteArrayList<>();

    public DiagnosticRuleRegistry() {
        registerBuiltinRules();
    }

    @NonNull
    public static DiagnosticRuleRegistry getInstance() {
        if (sInstance == null) {
            synchronized (DiagnosticRuleRegistry.class) {
                if (sInstance == null) {
                    sInstance = new DiagnosticRuleRegistry();
                }
            }
        }
        return sInstance;
    }

    private void registerBuiltinRules() {
        // Fast lane rules
        registerRule(new SyntaxErrorRule());

        // Slow lane modular rules
        registerRule(new UndeclaredVariableRule());
        registerRule(new DuplicateObjectKeyRule());
        registerRule(new UnreachableCodeRule());
        registerRule(new HtmlTagBalanceRule());
        registerRule(new CssPropertyValidationRule());
        registerRule(new MarkdownBrokenLinkRule());
    }

    /**
     * Registers a new diagnostic rule.
     */
    public void registerRule(@NonNull DiagnosticRule rule) {
        if (!rules.contains(rule)) {
            rules.add(rule);
        }
    }

    /**
     * Unregisters a diagnostic rule by its identifier.
     */
    public void unregisterRule(@NonNull String ruleId) {
        rules.removeIf(r -> r.getId().equals(ruleId));
    }

    /**
     * Returns an unmodifiable list of all registered diagnostic rules.
     */
    @NonNull
    public List<DiagnosticRule> getAllRules() {
        return Collections.unmodifiableList(rules);
    }

    /**
     * Returns rules registered for the given language ID.
     */
    @NonNull
    public List<DiagnosticRule> getRulesForLanguage(@NonNull String languageId) {
        String lang = languageId.toLowerCase(Locale.ROOT);
        List<DiagnosticRule> matched = new ArrayList<>();
        for (DiagnosticRule r : rules) {
            for (String supported : r.getSupportedLanguages()) {
                if (supported.equalsIgnoreCase(lang)) {
                    matched.add(r);
                    break;
                }
            }
        }
        return matched;
    }

    /**
     * Returns rules registered for the given language ID and diagnostic lane.
     */
    @NonNull
    public List<DiagnosticRule> getRulesForLane(@NonNull String languageId, @Nullable DiagnosticLane lane) {
        if (lane == null) {
            return getRulesForLanguage(languageId);
        }
        String lang = languageId.toLowerCase(Locale.ROOT);
        List<DiagnosticRule> matched = new ArrayList<>();
        for (DiagnosticRule r : rules) {
            if (r.getLane() != lane) continue;
            for (String supported : r.getSupportedLanguages()) {
                if (supported.equalsIgnoreCase(lang)) {
                    matched.add(r);
                    break;
                }
            }
        }
        return matched;
    }

    /**
     * Executes all rules applicable to the given language ID and diagnostic lane.
     * Polls {@code token.isCancelled()} before and after each rule pass to prevent CPU churn.
     */
    public void runRules(@NonNull String languageId,
                         @Nullable DiagnosticLane lane,
                         @NonNull VirtualFile file,
                         @NonNull ParseResult parse,
                         @NonNull DiagnosticCollector out,
                         @Nullable CancellationToken token) {
        List<DiagnosticRule> activeRules = getRulesForLane(languageId, lane);
        for (DiagnosticRule rule : activeRules) {
            if (token != null && token.isCancelled()) return;
            rule.check(file, parse, out, token);
            if (token != null && token.isCancelled()) return;
        }
    }

    /**
     * Constructs a parsed AST snapshot for the given document and language.
     */
    @NonNull
    public ParseResult parseDocument(@NonNull VirtualFile file,
                                     @NonNull String text,
                                     @NonNull String languageId) {
        return parseDocument(file, text, languageId, null);
    }

    /**
     * Constructs a parsed AST snapshot for the given document and language,
     * reusing a precomputed or cached JsSyntaxTree if available to eliminate duplicate parses.
     */
    @NonNull
    public ParseResult parseDocument(@NonNull VirtualFile file,
                                     @NonNull String text,
                                     @NonNull String languageId,
                                     @Nullable JsSyntaxTree existingTree) {
        return LanguageHub.getInstance().parseForDiagnostics(file, text, languageId, existingTree);
    }
}
