package com.cocode.vcode.ide.core.completion.staticdata;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import com.cocode.vcode.ide.core.lsp.model.CompletionItem;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * High-performance streaming JSON reader for static completion assets.
 * Reads token-by-token from input streams directly into flat arrays and lookup
 * tables without creating intermediate DOM tree structures (such as JSONObject
 * or JSONArray trees).
 *
 * <p>Heavy documentation strings are separated and indexed into a concurrent
 * lazy-resolve table to keep completion candidate heap overhead minimal while
 * still enabling instantaneous {@code completionItem/resolve} lookups.
 */
public final class StreamingCompletionReader {

    private static final Map<String, String> DOCUMENTATION_CACHE = new ConcurrentHashMap<>();

    private StreamingCompletionReader() {
    }

    /**
     * Retrieves lazy documentation for an item resolved by context and label.
     */
    @Nullable
    public static String getLazyDocumentation(@NonNull String context, @NonNull String label) {
        return DOCUMENTATION_CACHE.get(buildDocKey(context, label));
    }

    /**
     * Stores documentation for lazy resolve lookups.
     */
    public static void registerDocumentation(@NonNull String context, @NonNull String label, @Nullable String doc) {
        if (doc != null && !doc.isEmpty()) {
            DOCUMENTATION_CACHE.put(buildDocKey(context, label), doc);
        }
    }

    public static void clearDocumentationCacheForTest() {
        DOCUMENTATION_CACHE.clear();
    }

    private static String buildDocKey(String context, String label) {
        return context.toLowerCase() + ":" + label.toLowerCase();
    }

    // --- HTML Tags Streaming Loader ---

    public static final class HtmlData {
        public final StaticCompletionItem[] tags;
        public final String[] globalAttributes;
        public final String[] globalAttributePrefixes;

        public HtmlData(StaticCompletionItem[] tags, String[] globalAttributes, String[] globalAttributePrefixes) {
            this.tags = tags != null ? tags : new StaticCompletionItem[0];
            this.globalAttributes = globalAttributes != null ? globalAttributes : new String[0];
            this.globalAttributePrefixes = globalAttributePrefixes != null ? globalAttributePrefixes : new String[0];
        }
    }

    public static HtmlData readHtmlTags(@NonNull InputStream is) throws IOException {
        Reader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        JsonTokenizer tok = new JsonTokenizer(reader);

        List<StaticCompletionItem> tags = new ArrayList<>();
        List<String> globals = new ArrayList<>();
        List<String> prefixes = new ArrayList<>();

        tok.expectChar('{');
        while (tok.hasMore() && tok.peekChar() != '}') {
            String key = tok.readString();
            tok.expectChar(':');
            if ("tags".equals(key) || "items".equals(key)) {
                tok.expectChar('[');
                while (tok.hasMore() && tok.peekChar() != ']') {
                    tok.expectChar('{');
                    String tag = "";
                    String snippet = null;
                    String detail = "";
                    String documentation = null;
                    boolean selfClosing = false;
                    List<String> attrs = null;

                    while (tok.hasMore() && tok.peekChar() != '}') {
                        String field = tok.readString();
                        tok.expectChar(':');
                        if ("tag".equals(field) || "element".equals(field) || "label".equals(field)) {
                            tag = tok.readString();
                        } else if ("snippet".equals(field) || "insertText".equals(field)) {
                            snippet = tok.readString();
                        } else if ("detail".equals(field)) {
                            detail = tok.readString();
                        } else if ("documentation".equals(field) || "doc".equals(field)) {
                            documentation = tok.readString();
                        } else if ("selfClosing".equals(field)) {
                            selfClosing = tok.readBoolean();
                        } else if ("attributes".equals(field)) {
                            attrs = tok.readStringList();
                        } else {
                            tok.skipValue();
                        }
                        tok.skipTrailingComma('}');
                    }
                    tok.expectChar('}');

                    if (snippet == null || snippet.isEmpty()) {
                        snippet = selfClosing ? "<" + tag + ">" : "<" + tag + ">$0</" + tag + ">";
                    }
                    if (documentation != null && !documentation.isEmpty()) {
                        registerDocumentation("html", tag, documentation);
                    }

                    String[] attrArray = attrs != null ? attrs.toArray(new String[0]) : new String[0];
                    tags.add(new StaticCompletionItem(tag, snippet, detail, "TAG", attrArray, null, false, selfClosing));
                    tok.skipTrailingComma(']');
                }
                tok.expectChar(']');
            } else if ("globalAttributes".equals(key)) {
                globals.addAll(tok.readStringList());
            } else if ("globalAttributePrefixes".equals(key)) {
                prefixes.addAll(tok.readStringList());
            } else {
                tok.skipValue();
            }
            tok.skipTrailingComma('}');
        }
        tok.expectChar('}');

        return new HtmlData(
                tags.toArray(new StaticCompletionItem[0]),
                globals.toArray(new String[0]),
                prefixes.toArray(new String[0])
        );
    }

