package org.taxilang.packagemanager.repository.taxihub

import com.fasterxml.jackson.module.kotlin.readValue
import com.orbitalhq.taxihub.contract.ExchangeRequest
import com.orbitalhq.taxihub.contract.ExchangeResponse
import com.orbitalhq.taxihub.contract.JobError
import com.orbitalhq.taxihub.contract.JobStatusResponse
import com.orbitalhq.taxihub.contract.JobStep
import com.orbitalhq.taxihub.contract.PublishAccepted
import com.orbitalhq.taxihub.contract.PublishRequest
import com.orbitalhq.taxihub.contract.TrustedPublisherResponse
import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import lang.taxi.packages.Credentials
import lang.taxi.packages.Repository
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import org.eclipse.jgit.revwalk.RevCommit
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.repository.git.GitFixture
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

class TaxihubPublisherTest {
   @field:TempDir
   lateinit var folder: Path

   private lateinit var repo: GitFixture
   private lateinit var commit: RevCommit
   private val hub = StubHub()
   private var environment = mapOf("TAXIHUB_TOKEN" to "thp_secret")
   private val steps = mutableListOf<String>()

   @BeforeEach
   fun createRepository() {
      repo = GitFixture(folder.resolve("orders"))
      // The hub is under a path, as it can be behind a proxy
      repo.taxiProject(more = """publishToRepository: { name: taxihub, url: "${hub.url}/" }""")
      commit = repo.commitAll()
      repo.tag("v1.2.0", annotated = true)
      repo.origin("git@github.com:acme/orders.git")
   }

   @AfterEach
   fun close() {
      repo.close()
      hub.close()
   }

   private fun project(): TaxiPackageProject = TaxiProjectLoader(repo.root.resolve("taxi.conf"), searchPaths = emptyList()).load()

   private fun publish(
      options: PublishOptions = PublishOptions(timeout = Duration.ofSeconds(10)),
      project: TaxiPackageProject = project()
   ): PublishOutcome {
      return TaxihubPublisher(environment).publish(project, repo.root, options) { progress ->
         when (progress) {
            is PublishProgress.Step -> steps.add("${progress.step.name} ${progress.step.state}")
            is PublishProgress.Retrying -> steps.add("retrying after attempt ${progress.attempt} of ${progress.maxAttempts}: ${progress.error.code}")
         }
      }
   }

   @Test
   fun `publishes, sending the facts read from git, and waits for the job`() {
      hub.publish = Answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
      hub.jobs += Answer(200, job("running", "clone" to "succeeded", "compile" to "running"))
      hub.jobs += Answer(200, job("succeeded", "clone" to "succeeded", "compile" to "succeeded"))

      publish().shouldBe(PublishOutcome.Published("${hub.url}/p/acme/orders/1.2.0"))

      hub.requests.map { "${it.method} ${it.path}" }.shouldContainExactly(
         "POST /hub/v1/packages/acme/orders/versions", "GET /hub/v1/jobs/job-1", "GET /hub/v1/jobs/job-1"
      )
      hub.requests.forEach { it.authorization.shouldBe("Bearer thp_secret") }
      hubJson.readValue<PublishRequest>(hub.requests.first().body).shouldBe(
         PublishRequest("1.2.0", "https://github.com/acme/orders", ".", "v1.2.0", commit.name, commit.tree.name)
      )
      steps.shouldContainExactly("clone succeeded", "compile running", "compile succeeded")
   }

   @Test
   fun `a dry run asks the hub to validate`() {
      hub.publish = Answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
      hub.jobs += Answer(200, job("succeeded", dryRun = true))
      publish(PublishOptions(Duration.ofSeconds(10), dryRun = true)).shouldBe(PublishOutcome.DryRunPassed)
      hub.requests.first().path.shouldBe("/hub/v1/packages/acme/orders/versions:validate")
   }

   @Test
   fun `a version already published from this commit succeeds`() {
      hub.publish = Answer(200, mapOf("idempotent" to true))
      publish().shouldBe(PublishOutcome.AlreadyPublished("${hub.url}/p/acme/orders/1.2.0"))
   }

   @Test
   fun `without waiting, returns the job and the package's page once the hub has accepted the request`() {
      hub.publish = Answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
      publish(PublishOptions(Duration.ofSeconds(10), wait = false))
         .shouldBe(PublishOutcome.Accepted("job-1", "${hub.url}/p/acme/orders"))
      hub.requests.size.shouldBe(1)
   }

