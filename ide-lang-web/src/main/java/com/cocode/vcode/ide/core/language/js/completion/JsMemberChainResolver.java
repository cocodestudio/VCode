package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.api.CompletionRanker;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Advances inferred types step-by-step across chained member accesses, translates resolved
 * types into completion items, and provides cross-file/dynamic usage member fallbacks.
 */
public final class JsMemberChainResolver {

    /**
     * Mutable traversal cursor tracking active tree/node/namespace state across a dot chain.
     */
    public static final class ChainState {
        public JsSyntaxTree activeTree;
        public String activeSource;
        public int activeNodeId;
        public boolean isNamespace;
        public String inferredType;
        public String baseImportAnn;
        public boolean exactMissingProperty;

        public ChainState(JsSyntaxTree activeTree) {
            this.activeTree = activeTree;
        }
    }

    private JsMemberChainResolver() {
    }

    public static void advanceChainSteps(
            @NonNull ChainState state,
            @NonNull List<String> chain,
            String baseToken,
            String text,
            int dotPos,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        Map<String, String> varTypeMap = analysis.getVarTypeMap();

        for (int k = 1; k < chain.size(); k++) {
            String member = chain.get(k);
            if (state.inferredType != null && state.inferredType.startsWith("@UNION_TYPES:")) {
                state.inferredType = JsTypeResolver.resolveUnionStepType(state.inferredType, member, state.activeTree, currentFile);
                continue;
            }
            if ("!AWAIT".equals(member)) {
                state.inferredType = JsTypeResolver.unwrapPromiseInternalType(state.inferredType);
                continue;
            }
            if (member.startsWith("!THEN:")) {
                String args = member.substring(6);
                if (state.inferredType != null && state.inferredType.startsWith("@PROMISE_INLINE_SHAPE:")) {
                    if (JsBuiltinMemberCatalog.isArrowIdentity(args)) {
                        // Preserves inline shape through identity pass-through.
                    } else if (args.contains("=>")) {
                        String afterArrow = args.substring(args.indexOf("=>") + 2).trim();
                        if (afterArrow.startsWith("(") && afterArrow.endsWith(")")) {
                            afterArrow = afterArrow.substring(1, afterArrow.length() - 1).trim();
                        }
                        if (afterArrow.startsWith("{")) {
                            List<String> keys = JsBuiltinMemberCatalog.extractObjectKeys(afterArrow, true);
                            state.inferredType = "@PROMISE_INLINE_SHAPE:" + String.join(",", keys);
                        } else {
                            state.inferredType = "@PROMISE";
                        }
                    } else {
                        state.inferredType = "@PROMISE";
                    }
                } else if (state.inferredType == null || !state.inferredType.startsWith("@PROMISE_OF_TS:")
                        || !JsBuiltinMemberCatalog.isArrowIdentity(args)) {
                    state.inferredType = "@PROMISE";
                }
                continue;
            }

            boolean isMethod = member.endsWith("()");
            String memberName = isMethod ? member.substring(0, member.length() - 2) : member;

            if ("import".equals(baseToken) && "meta".equals(memberName) && state.inferredType == null) {
                state.inferredType = "@IMPORT_META";
                continue;
            }
            if (k == 1 && isMethod && state.inferredType == null) {
                if ("Iterator".equals(baseToken) && "from".equals(memberName)) {
                    state.inferredType = "@ITERATOR";
                    continue;
                }
                if ("AbortSignal".equals(baseToken)
                        && ("timeout".equals(memberName) || "any".equals(memberName) || "abort".equals(memberName))) {
                    state.inferredType = "@ABORT_SIGNAL";
                    continue;
                }
                if ("Promise".equals(baseToken) && "try".equals(memberName)) {
                    state.inferredType = "@PROMISE";
                    continue;
                }
                if ("Array".equals(baseToken) && "fromAsync".equals(memberName)) {
                    state.inferredType = "@PROMISE";
                    continue;
                }
            }
            if ("@ABORT_CONTROLLER".equals(state.inferredType) && "signal".equals(memberName)) {
                state.inferredType = "@ABORT_SIGNAL";
                continue;
            }
            if ("@IMPORT_META".equals(state.inferredType)) {
                if ("url".equals(memberName) || "dirname".equals(memberName) || "filename".equals(memberName) || "resolve".equals(memberName)) {
                    state.inferredType = "@STRING";
                } else {
                    state.inferredType = "@OBJECT";
                }
                continue;
            }

            String builtinDomOrStdStep = resolveBuiltinDomStep(state.inferredType, baseToken, memberName);
            if (builtinDomOrStdStep != null) {
                state.inferredType = builtinDomOrStdStep;
                continue;
            }

            if (memberName.startsWith("[")) {
                state.inferredType = stepIndexAccess(state, memberName, currentFile);
                continue;
            }

            if (state.isNamespace && state.activeTree != null) {
                stepIntoNamespaceMember(state, memberName, isMethod);
                continue;
            }

            if (state.inferredType != null && state.inferredType.startsWith("@INLINE_SHAPE_NODE:") && state.activeTree != null) {
                stepIntoInlineShapeNode(state, memberName, isMethod, text, dotPos, analysis, currentFile);
                if (k == 1 && state.exactMissingProperty && varTypeMap != null && baseToken != null) {
                    String dynPropType = varTypeMap.get("@DYN_PROP:" + baseToken + "." + memberName);
                    if (dynPropType != null && !dynPropType.isEmpty()) {
                        state.inferredType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(dynPropType);
                        state.exactMissingProperty = false;
                    }
                }
                continue;
            }

            if (state.inferredType != null && state.inferredType.startsWith("@INLINE_TS_OBJECT:")) {
                Map<String, String> propMap = JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(state.inferredType.substring(18));
                String memberType = propMap.get(memberName);
                state.inferredType = memberType != null ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(memberType) : "@ANY";
                continue;
            }
            if (state.inferredType != null && state.inferredType.startsWith("@INTERSECTION_TYPES:")) {
                String resolved = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(state.activeTree, state.inferredType, memberName, currentFile);
                state.inferredType = resolved != null ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(resolved) : "@ANY";
                continue;
            }
            if (state.inferredType != null && state.inferredType.startsWith("@RECORD_OF:")) {
                state.inferredType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(state.inferredType.substring(11));
                continue;
            }

            if (state.inferredType != null && (state.inferredType.startsWith("@ARRAY_OF_TS:") || state.inferredType.startsWith("@TUPLE_OF_TS:"))) {
                String elemType = state.inferredType.substring(13);
                if ("find".equals(memberName) || "pop".equals(memberName) || "shift".equals(memberName) || "at".equals(memberName)) {
                    state.inferredType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(elemType);
                } else if (!"filter".equals(memberName) && !"slice".equals(memberName)
                        && !"concat".equals(memberName) && !"toReversed".equals(memberName) && !"toSorted".equals(memberName)) {
                    String nextType = JsBuiltinMemberCatalog.getBuiltinType("@ARRAY", memberName);
                    state.inferredType = nextType != null ? nextType : "@ANY";
                }
                continue;
            }

            if (isVoidLikeType(state.inferredType)) {
                state.exactMissingProperty = true;
                return;
            }

            if (isUserAstType(state.inferredType) && state.activeTree != null) {
                String activeText = state.activeTree == cachedTree ? text : state.activeSource;
                String memberType = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(state.activeTree, state.inferredType, memberName, currentFile, activeText);
                if (memberType == null && !analysis.getLinkedAnalyses().isEmpty()) {
                    for (int li = analysis.getLinkedAnalyses().size() - 1; li >= 0; li--) {
                        JsDocumentAnalysis la = analysis.getLinkedAnalyses().get(li);
                        if (la.getSyntaxTree() == null || la.getSyntaxTree() == state.activeTree) continue;
                        memberType = JsTypeGuardAndAstResolver.resolveMemberTypeFromAst(
                                la.getSyntaxTree(), state.inferredType, memberName, currentFile, la.getSourceText());
                        if (memberType != null) {
                            state.activeTree = la.getSyntaxTree();
                            state.activeSource = la.getSourceText();
                            break;
                        }
                    }
                }
                if (memberType != null) {
                    String norm = JsTypeGuardAndAstResolver.normalizeTypeScriptType(memberType);
                    state.inferredType = norm;
                    if (isVoidLikeType(norm)) {
                        state.exactMissingProperty = true;
                        return;
                    }
                    continue;
                }
                state.inferredType = "@VOID";
                state.exactMissingProperty = true;
                return;
            }

            stepViaBuiltinOrChainTable(state, memberName, isMethod);

            if (k == 1 && (state.exactMissingProperty || "@ANY".equals(state.inferredType) || state.inferredType == null)
                    && varTypeMap != null && baseToken != null) {
                String dynPropType = varTypeMap.get("@DYN_PROP:" + baseToken + "." + memberName);
                if (dynPropType != null && !dynPropType.isEmpty()) {
                    state.inferredType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(dynPropType);
                    state.exactMissingProperty = false;
                    continue;
                }
            }

            if ("@ANY".equals(state.inferredType) && !isMethod && cachedScopeTree != null && cachedTree != null) {
                if (JsClassMemberResolver.isPrecededByNewlineAfterDot(text, dotPos, memberName)) {
                    int currentScope = cachedScopeTree.findScopeAt(dotPos, cachedTree);
                    int[] sym = cachedScopeTree.lookupSymbol(memberName, currentScope, dotPos, cachedTree);
                    if (sym != null && sym[1] > 0 && sym[1] < cachedTree.nodeCount) {
                        String symType = cachedTree.nodeTypeAnn[sym[1]];
                        if (symType != null && !symType.isEmpty()) {
                            state.inferredType = symType;
                            state.activeNodeId = sym[1];
                            if (symType.startsWith("@CB_PARAM:")) {
                                String cbResolved = JsTypeResolver.inferCallbackParamType(memberName, dotPos, text, analysis, currentFile);
                                if (cbResolved != null) state.inferredType = cbResolved;
                            }
                            if (state.inferredType != null && (state.inferredType.startsWith("@ELEMENT_OF:") || state.inferredType.startsWith("@AWAIT_ELEMENT_OF:"))) {
                                state.inferredType = JsTypeResolver.resolveElementType(text, state.inferredType, dotPos, cachedTree, cachedScopeTree, varTypeMap);
                            }
                        }
                    }
                }
            }
        }
    }

