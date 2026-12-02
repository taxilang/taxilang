package org.taxilang.packagemanager.repository.taxihub

import com.orbitalhq.taxihub.contract.HubPaths
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import lang.taxi.utils.log
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.artifact.Artifact
import org.eclipse.aether.metadata.Metadata
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.spi.connector.checksum.ChecksumAlgorithmFactory
import org.eclipse.aether.spi.connector.layout.RepositoryLayout
import org.eclipse.aether.spi.connector.layout.RepositoryLayoutFactory
import org.eclipse.aether.spi.connector.transport.AbstractTransporter
import org.eclipse.aether.spi.connector.transport.GetTask
import org.eclipse.aether.spi.connector.transport.PeekTask
import org.eclipse.aether.spi.connector.transport.PutTask
import org.eclipse.aether.spi.connector.transport.Transporter
import org.eclipse.aether.spi.connector.transport.TransporterFactory
import org.eclipse.aether.transfer.NoRepositoryLayoutException
import org.eclipse.aether.transfer.NoTransporterException
import org.http4k.client.ApacheClient
import org.http4k.core.Method
import org.http4k.core.Request
import org.taxilang.packagemanager.layout.TaxiArtifactType
import org.taxilang.packagemanager.utils.HttpRequestFailedException
import java.net.URI
import java.net.URLEncoder

/**
 * A taxihub as a repository of packages: the `type` of its taxi.conf entries, and the URLs of its
 * endpoints and pages.
 */
object TaxihubRepository {
   const val TYPE = "taxihub"

   /** The web page of a package. The hub's API jar doesn't have the paths of the hub's web pages */
   const val PACKAGE_PAGE = "/p/{org}/{name}"
   const val VERSION_PAGE = "/p/{org}/{name}/{version}"
   const val ACCOUNT_PAGE = "/account"

   /**
    * The URL of [path] on the hub at [hubUrl]. The hub can be under a path, eg: `https://example.com/hub`.
    * [path] starts with a `/`, as the paths in [HubPaths] do.
    */
   fun url(hubUrl: String, path: String): String = hubUrl.trimEnd('/') + path

   /**
    * [template] (eg: [HubPaths.PUBLISH]) with each `{name}` replaced by its value in [values], URL-encoded.
    */
   fun path(template: String, vararg values: Pair<String, String>): String {
      return values.fold(template) { path, (name, value) ->
         path.replace("{$name}", URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20"))
      }
   }

   fun packageValues(name: ProjectName) = arrayOf("org" to name.organisation, "name" to name.name)
}

class TaxihubLayoutFactory : RepositoryLayoutFactory {
   override fun newInstance(session: RepositorySystemSession, repository: RemoteRepository): RepositoryLayout {
      if (repository.contentType == TaxihubRepository.TYPE) {
         return TaxihubLayout(repository)
      } else {
         throw NoRepositoryLayoutException(repository)
      }
   }

   override fun getPriority(): Float = 0F
}

/**
 * Gives Aether the URLs of a package's taxi.conf and zip on a taxihub. Taxihub doesn't serve checksums.
 */
class TaxihubLayout(private val repository: RemoteRepository) : RepositoryLayout {
   override fun getChecksumAlgorithmFactories(): MutableList<ChecksumAlgorithmFactory> = mutableListOf()

   override fun hasChecksums(artifact: Artifact): Boolean = false

   override fun getLocation(artifact: Artifact, upload: Boolean): URI {
      val identifier = PackageIdentifier(ProjectName(artifact.groupId, artifact.artifactId), artifact.version)
      val values = TaxihubRepository.packageValues(identifier.name) + ("version" to identifier.version)
      val path = when (TaxiArtifactType.fromExtension(artifact.extension)) {
         TaxiArtifactType.TAXI_CONF_FILE -> TaxihubRepository.path(HubPaths.REPOSITORY_TAXI_CONF, *values)
         TaxiArtifactType.TAXI_PROJECT_BUNDLE -> TaxihubRepository.path(
            HubPaths.REPOSITORY_BUNDLE, *values, "filename" to "${identifier.fileSafeIdentifier}.zip"
         )
      }
      return URI.create(TaxihubRepository.url(repository.url, path))
   }

   override fun getLocation(metadata: Metadata, upload: Boolean): URI {
      // Taxi packages don't use Maven metadata, so this is a path the hub won't serve
      return URI.create(TaxihubRepository.url(repository.url, "/unsupported-metadata"))
   }

   override fun getChecksumLocations(
      artifact: Artifact?,
      upload: Boolean,
      location: URI?
   ): MutableList<RepositoryLayout.ChecksumLocation> = mutableListOf()

   override fun getChecksumLocations(
      metadata: Metadata?,
      upload: Boolean,
      location: URI?
   ): MutableList<RepositoryLayout.ChecksumLocation> = mutableListOf()
}

class TaxihubTransportFactory : TransporterFactory {
   override fun newInstance(session: RepositorySystemSession, repository: RemoteRepository): Transporter {
      return if (repository.contentType == TaxihubRepository.TYPE) {
         TaxihubTransport()
      } else {
         throw NoTransporterException(repository)
      }
   }

   override fun getPriority(): Float = 0F
}

/**
 * Downloads packages from a taxihub, from the URLs [TaxihubLayout] gives. It only reads: publishing to a
 * taxihub doesn't upload files.
 */
class TaxihubTransport : AbstractTransporter() {
   private val httpClient = ApacheClient()

   override fun classify(error: Throwable): Int {
      return if (error is HttpRequestFailedException && error.response.status.code == 404) {
         Transporter.ERROR_NOT_FOUND
      } else {
         Transporter.ERROR_OTHER
      }
   }

   override fun implPeek(task: PeekTask) {
      throw UnsupportedOperationException("Checking for a file on a taxihub without downloading it isn't supported")
   }

   override fun implGet(task: GetTask) {
      val uri = task.location.toASCIIString()
      log().info("Downloading $uri")
      val response = httpClient(Request(Method.GET, uri))
      log().debug("Download from $uri returned ${response.status}")
      if (!response.status.successful) {
         throw HttpRequestFailedException(response)
      }
      utilGet(task, response.body.stream, true, response.body.length ?: -1L, false)
   }

   override fun implPut(task: PutTask) {
      throw UnsupportedOperationException("Files can't be uploaded to a taxihub")
   }

   override fun implClose() {
   }
}
