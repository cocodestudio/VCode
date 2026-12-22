package com.cocode.vcode.ide.ui.git.compose

import com.cocode.vcode.ide.git.model.CommitItem
import com.cocode.vcode.ide.git.model.GitFileItem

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

    fun computeChangesBadgeCount(stagedCount: Int, unstagedCount: Int): Int {
        return (stagedCount + unstagedCount).coerceAtLeast(0)
    }
}
