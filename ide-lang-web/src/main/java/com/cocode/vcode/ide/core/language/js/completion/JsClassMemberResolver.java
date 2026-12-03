package com.cocode.vcode.ide.core.language.js.completion;

import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex;
import com.cocode.vcode.ide.core.language.js.JsDocumentAnalysis;
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree;
import com.cocode.vcode.ide.core.language.js.ScopeTree;
import com.cocode.vcode.ide.core.lsp.model.CompletionItem;
import com.cocode.vcode.ide.core.lsp.presentation.CompletionPresentationNormalizer;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves class instance/static/inherited members, {@code this.} and {@code super.}
 * completions, inline object shapes, module namespaces, interfaces, and enums.
 */
public final class JsClassMemberResolver {

    private JsClassMemberResolver() {
    }

    public static List<CompletionItem> getMembersForNode(JsSyntaxTree tree, int nodeId, String word) {
        if (tree == null || nodeId <= 0) return new ArrayList<>();
        if (tree.nodeType[nodeId] == JsSyntaxTree.N_CLASS_DECL) {
            String className = tree.nodeName[nodeId];
            if (className == null || className.isEmpty()) className = "Class";
            List<CompletionItem> classMembers = buildClassMemberItems(tree, nodeId, className, false, false);
            if (word != null && !word.isEmpty()) {
                for (CompletionItem ci : classMembers) ci.setReplaceLength(word.length());
            }
            return classMembers;
        }
        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int rLen = word != null ? word.length() : 0;

        String[] shape = tree.shapeTable.get(nodeId);
        if (shape != null) {
            for (String key : shape) {
                if (key != null && !key.isEmpty() && seen.add(key)) {
                    CompletionItem ci = new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0);
                    CompletionPresentationNormalizer.applyKind(ci, "js.property");
                    ci.setReplaceLength(rLen);
                    items.add(ci);
                }
            }
        }

