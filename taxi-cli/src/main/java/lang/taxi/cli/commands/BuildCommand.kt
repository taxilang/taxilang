package lang.taxi.cli.commands

import com.beust.jcommander.Parameters
import lang.taxi.cli.plugins.PluginRegistry
import lang.taxi.cli.utils.log
import lang.taxi.cli.utils.resultLog
import lang.taxi.generators.ModelGenerator
import lang.taxi.generators.Processor
import lang.taxi.generators.TaxiProjectEnvironment
import lang.taxi.generators.WritableSource
import lang.taxi.packages.StateFileUse
import lang.taxi.plugins.Plugin
import org.apache.commons.io.FileUtils
import org.springframework.stereotype.Component
import java.nio.charset.Charset
import java.nio.file.Path


@Component
@Parameters(commandDescription = "Builds the current taxi project")
class BuildCommand(private val pluginManager: PluginRegistry) : ProjectShellCommand {
   override val name = "build"

   override fun execute(environment: TaxiProjectEnvironment) {
      val doc = compileProject(environment, StateFileUse.WRITE).doc

      val processorsFromPlugins = collectProcessorsFromPlugins()
      val generators = pluginManager.declaredPlugins.filterIsInstance<ModelGenerator>()
      // Most projects only compile, and have no generators
      if (generators.isEmpty()) return
      val sourcesToOutput = generators
         .flatMap { modelGenerator ->
            val plugin = modelGenerator as Plugin
            log().info("Running generator ${plugin.id}")
            val generated = modelGenerator.generate(doc, processorsFromPlugins, environment)
            log().info("Generator ${plugin.id} generated ${generated.size} files")
            generated
         }

      if (sourcesToOutput.isEmpty()) {
         log().info("The generators in taxi.conf generated no files")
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
