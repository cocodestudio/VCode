package com.cocode.vcode.ide.core.language.web;

import com.cocode.vcode.ide.core.completion.staticdata.CssSpecification;
import com.cocode.vcode.ide.core.completion.staticdata.StaticCompletionLoader;
import com.cocode.vcode.ide.core.diagnostic.CssPropertyValidationRule;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticEngine;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticProvider;
import com.cocode.vcode.ide.core.diagnostic.DiagnosticRuleRegistry;
import com.cocode.vcode.ide.core.diagnostic.DuplicateObjectKeyRule;
import com.cocode.vcode.ide.core.diagnostic.HtmlTagBalanceRule;
import com.cocode.vcode.ide.core.diagnostic.MarkdownBrokenLinkRule;
import com.cocode.vcode.ide.core.diagnostic.SyntaxErrorRule;
import com.cocode.vcode.ide.core.diagnostic.UndeclaredVariableRule;
import com.cocode.vcode.ide.core.diagnostic.UnreachableCodeRule;
import com.cocode.vcode.ide.core.diagnostic.analyzers.CssDiagnosticAnalyzer;
import com.cocode.vcode.ide.core.diagnostic.analyzers.HtmlDiagnosticAnalyzer;
import com.cocode.vcode.ide.core.diagnostic.analyzers.JsTsDiagnosticAnalyzer;
import com.cocode.vcode.ide.core.diagnostic.analyzers.JsonDiagnosticAnalyzer;
import com.cocode.vcode.ide.core.diagnostic.analyzers.MarkdownDiagnosticAnalyzer;
import com.cocode.vcode.ide.core.quickfix.CssQuickFixProvider;
import com.cocode.vcode.ide.core.quickfix.HtmlQuickFixProvider;
import com.cocode.vcode.ide.core.quickfix.JsTsQuickFixProvider;
import com.cocode.vcode.ide.core.quickfix.JsonQuickFixProvider;
import com.cocode.vcode.ide.core.quickfix.MarkdownQuickFixProvider;
import com.cocode.vcode.ide.core.quickfix.QuickFixEngine;
import com.cocode.vcode.ide.core.diagnostic.util.LinterUtils;
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.editor.indent.BracketMatcher;
import com.cocode.vcode.ide.core.language.JavaSyntaxParser;
import com.cocode.vcode.ide.core.language.SyntaxParser;
import com.cocode.vcode.ide.core.language.api.GitPatternSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.api.LanguageDescriptor;
import com.cocode.vcode.ide.core.language.api.LanguageHub;
import com.cocode.vcode.ide.core.language.api.LanguagePackRegistrar;
import com.cocode.vcode.ide.core.language.api.LanguagePlugin;
import com.cocode.vcode.ide.core.language.base.SyntaxColorPalette;
import com.cocode.vcode.ide.core.language.base.SyntaxHighlighter;
import com.cocode.vcode.ide.core.language.css.CssLanguagePlugin;
import com.cocode.vcode.ide.core.language.css.CssLinter;
import com.cocode.vcode.ide.core.language.extra.CsvSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.extra.EnvSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.extra.FormatterRcSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.extra.GitConfigSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.extra.TomlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.extra.YamlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.html.HtmlLanguagePlugin;
import com.cocode.vcode.ide.core.language.html.HtmlLinter;
import com.cocode.vcode.ide.core.language.html.HtmlParser;
import com.cocode.vcode.ide.core.language.html.HtmlSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.js.JsLanguagePlugin;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsLinter;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.json.JsonLanguagePlugin;
import com.cocode.vcode.ide.core.language.json.JsonLinter;
import com.cocode.vcode.ide.core.language.md.MarkdownLanguagePlugin;
import com.cocode.vcode.ide.core.language.md.MarkdownLinter;
import com.cocode.vcode.ide.core.language.treesitter.CstContextResolver;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.language.treesitter.SemanticProjectionPort;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterDiagnosticProvider;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxHighlighter;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterSyntaxParser;
import com.cocode.vcode.ide.core.language.ts.TsLanguagePlugin;
import com.cocode.vcode.ide.core.language.ts.TsLinter;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.model.FileType;
import com.cocode.vcode.ide.core.model.Problem;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.utils.ColorParser;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Registers all built-in web language plugins, linters, modular diagnostic rules,
 * Tree-sitter semantic projections, and parser/highlighter factories into {@link LanguageHub}
 * and {@link DiagnosticEngine}.
 */
