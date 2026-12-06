package org.taxilang.packagemanager.repository.taxihub

import com.orbitalhq.taxihub.contract.HubAuth
import com.orbitalhq.taxihub.contract.JobError
import com.orbitalhq.taxihub.contract.JobState
import com.orbitalhq.taxihub.contract.JobStatusResponse
import com.orbitalhq.taxihub.contract.JobStep
import com.orbitalhq.taxihub.contract.PublishRequest
import com.orbitalhq.taxihub.contract.error.HubProblem
import com.orbitalhq.taxihub.contract.error.HubProblemException
import com.orbitalhq.taxihub.contract.rules.PublishRequestRules
import com.orbitalhq.taxihub.contract.rules.RepositoryUrlRules
import com.orbitalhq.taxihub.contract.rules.SemVer
import lang.taxi.packages.Credentials
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.utils.log
import org.http4k.client.ApacheClient
import org.taxilang.packagemanager.repository.git.GitCheckout
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.time.toKotlinDuration

/**
 * What to publish, and how. Everything else comes from taxi.conf and the git checkout.
 */
data class PublishOptions(
   /** How long to wait for the hub to finish */
   val timeout: Duration,
   /** The tag to publish. Null to use the CI job's tag, or else the `v<version>` or `<version>` tag on HEAD */
   val tag: String? = null,
   /** The URL the hub clones. Null to use the `origin` remote */
   val repository: String? = null,
   /** Ask the hub to run every check, but record nothing */
   val dryRun: Boolean = false,
   /** Wait for the hub to finish. When false, return once the hub has accepted the request */
   val wait: Boolean = true,
   /** Files the tagged commit must contain, eg: a lock file the local build checked */
   val requiredFiles: List<Path> = emptyList(),
)

/** How a publish ended, when it didn't fail. Each [page] is a page on the hub for people to open */
sealed interface PublishOutcome {
   data class Published(val page: String) : PublishOutcome

   /** This version was already published from this commit, so nothing was done */
   data class AlreadyPublished(val page: String) : PublishOutcome

   /** A dry run passed: the hub would publish this version */
   object DryRunPassed : PublishOutcome

   /** The hub accepted the request, and the caller chose not to wait for it */
   data class Accepted(val jobId: String, val page: String) : PublishOutcome
}

/** What happens on the hub while a publish waits for its job */
sealed interface PublishProgress {
   /** A step of the job started or finished */
   data class Step(val step: JobStep) : PublishProgress

   /**
    * An attempt at the job failed, and the hub will try again after a pause.
    * [attempt] is the attempt that failed, of [maxAttempts] (null when the hub didn't say how many it makes).
    * [error] is why it failed.
    */
   data class Retrying(val attempt: Int, val maxAttempts: Int?, val error: JobError) : PublishProgress
}

/**
 * Why publishing stopped: [message] says what's wrong, and [hint] what to do about it.
 * [hint] is null when there's nothing to suggest.
 */
open class PublishException(message: String, val hint: String? = null) : RuntimeException(message)

/** The hub's job failed. [error] is why, as the hub said; null when it didn't say */
class PublishJobFailedException(val error: JobError?, message: String, hint: String?) : PublishException(message, hint)

/**
 * Publishes a version of a package to a taxihub. Nothing is uploaded: the hub is told "version 1.2.0 of
 * acme/orders is tag v1.2.0 in this git repository", and clones, checks, compiles and records it itself.
 *
 * @param environment where the token, and a CI job's tag and identity, are read from
 */
class TaxihubPublisher(private val environment: Map<String, String> = System.getenv()) {
   private val httpClient = ApacheClient()

