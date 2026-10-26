package lang.taxi.cli.commands

import com.beust.jcommander.Parameter
import com.beust.jcommander.ParameterException
import com.beust.jcommander.Parameters
import com.google.common.io.Resources
import lang.taxi.cli.utils.log
import lang.taxi.cli.utils.readLineOrNull
import lang.taxi.generators.TaxiEnvironment
import lang.taxi.packages.ProjectName
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.writers.ConfigWriter
import org.apache.commons.io.FileUtils
import org.apache.commons.io.IOUtils
import org.jline.reader.LineReader
import org.springframework.stereotype.Component
import java.nio.file.Files

@Component
// separators = "=" lets callers write --includeOrbital=false as well as --includeOrbital false
@Parameters(commandDescription = "Creates a new taxi project in the current directory", separators = "=")
class InitCommand(private val reader: LineReader) : ProjectlessShellCommand {
   override val name: String = "init"

   @Parameter(
      names = ["--group"],
      required = false,
      description = "The group owner of the project. Will prompt if not provided"
   )
   lateinit var projectGroup: String

   @Parameter(
      names = ["--name"],
      required = false,
      description = "The name of the project. Will prompt if not provided"
   )
   lateinit var projectName: String

   @Parameter(
      names = ["--version"],
      required = false,
      description = "The version of the project. Will prompt if not provided"
   )
   lateinit var projectVersion: String

   @Parameter(
      names = ["--src"],
      required = false,
      description = "Source directory for the project, will prompt if not provided"
   )
   lateinit var sourceDir: String

   // arity = 1: JCommander treats a Boolean parameter without an explicit arity as a bare switch,
   // which makes it impossible to opt out from a script (--includeOrbital false was rejected, so
   // a non-interactive init always hit the prompt). The value is now required:
   //   --includeOrbital true | --includeOrbital=false
   // JCommander has no "optional value" arity, so the bare --includeOrbital form is no longer accepted.
   @Parameter(
      names = ["--includeOrbital"],
      arity = 1,
      required = false,
      description = "Add optional Orbital config (Nebula, connections.conf, and Orbital dependencies). " +
         "Takes true or false (eg., --includeOrbital false). Will prompt if not provided"
   )
   var addOptionalConfig: Boolean? = null

   override fun execute(environment: TaxiEnvironment) {

      if (!this::projectGroup.isInitialized) {
         projectGroup = reader.readWithDefault("Project group (eg., com.acme)", option = "--group")
      }
      if (!this::projectName.isInitialized) {
         projectName = reader.readWithDefault("Project name", option = "--name")
      }
      if (!this::projectVersion.isInitialized) {
         projectVersion = reader.readWithDefault("Project version", option = "--version", default = "0.1.0")
      }
      if (!this::sourceDir.isInitialized) {
         sourceDir = reader.readWithDefault("Source directory", option = "--src", default = "src/")
      }
      if (addOptionalConfig == null) {
         val response = reader.readWithDefault(
            "Include optional Orbital config?",
            option = "--includeOrbital",
            default = "Y",
            options = listOf("Y", "N")
         )
         addOptionalConfig = response.equals("Y", ignoreCase = true)
      }

      val projectPath = if (addOptionalConfig == true) {
         environment.outputPath.resolve("workspace/projects/$projectName")
      } else {
         environment.outputPath
      }
      projectPath.toFile().mkdirs()

      log().info(
         "Creating project ${
            ProjectName(
               projectGroup,
               projectName
            ).id
         } v${projectVersion} in directory $projectPath"
      )

      val project = TaxiPackageProject(
         name = ProjectName(projectGroup, projectName).id,
         version = projectVersion,
         sourceRoot = sourceDir
      ).let {
         if (addOptionalConfig == true) {
            it.copy(
               dependencies = mapOf("com.orbitalhq/core" to "github:orbitalapi/orbital-core-taxi#0.34.0"),
               additionalSources = mapOf(
                  "@orbital/config" to "orbital/config/*.conf",
                  "@orbital/nebula" to "orbital/nebula/*.nebula.kts"
               )
            )
         } else it
      }