   @Test
   fun `when a publish of the version is running, waits for it, unless it's a dry run and this isn't`() {
      hub.publish = Answer(409, mapOf("code" to "JOB_IN_PROGRESS", "detail" to "A job is in progress", "jobId" to "job-7"))
      hub.jobs += Answer(200, job("succeeded", id = "job-7"))
      publish().shouldBeInstanceOf<PublishOutcome.Published>()
      hub.requests.last().path.shouldBe("/hub/v1/jobs/job-7")

      hub.jobs[0] = Answer(200, job("running", id = "job-7", dryRun = true))
      shouldThrow<PublishException> { publish() }.message.shouldContain("A dry run of acme/orders 1.2.0 is already running")
   }

   @Test
   fun `leaves it to the hub to accept a file, http or private repository`() {
      hub.publish = Answer(200, mapOf("idempotent" to true))
      listOf("file:///srv/git/orders.git", "http://localhost:8300/orders", "https://169.254.169.254/orders").forEach { url ->
         publish(PublishOptions(Duration.ofSeconds(10), repository = url)).shouldBeInstanceOf<PublishOutcome.AlreadyPublished>()
      }
      hub.requests.map { hubJson.readValue<PublishRequest>(it.body).repository }
         .shouldContainExactly("file:///srv/git/orders.git", "http://localhost:8300/orders", "https://169.254.169.254/orders")
   }

   @Test
   fun `refuses a repository URL no hub accepts, before sending anything`() {
      shouldThrow<PublishException> { publish(PublishOptions(Duration.ofSeconds(10), repository = "https://github.com/")) }
         .message.shouldContain("does not name a repository")
      shouldThrow<PublishException> { publish(PublishOptions(Duration.ofSeconds(10), repository = "ftp://example.com/orders")) }
         .message.shouldContain("Unsupported repository URL scheme 'ftp'")
      hub.requests.size.shouldBe(0)
   }

   @Test
   fun `a refusal is reported with the hub's detail`() {
      hub.publish = Answer(409, mapOf("code" to "VERSION_EXISTS", "detail" to "acme/orders@1.2.0 already exists at commit abc"))
      val failure = shouldThrow<PublishException> { publish() }
      failure.message.shouldBe("taxihub refused the request (HTTP 409): acme/orders@1.2.0 already exists at commit abc")
      failure.hint.shouldContain("Publish a new version")
   }

   @Test
   fun `a hub that can't be reached fails`() {
      val nowhere = Repository(url = "http://127.0.0.1:1", name = "taxihub")
      shouldThrow<ServerUnreachableException> { publish(project = project().copy(publishToRepository = nowhere)) }
   }

   @Test
   fun `a failed job carries the hub's error`() {
      val diagnostic = mapOf("severity" to "ERROR", "message" to "Nme is not defined", "sourceName" to "src/orders.taxi", "line" to 3, "char" to 9)
      hub.publish = Answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
      hub.jobs += Answer(
         200, job("failed", "compile" to "failed", error = JobError("COMPILE_FAILED", "Compilation failed", false, mapOf("diagnostics" to listOf(diagnostic))))
      )
      val failure = shouldThrow<PublishJobFailedException> { publish() }
      failure.error!!.detail["diagnostics"].shouldBe(listOf(diagnostic))
      steps.shouldContainExactly("compile failed")
   }

   @Test
   fun `says when the hub will try a failed job again, and shows the steps of the next attempt`() {
      val first = Instant.parse("2026-12-06T10:00:00Z")
      val second = first.plusSeconds(30)
      val cloneFailed = JobError("CLONE_FAILED", "Could not clone", true)
      fun attempt(state: String, attempt: Int, error: JobError?, vararg steps: JobStep) = JobStatusResponse(
         id = "job-1", state = state, attempt = attempt, `package` = "acme/orders", version = "1.2.0",
         createdAt = first, error = error, steps = steps.toList()
      )
      hub.publish = Answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
      hub.jobs += Answer(
         200, attempt(
            "queued", 1, cloneFailed,
            JobStep("claim", "succeeded", first, message = "attempt 1 of 3"), JobStep("clone", "failed", first), JobStep("cleanup", "succeeded", first)
         )
      )
      // The second attempt has claimed the job, but not yet run the other steps again
      hub.jobs += Answer(
         200, attempt(
            "running", 2, null,
            JobStep("claim", "succeeded", second, message = "attempt 2 of 3"), JobStep("clone", "failed", first), JobStep("cleanup", "succeeded", first)
         )
      )
      hub.jobs += Answer(
         200, attempt(
            "succeeded", 2, null,
            JobStep("claim", "succeeded", second, message = "attempt 2 of 3"), JobStep("clone", "succeeded", second), JobStep("cleanup", "succeeded", second)
         )
      )

      publish().shouldBeInstanceOf<PublishOutcome.Published>()
      steps.shouldContainExactly(
         "claim succeeded", "clone failed", "cleanup succeeded",
         "retrying after attempt 1 of 3: CLONE_FAILED",
         "claim succeeded", "clone succeeded", "cleanup succeeded",
      )
   }