public final class WebLanguagePack implements LanguagePackRegistrar {

    @Override
    public void register(@NonNull LanguageHub hub) {
        registerAll(hub);
    }

    public static void registerAll(@NonNull LanguageHub hub) {
        SemanticProjectionPort.Global.set(SEMANTIC_PROJECTION);
        ColorParser.setNamedColorProvider(() -> {
            CssSpecification spec = StaticCompletionLoader.getCssSpecification();
            return spec != null ? spec.colorHexMap : null;
        });

        hub.setDefaultParserFactory(WebLanguagePack::createDefaultParser);
        hub.setHighlighterWrapperFactory(WebLanguagePack::wrapHighlighter);
        hub.setCstLexicalProbe(CST_LEXICAL_PROBE);

        hub.registerPlugin(new HtmlLanguagePlugin());
        hub.registerPlugin(new CssLanguagePlugin());
        hub.registerPlugin(new JsLanguagePlugin());
        hub.registerPlugin(new TsLanguagePlugin());
        hub.registerPlugin(new JsonLanguagePlugin());
        hub.registerPlugin(new MarkdownLanguagePlugin());
        registerExtraHighlightPlugins(hub);

        registerDiagnosticProviders();
        registerDiagnosticAnalyzers();
        registerQuickFixProviders();
        registerDiagnosticRules();
    }

    private static void registerExtraHighlightPlugins(@NonNull LanguageHub hub) {
        registerHighlighterPlugin(hub, LanguageDescriptor.builder("svg")
                .displayName("SVG")
                .addExtension("svg")
                .addMimeType("image/svg+xml")
                .blockComment("<!--", "-->")
                .identifierPartRegex("[a-zA-Z0-9_:-]")
                .previewKind(LanguageDescriptor.PreviewKind.SVG)
                .fileType(FileType.SVG)
                .build(), HtmlSyntaxHighlighter::new);

        registerHighlighterPlugin(hub, LanguageDescriptor.builder("yaml")
                .displayName("YAML")
                .extensions("yaml", "yml")
                .lineComment("#")
                .fileType(FileType.YAML)
                .build(), YamlSyntaxHighlighter::new);

        registerHighlighterPlugin(hub, LanguageDescriptor.builder("formatterrc")
                .displayName("Formatter Config")
                .addExtension("formatterrc")
                .addExactFileName(".formatterrc")
                .lineComment("#")
                .blockComment("/*", "*/")
                .defaultBracketPairs()
                .fileType(FileType.FORMATTERRC)
                .build(), FormatterRcSyntaxHighlighter::new);

        registerHighlighterPlugin(hub, LanguageDescriptor.builder("toml")
                .displayName("TOML")
                .addExtension("toml")
                .lineComment("#")
                .fileType(FileType.TOML)
                .build(), TomlSyntaxHighlighter::new);

        registerHighlighterPlugin(hub, LanguageDescriptor.builder("env")
                .displayName("Env")
                .extensions("env", "local")
                .addExactFileName(".env")
                .lineComment("#")
                .fileType(FileType.ENV)
                .build(), EnvSyntaxHighlighter::new);

        registerHighlighterPlugin(hub, LanguageDescriptor.builder("gitattributes")
                .displayName("Git Attributes")
                .addExtension("gitattributes")
                .addExactFileName(".gitattributes")
                .lineComment("#")
                .fileType(FileType.GITATTRIBUTES)
                .build(), p -> new GitPatternSyntaxHighlighter(p, true));

        registerHighlighterPlugin(hub, LanguageDescriptor.builder("gitconfig")
                .displayName("Git Config")
                .addExtension("gitconfig")
                .addExactFileName(".gitconfig")
                .lineComment("#")
                .fileType(FileType.GITCONFIG)
                .build(), GitConfigSyntaxHighlighter::new);

        registerHighlighterPlugin(hub, LanguageDescriptor.builder("csv")
                .displayName("CSV")
                .addExtension("csv")
                .addMimeType("text/csv")
                .previewKind(LanguageDescriptor.PreviewKind.CSV)
                .fileType(FileType.CSV)
                .build(), CsvSyntaxHighlighter::new);
    }

