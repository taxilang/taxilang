package lang.taxi.packages

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * [TaxiProjectLoader] reads the taxi.conf of each package a project depends on, which anyone could have written, and
 * the taxi.conf of the project being worked on.
 */
class TaxiProjectLoaderTest {
   @field:TempDir
   lateinit var folder: Path

   private fun taxiConf(content: String, directory: Path = folder): Path {
      directory.createDirectories()
      val taxiConf = directory.resolve("taxi.conf")
      taxiConf.writeText("name: acme/orders\nversion: 1.0.0\n$content")
      return taxiConf
   }

   /** The project, or the message it couldn't be loaded with */
   private fun loaded(taxiConf: Path, searchPaths: List<Path> = emptyList(), readIncludes: Boolean = true): String =
      try {
         TaxiProjectLoader(taxiConf, searchPaths, readIncludes).load().toString()
      } catch (e: Exception) {
         e.message.orEmpty()
      }

   @Test
   fun `a package's taxi conf doesn't read the environment`() {
      val taxiConf = taxiConf("""additionalSources: { "@taxi/openapi" = ${'$'}{HOME} }""")

      loaded(taxiConf) shouldBe "taxi.conf reads ${'$'}{HOME}, which isn't a setting in the file. A project's taxi.conf never reads " +
         "environment variables or system properties. Write the value into taxi.conf, or put the setting in ~/.taxi/taxi.conf, which can read them."
   }

   @Test
   fun `a package's taxi conf doesn't read system properties`() {
      val taxiConf = taxiConf("""dependencies: { "acme/x" = ${'$'}{user.home} }""")

      loaded(taxiConf) shouldBe "taxi.conf reads ${'$'}{user.home}, which isn't a setting in the file. A project's taxi.conf never reads " +
         "environment variables or system properties. Write the value into taxi.conf, or put the setting in ~/.taxi/taxi.conf, which can read them."
   }

   @Test
   fun `a package's taxi conf can read another key in the same file`() {
      val taxiConf = taxiConf("folder: \"dist\"\noutput: ${'$'}{folder}\"/taxi\"")

      TaxiProjectLoader(taxiConf, emptyList()).load().output shouldBe "dist/taxi"
   }

   @Test
   fun `a dependency's taxi conf doesn't include other files`() {
      folder.resolve("more.conf").writeText("output: \"from-include\"")
      val taxiConf = taxiConf("include \"more.conf\"")

      TaxiProjectLoader(taxiConf, emptyList(), readIncludes = false).load().output shouldBe "dist/"
      // The project being worked on can
      TaxiProjectLoader(taxiConf, emptyList()).load().output shouldBe "from-include"
   }

   @Test
   fun `the user's own taxi conf reads the environment`() {
      val home: String? = System.getenv("HOME")
      assumeTrue(home != null, "HOME isn't set")
      val taxiConf = taxiConf("")
      val userConf = taxiConf("credentials: [ { repositoryName: hub, token: ${'$'}{HOME} } ]", folder.resolve("user"))

      TaxiProjectLoader(taxiConf, listOf(userConf)).load().credentials.single().token shouldBe home
   }

   @Test
   fun `the user's own taxi conf reads system properties`() {
      val taxiConf = taxiConf("")
      val userConf = taxiConf("credentials: [ { repositoryName: hub, token: ${'$'}{user.home} } ]", folder.resolve("user"))

      TaxiProjectLoader(taxiConf, listOf(userConf)).load().credentials.single().token shouldBe System.getProperty("user.home")
   }

   @Test
   fun `the user's own taxi conf reads an optional system property, and keeps the value before it when it isn't set`() {
      val taxiConf = taxiConf("")
      val userConf = taxiConf("output = \"from-file\"\noutput = ${'$'}{?taxi.test.output}", folder.resolve("user"))

      TaxiProjectLoader(taxiConf, listOf(userConf)).load().output shouldBe "from-file"
      System.setProperty("taxi.test.output", "from-property")
      try {
         TaxiProjectLoader(taxiConf, listOf(userConf)).load().output shouldBe "from-property"
      } finally {
         System.clearProperty("taxi.test.output")
      }
   }

   @Test
   fun `a value both the project's taxi conf and the user's own read, that can't be found, names both files`() {
      val taxiConf = taxiConf("output: ${'$'}{TAXI_TEST_NOT_SET}")
      val userConf = taxiConf("credentials: [ { repositoryName: hub, token: ${'$'}{TAXI_TEST_NOT_SET} } ]", folder.resolve("user"))

      loaded(taxiConf, listOf(userConf)) shouldBe "More than one file reads ${'$'}{TAXI_TEST_NOT_SET}, which can't be found. " +
         "In taxi.conf, write the value in: a project's taxi.conf never reads environment variables or system properties. " +
         "In $userConf, set it as an environment variable or system property, or write the value in."
   }

   @Test
   fun `a value the user's own taxi conf can't find is reported against that file`() {
      val taxiConf = taxiConf("")
      val userConf = taxiConf("credentials: [ { repositoryName: hub, token: ${'$'}{TAXI_TEST_NOT_SET} } ]", folder.resolve("user"))

      loaded(taxiConf, listOf(userConf)) shouldBe "$userConf reads ${'$'}{TAXI_TEST_NOT_SET}, which isn't set as an environment variable " +
         "or system property. Set it, or write the value into $userConf."
   }

   @Test
   fun `a dependency's taxi conf can't be a link to a file outside its directory`() {
      val outside = taxiConf("output: \"elsewhere\"", folder.resolve("elsewhere"))
      val dependency = folder.resolve("dependency").createDirectories()
      Files.createSymbolicLink(dependency.resolve("taxi.conf"), outside)

      loaded(dependency.resolve("taxi.conf"), readIncludes = false) shouldBe "taxi.conf is outside the package, through a symbolic link. " +
         "A published package must be self-contained: it can only use its own files and the packages it depends on. " +
         "Copy what it links to into the package, in place of the link."
      // The project being worked on can
      TaxiProjectLoader(dependency.resolve("taxi.conf"), emptyList()).load().output shouldBe "elsewhere"
   }
}