   @Test
   fun `a compile failure in a dependency says it's not this project's to fix`() {
      val diagnostic = mapOf("severity" to "ERROR", "message" to "Nme is not defined", "sourceName" to "src/a.taxi", "line" to 1, "char" to 0)
      hub.publish = Answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
      hub.jobs += Answer(
         200, job("failed", error = JobError("COMPILE_FAILED", "Compilation failed", false, mapOf("diagnostics" to listOf(diagnostic + ("package" to "acme/lib@1.0.0")))))
      )
      shouldThrow<PublishJobFailedException> { publish() }.hint.shouldBe(
         "The errors are in the dependency acme/lib@1.0.0, not in this project, so they're for its maintainers to fix. " +
            "Depend on another version, then commit and tag the change before publishing again."
      )

      hub.jobs[0] = Answer(200, job("failed", error = JobError("COMPILE_FAILED", "Compilation failed", false, mapOf("diagnostics" to listOf(diagnostic)))))
      shouldThrow<PublishJobFailedException> { publish() }.hint.shouldBe("Fix the errors, commit, and tag the new commit before publishing again.")
   }

   @Test
   fun `stops waiting after the timeout, and keeps polling through server errors until then`() {
      hub.publish = Answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
      hub.jobs += Answer(503, mapOf("detail" to "Restarting"))
      hub.jobs += Answer(200, job("running"))
      shouldThrow<PublishException> { publish(PublishOptions(Duration.ofSeconds(3))) }
         .message.shouldContain("Stopped waiting for taxihub after 3s. Its job (job-1) carries on")
   }

   @Test
   fun `uses the tag of a CI job`() {
      repo.tag("release-1")
      environment = environment + ("CI_COMMIT_TAG" to "release-1")
      hub.publish = Answer(200, mapOf("idempotent" to true))
      publish()
      hubJson.readValue<PublishRequest>(hub.requests.single().body).tag.shouldBe("release-1")
   }

   @Test
   fun `finds the token in a credentials entry`() {
      environment = emptyMap()
      hub.publish = Answer(200, mapOf("idempotent" to true))
      publish(project = project().copy(credentials = listOf(Credentials("taxihub", "thp_conf"))))
      hub.requests.single().authorization.shouldBe("Bearer thp_conf")
   }

   // ---- publishing from CI as a trusted publisher ----

   private fun exchanged() = Answer(
      200,
      ExchangeResponse("thp_exchanged", Instant.now(), trustedPublisher = TrustedPublisherResponse("tp-1", "https://gitlab.com", createdAt = Instant.now(), `package` = "acme/orders"))
   )

   @Test
   fun `a GitLab CI job's identity token is exchanged, and the hub's token used to publish`() {
      environment = mapOf("TAXIHUB_ID_TOKEN" to "gitlab.id.token")
      hub.exchange = exchanged()
      hub.publish = Answer(200, mapOf("idempotent" to true))
      publish()

      hub.requests.map { it.path }.shouldContainExactly("/hub/v1/auth/exchange", "/hub/v1/packages/acme/orders/versions")
      hub.requests[0].authorization.shouldBe(null)
      hubJson.readValue<ExchangeRequest>(hub.requests[0].body).shouldBe(ExchangeRequest("gitlab.id.token", "acme/orders"))
      hub.requests[1].authorization.shouldBe("Bearer thp_exchanged")
   }

