package com.cocode.vcode.ide.git.github

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference

/**
 * Deterministic loopback HTTP tests covering GitHub Actions, Releases, and Gists services,
 * including safe 302 redirect handling without forwarding Authorization headers.
 */
class GitHubPlatformServiceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var apiServer: HttpServer
    private lateinit var logStorageServer: HttpServer
    private lateinit var httpClient: GitHubHttpClient
    private lateinit var actionsService: GitHubActionsService
    private lateinit var releaseService: GitHubReleaseService
    private lateinit var gistService: GitHubGistService

    private val storageAuthHeader = AtomicReference<String?>("UNSET")
    private val lastRequestBody = AtomicReference<String>("")
    private val lastRequestMethod = AtomicReference<String>("")
    private val lastRequestPath = AtomicReference<String>("")

    @Before
    fun setUp() {
        logStorageServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        logStorageServer.createContext("/signed-log") { exchange ->
            storageAuthHeader.set(exchange.requestHeaders.getFirst("Authorization"))
            val body = ("\u001B[32mPASS\u001B[0m step output\n").toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        logStorageServer.createContext("/huge-log") { exchange ->
            storageAuthHeader.set(exchange.requestHeaders.getFirst("Authorization"))
            val chunk = "A".repeat(600 * 1024).toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, chunk.size.toLong())
            exchange.responseBody.use { it.write(chunk) }
        }
        logStorageServer.start()

        val storagePort = logStorageServer.address.port

        apiServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        apiServer.createContext("/repos/acme/demo/actions/workflows/7/dispatches") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            lastRequestPath.set(exchange.requestURI.path)
            lastRequestBody.set(exchange.requestBody.bufferedReader(StandardCharsets.UTF_8).readText())
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        apiServer.createContext("/repos/acme/demo/actions/workflows") { exchange ->
            val json = """
                {"workflows":[{"id":7,"name":"CI Build","path":".github/workflows/ci.yml","state":"active","html_url":"https://github.com/acme/demo/actions/workflows/ci.yml"}]}
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }
        apiServer.createContext("/repos/acme/demo/actions/runs/42/jobs") { exchange ->
            val json = """
                {"jobs":[{"id":101,"name":"build","status":"completed","conclusion":"success","started_at":"2026-01-01T00:00:00Z","completed_at":"2026-01-01T00:01:00Z","html_url":"https://github.com/acme/demo/runs/42/jobs/101","steps":[{"number":1,"name":"Checkout","status":"completed","conclusion":"success"}]}]}
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }
        apiServer.createContext("/repos/acme/demo/actions/runs/42/rerun-failed-jobs") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            lastRequestPath.set(exchange.requestURI.path)
            exchange.sendResponseHeaders(201, 0)
            exchange.responseBody.close()
        }
        apiServer.createContext("/repos/acme/demo/actions/runs/42/rerun") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            lastRequestPath.set(exchange.requestURI.path)
            exchange.sendResponseHeaders(201, 0)
            exchange.responseBody.close()
        }
        apiServer.createContext("/repos/acme/demo/actions/runs/42/cancel") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            lastRequestPath.set(exchange.requestURI.path)
            exchange.sendResponseHeaders(202, 0)
            exchange.responseBody.close()
        }
        apiServer.createContext("/repos/acme/demo/actions/runs") { exchange ->
            val json = """
                {"workflow_runs":[{"id":42,"run_number":12,"name":"CI Build","display_title":"Fix build","workflow_id":7,"head_branch":"main","head_sha":"abc1234","event":"push","status":"completed","conclusion":"success","actor":{"login":"octocat"},"html_url":"https://github.com/acme/demo/actions/runs/42","created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:02:00Z"}]}
            """.trimIndent().toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }
        apiServer.createContext("/repos/acme/demo/actions/jobs/101/logs") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:$storagePort/signed-log")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        apiServer.createContext("/repos/acme/demo/actions/jobs/202/logs") { exchange ->
            exchange.responseHeaders.add("Location", "http://127.0.0.1:$storagePort/huge-log")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        apiServer.createContext("/repos/acme/demo/releases/99") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            lastRequestPath.set(exchange.requestURI.path)
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        apiServer.createContext("/repos/acme/demo/releases") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            if (exchange.requestMethod == "POST") {
                lastRequestBody.set(exchange.requestBody.bufferedReader(StandardCharsets.UTF_8).readText())
                val json = """
                    {"id":99,"tag_name":"v2.0.0","name":"v2.0.0","body":"Notes","draft":false,"prerelease":true,"author":{"login":"octocat"},"html_url":"https://github.com/acme/demo/releases/tag/v2.0.0","published_at":"2026-01-02T00:00:00Z","created_at":"2026-01-02T00:00:00Z","assets":[]}
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(201, json.size.toLong())
                exchange.responseBody.use { it.write(json) }
            } else {
                val json = """
                    [{"id":99,"tag_name":"v2.0.0","name":"v2.0.0","body":"Notes","draft":false,"prerelease":false,"author":{"login":"octocat"},"html_url":"https://github.com/acme/demo/releases/tag/v2.0.0","published_at":"2026-01-02T00:00:00Z","created_at":"2026-01-02T00:00:00Z","assets":[{"id":5,"name":"app.apk","size":1024,"download_count":10,"browser_download_url":"https://github.com/acme/demo/releases/download/v2.0.0/app.apk"}]}]
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, json.size.toLong())
                exchange.responseBody.use { it.write(json) }
            }
        }
        apiServer.createContext("/gists/g1") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            if (exchange.requestMethod == "DELETE") {
                exchange.sendResponseHeaders(204, -1)
                exchange.close()
            } else {
                val json = """
                    {"id":"g1","description":"Demo snippet","public":false,"html_url":"https://gist.github.com/g1","owner":{"login":"octocat"},"updated_at":"2026-01-03T00:00:00Z","files":{"hello.kt":{"filename":"hello.kt","language":"Kotlin","size":18,"raw_url":"https://gist.githubusercontent.com/raw/hello.kt","content":"fun main() = Unit\n"}}}
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, json.size.toLong())
                exchange.responseBody.use { it.write(json) }
            }
        }
        apiServer.createContext("/gists") { exchange ->
            lastRequestMethod.set(exchange.requestMethod)
            if (exchange.requestMethod == "POST") {
                lastRequestBody.set(exchange.requestBody.bufferedReader(StandardCharsets.UTF_8).readText())
                val json = """
                    {"id":"g1","description":"Demo snippet","public":false,"html_url":"https://gist.github.com/g1","owner":{"login":"octocat"},"updated_at":"2026-01-03T00:00:00Z","files":{"hello.kt":{"filename":"hello.kt","language":"Kotlin","size":18,"raw_url":"https://gist.githubusercontent.com/raw/hello.kt","content":"fun main() = Unit\n"}}}
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(201, json.size.toLong())
                exchange.responseBody.use { it.write(json) }
            } else {
                val json = """
                    [{"id":"g1","description":"Demo snippet","public":false,"html_url":"https://gist.github.com/g1","owner":{"login":"octocat"},"updated_at":"2026-01-03T00:00:00Z","files":{"hello.kt":{"filename":"hello.kt","language":"Kotlin","size":18,"raw_url":"https://gist.githubusercontent.com/raw/hello.kt"}}}]
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                exchange.sendResponseHeaders(200, json.size.toLong())
                exchange.responseBody.use { it.write(json) }
            }
        }
        apiServer.start()

        httpClient = GitHubHttpClient(baseUrl = "http://127.0.0.1:${apiServer.address.port}")
        actionsService = GitHubActionsService(httpClient)
        releaseService = GitHubReleaseService(httpClient)
        gistService = GitHubGistService(httpClient)
    }

    @After
    fun tearDown() {
        apiServer.stop(0)
        logStorageServer.stop(0)
    }

    @Test
    fun listWorkflowsRunsAndJobs() {
        val workflows = actionsService.listWorkflows("ghp_secret", "acme", "demo")
        assertEquals(1, workflows.size)
        assertEquals("CI Build", workflows[0].name)

        val runs = actionsService.listWorkflowRuns("ghp_secret", "acme", "demo")
        assertEquals(1, runs.items.size)
        assertEquals(12, runs.items[0].runNumber)
        assertEquals("success", runs.items[0].conclusion)

        val jobs = actionsService.listRunJobs("ghp_secret", "acme", "demo", 42L)
        assertEquals(1, jobs.size)
        assertEquals("build", jobs[0].name)
        assertEquals(1, jobs[0].steps.size)
        assertEquals("Checkout", jobs[0].steps[0].name)
    }

    @Test
    fun fetchJobLogStripsAuthOnRedirectAndStripsAnsi() {
        val log = actionsService.fetchJobLog("ghp_secret", "acme", "demo", 101L)
        assertNull("Redirected log request must not forward Authorization header", storageAuthHeader.get())
        assertFalse(log.truncated)
        assertEquals("PASS step output\n", log.text)
    }

    @Test
    fun fetchJobLogTruncatesAt512Kb() {
        val log = actionsService.fetchJobLog("ghp_secret", "acme", "demo", 202L)
        assertNull(storageAuthHeader.get())
        assertTrue(log.truncated)
        assertEquals(GitHubActionsService.MAX_JOB_LOG_BYTES, log.text.length)
    }

    @Test
    fun rerunCancelAndDispatchWorkflowActions() {
        actionsService.rerunWorkflow("ghp_secret", "acme", "demo", 42L)
        assertEquals("POST", lastRequestMethod.get())
        assertEquals("/repos/acme/demo/actions/runs/42/rerun", lastRequestPath.get())

        actionsService.rerunFailedJobs("ghp_secret", "acme", "demo", 42L)
        assertEquals("/repos/acme/demo/actions/runs/42/rerun-failed-jobs", lastRequestPath.get())

        actionsService.cancelWorkflowRun("ghp_secret", "acme", "demo", 42L)
        assertEquals("/repos/acme/demo/actions/runs/42/cancel", lastRequestPath.get())

        actionsService.dispatchWorkflow("ghp_secret", "acme", "demo", 7L, "main")
        assertEquals("/repos/acme/demo/actions/workflows/7/dispatches", lastRequestPath.get())
        assertTrue(lastRequestBody.get().contains("\"ref\":\"main\""))
    }

    @Test
    fun releasesCrudAndGistsWithPathTraversalProtection() {
        val releases = releaseService.listReleases("ghp_secret", "acme", "demo")
        assertEquals(1, releases.items.size)
        assertEquals("v2.0.0", releases.items[0].tagName)
        assertEquals(1, releases.items[0].assets.size)

        val created = releaseService.createRelease(
            token = "ghp_secret",
            owner = "acme",
            repo = "demo",
            tagName = "v2.0.0",
            targetCommitish = "main",
            name = "v2.0.0",
            body = "Notes",
            draft = false,
            prerelease = true,
            generateReleaseNotes = true
        )
        assertEquals(99L, created.id)
        assertTrue(lastRequestBody.get().contains("\"generate_release_notes\":true"))

        releaseService.deleteRelease("ghp_secret", "acme", "demo", 99L)
        assertEquals("DELETE", lastRequestMethod.get())

        val gists = gistService.listGists("ghp_secret")
        assertEquals(1, gists.items.size)

        val fullGist = gistService.getGist("ghp_secret", "g1")
        assertEquals("fun main() = Unit\n", fullGist.files[0].content)

        val projectDir = tempFolder.newFolder("project")
        val written = GitHubGistService.importGistFilesToDirectory(projectDir, fullGist.files)
        assertEquals(1, written.size)
        assertTrue(File(projectDir, "hello.kt").exists())

        val createdGist = gistService.createGist("ghp_secret", "Demo snippet", mapOf("hello.kt" to "fun main() = Unit"), false)
        assertEquals("g1", createdGist.id)
        gistService.deleteGist("ghp_secret", "g1")
        assertEquals("DELETE", lastRequestMethod.get())

        assertNull(GitHubGistService.sanitizeGistImportFilename("../evil.sh"))
        assertNull(GitHubGistService.sanitizeGistImportFilename("dir/evil.sh"))
        assertNull(GitHubGistService.sanitizeGistImportFilename("..\\evil.sh"))
        assertNull(GitHubGistService.sanitizeGistImportFilename(".."))
        try {
            GitHubGistService.importGistFilesToDirectory(
                projectDir,
                listOf(GitHubGistFileItem("../escape.txt", "", 4, "", "oops"))
            )
            fail("Expected SecurityException for path traversal filename")
        } catch (expected: SecurityException) {
            assertTrue(expected.message.orEmpty().contains("Unsafe"))
        }
    }
}