   /**
    * Publishes [project], whose taxi.conf is in [projectRoot]. [onProgress] is called each time a step of the
    * hub's job starts or finishes, and when the hub will try the job again.
    *
    * @throws PublishException when the project can't be published, or the hub refuses or fails to publish it
    */
   fun publish(project: TaxiPackageProject, projectRoot: Path, options: PublishOptions, onProgress: (PublishProgress) -> Unit = {}): PublishOutcome {
      val repository = project.publishToRepository ?: throw PublishException(
         "There's nowhere to publish to: taxi.conf has no publishToRepository setting.",
         """Add one, eg: publishToRepository: { name: taxihub, url: "https://hub.example.com" }"""
      )
      val target = Target(project, repository.url)
      SemVer.parseOrNull(project.version) ?: throw PublishException(
         "taxihub won't accept the version '${project.version}': it isn't a semantic version (MAJOR.MINOR.PATCH, eg: 1.2.0).",
         "Change the version in taxi.conf, eg: taxi set-version 1.2.0"
      )
      val checkout = GitCheckout.read(projectRoot, project.version, options.tag ?: CiEnvironment.tag(environment), options.repository, options.requiredFiles)
      val request = validated(
         target, PublishRequest(project.version, checkout.repository, checkout.path, checkout.tag, checkout.commit, checkout.treeHash, options.dryRun)
      )
      log().info("${if (options.dryRun) "Checking (dry run)" else "Publishing"} ${target.id} to ${target.hubUrl}")
      log().info("  repository  ${request.repository}")
      log().info("  tag         ${request.tag} (commit ${request.commit.take(7)})")
      log().info("  path        ${request.path}")

      val client = TaxihubClient(target.hubUrl, httpClient)
      val token = signIn(client, target, repository.name, project.credentials)
      val accepted = try {
         client.publish(token.value, target.name, request) ?: return PublishOutcome.AlreadyPublished(target.versionPage)
      } catch (e: RequestRefusedException) {
         val runningJob = e.jobId
         if (e.code == HubProblem.JOB_IN_PROGRESS && runningJob != null) {
            return join(client, token.value, runningJob, target, options, onProgress)
         }
         throw PublishException(e.message.orEmpty(), publishRefusedHint(e, target, token))
      }
      log().debug("taxihub started job ${accepted.jobId}")
      return if (options.wait) {
         waitFor(client, token.value, accepted.jobId, target, options, onProgress)
      } else {
         PublishOutcome.Accepted(accepted.jobId, target.packagePage)
      }
   }

   /**
    * The request, checked with the hub's own rules, so a request every hub would refuse fails before it's sent.
    * The package name is checked here too.
    *
    * What a hub may clone from is each hub's own setting: whether it accepts http, private hosts and `file://`
    * repositories, and which hosts it refuses. Those are all left for the hub to decide, and it says why when it
    * refuses one.
    */
   private fun validated(target: Target, request: PublishRequest): PublishRequest {
      val urlRules = RepositoryUrlRules(allowPrivateHosts = true, allowFileRepositories = true, deniedHosts = emptyList())
      val validated = try {
         PublishRequestRules.validate(target.name.organisation, target.name.name, request, urlRules)
      } catch (e: HubProblemException) {
         val hint = when (e.problem.properties["field"]) {
            "repository" -> "Give the https URL taxihub should clone with --repository <url>."
            "package", "version" -> "Change it in taxi.conf."
            else -> null
         }
         throw PublishException("taxihub won't accept this package: ${e.problem.message}", hint)
      }
      return request.copy(repository = validated.repository)
   }

   /**
    * The token to publish with. In order: `TAXIHUB_TOKEN`; the CI job's identity, which the hub exchanges
    * for a token; a `credentials` entry for the repository named [repositoryName] (null when it has no name).
    */
   private fun signIn(client: TaxihubClient, target: Target, repositoryName: String?, credentials: List<Credentials>): HubToken {
      CiEnvironment.token(environment)?.let { return HubToken(it, "the ${CiEnvironment.TOKEN} environment variable") }
      val entry = credentials.firstOrNull { repositoryName != null && it.repositoryName == repositoryName }
      val identity = CiEnvironment.identity(environment)
      if (identity == null) {
         entry ?: throw PublishException(
            "No taxihub token was found. Looked in the ${CiEnvironment.TOKEN} environment variable, for a CI job's identity token, " +
               "and for a credentials entry with repositoryName \"$repositoryName\" in taxi.conf or ~/.taxi/taxi.conf.",
            "Create a token at ${target.accountPage}, then set ${CiEnvironment.TOKEN}, or add it to ~/.taxi/taxi.conf: " +
               "credentials: [ { repositoryName: \"${repositoryName ?: "taxihub"}\", token: \"${HubAuth.TOKEN_PREFIX}…\" } ]"
         )
         return HubToken(entry.token, "the credentials entry for '${entry.repositoryName}'")
      }
      val token = try {
         client.exchange(identity.token(httpClient), target.name)
      } catch (e: RequestRefusedException) {
         val hint = when (e.status) {
            401 -> "Check that taxihub accepts identity tokens from ${identity.name}, and that the token is for the audience it expects " +
               "('${HubAuth.DEFAULT_EXCHANGE_AUDIENCE}' unless its operators changed it): the aud of ${CiEnvironment.GITLAB_ID_TOKEN} in GitLab CI, " +
               "or ${CiEnvironment.AUDIENCE} in GitHub Actions."

            403 -> "Add a trusted publisher that matches this job to ${target.id}, on its page: ${target.packagePage}"
            429 -> "Try again later."
            else -> null
         }
         val message = "taxihub wouldn't exchange this ${identity.name} job's identity token for a token to publish ${target.name.id}: ${e.detail}"
         if (entry == null) throw PublishException(message, hint)
         throw PublishException(
            "$message\nThe credentials entry for '${entry.repositoryName}' wasn't used, as a CI job's identity is used first.",
            listOfNotNull(hint, "Or set ${CiEnvironment.TOKEN} to publish with a token: it overrides both.").joinToString(" ")
         )
      }
      log().info("Signed in to ${target.hubUrl} as a trusted publisher (${identity.name})")
      return HubToken(token, "the exchange of this ${identity.name} job's identity token")
   }

