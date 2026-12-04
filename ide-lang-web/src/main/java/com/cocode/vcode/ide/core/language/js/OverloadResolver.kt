package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.language.ParseResult
import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.LspLocation
import com.cocode.vcode.ide.core.lsp.ModuleResolver
import com.cocode.vcode.ide.core.lsp.model.ParameterInformation
import com.cocode.vcode.ide.core.lsp.model.SignatureInformation
import java.io.File
import java.util.regex.Pattern

/**
 * Unified Kotlin overload resolver for JS/TS functions, class methods, constructors,
 * and interface methods across same-file and cross-file boundaries (ES modules,
 * default/aliased/namespace imports, cycle-guarded barrel re-exports, and CommonJS).
 */
object OverloadResolver {

    enum class DeclKind {
        FUNCTION,
        METHOD,
        CONSTRUCTOR,
        INTERFACE_METHOD,
        ARROW
    }

    data class ParamSpec(
        val name: String,
        val typeAnn: String?,
        val isOptionalOrDefault: Boolean,
        val isRest: Boolean,
        val isThisParam: Boolean
    ) {
        fun displayLabel(): String {
            val base = buildString {
                if (isRest) append("...")
                append(name)
                if (isOptionalOrDefault && !isRest && !name.endsWith("?")) append("?")
            }
            return if (!typeAnn.isNullOrBlank()) "$base: $typeAnn" else base
        }
    }

    data class OverloadDecl(
        val nodeId: Int,
        val kind: DeclKind,
        val params: List<ParamSpec>,
        val returnType: String?,
        val signatureLabel: String,
        val docInfo: DocCommentParser.DocCommentInfo?,
        val isImplementation: Boolean
    ) {
        val minArgs: Int
            get() = params.count { !it.isThisParam && !it.isRest && !it.isOptionalOrDefault }

        val maxArgs: Int
            get() = if (isVariadic) Int.MAX_VALUE else params.count { !it.isThisParam && !it.isRest }

        val isVariadic: Boolean
            get() = params.any { it.isRest }

        fun acceptsArgCount(argCount: Int, hasSpreadArg: Boolean): Boolean {
            if (hasSpreadArg) {
                return isVariadic || argCount <= maxArgs
            }
            return argCount >= minArgs && (isVariadic || argCount <= maxArgs)
        }

        fun toSignatureInformation(fallbackDoc: String): SignatureInformation {
            val runtimeParams = params.filter { !it.isThisParam }
            val paramInfos = runtimeParams.map { p ->
                val pDoc = docInfo?.paramDocs?.get(p.name)
                    ?: docInfo?.paramTypes?.get(p.name)?.let { "Type: $it" }
                ParameterInformation(p.displayLabel(), pDoc)
            }
            val docText = docInfo?.description?.takeIf { it.isNotBlank() } ?: fallbackDoc
            return SignatureInformation(signatureLabel, docText, paramInfos)
        }
    }

    data class ResolvedOverloadSet(
        val symbolName: String,
        val targetUri: String,
        val source: String,
        val tree: JsSyntaxTree,
        val overloads: List<OverloadDecl>,
        val isCrossFile: Boolean
    ) {
        fun toSignatureInfos(fallbackDoc: String): List<SignatureInformation> =
            overloads.map { it.toSignatureInformation(fallbackDoc) }
    }

    private val PAT_REEXPORT_NAMED = Pattern.compile(
        """export\s*\{([^}]+)\}\s*from\s*['"]([^'"]+)['"]"""
    )
    private val PAT_REEXPORT_ALL = Pattern.compile(
        """export\s*\*\s*from\s*['"]([^'"]+)['"]"""
    )