    // --- HTML Attributes Streaming Loader ---

    public static final class HtmlAttributeEntry {
        public final String attribute;
        public final String detail;
        public final String documentation;
        public final String[] elements;
        public final String[] values;

        public HtmlAttributeEntry(String attribute, String detail, String documentation, String[] elements, String[] values) {
            this.attribute = attribute;
            this.detail = detail != null ? detail : "";
            this.documentation = documentation;
            this.elements = elements != null ? elements : new String[0];
            this.values = values != null ? values : new String[0];
        }
    }

    public static List<HtmlAttributeEntry> readHtmlAttributes(@NonNull InputStream is) throws IOException {
        Reader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        JsonTokenizer tok = new JsonTokenizer(reader);
        List<HtmlAttributeEntry> list = new ArrayList<>();

        tok.expectChar('{');
        while (tok.hasMore() && tok.peekChar() != '}') {
            String key = tok.readString();
            tok.expectChar(':');
            if ("items".equals(key) || "attributes".equals(key)) {
                tok.expectChar('[');
                while (tok.hasMore() && tok.peekChar() != ']') {
                    tok.expectChar('{');
                    String attr = "";
                    String detail = "";
                    String doc = null;
                    List<String> elems = null;
                    List<String> vals = null;

                    while (tok.hasMore() && tok.peekChar() != '}') {
                        String field = tok.readString();
                        tok.expectChar(':');
                        if ("attribute".equals(field) || "name".equals(field)) {
                            attr = tok.readString();
                        } else if ("detail".equals(field)) {
                            detail = tok.readString();
                        } else if ("documentation".equals(field) || "doc".equals(field)) {
                            doc = tok.readString();
                        } else if ("elements".equals(field)) {
                            elems = tok.readStringList();
                        } else if ("values".equals(field)) {
                            vals = tok.readStringList();
                        } else {
                            tok.skipValue();
                        }
                        tok.skipTrailingComma('}');
                    }
                    tok.expectChar('}');

                    if (doc != null && !doc.isEmpty()) {
                        registerDocumentation("html_attr", attr, doc);
                    }
                    list.add(new HtmlAttributeEntry(
                            attr, detail, doc,
                            elems != null ? elems.toArray(new String[0]) : new String[0],
                            vals != null ? vals.toArray(new String[0]) : new String[0]
                    ));
                    tok.skipTrailingComma(']');
                }
                tok.expectChar(']');
            } else {
                tok.skipValue();
            }
            tok.skipTrailingComma('}');
        }
        tok.expectChar('}');

        return list;
    }

    // --- CSS Properties Streaming Loader ---

    public static StaticCompletionItem[] readCssProperties(@NonNull InputStream is) throws IOException {
        Reader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        JsonTokenizer tok = new JsonTokenizer(reader);
        List<StaticCompletionItem> out = new ArrayList<>();

        char first = tok.peekChar();
        if (first == '{') {
            tok.expectChar('{');
            while (tok.hasMore() && tok.peekChar() != '}') {
                String topKey = tok.readString();
                tok.expectChar(':');
                if ("items".equals(topKey) || "properties".equals(topKey)) {
                    tok.expectChar('[');
                    parseCssPropertyArray(tok, out);
                    tok.expectChar(']');
                } else {
                    tok.skipValue();
                }
                tok.skipTrailingComma('}');
            }
            tok.expectChar('}');
        } else if (first == '[') {
            tok.expectChar('[');
            parseCssPropertyArray(tok, out);
            tok.expectChar(']');
        }

        return out.toArray(new StaticCompletionItem[0]);
    }