    @Nullable
    private static String resolveBuiltinDomStep(@Nullable String inferredType, String baseToken, String memberName) {
        if ("@DOCUMENT".equals(inferredType) || "document".equals(inferredType)
                || (inferredType == null && "document".equals(baseToken))) {
            if ("getElementById".equals(memberName) || "querySelector".equals(memberName) || "createElement".equals(memberName)
                    || "closest".equals(memberName) || "parentElement".equals(memberName) || "body".equals(memberName)
                    || "documentElement".equals(memberName) || "head".equals(memberName) || "activeElement".equals(memberName)) {
                return "@DOM_ELEMENT";
            }
            if ("querySelectorAll".equals(memberName) || "getElementsByClassName".equals(memberName) || "getElementsByTagName".equals(memberName)) {
                return "@NODE_LIST";
            }
        }
        if ("@WINDOW".equals(inferredType) || (inferredType == null && "window".equals(baseToken))) {
            if ("getComputedStyle".equals(memberName)) return "@CSS_STYLE_DECL";
            if ("document".equals(memberName)) return "@DOCUMENT";
        }
        if (inferredType == null) {
            if ("Array".equals(baseToken)) {
                if ("isArray".equals(memberName)) return "@BOOLEAN";
                if ("from".equals(memberName) || "of".equals(memberName)) return "@ARRAY";
            } else if ("Object".equals(baseToken)) {
                if ("hasOwn".equals(memberName) || "is".equals(memberName)
                        || "isFrozen".equals(memberName) || "isSealed".equals(memberName)
                        || "isExtensible".equals(memberName)) return "@BOOLEAN";
                if ("keys".equals(memberName) || "values".equals(memberName) || "entries".equals(memberName)) return "@ARRAY";
                if ("assign".equals(memberName) || "create".equals(memberName)) return "@OBJECT";
            } else if ("Number".equals(baseToken)) {
                if ("isNaN".equals(memberName) || "isFinite".equals(memberName)
                        || "isInteger".equals(memberName) || "isSafeInteger".equals(memberName)) return "@BOOLEAN";
                if ("parseInt".equals(memberName) || "parseFloat".equals(memberName)) return "@NUMBER";
            } else if ("JSON".equals(baseToken)) {
                if ("isRawJSON".equals(memberName)) return "@BOOLEAN";
                if ("stringify".equals(memberName)) return "@STRING";
                if ("parse".equals(memberName) || "rawJSON".equals(memberName)) return "@OBJECT";
            } else if ("Math".equals(baseToken)) {
                return "@NUMBER";
            } else if ("Date".equals(baseToken)) {
                if ("now".equals(memberName) || "parse".equals(memberName) || "UTC".equals(memberName)) return "@NUMBER";
            }
        }
        if ("@DOM_ELEMENT".equals(inferredType) || (inferredType != null && inferredType.startsWith("@DOM_ELEMENT:"))) {
            if ("classList".equals(memberName)) return "@DOM_TOKEN_LIST";
            if ("style".equals(memberName)) return "@CSS_STYLE_DECL";
            if ("dataset".equals(memberName)) return "@DOM_DATASET";
            if ("closest".equals(memberName) || "parentElement".equals(memberName) || "firstElementChild".equals(memberName)
                    || "lastElementChild".equals(memberName) || "nextElementSibling".equals(memberName)
                    || "previousElementSibling".equals(memberName) || "querySelector".equals(memberName)
                    || "cloneNode".equals(memberName) || "form".equals(memberName)) {
                return "@DOM_ELEMENT";
            }
            if ("files".equals(memberName)) return "@ARRAY";
            if ("querySelectorAll".equals(memberName) || "children".equals(memberName) || "childNodes".equals(memberName)) return "@NODE_LIST";
            if ("getAttribute".equals(memberName) || "innerHTML".equals(memberName) || "outerHTML".equals(memberName)
                    || "textContent".equals(memberName) || "innerText".equals(memberName) || "id".equals(memberName)
                    || "className".equals(memberName) || "tagName".equals(memberName) || "value".equals(memberName)) {
                return "@STRING";
            }
            if ("offsetWidth".equals(memberName) || "offsetHeight".equals(memberName) || "clientWidth".equals(memberName)
                    || "clientHeight".equals(memberName) || "scrollWidth".equals(memberName) || "scrollHeight".equals(memberName)) {
                return "@NUMBER";
            }
            if ("hasAttribute".equals(memberName) || "contains".equals(memberName) || "matches".equals(memberName)
                    || "checked".equals(memberName) || "disabled".equals(memberName) || "hidden".equals(memberName)) {
                return "@BOOLEAN";
            }
        }
        if ("@DOM_TOKEN_LIST".equals(inferredType) || "@CLASSLIST".equals(inferredType)) {
            if ("value".equals(memberName)) return "@STRING";
            if ("length".equals(memberName)) return "@NUMBER";
            if ("contains".equals(memberName) || "supports".equals(memberName)) return "@BOOLEAN";
        }
        if ("@DOM_EVENT".equals(inferredType) || (inferredType != null && inferredType.startsWith("@DOM_EVENT:"))) {
            if ("target".equals(memberName) || "currentTarget".equals(memberName)
                    || "srcElement".equals(memberName) || "relatedTarget".equals(memberName)
                    || "submitter".equals(memberName)) return "@DOM_ELEMENT";
            if ("dataTransfer".equals(memberName) || "clipboardData".equals(memberName)) return "@DATA_TRANSFER";
            if ("touches".equals(memberName) || "targetTouches".equals(memberName)
                    || "changedTouches".equals(memberName)) return "@TOUCH_LIST";
            if ("type".equals(memberName) || "key".equals(memberName) || "code".equals(memberName)
                    || "inputType".equals(memberName) || "pointerType".equals(memberName)
                    || "origin".equals(memberName) || "oldValue".equals(memberName)
                    || "newValue".equals(memberName) || "url".equals(memberName)
                    || "filename".equals(memberName)) return "@STRING";
            if ("timeStamp".equals(memberName) || "clientX".equals(memberName) || "clientY".equals(memberName)
                    || "screenX".equals(memberName) || "screenY".equals(memberName)
                    || "offsetX".equals(memberName) || "offsetY".equals(memberName)
                    || "pageX".equals(memberName) || "pageY".equals(memberName) || "keyCode".equals(memberName)
                    || "which".equals(memberName) || "button".equals(memberName) || "buttons".equals(memberName)
                    || "deltaX".equals(memberName) || "deltaY".equals(memberName) || "deltaZ".equals(memberName)
                    || "pointerId".equals(memberName) || "pressure".equals(memberName)
                    || "lineno".equals(memberName) || "colno".equals(memberName)) return "@NUMBER";
            if ("bubbles".equals(memberName) || "cancelable".equals(memberName) || "defaultPrevented".equals(memberName)
                    || "altKey".equals(memberName) || "ctrlKey".equals(memberName) || "shiftKey".equals(memberName)
                    || "metaKey".equals(memberName) || "repeat".equals(memberName) || "isComposing".equals(memberName)
                    || "isTrusted".equals(memberName)) return "@BOOLEAN";
        }
        if ("@DATA_TRANSFER".equals(inferredType)) {
            if ("files".equals(memberName) || "types".equals(memberName)) return "@ARRAY";
            if ("dropEffect".equals(memberName) || "effectAllowed".equals(memberName) || "getData".equals(memberName)) return "@STRING";
        }
        if ("@CSS_STYLE_DECL".equals(inferredType)) {
            if ("length".equals(memberName)) return "@NUMBER";
            if (!"setProperty".equals(memberName) && !"removeProperty".equals(memberName) && !"item".equals(memberName)) return "@STRING";
        }
        if ("@RESPONSE".equals(inferredType) || "response".equalsIgnoreCase(inferredType)) {
            if ("json".equals(memberName)) return "@JSON_DATA";
            if ("text".equals(memberName)) return "@STRING";
            if ("blob".equals(memberName)) return "@BLOB";
            if ("formData".equals(memberName)) return "@FORMDATA";
            if ("headers".equals(memberName)) return "@HEADERS";
            if ("status".equals(memberName)) return "@NUMBER";
            if ("ok".equals(memberName) || "redirected".equals(memberName)) return "@BOOLEAN";
        }
        if ("@NODE_LIST".equals(inferredType) || "nodelist".equalsIgnoreCase(inferredType)) {
            if (memberName.startsWith("[") || "item".equals(memberName)) return "@DOM_ELEMENT";
            if ("length".equals(memberName)) return "@NUMBER";
        }
        return null;
    }

