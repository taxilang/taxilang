package lang.taxi.cli.smoke

import org.junit.jupiter.api.Assertions.fail
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.copyToRecursively
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Runs the built taxi CLI as a separate process, the way a user would, for one smoke test.
 *
 * Everything happens under [directory], which is emptied first:
 * - [home] is the user's home directory as the CLI sees it, so `install` and friends don't touch the real `~/.taxi`
 * - projects are created with [project] or [sample]
 * - the output of each run is also kept in `runs/`
 *
 * ```
 * val project = cli.project { taxiConf(name = "demo/hello") ; file("src/hello.taxi", "type Name inherits String") }
 * cli.taxi("build", dir = project).shouldSucceed()
 * ```
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class TaxiCli(val distribution: Distribution, val directory: Path) {
   val home: Path = directory.resolve("home")
   private val runs: Path = directory.resolve("runs")
   private var runCount = 0

   init {
      directory.deleteRecursively()
      home.createDirectories()
      runs.createDirectories()
   }

   /**
    * Creates an empty directory (named [name]) and writes the given files into it.
    */
   fun project(name: String = "project", files: ProjectFiles.() -> Unit = {}): Path {
      val projectDirectory = directory.resolve(name).createDirectories()
      ProjectFiles(projectDirectory).files()
      return projectDirectory
   }

   /**
    * Copies one of the sample projects in src/test/resources/samples.
    */
   fun sample(name: String): Path {
      val source = javaClass.getResource("/samples/$name")?.toURI()?.let { Paths.get(it) }
         ?: error("There's no sample project called $name in src/test/resources/samples")
      val target = directory.resolve(name)
      source.copyToRecursively(target, followLinks = false, overwrite = false)
      return target
   }

   /**
    * Runs `taxi <args>` in [dir], and waits for it to finish.
    *
    * stdin is closed straight away unless [stdin] is given, which is written to it and then closed,
    * so a command that prompts behaves as it would in a script. A run taking longer than [timeout] is
    * killed, and fails the test.
    */
   fun taxi(vararg args: String, dir: Path = directory, stdin: String? = null, timeout: Duration = DEFAULT_TIMEOUT): CliResult {
      runCount++
      val stdoutFile = runs.resolve("$runCount.stdout.txt")
      val stderrFile = runs.resolve("$runCount.stderr.txt")
      val homeOptions = distribution.homeDirectoryOptions(home)
      val command = listOf(distribution.executable.toString()) + homeOptions.arguments + args
      val processBuilder = ProcessBuilder(command)
         .directory(dir.toFile())
         .redirectOutput(stdoutFile.toFile())
         .redirectError(stderrFile.toFile())
      processBuilder.environment().putAll(homeOptions.environment)
      // Anything the CLI starts (eg., the Orbital start script, git) also gets the test's home
      processBuilder.environment()["HOME"] = home.toString()

      val process = processBuilder.start()
      try {
         process.outputStream.use { input -> stdin?.let { input.write(it.toByteArray()) } }
      } catch (e: IOException) {
         // The CLI exited without reading stdin. What it printed says why
      }
      val finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)
      if (!finished) {
         process.destroyForcibly().waitFor()
      }
      val rawStdout = stdoutFile.readText()
      val rawStderr = stderrFile.readText()
      val result = CliResult(
         distribution = distribution,
         args = args.toList(),
         exitCode = if (finished) process.exitValue() else null,
         stdout = withoutColours(rawStdout),
         stderr = withoutColours(rawStderr),
         wroteColourCodes = ANSI_ESCAPE.containsMatchIn(rawStdout + rawStderr),
      )
      if (!finished) {
         fail<Unit>("Timed out after $timeout.\n$result")
      }
      return result
   }

   private fun withoutColours(text: String) = text.replace(ANSI_ESCAPE, "")

   companion object {
      val DEFAULT_TIMEOUT: Duration = Duration.ofMinutes(2)
      private val ANSI_ESCAPE = Regex("\u001B\\[[0-9;]*[A-Za-z]")
   }
}

/**
 * Writes files into a project directory. Content is trimmed with [trimIndent], so it can be indented in the test.
 */
class ProjectFiles(val directory: Path) {
   fun file(path: String, content: String): Path {
      val file = directory.resolve(path)
      file.parent.createDirectories()
      file.writeText(content.trimIndent() + "\n")
      return file
   }

   /**
    * Writes a taxi.conf with the usual settings. [more] is added to the end, eg., a `plugins` block.
    */
   fun taxiConf(name: String, version: String = "0.1.0", more: String = ""): Path {
      return file(
         "taxi.conf",
         "name: $name\nversion: $version\nsourceRoot: src/\n" + more.trimIndent()
      )
   }
}

/**
 * What a run of the CLI did. Its [toString] has everything needed to understand a failure.
 */
data class CliResult(
   val distribution: Distribution,
   val args: List<String>,
   /** Null when the run timed out */
   val exitCode: Int?,
   val stdout: String,
   val stderr: String,
   /** True if the output had terminal colour codes in it (which [stdout] and [stderr] have had taken out) */
   val wroteColourCodes: Boolean = false,
) {
   /** stdout followed by stderr, without colours */
   val output: String get() = stdout + stderr

   fun shouldSucceed(): CliResult {
      if (exitCode != 0) {
         fail<Unit>("Expected the command to succeed.\n$this")
      }
      return this
   }

   fun shouldFail(expectedExitCode: Int = 1): CliResult {
      if (exitCode != expectedExitCode) {
         fail<Unit>("Expected the command to fail with exit code $expectedExitCode.\n$this")
      }
      return this
   }

   override fun toString(): String {
      return """
         |taxi ${args.joinToString(" ")} (${distribution.displayName} distribution) exited with ${exitCode ?: "nothing - it timed out"}
         |--- stdout ---
         |$stdout
         |--- stderr ---
         |$stderr
      """.trimMargin()
   }
}

/** Reads a file the CLI wrote, failing clearly if it isn't there */
fun Path.text(): String {
   if (!Files.exists(this)) {
      fail<Unit>("Expected $this to exist")
   }
   return readText()
}
