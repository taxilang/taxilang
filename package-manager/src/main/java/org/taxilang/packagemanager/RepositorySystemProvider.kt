package org.taxilang.packagemanager

import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import org.eclipse.aether.DefaultRepositorySystemSession
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.artifact.Artifact
import org.eclipse.aether.impl.ArtifactDescriptorReader
import org.eclipse.aether.impl.VersionRangeResolver
import org.eclipse.aether.impl.VersionResolver
import org.eclipse.aether.internal.impl.LocalPathComposer
import org.eclipse.aether.repository.WorkspaceReader
import org.eclipse.aether.repository.WorkspaceRepository
import org.eclipse.aether.resolution.VersionRangeResult
import org.eclipse.aether.spi.connector.filter.RemoteRepositoryFilterSource
import org.eclipse.aether.spi.connector.layout.RepositoryLayoutFactory
import org.eclipse.aether.spi.connector.transport.TransporterFactory
import org.eclipse.aether.supplier.RepositorySystemSupplier
import org.eclipse.aether.transport.file.FileTransporterFactory
import org.eclipse.aether.util.graph.transformer.ConfigurableVersionSelector
import org.eclipse.aether.util.graph.transformer.ConflictResolver
import org.eclipse.aether.util.graph.transformer.JavaScopeDeriver
import org.eclipse.aether.util.graph.transformer.JavaScopeSelector
import org.eclipse.aether.util.graph.transformer.SimpleOptionalitySelector
import org.eclipse.aether.util.repository.SimpleArtifactDescriptorPolicy
import org.eclipse.aether.util.version.GenericVersionScheme
import org.taxilang.packagemanager.layout.TaxiArtifactType
import org.taxilang.packagemanager.layout.TaxiDescriptorReader
import org.taxilang.packagemanager.layout.TaxiLocalPathComposer
import org.taxilang.packagemanager.repository.git.GitProjectLayoutFactory
import org.taxilang.packagemanager.repository.git.GitRepoTransportFactory
import org.taxilang.packagemanager.repository.git.GitVersionResolver
import org.taxilang.packagemanager.repository.nexus.NexusLayoutFactory
import org.taxilang.packagemanager.repository.nexus.NexusTransportFactory
import java.io.File
import kotlin.io.path.isDirectory

object RepositorySystemProvider {
   fun build(): Pair<RepositorySystem, RepositorySystemSession> {
      return build(
         mapOf(
            FileTransporterFactory.NAME to FileTransporterFactory(),
            "NexusTransportFactory" to NexusTransportFactory(),
            "GItRepoTransportFactory" to GitRepoTransportFactory(),
         )
      )
   }

