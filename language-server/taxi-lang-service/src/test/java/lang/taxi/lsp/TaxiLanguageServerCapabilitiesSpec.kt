package lang.taxi.lsp

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.services.LanguageClient
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import java.io.File
import java.nio.file.Files

/**
 * Asserts the capabilities the server declares to clients at initialize time. These drive editor
 * behaviour that no other test exercises - e.g. a completion trigger character decides whether
 * typing that character fires a completion request at all, regardless of what the completion
 * engine would return.
 */
class TaxiLanguageServerCapabilitiesSpec : DescribeSpec({

   describe("server capabilities") {
      it("declares '.' as a completion trigger character, so clients fire completion for method-style calls") {
         val workspace = Files.createTempDirectory("lsp-capabilities").toFile()
         workspace.deleteOnExit()
         File(workspace, "source.taxi").writeText("type Name inherits String")

         val server = TaxiLanguageServer()
         server.connect(mock<LanguageClient> { })
         val result = server.initialize(InitializeParams().apply {
            rootUri = workspace.toURI().toString()
         }).get()

         val completionProvider = result.capabilities.completionProvider
         completionProvider.shouldNotBeNull()
         completionProvider.triggerCharacters.shouldContain(".")
      }

      it("tells a client that can't watch files on request that changes to converted files are picked up when taxi.conf is saved") {
         val workspace = Files.createTempDirectory("lsp-capabilities").toFile()
         workspace.deleteOnExit()
         File(workspace, "source.taxi").writeText("type Name inherits String")

         val client = mock<LanguageClient> { }
         val server = TaxiLanguageServer()
         server.connect(client)
         server.initialize(InitializeParams().apply {
            rootUri = workspace.toURI().toString()
         }).get()
         server.initialized(InitializedParams())

         verify(client).logMessage(argThat { message.contains("when taxi.conf is saved") })
      }
   }
})
