package com.cocode.vcode.ide.core.diagnostic;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.util.KnownElements;
import com.cocode.vcode.ide.core.language.css.CssLexer;
import com.cocode.vcode.ide.core.language.css.CssParser;
import com.cocode.vcode.ide.core.language.css.CssSyntaxTree;
import com.cocode.vcode.ide.core.language.css.CssTokenStream;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.lsp.CancellationToken;
import com.cocode.vcode.ide.core.lsp.index.IndexedParseState;
import com.cocode.vcode.ide.core.lsp.model.Diagnostic;
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity;
import com.cocode.vcode.ide.core.vfs.VirtualFile;

import java.util.HashMap;
import java.util.Map;

/**
 * Diagnostic rule validating CSS property declarations against standard CSS specifications
 * (via {@code css_properties.json} and {@link KnownElements#VALID_CSS_PROPERTIES}).
 * Flags unknown properties and computes fuzzy match suggestions for quick fixes.
 */
public class CssPropertyValidationRule implements DiagnosticRule {

    public static final String ID = "css-property-validation";

    @NonNull
    @Override
    public String getId() {
        return ID;
    }

    @NonNull
    @Override
    public String[] getSupportedLanguages() {
        return new String[]{"css", "scss"};
    }

    @NonNull
    @Override
    public DiagnosticLane getLane() {
        return DiagnosticLane.SLOW;
    }

    @Override
    public void check(@NonNull VirtualFile file,
                      @NonNull IndexedParseState state,
                      @NonNull DiagnosticCollector out,
                      @Nullable CancellationToken token) {
        if (!(state instanceof ParseResult)) return;
        ParseResult parse = (ParseResult) state;
        String text = parse.source;
        if (text == null || text.trim().isEmpty()) return;

        KnownElements.ensureLoaded();

        CssSyntaxTree tree = parse.cssTree;
        if (tree == null) {
            CssTokenStream stream = (parse.cssTokens != null) ? parse.cssTokens : CssLexer.tokenize(text);
            tree = CssParser.parse(stream, text);
        }
        if (tree == null) return;

        for (int i = 1; i < tree.nodeCount; i++) {
            if (token != null && token.isCancelled()) return;

            int type = tree.nodeType[i];
            if (type == CssSyntaxTree.N_DECLARATION || type == CssSyntaxTree.N_PROPERTY) {
                String prop = tree.nodeName[i];
                if (prop == null || prop.trim().isEmpty()) continue;
                prop = prop.trim();
                String pLo = prop.toLowerCase();

                // Skip CSS custom variables (--custom-prop) and browser vendor prefixes (-webkit-, -moz-, etc.)
                if (prop.startsWith("--") || prop.startsWith("-")) {
                    continue;
                }

                boolean isKnown = KnownElements.VALID_CSS_PROPERTIES.contains(pLo)
                        || StaticCompletionLoader.getCssProperty(prop) != null;

                if (!isKnown) {
                    int start = tree.nodeStart[i];
                    int end = tree.nodeEnd[i] > start ? tree.nodeEnd[i] : start + prop.length();

                    String suggestion = findBestMatchProperty(pLo);
                    Map<String, Object> data = new HashMap<>();
                    data.put("property", prop);
                    if (suggestion != null) {
                        data.put("suggestedProperty", suggestion);
                    }

                    out.report(new Diagnostic(
                            SyntaxErrorRule.toRange(text, start, end),
                            DiagnosticSeverity.WARNING,
                            "CSS_UNKNOWN_PROPERTY",
                            "css",
                            "Unknown CSS property '" + prop + "': not a standard CSS property",
                            null,
                            data
                    ));
                }
            }
        }
    }

    @Nullable
    private String findBestMatchProperty(@NonNull String input) {
        String best = null;
        int bestDist = 3; // Max edit distance allowed for property suggestion

        for (String valid : KnownElements.VALID_CSS_PROPERTIES) {
            int d = levenshtein(input, valid);
            if (d < bestDist) {
                bestDist = d;
                best = valid;
            }
        }
        return best;
    }

    private static int levenshtein(String a, String b) {
        int[] costs = new int[b.length() + 1];
        for (int j = 0; j < costs.length; j++) costs[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            costs[0] = i;
            int nw = i - 1;
            for (int j = 1; j <= b.length(); j++) {
                int cj = Math.min(1 + Math.min(costs[j], costs[j - 1]),
                        a.charAt(i - 1) == b.charAt(j - 1) ? nw : nw + 1);
                nw = costs[j];
                costs[j] = cj;
            }
        }
        return costs[b.length()];
    }
}
