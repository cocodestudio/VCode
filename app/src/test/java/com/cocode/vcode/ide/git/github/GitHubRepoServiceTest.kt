package com.cocode.vcode.ide.git.github

import com.cocode.vcode.ide.ui.git.compose.GitUiLogic
import com.cocode.vcode.ide.ui.git.compose.RepoFilter
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

class GitHubRepoServiceTest {

    private lateinit var server: HttpServer
    private lateinit var service: GitHubRepoService
    private val lastMethod = AtomicReference("")
    private val lastPath = AtomicReference("")
    private val lastBody = AtomicReference("")

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        service = GitHubRepoService(GitHubHttpClient(baseUrl))
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun respond(exchange: HttpExchange, code: Int, body: String, headers: Map<String, String> = emptyMap()) {
        headers.forEach { (k, v) -> exchange.responseHeaders.add(k, v) }
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.sendResponseHeaders(code, if (code == 204) -1 else bytes.size.toLong())
        if (code != 204) {
            exchange.responseBody.use { it.write(bytes) }
        } else {
            exchange.close()
        }
    }

    @Test
    fun fetchProfile_parsesUserScopesAndRateLimitHeaders() {
        server.createContext("/user") { exchange ->
            assertEquals("Bearer secret-token", exchange.requestHeaders.getFirst("Authorization"))
            assertEquals("2022-11-28", exchange.requestHeaders.getFirst("X-GitHub-Api-Version"))
            respond(
                exchange,
                200,
                """{"login":"octocat","name":"The Octocat","avatar_url":"https://example.com/a.png","html_url":"https://github.com/octocat","public_repos":12,"total_private_repos":5}""",
                mapOf(
                    "X-OAuth-Scopes" to "repo, write:public_key, gist",
                    "X-RateLimit-Remaining" to "4985",
                    "X-RateLimit-Limit" to "5000",
                    "X-RateLimit-Reset" to "1760000000"
                )
            )
        }

        val profile = service.fetchProfile("secret-token")
        assertEquals("octocat", profile.login)
        assertEquals(12, profile.publicRepos)
        assertEquals(5, profile.totalPrivateRepos)
        assertEquals(listOf("repo", "write:public_key", "gist"), profile.scopes)
        assertEquals(4985, profile.rateLimitRemaining)
        assertEquals(5000, profile.rateLimitLimit)
        assertEquals(1760000000L, profile.rateLimitResetEpochSec)
    }

    @Test
    fun listUserRepositories_parsesRepoFieldsAndRfc5988NextPageLink() {
        server.createContext("/user/repos") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
            if (query.contains("page=1")) {
                respond(
                    exchange,
                    200,
                    """[{"id":1,"name":"vcode","full_name":"octocat/vcode","owner":{"login":"octocat"},"description":"Mobile IDE","private":true,"fork":false,"archived":false,"default_branch":"main","clone_url":"https://github.com/octocat/vcode.git","ssh_url":"git@github.com:octocat/vcode.git","html_url":"https://github.com/octocat/vcode","language":"Kotlin","stargazers_count":42,"updated_at":"2026-12-01T00:00:00Z"}]""",
                    mapOf("Link" to """<https://api.github.com/user/repos?per_page=30&page=2>; rel="next", <https://api.github.com/user/repos?per_page=30&page=5>; rel="last"""")
                )
            } else {
                respond(exchange, 200, "[]")
            }
        }

        val page1 = service.listUserRepositories("tok", page = 1, perPage = 30)
        assertEquals(1, page1.items.size)
        assertTrue(page1.hasMore)
        assertEquals(2, page1.nextPage)
        assertEquals("octocat/vcode", page1.items[0].fullName)
        assertTrue(page1.items[0].isPrivate)
        assertEquals("Kotlin", page1.items[0].language)

        val page2 = service.listUserRepositories("tok", page = 2, perPage = 30)
        assertFalse(page2.hasMore)
        assertNull(page2.nextPage)
    }

    @Test
    fun uploadSshKey_handlesSuccessDuplicate422AndMissingScope403WithoutLeakingToken() {
        val secretToken = "ghp_SUPER_SECRET_TOKEN_DO_NOT_LEAK_987654"
        val mode = AtomicReference("ok")
        server.createContext("/user/keys") { exchange ->
            lastBody.set(String(exchange.requestBody.readBytes(), StandardCharsets.UTF_8))
            when (mode.get()) {
                "ok" -> respond(exchange, 201, """{"id":99,"title":"VCode Phone","key":"ssh-ed25519 AAAA","created_at":"2026-12-01T00:00:00Z"}""")
                "dup" -> respond(exchange, 422, """{"message":"Validation Failed","errors":[{"message":"key is already in use"}],"echo":"$secretToken"}""")
                else -> respond(exchange, 403, """{"message":"Resource not accessible by integration $secretToken"}""")
            }
        }

        val created = service.uploadSshKey(secretToken, "VCode Phone", "ssh-ed25519 AAAA")
        assertEquals(99L, created.id)
        assertTrue(lastBody.get().contains("\"title\":\"VCode Phone\""))
        assertTrue(lastBody.get().contains("\"key\":\"ssh-ed25519 AAAA\""))

        mode.set("dup")
        try {
            service.uploadSshKey(secretToken, "VCode Phone", "ssh-ed25519 AAAA")
            fail("Expected 422 duplicate error")
        } catch (e: GitHubApiException) {
            assertEquals(422, e.statusCode)
            assertTrue(e.userMessage.contains("already registered"))
            assertFalse(e.message.orEmpty().contains(secretToken))
        }

        mode.set("403")
        try {
            service.uploadSshKey(secretToken, "VCode Phone", "ssh-ed25519 AAAA")
            fail("Expected 403 missing scope error")
        } catch (e: GitHubApiException) {
            assertEquals(403, e.statusCode)
            assertTrue(e.isMissingScope)
            assertFalse(e.message.orEmpty().contains(secretToken))
        }
    }

