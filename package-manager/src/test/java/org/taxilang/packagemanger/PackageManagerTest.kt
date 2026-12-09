package org.taxilang.packagemanger

import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import lang.taxi.packages.ImporterConfig
import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.Repository
import lang.taxi.packages.TaxiPackageProject
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.writers.ConfigWriter
import org.eclipse.aether.artifact.DefaultArtifact
import org.eclipse.aether.repository.RemoteRepository
import org.eclipse.aether.repository.RepositoryPolicy
import org.eclipse.aether.resolution.ArtifactRequest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.RepositorySystemProvider
import org.taxilang.packagemanager.TaxiPackageBundler
import org.taxilang.packagemanager.TaxiWorkspaceReader
import org.taxilang.packagemanager.transports.TaxiFileSystemTransportFactory
import org.taxilang.packagemanager.transports.TaxiFileSystemUtils
import java.io.File
import java.nio.file.Path
import net.lingala.zip4j.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText

class PackageManagerTest {
   @field:TempDir
   lateinit var projctFolder: File

   @field:TempDir
   lateinit var cacheDir: File

   @field:TempDir
   lateinit var remoteRepoDir: File


   @Test
   fun `a dependency's taxi conf is read without its includes`() {
      val (_, baseProjectPath) = createTaxiProject(
         projctFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/0.1.0"),
      )
      val (dependencyIdentifier, dependencyTaxiConf) = Companion.createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         typeNames = listOf("Person"),
         createBundle = false
      )
      val secrets = cacheDir.toPath().resolveSibling("secrets.conf")
      secrets.writeText("additionalSources: { \"@acme/secret\" = \"from-include\" }")
      dependencyTaxiConf.toFile().appendText("\ninclude file(\"$secrets\")\n")
      TaxiPackageBundler.createBundle(dependencyTaxiConf.parent, dependencyIdentifier).copyTo(dependencyTaxiConf.parent)

      val dependency = buildPackageManager(remoteRepoDir, cacheDir).fetchDependencies(loadProject(baseProjectPath)).single()

