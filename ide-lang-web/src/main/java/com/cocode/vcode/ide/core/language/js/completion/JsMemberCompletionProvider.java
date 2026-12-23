package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.JsTypeInference;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Orchestrates dot-member completion requests for single-identifier receivers,
 * {@code this.}/{@code super.}, inline shapes, built-in namespaces, classes, and chained calls.
 */
public final class JsMemberCompletionProvider {

    public List<CompletionItem> getMemberCompletions(
            String text,
            int dotPos,
            String word,
            @Nullable String receiverExpression,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        Map<String, String> varTypeMap = analysis.getVarTypeMap();
        Map<String, List<String>> bufferObjectShapes = analysis.getBufferObjectShapes();

        List<String> chain = JsChainResolver.extractChainBeforeDot(text, dotPos, analysis);
        if (receiverExpression != null && !receiverExpression.trim().isEmpty()) {
            String trimmedReceiver = receiverExpression.trim();
            List<String> receiverChain = JsChainResolver.extractChainBeforeDot(trimmedReceiver + ".", trimmedReceiver.length(), analysis);
            if (!receiverChain.isEmpty() && (chain.isEmpty() || receiverChain.size() > chain.size())) {
                chain = receiverChain;
            }
        }
        if (chain.isEmpty()) return new ArrayList<>();

        boolean isChained = chain.size() > 1;
        String rawObjectToken = chain.get(chain.size() - 1);
        boolean objectIsMethod = rawObjectToken.endsWith("()");
        String objectToken = objectIsMethod ? rawObjectToken.substring(0, rawObjectToken.length() - 2) : rawObjectToken;

        String rawBaseToken = chain.get(0);
        boolean baseIsMethod = rawBaseToken.endsWith("()");
        String baseToken = baseIsMethod ? rawBaseToken.substring(0, rawBaseToken.length() - 2) : rawBaseToken;

        if (!isChained) {
            List<CompletionItem> direct = tryResolveSingleReceiver(
                    text, dotPos, word, objectToken, objectIsMethod,
                    analysis, cachedTree, cachedScopeTree, varTypeMap, bufferObjectShapes, currentFile);
            if (direct != null) return direct;
        }

        JsChainResolver.ResolvedSymbol inlineJsonSym = isChained
                ? JsonShapeTreeBuilder.tryResolveInlineJsonParseBeforeDot(text, dotPos, chain, analysis, currentFile)
                : null;
        JsMemberChainResolver.ChainState state;
        if (inlineJsonSym != null) {
            state = new JsMemberChainResolver.ChainState(inlineJsonSym.tree);
            state.activeNodeId = inlineJsonSym.nodeId;
            state.inferredType = inlineJsonSym.typeAnn;
            if (chain.size() > 2) {
                List<String> remaining = new ArrayList<>();
                remaining.add("$_json_root");
                remaining.addAll(chain.subList(2, chain.size()));
                JsMemberChainResolver.advanceChainSteps(state, remaining, "$_json_root", text, dotPos, analysis, currentFile);
            }
        } else {
            state = initializeChainState(
                    baseToken, baseIsMethod, text, dotPos,
                    analysis, cachedTree, cachedScopeTree, varTypeMap, currentFile);

            JsMemberChainResolver.advanceChainSteps(state, chain, baseToken, text, dotPos, analysis, currentFile);
        }

        List<CompletionItem> resolved = JsMemberChainResolver.resolveFinalTypeMembers(state, baseToken, word, text, analysis, currentFile);
        if (resolved != null) return resolved;

        if (state.exactMissingProperty) {
            return new ArrayList<>();
        }

        List<CompletionItem> depExports = WorkspaceIndex.getInstance().getExportsForPath(currentFile, objectToken);
        if (depExports != null && !depExports.isEmpty()) {
            return CompletionRanker.filterAndRank(depExports, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }
        List<CompletionItem> depMembers = WorkspaceIndex.getInstance().getDependencyMembers().get(objectToken);
        if (depMembers != null && !depMembers.isEmpty()) {
            return CompletionRanker.filterAndRank(depMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }

        List<CompletionItem> layer3 = JsCrossFileMemberFallback.resolveCrossFileImportMembers(
                baseToken, baseIsMethod, word, text, dotPos, analysis, currentFile);
        if (layer3 != null && !layer3.isEmpty()) return layer3;

        String dynamicTarget = isChained ? buildDynamicReceiverTarget(chain) : baseToken;
        List<CompletionItem> layer4 = dynamicTarget != null
                ? JsCrossFileMemberFallback.resolveDynamicUsageMembers(text, dotPos, dynamicTarget, word)
                : null;
        return (layer4 != null && !layer4.isEmpty()) ? layer4 : new ArrayList<>();
    }

    @Nullable
    private static String buildDynamicReceiverTarget(List<String> chain) {
        if (chain == null || chain.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < chain.size(); i++) {
            String seg = chain.get(i);
            if (seg == null || seg.isEmpty() || seg.startsWith("@") || seg.startsWith("!")
                    || seg.startsWith("[") || seg.contains("(")) {
                return null;
            }
            if (i > 0) sb.append('.');
            sb.append(seg);
        }
        return sb.toString();
    }

    @Nullable
    private List<CompletionItem> tryResolveSingleReceiver(
            String text,
            int dotPos,
            String word,
            String objectToken,
            boolean objectIsMethod,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap,
            @NonNull Map<String, List<String>> bufferObjectShapes,
            @Nullable File currentFile) {
        if ("this".equals(objectToken)) {
            List<CompletionItem> thisMembers = JsClassMemberResolver.getCurrentClassMembers(analysis, dotPos);
            if (!thisMembers.isEmpty()) return CompletionRanker.filterAndRank(thisMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }
        if ("super".equals(objectToken)) {
            List<CompletionItem> superMembers = JsClassMemberResolver.getSuperClassMembers(analysis, dotPos);
            if (!superMembers.isEmpty()) return CompletionRanker.filterAndRank(superMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }

        if (cachedTree != null && cachedScopeTree != null) {
            int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] resolved = cachedScopeTree.lookupSymbol(objectToken, currentScope, dotPos, cachedTree);
            if (resolved != null) {
                int declNodeId = resolved[1];
                if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_CLASS_DECL) {
                    String className = cachedTree.nodeName[declNodeId];
                    if (className == null || className.isEmpty()) className = objectToken;
                    boolean insideClass = JsClassMemberResolver.isCursorInsideClass(cachedTree, dotPos, declNodeId);
                    boolean isInstance = isNewConstructorReceiverBeforeDot(text, dotPos, objectToken);
                    return CompletionRanker.filterAndRank(
                            JsClassMemberResolver.buildClassMemberItems(cachedTree, declNodeId, className, !isInstance, insideClass),
                            word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                } else if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_ENUM) {
                    List<CompletionItem> enumMembers = JsClassMemberResolver.getEnumMembers(cachedTree, declNodeId, word);
                    if (!enumMembers.isEmpty()) return CompletionRanker.filterAndRank(enumMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                } else if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_INTERFACE) {
                    List<CompletionItem> ifaceMembers = JsClassMemberResolver.getInterfaceMembers(cachedTree, declNodeId, word);
                    if (!ifaceMembers.isEmpty()) return CompletionRanker.filterAndRank(ifaceMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                }
                String declAnnCheck = cachedTree.nodeTypeAnn[declNodeId];
                boolean hasExplicitDeclAnn = declAnnCheck != null && !declAnnCheck.isEmpty()
                        && !"object".equalsIgnoreCase(declAnnCheck) && !"@OBJECT".equals(declAnnCheck)
                        && !declAnnCheck.startsWith("@ELEMENT_OF:") && !declAnnCheck.startsWith("@AWAIT_ELEMENT_OF:")
                        && !declAnnCheck.startsWith("@TUPLE_ELEM:") && !declAnnCheck.startsWith("@PROP_OF:")
                        && !declAnnCheck.startsWith("@DESTRUCTURE_");
                String[] shape = cachedTree.shapeTable.get(declNodeId);
                String varMapType = varTypeMap.get(objectToken);
                boolean hasSpreadOrRicherVarType = varMapType != null && (varMapType.startsWith(":")
                        || (varMapType.startsWith("@INLINE_TS_OBJECT:")
                        && (shape == null || JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(varMapType.substring(18)).size() > shape.length)));
                if (hasExplicitDeclAnn || hasSpreadOrRicherVarType) {
                    return null;
                }
                if (shape == null) {
                    String declAnn = cachedTree.nodeTypeAnn[declNodeId];
                    if (declAnn != null && (declAnn.startsWith("@ELEMENT_OF:") || declAnn.startsWith("@AWAIT_ELEMENT_OF:")
                            || declAnn.startsWith("@TUPLE_ELEM:") || declAnn.startsWith("@PROP_OF:"))) {
                        String resolvedLoopType = JsTypeResolver.resolveElementType(
                                text, declAnn, dotPos, cachedTree, cachedScopeTree, varTypeMap);
                        if (resolvedLoopType != null && !"@ANY".equals(resolvedLoopType)) {
                            List<CompletionItem> loopMembers = JsMemberChainResolver.getTypeMembers(cachedTree, resolvedLoopType, word);
                            if (loopMembers != null && !loopMembers.isEmpty()) {
                                return CompletionRanker.filterAndRank(loopMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                            }
                        }
                    }
                }
                if (shape == null) {
                    int parentId = cachedTree.nodeParent[declNodeId];
                    if (parentId > 0 && "{destructure}".equals(cachedTree.nodeName[parentId])) {
                        JsTypeResolver.resolveDestructuredType(cachedTree, cachedScopeTree, declNodeId, dotPos, 0, currentFile);
                        shape = cachedTree.shapeTable.get(declNodeId);
                    }
                }
                if (shape == null) {
                    shape = resolveShapeNodeFromVarTypeMap(cachedTree, varTypeMap.get(objectToken));
                }
                if (shape != null) {
                    List<CompletionItem> shapeMembers = buildShapeItems(shape);
                    if (!shapeMembers.isEmpty()) return CompletionRanker.filterAndRank(shapeMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                }
            }
        }

        if (cachedTree != null) {
            String[] s = resolveShapeNodeFromVarTypeMap(cachedTree, varTypeMap.get(objectToken));
            if (s != null && s.length > 0) return CompletionRanker.filterAndRank(buildShapeItems(s), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }

        List<String> bufferShape = bufferObjectShapes.get(objectToken);
        if (bufferShape != null && !bufferShape.isEmpty()) {
            return CompletionRanker.filterAndRank(buildShapeItems(bufferShape), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }

        // Cross-script classic <script src="..."> single-receiver fallback (reverse document order).
        // Runs before DOT_METHODS so user declarations in app.js shadow built-in Window properties.
        if (!objectIsMethod && !analysis.getLinkedAnalyses().isEmpty()) {
            JsDocumentAnalysis linkedOwner = analysis.findLinkedAnalysisDeclaring(objectToken);
            if (linkedOwner != null) {
                JsSyntaxTree lTree = linkedOwner.getSyntaxTree();
                ScopeTree lScope = linkedOwner.getScopeTree();
                if (lTree != null && lScope != null) {
                    int[] lRes = lScope.lookupSymbol(objectToken, 0);
                    if (lRes != null && lRes[1] > 0 && lRes[1] < lTree.nodeCount) {
                        int lDecl = lRes[1];
                        if (lTree.nodeType[lDecl] == JsSyntaxTree.N_CLASS_DECL) {
                            String className = lTree.nodeName[lDecl];
                            if (className == null || className.isEmpty()) className = objectToken;
                            boolean isInstance = isNewConstructorReceiverBeforeDot(text, dotPos, objectToken);
                            return CompletionRanker.filterAndRank(
                                    JsClassMemberResolver.buildClassMemberItems(lTree, lDecl, className, !isInstance, false),
                                    word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                        } else if (lTree.nodeType[lDecl] == JsSyntaxTree.N_ENUM) {
                            List<CompletionItem> enumMembers = JsClassMemberResolver.getEnumMembers(lTree, lDecl, word);
                            if (!enumMembers.isEmpty()) return CompletionRanker.filterAndRank(enumMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                        } else if (lTree.nodeType[lDecl] == JsSyntaxTree.N_INTERFACE) {
                            List<CompletionItem> ifaceMembers = JsClassMemberResolver.getInterfaceMembers(lTree, lDecl, word);
                            if (!ifaceMembers.isEmpty()) return CompletionRanker.filterAndRank(ifaceMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                        }
                        String[] lShape = lTree.shapeTable.get(lDecl);
                        if (lShape != null && lShape.length > 0) {
                            return CompletionRanker.filterAndRank(buildShapeItems(lShape), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                        }
                    }
                }
                List<String> lBufShape = linkedOwner.getBufferObjectShape(objectToken);
                if (lBufShape != null && !lBufShape.isEmpty()) {
                    return CompletionRanker.filterAndRank(buildShapeItems(lBufShape), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                }
            }
        }

        if (!objectIsMethod) {
            Matcher objLitMatcher = Pattern.compile(
                    "(?:const|let|var)\\s+" + Pattern.quote(objectToken) + "\\s*=\\s*\\{", Pattern.MULTILINE
            ).matcher(text);
            if (objLitMatcher.find()) {
                int braceStart = objLitMatcher.end() - 1;
                int braceEnd = JsSemanticModelBuilder.findClosingBrace(text, braceStart);
                if (braceEnd > braceStart) {
                    List<String> keys = JsSemanticModelBuilder.extractObjectLiteralKeys(text.substring(braceStart + 1, braceEnd));
                    if (!keys.isEmpty()) {
                        return CompletionRanker.filterAndRank(buildShapeItems(keys), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                    }
                }
            }
        }

        boolean shadowedInScope = varTypeMap.containsKey(objectToken)
                || analysis.isDeclaredInLinkedScripts(objectToken)
                || (cachedTree != null && cachedScopeTree != null
                && cachedScopeTree.lookupSymbol(objectToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree) != null);
        if (!shadowedInScope) {
            for (String[] pair : JsStandardLibrary.DOT_METHODS) {
                if (pair[0].equals(objectToken) || ("window".equalsIgnoreCase(objectToken) && "window".equalsIgnoreCase(pair[0]))) {
                    return JsBuiltinMemberCatalog.buildMemberList(pair[0], pair[1].split(","), word, CompletionItem.Type.BUILTIN);
                }
            }
        }

        if (objectIsMethod && JsStandardLibrary.PROMISE_FUNCTIONS.contains(objectToken)) {
            return JsBuiltinMemberCatalog.buildMemberList("Promise", JsStandardLibrary.PROTOTYPE_METHODS.get("promise"), word, CompletionItem.Type.FUNCTION);
        }

        if (!objectIsMethod) {
            int rLen = word != null ? word.length() : 0;
            List<CompletionItem> depExports = WorkspaceIndex.getInstance().getExportsForPath(currentFile, objectToken);
            if (depExports != null && !depExports.isEmpty()) {
                return CompletionRanker.filterAndRank(copyWithReplaceLength(depExports, rLen), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            }
            List<CompletionItem> depMembers = WorkspaceIndex.getInstance().getDependencyMembers(currentFile, objectToken);
            if (depMembers != null && !depMembers.isEmpty()) {
                return CompletionRanker.filterAndRank(copyWithReplaceLength(depMembers, rLen), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            }
            // Fall back to a hyphenated package name (e.g. `calc-lib.`) only after JS identifier resolution misses,
            // so arithmetic subtraction like `base-total.` resolves `total` first.
            String hyphenatedToken = extractHyphenatedTokenBeforeDot(text, dotPos);
            if (hyphenatedToken != null && !hyphenatedToken.equals(objectToken)) {
                List<CompletionItem> hypExports = WorkspaceIndex.getInstance().getExportsForPath(currentFile, hyphenatedToken);
                if (hypExports != null && !hypExports.isEmpty()) {
                    return CompletionRanker.filterAndRank(copyWithReplaceLength(hypExports, rLen), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                }
                List<CompletionItem> hypMembers = WorkspaceIndex.getInstance().getDependencyMembers(currentFile, hyphenatedToken);
                if (hypMembers != null && !hypMembers.isEmpty()) {
                    return CompletionRanker.filterAndRank(copyWithReplaceLength(hypMembers, rLen), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                }
            }
        }

        if (objectIsMethod && !shadowedInScope) {
            String globalCallType = mapGlobalCallReturnType(objectToken);
            if (globalCallType != null) {
                List<CompletionItem> callMembers = JsMemberChainResolver.getTypeMembers(cachedTree, globalCallType, word);
                if (callMembers != null && !callMembers.isEmpty()) {
                    return CompletionRanker.filterAndRank(callMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                }
            }
            String chainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(objectToken);
            if ("array".equals(chainType)
                    && ("filter".equals(objectToken) || "map".equals(objectToken) || "flatMap".equals(objectToken))) {
                int exprStart = Math.max(0, dotPos - 200);
                int stmtBreak = Math.max(text.lastIndexOf(';', dotPos - 1), text.lastIndexOf('\n', dotPos - 1));
                if (stmtBreak >= exprStart) exprStart = stmtBreak + 1;
                String inferred = JsTypeInference.inferFromText(
                        text.substring(exprStart, dotPos).trim(), cachedTree, cachedScopeTree, varTypeMap);
                if ("@ITERATOR".equals(inferred)) {
                    chainType = "iterator";
                }
            }
            if (chainType != null) {
                String[] methods = JsStandardLibrary.PROTOTYPE_METHODS.get(chainType);
                if (methods != null) return JsBuiltinMemberCatalog.buildMemberList(chainType, methods, word, CompletionItem.Type.FUNCTION);
            }
        }
        return null;
    }

    @Nullable
    private static String mapGlobalCallReturnType(@Nullable String name) {
        if (name == null) return null;
        switch (name) {
            case "Boolean": return "@BOOLEAN";
            case "String": return "@STRING";
            case "Number": return "@NUMBER";
            case "Array": return "@ARRAY";
            case "Object": return "@OBJECT";
            case "Date": return "@STRING";
            case "RegExp": return "@REGEXP";
            case "Map": return "@MAP";
            case "Set": return "@SET";
            case "AbortController": return "@ABORT_CONTROLLER";
            case "Error":
            case "TypeError":
            case "RangeError":
            case "SyntaxError":
            case "ReferenceError": return "@ERROR";
            default: return null;
        }
    }

    private JsMemberChainResolver.ChainState initializeChainState(
            String baseToken,
            boolean baseIsMethod,
            String text,
            int dotPos,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap,
            @Nullable File currentFile) {
        JsMemberChainResolver.ChainState state = new JsMemberChainResolver.ChainState(cachedTree);

        if ("this".equals(baseToken)) {
            int containerNode = JsClassMemberResolver.resolveEnclosingThisContainer(cachedTree, cachedScopeTree, dotPos);
            if (containerNode > 0 && cachedTree != null && containerNode < cachedTree.nodeCount) {
                if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_OBJECT_LITERAL) {
                    state.activeNodeId = containerNode;
                    state.inferredType = "@INLINE_SHAPE_NODE:" + containerNode;
                } else if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_CLASS_DECL) {
                    state.activeNodeId = containerNode;
                    state.inferredType = cachedTree.nodeName[containerNode];
                    if (state.inferredType == null || state.inferredType.isEmpty()) state.inferredType = "this";
                }
            }
            return state;
        }

        if ("super".equals(baseToken)) {
            if (cachedTree != null && cachedScopeTree != null) {
                int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                int current = cachedScopeTree.scopeNode[scopeId];
                while (current > 0 && current < cachedTree.nodeCount) {
                    if (cachedTree.nodeType[current] == JsSyntaxTree.N_CLASS_DECL) {
                        String superName = cachedTree.nodeTypeAnn[current];
                        if (superName != null && !superName.isEmpty()) state.inferredType = superName;
                        break;
                    }
                    current = cachedTree.nodeParent[current];
                }
            }
            return state;
        }

        boolean baseShadowedInScope = varTypeMap.containsKey(baseToken)
                || analysis.isDeclaredInLinkedScripts(baseToken)
                || (cachedTree != null && cachedScopeTree != null
                && cachedScopeTree.lookupSymbol(baseToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree) != null);
        String literalOrBuiltinBase = baseShadowedInScope ? null : mapLiteralOrBuiltinBaseToken(baseToken);
        if (literalOrBuiltinBase != null) {
            if (literalOrBuiltinBase.startsWith("@INLINE_SHAPE_NODE:") && cachedTree != null) {
                try {
                    state.activeNodeId = Integer.parseInt(literalOrBuiltinBase.substring(19));
                } catch (NumberFormatException ignored) {
                }
            }
            state.inferredType = literalOrBuiltinBase;
            return state;
        }
        if (baseToken != null && baseToken.startsWith("@OBJECT_LITERAL_SRC:")) {
            String objSrc = baseToken.substring(20);
            String wrapper = "const __vcode_lit__ = " + objSrc + ";";
            JsSyntaxTree litTree = JsParser.parseTopLevel(wrapper, JsLexer.tokenize(wrapper));
            int rootObjNode = findFirstObjectLiteralNode(litTree);
            if (rootObjNode > 0) {
                state.activeTree = litTree;
                state.activeNodeId = rootObjNode;
                state.inferredType = "@INLINE_SHAPE_NODE:" + rootObjNode;
                return state;
            }
            List<String> keys = JsSemanticModelBuilder.extractObjectLiteralKeys(
                    objSrc.length() >= 2 ? objSrc.substring(1, objSrc.length() - 1) : "");
            state.inferredType = !keys.isEmpty() ? "@INLINE_SHAPE:" + String.join(",", keys) : "@OBJECT";
            return state;
        }

        if (cachedTree != null && cachedScopeTree != null) {
            int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
            int[] resolved = cachedScopeTree.lookupSymbol(baseToken, currentScope, dotPos, cachedTree);
            if (resolved == null && baseToken != null && baseToken.indexOf('<') > 0 && baseToken.endsWith(">")) {
                String rawBase = baseToken.substring(0, baseToken.indexOf('<')).trim();
                int[] genResolved = cachedScopeTree.lookupSymbol(rawBase, currentScope, dotPos, cachedTree);
                if (genResolved != null) {
                    int gDecl = genResolved[1];
                    if (cachedTree.nodeType[gDecl] == JsSyntaxTree.N_CLASS_DECL) {
                        state.activeNodeId = gDecl;
                        state.inferredType = baseToken;
                    } else if (cachedTree.nodeTypeAnn[gDecl] != null
                            && cachedTree.nodeTypeAnn[gDecl].startsWith("@IMPORT:")) {
                        state.baseImportAnn = cachedTree.nodeTypeAnn[gDecl];
                        state.inferredType = baseToken;
                    }
                }
            }
            if (resolved != null) {
                int declNodeId = resolved[1];
                state.activeNodeId = declNodeId;
                if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_CLASS_DECL) {
                    state.inferredType = baseToken;
                } else if (cachedTree.nodeType[declNodeId] == JsSyntaxTree.N_PARAM) {
                    JsChainResolver.ResolvedSymbol fetchParamSym =
                            JsonShapeTreeBuilder.resolveFetchJsonCallbackParam(baseToken, dotPos, text, currentFile);
                    if (fetchParamSym != null) {
                        state.activeTree = fetchParamSym.tree;
                        state.activeNodeId = fetchParamSym.nodeId;
                        state.inferredType = fetchParamSym.typeAnn;
                        return state;
                    }
                    state.inferredType = JsTypeResolver.inferCallbackParamType(baseToken, dotPos, text, analysis, currentFile);
                    if (state.inferredType == null && cachedTree.nodeTypeAnn[declNodeId] != null && !cachedTree.nodeTypeAnn[declNodeId].isEmpty()) {
                        state.inferredType = cachedTree.nodeTypeAnn[declNodeId];
                    }
                } else if (cachedTree.nodeTypeAnn[declNodeId] != null && !cachedTree.nodeTypeAnn[declNodeId].isEmpty()
                        && !"object".equalsIgnoreCase(cachedTree.nodeTypeAnn[declNodeId])
                        && !"@OBJECT".equals(cachedTree.nodeTypeAnn[declNodeId])) {
                    String ann = cachedTree.nodeTypeAnn[declNodeId];
                    String mapT = varTypeMap.get(baseToken);
                    if (("@SET".equals(ann) && mapT != null && mapT.startsWith("@SET_OF:"))
                            || ("@MAP".equals(ann) && mapT != null && mapT.startsWith("@MAP_OF:"))
                            || ("@ARRAY".equals(ann) && mapT != null && mapT.startsWith("@ARRAY_OF_"))) {
                        state.inferredType = mapT;
                    } else {
                        state.inferredType = ann;
                    }
                }
            }
        }

        // Fall back to linked classic <script src="..."> analyses when baseToken is not declared in the active buffer.
        if (state.inferredType == null && !analysis.getLinkedAnalyses().isEmpty()) {
            JsDocumentAnalysis linkedOwner = analysis.findLinkedAnalysisDeclaring(baseToken);
            if (linkedOwner != null) {
                JsSyntaxTree lTree = linkedOwner.getSyntaxTree();
                ScopeTree lScope = linkedOwner.getScopeTree();
                String lSrc = linkedOwner.getSourceText();
                if (lTree != null && lScope != null) {
                    int[] lRes = lScope.lookupSymbol(baseToken, 0);
                    if (lRes != null && lRes[1] > 0 && lRes[1] < lTree.nodeCount) {
                        int lDecl = lRes[1];
                        state.activeTree = lTree;
                        state.activeSource = lSrc;
                        state.activeNodeId = lDecl;
                        if (lTree.nodeType[lDecl] == JsSyntaxTree.N_CLASS_DECL) {
                            state.inferredType = baseToken;
                        } else if (lTree.shapeTable.containsKey(lDecl)) {
                            state.inferredType = "@INLINE_SHAPE_NODE:" + lDecl;
                        } else {
                            int objLit = JsChainResolver.findChildObjectLiteral(lTree, lDecl);
                            if (objLit > 0) {
                                state.activeNodeId = objLit;
                                state.inferredType = "@INLINE_SHAPE_NODE:" + objLit;
                            } else if (lTree.nodeTypeAnn[lDecl] != null && !lTree.nodeTypeAnn[lDecl].isEmpty()) {
                                state.inferredType = lTree.nodeTypeAnn[lDecl];
                            }
                        }
                    }
                }
                if (state.inferredType == null) {
                    state.inferredType = linkedOwner.getVarType(baseToken);
                }
            }
        }

        if (state.inferredType == null) {
            String vType = varTypeMap.get(baseToken);
            if (vType != null && vType.startsWith("@INLINE_TS_OBJECT:") && cachedTree != null && cachedScopeTree != null) {
                int[] sym = cachedScopeTree.lookupSymbol(baseToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree);
                if (sym != null && sym[1] > 0) {
                    int objLit = JsChainResolver.findChildObjectLiteral(cachedTree, sym[1]);
                    if (objLit > 0) {
                        String[] astShape = cachedTree.shapeTable.get(sym[1]);
                        if (astShape == null) astShape = cachedTree.shapeTable.get(objLit);
                        int tsCount = JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(vType.substring(18)).size();
                        if (astShape != null && tsCount <= astShape.length) {
                            vType = null;
                        }
                    }
                }
            }
            state.inferredType = vType;
        }
        if (state.inferredType == null || "@ANY".equals(state.inferredType)
                || "@OBJECT".equals(state.inferredType) || "@JSON_DATA".equals(state.inferredType)) {
            JsChainResolver.ResolvedSymbol fetchParamSym =
                    JsonShapeTreeBuilder.resolveFetchJsonCallbackParam(baseToken, dotPos, text, currentFile);
            if (fetchParamSym != null) {
                state.activeTree = fetchParamSym.tree;
                state.activeNodeId = fetchParamSym.nodeId;
                state.inferredType = fetchParamSym.typeAnn;
                return state;
            }
        }
        if (state.inferredType == null) state.inferredType = JsTypeResolver.inferCallbackParamType(baseToken, dotPos, text, analysis, currentFile);
        if (state.inferredType == null && analysis.isScopedHtmlId(baseToken)
                && (cachedTree == null || cachedScopeTree == null
                || cachedScopeTree.lookupSymbol(baseToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree) == null)) {
            state.inferredType = "@DOM_ELEMENT";
        }

        if ((state.inferredType == null || "@ARRAY".equals(state.inferredType)) && cachedTree != null && cachedScopeTree != null) {
            int[] resolved = cachedScopeTree.lookupSymbol(baseToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree);
            if (resolved != null && resolved[1] > 0 && resolved[1] < cachedTree.nodeCount
                    && cachedTree.nodeType[resolved[1]] == JsSyntaxTree.N_VAR_DECL) {
                int declAfterName = Math.min(text.length(), cachedTree.nodeStart[resolved[1]] + baseToken.length());
                ConcurrentHashMap<String, String> scratchVarTypeMap = new ConcurrentHashMap<>(varTypeMap);
                JsTypeResolver.inferVariableType(text, declAfterName, baseToken, text.length(), cachedTree, cachedScopeTree, scratchVarTypeMap, currentFile);
                String mapType = scratchVarTypeMap.get(baseToken);
                if (mapType != null) state.inferredType = mapType;
            }
        }

        if (state.inferredType != null && (state.inferredType.startsWith("@ELEMENT_OF:")
                || state.inferredType.startsWith("@AWAIT_ELEMENT_OF:")
                || state.inferredType.startsWith("@TUPLE_ELEM:")
                || state.inferredType.startsWith("@PROP_OF:"))) {
            state.inferredType = JsTypeResolver.resolveElementType(text, state.inferredType, dotPos, cachedTree, cachedScopeTree, varTypeMap);
        }

        if (state.inferredType == null) {
            boolean baseShadowed = varTypeMap.containsKey(baseToken)
                    || (cachedTree != null && cachedScopeTree != null
                    && cachedScopeTree.lookupSymbol(baseToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree) != null);
            if (!baseShadowed && baseIsMethod && JsStandardLibrary.PROMISE_FUNCTIONS.contains(baseToken)) {
                state.inferredType = "@PROMISE";
            } else if (!baseShadowed && baseIsMethod && "getComputedStyle".equals(baseToken)) {
                state.inferredType = "@CSS_STYLE_DECL";
            } else if (!baseShadowed && baseIsMethod && mapGlobalCallReturnType(baseToken) != null) {
                state.inferredType = mapGlobalCallReturnType(baseToken);
            } else if (!baseShadowed && baseIsMethod && JsStandardLibrary.CHAIN_RETURN_TYPES.containsKey(baseToken)) {
                String baseChainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(baseToken);
                if (baseChainType != null) state.inferredType = "@" + baseChainType.toUpperCase();
            } else if (!baseIsMethod) {
                WorkspaceIndex symIdx = WorkspaceIndex.getInstance();
                if (symIdx.getDependencyMembers().containsKey(baseToken) || symIdx.getDependencyExports().containsKey(baseToken)) {
                    state.inferredType = "module:" + baseToken;
                }
            }
        }

        String importAnn = (state.inferredType != null && (state.inferredType.startsWith("@IMPORT:")
                || state.inferredType.startsWith("@REQUIRE:") || state.inferredType.startsWith("@REQUIRE_PROP:")))
                ? state.inferredType : null;
        if (importAnn != null) state.baseImportAnn = importAnn;

        boolean isGenericObj = state.inferredType == null || "@OBJECT".equals(state.inferredType)
                || "object".equalsIgnoreCase(state.inferredType) || "@ANY".equals(state.inferredType)
                || "any".equalsIgnoreCase(state.inferredType);
        if (importAnn == null && cachedTree != null && cachedScopeTree != null && isGenericObj) {
            int[] resolved = cachedScopeTree.lookupSymbol(baseToken, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree);
            if (resolved != null) {
                int declNodeId = resolved[1];
                String typeAnn = cachedTree.nodeTypeAnn[declNodeId];
                if (typeAnn != null && (typeAnn.startsWith("@IMPORT:") || typeAnn.startsWith("@REQUIRE:") || typeAnn.startsWith("@REQUIRE_PROP:"))) {
                    importAnn = typeAnn;
                    state.baseImportAnn = typeAnn;
                } else {
                    state.activeNodeId = declNodeId;
                    boolean hasExplicitTsAnn = typeAnn != null && !typeAnn.isEmpty()
                            && !"object".equalsIgnoreCase(typeAnn)
                            && !"@OBJECT".equals(typeAnn)
                            && !typeAnn.startsWith("@ELEMENT_OF:")
                            && !typeAnn.startsWith("@AWAIT_ELEMENT_OF:")
                            && !typeAnn.startsWith("@TUPLE_ELEM:")
                            && !typeAnn.startsWith("@PROP_OF:")
                            && !typeAnn.startsWith("@DESTRUCTURE_");
                    String mapShape = varTypeMap != null ? varTypeMap.get(baseToken) : null;
                    if (hasExplicitTsAnn) {
                        state.inferredType = typeAnn;
                    } else if (mapShape != null && mapShape.startsWith("@INLINE_TS_OBJECT:")) {
                        state.inferredType = mapShape;
                    } else if (cachedTree.shapeTable.containsKey(declNodeId)) {
                        state.inferredType = "@INLINE_SHAPE_NODE:" + declNodeId;
                    } else {
                        int objLit = JsChainResolver.findChildObjectLiteral(cachedTree, declNodeId);
                        if (objLit > 0) {
                            state.activeNodeId = objLit;
                            state.inferredType = "@INLINE_SHAPE_NODE:" + objLit;
                        } else if (cachedTree.nodeTypeAnn[declNodeId] != null) {
                            state.inferredType = cachedTree.nodeTypeAnn[declNodeId];
                        }
                    }
                    if (state.inferredType != null && (state.inferredType.startsWith("@ELEMENT_OF:")
                            || state.inferredType.startsWith("@AWAIT_ELEMENT_OF:")
                            || state.inferredType.startsWith("@TUPLE_ELEM:")
                            || state.inferredType.startsWith("@PROP_OF:"))) {
                        state.inferredType = JsTypeResolver.resolveElementType(text, state.inferredType, dotPos, cachedTree, cachedScopeTree, varTypeMap);
                    }
                    if (state.inferredType == null || state.inferredType.startsWith("@DESTRUCTURE_PROP:")) {
                        int parentId = cachedTree.nodeParent[declNodeId];
                        if (parentId != 0 && "{destructure}".equals(cachedTree.nodeName[parentId])) {
                            state.inferredType = JsTypeResolver.resolveDestructuredType(cachedTree, cachedScopeTree, declNodeId, dotPos, 0, currentFile);
                            if (state.inferredType != null && state.inferredType.startsWith("@INLINE_SHAPE_NODE:")) {
                                try {
                                    state.activeNodeId = Integer.parseInt(state.inferredType.substring(19));
                                } catch (NumberFormatException ignored) {
                                }
                            }
                        }
                    }
                    if (state.inferredType == null && cachedTree.shapeTable.get(declNodeId) != null) {
                        state.inferredType = "@INLINE_SHAPE_NODE:" + declNodeId;
                    }
                    if ("@PROMISE".equals(state.inferredType)) {
                        int t = cachedTree.nodeType[declNodeId];
                        if (t == JsSyntaxTree.N_FUNC_DECL || t == JsSyntaxTree.N_ARROW_FUNC || t == JsSyntaxTree.N_METHOD) {
                            String[] shape = JsChainResolver.findReturnShapeDFS(cachedTree, declNodeId);
                            if (shape != null) state.inferredType = "@PROMISE_INLINE_SHAPE:" + String.join(",", shape);
                        }
                    }
                }
            }
        }

        if (importAnn != null) {
            JsChainResolver.ResolvedSymbol res = JsChainResolver.resolveImport(importAnn, currentFile);
            if (res != null) {
                state.activeTree = res.tree;
                state.activeSource = res.source;
                state.activeNodeId = res.nodeId;
                state.isNamespace = res.isNamespace;
                state.inferredType = res.typeAnn;
                if (!state.isNamespace && state.activeTree != null && state.activeNodeId > 0) {
                    if (state.activeTree.nodeType[state.activeNodeId] == JsSyntaxTree.N_CLASS_DECL
                            || state.activeTree.nodeType[state.activeNodeId] == JsSyntaxTree.N_INTERFACE) {
                        String declName = state.activeTree.nodeName[state.activeNodeId];
                        if (declName != null && !declName.isEmpty()) state.inferredType = declName;
                    } else if (state.activeTree.shapeTable.containsKey(state.activeNodeId)) {
                        state.inferredType = "@INLINE_SHAPE_NODE:" + state.activeNodeId;
                    } else {
                        int objLit = JsChainResolver.findChildObjectLiteral(state.activeTree, state.activeNodeId);
                        if (objLit > 0) {
                            state.activeNodeId = objLit;
                            state.inferredType = "@INLINE_SHAPE_NODE:" + state.activeNodeId;
                        } else if (state.inferredType == null) {
                            state.inferredType = state.activeTree.nodeTypeAnn[state.activeNodeId];
                            if (state.inferredType == null && !baseIsMethod
                                    && state.activeTree.nodeType[state.activeNodeId] == JsSyntaxTree.N_VAR_DECL) {
                                String targetSrc = JsTypeGuardAndAstResolver.findSourceTextForTree(state.activeTree, currentFile);
                                String symName = state.activeTree.nodeName[state.activeNodeId];
                                if (targetSrc != null && symName != null && !symName.isEmpty()) {
                                    int declPos = state.activeTree.nodeStart[state.activeNodeId] + symName.length();
                                    ConcurrentHashMap<String, String> importedVarTypes = new ConcurrentHashMap<>();
                                    JsTypeResolver.inferVariableType(
                                            targetSrc, declPos, symName, targetSrc.length(),
                                            state.activeTree, ScopeTree.build(state.activeTree), importedVarTypes, currentFile);
                                    state.inferredType = importedVarTypes.get(symName);
                                }
                            }
                        }
                    }
                }
            } else {
                String depPkg = extractModulePackageFromAnn(importAnn);
                if (depPkg != null) state.inferredType = "module:" + depPkg;
            }
        }

        // Resolve variable RHS initializers for JSON.parse / readFileSync / fetch / dotted chain aliases
        if (!baseIsMethod && (state.inferredType == null || "@OBJECT".equals(state.inferredType)
                || "object".equalsIgnoreCase(state.inferredType)
                || "@ANY".equals(state.inferredType) || "any".equalsIgnoreCase(state.inferredType))) {
            String rhsExpr = JsonShapeTreeBuilder.findLocalVarInitializer(text, dotPos, baseToken);
            if (rhsExpr != null && !rhsExpr.isEmpty()) {
                JsChainResolver.ResolvedSymbol jsonSym = JsonShapeTreeBuilder.resolveJsonVariableRhs(
                        rhsExpr, text, dotPos, analysis, currentFile);
                if (jsonSym != null) {
                    state.activeTree = jsonSym.tree;
                    state.activeNodeId = jsonSym.nodeId;
                    state.inferredType = jsonSym.typeAnn;
                } else if (looksLikeDottedPropertyChain(rhsExpr)) {
                    resolveDottedAliasChain(rhsExpr, text, dotPos, analysis, cachedTree, cachedScopeTree,
                            varTypeMap, currentFile, state);
                }
            }
        }

        if (baseIsMethod && state.activeTree != null && state.activeNodeId > 0) {
            String activeText = state.activeTree == cachedTree ? text : state.activeSource;
            String retType = JsTypeResolver.findReturnTypeForDeclNode(
                    state.activeTree, activeText, state.activeNodeId, currentFile);
            if (retType != null && !retType.isEmpty()) {
                state.inferredType = retType;
                if (retType.startsWith("@INLINE_SHAPE_NODE:")) {
                    try {
                        state.activeNodeId = Integer.parseInt(retType.substring(19));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        state.inferredType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(state.inferredType);

        if (cachedTree != null && !baseIsMethod) {
            String narrowed = JsTypeGuardAndAstResolver.findNarrowedTypeForSymbol(cachedTree, text, baseToken, dotPos);
            if ("@TRUTHY_NARROW".equals(narrowed)) {
                state.inferredType = stripNullishFromType(state.inferredType);
            } else if (narrowed != null && narrowed.startsWith("@IN_PROP:")) {
                state.inferredType = narrowUnionByProperty(cachedTree, state.inferredType, narrowed.substring(9), currentFile);
            } else if (narrowed != null) {
                state.inferredType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(narrowed);
            }
        }

        if (state.inferredType != null && !state.inferredType.startsWith("@") && !state.inferredType.startsWith("module:")
                && state.activeTree == cachedTree && cachedTree != null && cachedScopeTree != null) {
            int[] typeSym = cachedScopeTree.lookupSymbol(state.inferredType, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree);
            if (typeSym != null && typeSym[1] > 0 && typeSym[1] < cachedTree.nodeCount) {
                String symAnn = cachedTree.nodeTypeAnn[typeSym[1]];
                if (symAnn != null && (symAnn.startsWith("@IMPORT:") || symAnn.startsWith("@REQUIRE:") || symAnn.startsWith("@REQUIRE_PROP:"))) {
                    JsChainResolver.ResolvedSymbol impType = JsChainResolver.resolveImport(symAnn, currentFile);
                    if (impType != null && impType.tree != null) {
                        state.activeTree = impType.tree;
                        state.activeNodeId = impType.nodeId;
                    }
                }
            }
        }
        return state;
    }

    @Nullable
    private static String stripNullishFromType(@Nullable String typeStr) {
        if (typeStr == null) return null;
        if (typeStr.startsWith("@UNION_TYPES:")) {
            List<String> branches = JsTypeGuardAndAstResolver.splitUnionTypes(typeStr.substring(13));
            List<String> kept = new ArrayList<>();
            for (String b : branches) {
                if (!"@NULL".equals(b) && !"@UNDEFINED".equals(b) && !"null".equals(b) && !"undefined".equals(b)) {
                    kept.add(b);
                }
            }
            if (kept.size() == 1) return kept.get(0);
            if (!kept.isEmpty()) return "@UNION_TYPES:" + String.join(",", kept);
            return typeStr;
        }
        if ("@NULL".equals(typeStr) || "@UNDEFINED".equals(typeStr)) return "@ANY";
        return JsTypeGuardAndAstResolver.normalizeTypeScriptType(typeStr);
    }

    @Nullable
    private static String narrowUnionByProperty(
            @NonNull JsSyntaxTree tree,
            @Nullable String typeStr,
            @NonNull String reqProp,
            @Nullable File currentFile) {
        if (typeStr == null || !typeStr.startsWith("@UNION_TYPES:")) return typeStr;
        List<String> branches = JsTypeGuardAndAstResolver.splitUnionTypes(typeStr.substring(13));
        List<String> matching = new ArrayList<>();
        for (String b : branches) {
            if (JsTypeGuardAndAstResolver.extractTypePropertyMap(tree, b, currentFile).containsKey(reqProp)
                    || JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(tree, b, reqProp, currentFile) != null) {
                matching.add(b);
            }
        }
        if (matching.size() == 1) return matching.get(0);
        if (!matching.isEmpty()) return "@UNION_TYPES:" + String.join(",", matching);
        return typeStr;
    }

    @Nullable
    private static String mapLiteralOrBuiltinBaseToken(String baseToken) {
        switch (baseToken) {
            case "@STRING_LITERAL":
            case "@STRING": return "@STRING";
            case "@ARRAY_LITERAL":
            case "@ARRAY": return "@ARRAY";
            case "@NUMBER_LITERAL":
            case "@NUMBER": return "@NUMBER";
            case "@BOOLEAN_LITERAL":
            case "true":
            case "false":
            case "@BOOLEAN": return "@BOOLEAN";
            case "@REGEXP": return "@REGEXP";
            case "@DATE": return "@DATE";
            case "@MAP": return "@MAP";
            case "@SET": return "@SET";
            case "@ABORT_CONTROLLER": return "@ABORT_CONTROLLER";
            case "@ABORT_SIGNAL": return "@ABORT_SIGNAL";
            case "@ITERATOR": return "@ITERATOR";
            case "@URL": return "@URL";
            case "@FORMDATA": return "@FORMDATA";
            case "@DOCUMENT":
            case "document": return "@DOCUMENT";
            case "@DOM_TOKEN_LIST": return "@DOM_TOKEN_LIST";
            case "@CSS_STYLE_DECL": return "@CSS_STYLE_DECL";
            case "@RESPONSE": return "@RESPONSE";
            case "@NODE_LIST": return "@NODE_LIST";
            case "window": return "@WINDOW";
            case "fetch": return "@PROMISE<@RESPONSE>";
            default: break;
        }
        if ("@DOM_ELEMENT".equals(baseToken) || baseToken.startsWith("@DOM_ELEMENT:")) return "@DOM_ELEMENT";
        if ("@DOM_EVENT".equals(baseToken) || baseToken.startsWith("@DOM_EVENT:")) return baseToken;
        if (baseToken.startsWith("@OBJECT_LITERAL:")) return "@INLINE_SHAPE:" + baseToken.substring(16);
        if (baseToken.startsWith("@UNION_TYPES:") || baseToken.startsWith("@INLINE_SHAPE:")
                || baseToken.startsWith("@INLINE_SHAPE_NODE:") || baseToken.startsWith("@INLINE_TS_OBJECT:")
                || "@ERROR".equals(baseToken) || "@OBJECT".equals(baseToken)
                || "@PROMISE".equals(baseToken) || baseToken.startsWith("@PROMISE<")
                || "@NULL".equals(baseToken) || "@UNDEFINED".equals(baseToken)) {
            return baseToken;
        }
        return null;
    }

    private static int findFirstObjectLiteralNode(@Nullable JsSyntaxTree tree) {
        if (tree == null) return 0;
        for (int n = 1; n < tree.nodeCount; n++) {
            if (tree.nodeType[n] == JsSyntaxTree.N_OBJECT_LITERAL) {
                return n;
            }
        }
        return 0;
    }

    @Nullable
    private static String extractModulePackageFromAnn(String importAnn) {
        if (importAnn.startsWith("@IMPORT:")) {
            int colon = importAnn.indexOf(':', 8);
            return colon != -1 ? importAnn.substring(8, colon) : null;
        }
        if (importAnn.startsWith("@REQUIRE:")) return importAnn.substring(9);
        if (importAnn.startsWith("@REQUIRE_PROP:")) {
            int colon = importAnn.indexOf(':', 14);
            return colon != -1 ? importAnn.substring(14, colon) : null;
        }
        return null;
    }

    @Nullable
    private static String[] resolveShapeNodeFromVarTypeMap(@NonNull JsSyntaxTree tree, @Nullable String vType) {
        if (vType == null || !vType.startsWith("@INLINE_SHAPE_NODE:")) return null;
        try {
            return tree.shapeTable.get(Integer.parseInt(vType.substring(19)));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static List<CompletionItem> buildShapeItems(String[] keys) {
        List<CompletionItem> shapeMembers = new ArrayList<>(keys.length);
        for (String key : keys) {
            CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                    new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0), "js.property");
            ci.setProximityBoost(140);
            shapeMembers.add(ci);
        }
        return shapeMembers;
    }

    private static List<CompletionItem> buildShapeItems(List<String> keys) {
        List<CompletionItem> shapeMembers = new ArrayList<>(keys.size());
        for (String key : keys) {
            CompletionItem ci = new CompletionItem(key, key, "Property", CompletionItem.Type.VALUE, 0);
            ci.setProximityBoost(140);
            shapeMembers.add(ci);
        }
        return shapeMembers;
    }

    private static List<CompletionItem> copyWithReplaceLength(List<CompletionItem> source, int replaceLength) {
        List<CompletionItem> res = new ArrayList<>(source.size());
        for (CompletionItem ci : source) {
            CompletionItem copy = new CompletionItem(ci);
            copy.setReplaceLength(replaceLength);
            res.add(copy);
        }
        return res;
    }

    private static boolean looksLikeDottedPropertyChain(@Nullable String expr) {
        if (expr == null) return false;
        String s = expr.trim();
        int dot = s.indexOf('.');
        if (dot <= 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isJavaIdentifierPart(c) || c == '.')) {
                return false;
            }
        }
        return !s.endsWith(".");
    }

    private void resolveDottedAliasChain(
            String rhsExpr,
            String text,
            int dotPos,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable JsSyntaxTree cachedTree,
            @Nullable ScopeTree cachedScopeTree,
            @NonNull Map<String, String> varTypeMap,
            @Nullable File currentFile,
            @NonNull JsMemberChainResolver.ChainState targetState) {
        String s = rhsExpr.trim();
        List<String> aliasChain = JsChainResolver.extractChainBeforeDot(s + ".", s.length(), analysis);
        if (aliasChain.isEmpty()) return;
        String rawAliasBase = aliasChain.get(0);
        boolean aliasBaseIsMethod = rawAliasBase.endsWith("()");
        String aliasBase = aliasBaseIsMethod ? rawAliasBase.substring(0, rawAliasBase.length() - 2) : rawAliasBase;
        JsMemberChainResolver.ChainState aliasState = new JsMemberChainResolver.ChainState(cachedTree);
        if (cachedTree != null && cachedScopeTree != null) {
            int[] resolved = cachedScopeTree.lookupSymbol(aliasBase, cachedScopeTree.findScopeAt(dotPos, cachedTree), dotPos, cachedTree);
            if (resolved != null && resolved[1] > 0 && resolved[1] < cachedTree.nodeCount) {
                int declId = resolved[1];
                aliasState.activeNodeId = declId;
                if (cachedTree.shapeTable.containsKey(declId)) {
                    aliasState.inferredType = "@INLINE_SHAPE_NODE:" + declId;
                } else {
                    int objLit = JsChainResolver.findChildObjectLiteral(cachedTree, declId);
                    if (objLit > 0) {
                        aliasState.activeNodeId = objLit;
                        aliasState.inferredType = "@INLINE_SHAPE_NODE:" + objLit;
                    } else {
                        aliasState.inferredType = cachedTree.nodeTypeAnn[declId];
                    }
                }
            }
        }
        if (aliasState.inferredType == null) aliasState.inferredType = varTypeMap.get(aliasBase);
        if (aliasState.inferredType == null) return;

        // advanceChainSteps walks k=1..aliasChain.size()-1, including the final segment `lang`
        JsMemberChainResolver.advanceChainSteps(aliasState, aliasChain, aliasBase, text, dotPos, analysis, currentFile);
        targetState.activeTree = aliasState.activeTree;
        targetState.activeNodeId = aliasState.activeNodeId;
        targetState.inferredType = aliasState.inferredType;
        targetState.exactMissingProperty = aliasState.exactMissingProperty;
    }

    @Nullable
    private static String extractHyphenatedTokenBeforeDot(@Nullable String text, int dotPos) {
        if (text == null || dotPos <= 0 || dotPos > text.length()) return null;
        int end = dotPos - 1;
        while (end >= 0 && Character.isWhitespace(text.charAt(end))) end--;
        if (end >= 0 && text.charAt(end) == '?') {
            end--;
            while (end >= 0 && Character.isWhitespace(text.charAt(end))) end--;
        }
        int start = end;
        boolean hasHyphen = false;
        while (start >= 0) {
            char c = text.charAt(start);
            if (c == '-') {
                hasHyphen = true;
                start--;
            } else if (JsChainResolver.isWordChar(c)) {
                start--;
            } else {
                break;
            }
        }
        if (!hasHyphen || start == end) return null;
        String token = text.substring(start + 1, end + 1);
        return (token.startsWith("-") || token.endsWith("-")) ? null : token;
    }

    private static boolean isNewConstructorReceiverBeforeDot(String text, int dotPos, String className) {
        if (text == null || dotPos <= 0 || className == null || className.isEmpty()) return false;
        int start = Math.max(0, dotPos - 256);
        String prefix = text.substring(start, dotPos).trim();
        if (prefix.endsWith(")")) {
            int depth = 0;
            int open = -1;
            for (int i = prefix.length() - 1; i >= 0; i--) {
                char c = prefix.charAt(i);
                if (c == ')') depth++;
                else if (c == '(') {
                    depth--;
                    if (depth == 0) {
                        open = i;
                        break;
                    }
                }
            }
            if (open > 0) {
                String beforeParen = prefix.substring(0, open).trim();
                if (beforeParen.endsWith(">")) {
                    int aDepth = 0;
                    for (int i = beforeParen.length() - 1; i >= 0; i--) {
                        char c = beforeParen.charAt(i);
                        if (c == '>') aDepth++;
                        else if (c == '<') {
                            aDepth--;
                            if (aDepth == 0) {
                                beforeParen = beforeParen.substring(0, i).trim();
                                break;
                            }
                        }
                    }
                }
                if (beforeParen.endsWith(className)) {
                    String beforeCls = beforeParen.substring(0, beforeParen.length() - className.length()).trim();
                    return beforeCls.endsWith("new")
                            && (beforeCls.length() == 3 || !Character.isJavaIdentifierPart(beforeCls.charAt(beforeCls.length() - 4)));
                }
            }
        }
        return false;
    }
}
