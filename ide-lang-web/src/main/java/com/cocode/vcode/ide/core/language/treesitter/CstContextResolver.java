package com.cocode.vcode.ide.core.language.treesitter;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.css.CssContextScanner;
import com.cocode.vcode.ide.core.language.html.HtmlTagParser;
import com.cocode.vcode.ide.core.language.js.JsContextScanner;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.json.JsonContextScanner;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Concrete Syntax Tree (CST) context resolver for auto-completion engines.
 * Replaces fragile backward string parsing and heuristic regular expressions with
 * sub-millisecond, grammar-verified spatial AST node inspections across JavaScript,
 * TypeScript, HTML, CSS, and JSON.
 */
public final class CstContextResolver {

    private CstContextResolver() {
    }

    // =========================================================================
    // JavaScript / TypeScript Context Resolution
    // =========================================================================

    public enum JsContextKind {
        DOT_ACCESS,
        IMPORT_SPECIFIER,
        IMPORT_PATH,
        FUNCTION_ARGUMENT,
        TYPE_POSITION,
        TRIVIA,
        SCOPE
    }

    public static final class JsCstContext {
        @NonNull public final JsContextKind kind;
        @NonNull public final String word;
        @Nullable public final String receiverExpression;
        public final int dotOffset;
        @Nullable public final String importPath;
        public final boolean isRelativeImport;
        @Nullable public final String calleeName;
        public final int argumentIndex;
        @Nullable public final JsContextScanner.ContextType legacyType;
        public final boolean isInsideTemplateExpr;
        public final boolean isInsideComment;
        public final boolean isInsideString;

        public JsCstContext(@NonNull JsContextKind kind,
                            @NonNull String word,
                            @Nullable String receiverExpression,
                            int dotOffset,
                            @Nullable String importPath,
                            boolean isRelativeImport,
                            @Nullable String calleeName,
                            int argumentIndex) {
            this(kind, word, receiverExpression, dotOffset, importPath, isRelativeImport, calleeName, argumentIndex, null, false, false, false);
        }

        public JsCstContext(@NonNull JsContextKind kind,
                            @NonNull String word,
                            @Nullable String receiverExpression,
                            int dotOffset,
                            @Nullable String importPath,
                            boolean isRelativeImport,
                            @Nullable String calleeName,
                            int argumentIndex,
                            @Nullable JsContextScanner.ContextType legacyType,
                            boolean isInsideTemplateExpr,
                            boolean isInsideComment,
                            boolean isInsideString) {
            this.kind = Objects.requireNonNull(kind, "kind must not be null");
            this.word = word != null ? word : "";
            this.receiverExpression = receiverExpression;
            this.dotOffset = dotOffset;
            this.importPath = importPath;
            this.isRelativeImport = isRelativeImport;
            this.calleeName = calleeName;
            this.argumentIndex = argumentIndex;
            this.legacyType = legacyType;
            this.isInsideTemplateExpr = isInsideTemplateExpr;
            this.isInsideComment = isInsideComment;
            this.isInsideString = isInsideString;
        }

        @NonNull
        public JsContextScanner.JsContext toJsContext() {
            JsContextScanner.ContextType mappedType = legacyType;
            if (mappedType == null) {
                switch (kind) {
                    case DOT_ACCESS:
                        mappedType = JsContextScanner.ContextType.DOT_MEMBER;
                        break;
                    case IMPORT_PATH:
                        mappedType = JsContextScanner.ContextType.IMPORT_PATH;
                        break;
                    case IMPORT_SPECIFIER:
                        mappedType = JsContextScanner.ContextType.IMPORT_CLAUSE;
                        break;
                    case TYPE_POSITION:
                        mappedType = JsContextScanner.ContextType.TYPE_ANNOTATION;
                        break;
                    case TRIVIA:
                        mappedType = JsContextScanner.ContextType.STRING_OR_COMMENT;
                        break;
                    case SCOPE:
                    case FUNCTION_ARGUMENT:
                    default:
                        mappedType = JsContextScanner.ContextType.SCOPE;
                        break;
                }
            }
            return new JsContextScanner.JsContext(
                    mappedType,
                    word,
                    dotOffset,
                    receiverExpression,
                    importPath,
                    isRelativeImport,
                    calleeName,
                    isInsideTemplateExpr,
                    isInsideComment || kind == JsContextKind.TRIVIA,
                    isInsideString || kind == JsContextKind.TRIVIA || mappedType == JsContextScanner.ContextType.STRING_OR_COMMENT
            );
        }
    }

