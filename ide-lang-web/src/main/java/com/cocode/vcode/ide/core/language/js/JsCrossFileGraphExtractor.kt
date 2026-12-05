package com.cocode.vcode.ide.core.language.js

import com.cocode.vcode.ide.core.diagnostic.util.TokenStream
import com.cocode.vcode.ide.core.lsp.index.FileExports
import com.cocode.vcode.ide.core.lsp.index.FileImports
import com.cocode.vcode.ide.core.lsp.index.ImportEdge
import com.cocode.vcode.ide.core.lsp.index.ReExportEdge
import java.util.regex.Pattern

/**
 * Extracts ES6 exports/imports, barrel re-exports, CommonJS exports/requires, and classic-script
 * top-level globals for [com.cocode.vcode.ide.core.lsp.index.CrossFileUsageGraph].
 */
object JsCrossFileGraphExtractor {

    data class Result(
        val exports: FileExports,
        val imports: FileImports
    )

    private val PAT_REEXPORT_NAMED = Pattern.compile(
        """export\s*\{([^}]*)\}\s*from\s*['"]([^'"]+)['"]"""
    )
    private val PAT_REEXPORT_STAR = Pattern.compile(
        """export\s*\*(?:\s+as\s+([a-zA-Z_$][a-zA-Z0-9_$]*))?\s+from\s*['"]([^'"]+)['"]"""
    )
    private val PAT_EXPORT_DECL = Pattern.compile(
        """export\s+(?:declare\s+)?(?:abstract\s+)?(?:async\s+)?(?:const|let|var|function\*?|class|interface|type|enum)\s+([a-zA-Z_$][a-zA-Z0-9_$]*)"""
    )
    private val PAT_EXPORT_LIST = Pattern.compile(
        """export\s*\{([^}]*)\}(?!\s*from)"""
    )
    private val PAT_EXPORT_DEFAULT_NAMED = Pattern.compile(
        """export\s+default\s+(?:abstract\s+)?(?:async\s+)?(?:function\*?|class)\s+([a-zA-Z_$][a-zA-Z0-9_$]*)"""
    )
    private val PAT_EXPORT_DEFAULT_IDENT = Pattern.compile(
        """export\s+default\s+([a-zA-Z_$][a-zA-Z0-9_$]*)\s*(?:;|$)"""
    )
    private val PAT_EXPORT_DEFAULT_ANY = Pattern.compile(
        """\bexport\s+default\b"""
    )

    private val PAT_IMPORT_FULL = Pattern.compile(
        """import\s+(?:type\s+)?([^;'"]+?)\s+from\s+['"]([^'"]+)['"]"""
    )
    private val PAT_IMPORT_SIDE_EFFECT = Pattern.compile(
        """import\s+['"]([^'"]+)['"]"""
    )
    private val PAT_REQUIRE_DESTRUCTURE = Pattern.compile(
        """(?:const|let|var)\s*\{([^}]+)\}\s*=\s*require\s*\(\s*['"]([^'"]+)['"]\s*\)"""
    )
    private val PAT_REQUIRE_VAR = Pattern.compile(
        """(?:const|let|var)\s+([a-zA-Z_$][a-zA-Z0-9_$]*)\s*=\s*require\s*\(\s*['"]([^'"]+)['"]\s*\)"""
    )
    private val PAT_REQUIRE_BARE = Pattern.compile(
        """(?<![a-zA-Z0-9_$.])require\s*\(\s*['"]([^'"]+)['"]\s*\)"""
    )

    private val PAT_CJS_EXPORTS_OBJ = Pattern.compile(
        """module\.exports\s*=\s*\{([^}]*)\}"""
    )
    private val PAT_CJS_EXPORTS_IDENT = Pattern.compile(
        """module\.exports\s*=\s*([a-zA-Z_$][a-zA-Z0-9_$]*)\s*(?:;|$)"""
    )
    private val PAT_CJS_EXPORTS_PROP = Pattern.compile(
        """(?:module\.)?exports\.([a-zA-Z_$][a-zA-Z0-9_$]*)\s*="""
    )