    private static void parseCssPropertyArray(JsonTokenizer tok, List<StaticCompletionItem> out) throws IOException {
        while (tok.hasMore() && tok.peekChar() != ']') {
            tok.expectChar('{');
            String prop = "";
            String detail = "";
            String doc = null;
            boolean acceptsColor = false;
            List<String> vals = null;

            while (tok.hasMore() && tok.peekChar() != '}') {
                String field = tok.readString();
                tok.expectChar(':');
                if ("property".equals(field) || "label".equals(field) || "name".equals(field)) {
                    prop = tok.readString();
                } else if ("detail".equals(field)) {
                    detail = tok.readString();
                } else if ("documentation".equals(field) || "doc".equals(field)) {
                    doc = tok.readString();
                } else if ("acceptsColor".equals(field)) {
                    acceptsColor = tok.readBoolean();
                } else if ("values".equals(field)) {
                    vals = tok.readStringList();
                } else {
                    tok.skipValue();
                }
                tok.skipTrailingComma('}');
            }
            tok.expectChar('}');

            if (doc != null && !doc.isEmpty()) {
                registerDocumentation("css_prop", prop, doc);
            }
            String[] valArr = vals != null ? vals.toArray(new String[0]) : new String[0];
            out.add(new StaticCompletionItem(prop, prop, detail, "PROPERTY", null, valArr, acceptsColor, false));
            tok.skipTrailingComma(']');
        }
    }

    // --- CSS Values Streaming Loader ---

    public static final class CssValuesData {
        public final String[] globals;
        public final String[] colors;
        public final String[] colorFunctions;
        public final String[] globalFunctions;

        public CssValuesData(String[] globals, String[] colors, String[] colorFunctions, String[] globalFunctions) {
            this.globals = globals != null ? globals : new String[0];
            this.colors = colors != null ? colors : new String[0];
            this.colorFunctions = colorFunctions != null ? colorFunctions : new String[0];
            this.globalFunctions = globalFunctions != null ? globalFunctions : new String[0];
        }
    }

    public static CssValuesData readCssValues(@NonNull InputStream is) throws IOException {
        Reader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        JsonTokenizer tok = new JsonTokenizer(reader);

        List<String> globals = new ArrayList<>();
        List<String> colors = new ArrayList<>();
        List<String> colorFuncs = new ArrayList<>();
        List<String> globalFuncs = new ArrayList<>();

        tok.expectChar('{');
        while (tok.hasMore() && tok.peekChar() != '}') {
            String key = tok.readString();
            tok.expectChar(':');
            if ("globals".equals(key)) {
                globals.addAll(tok.readStringList());
            } else if ("colors".equals(key)) {
                colors.addAll(tok.readStringList());
            } else if ("color_functions".equals(key) || "colorFunctions".equals(key)) {
                colorFuncs.addAll(tok.readStringList());
            } else if ("global_functions".equals(key) || "globalFunctions".equals(key)) {
                globalFuncs.addAll(tok.readStringList());
            } else {
                tok.skipValue();
            }
            tok.skipTrailingComma('}');
        }
        tok.expectChar('}');

        return new CssValuesData(
                globals.toArray(new String[0]),
                colors.toArray(new String[0]),
                colorFuncs.toArray(new String[0]),
                globalFuncs.toArray(new String[0])
        );
    }

    // --- JavaScript Builtins Streaming Loader ---

    public static final class JsBuiltinEntry {
        public final String name;
        public final String kind;
        public final String detail;
        public final String documentation;
        public final String[] staticMethods;
        public final String[] instanceMethods;
        public final String[] constants;

        public JsBuiltinEntry(String name, String kind, String detail, String documentation,
                              String[] staticMethods, String[] instanceMethods, String[] constants) {
            this.name = name;
            this.kind = kind != null ? kind : "CLASS";
            this.detail = detail != null ? detail : "";
            this.documentation = documentation;
            this.staticMethods = staticMethods != null ? staticMethods : new String[0];
            this.instanceMethods = instanceMethods != null ? instanceMethods : new String[0];
            this.constants = constants != null ? constants : new String[0];
        }
    }

