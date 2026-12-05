package com.cocode.vcode.ide.core.language.js;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.api.SymbolSyntaxUtils;
import com.cocode.vcode.ide.core.language.js.JsSymbolIndexExtractor.ObjectPropDescriptor;
import com.cocode.vcode.ide.core.lsp.index.IndexSymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.SymbolKey;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java lexical scanner for JS/TS object-literal shapes, returned object literals,
 * balanced brace matching, and local import specifier resolution.
 */
final class JsShapeScanner {

    private static final Pattern IMPORT_REQUIRE_PATTERN =
            Pattern.compile("(?:import\\s+(?:.*?from\\s+)?|require\\s*\\()\\s*['\"]([^'\"]+)['\"]");

    private JsShapeScanner() {
    }

    static void appendObjectShapesAndReturnShapes(@NonNull String text,
                                                  @NonNull JsSyntaxTree tree,
                                                  @NonNull String cleanRel,
                                                  int fileId,
                                                  @NonNull Map<String, String> signatures,
                                                  @NonNull List<IndexSymbolEntry> entries) {
        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            if (parent != 0 && tree.nodeType[parent] != JsSyntaxTree.N_EXPORT) continue;
            if (tree.nodeType[i] != JsSyntaxTree.N_VAR_DECL) continue;

            String varName = tree.nodeName[i];
            if (varName == null || varName.isEmpty() || !SymbolSyntaxUtils.isValidJsIdentifier(varName)) continue;

            int eqIdx = text.indexOf('=', tree.nodeStart[i]);
            if (eqIdx == -1 || (tree.nodeEnd[i] > 0 && eqIdx >= tree.nodeEnd[i])) continue;
            int p = eqIdx + 1;
            while (p < text.length() && Character.isWhitespace(text.charAt(p))) p++;
            if (p >= text.length() || text.charAt(p) != '{') continue;
            int closeBrace = findMatchingBrace(text, p);
            if (closeBrace <= p) continue;

            List<ObjectPropDescriptor> props = extractObjectLiteralMembers(text, p, closeBrace + 1);
            for (ObjectPropDescriptor prop : props) {
                int propLine = SymbolSyntaxUtils.computeLineNumber(text, prop.offset);
                String memKey = SymbolKey.jsMember(cleanRel, varName, prop.name);
                entries.add(new IndexSymbolEntry(memKey, prop.name, IndexSymbolEntry.KIND_JS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, propLine, prop.detail));

                if (prop.childObjStart >= 0 && prop.childObjEnd > prop.childObjStart) {
                    List<ObjectPropDescriptor> subProps = extractObjectLiteralMembers(text, prop.childObjStart, prop.childObjEnd);
                    for (ObjectPropDescriptor subProp : subProps) {
                        int subLine = SymbolSyntaxUtils.computeLineNumber(text, subProp.offset);
                        String subMemKey = SymbolKey.jsMember(cleanRel, varName + "." + prop.name, subProp.name);
                        entries.add(new IndexSymbolEntry(subMemKey, subProp.name, IndexSymbolEntry.KIND_JS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, subLine, subProp.detail));
                    }
                }
            }
        }

