package lang.taxi.cli.commands

import com.beust.jcommander.Parameters
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.TaxiProjectEnvironment
import org.springframework.stereotype.Component
import org.taxilang.packagemanager.repository.nexus.PackagePublisher
import kotlin.io.path.copyTo

@Component
@Parameters(commandDescription = "Creates a zipped package of a Taxi project, suitable for uploading or distributing.")
class PackageProjectCommand  : ProjectShellCommand {
   override val name: String = "package"

   override fun execute(environment: TaxiProjectEnvironment) {
      val publisher = PackagePublisher(credentials = environment.project.credentials)
      val (project,bundle) = publisher.createBundle(environment.projectRoot)
      val targetPath = environment.projectRoot.resolve(bundle.zip.fileName)
      bundle.zip.copyTo(targetPath)
      resultLog.info("Project package created at $targetPath")

   }
}
