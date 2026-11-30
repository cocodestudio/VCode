package com.cocode.vcode.ide.core.language.css;

import com.cocode.vcode.ide.core.language.api.ExtractedFileSymbols;
import com.cocode.vcode.ide.core.language.api.SymbolIndexExtractor;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.platform.VfsUri;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Extracts CSS classes, IDs, custom properties ({@code --var}), and {@code @import} paths
 * for workspace segment and live indexing.
 */
public final class CssSymbolIndexExtractor implements SymbolIndexExtractor {

    @NonNull
    @Override
    public ExtractedFileSymbols extract(@NonNull VfsUri uri,
                                        @NonNull String relPath,
                                        @NonNull TextSnapshot snapshot,
                                        @Nullable CstLease cst) {
        String text = snapshot.getText();
        if (text.isEmpty()) {
            return ExtractedFileSymbols.EMPTY;
        }
        String cleanRel = relPath.replace('\\', '/');
        String docUri = !snapshot.getUri().isEmpty() ? snapshot.getUri() : uri.getRaw();
        String fileName = uri.getLastPathSegment() != null ? uri.getLastPathSegment() : "styles.css";

        Set<String> classes = new HashSet<>();
        Set<String> ids = new HashSet<>();
        Map<String, String> vars = new HashMap<>();
        List<SymbolEntry> symbolEntries = new ArrayList<>();

        parseCssDocument(docUri, text, classes, ids, vars, symbolEntries);

        List<IndexSymbolEntry> entries = buildIndexEntries(cleanRel, fileName, 0, classes, ids, vars);
        return new ExtractedFileSymbols.Builder()
                .entries(entries)
                .symbolEntries(symbolEntries)
                .cssClasses(classes)
                .cssIds(ids)
                .cssVariables(vars)
                .build();
    }

    @NonNull
    public static List<SymbolEntry> extractSymbols(@NonNull TextSnapshot snapshot) {
        String text = snapshot.getText();
        if (text.isEmpty()) return Collections.emptyList();
        List<SymbolEntry> out = new ArrayList<>();
        parseCssDocument(snapshot.getUri(), text, new HashSet<>(), new HashSet<>(), new HashMap<>(), out);
        return out;
    }

    @NonNull
    public static List<IndexSymbolEntry> extractCssIndexEntries(@Nullable String text,
                                                                @Nullable String relPath,
                                                                @Nullable String fileName,
                                                                int fileId,
                                                                @Nullable Set<String> outClasses,
                                                                @Nullable Set<String> outIds,
                                                                @Nullable Map<String, String> outVars) {
        if (text == null || text.isEmpty()) return Collections.emptyList();
        String cleanRel = relPath != null ? relPath.replace('\\', '/') : "";
        Set<String> classes = new HashSet<>();
        Set<String> ids = new HashSet<>();
        Map<String, String> vars = new HashMap<>();
        extractSelectorsFromCssText(text, classes, ids, vars);
        if (outClasses != null) outClasses.addAll(classes);
        if (outIds != null) outIds.addAll(ids);
        if (outVars != null) outVars.putAll(vars);
        return buildIndexEntries(cleanRel, fileName != null ? fileName : cleanRel, fileId, classes, ids, vars);
    }

