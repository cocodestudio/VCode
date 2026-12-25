package com.cocode.vcode.ide.git.github

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

/**
 * GitHub Gists REST service with strict path-traversal guarding for local file import.
 */
class GitHubGistService(
    private val httpClient: GitHubHttpClient = GitHubHttpClient()
) {

    fun listGists(token: String, page: Int = 1, perPage: Int = 30): GitHubPage<GitHubGistItem> {
        val res = httpClient.get("/gists?per_page=$perPage&page=$page", token)
        val arr = JSONArray(res.body.ifBlank { "[]" })
        val items = ArrayList<GitHubGistItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            items.add(parseGist(obj))
        }
        return GitHubPage(items, res.nextPage, res.nextPage != null)
    }

    fun getGist(token: String, gistId: String): GitHubGistItem {
        val res = httpClient.get("/gists/${gistId.trim()}", token)
        return parseGist(JSONObject(res.body))
    }

    fun createGist(
        token: String,
        description: String,
        files: Map<String, String>,
        isPublic: Boolean
    ): GitHubGistItem {
        val filesObj = JSONObject()
        files.forEach { (name, content) ->
            val safeName = sanitizeGistImportFilename(name)
                ?: throw IllegalArgumentException("Invalid gist filename: $name")
            filesObj.put(safeName, JSONObject().put("content", content))
        }
        val payload = JSONObject().apply {
            put("description", description)
            put("public", isPublic)
            put("files", filesObj)
        }
        val res = httpClient.post("/gists", token, payload)
        return parseGist(JSONObject(res.body))
    }

    fun deleteGist(token: String, gistId: String) {
        httpClient.delete("/gists/${gistId.trim()}", token)
    }

    private fun parseGist(obj: JSONObject): GitHubGistItem {
        val owner = obj.optJSONObject("owner")
        val filesObj = obj.optJSONObject("files") ?: JSONObject()
        val files = ArrayList<GitHubGistFileItem>()
        val keys = filesObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val f = filesObj.optJSONObject(key) ?: continue
            files.add(
                GitHubGistFileItem(
                    filename = f.optString("filename", key),
                    language = if (f.isNull("language")) "" else f.optString("language", ""),
                    sizeBytes = f.optInt("size", 0),
                    rawUrl = f.optString("raw_url", ""),
                    content = if (f.has("content") && !f.isNull("content")) f.optString("content") else null
                )
            )
        }
        return GitHubGistItem(
            id = obj.optString("id", ""),
            description = if (obj.isNull("description")) "" else obj.optString("description", ""),
            isPublic = obj.optBoolean("public", false),
            htmlUrl = obj.optString("html_url", ""),
            ownerLogin = owner?.optString("login", "").orEmpty(),
            updatedAt = obj.optString("updated_at", ""),
            files = files
        )
    }

    companion object {
        /**
         * Validates a gist filename for local import, rejecting blank names, path separators,
         * and traversal segments so writes stay strictly inside the target project directory.
         */
        fun sanitizeGistImportFilename(rawName: String?): String? {
            val trimmed = rawName?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == "." || trimmed == "..") return null
            if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..") || trimmed.contains('\u0000')) {
                return null
            }
            return trimmed
        }

        fun importGistFilesToDirectory(
            projectDir: File,
            files: List<GitHubGistFileItem>
        ): List<File> {
            val rootCanonical = projectDir.canonicalPath
            val written = ArrayList<File>()
            for (fileItem in files) {
                val content = fileItem.content ?: continue
                val safeName = sanitizeGistImportFilename(fileItem.filename)
                    ?: throw SecurityException("Unsafe gist filename rejected: ${fileItem.filename}")
                val target = File(projectDir, safeName)
                val targetCanonical = target.canonicalPath
                if (!targetCanonical.startsWith(rootCanonical + File.separator)) {
                    throw SecurityException("Path traversal rejected: ${fileItem.filename}")
                }
                FileOutputStream(target).use { fos ->
                    fos.write(content.toByteArray(StandardCharsets.UTF_8))
                }
                written.add(target)
            }
            return written
        }
    }
}
