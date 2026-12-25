package com.cocode.vcode.ide.git.github

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

class GitHubCollaborationServiceTest {

    private lateinit var server: HttpServer
    private lateinit var prService: GitHubPullRequestService
    private lateinit var issueService: GitHubIssueService
    private val lastMethod = AtomicReference("")
    private val lastBody = AtomicReference("")

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        val http = GitHubHttpClient("http://127.0.0.1:${server.address.port}")
        prService = GitHubPullRequestService(http)
        issueService = GitHubIssueService(http)
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun respond(exchange: HttpExchange, code: Int, body: String, headers: Map<String, String> = emptyMap()) {
        headers.forEach { (k, v) -> exchange.responseHeaders.add(k, v) }
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun listPullRequests_parsesFieldsDraftStateAndPagination() {
        server.createContext("/repos/octo/app/pulls") { exchange ->
            respond(
                exchange,
                200,
                """[{"number":12,"title":"Add feature","body":"Details","state":"open","draft":true,"merged_at":null,"user":{"login":"dev"},"head":{"ref":"feat","sha":"abc1234567"},"base":{"ref":"main"},"html_url":"https://github.com/octo/app/pull/12","comments":3,"changed_files":2,"additions":15,"deletions":4,"labels":[{"name":"enhancement","color":"a2eeef","description":""}],"updated_at":"2026-12-01T00:00:00Z"}]""",
                mapOf("Link" to """<https://api.github.com/repos/octo/app/pulls?page=2>; rel="next"""")
            )
        }

        val page = prService.listPullRequests("tok", "octo", "app", "open", 1, 30)
        assertEquals(1, page.items.size)
        assertTrue(page.hasMore)
        assertEquals(2, page.nextPage)
        val pr = page.items[0]
        assertEquals(12, pr.number)
        assertTrue(pr.isDraft)
        assertFalse(pr.isMerged)
        assertEquals("feat", pr.headRef)
        assertEquals("main", pr.baseRef)
        assertEquals("enhancement", pr.labels[0].name)
    }

    @Test
    fun createReviewAndMergePullRequest_sendExactEndpointsMethodsAndBodies() {
        val secretToken = "ghp_SECRET_COLLAB_TOKEN_112233"
        val mergeStatus = AtomicReference(200)

        server.createContext("/repos/octo/app/pulls/7/reviews") { exchange ->
            lastMethod.set(exchange.requestMethod)
            lastBody.set(String(exchange.requestBody.readBytes(), StandardCharsets.UTF_8))
            respond(exchange, 200, """{"id":1}""")
        }
        server.createContext("/repos/octo/app/pulls/7/merge") { exchange ->
            lastMethod.set(exchange.requestMethod)
            lastBody.set(String(exchange.requestBody.readBytes(), StandardCharsets.UTF_8))
            respond(exchange, mergeStatus.get(), if (mergeStatus.get() == 200) """{"merged":true}""" else """{"message":"Merge conflict $secretToken"}""")
        }
        server.createContext("/repos/octo/app/pulls") { exchange ->
            lastMethod.set(exchange.requestMethod)
            lastBody.set(String(exchange.requestBody.readBytes(), StandardCharsets.UTF_8))
            respond(exchange, 201, """{"number":7,"title":"Ship it","state":"open","draft":false,"user":{"login":"dev"},"head":{"ref":"f","sha":"111"},"base":{"ref":"main"}}""")
        }

        val created = prService.createPullRequest(secretToken, "octo", "app", "Ship it", "Body", "f", "main", false)
        assertEquals("POST", lastMethod.get())
        assertEquals(7, created.number)

        prService.submitReview(secretToken, "octo", "app", 7, PrReviewEvent.APPROVE, "LGTM")
        assertEquals("POST", lastMethod.get())
        assertTrue(lastBody.get().contains("\"event\":\"APPROVE\""))

        prService.mergePullRequest(secretToken, "octo", "app", 7, PrMergeMethod.SQUASH, "Ship it (#7)")
        assertEquals("PUT", lastMethod.get())
        assertTrue(lastBody.get().contains("\"merge_method\":\"squash\""))

        mergeStatus.set(409)
        try {
            prService.mergePullRequest(secretToken, "octo", "app", 7, PrMergeMethod.MERGE)
            fail("Expected 409 conflict exception")
        } catch (e: GitHubApiException) {
            assertEquals(409, e.statusCode)
            assertFalse(e.message.orEmpty().contains(secretToken))
        }
    }

    @Test
    fun listPrFilesCommitsChecksAndComments_parseStructuredPayloads() {
        server.createContext("/repos/octo/app/pulls/5/files") { exchange ->
            respond(exchange, 200, """[{"filename":"a.kt","status":"modified","additions":3,"deletions":1,"patch":"@@ -1 +1 @@\n-old\n+new"}]""")
        }
        server.createContext("/repos/octo/app/pulls/5/commits") { exchange ->
            respond(exchange, 200, """[{"sha":"abcdef123456","commit":{"message":"Fix bug\nMore","author":{"name":"Alice","date":"2026-12-01T00:00:00Z"}}}]""")
        }
        server.createContext("/repos/octo/app/commits/abcdef123456/check-runs") { exchange ->
            respond(exchange, 200, """{"check_runs":[{"name":"CI Build","status":"completed","conclusion":"success","html_url":"https://example.com"}]}""")
        }
        server.createContext("/repos/octo/app/issues/5/comments") { exchange ->
            respond(exchange, 200, """[{"id":55,"user":{"login":"bob"},"body":"Looks good","created_at":"2026-12-01T00:00:00Z","html_url":"https://example.com"}]""")
        }

        val files = prService.listPullRequestFiles("tok", "octo", "app", 5).items
        assertEquals("a.kt", files[0].filename)
        assertTrue(files[0].patch!!.contains("+new"))

        val commits = prService.listPullRequestCommits("tok", "octo", "app", 5)
        assertEquals("abcdef1", commits[0].shortSha)
        assertEquals("Alice", commits[0].authorName)

        val checks = prService.listCheckRuns("tok", "octo", "app", "abcdef123456")
        assertEquals("success", checks[0].conclusion)

        val comments = prService.listComments("tok", "octo", "app", 5).items
        assertEquals("bob", comments[0].authorLogin)
    }

    @Test
    fun listIssues_excludesPullRequestsAndFiltersByLabelAndState() {
        server.createContext("/repos/octo/app/issues") { exchange ->
            val q = exchange.requestURI.rawQuery.orEmpty()
            assertTrue(q.contains("state=open"))
            assertTrue(q.contains("labels=bug"))
            respond(
                exchange,
                200,
                """[
                    {"number":10,"title":"Real bug","body":"Crash","state":"open","user":{"login":"u1"},"comments":2,"labels":[{"name":"bug","color":"d73a4a","description":""}],"assignees":[{"login":"a1"}],"html_url":"https://github.com/octo/app/issues/10","updated_at":"2026-12-01"},
                    {"number":11,"title":"Actually a PR","body":"","state":"open","pull_request":{"url":"https://api.github.com/repos/octo/app/pulls/11"},"user":{"login":"u2"},"comments":0,"labels":[],"assignees":[],"html_url":"https://github.com/octo/app/pull/11","updated_at":"2026-12-01"}
                ]"""
            )
        }

        val page = issueService.listIssues("tok", "octo", "app", state = "open", label = "bug")
        assertEquals(1, page.items.size)
        assertEquals(10, page.items[0].number)
        assertEquals("Real bug", page.items[0].title)
    }

    @Test
    fun createIssueCommentAndToggleState_sendExpectedPayloads() {
        server.createContext("/repos/octo/app/issues/10") { exchange ->
            val effectiveMethod = exchange.requestHeaders.getFirst("X-HTTP-Method-Override") ?: exchange.requestMethod
            lastMethod.set(effectiveMethod)
            lastBody.set(String(exchange.requestBody.readBytes(), StandardCharsets.UTF_8))
            respond(exchange, 200, """{"number":10,"title":"Bug","body":"","state":"closed","user":{"login":"u1"},"comments":0,"labels":[],"assignees":[],"html_url":"","updated_at":""}""")
        }
        server.createContext("/repos/octo/app/issues") { exchange ->
            lastMethod.set(exchange.requestMethod)
            lastBody.set(String(exchange.requestBody.readBytes(), StandardCharsets.UTF_8))
            respond(exchange, 201, """{"number":15,"title":"New","body":"Desc","state":"open","user":{"login":"u1"},"comments":0,"labels":[{"name":"bug","color":"","description":""}],"assignees":[],"html_url":"","updated_at":""}""")
        }

        val created = issueService.createIssue("tok", "octo", "app", "New", "Desc", listOf("bug"))
        assertEquals("POST", lastMethod.get())
        assertEquals(15, created.number)
        assertTrue(lastBody.get().contains("\"bug\""))

        val closed = issueService.updateIssueState("tok", "octo", "app", 10, "closed")
        assertEquals("PATCH", lastMethod.get())
        assertEquals("closed", closed.state)
    }
}