        for (int i = 1; i < tree.nodeCount; i++) {
            int parent = tree.nodeParent[i];
            if (parent != 0 && tree.nodeType[parent] != JsSyntaxTree.N_EXPORT) continue;
            int type = tree.nodeType[i];
            if (type != JsSyntaxTree.N_FUNC_DECL && type != JsSyntaxTree.N_ARROW_FUNC) continue;

            String fnName = tree.nodeName[i];
            if (fnName == null || fnName.isEmpty() || !SymbolSyntaxUtils.isValidJsIdentifier(fnName)) continue;

            int fnStart = tree.nodeStart[i];
            int fnEnd = tree.nodeEnd[i] > fnStart ? Math.min(tree.nodeEnd[i], text.length()) : text.length();
            int retBrace = findReturnedObjectBrace(text, fnStart, fnEnd);
            if (retBrace == -1) continue;
            int closeBrace = findMatchingBrace(text, retBrace);
            if (closeBrace <= retBrace) continue;

            List<ObjectPropDescriptor> retProps = extractObjectLiteralMembers(text, retBrace, closeBrace + 1);
            if (retProps.isEmpty()) continue;

            String ownerName = fnName + ".__return";
            String shapeTag = "@SHAPE:" + cleanRel + "#" + ownerName;
            for (ObjectPropDescriptor prop : retProps) {
                int propLine = SymbolSyntaxUtils.computeLineNumber(text, prop.offset);
                entries.add(new IndexSymbolEntry(
                        SymbolKey.jsMember(cleanRel, ownerName, prop.name),
                        prop.name, IndexSymbolEntry.KIND_JS_MEMBER, IndexSymbolEntry.FLAG_NONE, fileId, propLine, prop.detail));
            }
            for (int e = 0; e < entries.size(); e++) {
                IndexSymbolEntry entry = entries.get(e);
                if (entry.getName().equals(fnName)
                        && (entry.getKind() == IndexSymbolEntry.KIND_JS_EXPORT
                        || entry.getKind() == IndexSymbolEntry.KIND_JS_GLOBAL)) {
                    String sig = IndexSymbolEntry.extractSignature(entry.getDetail());
                    if (sig.isEmpty()) sig = signatures.getOrDefault(fnName, "()");
                    String docSummary = entry.getDocSummary();
                    String updatedDetail = IndexSymbolEntry.formatDetail(sig, shapeTag, docSummary);
                    entries.set(e, new IndexSymbolEntry(
                            entry.getKey(), entry.getName(), entry.getKind(), entry.getFlags(),
                            entry.getFileId(), entry.getLine(), updatedDetail, docSummary));
                }
            }
        }
    }

    @NonNull
    static List<ObjectPropDescriptor> extractObjectLiteralMembers(@Nullable String content, int objStart, int objEnd) {
        List<ObjectPropDescriptor> results = new ArrayList<>();
        if (content == null || objStart < 0 || objEnd <= objStart || objEnd > content.length()) return results;

        String snippet = content.substring(objStart, objEnd);
        TokenStream stream = JsLexer.tokenize(snippet);
        int len = stream.length;
        int depth = 0, parenDepth = 0, bracketDepth = 0;
        int i = 0;

        while (i < len && results.size() < 200) {
            byte type = stream.types[i];
            int tokStart = stream.tokenStart[i];
            char c = (tokStart < snippet.length()) ? snippet.charAt(tokStart) : 0;

            if (type == TokenStream.TK_PUNCT) {
                if (c == '{') depth++;
                else if (c == '}') depth--;
                else if (c == '(') parenDepth++;
                else if (c == ')' && parenDepth > 0) parenDepth--;
                else if (c == '[') bracketDepth++;
                else if (c == ']' && bracketDepth > 0) bracketDepth--;
                i++;
                continue;
            }

            if (depth == 1 && parenDepth == 0 && bracketDepth == 0) {
                boolean isAsync = false;
                if (type == TokenStream.TK_KEYWORD && "async".equals(getWord(snippet, stream, i))) {
                    isAsync = true;
                    i = skipWsAndComments(stream, i + 1);
                    if (i >= len) break;
                    type = stream.types[i];
                    tokStart = stream.tokenStart[i];
                }

                if (type == TokenStream.TK_IDENTIFIER || type == TokenStream.TK_KEYWORD || type == TokenStream.TK_STRING) {
                    String propName = getWord(snippet, stream, i);
                    if (type == TokenStream.TK_STRING && propName.length() >= 2) {
                        propName = propName.substring(1, propName.length() - 1);
                    }
                    int nextTok = skipWsAndComments(stream, i + 1);
                    if (nextTok < len) {
                        char nextChar = (stream.tokenStart[nextTok] < snippet.length()) ? snippet.charAt(stream.tokenStart[nextTok]) : 0;
                        if (nextChar == ':') {
                            int valTok = skipWsAndComments(stream, nextTok + 1);
                            String detail = "property";
                            int nestedStart = -1, nestedEnd = -1;
                            if (valTok < len) {
                                byte valType = stream.types[valTok];
                                int valOffset = stream.tokenStart[valTok];
                                char valChar = (valOffset < snippet.length()) ? snippet.charAt(valOffset) : 0;
                                if (valChar == '{') {
                                    detail = "object";
                                    int absStart = objStart + valOffset;
                                    int matchEnd = findMatchingBrace(content, absStart);
                                    if (matchEnd > absStart) {
                                        nestedStart = absStart;
                                        nestedEnd = matchEnd + 1;
                                    }
                                } else if (valChar == '[') detail = "array";
                                else if (valType == TokenStream.TK_STRING) detail = "string";
                                else if (valType == TokenStream.TK_NUMBER) detail = "number";
                                else if (valType == TokenStream.TK_KEYWORD) {
                                    String kw = getWord(snippet, stream, valTok);
                                    detail = ("true".equals(kw) || "false".equals(kw)) ? "boolean"
                                            : ("function".equals(kw) ? "()" : kw);
                                }
                            }
                            if (SymbolSyntaxUtils.isValidJsIdentifier(propName)) {
                                results.add(new ObjectPropDescriptor(propName, detail, objStart + tokStart, nestedStart, nestedEnd));
                            }
                            int skipTarget = nestedEnd > 0 ? nestedEnd - objStart - 1 : stream.tokenStart[nextTok];
                            while (i < len && stream.tokenStart[i] <= skipTarget) i++;
                            continue;
                        } else if (nextChar == '(') {
                            int closeParen = snippet.indexOf(')', stream.tokenStart[nextTok]);
                            String sig = closeParen > stream.tokenStart[nextTok]
                                    ? snippet.substring(stream.tokenStart[nextTok], closeParen + 1).trim() : "()";
                            if (isAsync) sig = "async " + sig;
                            if (SymbolSyntaxUtils.isValidJsIdentifier(propName)) {
                                results.add(new ObjectPropDescriptor(propName, sig, objStart + tokStart, -1, -1));
                            }
                            int skipTarget = closeParen > 0 ? closeParen : stream.tokenStart[nextTok];
                            int bodyOpen = closeParen > 0 ? snippet.indexOf('{', closeParen) : -1;
                            if (bodyOpen > 0) {
                                int bodyClose = findMatchingBrace(snippet, bodyOpen);
                                if (bodyClose > bodyOpen) skipTarget = bodyClose;
                            }
                            while (i < len && stream.tokenStart[i] <= skipTarget) i++;
                            continue;
                        } else if (nextChar == ',' || nextChar == '}') {
                            if (SymbolSyntaxUtils.isValidJsIdentifier(propName)) {
                                results.add(new ObjectPropDescriptor(propName, "property", objStart + tokStart, -1, -1));
                            }
                            i = nextTok;
                            continue;
                        }
                    }
                }
            }
            i++;
        }
        return results;
    }

    @NonNull
    static List<File> extractJsImports(@Nullable String jsContent,
                                       @Nullable File baseFile,
                                       @Nullable File projectRoot,
                                       @NonNull Predicate<File> liveDocumentCheck) {
        if (jsContent == null || jsContent.isEmpty() || (!jsContent.contains("import") && !jsContent.contains("require"))) {
            return Collections.emptyList();
        }
        File parentDir = baseFile != null ? baseFile.getParentFile() : null;
        if (parentDir == null) return Collections.emptyList();

        List<File> result = new ArrayList<>();
        Matcher m = IMPORT_REQUIRE_PATTERN.matcher(jsContent);
        while (m.find()) {
            String path = m.group(1);
            if (path == null) continue;
            path = path.trim();
            if (path.isEmpty() || path.startsWith("http://") || path.startsWith("https://")
                    || path.startsWith("//") || path.startsWith("data:") || path.startsWith("#")) {
                continue;
            }
            File resolved = null;
            if (path.startsWith("/")) {
                resolved = resolveJsCandidate(projectRoot != null ? projectRoot : parentDir, path.substring(1), liveDocumentCheck);
            } else if (path.startsWith("./") || path.startsWith("../")) {
                resolved = resolveJsCandidate(parentDir, path, liveDocumentCheck);
            }
            if (resolved != null) {
                try {
                    resolved = resolved.getCanonicalFile();
                } catch (Exception e) {
                    resolved = resolved.getAbsoluteFile();
                }
                if (resolved.exists() || liveDocumentCheck.test(resolved)) {
                    result.add(resolved);
                }
            }
        }
        return result;
    }

    private static File resolveJsCandidate(@NonNull File baseDir,
                                           @NonNull String relPath,
                                           @NonNull Predicate<File> liveCheck) {
        String[] suffixes = {"", ".js", ".ts"};
        File firstCanon = null;
        for (String suffix : suffixes) {
            File f = new File(baseDir, relPath + suffix);
            File canon = f;
            try { canon = f.getCanonicalFile(); } catch (Exception ignored) {}
            if (firstCanon == null) firstCanon = canon;
            if (f.exists() || canon.exists() || liveCheck.test(f) || liveCheck.test(canon)) {
                return canon;
            }
        }
        return firstCanon;
    }

    static int skipWsAndComments(TokenStream stream, int index) {
        while (index < stream.length && (stream.types[index] == TokenStream.TK_WHITESPACE || stream.types[index] == TokenStream.TK_COMMENT)) {
            index++;
        }
        return index;
    }

    static String getWord(String text, TokenStream stream, int index) {
        if (index < 0 || index >= stream.length) return "";
        int start = stream.tokenStart[index];
        int end = (index + 1 < stream.length) ? stream.tokenStart[index + 1] : text.length();
        if (start < 0 || start >= text.length()) return "";
        return text.substring(start, Math.min(end, text.length())).trim();
    }

    static int findMatchingBrace(String text, int openIndex) {
        if (text == null || openIndex < 0 || openIndex >= text.length() || text.charAt(openIndex) != '{') return -1;
        int depth = 0;
        boolean inString = false;
        char quote = 0;
        boolean inComment = false;
        int len = text.length();
        for (int i = openIndex; i < len; i++) {
            char c = text.charAt(i);
            char next = (i + 1 < len) ? text.charAt(i + 1) : 0;
            if (inComment) {
                if (c == '\n') inComment = false;
                continue;
            }
            if (!inString && c == '/' && next == '/') { inComment = true; i++; continue; }
            if (!inString && c == '/' && next == '*') {
                int closeComment = text.indexOf("*/", i + 2);
                if (closeComment != -1) { i = closeComment + 1; continue; }
            }
            if (inString) {
                if (c == '\\') i++;
                else if (c == quote) inString = false;
                continue;
            }
            if (c == '"' || c == '\'' || c == '`') { inString = true; quote = c; continue; }
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    static int findReturnedObjectBrace(String content, int start, int end) {
        if (content == null || start < 0 || end <= start || end > content.length()) return -1;
        String fnText = content.substring(start, end);
        int retIdx = 0;
        while ((retIdx = fnText.indexOf("return", retIdx)) != -1) {
            boolean boundaryBefore = retIdx == 0 || !Character.isJavaIdentifierPart(fnText.charAt(retIdx - 1));
            boolean boundaryAfter = retIdx + 6 >= fnText.length() || !Character.isJavaIdentifierPart(fnText.charAt(retIdx + 6));
            if (boundaryBefore && boundaryAfter) {
                int p = retIdx + 6;
                while (p < fnText.length() && Character.isWhitespace(fnText.charAt(p))) p++;
                if (p < fnText.length() && fnText.charAt(p) == '{') return start + p;
            }
            retIdx += 6;
        }
        int arrowIdx = fnText.indexOf("=>");
        if (arrowIdx != -1) {
            int p = arrowIdx + 2;
            while (p < fnText.length() && Character.isWhitespace(fnText.charAt(p))) p++;
            if (p < fnText.length() && fnText.charAt(p) == '(') {
                p++;
                while (p < fnText.length() && Character.isWhitespace(fnText.charAt(p))) p++;
                if (p < fnText.length() && fnText.charAt(p) == '{') return start + p;
            }
        }
        return -1;
    }

    static boolean isIgnoredProp(String name) {
        return "constructor".equals(name) || "prototype".equals(name) || "function".equals(name);
    }

    static boolean isIdentPart(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_' || ch == '$';
    }
}
