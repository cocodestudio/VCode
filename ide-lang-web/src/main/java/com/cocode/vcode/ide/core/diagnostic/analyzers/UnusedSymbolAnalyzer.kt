package com.cocode.vcode.ide.core.diagnostic.analyzers

import com.cocode.vcode.ide.core.diagnostic.ProblemCode
import com.cocode.vcode.ide.core.diagnostic.util.TokenStream
import com.cocode.vcode.ide.core.language.js.JsCrossFileGraphExtractor
import com.cocode.vcode.ide.core.language.js.JsLexer
import com.cocode.vcode.ide.core.language.js.JsParser
import com.cocode.vcode.ide.core.language.js.JsSyntaxTree
import com.cocode.vcode.ide.core.lsp.CancellationToken
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndexService
import com.cocode.vcode.ide.core.lsp.model.Diagnostic
import com.cocode.vcode.ide.core.lsp.model.DiagnosticSeverity
import com.cocode.vcode.ide.core.lsp.model.DiagnosticTag
import com.cocode.vcode.ide.core.service.TextSnapshot

/**
 * Lexer- and AST-driven unused-symbol analyzer for JS/JSX/TS/TSX.
 * Enforces the full unused hierarchy:
 * - Unused variables, destructured bindings, and arrow/function-expression bindings
 * - Unused functions (including async/generator/TS overload groups)
 * - Unused classes (suppressing inner method diagnostics when the class itself is unused)
 * - Unused class methods (flagged ONLY when the enclosing class is used)
 * - Unused class/static/instance fields, constructor parameter properties, and `this.*` writes
 *   (flagged ALWAYS, distinguishing reads from write-only assignments)
 * - Unused TS interfaces, type aliases, and enums
 */
object UnusedSymbolAnalyzer {

    private class TokenTable(val starts: IntArray, val ends: IntArray, val types: ByteArray, val count: Int)

    private data class FuncDeclEntry(
        val nodeId: Int,
        val name: String,
        val parentId: Int,
        val nameStart: Int,
        val nameEnd: Int,
        val fullStart: Int,
        val fullEnd: Int,
        val bodyRange: IntRange?,
        val isExported: Boolean
    )

    private data class MethodEntry(
        val nodeId: Int,
        val name: String,
        val nodeType: Int,
        val isStatic: Boolean,
        val isPrivate: Boolean,
        val isOverrideOrAbstract: Boolean,
        val nameStart: Int,
        val nameEnd: Int,
        val fullStart: Int,
        val fullEnd: Int,
        val bodyRange: IntRange?
    )

    fun analyze(
        snapshot: TextSnapshot,
        text: String,
        sourceName: String,
        index: WorkspaceIndex?,
        graphInfo: JsCrossFileGraphExtractor.Result,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val rawTokens = JsLexer.tokenize(text) ?: return
        val tree = JsParser.parseFull(text, rawTokens) ?: return
        val tokens = buildTokenTable(text, rawTokens)
        val hostUri = snapshot.hostUri

        analyzeFunctions(text, sourceName, tree, tokens, index, graphInfo, hostUri, out, token)
        analyzeVariables(text, sourceName, tree, tokens, index, graphInfo, hostUri, out, token)
        analyzeClassesAndMembers(text, sourceName, tree, tokens, index, graphInfo, hostUri, out, token)
        analyzeTypes(text, sourceName, tree, tokens, index, graphInfo, hostUri, out, token)
    }

    private fun analyzeFunctions(
        text: String,
        sourceName: String,
        tree: JsSyntaxTree,
        tokens: TokenTable,
        index: WorkspaceIndex?,
        graphInfo: JsCrossFileGraphExtractor.Result,
        hostUri: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val groups = LinkedHashMap<String, MutableList<FuncDeclEntry>>()
        for (i in 1 until tree.nodeCount) {
            if (token != null && token.isCancelled) return
            if (tree.nodeType[i] != JsSyntaxTree.N_FUNC_DECL) continue
            val parent = tree.nodeParent[i]
            if (parent in 1 until tree.nodeCount) {
                val pType = tree.nodeType[parent]
                if (pType == JsSyntaxTree.N_VAR_DECL || pType == JsSyntaxTree.N_CLASS_DECL) continue
            }
            val name = tree.nodeName[i]
            if (name.isNullOrBlank() || name.startsWith("_") || !isIdent(name)) continue

            val declStart = tree.nodeStart[i].coerceIn(0, text.length)
            val declEnd = tree.nodeEnd[i].coerceIn(declStart, text.length)
            val nameSpan = findNameSpan(text, tokens, name, declStart, declEnd) ?: continue
            val fullStart = expandDeclStart(text, declStart, includeExport = true)
            val fullEnd = expandDeclEnd(text, declEnd)
            val bodyRange = findChildBlockRange(text, tree, i)
            val isExported = isSymbolExported(tree, i, name, graphInfo)

            val key = "$parent:$name"
            groups.getOrPut(key) { ArrayList() }.add(
                FuncDeclEntry(i, name, parent, nameSpan.first, nameSpan.last + 1, fullStart, fullEnd, bodyRange, isExported)
            )
        }

        for (entries in groups.values) {
            if (token != null && token.isCancelled) return
            val first = entries.first()
            val last = entries.last()
            val isExported = entries.any { it.isExported }
            if (isExported && isConsumedExternally(hostUri, first.name, index, graphInfo)) continue

            val excluded = entries.map { it.nameStart until it.nameEnd }
            val selfBodies = entries.mapNotNull { it.bodyRange }
            if (isIdentifierUsedOutside(text, tokens, first.name, excluded, selfBodies, allowMemberDot = false)) continue

            val range = DiagnosticAnalyzerHelpers.toRange(text, first.nameStart, first.nameEnd)
            val data = mapOf(
                "symbolKind" to "function",
                "name" to first.name,
                "ownerName" to "",
                "declStartOffset" to first.fullStart,
                "declEndOffset" to last.fullEnd,
                "isExported" to isExported,
                "isDestructured" to false,
                "isParameter" to false,
                "isMultiDeclarator" to false
            )
            out.add(
                Diagnostic(
                    range,
                    DiagnosticSeverity.WARNING,
                    ProblemCode.JS_UNUSED_FUNCTION.name,
                    sourceName,
                    "Function '${first.name}' is declared but never used",
                    listOf(DiagnosticTag.UNNECESSARY),
                    data
                )
            )
        }
    }

