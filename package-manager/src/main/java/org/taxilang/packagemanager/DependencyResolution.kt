package org.taxilang.packagemanager

import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import lang.taxi.packages.TaxiPackageProject

/**
 * The outcome of resolving the dependencies of one or more projects together.
 *
 * A dependency that can't be resolved is a [DependencyProblem], not an exception, so that the
 * dependencies that did resolve can still be used.
 */
data class DependencyResolution(
   /**
    * Every package the projects need, directly or transitively, that could be loaded.
    * Holds one version of each package. The projects that were resolved are not included.
    */
   val packages: List<ResolvedPackage>,
   val problems: List<DependencyProblem>
) {
   val errors: List<DependencyProblem> = problems.filter { it.severity == DependencyProblem.Severity.ERROR }
}

data class ResolvedPackage(
   /**
    * The package's project. Its sources are under [TaxiPackageProject.packageRootPath].
    */
   val project: TaxiPackageProject,
   val source: Source,
   /**
    * The resolved projects that need this package, directly or transitively.
    */
   val requiredBy: Set<PackageIdentifier>
) {
   val identifier: PackageIdentifier = project.identifier

   enum class Source {
      /** Downloaded from a repository (or already in the local cache). */
      REPOSITORY,

      /** A project that is open in the workspace, read from where it sits. */
      WORKSPACE
   }
}

/**
 * A problem with one `dependencies` entry of a project's taxi.conf.
 *
 * A problem with a transitive dependency is reported against the entry that brought it in,
 * as that is the line the project's author can change.
 */
data class DependencyProblem(
   /** The project whose taxi.conf declares the dependency. */
   val project: TaxiPackageProject,
   /** The `organisation/name` of the entry in the project's taxi.conf. */
   val dependency: ProjectName,
   /** The version the entry asks for. */
   val requestedVersion: String,
   val kind: Kind,
   val message: String,
   /** The 1-based line of the entry in the project's taxi.conf, when it could be found. */
   val line: Int?,
   /**
    * For a problem with a transitive dependency, the packages from the entry down to the one
    * with the problem. Empty when the problem is with the entry itself.
    */
   val path: List<PackageIdentifier> = emptyList()
) {
   val severity: Severity = kind.severity

   enum class Severity { ERROR, WARNING }

   enum class Kind(val severity: Severity) {
      /** No repository has the package at this version. */
      NOT_FOUND(Severity.ERROR),

      /** A repository refused the request (HTTP 401 or 403). */
      NOT_AUTHORISED(Severity.ERROR),

      /** The download failed for another reason, such as the repository being unreachable. */
      DOWNLOAD_FAILED(Severity.ERROR),

      /** The download isn't a usable Taxi package: a corrupt bundle, or a missing or invalid taxi.conf. */
      INVALID_PACKAGE(Severity.ERROR),

      /** A project in the workspace is used in place of the version asked for. */
      REPLACED_BY_WORKSPACE_PROJECT(Severity.WARNING),

      /** Another version of the package is nearer the root of the dependency graph, and is used. */
      VERSION_CONFLICT(Severity.WARNING)
   }
}

/**
 * Thrown by [DependencyFetcher.fetchDependencies] when a project has dependencies that couldn't be resolved.
 */
class TaxiDependencyResolutionException(
   override val project: TaxiPackageProject,
   val problems: List<DependencyProblem>
) : RuntimeException(
   "Could not resolve dependencies of ${project.identifier.id}: ${problems.joinToString("; ") { it.message }}"
), TaxiConfigurationException
