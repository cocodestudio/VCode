package com.cocode.vcode.ide.ui.git.compose

import com.cocode.vcode.ide.git.github.GitHubRepoItem
import com.cocode.vcode.ide.git.model.CommitItem
import com.cocode.vcode.ide.git.model.FileStatus
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.git.model.RemoteItem
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Parsed owner/repository slug from a GitHub HTTPS or SSH remote URL.
 */
data class GitHubRepoSlug(val owner: String, val repo: String)

/**
 * Filter categories for the GitHub repository browser.
 */
enum class RepoFilter {
    ALL,
    OWNED,
    PRIVATE,
    PUBLIC,
    FORKS
}

/**
 * Semantic classification for single-character or compound Git status codes.
 */
enum class GitStatusKind {
    CONFLICTED,
    ADDED,
    DELETED,
    UNTRACKED,
    RENAMED,
    MODIFIED
}

/**
 * Visibility flags for the grouped Git & GitHub actions sheet shown from the file tree.
 */
data class FileTreeGitActionFlags(
    val isStaged: Boolean,
    val isUntracked: Boolean,
    val canViewDiff: Boolean,
    val canStage: Boolean,
    val canUnstage: Boolean,
    val canDiscard: Boolean,
    val canAddToGitIgnore: Boolean,
    val canViewHistory: Boolean,
    val canViewBlame: Boolean,
    val canOpenOnGitHub: Boolean,
    val canShareAsGist: Boolean
) {
    val hasWorkingTreeGroup: Boolean
        get() = canViewDiff || canStage || canUnstage || canDiscard || canAddToGitIgnore

    val hasHistoryGroup: Boolean
        get() = canViewHistory || canViewBlame

    val hasGitHubGroup: Boolean
        get() = canOpenOnGitHub || canShareAsGist

    val hasAnyAction: Boolean
        get() = hasWorkingTreeGroup || hasHistoryGroup || hasGitHubGroup
}

/**
 * Split view of unstaged working-tree entries for the Changes screen.
 */
data class UnstagedPartition(
    val conflicted: List<GitFileItem>,
    val trackedChanges: List<GitFileItem>,
    val untracked: List<GitFileItem>
)

/**
 * Pure UI logic helpers shared across the redesigned Git Compose screens and unit tests.
 */
object GitUiLogic {

    fun isConflictStatus(status: String?): Boolean {
        val normalized = status?.trim()?.uppercase().orEmpty()
        return normalized == "U" || normalized == "AA" || normalized == "DD" || normalized == "C"
    }

    fun classifyGitStatus(statusCode: String?, isStaged: Boolean): GitStatusKind {
        val normalized = statusCode?.trim()?.uppercase().orEmpty()
        return when {
            isConflictStatus(normalized) -> GitStatusKind.CONFLICTED
            normalized == "A" || (isStaged && normalized != "D" && normalized != "R") -> GitStatusKind.ADDED
            normalized == "D" -> GitStatusKind.DELETED
            normalized == "?" -> GitStatusKind.UNTRACKED
            normalized == "R" -> GitStatusKind.RENAMED
            else -> GitStatusKind.MODIFIED
        }
    }

    fun partitionUnstagedFiles(unstagedFiles: List<GitFileItem>): UnstagedPartition {
        val conflicted = mutableListOf<GitFileItem>()
        val trackedChanges = mutableListOf<GitFileItem>()
        val untracked = mutableListOf<GitFileItem>()

        for (item in unstagedFiles) {
            when {
                isConflictStatus(item.status) -> conflicted.add(item)
                item.status?.trim() == "?" -> untracked.add(item)
                else -> trackedChanges.add(item)
            }
        }
        return UnstagedPartition(
            conflicted = conflicted,
            trackedChanges = trackedChanges,
            untracked = untracked
        )
    }

    fun canSubmitCommit(message: String, stagedCount: Int, isAmend: Boolean): Boolean {
        return message.isNotBlank() && (isAmend || stagedCount > 0)
    }

    fun filterCommits(commits: List<CommitItem>, rawQuery: String): List<CommitItem> {
        val query = rawQuery.trim().lowercase()
        if (query.isEmpty()) return commits
        return commits.filter { item ->
            item.message.orEmpty().lowercase().contains(query) ||
                item.sha.orEmpty().lowercase().contains(query) ||
                item.author.orEmpty().lowercase().contains(query)
        }
    }