    @JvmStatic
    fun resolveCallOverloads(
        identifier: String?,
        callOffset: Int,
        currentFile: File?,
        currentUri: String?,
        source: String?,
        tree: JsSyntaxTree?,
        scopeTree: ScopeTree?,
        index: WorkspaceIndex?
    ): ResolvedOverloadSet? {
        if (identifier.isNullOrBlank() || tree == null || source == null) return null
        val trimmedId = identifier.trim().trimStart('.')
        if (trimmedId.isEmpty()) return null

        val dotIdx = findTopLevelLastDot(trimmedId)
        val baseName = if (dotIdx >= 0) trimmedId.substring(dotIdx + 1) else stripGenericSuffix(trimmedId.removePrefix("new ").trim())
        val resolvedUri = currentUri ?: currentFile?.absolutePath.orEmpty()
        val sTree = scopeTree ?: ScopeTree.build(tree)
        val scopeId = sTree.findScopeAt(callOffset.coerceIn(0, source.length), tree)

        // 1. Member calls (this.m, super.m, mod.m, obj.m, ClassName.m, new Api(...).m, getApi().m)
        if (dotIdx >= 0) {
            val receiver = trimmedId.substring(0, dotIdx).trim()
            if (receiver.startsWith("new ") || receiver.startsWith("(new ") || receiver.endsWith(")")) {
                val inferredReceiverType = resolveReceiverExpressionType(
                    receiver, callOffset, currentFile, resolvedUri, source, tree, sTree, index
                )
                if (!inferredReceiverType.isNullOrBlank() && !inferredReceiverType.startsWith("@")) {
                    resolveClassByName(
                        inferredReceiverType, callOffset, currentFile, resolvedUri, source, tree, sTree, index
                    )?.let { (cTree, cSource, cUri, cNode, cScope, cCross) ->
                        if (cTree.nodeType[cNode] == JsSyntaxTree.N_INTERFACE) {
                            return resolveInterfaceMethodOverloads(cTree, cSource, cUri, cNode, baseName, cCross)
                        }
                        return resolveClassMethodOverloads(
                            cTree, cSource, cUri, cNode, baseName, cScope, currentFile, index, cCross
                        )
                    }
                }
            }
            if (receiver == "this") {
                val encClass = findEnclosingClass(tree, callOffset)
                if (encClass > 0) {
                    return resolveClassMethodOverloads(
                        tree, source, resolvedUri, encClass, baseName,
                        sTree, currentFile, index, isCrossFile = false
                    )
                }
            } else if (receiver == "super") {
                val encClass = findEnclosingClass(tree, callOffset)
                if (encClass > 0) {
                    val superName = tree.nodeTypeAnn[encClass]
                    if (!superName.isNullOrBlank() && !superName.startsWith("@")) {
                        resolveClassByName(
                            superName, callOffset, currentFile, resolvedUri, source, tree, sTree, index
                        )?.let { (cTree, cSource, cUri, cNode, cScope, cCross) ->
                            return resolveClassMethodOverloads(
                                cTree, cSource, cUri, cNode, baseName, cScope, currentFile, index, cCross
                            )
                        }
                    }
                } else {
                    val inferredClass = inferNewExprClassName(source, callOffset, receiver)
                    if (inferredClass != null) {
                        resolveClassByName(
                            inferredClass, callOffset, currentFile, resolvedUri, source, tree, sTree, index
                        )?.let { (cTree, cSource, cUri, cNode, cScope, cCross) ->
                            return resolveClassMethodOverloads(
                                cTree, cSource, cUri, cNode, baseName, cScope, currentFile, index, cCross
                            )
                        }
                    }
                }
            }

            // Namespace import (`import * as mod from './a'; mod.parse(...)`) or CommonJS `const mod = require('./a')`
            val recResolved = sTree.lookupSymbol(receiver, scopeId, callOffset, tree)
            if (recResolved != null && recResolved[1] in 1 until tree.nodeCount) {
                val recNode = recResolved[1]
                val recAnn = tree.nodeTypeAnn[recNode]
                if (recAnn != null && (recAnn.startsWith("@IMPORT:") || recAnn.startsWith("@REQUIRE:"))) {
                    val modPath = extractModulePath(recAnn)
                    if (modPath != null) {
                        resolveModuleExportOverloads(
                            baseName, resolvedUri, modPath, currentFile, index, HashSet(), 0
                        )?.let { return it }
                    }
                }

                // Local object literal or interface-typed receiver
                if (tree.nodeType[recNode] == JsSyntaxTree.N_INTERFACE) {
                    return resolveInterfaceMethodOverloads(tree, source, resolvedUri, recNode, baseName, false)
                }
                if (!recAnn.isNullOrBlank() && !recAnn.startsWith("@")) {
                    val cleanType = normalizeType(recAnn)
                    if (cleanType != null) {
                        // Try class or interface in current file or cross-file
                        resolveClassByName(
                            cleanType, callOffset, currentFile, resolvedUri, source, tree, sTree, index
                        )?.let { (cTree, cSource, cUri, cNode, cScope, cCross) ->
                            if (cTree.nodeType[cNode] == JsSyntaxTree.N_INTERFACE) {
                                return resolveInterfaceMethodOverloads(cTree, cSource, cUri, cNode, baseName, cCross)
                            }
                            return resolveClassMethodOverloads(
                                cTree, cSource, cUri, cNode, baseName, cScope, currentFile, index, cCross
                            )
                        }
                    }
                } else {
                    val inferredClass = inferNewExprClassName(source, callOffset, receiver)
                    if (inferredClass != null) {
                        resolveClassByName(
                            inferredClass, callOffset, currentFile, resolvedUri, source, tree, sTree, index
                        )?.let { (cTree, cSource, cUri, cNode, cScope, cCross) ->
                            return resolveClassMethodOverloads(
                                cTree, cSource, cUri, cNode, baseName, cScope, currentFile, index, cCross
                            )
                        }
                    }
                }
            }

            // Static or instance class method via JsSemanticLinter's receiver resolver
            val rm = JsSemanticLinter.resolveInstanceMethod(
                receiver, baseName, callOffset, currentFile, source, tree, sTree, index
            )
            if (rm != null && rm.tree != null && rm.methodNode in 1 until rm.tree.nodeCount) {
                val ownerClass = findParentOfType(rm.tree, rm.methodNode, JsSyntaxTree.N_CLASS_DECL)
                if (ownerClass > 0) {
                    val targetSource = if (rm.isCrossFile) {
                        findSourceForTree(rm.tree, index, currentFile, source)
                    } else {
                        source
                    }
                    val targetUri = if (rm.isCrossFile) "" else resolvedUri
                    return resolveClassMethodOverloads(
                        rm.tree, targetSource, targetUri, ownerClass, baseName,
                        ScopeTree.build(rm.tree), currentFile, index, rm.isCrossFile
                    )
                }
            }
            return null
        }

        // 2. Direct identifier call: resolve in ScopeTree first
        val resolved = sTree.lookupSymbol(baseName, scopeId, callOffset, tree)
        if (resolved != null && resolved[1] in 1 until tree.nodeCount) {
            val declScope = resolved[0]
            val declNode = resolved[1]
            val declType = tree.nodeType[declNode]
            val typeAnn = tree.nodeTypeAnn[declNode]

            if (typeAnn != null && (typeAnn.startsWith("@IMPORT:") || typeAnn.startsWith("@REQUIRE:") || typeAnn.startsWith("@REQUIRE_PROP:"))) {
                val (modPath, expName) = parseImportAnnotation(typeAnn, baseName)
                if (modPath != null) {
                    return resolveModuleExportOverloads(
                        expName, resolvedUri, modPath, currentFile, index, HashSet(), 0
                    )
                }
                return null
            }

            if (declType == JsSyntaxTree.N_FUNC_DECL) {
                val nodes = collectSameScopeFuncNodes(tree, sTree, declScope, baseName)
                val decls = filterOverloadDecls(
                    nodes.map { buildOverloadDecl(source, tree, it, baseName, DeclKind.FUNCTION) }
                )
                if (decls.isNotEmpty()) {
                    return ResolvedOverloadSet(baseName, resolvedUri, source, tree, decls, isCrossFile = false)
                }
            } else if (declType == JsSyntaxTree.N_CLASS_DECL) {
                return resolveConstructorOverloads(tree, source, resolvedUri, declNode, baseName, sTree, currentFile, index, false)
            } else if (declType == JsSyntaxTree.N_VAR_DECL) {
                val child = tree.nodeChild[declNode]
                if (child in 1 until tree.nodeCount) {
                    val ct = tree.nodeType[child]
                    if (ct == JsSyntaxTree.N_CLASS_DECL) {
                        return resolveConstructorOverloads(tree, source, resolvedUri, child, baseName, sTree, currentFile, index, false)
                    } else if (ct == JsSyntaxTree.N_FUNC_DECL || ct == JsSyntaxTree.N_ARROW_FUNC) {
                        val kind = if (ct == JsSyntaxTree.N_ARROW_FUNC) DeclKind.ARROW else DeclKind.FUNCTION
                        val decl = buildOverloadDecl(source, tree, child, baseName, kind)
                        return ResolvedOverloadSet(baseName, resolvedUri, source, tree, listOf(decl), isCrossFile = false)
                    }
                }
            } else if (declType == JsSyntaxTree.N_ARROW_FUNC) {
                val decl = buildOverloadDecl(source, tree, declNode, baseName, DeclKind.ARROW)
                return ResolvedOverloadSet(baseName, resolvedUri, source, tree, listOf(decl), isCrossFile = false)
            }
        }

        // 3. Cross-file fallback via WorkspaceIndex (classic globals or unimported project symbols)
        if (index != null) {
            val defs = index.findDefinitions(baseName)
            for (loc in defs) {
                val uri = loc.uri ?: continue
                val targetFile = File(uri)
                val pr = JsCstSupport.getOrParseJsFile(index, targetFile) ?: continue
                val tTree = pr.tree ?: continue
                val tSrc = pr.source ?: continue
                val tNodes = JsExportTable.findAllTopLevelDecls(tTree, baseName)
                if (tNodes.isNotEmpty()) {
                    val firstType = tTree.nodeType[tNodes[0]]
                    if (firstType == JsSyntaxTree.N_CLASS_DECL) {
                        return resolveConstructorOverloads(tTree, tSrc, uri, tNodes[0], baseName, pr.scopeTree, targetFile, index, true)
                    }
                    val fnNodes = tNodes.filter { tTree.nodeType[it] == JsSyntaxTree.N_FUNC_DECL || tTree.nodeType[it] == JsSyntaxTree.N_ARROW_FUNC }
                    if (fnNodes.isNotEmpty()) {
                        val decls = filterOverloadDecls(
                            fnNodes.map {
                                val k = if (tTree.nodeType[it] == JsSyntaxTree.N_ARROW_FUNC) DeclKind.ARROW else DeclKind.FUNCTION
                                buildOverloadDecl(tSrc, tTree, it, baseName, k)
                            }
                        )
                        return ResolvedOverloadSet(baseName, uri, tSrc, tTree, decls, isCrossFile = true)
                    }
                }
            }
        }

        return null
    }

