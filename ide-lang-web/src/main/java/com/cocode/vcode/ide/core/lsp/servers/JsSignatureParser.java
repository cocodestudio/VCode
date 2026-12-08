package com.cocode.vcode.ide.core.lsp.servers;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsCstSupport;
import com.cocode.vcode.ide.core.language.treesitter.TreeSitterNativePort;
import com.cocode.vcode.ide.core.language.js.DocCommentParser;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSemanticLinter;
import com.cocode.vcode.ide.core.language.js.JsStandardLibrary;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.OverloadResolver;
import com.cocode.vcode.ide.core.language.js.ParseResult;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.SymbolEntry;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.ParameterInformation;
import com.cocode.vcode.ide.core.lsp.model.SignatureHelp;
import com.cocode.vcode.ide.core.lsp.model.SignatureInformation;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Resolves signature help for JavaScript and TypeScript function and constructor calls.
 * Identifies the active call at the cursor, computes the active parameter index,
 * and formats parameter labels and documentation.
 */
public class JsSignatureParser {

    public static SignatureHelp parse(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return null;
        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return null;

        JsSyntaxTree tree = null;
        if (TreeSitterNativePort.Global.get().isAvailable() && !doc.getUri().isEmpty()) {
            try (CstLease lease = LanguageServiceFacade.getInstance()
                    .acquireCstLease(doc.getUri(), doc, null)) {
                if (lease != null && !lease.isClosed()) {
                    tree = JsCstSupport.tree(lease);
                }
            } catch (Throwable ignored) {
            }
        }
        if (tree == null) {
            TokenStream tokens = JsLexer.tokenize(text);
            tree = JsParser.parseFull(text, tokens);
        }
        ScopeTree scopeTree = ScopeTree.build(tree);

        int callNode = 0;
        int activeOpenParen = -1;
        String funcName = null;
        int argIndex = 0;

        BackwardCallScan backwardScan = scanBackwardFromCursor(text, offset);
        if (backwardScan != null && isCursorInsideCall(text, backwardScan.openParen, offset)) {
            activeOpenParen = backwardScan.openParen;
            funcName = extractFunctionNameBeforeParen(text, activeOpenParen);
            argIndex = backwardScan.activeParameterIndex;
            for (int j = 1; j < tree.nodeCount; j++) {
                if (tree.nodeType[j] == JsSyntaxTree.N_CALL_EXPR) {
                    int p = findOpenParenForCall(text, tree, j);
                    if (p == activeOpenParen) {
                        callNode = j;
                        break;
                    }
                }
            }
        }

        // Fallback: search AST nodes if backward scan found no enclosing call
        if (activeOpenParen < 0) {
            for (int j = 1; j < tree.nodeCount; j++) {
                if (tree.nodeType[j] == JsSyntaxTree.N_CALL_EXPR) {
                    int openParen = findOpenParenForCall(text, tree, j);
                    if (openParen >= 0 && isCursorInsideCall(text, openParen, offset)) {
                        if (openParen > activeOpenParen) {
                            activeOpenParen = openParen;
                            callNode = j;
                        }
                    }
                }
            }
            if (callNode > 0) {
                funcName = tree.nodeName[callNode];
            }
            if (activeOpenParen >= 0) {
                argIndex = computeArgIndex(text, activeOpenParen, offset);
            }
        }

        if (funcName == null || funcName.isEmpty() || activeOpenParen < 0) {
            return null;
        }

        // Clean up funcName if prefixed with 'new '
        if (funcName.startsWith("new ")) {
            funcName = funcName.substring(4).trim();
        }

        while (funcName.startsWith(".")) {
            funcName = funcName.substring(1).trim();
        }

        if (funcName.isEmpty()) {
            return null;
        }

        String baseIdentifier = funcName;
        int dotIdx = funcName.lastIndexOf('.');
        if (dotIdx >= 0) {
            baseIdentifier = funcName.substring(dotIdx + 1);
        }

        int scopeId = (callNode > 0 && callNode < tree.nodeCount)
                ? scopeTree.findScopeAt(tree.nodeStart[callNode], tree)
                : scopeTree.findScopeAt(activeOpenParen, tree);
        int[] resolved = scopeTree.lookupSymbol(baseIdentifier, scopeId);

        File currentDocFile = (doc != null && doc.getUri() != null && !doc.getUri().isEmpty())
                ? new File(doc.getUri()) : null;
        OverloadResolver.ResolvedOverloadSet overloadSet = OverloadResolver.resolveCallOverloads(
                funcName,
                activeOpenParen,
                currentDocFile,
                doc != null ? doc.getUri() : "",
                text,
                tree,
                scopeTree,
                WorkspaceIndex.getInstance()
        );
        if (overloadSet != null && overloadSet.getOverloads().size() > 1) {
            String fallbackDoc = overloadSet.isCrossFile() ? "Cross-file overload" : "Overload";
            int bestSigIdx = OverloadResolver.selectBestActiveSignatureIndex(overloadSet.getOverloads(), argIndex);
            return new SignatureHelp(
                    overloadSet.toSignatureInfos(fallbackDoc),
                    bestSigIdx,
                    argIndex,
                    activeOpenParen
            );
        }

        String signature = null;
        String sourceLabel = "Local function";
        List<String> parsedParamNames = null;
        DocCommentParser.DocCommentInfo docInfo = null;

        // Special case: super(...) call inside derived class constructor or method
        if ("super".equals(baseIdentifier) || "super".equals(funcName)) {
            int enclosingClass = findEnclosingClassNode(tree, activeOpenParen);
            if (enclosingClass > 0 && tree.nodeTypeAnn[enclosingClass] != null) {
                String superName = tree.nodeTypeAnn[enclosingClass];
                int[] superResolved = scopeTree.lookupSymbol(superName, scopeId);
                if (superResolved != null && superResolved[1] > 0 && superResolved[1] < tree.nodeCount) {
                    parsedParamNames = extractClassConstructorParams(tree, superResolved[1], scopeTree, scopeId);
                    signature = String.join(", ", parsedParamNames);
                    sourceLabel = "Super constructor (" + superName + ")";
                    docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[superResolved[1]]);
                } else {
                    JsStandardLibrary.SignatureInfo builtinSuper = JsStandardLibrary.getBuiltinSignature(superName, null);
                    if (builtinSuper != null && builtinSuper.parameters != null) {
                        parsedParamNames = builtinSuper.parameters;
                        signature = String.join(", ", parsedParamNames);
                        sourceLabel = "Super constructor (" + superName + ")";
                    }
                }
            }
        }

