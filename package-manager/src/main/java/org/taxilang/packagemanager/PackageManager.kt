package org.taxilang.packagemanager

import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import lang.taxi.packages.Repository
import lang.taxi.packages.TaxiConfDependencyLines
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
import org.eclipse.aether.artifact.Artifact
import org.eclipse.aether.graph.Dependency
import org.eclipse.aether.graph.DependencyNode
import org.eclipse.aether.installation.InstallRequest
import org.eclipse.aether.repository.LocalRepository
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.resolution.ArtifactRequest
import org.eclipse.aether.resolution.ArtifactResolutionException
import org.eclipse.aether.resolution.ArtifactResult
import org.eclipse.aether.transfer.ArtifactNotFoundException
import org.eclipse.aether.util.graph.transformer.ConflictResolver
import org.taxilang.packagemanager.repository.nexus.HttpRequestFailedException
import org.taxilang.packagemanager.layout.TaxiArtifactType
import org.taxilang.packagemanager.repository.git.ArtifactExtensions
import org.taxilang.packagemanager.repository.git.GitRepositorySupport
import org.taxilang.packagemanager.repository.nexus.NexusTransportFactory
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.Collections
import java.util.IdentityHashMap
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
      val roots = projects.distinctBy { it.identifier.name }
      log().info("Resolving dependencies for ${roots.joinToString { it.identifier.id }}")
      val workspace = WorkspaceProjects(roots, workspaceReader)
      val session = DefaultRepositorySystemSession(repositorySystemSession).apply {
         setWorkspaceReader(workspace)
      }

      // The projects are direct dependencies of a synthetic root, as the modules of a Maven reactor are.
      // That puts each of them nearer the root than anything that depends on them.
      val request = CollectRequest().apply {
         rootArtifact = DefaultArtifact(SYNTHETIC_ROOT_GROUP, SYNTHETIC_ROOT_NAME, "", "0")
         dependencies = roots.map { it.identifier.asDependency() }
         repositories = defaultRepositories
      }
      val graph = try {
         DependencyGraph(repositorySystem.collectDependencies(session, request).root)
      } catch (e: DependencyCollectionException) {
         throw IllegalStateException(
            "Failed to collect dependencies for ${roots.joinToString { it.identifier.id }}: ${e.message}", e
         )
      }
      val rootNames = roots.map { it.identifier.name }.toSet()

      val loaded = mutableMapOf<ProjectName, Pair<TaxiPackageProject, ResolvedPackage.Source>>()
      val failures = mutableMapOf<ProjectName, Failure>()
      val artifactRequests = IdentityHashMap<ArtifactRequest, ProjectName>()
      graph.selected.filterKeys { it !in rootNames }.forEach { (name, node) ->
         val workspaceProject = workspace.find(name, node.requestedVersion())
         if (workspaceProject != null) {
            loaded[name] = workspaceProject to ResolvedPackage.Source.WORKSPACE
         } else {
            artifactRequests[bundleRequest(node)] = name
         }
      }

      val artifactResults = try {
         repositorySystem.resolveArtifacts(session, artifactRequests.keys)
      } catch (e: ArtifactResolutionException) {
         e.results
      }
      artifactResults.forEach { result ->
         val name = artifactRequests.getValue(result.request)
         val identifier = PackageIdentifier(name, result.request.artifact.version)
         val file = result.artifact?.file
         if (file == null) {
            failures[name] = downloadFailure(identifier, result)
         } else {
            try {
               loaded[name] = loadDownloadedProject(file) to ResolvedPackage.Source.REPOSITORY
            } catch (e: Exception) {
               log().warn("${identifier.id} is not a usable taxi package: ${e::class.java.simpleName} - ${e.message}")
               failures[name] = Failure(
                  DependencyProblem.Kind.INVALID_PACKAGE,
                  "${identifier.id} is not a usable Taxi package: ${e.message}"
               )
            }
         }
      }

      val problems = roots.flatMap { root -> findProblems(root, graph, rootNames, loaded, failures) }
      val requiredBy = mutableMapOf<ProjectName, MutableSet<PackageIdentifier>>()
      roots.forEach { root ->
         graph.reachableFrom(root.identifier.name).forEach { name ->
            requiredBy.getOrPut(name) { linkedSetOf() }.add(root.identifier)
         }
      }
      val packages = loaded.map { (name, loadedProject) ->
         val (project, source) = loadedProject
         ResolvedPackage(project, source, requiredBy[name].orEmpty())
      }
      return DependencyResolution(packages, problems)
   }

   private fun findProblems(
      root: TaxiPackageProject,
      graph: DependencyGraph,
      rootNames: Set<ProjectName>,
      loaded: Map<ProjectName, Pair<TaxiPackageProject, ResolvedPackage.Source>>,
      failures: Map<ProjectName, Failure>
   ): List<DependencyProblem> {
      val rootNode = graph.selected[root.identifier.name] ?: return emptyList()
      val lines = root.taxiConfFile?.let { TaxiConfDependencyLines.read(it) }.orEmpty()
      val problems = mutableListOf<DependencyProblem>()
      rootNode.children.forEach { declared ->
         val name = declared.projectName()
         val requestedVersion = declared.requestedVersion()
         val selected = graph.selected[name] ?: return@forEach
         val selectedVersion = selected.artifact.version
         fun problem(kind: DependencyProblem.Kind, message: String, path: List<PackageIdentifier> = emptyList()) =
            DependencyProblem(root, name, requestedVersion, kind, message, lines[name.id], path)

         val workspaceProject = loaded[name]?.takeIf { it.second == ResolvedPackage.Source.WORKSPACE }?.first
         when {
            name in rootNames || workspaceProject != null -> {
               val usedVersion = workspaceProject?.version ?: selectedVersion
               if (usedVersion != requestedVersion) {
                  problems += problem(
                     DependencyProblem.Kind.REPLACED_BY_WORKSPACE_PROJECT,
                     "Using ${name.id} $usedVersion from this workspace. This project asked for $requestedVersion."
                  )
               }
            }

            selectedVersion != declared.artifact.version -> {
               val requiredBy = graph.parentsOf(name).filter { it != root.identifier }
               val requiredByText = if (requiredBy.isEmpty()) "" else ", required by ${requiredBy.joinToString { it.id }}"
               problems += problem(
                  DependencyProblem.Kind.VERSION_CONFLICT,
                  "Using ${name.id} $selectedVersion$requiredByText. This project asked for $requestedVersion."
               )
            }
         }

         // Problems with this dependency, or with anything it brings in. Another workspace project
         // reports its own dependencies, so don't walk into those.
         if (name !in rootNames) {
            graph.pathsFrom(name, stopAt = rootNames).forEach { path ->
               val failure = failures[path.last().name] ?: return@forEach
               if (path.size == 1) {
                  problems += problem(failure.kind, failure.message)
               } else {
                  val through = path.dropLast(1).joinToString(" → ") { it.id }
                  problems += problem(failure.kind, "${failure.message} It is required through $through.", path)
               }
            }
         }
      }
      return problems
   }

   private fun loadDownloadedProject(file: File): TaxiPackageProject {
      val path = processArchive(file)
      val taxiConf = path.resolve("taxi.conf")
      require(taxiConf.exists()) { "it has no taxi.conf" }
      return TaxiProjectLoader(taxiConf).load()
   }

   private fun downloadFailure(identifier: PackageIdentifier, result: ArtifactResult): Failure {
      val exceptions = result.exceptions
      val httpStatuses = exceptions
         .flatMap { exception -> generateSequence<Throwable>(exception) { it.cause }.toList() }
         .filterIsInstance<HttpRequestFailedException>()
         .map { it.response.status.code }
      val repositories = result.request.repositories.map { it.id }
         .ifEmpty { listOf("the local cache") }
         .joinToString()
      return when {
         httpStatuses.any { it == 401 || it == 403 } -> Failure(
            DependencyProblem.Kind.NOT_AUTHORISED,
            "Not authorised to download ${identifier.id} (tried $repositories)."
         )

         exceptions.all { it is ArtifactNotFoundException } -> Failure(
            DependencyProblem.Kind.NOT_FOUND,
            "${identifier.id} was not found in $repositories."
         )

         else -> {
            val cause = exceptions.firstOrNull { it !is ArtifactNotFoundException }?.message
            Failure(
               DependencyProblem.Kind.DOWNLOAD_FAILED,
               "${identifier.id} could not be downloaded from $repositories: $cause."
            )
         }
      }
   }

   private fun bundleRequest(node: DependencyNode): ArtifactRequest {
      return ArtifactRequest(
         DefaultArtifact(
            node.artifact.groupId,
            node.artifact.artifactId,
            node.artifact.classifier,
            TaxiArtifactType.TAXI_PROJECT_BUNDLE.extension,
            node.artifact.version,
            node.artifact.properties,
            node.artifact.file
         ),
         node.repositories,
         node.requestContext
      )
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
      private const val SYNTHETIC_ROOT_GROUP = "taxi.workspace"
      private const val SYNTHETIC_ROOT_NAME = "workspace"

      fun withDefaultRepositorySystem(config: ImporterConfig, workspaceReader: TaxiWorkspaceReader? = null): PackageManager {
         val (system, session) = RepositorySystemProvider.build()
         return PackageManager(config, system, session, workspaceReader = workspaceReader)
      }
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
 */
interface TaxiConfigurationException  {
   val project: TaxiPackageProject
   val message: String?
}

/**
 * Builds the repository a taxi.conf `repositories` entry describes.
 */
internal fun Repository.asRemoteRepository(): RemoteRepository {
   return RemoteRepository.Builder(name, NexusTransportFactory.REPO_TYPE, url).build()
}

internal fun DependencyNode.projectName(): ProjectName = artifact.projectName()
internal fun Artifact.projectName(): ProjectName = ProjectName(groupId, artifactId)

/**
 * The version a taxi.conf asked for. Falls back to the artifact's version.
 */
internal fun DependencyNode.requestedVersion(): String = artifact.requestedVersionOrVersion()
internal fun Artifact.requestedVersionOrVersion(): String = properties[ArtifactExtensions.REQUESTED_VERSION] ?: version

/**
 * A collected dependency graph, after conflicts have been mediated.
 *
 * The conflict resolver runs in its full verbose mode, which keeps the nodes that lost a conflict
 * (marked with the node that won). That keeps every "A depends on B" edge, which is needed to say
 * which taxi.conf entry a problem belongs to.
 */
internal class DependencyGraph(root: DependencyNode) {
   /**
    * The node selected for each package: one per package.
    */
   val selected: Map<ProjectName, DependencyNode>

   init {
      val selected = linkedMapOf<ProjectName, DependencyNode>()
      val visited = Collections.newSetFromMap(IdentityHashMap<DependencyNode, Boolean>())
      val queue = ArrayDeque(root.children)
      while (queue.isNotEmpty()) {
         val node = queue.removeFirst()
         if (!visited.add(node) || node.lostConflict()) {
            continue
         }
         selected.putIfAbsent(node.projectName(), node)
         queue.addAll(node.children)
      }
      this.selected = selected
   }

   private fun DependencyNode.lostConflict(): Boolean = data.containsKey(ConflictResolver.NODE_DATA_WINNER)

   private fun dependenciesOf(name: ProjectName): List<ProjectName> {
      return selected[name]?.children.orEmpty().map { it.projectName() }.filter { it in selected }
   }

   private fun identifierOf(name: ProjectName) = PackageIdentifier(name, selected.getValue(name).artifact.version)

   /**
    * The packages that depend directly on the selected version of the package.
    */
   fun parentsOf(name: ProjectName): List<PackageIdentifier> {
      return selected.filter { (_, node) ->
         node.children.any { child -> child.projectName() == name && !child.lostConflict() }
      }.keys.map { identifierOf(it) }
   }

   /**
    * Everything the package needs, directly or transitively. Doesn't include the package.
    */
   fun reachableFrom(name: ProjectName): Set<ProjectName> {
      val reached = linkedSetOf<ProjectName>()
      val queue = ArrayDeque(dependenciesOf(name))
      while (queue.isNotEmpty()) {
         val next = queue.removeFirst()
         if (next != name && reached.add(next)) {
            queue.addAll(dependenciesOf(next))
         }
      }
      return reached
   }

   /**
    * A path from the package to itself and to each package it needs, not passing through [stopAt].
    * Each package appears once, by the first path found to it.
    */
   fun pathsFrom(name: ProjectName, stopAt: Set<ProjectName>): List<List<PackageIdentifier>> {
      val paths = mutableListOf<List<PackageIdentifier>>()
      val visited = mutableSetOf<ProjectName>()
      fun visit(current: ProjectName, pathSoFar: List<PackageIdentifier>) {
         if (current in stopAt || current !in selected || !visited.add(current)) {
            return
         }
         val path = pathSoFar + identifierOf(current)
         paths += path
         dependenciesOf(current).forEach { visit(it, path) }
      }
      visit(name, emptyList())
      return paths
   }
}