    private static String stepIndexAccess(ChainState state, String memberName, @Nullable File currentFile) {
        String cur = state.inferredType;
        if (cur != null && cur.startsWith("@ARRAY_OF_TS:")) return JsTypeGuardAndAstResolver.normalizeTypeScriptType(cur.substring(13));
        if (cur != null && cur.startsWith("@ARRAY_OF_INLINE_SHAPE_NODE:")) return "@INLINE_SHAPE_NODE:" + cur.substring(28);
        if (cur != null && cur.startsWith("@ARRAY_OF_INLINE_SHAPE:")) return "@INLINE_SHAPE:" + cur.substring(23);
        if ("@ARRAY_OF_NUMBER".equals(cur)) return "@NUMBER";
        if ("@ARRAY_OF_STRING".equals(cur)) return "@STRING";
        if ("@ARRAY_OF_BOOLEAN".equals(cur)) return "@BOOLEAN";
        if ("@ARRAY".equals(cur)) return "@ANY";
        if (cur != null && cur.startsWith("Record<") && cur.endsWith(">")) {
            cur = JsTypeGuardAndAstResolver.resolveUtilityOrGenericType(state.activeTree, cur, currentFile);
        }
        if (cur != null && cur.startsWith("@RECORD_OF:")) {
            return JsTypeGuardAndAstResolver.normalizeTypeScriptType(cur.substring(11));
        }
        if (cur != null && cur.startsWith("@TUPLE_OF_TS:")) {
            String tupleData = cur.substring(13);
            String idxStr = memberName.substring(1, memberName.length() - (memberName.endsWith("]") ? 1 : 0)).trim();
            List<String> elems = JsTypeGuardAndAstResolver.splitTopLevelCommas(tupleData);
            try {
                int idx = Integer.parseInt(idxStr);
                return (idx >= 0 && idx < elems.size())
                        ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(elems.get(idx).trim()) : "@ANY";
            } catch (NumberFormatException e) {
                return !elems.isEmpty() ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(elems.get(0).trim()) : "@ANY";
            }
        }
        if (state.activeTree != null && state.activeNodeId > 0) {
            int childObj = JsChainResolver.findChildObjectLiteral(state.activeTree, state.activeNodeId);
            if (childObj > 0) {
                String rawKey = memberName.substring(1, memberName.length() - (memberName.endsWith("]") ? 1 : 0)).trim();
                String staticKey = ((rawKey.startsWith("'") && rawKey.endsWith("'")) || (rawKey.startsWith("\"") && rawKey.endsWith("\"")))
                        ? rawKey.substring(1, rawKey.length() - 1).trim() : null;
                if (staticKey != null) {
                    int propNode = JsChainResolver.findPropertyNodeId(state.activeTree, childObj, staticKey);
                    if (propNode > 0) {
                        int nestedObj = JsChainResolver.findChildObjectLiteral(state.activeTree, propNode);
                        if (nestedObj > 0) {
                            state.activeNodeId = nestedObj;
                            return "@INLINE_SHAPE_NODE:" + nestedObj;
                        }
                        if (state.activeTree.nodeTypeAnn[propNode] != null) return state.activeTree.nodeTypeAnn[propNode];
                        return "@ANY";
                    }
                } else {
                    int idxSig = JsChainResolver.findPropertyNodeId(state.activeTree, childObj, "{index_signature}");
                    if (idxSig > 0 && state.activeTree.nodeTypeAnn[idxSig] != null) {
                        return JsTypeGuardAndAstResolver.normalizeTypeScriptType(state.activeTree.nodeTypeAnn[idxSig]);
                    }
                    Set<String> propTypes = new LinkedHashSet<>();
                    int pChild = state.activeTree.nodeChild[childObj];
                    int pLoop = 0;
                    while (pChild > 0 && pChild < state.activeTree.nodeCount && ++pLoop <= state.activeTree.nodeCount) {
                        if (state.activeTree.nodeType[pChild] == JsSyntaxTree.N_PROPERTY
                                || state.activeTree.nodeType[pChild] == JsSyntaxTree.N_METHOD) {
                            String pAnn = state.activeTree.nodeTypeAnn[pChild];
                            if (pAnn != null && !pAnn.isEmpty()) propTypes.add(pAnn);
                            else {
                                int nestedObj = JsChainResolver.findChildObjectLiteral(state.activeTree, pChild);
                                if (nestedObj > 0) propTypes.add("@INLINE_SHAPE_NODE:" + nestedObj);
                            }
                        }
                        pChild = state.activeTree.nodeSibling[pChild];
                    }
                    if (propTypes.size() == 1) return propTypes.iterator().next();
                    if (propTypes.size() > 1) return "@UNION_TYPES:" + String.join(",", propTypes);
                }
            }
        }
        return "@ANY";
    }