        // Check local file declaration in scope
        if (signature == null && resolved != null && resolved[1] > 0 && resolved[1] < tree.nodeCount) {
            int declNodeId = resolved[1];
            int declType = tree.nodeType[declNodeId];

            if (declType == JsSyntaxTree.N_FUNC_DECL || declType == JsSyntaxTree.N_ARROW_FUNC || declType == JsSyntaxTree.N_METHOD) {
                if (declType == JsSyntaxTree.N_FUNC_DECL) {
                    List<SignatureInformation> overloads = collectFunctionOverloads(text, tree, scopeTree, resolved[0], baseIdentifier);
                    if (overloads.size() > 1) {
                        return new SignatureHelp(overloads, 0, argIndex, activeOpenParen);
                    }
                }
                parsedParamNames = extractParamNames(tree, declNodeId);
                signature = String.join(", ", parsedParamNames);
                sourceLabel = (declType == JsSyntaxTree.N_METHOD) ? "Method" : "Local function";
                docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[declNodeId]);
            } else if (declType == JsSyntaxTree.N_CLASS_DECL) {
                parsedParamNames = extractClassConstructorParams(tree, declNodeId, scopeTree, scopeId);
                signature = String.join(", ", parsedParamNames);
                sourceLabel = "Class constructor";
                docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[declNodeId]);
            } else if (declType == JsSyntaxTree.N_VAR_DECL) {
                String typeAnn = tree.nodeTypeAnn[declNodeId];
                if (typeAnn != null && (typeAnn.startsWith("@IMPORT:") || typeAnn.startsWith("@REQUIRE:") || typeAnn.startsWith("@REQUIRE_PROP:"))) {
                    WorkspaceIndex pIndex = WorkspaceIndex.getInstance();
                    String modPath = null;
                    String expName = null;
                    if (typeAnn.startsWith("@IMPORT:")) {
                        int colon = typeAnn.indexOf(':', 8);
                        if (colon != -1) {
                            modPath = typeAnn.substring(8, colon);
                            expName = typeAnn.substring(colon + 1);
                        }
                    } else if (typeAnn.startsWith("@REQUIRE_PROP:")) {
                        int colon = typeAnn.indexOf(':', 14);
                        if (colon != -1) {
                            modPath = typeAnn.substring(14, colon);
                            expName = typeAnn.substring(colon + 1);
                        }
                    } else if (typeAnn.startsWith("@REQUIRE:")) {
                        modPath = typeAnn.substring(9);
                        expName = "default";
                    }
                    if (modPath != null && pIndex != null) {
                        LspLocation loc = ModuleResolver.resolveModulePath(doc.getUri(), modPath);
                        if (loc != null && loc.uri != null) {
                            ParseResult targetPr = JsCstSupport.getOrParseJsFile(pIndex, new java.io.File(loc.uri));
                            if (targetPr != null && targetPr.tree != null) {
                                int expNode = JsExportTable.findExportNode(targetPr.tree, expName);
                                if (expNode <= 0) {
                                    expNode = JsExportTable.findTopLevelDecl(targetPr.tree, expName);
                                }
                                if (expNode > 0) {
                                    int eType = targetPr.tree.nodeType[expNode];
                                    if (eType == JsSyntaxTree.N_CLASS_DECL) {
                                        parsedParamNames = extractClassConstructorParams(targetPr.tree, expNode, targetPr.scopeTree, 0);
                                        signature = String.join(", ", parsedParamNames);
                                        sourceLabel = "Cross-file class";
                                        docInfo = DocCommentParser.extractDoc(targetPr.source, targetPr.tree.nodeStart[expNode]);
                                    } else if (eType == JsSyntaxTree.N_FUNC_DECL || eType == JsSyntaxTree.N_ARROW_FUNC) {
                                        parsedParamNames = extractParamNames(targetPr.tree, expNode);
                                        signature = String.join(", ", parsedParamNames);
                                        sourceLabel = "Cross-file function";
                                        docInfo = DocCommentParser.extractDoc(targetPr.source, targetPr.tree.nodeStart[expNode]);
                                    } else if (eType == JsSyntaxTree.N_VAR_DECL) {
                                        int c = targetPr.tree.nodeChild[expNode];
                                        if (c > 0 && c < targetPr.tree.nodeCount) {
                                            int ct = targetPr.tree.nodeType[c];
                                            if (ct == JsSyntaxTree.N_CLASS_DECL) {
                                                parsedParamNames = extractClassConstructorParams(targetPr.tree, c, targetPr.scopeTree, 0);
                                                signature = String.join(", ", parsedParamNames);
                                                sourceLabel = "Cross-file class";
                                                docInfo = DocCommentParser.extractDoc(targetPr.source, targetPr.tree.nodeStart[c]);
                                            } else if (ct == JsSyntaxTree.N_FUNC_DECL || ct == JsSyntaxTree.N_ARROW_FUNC) {
                                                parsedParamNames = extractParamNames(targetPr.tree, c);
                                                signature = String.join(", ", parsedParamNames);
                                                sourceLabel = "Cross-file function";
                                                docInfo = DocCommentParser.extractDoc(targetPr.source, targetPr.tree.nodeStart[c]);
                                            }
                                        }
                                        if (docInfo == null) {
                                            docInfo = DocCommentParser.extractDoc(targetPr.source, targetPr.tree.nodeStart[expNode]);
                                        }
                                    }
                                }
                            }
                        } else {
                            // Check npm dependency package symbols (e.g. `import { debounce } from 'lodash'`)
                            WorkspaceIndex symIndex = WorkspaceIndex.getInstance();
                            File currentFile = (doc != null) ? new File(doc.getUri()) : null;
                            symIndex.ensureDependencyLoaded(currentFile, modPath);
                            List<CompletionItem> pkgExports = symIndex.getDependencyExports().get(modPath);
                            if (pkgExports == null || pkgExports.isEmpty()) {
                                pkgExports = symIndex.getDependencyMembers().get(modPath);
                            }
                            if (pkgExports != null) {
                                for (CompletionItem item : pkgExports) {
                                    if (expName.equals(item.getLabel()) || baseIdentifier.equals(item.getLabel())) {
                                        String detail = item.getDetail();
                                        if (detail != null && detail.contains("(") && detail.contains(")")) {
                                            signature = detail;
                                            sourceLabel = modPath + " (npm)";
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    int child = tree.nodeChild[declNodeId];
                    if (child > 0 && child < tree.nodeCount) {
                        int cType = tree.nodeType[child];
                        if (cType == JsSyntaxTree.N_FUNC_DECL || cType == JsSyntaxTree.N_ARROW_FUNC) {
                            parsedParamNames = extractParamNames(tree, child);
                            signature = String.join(", ", parsedParamNames);
                            sourceLabel = "Function";
                            docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[child]);
                        } else if (cType == JsSyntaxTree.N_CLASS_DECL) {
                            parsedParamNames = extractClassConstructorParams(tree, child, scopeTree, scopeId);
                            signature = String.join(", ", parsedParamNames);
                            sourceLabel = "Class constructor";
                            docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[child]);
                        }
                    }
                    if (docInfo == null) {
                        docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[declNodeId]);
                    }
                }
            }
        }

        // 2b. Check 'this.' and 'super.' method inside class
        if (signature == null && dotIdx >= 0 && (funcName.startsWith("this.") || funcName.startsWith("super."))) {
            int enclosingClass = findEnclosingClassNode(tree, activeOpenParen);
            if (enclosingClass > 0) {
                JsSyntaxTree targetTree = tree;
                String targetSource = text;
                String targetUri = doc != null ? doc.getUri() : null;
                boolean crossFileStart = false;
                int startClass = enclosingClass;
                if (funcName.startsWith("super.")) {
                    String superName = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[enclosingClass] : null;
                    startClass = (superName != null && !superName.isEmpty())
                            ? resolveClassNodeByName(superName, tree, scopeTree, scopeId, targetUri)
                            : -1;
                    if (startClass <= 0 && superName != null && !superName.isEmpty() && targetUri != null) {
                        ClassMethodHit impClass = resolveImportedClassNode(superName, tree, targetUri);
                        if (impClass != null) {
                            targetTree = impClass.tree;
                            startClass = impClass.methodNode;
                            targetSource = impClass.source;
                            crossFileStart = true;
                        }
                    }
                }
                if (startClass > 0) {
                    ClassMethodHit hit = resolveMethodInClassChain(
                            targetTree, startClass, baseIdentifier, scopeTree, scopeId,
                            targetUri, targetSource);
                    if (hit != null) {
                        parsedParamNames = extractParamNames(hit.tree, hit.methodNode);
                        signature = String.join(", ", parsedParamNames);
                        sourceLabel = (hit.isCrossFile || crossFileStart) ? "Cross-file method" : "Method";
                        docInfo = DocCommentParser.extractDoc(hit.source, hit.tree.nodeStart[hit.methodNode]);
                    }
                }
            }
        }

        // Check object literal member if receiver is in scope (e.g. mathUtils.add(|))
        if (signature == null && dotIdx >= 0) {
            String receiver = funcName.substring(0, dotIdx);
            int[] recResolved = scopeTree.lookupSymbol(receiver, scopeId);
            if (recResolved != null && recResolved[1] > 0 && recResolved[1] < tree.nodeCount) {
                int recNodeId = recResolved[1];
                int recType = tree.nodeType[recNodeId];
                int objNode = (recType == JsSyntaxTree.N_VAR_DECL) ? tree.nodeChild[recNodeId] : recNodeId;
                if (objNode > 0 && objNode < tree.nodeCount && tree.nodeType[objNode] == JsSyntaxTree.N_OBJECT_LITERAL) {
                    int mChild = tree.nodeChild[objNode];
                    int mGuard = 0;
                    while (mChild > 0 && mChild < tree.nodeCount && ++mGuard <= tree.nodeCount) {
                        if (baseIdentifier.equals(tree.nodeName[mChild])) {
                            int mType = tree.nodeType[mChild];
                            if (mType == JsSyntaxTree.N_METHOD) {
                                parsedParamNames = extractParamNames(tree, mChild);
                                signature = String.join(", ", parsedParamNames);
                                sourceLabel = "Method";
                                docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[mChild]);
                                break;
                            } else if (mType == JsSyntaxTree.N_PROPERTY) {
                                int propVal = tree.nodeChild[mChild];
                                if (propVal > 0 && propVal < tree.nodeCount) {
                                    int pvType = tree.nodeType[propVal];
                                    if (pvType == JsSyntaxTree.N_FUNC_DECL || pvType == JsSyntaxTree.N_ARROW_FUNC) {
                                        parsedParamNames = extractParamNames(tree, propVal);
                                        signature = String.join(", ", parsedParamNames);
                                        sourceLabel = "Method";
                                        docInfo = DocCommentParser.extractDoc(text, tree.nodeStart[mChild]);
                                        break;
                                    }
                                }
                            }
                        }
                        mChild = tree.nodeSibling[mChild];
                    }
                }
            }
        }

        // Check static/instance class method (e.g. Utils.replace(|), p.getName(|))
        if (signature == null && dotIdx >= 0 && !funcName.startsWith("this.") && !funcName.startsWith("super.")) {
            String receiver = funcName.substring(0, dotIdx);
            int[] recResolved = scopeTree.lookupSymbol(receiver, scopeId);
            if (recResolved != null && recResolved[1] > 0 && recResolved[1] < tree.nodeCount) {
                int rNode = recResolved[1];
                if (tree.nodeType[rNode] == JsSyntaxTree.N_CLASS_DECL) {
                    ClassMethodHit hit = resolveMethodInClassChain(
                            tree, rNode, baseIdentifier, scopeTree, scopeId,
                            doc != null ? doc.getUri() : null, text);
                    if (hit != null) {
                        parsedParamNames = extractParamNames(hit.tree, hit.methodNode);
                        signature = String.join(", ", parsedParamNames);
                        sourceLabel = hit.isCrossFile ? "Cross-file method" : "Method";
                        docInfo = DocCommentParser.extractDoc(hit.source, hit.tree.nodeStart[hit.methodNode]);
                    }
                } else if (doc != null && doc.getUri() != null) {
                    ClassMethodHit impClass = resolveImportedClassNode(receiver, tree, doc.getUri());
                    if (impClass != null) {
                        ClassMethodHit hit = resolveMethodInClassChain(
                                impClass.tree, impClass.methodNode, baseIdentifier, null, 0,
                                doc.getUri(), impClass.source);
                        if (hit != null) {
                            parsedParamNames = extractParamNames(hit.tree, hit.methodNode);
                            signature = String.join(", ", parsedParamNames);
                            sourceLabel = "Cross-file method";
                            docInfo = DocCommentParser.extractDoc(hit.source, hit.tree.nodeStart[hit.methodNode]);
                        }
                    }
                }
            }
            if (signature == null) {
                File currentFile = new File(doc.getUri());
                JsSemanticLinter.ResolvedMethod rm =
                        JsSemanticLinter.resolveInstanceMethod(
                                receiver, baseIdentifier, activeOpenParen, currentFile, text, tree, scopeTree, WorkspaceIndex.getInstance());
                if (rm != null) {
                    parsedParamNames = extractParamNames(rm.tree, rm.methodNode);
                    signature = String.join(", ", parsedParamNames);
                    sourceLabel = rm.isCrossFile ? "Cross-file method" : "Method";
                }
            }
        }

        // Check npm dependency package member methods (e.g. axios.get(|), lodash.debounce(|))
        if (signature == null && dotIdx >= 0 && !funcName.startsWith("this.")) {
            String receiver = funcName.substring(0, dotIdx);
            String modPath = null;
            int[] recResolved = scopeTree.lookupSymbol(receiver, scopeId);
            if (recResolved != null && recResolved[1] > 0 && recResolved[1] < tree.nodeCount) {
                int recNodeId = recResolved[1];
                String typeAnn = tree.nodeTypeAnn[recNodeId];
                if (typeAnn != null) {
                    if (typeAnn.startsWith("@IMPORT:")) {
                        int colon = typeAnn.indexOf(':', 8);
                        if (colon != -1) modPath = typeAnn.substring(8, colon);
                    } else if (typeAnn.startsWith("@REQUIRE:")) {
                        modPath = typeAnn.substring(9);
                    } else if (typeAnn.startsWith("@REQUIRE_PROP:")) {
                        int colon = typeAnn.indexOf(':', 14);
                        if (colon != -1) modPath = typeAnn.substring(14, colon);
                    }
                }
            }
            WorkspaceIndex symIndex = WorkspaceIndex.getInstance();
            File currentFile = new File(doc.getUri());
            if (modPath == null) {
                symIndex.ensureDependencyLoaded(currentFile, receiver);
                if (symIndex.getDependencyMembers().containsKey(receiver) || symIndex.getDependencyExports().containsKey(receiver)) {
                    modPath = receiver;
                }
            }
            if (modPath != null) {
                symIndex.ensureDependencyLoaded(currentFile, modPath);
                List<CompletionItem> pkgMembers = symIndex.getDependencyMembers().get(modPath);
                if (pkgMembers == null || pkgMembers.isEmpty()) {
                    pkgMembers = symIndex.getDependencyExports().get(modPath);
                }
                if (pkgMembers != null) {
                    for (CompletionItem item : pkgMembers) {
                        if (baseIdentifier.equals(item.getLabel())) {
                            String sig = resolveDependencySignature(item);
                            if (sig != null) {
                                signature = sig;
                                sourceLabel = modPath + "." + baseIdentifier + " (npm)";
                                break;
                            }
                        }
                    }
                }
            }
        }

        // Check built-in signatures from standard library
        if (signature == null) {
            String receiverType = null;
            if (dotIdx >= 0) {
                String receiver = funcName.substring(0, dotIdx);
                int[] recResolved = scopeTree.lookupSymbol(receiver, scopeId);
                if (recResolved != null && recResolved[1] > 0 && recResolved[1] < tree.nodeCount) {
                    int recNode = recResolved[1];
                    receiverType = tree.nodeTypeAnn != null ? tree.nodeTypeAnn[recNode] : null;
                    if ((receiverType == null || receiverType.isEmpty())
                            && (tree.nodeType[recNode] == JsSyntaxTree.N_CLASS_DECL
                            || tree.nodeType[recNode] == JsSyntaxTree.N_OBJECT_LITERAL
                            || tree.nodeType[recNode] == JsSyntaxTree.N_FUNC_DECL)) {
                        receiverType = "__USER_TYPE__";
                    }
                } else {
                    if ("str".equalsIgnoreCase(receiver) || receiver.endsWith("Str") || receiver.endsWith("String") || receiver.startsWith("str")) {
                        receiverType = "String";
                    } else if ("arr".equalsIgnoreCase(receiver) || receiver.endsWith("Arr") || receiver.endsWith("Array") || receiver.startsWith("arr")) {
                        receiverType = "Array";
                    }
                }
            }

            JsStandardLibrary.SignatureInfo builtin = JsStandardLibrary.getBuiltinSignature(funcName, receiverType);
            if (builtin != null) {
                String paramsStr = String.join(", ", builtin.parameters);
                String displayLabel = baseIdentifier + "(" + paramsStr + ")";

                List<ParameterInformation> paramInfoList = new ArrayList<>();
                for (String p : builtin.parameters) {
                    paramInfoList.add(new ParameterInformation(p));
                }

                SignatureInformation sig = new SignatureInformation(
                        displayLabel,
                        builtin.doc != null && !builtin.doc.isEmpty() ? builtin.doc : "Built-in method",
                        paramInfoList
                );
                return new SignatureHelp(Collections.singletonList(sig), 0, argIndex, activeOpenParen);
            }
        }

        // Fallback to WorkspaceIndex definitions for cross-file and project symbols
        if (signature == null) {
            WorkspaceIndex index = WorkspaceIndex.getInstance();
            List<LspLocation> defs = index.findDefinitions(baseIdentifier);
            SymbolEntry targetEntry = null;

            for (LspLocation loc : defs) {
                List<SymbolEntry> entries = index.getFileSymbols(loc.uri);
                if (entries == null) continue;
                for (SymbolEntry entry : entries) {
                    if (entry.name.equals(baseIdentifier) &&
                            (entry.kind == SymbolEntry.KIND_FUNCTION ||
                                    entry.kind == SymbolEntry.KIND_METHOD ||
                                    entry.kind == SymbolEntry.KIND_CLASS)) {
                        targetEntry = entry;
                        break;
                    }
                }
                if (targetEntry != null) break;
            }

            if (targetEntry != null) {
                if (targetEntry.detail != null) {
                    signature = targetEntry.detail;
                } else if (targetEntry.kind == SymbolEntry.KIND_CLASS) {
                    signature = "";
                }
                boolean isSameFile = (doc.getUri().equals(targetEntry.uri) || new File(doc.getUri()).equals(new File(targetEntry.uri)));
                if (isSameFile) {
                    if (targetEntry.kind == SymbolEntry.KIND_CLASS) {
                        sourceLabel = "Class constructor";
                    } else if (targetEntry.kind == SymbolEntry.KIND_METHOD) {
                        sourceLabel = "Method";
                    } else {
                        sourceLabel = "Local function";
                    }
                } else {
                    if (targetEntry.kind == SymbolEntry.KIND_CLASS) {
                        sourceLabel = "Cross-file class";
                    } else if (targetEntry.kind == SymbolEntry.KIND_METHOD) {
                        sourceLabel = "Cross-file method";
                    } else {
                        sourceLabel = "Cross-file function";
                    }
                }
                if (docInfo == null && targetEntry.uri != null) {
                    WorkspaceIndex pIndex = WorkspaceIndex.getInstance();
                    if (pIndex != null) {
                        ParseResult defPr = JsCstSupport.getOrParseJsFile(pIndex, new File(targetEntry.uri));
                        if (defPr != null && defPr.tree != null && defPr.source != null) {
                            for (int k = 1; k < defPr.tree.nodeCount; k++) {
                                if (baseIdentifier.equals(defPr.tree.nodeName[k])) {
                                    docInfo = DocCommentParser.extractDoc(defPr.source, defPr.tree.nodeStart[k]);
                                    if (docInfo != null) break;
                                }
                            }
                        }
                    }
                }
            }
        }

        if (signature == null) {
            return null;
        }

        String docText = (docInfo != null && !docInfo.description.isEmpty())
                ? docInfo.description
                : sourceLabel;

        String displayLabel;
        List<ParameterInformation> paramInfoList = new ArrayList<>();

        if (parsedParamNames != null) {
            displayLabel = baseIdentifier + "(" + signature.trim().replaceAll("\\s+", " ") + ")";
            for (String arg : parsedParamNames) {
                String pDoc = (docInfo != null) ? docInfo.paramDocs.get(arg) : null;
                if (pDoc == null && docInfo != null && docInfo.paramTypes.containsKey(arg)) {
                    pDoc = "Type: " + docInfo.paramTypes.get(arg);
                }
                paramInfoList.add(new ParameterInformation(arg, pDoc));
            }
        } else if (signature.trim().startsWith("(")) {
            String trimmedSig = signature.trim();
            int closeParen = -1;
            int pDepth = 0;
            for (int i = 0; i < trimmedSig.length(); i++) {
                char c = trimmedSig.charAt(i);
                if (c == '(') pDepth++;
                else if (c == ')') {
                    pDepth--;
                    if (pDepth == 0) {
                        closeParen = i;
                        break;
                    }
                }
            }
            String insideParams;
            String returnTypeSuffix = "";
            if (closeParen != -1) {
                insideParams = trimmedSig.substring(1, closeParen).trim();
                returnTypeSuffix = trimmedSig.substring(closeParen + 1).trim();
            } else {
                insideParams = trimmedSig.substring(1).trim();
            }
            displayLabel = baseIdentifier + "(" + insideParams.replaceAll("\\s+", " ") + ")" + (returnTypeSuffix.isEmpty() ? "" : " " + returnTypeSuffix);
            List<String> paramList = splitParameters(insideParams);
            for (String arg : paramList) {
                String pDoc = (docInfo != null) ? docInfo.paramDocs.get(arg) : null;
                paramInfoList.add(new ParameterInformation(arg, pDoc));
            }
        } else if (!signature.trim().isEmpty()) {
            displayLabel = baseIdentifier + "(" + signature.trim().replaceAll("\\s+", " ") + ")";
            List<String> paramList = splitParameters(signature.trim());
            for (String arg : paramList) {
                String pDoc = (docInfo != null) ? docInfo.paramDocs.get(arg) : null;
                if (pDoc == null && docInfo != null && docInfo.paramTypes.containsKey(arg)) {
                    pDoc = "Type: " + docInfo.paramTypes.get(arg);
                }
                paramInfoList.add(new ParameterInformation(arg, pDoc));
            }
        } else {
            displayLabel = baseIdentifier + "()";
        }

        SignatureInformation sig = new SignatureInformation(
                displayLabel,
                docText,
                paramInfoList
        );

        return new SignatureHelp(Collections.singletonList(sig), 0, argIndex, activeOpenParen);
    }

    public static List<String> splitParameters(String paramsStr) {
        List<String> result = new ArrayList<>();
        if (paramsStr == null || paramsStr.trim().isEmpty()) {
            return result;
        }
        int depth = 0;
        int start = 0;
        for (int i = 0; i < paramsStr.length(); i++) {
            char c = paramsStr.charAt(i);
            if (c == '(' || c == '<' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '>' || c == '}' || c == ']') {
                if (depth > 0) depth--;
            } else if (c == ',' && depth == 0) {
                String p = paramsStr.substring(start, i).trim();
                if (!p.isEmpty()) result.add(p);
                start = i + 1;
            }
        }
        if (start < paramsStr.length()) {
            String p = paramsStr.substring(start).trim();
            if (!p.isEmpty()) result.add(p);
        }
        return result;
    }

    private static List<SignatureInformation> collectFunctionOverloads(
            String text,
            JsSyntaxTree tree,
            ScopeTree scopeTree,
            int declScopeId,
            String funcName) {
        if (tree == null || funcName == null || funcName.isEmpty()) {
            return Collections.emptyList();
        }
        List<Integer> sigOnlyNodes = new ArrayList<>();
        List<Integer> allNodes = new ArrayList<>();
        int[] tuples = scopeTree != null ? scopeTree.symbols.get(funcName) : null;
        if (tuples != null) {
            for (int i = 0; i + 2 < tuples.length; i += 3) {
                int symScope = tuples[i];
                int n = tuples[i + 1];
                int kind = tuples[i + 2];
                if (symScope == declScopeId && kind == JsSyntaxTree.N_FUNC_DECL && n > 0 && n < tree.nodeCount) {
                    allNodes.add(n);
                    if (!hasBlockChild(tree, n)) {
                        sigOnlyNodes.add(n);
                    }
                }
            }
        }
        // When >= 2 TypeScript overload signatures exist, expose those public overload headers.
        List<Integer> targetNodes = sigOnlyNodes.size() >= 2 ? sigOnlyNodes : allNodes;
        if (targetNodes.size() <= 1) {
            return Collections.emptyList();
        }
        List<SignatureInformation> result = new ArrayList<>(targetNodes.size());
        for (int declNode : targetNodes) {
            result.add(buildLocalFunctionSignature(text, tree, declNode, funcName));
        }
        return result;
    }

    private static boolean hasBlockChild(JsSyntaxTree tree, int nodeId) {
        int child = tree.nodeChild[nodeId];
        int guard = 0;
        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_BLOCK) {
                return true;
            }
            child = tree.nodeSibling[child];
        }
        return false;
    }

    private static SignatureInformation buildLocalFunctionSignature(
            String text,
            JsSyntaxTree tree,
            int declNode,
            String funcName) {
        DocCommentParser.DocCommentInfo overloadDoc = DocCommentParser.extractDoc(text, tree.nodeStart[declNode]);
        List<String> paramLabels = new ArrayList<>();
        List<ParameterInformation> paramInfos = new ArrayList<>();
        int pChild = tree.nodeChild[declNode];
        int pLoop = 0;
        while (pChild > 0 && pChild < tree.nodeCount && ++pLoop <= tree.nodeCount) {
            if (tree.nodeType[pChild] == JsSyntaxTree.N_PARAM) {
                String pName = tree.nodeName[pChild] != null ? tree.nodeName[pChild] : "arg";
                String pType = normalizeTypeAnnotation(tree.nodeTypeAnn[pChild]);
                String pDisplay = pType != null ? (pName + ": " + pType) : pName;
                paramLabels.add(pDisplay);
                String pDoc = (overloadDoc != null) ? overloadDoc.paramDocs.get(pName) : null;
                if (pDoc == null && overloadDoc != null && overloadDoc.paramTypes.containsKey(pName)) {
                    pDoc = "Type: " + overloadDoc.paramTypes.get(pName);
                }
                paramInfos.add(new ParameterInformation(pDisplay, pDoc));
            }
            pChild = tree.nodeSibling[pChild];
        }
        String retType = normalizeTypeAnnotation(tree.nodeTypeAnn[declNode]);
        StringBuilder label = new StringBuilder(funcName).append('(').append(String.join(", ", paramLabels)).append(')');
        if (retType != null) {
            label.append(": ").append(retType);
        }
        String docText = (overloadDoc != null && !overloadDoc.description.isEmpty())
                ? overloadDoc.description
                : "Local function";
        return new SignatureInformation(label.toString(), docText, paramInfos);
    }

    @Nullable
    private static String normalizeTypeAnnotation(@Nullable String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.startsWith(":")) {
            t = t.substring(1).trim();
        }
        return t.isEmpty() ? null : t;
    }

    private static List<String> extractParamNames(JsSyntaxTree tree, int funcNode) {
        List<String> list = new ArrayList<>();
        if (tree == null || funcNode <= 0 || funcNode >= tree.nodeCount) return list;
        int pChild = tree.nodeChild[funcNode];
        int pLoop = 0;
        while (pChild > 0 && pChild < tree.nodeCount && ++pLoop <= tree.nodeCount) {
            if (tree.nodeType[pChild] == JsSyntaxTree.N_PARAM) {
                list.add(tree.nodeName[pChild] != null ? tree.nodeName[pChild] : "arg");
            }
            pChild = tree.nodeSibling[pChild];
        }
        return list;
    }

    private static List<String> extractClassConstructorParams(JsSyntaxTree tree, int classNodeId, com.cocode.vcode.ide.core.language.js.ScopeTree scopeTree, int scopeId) {
        if (tree == null || classNodeId <= 0 || classNodeId >= tree.nodeCount)
            return Collections.emptyList();
        int child = tree.nodeChild[classNodeId];
        int guard = 0;
        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
            if (tree.nodeType[child] == JsSyntaxTree.N_METHOD && "constructor".equals(tree.nodeName[child])) {
                return extractParamNames(tree, child);
            }
            child = tree.nodeSibling[child];
        }
        // Check superclass
        String superName = tree.nodeTypeAnn[classNodeId];
        if (superName != null && !superName.isEmpty()) {
            if (scopeTree != null) {
                int[] superResolved = scopeTree.lookupSymbol(superName, scopeId);
                if (superResolved != null && superResolved[1] > 0 && superResolved[1] < tree.nodeCount) {
                    if (tree.nodeType[superResolved[1]] == JsSyntaxTree.N_CLASS_DECL) {
                        return extractClassConstructorParams(tree, superResolved[1], scopeTree, scopeId);
                    }
                }
            }
            JsStandardLibrary.SignatureInfo builtinSuper = JsStandardLibrary.getBuiltinSignature(superName, null);
            if (builtinSuper != null && builtinSuper.parameters != null) {
                return builtinSuper.parameters;
            }
        }
        return Collections.emptyList();
    }

    static int findEnclosingClassNode(JsSyntaxTree tree, int offset) {
        if (tree == null || tree.nodeCount <= 1) return 0;
        int bestClass = 0;
        int minLen = Integer.MAX_VALUE;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL) {
                if (offset >= tree.nodeStart[i] && offset <= tree.nodeEnd[i]) {
                    int len = tree.nodeEnd[i] - tree.nodeStart[i];
                    if (len < minLen) {
                        minLen = len;
                        bestClass = i;
                    }
                }
            }
        }
        return bestClass;
    }

    private static int findOpenParenForCall(String text, JsSyntaxTree tree, int node) {
        String name = tree.nodeName[node];
        int start = tree.nodeStart[node];
        int searchFrom = (name != null && !name.isEmpty()) ? start + name.length() : start;
        int depth = 0;
        for (int i = searchFrom; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '<') depth++;
            else if (c == '>') {
                if (depth > 0) depth--;
            } else if (c == '(' && depth == 0) return i;
            else if (depth == 0 && !Character.isWhitespace(c) && c != '\n' && c != '\r') break;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') return i;
            if (c == ';' || c == '{' || c == '}') break;
        }
        return -1;
    }

    public static boolean isCursorInsideCall(String text, int openParen, int offset) {
        if (offset <= openParen || openParen < 0 || openParen >= text.length()) return false;
        int closeParen = findMatchingParen(text, openParen);
        if (closeParen >= 0) {
            return offset <= closeParen;
        }
        // Unclosed call: ensure no statement boundary ';' or block '}' at depth 0 between openParen and offset
        int depth = 0;
        int tplDepth = 0;
        int[] tplBraceStack = new int[32];
        boolean inSingle = false, inDouble = false;
        for (int i = openParen + 1; i < offset && i < text.length(); i++) {
            char c = text.charAt(i);
            char prev = (i > openParen + 1) ? text.charAt(i - 1) : 0;
            if (inSingle) {
                if (c == '\'' && prev != '\\') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '"' && prev != '\\') inDouble = false;
                continue;
            }

            boolean inTplText = (tplDepth > 0 && tplBraceStack[tplDepth - 1] == -1);
            if (inTplText) {
                if (c == '`' && prev != '\\') {
                    tplDepth--;
                    continue;
                }
                if (c == '$' && i + 1 < text.length() && text.charAt(i + 1) == '{') {
                    tplBraceStack[tplDepth - 1] = 1;
                    i++;
                    continue;
                }
                continue;
            }

            if (c == '\'') { inSingle = true; continue; }
            if (c == '"') { inDouble = true; continue; }
            if (c == '`') {
                if (tplDepth < tplBraceStack.length) {
                    tplBraceStack[tplDepth++] = -1;
                }
                continue;
            }
            if (tplDepth > 0 && tplBraceStack[tplDepth - 1] > 0) {
                if (c == '{') {
                    tplBraceStack[tplDepth - 1]++;
                } else if (c == '}') {
                    tplBraceStack[tplDepth - 1]--;
                    if (tplBraceStack[tplDepth - 1] == 0) {
                        tplBraceStack[tplDepth - 1] = -1;
                        continue;
                    }
                }
            }

            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') {
                if (depth > 0) depth--;
                else return false;
            } else if (c == ';' && depth == 0 && tplDepth == 0) {
                return false;
            }
        }
        return true;
    }

    public static int findInnermostUnclosedParen(String text, int offset) {
        CallFrame frame = findInnermostCall(text, offset);
        return frame != null ? frame.openParen : -1;
    }

    public static String extractFunctionNameBeforeParen(String text, int openParen) {
        int end = openParen - 1;
        while (end >= 0 && Character.isWhitespace(text.charAt(end))) end--;
        if (end < 0) return null;

        // Skip generic type arguments e.g. func<T, U>( or new Map<string, number>(
        if (text.charAt(end) == '>') {
            int gDepth = 0;
            int gIdx = end;
            while (gIdx >= 0) {
                char gc = text.charAt(gIdx);
                if (gc == '>') gDepth++;
                else if (gc == '<') {
                    gDepth--;
                    if (gDepth == 0) {
                        end = gIdx - 1;
                        while (end >= 0 && Character.isWhitespace(text.charAt(end))) end--;
                        break;
                    }
                } else if (gc == ';' || gc == '{' || gc == '}') {
                    break;
                }
                gIdx--;
            }
        }
        if (end < 0) return null;

        int start = end;
        while (start >= 0) {
            char c = text.charAt(start);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '.') {
                start--;
            } else if (Character.isWhitespace(c) || c == '/') {
                int prev = com.cocode.vcode.ide.core.language.js.JsAutoCompleteEngine.skipWhitespaceAndCommentsBack(text, start);
                int next = start + 1;
                while (next <= end && Character.isWhitespace(text.charAt(next))) {
                    next++;
                }
                boolean precededByDot = (prev >= 0 && (text.charAt(prev) == '.' || (text.charAt(prev) == '?' && prev > 0 && text.charAt(prev - 1) == '.')));
                boolean followedByDot = (next <= end && (text.charAt(next) == '.' || (text.charAt(next) == '?' && next + 1 <= end && text.charAt(next + 1) == '.')));
                if (precededByDot || followedByDot) {
                    start = prev;
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        String candidate = text.substring(start + 1, end + 1).trim();
        // Normalize whitespace and comments around dots in multiline chains (e.g. "result\n    .toFixed" -> "result.toFixed")
        if (candidate.contains(".") && (candidate.contains("\n") || candidate.contains(" ") || candidate.contains("\t") || candidate.contains("/"))) {
            StringBuilder sb = new StringBuilder(candidate.length());
            boolean inLineComment = false;
            boolean inBlockComment = false;
            for (int k = 0; k < candidate.length(); k++) {
                char ch = candidate.charAt(k);
                if (inLineComment) {
                    if (ch == '\n') inLineComment = false;
                    continue;
                }
                if (inBlockComment) {
                    if (ch == '*' && k + 1 < candidate.length() && candidate.charAt(k + 1) == '/') {
                        inBlockComment = false;
                        k++;
                    }
                    continue;
                }
                if (ch == '/' && k + 1 < candidate.length() && candidate.charAt(k + 1) == '/') {
                    inLineComment = true;
                    k++;
                    continue;
                }
                if (ch == '/' && k + 1 < candidate.length() && candidate.charAt(k + 1) == '*') {
                    inBlockComment = true;
                    k++;
                    continue;
                }
                if (!Character.isWhitespace(ch)) {
                    sb.append(ch);
                }
            }
            candidate = sb.toString();
        }
        while (candidate.startsWith(".")) {
            candidate = candidate.substring(1).trim();
        }
        if (candidate.startsWith("new ")) {
            candidate = candidate.substring(4).trim();
        }

        // Non-callable language statements that take parens
        if ("if".equals(candidate) || "for".equals(candidate) || "while".equals(candidate)
                || "switch".equals(candidate) || "catch".equals(candidate) || "with".equals(candidate)) {
            return null;
        }

        return candidate.isEmpty() ? null : candidate;
    }

    /**
     * Result of scanning backward from the cursor to find the active call's opening parenthesis
     * and zero-based active parameter index.
     */
    public static final class BackwardCallScan {
        public final int openParen;
        public final int activeParameterIndex;

        public BackwardCallScan(int openParen, int activeParameterIndex) {
            this.openParen = openParen;
            this.activeParameterIndex = activeParameterIndex;
        }
    }

    /**
     * Scans backward from {@code cursorOffset} to locate the enclosing function call's opening
     * parenthesis and count depth-zero commas, skipping characters inside string literals
     * ({@code '...'}, {@code "..."}, {@code `...`}) and comments ({@code //...}, {@code /*...*&#47;}).
     */
    public static BackwardCallScan scanBackwardFromCursor(String text, int cursorOffset) {
        if (text == null || cursorOffset <= 0 || cursorOffset > text.length()) {
            return null;
        }
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        int commaCount = 0;
        int i = cursorOffset - 1;
        int cachedLineStart = -2;
        int cachedLineCommentStart = -1;

        while (i >= 0) {
            int lineStart = findLineStart(text, i);
            if (lineStart != cachedLineStart) {
                cachedLineStart = lineStart;
                cachedLineCommentStart = findLineCommentStartOnLine(text, lineStart, i);
            }
            if (cachedLineCommentStart >= 0 && i >= cachedLineCommentStart) {
                i = cachedLineCommentStart - 1;
                continue;
            }

            char c = text.charAt(i);

            // Skip block comments /* ... */ when encountering closing */ backward.
            if (c == '/' && i > 0 && text.charAt(i - 1) == '*') {
                int blockOpen = findBlockCommentStartBackward(text, i - 2);
                if (blockOpen < 0) {
                    return null;
                }
                i = blockOpen - 1;
                continue;
            }

            // Skip single- and double-quoted string literals ('...' and "...") when at an unescaped closing quote.
            if ((c == '\'' || c == '"') && isUnescapedQuote(text, i)) {
                int openingQuote = findMatchingSingleLineQuoteOpen(text, lineStart, i, c);
                if (openingQuote >= 0) {
                    i = openingQuote - 1;
                    continue;
                }
                i--;
                continue;
            }

            // Skip template literals (`...`) when at an unescaped closing backtick.
            if (c == '`' && isUnescapedQuote(text, i)) {
                int openingBacktick = findMatchingTemplateOpenBackward(text, i);
                if (openingBacktick >= 0) {
                    i = openingBacktick - 1;
                    continue;
                }
                i--;
                continue;
            }

            if (c == '>' && i > 0 && text.charAt(i - 1) != '=' && text.charAt(i - 1) != '>') {
                int ltIdx = findMatchingGenericOpenBackward(text, i);
                if (ltIdx >= 0) {
                    i = ltIdx - 1;
                    continue;
                }
            }

            if (c == ')') {
                parenDepth++;
            } else if (c == '(') {
                if (parenDepth == 0) {
                    if (bracketDepth == 0 && braceDepth == 0) {
                        String candidate = extractFunctionNameBeforeParen(text, i);
                        if (candidate != null && !candidate.isEmpty()) {
                            return new BackwardCallScan(i, commaCount);
                        }
                        // Parenthesized grouping expression rather than a function call; reset inner commas and keep scanning.
                        commaCount = 0;
                    }
                } else {
                    parenDepth--;
                }
            } else if (c == ']') {
                bracketDepth++;
            } else if (c == '[') {
                if (bracketDepth > 0) {
                    bracketDepth--;
                }
            } else if (c == '}') {
                braceDepth++;
            } else if (c == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                } else if (parenDepth == 0 && bracketDepth == 0) {
                    return null;
                }
            } else if (c == ';' && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                return null;
            } else if (c == ',' && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                commaCount++;
            }

            i--;
        }
        return null;
    }

    private static int findMatchingGenericOpenBackward(String text, int gtOffset) {
        int depth = 1;
        int parenDepth = 0;
        int idx = gtOffset - 1;
        while (idx >= 0) {
            char ch = text.charAt(idx);
            if (ch == ')') parenDepth++;
            else if (ch == '(') {
                if (parenDepth > 0) parenDepth--;
                else return -1;
            } else if (ch == ';' || ch == '{' || ch == '}' || ch == '=') {
                return -1;
            } else if (parenDepth == 0) {
                if (ch == '>') depth++;
                else if (ch == '<') {
                    depth--;
                    if (depth == 0) {
                        int prev = idx - 1;
                        while (prev >= 0 && Character.isWhitespace(text.charAt(prev))) prev--;
                        if (prev >= 0) {
                            char pc = text.charAt(prev);
                            if (Character.isLetterOrDigit(pc) || pc == '_' || pc == '$') {
                                return idx;
                            }
                        }
                        return -1;
                    }
                }
            }
            idx--;
        }
        return -1;
    }

    public static int computeArgIndex(String text, int openParenOffset, int cursorOffset) {
        if (text == null || openParenOffset < 0 || cursorOffset <= openParenOffset) {
            return 0;
        }
        int limit = Math.min(cursorOffset, text.length());
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        int commaCount = 0;
        int i = limit - 1;
        int cachedLineStart = -2;
        int cachedLineCommentStart = -1;

        while (i > openParenOffset) {
            int lineStart = findLineStart(text, i);
            if (lineStart != cachedLineStart) {
                cachedLineStart = lineStart;
                cachedLineCommentStart = findLineCommentStartOnLine(text, lineStart, i);
            }
            if (cachedLineCommentStart >= 0 && i >= cachedLineCommentStart) {
                i = cachedLineCommentStart - 1;
                continue;
            }

            char c = text.charAt(i);

            if (c == '/' && i - 1 > openParenOffset && text.charAt(i - 1) == '*') {
                int blockOpen = findBlockCommentStartBackward(text, i - 2);
                if (blockOpen <= openParenOffset) {
                    break;
                }
                i = blockOpen - 1;
                continue;
            }

            if ((c == '\'' || c == '"') && isUnescapedQuote(text, i)) {
                int openingQuote = findMatchingSingleLineQuoteOpen(text, Math.max(lineStart, openParenOffset + 1), i, c);
                if (openingQuote > openParenOffset) {
                    i = openingQuote - 1;
                    continue;
                }
                i--;
                continue;
            }

            if (c == '`' && isUnescapedQuote(text, i)) {
                int openingBacktick = findMatchingTemplateOpenBackward(text, i);
                if (openingBacktick > openParenOffset) {
                    i = openingBacktick - 1;
                    continue;
                }
                i--;
                continue;
            }

            if (c == '>' && i > 0 && text.charAt(i - 1) != '=' && text.charAt(i - 1) != '>') {
                int ltIdx = findMatchingGenericOpenBackward(text, i);
                if (ltIdx >= 0) {
                    i = ltIdx - 1;
                    continue;
                }
            }

            if (c == ')') {
                parenDepth++;
            } else if (c == '(') {
                if (parenDepth > 0) {
                    parenDepth--;
                }
            } else if (c == ']') {
                bracketDepth++;
            } else if (c == '[') {
                if (bracketDepth > 0) {
                    bracketDepth--;
                }
            } else if (c == '}') {
                braceDepth++;
            } else if (c == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                }
            } else if (c == ',' && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                commaCount++;
            }

            i--;
        }
        return commaCount;
    }

    private static int findLineStart(String text, int offset) {
        int p = Math.min(offset, text.length() - 1);
        while (p >= 0 && text.charAt(p) != '\n') {
            p--;
        }
        return p + 1;
    }

    private static boolean isUnescapedQuote(String text, int quoteOffset) {
        int backslashes = 0;
        int k = quoteOffset - 1;
        while (k >= 0 && text.charAt(k) == '\\') {
            backslashes++;
            k--;
        }
        return (backslashes & 1) == 0;
    }

    private static int findBlockCommentStartBackward(String text, int searchFrom) {
        for (int k = searchFrom; k >= 1; k--) {
            if (text.charAt(k) == '*' && text.charAt(k - 1) == '/') {
                return k - 1;
            }
        }
        return -1;
    }

    private static int findLineCommentStartOnLine(String text, int lineStart, int maxOffset) {
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        boolean inBlock = false;
        int limit = Math.min(maxOffset, text.length() - 1);
        for (int k = lineStart; k <= limit; k++) {
            char ch = text.charAt(k);
            if (inBlock) {
                if (ch == '*' && k + 1 <= limit && text.charAt(k + 1) == '/') {
                    inBlock = false;
                    k++;
                }
                continue;
            }
            if (inSingle) {
                if (ch == '\\') {
                    k++;
                } else if (ch == '\'') {
                    inSingle = false;
                }
                continue;
            }
            if (inDouble) {
                if (ch == '\\') {
                    k++;
                } else if (ch == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inBacktick) {
                if (ch == '\\') {
                    k++;
                } else if (ch == '`') {
                    inBacktick = false;
                }
                continue;
            }
            if (ch == '\'') {
                inSingle = true;
            } else if (ch == '"') {
                inDouble = true;
            } else if (ch == '`') {
                inBacktick = true;
            } else if (ch == '/' && k + 1 < text.length()) {
                char next = text.charAt(k + 1);
                if (next == '*') {
                    inBlock = true;
                    k++;
                } else if (next == '/') {
                    if (!closesMultiLineBlockCommentLaterOnLine(text, k + 2)) {
                        return k;
                    }
                }
            }
        }
        return -1;
    }

    private static boolean closesMultiLineBlockCommentLaterOnLine(String text, int from) {
        for (int k = from; k < text.length(); k++) {
            char ch = text.charAt(k);
            if (ch == '\n' || ch == '\r') {
                return false;
            }
            if (ch == '/' && k + 1 < text.length() && text.charAt(k + 1) == '*') {
                return false;
            }
            if (ch == '*' && k + 1 < text.length() && text.charAt(k + 1) == '/') {
                return true;
            }
        }
        return false;
    }

    private static int findMatchingSingleLineQuoteOpen(String text, int lineStart, int closeQuoteOffset, char quoteChar) {
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBlock = false;
        int singleStart = -1;
        int doubleStart = -1;
        for (int k = lineStart; k <= closeQuoteOffset; k++) {
            char ch = text.charAt(k);
            if (inBlock) {
                if (ch == '*' && k + 1 <= closeQuoteOffset && text.charAt(k + 1) == '/') {
                    inBlock = false;
                    k++;
                }
                continue;
            }
            if (inSingle) {
                if (ch == '\\') {
                    k++;
                } else if (ch == '\'') {
                    if (k == closeQuoteOffset && quoteChar == '\'') {
                        return singleStart;
                    }
                    inSingle = false;
                    singleStart = -1;
                }
                continue;
            }
            if (inDouble) {
                if (ch == '\\') {
                    k++;
                } else if (ch == '"') {
                    if (k == closeQuoteOffset && quoteChar == '"') {
                        return doubleStart;
                    }
                    inDouble = false;
                    doubleStart = -1;
                }
                continue;
            }
            if (ch == '/' && k + 1 <= closeQuoteOffset && text.charAt(k + 1) == '*') {
                inBlock = true;
                k++;
            } else if (ch == '\'') {
                inSingle = true;
                singleStart = k;
            } else if (ch == '"') {
                inDouble = true;
                doubleStart = k;
            }
        }
        return -1;
    }

    private static int findMatchingTemplateOpenBackward(String text, int closeBacktickOffset) {
        // Verify backtick parity from the start of the document so an unclosed opening backtick
        // does not falsely pair with an earlier closed template literal.
        int tickCount = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;
        for (int k = 0; k <= closeBacktickOffset; k++) {
            char ch = text.charAt(k);
            if (inLineComment) {
                if (ch == '\n') {
                    inLineComment = false;
                }
                continue;
            }
            if (inBlockComment) {
                if (ch == '*' && k + 1 <= closeBacktickOffset && text.charAt(k + 1) == '/') {
                    inBlockComment = false;
                    k++;
                }
                continue;
            }
            if (inSingle) {
                if (ch == '\\') {
                    k++;
                } else if (ch == '\'') {
                    inSingle = false;
                }
                continue;
            }
            if (inDouble) {
                if (ch == '\\') {
                    k++;
                } else if (ch == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (ch == '/' && k + 1 <= closeBacktickOffset) {
                char next = text.charAt(k + 1);
                if (next == '/') {
                    inLineComment = true;
                    k++;
                    continue;
                }
                if (next == '*') {
                    inBlockComment = true;
                    k++;
                    continue;
                }
            }
            if (ch == '\'') {
                inSingle = true;
            } else if (ch == '"') {
                inDouble = true;
            } else if (ch == '`') {
                tickCount++;
            }
        }
        if ((tickCount & 1) != 0) {
            return -1;
        }

        int braceDepth = 0;
        for (int k = closeBacktickOffset - 1; k >= 0; k--) {
            char ch = text.charAt(k);
            if (ch == '/' && k > 0 && text.charAt(k - 1) == '*') {
                int blockOpen = findBlockCommentStartBackward(text, k - 2);
                if (blockOpen < 0) {
                    return -1;
                }
                k = blockOpen;
                continue;
            }
            if (ch == '}') {
                braceDepth++;
            } else if (ch == '{') {
                if (braceDepth > 0) {
                    braceDepth--;
                }
            } else if (ch == '`' && braceDepth == 0 && isUnescapedQuote(text, k)) {
                return k;
            }
        }
        return -1;
    }

    public static int findMatchingParen(String text, int openParenOffset) {
        if (text == null || openParenOffset < 0 || openParenOffset >= text.length()) return -1;
        int depth = 0;
        int tplDepth = 0;
        int[] tplBraceStack = new int[32];
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        for (int i = openParenOffset; i < text.length(); i++) {
            char c = text.charAt(i);
            char prev = (i > openParenOffset) ? text.charAt(i - 1) : 0;

            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (inBlockComment) {
                if (prev == '*' && c == '/') inBlockComment = false;
                continue;
            }
            if (inSingle) {
                if (c == '\'' && prev != '\\') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '"' && prev != '\\') inDouble = false;
                continue;
            }

            boolean inTplText = (tplDepth > 0 && tplBraceStack[tplDepth - 1] == -1);
            if (inTplText) {
                if (c == '`' && prev != '\\') {
                    tplDepth--;
                    continue;
                }
                if (c == '$' && i + 1 < text.length() && text.charAt(i + 1) == '{') {
                    tplBraceStack[tplDepth - 1] = 1;
                    i++;
                    continue;
                }
                continue;
            }

            if (c == '/' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    inLineComment = true;
                    i++;
                    continue;
                } else if (next == '*') {
                    inBlockComment = true;
                    i++;
                    continue;
                }
            }

            if (c == '\'') {
                inSingle = true;
                continue;
            }
            if (c == '"') {
                inDouble = true;
                continue;
            }
            if (c == '`') {
                if (tplDepth < tplBraceStack.length) {
                    tplBraceStack[tplDepth++] = -1;
                }
                continue;
            }
            if (tplDepth > 0 && tplBraceStack[tplDepth - 1] > 0) {
                if (c == '{') {
                    tplBraceStack[tplDepth - 1]++;
                } else if (c == '}') {
                    tplBraceStack[tplDepth - 1]--;
                    if (tplBraceStack[tplDepth - 1] == 0) {
                        tplBraceStack[tplDepth - 1] = -1;
                        continue;
                    }
                }
            }

            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    public static final class CallFrame {
        public final int openParen;
        public final String funcName;

        public CallFrame(int openParen, String funcName) {
            this.openParen = openParen;
            this.funcName = funcName;
        }
    }

    public static CallFrame findInnermostCall(String text, int cursorOffset) {
        if (text == null || cursorOffset <= 0 || cursorOffset > text.length()) return null;

        List<CallFrame> stack = new ArrayList<>();
        int tplDepth = 0;
        int[] tplBraceStack = new int[32];
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inLineComment = false;
        boolean inBlockComment = false;

        for (int i = 0; i < cursorOffset && i < text.length(); i++) {
            char c = text.charAt(i);
            char prev = (i > 0) ? text.charAt(i - 1) : 0;

            if (inLineComment) {
                if (c == '\n') inLineComment = false;
                continue;
            }
            if (inBlockComment) {
                if (prev == '*' && c == '/') inBlockComment = false;
                continue;
            }
            if (inSingle) {
                if (c == '\'' && prev != '\\') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '"' && prev != '\\') inDouble = false;
                continue;
            }

            boolean inTplText = (tplDepth > 0 && tplBraceStack[tplDepth - 1] == -1);
            if (inTplText) {
                if (c == '`' && prev != '\\') {
                    tplDepth--;
                    continue;
                }
                if (c == '$' && i + 1 < text.length() && text.charAt(i + 1) == '{') {
                    tplBraceStack[tplDepth - 1] = 1;
                    i++;
                    continue;
                }
                continue;
            }

            if (c == '/' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == '/') {
                    inLineComment = true;
                    i++;
                    continue;
                } else if (next == '*') {
                    inBlockComment = true;
                    i++;
                    continue;
                }
            }

            if (c == '\'') { inSingle = true; continue; }
            if (c == '"') { inDouble = true; continue; }
            if (c == '`') {
                if (tplDepth < tplBraceStack.length) {
                    tplBraceStack[tplDepth++] = -1;
                }
                continue;
            }
            if (tplDepth > 0 && tplBraceStack[tplDepth - 1] > 0) {
                if (c == '{') {
                    tplBraceStack[tplDepth - 1]++;
                } else if (c == '}') {
                    tplBraceStack[tplDepth - 1]--;
                    if (tplBraceStack[tplDepth - 1] == 0) {
                        tplBraceStack[tplDepth - 1] = -1;
                        continue;
                    }
                }
            }

            if (c == '(') {
                String func = extractFunctionNameBeforeParen(text, i);
                if (func != null && !func.isEmpty()) {
                    stack.add(new CallFrame(i, func));
                } else {
                    stack.add(new CallFrame(i, null));
                }
            } else if (c == ')') {
                if (!stack.isEmpty()) {
                    stack.remove(stack.size() - 1);
                }
            } else if (c == ';' && tplDepth == 0) {
                boolean hasCall = false;
                for (CallFrame f : stack) {
                    if (f.funcName != null) { hasCall = true; break; }
                }
                if (!hasCall) {
                    stack.clear();
                }
            }
        }

        for (int j = stack.size() - 1; j >= 0; j--) {
            CallFrame f = stack.get(j);
            if (f.funcName != null) {
                return f;
            }
        }
        return null;
    }

    public static int findActiveCallOpenParen(String text, int cursorOffset) {
        CallFrame frame = findInnermostCall(text, cursorOffset);
        return frame != null ? frame.openParen : -1;
    }

    /**
     * Determines whether SignatureHelp popup should be shown at the current cursor offset.
     * <p>
     * SignatureHelp only auto-triggers when:
     * 1. The current argument is empty (e.g. immediately after '(' or ',' with no entered argument).
     * 2. The user starts typing a fresh argument (typing the leading identifier/literal at the start of the argument).
     * 3. The popup is already visible and updating parameters within the active call.
     *
     * It is suppressed when:
     * - The cursor is inside a bracket subscript [...] (e.g. user[key]) of an outer argument.
     * - The cursor is in the middle of an already entered argument expression (e.g. user moves caret into existing text).
     * - The cursor is in a template string outside of a callable expression.
     */
    public static boolean shouldTriggerSignatureHelp(String text, int openParen, int cursorOffset, boolean isTextChange) {
        return shouldTriggerSignatureHelp(text, openParen, cursorOffset, isTextChange, false);
    }

    public static boolean shouldTriggerSignatureHelp(String text, int openParen, int cursorOffset, boolean isTextChange, boolean isAlreadyVisible) {
        if (openParen < 0) {
            openParen = findActiveCallOpenParen(text, cursorOffset);
        }
        if (text == null || openParen < 0 || openParen >= text.length()) return false;
        if (cursorOffset <= openParen || cursorOffset > text.length()) return false;

        // Find the start of the current argument (after openParen or after previous comma at call depth 0)
        int depth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        int tplDepth = 0;
        int[] tplBraceStack = new int[32];
        boolean inSingle = false, inDouble = false;
        int lastComma = -1;

        for (int i = openParen + 1; i < cursorOffset; i++) {
            char c = text.charAt(i);
            char prev = (i > openParen + 1) ? text.charAt(i - 1) : 0;
            if (inSingle) {
                if (c == '\'' && prev != '\\') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '"' && prev != '\\') inDouble = false;
                continue;
            }

            boolean inTplText = (tplDepth > 0 && tplBraceStack[tplDepth - 1] == -1);
            if (inTplText) {
                if (c == '`' && prev != '\\') {
                    tplDepth--;
                    continue;
                }
                if (c == '$' && i + 1 < text.length() && text.charAt(i + 1) == '{') {
                    tplBraceStack[tplDepth - 1] = 1;
                    i++;
                    continue;
                }
                continue;
            }

            if (c == '\'') { inSingle = true; continue; }
            if (c == '"') { inDouble = true; continue; }
            if (c == '`') {
                if (tplDepth < tplBraceStack.length) {
                    tplBraceStack[tplDepth++] = -1;
                }
                continue;
            }
            if (tplDepth > 0 && tplBraceStack[tplDepth - 1] > 0) {
                if (c == '{') {
                    tplBraceStack[tplDepth - 1]++;
                } else if (c == '}') {
                    tplBraceStack[tplDepth - 1]--;
                    if (tplBraceStack[tplDepth - 1] == 0) {
                        tplBraceStack[tplDepth - 1] = -1;
                        continue;
                    }
                }
            }

            if (c == '(') depth++;
            else if (c == ')') { if (depth > 0) depth--; }
            else if (c == '[') bracketDepth++;
            else if (c == ']') { if (bracketDepth > 0) bracketDepth--; }
            else if (c == '{') braceDepth++;
            else if (c == '}') { if (braceDepth > 0) braceDepth--; }
            else if (c == ',' && depth == 0 && bracketDepth == 0 && braceDepth == 0 && tplDepth == 0) {
                lastComma = i;
            }
        }

        // Suppress if inside bracket subscript [...], object literal/block {...}, inner parens (...),
        // or inside a template string `...` opened for this function call's argument.
        if (bracketDepth > 0 || braceDepth > 0 || depth > 0 || tplDepth > 0) {
            return false;
        }

        int argStart = (lastComma >= 0) ? lastComma + 1 : openParen + 1;

        // Find end of current argument (next comma or closing paren at depth 0)
        int argEnd = text.length();
        int fDepth = 0;
        int fBracket = 0;
        int fBrace = 0;
        int fTplDepth = 0;
        int[] fTplBrace = new int[32];
        boolean fSingle = inSingle, fDouble = inDouble;

        for (int i = cursorOffset; i < text.length(); i++) {
            char c = text.charAt(i);
            char prev = (i > cursorOffset) ? text.charAt(i - 1) : 0;
            if (fSingle) {
                if (c == '\'' && prev != '\\') fSingle = false;
                continue;
            }
            if (fDouble) {
                if (c == '"' && prev != '\\') fDouble = false;
                continue;
            }

            boolean fInTplText = (fTplDepth > 0 && fTplBrace[fTplDepth - 1] == -1);
            if (fInTplText) {
                if (c == '`' && prev != '\\') {
                    fTplDepth--;
                    continue;
                }
                if (c == '$' && i + 1 < text.length() && text.charAt(i + 1) == '{') {
                    fTplBrace[fTplDepth - 1] = 1;
                    i++;
                    continue;
                }
                continue;
            }

            if (c == '\'') { fSingle = true; continue; }
            if (c == '"') { fDouble = true; continue; }
            if (c == '`') {
                if (fTplDepth < fTplBrace.length) {
                    fTplBrace[fTplDepth++] = -1;
                }
                continue;
            }
            if (fTplDepth > 0 && fTplBrace[fTplDepth - 1] > 0) {
                if (c == '{') {
                    fTplBrace[fTplDepth - 1]++;
                } else if (c == '}') {
                    fTplBrace[fTplDepth - 1]--;
                    if (fTplBrace[fTplDepth - 1] == 0) {
                        fTplBrace[fTplDepth - 1] = -1;
                        continue;
                    }
                }
            }

            if (c == '(') fDepth++;
            else if (c == ')') {
                if (fDepth > 0) fDepth--;
                else { argEnd = i; break; }
            } else if (c == '[') fBracket++;
            else if (c == ']') { if (fBracket > 0) fBracket--; }
            else if (c == '{') fBrace++;
            else if (c == '}') { if (fBrace > 0) fBrace--; }
            else if (c == ',' && fDepth == 0 && fBracket == 0 && fBrace == 0 && fTplDepth == 0) {
                argEnd = i;
                break;
            } else if (c == ';' && fDepth == 0 && fTplDepth == 0) {
                argEnd = i;
                break;
            }
        }

        String prefix = text.substring(argStart, cursorOffset).trim();
        String suffix = text.substring(cursorOffset, Math.min(argEnd, text.length())).trim();

        // Special case: cursor inside empty quotes starting the argument: foo("|") or foo('|')
        boolean isEmptyQuotes = (inDouble && prefix.equals("\"") && suffix.equals("\""))
                || (inSingle && prefix.equals("'") && suffix.equals("'"));

        if (!isEmptyQuotes && (inSingle || inDouble)) {
            return false;
        }

        // Condition 3: If popup is already visible and cursor remains inside the active call,
        // keep it visible and update parameter highlight/signature in real time across parameter edits/deletions.
        if (isAlreadyVisible && isCursorInsideCall(text, openParen, cursorOffset)) {
            return true;
        }

        // Condition 1: No entered argument (empty argument slot, e.g. foo(|) or foo(a, |) or foo("|"))
        if ((prefix.isEmpty() && suffix.isEmpty()) || isEmptyQuotes) {
            return true;
        }

        // Condition 2: User starts typing an argument (only valid if this was a text change / typing action)
        if (isTextChange && suffix.isEmpty() && !prefix.isEmpty()) {
            return isSimpleToken(prefix);
        }

        return false;
    }

    private static boolean isSimpleToken(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '$' && c != '.' && c != '"' && c != '\'') {
                return false;
            }
        }
        return true;
    }

    @Nullable
    private static String resolveDependencySignature(@Nullable CompletionItem item) {
        if (item == null) return null;
        String doc = item.getDocumentation();
        if (doc != null && doc.contains("(") && doc.contains(")")) return doc;
        if (item.getLabelDetails() != null && item.getLabelDetails().detail != null) {
            String inline = item.getLabelDetails().detail;
            if (inline.contains("(") && inline.contains(")")) return inline;
        }
        String detail = item.getDetail();
        return (detail != null && detail.contains("(") && detail.contains(")")) ? detail : null;
    }

    private static int findMethodInClassNode(JsSyntaxTree tree, int classNodeId, String methodName) {
        if (tree == null || classNodeId <= 0 || methodName == null) return 0;
        int child = tree.nodeChild[classNodeId];
        int guard = 0;
        while (child > 0 && child < tree.nodeCount && ++guard <= tree.nodeCount) {
            if ((tree.nodeType[child] == JsSyntaxTree.N_METHOD || tree.nodeType[child] == JsSyntaxTree.N_GETTER || tree.nodeType[child] == JsSyntaxTree.N_SETTER)
                    && methodName.equals(tree.nodeName[child])) {
                return child;
            }
            child = tree.nodeSibling[child];
        }
        return 0;
    }

    static final class ClassMethodHit {
        final JsSyntaxTree tree;
        final int methodNode;
        final String source;
        final boolean isCrossFile;

        ClassMethodHit(JsSyntaxTree tree, int methodNode, String source, boolean isCrossFile) {
            this.tree = tree;
            this.methodNode = methodNode;
            this.source = source;
            this.isCrossFile = isCrossFile;
        }
    }

    private static int resolveClassNodeByName(
            String className, JsSyntaxTree tree, ScopeTree scopeTree, int scopeId, String docUri) {
        if (className == null || className.isEmpty() || tree == null) return 0;
        if (scopeTree != null) {
            int[] resolved = scopeTree.lookupSymbol(className, scopeId);
            if (resolved != null && resolved[1] > 0 && resolved[1] < tree.nodeCount
                    && tree.nodeType[resolved[1]] == JsSyntaxTree.N_CLASS_DECL) {
                return resolved[1];
            }
        }
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && className.equals(tree.nodeName[i])) {
                return i;
            }
        }
        return 0;
    }

    static ClassMethodHit resolveImportedClassNode(String className, JsSyntaxTree curTree, String docUri) {
        if (className == null || className.isEmpty() || curTree == null || docUri == null || docUri.isEmpty()) {
            return null;
        }
        WorkspaceIndex pIndex = WorkspaceIndex.getInstance();
        if (pIndex == null) return null;
        String modPath = null;
        String expName = className;
        for (int i = 1; i < curTree.nodeCount; i++) {
            if (className.equals(curTree.nodeName[i])) {
                String ann = curTree.nodeTypeAnn != null ? curTree.nodeTypeAnn[i] : null;
                if (ann != null && ann.startsWith("@IMPORT:")) {
                    int colon = ann.indexOf(':', 8);
                    if (colon != -1) {
                        modPath = ann.substring(8, colon);
                        expName = ann.substring(colon + 1);
                    }
                } else if (ann != null && ann.startsWith("@REQUIRE:")) {
                    modPath = ann.substring(9);
                    expName = "default";
                } else if (ann != null && ann.startsWith("@REQUIRE_PROP:")) {
                    int colon = ann.indexOf(':', 14);
                    if (colon != -1) {
                        modPath = ann.substring(14, colon);
                        expName = ann.substring(colon + 1);
                    }
                }
                if (modPath != null) break;
            }
        }
        if (modPath == null) return null;
        LspLocation loc = ModuleResolver.resolveModulePath(docUri, modPath);
        if (loc == null || loc.uri == null) return null;
        ParseResult targetPr = JsCstSupport.getOrParseJsFile(pIndex, new File(loc.uri));
        if (targetPr == null || targetPr.tree == null) return null;
        int expNode = JsExportTable.findExportNode(targetPr.tree, expName);
        if (expNode <= 0) expNode = JsExportTable.findTopLevelDecl(targetPr.tree, expName);
        if (expNode > 0 && targetPr.tree.nodeType[expNode] == JsSyntaxTree.N_CLASS_DECL) {
            return new ClassMethodHit(targetPr.tree, expNode, targetPr.source != null ? targetPr.source : "", true);
        }
        return null;
    }

    static ClassMethodHit resolveMethodInClassChain(
            JsSyntaxTree startTree,
            int startClassNode,
            String methodName,
            ScopeTree scopeTree,
            int scopeId,
            String docUri,
            String startSource) {
        JsSyntaxTree curTree = startTree;
        int curClass = startClassNode;
        String curSource = startSource;
        boolean crossFile = false;
        java.util.HashSet<String> visited = new java.util.HashSet<>();

        for (int depth = 0; depth < 8 && curTree != null && curClass > 0 && curClass < curTree.nodeCount; depth++) {
            String cName = curTree.nodeName[curClass];
            if (cName != null && !visited.add(cName)) break;

            int mNode = findMethodInClassNode(curTree, curClass, methodName);
            if (mNode > 0) {
                return new ClassMethodHit(curTree, mNode, curSource != null ? curSource : "", crossFile);
            }

            String superName = curTree.nodeTypeAnn != null ? curTree.nodeTypeAnn[curClass] : null;
            if (superName == null || superName.isEmpty()) break;

            int nextLocal = resolveClassNodeByName(superName, curTree, depth == 0 ? scopeTree : null, scopeId, docUri);
            if (nextLocal > 0) {
                curClass = nextLocal;
                continue;
            }

            // Cross-file superclass lookup via import/require in curTree
            if (docUri != null && !docUri.isEmpty()) {
                WorkspaceIndex pIndex = WorkspaceIndex.getInstance();
                String modPath = null;
                String expName = superName;
                for (int i = 1; i < curTree.nodeCount; i++) {
                    if (superName.equals(curTree.nodeName[i])) {
                        String ann = curTree.nodeTypeAnn != null ? curTree.nodeTypeAnn[i] : null;
                        if (ann != null && ann.startsWith("@IMPORT:")) {
                            int colon = ann.indexOf(':', 8);
                            if (colon != -1) {
                                modPath = ann.substring(8, colon);
                                expName = ann.substring(colon + 1);
                            }
                        } else if (ann != null && ann.startsWith("@REQUIRE:")) {
                            modPath = ann.substring(9);
                            expName = "default";
                        }
                        if (modPath != null) break;
                    }
                }
                if (modPath != null && pIndex != null) {
                    LspLocation loc = ModuleResolver.resolveModulePath(docUri, modPath);
                    if (loc != null && loc.uri != null) {
                        ParseResult targetPr = JsCstSupport.getOrParseJsFile(pIndex, new File(loc.uri));
                        if (targetPr != null && targetPr.tree != null) {
                            int expNode = JsExportTable.findExportNode(targetPr.tree, expName);
                            if (expNode <= 0) expNode = JsExportTable.findTopLevelDecl(targetPr.tree, expName);
                            if (expNode > 0 && targetPr.tree.nodeType[expNode] == JsSyntaxTree.N_CLASS_DECL) {
                                curTree = targetPr.tree;
                                curClass = expNode;
                                curSource = targetPr.source;
                                docUri = loc.uri;
                                crossFile = true;
                                continue;
                            }
                        }
                    }
                }
            }
            break;
        }
        return null;
    }
}