    @JvmStatic
    fun extract(uri: String, text: String, tree: JsSyntaxTree?): Result {
        if (text.isBlank()) {
            return Result(FileExports(uri), FileImports(uri))
        }

        val namedExports = LinkedHashSet<String>()
        var hasDefaultExport = false
        var defaultExportLocalName: String? = null
        val reExports = ArrayList<ReExportEdge>()
        val commonJsExports = LinkedHashSet<String>()
        val importEdges = ArrayList<ImportEdge>()

        // 1. Barrel re-exports
        run {
            val m = PAT_REEXPORT_NAMED.matcher(text)
            while (m.find()) {
                val specList = m.group(1) ?: ""
                val specifier = m.group(2) ?: continue
                val map = LinkedHashMap<String, String>()
                for (part in specList.split(',')) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val asMatch = trimmed.split(Regex("\\s+as\\s+"))
                    if (asMatch.size == 2) {
                        val orig = asMatch[0].trim()
                        val alias = asMatch[1].trim()
                        if (orig.isNotEmpty() && alias.isNotEmpty()) {
                            map[alias] = orig
                            namedExports.add(alias)
                        }
                    } else {
                        map[trimmed] = trimmed
                        namedExports.add(trimmed)
                    }
                }
                reExports.add(ReExportEdge(rawSpecifier = specifier, exportedNames = map, isWildcard = false))
            }
        }
        run {
            val m = PAT_REEXPORT_STAR.matcher(text)
            while (m.find()) {
                val nsAlias = m.group(1)
                val specifier = m.group(2) ?: continue
                if (!nsAlias.isNullOrBlank()) {
                    namedExports.add(nsAlias)
                }
                reExports.add(ReExportEdge(rawSpecifier = specifier, isWildcard = true))
            }
        }