   private fun publishRefusedHint(e: RequestRefusedException, target: Target, token: HubToken): String? = when {
      e.code == HubProblem.VERSION_EXISTS -> "Publish a new version: change the version in taxi.conf, then commit and tag it."
      e.status == 401 -> "taxihub didn't accept the token from ${token.source}. Create a new one at ${target.accountPage}"
      e.status == 403 -> "Publishing ${target.id} needs a token scoped to it, from an owner of the namespace " +
         "'${target.name.organisation}'. Create one at ${target.accountPage}"

      e.status == 429 -> "Try again later."
      else -> null
   }

   /** Follows a job of the same version that was already running when this publish was asked for */
   private fun join(
      client: TaxihubClient, token: String, jobId: String, target: Target, options: PublishOptions, onProgress: (PublishProgress) -> Unit
   ): PublishOutcome {
      val job = try {
         client.job(token, jobId)
      } catch (e: RequestRefusedException) {
         // The hub won't show a job to a token that can't read it
         if (e.status != 403) throw e
         throw PublishException(
            "A publish of ${target.id} is already running on taxihub (job $jobId).",
            "Wait for it to finish, then run taxi publish again to see the result."
         )
      }
      if (job.dryRun != options.dryRun) {
         throw PublishException(
            "A ${describe(job.dryRun)} of ${target.id} is already running on taxihub (job $jobId), so this ${describe(options.dryRun)} can't start.",
            "Wait for it to finish, then run taxi publish again."
         )
      }
      log().info("A ${describe(job.dryRun)} of ${target.id} is already running on taxihub (job $jobId). Waiting for it")
      return if (options.wait) waitFor(client, token, jobId, target, options, onProgress) else PublishOutcome.Accepted(jobId, target.packagePage)
   }

   private fun describe(dryRun: Boolean) = if (dryRun) "dry run" else "publish"

   private fun waitFor(
      client: TaxihubClient, token: String, jobId: String, target: Target, options: PublishOptions, onProgress: (PublishProgress) -> Unit
   ): PublishOutcome {
      val deadline = Instant.now().plus(options.timeout)
      // A step keeps its state from the last attempt until the hub runs it again, with a new start time
      val stepStates = mutableMapOf<String, Pair<String, Instant?>>()
      var retryShownFor = 0
      while (true) {
         val job = poll(client, token, jobId)
         job?.steps?.forEach { step ->
            val state = step.state to step.startedAt
            if (step.state != JobStep.PENDING && stepStates.put(step.name, state) != state) onProgress(PublishProgress.Step(step))
         }
         val error = job?.error
         // A job queued with an error failed an attempt, and waits for the next
         if (job?.state == JobState.Queued.wireValue && error != null && job.attempt > retryShownFor) {
            retryShownFor = job.attempt
            onProgress(PublishProgress.Retrying(job.attempt, maxAttempts(job), error))
         }
         when (job?.state) {
            JobState.Succeeded.wireValue -> return if (job.dryRun) PublishOutcome.DryRunPassed else PublishOutcome.Published(target.versionPage)
            JobState.Failed.wireValue -> throw jobFailed(job, target)
         }
         val remaining = Duration.between(Instant.now(), deadline)
         if (remaining <= Duration.ZERO) {
            throw PublishException(
               "Stopped waiting for taxihub after ${options.timeout.toKotlinDuration()}. Its job ($jobId) carries on: see ${target.packagePage}",
               "Wait longer with --timeout, eg: --timeout 10m"
            )
         }
         Thread.sleep(minOf(remaining, POLL_INTERVAL).toMillis())
      }
   }