    private static void stepIntoNamespaceMember(ChainState state, String memberName, boolean isMethod) {
        int expNode = JsChainResolver.findExportInTree(state.activeTree, memberName);
        if (expNode > 0) {
            state.activeNodeId = expNode;
            state.isNamespace = false;
            if (state.activeTree.nodeType[expNode] == JsSyntaxTree.N_CLASS_DECL) {
                state.inferredType = memberName;
            } else if (isMethod) {
                int retObj = JsChainResolver.findReturnObjectLiteralNode(state.activeTree, expNode);
                if (retObj > 0) {
                    state.activeNodeId = retObj;
                    state.inferredType = "@INLINE_SHAPE_NODE:" + retObj;
                } else {
                    String[] retShape = JsChainResolver.findReturnShapeDFS(state.activeTree, expNode);
                    state.inferredType = retShape != null ? "@INLINE_SHAPE:" + String.join(",", retShape) : "@ANY";
                }
            } else if (state.activeTree.nodeTypeAnn[expNode] != null && state.activeTree.nodeTypeAnn[expNode].startsWith("@ARRAY")) {
                state.inferredType = state.activeTree.nodeTypeAnn[expNode];
            } else if (state.activeTree.shapeTable.containsKey(expNode)) {
                state.inferredType = "@INLINE_SHAPE_NODE:" + expNode;
            } else {
                int objLit = JsChainResolver.findChildObjectLiteral(state.activeTree, expNode);
                if (objLit > 0) {
                    state.activeNodeId = objLit;
                    state.inferredType = "@INLINE_SHAPE_NODE:" + objLit;
                } else {
                    state.inferredType = state.activeTree.nodeTypeAnn[expNode] != null ? state.activeTree.nodeTypeAnn[expNode] : "@ANY";
                }
            }
        } else {
            state.inferredType = "@ANY";
        }
    }

    static void stepIntoInlineShapeNode(
            ChainState state,
            String memberName,
            boolean isMethod,
            String text,
            @Nullable JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        stepIntoInlineShapeNode(state, memberName, isMethod, text, -1, analysis, currentFile);
    }

    static void stepIntoInlineShapeNode(
            ChainState state,
            String memberName,
            boolean isMethod,
            String text,
            int dotPos,
            @Nullable JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        JsSyntaxTree cachedTree = analysis != null ? analysis.getSyntaxTree() : null;
        int nodeId = Integer.parseInt(state.inferredType.substring(19));
        int nestedNodeId = JsChainResolver.findPropertyNodeId(state.activeTree, nodeId, memberName);
        if (nestedNodeId == 0) {
            state.inferredType = "@ANY";
            state.exactMissingProperty = true;
            return;
        }
        state.activeNodeId = nestedNodeId;
        if (isMethod) {
            int retObj = JsChainResolver.findReturnObjectLiteralNode(state.activeTree, nestedNodeId);
            if (retObj > 0) {
                state.activeNodeId = retObj;
                state.inferredType = "@INLINE_SHAPE_NODE:" + retObj;
            } else {
                String[] retShape = JsChainResolver.findReturnShapeDFS(state.activeTree, nestedNodeId);
                if (retShape != null) {
                    state.inferredType = "@INLINE_SHAPE:" + String.join(",", retShape);
                } else {
                    String bodyRet = JsTypeGuardAndAstResolver.inferFunctionReturnTypeFromBody(
                            state.activeTree, state.activeTree == cachedTree ? text : null, nestedNodeId, currentFile);
                    state.inferredType = bodyRet != null ? bodyRet : "@ANY";
                }
            }
        } else if (state.activeTree.nodeTypeAnn[nestedNodeId] != null && state.activeTree.nodeTypeAnn[nestedNodeId].startsWith("@ARRAY")) {
            state.inferredType = state.activeTree.nodeTypeAnn[nestedNodeId];
        } else {
            int childObj = JsChainResolver.findChildObjectLiteral(state.activeTree, nestedNodeId);
            if (childObj != 0) {
                state.activeNodeId = childObj;
                state.inferredType = "@INLINE_SHAPE_NODE:" + childObj;
            } else if (state.activeTree.shapeTable.containsKey(nestedNodeId)) {
                state.inferredType = "@INLINE_SHAPE_NODE:" + nestedNodeId;
            } else if (state.activeTree.nodeTypeAnn[nestedNodeId] != null && !state.activeTree.nodeTypeAnn[nestedNodeId].isEmpty()) {
                state.inferredType = JsTypeGuardAndAstResolver.normalizeTypeScriptType(state.activeTree.nodeTypeAnn[nestedNodeId]);
            } else {
                String rhs = state.activeTree == cachedTree
                        ? JsChainResolver.extractPropertyValueExpression(state.activeTree, nestedNodeId, text)
                        : null;
                String inferredFromRhs = (rhs != null && analysis != null)
                        ? JsTypeInference.inferFromText(rhs, state.activeTree, analysis.getScopeTree(), analysis.getVarTypeMap())
                        : null;
                if (inferredFromRhs == null && state.activeTree.nodeType[nestedNodeId] == JsSyntaxTree.N_IDENTIFIER
                        && state.activeTree != cachedTree && cachedTree != null && analysis != null) {
                    // Resolve shorthand property types (e.g. `{ shortA }.shortA.`) from enclosing file scope.
                    ScopeTree scopeTree = analysis.getScopeTree();
                    int lookupOffset = dotPos >= 0 ? dotPos : (text != null ? text.length() : 0);
                    if (scopeTree != null) {
                        int curScope = scopeTree.findScopeAt(lookupOffset, cachedTree);
                        int[] sym = scopeTree.lookupSymbol(memberName, curScope, lookupOffset, cachedTree);
                        if (sym != null && sym[1] > 0 && sym[1] < cachedTree.nodeCount) {
                            String outerAnn = cachedTree.nodeTypeAnn[sym[1]];
                            if (outerAnn != null && !outerAnn.isEmpty()) {
                                inferredFromRhs = outerAnn;
                            }
                        }
                    }
                    if (inferredFromRhs == null) {
                        inferredFromRhs = analysis.getVarTypeMap().get(memberName);
                    }
                }
                if (inferredFromRhs != null && inferredFromRhs.startsWith("@INLINE_SHAPE_NODE:")) {
                    try {
                        state.activeNodeId = Integer.parseInt(inferredFromRhs.substring(19));
                    } catch (NumberFormatException ignored) {
                    }
                }
                state.inferredType = inferredFromRhs != null
                        ? JsTypeGuardAndAstResolver.normalizeTypeScriptType(inferredFromRhs)
                        : "@ANY";
            }
        }
    }

