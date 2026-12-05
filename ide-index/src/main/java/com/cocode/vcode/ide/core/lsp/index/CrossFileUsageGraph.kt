package com.cocode.vcode.ide.core.lsp.index

import com.cocode.vcode.ide.core.lsp.UriNormalizer
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe live dependency graph tracking ES6 named/default exports, barrel re-exports,
 * CommonJS exports/requires, classic `<script>` globals, accessed member names, and reverse file-to-importer edges.
 */
class CrossFileUsageGraph {

    private val lock = Any()
    private val exportsByUri = HashMap<String, FileExports>()
    private val importsByUri = HashMap<String, FileImports>()
    private val accessedMembersByUri = ConcurrentHashMap<String, Set<String>>()
    private val importersByTargetUri = HashMap<String, MutableSet<String>>()

    fun updateFile(
        uri: String,
        exports: FileExports?,
        imports: FileImports?,
        resolveTarget: (fromUri: String, rawSpecifier: String) -> String?
    ): Set<String> {
        val canonUri = canonicalize(uri) ?: return emptySet()
        val resolvedImports = imports?.let { imp ->
            val resolvedEdges = imp.edges.map { edge ->
                val target = edge.resolvedTargetUri?.let(::canonicalize)
                    ?: resolveTarget(canonUri, edge.rawSpecifier)?.let(::canonicalize)
                edge.copy(importerUri = canonUri, resolvedTargetUri = target)
            }
            imp.copy(uri = canonUri, edges = resolvedEdges)
        }

        val resolvedExports = exports?.let { exp ->
            val resolvedReExports = exp.reExports.map { re ->
                val target = re.resolvedTargetUri?.let(::canonicalize)
                    ?: resolveTarget(canonUri, re.rawSpecifier)?.let(::canonicalize)
                re.copy(resolvedTargetUri = target)
            }
            exp.copy(uri = canonUri, reExports = resolvedReExports)
        }

        synchronized(lock) {
            val prevImports = importsByUri[canonUri]
            val prevExports = exportsByUri[canonUri]
            val prevAccessed = accessedMembersByUri[canonUri] ?: emptySet()

            val prevTargets = collectTargets(prevImports, prevExports)
            removeReverseEdgesLocked(canonUri, prevTargets)

            val currAccessed = resolvedImports?.accessedMembers ?: emptySet()
            if (resolvedImports != null) {
                importsByUri[canonUri] = resolvedImports
                accessedMembersByUri[canonUri] = currAccessed
            } else {
                importsByUri.remove(canonUri)
                accessedMembersByUri.remove(canonUri)
            }

            if (resolvedExports != null) {
                exportsByUri[canonUri] = resolvedExports
            } else {
                exportsByUri.remove(canonUri)
            }

            val currTargets = collectTargets(resolvedImports, resolvedExports)
            addReverseEdgesLocked(canonUri, currTargets)

            val affected = LinkedHashSet<String>()
            if (prevImports != resolvedImports || prevAccessed != currAccessed) {
                affected.addAll(prevTargets)
                affected.addAll(currTargets)
            }
            if (prevExports != resolvedExports) {
                importersByTargetUri[canonUri]?.let { affected.addAll(it) }
            }
            affected.remove(canonUri)
            return if (affected.isEmpty()) emptySet() else Collections.unmodifiableSet(affected)
        }
    }

    fun removeFile(uri: String): Set<String> {
        val canonUri = canonicalize(uri) ?: return emptySet()
        synchronized(lock) {
            val prevImports = importsByUri.remove(canonUri)
            val prevExports = exportsByUri.remove(canonUri)
            accessedMembersByUri.remove(canonUri)
            val prevTargets = collectTargets(prevImports, prevExports)
            removeReverseEdgesLocked(canonUri, prevTargets)

            val affected = LinkedHashSet<String>(prevTargets)
            importersByTargetUri.remove(canonUri)?.let { affected.addAll(it) }
            affected.remove(canonUri)
            return if (affected.isEmpty()) emptySet() else Collections.unmodifiableSet(affected)
        }
    }

    fun isExportedSymbolConsumedExternally(
        originUri: String?,
        symbolName: String?,
        isDefault: Boolean
    ): Boolean {
        val canonOrigin = canonicalize(originUri) ?: return false
        val sym = symbolName?.takeIf { it.isNotBlank() } ?: if (isDefault) "default" else return false

        synchronized(lock) {
            val originExports = exportsByUri[canonOrigin]
            if (originExports != null && originExports.classicGlobals.contains(sym)) {
                val hasSiblingRef = exportsByUri.any { (otherUri, otherExp) ->
                    otherUri != canonOrigin && otherExp.classicGlobalReferences.contains(sym)
                }
                if (hasSiblingRef) return true
            }

            return isConsumedRecursiveLocked(
                originUri = canonOrigin,
                symbolName = sym,
                isDefault = isDefault,
                visited = HashSet()
            )
        }
    }

