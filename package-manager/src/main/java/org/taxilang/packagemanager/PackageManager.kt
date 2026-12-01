package org.taxilang.packagemanager

import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import net.lingala.zip4j.ZipFile
import org.eclipse.aether.DefaultRepositorySystemSession
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.collection.CollectRequest
import org.eclipse.aether.collection.DependencyCollectionException
import org.eclipse.aether.graph.Dependency
import org.eclipse.aether.graph.DependencyNode
import org.eclipse.aether.installation.InstallRequest
import org.eclipse.aether.repository.LocalRepository
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.resolution.ArtifactRequest
import org.eclipse.aether.resolution.ArtifactResolutionException
import org.taxilang.packagemanager.layout.TaxiArtifactType
import org.taxilang.packagemanager.repository.git.ArtifactExtensions
import org.taxilang.packagemanager.repository.git.GitRepositorySupport
import org.taxilang.packagemanager.repository.nexus.NexusTransportFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

interface DependencyFetcher {
   fun fetchDependencies(projectConfig: TaxiPackageProject): List<TaxiPackageProject>
}

typealias DependencyFetcherProvider = (TaxiPackageProject) -> DependencyFetcher

val NoOpDependencyFetcherProvider: DependencyFetcherProvider = { NoOpDependencyFetcher }

val DefaultDependencyFetcherProvider: DependencyFetcherProvider = { project ->
   PackageManager.withDefaultRepositorySystem(ImporterConfig.forProject(project))
}

object NoOpDependencyFetcher : DependencyFetcher {
   override fun fetchDependencies(projectConfig: TaxiPackageProject): List<TaxiPackageProject> = emptyList()
}