   @Test
   fun `a GitHub Actions job asks GitHub for an identity token for the hub's audience`() {
      environment = mapOf(
         "ACTIONS_ID_TOKEN_REQUEST_URL" to "${hub.url}/github/idtoken?api-version=2.0",
         "ACTIONS_ID_TOKEN_REQUEST_TOKEN" to "github-request-token",
         "TAXIHUB_AUDIENCE" to "hub.acme.com",
      )
      hub.gitHubToken = Answer(200, mapOf("value" to "github.id.token"))
      hub.exchange = exchanged()
      hub.publish = Answer(200, mapOf("idempotent" to true))
      publish()

      val tokenRequest = hub.requests[0]
      "${tokenRequest.path}?${tokenRequest.query}".shouldBe("/hub/github/idtoken?api-version=2.0&audience=hub.acme.com")
      tokenRequest.authorization.shouldBe("Bearer github-request-token")
      hubJson.readValue<ExchangeRequest>(hub.requests[1].body).token.shouldBe("github.id.token")
   }

   @Test
   fun `a refused exchange fails without trying a credentials entry, and says it wasn't used`() {
      environment = mapOf("TAXIHUB_ID_TOKEN" to "gitlab.id.token")
      hub.exchange = Answer(403, mapOf("code" to "FORBIDDEN", "detail" to "No trusted publisher for 'acme/orders' matches this token's claims"))
      val failure = shouldThrow<PublishException> {
         publish(project = project().copy(credentials = listOf(Credentials("taxihub", "thp_conf"))))
      }
      failure.message.shouldContain("No trusted publisher for 'acme/orders' matches this token's claims")
      failure.message.shouldContain("The credentials entry for 'taxihub' wasn't used")
      failure.hint.shouldContain("TAXIHUB_TOKEN")
      hub.requests.map { it.path }.shouldContainExactly("/hub/v1/auth/exchange")
   }

   @Test
   fun `fails before sending anything when the project can't be published`() {
      environment = emptyMap()
      shouldThrow<PublishException> { publish() }.message.shouldContain("No taxihub token was found")
      shouldThrow<PublishException> { publish(project = project().copy(publishToRepository = null)) }
      shouldThrow<PublishException> { publish(project = project().copy(version = "1.2")) }
      hub.requests.size.shouldBe(0)
   }

   private fun job(
      state: String,
      vararg steps: Pair<String, String>,
      id: String = "job-1",
      dryRun: Boolean = false,
      error: JobError? = null
   ) = JobStatusResponse(
      id = id, state = state, attempt = 1, `package` = "acme/orders", version = "1.2.0", dryRun = dryRun,
      createdAt = Instant.now(), error = error, steps = steps.map { (name, stepState) -> JobStep(name, stepState) }
   )
}

/** An answer from [StubHub]: [body] is written as JSON */
class Answer(val status: Int, val body: Any)

/**
 * Stands in for a taxihub at [url], which is under the path `/hub`. Answers an exchange of a CI identity
 * token with [exchange], a publish with [publish], each request for a job with the next of [jobs] (repeating
 * the last), and GitHub's identity token service at `/hub/github/idtoken` with [gitHubToken].
 */
class StubHub : AutoCloseable {
   class Received(val method: String, val path: String, val query: String?, val authorization: String?, val body: String)

   var exchange = Answer(404, mapOf<String, String>())
   var publish = Answer(404, mapOf<String, String>())
   var gitHubToken = Answer(404, mapOf<String, String>())
   val jobs = mutableListOf<Answer>()
   val requests = CopyOnWriteArrayList<Received>()
   private var jobRequests = 0

   private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
   val url: String get() = "http://127.0.0.1:${server.address.port}/hub"

   init {
      server.createContext("/") { exchange ->
         exchange.use {
            val path = exchange.requestURI.path
            val received = Received(
               exchange.requestMethod, path, exchange.requestURI.query,
               exchange.requestHeaders.getFirst("Authorization"), exchange.requestBody.readBytes().decodeToString()
            )
            requests.add(received)
            val answer = when {
               path == "/hub/github/idtoken" -> gitHubToken
               path == "/hub/v1/auth/exchange" -> this.exchange
               received.method == "POST" -> publish
               path.startsWith("/hub/v1/jobs/") -> jobs[minOf(jobRequests++, jobs.lastIndex)]
               else -> Answer(404, mapOf<String, String>())
            }
            val bytes = hubJson.writeValueAsBytes(answer.body)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(answer.status, bytes.size.toLong())
            exchange.responseBody.write(bytes)
         }
      }
      server.start()
   }

   override fun close() = server.stop(0)
}
