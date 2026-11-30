package lang.taxi.lsp.sourceService

import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import org.taxilang.packagemanager.TaxiWorkspaceReader
import java.nio.file.Path

/**
 * Responsible for resolving taxi.conf dependencies within the workspace.
 */
class TaxiLspWorkspaceReader(private val taxiConfFiles: List<Path>, private val workspaceName: String = "workspace") :
   TaxiWorkspaceReader {
   private val projects: List<TaxiPackageProject> = taxiConfFiles.mapNotNull { path ->
      try {
         TaxiProjectLoader(path).load()
      } catch (e: Exception) {
         log().warn("Failed to read taxi.conf file at ${path.toAbsolutePath()} - ${e.message}")
         null
      }
   }


   override fun findPackage(identifier: PackageIdentifier): Path? {
      // A workspace holds one version of a project, so it answers for any version that's asked for.
      val foundProject = projects.firstOrNull { it.identifier.name == identifier.name }
      return foundProject?.taxiConfFile
   }
}

