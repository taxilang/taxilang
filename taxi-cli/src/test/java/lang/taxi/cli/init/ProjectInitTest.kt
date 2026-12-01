package lang.taxi.cli.init

import com.beust.jcommander.JCommander
import com.beust.jcommander.ParameterException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.paths.shouldExist
import io.kotest.matchers.paths.shouldNotExist
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.cli.CliOptions
import lang.taxi.cli.UsageException
import lang.taxi.cli.commands.InitCommand
import lang.taxi.cli.config.CliTaxiEnvironment
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import java.nio.file.Path

class ProjectInitTest {
   @TempDir
   lateinit var folder: Path

   @Test
   fun `can create a project with orbital defaults`() {
      val command = InitCommand(mock { }, CliOptions())
      command.projectGroup = "com.test"
      command.projectName = "test-project"
      command.projectVersion = "1.0.0"
      command.sourceDir = "src"
      command.addOptionalConfig = true

      val environment = CliTaxiEnvironment.forRoot(folder, null)
      command.execute(environment)

      val workspaceFile = folder.resolve("workspace/workspace.conf")
      workspaceFile.shouldExist()
      workspaceFile.toFile().readText()
         .shouldContain("projects/test-project")

      // Orbital config files
      listOf(
         "orbital/config/auth.conf",
         "orbital/config/connections.conf",
         "orbital/config/env.conf",
         "orbital/config/services.conf",
         "orbital/nebula/stack.nebula.kts",
      ).forEach {
         folder.resolve("workspace/projects/test-project/$it").shouldExist()
      }
   }

   @Test
   fun `can create a project without orbital defaults`() {
      val command = InitCommand(mock { }, CliOptions())
      command.projectGroup = "com.test"
      command.projectName = "test-project"
      command.projectVersion = "1.0.0"
      command.sourceDir = "src"
      command.addOptionalConfig = false

      val environment = CliTaxiEnvironment.forRoot(folder, null)
      command.execute(environment)

      folder.resolve("workspace.conf").shouldNotExist()

      folder.resolve("taxi.conf").shouldExist()
      folder.resolve("workspace").shouldNotExist()
   }

   // ORB-1248: --includeOrbital must accept a value, so a scripted init can opt out of the prompt.
   @Test
   fun `includeOrbital accepts an explicit value`() {
      parse("--includeOrbital", "false").addOptionalConfig shouldBe false
      parse("--includeOrbital", "true").addOptionalConfig shouldBe true
      parse("--includeOrbital=false").addOptionalConfig shouldBe false
      parse("--includeOrbital=true", "--name", "foo").addOptionalConfig shouldBe true
      parse("--name", "foo").addOptionalConfig.shouldBeNull()
   }

   @Test
   fun `includeOrbital without a value is rejected with a parameter error`() {
      // JCommander has no optional-value arity, so the bare switch is a usage error rather than a crash
      shouldThrow<ParameterException> { parse("--includeOrbital") }
   }

   // ORB-1248: with stdin not a TTY, jline throws EndOfFileException. Prompts with a default use it.
   @Test
   fun `prompts fall back to their defaults when stdin is not interactive`() {
      val command = InitCommand(nonInteractiveReader(), CliOptions())
      command.projectGroup = "com.test"
      command.projectName = "test-project"

      val environment = CliTaxiEnvironment.forRoot(folder, null)
      command.execute(environment)

      // Defaults: version 0.1.0, src/, include Orbital config (Y)
      command.projectVersion shouldBe "0.1.0"
      command.sourceDir shouldBe "src/"
      command.addOptionalConfig shouldBe true
      val taxiConf = folder.resolve("workspace/projects/test-project/taxi.conf")
      taxiConf.shouldExist()
      taxiConf.toFile().readText().shouldContain("version: 0.1.0")
   }

   @Test
   fun `prompts without a default fail with a message naming the option when stdin is not interactive`() {
      val command = InitCommand(nonInteractiveReader(), CliOptions())
      command.projectGroup = "com.test"
      // No --name provided, and nobody to ask

      val exception = shouldThrow<UsageException> {
         command.execute(CliTaxiEnvironment.forRoot(folder, null))
      }
      exception.message!!.shouldContain("--name")
      folder.resolve("taxi.conf").shouldNotExist()
   }

   @Test
   fun `in quiet mode, nothing is prompted for`() {
      val reader: LineReader = mock { }
      val command = InitCommand(reader, CliOptions().apply { quietMode = true })
      command.projectGroup = "com.test"
      command.projectName = "test-project"
      command.addOptionalConfig = false

      command.execute(CliTaxiEnvironment.forRoot(folder, null))

      command.projectVersion shouldBe "0.1.0"
      verifyNoInteractions(reader)
      folder.resolve("taxi.conf").shouldExist()
   }

   @Test
   fun `in quiet mode, a missing option without a default is an error naming the option`() {
      val command = InitCommand(mock { }, CliOptions().apply { quietMode = true })
      command.projectGroup = "com.test"

      shouldThrow<UsageException> {
         command.execute(CliTaxiEnvironment.forRoot(folder, null))
      }.message!!.shouldContain("prompting is turned off (--quiet). Pass it with --name")
   }

   private fun parse(vararg args: String): InitCommand {
      val command = InitCommand(mock { }, CliOptions())
      JCommander.newBuilder()
         .addCommand("init", command)
         .build()
         .parse("init", *args)
      return command
   }

   private fun nonInteractiveReader(): LineReader = mock {
      on { readLine(any<String>()) } doThrow EndOfFileException()
   }
}
