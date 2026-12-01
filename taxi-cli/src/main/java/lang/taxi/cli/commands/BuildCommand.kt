package lang.taxi.cli.commands

import com.beust.jcommander.Parameters
import lang.taxi.CompilationError
import lang.taxi.Compiler
import lang.taxi.TaxiDocument
import lang.taxi.cli.CommandFailedException
import lang.taxi.cli.plugins.PluginRegistry
import lang.taxi.cli.utils.log
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.ModelGenerator
import lang.taxi.generators.Processor
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.generators.WritableSource
import lang.taxi.messages.Severity
import lang.taxi.packages.TaxiSourcesLoader
import lang.taxi.plugins.Plugin
import org.apache.commons.io.FileUtils
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.taxilang.packagemanager.TaxiConfigurationException
import org.taxilang.packagemanager.TaxiDependencyResolutionException
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path


@Component
@Parameters(commandDescription = "Builds the current taxi project")
class BuildCommand(private val pluginManager: PluginRegistry) : ProjectShellCommand {
   override val name = "build"

   override fun execute(environment: TaxiProjectEnvironment) {
      val doc = compileProject(environment)

      val processorsFromPlugins = collectProcessorsFromPlugins()
      val sourcesToOutput = pluginManager.declaredPlugins
         .filterIsInstance<ModelGenerator>()
         .flatMap { modelGenerator ->
            val plugin = modelGenerator as Plugin
            log().info("Running generator ${plugin.id}")
            val generated = modelGenerator.generate(doc, processorsFromPlugins, environment)
            log().info("Generator ${plugin.id} generated ${generated.size} files")
            generated
         }

      if (sourcesToOutput.isEmpty()) {
         log().info("No sources were generated. Consider adding a source generator in the taxi.conf ")
      } else {
         writeSources(sourcesToOutput, environment.outputPath)
         resultLog.info("Wrote ${sourcesToOutput.size} files to ${environment.outputPath}")
      }
   }

   private fun collectProcessorsFromPlugins(): List<Processor> {
      val injectors = pluginManager.getComponents<Processor>()
      return injectors
   }

   private fun writeSources(sourcesToOutput: List<WritableSource>, outputPath: Path) {
      sourcesToOutput.forEach { source ->
         val target = outputPath.resolve(source.path)
         FileUtils.forceMkdirParent(target.toFile())
         FileUtils.write(target.toFile(), source.content, Charset.defaultCharset())
      }
   }
}

private val compileLog = LoggerFactory.getLogger(BuildCommand::class.java)

/**
 * Compiles the project as `taxi build` does: fetches its dependencies, and prints the compiler's messages.
 * Throws a [CommandFailedException] when the project doesn't compile.
 */
fun compileProject(environment: TaxiProjectEnvironment): TaxiDocument {
   checkSourceRootExists(environment)
   val (messages, doc) = loadSources(environment)
   messages.forEach { message ->
      val formatted = CompilerMessages.format(message, environment.projectRoot)
      when (message.severity) {
         Severity.DISABLED -> {} // do nothing
         Severity.INFO -> compileLog.info(formatted)
         Severity.WARNING -> compileLog.warn(formatted)
         Severity.ERROR -> compileLog.error(formatted)
      }
   }
   if (messages.any { it.severity == Severity.ERROR }) {
      throw CommandFailedException("Build failed: ${CompilerMessages.summary(messages)}")
   }
   if (messages.any { it.severity == Severity.WARNING }) {
      resultLog.info("Compilation succeeded with ${CompilerMessages.summary(messages)}")
   } else {
      resultLog.info("Compilation succeeded")
   }
   return doc
}

/**
 * A sourceRoot that doesn't exist is almost always a mistake (a typo, or the wrong directory), so it fails
 * the build rather than building nothing. An empty source directory is only warned about.
 */
private fun checkSourceRootExists(environment: TaxiProjectEnvironment) {
   val sourceRoot = environment.project.sourceRoot
   val sourceDirectory = environment.projectRoot.resolve(sourceRoot).toAbsolutePath().normalize()
   if (!Files.isDirectory(sourceDirectory)) {
      val projectFile = environment.project.taxiConfFile?.fileName ?: "taxi.conf"
      throw CommandFailedException(
         "The source directory '$sourceRoot' doesn't exist (looked for $sourceDirectory). It's set by sourceRoot in $projectFile.",
         "Create the directory, or change sourceRoot in $projectFile to the directory with your .taxi files."
      )
   }
}

private fun loadSources(projectEnvironment: TaxiProjectEnvironment): Pair<List<CompilationError>, TaxiDocument> {
   val taxiProject = try {
      TaxiSourcesLoader.loadPackageAndDependencies(
         projectEnvironment.projectRoot,
         projectEnvironment.project,
      )
   } catch (e: Exception) {
      if (e !is TaxiConfigurationException) throw e
      throw CommandFailedException(
         "Build failed: couldn't fetch the dependencies of ${projectEnvironment.project.identifier.id}." + describeProblems(e),
         "Check the dependencies (and repositories) in taxi.conf.",
         e
      )
   }
   return Compiler(taxiProject).compileWithMessages()
}

/**
 * One line for each dependency that couldn't be resolved, with its line in taxi.conf when known.
 * Empty for other failures, whose details the package manager has already logged.
 */
private fun describeProblems(e: Exception): String {
   if (e !is TaxiDependencyResolutionException) return ""
   return e.problems.joinToString("") { problem ->
      val line = problem.line?.let { " (taxi.conf line $it)" } ?: ""
      "\n  ${problem.message}$line"
   }
}