   /**
    * How many attempts the hub makes at [job]. The job doesn't say, but its claim step's note does: "attempt 1 of 3"
    */
   private fun maxAttempts(job: JobStatusResponse): Int? {
      val note = job.steps.firstOrNull { it.name == "claim" }?.message ?: return null
      return Regex("""attempt \d+ of (\d+)""").find(note)?.groupValues?.get(1)?.toIntOrNull()
   }

   /** The job, or null when the hub couldn't answer this time */
   private fun poll(client: TaxihubClient, token: String, jobId: String): JobStatusResponse? {
      return try {
         client.job(token, jobId)
      } catch (e: ServerUnreachableException) {
         log().debug("${e.message}. Trying again")
         null
      } catch (e: RequestRefusedException) {
         if (e.status < 500) throw e
         log().debug("${e.message}. Trying again")
         null
      }
   }

   private fun jobFailed(job: JobStatusResponse, target: Target): PublishJobFailedException {
      val error = job.error ?: return PublishJobFailedException(
         null, "taxihub failed to publish ${target.id}, without saying why (job ${job.id}).", null
      )
      return PublishJobFailedException(error, "taxihub failed to publish ${target.id}. ${error.code}: ${error.title}", hint(error))
   }

   /** What to do about a failed job: who has to fix it depends on why it failed */
   private fun hint(error: JobError): String? {
      if (error.code != COMPILE_FAILED) return jobErrorHints[error.code]
      // taxihub names the package of a diagnostic about a dependency, as `package` (org/name@version)
      val dependencies = compileDiagnostics(error).mapNotNull { it["package"]?.toString() }.distinct()
      return if (dependencies.isEmpty()) {
         jobErrorHints[COMPILE_FAILED]
      } else {
         "The errors are in ${if (dependencies.size == 1) "the dependency" else "the dependencies"} ${dependencies.joinToString(", ")}, " +
            "not in this project, so they're for its maintainers to fix. Depend on another version, then commit and tag the change before publishing again."
      }
   }

   /** The package being published, and the hub it's published to */
   private class Target(project: TaxiPackageProject, hubUrl: String) {
      val name = project.identifier.name
      val id = "${name.id} ${project.version}"
      val hubUrl = TaxihubRepository.url(hubUrl, "")
      val packagePage = page(TaxihubRepository.PACKAGE_PAGE)
      val versionPage = page(TaxihubRepository.VERSION_PAGE, "version" to project.version)
      val accountPage = page(TaxihubRepository.ACCOUNT_PAGE)

      private fun page(template: String, vararg values: Pair<String, String>) =
         TaxihubRepository.url(hubUrl, TaxihubRepository.path(template, *TaxihubRepository.packageValues(name), *values))
   }

   /** A token, and where it came from (for messages). [toString] leaves the token out */
   private class HubToken(val value: String, val source: String) {
      override fun toString() = "HubToken(from $source)"
   }

   companion object {
      private val POLL_INTERVAL: Duration = Duration.ofSeconds(2)
      private const val COMPILE_FAILED = "COMPILE_FAILED"

      /** The compiler's messages in a COMPILE_FAILED job's error. The hub's API jar has no type for them */
      fun compileDiagnostics(error: JobError): List<Map<*, *>> =
         (error.detail["diagnostics"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()

      /** What to do about a failed job, by its error's code. The hub's API jar has no constants for these codes */
      private val jobErrorHints = mapOf(
         COMPILE_FAILED to "Fix the errors, commit, and tag the new commit before publishing again.",
         "TAG_NOT_FOUND" to "Push the tag to the repository taxihub clones, eg: git push origin <tag>",
         "TAG_SHA_MISMATCH" to "The tag in the repository isn't the one in this checkout. Fetch the tags (git fetch --tags --force), " +
            "and check out the tag that was pushed, or tag a new version.",
      )
   }
}
