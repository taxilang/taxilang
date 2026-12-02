package org.taxilang.packagemanager.repository.taxihub

import com.fasterxml.jackson.module.kotlin.readValue
import com.orbitalhq.taxihub.contract.HubAuth
import lang.taxi.utils.log
import org.http4k.core.HttpHandler
import org.http4k.core.Method
import org.http4k.core.Request
import java.net.URLEncoder

/**
 * The environment variables `taxi publish` reads: a token, and in a CI job, the job's tag and identity.
 */
internal object CiEnvironment {
   const val TOKEN = "TAXIHUB_TOKEN"

   /** GitLab CI: the variable a pipeline declares under `id_tokens` */
   const val GITLAB_ID_TOKEN = "TAXIHUB_ID_TOKEN"

   /** GitHub Actions: set when a job may request identity tokens (it has `id-token: write`) */
   private const val GITHUB_REQUEST_URL = "ACTIONS_ID_TOKEN_REQUEST_URL"
   private const val GITHUB_REQUEST_TOKEN = "ACTIONS_ID_TOKEN_REQUEST_TOKEN"

   /** The audience to request a GitHub Actions token for, when the hub doesn't expect [HubAuth.DEFAULT_EXCHANGE_AUDIENCE] */
   const val AUDIENCE = "TAXIHUB_AUDIENCE"

   /** The value of `TAXIHUB_TOKEN`. Null when it isn't set */
   fun token(environment: Map<String, String>): String? = environment.nonBlank(TOKEN)

   /**
    * The tag a CI job was started for: GitLab's `CI_COMMIT_TAG`, or GitHub's `GITHUB_REF_NAME` when
    * `GITHUB_REF_TYPE` is `tag`. Null outside a job for a tag.
    */
   fun tag(environment: Map<String, String>): String? {
      environment.nonBlank("CI_COMMIT_TAG")?.let { return it }
      return if (environment.nonBlank("GITHUB_REF_TYPE") == "tag") environment.nonBlank("GITHUB_REF_NAME") else null
   }

   /** The identity of the CI job taxi is running in. Null when it isn't in a job that has one */
   fun identity(environment: Map<String, String>): CiIdentity? {
      environment.nonBlank(GITLAB_ID_TOKEN)?.let { return CiIdentity.GitLab(it) }
      val requestUrl = environment.nonBlank(GITHUB_REQUEST_URL) ?: return null
      val requestToken = environment.nonBlank(GITHUB_REQUEST_TOKEN) ?: return null
      val audience = environment.nonBlank(AUDIENCE) ?: HubAuth.DEFAULT_EXCHANGE_AUDIENCE
      return CiIdentity.GitHubActions(requestUrl, requestToken, audience)
   }

   private fun Map<String, String>.nonBlank(name: String): String? = this[name]?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * The identity of a CI job, which taxihub exchanges for a short-lived token that publishes one package,
 * when the package has a trusted publisher that matches the job. Holds secrets, so [toString] leaves them out.
 */
internal sealed class CiIdentity(val name: String) {
   /** The identity token to send to the hub */
   abstract fun token(httpClient: HttpHandler): String

   override fun toString(): String = "CiIdentity($name)"

   class GitLab(private val idToken: String) : CiIdentity("GitLab CI") {
      override fun token(httpClient: HttpHandler): String = idToken
   }

   /** Asks GitHub for an identity token for [audience], which must be the one the hub expects */
   class GitHubActions(private val requestUrl: String, private val requestToken: String, val audience: String) :
      CiIdentity("GitHub Actions") {
      override fun token(httpClient: HttpHandler): String {
         val separator = if (requestUrl.contains('?')) "&" else "?"
         val url = "$requestUrl${separator}audience=${URLEncoder.encode(audience, Charsets.UTF_8)}"
         log().debug("Requesting an identity token from GitHub Actions, for the audience '$audience'")
         val response = send(httpClient, Request(Method.GET, url).header("Authorization", "Bearer $requestToken"), name)
         return hubJson.readValue<Map<String, Any?>>(response.bodyString())["value"]?.toString()
            ?: throw PublishException("GitHub Actions answered without an identity token.", "Run the job again.")
      }
   }
}