    fun isClassicGlobalReferencedExternally(originUri: String?, symbolName: String?): Boolean {
        val canonOrigin = canonicalize(originUri) ?: return false
        val sym = symbolName?.takeIf { it.isNotBlank() } ?: return false
        synchronized(lock) {
            return exportsByUri.any { (otherUri, otherExp) ->
                otherUri != canonOrigin && otherExp.classicGlobalReferences.contains(sym)
            }
        }
    }

    fun isMemberAccessedExternally(
        originUri: String?,
        ownerSymbolName: String?,
        ownerIsDefault: Boolean,
        memberName: String?
    ): Boolean {
        val canonOrigin = canonicalize(originUri) ?: return false
        val member = memberName?.takeIf { it.isNotBlank() } ?: return false
        val sym = ownerSymbolName?.takeIf { it.isNotBlank() } ?: if (ownerIsDefault) "default" else return false

        synchronized(lock) {
            val originExports = exportsByUri[canonOrigin]
            if (originExports != null && originExports.classicGlobals.contains(sym)) {
                val hasSiblingMemberRef = exportsByUri.any { (otherUri, otherExp) ->
                    otherUri != canonOrigin &&
                        otherExp.classicGlobalReferences.contains(sym) &&
                        (accessedMembersByUri[otherUri]?.contains(member) == true)
                }
                if (hasSiblingMemberRef) return true
            }

            return isMemberAccessedRecursiveLocked(
                originUri = canonOrigin,
                symbolName = sym,
                isDefault = ownerIsDefault,
                memberName = member,
                visited = HashSet()
            )
        }
    }

    fun getFileExports(uri: String?): FileExports? {
        val canon = canonicalize(uri) ?: return null
        synchronized(lock) { return exportsByUri[canon] }
    }

    fun getFileImports(uri: String?): FileImports? {
        val canon = canonicalize(uri) ?: return null
        synchronized(lock) { return importsByUri[canon] }
    }

    fun getImporters(targetUri: String?): Set<String> {
        val canon = canonicalize(targetUri) ?: return emptySet()
        synchronized(lock) {
            val set = importersByTargetUri[canon] ?: return emptySet()
            return Collections.unmodifiableSet(LinkedHashSet(set))
        }
    }

    fun clear() {
        synchronized(lock) {
            exportsByUri.clear()
            importsByUri.clear()
            accessedMembersByUri.clear()
            importersByTargetUri.clear()
        }
    }

    private fun isMemberAccessedRecursiveLocked(
        originUri: String,
        symbolName: String,
        isDefault: Boolean,
        memberName: String,
        visited: MutableSet<String>
    ): Boolean {
        if (!visited.add(originUri)) return false
        val importers = importersByTargetUri[originUri] ?: return false

        for (importerUri in importers) {
            if (importerUri == originUri) continue
            val imp = importsByUri[importerUri]
            if (imp != null) {
                var importsOwner = false
                for (edge in imp.edges) {
                    if (edge.resolvedTargetUri != originUri) continue
                    if (edge.isNamespaceImport ||
                        (isDefault && edge.isDefaultImport) ||
                        edge.importedNames.contains(symbolName) ||
                        (edge.isCommonJsRequire &&
                            (edge.importedNames.isEmpty() || edge.importedNames.contains(symbolName)))
                    ) {
                        importsOwner = true
                        break
                    }
                }
                if (importsOwner && (accessedMembersByUri[importerUri]?.contains(memberName) == true)) {
                    return true
                }
            }

            val barrelExports = exportsByUri[importerUri]
            if (barrelExports != null) {
                for (re in barrelExports.reExports) {
                    if (re.resolvedTargetUri != originUri) continue
                    if (re.isWildcard) {
                        if (isMemberAccessedRecursiveLocked(importerUri, symbolName, isDefault, memberName, visited)) {
                            return true
                        }
                    } else {
                        for ((exportedAs, originalName) in re.exportedNames) {
                            val matchesOriginal = if (isDefault) {
                                originalName == "default" || originalName == symbolName
                            } else {
                                originalName == symbolName
                            }
                            if (matchesOriginal) {
                                val nextIsDefault = exportedAs == "default"
                                if (isMemberAccessedRecursiveLocked(importerUri, exportedAs, nextIsDefault, memberName, visited)) {
                                    return true
                                }
                            }
                        }
                    }
                }
            }
        }
        return false
    }

