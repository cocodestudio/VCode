package com.cocode.vcode.ide.git.github

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * GitHub Pull Requests REST service built on top of [GitHubHttpClient].
 */
class GitHubPullRequestService(
    private val httpClient: GitHubHttpClient = GitHubHttpClient()
) {

    fun listPullRequests(
        token: String,
        owner: String,
        repo: String,
        state: String = "open",
        page: Int = 1,
        perPage: Int = 30
    ): GitHubPage<GitHubPullRequestItem> {
        val path = "/repos/${enc(owner)}/${enc(repo)}/pulls?state=${enc(state)}" +
            "&sort=updated&direction=desc&per_page=$perPage&page=$page"
        val res = httpClient.get(path, token)
        val arr = JSONArray(res.body.ifBlank { "[]" })
        val items = ArrayList<GitHubPullRequestItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            items.add(parsePr(obj))
        }
        return GitHubPage(items, res.nextPage, res.nextPage != null)
    }

    fun getPullRequest(
        token: String,
        owner: String,
        repo: String,
        number: Int
    ): GitHubPullRequestItem {
        val res = httpClient.get("/repos/${enc(owner)}/${enc(repo)}/pulls/$number", token)
        return parsePr(JSONObject(res.body))
    }

    fun createPullRequest(
        token: String,
        owner: String,
        repo: String,
        title: String,
        body: String,
        head: String,
        base: String,
        draft: Boolean
    ): GitHubPullRequestItem {
        val payload = JSONObject().apply {
            put("title", title.trim())
            put("body", body)
            put("head", head.trim())
            put("base", base.trim())
            put("draft", draft)
        }
        val res = httpClient.post("/repos/${enc(owner)}/${enc(repo)}/pulls", token, payload)
        return parsePr(JSONObject(res.body))
    }

    fun listPullRequestFiles(
        token: String,
        owner: String,
        repo: String,
        number: Int,
        page: Int = 1,
        perPage: Int = 50
    ): GitHubPage<GitHubPrFileItem> {
        val path = "/repos/${enc(owner)}/${enc(repo)}/pulls/$number/files?per_page=$perPage&page=$page"
        val res = httpClient.get(path, token)
        val arr = JSONArray(res.body.ifBlank { "[]" })
        val items = ArrayList<GitHubPrFileItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            items.add(
                GitHubPrFileItem(
                    filename = obj.optString("filename", ""),
                    status = obj.optString("status", "modified"),
                    additions = obj.optInt("additions", 0),
                    deletions = obj.optInt("deletions", 0),
                    patch = if (obj.isNull("patch")) null else obj.optString("patch", null)
                )
            )
        }
        return GitHubPage(items, res.nextPage, res.nextPage != null)
    }

    fun listPullRequestCommits(
        token: String,
        owner: String,
        repo: String,
        number: Int
    ): List<GitHubPrCommitItem> {
        val path = "/repos/${enc(owner)}/${enc(repo)}/pulls/$number/commits?per_page=50"
        val res = httpClient.get(path, token)
        val arr = JSONArray(res.body.ifBlank { "[]" })
        val items = ArrayList<GitHubPrCommitItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val sha = obj.optString("sha", "")
            val commit = obj.optJSONObject("commit")
            val author = commit?.optJSONObject("author")
            items.add(
                GitHubPrCommitItem(
                    sha = sha,
                    shortSha = sha.take(7),
                    message = commit?.optString("message", "").orEmpty(),
                    authorName = author?.optString("name", "").orEmpty(),
                    date = author?.optString("date", "").orEmpty()
                )
            )
        }
        return items
    }

    fun listCheckRuns(
        token: String,
        owner: String,
        repo: String,
        headSha: String
    ): List<GitHubCheckRunItem> {
        if (headSha.isBlank()) return emptyList()
        val path = "/repos/${enc(owner)}/${enc(repo)}/commits/${enc(headSha)}/check-runs?per_page=50"
        val res = httpClient.get(path, token)
        val obj = JSONObject(res.body.ifBlank { "{}" })
        val arr = obj.optJSONArray("check_runs") ?: return emptyList()
        val items = ArrayList<GitHubCheckRunItem>(arr.length())
        for (i in 0 until arr.length()) {
            val run = arr.optJSONObject(i) ?: continue
            items.add(
                GitHubCheckRunItem(
                    name = run.optString("name", ""),
                    status = run.optString("status", ""),
                    conclusion = if (run.isNull("conclusion")) "" else run.optString("conclusion", ""),
                    htmlUrl = run.optString("html_url", "")
                )
            )
        }
        return items
    }

    fun listComments(
        token: String,
        owner: String,
        repo: String,
        issueOrPrNumber: Int,
        page: Int = 1
    ): GitHubPage<GitHubCommentItem> {
        val path = "/repos/${enc(owner)}/${enc(repo)}/issues/$issueOrPrNumber/comments?per_page=50&page=$page"
        val res = httpClient.get(path, token)
        val arr = JSONArray(res.body.ifBlank { "[]" })
        val items = ArrayList<GitHubCommentItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            items.add(parseComment(obj))
        }
        return GitHubPage(items, res.nextPage, res.nextPage != null)
    }

    fun createComment(
        token: String,
        owner: String,
        repo: String,
        issueOrPrNumber: Int,
        body: String
    ): GitHubCommentItem {
        val payload = JSONObject().put("body", body)
        val res = httpClient.post(
            "/repos/${enc(owner)}/${enc(repo)}/issues/$issueOrPrNumber/comments",
            token,
            payload
        )
        return parseComment(JSONObject(res.body))
    }

    fun submitReview(
        token: String,
        owner: String,
        repo: String,
        number: Int,
        event: PrReviewEvent,
        body: String
    ) {
        val payload = JSONObject().apply {
            put("event", event.apiValue)
            put("body", body)
        }
        httpClient.post("/repos/${enc(owner)}/${enc(repo)}/pulls/$number/reviews", token, payload)
    }

    fun mergePullRequest(
        token: String,
        owner: String,
        repo: String,
        number: Int,
        method: PrMergeMethod,
        commitTitle: String? = null
    ) {
        val payload = JSONObject().apply {
            put("merge_method", method.apiValue)
            if (!commitTitle.isNullOrBlank()) {
                put("commit_title", commitTitle.trim())
            }
        }
        try {
            httpClient.put("/repos/${enc(owner)}/${enc(repo)}/pulls/$number/merge", token, payload)
        } catch (e: GitHubApiException) {
            if (e.statusCode == 405 || e.statusCode == 409) {
                throw GitHubApiException(
                    statusCode = e.statusCode,
                    userMessage = "Pull request cannot be merged right now (conflicts or required checks pending)."
                )
            }
            throw e
        }
    }

    private fun parsePr(obj: JSONObject): GitHubPullRequestItem {
        val user = obj.optJSONObject("user")
        val head = obj.optJSONObject("head")
        val base = obj.optJSONObject("base")
        val mergedAt = if (obj.isNull("merged_at")) "" else obj.optString("merged_at", "")
        return GitHubPullRequestItem(
            number = obj.optInt("number", 0),
            title = obj.optString("title", ""),
            body = if (obj.isNull("body")) "" else obj.optString("body", ""),
            state = obj.optString("state", "open"),
            isDraft = obj.optBoolean("draft", false),
            isMerged = obj.optBoolean("merged", false) || mergedAt.isNotEmpty(),
            mergeableState = obj.optString("mergeable_state", ""),
            authorLogin = user?.optString("login", "").orEmpty(),
            headRef = head?.optString("ref", "").orEmpty(),
            headSha = head?.optString("sha", "").orEmpty(),
            baseRef = base?.optString("ref", "").orEmpty(),
            htmlUrl = obj.optString("html_url", ""),
            commentsCount = obj.optInt("comments", 0),
            changedFiles = obj.optInt("changed_files", 0),
            additions = obj.optInt("additions", 0),
            deletions = obj.optInt("deletions", 0),
            labels = parseLabels(obj.optJSONArray("labels")),
            updatedAt = obj.optString("updated_at", "")
        )
    }

    private fun parseComment(obj: JSONObject): GitHubCommentItem {
        val user = obj.optJSONObject("user")
        return GitHubCommentItem(
            id = obj.optLong("id", 0L),
            authorLogin = user?.optString("login", "").orEmpty(),
            body = if (obj.isNull("body")) "" else obj.optString("body", ""),
            createdAt = obj.optString("created_at", ""),
            htmlUrl = obj.optString("html_url", "")
        )
    }

    companion object {
        internal fun parseLabels(arr: JSONArray?): List<GitHubLabel> {
            if (arr == null) return emptyList()
            val list = ArrayList<GitHubLabel>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    GitHubLabel(
                        name = obj.optString("name", ""),
                        colorHex = obj.optString("color", ""),
                        description = if (obj.isNull("description")) "" else obj.optString("description", "")
                    )
                )
            }
            return list
        }

        private fun enc(value: String): String =
            URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