    private fun analyzeVariables(
        text: String,
        sourceName: String,
        tree: JsSyntaxTree,
        tokens: TokenTable,
        index: WorkspaceIndex?,
        graphInfo: JsCrossFileGraphExtractor.Result,
        hostUri: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        for (i in 1 until tree.nodeCount) {
            if (token != null && token.isCancelled) return
            if (tree.nodeType[i] != JsSyntaxTree.N_VAR_DECL) continue
            val parent = tree.nodeParent[i]
            if (parent in 1 until tree.nodeCount && tree.nodeType[parent] == JsSyntaxTree.N_IMPORT) continue

            val name = tree.nodeName[i]
            if (name.isNullOrBlank() || name == "{destructure}" || name == "[destructure]") continue
            if (name.startsWith("_") || !isIdent(name)) continue

            val isDestructured = parent in 1 until tree.nodeCount &&
                tree.nodeType[parent] == JsSyntaxTree.N_VAR_DECL &&
                (tree.nodeName[parent] == "{destructure}" || tree.nodeName[parent] == "[destructure]")

            val isExported = isSymbolExported(tree, i, name, graphInfo) ||
                (isDestructured && isSymbolExported(tree, parent, name, graphInfo))
            if (isExported && isConsumedExternally(hostUri, name, index, graphInfo)) continue

            val declStart = tree.nodeStart[i].coerceIn(0, text.length)
            val declEnd = tree.nodeEnd[i].coerceIn(declStart, text.length)
            val nameSpan = findNameSpan(text, tokens, name, declStart, declEnd) ?: continue
            val nameStart = nameSpan.first
            val nameEnd = nameSpan.last + 1

            // Check if RHS is an arrow function or function expression
            var funcChildId = -1
            var ch = tree.nodeChild[i]
            while (ch > 0 && ch < tree.nodeCount) {
                val cType = tree.nodeType[ch]
                if (cType == JsSyntaxTree.N_ARROW_FUNC || cType == JsSyntaxTree.N_FUNC_DECL) {
                    funcChildId = ch
                    break
                }
                ch = tree.nodeSibling[ch]
            }

            val selfBodies = if (funcChildId > 0) {
                val fs = tree.nodeStart[funcChildId].coerceIn(0, text.length)
                val fe = tree.nodeEnd[funcChildId].coerceIn(fs, text.length)
                listOf(fs until fe)
            } else {
                emptyList()
            }

            if (isIdentifierUsedOutside(text, tokens, name, listOf(nameStart until nameEnd), selfBodies, allowMemberDot = false)) {
                continue
            }

            val isFuncVar = funcChildId > 0
            val isMultiDecl = !isDestructured && hasSiblingVarDecl(tree, i, parent)
            val fullStart = if (isDestructured) nameStart else if (isMultiDecl) declStart else expandDeclStart(text, declStart, includeExport = true)
            val fullEnd = if (isDestructured) nameEnd else if (isMultiDecl) declEnd else expandDeclEnd(text, declEnd)

            val code = if (isFuncVar) ProblemCode.JS_UNUSED_FUNCTION.name else ProblemCode.JS_UNUSED_VARIABLE.name
            val msg = if (isFuncVar) {
                "Function '$name' is declared but never used"
            } else {
                "'$name' is declared but never used"
            }
            val data = mapOf(
                "symbolKind" to if (isFuncVar) "function" else "variable",
                "name" to name,
                "ownerName" to "",
                "declStartOffset" to fullStart,
                "declEndOffset" to fullEnd,
                "isExported" to isExported,
                "isDestructured" to isDestructured,
                "isParameter" to false,
                "isMultiDeclarator" to isMultiDecl
            )
            out.add(
                Diagnostic(
                    DiagnosticAnalyzerHelpers.toRange(text, nameStart, nameEnd),
                    DiagnosticSeverity.WARNING,
                    code,
                    sourceName,
                    msg,
                    listOf(DiagnosticTag.UNNECESSARY),
                    data
                )
            )
        }
    }