    @NonNull
    public static JsCstContext resolveJsFromLease(@Nullable CstLease lease,
                                                  @NonNull String fullText,
                                                  int cursorPos,
                                                  boolean isTypeScript) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return resolveJs(treePtr, fullText, cursorPos, isTypeScript);
    }

    @NonNull
    public static JsCstContext resolveJs(@Nullable ParseResult pr,
                                         @NonNull String fullText,
                                         int cursorPos,
                                         boolean isTypeScript) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return resolveJs(treePtr, fullText, cursorPos, isTypeScript);
    }

    @NonNull
    private static JsCstContext resolveJs(long treePtr,
                                          @NonNull String fullText,
                                          int cursorPos,
                                          boolean isTypeScript) {
        String word = extractWordBeforeCursor(fullText, cursorPos);
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            JsContextScanner.JsContext legacy = JsContextScanner.scan(fullText, cursorPos, isTypeScript);
            return fromLegacyJs(legacy);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);

        // 0. Comment check MUST strictly precede receiver extraction and member access.
        // Dot-access completion should never trigger inside a single-line or block comment.
        if (JsContextScanner.isInsideComment(fullText, cursorPos)) {
            return new JsCstContext(JsContextKind.TRIVIA, word, null, -1, null, false, null, 0,
                    JsContextScanner.ContextType.STRING_OR_COMMENT, false, true, false);
        }
        Boolean cstComment = isInsideCommentCst(treePtr, fullText, cursorPos);
        if (Boolean.TRUE.equals(cstComment)) {
            return new JsCstContext(JsContextKind.TRIVIA, word, null, -1, null, false, null, 0,
                    JsContextScanner.ContextType.STRING_OR_COMMENT, false, true, false);
        }

        // 0b. Plain string literals (not inside template ${...}) must never trigger dot-access
        // receiver extraction even if an incomplete expression produces a Tree-sitter ERROR node.
        Boolean cstString = isInsideStringLiteralCst(treePtr, fullText, cursorPos);
        boolean lexPlainString = JsContextScanner.isInsidePlainStringLiteral(fullText, cursorPos);

        // 1. Check for member access (e.g. obj. or obj.foo or a.b().c.)
        if (!Boolean.TRUE.equals(cstString) && !lexPlainString) {
            String receiver = TreeSitterNativePort.Global.get().getJsReceiver(treePtr, byteOffset);
            if (receiver != null && !receiver.isEmpty()) {
                int dotOffset = findDotOffsetBeforeWord(fullText, cursorPos, word.length());
                return new JsCstContext(JsContextKind.DOT_ACCESS, word, receiver, dotOffset, null, false, null, 0);
            }
        }

        // 2. Query spatial node ancestry
        String[] types = TreeSitterNativePort.Global.get().getNodeTypesAtOffset(treePtr, byteOffset);
        boolean insideTemplateSubstitution = false;
        if (types != null && types.length > 0) {
            int skipTemplateStrings = 0;
            for (String t : types) {
                if (t == null) continue;
                if ("template_substitution".equals(t)) {
                    skipTemplateStrings++;
                    insideTemplateSubstitution = true;
                    continue;
                }
                if ("template_string".equals(t) && skipTemplateStrings > 0) {
                    skipTemplateStrings--;
                    continue;
                }
                if (t.contains("comment") || "regex".equals(t)) {
                    return new JsCstContext(JsContextKind.TRIVIA, word, null, -1, null, false, null, 0,
                            JsContextScanner.ContextType.STRING_OR_COMMENT, insideTemplateSubstitution, true, false);
                }
                if (t.contains("string") || "template_chars".equals(t)) {
                    if (!lexPlainString && ("template_string".equals(t) || "template_chars".equals(t))) {
                        // Inside an unclosed `${...}` template expression; avoid suppressing code completion as trivia.
                        continue;
                    }
                    // Check if inside import path
                    if (containsType(types, "import_statement") || containsType(types, "import_clause")) {
                        String rawPath = extractWordInsideQuotes(fullText, cursorPos);
                        boolean isRelative = rawPath.startsWith(".") || rawPath.startsWith("/");
                        return new JsCstContext(JsContextKind.IMPORT_PATH, word, null, -1, rawPath, isRelative, null, 0,
                                JsContextScanner.ContextType.IMPORT_PATH, insideTemplateSubstitution, false, true);
                    }
                    // Retain specialized string contexts (e.g. import/require paths, DOM queries, events)
                    JsContextScanner.JsContext legacy = JsContextScanner.scan(fullText, cursorPos, isTypeScript);
                    if (legacy.type == JsContextScanner.ContextType.IMPORT_PATH ||
                            legacy.type == JsContextScanner.ContextType.GET_ELEMENT_BY_ID ||
                            legacy.type == JsContextScanner.ContextType.EVENT_NAME ||
                            legacy.type == JsContextScanner.ContextType.DOM_CLASS_NAME ||
                            legacy.type == JsContextScanner.ContextType.DOM_SELECTOR) {
                        return fromLegacyJs(legacy);
                    }
                    return new JsCstContext(JsContextKind.TRIVIA, word, null, -1, null, false, null, 0,
                            JsContextScanner.ContextType.STRING_OR_COMMENT, insideTemplateSubstitution, false, true);
                }
                if (t.equals("import_specifier") || t.equals("named_imports") || t.equals("export_specifier")) {
                    return new JsCstContext(JsContextKind.IMPORT_SPECIFIER, word, null, -1, null, false, null, 0);
                }
                if (isTypeScript && (t.contains("type_annotation") || t.contains("type_identifier") || t.contains("type_arguments") || t.contains("type_alias"))) {
                    return new JsCstContext(JsContextKind.TYPE_POSITION, word, null, -1, null, false, null, 0);
                }
            }
        }

        // 3. Fallback to lexical scope or legacy scanner
        JsContextScanner.JsContext legacy = JsContextScanner.scan(fullText, cursorPos, isTypeScript);
        if (insideTemplateSubstitution && legacy.type == JsContextScanner.ContextType.STRING_OR_COMMENT
                && !legacy.isInsideComment) {
            return new JsCstContext(JsContextKind.SCOPE, word, null, -1, null, false, null, 0,
                    JsContextScanner.ContextType.SCOPE, true, false, false);
        }
        return fromLegacyJs(legacy);
    }

    @NonNull
    public static JsContextScanner.JsContext resolveJsContextFromLease(@Nullable CstLease lease,
                                                                      @NonNull String fullText,
                                                                      int cursorPos,
                                                                      boolean isTypeScript) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return JsContextScanner.scan(fullText, cursorPos, isTypeScript);
        }
        return resolveJs(treePtr, fullText, cursorPos, isTypeScript).toJsContext();
    }

    @NonNull
    public static JsContextScanner.JsContext resolveJsContext(@Nullable ParseResult pr,
                                                             @NonNull String fullText,
                                                             int cursorPos,
                                                             boolean isTypeScript) {
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return JsContextScanner.scan(fullText, cursorPos, isTypeScript);
        }
        return resolveJs(pr.getNativeTreeHandle(), fullText, cursorPos, isTypeScript).toJsContext();
    }

    private static JsCstContext fromLegacyJs(JsContextScanner.JsContext ctx) {
        JsContextKind kind;
        switch (ctx.type) {
            case DOT_MEMBER:
                kind = JsContextKind.DOT_ACCESS;
                break;
            case IMPORT_PATH:
                kind = JsContextKind.IMPORT_PATH;
                break;
            case IMPORT_CLAUSE:
            case IMPORT_TYPE:
                kind = JsContextKind.IMPORT_SPECIFIER;
                break;
            case TYPE_ANNOTATION:
            case GENERIC_TYPE:
            case TYPE_ASSERTION:
            case INTERFACE_MEMBER:
                kind = JsContextKind.TYPE_POSITION;
                break;
            case STRING_OR_COMMENT:
                kind = JsContextKind.TRIVIA;
                break;
            default:
                kind = JsContextKind.SCOPE;
                break;
        }
        return new JsCstContext(kind, ctx.word, ctx.receiverExpression, ctx.dotOffset, ctx.importPath, ctx.isRelativeImport, ctx.calleeName, 0, ctx.type, ctx.isInsideTemplateExpr, ctx.isInsideComment, ctx.isInsideString);
    }

    // =========================================================================
    // JSON Context Resolution
    // =========================================================================

    public enum JsonContextKind {
        KEY,
        VALUE,
        ARRAY_ELEMENT,
        COMMENT,
        NONE
    }

    public static final class JsonCstContext {
        @NonNull public final JsonContextKind kind;
        @NonNull public final String word;
        public final boolean inQuotes;
        public final int quoteStart;
        public final int replaceLength;
        @NonNull public final String activeKey;
        @NonNull public final List<String> propertyPath;
        @NonNull public final Set<String> existingKeys;

        public JsonCstContext(@NonNull JsonContextKind kind,
                              @NonNull String word,
                              boolean inQuotes,
                              int quoteStart,
                              int replaceLength,
                              @NonNull String activeKey,
                              @NonNull List<String> propertyPath,
                              @NonNull Set<String> existingKeys) {
            this.kind = Objects.requireNonNull(kind, "kind must not be null");
            this.word = word != null ? word : "";
            this.inQuotes = inQuotes;
            this.quoteStart = quoteStart;
            this.replaceLength = replaceLength;
            this.activeKey = activeKey != null ? activeKey : "";
            this.propertyPath = propertyPath != null ? Collections.unmodifiableList(new ArrayList<>(propertyPath)) : Collections.emptyList();
            this.existingKeys = existingKeys != null ? Collections.unmodifiableSet(new HashSet<>(existingKeys)) : Collections.emptySet();
        }

        @NonNull
        public JsonContextScanner.JsonContext toLegacyJsonContext() {
            JsonContextScanner.ContextType mappedType;
            switch (kind) {
                case KEY:
                    mappedType = JsonContextScanner.ContextType.OBJECT_KEY;
                    break;
                case VALUE:
                    mappedType = JsonContextScanner.ContextType.OBJECT_VALUE;
                    break;
                case ARRAY_ELEMENT:
                    mappedType = JsonContextScanner.ContextType.ARRAY_ELEMENT;
                    break;
                case COMMENT:
                    mappedType = JsonContextScanner.ContextType.COMMENT;
                    break;
                case NONE:
                default:
                    mappedType = JsonContextScanner.ContextType.NONE;
                    break;
            }
            return new JsonContextScanner.JsonContext(
                    mappedType,
                    word,
                    inQuotes,
                    quoteStart,
                    replaceLength,
                    activeKey,
                    propertyPath,
                    existingKeys,
                    kind == JsonContextKind.COMMENT
            );
        }
    }

    @NonNull
    public static JsonCstContext resolveJsonFromLease(@Nullable CstLease lease,
                                                      @NonNull String fullText,
                                                      int cursorPos) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return resolveJson(treePtr, fullText, cursorPos);
    }

    @NonNull
    public static JsonCstContext resolveJson(@Nullable ParseResult pr,
                                             @NonNull String fullText,
                                             int cursorPos) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return resolveJson(treePtr, fullText, cursorPos);
    }

    @NonNull
    private static JsonCstContext resolveJson(long treePtr,
                                              @NonNull String fullText,
                                              int cursorPos) {
        if (fullText.trim().isEmpty()) {
            return new JsonCstContext(JsonContextKind.NONE, "", false, -1, 0, "", Collections.emptyList(), Collections.emptySet());
        }

        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            JsonContextScanner.JsonContext legacy = JsonContextScanner.scan(fullText, cursorPos);
            return fromLegacyJson(legacy);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        String[] raw = TreeSitterNativePort.Global.get().getJsonContext(treePtr, byteOffset);
        if (raw == null || raw.length < 2) {
            JsonContextScanner.JsonContext legacy = JsonContextScanner.scan(fullText, cursorPos);
            return fromLegacyJson(legacy);
        }

        String typeStr = raw[0];
        String activeKey = raw[1];
        List<String> path = new ArrayList<>();
        for (int i = 2; i < raw.length; i++) {
            if (raw[i] != null && !raw[i].isEmpty()) {
                path.add(raw[i]);
            }
        }

        JsonContextKind kind;
        if ("COMMENT".equals(typeStr)) kind = JsonContextKind.COMMENT;
        else if ("VALUE".equals(typeStr)) kind = JsonContextKind.VALUE;
        else if ("ARRAY".equals(typeStr)) kind = JsonContextKind.ARRAY_ELEMENT;
        else if ("KEY".equals(typeStr)) kind = JsonContextKind.KEY;
        else kind = JsonContextKind.NONE;

        QuoteSpan qs = findEnclosingQuoteSpan(fullText, cursorPos);
        String word = qs.inQuotes ? qs.textBeforeCursor : extractWordBeforeCursor(fullText, cursorPos);
        int replaceLen = qs.inQuotes ? qs.totalLength : word.length();

        Set<String> existingKeys = Collections.emptySet();
        if (kind != JsonContextKind.COMMENT && kind != JsonContextKind.NONE) {
            // Native getJsonContext does not return sibling keys or array "[]" markers,
            // so supplement with the lightweight lexical scan for exact schema pathing and dedup.
            JsonContextScanner.JsonContext scanned = JsonContextScanner.scan(fullText, cursorPos);
            existingKeys = scanned.existingKeys;
            if (!scanned.propertyPath.isEmpty()) {
                path = scanned.propertyPath;
            }
            if ((activeKey == null || activeKey.isEmpty()) && !scanned.activeKey.isEmpty()) {
                activeKey = scanned.activeKey;
            }
        }

        return new JsonCstContext(kind, word, qs.inQuotes, qs.quoteStart, replaceLen, activeKey, path, existingKeys);
    }

    @NonNull
    public static JsonContextScanner.JsonContext resolveJsonContextFromLease(@Nullable CstLease lease,
                                                                             @NonNull String fullText,
                                                                             int cursorPos) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return JsonContextScanner.scan(fullText, cursorPos);
        }
        return resolveJson(treePtr, fullText, cursorPos).toLegacyJsonContext();
    }

    @NonNull
    public static JsonContextScanner.JsonContext resolveJsonContext(@Nullable ParseResult pr,
                                                                    @NonNull String fullText,
                                                                    int cursorPos) {
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return JsonContextScanner.scan(fullText, cursorPos);
        }
        return resolveJson(pr.getNativeTreeHandle(), fullText, cursorPos).toLegacyJsonContext();
    }

    private static JsonCstContext fromLegacyJson(JsonContextScanner.JsonContext legacy) {
        JsonContextKind kind;
        switch (legacy.type) {
            case OBJECT_KEY:
                kind = JsonContextKind.KEY;
                break;
            case OBJECT_VALUE:
                kind = JsonContextKind.VALUE;
                break;
            case ARRAY_ELEMENT:
                kind = JsonContextKind.ARRAY_ELEMENT;
                break;
            case COMMENT:
                kind = JsonContextKind.COMMENT;
                break;
            default:
                kind = JsonContextKind.NONE;
                break;
        }
        return new JsonCstContext(kind, legacy.word, legacy.inQuotes, legacy.quoteStart, legacy.replaceLength,
                legacy.activeKey, legacy.propertyPath, legacy.existingKeys);
    }

    // =========================================================================
    // HTML Context Resolution
    // =========================================================================

    public enum HtmlContextKind {
        TAG,
        ATTRIBUTE_NAME,
        ATTRIBUTE_VALUE,
        COMMENT,
        TEXT
    }

    public static final class HtmlCstContext {
        @NonNull public final HtmlContextKind kind;
        @NonNull public final String tagName;
        @NonNull public final String attributeName;
        @NonNull public final String word;

        public HtmlCstContext(@NonNull HtmlContextKind kind,
                              @NonNull String tagName,
                              @NonNull String attributeName,
                              @NonNull String word) {
            this.kind = Objects.requireNonNull(kind, "kind must not be null");
            this.tagName = tagName != null ? tagName : "";
            this.attributeName = attributeName != null ? attributeName : "";
            this.word = word != null ? word : "";
        }

        @NonNull
        public HtmlTagParser.HtmlContext toLegacyHtmlContext() {
            HtmlTagParser.HtmlContext ctx = new HtmlTagParser.HtmlContext();
            switch (kind) {
                case COMMENT:
                    ctx.isInsideComment = true;
                    break;
                case TAG:
                    ctx.isInsideOpenTag = true;
                    ctx.isTypingTagName = true;
                    ctx.currentTagName = tagName;
                    break;
                case ATTRIBUTE_NAME:
                    ctx.isInsideOpenTag = true;
                    ctx.currentTagName = tagName;
                    ctx.currentAttributeName = attributeName.toLowerCase();
                    break;
                case ATTRIBUTE_VALUE:
                    ctx.isInsideOpenTag = true;
                    ctx.isInsideAttributeValue = true;
                    ctx.currentTagName = tagName;
                    ctx.currentAttributeName = attributeName.toLowerCase();
                    break;
                case TEXT:
                default:
                    ctx.isInsideText = true;
                    break;
            }
            return ctx;
        }
    }

    @NonNull
    public static HtmlCstContext resolveHtmlFromLease(@Nullable CstLease lease,
                                                      @NonNull String fullText,
                                                      int cursorPos) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return resolveHtml(treePtr, fullText, cursorPos);
    }

    @NonNull
    public static HtmlCstContext resolveHtml(@Nullable ParseResult pr,
                                             @NonNull String fullText,
                                             int cursorPos) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return resolveHtml(treePtr, fullText, cursorPos);
    }

    @NonNull
    private static HtmlCstContext resolveHtml(long treePtr,
                                              @NonNull String fullText,
                                              int cursorPos) {
        String word = extractWordBeforeCursor(fullText, cursorPos);
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            HtmlTagParser.HtmlContext legacy = HtmlTagParser.parseContext(fullText, cursorPos);
            return fromLegacyHtml(legacy, word);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        String[] raw = TreeSitterNativePort.Global.get().getHtmlContext(treePtr, byteOffset);
        if (raw == null || raw.length < 3) {
            HtmlTagParser.HtmlContext legacy = HtmlTagParser.parseContext(fullText, cursorPos);
            return fromLegacyHtml(legacy, word);
        }

        String typeStr = raw[0];
        String tagName = raw[1];
        String attrName = raw[2];

        HtmlContextKind kind;
        if ("COMMENT".equals(typeStr)) kind = HtmlContextKind.COMMENT;
        else if ("TAG".equals(typeStr)) kind = HtmlContextKind.TAG;
        else if ("ATTR_VALUE".equals(typeStr)) kind = HtmlContextKind.ATTRIBUTE_VALUE;
        else if ("ATTR_NAME".equals(typeStr)) kind = HtmlContextKind.ATTRIBUTE_NAME;
        else kind = HtmlContextKind.TEXT;

        return new HtmlCstContext(kind, tagName, attrName, word);
    }

    @NonNull
    public static HtmlTagParser.HtmlContext resolveHtmlContextFromLease(@Nullable CstLease lease,
                                                                        @NonNull String fullText,
                                                                        int cursorPos) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return resolveHtmlContext(treePtr, fullText, cursorPos);
    }

    @NonNull
    public static HtmlTagParser.HtmlContext resolveHtmlContext(@Nullable ParseResult pr,
                                                               @NonNull String fullText,
                                                               int cursorPos) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return resolveHtmlContext(treePtr, fullText, cursorPos);
    }

    @NonNull
    private static HtmlTagParser.HtmlContext resolveHtmlContext(long treePtr,
                                                                @NonNull String fullText,
                                                                int cursorPos) {
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return HtmlTagParser.parseContext(fullText, cursorPos);
        }
        HtmlCstContext cst = resolveHtml(treePtr, fullText, cursorPos);
        HtmlTagParser.HtmlContext ctx = cst.toLegacyHtmlContext();

        // Populate attribute value text, unclosed open-tag stack, and close-tag state
        // because nativeGetHtmlContext only reports the enclosing node category.
        if (cst.kind == HtmlContextKind.ATTRIBUTE_VALUE || cst.kind == HtmlContextKind.ATTRIBUTE_NAME || cst.kind == HtmlContextKind.TEXT) {
            HtmlTagParser.HtmlContext parsed = HtmlTagParser.parseContext(fullText, cursorPos);
            if (parsed.isInsideOpenTag && parsed.isTypingTagName) {
                return parsed;
            }
            if (cst.kind == HtmlContextKind.TEXT && parsed.isInsideOpenTag) {
                return parsed;
            }
            if (cst.kind == HtmlContextKind.ATTRIBUTE_VALUE) {
                ctx.currentAttributeValue = parsed.currentAttributeValue != null
                        ? parsed.currentAttributeValue
                        : extractWordInsideQuotes(fullText, cursorPos);
                ctx.isQuotedAttributeValue = parsed.isQuotedAttributeValue;
                ctx.quoteChar = parsed.quoteChar;
            } else if (parsed.isInsideAttributeValue) {
                // Recover attribute value context inside unclosed quotes where Tree-sitter produces ERROR nodes.
                return parsed;
            }
            if (parsed.isInsideCloseTag) {
                ctx.isInsideCloseTag = true;
                ctx.currentTagName = parsed.currentTagName;
            }
            if (!parsed.openTags.isEmpty()) {
                ctx.openTags = parsed.openTags;
                ctx.unclosedTag = parsed.unclosedTag;
            }
        }
        return ctx;
    }

    /**
     * Checks Tree-sitter CST ancestry to determine whether the cursor lies inside the body
     * of a {@code script_element} or {@code style_element} (and not inside its opening/closing tags).
     */
    @Nullable
    public static String findEmbeddedElementTagFromLease(@Nullable CstLease lease,
                                                         @NonNull String fullText,
                                                         int cursorPos) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return findEmbeddedElementTagAt(treePtr, fullText, cursorPos);
    }

    @Nullable
    public static String findEmbeddedElementTagAt(@Nullable ParseResult pr,
                                                  @NonNull String fullText,
                                                  int cursorPos) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return findEmbeddedElementTagAt(treePtr, fullText, cursorPos);
    }

    @Nullable
    private static String findEmbeddedElementTagAt(long treePtr,
                                                   @NonNull String fullText,
                                                   int cursorPos) {
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return null;
        }
        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        String[] types = TreeSitterNativePort.Global.get().getNodeTypesAtOffset(treePtr, byteOffset);
        if (types == null) {
            return null;
        }
        for (String t : types) {
            if (t == null) continue;
            if ("start_tag".equals(t) || "end_tag".equals(t) || "self_closing_tag".equals(t) || "comment".equals(t)) {
                return null;
            }
            if ("script_element".equals(t)) {
                return "script";
            }
            if ("style_element".equals(t)) {
                return "style";
            }
        }
        return null;
    }

    private static HtmlCstContext fromLegacyHtml(HtmlTagParser.HtmlContext legacy, String word) {
        HtmlContextKind kind;
        if (legacy.isInsideComment) kind = HtmlContextKind.COMMENT;
        else if (legacy.isInsideAttributeValue) kind = HtmlContextKind.ATTRIBUTE_VALUE;
        else if (legacy.isInsideOpenTag && legacy.isTypingTagName) kind = HtmlContextKind.TAG;
        else if (legacy.isInsideOpenTag) kind = HtmlContextKind.ATTRIBUTE_NAME;
        else kind = HtmlContextKind.TEXT;

        String tag = legacy.currentTagName != null ? legacy.currentTagName : "";
        String attr = legacy.currentAttributeName != null ? legacy.currentAttributeName : "";
        return new HtmlCstContext(kind, tag, attr, word);
    }

    // =========================================================================
    // CSS Context Resolution
    // =========================================================================

    public enum CssContextKind {
        PROPERTY_NAME,
        PROPERTY_VALUE,
        SELECTOR,
        MEDIA_FEATURE,
        COMMENT
    }

    public static final class CssCstContext {
        @NonNull public final CssContextKind kind;
        @NonNull public final String propertyName;
        @NonNull public final String word;
        @Nullable public final String enclosingAtRule;

        public CssCstContext(@NonNull CssContextKind kind,
                             @NonNull String propertyName,
                             @NonNull String word) {
            this(kind, propertyName, word, null);
        }

        public CssCstContext(@NonNull CssContextKind kind,
                             @NonNull String propertyName,
                             @NonNull String word,
                             @Nullable String enclosingAtRule) {
            this.kind = Objects.requireNonNull(kind, "kind must not be null");
            this.propertyName = propertyName != null ? propertyName : "";
            this.word = word != null ? word : "";
            this.enclosingAtRule = enclosingAtRule;
        }

        @NonNull
        public CssContextScanner.CssContext toLegacyCssContext() {
            CssContextScanner.ContextType mappedType;
            switch (kind) {
                case PROPERTY_NAME:
                    mappedType = CssContextScanner.ContextType.PROPERTY_NAME;
                    break;
                case PROPERTY_VALUE:
                    mappedType = CssContextScanner.ContextType.PROPERTY_VALUE;
                    break;
                case MEDIA_FEATURE:
                    mappedType = CssContextScanner.ContextType.MEDIA_FEATURE;
                    break;
                case COMMENT:
                case SELECTOR:
                default:
                    mappedType = CssContextScanner.ContextType.SELECTOR;
                    break;
            }
            return new CssContextScanner.CssContext(
                    mappedType,
                    propertyName,
                    false,
                    kind == CssContextKind.COMMENT,
                    false,
                    enclosingAtRule
            );
        }
    }

    @NonNull
    public static CssCstContext resolveCssFromLease(@Nullable CstLease lease,
                                                    @NonNull String fullText,
                                                    int cursorPos,
                                                    boolean isInlineStyle) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return resolveCss(treePtr, fullText, cursorPos, isInlineStyle);
    }

    @NonNull
    public static CssCstContext resolveCss(@Nullable ParseResult pr,
                                           @NonNull String fullText,
                                           int cursorPos,
                                           boolean isInlineStyle) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return resolveCss(treePtr, fullText, cursorPos, isInlineStyle);
    }

    @NonNull
    private static CssCstContext resolveCss(long treePtr,
                                            @NonNull String fullText,
                                            int cursorPos,
                                            boolean isInlineStyle) {
        String word = extractWordBeforeCursor(fullText, cursorPos);
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            CssContextScanner.CssContext legacy = CssContextScanner.scan(fullText, cursorPos, isInlineStyle);
            return fromLegacyCss(legacy, word);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        String[] raw = TreeSitterNativePort.Global.get().getCssContext(treePtr, byteOffset);
        if (raw == null || raw.length < 2) {
            CssContextScanner.CssContext legacy = CssContextScanner.scan(fullText, cursorPos, isInlineStyle);
            return fromLegacyCss(legacy, word);
        }

        String typeStr = raw[0];
        String propName = raw[1];

        CssContextKind kind;
        if ("COMMENT".equals(typeStr)) kind = CssContextKind.COMMENT;
        else if ("PROPERTY_VALUE".equals(typeStr)) kind = CssContextKind.PROPERTY_VALUE;
        else if ("PROPERTY_NAME".equals(typeStr)) kind = CssContextKind.PROPERTY_NAME;
        else if ("MEDIA".equals(typeStr)) kind = CssContextKind.MEDIA_FEATURE;
        else kind = CssContextKind.SELECTOR;

        CssContextScanner.CssContext lexical = CssContextScanner.scan(fullText, cursorPos, isInlineStyle);
        return new CssCstContext(kind, propName, word, lexical.enclosingAtRule);
    }

    @NonNull
    public static CssContextScanner.CssContext resolveCssContextFromLease(@Nullable CstLease lease,
                                                                          @NonNull String fullText,
                                                                          int cursorPos,
                                                                          boolean isInlineStyle) {
        int scanLen = Math.min(cursorPos, fullText.length());
        CssContextScanner.CssContext lexicalPreCheck = CssContextScanner.scan(fullText, scanLen, isInlineStyle);
        if (lexicalPreCheck.isInsideComment
                || lexicalPreCheck.type == CssContextScanner.ContextType.URL_VALUE
                || lexicalPreCheck.isInsideString
                || lexicalPreCheck.type == CssContextScanner.ContextType.MEDIA_FEATURE
                || lexicalPreCheck.type == CssContextScanner.ContextType.AT_RULE
                || lexicalPreCheck.enclosingAtRule != null) {
            return lexicalPreCheck;
        }
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return lexicalPreCheck;
        }
        return resolveCss(treePtr, fullText, cursorPos, isInlineStyle).toLegacyCssContext();
    }

    @NonNull
    public static CssContextScanner.CssContext resolveCssContext(@Nullable ParseResult pr,
                                                                 @NonNull String fullText,
                                                                 int cursorPos,
                                                                 boolean isInlineStyle) {
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return CssContextScanner.scan(fullText, cursorPos, isInlineStyle);
        }
        return resolveCss(pr.getNativeTreeHandle(), fullText, cursorPos, isInlineStyle).toLegacyCssContext();
    }

    private static CssCstContext fromLegacyCss(CssContextScanner.CssContext legacy, String word) {
        CssContextKind kind;
        switch (legacy.type) {
            case PROPERTY_NAME:
                kind = CssContextKind.PROPERTY_NAME;
                break;
            case PROPERTY_VALUE:
                kind = CssContextKind.PROPERTY_VALUE;
                break;
            case MEDIA_FEATURE:
                kind = CssContextKind.MEDIA_FEATURE;
                break;
            default:
                kind = legacy.isInsideComment ? CssContextKind.COMMENT : CssContextKind.SELECTOR;
                break;
        }
        return new CssCstContext(kind, legacy.propertyName != null ? legacy.propertyName : "", word, legacy.enclosingAtRule);
    }

    // =========================================================================
    // Utilities
    // =========================================================================

    // =========================================================================
    // CST Boundary Checks & Scope/Type Recovery
    // =========================================================================

    /**
     * Queries the native Tree-sitter CST ancestry at {@code cursorPos} to determine whether the
     * cursor resides inside a string or template literal segment.
     *
     * @return {@code Boolean.TRUE} inside a literal string segment, {@code Boolean.FALSE} inside
     * {@code template_substitution} or non-string code nodes, or {@code null} when CST data is
     * unavailable or ambiguous under an {@code ERROR} node so callers fall back lexically.
     */
    @Nullable
    public static Boolean isInsideStringLiteralFromLease(@Nullable CstLease lease,
                                                         @NonNull String fullText,
                                                         int cursorPos) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return isInsideStringLiteralCst(treePtr, fullText, cursorPos);
    }

    @Nullable
    public static Boolean isInsideStringLiteralCst(@Nullable ParseResult pr,
                                                   @NonNull String fullText,
                                                   int cursorPos) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return isInsideStringLiteralCst(treePtr, fullText, cursorPos);
    }

    @Nullable
    private static Boolean isInsideStringLiteralCst(long treePtr,
                                                    @NonNull String fullText,
                                                    int cursorPos) {
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return null;
        }
        int clamped = Math.max(0, Math.min(cursorPos, fullText.length()));
        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, clamped);
        String[] types = TreeSitterNativePort.Global.get().getNodeTypesAtOffset(treePtr, byteOffset);
        if (types == null || types.length == 0) {
            return null;
        }

        int skipTemplateStrings = 0;
        for (String t : types) {
            if (t == null) continue;
            if ("template_substitution".equals(t)) {
                skipTemplateStrings++;
                continue;
            }
            if ("template_string".equals(t) && skipTemplateStrings > 0) {
                skipTemplateStrings--;
                continue;
            }
            if ("ERROR".equals(t)) {
                return null;
            }
            if ("template_string".equals(t) || "template_chars".equals(t)) {
                if (!JsContextScanner.isInsidePlainStringLiteral(fullText, cursorPos)) {
                    return null;
                }
                return Boolean.TRUE;
            }
            if ("string".equals(t)
                    || "string_fragment".equals(t)
                    || "string_value".equals(t)
                    || "quoted_attribute_value".equals(t)
                    || "attribute_value".equals(t)) {
                return Boolean.TRUE;
            }
        }
        return Boolean.FALSE;
    }

    /**
     * Queries the native Tree-sitter CST ancestry at {@code cursorPos} to determine whether the
     * cursor sits inside a comment node.
     */
    @Nullable
    public static Boolean isInsideCommentFromLease(@Nullable CstLease lease,
                                                   @NonNull String fullText,
                                                   int cursorPos) {
        long treePtr = (lease != null && !lease.isClosed()) ? lease.nativeTreePtr() : 0L;
        return isInsideCommentCst(treePtr, fullText, cursorPos);
    }

    @Nullable
    public static Boolean isInsideCommentCst(@Nullable ParseResult pr,
                                             @NonNull String fullText,
                                             int cursorPos) {
        long treePtr = (pr != null && !pr.isClosed()) ? pr.getNativeTreeHandle() : 0L;
        return isInsideCommentCst(treePtr, fullText, cursorPos);
    }

    @Nullable
    private static Boolean isInsideCommentCst(long treePtr,
                                              @NonNull String fullText,
                                              int cursorPos) {
        if (treePtr == 0L || !TreeSitterNativePort.Global.get().isAvailable()) {
            return null;
        }
        int clamped = Math.max(0, Math.min(cursorPos, fullText.length()));
        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, clamped);
        String[] types = TreeSitterNativePort.Global.get().getNodeTypesAtOffset(treePtr, byteOffset);
        if (types == null || types.length == 0) {
            return null;
        }

        for (String t : types) {
            if (t == null) continue;
            if (t.contains("comment")) {
                return Boolean.TRUE;
            }
            if ("ERROR".equals(t)) {
                return null;
            }
        }
        return Boolean.FALSE;
    }

    /**
     * Walks the Tree-sitter CST (including partial declarations and unclosed function blocks
     * wrapped in {@code ERROR} nodes) and merges any missing scopes, parameters, variable
     * declarations, and inferred types into {@code scopeTree}, {@code tree}, and {@code varTypeMap}.
     */
    public static void populateScopeAndTypesFromLease(@Nullable CstLease lease,
                                                      @NonNull String source,
                                                      @Nullable ScopeTree scopeTree,
                                                      @Nullable Map<String, String> varTypeMap,
                                                      @Nullable JsSyntaxTree tree) {
        JsSyntaxTree activeTree = tree;
        if ((activeTree == null || activeTree.nodeCount <= 1)
                && lease != null && !lease.isClosed() && lease.nativeTreePtr() != 0L && TreeSitterNativePort.Global.get().isAvailable()) {
            activeTree = JsCstSupport.tree(lease);
        }
        populateScopeAndTypesInternal(activeTree, source, scopeTree, varTypeMap);
    }

    public static void populateScopeAndTypesFromCst(@Nullable ParseResult pr,
                                                    @NonNull String source,
                                                    @Nullable ScopeTree scopeTree,
                                                    @Nullable Map<String, String> varTypeMap,
                                                    @Nullable JsSyntaxTree tree) {
        JsSyntaxTree activeTree = tree;
        if ((activeTree == null || activeTree.nodeCount <= 1)
                && pr != null && !pr.isClosed() && pr.getNativeTreeHandle() != 0L && TreeSitterNativePort.Global.get().isAvailable()) {
            activeTree = JsCstSupport.tree(pr);
        }
        populateScopeAndTypesInternal(activeTree, source, scopeTree, varTypeMap);
    }

    private static void populateScopeAndTypesInternal(@Nullable JsSyntaxTree activeTree,
                                                      @NonNull String source,
                                                      @Nullable ScopeTree scopeTree,
                                                      @Nullable Map<String, String> varTypeMap) {
        if (source == null || source.isEmpty() || scopeTree == null) {
            return;
        }

        boolean treeModified = false;

        // First transfer type annotations already present on flattened CST nodes.
        if (activeTree != null && varTypeMap != null) {
            for (int id = 1; id < activeTree.nodeCount; id++) {
                int type = activeTree.nodeType[id];
                if (type == JsSyntaxTree.N_VAR_DECL || type == JsSyntaxTree.N_PARAM) {
                    String name = activeTree.nodeName[id];
                    String ann = activeTree.nodeTypeAnn[id];
                    if (name != null && !name.isEmpty() && ann != null && !ann.isEmpty()) {
                        varTypeMap.putIfAbsent(name, ann);
                    }
                }
            }
        }

        // Second, run an error-resilient forward scan to recover unclosed blocks and incomplete
        // variable/function/parameter nodes that parser error recovery may have dropped.
        int len = source.length();
        Deque<ScopeFrame> scopeStack = new ArrayDeque<>();
        int rootBlockId = 0;
        scopeStack.push(new ScopeFrame(0, rootBlockId, 0));

        int parenDepth = 0;
        int bracketDepth = 0;
        boolean statementStart = true;

        for (int i = 0; i < len; ) {
            char c = source.charAt(i);

            // Skip comments safely
            if (c == '/' && i + 1 < len) {
                char next = source.charAt(i + 1);
                if (next == '/') {
                    int nl = source.indexOf('\n', i + 2);
                    i = (nl < 0) ? len : nl + 1;
                    statementStart = true;
                    continue;
                }
                if (next == '*') {
                    int endComment = source.indexOf("*/", i + 2);
                    i = (endComment < 0) ? len : endComment + 2;
                    continue;
                }
            }

            // Skip strings and template literals (descending into ${...} braces cleanly)
            if (c == '\'' || c == '"' || c == '`') {
                i = skipStringOrTemplateHeader(source, i, scopeStack, activeTree);
                statementStart = false;
                continue;
            }

            if (c == '(') {
                parenDepth++;
                statementStart = false;
                i++;
                continue;
            }
            if (c == ')') {
                if (parenDepth > 0) parenDepth--;
                statementStart = false;
                i++;
                continue;
            }
            if (c == '[') {
                bracketDepth++;
                statementStart = false;
                i++;
                continue;
            }
            if (c == ']') {
                if (bracketDepth > 0) bracketDepth--;
                statementStart = false;
                i++;
                continue;
            }

            if (c == '{') {
                ScopeFrame top = scopeStack.peek();
                int existingScope = findScopeStartingNear(scopeTree, activeTree, i);
                int blockNodeId = findBlockNodeNear(activeTree, i);
                if (existingScope == 0 && blockNodeId > 0
                        && scopeTree.nodeToScope != null
                        && blockNodeId < scopeTree.nodeToScope.length) {
                    existingScope = scopeTree.nodeToScope[blockNodeId];
                }
                if (existingScope > 0) {
                    scopeStack.push(new ScopeFrame(existingScope, blockNodeId, i));
                } else if (isLikelyObjectLiteralBrace(source, i)) {
                    scopeStack.push(new ScopeFrame(top.scopeId, top.nodeId, i));
                } else if (activeTree != null) {
                    int parentAstNode = top.nodeId;
                    blockNodeId = activeTree.addNode(JsSyntaxTree.N_BLOCK, i, len, parentAstNode, null, null, 0);
                    int newScope = scopeTree.addScope(top.scopeId, blockNodeId);
                    scopeTree.setNodeScope(blockNodeId, newScope);
                    scopeStack.push(new ScopeFrame(newScope, blockNodeId, i));
                    treeModified = true;
                } else {
                    int newScope = scopeTree.addScope(top.scopeId, 0);
                    scopeStack.push(new ScopeFrame(newScope, 0, i));
                }
                statementStart = true;
                i++;
                continue;
            }

            if (c == '}') {
                if (scopeStack.size() > 1) {
                    scopeStack.pop();
                }
                statementStart = true;
                i++;
                continue;
            }

            if (c == ';' || c == '\n') {
                if (parenDepth == 0 && bracketDepth == 0) {
                    statementStart = true;
                }
                i++;
                continue;
            }

            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }

            if (parenDepth == 0 && bracketDepth == 0 && statementStart && isJsWordStart(c)) {
                int wordEnd = i + 1;
                while (wordEnd < len && isJsWordPart(source.charAt(wordEnd))) {
                    wordEnd++;
                }
                String kw = source.substring(i, wordEnd);

                if ("async".equals(kw)) {
                    int afterAsync = skipHorizontalWs(source, wordEnd);
                    if (matchesWordAt(source, afterAsync, "function")) {
                        i = afterAsync;
                        continue;
                    }
                }

                if ("function".equals(kw)) {
                    FunctionHeaderResult fnRes = parseFunctionHeader(source, i, wordEnd, len, scopeStack.peek(),
                            scopeTree, activeTree, varTypeMap);
                    if (fnRes != null) {
                        if (fnRes.treeModified) treeModified = true;
                        if (fnRes.pushedScope != null) {
                            scopeStack.push(fnRes.pushedScope);
                        }
                        statementStart = true;
                        i = fnRes.nextIndex;
                        continue;
                    }
                }

                if ("const".equals(kw) || "let".equals(kw) || "var".equals(kw)) {
                    VarDeclResult varRes = parsePartialVarDeclarations(source, kw, i, wordEnd, len,
                            scopeStack.peek(), scopeTree, activeTree, varTypeMap);
                    if (varRes != null) {
                        if (varRes.treeModified) treeModified = true;
                        statementStart = varRes.nextEndsStatement;
                        i = varRes.nextIndex;
                        continue;
                    }
                }

                if ("for".equals(kw) && activeTree != null) {
                    FunctionHeaderResult forRes = parsePartialForHeader(source, i, wordEnd, len,
                            scopeStack.peek(), scopeTree, activeTree);
                    if (forRes != null) {
                        if (forRes.treeModified) treeModified = true;
                        if (forRes.pushedScope != null) scopeStack.push(forRes.pushedScope);
                        statementStart = true;
                        i = forRes.nextIndex;
                        continue;
                    }
                }

                if ("catch".equals(kw) && activeTree != null) {
                    FunctionHeaderResult catchRes = parsePartialCatchHeader(source, i, wordEnd, len,
                            scopeStack.peek(), scopeTree, activeTree, varTypeMap);
                    if (catchRes != null) {
                        if (catchRes.treeModified) treeModified = true;
                        if (catchRes.pushedScope != null) scopeStack.push(catchRes.pushedScope);
                        statementStart = true;
                        i = catchRes.nextIndex;
                        continue;
                    }
                }

                statementStart = false;
                i = wordEnd;
                continue;
            }

            statementStart = false;
            i++;
        }

        // Extend unclosed open scopes at EOF so cursor queries at source.length() resolve inside them.
        for (ScopeFrame frame : scopeStack) {
            if (frame.scopeId > 0) {
                scopeTree.markScopeUnclosed(frame.scopeId);
                if (activeTree != null && frame.nodeId > 0 && frame.nodeId < activeTree.nodeCount) {
                    if (activeTree.nodeEnd[frame.nodeId] < len) {
                        activeTree.nodeEnd[frame.nodeId] = len;
                        treeModified = true;
                    }
                }
            }
        }

        if (treeModified && activeTree != null) {
            activeTree.buildNodesByOffset();
        }
    }

    private static final class ScopeFrame {
        final int scopeId;
        final int nodeId;
        final int openOffset;

        ScopeFrame(int scopeId, int nodeId, int openOffset) {
            this.scopeId = scopeId;
            this.nodeId = nodeId;
            this.openOffset = openOffset;
        }
    }

    private static final class FunctionHeaderResult {
        final ScopeFrame pushedScope;
        final int nextIndex;
        final boolean treeModified;

        FunctionHeaderResult(ScopeFrame pushedScope, int nextIndex, boolean treeModified) {
            this.pushedScope = pushedScope;
            this.nextIndex = nextIndex;
            this.treeModified = treeModified;
        }
    }

    private static final class VarDeclResult {
        final int nextIndex;
        final boolean nextEndsStatement;
        final boolean treeModified;

        VarDeclResult(int nextIndex, boolean nextEndsStatement, boolean treeModified) {
            this.nextIndex = nextIndex;
            this.nextEndsStatement = nextEndsStatement;
            this.treeModified = treeModified;
        }
    }

    private static FunctionHeaderResult parseFunctionHeader(String source,
                                                              int fnStart,
                                                              int afterFn,
                                                              int len,
                                                              ScopeFrame outerFrame,
                                                              ScopeTree scopeTree,
                                                              JsSyntaxTree tree,
                                                              Map<String, String> varTypeMap) {
        int p = skipWsAndCommentsForward(source, afterFn, len);
        if (p < len && source.charAt(p) == '*') {
            p = skipWsAndCommentsForward(source, p + 1, len);
        }

        String fnName = null;
        int nameStart = p;
        if (p < len && isJsWordStart(source.charAt(p))) {
            int ne = p + 1;
            while (ne < len && isJsWordPart(source.charAt(ne))) ne++;
            fnName = source.substring(p, ne);
            p = skipWsAndCommentsForward(source, ne, len);
        }

        if (p >= len || source.charAt(p) != '(') {
            return null;
        }
        int paramsStart = p + 1;
        int paramsEnd = findMatchingDelimForward(source, p, '(', ')', len);
        if (paramsEnd < 0) {
            paramsEnd = len;
        }
        String rawParams = (paramsEnd > paramsStart) ? source.substring(paramsStart, paramsEnd) : "";

        int afterParams = (paramsEnd < len) ? skipWsAndCommentsForward(source, paramsEnd + 1, len) : len;
        // Skip TypeScript return type annotation `: Type` before '{'
        if (afterParams < len && source.charAt(afterParams) == ':') {
            int scan = afterParams + 1;
            int angle = 0;
            int paren = 0;
            int brack = 0;
            while (scan < len) {
                char sc = source.charAt(scan);
                if (sc == '<') angle++;
                else if (sc == '>' && angle > 0) angle--;
                else if (sc == '(') paren++;
                else if (sc == ')' && paren > 0) paren--;
                else if (sc == '[') brack++;
                else if (sc == ']' && brack > 0) brack--;
                else if ((sc == '{' || sc == '\n') && angle == 0 && paren == 0 && brack == 0) {
                    break;
                }
                scan++;
            }
            afterParams = skipWsAndCommentsForward(source, scan, len);
        }

        if (afterParams >= len || source.charAt(afterParams) != '{') {
            return null;
        }

        boolean modified = false;
        int funcNodeId = findFuncNodeNear(tree, fnStart, nameStart);
        int funcScope = 0;

        if (funcNodeId > 0 && scopeTree.nodeToScope != null && funcNodeId < scopeTree.nodeToScope.length) {
            // Find child scope owned by this function or its immediate N_BLOCK
            funcScope = findScopeForFunction(scopeTree, tree, funcNodeId, afterParams);
        }

        if (funcNodeId <= 0 && tree != null) {
            funcNodeId = tree.addNode(JsSyntaxTree.N_FUNC_DECL, fnStart, len, outerFrame.nodeId, fnName, null, 0);
            modified = true;
        }
        if (fnName != null && !fnName.isEmpty() && !hasSymbolInScope(scopeTree, fnName, outerFrame.scopeId)) {
            int declId = funcNodeId > 0 ? funcNodeId : 0;
            scopeTree.setNodeScope(declId, outerFrame.scopeId);
            scopeTree.addSymbol(fnName, outerFrame.scopeId, declId, JsSyntaxTree.N_FUNC_DECL);
        }

        if (funcScope <= 0) {
            funcScope = scopeTree.addScope(outerFrame.scopeId, funcNodeId);
        }

        // Ensure all parameters are recorded in funcScope with inferred default types
        if (!rawParams.isEmpty()) {
            List<String> paramParts = splitTopLevelCommaSegments(rawParams);
            int paramCursor = paramsStart;
            for (String rawParam : paramParts) {
                String trimmed = rawParam.trim();
                if (!trimmed.isEmpty()) {
                    boolean isRest = trimmed.startsWith("...");
                    if (isRest) trimmed = trimmed.substring(3).trim();
                    String defaultExpr = null;
                    int eqIdx = findTopLevelChar(trimmed, '=');
                    if (eqIdx > 0) {
                        defaultExpr = trimmed.substring(eqIdx + 1).trim();
                        trimmed = trimmed.substring(0, eqIdx).trim();
                    }
                    String tsType = null;
                    int colonIdx = findTopLevelChar(trimmed, ':');
                    if (colonIdx > 0) {
                        tsType = trimmed.substring(colonIdx + 1).trim();
                        trimmed = trimmed.substring(0, colonIdx).trim();
                    }
                    if (trimmed.endsWith("?")) {
                        trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
                    }
                    if (!trimmed.isEmpty() && isJsIdentifier(trimmed)) {
                        String pType = (tsType != null && !tsType.isEmpty())
                                ? tsType
                                : (defaultExpr != null ? inferExprTypeSafe(defaultExpr, tree, scopeTree, varTypeMap) : null);
                        if (!hasSymbolInScope(scopeTree, trimmed, funcScope)) {
                            int extra = isRest ? JsSyntaxTree.FLAG_REST : (defaultExpr != null ? JsSyntaxTree.FLAG_DEFAULT : 0);
                            int pId = (tree != null)
                                    ? tree.addNode(JsSyntaxTree.N_PARAM, paramCursor, Math.min(len, paramCursor + trimmed.length()),
                                    funcNodeId, trimmed, pType, extra)
                                    : 0;
                            if (pId > 0) {
                                scopeTree.setNodeScope(pId, funcScope);
                                modified = true;
                            }
                            scopeTree.addSymbol(trimmed, funcScope, pId, JsSyntaxTree.N_PARAM);
                        }
                        if (pType != null && !pType.isEmpty() && varTypeMap != null) {
                            varTypeMap.putIfAbsent(trimmed, pType);
                        }
                    }
                }
                paramCursor += rawParam.length() + 1;
            }
        }

        return new FunctionHeaderResult(new ScopeFrame(funcScope, funcNodeId, afterParams), afterParams + 1, modified);
    }

    private static VarDeclResult parsePartialVarDeclarations(String source,
                                                             String kw,
                                                             int declStart,
                                                             int afterKw,
                                                             int len,
                                                             ScopeFrame activeFrame,
                                                             ScopeTree scopeTree,
                                                             JsSyntaxTree tree,
                                                             Map<String, String> varTypeMap) {
        int extraFlag = "const".equals(kw) ? JsSyntaxTree.FLAG_CONST
                : ("let".equals(kw) ? JsSyntaxTree.FLAG_LET : JsSyntaxTree.FLAG_VAR);
        int p = skipWsAndCommentsForward(source, afterKw, len);
        if (p >= len) {
            return null;
        }
        if (source.charAt(p) == '{') {
            return parseDestructuredVarDeclarations(source, kw, declStart, p, len, activeFrame, scopeTree, tree, varTypeMap);
        }
        if (!isJsWordStart(source.charAt(p))) {
            return null;
        }
        int nameStart = p;
        int nameEnd = p + 1;
        while (nameEnd < len && isJsWordPart(source.charAt(nameEnd))) nameEnd++;
        String varName = source.substring(nameStart, nameEnd);
        if (varName.isEmpty()) return null;

        int cursor = skipWsAndCommentsForward(source, nameEnd, len);
        String explicitType = null;
        if (cursor < len && source.charAt(cursor) == ':') {
            int tStart = skipWsAndCommentsForward(source, cursor + 1, len);
            int scan = tStart;
            int angle = 0;
            int paren = 0;
            int brack = 0;
            int brace = 0;
            while (scan < len) {
                char sc = source.charAt(scan);
                if (sc == '<') angle++;
                else if (sc == '>' && angle > 0) angle--;
                else if (sc == '(') paren++;
                else if (sc == ')' && paren > 0) paren--;
                else if (sc == '[') brack++;
                else if (sc == ']' && brack > 0) brack--;
                else if (sc == '{') brace++;
                else if (sc == '}' && brace > 0) brace--;
                else if (angle == 0 && paren == 0 && brack == 0 && brace == 0
                        && (sc == '=' || sc == ';' || sc == '\n')) {
                    break;
                }
                scan++;
            }
            if (scan > tStart) {
                explicitType = source.substring(tStart, scan).trim();
            }
            cursor = skipWsAndCommentsForward(source, scan, len);
        }

        String rhsExpr = null;
        int declEnd = nameEnd;
        boolean endedStatement = false;
        if (cursor < len && source.charAt(cursor) == '=' && (cursor + 1 >= len || (source.charAt(cursor + 1) != '>' && source.charAt(cursor + 1) != '='))) {
            int rhsStart = skipWsAndCommentsForward(source, cursor + 1, len);
            int rhsEnd = findInitializerEndForward(source, rhsStart, len);
            if (rhsEnd > rhsStart) {
                rhsExpr = source.substring(rhsStart, rhsEnd).trim();
            }
            declEnd = rhsEnd;
            if (rhsEnd < len && (source.charAt(rhsEnd) == ';' || source.charAt(rhsEnd) == '\n')) {
                endedStatement = true;
            }
        } else if (cursor < len && (source.charAt(cursor) == ';' || source.charAt(cursor) == '\n')) {
            declEnd = cursor;
            endedStatement = true;
        }

        String inferredType = (explicitType != null && !explicitType.isEmpty())
                ? explicitType
                : (rhsExpr != null && !rhsExpr.isEmpty() ? inferExprTypeSafe(rhsExpr, tree, scopeTree, varTypeMap) : null);

        boolean modified = false;
        int declNodeId = findVarDeclNodeInScope(scopeTree, tree, varName, activeFrame.scopeId);
        if (declNodeId <= 0 && tree != null) {
            declNodeId = tree.addNode(JsSyntaxTree.N_VAR_DECL, declStart, Math.max(nameEnd, declEnd),
                    activeFrame.nodeId, varName, inferredType, extraFlag);
            scopeTree.setNodeScope(declNodeId, activeFrame.scopeId);
            scopeTree.addSymbol(varName, activeFrame.scopeId, declNodeId, JsSyntaxTree.N_VAR_DECL);
            modified = true;
        } else if (!hasSymbolInScope(scopeTree, varName, activeFrame.scopeId)) {
            scopeTree.addSymbol(varName, activeFrame.scopeId, Math.max(0, declNodeId), JsSyntaxTree.N_VAR_DECL);
        }

        if (inferredType != null && !inferredType.isEmpty()) {
            if (tree != null && declNodeId > 0 && declNodeId < tree.nodeCount
                    && (tree.nodeTypeAnn[declNodeId] == null || tree.nodeTypeAnn[declNodeId].isEmpty())) {
                tree.nodeTypeAnn[declNodeId] = inferredType;
            }
            if (varTypeMap != null) {
                String normalized = inferredType.startsWith("@") || inferredType.contains("SHAPE")
                        ? inferredType
                        : normalizeRecoveredType(inferredType);
                varTypeMap.putIfAbsent(varName, normalized);
            }
        }

        int advanceTo = Math.max(nameEnd, declEnd);
        if (advanceTo < len && source.charAt(advanceTo) == ';') {
            advanceTo++;
            endedStatement = true;
        }
        return new VarDeclResult(advanceTo, endedStatement, modified);
    }

    private static VarDeclResult parseDestructuredVarDeclarations(String source,
                                                                 String kw,
                                                                 int declStart,
                                                                 int braceStart,
                                                                 int len,
                                                                 ScopeFrame activeFrame,
                                                                 ScopeTree scopeTree,
                                                                 JsSyntaxTree tree,
                                                                 Map<String, String> varTypeMap) {
        int extraFlag = "const".equals(kw) ? JsSyntaxTree.FLAG_CONST
                : ("let".equals(kw) ? JsSyntaxTree.FLAG_LET : JsSyntaxTree.FLAG_VAR);

        int braceDepth = 0;
        int closeBrace = -1;
        for (int i = braceStart; i < len; i++) {
            char c = source.charAt(i);
            if (c == '{') braceDepth++;
            else if (c == '}') {
                braceDepth--;
                if (braceDepth == 0) {
                    closeBrace = i;
                    break;
                }
            } else if (c == ';' || c == '\n') {
                if (braceDepth == 0) break;
            }
        }
        if (closeBrace <= braceStart) return null;

        int eqPos = skipWsAndCommentsForward(source, closeBrace + 1, len);
        if (eqPos >= len || source.charAt(eqPos) != '=') return null;

        int rhsStart = skipWsAndCommentsForward(source, eqPos + 1, len);
        int rhsEnd = findInitializerEndForward(source, rhsStart, len);
        if (rhsEnd <= rhsStart) return null;

        String rhsExpr = source.substring(rhsStart, rhsEnd).trim();
        boolean endedStatement = (rhsEnd < len && (source.charAt(rhsEnd) == ';' || source.charAt(rhsEnd) == '\n'));

        boolean modified = false;
        int destructureNode = 0;
        if (tree != null) {
            destructureNode = tree.addNode(JsSyntaxTree.N_VAR_DECL, braceStart, rhsEnd, activeFrame.nodeId, "{destructure}", null, extraFlag);
            tree.addNode(JsSyntaxTree.N_STATEMENT, rhsStart, rhsEnd, destructureNode, rhsExpr, null, 0);
            modified = true;
        }

        String pattern = source.substring(braceStart + 1, closeBrace);
        parseDestructurePatternBindings(source, pattern, braceStart + 1, destructureNode, "", activeFrame, scopeTree, tree, varTypeMap, extraFlag);

        int nextIdx = rhsEnd + (endedStatement ? 1 : 0);
        return new VarDeclResult(nextIdx, endedStatement, modified);
    }

    private static void parseDestructurePatternBindings(String source,
                                                        String pattern,
                                                        int baseOffset,
                                                        int destructureNode,
                                                        String propPrefix,
                                                        ScopeFrame activeFrame,
                                                        ScopeTree scopeTree,
                                                        JsSyntaxTree tree,
                                                        Map<String, String> varTypeMap,
                                                        int extraFlag) {
        if (pattern == null || pattern.isEmpty()) return;
        int n = pattern.length();
        int i = 0;
        while (i < n) {
            while (i < n && (Character.isWhitespace(pattern.charAt(i)) || pattern.charAt(i) == ',')) i++;
            if (i >= n) break;

            if (!isJsWordStart(pattern.charAt(i))) {
                i++;
                continue;
            }
            int idStart = i;
            while (i < n && isJsWordPart(pattern.charAt(i))) i++;
            String firstId = pattern.substring(idStart, i);

            while (i < n && Character.isWhitespace(pattern.charAt(i))) i++;

            String propName = firstId;
            String varName = firstId;

            if (i < n && pattern.charAt(i) == ':') {
                i++;
                while (i < n && Character.isWhitespace(pattern.charAt(i))) i++;
                if (i < n && pattern.charAt(i) == '{') {
                    int subBraceStart = i;
                    int subDepth = 0;
                    int subClose = -1;
                    for (int j = subBraceStart; j < n; j++) {
                        if (pattern.charAt(j) == '{') subDepth++;
                        else if (pattern.charAt(j) == '}') {
                            subDepth--;
                            if (subDepth == 0) {
                                subClose = j;
                                break;
                            }
                        }
                    }
                    if (subClose > subBraceStart) {
                        String subPattern = pattern.substring(subBraceStart + 1, subClose);
                        String nextPrefix = propPrefix.isEmpty() ? (propName + ".") : (propPrefix + propName + ".");
                        parseDestructurePatternBindings(source, subPattern, baseOffset + subBraceStart + 1, destructureNode, nextPrefix, activeFrame, scopeTree, tree, varTypeMap, extraFlag);
                        i = subClose + 1;
                        continue;
                    }
                } else if (i < n && isJsWordStart(pattern.charAt(i))) {
                    int aliasStart = i;
                    while (i < n && isJsWordPart(pattern.charAt(i))) i++;
                    varName = pattern.substring(aliasStart, i);
                }
            }

            while (i < n && Character.isWhitespace(pattern.charAt(i))) i++;
            if (i < n && pattern.charAt(i) == '=') {
                i++;
                int paren = 0, brack = 0, brace = 0;
                while (i < n) {
                    char sc = pattern.charAt(i);
                    if (sc == '(') paren++;
                    else if (sc == ')' && paren > 0) paren--;
                    else if (sc == '[') brack++;
                    else if (sc == ']' && brack > 0) brack--;
                    else if (sc == '{') brace++;
                    else if (sc == '}' && brace > 0) brace--;
                    else if (paren == 0 && brack == 0 && brace == 0 && sc == ',') {
                        break;
                    }
                    i++;
                }
            }

            if (!varName.isEmpty() && isJsIdentifier(varName)) {
                String fullProp = propPrefix.isEmpty() ? propName : (propPrefix + propName);
                int absStart = baseOffset + idStart;
                int absEnd = absStart + varName.length();
                int dNode = 0;
                if (tree != null && destructureNode > 0) {
                    dNode = tree.addNode(JsSyntaxTree.N_VAR_DECL, absStart, absEnd, destructureNode, varName, "@DESTRUCTURE_PROP:" + fullProp, extraFlag);
                    if (scopeTree != null) {
                        scopeTree.setNodeScope(dNode, activeFrame.scopeId);
                    }
                }
                if (scopeTree != null && !hasSymbolInScope(scopeTree, varName, activeFrame.scopeId)) {
                    scopeTree.addSymbol(varName, activeFrame.scopeId, dNode, JsSyntaxTree.N_VAR_DECL);
                }
                if (varTypeMap != null) {
                    varTypeMap.put(varName, "@DESTRUCTURE_PROP:" + fullProp);
                }
            }
        }
    }

    private static String normalizeRecoveredType(String type) {
        if (type == null || type.isEmpty()) return type;
        switch (type) {
            case "string":
            case "String":
                return "@STRING";
            case "number":
            case "Number":
                return "@NUMBER";
            case "boolean":
            case "Boolean":
                return "@BOOLEAN";
            case "Date":
                return "@DATE";
            case "Map":
                return "@MAP";
            case "Set":
                return "@SET";
            case "RegExp":
                return "@REGEXP";
            case "Promise":
                return "@PROMISE";
            default:
                return type;
        }
    }

    private static String inferExprTypeSafe(String rhs,
                                            JsSyntaxTree tree,
                                            ScopeTree scopeTree,
                                            Map<String, String> varTypeMap) {
        if (rhs == null || rhs.isEmpty()) return null;
        try {
            String t = JsTypeInference.inferFromText(rhs, tree, scopeTree, varTypeMap);
            if (t != null && !t.isEmpty()) {
                return t;
            }
        } catch (Throwable ignored) {
        }
        if (rhs.startsWith("\"") || rhs.startsWith("'") || rhs.startsWith("`")) {
            return "@STRING";
        }
        if (rhs.startsWith("document.getElementById") || rhs.startsWith("document.querySelector(")
                || rhs.startsWith("document.createElement")) {
            return "@DOM_ELEMENT";
        }
        if (rhs.startsWith("document.querySelectorAll") || rhs.startsWith("document.getElementsBy")) {
            return "@NODE_LIST";
        }
        return null;
    }

    private static int findInitializerEndForward(String source, int start, int len) {
        int paren = 0;
        int brack = 0;
        int brace = 0;
        int i = start;
        while (i < len) {
            char c = source.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipStringLiteralForward(source, i, len);
                continue;
            }
            if (c == '/' && i + 1 < len) {
                char n = source.charAt(i + 1);
                if (n == '/') {
                    int nl = source.indexOf('\n', i + 2);
                    i = (nl < 0) ? len : nl;
                    continue;
                }
                if (n == '*') {
                    int ce = source.indexOf("*/", i + 2);
                    i = (ce < 0) ? len : ce + 2;
                    continue;
                }
            }
            if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '[') brack++;
            else if (c == ']' && brack > 0) brack--;
            else if (c == '{') brace++;
            else if (c == '}') {
                if (brace > 0) {
                    brace--;
                } else if (paren == 0 && brack == 0) {
                    return i;
                }
            } else if (paren == 0 && brack == 0 && brace == 0) {
                if (c == ';') return i;
                if (c == '\n') {
                    int nextNonWs = skipWsAndCommentsForward(source, i + 1, len);
                    if (nextNonWs < len) {
                        char nc = source.charAt(nextNonWs);
                        if (nc == '.' || nc == '?' || nc == '+' || nc == '-' || nc == '*'
                                || nc == '/' || nc == '|' || nc == '&') {
                            i = nextNonWs;
                            continue;
                        }
                    }
                    return i;
                }
            }
            i++;
        }
        return len;
    }

    private static int skipStringOrTemplateHeader(String source,
                                                int start,
                                                Deque<ScopeFrame> scopeStack,
                                                JsSyntaxTree tree) {
        char quote = source.charAt(start);
        int len = source.length();
        if (quote != '`') {
            return skipStringLiteralForward(source, start, len);
        }
        int i = start + 1;
        int braceDepth = 0;
        while (i < len) {
            char c = source.charAt(i);
            if (c == '\\' && i + 1 < len) {
                i += 2;
                continue;
            }
            if (braceDepth == 0) {
                if (c == '`') {
                    return i + 1;
                }
                if (c == '$' && i + 1 < len && source.charAt(i + 1) == '{') {
                    braceDepth = 1;
                    i += 2;
                    continue;
                }
            } else {
                if (c == '\'' || c == '"') {
                    i = skipStringLiteralForward(source, i, len);
                    continue;
                }
                if (c == '`') {
                    i = skipStringOrTemplateHeader(source, i, scopeStack, tree);
                    continue;
                }
                if (c == '{') braceDepth++;
                else if (c == '}') braceDepth--;
            }
            i++;
        }
        return len;
    }

    private static int skipStringLiteralForward(String source, int start, int len) {
        char quote = source.charAt(start);
        int i = start + 1;
        while (i < len) {
            char c = source.charAt(i);
            if (c == '\\' && i + 1 < len) {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            if (quote != '`' && c == '\n') {
                return i;
            }
            i++;
        }
        return len;
    }

    private static int findDotOffsetBeforeWord(String text, int cursorPos, int wordLen) {
        if (text == null || cursorPos <= 0) return -1;
        int idx = Math.min(cursorPos - wordLen - 1, text.length() - 1);
        while (idx >= 0 && Character.isWhitespace(text.charAt(idx))) {
            idx--;
        }
        return (idx >= 0 && text.charAt(idx) == '.') ? idx : Math.max(-1, cursorPos - wordLen - 1);
    }

    private static int findScopeStartingNear(ScopeTree scopeTree, JsSyntaxTree tree, int braceOffset) {
        if (tree == null || scopeTree == null) return 0;
        for (int s = 1; s < scopeTree.scopeCount; s++) {
            int nid = scopeTree.scopeNode[s];
            if (nid > 0 && nid < tree.nodeCount && Math.abs(tree.nodeStart[nid] - braceOffset) <= 2) {
                return s;
            }
        }
        return 0;
    }

    private static boolean isLikelyObjectLiteralBrace(String source, int braceOffset) {
        int i = braceOffset - 1;
        while (i >= 0 && Character.isWhitespace(source.charAt(i))) {
            i--;
        }
        if (i < 0) return false;
        char prev = source.charAt(i);
        if (prev == ',' || prev == '(' || prev == '[' || prev == '?' || prev == ':') {
            return true;
        }
        if (prev == '=' && !(i > 0 && source.charAt(i - 1) == '>')) {
            return true;
        }
        if (i >= 5 && source.regionMatches(i - 5, "return", 0, 6)) {
            return i == 5 || !isJsWordPart(source.charAt(i - 6));
        }
        return false;
    }

    private static int findNodeNearByType(JsSyntaxTree tree, int nodeType, int offset) {
        if (tree == null) return 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == nodeType && Math.abs(tree.nodeStart[i] - offset) <= 2) {
                return i;
            }
        }
        return 0;
    }

    @Nullable
    private static FunctionHeaderResult parsePartialForHeader(
            String source,
            int forStart,
            int afterFor,
            int len,
            ScopeFrame parentFrame,
            ScopeTree scopeTree,
            JsSyntaxTree activeTree) {
        int p = skipHorizontalWs(source, afterFor);
        if (p < len && matchesWordAt(source, p, "await")) {
            p = skipHorizontalWs(source, p + 5);
        }
        if (p >= len || source.charAt(p) != '(') return null;
        int closeParen = findMatchingParenForward(source, p, len);
        if (closeParen < 0) return null;
        int afterParen = skipHorizontalWs(source, closeParen + 1);
        if (afterParen >= len || source.charAt(afterParen) != '{') return null;

        if (findNodeNearByType(activeTree, JsSyntaxTree.N_FOR_STMT, forStart) > 0) {
            return null;
        }
        String header = source.substring(p + 1, closeParen).trim();
        int ofIdx = -1;
        boolean isForOf = false;
        int inIdx = -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(?:const|let|var)\\s+([A-Za-z_$][A-Za-z0-9_$]*)\\s+(of|in)\\s+(.+)$", java.util.regex.Pattern.DOTALL)
                .matcher(header);
        if (!m.find()) return null;
        String varName = m.group(1);
        isForOf = "of".equals(m.group(2));
        String rhs = m.group(3).trim();
        if (rhs.isEmpty()) return null;

        int forNodeId = activeTree.addNode(JsSyntaxTree.N_FOR_STMT, forStart, len, parentFrame.nodeId, null, null, 0);
        int forScope = scopeTree.addScope(parentFrame.scopeId, forNodeId);
        scopeTree.setNodeScope(forNodeId, forScope);

        String ann = isForOf ? "@ELEMENT_OF:" + rhs : "@STRING";
        int varId = activeTree.addNode(JsSyntaxTree.N_VAR_DECL, p + 1, closeParen, forNodeId, varName, ann, JsSyntaxTree.FLAG_CONST);
        scopeTree.setNodeScope(varId, forScope);
        scopeTree.addSymbol(varName, forScope, varId, JsSyntaxTree.N_VAR_DECL);

        return new FunctionHeaderResult(new ScopeFrame(forScope, forNodeId, afterParen), afterParen + 1, true);
    }

    @Nullable
    private static FunctionHeaderResult parsePartialCatchHeader(
            String source,
            int catchStart,
            int afterCatch,
            int len,
            ScopeFrame parentFrame,
            ScopeTree scopeTree,
            JsSyntaxTree activeTree,
            @Nullable Map<String, String> varTypeMap) {
        int p = skipHorizontalWs(source, afterCatch);
        if (p >= len || source.charAt(p) != '(') return null;
        int closeParen = findMatchingParenForward(source, p, len);
        if (closeParen < 0) return null;
        int afterParen = skipHorizontalWs(source, closeParen + 1);
        if (afterParen >= len || source.charAt(afterParen) != '{') return null;

        if (findNodeNearByType(activeTree, JsSyntaxTree.N_CATCH_CLAUSE, catchStart) > 0) {
            return null;
        }
        String paramRaw = source.substring(p + 1, closeParen).trim();
        if (paramRaw.isEmpty() || !isJsWordStart(paramRaw.charAt(0))) return null;
        int endId = 1;
        while (endId < paramRaw.length() && isJsWordPart(paramRaw.charAt(endId))) endId++;
        String paramName = paramRaw.substring(0, endId);

        int catchNodeId = activeTree.addNode(JsSyntaxTree.N_CATCH_CLAUSE, catchStart, len, parentFrame.nodeId, null, null, 0);
        int catchScope = scopeTree.addScope(parentFrame.scopeId, catchNodeId);
        scopeTree.setNodeScope(catchNodeId, catchScope);

        int paramId = activeTree.addNode(JsSyntaxTree.N_PARAM, p + 1, closeParen, catchNodeId, paramName, "@ERROR", 0);
        scopeTree.setNodeScope(paramId, catchScope);
        scopeTree.addSymbol(paramName, catchScope, paramId, JsSyntaxTree.N_PARAM);
        if (varTypeMap != null) varTypeMap.putIfAbsent(paramName, "@ERROR");

        return new FunctionHeaderResult(new ScopeFrame(catchScope, catchNodeId, afterParen), afterParen + 1, true);
    }

    private static int findMatchingParenForward(String source, int openParen, int len) {
        int depth = 0;
        char quote = 0;
        for (int i = openParen; i < len; i++) {
            char c = source.charAt(i);
            if (quote != 0) {
                if (c == '\\') { i++; continue; }
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static int findBlockNodeNear(JsSyntaxTree tree, int braceOffset) {
        if (tree == null) return 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_BLOCK && Math.abs(tree.nodeStart[i] - braceOffset) <= 2) {
                return i;
            }
        }
        return 0;
    }

    private static int findFuncNodeNear(JsSyntaxTree tree, int fnStart, int nameStart) {
        if (tree == null) return 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_FUNC_DECL
                    && (Math.abs(tree.nodeStart[i] - fnStart) <= 2 || Math.abs(tree.nodeStart[i] - nameStart) <= 2)) {
                return i;
            }
        }
        return 0;
    }

    private static int findScopeForFunction(ScopeTree scopeTree, JsSyntaxTree tree, int funcNodeId, int braceOffset) {
        for (int s = 1; s < scopeTree.scopeCount; s++) {
            if (scopeTree.scopeNode[s] == funcNodeId) {
                return s;
            }
        }
        return findScopeStartingNear(scopeTree, tree, braceOffset);
    }

    private static boolean hasSymbolInScope(ScopeTree scopeTree, String name, int scopeId) {
        int[] tuples = scopeTree.symbols.get(name);
        if (tuples == null) return false;
        for (int i = 0; i <= tuples.length - 3; i += 3) {
            if (tuples[i] == scopeId) {
                return true;
            }
        }
        return false;
    }

    private static int findVarDeclNodeInScope(ScopeTree scopeTree, JsSyntaxTree tree, String name, int scopeId) {
        int[] tuples = scopeTree.symbols.get(name);
        if (tuples == null || tree == null) return 0;
        for (int i = tuples.length - 3; i >= 0; i -= 3) {
            if (tuples[i] == scopeId) {
                return tuples[i + 1];
            }
        }
        return 0;
    }

    private static boolean isJsWordStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isJsWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isJsIdentifier(String s) {
        if (s == null || s.isEmpty() || !isJsWordStart(s.charAt(0))) return false;
        for (int i = 1; i < s.length(); i++) {
            if (!isJsWordPart(s.charAt(i))) return false;
        }
        return true;
    }

    private static int skipHorizontalWs(String s, int i) {
        int len = s.length();
        while (i < len && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) i++;
        return i;
    }

    private static int skipWsAndCommentsForward(String s, int i, int len) {
        while (i < len) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '/' && i + 1 < len && s.charAt(i + 1) == '/') {
                int nl = s.indexOf('\n', i + 2);
                i = (nl < 0) ? len : nl + 1;
            } else if (c == '/' && i + 1 < len && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                i = (end < 0) ? len : end + 2;
            } else {
                break;
            }
        }
        return i;
    }

    private static boolean matchesWordAt(String s, int pos, String word) {
        int end = pos + word.length();
        if (pos < 0 || end > s.length()) return false;
        if (!s.regionMatches(pos, word, 0, word.length())) return false;
        return end == s.length() || !isJsWordPart(s.charAt(end));
    }

    private static int findMatchingDelimForward(String s, int openIdx, char openCh, char closeCh, int len) {
        int depth = 0;
        for (int i = openIdx; i < len; i++) {
            char c = s.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipStringLiteralForward(s, i, len) - 1;
                continue;
            }
            if (c == openCh) depth++;
            else if (c == closeCh) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static List<String> splitTopLevelCommaSegments(String input) {
        List<String> parts = new ArrayList<>();
        int paren = 0;
        int brack = 0;
        int brace = 0;
        int start = 0;
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipStringLiteralForward(input, i, len) - 1;
                continue;
            }
            if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '[') brack++;
            else if (c == ']' && brack > 0) brack--;
            else if (c == '{') brace++;
            else if (c == '}' && brace > 0) brace--;
            else if (c == ',' && paren == 0 && brack == 0 && brace == 0) {
                parts.add(input.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(input.substring(start));
        return parts;
    }

    private static int findTopLevelChar(String input, char target) {
        int paren = 0;
        int brack = 0;
        int brace = 0;
        int len = input.length();
        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '\'' || c == '"' || c == '`') {
                i = skipStringLiteralForward(input, i, len) - 1;
                continue;
            }
            if (c == '(') paren++;
            else if (c == ')' && paren > 0) paren--;
            else if (c == '[') brack++;
            else if (c == ']' && brack > 0) brack--;
            else if (c == '{') brace++;
            else if (c == '}' && brace > 0) brace--;
            else if (c == target && paren == 0 && brack == 0 && brace == 0) {
                return i;
            }
        }
        return -1;
    }

    public static String extractWordBeforeCursor(@Nullable String text, int cursorPos) {
        if (text == null || cursorPos <= 0 || cursorPos > text.length()) {
            return "";
        }
        int start = cursorPos - 1;
        while (start >= 0) {
            char c = text.charAt(start);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '-') {
                start--;
            } else {
                break;
            }
        }
        return text.substring(start + 1, cursorPos);
    }

    private static String extractWordInsideQuotes(String text, int cursorPos) {
        if (text == null || cursorPos <= 0 || cursorPos > text.length()) return "";
        int start = cursorPos - 1;
        while (start >= 0) {
            char c = text.charAt(start);
            if (c == '"' || c == '\'') break;
            start--;
        }
        return (start >= 0) ? text.substring(start + 1, cursorPos) : "";
    }

    private static boolean containsType(String[] types, String target) {
        if (types == null || target == null) return false;
        for (String t : types) {
            if (t != null && t.contains(target)) return true;
        }
        return false;
    }

    private static final class QuoteSpan {
        final boolean inQuotes;
        final int quoteStart;
        final int totalLength;
        final String textBeforeCursor;

        QuoteSpan(boolean inQuotes, int quoteStart, int totalLength, String textBeforeCursor) {
            this.inQuotes = inQuotes;
            this.quoteStart = quoteStart;
            this.totalLength = totalLength;
            this.textBeforeCursor = textBeforeCursor;
        }
    }

    private static QuoteSpan findEnclosingQuoteSpan(String text, int cursorPos) {
        if (text == null || cursorPos <= 0) {
            return new QuoteSpan(false, -1, 0, "");
        }
        int lineStart = text.lastIndexOf('\n', cursorPos - 1);
        lineStart = (lineStart < 0) ? 0 : lineStart + 1;

        int quoteStart = -1;
        boolean inEscape = false;

        for (int i = lineStart; i < cursorPos; i++) {
            char c = text.charAt(i);
            if (inEscape) {
                inEscape = false;
            } else if (c == '\\') {
                inEscape = true;
            } else if (c == '"') {
                if (quoteStart < 0) {
                    quoteStart = i;
                } else {
                    quoteStart = -1;
                }
            }
        }

        if (quoteStart >= 0) {
            int quoteEnd = text.indexOf('"', cursorPos);
            int len = (quoteEnd >= 0) ? (quoteEnd - quoteStart - 1) : (cursorPos - quoteStart - 1);
            String word = text.substring(quoteStart + 1, cursorPos);
            return new QuoteSpan(true, quoteStart, len, word);
        }

        return new QuoteSpan(false, -1, 0, "");
    }
}

