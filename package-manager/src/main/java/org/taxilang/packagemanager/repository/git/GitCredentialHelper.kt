package org.taxilang.packagemanager.repository.git

import lang.taxi.utils.log
import org.eclipse.jgit.errors.UnsupportedCredentialItem
import org.eclipse.jgit.transport.CredentialItem
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.URIish
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Gives git dependencies the credentials `git clone` would use, from git's own credential helper
 * (`git credential fill`). If `git clone` works for a private repository, so does depending on it, and no token has
 * to be written into taxi.conf.
 *
 * It's only asked when a server asks for credentials, so public repositories never run git. When git isn't
 * installed, or has no credentials for the host, there are none, and the server's refusal is reported as usual.
 * git is never allowed to ask for them on the terminal.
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
    */
   fun credentials(uri: URIish): Credentials? {
      val scheme = uri.scheme?.lowercase()
      if (scheme != "https" && scheme != "http") return null
      val request = buildString {
         append("protocol=$scheme\n")
         append("host=${uri.host}${if (uri.port > 0) ":${uri.port}" else ""}\n")
         uri.path?.trimStart('/')?.takeIf { it.isNotEmpty() }?.let { append("path=$it\n") }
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
      return try {
         val process = ProcessBuilder("git", "credential", "fill")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .apply {
               // A build shouldn't stop to wait for a password
               environment()["GIT_TERMINAL_PROMPT"] = "0"
               environment()["GCM_INTERACTIVE"] = "never"
               environment().putAll(this@GitCredentialHelper.environment)
            }
            .start()
         process.outputStream.use { it.write(request.toByteArray()) }
         val output = process.inputStream.bufferedReader().use { it.readText() }
         if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            log().debug("git credential fill didn't finish within $TIMEOUT_SECONDS seconds")
            return null
         }
         if (process.exitValue() == 0) output else null
      } catch (e: IOException) {
         log().debug("Couldn't run git to find credentials: ${e.message}")
         null
      }
   }

   private companion object {
      const val TIMEOUT_SECONDS = 60L
   }
}
