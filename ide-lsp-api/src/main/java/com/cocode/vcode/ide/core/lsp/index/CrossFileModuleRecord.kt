package com.cocode.vcode.ide.core.lsp.index

/**
 * Re-export edge from a module (e.g. `export { a as b } from './x'` or `export * from './x'`).
 */
data class ReExportEdge @JvmOverloads constructor(
    val rawSpecifier: String,
    val exportedNames: Map<String, String> = emptyMap(),
    val isWildcard: Boolean = false,
    val resolvedTargetUri: String? = null
)

/**
 * Per-file export summary stored in [CrossFileUsageGraph].
 */
data class FileExports @JvmOverloads constructor(
    val uri: String,
    val namedExports: Set<String> = emptySet(),
    val hasDefaultExport: Boolean = false,
    val defaultExportLocalName: String? = null,
    val reExports: List<ReExportEdge> = emptyList(),
    val commonJsExports: Set<String> = emptySet(),
    val classicGlobals: Set<String> = emptySet(),
    val classicGlobalReferences: Set<String> = emptySet()
)

/**
 * Per-import-statement dependency edge from [importerUri] to [resolvedTargetUri].
 */
data class ImportEdge @JvmOverloads constructor(
    val importerUri: String,
    val rawSpecifier: String,
    val resolvedTargetUri: String? = null,
    val importedNames: Set<String> = emptySet(),
    val isNamespaceImport: Boolean = false,
    val isDefaultImport: Boolean = false,
    val isCommonJsRequire: Boolean = false
)

/**
 * Per-file import summary stored in [CrossFileUsageGraph].
 */
data class FileImports @JvmOverloads constructor(
    val uri: String,
    val edges: List<ImportEdge> = emptyList(),
    val accessedMembers: Set<String> = emptySet()
)

/**
 * Listener notified when a file's imports or exports change and dependent open documents
 * should re-run slow-lane diagnostics.
 */
fun interface CrossFileInvalidationListener {
    fun onDependentUrisInvalidated(affectedUris: @JvmSuppressWildcards Set<String>)
}
