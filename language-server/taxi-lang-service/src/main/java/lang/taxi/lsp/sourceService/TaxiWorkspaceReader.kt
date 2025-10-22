package lang.taxi.lsp.sourceService

import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import org.eclipse.aether.artifact.Artifact
import org.eclipse.aether.repository.WorkspaceReader
import org.eclipse.aether.repository.WorkspaceRepository
import java.io.File
import java.nio.file.Path

class TaxiWorkspaceReader(private val taxiConfFiles: List<Path>, private val workspaceName: String = "workspace") : WorkspaceReader {
   private val repository = WorkspaceRepository(workspaceName)

   private val projects: List<TaxiPackageProject> = taxiConfFiles.mapNotNull { path ->
      try {
         TaxiProjectLoader(path).load()
      } catch (e:Exception) {
         log().warn("Failed to read taxi.conf file at ${path.toAbsolutePath()} - ${e.message}")
         null
      }
   }
   override fun getRepository(): WorkspaceRepository = repository

   override fun findArtifact(artifact: Artifact): File {
      TODO("Not yet implemented")
   }

   override fun findVersions(artifact: Artifact): MutableList<String> {
      TODO("Not yet implemented")
   }
}