    public static List<JsBuiltinEntry> readJsBuiltins(@NonNull InputStream is) throws IOException {
        Reader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        JsonTokenizer tok = new JsonTokenizer(reader);
        List<JsBuiltinEntry> list = new ArrayList<>();

        tok.expectChar('{');
        while (tok.hasMore() && tok.peekChar() != '}') {
            String key = tok.readString();
            tok.expectChar(':');
            if ("items".equals(key) || "builtins".equals(key)) {
                tok.expectChar('[');
                while (tok.hasMore() && tok.peekChar() != ']') {
                    tok.expectChar('{');
                    String name = "";
                    String kind = "CLASS";
                    String detail = "";
                    String doc = null;
                    List<String> statics = null;
                    List<String> instances = null;
                    List<String> consts = null;

                    while (tok.hasMore() && tok.peekChar() != '}') {
                        String field = tok.readString();
                        tok.expectChar(':');
                        if ("name".equals(field) || "label".equals(field)) {
                            name = tok.readString();
                        } else if ("kind".equals(field)) {
                            kind = tok.readString();
                        } else if ("detail".equals(field)) {
                            detail = tok.readString();
                        } else if ("documentation".equals(field) || "doc".equals(field)) {
                            doc = tok.readString();
                        } else if ("staticMethods".equals(field)) {
                            statics = tok.readStringList();
                        } else if ("instanceMethods".equals(field)) {
                            instances = tok.readStringList();
                        } else if ("constants".equals(field)) {
                            consts = tok.readStringList();
                        } else {
                            tok.skipValue();
                        }
                        tok.skipTrailingComma('}');
                    }
                    tok.expectChar('}');

                    if (doc != null && !doc.isEmpty()) {
                        registerDocumentation("js_builtin", name, doc);
                    }
                    list.add(new JsBuiltinEntry(
                            name, kind, detail, doc,
                            statics != null ? statics.toArray(new String[0]) : new String[0],
                            instances != null ? instances.toArray(new String[0]) : new String[0],
                            consts != null ? consts.toArray(new String[0]) : new String[0]
                    ));
                    tok.skipTrailingComma(']');
                }
                tok.expectChar(']');
            } else {
                tok.skipValue();
            }
            tok.skipTrailingComma('}');
        }
        tok.expectChar('}');

        return list;
    }

    // --- Flat Item Array Streaming Loader (JS keywords, JSON snippets) ---

    public static StaticCompletionItem[] readFlatItems(@NonNull InputStream is, boolean acceptsColorDefault) throws IOException {
        Reader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        JsonTokenizer tok = new JsonTokenizer(reader);
        List<StaticCompletionItem> out = new ArrayList<>();

        char first = tok.peekChar();
        if (first == '{') {
            tok.expectChar('{');
            while (tok.hasMore() && tok.peekChar() != '}') {
                String topKey = tok.readString();
                tok.expectChar(':');
                if ("items".equals(topKey)) {
                    tok.expectChar('[');
                    parseFlatItemArray(tok, out, acceptsColorDefault);
                    tok.expectChar(']');
                } else {
                    tok.skipValue();
                }
                tok.skipTrailingComma('}');
            }
            tok.expectChar('}');
        } else if (first == '[') {
            tok.expectChar('[');
            parseFlatItemArray(tok, out, acceptsColorDefault);
            tok.expectChar(']');
        }

        return out.toArray(new StaticCompletionItem[0]);
    }

    private static void parseFlatItemArray(JsonTokenizer tok, List<StaticCompletionItem> out, boolean acceptsColorDefault) throws IOException {
        while (tok.hasMore() && tok.peekChar() != ']') {
            tok.expectChar('{');
            String label = "";
            String insert = null;
            String detail = "";
            String type = "KEYWORD";
            String doc = null;

            while (tok.hasMore() && tok.peekChar() != '}') {
                String field = tok.readString();
                tok.expectChar(':');
                if ("label".equals(field)) {
                    label = tok.readString();
                } else if ("insertText".equals(field) || "snippet".equals(field)) {
                    insert = tok.readString();
                } else if ("detail".equals(field)) {
                    detail = tok.readString();
                } else if ("type".equals(field)) {
                    type = tok.readString();
                } else if ("documentation".equals(field) || "doc".equals(field)) {
                    doc = tok.readString();
                } else {
                    tok.skipValue();
                }
                tok.skipTrailingComma('}');
            }
            tok.expectChar('}');

            if (insert == null || insert.isEmpty()) {
                insert = label;
            }
            if (doc != null && !doc.isEmpty()) {
                registerDocumentation("keyword", label, doc);
            }
            out.add(new StaticCompletionItem(label, insert, detail, type, null, null, acceptsColorDefault, false));
            tok.skipTrailingComma(']');
        }
    }

