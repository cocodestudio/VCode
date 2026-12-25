package com.cocode.vcode.ide.git.github

/**
 * GitHub Actions workflow definition.
 */
data class GitHubWorkflowItem(
    val id: Long,
    val name: String,
    val path: String,
    val state: String,
    val htmlUrl: String
)

/**
 * GitHub Actions workflow run summary.
 */
data class GitHubWorkflowRunItem(
    val id: Long,
    val runNumber: Int,
    val name: String,
    val displayTitle: String,
    val workflowId: Long,
    val headBranch: String,
    val headSha: String,
    val event: String,
    val status: String,
    val conclusion: String,
    val actorLogin: String,
    val htmlUrl: String,
    val createdAt: String,
    val updatedAt: String
)

/**
 * Individual step inside a GitHub Actions job.
 */
data class GitHubJobStepItem(
    val number: Int,
    val name: String,
    val status: String,
    val conclusion: String
)

/**
 * Job belonging to a GitHub Actions workflow run.
 */
data class GitHubWorkflowJobItem(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String,
    val startedAt: String,
    val completedAt: String,
    val htmlUrl: String,
    val steps: List<GitHubJobStepItem>
)

/**
 * Downloadable asset attached to a GitHub release.
 */
data class GitHubReleaseAssetItem(
    val id: Long,
    val name: String,
    val sizeBytes: Long,
    val downloadCount: Int,
    val browserDownloadUrl: String
)

/**
 * GitHub repository release summary.
 */
data class GitHubReleaseItem(
    val id: Long,
    val tagName: String,
    val name: String,
    val body: String,
    val isDraft: Boolean,
    val isPrerelease: Boolean,
    val authorLogin: String,
    val htmlUrl: String,
    val publishedAt: String,
    val createdAt: String,
    val assets: List<GitHubReleaseAssetItem>
)

/**
 * File inside a GitHub gist.
 */
data class GitHubGistFileItem(
    val filename: String,
    val language: String,
    val sizeBytes: Int,
    val rawUrl: String,
    val content: String?
)

/**
 * GitHub gist summary or detailed record.
 */
data class GitHubGistItem(
    val id: String,
    val description: String,
    val isPublic: Boolean,
    val htmlUrl: String,
    val ownerLogin: String,
    val updatedAt: String,
    val files: List<GitHubGistFileItem>
)
