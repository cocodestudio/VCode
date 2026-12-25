package com.cocode.vcode.ide.ui.git

import com.cocode.vcode.ide.git.model.CommitItem
import com.cocode.vcode.ide.git.model.FileStatus
import com.cocode.vcode.ide.git.model.GitFileItem
import com.cocode.vcode.ide.git.model.RemoteItem
import com.cocode.vcode.ide.ui.git.compose.GitStatusKind
import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic unit tests for pure Git UI logic helpers used across the Compose Git screens.
 */
class GitUiLogicTest {

    @Test
    fun partitionUnstagedFiles_splitsConflictedTrackedAndUntracked() {
        val items = listOf(
            GitFileItem("src/Conflict.kt", "Conflict.kt", "U", false),
            GitFileItem("src/Modified.kt", "Modified.kt", "M", false),
            GitFileItem("src/Deleted.kt", "Deleted.kt", "D", false),
            GitFileItem("src/Renamed.kt", "Renamed.kt", "R", false),
            GitFileItem("src/NewFile.kt", "NewFile.kt", "?", false)
        )

        val partition = GitUiLogic.partitionUnstagedFiles(items)

        assertEquals(listOf("src/Conflict.kt"), partition.conflicted.map { it.path })
        assertEquals(
            listOf("src/Modified.kt", "src/Deleted.kt", "src/Renamed.kt"),
            partition.trackedChanges.map { it.path }
        )
        assertEquals(listOf("src/NewFile.kt"), partition.untracked.map { it.path })
    }

    @Test
    fun canSubmitCommit_enforcesMessageAndStagedOrAmendRules() {
        assertFalse(GitUiLogic.canSubmitCommit("", stagedCount = 2, isAmend = false))
        assertFalse(GitUiLogic.canSubmitCommit("   ", stagedCount = 0, isAmend = true))
        assertFalse(GitUiLogic.canSubmitCommit("feat: add tabs", stagedCount = 0, isAmend = false))
        assertTrue(GitUiLogic.canSubmitCommit("feat: add tabs", stagedCount = 1, isAmend = false))
        assertTrue(GitUiLogic.canSubmitCommit("fix: amend msg", stagedCount = 0, isAmend = true))
    }

    @Test
    fun filterCommits_matchesMessageShaAndAuthorCaseInsensitively() {
        val commits = listOf(
            CommitItem("aaa11112222", "aaa1111", "feat: add dark mode", "Alice", "1h ago"),
            CommitItem("bbb33334444", "bbb3333", "fix: crash on resume", "Bob", "2h ago"),
            CommitItem("ccc55556666", "ccc5555", "chore: update gradle", "Charlie", "3h ago")
        )

        assertEquals(3, GitUiLogic.filterCommits(commits, "   ").size)
        assertEquals(listOf("aaa11112222"), GitUiLogic.filterCommits(commits, "DARK MODE").map { it.sha })
        assertEquals(listOf("bbb33334444"), GitUiLogic.filterCommits(commits, "BBB333").map { it.sha })
        assertEquals(listOf("ccc55556666"), GitUiLogic.filterCommits(commits, "charlie").map { it.sha })
        assertTrue(GitUiLogic.filterCommits(commits, "nonexistent").isEmpty())
    }

    @Test
    fun isHeadCommit_matchesOnlyTrueHeadSha() {
        val headSha = "aaa11112222"
        assertTrue(GitUiLogic.isHeadCommit("aaa11112222", headSha))
        assertFalse(GitUiLogic.isHeadCommit("bbb33334444", headSha))
        assertFalse(GitUiLogic.isHeadCommit("aaa11112222", null))
        assertFalse(GitUiLogic.isHeadCommit("aaa11112222", ""))
    }

    @Test
    fun normalizeBrowserUrl_andOpenableCheck_handleSshHttpsAndInvalid() {
        assertTrue(GitUiLogic.isOpenableRemoteUrl("git@github.com:cocodestudio/VCode.git"))
        assertTrue(GitUiLogic.isOpenableRemoteUrl("https://github.com/cocodestudio/VCode.git"))
        assertFalse(GitUiLogic.isOpenableRemoteUrl(""))
        assertFalse(GitUiLogic.isOpenableRemoteUrl("not-a-url"))

        assertEquals(
            "https://github.com/cocodestudio/VCode",
            GitUiLogic.normalizeBrowserUrl("git@github.com:cocodestudio/VCode.git")
        )
        assertEquals(
            "https://github.com/cocodestudio/VCode",
            GitUiLogic.normalizeBrowserUrl("https://github.com/cocodestudio/VCode.git")
        )
    }

    @Test
    fun classifyGitStatus_distinguishesEveryStatusCode() {
        assertEquals(GitStatusKind.ADDED, GitUiLogic.classifyGitStatus("A", isStaged = true))
        assertEquals(GitStatusKind.MODIFIED, GitUiLogic.classifyGitStatus("M", isStaged = false))
        assertEquals(GitStatusKind.DELETED, GitUiLogic.classifyGitStatus("D", isStaged = false))
        assertEquals(GitStatusKind.RENAMED, GitUiLogic.classifyGitStatus("R", isStaged = true))
        assertEquals(GitStatusKind.UNTRACKED, GitUiLogic.classifyGitStatus("?", isStaged = false))
        assertEquals(GitStatusKind.CONFLICTED, GitUiLogic.classifyGitStatus("U", isStaged = false))
        assertEquals(GitStatusKind.CONFLICTED, GitUiLogic.classifyGitStatus("AA", isStaged = false))
    }

