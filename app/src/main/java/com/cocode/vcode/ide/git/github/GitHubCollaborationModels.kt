package com.cocode.vcode.ide.git.github

/**
 * Label attached to GitHub issues and pull requests.
 */
data class GitHubLabel(
    val name: String,
    val colorHex: String,
    val description: String
)

/**
 * Pull request summary and detail model.
 */
data class GitHubPullRequestItem(
    val number: Int,
    val title: String,
    val body: String,
    val state: String,
    val isDraft: Boolean,
    val isMerged: Boolean,
    val mergeableState: String,
    val authorLogin: String,
    val headRef: String,
    val headSha: String,
    val baseRef: String,
    val htmlUrl: String,
    val commentsCount: Int,
    val changedFiles: Int,
    val additions: Int,
    val deletions: Int,
    val labels: List<GitHubLabel>,
    val updatedAt: String
)

/**
 * Changed file entry inside a pull request.
 */
data class GitHubPrFileItem(
    val filename: String,
    val status: String,
    val additions: Int,
    val deletions: Int,
    val patch: String?
)

/**
 * Commit entry inside a pull request.
 */
data class GitHubPrCommitItem(
    val sha: String,
    val shortSha: String,
    val message: String,
    val authorName: String,
    val date: String
)

/**
 * CI check run attached to a pull request head commit.
 */
data class GitHubCheckRunItem(
    val name: String,
    val status: String,
    val conclusion: String,
    val htmlUrl: String
)

/**
 * Conversation comment on an issue or pull request.
 */
data class GitHubCommentItem(
    val id: Long,
    val authorLogin: String,
    val body: String,
    val createdAt: String,
    val htmlUrl: String
)

/**
 * GitHub issue model (excludes pull requests).
 */
data class GitHubIssueItem(
    val number: Int,
    val title: String,
    val body: String,
    val state: String,
    val authorLogin: String,
    val commentsCount: Int,
    val labels: List<GitHubLabel>,
    val assignees: List<String>,
    val htmlUrl: String,
    val updatedAt: String
)

enum class PrMergeMethod(val apiValue: String) {
    MERGE("merge"),
    SQUASH("squash"),
    REBASE("rebase")
}

enum class PrReviewEvent(val apiValue: String) {
    COMMENT("COMMENT"),
    APPROVE("APPROVE"),
    REQUEST_CHANGES("REQUEST_CHANGES")
}
