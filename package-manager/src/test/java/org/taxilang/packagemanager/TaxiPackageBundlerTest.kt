package org.taxilang.packagemanager

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.packages.PackageIdentifier
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.repository.git.GitFixture
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class TaxiPackageBundlerTest {

   @TempDir
   lateinit var dir: Path

   private val identifier = PackageIdentifier.fromId("acme/orders/1.2.0")

   private fun entriesInBundle(projectHome: Path): List<String> {
      val bundle = TaxiPackageBundler.createBundle(projectHome, identifier)
      return ZipFile(bundle.zip.toFile()).use { zip -> zip.entries().toList().map { it.name } }
   }

   @Test
   fun `carries every file git tracks in the project`() {
      GitFixture(dir).use { repo ->
         repo.taxiProject()
         repo.write("README.md", "# Orders")
         repo.write("ontology/orders.ttl", "@prefix ex: <http://example.com/> .")
         repo.write("ontology/orders.settings.json", "{}")
         repo.write(".gitignore", "secrets.env\n")
         repo.commitAll()
         repo.write("secrets.env", "TOKEN=abc")
         repo.write("notes.txt", "not added to git")

         entriesInBundle(dir).shouldContainExactlyInAnyOrder(
            "taxi.conf",
            "src/orders.taxi",
            "README.md",
            "ontology/orders.ttl",
            "ontology/orders.settings.json",
            ".gitignore",
         )
      }
   }

   @Test
   fun `does not carry the project's taxi folder, even when git tracks it`() {
      GitFixture(dir).use { repo ->
         repo.taxiProject()
         repo.write(".taxi/transpiled/lang.taxi.Converter.json", "{}")
         repo.write("docs/.taxi/kept.txt", "Only the folder next to taxi.conf is Taxi's")
         repo.commitAll()
         repo.write(".taxi/debug.log", "not added to git")

         entriesInBundle(dir).shouldContainExactlyInAnyOrder(
            "taxi.conf",
            "src/orders.taxi",
            "docs/.taxi/kept.txt",
         )
      }
   }

   @Test
   fun `carries only the files of a project in a subdirectory of the repository`() {
      GitFixture(dir).use { repo ->
         repo.taxiProject("schemas/orders")
         repo.write("schemas/orders/README.md", "# Orders")
         repo.write("schemas/other/taxi.conf", "name: acme/other\nversion: 1.0.0\n")
         repo.write("schemas/orders-old/README.md", "# A directory whose name starts with the project's")
         repo.write("README.md", "# The whole repository")
         repo.commitAll()

         entriesInBundle(dir.resolve("schemas/orders")).shouldContainExactlyInAnyOrder(
            "taxi.conf",
            "src/orders.taxi",
            "README.md",
         )
      }
   }

   @Test
   fun `carries the files git tracks in a linked worktree`() {
      val repoDir = dir.resolve("repo")
      GitFixture(repoDir).use { repo ->
         repo.taxiProject()
         repo.write("README.md", "# Orders")
         repo.commitAll()
      }
      val worktree = dir.resolve("worktree")
      val git = ProcessBuilder("git", "-C", repoDir.toString(), "worktree", "add", "--detach", worktree.toString())
         .redirectErrorStream(true).start()
      git.waitFor(30, TimeUnit.SECONDS).shouldBe(true)
      git.exitValue().shouldBe(0)
      worktree.resolve("notes.txt").writeText("not added to git")

      entriesInBundle(worktree).shouldContainExactlyInAnyOrder("taxi.conf", "src/orders.taxi", "README.md")
   }

   @Test
   fun `refuses to package a project whose taxi conf git does not track`() {
      GitFixture(dir).use { repo ->
         repo.write("README.md", "# Orders")
         repo.commitAll()
         repo.taxiProject()

         shouldThrow<IllegalStateException> { entriesInBundle(dir) }
            .message.shouldContain("isn't tracked by git")
      }
   }

   @Test
   fun `still packages a project with a new source file not yet added to git, without that file`() {
      GitFixture(dir).use { repo ->
         repo.taxiProject()
         repo.commitAll()
         repo.write("src/new.taxi", "type New inherits String\n")

         entriesInBundle(dir).shouldContainExactlyInAnyOrder("taxi.conf", "src/orders.taxi")
      }
   }

   @Test
   fun `finds the repository of a project reached through a symbolic link`() {
      val repoDir = dir.resolve("repo")
      GitFixture(repoDir).use { repo ->
         repo.taxiProject("schemas/orders")
         repo.write(".gitignore", "secrets.env\n")
         repo.commitAll()
         repo.write("schemas/orders/secrets.env", "TOKEN=abc")
      }
      // The link's own parent directories aren't in the repository
      val link = Files.createSymbolicLink(dir.resolve("link"), repoDir.resolve("schemas/orders"))

      entriesInBundle(link).shouldContainExactlyInAnyOrder("taxi.conf", "src/orders.taxi")
   }

   @Test
   fun `does not carry symbolic links, in git or outside it`() {
      val outside = dir.resolve("outside.txt").apply { writeText("not part of the project") }
      val repoDir = dir.resolve("repo")
      GitFixture(repoDir).use { repo ->
         repo.taxiProject()
         Files.createSymbolicLink(repoDir.resolve("linked.txt"), outside)
         repo.commitAll()
      }
      entriesInBundle(repoDir).shouldContainExactlyInAnyOrder("taxi.conf", "src/orders.taxi")

      val plainDir = dir.resolve("plain").createDirectories()
      plainDir.resolve("taxi.conf").writeText("name: acme/orders\nversion: 1.2.0\n")
      Files.createSymbolicLink(plainDir.resolve("linked.txt"), outside)
      entriesInBundle(plainDir).shouldContainExactlyInAnyOrder("taxi.conf")
   }

   @Test
   fun `a project in a directory the repository ignores is packaged as if it were not in git`() {
      GitFixture(dir).use { repo ->
         repo.write(".gitignore", "build/\n")
         repo.commitAll()
         repo.taxiProject("build/generated/orders")
         repo.write("build/generated/orders/README.md", "# Orders")

         entriesInBundle(dir.resolve("build/generated/orders")).shouldContainExactlyInAnyOrder(
            "taxi.conf",
            "src/orders.taxi",
            "README.md",
         )
      }
   }

   @Test
   fun `carries everything but the git directory, the output directory and the taxi folder when the project is not in git`() {
      dir.resolve("taxi.conf").writeText("name: acme/orders\nversion: 1.2.0\noutput: build/\n")
      dir.resolve("src").createDirectories().resolve("orders.taxi").writeText("type OrderId inherits String")
      dir.resolve("README.md").writeText("# Orders")
      dir.resolve("build").createDirectories().resolve("generated.kt").writeText("class Generated")
      dir.resolve(".taxi/transpiled").createDirectories().resolve("lang.taxi.Converter.json").writeText("{}")
      dir.resolve(".taxi/debug.log").writeText("taxi's own log")
      // Not a repository git can open, so the project isn't treated as being in git
      dir.resolve(".git").createDirectories().resolve("config").writeText("")

      entriesInBundle(dir).shouldContainExactlyInAnyOrder(
         "taxi.conf",
         "src/orders.taxi",
         "README.md",
      )
   }

   @Test
   fun `does not carry zips that earlier packages left in a project that is not in git`() {
      dir.resolve("taxi.conf").writeText("name: acme/orders\nversion: 1.1.0\n")
      TaxiPackageBundler.createBundle(dir, PackageIdentifier.fromId("acme/orders/1.1.0")).copyTo(dir)
      dir.resolve("orders-1.1.0.taxi.zip").toFile().exists().shouldBe(true)

      // After the version is bumped, neither the old zip nor the new one is carried
      dir.resolve("taxi.conf").writeText("name: acme/orders\nversion: 1.2.0\n")
      TaxiPackageBundler.createBundle(dir, identifier).copyTo(dir)
      entriesInBundle(dir).shouldContainExactlyInAnyOrder("taxi.conf")
   }
}