      dependency.toString().shouldNotContain("from-include")
   }

   @Test
   fun `a dependency's taxi conf doesn't read system properties`() {
      val (_, baseProjectPath) = createTaxiProject(
         projctFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/0.1.0"),
      )
      val (dependencyIdentifier, dependencyTaxiConf) = Companion.createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         typeNames = listOf("Person"),
         createBundle = false
      )
      System.getProperty("user.home").shouldNotBeNull()
      dependencyTaxiConf.toFile().appendText("\noutput: ${'$'}{?user.home}\n")
      TaxiPackageBundler.createBundle(dependencyTaxiConf.parent, dependencyIdentifier).copyTo(dependencyTaxiConf.parent)

      val dependency = buildPackageManager(remoteRepoDir, cacheDir).fetchDependencies(loadProject(baseProjectPath)).single()

      dependency.output shouldBe "dist/"
   }

   @Test
   fun `a taxi folder shipped in a dependency's zip is removed when it's unpacked`() {
      val (_, baseProjectPath) = createTaxiProject(
         projctFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/0.1.0"),
      )
      val (_, dependencyTaxiConf) = createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         typeNames = listOf("Person"),
      )
      // Added to the zip directly, as a package made by Taxi never has one
      val shipped = cacheDir.toPath().resolveSibling("shipped").resolve(".taxi/transpiled")
      shipped.createDirectories().resolve("lang.taxi.Converter.json").writeText("{}")
      val zip = dependencyTaxiConf.parent.listDirectoryEntries("*.taxi.zip").single()
      ZipFile(zip.toFile()).addFolder(shipped.parent.toFile())

      val dependency = buildPackageManager(remoteRepoDir, cacheDir).fetchDependencies(loadProject(baseProjectPath)).single()

      val bundle = dependency.packageRootPath!!
      bundle.resolve("src/types.taxi").exists().shouldBeTrue()
      bundle.resolve(".taxi").exists().shouldBeFalse()
   }

   @Test
   fun `can resolve transitive dependencies from file repo`() {
      // Base Project
      val (packageIdentifier, baseProjectPath) = createTaxiProject(
         projctFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/0.1.0"),
         typeNames = listOf("Film")
      )
      // DepA - installed in "remote"
      Companion.createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         dependencies = listOf("org.test/dependencyA1/0.1.0"),
         typeNames = listOf("Person")
      )
      // DepA-1 - installed in "remote"
      Companion.createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA1/0.1.0",
         typeNames = listOf("Vehicle")
      )

      val taxiProject = loadProject(baseProjectPath)
      val packageManager = buildPackageManager(remoteRepoDir, cacheDir)
      val loaded = packageManager.fetchDependencies(taxiProject)

      // Here's the important bit -- did we load the transitive dependency? (dependencyA1?)
      loaded.shouldHaveSize(2)

      // Also, the dependencies should've been "downloaded" from the remote repositiory, and installed
      // in our local cache:
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()

      cacheDir.toPath().resolve("org/test/dependencyA1/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA1/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA1/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()
   }


   @Test
   fun `can install dev project without deps to local repo`() {
      val (packageIdentifier, taxiConfPath) = createTaxiProject(
         projctFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = emptyList(),
         typeNames = listOf("Film")
      )
      val taxiProject = loadProject(taxiConfPath)
      val packageManager = buildPackageManager(remoteRepoDir, cacheDir)
      packageManager.bundleAndInstall(taxiConfPath.parent, taxiProject)

      cacheDir.toPath().resolve("org/test/rootProject/0.1.0/bundle/src").exists().shouldBeTrue()
   }

   @Test
   fun `when installing dev project with deps to local repo then deps are installed also`() {
      // Dev project - in the working dir.
      val (packageIdentifier, taxiConfPath) = createTaxiProject(
         projctFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/0.1.0"),
         typeNames = listOf("Film")
      )
      // DepA - installed in "remote"
      createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         dependencies = listOf("org.test/dependencyA1/0.1.0"),
         typeNames = listOf("Person")
      )
      // DepA-1 - installed in "remote"
      createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA1/0.1.0",
         typeNames = listOf("Vehicle")
      )


      val taxiProject = loadProject(taxiConfPath)
      val packageManager = buildPackageManager(remoteRepoDir, cacheDir)

      // Test:
      packageManager.bundleAndInstall(taxiConfPath.parent, taxiProject)

      cacheDir.toPath().resolve("org/test/rootProject/0.1.0/bundle/src").exists().shouldBeTrue()

      // Also, the dependencies should've been "downloaded" from the remote repositiory, and installed
      // in our local cache:
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()

      cacheDir.toPath().resolve("org/test/dependencyA1/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA1/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA1/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()
   }

   @Test
   fun `will resolve from local cache if present`() {
      val (packageIdentifier, taxiConfPath) = createTaxiProject(
         projctFolder.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/0.1.0"),
      )
      // DepA - installed in "remote"
      createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         dependencies = listOf("org.test/dependencyB/0.1.0"),
      )
      // DepB - installed in "remote"
      createTaxiProject(
         remoteRepoDir.toPath(),
         identifier = "org.test/dependencyB/0.1.0",
      )

      val taxiProject = loadProject(taxiConfPath)
      // first, use the package manager to "install" our required dependencies in our local cache
      val packageManager1 = buildPackageManager(remoteRepoDir, cacheDir, registerRemoteRepository = true)
      packageManager1.bundleAndInstall(taxiConfPath.parent, taxiProject)

      // Now create a seperate packageManager without the remote, but with the same local cache.
      // Try and resolve.
      val packageManager2 = buildPackageManager(remoteRepoDir, cacheDir, registerRemoteRepository = false)
      val result = packageManager2.fetchDependencies(taxiProject)
      result.shouldHaveSize(2)

   }

   companion object {
      /**
       * Creates an entire taxi project, with dependencies on other projects.
       * Returns the path of the taxi.conf file, and the package identifier
       */
      fun createTaxiProject(
         baseRepoDirectory: Path,
         identifier: String,
         dependencies: List<String> = emptyList(),
         typeNames: List<String> = emptyList(),
         createBundle: Boolean = true,
         useNestedFolders: Boolean = true,
         taxiSrc: String = "",
         repositories: List<Repository> = emptyList(),
         publishTo: Repository? = null
      ): Pair<PackageIdentifier, Path> {
         val packageIdentifier = PackageIdentifier.fromId(identifier)
         val projectHome = if (useNestedFolders) {
            TaxiFileSystemUtils.projectPath(baseRepoDirectory, packageIdentifier)
         } else {
            baseRepoDirectory.resolve(packageIdentifier.fileSafeIdentifier)
               .apply { toFile().mkdirs() }
         }
         val taxiConf = TaxiPackageProject(
            name = packageIdentifier.name.id,
            version = packageIdentifier.version.toString(),
            sourceRoot = "src/",
            dependencies = dependencies.associate { dependencyId ->
               val dependencyIdentifier = PackageIdentifier.withoutVersion(dependencyId)
               val version = PackageIdentifier.versionIsh(dependencyId)
               dependencyIdentifier to version
            },
            repositories = repositories,
            publishToRepository = publishTo
         )
         val config = ConfigWriter().serialize(taxiConf)
         val taxiConfPath = projectHome.resolve("taxi.conf")
         taxiConfPath.writeText(config)

         if (typeNames.isNotEmpty()) {
            val types = typeNames.joinToString("\n") {
               "type $it inherits String"
            } + "\n$taxiSrc"
            projectHome.resolve("src/types.taxi").apply {
               this.toFile().parentFile.mkdirs()
               this.writeText(types)
            }
         }
         println("Created taxi project $identifier at $projectHome")

         if (createBundle) {
            val bundle = TaxiPackageBundler.createBundle(projectHome, packageIdentifier)
            bundle.copyTo(projectHome)
         }
         return packageIdentifier to taxiConfPath
      }
   }

}

fun loadProject(path: Path) = TaxiProjectLoader(path).load()

fun buildPackageManager(
   remoteRepoDir: File,
   cacheDir: File,
   registerRemoteRepository: Boolean = true,
   workspaceReader: TaxiWorkspaceReader? = null
): PackageManager {
   val (repoSystem, session) = RepositorySystemProvider.build(
      mapOf("Transport" to TaxiFileSystemTransportFactory())
   )
   val remoteRepositories = if (registerRemoteRepository) {
      listOf(
         RemoteRepository.Builder(
            "test-remote",
            "default", //TaxiProjectLayoutFactory.LAYOUT_TYPE,
            remoteRepoDir.canonicalPath
         ).setPolicy(
            RepositoryPolicy(
               true, RepositoryPolicy.UPDATE_POLICY_DAILY, RepositoryPolicy.CHECKSUM_POLICY_IGNORE
            )
         ).build()
      )
   } else emptyList()

   val packageManager = PackageManager(
      ImporterConfig(cacheDir.toPath()),
      repoSystem,
      session,
      remoteRepositories,
      workspaceReader
   )
   return packageManager
}
