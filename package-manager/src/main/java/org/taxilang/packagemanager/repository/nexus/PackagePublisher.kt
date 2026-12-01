package org.taxilang.packagemanager.repository.nexus

import lang.taxi.packages.Credentials
import lang.taxi.packages.ReleaseType
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import org.taxilang.packagemanager.TaxiPackageBundler
import org.taxilang.packagemanager.TaxiProjectBundle
import java.nio.file.Files
import java.nio.file.Path

class PackagePublisher(
   private val serviceFactory: PackageServiceFactory = DefaultPackageServiceFactory,
   private val credentials: List<Credentials> = emptyList()
) {

   fun createBundle(projectBasePath: Path): Pair<TaxiPackageProject,TaxiProjectBundle> {
      val packageFile = projectBasePath.resolve("taxi.conf")
      require(Files.exists(packageFile)) { "Project file $packageFile doesn't exist" }

      val project =
         TaxiProjectLoader(packageFile).load()

      val bundle = TaxiPackageBundler.createBundle(projectBasePath, project.identifier)
      return project to bundle
   }

   // TODO: Can we remove releaseType?
   /**
    * Uploads the project's package to its publishToRepository.
    * @return true when the upload succeeded. A failed upload is logged
    */
   fun publish(projectBasePath: Path, releaseType: ReleaseType? = null): Boolean {
      val (project,bundle) = createBundle(projectBasePath)
      val publishToRepository = project.publishToRepository
         ?: error("Cannot publish without a publishToRepository defined")

      log().info("Publishing package ${project.identifier.id} from ${bundle.zip.toAbsolutePath()} to ${publishToRepository.url}")

      val service = serviceFactory.get(publishToRepository, credentials)
      try {
         val response = service.upload(bundle.zip.toFile(), bundle.taxiConfFile, project)
         val statusCode = response.status.code
         return if (statusCode in 200..299) {
            log().info("Artifact uploaded successfully")
            true
         } else {
            log().error("Failed to upload artifact: ${response.status} - ${response.bodyString()}")
            false
         }
      } catch (error: Exception) {
         log().error("Failed to upload artifact to ${publishToRepository.url}: ${error.message ?: error::class.simpleName}")
         log().debug("Failed to upload artifact", error)
         return false
      }

   }
}