    private fun analyzeClassesAndMembers(
        text: String,
        sourceName: String,
        tree: JsSyntaxTree,
        tokens: TokenTable,
        index: WorkspaceIndex?,
        graphInfo: JsCrossFileGraphExtractor.Result,
        hostUri: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        for (i in 1 until tree.nodeCount) {
            if (token != null && token.isCancelled) return
            if (tree.nodeType[i] != JsSyntaxTree.N_CLASS_DECL) continue
            val className = tree.nodeName[i]
            if (className.isNullOrBlank() || !isIdent(className)) continue

            val classStart = tree.nodeStart[i].coerceIn(0, text.length)
            val classEnd = tree.nodeEnd[i].coerceIn(classStart, text.length)
            val nameSpan = findNameSpan(text, tokens, className, classStart, classEnd) ?: continue
            val classFullStart = expandDeclStart(text, classStart, includeExport = true)
            val classFullEnd = expandDeclEnd(text, classEnd)
            val isExported = isSymbolExported(tree, i, className, graphInfo)
            val isDefault = graphInfo.exports.defaultExportLocalName == className

            val classBodyRange = findClassBodyRange(text, classStart, classEnd)
            val usedSameFile = isIdentifierUsedOutside(
                text,
                tokens,
                className,
                listOf(nameSpan),
                if (classBodyRange != null) listOf(classBodyRange) else emptyList(),
                allowMemberDot = false
            )
            val usedExternally = isExported && isConsumedExternally(hostUri, className, index, graphInfo)
            val classUsed = usedSameFile || usedExternally

            if (!className.startsWith("_") && !classUsed) {
                out.add(
                    Diagnostic(
                        DiagnosticAnalyzerHelpers.toRange(text, nameSpan.first, nameSpan.last + 1),
                        DiagnosticSeverity.WARNING,
                        ProblemCode.JS_UNUSED_CLASS.name,
                        sourceName,
                        "Class '$className' is declared but never used",
                        listOf(DiagnosticTag.UNNECESSARY),
                        mapOf(
                            "symbolKind" to "class",
                            "name" to className,
                            "ownerName" to "",
                            "declStartOffset" to classFullStart,
                            "declEndOffset" to classFullEnd,
                            "isExported" to isExported,
                            "isDestructured" to false,
                            "isParameter" to false,
                            "isMultiDeclarator" to false
                        )
                    )
                )
            }

            // Rule 4: Methods are flagged ONLY when the enclosing class is used
            if (classUsed) {
                analyzeClassMethods(
                    text, sourceName, tree, tokens, i, className, isExported, isDefault, index, hostUri, out, token
                )
            }

            // Rule 5: Class/static/instance fields & constructor param properties are flagged ALWAYS
            analyzeClassProperties(
                text, sourceName, tree, tokens, i, className, isExported, isDefault, index, hostUri, out, token
            )
        }
    }