    private fun isConsumedRecursiveLocked(
        originUri: String,
        symbolName: String,
        isDefault: Boolean,
        visited: MutableSet<String>
    ): Boolean {
        if (!visited.add(originUri)) return false
        val importers = importersByTargetUri[originUri] ?: return false

        for (importerUri in importers) {
            if (importerUri == originUri) continue
            val imp = importsByUri[importerUri]
            if (imp != null) {
                for (edge in imp.edges) {
                    if (edge.resolvedTargetUri != originUri) continue
                    if (edge.isNamespaceImport) return true
                    if (isDefault && edge.isDefaultImport) return true
                    if (edge.importedNames.contains(symbolName)) return true
                    if (edge.isCommonJsRequire &&
                        (edge.importedNames.isEmpty() || edge.importedNames.contains(symbolName))
                    ) {
                        return true
                    }
                }
            }

            // Traverse barrel re-exports from `importerUri`
            val barrelExports = exportsByUri[importerUri]
            if (barrelExports != null) {
                for (re in barrelExports.reExports) {
                    if (re.resolvedTargetUri != originUri) continue
                    if (re.isWildcard) {
                        if (isConsumedRecursiveLocked(importerUri, symbolName, isDefault, visited)) {
                            return true
                        }
                    } else {
                        for ((exportedAs, originalName) in re.exportedNames) {
                            val matchesOriginal = if (isDefault) {
                                originalName == "default" || originalName == symbolName
                            } else {
                                originalName == symbolName
                            }
                            if (matchesOriginal) {
                                val nextIsDefault = exportedAs == "default"
                                if (isConsumedRecursiveLocked(importerUri, exportedAs, nextIsDefault, visited)) {
                                    return true
                                }
                            }
                        }
                    }
                }
            }
        }
        return false
    }

    private fun collectTargets(imports: FileImports?, exports: FileExports?): Set<String> {
        val targets = LinkedHashSet<String>()
        imports?.edges?.forEach { edge ->
            edge.resolvedTargetUri?.let { targets.add(it) }
        }
        exports?.reExports?.forEach { re ->
            re.resolvedTargetUri?.let { targets.add(it) }
        }
        return targets
    }

    private fun addReverseEdgesLocked(sourceUri: String, targets: Set<String>) {
        for (target in targets) {
            importersByTargetUri.getOrPut(target) { LinkedHashSet() }.add(sourceUri)
        }
    }

    private fun removeReverseEdgesLocked(sourceUri: String, targets: Set<String>) {
        for (target in targets) {
            val set = importersByTargetUri[target] ?: continue
            set.remove(sourceUri)
            if (set.isEmpty()) {
                importersByTargetUri.remove(target)
            }
        }
    }

    companion object {
        private val MODULE_EXTENSIONS = listOf(".js", ".ts", ".jsx", ".tsx", ".mjs", ".cjs")
        private val INDEX_FILES = listOf("/index.js", "/index.ts", "/index.jsx", "/index.tsx", "/index.mjs", "/index.cjs")

        @JvmStatic
        fun canonicalize(uri: String?): String? {
            if (uri.isNullOrBlank()) return null
            val stripped = if (uri.startsWith("file://")) uri.substring(7) else uri
            val normalized = UriNormalizer.normalize(stripped)
            return if (!normalized.isNullOrBlank()) normalized else stripped
        }

        @JvmStatic
        fun resolveRelativeModule(
            fromUri: String?,
            rawSpecifier: String?,
            isOpenOrExists: (String) -> Boolean
        ): String? {
            if (fromUri.isNullOrBlank() || rawSpecifier.isNullOrBlank()) return null
            val spec = rawSpecifier.trim()
            if (!spec.startsWith("./") && !spec.startsWith("../") && !spec.startsWith("/")) {
                return null
            }

            val fromPath = if (fromUri.startsWith("file://")) fromUri.substring(7) else fromUri
            val parentDir = File(fromPath).parentFile ?: return null
            val baseFile = if (spec.startsWith("/")) File(spec) else File(parentDir, spec)
            val basePath = canonicalize(baseFile.absolutePath) ?: baseFile.absolutePath

            if (isOpenOrExists(basePath)) return basePath

            for (ext in MODULE_EXTENSIONS) {
                val candidate = basePath + ext
                if (isOpenOrExists(candidate)) return candidate
            }
            for (idx in INDEX_FILES) {
                val candidate = basePath + idx
                if (isOpenOrExists(candidate)) return candidate
            }
            return null
        }
    }
}