    private static void stepViaBuiltinOrChainTable(ChainState state, String memberName, boolean isMethod) {
        String inf = state.inferredType;
        if (inf != null && (inf.startsWith("@") || "string".equals(inf) || "array".equals(inf) || "number".equals(inf) || "boolean".equals(inf))) {
            String lookupType = inf.startsWith("@") ? inf : "@" + inf.toUpperCase();
            String elementType = null;
            if (inf.startsWith("@ARRAY_OF_INLINE_SHAPE_NODE:")) {
                lookupType = "@ARRAY";
                elementType = "@INLINE_SHAPE_NODE:" + inf.substring(28);
            } else if (inf.startsWith("@ARRAY_OF_INLINE_SHAPE:")) {
                lookupType = "@ARRAY";
                elementType = "@INLINE_SHAPE:" + inf.substring(23);
            } else if ("@ARRAY_OF_NUMBER".equals(inf)) {
                lookupType = "@ARRAY";
                elementType = "@NUMBER";
            } else if ("@ARRAY_OF_STRING".equals(inf)) {
                lookupType = "@ARRAY";
                elementType = "@STRING";
            } else if ("@ARRAY_OF_BOOLEAN".equals(inf)) {
                lookupType = "@ARRAY";
                elementType = "@BOOLEAN";
            } else if ("@ARRAY_OF_PROMISE".equals(inf)) {
                lookupType = "@ARRAY";
                elementType = "@PROMISE";
            } else if (inf.startsWith("@ARRAY_OF_PROMISE_OF:")) {
                lookupType = "@ARRAY";
                elementType = inf.substring(21);
            } else if (inf.startsWith("@SET_OF:")) {
                lookupType = "@SET";
            } else if (inf.startsWith("@MAP_OF:")) {
                lookupType = "@MAP";
            } else if ("@TYPED_ARRAY".equals(inf)) {
                lookupType = "@ARRAY";
            }
            String nextType = JsBuiltinMemberCatalog.getBuiltinType(lookupType, memberName);
            if (nextType != null) {
                if ("@ANY".equals(nextType) && elementType != null
                        && ("find".equals(memberName) || "pop".equals(memberName) || "shift".equals(memberName) || "at".equals(memberName))) {
                    state.inferredType = elementType;
                } else if ("@ARRAY".equals(nextType) && elementType != null
                        && ("map".equals(memberName) || "filter".equals(memberName) || "slice".equals(memberName)
                        || "concat".equals(memberName) || "reverse".equals(memberName) || "sort".equals(memberName)
                        || "toReversed".equals(memberName) || "toSorted".equals(memberName))) {
                    state.inferredType = inf.startsWith("@ARRAY_OF_") ? inf : "@ARRAY";
                } else {
                    state.inferredType = nextType;
                }
            } else if ("@ANY".equals(inf) && isMethod && JsStandardLibrary.CHAIN_RETURN_TYPES.containsKey(memberName)) {
                String chainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(memberName);
                state.inferredType = chainType != null ? "@" + chainType.toUpperCase() : "@ANY";
            } else {
                state.inferredType = "@ANY";
            }
        } else if (inf == null && isMethod && JsStandardLibrary.CHAIN_RETURN_TYPES.containsKey(memberName)) {
            String chainType = JsStandardLibrary.CHAIN_RETURN_TYPES.get(memberName);
            state.inferredType = chainType != null ? "@" + chainType.toUpperCase() : "@ANY";
        } else {
            state.inferredType = "@ANY";
        }
    }

    public static List<CompletionItem> getTypeMembers(JsSyntaxTree tree, String typeName, String word) {
        return getTypeMembers(tree, typeName, word, null);
    }

    public static List<CompletionItem> getTypeMembers(JsSyntaxTree tree, String typeName, String word, @Nullable String bufferText) {
        if (typeName == null || typeName.isEmpty()) return Collections.emptyList();

        if (typeName.startsWith("@INTERSECTION_TYPES:")) {
            Map<String, CompletionItem> merged = new LinkedHashMap<>();
            for (String part : JsTypeGuardAndAstResolver.splitTopLevel(typeName.substring(20), '&')) {
                List<CompletionItem> subItems = getTypeMembers(tree, part.trim(), word);
                if (subItems != null) {
                    for (CompletionItem ci : subItems) {
                        String baseName = JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel());
                        if (!baseName.isEmpty() && !merged.containsKey(baseName)) merged.put(baseName, ci);
                    }
                }
            }
            return merged.isEmpty() ? Collections.emptyList() : new ArrayList<>(merged.values());
        }