    private fun analyzeClassMethods(
        text: String,
        sourceName: String,
        tree: JsSyntaxTree,
        tokens: TokenTable,
        classNode: Int,
        className: String,
        classExported: Boolean,
        classIsDefault: Boolean,
        index: WorkspaceIndex?,
        hostUri: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val hasInheritance = !tree.nodeTypeAnn[classNode].isNullOrBlank()
        val groups = LinkedHashMap<String, MutableList<MethodEntry>>()

        var ch = tree.nodeChild[classNode]
        var guard = 0
        while (ch in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
            if (token != null && token.isCancelled) return
            val cType = tree.nodeType[ch]
            if (cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER) {
                val mName = tree.nodeName[ch]
                if (!mName.isNullOrBlank() &&
                    mName != "constructor" &&
                    mName != "toString" &&
                    mName != "valueOf" &&
                    mName != "toJSON" &&
                    mName != "{computed}" &&
                    !mName.startsWith("[Symbol.") &&
                    !mName.startsWith("_") &&
                    !mName.startsWith("#_")
                ) {
                    val mStart = tree.nodeStart[ch].coerceIn(0, text.length)
                    val mEnd = tree.nodeEnd[ch].coerceIn(mStart, text.length)
                    val headerEnd = text.indexOf('{', mStart).let { if (it in mStart..mEnd) it else mEnd }
                    val headerText = text.substring(mStart, headerEnd)
                    val isStatic = (tree.nodeExtra[ch] and JsSyntaxTree.FLAG_STATIC) != 0
                    val isPrivate = mName.startsWith("#") || Regex("""\bprivate\b""").containsMatchIn(headerText)
                    val isOverrideOrAbstract = Regex("""\b(override|abstract)\b""").containsMatchIn(headerText) ||
                        (hasInheritance && !isPrivate)
                    val lookupName = mName.removePrefix("#")
                    val nameSpan = findNameSpan(text, tokens, lookupName, mStart, headerEnd)
                    if (nameSpan != null) {
                        val actualNameStart = if (mName.startsWith("#") && nameSpan.first > 0 && text[nameSpan.first - 1] == '#') {
                            nameSpan.first - 1
                        } else {
                            nameSpan.first
                        }
                        val fullStart = expandMemberStart(text, mStart)
                        val fullEnd = expandDeclEnd(text, mEnd)
                        val bodyRange = findChildBlockRange(text, tree, ch)
                        val key = "$cType:$isStatic:$mName"
                        groups.getOrPut(key) { ArrayList() }.add(
                            MethodEntry(
                                ch, mName, cType, isStatic, isPrivate, isOverrideOrAbstract,
                                actualNameStart, nameSpan.last + 1, fullStart, fullEnd, bodyRange
                            )
                        )
                    }
                }
            }
            ch = tree.nodeSibling[ch]
        }

        for (entries in groups.values) {
            if (token != null && token.isCancelled) return
            val first = entries.first()
            val last = entries.last()
            if (entries.any { it.isOverrideOrAbstract }) continue

            val excluded = entries.map { it.nameStart until it.nameEnd }
            val selfBodies = entries.mapNotNull { it.bodyRange }
            val allowWrite = first.nodeType == JsSyntaxTree.N_SETTER || first.nodeType == JsSyntaxTree.N_GETTER
            if (isMemberReadInFile(text, tokens, first.name, excluded, selfBodies, allowWrite)) continue

            if (!first.isPrivate && classExported && index is WorkspaceIndexService &&
                index.crossFileUsageGraph.isMemberAccessedExternally(hostUri, className, classIsDefault, first.name)
            ) {
                continue
            }

            val (kindLabel, symbolKind) = when {
                first.isStatic -> "Static method" to "static_method"
                first.nodeType == JsSyntaxTree.N_GETTER -> "Getter" to "getter"
                first.nodeType == JsSyntaxTree.N_SETTER -> "Setter" to "setter"
                else -> "Method" to "method"
            }

            out.add(
                Diagnostic(
                    DiagnosticAnalyzerHelpers.toRange(text, first.nameStart, first.nameEnd),
                    DiagnosticSeverity.WARNING,
                    ProblemCode.JS_UNUSED_METHOD.name,
                    sourceName,
                    "$kindLabel '${first.name}' in class '$className' is declared but never used",
                    listOf(DiagnosticTag.UNNECESSARY),
                    mapOf(
                        "symbolKind" to symbolKind,
                        "name" to first.name,
                        "ownerName" to className,
                        "declStartOffset" to first.fullStart,
                        "declEndOffset" to last.fullEnd,
                        "isExported" to (classExported && !first.isPrivate),
                        "isDestructured" to false,
                        "isParameter" to false,
                        "isMultiDeclarator" to false
                    )
                )
            )
        }
    }

