package org.taxilang.packagemanager.repository.taxihub

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.orbitalhq.taxihub.contract.ExchangeRequest
import com.orbitalhq.taxihub.contract.ExchangeResponse
import com.orbitalhq.taxihub.contract.HubPaths
import com.orbitalhq.taxihub.contract.JobStatusResponse
import com.orbitalhq.taxihub.contract.PublishAccepted
import com.orbitalhq.taxihub.contract.PublishRequest
import lang.taxi.packages.ProjectName
import org.slf4j.LoggerFactory
import org.http4k.core.HttpHandler
import org.http4k.core.Method
import org.http4k.core.Request
import org.http4k.core.Response
import org.http4k.core.Status

/**
 * Calls a taxihub's publish API, reading its answers into the types of the hub's API jar.
 * Throws [ServerUnreachableException] when the hub doesn't answer, and [RequestRefusedException]
 * when it answers with an error.
 */
internal class TaxihubClient(private val hubUrl: String, private val httpClient: HttpHandler) {

   /** Exchanges a CI job's identity token for a short-lived token that publishes [packageName] */
   fun exchange(identityToken: String, packageName: ProjectName): String {
      // The body isn't logged, as it holds the identity token
      val request = Request(Method.POST, TaxihubRepository.url(hubUrl, HubPaths.AUTH_EXCHANGE))
         .json(ExchangeRequest(token = identityToken, `package` = packageName.id))
      return hubJson.readValue<ExchangeResponse>(send(request).bodyString()).token
   }

   /**
    * Asks the hub to publish (or, for a dry run, to check) a version.
    * Returns the job the hub started, or null when the version is already published from this commit.
    */
   fun publish(token: String, packageName: ProjectName, publishRequest: PublishRequest): PublishAccepted? {
      val template = if (publishRequest.dryRun) HubPaths.VALIDATE else HubPaths.PUBLISH
      val path = TaxihubRepository.path(template, *TaxihubRepository.packageValues(packageName))
      val request = Request(Method.POST, TaxihubRepository.url(hubUrl, path))
         .header("Authorization", "Bearer $token")
         .json(publishRequest)
      val response = send(request)
      // 200 is the hub's answer when the version is already published from this commit
      return if (response.status == Status.OK) null else hubJson.readValue<PublishAccepted>(response.bodyString())
   }

   fun job(token: String, jobId: String): JobStatusResponse {
      val path = TaxihubRepository.path(HubPaths.JOB, "id" to jobId)
      val request = Request(Method.GET, TaxihubRepository.url(hubUrl, path)).header("Authorization", "Bearer $token")
      return hubJson.readValue(send(request).bodyString())
   }

   private fun send(request: Request) = send(httpClient, request, "taxihub")
}

/** Reads and writes the JSON of taxihub's API */
internal val hubJson: ObjectMapper = jacksonObjectMapper()
   .registerModule(JavaTimeModule())
   .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
   .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)

internal fun Request.json(body: Any): Request =
   header("Content-Type", "application/json").header("Accept", "application/json").body(hubJson.writeValueAsString(body))

private val httpLog = LoggerFactory.getLogger(TaxihubClient::class.java)

/**
 * Sends [request] to [server] (named in messages, eg: `taxihub`), and returns its answer when it's a success.
 * Neither the headers nor the body are logged, as they can hold tokens.
 */
internal fun send(httpClient: HttpHandler, request: Request, server: String): Response {
   httpLog.debug("${request.method} ${request.uri}")
   val response = try {
      httpClient(request)
   } catch (e: Exception) {
      throw ServerUnreachableException(server, request, e.message ?: e::class.java.simpleName)
   }
   httpLog.debug("${request.method} ${request.uri} returned ${response.status}")
   return when {
      response.status.successful -> response
      // http4k's clients answer with these when the server didn't
      response.status in setOf(Status.CONNECTION_REFUSED, Status.UNKNOWN_HOST, Status.CLIENT_TIMEOUT) ->
         throw ServerUnreachableException(server, request, response.status.description.lowercase())

      else -> throw refused(server, response)
   }
}

/** A server didn't answer a request */
class ServerUnreachableException(server: String, request: Request, reason: String) :
   PublishException("Couldn't reach $server at ${request.uri.query("")}: $reason")

/**
 * A server answered a request with an error. For taxihub, [code], [detail] and [jobId] are read from its
 * problem document (RFC 9457), as the hub's API jar has no type for it.
 */
class RequestRefusedException(
   server: String,
   val status: Int,
   /** The hub's code for the refusal, eg: `VERSION_EXISTS`. Null when the answer wasn't a problem document */
   val code: String?,
   /** What the server said. Null when it said nothing */
   val detail: String?,
   /** The job a `JOB_IN_PROGRESS` refusal names. Null for other refusals */
   val jobId: String?,
) : PublishException("$server refused the request (HTTP $status)" + (detail?.let { ": $it" } ?: ""))

private fun refused(server: String, response: Response): RequestRefusedException {
   val status = response.status.code
   val text = response.bodyString()
   val problem = try {
      hubJson.readValue<Map<String, Any?>>(text)
   } catch (e: Exception) {
      return RequestRefusedException(server, status, null, text.take(200).takeIf { it.isNotBlank() }, null)
   }
   val detail = (problem["detail"] ?: problem["title"])?.toString()
   return RequestRefusedException(server, status, problem["code"]?.toString(), detail, problem["jobId"]?.toString())
}
