package lang.taxi.cli.commands

import com.beust.jcommander.Parameters
import lang.taxi.cli.CommandFailedException
import lang.taxi.generators.TaxiProjectEnvironment
import org.springframework.stereotype.Component
import org.taxilang.packagemanager.repository.nexus.PackagePublisher

@Component
@Parameters(commandDescription = "Publishes a taxi project to a repository.")
class PublishProjectCommand : ProjectShellCommand {
   override val name: String = "publish"

   override fun execute(environment: TaxiProjectEnvironment) {
      val project = environment.project
      val projectFile = project.taxiConfFile?.fileName ?: "taxi.conf"
      if (project.publishToRepository == null) {
         throw CommandFailedException(
            "There's nowhere to publish to: $projectFile has no publishToRepository setting.",
            "Add one, eg: publishToRepository: { url: \"https://repo.example.com\", settings: { repositoryName: taxi } }"
         )
      }
      val published = PackagePublisher(credentials = project.credentials).publish(environment.projectRoot)
      if (!published) {
         throw CommandFailedException("Publishing ${project.identifier.id} failed.")
      }
   }

}
