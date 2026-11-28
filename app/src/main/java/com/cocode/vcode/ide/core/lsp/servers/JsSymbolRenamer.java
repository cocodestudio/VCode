package com.cocode.vcode.ide.core.lsp.servers;

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream;
import com.cocode.vcode.ide.core.language.js.JsLexer;
import com.cocode.vcode.ide.core.language.js.JsParser;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.language.js.JsExportTable;
import com.cocode.vcode.ide.core.language.treesitter.CstLease;
import com.cocode.vcode.ide.core.lsp.ModuleResolver;
import com.cocode.vcode.ide.core.lsp.ProjectIndex;
import com.cocode.vcode.ide.core.lsp.SymbolExtractor;
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService;
import com.cocode.vcode.ide.core.lsp.model.LspLocation;
import com.cocode.vcode.ide.core.lsp.model.LspPosition;
import com.cocode.vcode.ide.core.lsp.model.LspRange;
import com.cocode.vcode.ide.core.lsp.model.TextEdit;
import com.cocode.vcode.ide.core.lsp.model.WorkspaceEdit;
import com.cocode.vcode.ide.core.service.DocumentStore;
import com.cocode.vcode.ide.core.service.LanguageServiceFacade;
import com.cocode.vcode.ide.core.service.TextSnapshot;
import com.cocode.vcode.ide.utils.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves symbol rename locations across JavaScript and TypeScript documents.
 * Disambiguates lexical variables, parameters, class members (including {@code this} property access),
 * and object properties.
 */
public final class JsSymbolRenamer {

    private JsSymbolRenamer() {
    }

