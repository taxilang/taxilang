package lang.taxilang.maven

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.logging.Log
import org.apache.maven.plugin.logging.SystemStreamLog
import java.net.URI

/**
 * Loads taxi schema sources from a running Orbital server.
 *
 * Fetches GET {baseUrl}/api/schemas and deserializes the response into a list
 * of [VersionedSource] objects ready for compilation.
 *
 */
class OrbitalSchemaLoader(
   private val log: Log = SystemStreamLog(),
   private val httpClient: HttpClient = HttpClient(CIO) {
      install(ContentEncoding) { gzip() }
   }
) {

   private val objectMapper = jacksonObjectMapper()

   fun load(
      baseUrl: URI,
      authHeaderName: String? = null,
      authHeaderValue: String? = null,
   ): List<VersionedSource> {
      val url = baseUrl.resolve("/api/schemas").toString()
      log.info("Loading schema from $url")

      val body = httpClient.use { client ->
         runBlocking {
            val response = client.get(url) {
               accept(ContentType.Application.Json)
               if (authHeaderName != null && authHeaderValue != null) {
                  header(authHeaderName, authHeaderValue)
               }
            }

            if (!response.status.isSuccess()) {
               throw MojoExecutionException(
                  "Failed to load schema from $url — " +
                     "server responded with HTTP ${response.status.value} ${response.status.description}"
               )
            }

            response.body<String>()
         }
      }

      val sources = try {
         objectMapper.readValue<List<VersionedSource>>(body)
      } catch (e: Exception) {
         throw MojoExecutionException(
            "Failed to parse schema response from $url: ${e.message}", e
         )
      }

      log.info("Loaded ${sources.size} versioned source(s) from $url")
      return sources
   }
}

// ── Response model ────────────────────────────────────────────────────────────
//
// These classes mirror a subset of Orbital's API response.  They are duplicated
// here deliberately — importing Orbital libraries directly would create a tight
// runtime dependency on Orbital internals, which would bloat the plugin and make
// version alignment fragile.  @JsonIgnoreProperties(ignoreUnknown = true) ensures
// forward-compatibility as Orbital adds fields over time.

@JsonIgnoreProperties(ignoreUnknown = true)
data class PackageIdentifier(
   val organisation: String,
   val name: String,
   /** Semver or git-like SHA, as a raw string. */
   val version: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class VersionedSource(
   val name: String,
   val content: String,
   val packageIdentifier: PackageIdentifier?,
   /** Language tag — "taxi" in normal usage. */
   val language: String = "taxi",
   val packageQualifiedName: String,
)