    private fun analyzeClassProperties(
        text: String,
        sourceName: String,
        tree: JsSyntaxTree,
        tokens: TokenTable,
        classNode: Int,
        className: String,
        classExported: Boolean,
        classIsDefault: Boolean,
        index: WorkspaceIndex?,
        hostUri: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        val declaredProps = HashSet<String>()
        var constructorNode = -1

        var ch = tree.nodeChild[classNode]
        var guard = 0
        while (ch in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
            if (token != null && token.isCancelled) return
            val cType = tree.nodeType[ch]
            if (cType == JsSyntaxTree.N_METHOD && tree.nodeName[ch] == "constructor") {
                constructorNode = ch
            } else if (cType == JsSyntaxTree.N_PROPERTY) {
                val pName = tree.nodeName[ch]
                if (!pName.isNullOrBlank() &&
                    pName != "{computed}" &&
                    pName != "{index_signature}" &&
                    !pName.startsWith("_") &&
                    !pName.startsWith("#_")
                ) {
                    declaredProps.add(pName)
                    val pStart = tree.nodeStart[ch].coerceIn(0, text.length)
                    val pEnd = tree.nodeEnd[ch].coerceIn(pStart, text.length)
                    val isStatic = (tree.nodeExtra[ch] and JsSyntaxTree.FLAG_STATIC) != 0
                    val headerText = text.substring(pStart, pEnd)
                    val isPrivate = pName.startsWith("#") || Regex("""\bprivate\b""").containsMatchIn(headerText)
                    val lookupName = pName.removePrefix("#")
                    val nameSpan = findNameSpan(text, tokens, lookupName, pStart, pEnd)
                    if (nameSpan != null) {
                        val actualNameStart = if (pName.startsWith("#") && nameSpan.first > 0 && text[nameSpan.first - 1] == '#') {
                            nameSpan.first - 1
                        } else {
                            nameSpan.first
                        }
                        val fullStart = expandMemberStart(text, pStart)
                        val fullEnd = expandDeclEnd(text, pEnd)
                        val isRead = isMemberReadInFile(
                            text, tokens, pName, listOf(actualNameStart until nameSpan.last + 1), emptyList(), allowWrite = false
                        )
                        val isExtRead = !isPrivate && classExported && index is WorkspaceIndexService &&
                            index.crossFileUsageGraph.isMemberAccessedExternally(hostUri, className, classIsDefault, pName)
                        if (!isRead && !isExtRead) {
                            val label = if (isStatic) "Static property" else "Property"
                            out.add(
                                Diagnostic(
                                    DiagnosticAnalyzerHelpers.toRange(text, actualNameStart, nameSpan.last + 1),
                                    DiagnosticSeverity.WARNING,
                                    ProblemCode.JS_UNUSED_PROPERTY.name,
                                    sourceName,
                                    "$label '$pName' in class '$className' is declared but never used",
                                    listOf(DiagnosticTag.UNNECESSARY),
                                    mapOf(
                                        "symbolKind" to if (isStatic) "static_property" else "property",
                                        "name" to pName,
                                        "ownerName" to className,
                                        "declStartOffset" to fullStart,
                                        "declEndOffset" to fullEnd,
                                        "isExported" to (classExported && !isPrivate),
                                        "isDestructured" to false,
                                        "isParameter" to false,
                                        "isMultiDeclarator" to false
                                    )
                                )
                            )
                        }
                    }
                }
            }
            ch = tree.nodeSibling[ch]
        }

        // Constructor parameter properties & `this.prop = value` assignments
        if (constructorNode > 0) {
            var pChild = tree.nodeChild[constructorNode]
            var pGuard = 0
            while (pChild in 1 until tree.nodeCount && ++pGuard <= tree.nodeCount) {
                if (token != null && token.isCancelled) return
                if (tree.nodeType[pChild] == JsSyntaxTree.N_PARAM &&
                    (tree.nodeExtra[pChild] and JsSyntaxTree.FLAG_PARAM_PROP) != 0
                ) {
                    val pName = tree.nodeName[pChild]
                    if (!pName.isNullOrBlank() && !pName.startsWith("_") && isIdent(pName)) {
                        declaredProps.add(pName)
                        val pStart = tree.nodeStart[pChild].coerceIn(0, text.length)
                        val pEnd = tree.nodeEnd[pChild].coerceIn(pStart, text.length)
                        val headerText = text.substring(pStart, pEnd)
                        val isPrivate = Regex("""\bprivate\b""").containsMatchIn(headerText)
                        val nameSpan = findNameSpan(text, tokens, pName, pStart, pEnd)
                        if (nameSpan != null) {
                            val isRead = isMemberReadInFile(
                                text, tokens, pName, listOf(nameSpan), emptyList(), allowWrite = false
                            )
                            val isExtRead = !isPrivate && classExported && index is WorkspaceIndexService &&
                                index.crossFileUsageGraph.isMemberAccessedExternally(hostUri, className, classIsDefault, pName)
                            if (!isRead && !isExtRead) {
                                out.add(
                                    Diagnostic(
                                        DiagnosticAnalyzerHelpers.toRange(text, nameSpan.first, nameSpan.last + 1),
                                        DiagnosticSeverity.WARNING,
                                        ProblemCode.JS_UNUSED_PROPERTY.name,
                                        sourceName,
                                        "Property '$pName' in class '$className' is declared but never used",
                                        listOf(DiagnosticTag.UNNECESSARY),
                                        mapOf(
                                            "symbolKind" to "param_property",
                                            "name" to pName,
                                            "ownerName" to className,
                                            "declStartOffset" to pStart,
                                            "declEndOffset" to pEnd,
                                            "isExported" to (classExported && !isPrivate),
                                            "isDestructured" to false,
                                            "isParameter" to true,
                                            "isMultiDeclarator" to false
                                        )
                                    )
                                )
                            }
                        }
                    }
                }
                pChild = tree.nodeSibling[pChild]
            }

            // Scan constructor body for `this.prop = val` writes not already declared
            val ctorBody = findChildBlockRange(text, tree, constructorNode)
            if (ctorBody != null) {
                scanConstructorThisWrites(
                    text, sourceName, tokens, ctorBody, className, classExported, classIsDefault, declaredProps, index, hostUri, out
                )
            }
        }
    }

    private fun scanConstructorThisWrites(
        text: String,
        sourceName: String,
        tokens: TokenTable,
        ctorBody: IntRange,
        className: String,
        classExported: Boolean,
        classIsDefault: Boolean,
        declaredProps: MutableSet<String>,
        index: WorkspaceIndex?,
        hostUri: String,
        out: MutableList<Diagnostic>
    ) {
        var idx = 0
        while (idx + 3 < tokens.count) {
            val s = tokens.starts[idx]
            if (s < ctorBody.first) {
                idx++
                continue
            }
            if (s > ctorBody.last) break

            if (tokenText(text, tokens, idx) == "this" &&
                tokenText(text, tokens, idx + 1) == "." &&
                (tokens.types[idx + 2] == TokenStream.TK_IDENTIFIER || tokens.types[idx + 2] == TokenStream.TK_KEYWORD) &&
                tokenText(text, tokens, idx + 3) == "="
            ) {
                val propName = tokenText(text, tokens, idx + 2)
                if (!propName.startsWith("_") && isIdent(propName) && declaredProps.add(propName)) {
                    val propStart = tokens.starts[idx + 2]
                    val propEnd = tokens.ends[idx + 2]
                    val stmtStart = tokens.starts[idx]
                    val stmtEnd = findStatementEnd(text, tokens, idx + 3)
                    val isRead = isMemberReadInFile(
                        text, tokens, propName, listOf(propStart until propEnd), emptyList(), allowWrite = false
                    )
                    val isExtRead = classExported && index is WorkspaceIndexService &&
                        index.crossFileUsageGraph.isMemberAccessedExternally(hostUri, className, classIsDefault, propName)
                    if (!isRead && !isExtRead) {
                        out.add(
                            Diagnostic(
                                DiagnosticAnalyzerHelpers.toRange(text, propStart, propEnd),
                                DiagnosticSeverity.WARNING,
                                ProblemCode.JS_UNUSED_PROPERTY.name,
                                sourceName,
                                "Property '$propName' in class '$className' is declared but never used",
                                listOf(DiagnosticTag.UNNECESSARY),
                                mapOf(
                                    "symbolKind" to "this_property",
                                    "name" to propName,
                                    "ownerName" to className,
                                    "declStartOffset" to stmtStart,
                                    "declEndOffset" to stmtEnd,
                                    "isExported" to classExported,
                                    "isDestructured" to false,
                                    "isParameter" to false,
                                    "isMultiDeclarator" to false
                                )
                            )
                        )
                    }
                }
            }
            idx++
        }
    }

