package lang.taxi.codegen

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CodePointCharStream
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Reads the Taxi sources of an Orbital workspace's schema, from GET /api/{orgId}/{workspaceId}/schemas.
 *
 * The taxiql-maven-plugin has a loader for the same endpoint (OrbitalSchemaLoader), built on Ktor and
 * Maven's APIs. This one uses the JDK's HTTP client and Jackson's tree model, so the codegen's native
 * binary needs no extra configuration for it.
 */
object OrbitalSchemaSource {
   private val objectMapper = ObjectMapper()
   private val httpClient: HttpClient = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10))
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build()

   fun fetch(schemaUrl: URI): List<CodePointCharStream> {
      val request = HttpRequest.newBuilder(schemaUrl)
         .timeout(Duration.ofSeconds(60))
         .header("Accept", "application/json")
         .GET()
         .build()
      val response = try {
         httpClient.send(request, HttpResponse.BodyHandlers.ofString())
      } catch (e: IOException) {
         // A refused connection has no message
         val reason = e.message ?: if (e is ConnectException) "connection refused" else e::class.simpleName
         throw RemoteSchemaException("Could not reach Orbital at $schemaUrl: $reason", e)
      }
      if (response.statusCode() != 200) {
         val hint = if (response.statusCode() in listOf(401, 403)) {
            ". The codegen reads the schema without credentials, so the workspace must allow that"
         } else ""
         throw RemoteSchemaException("Orbital returned HTTP ${response.statusCode()} for $schemaUrl$hint")
      }

      val sources = try {
         objectMapper.readTree(response.body())
      } catch (e: JsonProcessingException) {
         throw RemoteSchemaException("The response from $schemaUrl isn't JSON. Is it an Orbital workspace's schemas URL?", e)
      }
      if (!sources.isArray) {
         throw RemoteSchemaException("Expected a list of schema sources from $schemaUrl")
      }
      return sources
         // Orbital serves the Taxi its schema is compiled from. Anything else can't be compiled here.
         .filter { source -> source.path("language").asText("taxi").equals("taxi", ignoreCase = true) }
         .map { source ->
            val name = source.path("packageQualifiedName").asText(null)
               ?: source.path("name").asText("Orbital schema source")
            CharStreams.fromString(source.path("content").asText(""), name)
         }
   }
}

class RemoteSchemaException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