    // --- Lightweight Zero-DOM Streaming JSON Tokenizer ---

    private static final class JsonTokenizer {
        private final Reader reader;
        private final char[] buf = new char[8192];
        private int pos = 0;
        private int limit = 0;
        private boolean eof = false;

        JsonTokenizer(Reader reader) {
            this.reader = reader;
        }

        boolean hasMore() throws IOException {
            skipWhitespace();
            return !eof;
        }

        char peekChar() throws IOException {
            skipWhitespace();
            if (eof) throw new IOException("Unexpected EOF while peeking token");
            return buf[pos];
        }

        void expectChar(char expected) throws IOException {
            skipWhitespace();
            if (eof || buf[pos] != expected) {
                throw new IOException("Expected '" + expected + "' but got " + (eof ? "EOF" : "'" + buf[pos] + "'"));
            }
            pos++;
        }

        void skipTrailingComma(char closingDelim) throws IOException {
            skipWhitespace();
            if (!eof && buf[pos] == ',') {
                pos++;
                skipWhitespace();
            }
        }

        String readString() throws IOException {
            skipWhitespace();
            if (eof || buf[pos] != '"') {
                throw new IOException("Expected string starting with '\"' but got " + (eof ? "EOF" : "'" + buf[pos] + "'"));
            }
            pos++; // Skip opening quote
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (pos >= limit) {
                    fillBuf();
                    if (eof) throw new IOException("Unterminated string literal at EOF");
                }
                char c = buf[pos++];
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= limit) {
                        fillBuf();
                        if (eof) throw new IOException("Unterminated escape sequence");
                    }
                    char esc = buf[pos++];
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            int hex = 0;
                            for (int i = 0; i < 4; i++) {
                                if (pos >= limit) fillBuf();
                                char h = buf[pos++];
                                hex = (hex << 4) | Character.digit(h, 16);
                            }
                            sb.append((char) hex);
                            break;
                        default:
                            sb.append(esc);
                            break;
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        boolean readBoolean() throws IOException {
            skipWhitespace();
            if (buf[pos] == 't') {
                expectKeyword("true");
                return true;
            } else if (buf[pos] == 'f') {
                expectKeyword("false");
                return false;
            }
            throw new IOException("Expected boolean value");
        }

        private void expectKeyword(String keyword) throws IOException {
            for (int i = 0; i < keyword.length(); i++) {
                if (pos >= limit) fillBuf();
                if (buf[pos++] != keyword.charAt(i)) {
                    throw new IOException("Expected literal: " + keyword);
                }
            }
        }

        List<String> readStringList() throws IOException {
            skipWhitespace();
            expectChar('[');
            List<String> list = new ArrayList<>();
            while (hasMore() && peekChar() != ']') {
                list.add(readString());
                skipTrailingComma(']');
            }
            expectChar(']');
            return list;
        }

        void skipValue() throws IOException {
            skipWhitespace();
            if (eof) return;
            char c = buf[pos];
            if (c == '"') {
                readString();
            } else if (c == '{') {
                pos++;
                int depth = 1;
                while (depth > 0 && hasMore()) {
                    char ch = buf[pos++];
                    if (ch == '"') {
                        pos--;
                        readString();
                    } else if (ch == '{') {
                        depth++;
                    } else if (ch == '}') {
                        depth--;
                    }
                }
            } else if (c == '[') {
                pos++;
                int depth = 1;
                while (depth > 0 && hasMore()) {
                    char ch = buf[pos++];
                    if (ch == '"') {
                        pos--;
                        readString();
                    } else if (ch == '[') {
                        depth++;
                    } else if (ch == ']') {
                        depth--;
                    }
                }
            } else {
                // Primitive token (number, boolean, null)
                while (pos < limit || fillBuf()) {
                    char ch = buf[pos];
                    if (ch == ',' || ch == '}' || ch == ']' || Character.isWhitespace(ch)) {
                        break;
                    }
                    pos++;
                }
            }
        }

        private void skipWhitespace() throws IOException {
            while (pos < limit || fillBuf()) {
                char c = buf[pos];
                if (Character.isWhitespace(c)) {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean fillBuf() throws IOException {
            if (eof) return false;
            int read = reader.read(buf, 0, buf.length);
            if (read == -1) {
                eof = true;
                limit = 0;
                pos = 0;
                return false;
            }
            limit = read;
            pos = 0;
            return true;
        }
    }
}