        // 2. Named ES6 exports
        run {
            val m = PAT_EXPORT_DECL.matcher(text)
            while (m.find()) {
                m.group(1)?.takeIf { it.isNotEmpty() }?.let { namedExports.add(it) }
            }
        }
        run {
            val m = PAT_EXPORT_LIST.matcher(text)
            while (m.find()) {
                val body = m.group(1) ?: continue
                for (part in body.split(',')) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val asSplit = trimmed.split(Regex("\\s+as\\s+"))
                    val exportedName = if (asSplit.size == 2) asSplit[1].trim() else trimmed
                    if (exportedName == "default") {
                        hasDefaultExport = true
                        if (asSplit.size == 2) defaultExportLocalName = asSplit[0].trim()
                    } else if (exportedName.isNotEmpty()) {
                        namedExports.add(exportedName)
                    }
                }
            }
        }

        // 3. Default ES6 export
        run {
            val mNamed = PAT_EXPORT_DEFAULT_NAMED.matcher(text)
            if (mNamed.find()) {
                hasDefaultExport = true
                defaultExportLocalName = mNamed.group(1)
            } else {
                val mIdent = PAT_EXPORT_DEFAULT_IDENT.matcher(text)
                if (mIdent.find()) {
                    hasDefaultExport = true
                    defaultExportLocalName = mIdent.group(1)
                } else if (PAT_EXPORT_DEFAULT_ANY.matcher(text).find()) {
                    hasDefaultExport = true
                }
            }
        }

        // 4. CommonJS exports
        run {
            val mObj = PAT_CJS_EXPORTS_OBJ.matcher(text)
            while (mObj.find()) {
                hasDefaultExport = true
                val body = mObj.group(1) ?: continue
                for (part in body.split(',')) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val colon = trimmed.indexOf(':')
                    val key = (if (colon > 0) trimmed.substring(0, colon) else trimmed).trim()
                    if (key.isNotEmpty() && isSimpleIdent(key)) {
                        commonJsExports.add(key)
                    }
                }
            }
            val mIdent = PAT_CJS_EXPORTS_IDENT.matcher(text)
            if (mIdent.find()) {
                hasDefaultExport = true
                val name = mIdent.group(1)
                if (!name.isNullOrBlank()) {
                    defaultExportLocalName = name
                    commonJsExports.add(name)
                }
            }
            val mProp = PAT_CJS_EXPORTS_PROP.matcher(text)
            while (mProp.find()) {
                mProp.group(1)?.takeIf { it.isNotEmpty() }?.let { commonJsExports.add(it) }
            }
        }

        // 5. ES6 imports
        val seenSpecifiers = HashSet<String>()
        run {
            val m = PAT_IMPORT_FULL.matcher(text)
            while (m.find()) {
                val clause = m.group(1)?.trim() ?: continue
                val specifier = m.group(2) ?: continue
                seenSpecifiers.add(specifier)
                var isDefault = false
                var isNamespace = false
                val names = LinkedHashSet<String>()

                val braceStart = clause.indexOf('{')
                val braceEnd = clause.lastIndexOf('}')
                if (braceStart >= 0 && braceEnd > braceStart) {
                    val beforeBrace = clause.substring(0, braceStart).trim().trimEnd(',').trim()
                    if (beforeBrace.isNotEmpty() && isSimpleIdent(beforeBrace)) {
                        isDefault = true
                    }
                    val inside = clause.substring(braceStart + 1, braceEnd)
                    for (part in inside.split(',')) {
                        val trimmed = part.trim()
                        if (trimmed.isEmpty()) continue
                        val asSplit = trimmed.split(Regex("\\s+as\\s+"))
                        val orig = asSplit[0].trim()
                        if (orig.isNotEmpty()) {
                            names.add(orig)
                        }
                    }
                } else if (clause.contains("*")) {
                    isNamespace = true
                    val commaIdx = clause.indexOf(',')
                    if (commaIdx > 0) {
                        val beforeComma = clause.substring(0, commaIdx).trim()
                        if (isSimpleIdent(beforeComma)) {
                            isDefault = true
                        }
                    }
                } else if (isSimpleIdent(clause)) {
                    isDefault = true
                }

                importEdges.add(
                    ImportEdge(
                        importerUri = uri,
                        rawSpecifier = specifier,
                        importedNames = names,
                        isNamespaceImport = isNamespace,
                        isDefaultImport = isDefault,
                        isCommonJsRequire = false
                    )
                )
            }
        }
        run {
            val m = PAT_IMPORT_SIDE_EFFECT.matcher(text)
            while (m.find()) {
                val specifier = m.group(1) ?: continue
                if (seenSpecifiers.add(specifier)) {
                    importEdges.add(
                        ImportEdge(importerUri = uri, rawSpecifier = specifier)
                    )
                }
            }
        }

        // 6. CommonJS require(...)
        val requireSpecifiers = HashSet<String>()
        run {
            val mDestr = PAT_REQUIRE_DESTRUCTURE.matcher(text)
            while (mDestr.find()) {
                val body = mDestr.group(1) ?: continue
                val specifier = mDestr.group(2) ?: continue
                requireSpecifiers.add(specifier)
                val names = LinkedHashSet<String>()
                for (part in body.split(',')) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val colon = trimmed.indexOf(':')
                    val orig = (if (colon > 0) trimmed.substring(0, colon) else trimmed).trim()
                    if (orig.isNotEmpty()) names.add(orig)
                }
                importEdges.add(
                    ImportEdge(
                        importerUri = uri,
                        rawSpecifier = specifier,
                        importedNames = names,
                        isCommonJsRequire = true
                    )
                )
            }
            val mVar = PAT_REQUIRE_VAR.matcher(text)
            while (mVar.find()) {
                val specifier = mVar.group(2) ?: continue
                if (requireSpecifiers.add(specifier)) {
                    importEdges.add(
                        ImportEdge(
                            importerUri = uri,
                            rawSpecifier = specifier,
                            isDefaultImport = true,
                            isCommonJsRequire = true
                        )
                    )
                }
            }
            val mBare = PAT_REQUIRE_BARE.matcher(text)
            while (mBare.find()) {
                val specifier = mBare.group(1) ?: continue
                if (requireSpecifiers.add(specifier)) {
                    importEdges.add(
                        ImportEdge(
                            importerUri = uri,
                            rawSpecifier = specifier,
                            isCommonJsRequire = true
                        )
                    )
                }
            }
        }

        // 7. Classic <script> globals (only when file has no ES module syntax or CommonJS exports)
        val isModule = namedExports.isNotEmpty() || hasDefaultExport || reExports.isNotEmpty() ||
            importEdges.isNotEmpty() || commonJsExports.isNotEmpty()
        val classicTokens = if (!isModule) JsLexer.tokenize(text) else null
        val effectiveTree = if (!isModule) {
            tree ?: JsParser.parseFull(text, classicTokens)
        } else {
            null
        }
        val classicGlobals = if (!isModule && effectiveTree != null) {
            collectTopLevelDeclarations(effectiveTree)
        } else {
            emptySet()
        }
        val classicGlobalReferences = if (!isModule && classicTokens != null) {
            collectIdentifierTokens(text, classicTokens)
        } else {
            emptySet()
        }

        val tokens = classicTokens ?: JsLexer.tokenize(text)
        val accessedMembers = extractAccessedMembers(text, tokens)

        return Result(
            exports = FileExports(
                uri = uri,
                namedExports = namedExports,
                hasDefaultExport = hasDefaultExport,
                defaultExportLocalName = defaultExportLocalName,
                reExports = reExports,
                commonJsExports = commonJsExports,
                classicGlobals = classicGlobals,
                classicGlobalReferences = classicGlobalReferences
            ),
            imports = FileImports(
                uri = uri,
                edges = importEdges,
                accessedMembers = accessedMembers
            )
        )
    }

    /**
     * Extracts member names read via `.member`, `?.member`, `['member']`, or object destructuring
     * (`const { a } = obj`), while excluding plain `this.prop = val` write-only assignments and
     * `import`/`export` specifier braces.
     */
    private fun extractAccessedMembers(text: String, tokens: TokenStream?): Set<String> {
        if (tokens == null) return emptySet()
        val len = minOf(text.length, tokens.length)
        if (len == 0) return emptySet()

        // Collect start indices of non-whitespace/non-comment tokens for lookahead/lookbehind
        val tokStarts = IntArray(len)
        val tokEnds = IntArray(len)
        val tokTypes = ByteArray(len)
        var count = 0
        var i = 0
        while (i < len) {
            val tp = tokens.types[i]
            if (tp == TokenStream.TK_WHITESPACE || tp == TokenStream.TK_COMMENT) {
                i++
                continue
            }
            val start = tokens.tokenStart[i].coerceIn(0, len)
            var end = i + 1
            while (end < len && tokens.types[end] == tp && tokens.tokenStart[end] == start) {
                end++
            }
            tokStarts[count] = start
            tokEnds[count] = end.coerceAtMost(len)
            tokTypes[count] = tp
            count++
            i = end
        }

        val members = LinkedHashSet<String>()
        for (idx in 0 until count) {
            val tp = tokTypes[idx]
            val s = tokStarts[idx]
            val e = tokEnds[idx]
            val slice = text.substring(s, e)

            // 1. Dot / optional-chaining member access: `.member` or `?.member`
            if (tp == TokenStream.TK_PUNCT && slice == "." && idx + 1 < count) {
                val nextTp = tokTypes[idx + 1]
                if (nextTp == TokenStream.TK_IDENTIFIER || nextTp == TokenStream.TK_KEYWORD) {
                    val member = text.substring(tokStarts[idx + 1], tokEnds[idx + 1])
                    if (isSimpleIdent(member) && !isThisPlainWrite(text, tokStarts, tokEnds, tokTypes, count, idx)) {
                        members.add(member)
                    }
                }
            } else if (tp == TokenStream.TK_PUNCT && slice == "[" && idx + 2 < count) {
                // 2. Bracket string literal access: `['member']` or `["member"]`
                if (tokTypes[idx + 1] == TokenStream.TK_STRING &&
                    tokTypes[idx + 2] == TokenStream.TK_PUNCT &&
                    text.substring(tokStarts[idx + 2], tokEnds[idx + 2]) == "]"
                ) {
                    val raw = text.substring(tokStarts[idx + 1], tokEnds[idx + 1])
                    if (raw.length >= 3 && (raw[0] == '\'' || raw[0] == '"') && raw[raw.length - 1] == raw[0]) {
                        val member = raw.substring(1, raw.length - 1)
                        if (isSimpleIdent(member)) {
                            members.add(member)
                        }
                    }
                }
            } else if (tp == TokenStream.TK_KEYWORD && (slice == "const" || slice == "let" || slice == "var")) {
                // 3. Object destructuring reads: `const { a, b: alias } = expr`
                if (idx + 1 < count && tokTypes[idx + 1] == TokenStream.TK_PUNCT &&
                    text.substring(tokStarts[idx + 1], tokEnds[idx + 1]) == "{"
                ) {
                    var j = idx + 2
                    var depth = 1
                    var expectKey = true
                    while (j < count && depth > 0) {
                        val js = text.substring(tokStarts[j], tokEnds[j])
                        val jtp = tokTypes[j]
                        if (jtp == TokenStream.TK_PUNCT && js == "{") {
                            depth++
                        } else if (jtp == TokenStream.TK_PUNCT && js == "}") {
                            depth--
                        } else if (depth == 1) {
                            if (jtp == TokenStream.TK_PUNCT && js == ",") {
                                expectKey = true
                            } else if (jtp == TokenStream.TK_PUNCT && js == ":") {
                                expectKey = false
                            } else if (expectKey && (jtp == TokenStream.TK_IDENTIFIER || jtp == TokenStream.TK_KEYWORD)) {
                                if (isSimpleIdent(js)) {
                                    members.add(js)
                                }
                                expectKey = false
                            }
                        }
                        j++
                    }
                }
            }
        }
        return members
    }

    private fun isThisPlainWrite(
        text: String,
        tokStarts: IntArray,
        tokEnds: IntArray,
        tokTypes: ByteArray,
        count: Int,
        dotIdx: Int
    ): Boolean {
        if (dotIdx - 1 < 0) return false
        val prev = text.substring(tokStarts[dotIdx - 1], tokEnds[dotIdx - 1])
        if (prev != "this") return false
        if (dotIdx + 2 >= count) return false
        if (tokTypes[dotIdx + 2] != TokenStream.TK_OPERATOR) return false
        val op = text.substring(tokStarts[dotIdx + 2], tokEnds[dotIdx + 2])
        return op == "="
    }

    private fun collectIdentifierTokens(text: String, tokens: TokenStream): Set<String> {
        val refs = HashSet<String>()
        val len = minOf(text.length, tokens.length)
        var i = 0
        while (i < len) {
            if (tokens.types[i] == TokenStream.TK_IDENTIFIER) {
                val start = tokens.tokenStart[i].coerceIn(0, len)
                var end = i + 1
                while (end < len && tokens.types[end] == TokenStream.TK_IDENTIFIER && tokens.tokenStart[end] == start) {
                    end++
                }
                if (end > start) {
                    refs.add(text.substring(start, end))
                }
                i = end
            } else {
                i++
            }
        }
        return refs
    }

    private fun collectTopLevelDeclarations(tree: JsSyntaxTree): Set<String> {
        val globals = LinkedHashSet<String>()
        for (i in 1 until tree.nodeCount) {
            if (tree.nodeParent[i] != 0) continue
            val type = tree.nodeType[i]
            if (type == JsSyntaxTree.N_VAR_DECL ||
                type == JsSyntaxTree.N_FUNC_DECL ||
                type == JsSyntaxTree.N_CLASS_DECL
            ) {
                val name = tree.nodeName[i]
                if (!name.isNullOrBlank()) {
                    globals.add(name)
                }
            }
        }
        return globals
    }

    private fun isSimpleIdent(s: String): Boolean {
        if (s.isEmpty()) return false
        if (!Character.isJavaIdentifierStart(s[0])) return false
        for (i in 1 until s.length) {
            if (!Character.isJavaIdentifierPart(s[i])) return false
        }
        return true
    }
}