    /**
     * Resolves all locations in the document that should be updated when renaming the symbol at the given position.
     *
     * @param doc current document snapshot
     * @param pos caret position
     * @return deduplicated list of locations targeting the identifier token
     */
    public static List<LspLocation> rename(TextSnapshot doc, LspPosition pos) {
        if (doc == null || pos == null) return Collections.emptyList();
        String text = doc.getText();
        int offset = doc.toOffset(pos);
        if (offset < 0 || offset > text.length()) return Collections.emptyList();

        String word = extractWord(text, offset);
        if (word.isEmpty() || isNonRenamableKeyword(word)) return Collections.emptyList();

        JsSyntaxTree tree = null;
        try (CstLease lease = LanguageServiceFacade.getInstance().acquireCstLease(doc.getUri(), doc, null)) {
            if (lease != null && !lease.isClosed()) {
                tree = lease.getJsSyntaxTree();
            }
        }
        TokenStream tokens = JsLexer.tokenize(text);
        if (tree == null) {
            tree = JsParser.parseFull(text, tokens);
        }
        if (tree != null) {
            tree.buildNodesByOffset();
        }
        ScopeTree scopeTree = ScopeTree.build(tree);

        // Find exact start and end of the word at offset
        int wordStart = findWordStart(text, offset);
        if (wordStart < 0 || wordStart + word.length() > text.length()) return Collections.emptyList();
        int wordEnd = wordStart + word.length();
        if (!text.substring(wordStart, wordEnd).equals(word)) return Collections.emptyList();

        // Check for property access (e.g. obj.prop or obj?.prop)
        boolean isMemberAccess = false;
        String receiver = null;
        int receiverStart = -1;
        int prevTokenIdx = findPrevSignificantToken(tokens, text, wordStart);
        if (prevTokenIdx >= 0 && tokens.types[prevTokenIdx] == TokenStream.TK_PUNCT && text.charAt(tokens.tokenStart[prevTokenIdx]) == '.') {
            isMemberAccess = true;
            int dotStart = tokens.tokenStart[prevTokenIdx];
            int beforeDot = dotStart - 1;
            if (beforeDot >= 0 && text.charAt(beforeDot) == '?') {
                beforeDot--;
            }
            int rTokenIdx = findPrevSignificantTokenBefore(tokens, text, beforeDot + 1);
            if (rTokenIdx >= 0) {
                receiverStart = tokens.tokenStart[rTokenIdx];
                int rEnd = receiverStart;
                while (rEnd < text.length() && isWordChar(text.charAt(rEnd))) {
                    rEnd++;
                }
                receiver = text.substring(receiverStart, rEnd);
            }
        }

        // Check for class member declaration
        int classMemberNodeId = -1;
        int declaringClassNodeId = -1;
        if (tree != null && !isMemberAccess) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int type = tree.nodeType[i];
                if ((type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_GETTER ||
                        type == JsSyntaxTree.N_SETTER || type == JsSyntaxTree.N_PROPERTY) &&
                        word.equals(tree.nodeName[i])) {
                    if (isIdentifierSpan(tree, i, text, wordStart, word)) {
                        int parent = tree.nodeParent[i];
                        if (parent > 0 && parent < tree.nodeCount && tree.nodeType[parent] == JsSyntaxTree.N_CLASS_DECL) {
                            classMemberNodeId = i;
                            declaringClassNodeId = parent;
                            break;
                        }
                    }
                }
            }
        }

        List<LspLocation> locations = new ArrayList<>();

        if (isMemberAccess && "this".equals(receiver)) {
            // Renaming this.<prop> inside a class
            renameThisProperty(doc, text, word, wordStart, tree, scopeTree, tokens, locations);
        } else if (declaringClassNodeId > 0 && classMemberNodeId > 0) {
            // Renaming a class method/getter/setter/property from its declaration
            renameClassMember(doc, text, word, declaringClassNodeId, classMemberNodeId, tree, scopeTree, tokens, locations);
        } else if (isMemberAccess && receiver != null) {
            // Renaming a member invocation on an object or class: e.g. myClass.getProfile() or Student.getProfile()
            renameMemberInvocation(doc, text, word, receiver, receiverStart, wordStart, tree, scopeTree, tokens, locations);
        } else {
            // Standard lexical rename: parameter, local variable, function, class, etc.
            renameLexicalSymbol(doc, text, word, wordStart, tree, scopeTree, tokens, locations);
        }

        return deduplicateLocations(locations);
    }

    /**
     * Resolves all locations across the workspace that should be updated when renaming a symbol,
     * covering both declarations in exporting modules and import/call sites in consuming modules.
     */
    public static List<LspLocation> renameWorkspaceLocations(TextSnapshot doc, LspPosition pos) {
        WorkspaceEdit edit = renameWorkspace(doc, pos, "");
        if (edit == null || edit.changes == null || edit.changes.isEmpty()) {
            return rename(doc, pos);
        }
        List<LspLocation> all = new ArrayList<>();
        for (Map.Entry<String, List<TextEdit>> entry : edit.changes.entrySet()) {
            String uri = entry.getKey();
            List<TextEdit> edits = entry.getValue();
            if (uri == null || edits == null) continue;
            for (TextEdit te : edits) {
                if (te != null && te.range != null) {
                    all.add(new LspLocation(uri, te.range));
                }
            }
        }
        return deduplicateLocations(all);
    }

    /**
     * Resolves all edits across the workspace when renaming a symbol, including
     * updating cross-file import statements when the symbol is exported.
     */
    public static WorkspaceEdit renameWorkspace(TextSnapshot doc, LspPosition pos, String newName) {
        if (doc == null || pos == null || newName == null) return null;
        List<LspLocation> localLocs = rename(doc, pos);
        if (localLocs == null || localLocs.isEmpty()) return null;

        String docUri = doc.getUri();
        String docText = doc.getText();

        Map<String, List<TextEdit>> changes = new HashMap<>();
        List<TextEdit> originEdits = new ArrayList<>();
        for (LspLocation loc : localLocs) {
            if (loc != null && loc.range != null) {
                originEdits.add(new TextEdit(loc.range, newName));
            }
        }
        if (!originEdits.isEmpty()) {
            changes.put(docUri, originEdits);
        }

        int offset = doc.toOffset(pos);
        String word = extractWord(docText, offset >= 0 ? offset : 0);
        if (word.isEmpty() || isNonRenamableKeyword(word)) {
            return new WorkspaceEdit(changes);
        }

        // Check if the symbol is exported from doc, or imported from another workspace file
        JsSyntaxTree tree = resolveSyntaxTree(docUri, doc);

        boolean isExported = isSymbolExportedFromTree(tree, docUri, word);
        if (!isExported && tree != null) {
            // If cursor is on an imported symbol inside a consumer file, resolve back to the exporting file
            for (int k = 1; k < tree.nodeCount; k++) {
                if (tree.nodeType[k] != JsSyntaxTree.N_IMPORT) continue;
                String modPath = tree.nodeName[k];
                if (modPath == null) continue;
                for (int ch = tree.nodeChild[k]; ch > 0; ch = tree.nodeSibling[ch]) {
                    if (tree.nodeType[ch] == JsSyntaxTree.N_VAR_DECL && word.equals(tree.nodeName[ch])) {
                        String typeAnn = tree.nodeTypeAnn[ch];
                        String importedSymbol = extractImportedSymbolName(typeAnn, word);
                        LspLocation resolvedOrigin = ModuleResolver.resolveModulePath(docUri, modPath);
                        if (resolvedOrigin != null && resolvedOrigin.uri != null && !isSameDocumentUri(docUri, resolvedOrigin.uri)) {
                            TextSnapshot originDoc = resolveWorkspaceDocument(resolvedOrigin.uri);
                            if (originDoc != null) {
                                int declOff = findExactWord(originDoc.getText(), importedSymbol, 0, originDoc.getText().length());
                                if (declOff >= 0) {
                                    LspPosition originPos = SymbolExtractor.offsetToPosition(originDoc.getText(), declOff);
                                    return renameWorkspace(originDoc, originPos, newName);
                                }
                            }
                        }
                    }
                }
            }
            return new WorkspaceEdit(changes);
        }

        if (!isExported) {
            return new WorkspaceEdit(changes);
        }

        // Cross-file renaming: search project for files importing from docUri
        ProjectIndex pIndex = ProjectIndex.getInstance();
        List<String> uris = pIndex != null ? pIndex.getAllUris() : Collections.emptyList();
        Set<String> visitedCanonicalFiles = new HashSet<>();
        String docCanonical = canonicalUriKey(docUri);
        if (docCanonical != null) {
            visitedCanonicalFiles.add(docCanonical);
        }

        for (String uri : uris) {
            if (uri == null || isSameDocumentUri(uri, docUri)) continue;
            String targetCanon = canonicalUriKey(uri);
            if (targetCanon != null && !visitedCanonicalFiles.add(targetCanon)) continue;
            if (!uri.endsWith(".js") && !uri.endsWith(".ts") && !uri.endsWith(".jsx") && !uri.endsWith(".tsx")) {
                continue;
            }

            TextSnapshot targetDoc = resolveWorkspaceDocument(uri);
            if (targetDoc == null) continue;
            String targetText = targetDoc.getText();
            if (!targetText.contains(word)) continue;

            JsSyntaxTree targetTree = resolveSyntaxTree(uri, targetDoc);
            if (targetTree == null) continue;

            List<TextEdit> targetEdits = new ArrayList<>();
            for (int k = 1; k < targetTree.nodeCount; k++) {
                if (targetTree.nodeType[k] == JsSyntaxTree.N_IMPORT) {
                    String modPath = targetTree.nodeName[k];
                    if (modPath == null) continue;
                    LspLocation resolvedLoc = ModuleResolver.resolveModulePath(uri, modPath);
                    if (resolvedLoc != null && isSameDocumentUri(docUri, resolvedLoc.uri)) {
                        for (int ch = targetTree.nodeChild[k]; ch > 0; ch = targetTree.nodeSibling[ch]) {
                            if (targetTree.nodeType[ch] == JsSyntaxTree.N_VAR_DECL) {
                                String typeAnn = targetTree.nodeTypeAnn[ch];
                                String importedSymbol = extractImportedSymbolName(typeAnn, targetTree.nodeName[ch]);

                                if (word.equals(importedSymbol)) {
                                    int impStart = targetTree.nodeStart[k];
                                    int impEnd = targetTree.nodeEnd[k] > impStart ? targetTree.nodeEnd[k] : targetText.length();
                                    int fromIdx = findExactWord(targetText, "from", impStart, impEnd);
                                    int searchEnd = fromIdx > impStart ? fromIdx : impEnd;
                                    int matchOffset = findExactWord(targetText, word, impStart, searchEnd);
                                    if (matchOffset >= 0) {
                                        LspPosition pStart = SymbolExtractor.offsetToPosition(targetText, matchOffset);
                                        LspPosition pEnd = SymbolExtractor.offsetToPosition(targetText, matchOffset + word.length());
                                        targetEdits.add(new TextEdit(new LspRange(pStart, pEnd), newName));
                                    }

                                    // Rename local usages only when binding is not aliased (local name matches exported name)
                                    if (word.equals(targetTree.nodeName[ch])) {
                                        int usageAnchor = matchOffset >= 0 ? matchOffset : targetTree.nodeStart[ch];
                                        LspPosition declPos = SymbolExtractor.offsetToPosition(targetText, usageAnchor);
                                        List<LspLocation> depLocs = rename(targetDoc, declPos);
                                        if (depLocs != null) {
                                            for (LspLocation depLoc : depLocs) {
                                                if (depLoc != null && depLoc.range != null) {
                                                    boolean alreadyAdded = false;
                                                    for (TextEdit existing : targetEdits) {
                                                        if (existing.range.start.line == depLoc.range.start.line
                                                                && existing.range.start.character == depLoc.range.start.character) {
                                                            alreadyAdded = true;
                                                            break;
                                                        }
                                                    }
                                                    if (!alreadyAdded) {
                                                        targetEdits.add(new TextEdit(depLoc.range, newName));
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!targetEdits.isEmpty()) {
                changes.put(uri, targetEdits);
            }
        }

        return new WorkspaceEdit(changes);
    }

    private static JsSyntaxTree resolveSyntaxTree(String uri, TextSnapshot snapshot) {
        JsSyntaxTree tree = null;
        TextSnapshot resolvedSnap = LanguageServiceFacade.getInstance().resolveSnapshot(uri);
        TextSnapshot effectiveSnap = resolvedSnap != null ? resolvedSnap : snapshot;
        if (effectiveSnap != null) {
            try (CstLease lease = LanguageServiceFacade.getInstance().acquireCstLease(uri, effectiveSnap, null)) {
                if (lease != null && !lease.isClosed()) {
                    tree = lease.getJsSyntaxTree();
                }
            }
        }
        if (tree == null && effectiveSnap != null) {
            String t = effectiveSnap.getText();
            tree = JsParser.parseFull(t, JsLexer.tokenize(t));
        }
        return tree;
    }

    private static boolean isSymbolExportedFromTree(JsSyntaxTree tree, String docUri, String word) {
        if (tree == null || word == null) return false;
        JsExportTable exportTable = JsExportTable.build(tree, docUri);
        if (exportTable != null && exportTable.exportName != null) {
            for (int i = 0; i < exportTable.count; i++) {
                if (word.equals(exportTable.exportName[i])) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String extractImportedSymbolName(String typeAnn, String fallbackName) {
        if (typeAnn != null && typeAnn.startsWith("@IMPORT:")) {
            int lastColon = typeAnn.lastIndexOf(':');
            if (lastColon >= 0) {
                return typeAnn.substring(lastColon + 1);
            }
        }
        return fallbackName;
    }

    private static TextSnapshot resolveWorkspaceDocument(String uri) {
        TextSnapshot snap = DocumentStore.getInstance().getSnapshot(uri);
        if (snap != null) return snap;
        if (ProjectIndex.getInstance() != null) {
            snap = ProjectIndex.getInstance().getDocument(uri);
            if (snap != null) return snap;
        }
        snap = WorkspaceIndexService.getInstance().getDocument(uri);
        if (snap != null) return snap;
        File f = FileUtils.uriToFile(uri);
        if (f != null && f.exists() && f.isFile()) {
            try {
                String content = FileUtils.readFile(f);
                if (content != null) {
                    return new TextSnapshot(uri, 0, uri.endsWith(".ts") || uri.endsWith(".tsx") ? "typescript" : "javascript", content);
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static boolean isSameDocumentUri(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        File fa = FileUtils.uriToFile(a);
        File fb = FileUtils.uriToFile(b);
        return fa != null && fb != null && FileUtils.isSameFile(fa, fb);
    }

    private static void renameThisProperty(TextSnapshot doc, String text, String word, int wordStart,
                                           JsSyntaxTree tree, ScopeTree scopeTree, TokenStream tokens,
                                           List<LspLocation> locations) {
        int scopeId = scopeTree != null ? scopeTree.findScopeAt(wordStart, tree) : 0;
        int classNodeId = findEnclosingClass(tree, scopeTree, scopeId);

        if (classNodeId > 0) {
            int classStart = tree.nodeStart[classNodeId];
            int classEnd = tree.nodeEnd[classNodeId];
            if (classEnd <= 0 || classEnd > text.length()) classEnd = text.length();

            // All this.<word> references within the class
            scanThisMemberOccurrences(doc, text, word, classStart, classEnd, tokens, locations);

            // Class field declarations
            int child = tree.nodeChild[classNodeId];
            while (child > 0 && child < tree.nodeCount) {
                int type = tree.nodeType[child];
                if ((type == JsSyntaxTree.N_PROPERTY || type == JsSyntaxTree.N_METHOD ||
                        type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER) &&
                        word.equals(tree.nodeName[child])) {
                    addDeclarationLocation(doc, text, word, tree, child, locations);
                } else if (type == JsSyntaxTree.N_METHOD && "constructor".equals(tree.nodeName[child])) {
                    // Check parameter properties: constructor(public name: string)
                    int paramChild = tree.nodeChild[child];
                    while (paramChild > 0 && paramChild < tree.nodeCount) {
                        if (tree.nodeType[paramChild] == JsSyntaxTree.N_PARAM &&
                                (tree.nodeExtra[paramChild] & JsSyntaxTree.FLAG_PARAM_PROP) != 0 &&
                                word.equals(tree.nodeName[paramChild])) {
                            addLocation(doc, text, tree.nodeStart[paramChild], word.length(), locations);
                        }
                        paramChild = tree.nodeSibling[paramChild];
                    }
                }
                child = tree.nodeSibling[child];
            }

            // Typed instance property references
            String className = tree.nodeName[classNodeId];
            List<String> instanceVars = findVariablesOfType(tree, className);
            for (String varName : instanceVars) {
                scanMemberOccurrences(doc, text, word, varName, 0, text.length(), tokens, locations);
            }
        } else {
            // Standalone function with this.prop
            int funcNodeId = findEnclosingFunction(tree, scopeTree, scopeId);
            int funcStart = (funcNodeId > 0) ? tree.nodeStart[funcNodeId] : 0;
            int funcEnd = (funcNodeId > 0 && tree.nodeEnd[funcNodeId] > funcStart) ? tree.nodeEnd[funcNodeId] : text.length();
            scanThisMemberOccurrences(doc, text, word, funcStart, funcEnd, tokens, locations);
        }
    }

    private static void renameClassMember(TextSnapshot doc, String text, String word,
                                          int declaringClassNodeId, int classMemberNodeId,
                                          JsSyntaxTree tree, ScopeTree scopeTree, TokenStream tokens,
                                          List<LspLocation> locations) {
        // Declaration site
        addDeclarationLocation(doc, text, word, tree, classMemberNodeId, locations);

        // Internal this.<word> references
        int classStart = tree.nodeStart[declaringClassNodeId];
        int classEnd = tree.nodeEnd[declaringClassNodeId];
        if (classEnd <= 0 || classEnd > text.length()) classEnd = text.length();
        scanThisMemberOccurrences(doc, text, word, classStart, classEnd, tokens, locations);

        // Static member invocations
        String className = tree.nodeName[declaringClassNodeId];
        if (className != null && !className.isEmpty()) {
            scanMemberOccurrences(doc, text, word, className, 0, text.length(), tokens, locations);
        }

        // Typed instance invocations
        List<String> instanceVars = findVariablesOfType(tree, className);
        for (String varName : instanceVars) {
            scanMemberOccurrences(doc, text, word, varName, 0, text.length(), tokens, locations);
        }

        // If member name is unique across classes, match remaining member calls
        if (isUniqueClassMemberInFile(tree, word)) {
            scanMemberOccurrences(doc, text, word, null, 0, text.length(), tokens, locations);
        }
    }

    private static void renameMemberInvocation(TextSnapshot doc, String text, String word,
                                               String receiver, int receiverStart, int wordStart,
                                               JsSyntaxTree tree, ScopeTree scopeTree, TokenStream tokens,
                                               List<LspLocation> locations) {
        if (tree == null || scopeTree == null) {
            addLocation(doc, text, wordStart, word.length(), locations);
            return;
        }

        int rScope = scopeTree.findScopeAt(receiverStart, tree);
        int[] resolved = scopeTree.lookupSymbol(receiver, rScope);

        int targetClassNodeId = -1;
        if (resolved != null) {
            int varNode = resolved[1];
            String typeName = tree.nodeTypeAnn[varNode];
            if (typeName != null) {
                targetClassNodeId = findClassByName(tree, typeName);
            }
        }

        if (targetClassNodeId <= 0) {
            // Receiver might be the class name itself for static methods (e.g. Student.getProfile())
            targetClassNodeId = findClassByName(tree, receiver);
        }

        if (targetClassNodeId <= 0) {
            // Find unique class declaring this member
            targetClassNodeId = findSingleClassDeclaringMember(tree, word);
        }

        if (targetClassNodeId > 0) {
            int memberNodeId = findMemberInClass(tree, targetClassNodeId, word);
            if (memberNodeId > 0) {
                renameClassMember(doc, text, word, targetClassNodeId, memberNodeId, tree, scopeTree, tokens, locations);
                return;
            } else if (hasThisPropertyInClass(tree, targetClassNodeId, word)) {
                renameThisProperty(doc, text, word, tree.nodeStart[targetClassNodeId], tree, scopeTree, tokens, locations);
                return;
            }
        }

        // Fallback: match receiver.<word> across the file
        scanMemberOccurrences(doc, text, word, receiver, 0, text.length(), tokens, locations);
    }

    private static void renameLexicalSymbol(TextSnapshot doc, String text, String word, int wordStart,
                                            JsSyntaxTree tree, ScopeTree scopeTree, TokenStream tokens,
                                            List<LspLocation> locations) {
        if (scopeTree == null || tree == null) return;
        int scopeId = scopeTree.findScopeAt(wordStart, tree);
        if (scopeId == -1) return;

        int[] entry = scopeTree.lookupSymbol(word, scopeId);
        if (entry == null) {
            // Check for generic type parameter in enclosing function, interface, class, or method
            if (renameGenericTypeParameter(doc, text, word, wordStart, tree, scopeTree, tokens, locations)) {
                return;
            }
            return;
        }

        int declScopeId = entry[0];
        int declNodeId = entry[1];
        int declType = entry[2];

        // Declaration site
        int wLen = word.length();
        if (declType == JsSyntaxTree.N_PARAM) {
            int paramStart = tree.nodeStart[declNodeId];
            addLocation(doc, text, paramStart, wLen, locations);
        } else {
            int dStart = tree.nodeStart[declNodeId];
            int dEnd = tree.nodeEnd[declNodeId];
            int nameIdx = findExactWord(text, word, dStart, dEnd);
            if (nameIdx != -1) {
                addLocation(doc, text, nameIdx, wLen, locations);
            }
        }

        // References within lexical scope
        int[] offsets = scopeTree.findAllReferences(word, declScopeId, tree);
        for (int nodeId : offsets) {
            int charOffset = tree.nodeStart[nodeId];
            // Skip member property accesses (e.g. this.word or obj.word)
            if (isPrecededByDot(tokens, text, charOffset)) {
                continue;
            }
            if (charOffset + wLen <= text.length() && text.regionMatches(charOffset, word, 0, wLen)) {
                addLocation(doc, text, charOffset, wLen, locations);
            }
        }

        // For interfaces and type aliases, scan file for all type reference occurrences
        if (declType == JsSyntaxTree.N_INTERFACE || declType == JsSyntaxTree.N_TYPE_ALIAS) {
            scanTypeOccurrences(doc, text, word, 0, text.length(), tokens, locations);
        }
    }

    private static boolean renameGenericTypeParameter(TextSnapshot doc, String text, String word, int wordStart,
                                                      JsSyntaxTree tree, ScopeTree scopeTree, TokenStream tokens,
                                                      List<LspLocation> locations) {
        if (tree == null || text == null || word == null) return false;
        int wLen = word.length();

        // 1. Find enclosing construct (interface, class, function, method, type alias)
        int enclosingNodeId = -1;
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type == JsSyntaxTree.N_INTERFACE || type == JsSyntaxTree.N_CLASS_DECL ||
                    type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC ||
                    type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_TYPE_ALIAS) {
                int s = tree.nodeStart[i];
                int e = tree.nodeEnd[i] > s ? tree.nodeEnd[i] : text.length();
                if (wordStart >= s && wordStart <= e) {
                    if (enclosingNodeId == -1 || (e - s < (tree.nodeEnd[enclosingNodeId] - tree.nodeStart[enclosingNodeId]))) {
                        enclosingNodeId = i;
                    }
                }
            }
        }

        if (enclosingNodeId <= 0) return false;

        int nodeStart = tree.nodeStart[enclosingNodeId];
        int nodeEnd = tree.nodeEnd[enclosingNodeId] > nodeStart ? tree.nodeEnd[enclosingNodeId] : text.length();

        // 2. Find generic parameter declaration <...word...> in the header of the construct
        int braceIdx = text.indexOf('{', nodeStart);
        if (braceIdx == -1 || braceIdx > nodeEnd) braceIdx = nodeEnd;
        int arrowIdx = text.indexOf("=>", nodeStart);
        if (arrowIdx != -1 && arrowIdx < braceIdx) braceIdx = arrowIdx;

        int angleOpen = text.indexOf('<', nodeStart);
        if (angleOpen == -1 || angleOpen > braceIdx) return false;
        int angleClose = text.indexOf('>', angleOpen);
        if (angleClose == -1 || angleClose > braceIdx) return false;

        String genericClause = text.substring(angleOpen, angleClose + 1);
        int declIdxInClause = findExactWord(genericClause, word, 0, genericClause.length());
        if (declIdxInClause == -1) return false;

        // 3. Declaration location found
        int declCharOffset = angleOpen + declIdxInClause;
        addLocation(doc, text, declCharOffset, wLen, locations);

        // 4. Find all usages of word within the enclosing construct scope [nodeStart, nodeEnd]
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_TYPE_REF || tree.nodeType[i] == JsSyntaxTree.N_IDENTIFIER) {
                int s = tree.nodeStart[i];
                if (s >= nodeStart && s < nodeEnd && word.equals(tree.nodeName[i])) {
                    if (!isPrecededByDot(tokens, text, s)) {
                        addLocation(doc, text, s, wLen, locations);
                    }
                }
            }
        }

        // Token scan within [nodeStart, nodeEnd] to capture type reference positions
        scanTypeOccurrences(doc, text, word, nodeStart, nodeEnd, tokens, locations);

        return true;
    }

    private static void scanTypeOccurrences(TextSnapshot doc, String text, String word,
                                            int startOffset, int endOffset,
                                            TokenStream tokens, List<LspLocation> locations) {
        int wLen = word.length();
        int s = Math.max(0, startOffset);
        int e = Math.min(text.length(), endOffset);
        while (s < e) {
            int idx = text.indexOf(word, s);
            if (idx == -1 || idx >= e) break;
            boolean validBefore = (idx == 0 || !Character.isJavaIdentifierPart(text.charAt(idx - 1)));
            boolean validAfter = (idx + wLen >= text.length() || !Character.isJavaIdentifierPart(text.charAt(idx + wLen)));
            if (validBefore && validAfter && !isPrecededByDot(tokens, text, idx)) {
                addLocation(doc, text, idx, wLen, locations);
            }
            s = idx + wLen;
        }
    }

    // -------------------------------------------------------------------------
    // Token scanning helpers
    // -------------------------------------------------------------------------

    private static void scanThisMemberOccurrences(TextSnapshot doc, String text, String word,
                                                  int startOffset, int endOffset,
                                                  TokenStream tokens, List<LspLocation> locations) {
        int len = Math.min(endOffset, text.length());
        int wLen = word.length();

        for (int i = Math.max(0, startOffset); i < len; ) {
            byte t = tokens.types[i];
            int tokenStart = tokens.tokenStart[i];
            int tokenEnd = i + 1;
            while (tokenEnd < len && tokens.tokenStart[tokenEnd] == tokenStart) {
                tokenEnd++;
            }

            if (t == TokenStream.TK_KEYWORD && (tokenEnd - tokenStart == 4) && "this".equals(text.substring(tokenStart, tokenEnd))) {
                int nextTok = tokenEnd;
                while (nextTok < len && (tokens.types[nextTok] == TokenStream.TK_WHITESPACE || tokens.types[nextTok] == TokenStream.TK_COMMENT)) {
                    nextTok++;
                }
                if (nextTok < len && tokens.types[nextTok] == TokenStream.TK_PUNCT && text.charAt(nextTok) == '.') {
                    int afterDot = nextTok + 1;
                    while (afterDot < len && (tokens.types[afterDot] == TokenStream.TK_WHITESPACE || tokens.types[afterDot] == TokenStream.TK_COMMENT)) {
                        afterDot++;
                    }
                    if (afterDot < len && tokens.types[afterDot] == TokenStream.TK_IDENTIFIER) {
                        int propStart = tokens.tokenStart[afterDot];
                        int propEnd = propStart;
                        while (propEnd < len && tokens.tokenStart[propEnd] == propStart) {
                            propEnd++;
                        }
                        if (propEnd - propStart == wLen && text.regionMatches(propStart, word, 0, wLen)) {
                            addLocation(doc, text, propStart, wLen, locations);
                            i = propEnd;
                            continue;
                        }
                    }
                }
            }
            i = tokenEnd;
        }
    }

    private static void scanMemberOccurrences(TextSnapshot doc, String text, String word,
                                              String targetReceiver,
                                              int startOffset, int endOffset,
                                              TokenStream tokens, List<LspLocation> locations) {
        int len = Math.min(endOffset, text.length());
        int wLen = word.length();
        int rLen = targetReceiver != null ? targetReceiver.length() : 0;

        for (int i = Math.max(0, startOffset); i < len; ) {
            byte t = tokens.types[i];
            int tokenStart = tokens.tokenStart[i];
            int tokenEnd = i + 1;
            while (tokenEnd < len && tokens.tokenStart[tokenEnd] == tokenStart) {
                tokenEnd++;
            }

            if (t == TokenStream.TK_IDENTIFIER || t == TokenStream.TK_KEYWORD) {
                boolean receiverMatches = false;
                if (targetReceiver == null) {
                    // Match any receiver except 'this'
                    receiverMatches = (tokenEnd - tokenStart != 4) || !"this".equals(text.substring(tokenStart, tokenEnd));
                } else if (tokenEnd - tokenStart == rLen && text.regionMatches(tokenStart, targetReceiver, 0, rLen)) {
                    receiverMatches = true;
                }

                if (receiverMatches) {
                    int nextTok = tokenEnd;
                    while (nextTok < len && (tokens.types[nextTok] == TokenStream.TK_WHITESPACE || tokens.types[nextTok] == TokenStream.TK_COMMENT)) {
                        nextTok++;
                    }
                    if (nextTok < len && tokens.types[nextTok] == TokenStream.TK_PUNCT && text.charAt(nextTok) == '.') {
                        int afterDot = nextTok + 1;
                        while (afterDot < len && (tokens.types[afterDot] == TokenStream.TK_WHITESPACE || tokens.types[afterDot] == TokenStream.TK_COMMENT)) {
                            afterDot++;
                        }
                        if (afterDot < len && tokens.types[afterDot] == TokenStream.TK_IDENTIFIER) {
                            int propStart = tokens.tokenStart[afterDot];
                            int propEnd = propStart;
                            while (propEnd < len && tokens.tokenStart[propEnd] == propStart) {
                                propEnd++;
                            }
                            if (propEnd - propStart == wLen && text.regionMatches(propStart, word, 0, wLen)) {
                                addLocation(doc, text, propStart, wLen, locations);
                                i = propEnd;
                                continue;
                            }
                        }
                    }
                }
            }
            i = tokenEnd;
        }
    }

    private static boolean isPrecededByDot(TokenStream tokens, String text, int offset) {
        int prev = findPrevSignificantToken(tokens, text, offset);
        return prev >= 0 && tokens.types[prev] == TokenStream.TK_PUNCT && text.charAt(tokens.tokenStart[prev]) == '.';
    }

    private static int findPrevSignificantToken(TokenStream tokens, String text, int offset) {
        int prev = offset - 1;
        while (prev >= 0) {
            byte t = tokens.types[prev];
            if (t != TokenStream.TK_WHITESPACE && t != TokenStream.TK_COMMENT) {
                return tokens.tokenStart[prev];
            }
            prev = tokens.tokenStart[prev] - 1;
        }
        return -1;
    }

    private static int findPrevSignificantTokenBefore(TokenStream tokens, String text, int offset) {
        int prev = offset - 1;
        while (prev >= 0) {
            byte t = tokens.types[prev];
            if (t != TokenStream.TK_WHITESPACE && t != TokenStream.TK_COMMENT) {
                return tokens.tokenStart[prev];
            }
            prev = tokens.tokenStart[prev] - 1;
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // AST & Scope Navigation Helpers
    // -------------------------------------------------------------------------

    private static int findEnclosingClass(JsSyntaxTree tree, ScopeTree scopeTree, int scopeId) {
        if (tree == null || scopeTree == null) return -1;
        int currScope = scopeId;
        int guard = 0;
        while (currScope > 0 && currScope < scopeTree.scopeCount && ++guard <= scopeTree.scopeCount) {
            int node = scopeTree.scopeNode[currScope];
            while (node > 0 && node < tree.nodeCount) {
                if (tree.nodeType[node] == JsSyntaxTree.N_CLASS_DECL) {
                    return node;
                }
                node = tree.nodeParent[node];
            }
            currScope = scopeTree.scopeParent[currScope];
        }
        return -1;
    }

    private static int findEnclosingFunction(JsSyntaxTree tree, ScopeTree scopeTree, int scopeId) {
        if (tree == null || scopeTree == null) return -1;
        int currScope = scopeId;
        int guard = 0;
        while (currScope > 0 && currScope < scopeTree.scopeCount && ++guard <= scopeTree.scopeCount) {
            int node = scopeTree.scopeNode[currScope];
            while (node > 0 && node < tree.nodeCount) {
                int type = tree.nodeType[node];
                if (type == JsSyntaxTree.N_FUNC_DECL || type == JsSyntaxTree.N_ARROW_FUNC || type == JsSyntaxTree.N_METHOD) {
                    return node;
                }
                node = tree.nodeParent[node];
            }
            currScope = scopeTree.scopeParent[currScope];
        }
        return -1;
    }

    private static int findClassByName(JsSyntaxTree tree, String className) {
        if (tree == null || className == null) return -1;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && className.equals(tree.nodeName[i])) {
                return i;
            }
        }
        return -1;
    }

    private static int findMemberInClass(JsSyntaxTree tree, int classNodeId, String memberName) {
        if (tree == null || classNodeId <= 0 || memberName == null) return -1;
        int child = tree.nodeChild[classNodeId];
        while (child > 0 && child < tree.nodeCount) {
            int type = tree.nodeType[child];
            if ((type == JsSyntaxTree.N_METHOD || type == JsSyntaxTree.N_GETTER ||
                    type == JsSyntaxTree.N_SETTER || type == JsSyntaxTree.N_PROPERTY) &&
                    memberName.equals(tree.nodeName[child])) {
                return child;
            }
            child = tree.nodeSibling[child];
        }
        return -1;
    }

    private static boolean hasThisPropertyInClass(JsSyntaxTree tree, int classNodeId, String memberName) {
        if (tree == null || classNodeId <= 0 || memberName == null) return false;
        String[] shape = tree.shapeTable.get(classNodeId);
        if (shape != null) {
            for (String prop : shape) {
                if (memberName.equals(prop)) return true;
            }
        }
        return false;
    }

    private static int findSingleClassDeclaringMember(JsSyntaxTree tree, String memberName) {
        if (tree == null || memberName == null) return -1;
        int matchedClass = -1;
        int matchCount = 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL) {
                if (findMemberInClass(tree, i, memberName) > 0 || hasThisPropertyInClass(tree, i, memberName)) {
                    matchedClass = i;
                    matchCount++;
                }
            }
        }
        return matchCount == 1 ? matchedClass : -1;
    }

    private static boolean isUniqueClassMemberInFile(JsSyntaxTree tree, String memberName) {
        if (tree == null || memberName == null) return false;
        int matchCount = 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL) {
                if (findMemberInClass(tree, i, memberName) > 0 || hasThisPropertyInClass(tree, i, memberName)) {
                    matchCount++;
                }
            }
        }
        return matchCount == 1;
    }

    private static List<String> findVariablesOfType(JsSyntaxTree tree, String className) {
        List<String> vars = new ArrayList<>();
        if (tree == null || className == null || className.isEmpty()) return vars;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_VAR_DECL) {
                String typeAnn = tree.nodeTypeAnn[i];
                if (className.equals(typeAnn) && tree.nodeName[i] != null && !"{destructure}".equals(tree.nodeName[i])) {
                    vars.add(tree.nodeName[i]);
                }
            }
        }
        return vars;
    }

    private static boolean isIdentifierSpan(JsSyntaxTree tree, int nodeId, String text, int wordStart, String word) {
        int start = tree.nodeStart[nodeId];
        int end = tree.nodeEnd[nodeId];
        int idx = text.indexOf(word, start);
        return idx == wordStart && (end <= 0 || idx < end);
    }

    private static void addDeclarationLocation(TextSnapshot doc, String text, String word,
                                               JsSyntaxTree tree, int memberNodeId,
                                               List<LspLocation> locations) {
        int start = tree.nodeStart[memberNodeId];
        int end = tree.nodeEnd[memberNodeId];
        int idx = text.indexOf(word, start);
        if (idx != -1 && (end <= 0 || idx < end)) {
            addLocation(doc, text, idx, word.length(), locations);
        }
    }

    private static void addLocation(TextSnapshot doc, String text, int charOffset, int length, List<LspLocation> locations) {
        if (charOffset < 0 || charOffset + length > text.length()) return;
        LspPosition start = SymbolExtractor.offsetToPosition(text, charOffset);
        LspPosition end = SymbolExtractor.offsetToPosition(text, charOffset + length);
        locations.add(new LspLocation(doc.getUri(), new LspRange(start, end)));
    }

    private static List<LspLocation> deduplicateLocations(List<LspLocation> locations) {
        if (locations == null || locations.isEmpty()) return Collections.emptyList();
        Set<String> seen = new HashSet<>();
        List<LspLocation> result = new ArrayList<>(locations.size());
        for (LspLocation loc : locations) {
            if (loc == null || loc.range == null || loc.range.start == null || loc.range.end == null) continue;
            String canonUri = canonicalUriKey(loc.uri);
            String key = (canonUri != null ? canonUri : loc.uri) + ":" + loc.range.start.line + ":" + loc.range.start.character + "-" +
                    loc.range.end.line + ":" + loc.range.end.character;
            if (seen.add(key)) {
                result.add(loc);
            }
        }
        return result;
    }

    private static String canonicalUriKey(String uri) {
        if (uri == null) return null;
        File f = FileUtils.uriToFile(uri);
        if (f != null) {
            try {
                return f.getCanonicalPath();
            } catch (Exception e) {
                return f.getAbsolutePath();
            }
        }
        return uri;
    }

    private static String extractWord(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return "";
        int start = Math.min(offset, text.length() - 1);
        if (start >= 0 && !isWordChar(text.charAt(start)) && start > 0 && isWordChar(text.charAt(start - 1))) {
            start--;
        }
        while (start > 0 && isWordChar(text.charAt(start - 1))) {
            start--;
        }
        int end = start;
        while (end < text.length() && isWordChar(text.charAt(end))) {
            end++;
        }
        return start < end ? text.substring(start, end) : "";
    }

    private static int findWordStart(String text, int offset) {
        if (text == null || offset < 0 || offset > text.length()) return -1;
        int start = Math.min(offset, text.length() - 1);
        if (start >= 0 && !isWordChar(text.charAt(start)) && start > 0 && isWordChar(text.charAt(start - 1))) {
            start--;
        }
        while (start > 0 && isWordChar(text.charAt(start - 1))) {
            start--;
        }
        return (start >= 0 && start < text.length() && isWordChar(text.charAt(start))) ? start : -1;
    }

    private static int findExactWord(String text, String word, int start, int end) {
        int wLen = word.length();
        int idx = text.indexOf(word, start);
        while (idx != -1 && (end <= 0 || idx < end)) {
            boolean leftOk = (idx == 0) || !isWordChar(text.charAt(idx - 1));
            boolean rightOk = (idx + wLen >= text.length()) || !isWordChar(text.charAt(idx + wLen));
            if (leftOk && rightOk) {
                return idx;
            }
            idx = text.indexOf(word, idx + 1);
        }
        return -1;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isNonRenamableKeyword(String word) {
        switch (word) {
            case "this":
            case "super":
            case "constructor":
            case "function":
            case "class":
            case "return":
            case "if":
            case "else":
            case "for":
            case "while":
            case "do":
            case "switch":
            case "case":
            case "default":
            case "break":
            case "continue":
            case "try":
            case "catch":
            case "finally":
            case "throw":
            case "new":
            case "delete":
            case "typeof":
            case "instanceof":
            case "void":
            case "in":
            case "of":
            case "var":
            case "let":
            case "const":
            case "import":
            case "export":
            case "from":
            case "as":
            case "true":
            case "false":
            case "null":
            case "undefined":
            case "string":
            case "number":
            case "boolean":
            case "any":
            case "unknown":
            case "never":
            case "symbol":
            case "bigint":
            case "object":
                return true;
            default:
                return false;
        }
    }
}
