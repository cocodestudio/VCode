package com.cocode.vcode.ide.git.github

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * GitHub Releases REST service built on [GitHubHttpClient].
 */
class GitHubReleaseService(
    private val httpClient: GitHubHttpClient = GitHubHttpClient()
) {

    fun listReleases(
        token: String,
        owner: String,
        repo: String,
        page: Int = 1,
        perPage: Int = 30
    ): GitHubPage<GitHubReleaseItem> {
        val path = "/repos/${enc(owner)}/${enc(repo)}/releases?per_page=$perPage&page=$page"
        val res = httpClient.get(path, token)
        val arr = JSONArray(res.body.ifBlank { "[]" })
        val items = ArrayList<GitHubReleaseItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            items.add(parseRelease(obj))
        }
        return GitHubPage(items, res.nextPage, res.nextPage != null)
    }

    fun createRelease(
        token: String,
        owner: String,
        repo: String,
        tagName: String,
        targetCommitish: String?,
        name: String,
        body: String,
        draft: Boolean,
        prerelease: Boolean,
        generateReleaseNotes: Boolean
    ): GitHubReleaseItem {
        val payload = JSONObject().apply {
            put("tag_name", tagName.trim())
            if (!targetCommitish.isNullOrBlank()) {
                put("target_commitish", targetCommitish.trim())
            }
            if (name.isNotBlank()) put("name", name.trim())
            put("body", body)
            put("draft", draft)
            put("prerelease", prerelease)
            put("generate_release_notes", generateReleaseNotes)
        }
        val res = httpClient.post("/repos/${enc(owner)}/${enc(repo)}/releases", token, payload)
        return parseRelease(JSONObject(res.body))
    }

    fun deleteRelease(token: String, owner: String, repo: String, releaseId: Long) {
        httpClient.delete("/repos/${enc(owner)}/${enc(repo)}/releases/$releaseId", token)
    }

    private fun parseRelease(obj: JSONObject): GitHubReleaseItem {
        val author = obj.optJSONObject("author")
        val assetsArr = obj.optJSONArray("assets") ?: JSONArray()
        val assets = ArrayList<GitHubReleaseAssetItem>(assetsArr.length())
        for (i in 0 until assetsArr.length()) {
            val a = assetsArr.optJSONObject(i) ?: continue
            assets.add(
                GitHubReleaseAssetItem(
                    id = a.optLong("id", 0L),
                    name = a.optString("name", ""),
                    sizeBytes = a.optLong("size", 0L),
                    downloadCount = a.optInt("download_count", 0),
                    browserDownloadUrl = a.optString("browser_download_url", "")
                )
            )
        }
        return GitHubReleaseItem(
            id = obj.optLong("id", 0L),
            tagName = obj.optString("tag_name", ""),
            name = if (obj.isNull("name")) "" else obj.optString("name", ""),
            body = if (obj.isNull("body")) "" else obj.optString("body", ""),
            isDraft = obj.optBoolean("draft", false),
            isPrerelease = obj.optBoolean("prerelease", false),
            authorLogin = author?.optString("login", "").orEmpty(),
            htmlUrl = obj.optString("html_url", ""),
            publishedAt = if (obj.isNull("published_at")) "" else obj.optString("published_at", ""),
            createdAt = obj.optString("created_at", ""),
            assets = assets
        )
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")
}
