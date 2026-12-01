package org.taxilang.packagemanager.repository.git

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.revwalk.RevCommit
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

/**
 * A real git repository in [root], for tests. Commits and tags are never signed, whatever the
 * user's git config says.
 */
class GitFixture(val root: Path) : AutoCloseable {
   val git: Git = Git.init().setDirectory(root.toFile()).setInitialBranch("main").call()
   private val person = PersonIdent("Test", "test@example.com")

   fun write(path: String, content: String): Path {
      val file = root.resolve(path)
      file.parent.createDirectories()
      file.writeText(content)
      return file
   }

   /** Writes a taxi.conf (in [directory], relative to the root) and a source file */
   fun taxiProject(directory: String = ".", name: String = "acme/orders", version: String = "1.2.0", more: String = "") {
      val prefix = if (directory == ".") "" else "$directory/"
      write("${prefix}taxi.conf", "name: $name\nversion: $version\nsourceRoot: src/\n$more\n")
      write("${prefix}src/orders.taxi", "type OrderId inherits String\n")
   }

   fun commitAll(message: String = "A commit"): RevCommit {
      git.add().addFilepattern(".").call()
      return git.commit().setMessage(message).setAuthor(person).setCommitter(person).setSign(false).call()
   }

   fun tag(name: String, annotated: Boolean = false) {
      git.tag().setName(name).setAnnotated(annotated).apply {
         if (annotated) {
            setMessage("Release $name").setTagger(person).setSigned(false)
         }
      }.call()
   }

   fun origin(url: String) {
      val config = git.repository.config
      config.setString("remote", "origin", "url", url)
      config.save()
   }

   override fun close() = git.close()
}