    private static void registerHighlighterPlugin(@NonNull LanguageHub hub,
                                                @NonNull LanguageDescriptor descriptor,
                                                @NonNull java.util.function.Function<SyntaxColorPalette, SyntaxHighlighter> factory) {
        hub.registerPlugin(new LanguagePlugin() {
            @NonNull
            @Override
            public LanguageDescriptor getDescriptor() {
                return descriptor;
            }

            @NonNull
            @Override
            public SyntaxHighlighter createHighlighter(@Nullable SyntaxColorPalette palette) {
                return factory.apply(palette);
            }
        });
    }

    private static void registerQuickFixProviders() {
        CssQuickFixProvider css = new CssQuickFixProvider();
        JsTsQuickFixProvider jsTs = new JsTsQuickFixProvider();
        JsonQuickFixProvider json = new JsonQuickFixProvider();
        QuickFixEngine.registerProvider(jsTs);
        QuickFixEngine.registerProvider(css);
        QuickFixEngine.registerProvider(json);
        QuickFixEngine.registerProvider(new MarkdownQuickFixProvider());
        QuickFixEngine.registerProvider(new HtmlQuickFixProvider(css, jsTs, json));
    }

    private static void registerDiagnosticAnalyzers() {
        CssDiagnosticAnalyzer css = new CssDiagnosticAnalyzer();
        JsTsDiagnosticAnalyzer jsTs = new JsTsDiagnosticAnalyzer();
        JsonDiagnosticAnalyzer json = new JsonDiagnosticAnalyzer();
        DiagnosticEngine.registerAnalyzer(jsTs);
        DiagnosticEngine.registerAnalyzer(css);
        DiagnosticEngine.registerAnalyzer(json);
        DiagnosticEngine.registerAnalyzer(new MarkdownDiagnosticAnalyzer());
        DiagnosticEngine.registerAnalyzer(new HtmlDiagnosticAnalyzer(css, jsTs, json));
    }

    private static void registerDiagnosticProviders() {
        DiagnosticEngine.setSyntacticLinter(WebLanguagePack::runSyntacticFallback);
        DiagnosticEngine.registerProvider(new HtmlDiagnosticProvider());
        DiagnosticEngine.registerProvider(new CssDiagnosticProvider());
        DiagnosticEngine.registerProvider(new JsDiagnosticProvider());
        DiagnosticEngine.registerProvider(new TsDiagnosticProvider());
        DiagnosticEngine.registerProvider(new MarkdownDiagnosticProvider());
    }

    private static void registerDiagnosticRules() {
        DiagnosticRuleRegistry registry = DiagnosticRuleRegistry.getInstance();
        registry.registerRule(new SyntaxErrorRule());
        registry.registerRule(new UndeclaredVariableRule());
        registry.registerRule(new DuplicateObjectKeyRule());
        registry.registerRule(new UnreachableCodeRule());
        registry.registerRule(new HtmlTagBalanceRule());
        registry.registerRule(new CssPropertyValidationRule());
        registry.registerRule(new MarkdownBrokenLinkRule());
    }

