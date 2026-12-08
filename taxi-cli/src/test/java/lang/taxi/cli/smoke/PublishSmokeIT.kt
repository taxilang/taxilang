package lang.taxi.cli.smoke

import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.orbitalhq.taxihub.contract.JobError
import com.orbitalhq.taxihub.contract.JobStatusResponse
import com.orbitalhq.taxihub.contract.JobStep
import com.orbitalhq.taxihub.contract.PublishAccepted
import com.orbitalhq.taxihub.contract.PublishRequest
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.cli.smoke.LocalHttpServer.Response
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.revwalk.RevCommit
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * Publishes a project to a server started by the test that stands in for taxihub, from a git repository
 * created in the project's directory. Also publishes a plugin to TaxiHub.
 */
@SmokeTest("publish", "publish-plugin")
class PublishSmokeIT {

   @Test
   fun `publishes a tagged commit to taxihub, and prints each step`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "clone", "compile", "commit"))).use { hub ->
         val (project, commit) = cli.gitProject(hub)
         // --debug, to check the token isn't printed even then
         val result = cli.taxi("publish", "--debug", dir = project, env = token).shouldSucceed()

         result.stdout.shouldContain(
            """
            Publishing demo/pub 0.1.0 to ${hub.url}
              repository  $ORIGIN
              tag         v0.1.0 (commit ${commit.name.take(7)})
              path        .
            """.trimIndent()
         )
         result.stdout.shouldContain("Compilation succeeded")
         result.stdout.shouldContain("✓ clone\n✓ compile\n✓ commit\n")
         result.stdout.shouldContain("Published demo/pub 0.1.0\n  ${hub.url}/p/demo/pub/0.1.0")
         result.output.shouldNotContain("thp_smoke")
         result.output.shouldNotContain("isn't ignored by git")
         project.resolve(".taxi/debug.log").text().shouldNotContain("thp_smoke")

         hub.requests.map { it.toString() }.shouldContainExactly("POST /v1/packages/demo/pub/versions", "GET /v1/jobs/job-1")
         hub.requests.forEach { it.headers["authorization"].shouldBe("Bearer thp_smoke") }
         json.readValue<PublishRequest>(hub.requests.first().body)
            .shouldBe(PublishRequest("0.1.0", ORIGIN, ".", "v0.1.0", commit.name, commit.tree.name))
      }
   }

   @Test
   fun `warns when git doesn't ignore the project's taxi folder`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProject(hub) { file(".gitignore", "") }
         cli.taxi("publish", dir = project, env = token).shouldSucceed()
            .stderr.shouldContain(".taxi/ isn't ignored by git. It's where taxi keeps converted files and its log, which shouldn't be committed. Add .taxi/ to .gitignore.")
      }
   }

   @Test
   fun `warns when git ignores only some of the files in the project's taxi folder`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         // Ignores the log taxi writes to .taxi/debug.log, but not the folder
         val (project, _) = cli.gitProject(hub) { file(".gitignore", "*.log\n") }
         cli.taxi("publish", dir = project, env = token).shouldSucceed()
            .stderr.shouldContain(".taxi/ isn't ignored by git.")
      }
   }

   @Test
   fun `a job that fails to compile shows the compiler's messages`(cli: TaxiCli) {
      val diagnostic = mapOf("severity" to "ERROR", "message" to "Strin is not defined", "sourceName" to "src/a.taxi", "line" to 1, "char" to 18)
      val error = JobError("COMPILE_FAILED", "Compilation failed with 1 error(s)", false, mapOf("diagnostics" to listOf(diagnostic)))
      FakeHub(jobs = listOf(job("failed", "clone", failedStep = "compile", error = error))).use { hub ->
         val (project, _) = cli.gitProject(hub)
         val result = cli.taxi("publish", dir = project, env = token).shouldFail(1)
         result.stdout.shouldContain("✓ clone\n✗ compile\n")
         result.stderr.shouldContain("COMPILE_FAILED: Compilation failed with 1 error(s)\n  src/a.taxi:1:19: error: Strin is not defined")
         result.stderr.shouldContain("Fix the errors, commit, and tag the new commit before publishing again.")
         result.output.shouldNotContain("\tat ")
      }
   }

   @Test
   fun `a job that fails to compile a dependency names it, and doesn't ask for this project to be fixed`(cli: TaxiCli) {
      val diagnostic = mapOf(
         "severity" to "ERROR", "message" to "Strin is not defined", "sourceName" to "src/lib.taxi", "line" to 2, "char" to 0,
         "package" to "acme/lib@1.0.0"
      )
      val error = JobError("COMPILE_FAILED", "Compilation failed with 1 error(s)", false, mapOf("diagnostics" to listOf(diagnostic)))
      FakeHub(jobs = listOf(job("failed", "clone", failedStep = "compile", error = error))).use { hub ->
         val (project, _) = cli.gitProject(hub)
         val result = cli.taxi("publish", dir = project, env = token).shouldFail(1)
         result.stderr.shouldContain("\n  acme/lib@1.0.0: src/lib.taxi:2:1: error: Strin is not defined")
         result.stderr.shouldContain("The errors are in the dependency acme/lib@1.0.0, not in this project")
         result.stderr.shouldNotContain("Fix the errors")
      }
   }

   @Test
   fun `says when taxihub will try a failed job again`(cli: TaxiCli) {
      val first = Instant.parse("2026-12-06T10:00:00Z")
      val second = first.plusSeconds(30)
      fun attempt(state: String, number: Int, error: JobError?, vararg steps: JobStep) = JobStatusResponse(
         id = "job-1", state = state, attempt = number, `package` = "demo/pub", version = "0.1.0",
         createdAt = first, error = error, steps = steps.toList()
      )
      val jobs = listOf(
         attempt(
            "queued", 1, JobError("CLONE_FAILED", "Could not clone", true),
            JobStep("claim", JobStep.SUCCEEDED, first, message = "attempt 1 of 3"),
            JobStep("clone", JobStep.FAILED, first, message = "CLONE_FAILED: Could not clone"),
            JobStep("cleanup", JobStep.SUCCEEDED, first),
         ),
         attempt(
            "succeeded", 2, null,
            JobStep("claim", JobStep.SUCCEEDED, second, message = "attempt 2 of 3"),
            JobStep("clone", JobStep.SUCCEEDED, second),
            JobStep("cleanup", JobStep.SUCCEEDED, second),
         ),
      )
      FakeHub(jobs = jobs).use { hub ->
         val (project, _) = cli.gitProject(hub)
         cli.taxi("publish", dir = project, env = token).shouldSucceed().stdout.shouldContain(
            """
            ✓ claim
            ✗ clone: CLONE_FAILED: Could not clone
            ✓ cleanup
            ↻ attempt 1 of 3 failed (CLONE_FAILED). taxihub will try again after a pause, which can be a few minutes
            ✓ claim
            ✓ clone
            ✓ cleanup
            Published demo/pub 0.1.0
            """.trimIndent()
         )
      }
   }

   @Test
   fun `--dry-run asks taxihub to check the version without recording it`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "compile", dryRun = true))).use { hub ->
         val (project, _) = cli.gitProject(hub)
         val result = cli.taxi("publish", "--dry-run", dir = project, env = token).shouldSucceed()
         result.stdout.shouldContain("Dry run passed: taxihub would publish demo/pub 0.1.0. Nothing was recorded.")
         hub.requests.first().toString().shouldBe("POST /v1/packages/demo/pub/versions:validate")
      }
   }

   @Test
   fun `--dry-run and --no-wait can't be used together`(cli: TaxiCli) {
      FakeHub().use { hub ->
         val (project, _) = cli.gitProject(hub)
         cli.taxi("publish", "--dry-run", "--no-wait", dir = project).shouldFail(2)
            .stderr.shouldContain("--dry-run and --no-wait can't be used together")
      }
   }

   @Test
   fun `--tag publishes a tag with any name`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProject(hub, tag = "release-1")
         cli.taxi("publish", "--tag", "release-1", dir = project, env = token).shouldSucceed()
         json.readValue<PublishRequest>(hub.requests.first().body).tag.shouldBe("release-1")
      }
   }

   @Test
   fun `--repository gives taxihub a different URL to clone`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProject(hub, origin = null)
         cli.taxi("publish", "--repository", "https://git.example.com/demo/other.git", dir = project, env = token).shouldSucceed()
         json.readValue<PublishRequest>(hub.requests.first().body).repository.shouldBe("https://git.example.com/demo/other")
      }
   }

   @Test
   fun `--repository can be a file URL, which the hub decides whether to accept`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProject(hub, origin = null)
         val url = project.toUri().toString().removeSuffix("/")
         cli.taxi("publish", "--repository", url, dir = project, env = token).shouldSucceed()
         json.readValue<PublishRequest>(hub.requests.first().body).repository.shouldBe("file://" + project.toUri().path.removeSuffix("/"))
      }
   }

   @Test
   fun `--no-wait returns once taxihub has accepted the request`(cli: TaxiCli) {
      FakeHub().use { hub ->
         val (project, _) = cli.gitProject(hub)
         cli.taxi("publish", "--no-wait", dir = project, env = token).shouldSucceed()
            .stdout.shouldContain("taxihub accepted demo/pub 0.1.0 (job job-1)\n  ${hub.url}/p/demo/pub")
         hub.requests.map { it.toString() }.shouldContainExactly("POST /v1/packages/demo/pub/versions")
      }
   }

   @Test
   fun `--timeout stops waiting`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("running", "clone", running = "compile"))).use { hub ->
         val (project, _) = cli.gitProject(hub)
         val result = cli.taxi("publish", "--timeout", "1s", dir = project, env = token).shouldFail(1)
         result.stderr.shouldContain("Stopped waiting for taxihub after 1s. Its job (job-1) carries on: see ${hub.url}/p/demo/pub")
         result.stderr.shouldContain("Wait longer with --timeout, eg: --timeout 10m")
      }
   }

   @Test
   fun `compiles locally first, unless --skip-local-build is given`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProject(hub, source = "type Foo inherits Strin")
         val result = cli.taxi("publish", dir = project, env = token).shouldFail(1)
         result.output.shouldContain("src/a.taxi:1:")
         result.stderr.shouldContain("Build failed: 1 error")
         hub.requests.shouldBeEmpty()

         cli.taxi("publish", "--skip-local-build", dir = project, env = token).shouldSucceed()
            .output.shouldNotContain("Compilation")
         hub.requests.first().toString().shouldBe("POST /v1/packages/demo/pub/versions")
      }
   }

   @Test
   fun `checks the RDF files as taxi build does, and publishes when the lock file is up to date`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val project = cli.rdfGitProject(hub, "fi:Bond a owl:Class .")
         val lockBefore = project.resolve("rdf/ontology-import.lock.json").text()
         cli.taxi("publish", "--tag", "v0.1.0-locked", dir = project, env = token).shouldSucceed()
            .stdout.shouldContain("Published demo/pub 0.1.0")
         project.resolve("rdf/ontology-import.lock.json").text().shouldBe(lockBefore)
      }
   }

   @Test
   fun `won't publish RDF files whose lock file is missing or out of date, and doesn't write it`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProjectWithRdf(hub) {
            file("rdf/fi.ttl", RDF_PREFIXES + "fi:Bond a owl:Class .")
         }
         val missing = cli.taxi("publish", dir = project, env = token).shouldFail(1)
         missing.stderr.shouldContain("rdf/ontology-import.lock.json:1:1: error: rdf/ontology-import.lock.json doesn't exist yet.")
         missing.stderr.shouldContain("Run taxi build to write it, then commit it, and tag that commit.")
         project.resolve("rdf/ontology-import.lock.json").shouldNotExist()

         // A term added since the lock file was written
         cli.taxi("build", dir = project).shouldSucceed()
         val lock = project.resolve("rdf/ontology-import.lock.json").text()
         project.resolve("rdf/fi.ttl").writeText(RDF_PREFIXES + "fi:Bond a owl:Class .\nfi:Loan a owl:Class .")
         commitAndTag(project, tag = "v0.1.0-stale")
         cli.taxi("publish", "--tag", "v0.1.0-stale", dir = project, env = token).shouldFail(1)
            .stderr.shouldContain("error: rdf/ontology-import.lock.json doesn't hold what converting the project's files gives now.")
         project.resolve("rdf/ontology-import.lock.json").text().shouldBe(lock)
         hub.requests.shouldBeEmpty()
      }
   }

   @Test
   fun `won't publish when the lock file is up to date but isn't committed`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProjectWithRdf(hub) {
            file("rdf/fi.ttl", RDF_PREFIXES + "fi:Bond a owl:Class .")
         }
         cli.taxi("build", dir = project).shouldSucceed()
         val result = cli.taxi("publish", dir = project, env = token).shouldFail(1)
         result.stderr.shouldContain("rdf/ontology-import.lock.json isn't in the tagged commit (v0.1.0), so taxihub wouldn't get it.")
         hub.requests.shouldBeEmpty()
      }
   }

   @Test
   fun `won't publish RDF files that remove a name the lock file records`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val project = cli.rdfGitProject(hub, "fi:Bond a owl:Class .\nfi:Loan a owl:Class .")
         project.resolve("rdf/fi.ttl").writeText(RDF_PREFIXES + "fi:Bond a owl:Class .")
         commitAndTag(project, tag = "v0.1.0-removed")
         val result = cli.taxi("publish", "--tag", "v0.1.0-removed", dir = project, env = token).shouldFail(1)
         result.stderr.shouldContain("REMOVED https://ontology.acme.example/fi/Loan acme.fi.Loan (no longer emitted)")
         result.stderr.shouldContain("To allow it, set allowBreakingChanges: true in rdf/ontology-import.conf, and run taxi build")
         hub.requests.shouldBeEmpty()
      }
   }

   @Test
   fun `won't publish or build a taxi conf that reads the environment`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProject(hub, moreConf = "output: \${SMOKE_OUTPUT}")
         val env = token + mapOf("SMOKE_OUTPUT" to "s3cr3t-output/")
         listOf("publish", "build").forEach { command ->
            val result = cli.taxi(command, dir = project, env = env).shouldFail(1)
            result.stderr.shouldContain(
               "taxi.conf reads \${SMOKE_OUTPUT}, which isn't a setting in the file. A project's taxi.conf never reads " +
                  "environment variables or system properties."
            )
            result.output.shouldNotContain("s3cr3t-output")
         }
         hub.requests.shouldBeEmpty()
      }
   }

   @Test
   fun `won't publish a taxi conf that includes another file, which taxi build reads`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val (project, _) = cli.gitProject(hub, moreConf = "include \"more.conf\"") {
            file("more.conf", "output: \"dist/\"")
         }
         cli.taxi("publish", dir = project, env = token).shouldFail(1)
            .stderr.shouldContain("taxi.conf:1:1: error: taxi.conf includes \"more.conf\". A published package must be self-contained")
         hub.requests.shouldBeEmpty()

         cli.taxi("build", dir = project).shouldSucceed()
      }
   }

   @Test
   fun `won't publish a file in another format that's a link to one outside the package, which taxi build reads`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val outside = cli.directory.resolve("shared").createDirectories().resolve("fi.ttl")
         outside.writeText(RDF_PREFIXES + "fi:Bond a owl:Class .")
         val (project, _) = cli.gitProjectWithRdf(hub) {
            file("rdf/ontology-import.conf", """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
         }
         Files.createSymbolicLink(project.resolve("rdf/fi.ttl"), outside)
         cli.taxi("build", dir = project).shouldSucceed().stdout.shouldContain("Compilation succeeded")
         commitAndTag(project, tag = "v0.1.0-linked")

         cli.taxi("publish", "--tag", "v0.1.0-linked", dir = project, env = token).shouldFail(1)
            .stderr.shouldContain("rdf/fi.ttl:1:1: error: rdf/fi.ttl is outside the package, through a symbolic link.")
         hub.requests.shouldBeEmpty()
      }
   }

   @Test
   fun `publishes with a token ~ taxi taxi conf reads from the environment`(cli: TaxiCli) {
      FakeHub(jobs = listOf(job("succeeded", "commit"))).use { hub ->
         val userConf = cli.home.resolve(".taxi").createDirectories().resolve("taxi.conf")
         userConf.writeText("credentials: [ { repositoryName: taxihub, token: \${SMOKE_HUB_TOKEN} } ]")
         val (project, _) = cli.gitProject(hub)
         cli.taxi("publish", dir = project, env = mapOf("SMOKE_HUB_TOKEN" to "thp_from_env")).shouldSucceed()
         hub.requests.first().headers["authorization"].shouldBe("Bearer thp_from_env")
      }
   }

   @Test
   fun `publish-plugin uploads the plugin file to TaxiHub`(cli: TaxiCli) {
      val taxiHubResponse = Response(200, """{ "identifier": "acme/thing/1.0.0", "version": "1.0.0" }""", "application/json")
      LocalHttpServer { taxiHubResponse }.use { taxiHub ->
         val project = cli.project {
            taxiConf(
               name = "demo/plugin", more = """
               plugins: {
                  taxi/publish: {
                     taxiHub: "${taxiHub.url}"
                     file: "plugin.jar"
                     id: { group: acme, name: thing }
                     version: "1.0.0"
                  }
               }
            """
            )
            file("plugin.jar", "not really a jar")
         }
         cli.taxi("publish-plugin", dir = project)
            .shouldSucceed()
            .output.shouldContain("Released version 1.0.0 with id of acme/thing/1.0.0")

         val upload = taxiHub.requests.single()
         upload.toString().shouldBe("POST /projects/acme/thing/releases/1.0.0")
         upload.contentType!!.shouldContain("multipart/form-data")
         upload.body.decodeToString().shouldContain("not really a jar")
      }
   }

   private val token = mapOf("TAXIHUB_TOKEN" to "thp_smoke")

   /**
    * A project publishing to [hub], committed to a new git repository in its directory, and tagged with
    * [tag]. [origin] is the repository's origin remote, when not null.
    */
   private fun TaxiCli.gitProject(
      hub: FakeHub,
      tag: String = "v0.1.0",
      origin: String? = ORIGIN,
      source: String = "type Foo inherits String",
      moreConf: String = "",
      files: ProjectFiles.() -> Unit = {},
   ): Pair<Path, RevCommit> {
      val project = project {
         taxiConf(name = "demo/pub", more = """publishToRepository: { name: taxihub, url: "${hub.url}" }""" + "\n" + moreConf)
         file("src/a.taxi", source)
         // taxi writes its debug log there, which would otherwise be an uncommitted change
         file(".gitignore", ".taxi/\n")
         files()
      }
      return project to commitAndTag(project, tag, origin)
   }

   /** Commits everything in [project] (creating the git repository the first time) and tags the commit */
   private fun commitAndTag(project: Path, tag: String = "v0.1.0", origin: String? = ORIGIN): RevCommit {
      val person = PersonIdent("Smoke Test", "smoke@example.com")
      Git.init().setDirectory(project.toFile()).setInitialBranch("main").call().use { git ->
         git.add().addFilepattern(".").call()
         git.add().addFilepattern(".").setUpdate(true).call()
         val commit = git.commit().setMessage("Version $tag").setAuthor(person).setCommitter(person).setSign(false).call()
         git.tag().setName(tag).setAnnotated(false).call()
         origin?.let {
            git.repository.config.setString("remote", "origin", "url", it)
            git.repository.config.save()
         }
         return commit
      }
   }

   /**
    * A project with RDF files, committed, which depends on the package declaring the annotations on the Taxi
    * converted from them. The package is installed.
    */
   private fun TaxiCli.gitProjectWithRdf(hub: FakeHub, files: ProjectFiles.() -> Unit): Pair<Path, RevCommit> {
      RdfAnnotationsPackage.installFor(this)
      return gitProject(hub, moreConf = """additionalSources: { "@taxi/rdf" = "rdf/*.ttl" }""" + "\n" + RdfAnnotationsPackage.DEPENDENCY, files = files)
   }

   /** A project whose RDF files hold [turtle], built once so its lock file is written, and committed */
   private fun TaxiCli.rdfGitProject(hub: FakeHub, turtle: String): Path {
      val (project, _) = gitProjectWithRdf(hub) {
         file("rdf/ontology-import.conf", """namespaces { "https://ontology.acme.example/fi/": "acme.fi" }""")
         file("rdf/fi.ttl", RDF_PREFIXES + turtle)
      }
      taxi("build", dir = project).shouldSucceed()
      commitAndTag(project, tag = "v0.1.0-locked")
      return project
   }

   /** A job in [state], whose [succeeded] steps have finished, followed by a [failedStep] or a [running] one */
   private fun job(
      state: String,
      vararg succeeded: String,
      failedStep: String? = null,
      running: String? = null,
      error: JobError? = null,
      dryRun: Boolean = false,
   ): JobStatusResponse {
      val steps = succeeded.map { JobStep(it, JobStep.SUCCEEDED) } +
         listOfNotNull(failedStep?.let { JobStep(it, JobStep.FAILED) }, running?.let { JobStep(it, JobStep.RUNNING) })
      return JobStatusResponse(
         id = "job-1", state = state, attempt = 1, `package` = "demo/pub", version = "0.1.0", dryRun = dryRun,
         createdAt = Instant.now(), error = error, steps = steps
      )
   }

   companion object {
      const val RDF_PREFIXES = """
         @prefix fi:   <https://ontology.acme.example/fi/> .
         @prefix owl:  <http://www.w3.org/2002/07/owl#> .
      """

      /** Never cloned: taxihub isn't real here */
      const val ORIGIN = "https://git.example.com/demo/pub"

      val json = jacksonObjectMapper().registerModule(JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
   }
}

/**
 * Stands in for taxihub: accepts a publish as job `job-1`, and answers each request for the job with the
 * next of [jobs] (repeating the last).
 */
private class FakeHub(private val jobs: List<JobStatusResponse> = emptyList()) : AutoCloseable {
   private val jobRequests = AtomicInteger()
   private val server = LocalHttpServer { request ->
      when {
         request.method == "POST" -> answer(202, PublishAccepted("job-1", "/v1/jobs/job-1"))
         request.path == "/v1/jobs/job-1" && jobs.isNotEmpty() -> answer(200, jobs[minOf(jobRequests.getAndIncrement(), jobs.lastIndex)])
         else -> Response(404)
      }
   }
   val url: String get() = server.url
   val requests: List<LocalHttpServer.Request> get() = server.requests

   private fun answer(status: Int, body: Any) = Response(status, PublishSmokeIT.json.writeValueAsBytes(body), "application/json")

   override fun close() = server.close()
}