    private fun findTopLevelLastDot(expr: String): Int {
        var pDepth = 0
        var bDepth = 0
        var aDepth = 0
        var quote: Char = 0.toChar()
        var i = expr.length - 1
        while (i >= 0) {
            val c = expr[i]
            if (quote != 0.toChar()) {
                if (c == quote && (i == 0 || expr[i - 1] != '\\')) quote = 0.toChar()
                i--
                continue
            }
            when (c) {
                '\'', '"', '`' -> quote = c
                ')' -> pDepth++
                '(' -> if (pDepth > 0) pDepth--
                ']' -> bDepth++
                '[' -> if (bDepth > 0) bDepth--
                '>' -> aDepth++
                '<' -> if (aDepth > 0) aDepth--
                '.' -> if (pDepth == 0 && bDepth == 0 && aDepth == 0) return i
            }
            i--
        }
        return -1
    }

    private fun stripGenericSuffix(name: String): String {
        val idx = name.indexOf('<')
        return if (idx > 0 && name.endsWith(">")) name.substring(0, idx).trim() else name
    }

    private fun resolveReceiverExpressionType(
        receiver: String,
        callOffset: Int,
        currentFile: File?,
        currentUri: String,
        source: String,
        tree: JsSyntaxTree,
        scopeTree: ScopeTree,
        index: WorkspaceIndex?
    ): String? {
        var expr = receiver.trim()
        while (expr.startsWith("(") && expr.endsWith(")")) {
            expr = expr.substring(1, expr.length - 1).trim()
        }
        if (expr.endsWith(")")) {
            val openP = findMatchingOpenParen(expr)
            if (openP > 0) {
                val calleePart = expr.substring(0, openP).trim()
                val argsRaw = expr.substring(openP + 1, expr.length - 1).trim()
                val argCount = if (argsRaw.isEmpty()) 0 else splitTopLevelArgs(argsRaw).size
                if (calleePart.startsWith("new ") && findTopLevelLastDot(calleePart) < 0) {
                    val cls = stripGenericSuffix(calleePart.removePrefix("new ").trim())
                    return cls.ifEmpty { null }
                }
                val ovSet = resolveCallOverloads(
                    calleePart, callOffset, currentFile, currentUri, source, tree, scopeTree, index
                )
                val ovRet = resolveReturnTypeForCall(ovSet, argCount, emptyList())
                if (!ovRet.isNullOrBlank()) {
                    return ovRet
                }
            }
        }
        val inferred = JsTypeInference.inferFromText(expr, tree, scopeTree, null)
        return normalizeType(inferred)
    }

