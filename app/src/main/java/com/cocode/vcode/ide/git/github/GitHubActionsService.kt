package com.cocode.vcode.ide.git.github

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * GitHub Actions (CI/CD) REST service built on [GitHubHttpClient].
 */
class GitHubActionsService(
    private val httpClient: GitHubHttpClient = GitHubHttpClient()
) {

    fun listWorkflows(token: String, owner: String, repo: String): List<GitHubWorkflowItem> {
        val res = httpClient.get("/repos/${enc(owner)}/${enc(repo)}/actions/workflows?per_page=50", token)
        val arr = JSONObject(res.body.ifBlank { "{}" }).optJSONArray("workflows") ?: return emptyList()
        val items = ArrayList<GitHubWorkflowItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            items.add(
                GitHubWorkflowItem(
                    id = obj.optLong("id", 0L),
                    name = obj.optString("name", ""),
                    path = obj.optString("path", ""),
                    state = obj.optString("state", ""),
                    htmlUrl = obj.optString("html_url", "")
                )
            )
        }
        return items
    }

    fun listWorkflowRuns(
        token: String,
        owner: String,
        repo: String,
        status: String? = null,
        page: Int = 1,
        perPage: Int = 30
    ): GitHubPage<GitHubWorkflowRunItem> {
        val statusParam = if (!status.isNullOrBlank()) "&status=${enc(status)}" else ""
        val path = "/repos/${enc(owner)}/${enc(repo)}/actions/runs?per_page=$perPage&page=$page$statusParam"
        val res = httpClient.get(path, token)
        val arr = JSONObject(res.body.ifBlank { "{}" }).optJSONArray("workflow_runs") ?: JSONArray()
        val items = ArrayList<GitHubWorkflowRunItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val actor = obj.optJSONObject("actor")
            items.add(
                GitHubWorkflowRunItem(
                    id = obj.optLong("id", 0L),
                    runNumber = obj.optInt("run_number", 0),
                    name = obj.optString("name", ""),
                    displayTitle = obj.optString("display_title", obj.optString("name", "")),
                    workflowId = obj.optLong("workflow_id", 0L),
                    headBranch = obj.optString("head_branch", ""),
                    headSha = obj.optString("head_sha", ""),
                    event = obj.optString("event", ""),
                    status = obj.optString("status", ""),
                    conclusion = if (obj.isNull("conclusion")) "" else obj.optString("conclusion", ""),
                    actorLogin = actor?.optString("login", "").orEmpty(),
                    htmlUrl = obj.optString("html_url", ""),
                    createdAt = obj.optString("created_at", ""),
                    updatedAt = obj.optString("updated_at", "")
                )
            )
        }
        return GitHubPage(items, res.nextPage, res.nextPage != null)
    }

    fun listRunJobs(
        token: String,
        owner: String,
        repo: String,
        runId: Long
    ): List<GitHubWorkflowJobItem> {
        val res = httpClient.get("/repos/${enc(owner)}/${enc(repo)}/actions/runs/$runId/jobs?per_page=50", token)
        val arr = JSONObject(res.body.ifBlank { "{}" }).optJSONArray("jobs") ?: return emptyList()
        val items = ArrayList<GitHubWorkflowJobItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val stepsArr = obj.optJSONArray("steps") ?: JSONArray()
            val steps = ArrayList<GitHubJobStepItem>(stepsArr.length())
            for (s in 0 until stepsArr.length()) {
                val st = stepsArr.optJSONObject(s) ?: continue
                steps.add(
                    GitHubJobStepItem(
                        number = st.optInt("number", s + 1),
                        name = st.optString("name", ""),
                        status = st.optString("status", ""),
                        conclusion = if (st.isNull("conclusion")) "" else st.optString("conclusion", "")
                    )
                )
            }
            items.add(
                GitHubWorkflowJobItem(
                    id = obj.optLong("id", 0L),
                    name = obj.optString("name", ""),
                    status = obj.optString("status", ""),
                    conclusion = if (obj.isNull("conclusion")) "" else obj.optString("conclusion", ""),
                    startedAt = obj.optString("started_at", ""),
                    completedAt = if (obj.isNull("completed_at")) "" else obj.optString("completed_at", ""),
                    htmlUrl = obj.optString("html_url", ""),
                    steps = steps
                )
            )
        }
        return items
    }

    fun fetchJobLog(
        token: String,
        owner: String,
        repo: String,
        jobId: Long
    ): RawTextResponse {
        val raw = httpClient.getRawTextFollowRedirect(
            "/repos/${enc(owner)}/${enc(repo)}/actions/jobs/$jobId/logs",
            token,
            MAX_JOB_LOG_BYTES
        )
        return raw.copy(text = GitHubHttpClient.stripAnsiEscapeCodes(raw.text))
    }

    fun rerunWorkflow(token: String, owner: String, repo: String, runId: Long) {
        httpClient.post("/repos/${enc(owner)}/${enc(repo)}/actions/runs/$runId/rerun", token, JSONObject())
    }

    fun rerunFailedJobs(token: String, owner: String, repo: String, runId: Long) {
        httpClient.post("/repos/${enc(owner)}/${enc(repo)}/actions/runs/$runId/rerun-failed-jobs", token, JSONObject())
    }

    fun cancelWorkflowRun(token: String, owner: String, repo: String, runId: Long) {
        httpClient.post("/repos/${enc(owner)}/${enc(repo)}/actions/runs/$runId/cancel", token, JSONObject())
    }

    fun dispatchWorkflow(
        token: String,
        owner: String,
        repo: String,
        workflowId: Long,
        ref: String,
        inputs: Map<String, String> = emptyMap()
    ) {
        val payload = JSONObject().apply {
            put("ref", ref.trim())
            if (inputs.isNotEmpty()) {
                put("inputs", JSONObject(inputs))
            }
        }
        httpClient.post("/repos/${enc(owner)}/${enc(repo)}/actions/workflows/$workflowId/dispatches", token, payload)
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value.trim(), StandardCharsets.UTF_8.name()).replace("+", "%20")

    companion object {
        const val MAX_JOB_LOG_BYTES = 512 * 1024
    }
}
