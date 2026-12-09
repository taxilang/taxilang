package org.taxilang.packagemanager.repository.git

import lang.taxi.utils.log
import org.eclipse.jgit.errors.UnsupportedCredentialItem
import org.eclipse.jgit.transport.CredentialItem
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.URIish
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Gives git dependencies the credentials `git clone` would use, from git's own credential helper
 * (`git credential fill`). If `git clone` works for a private repository, so does depending on it, and no token has
 * to be written into taxi.conf.
 *
 * Only for a program run by the person whose credentials they are, such as the `taxi` CLI. A server would be
 * lending its own credentials to every project it loads.
 *
 * It's only asked when a server asks for credentials, so public repositories never run git. When git isn't
 * installed, or has no credentials for the host, there are none, and the server's refusal is reported as usual.
 * git is never allowed to ask for them, on the terminal or in a window.
 *
 * git isn't run in the project's directory. There it would read the project's own git config, which can name a
 * command for git to run as a credential helper, and a project isn't always one the user wrote.
 *
 * @param environment added to git's environment, eg: to point it at another config file
 */
class GitCredentialHelper(private val environment: Map<String, String> = emptyMap()) : CredentialsProvider() {

   /** A username and password (or token), as git's credential helper gives them */
   data class Credentials(val username: String, val password: String) {
      /** Leaves the password out, so it can't end up in a log */
      override fun toString(): String = "Credentials(username=$username, password=****)"
   }

   override fun isInteractive(): Boolean = false

   override fun supports(vararg items: CredentialItem): Boolean =
      items.all { it is CredentialItem.Username || it is CredentialItem.Password }

   override fun get(uri: URIish, vararg items: CredentialItem): Boolean {
      val credentials = credentials(uri) ?: return false
      items.forEach { item ->
         when (item) {
            is CredentialItem.Username -> item.value = credentials.username
            is CredentialItem.Password -> item.value = credentials.password.toCharArray()
            else -> throw UnsupportedCredentialItem(uri, item.promptText)
         }
      }
      return true
   }

   /**
    * The credentials git has for [uri]'s host, or null when it has none (or git can't be run).
    * Only asked for http and https URLs: ssh uses the user's keys.
    *
    * Null, without asking git, when a part of [uri] holds a line break or a null character (eg: `%0A` in the path).
    * git reads its question one line at a time, so that part could name another host, and git would give that
    * host's credentials, to be sent to [uri].
    */
   fun credentials(uri: URIish): Credentials? {
      val scheme = uri.scheme?.lowercase()
      if (scheme != "https" && scheme != "http") return null
      val parts = listOfNotNull(uri.scheme, uri.host, uri.path, uri.user)
      if (parts.any { part -> part.any { it == '\n' || it == '\r' || it == '\u0000' } }) {
         log().debug("Not asking git for credentials for a URL with a line break in it")
         return null
      }
      val request = buildString {
         append("protocol=$scheme\n")
         append("host=${uri.host}${if (uri.port > 0) ":${uri.port}" else ""}\n")
         // git leaves the slashes off both ends of a path, so a credential kept for one is found
         uri.path?.trim('/')?.takeIf { it.isNotEmpty() }?.let { append("path=$it\n") }
         uri.user?.let { append("username=$it\n") }
         append("\n")
      }
      val answer = gitCredentialFill(request) ?: return null
      val fields = answer.lines().filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
      val username = fields["username"] ?: return null
      val password = fields["password"] ?: return null
      return Credentials(username, password)
   }

   private fun gitCredentialFill(request: String): String? {
      var process: Process? = null
      return try {
         val started = ProcessBuilder("git", "credential", "fill")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            // Not the working directory, which is the project's (see the class docs)
            .directory(File(System.getProperty("java.io.tmpdir")))
            .apply {
               // A build shouldn't stop to wait for a password. Empty, these two stop git running the program
               // that asks for one in a window, whichever of them or git's config names it
               environment()["GIT_TERMINAL_PROMPT"] = "0"
               environment()["GIT_ASKPASS"] = ""
               environment()["SSH_ASKPASS"] = ""
               environment()["GCM_INTERACTIVE"] = "never"
               environment().putAll(this@GitCredentialHelper.environment)
            }
            .start()
         process = started
         // Read while git runs, so waiting for it can time out even when it never closes its output
         val output = CompletableFuture.supplyAsync { started.inputStream.bufferedReader().use { it.readText() } }
         started.outputStream.use { it.write(request.toByteArray()) }
         if (!started.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            log().debug("git credential fill didn't finish within $TIMEOUT_SECONDS seconds")
            return null
         }
         if (started.exitValue() == 0) output.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) else null
      } catch (e: IOException) {
         log().debug("Couldn't run git to find credentials: ${e.message}")
         null
      } catch (e: ExecutionException) {
         log().debug("Couldn't read git's credentials: ${e.message}")
         null
      } catch (e: TimeoutException) {
         log().debug("git's credentials couldn't be read within $TIMEOUT_SECONDS seconds")
         null
      } finally {
         // When git didn't finish, or reading its answer failed. A credential helper git started can outlive git,
         // so it's stopped first
         process?.takeIf { it.isAlive }?.let { running ->
            running.descendants().forEach { it.destroyForcibly() }
            running.destroyForcibly()
         }
      }
   }

   private companion object {
      const val TIMEOUT_SECONDS = 60L
   }
}
