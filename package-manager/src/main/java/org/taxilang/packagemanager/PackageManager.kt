package org.taxilang.packagemanager

import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.PROJECT_TAXI_FOLDER
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import lang.taxi.packages.Repository
import lang.taxi.packages.TaxiConfDependencyLines
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import net.lingala.zip4j.ZipFile
import org.eclipse.aether.DefaultRepositorySystemSession
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.aether.RepositorySystem
import org.eclipse.aether.RepositorySystemSession
import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.collection.CollectRequest
import org.eclipse.aether.graph.Dependency
import org.eclipse.aether.graph.DependencyFilter
import org.eclipse.aether.graph.DependencyNode
import org.eclipse.aether.installation.InstallRequest
import org.eclipse.aether.repository.LocalRepository
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.repository.WorkspaceRepository
import org.eclipse.aether.resolution.DependencyRequest
import org.eclipse.aether.resolution.DependencyResolutionException
import org.eclipse.aether.util.graph.transformer.ConflictResolver
import org.eclipse.aether.util.graph.visitor.PathRecordingDependencyVisitor
import org.taxilang.packagemanager.layout.TaxiArtifactType
import org.taxilang.packagemanager.repository.git.ArtifactExtensions
import org.taxilang.packagemanager.repository.git.GitRepositorySupport
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.IdentityHashMap
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteRecursively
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
   private val defaultRepositories: List<RemoteRepository> = listOf(GitRepositorySupport.GIT_REMOTE_REPOSITORY),
   /**
    * Answers for projects that are open in a workspace but aren't passed to [resolve].
    */
   private val workspaceReader: TaxiWorkspaceReader? = null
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

   /**
    * Fetches the dependencies of a single project.
    * Throws [TaxiDependencyResolutionException] if any of them can't be resolved.
    */
   override fun fetchDependencies(projectConfig: TaxiPackageProject): List<TaxiPackageProject> {
      val resolution = resolve(listOf(projectConfig))
      if (resolution.errors.isNotEmpty()) {
         throw TaxiDependencyResolutionException(projectConfig, resolution.errors)
      }
      return resolution.packages.map { it.project }
   }

   /**
    * Resolves the dependencies of a set of projects that are used together (the projects of a workspace).
    *
    * The projects are resolved as one dependency graph, so the result holds a single version of each package.
    * Where two projects need different versions of a package, the version nearest the root of the graph wins,
    * and of two equally near, the one declared first. This is how Maven mediates conflicts.
    *
    * A dependency on one of the given projects is satisfied by that project, whatever version was asked for.
    *
    * A dependency that can't be resolved is returned as a [DependencyProblem]. It doesn't stop the others
    * from resolving.
    */
   fun resolve(projects: List<TaxiPackageProject>): DependencyResolution {
      // Downloads are logged as they happen, so this is only of interest when debugging
      log().debug("Resolving dependencies for ${projects.joinToString { it.identifier.id }}")
      val projectsByName = projects.associateBy { it.identifier.name }
      val session = DefaultRepositorySystemSession(repositorySystemSession)
         .setWorkspaceReader(WorkspaceProjects(projects, workspaceReader))

      // The projects are direct dependencies of a synthetic root, as the modules of a Maven reactor are.
      // That puts each of them nearer the root than anything that depends on them.
      val collectRequest = CollectRequest().apply {
         // A taxi project's organisation can't contain a slash, so no project can have these coordinates
         rootArtifact = DefaultArtifact("taxi/workspace", "root", "", "0")
         dependencies = projects.map { it.identifier.asDependency() }
         repositories = defaultRepositories
      }
      // The graph keeps the nodes that lost a conflict, so that they can be reported. Don't download them.
      val request = DependencyRequest(collectRequest, DependencyFilter { node, _ -> node.winner() == null })
      val result = try {
         repositorySystem.resolveDependencies(session, request)
      } catch (e: DependencyResolutionException) {
         // Thrown when any artifact fails. The result still holds the graph, and the artifacts that resolved.
         e.result?.takeIf { it.root != null }
            ?: throw IllegalStateException("Failed to collect dependencies: ${e.message}", e)
      }

      val packages = mutableListOf<ResolvedPackage>()
      val failures = IdentityHashMap<DependencyNode, Failure>()
      result.artifactResults
         .filter { it.request.dependencyNode.projectName() !in projectsByName }
         .forEach { artifactResult ->
            val node = artifactResult.request.dependencyNode
            val identifier = PackageIdentifier(node.projectName(), node.artifact.version)
            try {
               when {
                  artifactResult.isResolved -> packages += ResolvedPackage(
                     loadProject(artifactResult.artifact.file),
                     if (artifactResult.repository is WorkspaceRepository) ResolvedPackage.Source.WORKSPACE else ResolvedPackage.Source.REPOSITORY
                  )

                  artifactResult.isMissing -> failures[node] = Failure(
                     DependencyProblem.Kind.NOT_FOUND,
                     "${identifier.id} was not found in ${repositoryNames(node)}."
                  )

                  else -> failures[node] = Failure(
                     DependencyProblem.Kind.DOWNLOAD_FAILED,
                     "${identifier.id} could not be downloaded from ${repositoryNames(node)}: ${artifactResult.exceptions.lastOrNull()?.message}"
                  )
               }
            } catch (e: Exception) {
               log().warn("${identifier.id} is not a usable taxi package: ${e::class.java.simpleName} - ${e.message}")
               failures[node] = Failure(
                  DependencyProblem.Kind.INVALID_PACKAGE,
                  "${identifier.id} is not a usable Taxi package: ${e.message}"
               )
            }
         }

      val problems = failureProblems(result.root, projectsByName, failures) +
         result.root.children.flatMap { projectNode ->
            conflictProblems(result.root, projectNode, projectsByName)
         }
      return DependencyResolution(packages, problems)
   }

   /**
    * A problem for each taxi.conf entry that leads to a package that failed.
    * A path in the graph is: the synthetic root, a project, one of its taxi.conf entries, and anything that entry brings in.
    */
   private fun failureProblems(
      root: DependencyNode,
      projectsByName: Map<ProjectName, TaxiPackageProject>,
      failures: Map<DependencyNode, Failure>
   ): List<DependencyProblem> {
      val pathsToFailures = PathRecordingDependencyVisitor { node, _ -> (node.winner() ?: node) in failures }
      root.accept(pathsToFailures)
      return pathsToFailures.paths.map { path ->
         val project = projectsByName.getValue(path[1].projectName())
         val failed = path.last()
         val failure = failures.getValue(failed.winner() ?: failed)
         val through = path.subList(2, path.size - 1)
         val message = if (through.isEmpty()) {
            failure.message
         } else {
            "${failure.message} It is required through ${through.joinToString(" → ") { it.packageId() }}."
         }
         problem(project, path[2], failure.kind, message)
      }
   }

   /**
    * A warning for each taxi.conf entry of the project that asked for one version of a package, and got another.
    */
   private fun conflictProblems(
      root: DependencyNode,
      projectNode: DependencyNode,
      projectsByName: Map<ProjectName, TaxiPackageProject>
   ): List<DependencyProblem> {
      val project = projectsByName.getValue(projectNode.projectName())
      return projectNode.children.mapNotNull { entry ->
         val winner = entry.winner()?.takeIf { it.artifact.version != entry.artifact.version }
            ?: return@mapNotNull null
         val used = "${winner.projectName().id} ${winner.artifact.version}"
         val askedFor = "This project asked for ${entry.requestedVersion()}."
         if (winner.projectName() in projectsByName) {
            problem(
               project, entry, DependencyProblem.Kind.REPLACED_BY_WORKSPACE_PROJECT,
               "Using $used from this workspace. $askedFor"
            )
         } else {
            val pathToWinner = PathRecordingDependencyVisitor { node, _ -> node === winner }
            root.accept(pathToWinner)
            val requiredBy = pathToWinner.paths.first().let { path -> path[path.size - 2] }
            problem(
               project, entry, DependencyProblem.Kind.VERSION_CONFLICT,
               "Using $used, required by ${requiredBy.packageId()}. $askedFor"
            )
         }
      }
   }

   private fun problem(
      project: TaxiPackageProject,
      entry: DependencyNode,
      kind: DependencyProblem.Kind,
      message: String
   ): DependencyProblem {
      val name = entry.projectName()
      val line = project.taxiConfFile?.let { TaxiConfDependencyLines.read(it)[name.id] }
      return DependencyProblem(project, name, kind, message, line)
   }

   private fun repositoryNames(node: DependencyNode): String {
      return node.repositories.map { it.id }.ifEmpty { listOf("the local cache") }.joinToString()
   }

   /**
    * Loads the project at a resolved artifact, which is either a downloaded bundle, or the directory of a
    * project in the workspace.
    */
   private fun loadProject(file: File): TaxiPackageProject {
      val taxiConf = processArchive(file).resolve("taxi.conf")
      require(taxiConf.exists()) { "it has no taxi.conf" }
      return TaxiProjectLoader(taxiConf, readIncludes = false).load()
   }

   private data class Failure(val kind: DependencyProblem.Kind, val message: String)

   private fun processArchive(file: File): Path {
      // If it's a file, it's a zip.
      return if (file.isFile) {
         return unzipIfRequired(file)
      } else {
         file.toPath()
      }
   }

   @OptIn(ExperimentalPathApi::class)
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
         try {
            ZipFile(file).extractAll(unzipDir.absolutePathString())
            // What Taxi keeps for a project on one machine, such as converted files. A package made by Taxi never has
            // one, and one that does isn't trusted: Taxi keeps its own there once the package is unpacked.
            // Not following a link, which could lead anywhere
            unzipDir.resolve(PROJECT_TAXI_FOLDER).deleteRecursively()
         } catch (e: Exception) {
            // Don't leave a partial directory behind, as it would be taken for a complete bundle next time.
            unzipDir.toFile().deleteRecursively()
            throw e
         }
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

   companion object {
      /** [gitCredentials] is what git dependencies are cloned with (see [RepositorySystemProvider.build]) */
      fun withDefaultRepositorySystem(
         config: ImporterConfig,
         workspaceReader: TaxiWorkspaceReader? = null,
         gitCredentials: CredentialsProvider? = null
      ): PackageManager {
         val (system, session) = RepositorySystemProvider.build(gitCredentials)
         return PackageManager(config, system, session, workspaceReader = workspaceReader)
      }
   }
}

