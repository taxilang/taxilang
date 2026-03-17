package org.taxilang.packagemanager

import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import org.apache.maven.model.building.ModelBuilder
import org.apache.maven.repository.internal.ModelCacheFactory
import org.eclipse.aether.DefaultRepositorySystemSession
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.artifact.Artifact
import org.eclipse.aether.impl.ArtifactDescriptorReader
import org.eclipse.aether.impl.ArtifactResolver
import org.eclipse.aether.impl.MetadataResolver
import org.eclipse.aether.impl.RemoteRepositoryManager
import org.eclipse.aether.impl.RepositoryEventDispatcher
import org.eclipse.aether.impl.VersionRangeResolver
import org.eclipse.aether.impl.VersionResolver
import org.eclipse.aether.internal.impl.LocalPathComposer
import org.eclipse.aether.repository.WorkspaceReader
import org.eclipse.aether.repository.WorkspaceRepository
import org.eclipse.aether.resolution.VersionRangeResult
import org.eclipse.aether.spi.connector.checksum.ChecksumAlgorithmFactorySelector
import org.eclipse.aether.spi.connector.layout.RepositoryLayoutFactory
import org.eclipse.aether.spi.connector.transport.TransporterFactory
import org.eclipse.aether.spi.synccontext.SyncContextFactory
import org.eclipse.aether.supplier.RepositorySystemSupplier
import org.eclipse.aether.transport.file.FileTransporterFactory
import org.eclipse.aether.transport.http.ChecksumExtractor
import org.eclipse.aether.util.repository.SimpleArtifactDescriptorPolicy
import org.eclipse.aether.util.version.GenericVersionScheme
import org.taxilang.packagemanager.layout.TaxiDescriptorReader
import org.taxilang.packagemanager.layout.TaxiLocalPathComposer
import org.taxilang.packagemanager.repository.git.GitProjectLayoutFactory
import org.taxilang.packagemanager.repository.git.GitRepoTransportFactory
import org.taxilang.packagemanager.repository.git.GitVersionResolver
import org.taxilang.packagemanager.repository.nexus.NexusLayoutFactory
import org.taxilang.packagemanager.repository.nexus.NexusTransportFactory
import java.io.File

object RepositorySystemProvider {
   fun build(workspaceReader: TaxiWorkspaceReader? = null): Pair<RepositorySystem, RepositorySystemSession> {
      return build(
         mapOf(
            FileTransporterFactory.NAME to FileTransporterFactory(),
            "NexusTransportFactory" to NexusTransportFactory(),
            "GItRepoTransportFactory" to GitRepoTransportFactory(),
         ),
         workspaceReader
      )
   }

   fun build(
      transports: Map<String, TransporterFactory>,
      workspaceReader: TaxiWorkspaceReader? = null
   ): Pair<RepositorySystem, RepositorySystemSession> {
      val aetherWorkspaceReader = workspaceReader?.let { TaxiWorkspaceReaderAdapter(it) }
//      val session = MavenRepositorySystemUtils.newSession().let {
//         if (aetherWorkspaceReader != null) {
//            it.setWorkspaceReader(aetherWorkspaceReader)
//         } else it
//      }
      // Use DefaultRepositorySystemSession directly instead of MavenRepositorySystemUtils.newSession()
      // MavenRepositorySystemUtils is a Maven internal that bridges Maven↔Aether — using it here
      // causes classloader conflicts when running inside a Maven plugin, because Maven's copy of
      // the class returns org.eclipse.aether types while our shaded copy expects org.taxilang.shaded.aether types.
      val session = DefaultRepositorySystemSession().apply {
         if (workspaceReader != null) {
            setWorkspaceReader(aetherWorkspaceReader)
         }
         // Without this, missing artifact descriptors throw rather than being ignored.
         // Taxi packages don't have Maven-style POM descriptors, so we need to allow
         // missing descriptors gracefully.
         artifactDescriptorPolicy = SimpleArtifactDescriptorPolicy(true, true)

         // MavenRepositorySystemUtils.newSession() sets these — replicate what's needed
         setChecksumPolicy(null)          // uses default
         setUpdatePolicy(null)            // uses default
         isOffline = false
      }
      val repositorySystem = buildNew(transports)
      return repositorySystem to session
   }