    @NonNull
    private static SyntaxParser createDefaultParser(@NonNull String languageId, boolean hasTreeSitterGrammar) {
        if (hasTreeSitterGrammar && TreeSitterNativePort.Global.get().isAvailable()) {
            try {
                TreeSitterSyntaxParser parser = new TreeSitterSyntaxParser(languageId);
                if (parser.isNativeActive()) {
                    return parser;
                }
            } catch (Throwable ignored) {
            }
        }
        return new JavaSyntaxParser(languageId);
    }

    @NonNull
    private static SyntaxHighlighter wrapHighlighter(@Nullable SyntaxColorPalette palette,
                                                     @NonNull String languageId,
                                                     @NonNull SyntaxHighlighter fallback) {
        if (TreeSitterNativePort.Global.get() != TreeSitterNativePort.NO_OP) {
            return new TreeSitterSyntaxHighlighter(palette, languageId, fallback);
        }
        return fallback;
    }

    @NonNull
    private static List<Problem> runSyntacticFallback(@Nullable File file,
                                                      @NonNull String text,
                                                      @Nullable FileType type) {
        if (TreeSitterNativePort.Global.get().isAvailable() && file != null) {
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

    private static final LanguageHub.CstLexicalProbe CST_LEXICAL_PROBE = new LanguageHub.CstLexicalProbe() {
        @Nullable
        @Override
        public Boolean isInsideStringLiteral(@Nullable CstLease lease, @NonNull String text, int limit) {
            return CstContextResolver.isInsideStringLiteralFromLease(lease, text, limit);
        }

        @Nullable
        @Override
        public Boolean isInsideComment(@Nullable CstLease lease, @NonNull String text, int limit) {
            return CstContextResolver.isInsideCommentFromLease(lease, text, limit);
        }
    };

    private static final SemanticProjectionPort SEMANTIC_PROJECTION = new SemanticProjectionPort() {
        @Nullable
        @Override
        public Projection projectJsSemantics(long nativeTreePtr,
                                             @NonNull String languageId,
                                             @NonNull TextSnapshot snapshot) {
            boolean isJsLike = "javascript".equalsIgnoreCase(languageId)
                    || "typescript".equalsIgnoreCase(languageId)
                    || "js".equalsIgnoreCase(languageId)
                    || "ts".equalsIgnoreCase(languageId);
            if (!isJsLike) {
                return null;
            }
            String text = snapshot.getText();
            JsSyntaxTree tree = null;
            TreeSitterNativePort port = TreeSitterNativePort.Global.get();
            if (nativeTreePtr != 0L && port.isAvailable()) {
                int cap = Math.max(256, Math.min(8192, text.length() / 6 + 64));
                tree = (JsSyntaxTree) flattenNativeJsTree(nativeTreePtr, cap);
            } else if (!text.isEmpty()) {
                TokenStream tokens = JsLexer.tokenize(text);
                tree = JsParser.parseFull(text, tokens);
                if (tree != null) {
                    tree.buildNodesByOffset();
                }
            }
            ScopeTree scope = (tree != null) ? ScopeTree.build(tree) : null;
            return new Projection(tree, scope);
        }

        @Nullable
        @Override
        public Object flattenNativeJsTree(long nativeTreePtr, int estimatedCapacity) {
            TreeSitterNativePort port = TreeSitterNativePort.Global.get();
            if (nativeTreePtr == 0L || !port.isAvailable()) {
                return null;
            }
            try {
                JsSyntaxTree candidate = new JsSyntaxTree(Math.max(256, estimatedCapacity));
                port.flattenToSyntaxTree(nativeTreePtr, candidate);
                candidate.buildNodesByOffset();
                return candidate.nodeCount >= 1 ? candidate : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Nullable
        @Override
        public Object buildJsScopeTree(@Nullable Object syntaxTree) {
            if (syntaxTree instanceof JsSyntaxTree) {
                return ScopeTree.build((JsSyntaxTree) syntaxTree);
            }
            return null;
        }
    };

    private static final class HtmlDiagnosticProvider implements DiagnosticProvider {
        @Override public String getId() { return "builtin-html-linter"; }
        @Override public boolean canLint(FileType fileType, String path) { return fileType == FileType.HTML; }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, WorkspaceIndex index) {
            List<Problem> problems = new ArrayList<>();
            ParseResult parseResult = (index != null && file != null)
                    ? JsCstSupport.getParseResult(index, file.getAbsolutePath()) : null;
            if (parseResult != null && parseResult.htmlTree != null && parseResult.htmlTokens != null) {
                problems.addAll(HtmlLinter.analyze(file, text, parseResult.htmlTree, parseResult.htmlTokens));
            } else {
                problems.addAll(HtmlLinter.analyze(file, text));
            }
            if (parseResult == null) {
                try {
                    parseResult = HtmlParser.parse(text);
                } catch (Throwable ignored) {
                }
            }
            if (parseResult != null && parseResult.embeddedResults != null) {
                for (ParseResult.EmbeddedResult emb : parseResult.embeddedResults) {
                    String embeddedText = text.substring(emb.startOffset, Math.min(emb.endOffset, text.length()));
                    List<Problem> sub = new ArrayList<>();
                    if (emb.result.cssTree != null) {
                        sub = CssLinter.analyze(file, embeddedText);
                    } else if (emb.result.tree != null) {
                        sub = JsLinter.analyze(file, embeddedText, index);
                    }
                    for (Problem p : sub) {
                        int pOffset = LinterUtils.lineStartOffset(embeddedText, p.getLine()) + p.getColumn() - 1;
                        int absoluteOffset = emb.startOffset + pOffset;
                        int absLine = LinterUtils.getLine(text, absoluteOffset);
                        int absCol = LinterUtils.getColumn(text, absoluteOffset);
                        problems.add(new Problem(p.getFile(), absLine, absCol, p.getLength(), p.getMessage(), p.getSeverity(), p.getCode()));
                    }
                }
            }
            return problems;
        }
    }

    private static final class CssDiagnosticProvider implements DiagnosticProvider {
        @Override public String getId() { return "builtin-css-linter"; }
        @Override public boolean canLint(FileType fileType, String path) { return fileType == FileType.CSS || fileType == FileType.SCSS; }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, WorkspaceIndex index) {
            ParseResult parseResult = (index != null && file != null)
                    ? JsCstSupport.getParseResult(index, file.getAbsolutePath()) : null;
            if (parseResult != null && parseResult.cssTree != null && parseResult.cssTokens != null) {
                return new ArrayList<>(CssLinter.analyze(file, text, parseResult.cssTree, parseResult.cssTokens));
            }
            return new ArrayList<>(CssLinter.analyze(file, text));
        }
    }

    private static final class JsDiagnosticProvider implements DiagnosticProvider {
        @Override public String getId() { return "builtin-js-linter"; }
        @Override public boolean canLint(FileType fileType, String path) { return fileType == FileType.JAVASCRIPT; }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, WorkspaceIndex index) {
            return new ArrayList<>(JsLinter.analyze(file, text, index));
        }
    }

    private static final class TsDiagnosticProvider implements DiagnosticProvider {
        @Override public String getId() { return "builtin-ts-linter"; }
        @Override public boolean canLint(FileType fileType, String path) { return fileType == FileType.TYPESCRIPT; }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, WorkspaceIndex index) {
            return new ArrayList<>(TsLinter.analyze(file, text, index));
        }
    }

    private static final class MarkdownDiagnosticProvider implements DiagnosticProvider {
        @Override public String getId() { return "builtin-markdown-linter"; }
        @Override public boolean canLint(FileType fileType, String path) { return fileType == FileType.MARKDOWN; }

        @Override
        public List<Problem> lint(File file, String text, FileType fileType, WorkspaceIndex index) {
            return new ArrayList<>(MarkdownLinter.analyze(file, text));
        }
    }
}
