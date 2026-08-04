package lang.taxi.lsp

import com.winterbe.expekt.should
import lang.taxi.lsp.sourceService.InMemoryWorkspaceSourceService
import lang.taxi.sources.SourceCode
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.MessageType
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.services.LanguageClient
import org.junit.jupiter.api.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify

/**
 * The compiler service registers a new source for any didChange uri it doesn't already know.
 * When a client sends edits under a different uri than the one the workspace registered the
 * file with (eg., file:///orders.taxi instead of workspace://pkg/orders.taxi), the same file is
 * compiled twice and every symbol in it reports a duplicate declaration.
 *
 * We don't remap such edits (guessing invites subtle inconsistencies) - but the server must
 * warn loudly, because the mismatch indicates a bug in the client's uri handling.
 */
class DocumentUriShadowingWarningTest {

   private val workspaceUri = "workspace://com.acme:stock-levels:0.1.0/orders.taxi"
   private val ordersTaxi = """
      namespace com.acme.warehouses

      model UpdateStockLevelsResponse {
         updated : Boolean
      }
   """.trimIndent()

   private fun documentServiceWithWorkspaceSource(): Pair<TaxiTextDocumentService, LanguageClient> {
      val documentService = TaxiTextDocumentService(TaxiCompilerService())
      val client = mock<LanguageClient>()
      documentService.connect(client)
      documentService.initialize(
         InitializeParams(),
         InMemoryWorkspaceSourceService(listOf(SourceCode(workspaceUri, ordersTaxi)))
      )
      return documentService to client
   }

   private fun TaxiTextDocumentService.sendDidChange(uri: String, content: String) {
      didChange(
         DidChangeTextDocumentParams(
            VersionedTextDocumentIdentifier(uri, 1),
            listOf(TextDocumentContentChangeEvent(content))
         )
      )
   }

   private fun LanguageClient.errorMessages(): List<String> {
      val messages = argumentCaptor<MessageParams>()
      verify(this, atLeast(0)).logMessage(messages.capture())
      return messages.allValues.filter { it.type == MessageType.Error }.map { it.message }
   }

   @Test
   fun `editing an unknown uri that shares a file name with a known source warns the client loudly`() {
      val (documentService, client) = documentServiceWithWorkspaceSource()

      documentService.sendDidChange("file:///orders.taxi", ordersTaxi)

      val errors = client.errorMessages()
      errors.should.have.size(1)
      errors.single().should.contain("file:///orders.taxi")
      errors.single().should.contain(workspaceUri)
      errors.single().should.contain("duplicate symbol errors")
   }

   @Test
   fun `editing a known source under its registered uri does not warn`() {
      val (documentService, client) = documentServiceWithWorkspaceSource()

      documentService.sendDidChange(workspaceUri, ordersTaxi + "\n")

      client.errorMessages().should.be.empty
   }

   @Test
   fun `editing a genuinely new file does not warn`() {
      val (documentService, client) = documentServiceWithWorkspaceSource()

      documentService.sendDidChange("file:///web/sandbox/query-abc123.taxi", "find { UpdateStockLevelsResponse }")

      client.errorMessages().should.be.empty
   }
}
