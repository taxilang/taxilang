package org.taxilang.packagemanager.repository.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.errors.NoWorkTreeException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.FileMode
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.TreeWalk
import org.eclipse.jgit.treewalk.WorkingTreeIterator
import org.eclipse.jgit.treewalk.filter.PathFilter
import org.taxilang.packagemanager.repository.taxihub.PublishException
import java.io.File
import java.io.IOException
import java.nio.file.Path

/**
 * A tagged commit of a project in its local git checkout: what a server needs to clone and check it.
 */
data class GitCheckout(
   /** The https URL of the repository, as [GitRepoTransport.httpsUrl] gives it */
   val repository: String,
   /** The project's directory, relative to the root of the repository. `.` at the root */
   val path: String,
   val tag: String,
   /** The commit the tag points at (for an annotated tag, the commit it was made on) */
   val commit: String,
   /** The git tree of [path] at [commit] */
   val treeHash: String,
) {
   companion object {
      /**
       * Reads the checkout holding [projectRoot], with JGit. Makes no network calls.
       *
       * @param version the project's version. Unless [tag] is given, the tag is `v<version>` or `<version>`
       * @param tag the tag to publish. Null to find it from [version]. Either way, it must be on HEAD
       * @param repositoryUrl the repository's URL. Null to use the `origin` remote
       * @param requiredFiles files the tagged commit must contain. As there are no uncommitted changes, their content
       *   in the commit is what's in the working tree
       * @throws PublishException when the checkout can't be read, or isn't a tagged commit without changes
       */
      fun read(projectRoot: Path, version: String, tag: String?, repositoryUrl: String?, requiredFiles: List<Path> = emptyList()): GitCheckout {
         val builder = FileRepositoryBuilder().findGitDir(projectRoot.toFile())
         val gitDir = builder.gitDir ?: throw PublishException(
            "${projectRoot.toAbsolutePath().normalize()} isn't in a git repository. A package is published from a tagged commit in git.",
            "Commit the project to a git repository, push it, and tag the version, eg: git tag v1.2.0 && git push origin v1.2.0"
         )
         try {
            builder.setMustExist(true).build().use { return read(it, projectRoot, version, tag, repositoryUrl, requiredFiles) }
         } catch (e: NoWorkTreeException) {
            throw PublishException("The git repository at $gitDir is a bare repository, which has no files to publish.")
         } catch (e: IOException) {
            throw unreadable(gitDir, e)
         } catch (e: GitAPIException) {
            throw unreadable(gitDir, e)
         }
      }

      private fun read(
         repository: Repository, projectRoot: Path, version: String, tag: String?, repositoryUrl: String?, requiredFiles: List<Path>
      ): GitCheckout {
         val workTree = repository.workTree.toPath().toRealPath()
         val path = repository.relativePath(projectRoot).ifEmpty { "." }
         val url = repositoryUrl ?: repository.config.getString("remote", "origin", "url") ?: throw PublishException(
            "The git repository at $workTree has no 'origin' remote, so there's no URL to clone it from.",
            "Add one with 'git remote add origin <url>', or give the URL with --repository <url>."
         )
         checkNoUncommittedChanges(repository, path)
         val head = repository.resolve(Constants.HEAD)
            ?: throw PublishException("The git repository at $workTree has no commits yet.", "Commit the project, then tag the commit with its version.")
         val (tagName, commit) = findTag(repository, version, tag, head)
         checkInCommit(repository, projectRoot, path, commit, tagName, requiredFiles)
         val treeHash = treeOf(repository, commit, path)
         return GitCheckout(GitRepoTransport.httpsUrl(url), path, tagName, commit.name, treeHash.name)
      }

      /**
       * Whether git ignores the file or directory at [path] in [projectRoot] (a path from the project root, with
       * `/` between the parts), or a directory it's in. False when it doesn't exist. Null when the project isn't
       * in a git repository, or the repository can't be read. Makes no network calls.
       */
      fun isIgnored(projectRoot: Path, path: String): Boolean? {
         val builder = FileRepositoryBuilder().findGitDir(projectRoot.toFile())
         if (builder.gitDir == null) return null
         return try {
            builder.setMustExist(true).build().use { repository ->
               val projectPath = repository.relativePath(projectRoot)
               repository.isIgnored(if (projectPath.isEmpty()) path else "$projectPath/$path")
            }
         } catch (e: Exception) {
            null
         }
      }

      private fun unreadable(gitDir: File, e: Exception) =
         PublishException("Couldn't read the git repository at $gitDir: ${e.message ?: e::class.java.simpleName}")

      /** Changes to tracked files under [path]. Untracked files are ignored, as they aren't published */
      private fun checkNoUncommittedChanges(repository: Repository, path: String) {
         val status = Git(repository).status().apply { if (path != ".") addPath(path) }.call()
         val changed = status.uncommittedChanges.sorted()
         if (changed.isNotEmpty()) {
            val shown = changed.take(5).joinToString(", ") + if (changed.size > 5) " and ${changed.size - 5} more" else ""
            throw PublishException(
               "There are uncommitted changes in ${if (path == ".") "the project" else path}: $shown.",
               "Commit them (and tag that commit), or stash them, then publish again."
            )
         }
      }

      private fun findTag(repository: Repository, version: String, tag: String?, head: ObjectId): Pair<String, ObjectId> {
         val candidates = if (tag != null) listOf(tag) else listOf("v$version", version)
         val found = candidates.mapNotNull { name -> commitOfTag(repository, name)?.let { name to it } }
         found.firstOrNull { (_, commit) -> commit == head }?.let { return it }
         val (name, commit) = found.firstOrNull() ?: throw PublishException(
            "There's no tag ${candidates.joinToString(" or ")} in this git repository.",
            "Tag the current commit and push the tag: git tag ${candidates.first()} && git push origin ${candidates.first()}"
         )
         throw PublishException(
            "The tag $name is on commit ${commit.name.take(7)}, but the current commit is ${head.name.take(7)}.",
            "Check out the tagged commit to publish it (git checkout $name), or tag the current commit with a new version."
         )
      }

      /** The commit a tag points at, following an annotated tag to its commit. Null if there's no such tag */
      private fun commitOfTag(repository: Repository, tag: String): ObjectId? {
         val ref = repository.exactRef(Constants.R_TAGS + tag) ?: return null
         val peeled = repository.refDatabase.peel(ref)
         return peeled.peeledObjectId ?: peeled.objectId
      }

      /**
       * Each of [files] is in the commit, at the path it has under [projectRoot] (which is at [projectPath] in the
       * repository). A file that's untracked or ignored isn't, and wouldn't be published. The path is taken as it's
       * written, without following symbolic links within the project, as taxihub reads the path, not a link's target.
       */
      private fun checkInCommit(
         repository: Repository, projectRoot: Path, projectPath: String, commitId: ObjectId, tagName: String, files: List<Path>
      ) {
         if (files.isEmpty()) return
         val tree = RevWalk(repository).use { walk -> walk.parseCommit(commitId).tree }
         val root = projectRoot.toAbsolutePath().normalize()
         files.forEach { file ->
            val inProject = root.relativize(file.toAbsolutePath().normalize())
            val relative = (if (projectPath == ".") "" else "$projectPath/") + inProject.joinToString("/")
            val mode = if (inProject.startsWith("..")) null else TreeWalk.forPath(repository, relative, tree)?.use { it.getFileMode(0) }
            if (mode == FileMode.SYMLINK) {
               // The file the link points at may not be in the commit, and is what the local build checked
               throw PublishException(
                  "$relative is a symbolic link in the tagged commit ($tagName). taxihub needs the file itself.",
                  "Replace the link with the file, commit it, and tag that commit before publishing."
               )
            }
            val inCommit = mode == FileMode.REGULAR_FILE || mode == FileMode.EXECUTABLE_FILE
            if (!inCommit) {
               throw PublishException(
                  "$relative isn't in the tagged commit ($tagName), so taxihub wouldn't get it.",
                  "Commit it (git add $relative), and tag that commit before publishing."
               )
            }
         }
      }

      private fun treeOf(repository: Repository, commitId: ObjectId, path: String): ObjectId {
         val tree = RevWalk(repository).use { walk -> walk.parseCommit(commitId).tree }
         if (path == ".") return tree
         TreeWalk.forPath(repository, path, tree)?.use { entry ->
            if (entry.getFileMode(0) == FileMode.TREE) return entry.getObjectId(0)
         }
         throw PublishException("The directory $path isn't in commit ${commitId.name.take(7)}.", "Commit the project, then tag that commit.")
      }
   }
}

/**
 * The path of [directory] from the root of this repository's work tree, as git writes paths (separated by `/`).
 * Empty when [directory] is the root.
 */
internal fun Repository.relativePath(directory: Path): String =
   workTree.toPath().toRealPath().relativize(directory.toRealPath()).joinToString("/")

/**
 * Whether git ignores the file or directory at [path] (from the root of the work tree), or a directory it's in.
 * A directory git ignores only some of the files in isn't ignored.
 */
internal fun Repository.isIgnored(path: String): Boolean {
   TreeWalk(this).use { walk ->
      walk.addTree(FileTreeIterator(this))
      walk.filter = PathFilter.create(path)
      while (walk.next()) {
         if (walk.getTree(0, WorkingTreeIterator::class.java).isEntryIgnored) return true
         // Not looking at what's in it
         if (walk.pathString == path) return false
         if (walk.isSubtree) walk.enterSubtree()
      }
      return false
   }
}