    @Test
    fun computeChangesBadgeCount_sumsStagedAndUnstagedSafely() {
        assertEquals(0, GitUiLogic.computeChangesBadgeCount(0, 0))
        assertEquals(5, GitUiLogic.computeChangesBadgeCount(2, 3))
        assertEquals(0, GitUiLogic.computeChangesBadgeCount(-1, -2))
    }

    @Test
    fun formatCompactRemoteSubtitle_stripsSchemeGitSuffixAndHandlesSshAndHttps() {
        assertEquals(
            "github.com/org/repo",
            GitUiLogic.formatCompactRemoteSubtitle("https://github.com/org/repo.git")
        )
        assertEquals(
            "github.com/org/repo",
            GitUiLogic.formatCompactRemoteSubtitle("git@github.com:org/repo.git")
        )
        assertEquals(
            "gitlab.com/org/repo",
            GitUiLogic.formatCompactRemoteSubtitle("ssh://git@gitlab.com/org/repo.git")
        )
        assertEquals("", GitUiLogic.formatCompactRemoteSubtitle("   "))
        assertEquals("", GitUiLogic.formatCompactRemoteSubtitle(null))
    }

    @Test
    fun resolveSelectedRemote_prefersMatchingNameThenOriginThenFirst() {
        val origin = RemoteItem("origin", "https://github.com/a/b.git", "https://github.com/a/b.git")
        val upstream = RemoteItem("upstream", "https://github.com/c/d.git", "https://github.com/c/d.git")
        val fork = RemoteItem("fork", "https://github.com/e/f.git", "https://github.com/e/f.git")

        assertEquals(
            "upstream",
            GitUiLogic.resolveSelectedRemote(listOf(origin, upstream), "upstream")?.name
        )
        assertEquals(
            "origin",
            GitUiLogic.resolveSelectedRemote(listOf(fork, origin), "deleted")?.name
        )
        assertEquals(
            "fork",
            GitUiLogic.resolveSelectedRemote(listOf(fork, upstream), "deleted")?.name
        )
        assertNull(GitUiLogic.resolveSelectedRemote(emptyList(), "origin"))
    }

    @Test
    fun resolveFileTreeGitActions_enforcesCleanTrackedUntrackedIgnoredAndGitHubRules() {
        // Clean committed file + GitHub remote: History/Blame/Open visible, Diff/Discard hidden (M-03).
        val cleanTracked = GitUiLogic.resolveFileTreeGitActions(
            isGitRepo = true,
            isDirectory = false,
            status = null,
            isIgnored = false,
            isTrackedInGit = true,
            hasGitHubRemote = true,
            isSignedInToGitHub = false
        )
        assertTrue(cleanTracked.canViewHistory)
        assertTrue(cleanTracked.canViewBlame)
        assertTrue(cleanTracked.canOpenOnGitHub)
        assertFalse(cleanTracked.canViewDiff)
        assertFalse(cleanTracked.canDiscard)

        // Untracked file: Stage visible, Discard/History/Blame/Open hidden (M-02).
        val untracked = GitUiLogic.resolveFileTreeGitActions(
            isGitRepo = true,
            isDirectory = false,
            status = FileStatus.Type.UNTRACKED,
            isIgnored = false,
            isTrackedInGit = false,
            hasGitHubRemote = true,
            isSignedInToGitHub = true
        )
        assertTrue(untracked.canStage)
        assertFalse(untracked.canDiscard)
        assertFalse(untracked.canViewHistory)
        assertFalse(untracked.canViewBlame)
        assertFalse(untracked.canOpenOnGitHub)
        assertTrue(untracked.canShareAsGist)

        // Modified tracked file + non-GitHub remote: Open on GitHub hidden (M-05).
        val modifiedNonGh = GitUiLogic.resolveFileTreeGitActions(
            isGitRepo = true,
            isDirectory = false,
            status = FileStatus.Type.UNSTAGED_MODIFIED,
            isIgnored = false,
            isTrackedInGit = true,
            hasGitHubRemote = false,
            isSignedInToGitHub = false
        )
        assertTrue(modifiedNonGh.canViewDiff)
        assertTrue(modifiedNonGh.canStage)
        assertTrue(modifiedNonGh.canDiscard)
        assertTrue(modifiedNonGh.canViewHistory)
        assertFalse(modifiedNonGh.canOpenOnGitHub)

        // Ignored file: Add to .gitignore, History, and Open on GitHub all hidden.
        val ignored = GitUiLogic.resolveFileTreeGitActions(
            isGitRepo = true,
            isDirectory = false,
            status = null,
            isIgnored = true,
            isTrackedInGit = false,
            hasGitHubRemote = true,
            isSignedInToGitHub = false
        )
        assertFalse(ignored.canAddToGitIgnore)
        assertFalse(ignored.canViewHistory)
        assertFalse(ignored.canOpenOnGitHub)

        // Tracked folder + GitHub remote: Add to .gitignore & Open on GitHub visible (M-06).
        val folder = GitUiLogic.resolveFileTreeGitActions(
            isGitRepo = true,
            isDirectory = true,
            status = null,
            isIgnored = false,
            isTrackedInGit = true,
            hasGitHubRemote = true,
            isSignedInToGitHub = true
        )
        assertTrue(folder.canAddToGitIgnore)
        assertTrue(folder.canOpenOnGitHub)
        assertFalse(folder.canViewDiff)
        assertFalse(folder.canShareAsGist)
    }
}
