package lang.taxi.cli.smoke

import io.kotest.matchers.collections.shouldContain
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.type.filter.AnnotationTypeFilter

/**
 * Every command the CLI has must have a smoke test: a class annotated `@SmokeTest("<command>")`.
 * The commands are read from `taxi --help`, so this also checks each distribution has all of them.
 */
@SmokeTest
class CommandCoverageIT {

   @Test
   fun `every command has a smoke test`(cli: TaxiCli) {
      val commands = commandsListedIn(cli.taxi("--help").shouldSucceed().output)
      // Guards against the help format changing so that no commands are found
      commands.shouldContain("build")

      val covered = smokeTestClasses().flatMap { it.getAnnotation(SmokeTest::class.java).commands.toList() }.toSet()

      val untested = commands - covered
      if (untested.isNotEmpty()) {
         fail<Unit>(
            "These commands have no smoke test: ${untested.sorted().joinToString()}.\n" +
               "Add a class to ${javaClass.packageName} (named *IT) annotated with " +
               untested.sorted().joinToString(" or ") { "@SmokeTest(\"$it\")" } +
               ", testing the command on both distributions. See 'Testing' in taxi-cli/Readme.md."
         )
      }
      val unknown = covered - commands
      if (unknown.isNotEmpty()) {
         fail<Unit>(
            "@SmokeTest names commands that taxi --help doesn't list: ${unknown.sorted().joinToString()}. " +
               "Check the spelling, or remove them if the command was removed."
         )
      }
   }

   /**
    * In `taxi --help`, each command is listed under "Commands:", indented by two spaces, followed by its description.
    * A description that doesn't fit on one line continues on the next, indented further.
    */
   private fun commandsListedIn(help: String): Set<String> {
      val commandLine = Regex("^ {2}([a-z][a-z-]*)\\s")
      return help.lineSequence()
         .dropWhile { it.trim() != "Commands:" }
         .mapNotNull { commandLine.find(it)?.groupValues?.get(1) }
         .toSet()
   }

   private fun smokeTestClasses(): List<Class<*>> {
      val scanner = ClassPathScanningCandidateComponentProvider(false)
      scanner.addIncludeFilter(AnnotationTypeFilter(SmokeTest::class.java))
      return scanner.findCandidateComponents(javaClass.packageName).map { Class.forName(it.beanClassName) }
   }
}
