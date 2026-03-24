package org.taxilang.packagemanager.transports

import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import lang.taxi.packages.ImporterConfig
import org.eclipse.jgit.api.Git
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.PackageManager
import org.taxilang.packagemanager.RepositorySystemProvider
import org.taxilang.packagemanager.repository.git.GitRepoTransport
import org.taxilang.packagemanger.PackageManagerTest
import org.taxilang.packagemanger.loadProject
import java.io.File
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.exists

class GitRepoTransportTest {

   @field:TempDir
   lateinit var cacheDir: File

   @field:TempDir
   lateinit var tempWorkdir: File


   @Test
   fun `resolves git shorthand urls`() {
      GitRepoTransport.resolveGitShorthandIfPresent("github:taxi-lang/test-project-a")
         .shouldBe("https://github.com/taxi-lang/test-project-a.git")

      GitRepoTransport.resolveGitShorthandIfPresent("github:taxi-lang/test-project-a#0.34.0")
         .shouldBe("https://github.com/taxi-lang/test-project-a.git#0.34.0")


      GitRepoTransport.resolveGitShorthandIfPresent("gitlab:taxi-lang/test-project-a")
         .shouldBe("https://gitlab.com/taxi-lang/test-project-a.git")

      GitRepoTransport.resolveGitShorthandIfPresent("gitlab:taxi-lang/test-project-a#0.34.0")
         .shouldBe("https://gitlab.com/taxi-lang/test-project-a.git#0.34.0")

   }

   @Test
   fun `resolves git shorthand urls with subdir`() {
      GitRepoTransport.resolveGitShorthandIfPresent("github:taxi-lang/monorepo#0.34.0:taxi/schema")
         .shouldBe("https://github.com/taxi-lang/monorepo.git#0.34.0:taxi/schema")

      GitRepoTransport.resolveGitShorthandIfPresent("gitlab:taxi-lang/monorepo#main:schemas/taxi")
         .shouldBe("https://gitlab.com/taxi-lang/monorepo.git#main:schemas/taxi")
   }

   @Test
   fun `extracts version and subdir from fragment`() {
      GitRepoTransport.extractVersionFromFragment("0.34.0").shouldBe("0.34.0")
      GitRepoTransport.extractVersionFromFragment("0.34.0:taxi/schema").shouldBe("0.34.0")
      GitRepoTransport.extractVersionFromFragment("main:schemas/taxi").shouldBe("main")
      GitRepoTransport.extractVersionFromFragment(null).shouldBe(null)

      GitRepoTransport.extractSubdirFromFragment("0.34.0:taxi/schema").shouldBe("taxi/schema")
      GitRepoTransport.extractSubdirFromFragment("main:schemas/taxi").shouldBe("schemas/taxi")
      GitRepoTransport.extractSubdirFromFragment("0.34.0").shouldBe(null)
      GitRepoTransport.extractSubdirFromFragment(null).shouldBe(null)
   }

