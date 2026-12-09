package org.taxilang.packagemanager

import lang.taxi.packages.PackageIdentifier
import lang.taxi.packages.TaxiProjectLoader
import lang.taxi.utils.log
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.WorkingTreeIterator
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.taxilang.packagemanager.repository.git.relativePath
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.walk

object TaxiPackageBundler {
   const val EXTENSION = "taxi.zip"

   /**
    * Zips the project at [projectHome] into a package.
    *
    * The package carries every file git tracks under [projectHome]. Untracked and ignored files are left out.
    * When the project isn't in a git repository, or the repository ignores its taxi.conf, the package carries
    * every file under [projectHome], except the `.git` directory, the project's output directory, and zips
    * of the package left by `taxi package`.
    * Symbolic links are never carried.
    */
   fun createBundle(projectHome: Path, identifier: PackageIdentifier): TaxiProjectBundle {
      val taxiConf = projectHome.resolve("taxi.conf")
      require(Files.exists(taxiConf)) { "Expected a taxi.conf file at $taxiConf" }
      val tempDir = createTempDirectory()
      val home = projectHome.toRealPath()
      val zip = createZip(home, filesInPackage(home), tempDir.resolve("${identifier.fileSafeIdentifier}.$EXTENSION"))
      return TaxiProjectBundle(
         taxiConf,
         zip.toPath()
      )
   }

   private fun createZip(projectHome: Path, files: List<Path>, zipFilePath: Path): File {
      val zipFile = ZipFile(zipFilePath.toFile())
      files.forEach { file ->
         val zipParameters = ZipParameters()
         zipParameters.compressionMethod = CompressionMethod.DEFLATE
         zipParameters.compressionLevel = CompressionLevel.NORMAL
         zipParameters.fileNameInZip = projectHome.relativize(file).invariantSeparatorsPathString
         zipFile.addFile(file.toFile(), zipParameters)
      }
      return zipFilePath.toFile()
   }

   /** [projectHome] is a real path (no symbolic links), so that git finds the repository it is in */
   private fun filesInPackage(projectHome: Path): List<Path> {
      val gitDir = FileRepositoryBuilder().findGitDir(projectHome.toFile()).gitDir
         ?: return filesOutsideGit(projectHome)
      return FileRepositoryBuilder().setGitDir(gitDir).setMustExist(true).build().use { repository ->
         val path = repository.relativePath(projectHome)
         val workTree = repository.workTree.toPath().toRealPath()
         val tracked = repository.readDirCache().getEntriesWithin(path)
            // A submodule is tracked as a single entry. Its files belong to its own repository, so aren't carried
            .filter { it.fileMode != FileMode.GITLINK }
            .map { workTree.resolve(it.pathString) }
            .distinct()
         if (projectHome.resolve("taxi.conf") !in tracked) {
            // A project that the repository ignores (eg., one generated into a build directory) isn't part of it
            if (isIgnored(repository, path.withSlash() + "taxi.conf")) return filesOutsideGit(projectHome)
            error("taxi.conf in $projectHome isn't tracked by git, so it can't be packaged. Add the project's files with 'git add'.")
         }
         warnOfUntrackedFiles(repository, path, workTree, projectHome)
         // A tracked file that has been deleted, and the deletion not yet committed, isn't carried
         tracked.filter { it.isRegularFile(LinkOption.NOFOLLOW_LINKS) }
      }
   }

   private fun String.withSlash() = if (isEmpty()) "" else "$this/"

   /** Whether git ignores the file at [path], or a directory it is in */
   private fun isIgnored(repository: Repository, path: String): Boolean {
      TreeWalk(repository).use { walk ->
         walk.addTree(FileTreeIterator(repository))
         walk.filter = PathFilter.create(path)
         while (walk.next()) {
            if (walk.getTree(0, WorkingTreeIterator::class.java).isEntryIgnored) return true
            if (walk.isSubtree) walk.enterSubtree()
         }
         return false
      }
   }

   /** Untracked files aren't carried. Ones that aren't ignored are probably new, and not added to git yet */
   private fun warnOfUntrackedFiles(repository: Repository, path: String, workTree: Path, projectHome: Path) {
      val status = Git(repository).status().apply { if (path.isNotEmpty()) addPath(path) }.call()
      val untracked = status.untracked
         .map { workTree.resolve(it) }
         .filterNot { isPackageZip(projectHome, it) }
         .map { projectHome.relativize(it).invariantSeparatorsPathString }
         .sorted()
      if (untracked.isEmpty()) return
      val shown = untracked.take(10).joinToString(", ") + if (untracked.size > 10) " and ${untracked.size - 10} more" else ""
      log().warn("These files aren't tracked by git, so they aren't in the package: $shown. To include them, add them with 'git add'.")
   }

   private fun filesOutsideGit(projectHome: Path): List<Path> {
      val output = TaxiProjectLoader(projectHome.resolve("taxi.conf"), readIncludes = false).load().output
      val outputDir = projectHome.resolve(output).normalize()
      val gitDir = projectHome.resolve(".git")
      return projectHome.walk()
         .filter { it.isRegularFile(LinkOption.NOFOLLOW_LINKS) }
         .filterNot { it.startsWith(outputDir) || it.startsWith(gitDir) || isPackageZip(projectHome, it) }
         .toList()
   }

   /** A zip that `taxi package` wrote into the project's directory */
   private fun isPackageZip(projectHome: Path, file: Path) =
      file.parent == projectHome && file.name.endsWith(".$EXTENSION")
}

data class TaxiProjectBundle(
   val taxiConfFile: Path,
   val zip: Path
) {
   fun copyTo(path: Path) {
      if (taxiConfFile.parent != path) {
         Files.copy(taxiConfFile, path.resolve(taxiConfFile.fileName))
      }
      if (zip.parent != path) {
         Files.copy(zip, path.resolve(zip.fileName))
      }

   }
}
