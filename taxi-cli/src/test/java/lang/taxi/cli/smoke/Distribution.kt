package lang.taxi.cli.smoke

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The two ways the taxi CLI is shipped. The smoke tests run against one of them per run.
 */
enum class Distribution(val displayName: String) {
   /** The Java version: a launcher script that starts a JVM (`target/appassembler/bin/taxi`) */
   JAVA("java"),

   /** The GraalVM native binary (`target/taxi`), built with `-Pnative` */
   NATIVE("native");

   companion object {
      /** Names the distribution under test. Set by Maven (see the failsafe executions in taxi-cli/pom.xml) */
      const val DISTRIBUTION_PROPERTY = "taxi.cli.distribution"

      /** Optionally overrides where the executable is. Defaults to where the build puts it */
      const val EXECUTABLE_PROPERTY = "taxi.cli.executable"

      /**
       * The distribution this run is testing. Defaults to the Java one, so that running a smoke test
       * from an IDE works once `./mvnw package -pl taxi-cli` has built the launcher.
       */
      val underTest: Distribution by lazy {
         val name = System.getProperty(DISTRIBUTION_PROPERTY, JAVA.displayName)
         entries.firstOrNull { it.displayName == name.lowercase() }
            ?: error("Unknown $DISTRIBUTION_PROPERTY '$name'. Expected one of ${entries.joinToString { it.displayName }}")
      }
   }

   /**
    * The executable to run, which must already be built.
    */
   val executable: Path by lazy {
      val path = System.getProperty(EXECUTABLE_PROPERTY)?.let { Paths.get(it) } ?: defaultExecutable()
      require(Files.isExecutable(path)) {
         val build = when (this) {
            JAVA -> "./mvnw package -pl taxi-cli -DskipTests"
            NATIVE -> "./mvnw package -pl taxi-cli -Pnative -DskipTests (with a GraalVM JDK)"
         }
         "The $displayName taxi CLI isn't built at ${path.toAbsolutePath()}. Build it with: $build"
      }
      path.toAbsolutePath()
   }

   private fun defaultExecutable(): Path = when (this) {
      JAVA -> Paths.get("target", "appassembler", "bin", "taxi")
      NATIVE -> Paths.get("target", "taxi")
   }

   /**
    * False for the Java version: its launcher script splits JAVA_OPTS on whitespace, so a home directory
    * whose path has a space in it can't be passed. (JDK_JAVA_OPTIONS would allow quoting, but the JVM
    * then prints a "Picked up JDK_JAVA_OPTIONS" notice to stderr on every run.)
    */
   val homeMayContainWhitespace: Boolean get() = this != JAVA

   /**
    * How to point the CLI at a different home directory, so it doesn't read or write the real `~/.taxi`.
    * The Java launcher passes JVM options from JAVA_OPTS. The native binary reads `-D` options from its
    * own arguments, before the command.
    */
   fun homeDirectoryOptions(home: Path): HomeDirectoryOptions {
      val option = "-Duser.home=$home"
      return when (this) {
         JAVA -> HomeDirectoryOptions(arguments = emptyList(), environment = mapOf("JAVA_OPTS" to option))
         NATIVE -> HomeDirectoryOptions(arguments = listOf(option), environment = emptyMap())
      }
   }
}

data class HomeDirectoryOptions(val arguments: List<String>, val environment: Map<String, String>)
