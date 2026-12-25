package com.cocode.vcode.ide.git.github

/**
 * Generic paginated response returned by GitHub REST endpoints.
 */
data class GitHubPage<T>(
    val items: List<T>,
    val nextPage: Int?,
    val hasMore: Boolean = nextPage != null
)

/**
 * Authenticated GitHub account summary enriched with OAuth scopes and API rate-limit status.
 */
data class GitHubProfile(
    val login: String,
    val name: String,
    val avatarUrl: String,
    val htmlUrl: String,
    val publicRepos: Int,
    val totalPrivateRepos: Int,
    val scopes: List<String>,
    val rateLimitRemaining: Int?,
    val rateLimitLimit: Int?,
    val rateLimitResetEpochSec: Long?
)

/**
 * Lightweight GitHub repository item used in the repo browser and clone picker.
 */
data class GitHubRepoItem(
    val id: Long,
    val name: String,
    val fullName: String,
    val ownerLogin: String,
    val description: String,
    val isPrivate: Boolean,
    val isFork: Boolean,
    val isArchived: Boolean,
    val defaultBranch: String,
    val cloneUrl: String,
    val sshUrl: String,
    val htmlUrl: String,
    val language: String,
    val stargazersCount: Int,
    val updatedAt: String
)

/**
 * GitHub organization membership item for filtering repository lists.
 */
data class GitHubOrgItem(
    val login: String,
    val description: String
)

/**
 * Registered SSH public key on the authenticated GitHub account.
 */
data class GitHubSshKeyItem(
    val id: Long,
    val title: String,
    val key: String,
    val createdAt: String
)