        if (typeName.startsWith("@UNION_TYPES:")) {
            List<String> unionBranches = JsTypeGuardAndAstResolver.splitUnionTypes(typeName.substring(13));
            List<List<CompletionItem>> branchLists = new ArrayList<>();
            int maxLen = 0;
            for (String uType : unionBranches) {
                List<CompletionItem> subItems = getTypeMembers(tree, uType, word);
                if (subItems != null && !subItems.isEmpty()) {
                    branchLists.add(subItems);
                    if (subItems.size() > maxLen) maxLen = subItems.size();
                }
            }
            Map<String, CompletionItem> merged = new LinkedHashMap<>();
            for (int idx = 0; idx < maxLen; idx++) {
                for (List<CompletionItem> list : branchLists) {
                    if (idx < list.size()) {
                        CompletionItem ci = list.get(idx);
                        String baseName = JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel());
                        if (!baseName.isEmpty() && !merged.containsKey(baseName)) merged.put(baseName, ci);
                    }
                }
            }
            return merged.isEmpty() ? Collections.emptyList() : new ArrayList<>(merged.values());
        }

        if (typeName.startsWith("@INLINE_SHAPE:")) {
            String[] keys = typeName.substring(14).split(",");
            List<CompletionItem> shapeMembers = new ArrayList<>();
            int rLen = word != null ? word.length() : 0;
            for (String key : keys) {
                String trimmed = key.trim();
                if (!trimmed.isEmpty()) {
                    CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                            new CompletionItem(trimmed, trimmed, "", CompletionItem.Type.VALUE, 0), "js.property");
                    ci.setProximityBoost(140);
                    ci.setReplaceLength(rLen);
                    shapeMembers.add(ci);
                }
            }
            return (word != null && !word.isEmpty())
                    ? CompletionRanker.filterAndRank(shapeMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS)
                    : shapeMembers;
        }

        if (typeName.startsWith("@INLINE_SHAPE_NODE:") && tree != null) {
            try {
                return JsClassMemberResolver.getMembersForNode(tree, Integer.parseInt(typeName.substring(19)), word);
            } catch (NumberFormatException ignored) {
                return Collections.emptyList();
            }
        }

        if (typeName.startsWith("@INLINE_TS_OBJECT:")) {
            Map<String, String> propMap = JsTypeGuardAndAstResolver.extractObjectTypePropertyMap(typeName.substring(18));
            List<CompletionItem> items = new ArrayList<>();
            int rLen = word != null ? word.length() : 0;
            for (Map.Entry<String, String> entry : propMap.entrySet()) {
                CompletionItem.Type type = "@FUNCTION".equals(entry.getValue()) ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                String displayDetail = formatMemberDisplayDetail(entry.getValue());
                CompletionItem ci = new CompletionItem(entry.getKey(), entry.getKey(), displayDetail, type, 0);
                ci.setProximityBoost(140);
                ci.setReplaceLength(rLen);
                items.add(ci);
            }
            return items;
        }

        if ("@CSS_STYLE_DECL".equals(typeName) || "@STYLE".equals(typeName) || "style".equalsIgnoreCase(typeName) || "css_style_decl".equalsIgnoreCase(typeName)) {
            return CompletionRanker.filterAndRank(JsBuiltinMemberCatalog.getCssStyleItems(), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }
        if ("@DOM_TOKEN_LIST".equals(typeName) || "@CLASSLIST".equals(typeName) || "classlist".equalsIgnoreCase(typeName) || "dom_token_list".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("DOMTokenList", JsStandardLibrary.PROTOTYPE_METHODS.get("classlist"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@DOM_ELEMENT".equals(typeName) || typeName.startsWith("@DOM_ELEMENT:") || "element".equalsIgnoreCase(typeName) || "dom_element".equalsIgnoreCase(typeName)) {
            String[] elemMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("element");
            if (elemMethods != null) return JsBuiltinMemberCatalog.buildMemberList("Element", elemMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@RESPONSE".equals(typeName) || "response".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("Response", JsStandardLibrary.PROTOTYPE_METHODS.get("response"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@DOM_EVENT".equals(typeName) || typeName.startsWith("@DOM_EVENT:") || "event".equalsIgnoreCase(typeName) || "dom_event".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildEventMembers(typeName, word);
        }
        if ("@DATA_TRANSFER".equals(typeName)) {
            return CompletionRanker.filterAndRank(JsBuiltinMemberCatalog.buildDataTransferMembers(word), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }
        if ("@TOUCH_LIST".equals(typeName)) {
            return CompletionRanker.filterAndRank(JsBuiltinMemberCatalog.buildTouchListMembers(word), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
        }
        if ("@NODE_LIST".equals(typeName) || "nodelist".equalsIgnoreCase(typeName) || "node_list".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("NodeList", JsStandardLibrary.PROTOTYPE_METHODS.get("nodelist"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@URL".equals(typeName) || "url".equalsIgnoreCase(typeName)) {
            String[] urlProps = {"href", "origin", "protocol", "host", "hostname", "port", "pathname", "search", "searchParams", "hash", "toJSON", "toString"};
            return JsBuiltinMemberCatalog.buildMemberList("URL", urlProps, word, CompletionItem.Type.VALUE);
        }
        if ("@FORMDATA".equals(typeName) || "formdata".equalsIgnoreCase(typeName)) {
            String[] fdMethods = {"append", "delete", "get", "getAll", "has", "set", "forEach", "entries", "keys", "values"};
            return JsBuiltinMemberCatalog.buildMemberList("FormData", fdMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@URLSEARCHPARAMS".equals(typeName) || "urlsearchparams".equalsIgnoreCase(typeName)) {
            String[] uspMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("urlsearchparams");
            if (uspMethods == null || uspMethods.length == 0) {
                uspMethods = new String[]{"append", "delete", "entries", "forEach", "get", "getAll", "has", "keys", "set", "size", "sort", "toString", "values"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("URLSearchParams", uspMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@HEADERS".equals(typeName) || "headers".equalsIgnoreCase(typeName)) {
            String[] hdrMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("headers");
            if (hdrMethods == null || hdrMethods.length == 0) {
                hdrMethods = new String[]{"append", "delete", "entries", "forEach", "get", "getSetCookie", "has", "keys", "set", "values"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("Headers", hdrMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@REQUEST".equals(typeName) || "request".equalsIgnoreCase(typeName)) {
            String[] reqMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("request");
            if (reqMethods == null || reqMethods.length == 0) {
                reqMethods = new String[]{"url", "method", "headers", "body", "bodyUsed", "cache", "credentials", "mode", "signal", "clone", "json", "text", "blob", "arrayBuffer", "formData"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("Request", reqMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@BLOB".equals(typeName) || "blob".equalsIgnoreCase(typeName)) {
            String[] blobMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("blob");
            if (blobMethods == null || blobMethods.length == 0) {
                blobMethods = new String[]{"size", "type", "text", "arrayBuffer", "slice", "stream"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("Blob", blobMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@ABORT_CONTROLLER".equals(typeName) || "abortcontroller".equalsIgnoreCase(typeName)) {
            String[] acMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("abortcontroller");
            if (acMethods == null || acMethods.length == 0) {
                acMethods = new String[]{"signal", "abort"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("AbortController", acMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@ABORT_SIGNAL".equals(typeName) || "abortsignal".equalsIgnoreCase(typeName)) {
            String[] asMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("abortsignal");
            if (asMethods == null || asMethods.length == 0) {
                asMethods = new String[]{"aborted", "reason", "onabort", "throwIfAborted", "addEventListener", "removeEventListener"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("AbortSignal", asMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@ITERATOR".equals(typeName) || "iterator".equalsIgnoreCase(typeName)) {
            String[] iterMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("iterator");
            if (iterMethods == null || iterMethods.length == 0) {
                iterMethods = new String[]{"map", "filter", "take", "drop", "flatMap", "reduce", "toArray", "forEach", "some", "every", "find"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("Iterator", iterMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@TYPED_ARRAY".equals(typeName) || "typedarray".equalsIgnoreCase(typeName)) {
            String[] taMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("typedarray");
            if (taMethods == null || taMethods.length == 0) {
                taMethods = new String[]{"buffer", "byteLength", "byteOffset", "length", "BYTES_PER_ELEMENT", "set", "subarray", "slice", "at", "forEach", "map", "filter", "reduce", "fill", "find", "includes", "indexOf", "join", "reverse", "sort"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("TypedArray", taMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@BIGINT".equals(typeName) || "bigint".equalsIgnoreCase(typeName)) {
            String[] biMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("bigint");
            if (biMethods == null || biMethods.length == 0) {
                biMethods = new String[]{"toString", "valueOf", "toLocaleString"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("BigInt", biMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@SYMBOL".equals(typeName) || "symbol".equalsIgnoreCase(typeName)) {
            String[] symMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("symbol");
            if (symMethods == null || symMethods.length == 0) {
                symMethods = new String[]{"description", "toString", "valueOf"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("Symbol", symMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@FUNCTION".equals(typeName) || "function".equalsIgnoreCase(typeName)) {
            String[] fnMethods = JsStandardLibrary.PROTOTYPE_METHODS.get("function");
            if (fnMethods == null || fnMethods.length == 0) {
                fnMethods = new String[]{"call", "apply", "bind", "name", "length", "toString"};
            }
            return JsBuiltinMemberCatalog.buildMemberList("Function", fnMethods, word, CompletionItem.Type.FUNCTION);
        }
        if ("@IMPORT_META".equals(typeName)) {
            String[] imProps = {"url", "resolve", "dirname", "filename", "env"};
            return JsBuiltinMemberCatalog.buildMemberList("import.meta", imProps, word, CompletionItem.Type.VALUE);
        }
        if ("@MAP".equals(typeName) || "map".equalsIgnoreCase(typeName) || typeName.startsWith("@MAP_OF:")) {
            return JsBuiltinMemberCatalog.buildMemberList("Map", JsStandardLibrary.PROTOTYPE_METHODS.get("map"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@SET".equals(typeName) || "set".equalsIgnoreCase(typeName) || typeName.startsWith("@SET_OF:")) {
            return JsBuiltinMemberCatalog.buildMemberList("Set", JsStandardLibrary.PROTOTYPE_METHODS.get("set"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@DATE".equals(typeName) || "date".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("Date", JsStandardLibrary.PROTOTYPE_METHODS.get("date"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@REGEXP".equals(typeName) || "regexp".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("RegExp", JsStandardLibrary.PROTOTYPE_METHODS.get("regexp"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@PROMISE".equals(typeName) || "promise".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("Promise", JsStandardLibrary.PROTOTYPE_METHODS.get("promise"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@ERROR".equals(typeName) || "error".equalsIgnoreCase(typeName)) {
            String[] errProps = JsStandardLibrary.PROTOTYPE_METHODS.get("error");
            if (errProps == null || errProps.length == 0) errProps = new String[]{"message", "name", "stack", "cause", "toString"};
            return JsBuiltinMemberCatalog.buildMemberList("Error", errProps, word, CompletionItem.Type.VALUE);
        }
        if ("@ARRAY".equals(typeName) || "array".equalsIgnoreCase(typeName)
                || typeName.startsWith("@ARRAY_OF_") || typeName.startsWith("@TUPLE_OF_")) {
            return JsBuiltinMemberCatalog.buildMemberList("Array", JsStandardLibrary.PROTOTYPE_METHODS.get("array"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@STRING".equals(typeName) || "string".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("String", JsStandardLibrary.PROTOTYPE_METHODS.get("string"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@NUMBER".equals(typeName) || "number".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("Number", JsStandardLibrary.PROTOTYPE_METHODS.get("number"), word, CompletionItem.Type.FUNCTION);
        }
        if ("@BOOLEAN".equals(typeName) || "boolean".equalsIgnoreCase(typeName)) {
            return JsBuiltinMemberCatalog.buildMemberList("Boolean", JsStandardLibrary.PROTOTYPE_METHODS.get("boolean"), word, CompletionItem.Type.FUNCTION);
        }

        if (typeName.indexOf('<') > 0 && typeName.endsWith(">")) {
            String resolvedUtil = JsTypeGuardAndAstResolver.resolveUtilityOrGenericType(tree, typeName, null);
            if (resolvedUtil != null && !resolvedUtil.equals(typeName)) {
                return getTypeMembers(tree, resolvedUtil, word);
            }
            int angle = typeName.indexOf('<');
            String baseGeneric = typeName.substring(0, angle).trim();
            String argsRaw = typeName.substring(angle + 1, typeName.length() - 1).trim();
            Map<String, String> genProps = JsTypeGuardAndAstResolver.resolveGenericTypePropertyMap(tree, baseGeneric, argsRaw, null, bufferText);
            if (genProps != null && !genProps.isEmpty()) {
                List<CompletionItem> items = new ArrayList<>();
                int rLen = word != null ? word.length() : 0;
                for (Map.Entry<String, String> entry : genProps.entrySet()) {
                    CompletionItem.Type type = "@FUNCTION".equals(entry.getValue()) ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    String displayDetail = formatMemberDisplayDetail(entry.getValue());
                    CompletionItem ci = new CompletionItem(entry.getKey(), entry.getKey(), displayDetail, type, 0);
                    ci.setProximityBoost(140);
                    ci.setReplaceLength(rLen);
                    items.add(ci);
                }
                return (word != null && !word.isEmpty())
                        ? CompletionRanker.filterAndRank(items, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS)
                        : items;
            }
        }

        if (tree != null) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
                if (typeName.equals(tree.nodeName[id])) {
                    if (tree.nodeType[id] == JsSyntaxTree.N_INTERFACE) return JsClassMemberResolver.getInterfaceMembers(tree, id, word);
                    if (tree.nodeType[id] == JsSyntaxTree.N_ENUM) return JsClassMemberResolver.getEnumMembers(tree, id, word);
                    if (tree.nodeType[id] == JsSyntaxTree.N_TYPE_ALIAS && tree.nodeTypeAnn[id] != null) {
                        return getTypeMembers(tree, JsTypeGuardAndAstResolver.normalizeTypeScriptType(tree.nodeTypeAnn[id]), word);
                    }
                    if (tree.nodeType[id] == JsSyntaxTree.N_CLASS_DECL) {
                        return JsClassMemberResolver.buildClassMemberItems(tree, id, typeName, false, false);
                    }
                }
            }
        }

        List<CompletionItem> classMembers = WorkspaceIndex.getInstance().getClassMembers(typeName);
        if (!classMembers.isEmpty()) {
            List<CompletionItem> filtered = new ArrayList<>();
            for (CompletionItem ci : classMembers) {
                String name = JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel());
                if (!name.isEmpty() && !name.startsWith("#") && !JsBuiltinMemberCatalog.isIgnoredClassMember(name)) {
                    boolean isStatic = ci.getDetail() != null && ci.getDetail().contains("static");
                    if (!isStatic) filtered.add(ci);
                }
            }
            return filtered;
        }
        return Collections.emptyList();
    }

    private static String formatMemberDisplayDetail(@Nullable String rawType) {
        if (rawType == null || rawType.isEmpty()) return "";
        if (!rawType.startsWith("@")) return rawType;
        if ("@FUNCTION".equals(rawType)) return "method";
        if (rawType.startsWith("@INLINE_")) return "object";
        String display = JsTypeInference.toDisplayType(rawType);
        return display != null ? display : "";
    }

    private static List<CompletionItem> collectDynamicPropItems(
            @Nullable String baseToken,
            @Nullable String word,
            @Nullable Map<String, String> varTypeMap) {
        if (baseToken == null || baseToken.isEmpty() || varTypeMap == null || varTypeMap.isEmpty()) {
            return Collections.emptyList();
        }
        String prefix = "@DYN_PROP:" + baseToken + ".";
        List<CompletionItem> items = new ArrayList<>();
        int rLen = word != null ? word.length() : 0;
        for (Map.Entry<String, String> entry : varTypeMap.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                String propName = entry.getKey().substring(prefix.length());
                if (!propName.isEmpty() && !propName.contains(".")) {
                    String displayDetail = formatMemberDisplayDetail(entry.getValue());
                    CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                            new CompletionItem(propName, propName, displayDetail, CompletionItem.Type.VALUE, 0),
                            "js.property");
                    ci.setProximityBoost(145);
                    ci.setReplaceLength(rLen);
                    items.add(ci);
                }
            }
        }
        return items;
    }

    private static List<CompletionItem> mergeUniqueMemberLists(
            List<CompletionItem> primary,
            List<CompletionItem> secondary) {
        if (secondary == null || secondary.isEmpty()) return primary;
        if (primary == null || primary.isEmpty()) return secondary;
        Map<String, CompletionItem> merged = new LinkedHashMap<>();
        for (CompletionItem ci : primary) {
            merged.putIfAbsent(JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel()), ci);
        }
        for (CompletionItem ci : secondary) {
            merged.putIfAbsent(JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel()), ci);
        }
        return new ArrayList<>(merged.values());
    }

    @Nullable
    public static List<CompletionItem> resolveFinalTypeMembers(
            @NonNull ChainState state,
            String baseToken,
            String word,
            String text,
            @NonNull JsDocumentAnalysis analysis,
            @Nullable File currentFile) {
        if (state.isNamespace && state.activeTree != null) {
            List<CompletionItem> items = JsClassMemberResolver.getMembersForNamespace(state.activeTree, word);
            if (!items.isEmpty()) return CompletionRanker.filterAndRank(items, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            if (state.baseImportAnn != null) {
                String modPath = null;
                if (state.baseImportAnn.startsWith("@REQUIRE:")) modPath = state.baseImportAnn.substring(9);
                else if (state.baseImportAnn.startsWith("@IMPORT:")) {
                    int colon = state.baseImportAnn.indexOf(':', 8);
                    if (colon != -1) modPath = state.baseImportAnn.substring(8, colon);
                }
                if (modPath != null && !modPath.isEmpty()) {
                    List<CompletionItem> modExports = WorkspaceIndex.getInstance().getExportsForPath(currentFile, modPath);
                    if (modExports != null && !modExports.isEmpty()) {
                        return CompletionRanker.filterAndRank(modExports, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                    }
                }
            }
        }

        String inferredType = state.inferredType;
        if (isVoidLikeType(inferredType)) {
            return Collections.emptyList();
        }
        if (inferredType != null) {
            List<CompletionItem> dynItems = collectDynamicPropItems(baseToken, word, analysis.getVarTypeMap());
            String activeText = state.activeTree == analysis.getSyntaxTree() ? text : state.activeSource;
            List<CompletionItem> typeItems = getTypeMembers(state.activeTree, inferredType, word, activeText);
            if (typeItems.isEmpty() && isUserAstType(inferredType) && !analysis.getLinkedAnalyses().isEmpty()) {
                for (int li = analysis.getLinkedAnalyses().size() - 1; li >= 0; li--) {
                    JsDocumentAnalysis la = analysis.getLinkedAnalyses().get(li);
                    if (la.getSyntaxTree() == null || la.getSyntaxTree() == state.activeTree) continue;
                    List<CompletionItem> linkedItems = getTypeMembers(la.getSyntaxTree(), inferredType, word, la.getSourceText());
                    if (!linkedItems.isEmpty()) {
                        typeItems = linkedItems;
                        break;
                    }
                }
            }
            if (!typeItems.isEmpty() || !dynItems.isEmpty()) {
                List<CompletionItem> merged = mergeUniqueMemberLists(typeItems, dynItems);
                if (inferredType.startsWith("@UNION_TYPES:") && (word == null || word.isEmpty())) {
                    return merged;
                }
                return CompletionRanker.filterAndRank(merged, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            }
        }

        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        Map<String, String> varTypeMap = analysis.getVarTypeMap();

        if (inferredType != null && (inferredType.startsWith("@") || "string".equals(inferredType)
                || "array".equals(inferredType) || "number".equals(inferredType)
                || "boolean".equals(inferredType) || "promise".equals(inferredType)
                || inferredType.startsWith("module:"))) {
            if (inferredType.startsWith("module:")) {
                String modName = inferredType.substring(7);
                List<CompletionItem> depExports = WorkspaceIndex.getInstance().getExportsForPath(currentFile, modName);
                if (depExports != null && !depExports.isEmpty()) return CompletionRanker.filterAndRank(depExports, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                List<CompletionItem> depMembers = WorkspaceIndex.getInstance().getDependencyMembers(currentFile, modName);
                if (depMembers != null && !depMembers.isEmpty()) return CompletionRanker.filterAndRank(depMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            } else if (inferredType.startsWith("@PROMISE") || "promise".equals(inferredType)) {
                String[] methods = JsStandardLibrary.PROTOTYPE_METHODS.get("promise");
                if (methods != null) return JsBuiltinMemberCatalog.buildMemberList("Promise", methods, word, CompletionItem.Type.FUNCTION);
            } else if (inferredType.startsWith("@INLINE_SHAPE:")) {
                List<CompletionItem> shapeMembers = new ArrayList<>();
                int rLen = word != null ? word.length() : 0;
                for (String key : inferredType.substring(14).split(",")) {
                    if (!key.isEmpty()) {
                        CompletionItem ci = CompletionPresentationNormalizer.applyKind(
                                new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0), "js.property");
                        ci.setReplaceLength(rLen);
                        shapeMembers.add(ci);
                    }
                }
                if (!shapeMembers.isEmpty()) return CompletionRanker.filterAndRank(shapeMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            } else if (inferredType.startsWith("@INLINE_SHAPE_NODE:") && state.activeTree != null) {
                int targetNode = state.activeNodeId > 0 ? state.activeNodeId : Integer.parseInt(inferredType.substring(19));
                List<CompletionItem> shapeMembers = JsClassMemberResolver.getMembersForNode(state.activeTree, targetNode, word);
                if (!shapeMembers.isEmpty()) return CompletionRanker.filterAndRank(shapeMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            } else {
                String typeName = (inferredType.startsWith("@ARRAY_OF_") || inferredType.startsWith("@TUPLE_OF_"))
                        ? "array" : (inferredType.startsWith("@") ? inferredType.substring(1).toLowerCase() : inferredType.toLowerCase());
                String[] methods = JsStandardLibrary.PROTOTYPE_METHODS.get(typeName);
                if (methods != null) return JsBuiltinMemberCatalog.buildMemberList(typeName, methods, word, CompletionItem.Type.FUNCTION);

                if ("any".equals(typeName) || "unknown".equals(typeName) || "object".equals(typeName)) {
                    int nodeId = state.activeNodeId;
                    if (nodeId == 0 && cachedTree != null) {
                        for (int i = 1; i < cachedTree.nodeCount; i++) {
                            if (baseToken.equals(cachedTree.nodeName[i])
                                    && (cachedTree.nodeType[i] == JsSyntaxTree.N_VAR_DECL || cachedTree.nodeType[i] == JsSyntaxTree.N_PARAM)) {
                                nodeId = i;
                                break;
                            }
                        }
                    }
                    if (nodeId > 0 && cachedTree != null && nodeId < cachedTree.nodeCount) {
                        int declPos = cachedTree.nodeEnd[nodeId];
                        if (declPos > 0 && declPos <= text.length()) {
                            int eqIdx = text.indexOf('=', cachedTree.nodeStart[nodeId]);
                            if (eqIdx > 0 && eqIdx < declPos) {
                                String rhs = text.substring(eqIdx + 1, declPos).trim();
                                String initType = JsTypeInference.inferFromText(rhs, cachedTree, cachedScopeTree, varTypeMap);
                                if (initType != null) {
                                    String normType = initType.startsWith("@") ? initType.substring(1).toLowerCase() : initType.toLowerCase();
                                    if (normType.startsWith("array_of_") || normType.startsWith("tuple_of_")) normType = "array";
                                    String[] specificMethods = JsStandardLibrary.PROTOTYPE_METHODS.get(normType);
                                    if (specificMethods != null) return JsBuiltinMemberCatalog.buildMemberList(normType, specificMethods, word, CompletionItem.Type.FUNCTION);
                                }
                            }
                        }
                    }
                }
            }
        } else if (inferredType != null) {
            if (inferredType.startsWith("module:")) {
                String path = inferredType.substring(7);
                List<CompletionItem> exports = WorkspaceIndex.getInstance().getExportsForPath(currentFile, path);
                List<CompletionItem> members = WorkspaceIndex.getInstance().getDependencyMembers().get(path);
                Map<String, CompletionItem> merged = new LinkedHashMap<>();
                int rLen = word != null ? word.length() : 0;
                if (exports != null) {
                    for (CompletionItem ci : exports) {
                        String key = JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel());
                        if (!key.isEmpty()) {
                            CompletionItem copy = new CompletionItem(ci);
                            copy.setReplaceLength(rLen);
                            merged.put(key, copy);
                        }
                    }
                }
                if (members != null) {
                    for (CompletionItem ci : members) {
                        String key = JsBuiltinMemberCatalog.getBaseMemberName(ci.getLabel());
                        if (!key.isEmpty() && !merged.containsKey(key)) {
                            CompletionItem copy = new CompletionItem(ci);
                            copy.setReplaceLength(rLen);
                            merged.put(key, copy);
                        }
                    }
                }
                if (!merged.isEmpty()) return CompletionRanker.filterAndRank(new ArrayList<>(merged.values()), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            }

            List<CompletionItem> classMembers = WorkspaceIndex.getInstance().getClassMembers(inferredType);
            List<CompletionItem> localMembers = JsClassMemberResolver.getLocalClassMembers(cachedTree, inferredType);
            if (!classMembers.isEmpty() || !localMembers.isEmpty()) {
                Map<String, CompletionItem> merged = new LinkedHashMap<>();
                for (CompletionItem item : localMembers) {
                    String key = JsBuiltinMemberCatalog.getBaseMemberName(item.getLabel());
                    if (!key.isEmpty()) merged.put(key, item);
                }
                for (CompletionItem item : classMembers) {
                    String key = JsBuiltinMemberCatalog.getBaseMemberName(item.getLabel());
                    if (!key.isEmpty() && !merged.containsKey(key)) merged.put(key, item);
                }
                return CompletionRanker.filterAndRank(new ArrayList<>(merged.values()), word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
            }

            if (state.activeTree != null) {
                for (int i = 1; i < state.activeTree.nodeCount; i++) {
                    int id = state.activeTree.nodesByOffset != null && i < state.activeTree.nodesByOffset.length ? state.activeTree.nodesByOffset[i] : i;
                    if (state.activeTree.nodeType[id] == JsSyntaxTree.N_INTERFACE && inferredType.equals(state.activeTree.nodeName[id])) {
                        List<CompletionItem> ifaceMembers = JsClassMemberResolver.getInterfaceMembers(state.activeTree, id, word);
                        if (!ifaceMembers.isEmpty()) return CompletionRanker.filterAndRank(ifaceMembers, word, CompletionRanker.DEFAULT_MAX_SUGGESTIONS);
                    }
                }
            }
        }
        return null;
    }

    private static boolean isUserAstType(@Nullable String type) {
        if (type == null || type.isEmpty() || type.startsWith("@")) return false;
        String lower = type.toLowerCase();
        return !("array".equals(lower) || "string".equals(lower) || "number".equals(lower)
                || "boolean".equals(lower) || "promise".equals(lower) || "object".equals(lower)
                || "function".equals(lower) || "regexp".equals(lower) || "date".equals(lower)
                || "map".equals(lower) || "set".equals(lower) || "any".equals(lower)
                || "unknown".equals(lower));
    }

    private static boolean isVoidLikeType(@Nullable String type) {
        if (type == null || type.isEmpty()) return false;
        String lower = type.startsWith("@") ? type.substring(1).toLowerCase() : type.toLowerCase();
        return "void".equals(lower) || "undefined".equals(lower) || "never".equals(lower) || "null".equals(lower);
    }
}
