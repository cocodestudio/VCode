package com.cocode.vcode.ide.core.formatting

import com.cocode.vcode.ide.core.lsp.UriNormalizer
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem
import com.cocode.vcode.ide.core.vfs.IVirtualFileSystem
import com.cocode.vcode.ide.core.vfs.VirtualFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves effective [FormatterOptions] via the 4-layer precedence chain:
 *   1. Built-in defaults ([FormatterOptions.DEFAULT])
 *   2. Global formatter rules (AppSettings)
 *   3. VCode workspace settings (`.vcode/settings.json`)
 *   4. Nearest `.formatterrc` (walking upward from file directory to [projectRoot])
 *   + optional per-call overrides.
 *
 * Parsed `.formatterrc` overlays are cached by `(path, lastModified, fileSize)`.
 */
class FormatterConfigResolver @JvmOverloads constructor(
    private val vfs: IVirtualFileSystem = DefaultVirtualFileSystem.getInstance()
) {

    private data class CachedConfig(
        val lastModified: Long,
        val fileSize: Long,
        val overlay: FormatterOptionsOverlay
    )

    private val cache = ConcurrentHashMap<String, CachedConfig>()

    @JvmOverloads
    fun resolve(
        filePath: String?,
        projectRoot: String?,
        languageId: String? = null,
        globalOverlay: FormatterOptionsOverlay = FormatterOptionsOverlay.EMPTY,
        workspaceOverlay: FormatterOptionsOverlay = FormatterOptionsOverlay.EMPTY,
        callOverrides: FormatterOptionsOverlay = FormatterOptionsOverlay.EMPTY
    ): FormatterOptions {
        val rcOverlay = findAndParseFormatterRc(filePath, projectRoot)
        val merged = globalOverlay
            .forLanguage(languageId)
            .mergeWith(workspaceOverlay.forLanguage(languageId))
            .mergeWith(rcOverlay.forLanguage(languageId))
            .mergeWith(callOverrides.forLanguage(languageId))
        return merged.mergeOnto(FormatterOptions.DEFAULT)
    }

    fun findAndParseFormatterRc(filePath: String?, projectRoot: String?): FormatterOptionsOverlay {
        val rcFile = findNearestFormatterRc(filePath, projectRoot) ?: return FormatterOptionsOverlay.EMPTY
        val key = rcFile.path
        val mod = rcFile.lastModified()
        val size = rcFile.length()
        val cached = cache[key]
        if (cached != null && cached.lastModified == mod && cached.fileSize == size) {
            return cached.overlay
        }
        val text = vfs.readText(rcFile).toString()
        val parsed = FormatterConfigParser.parse(text)
        cache[key] = CachedConfig(lastModified = mod, fileSize = size, overlay = parsed)
        return parsed
    }

    fun findNearestFormatterRc(filePath: String?, projectRoot: String?): VirtualFile? {
        val normalizedRoot = projectRoot?.let { UriNormalizer.normalize(it) ?: it }
        val startFile = filePath?.let { vfs.findFile(it) }
        var dir: VirtualFile? = when {
            startFile != null && startFile.isDirectory -> startFile
            startFile != null -> startFile.parent
            normalizedRoot != null -> vfs.findFile(normalizedRoot)
            else -> null
        }

        val visited = HashSet<String>()
        while (dir != null && visited.add(dir.path)) {
            val candidatePath = joinChildPath(dir.path, CONFIG_FILE_NAME)
            val candidate = vfs.findFile(candidatePath)
            if (candidate != null && vfs.exists(candidate) && !candidate.isDirectory) {
                return candidate
            }
            if (normalizedRoot != null && pathsEqual(dir.path, normalizedRoot)) {
                break
            }
            dir = dir.parent
        }
        return null
    }

    fun clearCache() {
        cache.clear()
    }

    private fun joinChildPath(dirPath: String, childName: String): String {
        return if (dirPath.endsWith("/") || dirPath.endsWith("\\")) {
            dirPath + childName
        } else {
            "$dirPath/$childName"
        }
    }

    private fun pathsEqual(a: String, b: String): Boolean {
        val na = UriNormalizer.normalize(a) ?: a
        val nb = UriNormalizer.normalize(b) ?: b
        return na == nb
    }

    companion object {
        const val CONFIG_FILE_NAME = ".formatterrc"

        @JvmStatic
        val INSTANCE: FormatterConfigResolver by lazy { FormatterConfigResolver() }
    }
}