        int objLit = JsChainResolver.findChildObjectLiteral(tree, nodeId);
        if (objLit > 0) {
            String[] litShape = tree.shapeTable.get(objLit);
            if (litShape != null) {
                for (String key : litShape) {
                    if (key != null && !key.isEmpty() && seen.add(key)) {
                        CompletionItem ci = new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0);
                        CompletionPresentationNormalizer.applyKind(ci, "js.property");
                        ci.setReplaceLength(rLen);
                        items.add(ci);
                    }
                }
            }
            int pChild = tree.nodeChild[objLit];
            int pChildLoop = 0;
            while (pChild > 0 && pChild < tree.nodeCount && ++pChildLoop <= tree.nodeCount) {
                String propName = tree.nodeName[pChild];
                if (propName != null && !propName.isEmpty() && seen.add(propName)) {
                    int pType = tree.nodeType[pChild];
                    boolean isFunc = (pType == JsSyntaxTree.N_METHOD || pType == JsSyntaxTree.N_FUNC_DECL);
                    CompletionItem ci = new CompletionItem(
                            propName,
                            isFunc ? propName + "(|)" : propName,
                            "",
                            isFunc ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE,
                            0);
                    CompletionPresentationNormalizer.applyInlineAndKind(ci, isFunc ? "()" : null,
                            isFunc ? "js.method" : "js.property");
                    ci.setReplaceLength(rLen);
                    items.add(ci);
                }
                pChild = tree.nodeSibling[pChild];
            }
        }
        return items;
    }

    public static List<CompletionItem> getMembersForNamespace(JsSyntaxTree tree, String word) {
        if (tree == null) return new ArrayList<>();
        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int rLen = word != null ? word.length() : 0;
        for (int i = 1; i < tree.nodeCount; i++) {
            if (tree.nodeType[i] == JsSyntaxTree.N_EXPORT) {
                int child = tree.nodeChild[i];
                int childLoop = 0;
                while (child > 0 && child < tree.nodeCount && ++childLoop <= tree.nodeCount) {
                    String name = tree.nodeName[child];
                    if (name != null && !name.isEmpty() && seen.add(name)) {
                        int cType = tree.nodeType[child];
                        CompletionItem.Type type = (cType == JsSyntaxTree.N_FUNC_DECL || cType == JsSyntaxTree.N_ARROW_FUNC)
                                ? CompletionItem.Type.FUNCTION
                                : (cType == JsSyntaxTree.N_CLASS_DECL ? CompletionItem.Type.KEYWORD : CompletionItem.Type.VALUE);
                        CompletionItem ci = new CompletionItem(name, name, "", type, 0);
                        CompletionPresentationNormalizer.applyKind(ci, "js.export");
                        ci.setReplaceLength(rLen);
                        items.add(ci);
                    }
                    child = tree.nodeSibling[child];
                }
            }
        }
        return items;
    }

    public static boolean isCursorInsideClass(@Nullable JsSyntaxTree cachedTree, int dotPos, int classNodeId) {
        if (cachedTree == null || classNodeId <= 0 || classNodeId >= cachedTree.nodeCount) return false;
        return dotPos >= cachedTree.nodeStart[classNodeId] && dotPos <= cachedTree.nodeEnd[classNodeId];
    }

    public static int resolveEnclosingThisContainer(@Nullable JsSyntaxTree tree, @Nullable ScopeTree scopeTree, int dotPos) {
        if (tree == null || tree.nodeCount <= 1) return 0;

        int startNode = 0;
        if (scopeTree != null) {
            int scopeId = scopeTree.findScopeAt(dotPos, tree);
            if (scopeId > 0 && scopeId < scopeTree.scopeCount) {
                startNode = scopeTree.scopeNode[scopeId];
            }
        }
        if (startNode <= 0 || startNode >= tree.nodeCount) {
            startNode = tree.findNodeAt(dotPos);
        }

        int current = startNode;
        int loopGuard = 0;
        while (current > 0 && current < tree.nodeCount && ++loopGuard <= tree.nodeCount) {
            int type = tree.nodeType[current];
            if (type == JsSyntaxTree.N_OBJECT_LITERAL || type == JsSyntaxTree.N_CLASS_DECL) return current;
            current = tree.nodeParent[current];
        }

        int bestNode = 0;
        int bestSpan = Integer.MAX_VALUE;
        for (int i = 1; i < tree.nodeCount; i++) {
            int type = tree.nodeType[i];
            if (type != JsSyntaxTree.N_OBJECT_LITERAL && type != JsSyntaxTree.N_CLASS_DECL) continue;
            int s = tree.nodeStart[i];
            int e = tree.nodeEnd[i];
            if (dotPos >= s && dotPos <= e && (e - s) < bestSpan) {
                bestSpan = e - s;
                bestNode = i;
            }
        }
        return bestNode;
    }

    public static List<CompletionItem> getCurrentClassMembers(@NonNull JsDocumentAnalysis analysis, int dotPos) {
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        if (cachedTree == null || cachedScopeTree == null) return new ArrayList<>();

        int containerNode = resolveEnclosingThisContainer(cachedTree, cachedScopeTree, dotPos);
        if (containerNode <= 0 || containerNode >= cachedTree.nodeCount) return new ArrayList<>();

        int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
        int nodeId = (scopeId > 0 && scopeId < cachedScopeTree.scopeCount) ? cachedScopeTree.scopeNode[scopeId] : 0;
        if (nodeId <= 0) nodeId = cachedTree.findNodeAt(dotPos);

        boolean inStaticMethod = false;
        int current = nodeId;
        int guard = 0;
        while (current > 0 && current < cachedTree.nodeCount && current != containerNode && ++guard <= cachedTree.nodeCount) {
            if ((cachedTree.nodeType[current] == JsSyntaxTree.N_METHOD || cachedTree.nodeType[current] == JsSyntaxTree.N_PROPERTY)
                    && (cachedTree.nodeExtra[current] & JsSyntaxTree.FLAG_STATIC) != 0) {
                inStaticMethod = true;
            }
            current = cachedTree.nodeParent[current];
        }

        if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_OBJECT_LITERAL) {
            List<CompletionItem> items = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            String[] shape = cachedTree.shapeTable.get(containerNode);
            if (shape != null) {
                for (String key : shape) {
                    if (key != null && !key.isEmpty() && seen.add(key)) {
                        items.add(CompletionPresentationNormalizer.applyKind(
                                new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0), "js.property"));
                    }
                }
            }
            int child = cachedTree.nodeChild[containerNode];
            int childGuard = 0;
            while (child > 0 && child < cachedTree.nodeCount && ++childGuard <= cachedTree.nodeCount) {
                String propName = cachedTree.nodeName[child];
                if (propName != null && !propName.isEmpty() && seen.add(propName)) {
                    int pType = cachedTree.nodeType[child];
                    boolean isFunc = (pType == JsSyntaxTree.N_METHOD || pType == JsSyntaxTree.N_FUNC_DECL);
                    CompletionItem item = new CompletionItem(
                            propName,
                            isFunc ? propName + "(|)" : propName,
                            "",
                            isFunc ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE,
                            0);
                    CompletionPresentationNormalizer.applyInlineAndKind(item, isFunc ? "()" : null,
                            isFunc ? "js.method" : "js.property");
                    items.add(item);
                }
                child = cachedTree.nodeSibling[child];
            }
            return items;
        }

        if (cachedTree.nodeType[containerNode] == JsSyntaxTree.N_CLASS_DECL) {
            String className = cachedTree.nodeName[containerNode];
            if (className == null || className.isEmpty()) className = "this";
            return buildClassMemberItems(cachedTree, containerNode, className, inStaticMethod, true);
        }
        return new ArrayList<>();
    }

    public static List<CompletionItem> getSuperClassMembers(@NonNull JsDocumentAnalysis analysis, int dotPos) {
        JsSyntaxTree cachedTree = analysis.getSyntaxTree();
        ScopeTree cachedScopeTree = analysis.getScopeTree();
        if (cachedTree == null || cachedScopeTree == null) return new ArrayList<>();

        int scopeId = cachedScopeTree.findScopeAt(dotPos, cachedTree);
        int current = cachedScopeTree.scopeNode[scopeId];
        int classNodeId = -1;
        boolean inStaticMethod = false;
        while (current > 0 && current < cachedTree.nodeCount) {
            if ((cachedTree.nodeType[current] == JsSyntaxTree.N_METHOD || cachedTree.nodeType[current] == JsSyntaxTree.N_PROPERTY)
                    && (cachedTree.nodeExtra[current] & JsSyntaxTree.FLAG_STATIC) != 0) {
                inStaticMethod = true;
            }
            if (cachedTree.nodeType[current] == JsSyntaxTree.N_CLASS_DECL) {
                classNodeId = current;
                break;
            }
            current = cachedTree.nodeParent[current];
        }
        if (classNodeId <= 0) return new ArrayList<>();

        String superName = cachedTree.nodeTypeAnn[classNodeId];
        if (superName == null || superName.isEmpty()) return new ArrayList<>();

        List<CompletionItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean foundLocal = false;
        for (int i = 1; i < cachedTree.nodeCount; i++) {
            if (cachedTree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && superName.equals(cachedTree.nodeName[i])) {
                collectClassMembers(cachedTree, i, superName, seen, new HashSet<>(), items, 0, inStaticMethod, false);
                foundLocal = true;
                break;
            }
        }
        if (!foundLocal) {
            List<CompletionItem> externalMembers = WorkspaceIndex.getInstance().getClassMembers(superName);
            if (externalMembers != null && !externalMembers.isEmpty()) {
                for (CompletionItem m : externalMembers) {
                    String name = JsBuiltinMemberCatalog.getBaseMemberName(m.getLabel());
                    if (!name.isEmpty() && !seen.contains(name)
                            && !JsBuiltinMemberCatalog.isIgnoredClassMember(name) && !name.startsWith("#")) {
                        boolean extIsStatic = m.isStaticMember() || (m.getDetail() != null && m.getDetail().contains("static"));
                        if (extIsStatic == inStaticMethod) {
                            seen.add(name);
                            CompletionItem superItem = new CompletionItem(
                                    name,
                                    m.getInsertText(),
                                    "",
                                    m.getType(),
                                    0);
                            String inline = m.getType() == CompletionItem.Type.FUNCTION ? "()" : null;
                            CompletionPresentationNormalizer.applyOrigin(superItem, inline, superName);
                            items.add(superItem);
                        }
                    }
                }
            }
        }
        return items;
    }

    public static List<CompletionItem> getLocalClassMembers(@Nullable JsSyntaxTree cachedTree, String className) {
        if (cachedTree == null) return new ArrayList<>();
        for (int i = 1; i < cachedTree.nodeCount; i++) {
            if (cachedTree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && className.equals(cachedTree.nodeName[i])) {
                return buildClassMemberItems(cachedTree, i, className, false, false);
            }
        }
        return new ArrayList<>();
    }

    public static List<CompletionItem> buildClassMemberItems(
            JsSyntaxTree tree,
            int classNodeId,
            String className,
            boolean isStatic,
            boolean allowPrivate) {
        List<CompletionItem> items = new ArrayList<>();
        if (tree == null || classNodeId <= 0 || classNodeId >= tree.nodeCount) return items;
        collectClassMembers(tree, classNodeId, className, new HashSet<>(), new HashSet<>(), items, 0, isStatic, allowPrivate);
        return items;
    }

    public static boolean isStaticMemberOfClass(JsSyntaxTree tree, int classNodeId, String name) {
        if (tree == null || classNodeId <= 0 || name == null) return false;
        int child = tree.nodeChild[classNodeId];
        int count = 0;
        while (child > 0 && child < tree.nodeCount && ++count <= tree.nodeCount) {
            if (name.equals(tree.nodeName[child]) && (tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) != 0) {
                return true;
            }
            child = tree.nodeSibling[child];
        }
        return false;
    }

    public static boolean isPrecededByNewlineAfterDot(String text, int dotPos, String memberName) {
        if (text == null || memberName == null || dotPos <= 0 || dotPos > text.length()) return false;
        int memberEnd = dotPos - 1;
        while (memberEnd >= 0 && Character.isWhitespace(text.charAt(memberEnd))) memberEnd--;
        if (memberEnd < 0) return false;
        int memberStart = memberEnd + 1 - memberName.length();
        if (memberStart < 0 || !text.substring(memberStart, memberEnd + 1).equals(memberName)) return false;

        int p = memberStart - 1;
        boolean hasNewline = false;
        while (p >= 0) {
            char c = text.charAt(p);
            if (c == '\n' || c == '\r') hasNewline = true;
            else if (c == '.') return hasNewline;
            else if (!Character.isWhitespace(c)) break;
            p--;
        }
        return false;
    }

    private static void collectClassMembers(
            JsSyntaxTree tree,
            int classNodeId,
            String targetClassName,
            Set<String> seen,
            Set<String> visitedClasses,
            List<CompletionItem> items,
            int depth,
            boolean isStatic,
            boolean allowPrivate) {
        if (depth > 10 || classNodeId <= 0 || classNodeId >= tree.nodeCount) return;

        String currentClassName = tree.nodeName[classNodeId];
        if (currentClassName != null && !currentClassName.isEmpty() && !visitedClasses.add(currentClassName)) {
            return;
        }

        int child = tree.nodeChild[classNodeId];
        int childCount = 0;
        while (child > 0 && child < tree.nodeCount && ++childCount <= tree.nodeCount) {
            int type = tree.nodeType[child];
            String name = tree.nodeName[child];
            if (!isStatic && type == JsSyntaxTree.N_METHOD && "constructor".equals(name)) {
                int pChild = tree.nodeChild[child];
                int pGuard = 0;
                while (pChild > 0 && pChild < tree.nodeCount && ++pGuard <= tree.nodeCount) {
                    if (tree.nodeType[pChild] == JsSyntaxTree.N_PARAM
                            && (tree.nodeExtra[pChild] & JsSyntaxTree.FLAG_PARAM_PROP) != 0) {
                        String pName = tree.nodeName[pChild];
                        if (pName != null && !pName.isEmpty() && seen.add(pName)) {
                            CompletionItem ci = new CompletionItem(pName, pName, "", CompletionItem.Type.VALUE, 0);
                            CompletionPresentationNormalizer.applyOrigin(ci, null, targetClassName);
                            ci.setProximityBoost(140);
                            items.add(ci);
                        }
                    }
                    pChild = tree.nodeSibling[pChild];
                }
            } else if (name != null && !name.isEmpty() && !seen.contains(name) && !JsBuiltinMemberCatalog.isIgnoredClassMember(name)) {
                boolean memberIsPrivate = name.startsWith("#");
                boolean memberIsStatic = (tree.nodeExtra[child] & JsSyntaxTree.FLAG_STATIC) != 0;
                if ((!memberIsPrivate || allowPrivate) && (memberIsStatic == isStatic)) {
                    if (type == JsSyntaxTree.N_METHOD) {
                        seen.add(name);
                        CompletionItem ci = new CompletionItem(name, name + "()", "", CompletionItem.Type.FUNCTION, name.length() + 1);
                        CompletionPresentationNormalizer.applyOrigin(ci, "()", targetClassName);
                        ci.setProximityBoost(140);
                        items.add(ci);
                    } else if (type == JsSyntaxTree.N_PROPERTY || type == JsSyntaxTree.N_GETTER || type == JsSyntaxTree.N_SETTER) {
                        seen.add(name);
                        CompletionItem ci = new CompletionItem(name, name, "", CompletionItem.Type.VALUE, 0);
                        CompletionPresentationNormalizer.applyOrigin(ci, null, targetClassName);
                        ci.setProximityBoost(140);
                        items.add(ci);
                    }
                }
            }
            child = tree.nodeSibling[child];
        }

        if (!isStatic) {
            String[] shape = tree.shapeTable.get(classNodeId);
            if (shape != null) {
                for (String key : shape) {
                    if (key != null && !key.isEmpty() && !JsBuiltinMemberCatalog.isIgnoredClassMember(key)) {
                        if ((!key.startsWith("#") || allowPrivate)
                                && !isStaticMemberOfClass(tree, classNodeId, key) && seen.add(key)) {
                            CompletionItem ci = new CompletionItem(key, key, "", CompletionItem.Type.VALUE, 0);
                            CompletionPresentationNormalizer.applyOrigin(ci, null, targetClassName);
                            ci.setProximityBoost(140);
                            items.add(ci);
                        }
                    }
                }
            }
        }

        String superName = tree.nodeTypeAnn[classNodeId];
        if (superName != null && !superName.isEmpty()) {
            boolean found = false;
            for (int i = 1; i < tree.nodeCount; i++) {
                if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && superName.equals(tree.nodeName[i])) {
                    collectClassMembers(tree, i, superName, seen, visitedClasses, items, depth + 1, isStatic, false);
                    found = true;
                    break;
                }
            }
            if (!found && depth <= 10) {
                List<CompletionItem> externalMembers = WorkspaceIndex.getInstance().getClassMembers(superName);
                if (externalMembers != null && !externalMembers.isEmpty()) {
                    for (CompletionItem m : externalMembers) {
                        String name = JsBuiltinMemberCatalog.getBaseMemberName(m.getLabel());
                        if (!name.isEmpty() && !seen.contains(name)
                                && !JsBuiltinMemberCatalog.isIgnoredClassMember(name) && !name.startsWith("#")) {
                            boolean extIsStatic = m.isStaticMember() || (m.getDetail() != null && m.getDetail().contains("static"));
                            if (extIsStatic == isStatic) {
                                seen.add(name);
                                CompletionItem extItem = new CompletionItem(name, m.getInsertText(), "", m.getType(), 0);
                                String inline = m.getType() == CompletionItem.Type.FUNCTION ? "()" : null;
                                CompletionPresentationNormalizer.applyOrigin(extItem, inline, superName);
                                items.add(extItem);
                            }
                        }
                    }
                }
            }
        }
    }

    public static List<CompletionItem> getEnumMembers(JsSyntaxTree tree, int enumNodeId, String word) {
        List<CompletionItem> members = new ArrayList<>();
        if (tree == null || enumNodeId <= 0) return members;
        int childId = tree.nodeChild[enumNodeId];
        int childLoop = 0;
        int rLen = word != null ? word.length() : 0;
        while (childId > 0 && childId < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[childId] == JsSyntaxTree.N_PROPERTY) {
                String mem = tree.nodeName[childId];
                if (mem != null && !mem.isEmpty()) {
                    CompletionItem ci = new CompletionItem(mem, mem, "", CompletionItem.Type.VALUE, 0);
                    CompletionPresentationNormalizer.applyKind(ci, "js.enum");
                    ci.setReplaceLength(rLen);
                    members.add(ci);
                }
            }
            childId = tree.nodeSibling[childId];
        }
        return members;
    }

    public static List<CompletionItem> getInterfaceMembers(JsSyntaxTree tree, int ifaceNodeId, String word) {
        Map<String, CompletionItem> outMap = new LinkedHashMap<>();
        collectInterfaceMembers(tree, ifaceNodeId, outMap, new HashSet<>(), word != null ? word : "");
        return new ArrayList<>(outMap.values());
    }

    private static void collectInterfaceMembers(
            JsSyntaxTree tree,
            int ifaceNodeId,
            Map<String, CompletionItem> outMap,
            Set<Integer> visited,
            String word) {
        if (tree == null || ifaceNodeId <= 0 || !visited.add(ifaceNodeId)) return;
        int childId = tree.nodeChild[ifaceNodeId];
        int childLoop = 0;
        while (childId > 0 && childId < tree.nodeCount && ++childLoop <= tree.nodeCount) {
            if (tree.nodeType[childId] == JsSyntaxTree.N_PROPERTY || tree.nodeType[childId] == JsSyntaxTree.N_METHOD) {
                String mem = tree.nodeName[childId];
                if (mem != null && !mem.isEmpty() && !outMap.containsKey(mem)) {
                    boolean isMethod = tree.nodeType[childId] == JsSyntaxTree.N_METHOD;
                    CompletionItem.Type type = isMethod ? CompletionItem.Type.FUNCTION : CompletionItem.Type.VALUE;
                    CompletionItem ci = new CompletionItem(mem, mem, "", type, 0);
                    CompletionPresentationNormalizer.applyInlineAndKind(ci, isMethod ? "()" : null,
                            isMethod ? "js.method" : "js.property");
                    ci.setReplaceLength(word.length());
                    outMap.put(mem, ci);
                }
            }
            childId = tree.nodeSibling[childId];
        }
        String extendsName = tree.nodeTypeAnn[ifaceNodeId];
        if (extendsName != null && !extendsName.isEmpty()) {
            for (int i = 1; i < tree.nodeCount; i++) {
                int id = tree.nodesByOffset != null && i < tree.nodesByOffset.length ? tree.nodesByOffset[i] : i;
                if ((tree.nodeType[id] == JsSyntaxTree.N_INTERFACE || tree.nodeType[id] == JsSyntaxTree.N_CLASS_DECL)
                        && extendsName.equals(tree.nodeName[id])) {
                    collectInterfaceMembers(tree, id, outMap, visited, word);
                    break;
                }
            }
        }
    }
}