   private fun buildNew(transports: Map<String, TransporterFactory>): RepositorySystem {
      return TaxiRepositorySystemSupplier(transports).get()
   }
}

class TaxiRepositorySystemSupplier(private val transportFactories: Map<String, TransporterFactory>) :
   RepositorySystemSupplier() {

   override fun getTransporterFactories(extractors: MutableMap<String, ChecksumExtractor>?): MutableMap<String, TransporterFactory> {
      val result = transportFactories
      return result.toMutableMap()
   }

   override fun getArtifactDescriptorReader(
      remoteRepositoryManager: RemoteRepositoryManager?,
      versionResolver: VersionResolver,
      versionRangeResolver: VersionRangeResolver,
      artifactResolver: ArtifactResolver,
      modelBuilder: ModelBuilder?,
      repositoryEventDispatcher: RepositoryEventDispatcher?,
      modelCacheFactory: ModelCacheFactory?
   ): ArtifactDescriptorReader {
      return TaxiDescriptorReader(
         artifactResolver,
         versionResolver
      )
   }

   override fun getLocalPathComposer(): LocalPathComposer {
      return TaxiLocalPathComposer()
   }

   override fun getVersionResolver(
      metadataResolver: MetadataResolver?,
      syncContextFactory: SyncContextFactory?,
      repositoryEventDispatcher: RepositoryEventDispatcher?
   ): VersionResolver {
      return GitVersionResolver()
   }

   override fun getVersionRangeResolver(
      metadataResolver: MetadataResolver?,
      syncContextFactory: SyncContextFactory?,
      repositoryEventDispatcher: RepositoryEventDispatcher?
   ): VersionRangeResolver {
      // Taxi packages don't use version ranges — versions are either explicit or git URLs.
      // Return a no-op to avoid delegating to DefaultVersionRangeResolver, which is a
      // Maven internal that causes classloader conflicts when aether types are shaded.
      // When Aether routes an exact version through the range resolver, just return it as-is.
      val versionScheme = GenericVersionScheme()
      return VersionRangeResolver { _, request ->
         val version = versionScheme.parseVersion(request.artifact.version)
         val constraint = versionScheme.parseVersionConstraint(request.artifact.version)
         VersionRangeResult(request).apply {
            setVersionConstraint(constraint)
            addVersion(version)
         }
      }
      return VersionRangeResolver { _, request ->
         VersionRangeResult(request).apply {
            exceptions.forEach { addException(it) }
         }
      }
   }

   override fun getRepositoryLayoutFactories(checksumAlgorithmFactorySelector: ChecksumAlgorithmFactorySelector?): MutableMap<String, RepositoryLayoutFactory> {
      // Do not use reflection for providing these names, as we use this code in GraalVM native images,
      // and it complicates the process.
      val result = mapOf(
         "TaxiGitProjectLayoutFactory" to GitProjectLayoutFactory(),
         "NexusLayoutFactory" to NexusLayoutFactory(),
      ) + super.getRepositoryLayoutFactories(checksumAlgorithmFactorySelector)
      return result.toMutableMap()
   }
}

private class TaxiWorkspaceReaderAdapter(
   private val reader: TaxiWorkspaceReader
) : WorkspaceReader {

   private val repository = WorkspaceRepository("taxi-workspace")

   override fun getRepository(): WorkspaceRepository = repository

   override fun findArtifact(artifact: Artifact): File? {
      val identifier = artifact.toPackageIdentifier() ?: return null
      return reader.findPackage(identifier)?.toFile()
   }

   override fun findVersions(artifact: Artifact): List<String> {
      val identifier = artifact.toPackageIdentifier() ?: return emptyList()
      return if (reader.findPackage(identifier) != null) listOf(artifact.version) else emptyList()
   }

   private fun Artifact.toPackageIdentifier(): PackageIdentifier? {
      return try {
         PackageIdentifier(
            name = ProjectName(organisation = groupId, name = artifactId),
            version = version
         )
      } catch (e: Exception) {
         null // Not all Maven artifacts map to Taxi packages
      }
   }
}