    public static List<IndexSymbolEntry> buildIndexEntries(@NonNull String cleanRel,
                                                           @NonNull String originLabel,
                                                           int fileId,
                                                           @NonNull Set<String> classes,
                                                           @NonNull Set<String> ids,
                                                           @NonNull Map<String, String> vars) {
        List<IndexSymbolEntry> entries = new ArrayList<>(classes.size() * 2 + ids.size() + vars.size());
        for (String cls : classes) {
            entries.add(new IndexSymbolEntry(
                    SymbolKey.cssClass(cls), cls, IndexSymbolEntry.KIND_CSS_CLASS,
                    IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS Class"));
            entries.add(new IndexSymbolEntry(
                    SymbolKey.cssClassScoped(cls, cleanRel), cls, IndexSymbolEntry.KIND_CSS_CLASS,
                    IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS Class"));
        }
        for (String id : ids) {
            entries.add(new IndexSymbolEntry(
                    SymbolKey.cssId(id), id, IndexSymbolEntry.KIND_CSS_ID,
                    IndexSymbolEntry.FLAG_NONE, fileId, 1, "CSS ID"));
        }
        for (Map.Entry<String, String> v : vars.entrySet()) {
            String val = v.getValue();
            String detail = (val != null && !val.isEmpty())
                    ? val + " (" + originLabel + ")"
                    : "CSS Variable (" + originLabel + ")";
            entries.add(new IndexSymbolEntry(
                    SymbolKey.cssVar(v.getKey()), v.getKey(), IndexSymbolEntry.KIND_CSS_VARIABLE,
                    IndexSymbolEntry.FLAG_NONE, fileId, 1, detail));
        }
        return entries;
    }

    public static void extractSelectorsFromCssText(@Nullable String cssContent,
                                                   @NonNull Set<String> classNames,
                                                   @NonNull Set<String> cssIds) {
        extractSelectorsFromCssText(cssContent, classNames, cssIds, null);
    }

    public static void extractSelectorsFromCssText(@Nullable String cssContent,
                                                   @NonNull Set<String> classNames,
                                                   @NonNull Set<String> cssIds,
                                                   @Nullable Map<String, String> cssVars) {
        if (cssContent == null || cssContent.isEmpty()) return;
        parseCssDocument("", cssContent, classNames, cssIds, cssVars, null);
    }

    private static void parseCssDocument(@NonNull String uri,
                                         @NonNull String cssContent,
                                         @NonNull Set<String> classNames,
                                         @NonNull Set<String> cssIds,
                                         @Nullable Map<String, String> cssVars,
                                         @Nullable List<SymbolEntry> outSymbols) {
        try {
            CssTokenStream stream = CssLexer.tokenize(cssContent);
            CssSyntaxTree tree = CssParser.parse(stream, cssContent);
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == CssSyntaxTree.N_SELECTOR) {
                    int parent = tree.nodeParent[i];
                    if (parent > 0 && tree.nodeType[parent] == CssSyntaxTree.N_AT_RULE) {
                        continue;
                    }
                    String sel = tree.nodeName[i];
                    int selStart = tree.nodeStart[i];
                    if (sel == null || sel.isEmpty() || sel.trim().startsWith("@")) continue;
                    scanSelector(sel, selStart, cssContent, uri, classNames, cssIds, outSymbols);
                } else if (tree.nodeType[i] == CssSyntaxTree.N_PROPERTY && (cssVars != null || outSymbols != null)) {
                    String propName = tree.nodeName[i];
                    if (propName != null && propName.startsWith("--")) {
                        String valText = null;
                        int sib = tree.nodeSibling[i];
                        if (sib > 0 && sib < tree.nodeCount && tree.nodeType[sib] == CssSyntaxTree.N_VALUE) {
                            valText = tree.nodeValue[sib];
                        }
                        if (cssVars != null) {
                            cssVars.put(propName, valText != null ? valText.trim() : "");
                        }
                        if (outSymbols != null) {
                            LspPosition pos = SymbolSyntaxUtils.offsetToPosition(cssContent, tree.nodeStart[i]);
                            LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + propName.length()));
                            outSymbols.add(new SymbolEntry(propName, uri, range, SymbolEntry.KIND_CSS_VARIABLE, valText));
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void extractCssClassesAndIds(@Nullable String selector,
                                               @NonNull Set<String> classNames,
                                               @NonNull Set<String> cssIds) {
        if (selector == null || selector.isEmpty() || selector.trim().startsWith("@")) return;
        scanSelector(selector, 0, selector, "", classNames, cssIds, null);
    }

    private static void scanSelector(@NonNull String selector,
                                     int baseOffset,
                                     @NonNull String fullText,
                                     @NonNull String uri,
                                     @NonNull Set<String> classNames,
                                     @NonNull Set<String> cssIds,
                                     @Nullable List<SymbolEntry> outSymbols) {
        int len = selector.length();
        int i = 0;
        int bracketDepth = 0;

        while (i < len) {
            char c = selector.charAt(i);
            if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < len && selector.charAt(i) != quote) {
                    if (selector.charAt(i) == '\\') i++;
                    i++;
                }
                if (i < len) i++;
                continue;
            }
            if (c == '[') {
                bracketDepth++;
                i++;
                continue;
            } else if (c == ']') {
                if (bracketDepth > 0) bracketDepth--;
                i++;
                continue;
            }
            if (bracketDepth > 0) {
                i++;
                continue;
            }

            if (c == '.' || c == '#') {
                boolean isClass = (c == '.');
                int symStartInSel = i;
                i++;
                int start = i;
                while (i < len) {
                    char ch = selector.charAt(i);
                    if (ch == '_' || ch == '-' || Character.isLetterOrDigit(ch) || ch >= 128) {
                        i++;
                    } else {
                        break;
                    }
                }
                if (i > start) {
                    String name = selector.substring(start, i);
                    if (i < len && selector.charAt(i) == '[' && name.endsWith("-")) {
                        name = name.substring(0, name.length() - 1);
                    }
                    boolean valid = isClass
                            ? SymbolSyntaxUtils.isValidCssClassName(name)
                            : SymbolSyntaxUtils.isValidCssId(name);
                    if (valid) {
                        if (isClass) {
                            classNames.add(name);
                        } else {
                            cssIds.add(name);
                        }
                        if (outSymbols != null) {
                            String prefixed = selector.substring(symStartInSel, symStartInSel + 1 + name.length());
                            LspPosition pos = SymbolSyntaxUtils.offsetToPosition(fullText, baseOffset + symStartInSel);
                            LspRange range = new LspRange(pos, new LspPosition(pos.line, pos.character + prefixed.length()));
                            outSymbols.add(new SymbolEntry(
                                    prefixed, uri, range,
                                    isClass ? SymbolEntry.KIND_CSS_CLASS : SymbolEntry.KIND_CSS_ID));
                        }
                    }
                }
            } else {
                i++;
            }
        }
    }

    @NonNull
    public static List<File> extractCssImports(@Nullable String cssContent, @Nullable File baseFile) {
        if (cssContent == null || cssContent.isEmpty() || !cssContent.contains("@import")) {
            return Collections.emptyList();
        }
        List<File> result = new ArrayList<>();
        File parentDir = baseFile != null ? baseFile.getParentFile() : null;
        int len = cssContent.length();
        int p = 0;
        while (p < len) {
            int importIdx = SymbolSyntaxUtils.indexOfIgnoreCase(cssContent, "@import", p);
            if (importIdx == -1) break;
            int after = importIdx + 7;
            while (after < len && Character.isWhitespace(cssContent.charAt(after))) after++;
            if (after >= len) break;

            int endIdx = cssContent.indexOf(';', after);
            if (endIdx == -1) endIdx = len;

            String statement = cssContent.substring(after, endIdx).trim();
            String importTarget = null;
            if (statement.startsWith("url(") && statement.endsWith(")")) {
                importTarget = SymbolSyntaxUtils.stripQuotes(statement.substring(4, statement.length() - 1).trim());
            } else if ((statement.startsWith("\"") && statement.endsWith("\""))
                    || (statement.startsWith("'") && statement.endsWith("'"))) {
                importTarget = SymbolSyntaxUtils.stripQuotes(statement);
            }

            if (importTarget != null && !importTarget.isEmpty()
                    && !importTarget.startsWith("http://")
                    && !importTarget.startsWith("https://")
                    && !importTarget.startsWith("//")) {
                File target = new File(parentDir, importTarget);
                if (target.exists()) {
                    result.add(target);
                }
            }
            p = endIdx + 1;
        }
        return result;
    }

    @NonNull
    @Override
    public List<File> extractReferencedImports(@NonNull File file,
                                               @NonNull String content,
                                               @Nullable File projectRoot,
                                               @Nullable Predicate<File> openDocChecker) {
        return extractCssImports(content, file);
    }
}