    @Test
    fun forkAndStarEndpoints_sendExpectedMethodsAndInterpret204vs404() {
        val starStatus = AtomicReference(204)
        server.createContext("/repos/octocat/vcode/forks") { exchange ->
            lastMethod.set(exchange.requestMethod)
            lastPath.set(exchange.requestURI.path)
            respond(
                exchange,
                202,
                """{"id":2,"name":"vcode","full_name":"me/vcode","owner":{"login":"me"},"clone_url":"https://github.com/me/vcode.git","ssh_url":"git@github.com:me/vcode.git","html_url":"https://github.com/me/vcode"}"""
            )
        }
        server.createContext("/user/starred/octocat/vcode") { exchange ->
            lastMethod.set(exchange.requestMethod)
            when (exchange.requestMethod) {
                "GET" -> respond(exchange, starStatus.get(), "")
                "PUT", "DELETE" -> respond(exchange, 204, "")
                else -> respond(exchange, 405, "")
            }
        }

        val forked = service.forkRepository("tok", "octocat", "vcode")
        assertEquals("POST", lastMethod.get())
        assertEquals("me/vcode", forked.fullName)

        starStatus.set(204)
        assertTrue(service.isRepositoryStarred("tok", "octocat", "vcode"))

        starStatus.set(404)
        assertFalse(service.isRepositoryStarred("tok", "octocat", "vcode"))

        service.setRepositoryStarred("tok", "octocat", "vcode", true)
        assertEquals("PUT", lastMethod.get())

        service.setRepositoryStarred("tok", "octocat", "vcode", false)
        assertEquals("DELETE", lastMethod.get())
    }

    @Test
    fun gitUiLogic_parsesGitHubSlugsRejectsSpoofedHostsAndBuildsCommitAndEncodedFileUrls() {
        val https = GitUiLogic.parseGitHubRepoSlug("https://github.com/octocat/hello-world.git")
        assertNotNull(https)
        assertEquals("octocat", https!!.owner)
        assertEquals("hello-world", https.repo)

        val ssh = GitUiLogic.parseGitHubRepoSlug("git@github.com:octocat/hello-world.git")
        assertEquals("octocat", ssh?.owner)
        assertEquals("hello-world", ssh?.repo)

        val sshScheme = GitUiLogic.parseGitHubRepoSlug("ssh://git@github.com/octocat/hello-world.git")
        assertEquals("octocat", sshScheme?.owner)
        assertEquals("hello-world", sshScheme?.repo)

        assertNull(GitUiLogic.parseGitHubRepoSlug("https://github.com.evil.com/octocat/repo.git"))
        assertNull(GitUiLogic.parseGitHubRepoSlug("https://gitlab.com/octocat/repo.git"))

        assertEquals(
            "https://github.com/octocat/hello-world/commit/abc1234",
            GitUiLogic.buildGitHubCommitUrl("git@github.com:octocat/hello-world.git", "abc1234")
        )
        assertEquals(
            "https://github.com/octocat/hello-world/blob/main/src/my%20file.kt#L42",
            GitUiLogic.buildGitHubFileUrl("https://github.com/octocat/hello-world.git", "main", "src/my file.kt", 42)
        )
    }

    @Test
    fun gitUiLogic_filtersGitHubReposByCategoryAndSearchQuery() {
        val repos = listOf(
            GitHubRepoItem(1, "vcode", "me/vcode", "me", "Android IDE", true, false, false, "main", "", "", "", "Kotlin", 10, ""),
            GitHubRepoItem(2, "docs", "org/docs", "org", "Public docs", false, false, false, "main", "", "", "", "Markdown", 5, ""),
            GitHubRepoItem(3, "jgit-fork", "me/jgit-fork", "me", "Forked lib", false, true, false, "master", "", "", "", "Java", 1, "")
        )

        assertEquals(3, GitUiLogic.filterGitHubRepos(repos, RepoFilter.ALL, "").size)
        assertEquals(listOf(1L), GitUiLogic.filterGitHubRepos(repos, RepoFilter.PRIVATE, "").map { it.id })
        assertEquals(listOf(2L, 3L), GitUiLogic.filterGitHubRepos(repos, RepoFilter.PUBLIC, "").map { it.id })
        assertEquals(listOf(3L), GitUiLogic.filterGitHubRepos(repos, RepoFilter.FORKS, "").map { it.id })
        assertEquals(listOf(1L, 3L), GitUiLogic.filterGitHubRepos(repos, RepoFilter.OWNED, "", "me").map { it.id })
        assertEquals(listOf(1L), GitUiLogic.filterGitHubRepos(repos, RepoFilter.ALL, "kotlin").map { it.id })
    }
}