      val taxiConfPath = projectPath.resolve("taxi.conf")
      log().info("Writing config to $taxiConfPath")
      val config = ConfigWriter().writeMinimal(project)
      taxiConfPath.toFile().writeText(config)

      val sourcePath = projectPath.resolve(sourceDir)
      if (!Files.exists(sourcePath)) {
         log().info("Generating source directory at $sourcePath")
         FileUtils.forceMkdir(sourcePath.toFile())
      }

      IOUtils.copy(
         Resources.getResource("taxi-cli-files/default-git-ignore").openStream(),
         environment.outputPath.resolve(".gitignore").toFile().outputStream()
      )

      val vscodeDir = environment.outputPath.resolve(".vscode")
      vscodeDir.toFile().mkdirs()
      IOUtils.copy(
         Resources.getResource("taxi-cli-files/.vscode/extensions.json").openStream(),
         vscodeDir.resolve("extensions.json").toFile().outputStream()
      )

      if (addOptionalConfig == true) {
         val nebulaDirectory = projectPath.resolve("orbital/nebula")
         nebulaDirectory.toFile().mkdirs()
         IOUtils.copy(
            Resources.getResource("taxi-cli-files/stack.nebula.kts").openStream(),
            nebulaDirectory.resolve("stack.nebula.kts").toFile().outputStream()
         )
         val configFiles = listOf("auth.conf", "connections.conf", "env.conf", "services.conf")
         val connectionsConfDirectory = projectPath.resolve("orbital/config")
         connectionsConfDirectory.toFile().mkdirs()
         configFiles.forEach { configFilename ->
            IOUtils.copy(
               Resources.getResource("taxi-cli-files/$configFilename").openStream(),
               connectionsConfDirectory.resolve(configFilename).toFile().outputStream()
            )
         }
         val workspaceConfFile = environment.outputPath.resolve("workspace/workspace.conf").toFile()
         IOUtils.copy(
            Resources.getResource("taxi-cli-files/workspace.conf").openStream(),
            workspaceConfFile.outputStream()
         )
         val updated = workspaceConfFile.readText().replace("{PROJECT_NAME}", project.identifier.name.name)
         workspaceConfFile.writeText(updated)
      }

      log().info("Finished")
   }
}

/**
 * Prompts for a value, re-prompting until a valid answer is given.
 *
 * When stdin is exhausted (not a TTY, or a script has stopped piping answers) the [default]
 * is used. A prompt with no default cannot be answered non-interactively, so it fails with a
 * message naming the command line [option] to pass instead.
 */
private fun LineReader.readWithDefault(
   prompt: String,
   option: String,
   default: String? = null,
   options: List<String> = emptyList()
): String {

   val defaultPrompt = default?.let { "default: $default" } ?: ""
   val optionsAndDefault = when {
       options.isNotEmpty() -> options.joinToString(",", prefix = "[", postfix = " - $defaultPrompt]")
      defaultPrompt.isNotEmpty() -> "[$defaultPrompt]"
       else -> ""
   }
   val promptWithDefault = "$prompt $optionsAndDefault: "

   fun promptUser(): String {
      val input = this.readLineOrNull(promptWithDefault)
      if (input == null) {
         // stdin is exhausted (not a TTY), so there is nobody to ask. Use the default, or explain
         // which option to pass instead of dying with an EndOfFileException.
         return default ?: throw ParameterException(
            "No value provided for '$prompt' and stdin is not an interactive terminal. Pass it with $option"
         )
      }
      val readValue = input.ifEmpty { default }

      // validate
      return when {
         readValue == null -> promptUser()
         options.isNotEmpty() && !options.map { it.uppercase() }.contains(readValue.uppercase()) -> {
            log().warn("Must be one of ${options.joinToString(",")}")
            promptUser()
         }

         else -> readValue
      }
   }

   return promptUser()
}