    private fun findMatchingOpenParen(expr: String): Int {
        var depth = 0
        var quote = 0.toChar()
        for (i in expr.length - 1 downTo 0) {
            val c = expr[i]
            if (quote != 0.toChar()) {
                if (c == quote && (i == 0 || expr[i - 1] != '\\')) quote = 0.toChar()
                continue
            }
            if (c == '\'' || c == '"' || c == '`') quote = c
            else if (c == ')') depth++
            else if (c == '(') {
                depth--
                if (depth == 0) return i
            }
        }
        return -1
    }

    private fun splitTopLevelArgs(argsRaw: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var start = 0
        var quote = 0.toChar()
        for (i in argsRaw.indices) {
            val c = argsRaw[i]
            if (quote != 0.toChar()) {
                if (c == quote && (i == 0 || argsRaw[i - 1] != '\\')) quote = 0.toChar()
                continue
            }
            when (c) {
                '\'', '"', '`' -> quote = c
                '(', '[', '{', '<' -> depth++
                ')', ']', '}', '>' -> if (depth > 0) depth--
                ',' -> if (depth == 0) {
                    out.add(argsRaw.substring(start, i).trim())
                    start = i + 1
                }
            }
        }
        if (start < argsRaw.length) out.add(argsRaw.substring(start).trim())
        return out
    }