    private fun analyzeTypes(
        text: String,
        sourceName: String,
        tree: JsSyntaxTree,
        tokens: TokenTable,
        index: WorkspaceIndex?,
        graphInfo: JsCrossFileGraphExtractor.Result,
        hostUri: String,
        out: MutableList<Diagnostic>,
        token: CancellationToken?
    ) {
        for (i in 1 until tree.nodeCount) {
            if (token != null && token.isCancelled) return
            val nType = tree.nodeType[i]
            if (nType != JsSyntaxTree.N_INTERFACE && nType != JsSyntaxTree.N_TYPE_ALIAS && nType != JsSyntaxTree.N_ENUM) {
                continue
            }
            val name = tree.nodeName[i]
            if (name.isNullOrBlank() || name.startsWith("_") || !isIdent(name)) continue
            val isExported = isSymbolExported(tree, i, name, graphInfo)
            if (isExported && isConsumedExternally(hostUri, name, index, graphInfo)) continue

            val declStart = tree.nodeStart[i].coerceIn(0, text.length)
            val declEnd = tree.nodeEnd[i].coerceIn(declStart, text.length)
            val nameSpan = findNameSpan(text, tokens, name, declStart, declEnd) ?: continue

            if (isIdentifierUsedOutside(text, tokens, name, listOf(nameSpan), emptyList(), allowMemberDot = false)) {
                continue
            }

            val (kindLabel, symbolKind) = when (nType) {
                JsSyntaxTree.N_INTERFACE -> "Interface" to "interface"
                JsSyntaxTree.N_ENUM -> "Enum" to "enum"
                else -> "Type" to "type"
            }

            val fullStart = expandDeclStart(text, declStart, includeExport = true)
            val fullEnd = expandDeclEnd(text, declEnd)

            out.add(
                Diagnostic(
                    DiagnosticAnalyzerHelpers.toRange(text, nameSpan.first, nameSpan.last + 1),
                    DiagnosticSeverity.WARNING,
                    ProblemCode.TS_UNUSED_TYPE.name,
                    sourceName,
                    "$kindLabel '$name' is declared but never used",
                    listOf(DiagnosticTag.UNNECESSARY),
                    mapOf(
                        "symbolKind" to symbolKind,
                        "name" to name,
                        "ownerName" to "",
                        "declStartOffset" to fullStart,
                        "declEndOffset" to fullEnd,
                        "isExported" to isExported,
                        "isDestructured" to false,
                        "isParameter" to false,
                        "isMultiDeclarator" to false
                    )
                )
            )
        }
    }

    private fun isSymbolExported(
        tree: JsSyntaxTree,
        nodeId: Int,
        name: String,
        graphInfo: JsCrossFileGraphExtractor.Result
    ): Boolean {
        val parent = tree.nodeParent[nodeId]
        if (parent in 1 until tree.nodeCount && tree.nodeType[parent] == JsSyntaxTree.N_EXPORT) return true
        return graphInfo.exports.namedExports.contains(name) ||
            graphInfo.exports.commonJsExports.contains(name) ||
            graphInfo.exports.classicGlobals.contains(name) ||
            graphInfo.exports.defaultExportLocalName == name
    }

    private fun isConsumedExternally(
        hostUri: String,
        name: String,
        index: WorkspaceIndex?,
        graphInfo: JsCrossFileGraphExtractor.Result
    ): Boolean {
        if (index == null) return false
        val isDefault = graphInfo.exports.defaultExportLocalName == name
        return index.isExportedSymbolConsumedExternally(hostUri, name, isDefault) ||
            (graphInfo.exports.classicGlobals.contains(name) &&
                index is WorkspaceIndexService &&
                index.crossFileUsageGraph.isClassicGlobalReferencedExternally(hostUri, name))
    }

