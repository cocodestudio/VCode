package com.cocode.vcode.ide.core.language.treesitter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.cocode.vcode.ide.core.language.ParseResult;
import com.cocode.vcode.ide.core.language.css.CssContextScanner;
import com.cocode.vcode.ide.core.language.html.HtmlTagParser;
import com.cocode.vcode.ide.core.language.js.JsContextScanner;
import com.cocode.vcode.ide.core.language.json.JsonContextScanner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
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
    public static JsCstContext resolveJs(@Nullable ParseResult pr,
                                         @NonNull String fullText,
                                         int cursorPos,
                                         boolean isTypeScript) {
        String word = extractWordBeforeCursor(fullText, cursorPos);
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            JsContextScanner.JsContext legacy = JsContextScanner.scan(fullText, cursorPos, isTypeScript);
            return fromLegacyJs(legacy);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        long treePtr = pr.getNativeTreeHandle();

        // 1. Check for member access (e.g. obj. or obj.foo or a.b().c.)
        String receiver = NativeTreeSitterBridge.nativeGetJsReceiver(treePtr, byteOffset);
        if (receiver != null && !receiver.isEmpty()) {
            int dotOffset = cursorPos - word.length() - 1;
            return new JsCstContext(JsContextKind.DOT_ACCESS, word, receiver, dotOffset, null, false, null, 0);
        }

        // 2. Query spatial node ancestry
        String[] types = NativeTreeSitterBridge.nativeGetNodeTypesAtOffset(treePtr, byteOffset);
        if (types != null && types.length > 0) {
            for (String t : types) {
                if (t == null) continue;
                if (t.contains("comment") || "regex".equals(t)) {
                    return new JsCstContext(JsContextKind.TRIVIA, word, null, -1, null, false, null, 0);
                }
                if (t.contains("string") && !t.contains("template_substitution")) {
                    // Check if inside import path
                    if (containsType(types, "import_statement") || containsType(types, "import_clause")) {
                        String rawPath = extractWordInsideQuotes(fullText, cursorPos);
                        boolean isRelative = rawPath.startsWith(".") || rawPath.startsWith("/");
                        return new JsCstContext(JsContextKind.IMPORT_PATH, word, null, -1, rawPath, isRelative, null, 0);
                    }
                    // Retain specialized string contexts (e.g. getElementById, addEventListener, querySelector, classList)
                    JsContextScanner.JsContext legacy = JsContextScanner.scan(fullText, cursorPos, isTypeScript);
                    if (legacy.type == JsContextScanner.ContextType.GET_ELEMENT_BY_ID ||
                            legacy.type == JsContextScanner.ContextType.EVENT_NAME ||
                            legacy.type == JsContextScanner.ContextType.DOM_CLASS_NAME ||
                            legacy.type == JsContextScanner.ContextType.DOM_SELECTOR) {
                        return fromLegacyJs(legacy);
                    }
                    return new JsCstContext(JsContextKind.TRIVIA, word, null, -1, null, false, null, 0);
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
        return fromLegacyJs(legacy);
    }

    @NonNull
    public static JsContextScanner.JsContext resolveJsContext(@Nullable ParseResult pr,
                                                             @NonNull String fullText,
                                                             int cursorPos,
                                                             boolean isTypeScript) {
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            return JsContextScanner.scan(fullText, cursorPos, isTypeScript);
        }
        return resolveJs(pr, fullText, cursorPos, isTypeScript).toJsContext();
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
    public static JsonCstContext resolveJson(@Nullable ParseResult pr,
                                             @NonNull String fullText,
                                             int cursorPos) {
        if (fullText.trim().isEmpty()) {
            return new JsonCstContext(JsonContextKind.NONE, "", false, -1, 0, "", Collections.emptyList(), Collections.emptySet());
        }

        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            JsonContextScanner.JsonContext legacy = JsonContextScanner.scan(fullText, cursorPos);
            return fromLegacyJson(legacy);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        String[] raw = NativeTreeSitterBridge.nativeGetJsonContext(pr.getNativeTreeHandle(), byteOffset);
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

        return new JsonCstContext(kind, word, qs.inQuotes, qs.quoteStart, replaceLen, activeKey, path, Collections.emptySet());
    }

    @NonNull
    public static JsonContextScanner.JsonContext resolveJsonContext(@Nullable ParseResult pr,
                                                                    @NonNull String fullText,
                                                                    int cursorPos) {
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            return JsonContextScanner.scan(fullText, cursorPos);
        }
        return resolveJson(pr, fullText, cursorPos).toLegacyJsonContext();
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
    public static HtmlCstContext resolveHtml(@Nullable ParseResult pr,
                                             @NonNull String fullText,
                                             int cursorPos) {
        String word = extractWordBeforeCursor(fullText, cursorPos);
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            HtmlTagParser.HtmlContext legacy = HtmlTagParser.parseContext(fullText, cursorPos);
            return fromLegacyHtml(legacy, word);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        String[] raw = NativeTreeSitterBridge.nativeGetHtmlContext(pr.getNativeTreeHandle(), byteOffset);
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
    public static HtmlTagParser.HtmlContext resolveHtmlContext(@Nullable ParseResult pr,
                                                               @NonNull String fullText,
                                                               int cursorPos) {
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            return HtmlTagParser.parseContext(fullText, cursorPos);
        }
        return resolveHtml(pr, fullText, cursorPos).toLegacyHtmlContext();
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

        public CssCstContext(@NonNull CssContextKind kind,
                             @NonNull String propertyName,
                             @NonNull String word) {
            this.kind = Objects.requireNonNull(kind, "kind must not be null");
            this.propertyName = propertyName != null ? propertyName : "";
            this.word = word != null ? word : "";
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
                    false
            );
        }
    }

    @NonNull
    public static CssCstContext resolveCss(@Nullable ParseResult pr,
                                           @NonNull String fullText,
                                           int cursorPos,
                                           boolean isInlineStyle) {
        String word = extractWordBeforeCursor(fullText, cursorPos);
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            CssContextScanner.CssContext legacy = CssContextScanner.scan(fullText, cursorPos, isInlineStyle);
            return fromLegacyCss(legacy, word);
        }

        int byteOffset = TreeSitterSyntaxParser.getUtf8ByteOffset(fullText, cursorPos);
        String[] raw = NativeTreeSitterBridge.nativeGetCssContext(pr.getNativeTreeHandle(), byteOffset);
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

        return new CssCstContext(kind, propName, word);
    }

    @NonNull
    public static CssContextScanner.CssContext resolveCssContext(@Nullable ParseResult pr,
                                                                 @NonNull String fullText,
                                                                 int cursorPos,
                                                                 boolean isInlineStyle) {
        if (pr == null || pr.isClosed() || pr.getNativeTreeHandle() == 0L || !NativeTreeSitterBridge.isAvailable()) {
            return CssContextScanner.scan(fullText, cursorPos, isInlineStyle);
        }
        return resolveCss(pr, fullText, cursorPos, isInlineStyle).toLegacyCssContext();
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
        return new CssCstContext(kind, legacy.propertyName != null ? legacy.propertyName : "", word);
    }

    // =========================================================================
    // Utilities
    // =========================================================================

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