    @JvmStatic
    fun resolveModuleExportOverloads(
        expName: String,
        fromUri: String,
        modPath: String,
        currentFile: File?,
        index: WorkspaceIndex?,
        visitedUris: MutableSet<String>,
        depth: Int
    ): ResolvedOverloadSet? {
        if (depth > 8 || index == null) return null
        val loc = ModuleResolver.resolveModulePath(fromUri, modPath) ?: return null
        val targetUri = loc.uri ?: return null
        if (!visitedUris.add(targetUri)) return null

        val targetFile = File(targetUri)
        val pr = JsCstSupport.getOrParseJsFile(index, targetFile) ?: return null
        val tTree = pr.tree ?: return null
        val tSrc = pr.source ?: return null

        val expNodes = JsExportTable.findAllExportNodes(tTree, expName)
        if (expNodes.isNotEmpty()) {
            val firstNode = expNodes[0]
            val firstType = tTree.nodeType[firstNode]
            if (firstType == JsSyntaxTree.N_CLASS_DECL) {
                return resolveConstructorOverloads(
                    tTree, tSrc, targetUri, firstNode, expName, pr.scopeTree, targetFile, index, isCrossFile = true
                )
            }
            if (firstType == JsSyntaxTree.N_INTERFACE) {
                // Interface exported directly; return empty overload set unless called as method
                return null
            }
            val fnNodes = expNodes.mapNotNull { n ->
                when (tTree.nodeType[n]) {
                    JsSyntaxTree.N_FUNC_DECL, JsSyntaxTree.N_ARROW_FUNC -> n
                    JsSyntaxTree.N_VAR_DECL -> {
                        val ch = tTree.nodeChild[n]
                        if (ch in 1 until tTree.nodeCount &&
                            (tTree.nodeType[ch] == JsSyntaxTree.N_FUNC_DECL || tTree.nodeType[ch] == JsSyntaxTree.N_ARROW_FUNC)
                        ) ch else null
                    }
                    else -> null
                }
            }
            if (fnNodes.isNotEmpty()) {
                val decls = filterOverloadDecls(
                    fnNodes.map {
                        val k = if (tTree.nodeType[it] == JsSyntaxTree.N_ARROW_FUNC) DeclKind.ARROW else DeclKind.FUNCTION
                        buildOverloadDecl(tSrc, tTree, it, expName, k)
                    }
                )
                return ResolvedOverloadSet(expName, targetUri, tSrc, tTree, decls, isCrossFile = true)
            }
            // If `expNodes[0]` is a class wrapped in `var/const Foo = class {}`
            if (firstType == JsSyntaxTree.N_VAR_DECL) {
                val ch = tTree.nodeChild[firstNode]
                if (ch in 1 until tTree.nodeCount && tTree.nodeType[ch] == JsSyntaxTree.N_CLASS_DECL) {
                    return resolveConstructorOverloads(
                        tTree, tSrc, targetUri, ch, expName, pr.scopeTree, targetFile, index, isCrossFile = true
                    )
                }
            }
        }

        // Follow barrel re-exports: `export { foo [as bar] } from './x'`
        val namedMatcher = PAT_REEXPORT_NAMED.matcher(tSrc)
        while (namedMatcher.find()) {
            val specList = namedMatcher.group(1) ?: continue
            val reMod = namedMatcher.group(2) ?: continue
            for (part in specList.split(',')) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue
                val asParts = trimmed.split(Regex("""\s+as\s+"""))
                val orig = asParts[0].trim()
                val exported = if (asParts.size >= 2) asParts[1].trim() else orig
                if (exported == expName) {
                    resolveModuleExportOverloads(
                        orig, targetUri, reMod, targetFile, index, visitedUris, depth + 1
                    )?.let { return it }
                }
            }
        }

        // Follow `export * from './x'`
        val starMatcher = PAT_REEXPORT_ALL.matcher(tSrc)
        while (starMatcher.find()) {
            val reMod = starMatcher.group(1) ?: continue
            resolveModuleExportOverloads(
                expName, targetUri, reMod, targetFile, index, visitedUris, depth + 1
            )?.let { return it }
        }