    private fun isIdentifierUsedOutside(
        text: String,
        tokens: TokenTable,
        ident: String,
        excludedRanges: List<IntRange>,
        selfBodyRanges: List<IntRange>,
        allowMemberDot: Boolean
    ): Boolean {
        for (idx in 0 until tokens.count) {
            val tp = tokens.types[idx]
            if (tp != TokenStream.TK_IDENTIFIER && tp != TokenStream.TK_KEYWORD) continue
            val s = tokens.starts[idx]
            if (excludedRanges.any { s in it }) continue
            if (selfBodyRanges.any { s in it }) continue
            if (tokenText(text, tokens, idx) != ident) continue
            if (!allowMemberDot && idx > 0 && tokenText(text, tokens, idx - 1) == ".") continue
            return true
        }
        return false
    }

    private fun isMemberReadInFile(
        text: String,
        tokens: TokenTable,
        memberName: String,
        excludedRanges: List<IntRange>,
        selfBodyRanges: List<IntRange>,
        allowWrite: Boolean
    ): Boolean {
        val isPrivate = memberName.startsWith("#")
        val bare = memberName.removePrefix("#")

        for (idx in 0 until tokens.count) {
            val s = tokens.starts[idx]
            if (excludedRanges.any { s in it }) continue
            if (selfBodyRanges.any { s in it }) continue

            val slice = tokenText(text, tokens, idx)
            // 1. `.member` or `.#member`
            if (slice == "." && idx + 1 < tokens.count) {
                if (isPrivate) {
                    if (idx + 2 < tokens.count &&
                        tokenText(text, tokens, idx + 1) == "#" &&
                        tokenText(text, tokens, idx + 2) == bare
                    ) {
                        val afterIdx = idx + 3
                        if (!allowWrite && isPlainAssignmentOperator(text, tokens, afterIdx)) continue
                        return true
                    }
                } else {
                    val nextTp = tokens.types[idx + 1]
                    if ((nextTp == TokenStream.TK_IDENTIFIER || nextTp == TokenStream.TK_KEYWORD) &&
                        tokenText(text, tokens, idx + 1) == bare
                    ) {
                        val afterIdx = idx + 2
                        if (!allowWrite && isPlainAssignmentOperator(text, tokens, afterIdx)) continue
                        return true
                    }
                }
            }

            // 2. Bracket access `['member']` or `["member"]`
            if (!isPrivate && slice == "[" && idx + 2 < tokens.count &&
                tokens.types[idx + 1] == TokenStream.TK_STRING &&
                tokenText(text, tokens, idx + 2) == "]"
            ) {
                val raw = tokenText(text, tokens, idx + 1)
                if (raw.length >= 3 && (raw[0] == '\'' || raw[0] == '"') && raw[raw.length - 1] == raw[0]) {
                    if (raw.substring(1, raw.length - 1) == bare) {
                        val afterIdx = idx + 3
                        if (!allowWrite && isPlainAssignmentOperator(text, tokens, afterIdx)) continue
                        return true
                    }
                }
            }

            // 3. Object destructuring read: `const { member } = obj`
            if (!isPrivate && (slice == "const" || slice == "let" || slice == "var") &&
                idx + 1 < tokens.count && tokenText(text, tokens, idx + 1) == "{"
            ) {
                var j = idx + 2
                var depth = 1
                var expectKey = true
                while (j < tokens.count && depth > 0) {
                    val js = tokenText(text, tokens, j)
                    val jtp = tokens.types[j]
                    if (jtp == TokenStream.TK_PUNCT && js == "{") depth++
                    else if (jtp == TokenStream.TK_PUNCT && js == "}") depth--
                    else if (depth == 1) {
                        if (jtp == TokenStream.TK_PUNCT && js == ",") expectKey = true
                        else if (jtp == TokenStream.TK_PUNCT && js == ":") expectKey = false
                        else if (expectKey && (jtp == TokenStream.TK_IDENTIFIER || jtp == TokenStream.TK_KEYWORD)) {
                            if (js == bare) return true
                            expectKey = false
                        }
                    }
                    j++
                }
            }
        }
        return false
    }

    private fun isPlainAssignmentOperator(text: String, tokens: TokenTable, idx: Int): Boolean {
        if (idx >= tokens.count) return false
        return tokens.types[idx] == TokenStream.TK_OPERATOR && tokenText(text, tokens, idx) == "="
    }

    private fun hasSiblingVarDecl(tree: JsSyntaxTree, nodeId: Int, parentId: Int): Boolean {
        val prevSib = findPrevSibling(tree, nodeId, parentId)
        if (prevSib > 0 && tree.nodeType[prevSib] == JsSyntaxTree.N_VAR_DECL) return true
        val nextSib = tree.nodeSibling[nodeId]
        return nextSib > 0 && tree.nodeType[nextSib] == JsSyntaxTree.N_VAR_DECL
    }

    private fun findPrevSibling(tree: JsSyntaxTree, targetId: Int, parentId: Int): Int {
        if (parentId !in 0 until tree.nodeCount) return 0
        var ch = tree.nodeChild[parentId]
        var prev = 0
        var guard = 0
        while (ch in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
            if (ch == targetId) return prev
            prev = ch
            ch = tree.nodeSibling[ch]
        }
        return 0
    }

