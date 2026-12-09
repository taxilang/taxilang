package org.taxilang.packagemanager

import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import lang.taxi.packages.TaxiPackageProject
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
import org.eclipse.jgit.transport.CredentialsProvider
import org.taxilang.packagemanager.repository.git.GitCredentialHelper
import org.taxilang.packagemanager.repository.git.GitRepoTransport
import org.taxilang.packagemanager.repository.git.GitRepoTransportFactory
import org.taxilang.packagemanager.repository.git.GitVersionResolver
import org.taxilang.packagemanager.repository.taxihub.TaxihubLayoutFactory
import org.taxilang.packagemanager.repository.taxihub.TaxihubTransportFactory
import java.io.File
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

object RepositorySystemProvider {
   /**
    * [gitCredentials] is what git dependencies are cloned with. With none, only public repositories can be cloned.
    * The `taxi` CLI passes [GitCredentialHelper], for the credentials the person running it has in git.
    */
   fun build(gitCredentials: CredentialsProvider? = null): Pair<RepositorySystem, RepositorySystemSession> {
      return build(
         mapOf(
            FileTransporterFactory.NAME to FileTransporterFactory(),
            "TaxihubTransportFactory" to TaxihubTransportFactory(),
            "GItRepoTransportFactory" to GitRepoTransportFactory(),
         ),
         gitCredentials
      )
   }

   fun build(
      transports: Map<String, TransporterFactory>,
      gitCredentials: CredentialsProvider? = null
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
         setConfigProperty(ConflictResolver.CONFIG_PROP_VERBOSE, ConflictResolver.Verbosity.STANDARD)

         // MavenRepositorySystemUtils.newSession() sets these — replicate what's needed
         setChecksumPolicy(null)          // uses default
         setUpdatePolicy(null)            // uses default
         isOffline = false

         gitCredentials?.let { setConfigProperty(GitRepoTransport.GIT_CREDENTIALS, it) }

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
         "TaxihubLayoutFactory" to TaxihubLayoutFactory(),
      ) + super.createRepositoryLayoutFactories()
      return result.toMutableMap()
   }
}

/**
 * Answers Aether's requests for a package with a project that is open in the workspace, in place of a download.
 *
 * A project that is being resolved is matched by organisation and name alone: a workspace holds one
 * version of a package, so it satisfies a dependency on any version. Other projects are looked up
 * through the [TaxiWorkspaceReader], if there is one.
 */
internal class WorkspaceProjects(
   projects: List<TaxiPackageProject>,
   private val reader: TaxiWorkspaceReader?
) : WorkspaceReader {
   private val repository = WorkspaceRepository("taxi-workspace")
   private val taxiConfByName: Map<ProjectName, Path> = projects.associate { project ->
      project.identifier.name to requireNotNull(project.taxiConfFile) {
         "${project.identifier.id} has no taxi.conf file, so its dependencies can't be resolved"
      }
   }

   override fun getRepository(): WorkspaceRepository = repository

   override fun findArtifact(artifact: Artifact): File? {
      val taxiConf = findTaxiConf(artifact) ?: return null
      return when (artifact.extension) {
         TaxiArtifactType.TAXI_CONF_FILE.extension -> taxiConf.toFile()
         // The project's directory stands in for its bundle
         TaxiArtifactType.TAXI_PROJECT_BUNDLE.extension -> taxiConf.parent.toFile()
         else -> null
      }
   }

   override fun findVersions(artifact: Artifact): List<String> {
      return if (findTaxiConf(artifact) != null) listOf(artifact.version) else emptyList()
   }

   private fun findTaxiConf(artifact: Artifact): Path? {
      val name = ProjectName(artifact.groupId, artifact.artifactId)
      return taxiConfByName[name]
         ?: reader?.findPackage(PackageIdentifier(name, artifact.version))
            ?.let { path -> if (path.isDirectory()) path.resolve("taxi.conf") else path }
            ?.takeIf { it.isRegularFile() }
   }
}