class PackageManager(
   private val importerConfig: ImporterConfig,
   private val repositorySystem: RepositorySystem,
   private val repositorySystemSession: RepositorySystemSession,
   private val defaultRepositories: List<RemoteRepository> = listOf(GitRepositorySupport.GIT_REMOTE_REPOSITORY)
) : DependencyFetcher {
   init {
      configureLocalRepository()
   }

   private fun configureLocalRepository() {
      val localRepository = LocalRepository(importerConfig.localCache.toFile())
      repositorySystem.newLocalRepositoryManager(repositorySystemSession, localRepository).apply {
         (repositorySystemSession as DefaultRepositorySystemSession).setLocalRepositoryManager(this)
      }
   }

   companion object {
      fun withDefaultRepositorySystem(config: ImporterConfig, workspaceReader: TaxiWorkspaceReader? = null): PackageManager {
         val (system, session) = RepositorySystemProvider
            .build(workspaceReader)
         val packageManager = PackageManager(config, system, session)
         return packageManager
      }
   }

   /**
    * Installs a project into the local repository.
    */
   fun bundleAndInstall(projectLocation: Path, projectConfig: TaxiPackageProject): Path {
      log().info("Installing ${projectConfig.identifier.id} to $projectLocation")

      // First, fetch the dependencies
      fetchDependencies(projectConfig)

      // Now create the bundle
      val bundle = TaxiPackageBundler.createBundle(
         projectLocation,
         projectConfig.identifier
      )
      val dependency = projectConfig.identifier.asDependency(
         file = bundle.zip,
         extension = "zip"
      )

      val installRequest = InstallRequest()
      installRequest.addArtifact(dependency.artifact)
      val result = repositorySystem.install(repositorySystemSession, installRequest)
      val artifactPath = repositorySystemSession.localRepository.basedir.resolve(
         repositorySystemSession.localRepositoryManager.getPathForLocalArtifact(dependency.artifact)
      )
      processArchive(artifactPath)

      return artifactPath.toPath().parent
   }

   override fun fetchDependencies(projectConfig: TaxiPackageProject): List<TaxiPackageProject> {
      // Downloads are logged as they happen, so this is only of interest when debugging
      log().debug("Fetching dependencies for ${projectConfig.identifier.id}")
      val request = buildDependencyRequest(projectConfig)
      val result = try {
         repositorySystem.collectDependencies(repositorySystemSession, request)
      } catch (e: DependencyCollectionException) {
         log().error("Failed to collect dependencies: ${e.message}")
         throw TaxiDependencyCollectionException(projectConfig, e)
      }

      val artifactRequests = collectArtifactRequests(result.root.children)

      val resolved = try {
         repositorySystem.resolveArtifacts(
            repositorySystemSession,
            artifactRequests
         )
      } catch (e: ArtifactResolutionException) {
         log().error("Failed to resolve artifacts: ${e.message}")
         throw TaxiArtifactResolutionException(projectConfig, e)
      }

      return resolved.map { processArchive(it.artifact.file) }
         .mapNotNull { path ->
            val taxiConf = path.resolve("taxi.conf")
            if (!taxiConf.exists()) {
               log().error("No taxi.conf found at $path")
               null
            } else {
               try {
                  TaxiProjectLoader(taxiConf)
                     .load()
               } catch (e: Exception) {
                  log().error("Failed to read the taxi.conf at $path: ${e::class.java.simpleName} - ${e.message}")
                  null
               }
            }

         }
   }

   private fun processArchive(file: File): Path {
      // If it's a file, it's a zip.
      return if (file.isFile) {
         return unzipIfRequired(file)
      } else {
         file.toPath()
      }
   }

   private fun unzipIfRequired(file: File): Path {
      // TODO: It seems silly to always unzip,
      // however avoiding premature optimization for now.
      // In future: Consider comparing the hash of the zip now with a previous
      // hash, and only unzip if things have changed.
      val unzipDir = file.toPath().resolveSibling("bundle/")
      return if (unzipDir.exists() && unzipDir.isDirectory()) {
         unzipDir
      } else {
         unzipDir.toFile().mkdirs()
         ZipFile(file).extractAll(unzipDir.absolutePathString())
         markAllFilesAsReadOnly(unzipDir)
         unzipDir
      }
   }

   private fun markAllFilesAsReadOnly(unzipDir: Path) {
      Files.walk(unzipDir).forEach { path ->
         if (!Files.isDirectory(path)) {
            try {
               // For POSIX systems
               val permissions =
                  setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ)
               Files.setPosixFilePermissions(path, permissions)
            } catch (e: UnsupportedOperationException) {
               // Fallback for non-POSIX systems
               val file = path.toFile()
               file.setReadOnly()
            }
         }
      }
   }

   private fun collectArtifactRequests(nodes: List<DependencyNode>): List<ArtifactRequest> {
      return nodes.flatMap { dependency ->
         val artifactRequest = ArtifactRequest(
            DefaultArtifact(
               dependency.artifact.groupId,
               dependency.artifact.artifactId,
               dependency.artifact.classifier,
               TaxiArtifactType.TAXI_PROJECT_BUNDLE.extension,
               dependency.artifact.version,
               dependency.artifact.properties,
               dependency.artifact.file
            ),
            dependency.repositories,
            dependency.requestContext
         )
         listOf(artifactRequest) + collectArtifactRequests(dependency.children)
      }
   }


   private fun buildDependencyRequest(projectConfig: TaxiPackageProject): CollectRequest {
      val request = CollectRequest()
      request.root = projectConfig.identifier.asDependency()
      projectConfig.dependencyPackages.forEach { dependencyIdentifier ->
         request.addDependency(dependencyIdentifier.asDependency())
      }
      val configuredRepos = projectConfig.repositories.map { repo ->
         RemoteRepository.Builder(
            repo.name, NexusTransportFactory.REPO_TYPE, repo.url
         )
            .build()
      }
      request.repositories = defaultRepositories + configuredRepos
      return request
   }
}

fun PackageIdentifier.asDependency(file: Path? = null, extension: String? = null): Dependency {
   return Dependency(
      DefaultArtifact(
         this.name.organisation,
         this.name.name,
         null,
         extension,
         this.version,
         mutableMapOf(
            ArtifactExtensions.REQUESTED_VERSION to this.version
         ),
         file?.toFile()

      ),
      "compile"
   )
}

/**
 * A base class for configuration exceptions - covers things that happen after the
 * project file has been read. eg., issues with dependency resolutions, etc.
 * This extends the underlying exceptions to add access to the TaxiPackageProject
 */
interface TaxiConfigurationException  {
   val project: TaxiPackageProject
   val message: String?
}
class TaxiArtifactResolutionException(override val project: TaxiPackageProject, e: ArtifactResolutionException) : ArtifactResolutionException(e.results, e.message, e), TaxiConfigurationException
class TaxiDependencyCollectionException(override val project: TaxiPackageProject, e: DependencyCollectionException) : DependencyCollectionException(e.result, e.message, e), TaxiConfigurationException
