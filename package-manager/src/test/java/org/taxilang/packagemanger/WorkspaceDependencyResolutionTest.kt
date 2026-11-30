package org.taxilang.packagemanger

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.ProjectName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.DependencyProblem
import org.taxilang.packagemanager.ResolvedPackage
import org.taxilang.packagemanager.TaxiDependencyResolutionException
import org.taxilang.packagemanager.TaxiPackageBundler
import org.taxilang.packagemanager.TaxiWorkspaceReader
import org.taxilang.packagemanger.PackageManagerTest.Companion.createTaxiProject
import java.io.File
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText

class WorkspaceDependencyResolutionTest {
   @field:TempDir
   lateinit var workspaceDir: File

   @field:TempDir
   lateinit var cacheDir: File

   @field:TempDir
   lateinit var remoteRepoDir: File

   @Test
   fun `a package needed by two workspace projects is resolved once`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/common/1.0.0"), createBundle = false
      )
      val (_, billingConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/billing/1.0.0", dependencies = listOf("acme/common/1.0.0"), createBundle = false
      )
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/1.0.0", typeNames = listOf("Money"))

      val resolution = buildPackageManager(remoteRepoDir, cacheDir)
         .resolve(listOf(loadProject(ordersConf), loadProject(billingConf)))

      resolution.problems.shouldBeEmpty()
      resolution.packages.map { it.identifier.id }.shouldContainExactly("acme/common/1.0.0")
      val common = resolution.packages.single()
      common.source.shouldBe(ResolvedPackage.Source.REPOSITORY)
      common.requiredBy.map { it.id }.shouldContainExactlyInAnyOrder("acme/orders/1.0.0", "acme/billing/1.0.0")
      common.project.packageRootPath!!.resolve("src/types.taxi").exists().shouldBe(true)
   }

   @Test
   fun `when two workspace projects ask for different versions then the first declared wins and the other is warned`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/common/1.0.0"), createBundle = false
      )
      val (_, billingConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/billing/1.0.0", dependencies = listOf("acme/common/2.0.0"), createBundle = false
      )
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/1.0.0", typeNames = listOf("Money"))
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/2.0.0", typeNames = listOf("Money"))

      val resolution = buildPackageManager(remoteRepoDir, cacheDir)
         .resolve(listOf(loadProject(ordersConf), loadProject(billingConf)))

      resolution.packages.map { it.identifier.id }.shouldContainExactly("acme/common/1.0.0")
      // The version that lost is never downloaded
      cacheDir.toPath().resolve("acme/common/2.0.0/bundle").exists().shouldBeFalse()

      val problem = resolution.problems.single()
      problem.kind.shouldBe(DependencyProblem.Kind.VERSION_CONFLICT)
      problem.severity.shouldBe(DependencyProblem.Severity.WARNING)
      problem.project.identifier.id.shouldBe("acme/billing/1.0.0")
      problem.dependency.shouldBe(ProjectName("acme", "common"))
      problem.requestedVersion.shouldBe("2.0.0")
      problem.message.shouldBe("Using acme/common 1.0.0, required by acme/orders/1.0.0. This project asked for 2.0.0.")
      problem.line.shouldBe(lineOf(billingConf, "acme/common"))
   }

   @Test
   fun `a version declared by a workspace project wins over one needed transitively`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(),
         "acme/orders/1.0.0",
         dependencies = listOf("acme/pricing/1.0.0", "acme/common/1.0.0"),
         createBundle = false
      )
      createTaxiProject(remoteRepoDir.toPath(), "acme/pricing/1.0.0", dependencies = listOf("acme/common/2.0.0"))
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/1.0.0")
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/2.0.0")

      val resolution = buildPackageManager(remoteRepoDir, cacheDir).resolve(listOf(loadProject(ordersConf)))

      resolution.problems.shouldBeEmpty()
      resolution.packages.map { it.identifier.id }
         .shouldContainExactlyInAnyOrder("acme/pricing/1.0.0", "acme/common/1.0.0")
   }

   @Test
   fun `a workspace project is used in place of the version asked for`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/common/1.0.0"), createBundle = false
      )
      val (_, commonConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/common/1.1.0", typeNames = listOf("Money"), createBundle = false
      )
      // 1.0.0 is published, but must not be downloaded
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/1.0.0", typeNames = listOf("Money"))

      val resolution = buildPackageManager(remoteRepoDir, cacheDir)
         .resolve(listOf(loadProject(ordersConf), loadProject(commonConf)))

      resolution.packages.shouldBeEmpty()
      cacheDir.toPath().resolve("acme/common").exists().shouldBeFalse()

      val problem = resolution.problems.single()
      problem.kind.shouldBe(DependencyProblem.Kind.REPLACED_BY_WORKSPACE_PROJECT)
      problem.project.identifier.id.shouldBe("acme/orders/1.0.0")
      problem.message.shouldBe("Using acme/common 1.1.0 from this workspace. This project asked for 1.0.0.")
      problem.line.shouldBe(lineOf(ordersConf, "acme/common"))
   }

   @Test
   fun `a dependency on a workspace project at the same version has no problems`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/common/1.1.0"), createBundle = false
      )
      val (_, commonConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/common/1.1.0", dependencies = listOf("acme/base/1.0.0"), createBundle = false
      )
      createTaxiProject(remoteRepoDir.toPath(), "acme/base/1.0.0")

      val resolution = buildPackageManager(remoteRepoDir, cacheDir)
         .resolve(listOf(loadProject(ordersConf), loadProject(commonConf)))

      resolution.problems.shouldBeEmpty()
      val base = resolution.packages.single()
      base.identifier.id.shouldBe("acme/base/1.0.0")
      base.requiredBy.map { it.id }.shouldContainExactlyInAnyOrder("acme/orders/1.0.0", "acme/common/1.1.0")
   }

   @Test
   fun `a dependency that is not found is a problem and the others still resolve`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(),
         "acme/orders/1.0.0",
         dependencies = listOf("acme/common/1.0.0", "acme/missing/3.0.0"),
         createBundle = false
      )
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/1.0.0")
      val orders = loadProject(ordersConf)
      val packageManager = buildPackageManager(remoteRepoDir, cacheDir)

      val resolution = packageManager.resolve(listOf(orders))

      resolution.packages.map { it.identifier.id }.shouldContainExactly("acme/common/1.0.0")
      val problem = resolution.problems.single()
      problem.kind.shouldBe(DependencyProblem.Kind.NOT_FOUND)
      problem.severity.shouldBe(DependencyProblem.Severity.ERROR)
      problem.dependency.shouldBe(ProjectName("acme", "missing"))
      problem.message.shouldBe("acme/missing/3.0.0 was not found in test-remote.")
      problem.line.shouldBe(lineOf(ordersConf, "acme/missing"))
      problem.path.shouldBeEmpty()

      // The single-project call, used by the CLI, fails
      val exception = shouldThrow<TaxiDependencyResolutionException> { packageManager.fetchDependencies(orders) }
      exception.problems.shouldHaveSize(1)
   }

   @Test
   fun `a transitive dependency that is not found is reported against the entry that brought it in`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/common/1.0.0"), createBundle = false
      )
      createTaxiProject(remoteRepoDir.toPath(), "acme/common/1.0.0", dependencies = listOf("acme/base/0.3.0"))

      val resolution = buildPackageManager(remoteRepoDir, cacheDir).resolve(listOf(loadProject(ordersConf)))

      resolution.packages.map { it.identifier.id }.shouldContainExactly("acme/common/1.0.0")
      val problem = resolution.problems.single()
      problem.kind.shouldBe(DependencyProblem.Kind.NOT_FOUND)
      problem.dependency.shouldBe(ProjectName("acme", "common"))
      problem.message.shouldBe("acme/base/0.3.0 was not found in test-remote. It is required through acme/common/1.0.0.")
      problem.line.shouldBe(lineOf(ordersConf, "acme/common"))
      problem.path.shouldContainExactly(
         PackageIdentifier.fromId("acme/common/1.0.0"),
         PackageIdentifier.fromId("acme/base/0.3.0")
      )
   }

   @Test
   fun `a missing dependency of another workspace project is reported only against that project`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/common/1.0.0"), createBundle = false
      )
      val (_, commonConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/common/1.0.0", dependencies = listOf("acme/missing/1.0.0"), createBundle = false
      )

      val resolution = buildPackageManager(remoteRepoDir, cacheDir)
         .resolve(listOf(loadProject(ordersConf), loadProject(commonConf)))

      val problem = resolution.problems.single()
      problem.project.identifier.id.shouldBe("acme/common/1.0.0")
      problem.dependency.shouldBe(ProjectName("acme", "missing"))
   }

   @Test
   fun `a downloaded package with an invalid taxi conf is a problem`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/broken/1.0.0"), createBundle = false
      )
      val (brokenIdentifier, brokenConf) = createTaxiProject(
         remoteRepoDir.toPath(), "acme/broken/1.0.0", createBundle = false
      )
      brokenConf.writeText("name: [")
      TaxiPackageBundler.createBundle(brokenConf.parent, brokenIdentifier).copyTo(brokenConf.parent)

      val resolution = buildPackageManager(remoteRepoDir, cacheDir).resolve(listOf(loadProject(ordersConf)))

      resolution.packages.shouldBeEmpty()
      val problem = resolution.problems.single()
      problem.kind.shouldBe(DependencyProblem.Kind.INVALID_PACKAGE)
      problem.message.shouldContain("acme/broken/1.0.0 is not a usable Taxi package")
      problem.line.shouldBe(lineOf(ordersConf, "acme/broken"))
   }

   @Test
   fun `a project found by the workspace reader is read from where it sits`() {
      val (_, ordersConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/orders/1.0.0", dependencies = listOf("acme/common/1.0.0"), createBundle = false
      )
      val (_, commonConf) = createTaxiProject(
         workspaceDir.toPath(), "acme/common/1.0.0", typeNames = listOf("Money"), createBundle = false
      )
      val workspaceReader = TaxiWorkspaceReader { identifier ->
         commonConf.takeIf { identifier.id == "acme/common/1.0.0" }
      }

      val dependencies = buildPackageManager(remoteRepoDir, cacheDir, workspaceReader = workspaceReader)
         .fetchDependencies(loadProject(ordersConf))

      dependencies.single().taxiConfFile.shouldBe(commonConf)
      // The project isn't treated as a bundle to unzip
      commonConf.resolveSibling("bundle").exists().shouldBeFalse()
   }

   private fun lineOf(taxiConf: Path, text: String): Int {
      return taxiConf.readLines().indexOfFirst { it.contains(text) } + 1
   }
}