    private fun findChildBlockRange(text: String, tree: JsSyntaxTree, nodeId: Int): IntRange? {
        var ch = tree.nodeChild[nodeId]
        var guard = 0
        while (ch in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
            if (tree.nodeType[ch] == JsSyntaxTree.N_BLOCK) {
                val s = tree.nodeStart[ch].coerceIn(0, text.length)
                val e = tree.nodeEnd[ch].coerceIn(s, text.length)
                return s until e
            }
            ch = tree.nodeSibling[ch]
        }
        return null
    }

    private fun findClassBodyRange(text: String, classStart: Int, classEnd: Int): IntRange? {
        val open = text.indexOf('{', classStart)
        if (open !in classStart until classEnd) return null
        return open until classEnd
    }

    private fun findNameSpan(
        text: String,
        tokens: TokenTable,
        name: String,
        rangeStart: Int,
        rangeEnd: Int
    ): IntRange? {
        for (idx in 0 until tokens.count) {
            val s = tokens.starts[idx]
            if (s < rangeStart) continue
            if (s >= rangeEnd) break
            val tp = tokens.types[idx]
            if ((tp == TokenStream.TK_IDENTIFIER || tp == TokenStream.TK_KEYWORD) &&
                tokenText(text, tokens, idx) == name
            ) {
                return s until tokens.ends[idx]
            }
        }
        return null
    }

    private fun expandDeclStart(text: String, rawStart: Int, includeExport: Boolean): Int {
        var lineStart = text.lastIndexOf('\n', (rawStart - 1).coerceAtLeast(0))
        lineStart = if (rawStart == 0 || lineStart < 0) 0 else lineStart + 1
        val prefix = text.substring(lineStart, rawStart).trim()
        val modifiers = if (includeExport) {
            setOf("export", "default", "declare", "abstract", "async")
        } else {
            setOf("abstract", "async")
        }
        if (prefix.isNotEmpty() && prefix.split(Regex("\\s+")).all { it in modifiers }) {
            // Walk back to first non-space on this line
            var p = lineStart
            while (p < rawStart && (text[p] == ' ' || text[p] == '\t')) p++
            return p
        }
        return rawStart
    }

    private fun expandMemberStart(text: String, rawStart: Int): Int {
        var lineStart = text.lastIndexOf('\n', (rawStart - 1).coerceAtLeast(0))
        lineStart = if (rawStart == 0 || lineStart < 0) 0 else lineStart + 1
        val prefix = text.substring(lineStart, rawStart).trim()
        val mods = setOf("public", "private", "protected", "static", "readonly", "async", "abstract", "override")
        if (prefix.isNotEmpty() && prefix.split(Regex("\\s+")).all { it in mods }) {
            var p = lineStart
            while (p < rawStart && (text[p] == ' ' || text[p] == '\t')) p++
            return p
        }
        return rawStart
    }

    private fun expandDeclEnd(text: String, rawEnd: Int): Int {
        var e = rawEnd.coerceIn(0, text.length)
        while (e < text.length && (text[e] == ' ' || text[e] == '\t')) e++
        if (e < text.length && text[e] == ';') e++
        return e
    }

    private fun findStatementEnd(text: String, tokens: TokenTable, fromIdx: Int): Int {
        var paren = 0
        var brace = 0
        var bracket = 0
        var i = fromIdx
        while (i < tokens.count) {
            val s = tokenText(text, tokens, i)
            when (s) {
                "(" -> paren++
                ")" -> if (paren > 0) paren--
                "{" -> brace++
                "}" -> if (brace > 0) brace-- else return tokens.starts[i]
                "[" -> bracket++
                "]" -> if (bracket > 0) bracket--
                ";" -> if (paren == 0 && brace == 0 && bracket == 0) return tokens.ends[i]
            }
            if (i + 1 < tokens.count && paren == 0 && brace == 0 && bracket == 0) {
                val currEnd = tokens.ends[i]
                val nextStart = tokens.starts[i + 1]
                if (text.substring(currEnd, nextStart).contains('\n')) {
                    return currEnd
                }
            }
            i++
        }
        return text.length
    }

    private fun buildTokenTable(text: String, stream: TokenStream): TokenTable {
        val len = minOf(text.length, stream.length)
        val starts = IntArray(len)
        val ends = IntArray(len)
        val types = ByteArray(len)
        var count = 0
        var i = 0
        while (i < len) {
            val tp = stream.types[i]
            if (tp == TokenStream.TK_WHITESPACE || tp == TokenStream.TK_COMMENT) {
                i++
                continue
            }
            val start = stream.tokenStart[i].coerceIn(0, len)
            var end = i + 1
            while (end < len && stream.types[end] == tp && stream.tokenStart[end] == start) {
                end++
            }
            starts[count] = start
            ends[count] = end.coerceAtMost(len)
            types[count] = tp
            count++
            i = end
        }
        return TokenTable(starts, ends, types, count)
    }

    private fun tokenText(text: String, table: TokenTable, idx: Int): String =
        text.substring(table.starts[idx], table.ends[idx])

    private fun isIdent(s: String): Boolean {
        if (s.isEmpty() || !Character.isJavaIdentifierStart(s[0])) return false
        for (i in 1 until s.length) {
            if (!Character.isJavaIdentifierPart(s[i])) return false
        }
        return true
    }
}