    fun isHeadCommit(commitSha: String?, headSha: String?): Boolean {
        return !headSha.isNullOrEmpty() && commitSha == headSha
    }

    fun isOpenableRemoteUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        return trimmed.startsWith("https://") ||
            trimmed.startsWith("http://") ||
            trimmed.startsWith("git@github.com:")
    }

    fun normalizeBrowserUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim().removeSuffix(".git")
        return if (trimmed.startsWith("git@github.com:")) {
            "https://github.com/" + trimmed.removePrefix("git@github.com:")
        } else {
            trimmed
        }
    }

    /**
     * Condenses HTTPS, HTTP, or SSH remote URLs into a short `host/path` subtitle for compact
     * headers (e.g. `https://github.com/org/repo.git` -> `github.com/org/repo`).
     */
    @JvmStatic
    fun formatCompactRemoteSubtitle(remoteUrl: String?): String {
        val raw = remoteUrl?.trim().orEmpty()
        if (raw.isEmpty()) return ""

        val withoutScheme = when {
            raw.startsWith("ssh://", ignoreCase = true) -> {
                val stripped = raw.substring("ssh://".length)
                val atIdx = stripped.indexOf('@')
                val slashIdx = stripped.indexOf('/')
                if (atIdx in 0 until slashIdx) stripped.substring(atIdx + 1) else stripped
            }
            raw.startsWith("https://", ignoreCase = true) -> raw.substring("https://".length)
            raw.startsWith("http://", ignoreCase = true) -> raw.substring("http://".length)
            raw.startsWith("git@", ignoreCase = true) -> {
                val afterAt = raw.substring("git@".length)
                val colonIdx = afterAt.indexOf(':')
                if (colonIdx > 0) {
                    afterAt.substring(0, colonIdx) + "/" + afterAt.substring(colonIdx + 1).trimStart('/')
                } else {
                    afterAt
                }
            }
            else -> raw
        }

        val cleaned = withoutScheme.trim().trimEnd('/').removeSuffix(".git").trimEnd('/')
        return cleaned
    }

    /**
     * Resolves the active remote from [remotes], preferring [selectedName], then `"origin"`,
     * and finally the first configured remote.
     */
    @JvmStatic
    fun resolveSelectedRemote(remotes: List<RemoteItem>, selectedName: String): RemoteItem? {
        if (remotes.isEmpty()) return null
        return remotes.firstOrNull { it.name == selectedName }
            ?: remotes.firstOrNull { it.name == "origin" }
            ?: remotes.firstOrNull()
    }

    fun computeChangesBadgeCount(stagedCount: Int, unstagedCount: Int): Int {
        return (stagedCount + unstagedCount).coerceAtLeast(0)
    }

    /**
     * Parses owner and repository name strictly from GitHub HTTPS or SSH remotes.
     * Rejects non-GitHub hosts (including spoofed prefixes like `github.com.evil.com`).
     */
    @JvmStatic
    fun parseGitHubRepoSlug(remoteUrl: String?): GitHubRepoSlug? {
        val raw = remoteUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null

        val pathPart = when {
            raw.startsWith("git@github.com:", ignoreCase = true) ->
                raw.substring("git@github.com:".length)
            raw.startsWith("ssh://", ignoreCase = true) ||
                raw.startsWith("https://", ignoreCase = true) ||
                raw.startsWith("http://", ignoreCase = true) -> {
                val uri = runCatching { URI(raw) }.getOrNull() ?: return null
                val host = uri.host?.lowercase() ?: return null
                if (host != "github.com") return null
                uri.path.orEmpty().trimStart('/')
            }
            else -> return null
        }

        val segments = pathPart.trim('/').removeSuffix(".git").split('/').filter { it.isNotBlank() }
        if (segments.size < 2) return null
        val owner = segments[0]
        val repo = segments[1].removeSuffix(".git")
        if (owner.isBlank() || repo.isBlank()) return null
        return GitHubRepoSlug(owner, repo)
    }

    @JvmStatic
    fun buildGitHubCommitUrl(remoteUrl: String?, commitSha: String?): String? {
        val slug = parseGitHubRepoSlug(remoteUrl) ?: return null
        val sha = commitSha?.trim().orEmpty()
        if (sha.isEmpty()) return null
        return "https://github.com/${slug.owner}/${slug.repo}/commit/$sha"
    }

    @JvmStatic
    @JvmOverloads
    fun buildGitHubFileUrl(
        remoteUrl: String?,
        refName: String?,
        relPath: String?,
        lineNumber: Int? = null
    ): String? {
        val slug = parseGitHubRepoSlug(remoteUrl) ?: return null
        val ref = refName?.trim().orEmpty().ifEmpty { "HEAD" }
        val normalizedPath = relPath?.trim()?.replace('\\', '/')?.trimStart('/').orEmpty()
        if (normalizedPath.isEmpty()) return null

        val encodedRef = encodePathSegment(ref)
        val encodedPath = normalizedPath.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegment(it) }
        val lineAnchor = if (lineNumber != null && lineNumber > 0) "#L$lineNumber" else ""
        return "https://github.com/${slug.owner}/${slug.repo}/blob/$encodedRef/$encodedPath$lineAnchor"
    }

    /**
     * Builds a GitHub `tree/` URL for a tracked directory.
     */
    @JvmStatic
    fun buildGitHubTreeUrl(
        remoteUrl: String?,
        refName: String?,
        relPath: String?
    ): String? {
        val slug = parseGitHubRepoSlug(remoteUrl) ?: return null
        val ref = refName?.trim().orEmpty().ifEmpty { "HEAD" }
        val normalizedPath = relPath?.trim()?.replace('\\', '/')?.trim('/').orEmpty()
        val encodedRef = encodePathSegment(ref)
        if (normalizedPath.isEmpty()) {
            return "https://github.com/${slug.owner}/${slug.repo}/tree/$encodedRef"
        }
        val encodedPath = normalizedPath.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegment(it) }
        return "https://github.com/${slug.owner}/${slug.repo}/tree/$encodedRef/$encodedPath"
    }

    /**
     * Resolves which Git and GitHub actions apply to a file-tree entry.
     * Prevents Discard Changes on untracked files (M-02), shows History/Blame/Open on
     * clean tracked files (M-03), and gates Open on GitHub behind a valid GitHub remote (M-05).
     */
    @JvmStatic
    fun resolveFileTreeGitActions(
        isGitRepo: Boolean,
        isDirectory: Boolean,
        status: FileStatus.Type?,
        isIgnored: Boolean,
        isTrackedInGit: Boolean,
        hasGitHubRemote: Boolean,
        isSignedInToGitHub: Boolean
    ): FileTreeGitActionFlags {
        val isStaged = status == FileStatus.Type.STAGED_ADDED ||
            status == FileStatus.Type.STAGED_MODIFIED ||
            status == FileStatus.Type.STAGED_DELETED
        val isUntracked = status == FileStatus.Type.UNTRACKED

        return FileTreeGitActionFlags(
            isStaged = isStaged,
            isUntracked = isUntracked,
            canViewDiff = isGitRepo && !isDirectory && status != null && !isUntracked,
            canStage = isGitRepo && !isDirectory && status != null && !isStaged,
            canUnstage = isGitRepo && !isDirectory && isStaged,
            canDiscard = isGitRepo && !isDirectory && status != null && !isStaged && !isUntracked,
            canAddToGitIgnore = isGitRepo && !isIgnored,
            canViewHistory = isGitRepo && !isDirectory && !isUntracked && !isIgnored && isTrackedInGit,
            canViewBlame = isGitRepo && !isDirectory && !isUntracked && !isIgnored && isTrackedInGit,
            canOpenOnGitHub = isGitRepo && hasGitHubRemote && !isUntracked && !isIgnored && isTrackedInGit,
            canShareAsGist = !isDirectory && isSignedInToGitHub
        )
    }

    fun filterGitHubRepos(
        repos: List<GitHubRepoItem>,
        filter: RepoFilter,
        query: String,
        currentUserLogin: String? = null
    ): List<GitHubRepoItem> {
        val q = query.trim().lowercase()
        val ownerFilter = currentUserLogin?.trim()?.lowercase().orEmpty()
        return repos.filter { item ->
            val passesFilter = when (filter) {
                RepoFilter.ALL -> true
                RepoFilter.OWNED -> ownerFilter.isEmpty() || item.ownerLogin.lowercase() == ownerFilter
                RepoFilter.PRIVATE -> item.isPrivate
                RepoFilter.PUBLIC -> !item.isPrivate
                RepoFilter.FORKS -> item.isFork
            }
            if (!passesFilter) return@filter false
            if (q.isEmpty()) return@filter true
            item.name.lowercase().contains(q) ||
                item.fullName.lowercase().contains(q) ||
                item.description.lowercase().contains(q) ||
                item.language.lowercase().contains(q)
        }
    }

    private fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")
}
