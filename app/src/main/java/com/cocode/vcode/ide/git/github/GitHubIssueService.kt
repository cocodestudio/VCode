package com.cocode.vcode.ide.git.github

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * GitHub Issues REST service built on top of [GitHubHttpClient].
 * Automatically filters out pull-request entries returned by GitHub's `/issues` endpoint.
 */
class GitHubIssueService(
    private val httpClient: GitHubHttpClient = GitHubHttpClient()
) {

    fun listIssues(
        token: String,
        owner: String,
        repo: String,
        state: String = "open",
        label: String? = null,
        page: Int = 1,
        perPage: Int = 30
    ): GitHubPage<GitHubIssueItem> {
        val labelParam = if (!label.isNullOrBlank()) "&labels=${enc(label)}" else ""
        val path = "/repos/${enc(owner)}/${enc(repo)}/issues?state=${enc(state)}" +
            "$labelParam&sort=updated&direction=desc&per_page=$perPage&page=$page"
        val res = httpClient.get(path, token)
        val arr = JSONArray(res.body.ifBlank { "[]" })
        val items = ArrayList<GitHubIssueItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            // GitHub's /issues endpoint includes pull requests; exclude them explicitly.
            if (obj.has("pull_request")) continue
            items.add(parseIssue(obj))
        }
        return GitHubPage(items, res.nextPage, res.nextPage != null)
    }

    fun getIssue(
        token: String,
        owner: String,
        repo: String,
        number: Int
    ): GitHubIssueItem {
        val res = httpClient.get("/repos/${enc(owner)}/${enc(repo)}/issues/$number", token)
        return parseIssue(JSONObject(res.body))
    }

    fun createIssue(
        token: String,
        owner: String,
        repo: String,
        title: String,
        body: String,
        labels: List<String> = emptyList()
    ): GitHubIssueItem {
        val payload = JSONObject().apply {
            put("title", title.trim())
            put("body", body)
            if (labels.isNotEmpty()) {
                put("labels", JSONArray(labels))
            }
        }
        val res = httpClient.post("/repos/${enc(owner)}/${enc(repo)}/issues", token, payload)
        return parseIssue(JSONObject(res.body))
    }

    fun updateIssueState(
        token: String,
        owner: String,
        repo: String,
        number: Int,
        state: String
    ): GitHubIssueItem {
        val payload = JSONObject().put("state", state)
        val res = httpClient.patch("/repos/${enc(owner)}/${enc(repo)}/issues/$number", token, payload)
        return parseIssue(JSONObject(res.body))
    }

    fun listLabels(
        token: String,
        owner: String,
        repo: String
    ): List<GitHubLabel> {
        val res = httpClient.get("/repos/${enc(owner)}/${enc(repo)}/labels?per_page=50", token)
        return GitHubPullRequestService.parseLabels(JSONArray(res.body.ifBlank { "[]" }))
    }

    private fun parseIssue(obj: JSONObject): GitHubIssueItem {
        val user = obj.optJSONObject("user")
        val assigneesArr = obj.optJSONArray("assignees")
        val assignees = ArrayList<String>()
        if (assigneesArr != null) {
            for (i in 0 until assigneesArr.length()) {
                val a = assigneesArr.optJSONObject(i) ?: continue
                val login = a.optString("login", "")
                if (login.isNotEmpty()) assignees.add(login)
            }
        }
        return GitHubIssueItem(
            number = obj.optInt("number", 0),
            title = obj.optString("title", ""),
            body = if (obj.isNull("body")) "" else obj.optString("body", ""),
            state = obj.optString("state", "open"),
            authorLogin = user?.optString("login", "").orEmpty(),
            commentsCount = obj.optInt("comments", 0),
            labels = GitHubPullRequestService.parseLabels(obj.optJSONArray("labels")),
            assignees = assignees,
            htmlUrl = obj.optString("html_url", ""),
            updatedAt = obj.optString("updated_at", "")
        )
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")
}