/**
 * A dependency on the package's bundle (its taxi.conf and sources).
 */
fun PackageIdentifier.asDependency(
   file: Path? = null,
   extension: String = TaxiArtifactType.TAXI_PROJECT_BUNDLE.extension
): Dependency {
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
 */
interface TaxiConfigurationException  {
   val project: TaxiPackageProject
   val message: String?
}

/**
 * Builds the repository a taxi.conf `repositories` entry describes. Packages can only be read from a
 * repository whose type is `taxihub`. A dependency looked for in a repository of another type is
 * reported as a [DependencyProblem], as any other repository that can't be read is.
 */
internal fun Repository.asRemoteRepository(): RemoteRepository {
   return RemoteRepository.Builder(name, type, url).build()
}

internal fun DependencyNode.projectName(): ProjectName = ProjectName(artifact.groupId, artifact.artifactId)
private fun DependencyNode.packageId(): String = PackageIdentifier(projectName(), artifact.version).id

/**
 * The version a taxi.conf asked for. The artifact's own version is replaced for a git dependency, once it's cloned.
 */
private fun DependencyNode.requestedVersion(): String = artifact.properties[ArtifactExtensions.REQUESTED_VERSION] ?: artifact.version

/**
 * The node that was selected over this one, if this node lost a version conflict (or is a duplicate).
 */
private fun DependencyNode.winner(): DependencyNode? = data[ConflictResolver.NODE_DATA_WINNER] as DependencyNode?
