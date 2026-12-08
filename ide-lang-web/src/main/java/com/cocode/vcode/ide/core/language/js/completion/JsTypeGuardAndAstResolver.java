package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.language.js.DocCommentParser;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TypeScript type-string normalization, typeof/instanceof/Array.isArray narrowing guards,
 * AST member-type lookup across inheritance hierarchies, and method return-type inference.
 */
public final class JsTypeGuardAndAstResolver {

    private JsTypeGuardAndAstResolver() {
    }

    public static Map<String, String> extractObjectTypePropertyMap(String text) {
        Map<String, String> map = new LinkedHashMap<>();
        if (text == null) return map;
        String s = text.trim();
        if (s.startsWith("{") && s.endsWith("}")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        if (s.isEmpty()) return map;

        int n = s.length();
        int depthBrace = 0;
        int depthParen = 0;
        int depthBracket = 0;
        int depthAngle = 0;
        boolean inQuote = false;
        char quoteChar = 0;
        int memberStart = 0;

        for (int i = 0; i <= n; i++) {
            char c = i < n ? s.charAt(i) : ';';
            if (inQuote) {
                if (c == quoteChar && s.charAt(i - 1) != '\\') inQuote = false;
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                inQuote = true;
                quoteChar = c;
                continue;
            }
            if (c == '{') depthBrace++;
            else if (c == '}' && depthBrace > 0) depthBrace--;
            else if (c == '(') depthParen++;
            else if (c == ')' && depthParen > 0) depthParen--;
            else if (c == '[') depthBracket++;
            else if (c == ']' && depthBracket > 0) depthBracket--;
            else if (c == '<') depthAngle++;
            else if (c == '>' && depthAngle > 0) depthAngle--;

            if ((c == ';' || c == ',' || c == '\n' || i == n)
                    && depthBrace == 0 && depthParen == 0 && depthBracket == 0 && depthAngle == 0) {
                String member = s.substring(memberStart, i).trim();
                memberStart = i + 1;
                if (member.isEmpty()) continue;
                if (member.startsWith("readonly ")) member = member.substring(9).trim();

                int parenIdx = member.indexOf('(');
                int colonIdx = member.indexOf(':');
                if (parenIdx >= 0 && (colonIdx < 0 || parenIdx < colonIdx)) {
                    String propName = member.substring(0, parenIdx).trim();
                    if (propName.endsWith("?")) propName = propName.substring(0, propName.length() - 1).trim();
                    if (!propName.isEmpty()) {
                        int closeParen = member.lastIndexOf(')');
                        String retType = "@FUNCTION";
                        if (closeParen >= 0 && closeParen < member.length()) {
                            int retColon = member.indexOf(':', closeParen);
                            if (retColon >= 0) retType = member.substring(retColon + 1).trim();
                        }
                        map.put(propName, retType);
                    }
                } else if (colonIdx >= 0) {
                    String propName = member.substring(0, colonIdx).trim();
                    if (propName.endsWith("?")) propName = propName.substring(0, propName.length() - 1).trim();
                    if ((propName.startsWith("'") && propName.endsWith("'"))
                            || (propName.startsWith("\"") && propName.endsWith("\""))) {
                        propName = propName.substring(1, propName.length() - 1);
                    }
                    String propType = member.substring(colonIdx + 1).trim();
                    if (!propName.isEmpty()) map.put(propName, propType);
                }
            }
        }
        return map;
    }

    public static String normalizeTypeScriptType(String typeAnn) {
        if (typeAnn == null) return null;
        String t = typeAnn.trim();
        if (t.startsWith(":")) t = t.substring(1).trim();
        if (t.isEmpty()) return null;
        if (t.startsWith("@")) return t;

        while (t.startsWith("(") && t.endsWith(")")) {
            t = t.substring(1, t.length() - 1).trim();
        }
        List<String> unionParts = splitTopLevel(t, '|');
        if (unionParts.size() > 1) {
            List<String> nonNullParts = new ArrayList<>();
            for (String p : unionParts) {
                String trimmed = p.trim();
                if (!trimmed.isEmpty() && !"null".equals(trimmed) && !"undefined".equals(trimmed) && !"void".equals(trimmed)) {
                    nonNullParts.add(trimmed);
                }
            }
            if (nonNullParts.size() == 1) {
                t = nonNullParts.get(0);
            } else if (nonNullParts.size() > 1) {
                List<String> normalized = new ArrayList<>(nonNullParts.size());
                for (String part : nonNullParts) {
                    String np = normalizeTypeScriptType(part);
                    if (np != null && !np.isEmpty()) normalized.add(np);
                }
                if (normalized.size() == 1) return normalized.get(0);
                if (normalized.size() > 1) return "@UNION_TYPES:" + String.join(",", normalized);
            }
        }
        List<String> intersectionParts = splitTopLevel(t, '&');
        if (intersectionParts.size() > 1) {
            List<String> normalized = new ArrayList<>(intersectionParts.size());
            for (String part : intersectionParts) {
                String np = normalizeTypeScriptType(part);
                if (np != null && !np.isEmpty()) normalized.add(np);
            }
            if (normalized.size() == 1) return normalized.get(0);
            if (normalized.size() > 1) return "@INTERSECTION_TYPES:" + String.join("&", normalized);
        }
        while (t.startsWith("(") && t.endsWith(")")) {
            t = t.substring(1, t.length() - 1).trim();
        }
        t = t.replaceAll("\\[\\s*\\]", "[]");

        if (t.startsWith("Awaited<") && t.endsWith(">")) {
            String inner = normalizeTypeScriptType(t.substring(8, t.length() - 1).trim());
            if (inner != null) {
                if (inner.startsWith("@PROMISE_OF_TS:")) {
                    return normalizeTypeScriptType(inner.substring(15));
                }
                if (inner.startsWith("@PROMISE_INLINE_SHAPE:")) {
                    return "@INLINE_SHAPE:" + inner.substring(22);
                }
                if ("@PROMISE".equals(inner)) return "@ANY";
                return inner;
            }
        }

        if (t.endsWith("[]")) return "@ARRAY_OF_TS:" + t.substring(0, t.length() - 2).trim();
        if ((t.startsWith("Array<") || t.startsWith("ReadonlyArray<")) && t.endsWith(">")) {
            int start = t.indexOf('<');
            return "@ARRAY_OF_TS:" + t.substring(start + 1, t.length() - 1).trim();
        }
        if (t.startsWith("[") && t.endsWith("]")) {
            String inner = t.substring(1, t.length() - 1).trim();
            if (inner.isEmpty()) return "@ARRAY";
            List<String> elems = splitTopLevelCommas(inner);
            return elems.isEmpty() ? "@ARRAY" : "@TUPLE_OF_TS:" + String.join(",", elems);
        }
        if (t.startsWith("Promise<") && t.endsWith(">")) {
            return "@PROMISE_OF_TS:" + t.substring(8, t.length() - 1).trim();
        }
        if (t.startsWith("Set<") && t.endsWith(">")) {
            return "@SET_OF:" + t.substring(4, t.length() - 1).trim();
        }
        if (t.startsWith("Map<") && t.endsWith(">")) {
            return "@MAP_OF:" + t.substring(4, t.length() - 1).trim();
        }
        if (t.startsWith("NodeListOf<") && t.endsWith(">")) {
            return "@ARRAY_OF_TS:" + t.substring(11, t.length() - 1).trim();
        }
        if (t.startsWith("Iterable<") && t.endsWith(">")) {
            return "@ITERABLE_OF:" + t.substring(9, t.length() - 1).trim();
        }
        if (t.startsWith("AsyncIterable<") && t.endsWith(">")) {
            return "@ASYNC_ITERABLE_OF:" + t.substring(14, t.length() - 1).trim();
        }
        if (t.startsWith("{") && t.endsWith("}")) return "@INLINE_TS_OBJECT:" + t;

        switch (t) {
            case "string": return "@STRING";
            case "number": return "@NUMBER";
            case "boolean": return "@BOOLEAN";
            case "any":
            case "never":
            case "void":
                return "@ANY";
            case "unknown": return "@UNKNOWN";
            case "null": return "@NULL";
            case "undefined": return "@UNDEFINED";
            case "CSSStyleDeclaration": return "@CSS_STYLE_DECL";
            case "NodeList":
            case "HTMLCollection":
                return "@NODE_LIST";
            case "Int8Array":
            case "Uint8Array":
            case "Uint8ClampedArray":
            case "Int16Array":
            case "Uint16Array":
            case "Int32Array":
            case "Uint32Array":
            case "Float32Array":
            case "Float64Array":
            case "BigInt64Array":
            case "BigUint64Array":
                return "@TYPED_ARRAY";
            default: break;
        }
        int genericAngle = t.indexOf('<');
        if (genericAngle > 0 && t.endsWith(">")) {
            String rawBase = t.substring(0, genericAngle).trim();
            if (isStandardDomEventType(rawBase)) {
                return "@DOM_EVENT:" + rawBase;
            }
        }
        if (isStandardDomElementType(t)) {
            return "@DOM_ELEMENT:" + t;
        }
        if (isStandardDomEventType(t)) {
            return "@DOM_EVENT:" + t;
        }
        if ("Response".equals(t) || "Request".equals(t) || "Headers".equals(t) || "FormData".equals(t)
                || "URL".equals(t) || "URLSearchParams".equals(t) || "Blob".equals(t)
                || "Map".equals(t) || "Set".equals(t)
                || "Date".equals(t) || "RegExp".equals(t)) {
            return "@" + t.toUpperCase();
        }
        if ("AbortController".equals(t)) return "@ABORT_CONTROLLER";
        return t;
    }

    private static boolean isStandardDomElementType(String t) {
        if (t == null || t.isEmpty()) return false;
        return "Element".equals(t) || "HTMLElement".equals(t) || "SVGElement".equals(t)
                || "MathMLElement".equals(t) || "Node".equals(t) || "Document".equals(t)
                || (t.startsWith("HTML") && t.endsWith("Element"))
                || (t.startsWith("SVG") && t.endsWith("Element"));
    }

    private static boolean isStandardDomEventType(String t) {
        if (t == null || t.isEmpty()) return false;
        switch (t) {
            case "Event":
            case "UIEvent":
            case "MouseEvent":
            case "KeyboardEvent":
            case "InputEvent":
            case "FocusEvent":
            case "PointerEvent":
            case "TouchEvent":
            case "WheelEvent":
            case "DragEvent":
            case "ClipboardEvent":
            case "SubmitEvent":
            case "MessageEvent":
            case "StorageEvent":
            case "CustomEvent":
            case "ErrorEvent":
            case "ProgressEvent":
            case "AnimationEvent":
            case "TransitionEvent":
            case "HashChangeEvent":
            case "PopStateEvent":
            case "PageTransitionEvent":
            case "BeforeUnloadEvent":
                return true;
            default:
                return false;
        }
    }

    public static List<String> splitTopLevelCommas(String text) {
        return splitTopLevel(text, ',');
    }

    public static List<String> splitTopLevel(String text, char separator) {
        List<String> list = new ArrayList<>();
        if (text == null || text.trim().isEmpty()) return list;
        int start = 0;
        int angleDepth = 0;
        int squareDepth = 0;
        int curlyDepth = 0;
        int parenDepth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') angleDepth++;
            else if (c == '>' && angleDepth > 0) angleDepth--;
            else if (c == '[') squareDepth++;
            else if (c == ']' && squareDepth > 0) squareDepth--;
            else if (c == '{') curlyDepth++;
            else if (c == '}' && curlyDepth > 0) curlyDepth--;
            else if (c == '(') parenDepth++;
            else if (c == ')' && parenDepth > 0) parenDepth--;
            else if (c == separator && angleDepth == 0 && squareDepth == 0 && curlyDepth == 0 && parenDepth == 0) {
                String part = text.substring(start, i).trim();
                if (!part.isEmpty()) list.add(part);
                start = i + 1;
            }
        }
        if (start < text.length()) {
            String part = text.substring(start).trim();
            if (!part.isEmpty()) list.add(part);
        }
        return list;
    }

