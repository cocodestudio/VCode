package com.cocode.vcode.ide.views.editor

import com.cocode.vcode.ide.core.lsp.index.WorkspaceIndex
import com.cocode.vcode.ide.core.lsp.model.ResourceOperation
import com.cocode.vcode.ide.core.model.FileType
import com.cocode.vcode.ide.core.platform.PlatformFileOps
import com.cocode.vcode.ide.core.service.DocumentStore
import com.cocode.vcode.ide.core.vfs.DefaultVirtualFileSystem
import com.cocode.vcode.ide.core.vfs.VirtualFile
import java.io.File

/**
 * Executes [ResourceOperation] items (`CreateFolder`, `CreateFile`, `DeleteFile`)
 * safely within the active project root and notifies workspace/UI observers.
 */
fun interface WorkspaceResourceExecutor {
    fun execute(operations: List<ResourceOperation>)

    companion object {
        @JvmStatic
        @JvmOverloads
        fun executeSafely(
            operations: List<ResourceOperation>,
            projectRoot: File? = null,
            onFileTreeChanged: Runnable? = null
        ): Set<String> {
            if (operations.isEmpty()) return emptySet()
            val vfs = DefaultVirtualFileSystem.getInstance()
            val affectedUris = LinkedHashSet<String>()
            var changed = false

            val canonicalRoot = try {
                projectRoot?.canonicalPath
            } catch (_: Exception) {
                projectRoot?.absolutePath
            }

            for (op in operations) {
                val rawUri = when (op) {
                    is ResourceOperation.CreateFolder -> op.uri
                    is ResourceOperation.CreateFile -> op.uri
                    is ResourceOperation.DeleteFile -> op.uri
                }
                val targetFile = PlatformFileOps.uriToFile(rawUri) ?: continue
                if (!isContainedInProjectRoot(targetFile, canonicalRoot)) {
                    continue
                }

                when (op) {
                    is ResourceOperation.CreateFolder -> {
                        if (!targetFile.exists()) {
                            val parent = targetFile.parentFile
                            if (parent != null) {
                                vfs.mkdir(VirtualFile.fromFile(parent), targetFile.name)
                            }
                            if (!targetFile.exists()) {
                                targetFile.mkdirs()
                            }
                            changed = true
                        }
                    }
                    is ResourceOperation.CreateFile -> {
                        if (targetFile.exists() && op.ignoreIfExists && !op.overwrite) {
                            affectedUris.add(targetFile.absolutePath)
                            continue
                        }
                        val parent = targetFile.parentFile
                        if (parent != null && !parent.exists()) {
                            parent.mkdirs()
                        }
                        if (parent != null) {
                            vfs.createFile(VirtualFile.fromFile(parent), targetFile.name, op.initialContent)
                        } else {
                            PlatformFileOps.writeFile(targetFile, op.initialContent)
                        }
                        val absPath = targetFile.absolutePath
                        val langId = FileType.fromFileName(targetFile.name).lspLanguageId
                        WorkspaceIndex.getInstance().updateDocumentSnapshot(absPath, op.initialContent, langId)
                        DocumentStore.getInstance().notifyExternalReload(absPath, op.initialContent, System.currentTimeMillis())
                        affectedUris.add(absPath)
                        changed = true
                    }
                    is ResourceOperation.DeleteFile -> {
                        if (targetFile.exists()) {
                            vfs.deleteFile(VirtualFile.fromFile(targetFile))
                            changed = true
                        }
                    }
                }
            }

            if (changed) {
                onFileTreeChanged?.run()
            }
            return affectedUris
        }

        private fun isContainedInProjectRoot(targetFile: File, canonicalRoot: String?): Boolean {
            if (canonicalRoot.isNullOrEmpty()) return true
            val canonicalTarget = try {
                targetFile.canonicalPath
            } catch (_: Exception) {
                targetFile.absolutePath
            }
            val rootPrefix = if (canonicalRoot.endsWith(File.separator)) canonicalRoot else canonicalRoot + File.separator
            return canonicalTarget == canonicalRoot || canonicalTarget.startsWith(rootPrefix)
        }
    }
}