        return null
    }

    @JvmStatic
    fun resolveClassMethodOverloads(
        tree: JsSyntaxTree,
        source: String,
        uri: String,
        classNodeId: Int,
        methodName: String,
        scopeTree: ScopeTree?,
        currentFile: File?,
        index: WorkspaceIndex?,
        isCrossFile: Boolean
    ): ResolvedOverloadSet? {
        val methodNodes = collectMethodNodesInClass(tree, classNodeId, methodName)
        if (methodNodes.isNotEmpty()) {
            val decls = filterOverloadDecls(
                methodNodes.map { buildOverloadDecl(source, tree, it, methodName, DeclKind.METHOD) }
            )
            return ResolvedOverloadSet(methodName, uri, source, tree, decls, isCrossFile)
        }
        val superName = tree.nodeTypeAnn[classNodeId]
        if (!superName.isNullOrBlank() && !superName.startsWith("@")) {
            resolveClassByName(
                superName, tree.nodeStart[classNodeId], currentFile, uri, source, tree, scopeTree, index
            )?.let { (sTree, sSource, sUri, sNode, sScope, sCross) ->
                return resolveClassMethodOverloads(
                    sTree, sSource, sUri, sNode, methodName, sScope, currentFile, index, isCrossFile || sCross
                )
            }
        }
        return null
    }

    @JvmStatic
    fun resolveConstructorOverloads(
        tree: JsSyntaxTree,
        source: String,
        uri: String,
        classNodeId: Int,
        className: String,
        scopeTree: ScopeTree?,
        currentFile: File?,
        index: WorkspaceIndex?,
        isCrossFile: Boolean
    ): ResolvedOverloadSet? {
        val ctorNodes = collectMethodNodesInClass(tree, classNodeId, "constructor")
        if (ctorNodes.isNotEmpty()) {
            val decls = filterOverloadDecls(
                ctorNodes.map { buildOverloadDecl(source, tree, it, className, DeclKind.CONSTRUCTOR) }
            )
            return ResolvedOverloadSet(className, uri, source, tree, decls, isCrossFile)
        }
        val superName = tree.nodeTypeAnn[classNodeId]
        if (!superName.isNullOrBlank() && !superName.startsWith("@")) {
            resolveClassByName(
                superName, tree.nodeStart[classNodeId], currentFile, uri, source, tree, scopeTree, index
            )?.let { (sTree, sSource, sUri, sNode, sScope, sCross) ->
                return resolveConstructorOverloads(
                    sTree, sSource, sUri, sNode, className, sScope, currentFile, index, isCrossFile || sCross
                )
            }
            // Superclass unresolved (e.g. external library) -> return null so we don't assume 0 args
            return null
        }
        // Default ES6 constructor takes 0 args
        val defaultDecl = OverloadDecl(
            nodeId = classNodeId,
            kind = DeclKind.CONSTRUCTOR,
            params = emptyList(),
            returnType = className,
            signatureLabel = "constructor $className()",
            docInfo = DocCommentParser.extractDoc(source, tree.nodeStart[classNodeId]),
            isImplementation = true
        )
        return ResolvedOverloadSet(className, uri, source, tree, listOf(defaultDecl), isCrossFile)
    }

    @JvmStatic
    fun resolveInterfaceMethodOverloads(
        tree: JsSyntaxTree,
        source: String,
        uri: String,
        ifaceNodeId: Int,
        methodName: String,
        isCrossFile: Boolean
    ): ResolvedOverloadSet? {
        val nodes = collectMethodNodesInClass(tree, ifaceNodeId, methodName)
        if (nodes.isEmpty()) return null
        val decls = filterOverloadDecls(
            nodes.map { buildOverloadDecl(source, tree, it, methodName, DeclKind.INTERFACE_METHOD) }
        )
        return ResolvedOverloadSet(methodName, uri, source, tree, decls, isCrossFile)
    }

    @JvmStatic
    fun selectBestActiveSignatureIndex(overloads: List<OverloadDecl>, argIndex: Int): Int {
        if (overloads.isEmpty()) return 0
        for (idx in overloads.indices) {
            val ov = overloads[idx]
            val runtimeCount = ov.params.count { !it.isThisParam }
            if (ov.isVariadic || argIndex < runtimeCount || (argIndex == 0 && runtimeCount == 0)) {
                return idx
            }
        }
        return 0
    }

    @JvmStatic
    fun resolveReturnTypeForCall(
        overloadSet: ResolvedOverloadSet?,
        passedArgCount: Int,
        passedArgTypes: List<String?>
    ): String? {
        if (overloadSet == null || overloadSet.overloads.isEmpty()) return null
        val candidates = overloadSet.overloads.filter { it.acceptsArgCount(passedArgCount, false) }
        val pool = if (candidates.isNotEmpty()) candidates else overloadSet.overloads
        var best = pool[0]
        var bestScore = -1
        for (ov in pool) {
            var score = 0
            val runtimeParams = ov.params.filter { !it.isThisParam }
            for (idx in passedArgTypes.indices) {
                val actualT = passedArgTypes[idx]?.lowercase() ?: continue
                val expectedT = runtimeParams.getOrNull(idx)?.typeAnn?.lowercase() ?: continue
                if (expectedT == actualT || expectedT.contains(actualT)) {
                    score += 2
                }
            }
            if (score > bestScore) {
                bestScore = score
                best = ov
            }
        }
        return normalizeType(best.returnType)
    }

    private fun filterOverloadDecls(all: List<OverloadDecl>): List<OverloadDecl> {
        if (all.size <= 1) return all
        val sigOnly = all.filter { !it.isImplementation }
        return if (sigOnly.size >= 2) sigOnly else all
    }

    private fun buildOverloadDecl(
        source: String,
        tree: JsSyntaxTree,
        declNode: Int,
        displayName: String,
        kind: DeclKind
    ): OverloadDecl {
        val params = ArrayList<ParamSpec>()
        var child = tree.nodeChild[declNode]
        var guard = 0
        var hasBlock = false
        while (child in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
            val cType = tree.nodeType[child]
            if (cType == JsSyntaxTree.N_PARAM) {
                val pName = tree.nodeName[child] ?: "arg"
                val extra = tree.nodeExtra[child]
                val isRest = (extra and JsSyntaxTree.FLAG_REST) != 0 || pName.startsWith("...")
                val isOpt = (extra and JsSyntaxTree.FLAG_DEFAULT) != 0 || pName.contains("=") || pName.endsWith("?")
                val isThis = params.isEmpty() && pName == "this"
                val pType = normalizeType(tree.nodeTypeAnn[child])
                params.add(
                    ParamSpec(
                        name = pName.removePrefix("...").removeSuffix("?"),
                        typeAnn = pType,
                        isOptionalOrDefault = isOpt,
                        isRest = isRest,
                        isThisParam = isThis
                    )
                )
            } else if (cType == JsSyntaxTree.N_BLOCK) {
                hasBlock = true
            }
            child = tree.nodeSibling[child]
        }
        val retType = normalizeType(tree.nodeTypeAnn[declNode])
        val runtimeLabels = params.filter { !it.isThisParam }.joinToString(", ") { it.displayLabel() }
        val header = buildString {
            when (kind) {
                DeclKind.CONSTRUCTOR -> append("constructor ").append(displayName).append('(').append(runtimeLabels).append(')')
                DeclKind.METHOD, DeclKind.INTERFACE_METHOD -> {
                    append(displayName).append('(').append(runtimeLabels).append(')')
                    if (retType != null) append(": ").append(retType)
                }
                DeclKind.FUNCTION, DeclKind.ARROW -> {
                    append(displayName).append('(').append(runtimeLabels).append(')')
                    if (retType != null) append(": ").append(retType)
                }
            }
        }
        val docInfo = DocCommentParser.extractDoc(source, tree.nodeStart[declNode])
        val isImpl = hasBlock || kind == DeclKind.ARROW
        return OverloadDecl(declNode, kind, params, retType, header, docInfo, isImpl)
    }

    private fun collectSameScopeFuncNodes(
        tree: JsSyntaxTree,
        scopeTree: ScopeTree,
        declScopeId: Int,
        funcName: String
    ): List<Int> {
        val out = ArrayList<Int>()
        val tuples = scopeTree.symbols[funcName]
        if (tuples != null) {
            var i = 0
            while (i + 2 < tuples.size) {
                if (tuples[i] == declScopeId && tuples[i + 2] == JsSyntaxTree.N_FUNC_DECL) {
                    val n = tuples[i + 1]
                    if (n in 1 until tree.nodeCount && !out.contains(n)) {
                        out.add(n)
                    }
                }
                i += 3
            }
        }
        return out
    }

    private fun collectMethodNodesInClass(
        tree: JsSyntaxTree,
        ownerNodeId: Int,
        methodName: String
    ): List<Int> {
        val out = ArrayList<Int>()
        var child = tree.nodeChild[ownerNodeId]
        var guard = 0
        while (child in 1 until tree.nodeCount && ++guard <= tree.nodeCount) {
            val cType = tree.nodeType[child]
            if ((cType == JsSyntaxTree.N_METHOD || cType == JsSyntaxTree.N_GETTER || cType == JsSyntaxTree.N_SETTER) &&
                methodName == tree.nodeName[child]
            ) {
                out.add(child)
            } else if (cType == JsSyntaxTree.N_PROPERTY && methodName == tree.nodeName[child]) {
                val propVal = tree.nodeChild[child]
                if (propVal in 1 until tree.nodeCount &&
                    (tree.nodeType[propVal] == JsSyntaxTree.N_FUNC_DECL || tree.nodeType[propVal] == JsSyntaxTree.N_ARROW_FUNC)
                ) {
                    out.add(propVal)
                }
            }
            child = tree.nodeSibling[child]
        }
        return out
    }

    private data class ClassLookupResult(
        val tree: JsSyntaxTree,
        val source: String,
        val uri: String,
        val nodeId: Int,
        val scopeTree: ScopeTree?,
        val isCrossFile: Boolean
    )

    private fun resolveClassByName(
        className: String,
        fromOffset: Int,
        currentFile: File?,
        currentUri: String,
        currentSource: String,
        currentTree: JsSyntaxTree,
        currentScopeTree: ScopeTree?,
        index: WorkspaceIndex?
    ): ClassLookupResult? {
        val sTree = currentScopeTree ?: ScopeTree.build(currentTree)
        val scopeId = sTree.findScopeAt(fromOffset.coerceIn(0, currentSource.length), currentTree)
        val resolved = sTree.lookupSymbol(className, scopeId, fromOffset, currentTree)
        if (resolved != null && resolved[1] in 1 until currentTree.nodeCount) {
            val nodeId = resolved[1]
            val t = currentTree.nodeType[nodeId]
            if (t == JsSyntaxTree.N_CLASS_DECL || t == JsSyntaxTree.N_INTERFACE) {
                return ClassLookupResult(currentTree, currentSource, currentUri, nodeId, sTree, false)
            }
            val ann = currentTree.nodeTypeAnn[nodeId]
            if (ann != null && (ann.startsWith("@IMPORT:") || ann.startsWith("@REQUIRE:") || ann.startsWith("@REQUIRE_PROP:")) && index != null) {
                val (modPath, expName) = parseImportAnnotation(ann, className)
                if (modPath != null) {
                    resolveModuleClassOrInterface(expName, currentUri, modPath, index, HashSet(), 0)?.let { return it }
                }
            }
        }
        if (index != null) {
            for (loc in index.findDefinitions(className)) {
                val uri = loc.uri ?: continue
                val pr = JsCstSupport.getOrParseJsFile(index, File(uri)) ?: continue
                val tTree = pr.tree ?: continue
                val tSrc = pr.source ?: continue
                for (k in 1 until tTree.nodeCount) {
                    if ((tTree.nodeType[k] == JsSyntaxTree.N_CLASS_DECL || tTree.nodeType[k] == JsSyntaxTree.N_INTERFACE) &&
                        className == tTree.nodeName[k]
                    ) {
                        return ClassLookupResult(tTree, tSrc, uri, k, pr.scopeTree, true)
                    }
                }
            }
        }
        return null
    }

    private fun resolveModuleClassOrInterface(
        expName: String,
        fromUri: String,
        modPath: String,
        index: WorkspaceIndex,
        visitedUris: MutableSet<String>,
        depth: Int
    ): ClassLookupResult? {
        if (depth > 8) return null
        val loc = ModuleResolver.resolveModulePath(fromUri, modPath) ?: return null
        val targetUri = loc.uri ?: return null
        if (!visitedUris.add(targetUri)) return null

        val pr = JsCstSupport.getOrParseJsFile(index, File(targetUri)) ?: return null
        val tTree = pr.tree ?: return null
        val tSrc = pr.source ?: return null

        val tNode = JsExportTable.findExportNode(tTree, expName)
            .let { if (it > 0) it else JsExportTable.findTopLevelDecl(tTree, expName) }
        if (tNode in 1 until tTree.nodeCount) {
            val tt = tTree.nodeType[tNode]
            if (tt == JsSyntaxTree.N_CLASS_DECL || tt == JsSyntaxTree.N_INTERFACE) {
                return ClassLookupResult(tTree, tSrc, targetUri, tNode, pr.scopeTree, true)
            }
        }

        val namedMatcher = PAT_REEXPORT_NAMED.matcher(tSrc)
        while (namedMatcher.find()) {
            val specList = namedMatcher.group(1) ?: continue
            val reMod = namedMatcher.group(2) ?: continue
            for (part in specList.split(',')) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue
                val asParts = trimmed.split(Regex("""\s+as\s+"""))
                val orig = asParts[0].trim()
                val exported = if (asParts.size >= 2) asParts[1].trim() else orig
                if (exported == expName) {
                    resolveModuleClassOrInterface(orig, targetUri, reMod, index, visitedUris, depth + 1)?.let { return it }
                }
            }
        }

        val starMatcher = PAT_REEXPORT_ALL.matcher(tSrc)
        while (starMatcher.find()) {
            val reMod = starMatcher.group(1) ?: continue
            resolveModuleClassOrInterface(expName, targetUri, reMod, index, visitedUris, depth + 1)?.let { return it }
        }
        return null
    }

    private fun inferNewExprClassName(source: String, callOffset: Int, receiver: String): String? {
        val limit = callOffset.coerceIn(0, source.length)
        val prefix = source.substring(0, limit)
        val m = Pattern.compile("""\b""" + Pattern.quote(receiver) + """\s*=\s*new\s+([A-Za-z_$][A-Za-z0-9_$]*)""").matcher(prefix)
        var found: String? = null
        while (m.find()) {
            found = m.group(1)
        }
        return found
    }

    private fun parseImportAnnotation(typeAnn: String, fallbackName: String): Pair<String?, String> {
        return when {
            typeAnn.startsWith("@IMPORT:") -> {
                val colon = typeAnn.indexOf(':', 8)
                if (colon != -1) typeAnn.substring(8, colon) to typeAnn.substring(colon + 1)
                else null to fallbackName
            }
            typeAnn.startsWith("@REQUIRE_PROP:") -> {
                val colon = typeAnn.indexOf(':', 14)
                if (colon != -1) typeAnn.substring(14, colon) to typeAnn.substring(colon + 1)
                else null to fallbackName
            }
            typeAnn.startsWith("@REQUIRE:") -> typeAnn.substring(9) to "default"
            else -> null to fallbackName
        }
    }

    private fun extractModulePath(typeAnn: String): String? = parseImportAnnotation(typeAnn, "").first

    private fun normalizeType(raw: String?): String? {
        if (raw == null) return null
        val t = raw.trim().removePrefix(":").trim()
        return if (t.isEmpty() || t.startsWith("@")) null else t
    }

    private fun findEnclosingClass(tree: JsSyntaxTree, offset: Int): Int {
        var best = 0
        var minLen = Int.MAX_VALUE
        for (i in 1 until tree.nodeCount) {
            if (tree.nodeType[i] == JsSyntaxTree.N_CLASS_DECL && offset in tree.nodeStart[i]..tree.nodeEnd[i]) {
                val len = tree.nodeEnd[i] - tree.nodeStart[i]
                if (len < minLen) {
                    minLen = len
                    best = i
                }
            }
        }
        return best
    }

    private fun findParentOfType(tree: JsSyntaxTree, nodeId: Int, targetType: Int): Int {
        var cur = tree.nodeParent[nodeId]
        var guard = 0
        while (cur in 1 until tree.nodeCount && ++guard <= 64) {
            if (tree.nodeType[cur] == targetType) return cur
            cur = tree.nodeParent[cur]
        }
        return 0
    }

    private fun findSourceForTree(
        targetTree: JsSyntaxTree,
        index: WorkspaceIndex?,
        currentFile: File?,
        fallbackSource: String
    ): String {
        if (index != null) {
            for (loc in index.allUris) {
                val pr = JsCstSupport.getOrParseJsFile(index, File(loc))
                if (pr != null && pr.tree === targetTree && pr.source != null) {
                    return pr.source
                }
            }
        }
        return fallbackSource
    }
}