    public static List<String> splitUnionTypes(String payload) {
        List<String> branches = new ArrayList<>();
        if (payload == null || payload.isEmpty()) return branches;
        for (String raw : splitTopLevelCommas(payload)) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            if (!trimmed.startsWith("@") && !branches.isEmpty()) {
                String last = branches.get(branches.size() - 1);
                if (last.startsWith("@INLINE_SHAPE:") || last.startsWith("@ARRAY_OF_INLINE_SHAPE:")
                        || last.startsWith("@PROMISE_INLINE_SHAPE:")) {
                    branches.set(branches.size() - 1, last + "," + trimmed);
                    continue;
                }
            }
            branches.add(trimmed);
        }
        return branches;
    }

    @Nullable
    public static String findNarrowedTypeForSymbol(JsSyntaxTree tree, String source, String symbol, int offset) {
        if (tree == null || source == null || symbol == null || offset <= 0 || offset > source.length()) return null;
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_IF_STMT || type == JsSyntaxTree.N_WHILE_STMT) {
                int start = tree.nodeStart[i];
                int end = tree.nodeEnd[i];
                if (start < offset && (end <= 0 || offset <= end)) {
                    String narrowed = inspectConditionForTypeGuard(tree, source, i, symbol, offset);
                    if (narrowed != null) return narrowed;
                }
            }
        }
        return null;
    }

    @Nullable
    private static String inspectConditionForTypeGuard(JsSyntaxTree tree, String source, int ifNode, String symbol, int offset) {
        int ifStart = tree.nodeStart[ifNode];
        int openParen = source.indexOf('(', ifStart);
        if (openParen < 0 || openParen >= offset) return null;

        int closeParen = -1;
        int depth = 0;
        int maxScan = Math.min(source.length(), ifStart + 2000);
        for (int p = openParen; p < maxScan; p++) {
            char c = source.charAt(p);
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) {
                    closeParen = p;
                    break;
                }
            }
        }
        if (closeParen < 0 || offset <= closeParen) return null;

        String cond = source.substring(openParen + 1, closeParen).trim();
        if (!cond.contains(symbol)) return null;

        boolean isElseBranch = false;
        int elseIdx = source.indexOf("else", closeParen);
        if (elseIdx > 0 && elseIdx < offset && (tree.nodeEnd[ifNode] <= 0 || elseIdx < tree.nodeEnd[ifNode])) {
            isElseBranch = true;
        }
        return evaluateTypeGuardCondition(cond, symbol, isElseBranch);
    }

    @Nullable
    private static String evaluateTypeGuardCondition(String cond, String symbol, boolean isElseBranch) {
        String quotedSymbol = Pattern.quote(symbol);
        Matcher m = Pattern.compile("typeof\\s+" + quotedSymbol + "\\s*(===?|!==?)\\s*['\"]([a-zA-Z]+)['\"]").matcher(cond);
        if (m.find()) {
            boolean isEq = m.group(1).startsWith("==");
            if ((isEq && !isElseBranch) || (!isEq && isElseBranch)) {
                return mapTypeofResultToType(m.group(2));
            }
        }

        Matcher m2 = Pattern.compile("['\"]([a-zA-Z]+)['\"]\\s*(===?|!==?)\\s*typeof\\s+" + quotedSymbol).matcher(cond);
        if (m2.find()) {
            boolean isEq = m2.group(2).startsWith("==");
            if ((isEq && !isElseBranch) || (!isEq && isElseBranch)) {
                return mapTypeofResultToType(m2.group(1));
            }
        }

        Matcher mInst = Pattern.compile(quotedSymbol + "\\s+instanceof\\s+([A-Za-z0-9_$]+)").matcher(cond);
        if (mInst.find() && !isElseBranch) {
            return mInst.group(1);
        }

        if (Pattern.compile("Array\\.isArray\\s*\\(\\s*" + quotedSymbol + "\\s*\\)").matcher(cond).find() && !isElseBranch) {
            return "@ARRAY";
        }

        Matcher mIn = Pattern.compile("['\"]([A-Za-z_$][A-Za-z0-9_$]*)['\"]\\s+in\\s+" + quotedSymbol + "(?![\\w$])").matcher(cond);
        if (mIn.find() && !isElseBranch) {
            return "@IN_PROP:" + mIn.group(1);
        }

        if (!isElseBranch) {
            String trimmedCond = cond.trim();
            if (trimmedCond.equals(symbol)
                    || Pattern.compile("(?:^|[(&|])\\s*" + quotedSymbol + "\\s*(?:$|[)&|])").matcher(trimmedCond).find()
                    || Pattern.compile(quotedSymbol + "\\s*!==?\\s*(?:null|undefined)").matcher(trimmedCond).find()) {
                return "@TRUTHY_NARROW";
            }
        }
        return null;
    }

    private static String mapTypeofResultToType(String typeStr) {
        if ("string".equals(typeStr)) return "@STRING";
        if ("number".equals(typeStr)) return "@NUMBER";
        if ("boolean".equals(typeStr)) return "@BOOLEAN";
        if ("function".equals(typeStr)) return "@FUNCTION";
        if ("object".equals(typeStr)) return "@OBJECT";
        if ("undefined".equals(typeStr)) return "@UNDEFINED";
        if ("symbol".equals(typeStr)) return "@SYMBOL";
        if ("bigint".equals(typeStr)) return "@BIGINT";
        return "@ANY";
    }

    public static int findTypeDeclarationNode(@Nullable JsSyntaxTree tree, @NonNull String typeName) {
        if (tree == null) return 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
            if (typeName.equals(tree.nodeName[id])) {
                int nt = tree.nodeType[id];
                if (nt == JsSyntaxTree.N_INTERFACE || nt == JsSyntaxTree.N_CLASS_DECL || nt == JsSyntaxTree.N_TYPE_ALIAS) {
                    return id;
                }
            }
        }
        return 0;
    }

    @Nullable
    public static String resolveMemberTypeFromAst(
            JsSyntaxTree tree,
            String typeName,
            String memberName,
            @Nullable File currentFile) {
        return resolveMemberTypeFromAst(tree, typeName, memberName, currentFile, null);
    }

    @Nullable
    public static String resolveMemberTypeFromAst(
            JsSyntaxTree tree,
            String typeName,
            String memberName,
            @Nullable File currentFile,
            @Nullable String currentBufferText) {
        return resolveMemberTypeFromAst(tree, typeName, memberName, currentFile, currentBufferText, new HashSet<>(), 0);
    }

    @Nullable
    private static String resolveMemberTypeFromAst(
            JsSyntaxTree tree,
            String typeName,
            String memberName,
            @Nullable File currentFile,
            @Nullable String currentBufferText,
            Set<String> visited,
            int depth) {
        if (typeName == null || memberName == null || depth > 10 || !visited.add(typeName)) return null;

        if (typeName.startsWith("@INTERSECTION_TYPES:")) {
            for (String part : splitTopLevel(typeName.substring(20), '&')) {
                String resolved = resolveMemberTypeFromAst(tree, part.trim(), memberName, currentFile, currentBufferText, visited, depth + 1);
                if (resolved != null) return resolved;
            }
            return null;
        }
        if (typeName.startsWith("@RECORD_OF:")) {
            return normalizeTypeScriptType(typeName.substring(11));
        }

        String resolvedUtil = resolveUtilityOrGenericType(tree, typeName, currentFile);
        if (resolvedUtil != null && !resolvedUtil.equals(typeName)) {
            if (resolvedUtil.startsWith("@INLINE_TS_OBJECT:")) {
                String propType = extractObjectTypePropertyMap(resolvedUtil.substring(18)).get(memberName);
                if (propType != null) return normalizeTypeScriptType(propType);
            } else {
                String resolved = resolveMemberTypeFromAst(tree, resolvedUtil, memberName, currentFile, currentBufferText, visited, depth + 1);
                if (resolved != null) return resolved;
            }
        }

        int angleIdx = typeName.indexOf('<');
        if (angleIdx > 0 && typeName.endsWith(">")) {
            String baseGeneric = typeName.substring(0, angleIdx).trim();
            String argsRaw = typeName.substring(angleIdx + 1, typeName.length() - 1).trim();
            String genericMember = resolveGenericMemberType(tree, baseGeneric, argsRaw, memberName, currentFile, currentBufferText);
            if (genericMember != null) return genericMember;
        }

        JsSyntaxTree searchTree = tree;
        File resolvedFile = currentFile;
        int foundOwnerId = findTypeDeclarationNode(searchTree, typeName);
        if (foundOwnerId <= 0 && !typeName.isEmpty()) {
            WorkspaceIndex pIdx = WorkspaceIndex.getInstance();
            if (pIdx != null) {
                List<LspLocation> defs = pIdx.findDefinitions(typeName);
                if (defs != null) {
                    for (LspLocation loc : defs) {
                        if (loc == null || loc.uri == null) continue;
                        File defFile = new File(loc.uri);
                        ParseResult pr = JsCstSupport.getOrParseJsFile(pIdx, defFile);
                        if (pr != null && pr.tree != null) {
                            int candId = findTypeDeclarationNode(pr.tree, typeName);
                            if (candId > 0) {
                                searchTree = pr.tree;
                                foundOwnerId = candId;
                                resolvedFile = defFile;
                                break;
                            }
                        }
                    }
                }
            }
        }

        if (searchTree != null && foundOwnerId > 0) {
            int ownerType = searchTree.nodeType[foundOwnerId];
            if (ownerType == JsSyntaxTree.N_INTERFACE || ownerType == JsSyntaxTree.N_CLASS_DECL) {
                int childId = searchTree.nodeChild[foundOwnerId];
                int childLoop = 0;
                while (childId > 0 && childId < searchTree.nodeCount && ++childLoop <= searchTree.nodeCount) {
                    if (memberName.equals(searchTree.nodeName[childId])) {
                        int childObj = JsChainResolver.findChildObjectLiteral(searchTree, childId);
                        if (childObj > 0) return "@INLINE_SHAPE_NODE:" + childObj;
                        if (searchTree.shapeTable.containsKey(childId)) return "@INLINE_SHAPE_NODE:" + childId;
                        String directAnn = searchTree.nodeTypeAnn[childId];
                        if (directAnn != null && !directAnn.isEmpty()) {
                            String trimmedAnn = directAnn.startsWith(":") ? directAnn.substring(1).trim() : directAnn.trim();
                            if ("this".equals(trimmedAnn)) return typeName;
                            return directAnn;
                        }
                        int cType = searchTree.nodeType[childId];
                        if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_FUNC_DECL) {
                            String inferredRet = inferClassMethodReturnType(searchTree, foundOwnerId, typeName, childId, resolvedFile);
                            if (inferredRet != null) return inferredRet;
                            String bodyRet = inferFunctionReturnTypeFromBody(searchTree, currentBufferText, childId, resolvedFile);
                            if (bodyRet != null) return bodyRet;
                            return "@VOID";
                        }
                    }
                    childId = searchTree.nodeSibling[childId];
                }
                String extendsName = searchTree.nodeTypeAnn[foundOwnerId];
                if (extendsName != null && !extendsName.isEmpty()) {
                    String parentResolved = resolveMemberTypeFromAst(searchTree, extendsName, memberName, resolvedFile, currentBufferText, visited, depth + 1);
                    if (parentResolved != null) return parentResolved;
                }
            } else if (ownerType == JsSyntaxTree.N_TYPE_ALIAS) {
                String aliasAnn = searchTree.nodeTypeAnn[foundOwnerId];
                if (aliasAnn != null) {
                    String propType = extractObjectTypePropertyMap(aliasAnn).get(memberName);
                    if (propType != null) return propType;
                    String normAlias = normalizeTypeScriptType(aliasAnn);
                    if (normAlias != null && !normAlias.equals(typeName)) {
                        String resolved = resolveMemberTypeFromAst(searchTree, normAlias, memberName, resolvedFile, currentBufferText, visited, depth + 1);
                        if (resolved != null) return resolved;
                    }
                }
            }
        }

        List<CompletionItem> crossFileMembers = WorkspaceIndex.getInstance().getClassMembers(typeName);
        if (crossFileMembers != null && !crossFileMembers.isEmpty()) {
            for (CompletionItem ci : crossFileMembers) {
                String label = JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel());
                if (memberName.equals(label)) {
                    String detail = ci.getDetail();
                    if (detail != null && !detail.isEmpty() && !"Method".equals(detail) && !"Property".equals(detail)) {
                        return detail;
                    }
                }
            }
        }
        return null;
    }

    @Nullable
    private static String inferClassMethodReturnType(
            @NonNull JsSyntaxTree tree,
            int classId,
            @NonNull String className,
            int methodId,
            @Nullable File currentFile) {
        String sourceText = findSourceTextForTree(tree, currentFile);
        if (sourceText == null) {
            sourceText = findSourceTextBySymbol(tree, classId, className);
        }
        String bodyRet = inferFunctionReturnTypeFromBody(tree, sourceText, methodId, currentFile);
        if ("this".equals(bodyRet)) {
            return className;
        }
        if (bodyRet != null && bodyRet.startsWith("this.")) {
            String fieldName = bodyRet.substring(5).trim();
            int fChild = tree.nodeChild[classId];
            int guard = 0;
            while (fChild > 0 && fChild < tree.nodeCount && ++guard <= tree.nodeCount) {
                if (fieldName.equals(tree.nodeName[fChild]) && tree.nodeTypeAnn[fChild] != null && !tree.nodeTypeAnn[fChild].isEmpty()) {
                    return tree.nodeTypeAnn[fChild];
                }
                fChild = tree.nodeSibling[fChild];
            }
            if (sourceText != null) {
                int cs = Math.max(0, tree.nodeStart[classId]);
                int ce = Math.min(sourceText.length(), tree.nodeEnd[classId]);
                if (cs < ce) {
                    String classSrc = sourceText.substring(cs, ce);
                    Matcher fm = Pattern.compile("this\\." + Pattern.quote(fieldName) + "\\s*=\\s*([^;\\n]+)").matcher(classSrc);
                    if (fm.find()) {
                        String rhs = fm.group(1).trim();
                        String fType = JsTypeInference.inferFromText(rhs, tree, null, null);
                        if (fType != null && !fType.isEmpty()) return fType;
                    }
                }
            }
            return null;
        }
        return bodyRet;
    }

    @Nullable
    private static String findSourceTextBySymbol(
            @NonNull JsSyntaxTree tree,
            int declNodeId,
            @Nullable String symbolName) {
        WorkspaceIndex pIdx = WorkspaceIndex.getInstance();
        if (pIdx == null || symbolName == null || symbolName.isEmpty()) return null;
        List<LspLocation> defs = pIdx.findDefinitions(symbolName);
        if (defs == null) return null;
        int requiredEnd = (declNodeId > 0 && declNodeId < tree.nodeCount) ? tree.nodeEnd[declNodeId] : 0;
        for (LspLocation loc : defs) {
            if (loc == null || loc.uri == null) continue;
            TextSnapshot snap = DocumentStore.getInstance().getSnapshot(loc.uri);
            String candidate = snap != null ? snap.getText() : null;
            if (candidate == null) {
                ParseResult pr = JsCstSupport.getParseResult(pIdx, loc.uri);
                if (pr != null) candidate = pr.source;
            }
            if (candidate != null && requiredEnd <= candidate.length()) {
                return candidate;
            }
        }
        return null;
    }

    @Nullable
    public static String inferFunctionReturnTypeFromBody(
            @Nullable JsSyntaxTree tree,
            @Nullable String currentBufferText,
            int funcNodeId,
            @Nullable File currentFile) {
        if (tree == null || funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return null;
        String sourceText = currentBufferText != null ? currentBufferText : findSourceTextForTree(tree, currentFile);
        if (sourceText == null) return null;

        ScopeTree scopeTree = ScopeTree.build(tree);
        List<String> retTypes = new ArrayList<>();
        collectReturnExpressionTypes(tree, scopeTree, sourceText, funcNodeId, retTypes, 0);
        if (retTypes.isEmpty() && tree.nodeType[funcNodeId] == JsSyntaxTree.N_ARROW_FUNC) {
            int s = Math.max(0, tree.nodeStart[funcNodeId]);
            int e = Math.min(sourceText.length(), tree.nodeEnd[funcNodeId]);
            if (s < e) {
                String arrowSrc = sourceText.substring(s, e);
                int arrowIdx = arrowSrc.indexOf("=>");
                if (arrowIdx >= 0) {
                    String body = arrowSrc.substring(arrowIdx + 2).trim();
                    if (!body.startsWith("{")) {
                        String inferred = JsTypeInference.inferFromText(body, tree, scopeTree, null);
                        if (inferred != null && !inferred.isEmpty()) retTypes.add(inferred);
                    }
                }
            }
        }
        return retTypes.isEmpty() ? null : retTypes.get(0);
    }

    private static void collectReturnExpressionTypes(
            @NonNull JsSyntaxTree tree,
            @Nullable ScopeTree scopeTree,
            @NonNull String sourceText,
            int nodeId,
            @NonNull List<String> out,
            int depth) {
        if (depth > 25 || nodeId <= 0 || nodeId >= tree.nodeCount) return;
        int child = tree.nodeChild[nodeId];
        int guard = 0;
        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
            int t = tree.nodeType[child];
            if (t == JsSyntaxTree.N_STATEMENT) {
                int s = Math.max(0, tree.nodeStart[child]);
                int e = Math.min(sourceText.length(), tree.nodeEnd[child]);
                if (s < e) {
                    String stmt = sourceText.substring(s, e).trim();
                    if (stmt.startsWith("return")) {
                        String after = stmt.substring(6).trim();
                        if (after.endsWith(";")) after = after.substring(0, after.length() - 1).trim();
                        if (!after.isEmpty()) {
                            if ("this".equals(after) || after.startsWith("this.")) {
                                out.add(after);
                            } else {
                                String inferred = JsTypeInference.inferFromText(after, tree, scopeTree, null);
                                if (inferred != null && !inferred.isEmpty()) out.add(inferred);
                            }
                        }
                    }
                }
            }
            if (t != JsSyntaxTree.N_FUNC_DECL && t != JsSyntaxTree.N_ARROW_FUNC && t != JsSyntaxTree.N_METHOD) {
                collectReturnExpressionTypes(tree, scopeTree, sourceText, child, out, depth + 1);
            }
            child = tree.nodeSibling[child];
        }
    }

    @Nullable
    public static String resolveJsDocReturnType(
            @Nullable JsSyntaxTree tree,
            @Nullable String currentBufferText,
            int funcNodeId,
            @Nullable File currentFile) {
        if (tree == null || funcNodeId <= 0 || funcNodeId >= tree.nodeCount) return null;
        String sourceText = currentBufferText != null ? currentBufferText : findSourceTextForTree(tree, currentFile);
        if (sourceText == null) return null;
        int declOffset = tree.nodeStart[funcNodeId];
        if (tree.nodeParent[funcNodeId] > 0 && tree.nodeType[tree.nodeParent[funcNodeId]] == JsSyntaxTree.N_EXPORT) {
            declOffset = tree.nodeStart[tree.nodeParent[funcNodeId]];
        }
        DocCommentParser.DocCommentInfo doc = DocCommentParser.extractDoc(sourceText, declOffset);
        if (doc != null && doc.returnType != null && !doc.returnType.trim().isEmpty()) {
            return doc.returnType.trim();
        }
        return null;
    }

    @Nullable
    public static String findSourceTextForTree(@NonNull JsSyntaxTree tree, @Nullable File currentFile) {
        WorkspaceIndex pIdx = WorkspaceIndex.getInstance();
        if (pIdx != null) {
            if (currentFile != null) {
                ParseResult cur = JsCstSupport.getParseResult(pIdx, currentFile.getAbsolutePath());
                if (cur != null && cur.tree == tree && cur.source != null) return cur.source;
            }
            for (String u : pIdx.getAllUris()) {
                ParseResult pr = JsCstSupport.getParseResult(pIdx, u);
                if (pr != null && pr.tree == tree && pr.source != null) return pr.source;
            }
            if (currentFile != null) {
                ParseResult cur = JsCstSupport.getParseResult(pIdx, currentFile.getAbsolutePath());
                if (cur != null && cur.source != null && tree.nodeCount > 0 && tree.nodeEnd[0] <= cur.source.length()) {
                    return cur.source;
                }
            }
        }
        if (currentFile != null) {
            TextSnapshot snap = DocumentStore.getInstance().getSnapshot(currentFile.getAbsolutePath());
            if (snap != null && snap.getText() != null && tree.nodeCount > 0 && tree.nodeEnd[0] <= snap.getText().length()) {
                return snap.getText();
            }
        }
        return null;
    }

    /**
     * Resolves TypeScript utility types ({@code Partial}, {@code Required}, {@code Readonly},
     * {@code Pick}, {@code Omit}, {@code Record}, {@code ReturnType}, {@code Awaited}) into
     * concrete internal type representations or target type names.
     */
    @Nullable
    public static String resolveUtilityOrGenericType(
            @Nullable JsSyntaxTree tree,
            @Nullable String typeName,
            @Nullable File currentFile) {
        if (typeName == null) return null;
        String t = typeName.trim();
        int angle = t.indexOf('<');
        if (angle <= 0 || !t.endsWith(">")) return null;
        String util = t.substring(0, angle).trim();
        String inner = t.substring(angle + 1, t.length() - 1).trim();
        List<String> args = splitTopLevelCommas(inner);
        if (args.isEmpty()) return null;

        switch (util) {
            case "Partial":
            case "Required":
            case "Readonly":
                return normalizeTypeScriptType(args.get(0));
            case "Awaited": {
                String norm = normalizeTypeScriptType(args.get(0));
                if (norm != null && norm.startsWith("@PROMISE_OF_TS:")) {
                    return normalizeTypeScriptType(norm.substring(15));
                }
                return norm;
            }
            case "Pick":
            case "Omit": {
                if (args.size() < 2) return null;
                Map<String, String> baseProps = extractTypePropertyMap(tree, args.get(0).trim(), currentFile, new HashSet<>(), 0);
                if (baseProps.isEmpty()) return null;
                Set<String> keys = extractStringUnionKeys(args.get(1));
                Map<String, String> filtered = new LinkedHashMap<>();
                for (Map.Entry<String, String> e : baseProps.entrySet()) {
                    boolean inKeys = keys.contains(e.getKey());
                    if (("Pick".equals(util) && inKeys) || ("Omit".equals(util) && !inKeys)) {
                        filtered.put(e.getKey(), e.getValue());
                    }
                }
                return formatInlineTsObject(filtered);
            }
            case "Record": {
                if (args.size() < 2) return null;
                String valType = args.get(1).trim();
                Set<String> keys = extractStringUnionKeys(args.get(0));
                if (!keys.isEmpty()) {
                    Map<String, String> recMap = new LinkedHashMap<>();
                    for (String k : keys) recMap.put(k, valType);
                    return formatInlineTsObject(recMap);
                }
                return "@RECORD_OF:" + valType;
            }
            case "ReturnType": {
                String target = args.get(0).trim();
                if (target.startsWith("typeof ") && tree != null) {
                    String fnName = target.substring(7).trim();
                    for (int i = 1; i < tree.nodeCount; i++) {
                        int nt = tree.nodeType[i];
                        if (fnName.equals(tree.nodeName[i]) && (nt == JsSyntaxTree.N_FUNC_DECL || nt == JsSyntaxTree.N_ARROW_FUNC || nt == JsSyntaxTree.N_VAR_DECL)) {
                            if (tree.nodeTypeAnn[i] != null && !tree.nodeTypeAnn[i].isEmpty()) {
                                String ann = tree.nodeTypeAnn[i];
                                int arrow = ann.indexOf("=>");
                                return normalizeTypeScriptType(arrow >= 0 ? ann.substring(arrow + 2).trim() : ann);
                            }
                            String bodyRet = inferFunctionReturnTypeFromBody(tree, null, i, currentFile);
                            if (bodyRet != null) return normalizeTypeScriptType(bodyRet);
                        }
                    }
                } else if (tree != null) {
                    int aliasId = findTypeDeclarationNode(tree, target);
                    if (aliasId > 0 && tree.nodeType[aliasId] == JsSyntaxTree.N_TYPE_ALIAS && tree.nodeTypeAnn[aliasId] != null) {
                        String ann = tree.nodeTypeAnn[aliasId];
                        int arrow = ann.indexOf("=>");
                        if (arrow >= 0) return normalizeTypeScriptType(ann.substring(arrow + 2).trim());
                    }
                }
                return null;
            }
            default:
                return null;
        }
    }

    /**
     * Collects all named properties and their raw type annotations for an interface, class,
     * type alias, intersection, or inline TS object.
     */
    @NonNull
    public static Map<String, String> extractTypePropertyMap(
            @Nullable JsSyntaxTree tree,
            @Nullable String typeName,
            @Nullable File currentFile) {
        return extractTypePropertyMap(tree, typeName, currentFile, new HashSet<>(), 0);
    }

    @NonNull
    private static Map<String, String> extractTypePropertyMap(
            @Nullable JsSyntaxTree tree,
            @Nullable String typeName,
            @Nullable File currentFile,
            Set<String> visited,
            int depth) {
        Map<String, String> out = new LinkedHashMap<>();
        if (typeName == null || typeName.isEmpty() || depth > 8 || !visited.add(typeName)) return out;
        String t = typeName.trim();
        if (t.startsWith("@INLINE_TS_OBJECT:")) {
            out.putAll(extractObjectTypePropertyMap(t.substring(18)));
            return out;
        }
        if (t.startsWith("{") && t.endsWith("}")) {
            out.putAll(extractObjectTypePropertyMap(t));
            return out;
        }
        if (t.startsWith("@INTERSECTION_TYPES:")) {
            for (String p : splitTopLevel(t.substring(20), '&')) {
                out.putAll(extractTypePropertyMap(tree, p.trim(), currentFile, visited, depth + 1));
            }
            return out;
        }
        List<String> inter = splitTopLevel(t, '&');
        if (inter.size() > 1) {
            for (String p : inter) {
                out.putAll(extractTypePropertyMap(tree, p.trim(), currentFile, visited, depth + 1));
            }
            return out;
        }
        String resolvedUtil = resolveUtilityOrGenericType(tree, t, currentFile);
        if (resolvedUtil != null && !resolvedUtil.equals(t)) {
            return extractTypePropertyMap(tree, resolvedUtil, currentFile, visited, depth + 1);
        }
        if (tree == null) return out;
        int ownerId = findTypeDeclarationNode(tree, t);
        if (ownerId <= 0) return out;
        int ownerType = tree.nodeType[ownerId];
        if (ownerType == JsSyntaxTree.N_TYPE_ALIAS && tree.nodeTypeAnn[ownerId] != null) {
            String ann = tree.nodeTypeAnn[ownerId].trim();
            Map<String, String> objProps = extractObjectTypePropertyMap(ann);
            if (!objProps.isEmpty()) {
                out.putAll(objProps);
            } else {
                out.putAll(extractTypePropertyMap(tree, ann, currentFile, visited, depth + 1));
            }
            return out;
        }
        if (ownerType == JsSyntaxTree.N_INTERFACE || ownerType == JsSyntaxTree.N_CLASS_DECL) {
            String ext = tree.nodeTypeAnn[ownerId];
            if (ext != null && !ext.isEmpty()) {
                out.putAll(extractTypePropertyMap(tree, ext, currentFile, visited, depth + 1));
            }
            int child = tree.nodeChild[ownerId];
            int guard = 0;
            while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
                String nm = tree.nodeName[child];
                if (nm != null && !nm.isEmpty() && !"constructor".equals(nm)) {
                    String ann = tree.nodeTypeAnn[child];
                    if (ann != null && !ann.isEmpty()) {
                        out.put(nm, ann);
                    } else {
                        out.put(nm, tree.nodeType[child] == JsSyntaxTree.N_METHOD ? "@FUNCTION" : "@ANY");
                    }
                }
                child = tree.nodeSibling[child];
            }
        }
        return out;
    }

    /**
     * Resolves a generic type instantiation like {@code Box<User>} into a substituted
     * property map when {@code Box<T>} is declared as a class, interface, or type alias.
     */
    @Nullable
    public static Map<String, String> resolveGenericTypePropertyMap(
            @Nullable JsSyntaxTree tree,
            @NonNull String baseName,
            @NonNull String argsRaw,
            @Nullable File currentFile) {
        return resolveGenericTypePropertyMap(tree, baseName, argsRaw, currentFile, null);
    }

    @Nullable
    public static Map<String, String> resolveGenericTypePropertyMap(
            @Nullable JsSyntaxTree tree,
            @NonNull String baseName,
            @NonNull String argsRaw,
            @Nullable File currentFile,
            @Nullable String currentBufferText) {
        if (tree == null) return null;
        int ownerId = findTypeDeclarationNode(tree, baseName);
        if (ownerId <= 0) return null;
        String src = currentBufferText != null ? currentBufferText : findSourceTextForTree(tree, currentFile);
        if (src == null) return null;
        List<String> paramNames = extractGenericParamNames(src, tree.nodeStart[ownerId], tree.nodeEnd[ownerId]);
        List<String> argTypes = splitTopLevelCommas(argsRaw);
        if (paramNames.isEmpty() || argTypes.isEmpty()) return null;

        Map<String, String> subst = new LinkedHashMap<>();
        int count = Math.min(paramNames.size(), argTypes.size());
        for (int i = 0; i < count; i++) {
            subst.put(paramNames.get(i), argTypes.get(i).trim());
        }
        Map<String, String> baseProps = extractTypePropertyMap(tree, baseName, currentFile, new HashSet<>(), 0);
        if (baseProps.isEmpty()) return null;
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : baseProps.entrySet()) {
            out.put(e.getKey(), substituteTypeParams(e.getValue(), subst));
        }
        return out;
    }

    @Nullable
    private static String resolveGenericMemberType(
            JsSyntaxTree tree,
            String baseGeneric,
            String argsRaw,
            String memberName,
            @Nullable File currentFile,
            @Nullable String currentBufferText) {
        Map<String, String> props = resolveGenericTypePropertyMap(tree, baseGeneric, argsRaw, currentFile, currentBufferText);
        if (props == null) return null;
        String raw = props.get(memberName);
        return raw != null ? normalizeTypeScriptType(raw) : null;
    }

    private static List<String> extractGenericParamNames(String src, int start, int end) {
        List<String> params = new ArrayList<>();
        int s = Math.max(0, start);
        int e = Math.min(src.length(), end);
        if (s >= e) return params;
        int openAngle = src.indexOf('<', s);
        int brace = src.indexOf('{', s);
        if (openAngle < 0 || openAngle >= e || (brace >= 0 && openAngle > brace)) return params;
        int depth = 0;
        int closeAngle = -1;
        for (int i = openAngle; i < e; i++) {
            char c = src.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') {
                depth--;
                if (depth == 0) {
                    closeAngle = i;
                    break;
                }
            }
        }
        if (closeAngle <= openAngle) return params;
        for (String raw : splitTopLevelCommas(src.substring(openAngle + 1, closeAngle))) {
            String name = raw.trim();
            int sp = name.indexOf(' ');
            if (sp > 0) name = name.substring(0, sp).trim();
            int eq = name.indexOf('=');
            if (eq > 0) name = name.substring(0, eq).trim();
            if (!name.isEmpty()) params.add(name);
        }
        return params;
    }

    private static String substituteTypeParams(String typeStr, Map<String, String> subst) {
        if (typeStr == null || subst.isEmpty()) return typeStr;
        String t = typeStr.trim();
        if (subst.containsKey(t)) return subst.get(t);
        String out = t;
        for (Map.Entry<String, String> e : subst.entrySet()) {
            out = out.replaceAll("\\b" + Pattern.quote(e.getKey()) + "\\b", Matcher.quoteReplacement(e.getValue()));
        }
        return out;
    }

    private static Set<String> extractStringUnionKeys(String expr) {
        Set<String> keys = new java.util.LinkedHashSet<>();
        if (expr == null) return keys;
        for (String part : splitTopLevel(expr, '|')) {
            String p = part.trim();
            if ((p.startsWith("'") && p.endsWith("'") && p.length() >= 2)
                    || (p.startsWith("\"") && p.endsWith("\"") && p.length() >= 2)) {
                keys.add(p.substring(1, p.length() - 1));
            }
        }
        return keys;
    }

    private static String formatInlineTsObject(Map<String, String> props) {
        StringBuilder sb = new StringBuilder("@INLINE_TS_OBJECT:{");
        boolean first = true;
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        sb.append('}');
        return sb.toString();
    }
}
