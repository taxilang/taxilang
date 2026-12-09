package org.taxilang.packagemanager.repository.git

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.treewalk.TreeWalk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.taxilang.packagemanager.repository.taxihub.PublishException
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class GitCheckoutTest {
   @field:TempDir
   lateinit var folder: Path

   private val repo by lazy { GitFixture(folder.resolve("repo")) }

   @AfterEach
   fun close() = repo.close()

   private fun read(directory: String = ".", tag: String? = null, repositoryUrl: String? = null): GitCheckout {
      val projectRoot = if (directory == ".") repo.root else repo.root.resolve(directory)
      return GitCheckout.read(projectRoot, "1.2.0", tag, repositoryUrl)
   }

   /** A package at the root of the repository, committed and tagged */
   private fun taggedProject(tag: String = "v1.2.0"): RevCommit {
      repo.taxiProject()
      val commit = repo.commitAll()
      repo.tag(tag)
      repo.origin("https://github.com/acme/orders.git")
      return commit
   }

   @Test
   fun `reads a package at the root of the repository, with an annotated tag`() {
      repo.taxiProject()
      val commit = repo.commitAll()
      repo.tag("v1.2.0", annotated = true)
      repo.origin("git@github.com:acme/orders.git")

      read().shouldBe(GitCheckout("https://github.com/acme/orders.git", ".", "v1.2.0", commit.name, commit.tree.name))
   }

   @Test
   fun `says whether git ignores a path in a project, by the ignore files above it`() {
      repo.taxiProject("orders")
      repo.write(".gitignore", ".taxi/\n")
      repo.write("orders/.taxi/debug.log", "")
      repo.write("orders/other/file.txt", "")

      GitCheckout.isIgnored(repo.root.resolve("orders"), ".taxi").shouldBe(true)
      GitCheckout.isIgnored(repo.root.resolve("orders"), "other").shouldBe(false)
      GitCheckout.isIgnored(folder, ".taxi").shouldBe(null)
   }

   @Test
   fun `a directory isn't ignored when git ignores only some of the files in it`() {
      repo.taxiProject("orders")
      repo.write(".gitignore", "*.log\n")
      repo.write("orders/.taxi/debug.log", "")
      repo.write("orders/.taxi/transpiled/lang.taxi.Converter.json", "{}")

      GitCheckout.isIgnored(repo.root.resolve("orders"), ".taxi").shouldBe(false)
      GitCheckout.isIgnored(repo.root.resolve("orders"), ".taxi/debug.log").shouldBe(true)
   }

   @Test
   fun `fails when a file that must be published isn't in the tagged commit`() {
      repo.taxiProject()
      repo.write("rdf/committed.lock.json", "{}")
      repo.commitAll()
      repo.tag("v1.2.0")
      repo.origin("https://github.com/acme/orders.git")
      repo.write("rdf/untracked.lock.json", "{}")

      GitCheckout.read(repo.root, "1.2.0", null, null, listOf(repo.root.resolve("rdf/committed.lock.json")))
      val failure = shouldThrow<PublishException> {
         GitCheckout.read(repo.root, "1.2.0", null, null, listOf(repo.root.resolve("rdf/untracked.lock.json")))
      }
      failure.message.shouldBe("rdf/untracked.lock.json isn't in the tagged commit (v1.2.0), so taxihub wouldn't get it.")
      failure.hint.shouldBe("Commit it (git add rdf/untracked.lock.json), and tag that commit before publishing.")

      // A link to a committed file isn't the committed file
      java.nio.file.Files.createSymbolicLink(repo.root.resolve("rdf/link.lock.json"), repo.root.resolve("rdf/committed.lock.json"))
      shouldThrow<PublishException> {
         GitCheckout.read(repo.root, "1.2.0", null, null, listOf(repo.root.resolve("rdf/link.lock.json")))
      }.message.shouldBe("rdf/link.lock.json isn't in the tagged commit (v1.2.0), so taxihub wouldn't get it.")

      // Nor is a file in a directory that's a link to a committed directory
      java.nio.file.Files.createSymbolicLink(repo.root.resolve("alias"), repo.root.resolve("rdf"))
      shouldThrow<PublishException> {
         GitCheckout.read(repo.root, "1.2.0", null, null, listOf(repo.root.resolve("alias/committed.lock.json")))
      }.message.shouldBe("alias/committed.lock.json isn't in the tagged commit (v1.2.0), so taxihub wouldn't get it.")
   }

   @Test
   fun `fails when a file that must be published is a committed link`() {
      repo.taxiProject()
      repo.write("rdf/untracked-target.json", "{}")
      java.nio.file.Files.createSymbolicLink(repo.root.resolve("rdf/ontology-import.lock.json"), java.nio.file.Path.of("untracked-target.json"))
      repo.git.add().addFilepattern("taxi.conf").addFilepattern("rdf/ontology-import.lock.json").call()
      repo.git.commit().setMessage("A linked lock file").setSign(false).call()
      repo.tag("v1.2.0")
      repo.origin("https://github.com/acme/orders.git")

      val failure = shouldThrow<PublishException> {
         GitCheckout.read(repo.root, "1.2.0", null, null, listOf(repo.root.resolve("rdf/ontology-import.lock.json")))
      }
      failure.message.shouldBe("rdf/ontology-import.lock.json is a symbolic link in the tagged commit (v1.2.0). taxihub needs the file itself.")
   }

   @Test
   fun `reads a package in a subdirectory, with a lightweight tag`() {
      repo.taxiProject("schemas/orders")
      repo.write("README.md", "Not part of the package")
      val commit = repo.commitAll()
      repo.tag("1.2.0")
      repo.origin("https://gitlab.com/acme/platform.git")

      val checkout = read("schemas/orders")
      val expectedTree = TreeWalk.forPath(repo.git.repository, "schemas/orders", commit.tree).use { it.getObjectId(0).name }
      checkout.path.shouldBe("schemas/orders")
      checkout.tag.shouldBe("1.2.0")
      checkout.treeHash.shouldBe(expectedTree)
   }

   @Test
   fun `prefers the v-prefixed tag when both are on HEAD`() {
      taggedProject("1.2.0")
      repo.tag("v1.2.0")
      read().tag.shouldBe("v1.2.0")
   }

   @Test
   fun `the tag must be on HEAD, whether found from the version or named`() {
      taggedProject()
      repo.tag("release-7")
      read(tag = "release-7").tag.shouldBe("release-7")

      repo.write("src/more.taxi", "type More inherits String\n")
      repo.commitAll("Another")
      shouldThrow<PublishException> { read() }
      shouldThrow<PublishException> { read(tag = "release-7") }
      shouldThrow<PublishException> { read(tag = "nope") }
   }

   @Test
   fun `fails on changes to tracked files in the package, but not on untracked files or changes elsewhere`() {
      repo.taxiProject("orders")
      repo.write("other/notes.md", "one")
      repo.commitAll()
      repo.tag("v1.2.0")
      repo.origin("https://github.com/acme/platform")

      repo.write("other/notes.md", "changed")
      repo.write("orders/src/new.taxi", "type New inherits String\n")
      repo.write("orders/.taxi/debug.log", "taxi's own log")
      read("orders").path.shouldBe("orders")

      repo.write("orders/src/orders.taxi", "type OrderId inherits Int\n")
      shouldThrow<PublishException> { read("orders") }.message.shouldContain("orders/src/orders.taxi")
   }

   @Test
   fun `uses the given repository URL instead of origin, and fails without either`() {
      repo.taxiProject()
      repo.commitAll()
      repo.tag("v1.2.0")
      shouldThrow<PublishException> { read() }
      read(repositoryUrl = "https://github.com/acme/orders").repository.shouldBe("https://github.com/acme/orders")
   }

   @Test
   fun `fails outside a git repository`() {
      val project = folder.resolve("not-git")
      project.toFile().mkdirs()
      shouldThrow<PublishException> { GitCheckout.read(project, "1.2.0", null, null) }
   }

   @Test
   fun `a bare repository is reported, not thrown as a JGit error`() {
      taggedProject()
      repo.git.repository.config.apply { setBoolean("core", null, "bare", true) }.save()
      shouldThrow<PublishException> { read() }.message.shouldContain("bare repository")
   }

   @Test
   fun `reads a linked worktree`() {
      val commit = taggedProject()
      val worktree = folder.resolve("worktree")
      val git = ProcessBuilder("git", "-C", repo.root.toString(), "worktree", "add", worktree.toString(), "v1.2.0")
         .redirectErrorStream(true).start()
      git.waitFor(30, TimeUnit.SECONDS).shouldBe(true)
      git.exitValue().shouldBe(0)

      GitCheckout.read(worktree, "1.2.0", null, null)
         .shouldBe(GitCheckout("https://github.com/acme/orders.git", ".", "v1.2.0", commit.name, commit.tree.name))
   }

   @Test
   fun `rewrites git remotes to https, without credentials`() {
      mapOf(
         "git@github.com:acme/orders.git" to "https://github.com/acme/orders.git",
         "ssh://git@gitlab.example.com:2222/group/sub/orders.git" to "https://gitlab.example.com/group/sub/orders.git",
         "git://github.com/acme/orders" to "https://github.com/acme/orders",
         "https://gitlab-ci-token:secret@gitlab.com/acme/orders.git" to "https://gitlab.com/acme/orders.git",
         "https://git.example.com:8443/acme/orders" to "https://git.example.com:8443/acme/orders",
         "github:acme/orders" to "https://github.com/acme/orders.git",
      ).forEach { (remote, expected) -> GitRepoTransport.httpsUrl(remote).shouldBe(expected) }
   }

   /** A repository with three commits, the last tagged v1.2.0 with an annotated tag. Returns the last commit */
   private fun repositoryWithHistory(): RevCommit {
      repo.taxiProject()
      repo.commitAll("First")
      repo.write("src/more.taxi", "type More inherits String\n")
      repo.commitAll("Second")
      repo.write("src/last.taxi", "type Last inherits String\n")
      val last = repo.commitAll("Third")
      repo.tag("v1.2.0", annotated = true)
      return last
   }

   @Test
   fun `reads a shallow clone of the tag, as GitLab CI checks out a tag`() {
      val tagged = repositoryWithHistory()
      val clone = folder.resolve("clone")
      Git.cloneRepository()
         .setURI(repo.root.toUri().toString())
         .setDirectory(clone.toFile())
         .setBranch("${Constants.R_TAGS}v1.2.0")
         .setDepth(1)
         .call().use { git ->
            // Only the tagged commit was fetched
            git.repository.objectDatabase.shallowCommits.map { it.name }.shouldBe(listOf(tagged.name))
            git.repository.config.apply { setString("remote", "origin", "url", "https://gitlab.com/acme/orders.git") }.save()
         }

      val checkout = GitCheckout.read(clone, "1.2.0", tag = null, repositoryUrl = null)
      checkout.tag.shouldBe("v1.2.0")
      checkout.commit.shouldBe(tagged.name)
      checkout.treeHash.shouldBe(tagged.tree.name)
   }

   @Test
   fun `reads a checkout of one commit, as GitHub's checkout action makes for a tag`() {
      val tagged = repositoryWithHistory()
      val checkout = folder.resolve("checkout")
      // What actions/checkout does with its default fetch-depth of 1: fetch the one commit into the tag's ref, then check it out
      Git.init().setDirectory(checkout.toFile()).call().use { git ->
         git.repository.config.apply { setString("remote", "origin", "url", repo.root.toUri().toString()) }.save()
         git.fetch()
            .setRemote("origin")
            .setRefSpecs(RefSpec("+${tagged.name}:${Constants.R_TAGS}v1.2.0"))
            .setDepth(1)
            .call()
         git.checkout().setName("${Constants.R_TAGS}v1.2.0").call()
         git.repository.objectDatabase.shallowCommits.map { it.name }.shouldBe(listOf(tagged.name))
         git.repository.config.apply { setString("remote", "origin", "url", "https://github.com/acme/orders.git") }.save()
      }

      val read = GitCheckout.read(checkout, "1.2.0", tag = "v1.2.0", repositoryUrl = null)
      read.commit.shouldBe(tagged.name)
      read.treeHash.shouldBe(tagged.tree.name)
   }
}