   fun build(
      transports: Map<String, TransporterFactory>
   ): Pair<RepositorySystem, RepositorySystemSession> {
      // Use DefaultRepositorySystemSession directly instead of MavenRepositorySystemUtils.newSession()
      // MavenRepositorySystemUtils is a Maven internal that bridges Maven↔Aether — using it here
      // causes classloader conflicts when running inside a Maven plugin, because Maven's copy of
      // the class returns org.eclipse.aether types while our shaded copy expects org.taxilang.shaded.aether types.
      val session = DefaultRepositorySystemSession().apply {
         // Without this, missing artifact descriptors throw rather than being ignored.
         // Taxi packages don't have Maven-style POM descriptors, so we need to allow
         // missing descriptors gracefully.
         artifactDescriptorPolicy = SimpleArtifactDescriptorPolicy(true, true)

         // Mediates version conflicts as Maven does: the version nearest the root wins.
         // MavenRepositorySystemUtils.newSession() sets this up, so it has to be done here.
         // These classes are all from maven-resolver-util, so are safe to shade.
         dependencyGraphTransformer = ConflictResolver(
            ConfigurableVersionSelector(ConfigurableVersionSelector.Nearest()),
            JavaScopeSelector(),
            SimpleOptionalitySelector(),
            JavaScopeDeriver()
         )
         // Keep the nodes that lose a conflict in the graph. PackageManager reads them to report
         // conflicts, and filters them out before downloading anything.
         setConfigProperty(ConflictResolver.CONFIG_PROP_VERBOSE, ConflictResolver.Verbosity.FULL)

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

   override fun createTransporterFactories(): MutableMap<String, TransporterFactory> {
      return transportFactories.toMutableMap()
   }

   override fun createArtifactDescriptorReader(): ArtifactDescriptorReader {
      return TaxiDescriptorReader(
         getArtifactResolver(),
         getVersionResolver()
      )
   }

   override fun createLocalPathComposer(): LocalPathComposer {
      return TaxiLocalPathComposer()
   }

   override fun createVersionResolver(): VersionResolver {
      return GitVersionResolver()
   }

   override fun createVersionRangeResolver(): VersionRangeResolver {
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
   }

   override fun createRemoteRepositoryFilterSources(): MutableMap<String, RemoteRepositoryFilterSource> {
      // Taxi repos don't serve Maven prefix or groupId metadata, disable all remote repository filters.
      return mutableMapOf()
   }

   override fun createRepositoryLayoutFactories(): MutableMap<String, RepositoryLayoutFactory> {
      // Do not use reflection for providing these names, as we use this code in GraalVM native images,
      // and it complicates the process.
      val result = mapOf(
         "TaxiGitProjectLayoutFactory" to GitProjectLayoutFactory(),
         "NexusLayoutFactory" to NexusLayoutFactory(),
      ) + super.createRepositoryLayoutFactories()
      return result.toMutableMap()
   }
}

/**
 * The projects that are open in a workspace, which are used in place of a downloaded package.
 *
 * A project that is being resolved is matched by organisation and name alone: a workspace holds one
 * version of a package, so it satisfies a dependency on any version. Other projects are looked up
 * through the [TaxiWorkspaceReader], if there is one.
 *
 * This is set as the session's Aether WorkspaceReader so that it travels with the session, but
 * [org.taxilang.packagemanager.layout.TaxiDescriptorReader] and [PackageManager] ask it for projects directly.
 */
internal class WorkspaceProjects(
   projects: List<TaxiPackageProject>,
   private val reader: TaxiWorkspaceReader?
) : WorkspaceReader {
   private val repository = WorkspaceRepository("taxi-workspace")
   private val projectsByName: Map<ProjectName, TaxiPackageProject> = projects.associateBy { it.identifier.name }
   private val projectsFromReader = mutableMapOf<PackageIdentifier, TaxiPackageProject?>()

   fun find(name: ProjectName, version: String): TaxiPackageProject? {
      return projectsByName[name] ?: findWithReader(PackageIdentifier(name, version))
   }

   fun find(artifact: Artifact): TaxiPackageProject? = find(artifact.projectName(), artifact.requestedVersionOrVersion())

   private fun findWithReader(identifier: PackageIdentifier): TaxiPackageProject? {
      if (reader == null) {
         return null
      }
      return projectsFromReader.getOrPut(identifier) {
         val path = reader.findPackage(identifier) ?: return@getOrPut null
         val taxiConf = if (path.isDirectory()) path.resolve("taxi.conf") else path
         try {
            TaxiProjectLoader(taxiConf).load()
         } catch (e: Exception) {
            log().warn("Failed to read the workspace project at $taxiConf: ${e::class.java.simpleName} - ${e.message}")
            null
         }
      }
   }

   override fun getRepository(): WorkspaceRepository = repository

   override fun findArtifact(artifact: Artifact): File? {
      // Only the taxi.conf of a workspace project is a file. Its sources are read from the project's directory.
      if (artifact.extension != TaxiArtifactType.TAXI_CONF_FILE.extension) {
         return null
      }
      return find(artifact)?.taxiConfFile?.toFile()
   }

   override fun findVersions(artifact: Artifact): List<String> {
      return if (find(artifact) != null) listOf(artifact.version) else emptyList()
   }
}
