package com.cocode.vcode.ide.git.github

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * High-level GitHub REST service for profile, repositories, organizations, forks,
 * stars, and SSH key management, backed by [GitHubHttpClient].
 */
class GitHubRepoService(
    private val httpClient: GitHubHttpClient = GitHubHttpClient()
) {

    fun fetchProfile(token: String): GitHubProfile {
        val response = httpClient.get("/user", token)
        val obj = JSONObject(response.body)
        return GitHubProfile(
            login = obj.optString("login", ""),
            name = obj.optString("name", ""),
            avatarUrl = obj.optString("avatar_url", ""),
            htmlUrl = obj.optString("html_url", ""),
            publicRepos = obj.optInt("public_repos", 0),
            totalPrivateRepos = obj.optInt("total_private_repos", obj.optInt("owned_private_repos", 0)),
            scopes = response.scopes,
            rateLimitRemaining = response.rateLimitRemaining,
            rateLimitLimit = response.rateLimitLimit,
            rateLimitResetEpochSec = response.rateLimitResetEpochSec
        )
    }

    fun listUserRepositories(
        token: String,
        page: Int = 1,
        perPage: Int = 30
    ): GitHubPage<GitHubRepoItem> {
        val path = "/user/repos?affiliation=owner,collaborator,organization_member" +
            "&sort=updated&direction=desc&per_page=$perPage&page=$page"
        val response = httpClient.get(path, token)
        return GitHubPage(
            items = parseRepoArray(response.body),
            nextPage = response.nextPage,
            hasMore = response.nextPage != null
        )
    }

    fun listUserOrganizations(token: String): List<GitHubOrgItem> {
        val response = httpClient.get("/user/orgs?per_page=50", token)
        val arr = JSONArray(response.body.ifBlank { "[]" })
        val result = ArrayList<GitHubOrgItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            result.add(
                GitHubOrgItem(
                    login = obj.optString("login", ""),
                    description = obj.optString("description", "")
                )
            )
        }
        return result
    }

    fun listOrgRepositories(
        token: String,
        orgLogin: String,
        page: Int = 1,
        perPage: Int = 30
    ): GitHubPage<GitHubRepoItem> {
        val encodedOrg = encodeSegment(orgLogin)
        val path = "/orgs/$encodedOrg/repos?sort=updated&direction=desc&per_page=$perPage&page=$page"
        val response = httpClient.get(path, token)
        return GitHubPage(
            items = parseRepoArray(response.body),
            nextPage = response.nextPage,
            hasMore = response.nextPage != null
        )
    }

    fun forkRepository(token: String, owner: String, repo: String): GitHubRepoItem {
        val path = "/repos/${encodeSegment(owner)}/${encodeSegment(repo)}/forks"
        val response = httpClient.post(path, token, JSONObject())
        return parseRepoObject(JSONObject(response.body))
    }

    fun isRepositoryStarred(token: String, owner: String, repo: String): Boolean {
        val path = "/user/starred/${encodeSegment(owner)}/${encodeSegment(repo)}"
        return try {
            val response = httpClient.get(path, token)
            response.statusCode == 204
        } catch (e: GitHubApiException) {
            if (e.statusCode == 404) false else throw e
        }
    }

    fun setRepositoryStarred(token: String, owner: String, repo: String, starred: Boolean) {
        val path = "/user/starred/${encodeSegment(owner)}/${encodeSegment(repo)}"
        if (starred) {
            httpClient.put(path, token)
        } else {
            httpClient.delete(path, token)
        }
    }

    fun listSshKeys(token: String): List<GitHubSshKeyItem> {
        val response = httpClient.get("/user/keys?per_page=50", token)
        val arr = JSONArray(response.body.ifBlank { "[]" })
        val result = ArrayList<GitHubSshKeyItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            result.add(
                GitHubSshKeyItem(
                    id = obj.optLong("id", 0L),
                    title = obj.optString("title", ""),
                    key = obj.optString("key", ""),
                    createdAt = obj.optString("created_at", "")
                )
            )
        }
        return result
    }

    fun uploadSshKey(token: String, title: String, publicKey: String): GitHubSshKeyItem {
        val body = JSONObject().apply {
            put("title", title.trim())
            put("key", publicKey.trim())
        }
        return try {
            val response = httpClient.post("/user/keys", token, body)
            val obj = JSONObject(response.body)
            GitHubSshKeyItem(
                id = obj.optLong("id", 0L),
                title = obj.optString("title", ""),
                key = obj.optString("key", ""),
                createdAt = obj.optString("created_at", "")
            )
        } catch (e: GitHubApiException) {
            when {
                e.statusCode == 422 && e.userMessage.contains("already in use", ignoreCase = true) ->
                    throw GitHubApiException(
                        statusCode = 422,
                        userMessage = "This SSH key is already registered on your GitHub account."
                    )
                e.statusCode == 403 || e.statusCode == 404 ->
                    throw GitHubApiException(
                        statusCode = e.statusCode,
                        userMessage = "Missing write:public_key permission. Sign in again or use a PAT with SSH key write access.",
                        isMissingScope = true
                    )
                else -> throw e
            }
        }
    }

    private fun parseRepoArray(raw: String): List<GitHubRepoItem> {
        val arr = JSONArray(raw.ifBlank { "[]" })
        val result = ArrayList<GitHubRepoItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            result.add(parseRepoObject(obj))
        }
        return result
    }

    private fun parseRepoObject(obj: JSONObject): GitHubRepoItem {
        val owner = obj.optJSONObject("owner")
        return GitHubRepoItem(
            id = obj.optLong("id", 0L),
            name = obj.optString("name", ""),
            fullName = obj.optString("full_name", ""),
            ownerLogin = owner?.optString("login", "").orEmpty(),
            description = if (obj.isNull("description")) "" else obj.optString("description", ""),
            isPrivate = obj.optBoolean("private", false),
            isFork = obj.optBoolean("fork", false),
            isArchived = obj.optBoolean("archived", false),
            defaultBranch = obj.optString("default_branch", "main"),
            cloneUrl = obj.optString("clone_url", ""),
            sshUrl = obj.optString("ssh_url", ""),
            htmlUrl = obj.optString("html_url", ""),
            language = if (obj.isNull("language")) "" else obj.optString("language", ""),
            stargazersCount = obj.optInt("stargazers_count", 0),
            updatedAt = obj.optString("updated_at", "")
        )
    }

    private fun encodeSegment(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")
}
