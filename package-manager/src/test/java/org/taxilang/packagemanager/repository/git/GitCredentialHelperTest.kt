package org.taxilang.packagemanager.repository.git

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.eclipse.jgit.transport.CredentialItem
import org.eclipse.jgit.transport.URIish
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.exists
import kotlin.io.path.writeText

class GitCredentialHelperTest {
   @TempDir
   lateinit var directory: Path

   @BeforeEach
   fun gitIsInstalled() {
      val installed = try {
         ProcessBuilder("git", "--version").start().waitFor() == 0
      } catch (e: Exception) {
         false
      }
      assumeTrue(installed, "git isn't installed")
   }

   /** git, with only a config file whose credential helper answers for one host */
   private fun helper(): GitCredentialHelper {
      val config = directory.resolve("gitconfig")
      config.writeText(
         """
         [credential "https://git.acme.example"]
            helper = "!f() { test \"${'$'}1\" = get && echo username=alice && echo password=s3cret; }; f"
         """.trimIndent()
      )
      return GitCredentialHelper(
         mapOf(
            "GIT_CONFIG_GLOBAL" to config.toString(),
            "GIT_CONFIG_NOSYSTEM" to "1",
            "HOME" to directory.toString(),
            "XDG_CONFIG_HOME" to directory.toString(),
         )
      )
   }

   @Test
   fun `gives JGit the credentials git's credential helper has for the host`() {
      val username = CredentialItem.Username()
      val password = CredentialItem.Password()

      helper().get(URIish("https://git.acme.example/acme/orders.git"), username, password) shouldBe true

      username.value shouldBe "alice"
      String(password.value) shouldBe "s3cret"
   }

   @Test
   fun `finds credentials git keeps for a repository's path, when the URL ends with a slash`() {
      val stored = directory.resolve("credentials")
      stored.writeText("https://alice:s3cret@git.acme.example/acme/orders.git\n")
      val helper = helper()
      directory.resolve("gitconfig").writeText("[credential]\n   useHttpPath = true\n   helper = store --file=$stored\n")

      helper.credentials(URIish("https://git.acme.example/acme/orders.git/")) shouldBe GitCredentialHelper.Credentials("alice", "s3cret")
   }

   @Test
   fun `has no credentials for a host git has none for, and doesn't ask for them`() {
      helper().credentials(URIish("https://other.example/acme/orders.git")) shouldBe null
   }

   @Test
   fun `doesn't run the program git is configured to ask for a password with`() {
      val asked = directory.resolve("asked")
      val askPass = directory.resolve("askpass.sh")
      askPass.writeText("#!/bin/sh\ntouch '$asked'\necho secret\n")
      askPass.toFile().setExecutable(true)
      val helper = helper()
      directory.resolve("gitconfig").appendText("\n[core]\n   askPass = $askPass\n")

      helper.credentials(URIish("https://other.example/acme/orders.git")) shouldBe null

      asked.exists() shouldBe false
   }

   @Test
   fun `has no credentials for a URL whose parts hold a line break, which would ask git about another host`() {
      // URIish decodes %0A, so the path holds a line that names another host
      val inPath = URIish("https://evil.example/x%0Ahost=git.acme.example%0Afoo=.git")
      inPath.path shouldContain "\nhost=git.acme.example\n"
      val inUser = URIish("https://bob%0Ahost=git.acme.example@evil.example/x.git")
      inUser.user shouldContain "\nhost=git.acme.example"

      helper().credentials(inPath) shouldBe null
      helper().credentials(inUser) shouldBe null
      helper().get(inPath, CredentialItem.Username(), CredentialItem.Password()) shouldBe false
   }

   @Test
   fun `isn't asked for an ssh URL`() {
      helper().credentials(URIish("ssh://git@git.acme.example/acme/orders.git")) shouldBe null
   }
}