   @Test
   fun `workspace directory excludes subdir from path`() {
      GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(), "https://github.com/taxi-lang/monorepo.git#0.34.0:taxi/schema")
         .relativeFrom(tempWorkdir)
         .shouldBe("github.com/taxi-lang/monorepo/0.34.0")
   }

   @Test
   fun `resolves uris to git workspace directories correctly`() {
      GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(),"https://github.com/taxi-lang/test-project-a.git")
         .relativeFrom(tempWorkdir)
         .shouldBe("github.com/taxi-lang/test-project-a/@default")

      GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(),"https://github.com/taxi-lang/test-project-a.git#0.34.0")
         .relativeFrom(tempWorkdir)
         .shouldBe("github.com/taxi-lang/test-project-a/0.34.0")

      GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(),"https://github.com/taxi-lang/test-project-a.git#feature/my-branch")
         .relativeFrom(tempWorkdir)
         .shouldBe("github.com/taxi-lang/test-project-a/feature/my-branch")
   }

   @Test
   fun `different versions resolve to different workspace directories`() {
      val dir035 = GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(),"https://github.com/orbitalapi/orbital-core-taxi.git#0.35.0")
         .relativeFrom(tempWorkdir)
      val dir036 = GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(),"https://github.com/orbitalapi/orbital-core-taxi.git#0.36.0")
         .relativeFrom(tempWorkdir)

      dir035.shouldBe("github.com/orbitalapi/orbital-core-taxi/0.35.0")
      dir036.shouldBe("github.com/orbitalapi/orbital-core-taxi/0.36.0")
      // Ensure they are different directories
      dir035.shouldNotBe(dir036)
   }

   @Test
   fun `workspace directory uses hierarchical path structure from shorthand`() {
      // Resolve the shorthand first (as happens in the real flow)
      val resolved = GitRepoTransport.resolveGitShorthandIfPresent("github:orbitalapi/orbital-core-taxi#0.35.0")
      GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(), resolved)
         .relativeFrom(tempWorkdir)
         .shouldBe("github.com/orbitalapi/orbital-core-taxi/0.35.0")
   }

   @Test
   fun `workspace directory handles git url with trailing slash`() {
      GitRepoTransport.uriToGitWorkspaceDirectory(tempWorkdir.toPath(),"https://github.com/orbitalapi/orbital-core-taxi.git/#0.35.0")
         .relativeFrom(tempWorkdir)
         .shouldBe("github.com/orbitalapi/orbital-core-taxi/0.35.0")
   }

   @Test
   fun `will load dependencies from remote git repo`() {
      // Base Project
      val (packageIdentifier, baseProjectPath) = PackageManagerTest.createTaxiProject(
         tempWorkdir.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         // This is a real test git project, deployed on gitlab
         dependencies = listOf("org.test/dependencyA/https://gitlab.com/taxi-lang/test-project-a.git"),
         typeNames = listOf("Film")
      )
      val taxiProject = loadProject(baseProjectPath)
      val packageManager = buildPackageManager(cacheDir.toPath())
      val loaded = packageManager.fetchDependencies(taxiProject)

      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()
   }

   @Test
   fun `will load dependencies from remote github repo using shorthand`() {
      // Base Project
      val (packageIdentifier, baseProjectPath) = PackageManagerTest.createTaxiProject(
         tempWorkdir.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         // This is a real test git project, deployed on github
         dependencies = listOf("com.orbitalhq/core/github:orbitalapi/orbital-core-taxi#0.34.0"),
         typeNames = listOf("Film")
      )
      val taxiProject = loadProject(baseProjectPath)
      val packageManager = buildPackageManager(cacheDir.toPath())
      val loaded = packageManager.fetchDependencies(taxiProject)

      cacheDir.toPath().resolve("com/orbitalhq/core/0.34.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("com/orbitalhq/core/0.34.0/bundle/src/TaxiQL.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("com/orbitalhq/core/0.34.0/bundle/taxi.conf").exists().shouldBeTrue()
   }

   @Test
   fun `will load dependencies from remote gitlab repo using shorthand`() {
      // Base Project
      val (packageIdentifier, baseProjectPath) = PackageManagerTest.createTaxiProject(
         tempWorkdir.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         // This is a real test git project, deployed on gitlab
         dependencies = listOf("org.test/dependencyA/gitlab:taxi-lang/test-project-a"),
         typeNames = listOf("Film")
      )
      val taxiProject = loadProject(baseProjectPath)
      val packageManager = buildPackageManager(cacheDir.toPath())
      val loaded = packageManager.fetchDependencies(taxiProject)

      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()
   }


   @Test
   fun `will load dependencies from git`() {
      // DepB - installed in "remote"
      val depBGitUrl = PackageManagerTest.createTaxiProject(
         tempWorkdir.toPath(),
         identifier = "org.test/dependencyB/0.1.0",
         typeNames = listOf("Vehicle"),
         useNestedFolders = false
      ).let { (_, taxiConf) -> initAsGitRepo(taxiConf.parent) }

      // DepA - installed in "remote"
      val depAGitUrl = PackageManagerTest.createTaxiProject(
         tempWorkdir.toPath(),
         identifier = "org.test/dependencyA/0.1.0",
         dependencies = listOf("org.test/dependencyB/${depBGitUrl.toASCIIString()}"),
         typeNames = listOf("Person"),
         useNestedFolders = false
      ).let { (_, taxiConf) -> initAsGitRepo(taxiConf.parent) }


      // Base Project
      val (packageIdentifier, baseProjectPath) = PackageManagerTest.createTaxiProject(
         tempWorkdir.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/dependencyA/${depAGitUrl.toASCIIString()}"),
         typeNames = listOf("Film")
      )
      val taxiProject = loadProject(baseProjectPath)
      val packageManager = buildPackageManager(cacheDir.toPath())
      val loaded = packageManager.fetchDependencies(taxiProject)

      // Here's the important bit -- did we load the transitive dependency? (dependencyA1?)
      loaded.shouldHaveSize(2)

      // Also, the dependencies should've been "downloaded" from the remote repositiory, and installed
      // in our local cache:
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyA/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()

      cacheDir.toPath().resolve("org/test/dependencyB/0.1.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyB/0.1.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/dependencyB/0.1.0/bundle/taxi.conf").exists().shouldBeTrue()
   }

   @Test
   fun `will load dependencies from git repo where taxi project is in a subdirectory`() {
      // Create a "monorepo" root directory
      val monorepoRoot = tempWorkdir.toPath().resolve("monorepo").apply { toFile().mkdirs() }

      // Place the nested taxi project inside the monorepo (useNestedFolders=false puts it directly
      // under monorepoRoot as "nestedProject-0.2.0/")
      val (_, nestedTaxiConf) = PackageManagerTest.createTaxiProject(
         monorepoRoot,
         identifier = "org.test/nestedProject/0.2.0",
         typeNames = listOf("NestedType"),
         useNestedFolders = false,
         createBundle = false
      )
      // The subdir of the taxi project relative to the monorepo root
      val subdir = monorepoRoot.relativize(nestedTaxiConf.parent).toString()

      // Initialise the whole monorepo as a git repo and get a URI with the subdir
      val monorepoGitUrl = initAsGitRepoWithSubdir(monorepoRoot, subdir)

      // Root project depends on the nested project using the "<gitUrl>#<branch>:<subdir>" syntax
      val (_, baseProjectPath) = PackageManagerTest.createTaxiProject(
         tempWorkdir.toPath(),
         identifier = "org.test/rootProject/0.1.0",
         dependencies = listOf("org.test/nestedProject/${monorepoGitUrl.toASCIIString()}"),
         typeNames = listOf("Film")
      )

      val taxiProject = loadProject(baseProjectPath)
      val packageManager = buildPackageManager(cacheDir.toPath())
      val loaded = packageManager.fetchDependencies(taxiProject)

      loaded.shouldHaveSize(1)

      // Verify the returned TaxiPackageProject reflects the nested project's taxi.conf
      val nestedProject = loaded.single()
      nestedProject.identifier.name.id.shouldBe("org.test/nestedProject")
      nestedProject.identifier.version.shouldBe("0.2.0")

      cacheDir.toPath().resolve("org/test/nestedProject/0.2.0/bundle/src").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/nestedProject/0.2.0/bundle/src/types.taxi").exists().shouldBeTrue()
      cacheDir.toPath().resolve("org/test/nestedProject/0.2.0/bundle/taxi.conf").exists().shouldBeTrue()
   }

   private fun initAsGitRepo(path: Path): URI {
      val git = Git.init().setDirectory(path.toFile()).call()
      git.add().addFilepattern(".").call()
      git.commit().setMessage("Initial commit").setAll(true).call()
      return path.resolve(".git").toUri()
   }

   /**
    * Initialises the given directory as a git repo and returns a URI that points to
    * the repo with the given subdirectory specifier encoded in the fragment.
    *
    * The returned URI has the form: file:///path/.git#<branch>:<subdir>
    */
   private fun initAsGitRepoWithSubdir(path: Path, subdir: String): URI {
      val git = Git.init().setDirectory(path.toFile()).call()
      git.add().addFilepattern(".").call()
      git.commit().setMessage("Initial commit").setAll(true).call()
      val branchName = git.repository.branch
      // trimEnd('/') is needed because toUri() appends a trailing slash for directories,
      // which would produce ".../.git/#branch:subdir" instead of ".../.git#branch:subdir",
      // breaking the isGitUrl(".git#") check.
      val gitUri = path.resolve(".git").toUri().toASCIIString().trimEnd('/')
      return URI.create("$gitUri#$branchName:$subdir")
   }

}

private fun Path.relativeFrom(tempWorkdir: File): String {
   return tempWorkdir.toPath().relativize(this).toString()
}

fun buildPackageManager(cacheDir:Path): PackageManager {
   val (repoSystem, session) = RepositorySystemProvider.build()
   val packageManager = PackageManager(
      ImporterConfig(cacheDir),
      repoSystem,
      session,
   )
   return packageManager
}
