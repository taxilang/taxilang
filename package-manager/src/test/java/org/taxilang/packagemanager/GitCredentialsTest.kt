package org.taxilang.packagemanager

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.taxilang.packagemanager.repository.git.GitCredentialHelper
import org.taxilang.packagemanager.repository.git.GitRepoTransport

class GitCredentialsTest {
   @Test
   fun `git dependencies are cloned with no credentials unless some are passed`() {
      val (_, session) = RepositorySystemProvider.build()

      session.configProperties[GitRepoTransport.GIT_CREDENTIALS] shouldBe null
   }

   @Test
   fun `git dependencies are cloned with the credentials that are passed`() {
      val credentials = GitCredentialHelper()

      val (_, session) = RepositorySystemProvider.build(gitCredentials = credentials)

      session.configProperties[GitRepoTransport.GIT_CREDENTIALS] shouldBe credentials
   }
}
